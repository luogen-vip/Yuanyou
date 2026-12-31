package com.rogan.cloudmail.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Environment
import android.os.Build
import android.os.Message
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.ValueCallback
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rogan.cloudmail.data.BrowseHistory
import com.rogan.cloudmail.data.DownloadHub
import com.rogan.cloudmail.data.SearchIntent
import com.rogan.cloudmail.data.WebUa
import com.rogan.cloudmail.data.WebPermissionStore
import com.rogan.cloudmail.data.WebNotify
import com.rogan.cloudmail.data.WebNotifyAskData
import com.rogan.cloudmail.data.WebNotifyBridge
import com.rogan.cloudmail.data.FileOps
import com.rogan.cloudmail.data.NameSanitizer
import com.rogan.cloudmail.model.FileItem
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/** 把字符串安全塞进 JS 字面量（org.json.JSONArray.quote 在部分 SDK 里不可用） */
private fun jsQuote(s: String): String {
    val sb = StringBuilder("\"")
    for (c in s) {
        when (c) {
            '\\' -> sb.append("\\\\")
            '"' -> sb.append("\\\"")
            '\n' -> sb.append("\\n")
            '\r' -> sb.append("\\r")
            '\t' -> sb.append("\\t")
            else -> if (c.code < 0x20) sb.append("\\u%04x".format(c.code)) else sb.append(c)
        }
    }
    return sb.append('"').toString()
}

/** 网页里 blob: 下载（很多网页用 JS 现场生成文件）没法交给系统下载器，先转 base64 再落盘 */
private class BlobBridge(
    private val ctx: Context,
    private val onDone: (String) -> Unit,
    private val onFile: (File, String) -> Unit = { _, _ -> },
    /** 只有本次下载流程里由 App 自己注入的一次性 token 才允许写文件，网页自己乱调一律拒绝 */
    private val consumeToken: (String?) -> Boolean = { false },
    /** 剪贴板只允许本地预览页用；远程网页不能悄悄改用户剪贴板 */
    private val canCopy: () -> Boolean = { false }
) {
    @JavascriptInterface
    fun saveBase64(token: String?, name: String, mime: String, b64: String) {
        if (!consumeToken(token)) return
        try {
            // 阈值按「解码后字节」收紧到约 32MB：字符本身已占 ~2 字节/字符，88M 字符光形参就
            // 约 176MB 堆，未开 largeHeap 时在 JS→Java 拷贝阶段就 OOM，try/catch 一点用没有。
            // 这里先按 length 快速拒绝，避免再分配解码缓冲（BUG-07）
            if (b64.length > 44 * 1024 * 1024) {
                onDone("文件超过 32 MB，网页生成的下载太大了，请改用系统下载或分享"); return
            }
            saveBytes(name, mime, Base64.decode(b64, Base64.DEFAULT))
        } catch (e: Throwable) {
            onDone("下载失败：${e.message ?: "未知原因"}")
        }
    }

    @JavascriptInterface
    fun saveTextData(token: String?, name: String, mime: String, text: String) {
        if (!consumeToken(token)) return
        try {
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (bytes.size > 64 * 1024 * 1024) { onDone("文件超过 64 MB（UTF-8 编码后按字节计算），网页生成的下载太大了，请改用系统下载或分享"); return }
            saveBytes(name, mime, bytes)
        } catch (e: Throwable) {
            onDone("下载失败：${e.message ?: "未知原因"}")
        }
    }

    private fun saveBytes(name: String, mime: String, bytes: ByteArray) {
        try {
            val extGuess = when {
                mime.contains("png") -> "png"
                mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
                mime.contains("pdf") -> "pdf"
                mime.contains("zip") -> "zip"
                mime.contains("json") -> "json"
                mime.contains("csv") -> "csv"
                mime.contains("html") -> "html"
                mime.contains("mpeg") || mime.contains("mp3") -> "mp3"
                mime.contains("mp4") -> "mp4"
                mime.contains("text") -> "txt"
                else -> "bin"
            }
            // 网页给的文件名完全不可信：带 ../ 或斜杠就能写到下载目录以外
            val safe = NameSanitizer.file(name.ifBlank { "网页下载_${System.currentTimeMillis()}.$extGuess" }, "网页下载.$extGuess")
            // 用内置下载器同一套目录探测（真的写一个探针文件）：Android 10 起往公共「下载」目录
            // 直接写会静默失败，canWrite() 却仍返回 true，网页另存的文件就永远存不下来（BUG-14）
            val dir = com.rogan.cloudmail.data.DownloadHub.dirOf(ctx)
            val out = File(dir, safe)
            var n = 1
            var target = out
            val base = out.nameWithoutExtension
            val ext = out.extension.let { if (it.isEmpty()) "" else ".$it" }
            while (target.exists()) target = File(dir, "$base(${n++})$ext")
            if (!com.rogan.cloudmail.data.AtomicWrite.bytes(target, bytes)) throw java.io.IOException("写入失败")
            try { onFile(target, mime) } catch (_: Throwable) {}
            onDone("已保存：${target.name}（下载记录里也能看到）")
        } catch (e: Throwable) {
            onDone("下载失败：${e.message ?: "未知原因"}")
        }
    }

    @JavascriptInterface
    fun copyText(text: String): Boolean {
        // 只有「真实用户点击后 6 秒内」才允许写剪贴板：远程网页/本地预览页的脚本
        // 在后台静默改剪贴板会被拒绝，同时把成功/失败如实回传给网页。
        if (!canCopy()) return false
        return try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("网页复制", text))
            onDone("已复制到剪贴板")
            true
        } catch (_: Throwable) {
            false
        }
    }

    @JavascriptInterface
    fun fail(token: String?, reason: String) {
        if (!consumeToken(token)) return
        onDone("下载失败：$reason")
    }
}

/**
 * 本地网页预览：用系统 WebView 真正把 HTML 渲染出来（能点链接、能滚动、能跑页面脚本），
 * 顶栏留了「源码」随时切回纯文本看代码，也能丢给外部浏览器打开或直接分享文件。
 */
@SuppressLint("SetJavaScriptEnabled")
private data class OpenTarget(
    val pkg: String,
    val cls: String,
    val label: String,
    val icon: android.graphics.Bitmap?
)

/** 列出系统里所有能打开这个链接的 App（浏览器、抖音、网盘…），让用户自己挑 */
private fun queryOpenTargets(ctx: Context, url: String): List<OpenTarget> {
    val out = ArrayList<OpenTarget>()
    val seen = HashSet<String>()
    try {
        val pm = ctx.packageManager
        val uri = Uri.parse(url)

        fun consume(list: List<android.content.pm.ResolveInfo>) {
            for (ri in list) {
                val ai = ri.activityInfo ?: continue
                if (ai.packageName == ctx.packageName) continue
                if (!seen.add(ai.packageName)) continue
                val label = try { ri.loadLabel(pm).toString() } catch (_: Throwable) { ai.packageName }
                val icon = try {
                    val d = ri.loadIcon(pm)
                    val w = if (d.intrinsicWidth > 0) d.intrinsicWidth else 96
                    val h = if (d.intrinsicHeight > 0) d.intrinsicHeight else 96
                    val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                    val cv = android.graphics.Canvas(bmp)
                    d.setBounds(0, 0, w, h)
                    d.draw(cv)
                    bmp
                } catch (_: Throwable) { null }
                out.add(OpenTarget(ai.packageName, ai.name, label, icon))
            }
        }

        for (i in listOf(
            Intent(Intent.ACTION_VIEW, uri),
            Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
        )) {
            try { consume(pm.queryIntentActivities(i, 0)) } catch (_: Throwable) {}
        }

        // 有些系统（含国产 ROM）即使声明了可见性，全局查询也只回默认浏览器。
        // 兜底：按包逐个问「你这个包里有没有能打开这个链接的页面」，显式指定包名就不受默认应用过滤。
        if (out.size <= 1) {
            val pkgs = try { pm.getInstalledPackages(0) } catch (_: Throwable) { emptyList() }
            for (p in pkgs) {
                val pkg = p.packageName ?: continue
                if (pkg == ctx.packageName || seen.contains(pkg)) continue
                for (i in listOf(
                    Intent(Intent.ACTION_VIEW, uri).setPackage(pkg),
                    Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(pkg)
                )) {
                    try { consume(pm.queryIntentActivities(i, 0)) } catch (_: Throwable) {}
                }
            }
        }
    } catch (_: Throwable) {}
    return out
}

/** 应用清单缓存：这个查询要遍历安装包，挺慢；几秒内重复点不该再等一次 */
private object OpenTargetCache {
    @Volatile var at = 0L
    @Volatile var url = ""
    @Volatile var list: List<OpenTarget> = emptyList()
}

private fun cachedOpenTargets(ctx: Context, url: String): List<OpenTarget> {
    val now = System.currentTimeMillis()
    val cached = OpenTargetCache.list
    if (cached.isNotEmpty() && OpenTargetCache.url == url && now - OpenTargetCache.at < 5 * 60_000L) return cached
    val fresh = queryOpenTargets(ctx, url)
    if (fresh.isNotEmpty()) {
        OpenTargetCache.list = fresh
        OpenTargetCache.url = url
        OpenTargetCache.at = now
    }
    return fresh
}

/** 网页想唤起外部应用时先挂在界面上，等用户明确点“允许打开” */
private data class PendingLaunch(
    val raw: String,
    val intent: Intent,
    val appLabel: String?,
    val icon: android.graphics.Bitmap?,
    val chooser: Boolean,
    val fallbackUrl: String?,
    val sourceLabel: String,
    val kind: String
)

// 这些包是系统设置、安装器、权限控制器等敏感入口，网页不能直接借 intent 把用户带过去
private val DANGEROUS_LAUNCH_PACKAGES = setOf(
    "android",
    "com.android.settings",
    "com.android.systemui",
    "com.android.packageinstaller",
    "com.google.android.packageinstaller",
    "com.android.permissioncontroller",
    "com.google.android.permissioncontroller",
    "com.android.intentresolver",
    "com.google.android.intentresolver"
)

private fun drawableToBitmap(d: android.graphics.drawable.Drawable?): android.graphics.Bitmap? {
    if (d == null) return null
    return try {
        val w = if (d.intrinsicWidth > 0) d.intrinsicWidth else 96
        val h = if (d.intrinsicHeight > 0) d.intrinsicHeight else 96
        val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val cv = android.graphics.Canvas(bmp)
        d.setBounds(0, 0, w, h)
        d.draw(cv)
        bmp
    } catch (_: Throwable) { null }
}

private fun packageLabelIcon(ctx: Context, pkg: String): Pair<String?, android.graphics.Bitmap?> {
    return try {
        val pm = ctx.packageManager
        val ai = pm.getApplicationInfo(pkg, 0)
        Pair(pm.getApplicationLabel(ai)?.toString(), drawableToBitmap(ai.loadIcon(pm)))
    } catch (_: Throwable) { Pair(null, null) }
}

/**
 * 把 intent: / android-app: / 自定义协议解析成一个待确认的启动请求。
 * 只允许 VIEW 类浏览跳转；不允许 file/content、URI 授权 flag、选择器、剪贴板，
 * 也不允许借网页把用户带到系统设置/安装器/权限控制器。
 */
private fun buildPendingLaunch(ctx: Context, sourceUrl: String?, raw: String): PendingLaunch? {
    val uri = try { Uri.parse(raw) } catch (_: Throwable) { return null }
    val scheme = uri.scheme?.lowercase().orEmpty()
    if (scheme.isBlank()) return null
    var intent: Intent? = null
    var fallback: String? = null
    var kind = "app"
    when (scheme) {
        "tel" -> { intent = Intent(Intent.ACTION_DIAL, uri); kind = "tel" }
        "mailto" -> { intent = Intent(Intent.ACTION_SENDTO, uri); kind = "mailto" }
        "sms", "smsto", "mms", "mmsto" -> { intent = Intent(Intent.ACTION_SENDTO, uri); kind = "sms" }
        "market" -> { intent = Intent(Intent.ACTION_VIEW, uri); kind = "market" }
        "intent" -> {
            val i = try { Intent.parseUri(raw, Intent.URI_INTENT_SCHEME) } catch (_: Throwable) { return null }
            // 网页只能发起“查看”类跳转；发短信/删除/授权等动作一律不接。
            // 有些 OAuth 回调的 intent:// 不写 action，补成 VIEW 才能定位目标 App。
            if (i.action != null && i.action != Intent.ACTION_VIEW) return null
            if (i.action == null) i.action = Intent.ACTION_VIEW
            fallback = try { i.getStringExtra("browser_fallback_url") } catch (_: Throwable) { null }
            intent = i
        }
        "android-app" -> {
            val i = try { Intent.parseUri(raw, Intent.URI_ANDROID_APP_SCHEME) } catch (_: Throwable) { null }
            if (i != null) {
                if (i.action == null) i.action = Intent.ACTION_VIEW
                intent = i
            } else {
                val pkg = uri.host ?: return null
                intent = try { ctx.packageManager.getLaunchIntentForPackage(pkg) } catch (_: Throwable) { null }
                    ?: Intent(Intent.ACTION_VIEW, uri).setPackage(pkg)
            }
        }
        else -> { intent = Intent(Intent.ACTION_VIEW, uri) }
    }
    var i = intent ?: return null
    // intent: 解析后动作必须仍是 VIEW（有的链接会塞 S.action 之类的参数）
    if (i.action != null && i.action != Intent.ACTION_VIEW &&
        (scheme == "intent" || scheme == "android-app")
    ) return null
    if (i.selector != null || i.clipData != null) return null
    val dataScheme = i.data?.scheme?.lowercase().orEmpty()
    if (dataScheme == "file" || dataScheme == "content") return null
    // 网页不能借 Intent 顺手拿到本地 content:// 的读写授权
    i.flags = i.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION).inv()
    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val explicitPkg = i.`package` ?: i.component?.packageName
    if (explicitPkg != null &&
        (explicitPkg == ctx.packageName || explicitPkg in DANGEROUS_LAUNCH_PACKAGES)
    ) return null
    val pm = ctx.packageManager
    val targets = try {
        pm.queryIntentActivities(i, 0).filter { ri ->
            val p = ri.activityInfo?.packageName
            p != null && p != ctx.packageName && p !in DANGEROUS_LAUNCH_PACKAGES
        }
    } catch (_: Throwable) { emptyList() }
    val first = targets.firstOrNull()
    var pkg = first?.activityInfo?.packageName ?: explicitPkg
    var label: String? = null
    var icon: android.graphics.Bitmap? = null
    if (first != null) {
        label = try { first.loadLabel(pm)?.toString() } catch (_: Throwable) { null }
        icon = try { drawableToBitmap(first.loadIcon(pm)) } catch (_: Throwable) { null }
    }
    if (label == null && pkg != null) {
        val (l, ic) = packageLabelIcon(ctx, pkg)
        label = l
        icon = icon ?: ic
    }
    val sourceLabel = try {
        val su = Uri.parse(sourceUrl ?: "")
        when {
            su.scheme == "file" || su.scheme == "content" -> "本地网页"
            !su.host.isNullOrBlank() -> su.host
            else -> "这个网页"
        }
    } catch (_: Throwable) { "这个网页" }
    if (fallback != null && !(fallback.startsWith("http://") || fallback.startsWith("https://"))) {
        fallback = null
    }
    return PendingLaunch(
        raw = raw,
        intent = i,
        appLabel = label,
        icon = icon,
        chooser = targets.size > 1,
        fallbackUrl = fallback,
        sourceLabel = sourceLabel ?: "这个网页",
        kind = kind
    )
}

/**
 * OAuth / 网页授权登录的回调识别。
 *
 * 正常网页链接不应被当成回调；这里只在 URL 带 code/state/error 这类
 * 授权结果参数，或者 host/path 明确是 oauth/callback 时才认。
 */
private fun isOAuthReturn(raw: String): Boolean {
    val uri = try { Uri.parse(raw) } catch (_: Throwable) { return false }
    val scheme = uri.scheme?.lowercase().orEmpty()
    // javascript:/data:/blob:/about: 都是 opaque URI，getQueryParameter 会抛
    // UnsupportedOperationException；本地预览页会放行这些 scheme，不先短路就会崩掉整个应用（BUG-01）
    if (!uri.isHierarchical) return false
    // 必须按参数名精确匹配：旧实现用 query.contains("code=")，
    // discount_code=、promocode= 这类普通参数也会被当成授权码，任意网页可静默拉起应用。
    // 再包一层 runCatching：畸形 URI 在个别 ROM 上仍可能从 getQueryParameter 抛出
    val hasCode = runCatching {
        !uri.getQueryParameter("code").isNullOrBlank() ||
            !uri.getQueryParameter("authorization_code").isNullOrBlank()
    }.getOrDefault(false)
    val hasState = runCatching { !uri.getQueryParameter("state").isNullOrBlank() }.getOrDefault(false)
    val hasError = runCatching {
        !uri.getQueryParameter("error").isNullOrBlank() ||
            !uri.getQueryParameter("error_description").isNullOrBlank()
    }.getOrDefault(false)
    val looksLikeCallback = try {
        val host = uri.host.orEmpty().lowercase()
        val path = uri.path.orEmpty().lowercase()
        host.contains("oauth") || host.contains("auth") ||
            path.contains("oauth") || path.contains("callback") ||
            path.contains("authorize") || path.contains("auth")
    } catch (_: Throwable) { false }
    if (scheme == "http" || scheme == "https") {
        // 通用链接回调必须带 state：只凭 ?code= / ?error= 就自动交回 App，
        // 任何普通网页都能构造这种链接把授权结果钓走。少数不带 state 的服务
        // 仍然可以在网页里手动点“在 App 中打开”，不会因此丢功能。
        return (hasCode || hasError) && hasState
    }
    if (scheme.isBlank() || scheme == "about" || scheme == "data" || scheme == "javascript" || scheme == "blob") {
        return false
    }
    // 自定义 scheme 也必须有 code/error + state，并且 host/path 像授权回调；
    // 不再接受「只要带 state」或裸 code 的深链，避免支付/系统 scheme 被静默拉起。
    return (hasCode || hasError) && hasState && looksLikeCallback
}

private fun defaultBrowserPackage(ctx: Context): String? {
    return try {
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/"))
        ctx.packageManager.resolveActivity(probe, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName
    } catch (_: Throwable) { null }
}

private fun looksLikeBrowserPackage(pkg: String, defaultBrowser: String?): Boolean {
    if (defaultBrowser != null && pkg == defaultBrowser) return true
    val lower = pkg.lowercase()
    val hints = listOf(
        "chrome", "firefox", "microsoft.emmx", "edge", "opera", "brave",
        "samsung.android.app.sbrowser", "android.browser", "mark.via",
        "quark", "ucmobile", "uc.browser", "tencent.mtt", "baidu.searchbox",
        "browser", "webview"
    )
    return hints.any { lower.contains(it) }
}

@SuppressLint("JavascriptInterface")
@Composable
fun WebViewerScreen(
    nav: NavStack,
    path: String,
    startUrl: String? = null,
    entryKeyOverride: String? = null,
    sourcePath: String? = null
) {
    val isUrl = startUrl != null
    val ctx = androidx.compose.ui.platform.LocalContext.current
    SystemBars(dark = true, barColor = 0xFF1D212B.toInt())
    val file = remember(path) { File(path) }
    // 预览页是缓存 HTML，真正要保存的源码是 sourcePath（如 .eml / .srt / .ics）。
    // 只有原文件本身是文本时才允许“编辑网页源码”，二进制源文件就隐藏这个入口，绝不改缓存。
    val editFile = remember(path, sourcePath) {
        val src = sourcePath?.let { File(it) }
        when {
            src == null -> file
            src.exists() && src.isFile && runCatching {
                com.rogan.cloudmail.data.TypeDetect.looksText(src)
            }.getOrDefault(false) -> src
            else -> null
        }
    }
    var progress by remember { mutableStateOf(0) }
    var webRef by remember { mutableStateOf<WebView?>(null) }
    var title by remember(path, sourcePath) { mutableStateOf(sourcePath?.let { File(it).name } ?: file.name) }
    var toast by remember { mutableStateOf<String?>(null) }
    var dlHint by remember { mutableStateOf<String?>(null) }
    var engineDlg by remember { mutableStateOf(false) }
    // 网页里「上传/选择文件」：把系统选择器接上，选完把结果交回网页（真实上传）
    var fileCb by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    var showDownloads by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var showUa by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    var showClearCookie by remember { mutableStateOf(false) }

    // —— 网页整页翻译（3.9.41）：把页面文本节点取出来、逐段翻好再写回，
    //    原文保存在每个节点上，随时「还原网页原文」，不破坏页面结构/图片/链接 ——
    var trPageOn by remember { mutableStateOf(false) }
    var trPageBusy by remember { mutableStateOf(false) }
    var trPageTarget by remember { mutableStateOf(com.rogan.cloudmail.data.Translate.defaultTarget()) }
    var pickPageLang by remember { mutableStateOf(false) }
    // 用户在这个站点手动点过「还原原文」，就不再自动翻译它（尊重手动选择）
    var trAutoOffHost by remember { mutableStateOf("") }
    // 翻译到一半用户换站点/重新加载：这次加载不再自动翻译，也不继续翻上一轮的页面（只跳过这一次）
    var trAutoOffOnce by remember { mutableStateOf(false) }
    val trScope = rememberCoroutineScope()

    fun trRestorePage(silent: Boolean = false) {
        runCatching {
            webRef?.evaluateJavascript(
                "(function(){var n=window.__yyTrReg||[];var c=0;for(var i=0;i<n.length;i++){" +
                    "if(n[i]&&n[i].__yyTrOrig!==undefined){n[i].nodeValue=n[i].__yyTrOrig;c++;}}" +
                    "window.__yyTrReg=[];return c;})()", null
            )
        }
        trPageOn = false
        if (!silent) {
            toast = "已还原网页原文"
            runCatching { trAutoOffHost = android.net.Uri.parse(webRef?.url.orEmpty()).host ?: "" }
        }
    }

    // 只收集「还没翻过」的文本节点：滚动/翻页/懒加载新出来的内容下一轮自动补上，
    // 不会重复翻同一段，也不会因为一次没抓全就永远漏掉
    fun trCollectJs(limit: Int) = "(function(){var reg=window.__yyTrReg||(window.__yyTrReg=[]);var out=[];" +
        "var w=document.createTreeWalker(document.body||document.documentElement,NodeFilter.SHOW_TEXT,{acceptNode:function(n){" +
        "if(!n.nodeValue||!n.nodeValue.trim())return NodeFilter.FILTER_REJECT;" +
        "if(n.__yyTrOrig!==undefined)return NodeFilter.FILTER_REJECT;" +
        "var p=n.parentNode;if(!p)return NodeFilter.FILTER_REJECT;var t=p.nodeName;" +
        "if(t==='SCRIPT'||t==='STYLE'||t==='NOSCRIPT'||t==='TEXTAREA'||t==='INPUT'||t==='CODE'||t==='PRE')return NodeFilter.FILTER_REJECT;" +
        "if(p.isContentEditable)return NodeFilter.FILTER_REJECT;return NodeFilter.FILTER_ACCEPT;}},false);" +
        "var n;while((n=w.nextNode())&&out.length<$limit){" +
        "if(n.__yyTrId===undefined){n.__yyTrId=reg.length;reg.push(n);}" +
        "out.push({i:n.__yyTrId,t:n.nodeValue});}return JSON.stringify(out);})()"

    fun trRunChunk(tgt: String, first: Boolean, limit: Int) {
        val v = webRef ?: return
        if (trPageBusy) return
        trPageBusy = true
        // 记下发起翻译时的页面身份：网络来回几秒，期间用户可能已经换页/刷新/点了还原原文。
        // 以前收尾无条件 trPageOn=true，会把新页面接着翻下去（内容未经同意发给翻译引擎）（BUG-06）
        val pageAtStart = v
        val urlAtStart = runCatching { v.url }.getOrNull()
        v.evaluateJavascript(trCollectJs(limit)) { raw ->
            val pairs = runCatching {
                val inner = org.json.JSONTokener(raw).nextValue() as String
                val arr = org.json.JSONArray(inner)
                val l = ArrayList<Pair<Int, String>>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    l.add(o.optInt("i") to o.optString("t"))
                }
                l
            }.getOrNull().orEmpty()
            if (pairs.isEmpty()) {
                trPageBusy = false
                if (first) toast = "这个页面没有可翻译的文字"
                return@evaluateJavascript
            }
            trScope.launch {
                val texts = pairs.map { it.second.trim() }
                val b = withContext(Dispatchers.IO) {
                    runCatching { com.rogan.cloudmail.data.Translate.translateBatch(texts, tgt) }
                }.getOrNull()
                withContext(Dispatchers.Main) {
                    // 页面已经换掉（webRef 换了实例、URL 变了）或翻译已被关掉：这一批结果作废，
                    // 绝不能把旧页面的译文往新页面上写，也不能把 trPageOn 翻回去
                    val stale = pageAtStart !== webRef ||
                        urlAtStart != runCatching { pageAtStart.url }.getOrNull()
                    if (stale || !trPageOn) {
                        trPageBusy = false
                        return@withContext
                    }
                    if (b == null) {
                        trPageBusy = false
                        if (first) toast = "网页翻译失败，点菜单里的「翻译此网页」再试一次"
                        return@withContext
                    }
                    val arr = org.json.JSONArray()
                    pairs.forEachIndexed { idx, pr ->
                        val orig = pr.second
                        val tr = b.items.getOrElse(idx) { orig }
                        // 纯数字/符号/空格不换，避免出现 &#160; 这类实体又被当成正文
                        val use = if (tr.isBlank() || !orig.any { it.isLetter() }) orig else tr.trim()
                        arr.put(org.json.JSONObject().put("i", pr.first).put("t", use))
                    }
                    runCatching {
                        v.evaluateJavascript(
                            "(function(o){var reg=window.__yyTrReg||[];var c=0;for(var k=0;k<o.length;k++){" +
                                "var it=o[k];var n=reg[it.i];if(!n)continue;" +
                                "if(n.__yyTrOrig===undefined)n.__yyTrOrig=n.nodeValue;n.nodeValue=it.t;c++;}return c;})(" +
                                arr.toString() + ")", null
                        )
                    }
                    trPageBusy = false
                    trPageOn = true
                    if (first) toast = "已翻译成" + com.rogan.cloudmail.data.Translate.langLabel(b.toCode.ifBlank { tgt }) +
                        "（" + com.rogan.cloudmail.data.Translate.engineShort(b.engine) + "）"
                }
            }
        }
    }

    fun trTranslatePage(tgt: String) {
        webRef ?: run { toast = "网页还没加载好，稍等一下再试"; return }
        trPageTarget = tgt
        if (trPageOn) trRestorePage(true)
        trPageOn = true   // 先立起来：后面的轮询会持续补翻滚动/翻页新出现的内容
        toast = "正在翻译网页…"
        trRunChunk(tgt, true, 220)
    }

    // 翻译开着的时候持续巡查：新滚出来的段落、下拉加载的更多内容自动补翻
    LaunchedEffect(trPageOn, webRef) {
        while (trPageOn) {
            kotlinx.coroutines.delay(1600L)
            if (!trPageOn) break
            if (!trPageBusy) trRunChunk(trPageTarget, false, 60)
        }
    }

    // 网页权限：系统权限先走系统弹窗，再由这里的网页权限弹窗决定给不给这个站点
    var webPermAsk by remember { mutableStateOf<WebPermAsk?>(null) }
    var pendingRuntime by remember { mutableStateOf<PendingRuntime?>(null) }
    var showWebPerms by remember { mutableStateOf(false) }
    var permUiTick by remember { mutableIntStateOf(0) }
    // 从系统设置/授权弹窗返回时权限可能刚被用户打开：这里主动刷新一次，
    // 否则弹窗会一直停在「系统还没授权，去系统设置开启」，必须关掉重开才更新
    val permLife = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(permLife) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) permUiTick++
        }
        permLife.lifecycle.addObserver(obs)
        onDispose { permLife.lifecycle.removeObserver(obs) }
    }
    // 离开页面把 Cookie 写盘：网页登录态（含 OAuth 授权）默认一直保留，只有卸载或手动清除才没
    androidx.compose.runtime.DisposableEffect(permLife) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                runCatching { CookieManager.getInstance().flush() }
            }
        }
        permLife.lifecycle.addObserver(obs)
        onDispose { permLife.lifecycle.removeObserver(obs) }
    }
    // 安全拦截状态：证书错误、外部应用跳转、被拦下的危险请求
    var sslBlock by remember { mutableStateOf<SslBlock?>(null) }
    val sslHandlers = remember { mutableListOf<SslErrorHandler>() }
    var pendingLaunch by remember { mutableStateOf<PendingLaunch?>(null) }
    var jsDialog by remember { mutableStateOf<JsDialogState?>(null) }
    var httpAuthAsk by remember { mutableStateOf<HttpAuthAsk?>(null) }
    var webError by remember { mutableStateOf<WebErrorInfo?>(null) }
    // 网页内最近一次真实点击：isTrusted=true 才算用户点的；
    // 自动 .click()/dispatchEvent 是 false，iframe/脚本直链根本没有 click。
    val gestureToken = remember { UUID.randomUUID().toString().replace("-", "") }
    val gestureAt = remember { java.util.concurrent.atomic.AtomicLong(0L) }
    val gestureTrusted = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    val gestureIntent = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    val gestureHref = remember { java.util.concurrent.atomic.AtomicReference("") }
    // 记录“点击发生的那一页”和“当前页”，跨页自动下载不能沿用上一页的点击
    val currentPageUrl = remember { java.util.concurrent.atomic.AtomicReference("") }
    val gesturePageUrl = remember { java.util.concurrent.atomic.AtomicReference("") }
    val gestureBridge = remember {
        WebGestureBridge(gestureToken) { trusted, intent, href ->
            gesturePageUrl.set(currentPageUrl.get())
            gestureHref.set(href ?: "")
            gestureAt.set(SystemClock.uptimeMillis())
            gestureTrusted.set(trusted)
            gestureIntent.set(intent)
        }
    }
    var pendingAutoDownload by remember { mutableStateOf<AutoDownloadAsk?>(null) }
    // 连续多个自动下载按顺序一个个问，最多排 8 个，避免恶意页面无限堆确认框
    var autoDownloadQueue by remember { mutableStateOf<List<AutoDownloadAsk>>(emptyList()) }
    // 用户刚取消过自动下载：短时间内网页再偷偷触发也不弹回来，避免像“关不掉”
    var autoDownloadMuteUntil by remember { mutableLongStateOf(0L) }
    // 网页通知：JS 兼容层把 Notification 请求转到这里，用户决定后再发系统通知
    var webNotifyAsk by remember { mutableStateOf<WebNotifyAskData?>(null) }
    var pendingNotifyAsk by remember { mutableStateOf<WebNotifyAskData?>(null) }
    var pendingNotifyMode by remember { mutableStateOf<String?>(null) }
    val notifyBridge = remember {
        WebNotifyBridge(ctx, { webRef }) { a -> webNotifyAsk = a }
    }
    var blockedCount by remember { mutableIntStateOf(0) }
    var blockedNote by remember { mutableStateOf<String?>(null) }
    // blob 下载的一次性令牌；只有 App 自己发起的下载流程才能写文件（可同时支持多个下载）
    val blobTokens = remember { java.util.concurrent.ConcurrentHashMap<String, Long>() }
    // 连续返回保护：网站反复拦截返回时，第三次强制退出
    var backGuardAt by remember { mutableLongStateOf(0L) }
    var backGuardUrl by remember { mutableStateOf<String?>(null) }
    var backGuardIndex by remember { mutableIntStateOf(-1) }
    var backGuardCount by remember { mutableIntStateOf(0) }
    var httpWarnedUrl by remember { mutableStateOf<String?>(null) }
    var openTargets by remember { mutableStateOf<List<OpenTarget>?>(null) }
    val pickScope = rememberCoroutineScope()
    var pickLoading by remember { mutableStateOf(false) }

    fun launchPending(p: PendingLaunch) {
        try {
            if (p.chooser) {
                ctx.startActivity(
                    Intent.createChooser(p.intent, "选择应用")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } else {
                ctx.startActivity(p.intent)
            }
            toast = p.appLabel?.let { "已打开「$it」" } ?: "已打开其他应用"
        } catch (_: Throwable) {
            val fb = p.fallbackUrl
            if (fb != null && (fb.startsWith("http://") || fb.startsWith("https://"))) {
                try {
                    webRef?.loadUrl(fb)
                    toast = "没有找到对应应用，已打开网页版"
                } catch (_: Throwable) {
                    toast = "没有应用能打开这个链接"
                }
            } else {
                toast = "没有应用能打开这个链接"
            }
        }
    }

    fun offerExternal(raw: String, source: String?): Boolean {
        val p = buildPendingLaunch(ctx, source, raw)
        if (p == null) {
            toast = "这个链接不是安全的浏览跳转，已拦截"
            return true
        }
        pendingLaunch = p
        return true
    }

    fun finishJsDialog(d: JsDialogState?, ok: Boolean, text: String) {
        if (d == null) return
        if (jsDialog?.id == d.id) jsDialog = null
        try {
            when (d.kind) {
                0 -> d.alert?.confirm()
                1 -> if (ok) d.alert?.confirm() else d.alert?.cancel()
                else -> if (ok) d.prompt?.confirm(text) else d.prompt?.cancel()
            }
        } catch (_: Throwable) {}
    }

    fun cancelJsDialog() {
        val d = jsDialog ?: return
        jsDialog = null
        try { d.alert?.cancel() } catch (_: Throwable) {}
        try { d.prompt?.cancel() } catch (_: Throwable) {}
    }

    fun cancelHttpAuth(showError: Boolean) {
        val a = httpAuthAsk ?: return
        httpAuthAsk = null
        try { a.handler.cancel() } catch (_: Throwable) {}
        if (showError) {
            try { webRef?.visibility = View.INVISIBLE } catch (_: Throwable) {}
            webError = WebErrorInfo(
                a.url,
                "这个网站需要登录",
                "网站要求输入用户名和密码，取消后无法继续访问。可以点“输入用户名密码”重新登录。",
                "HTTP 401 · Authentication Required",
                canViewContent = false,
                canLogin = true
            )
        }
    }

    fun submitHttpAuth(a: HttpAuthAsk, user: String, pass: String) {
        httpAuthAsk = null
        val w = webRef
        try {
            a.handler.proceed(user, pass)
            toast = "正在登录 ${a.host}…"
            // 认证成功后 WebView 不一定再走 onPageStarted（可能直接接着渲染同一个 401 页面），
            // 所以这里留一个兜底：没有新的登录请求、也没有新错误时，把页面恢复显示，避免一直黑着。
            try {
                w?.postDelayed({
                    if (httpAuthAsk == null && webError == null) {
                        try { w.visibility = View.VISIBLE } catch (_: Throwable) {}
                    }
                }, 1_200L)
            } catch (_: Throwable) {}
        } catch (_: Throwable) {
            try { a.handler.cancel() } catch (_: Throwable) {}
            try { webRef?.visibility = View.INVISIBLE } catch (_: Throwable) {}
            webError = WebErrorInfo(
                a.url,
                "登录没有完成",
                "用户名和密码没能交给网站，请重新加载后再试。",
                "HTTP_AUTH_ERROR",
                canLogin = true
            )
        }
    }
    fun cancelNotifyFlow() {
        val a = webNotifyAsk
        val p = pendingNotifyAsk
        webNotifyAsk = null
        pendingNotifyAsk = null
        pendingNotifyMode = null
        if (a != null) notifyBridge.complete(a.jsId, "denied")
        if (p != null && p.jsId != a?.jsId) notifyBridge.complete(p.jsId, "denied")
    }

    fun openNotifySettings() {
        try {
            ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
            })
        } catch (_: Throwable) {
            toast = "打不开系统通知设置，请到系统设置 → 应用 → 缘由 → 通知里开启"
        }
    }

    /** 网络错误面板上的“检查 Wi-Fi / 移动数据”入口；按问题类型跳到最相关的那一页 */
    fun openNetworkSettings(kind: String?) {
        val first = when (kind) {
            "wifi" -> Settings.ACTION_WIFI_SETTINGS
            "cell" -> Settings.ACTION_DATA_ROAMING_SETTINGS
            else -> Settings.ACTION_WIRELESS_SETTINGS
        }
        val actions = listOf(first, Settings.ACTION_WIRELESS_SETTINGS).distinct()
        for (a in actions) {
            try {
                ctx.startActivity(Intent(a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                toast = "已打开网络设置，网络恢复后回来点“重新加载”"
                return
            } catch (_: Throwable) {}
        }
        toast = "打不开网络设置，请到系统设置 → 网络和互联网里检查"
    }

    // 进页面就在后台先扫一遍，点的时候直接弹，不用等
    LaunchedEffect(Unit) {
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            try { cachedOpenTargets(ctx, "https://www.baidu.com") } catch (_: Throwable) {}
        }
    }
    var openUrlForPick by remember { mutableStateOf("") }
    // 网页渲染进程崩过一次就 +1，用 key() 整块重建，不让整个 APP 跟着一起死
    var renderTick by remember { mutableIntStateOf(0) }
    // 编辑保存原文件后（EML 改写、本地 HTML 直接编辑），当前预览不能还停在旧缓存上。
    // 监听全局文件版本：重建 EML 预览页后 reload；普通本地 HTML 直接 reload。
    var seenSourceVersion by remember { mutableIntStateOf(AppState.fileVersion) }
    LaunchedEffect(AppState.fileVersion) {
        if (AppState.fileVersion == seenSourceVersion) return@LaunchedEffect
        seenSourceVersion = AppState.fileVersion
        if (isUrl) return@LaunchedEffect
        val src = sourcePath?.let { File(it) } ?: file
        if (!src.exists()) return@LaunchedEffect
        if (sourcePath != null && com.rogan.cloudmail.data.MailView.supports(src.name)) {
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                try { com.rogan.cloudmail.data.MailView.refresh(ctx, src) } catch (_: Throwable) {}
            }
            try { webRef?.reload() } catch (_: Throwable) {}
        } else if (sourcePath == null && editFile != null) {
            try { webRef?.reload() } catch (_: Throwable) {}
        }
    }
    // 顶部的地址/搜索框：不用退回文件列表也能接着搜、接着开新网址
    val entryKey = remember(startUrl, path, entryKeyOverride) { entryKeyOverride ?: startUrl ?: path }
    var addr by remember { mutableStateOf(AppState.webLastUrl[entryKey] ?: startUrl ?: "") }
    val addrFocus = remember { FocusRequester() }
    // 页面实例被复用时（外部再次发来一个网址），startUrl 变了也要真的跳过去，
    // 不能只改参数不加载，否则会出现“提示正在打开网页但页面没变化”。
    var appliedStartUrl by remember { mutableStateOf(startUrl) }

    LaunchedEffect(startUrl) {
        val u = startUrl ?: return@LaunchedEffect
        if (u.isBlank() || u == appliedStartUrl) return@LaunchedEffect
        appliedStartUrl = u
        // 换地址了：旧的确认/错误/证书状态先清掉，再让 WebView 真正加载新地址
        pendingAutoDownload = null
        autoDownloadQueue = emptyList()
        gestureAt.set(0L)
        gestureTrusted.set(false)
        gestureIntent.set(false)
        gesturePageUrl.set("")
        gestureHref.set("")
        currentPageUrl.set(u)
        webError = null
        httpAuthAsk = null
        sslBlock = null
        addr = u
        try {
            webRef?.loadUrl(u)
        } catch (_: Throwable) {
            toast = "打不开这个网址"
        }
    }
    var addrEditing by remember { mutableStateOf(false) }
    var addrErr by remember { mutableStateOf<String?>(null) }
    val keyboard = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    // 输入法一收起，地址栏的“编辑会话”就结束；这样第二次返回一定会去上一页，
    // 不会卡在“第一次收键盘、第二次还只收键盘”的状态。
    LaunchedEffect(imeVisible) {
        // 输入法弹出/收起直接同步编辑态：收起后下一次返回不再只收键盘
        addrEditing = imeVisible
    }

    /** 错误页点“修改地址”时，真正把光标放到地址栏并拉起输入法，而不是只改一个状态 */
    fun focusAddressBar() {
        addrEditing = true
        addrErr = null
        try { addrFocus.requestFocus() } catch (_: Throwable) {}
        try { keyboard?.show() } catch (_: Throwable) {}
    }

    // ---------- 网站安全（真实证书验证，不是照网页自称）----------
    var secInfo by remember { mutableStateOf<SecResult?>(null) }
    var secLoading by remember { mutableStateOf(false) }
    var secToken by remember { mutableIntStateOf(0) }
    var secMixed by remember { mutableIntStateOf(0) }
    var sslBadHost by remember { mutableStateOf<String?>(null) }
    var sslBadText by remember { mutableStateOf<String?>(null) }
    var showSecInfo by remember { mutableStateOf(false) }
    val secScope = rememberCoroutineScope()

    /** 新页面刚开始：先把结论清成“验证中”，绝不让上一页的“安全”赖在这一页 */
    fun securityReset(url: String?) {
        secToken++
        secMixed = 0
        sslBadHost = null
        sslBadText = null
        val q = WebSecurity.quick(url)
        secInfo = q
        secLoading = q == null && !url.isNullOrBlank() && url.startsWith("https://", true)
    }

    /** 页面加载完：拿最终地址去做真实 TLS 握手，证书必须和这个域名对得上才算安全 */
    fun securityVerify(url: String?) {
        if (url.isNullOrBlank() || !url.startsWith("https://", true)) { secLoading = false; return }
        val token = ++secToken
        val target = url
        secLoading = true
        secScope.launch {
            val r = withContext(kotlinx.coroutines.Dispatchers.IO) {
                try { WebSecurity.probe(target) } catch (_: Throwable) { null }
            }
            if (token != secToken) return@launch
            secLoading = false
            val host = try { Uri.parse(target).host ?: "" } catch (_: Throwable) { "" }
            val bad = sslBadText?.takeIf { sslBadHost == host }
            secInfo = when {
                r == null -> SecResult(target, host, SecLevel.UNKNOWN, "无法验证", "证书验证没有完成，不能保证这个连接安全。")
                bad != null -> WebSecurity.withSslError(r, target, bad)
                else -> r
            }
        }
    }

    fun markSslBad(url: String?, text: String) {
        val host = try { Uri.parse(url ?: "")?.host ?: "" } catch (_: Throwable) { "" }
        sslBadHost = host
        sslBadText = text
        secToken++
        secInfo = SecResult(url ?: "", host, SecLevel.DANGER, "不安全 · 证书有问题", text)
        secLoading = true
        securityVerify(url)
    }

    /** 页面里有没被加密的 http 资源（图片/脚本等）：有就不能笼统说“安全” */
    fun scanMixed(v: WebView?) {
        try {
            v?.evaluateJavascript(
                "(function(){try{if(location.protocol!=='https:')return 0;var e=performance.getEntriesByType('resource')||[];" +
                    "var n=0;for(var i=0;i<e.length;i++){var u=e[i].name||'';if(u.indexOf('http:')===0)n++;}return n;}catch(x){return 0;}})()"
            ) { raw ->
                val n = raw?.trim()?.trim('"')?.toIntOrNull() ?: 0
                secMixed = n.coerceAtLeast(0)
            }
        } catch (_: Throwable) {}
    }

    fun denyWebAsk(ask: WebPermAsk) {
        try { ask.request?.deny() } catch (_: Throwable) {}
        try { ask.geo?.invoke(ask.geoOrigin ?: ask.origin, false, false) } catch (_: Throwable) {}
    }

    /** 只放行这次请求里、且属于 ask.keys 的资源；被设为拒绝的那一项不能跟着一起放行 */
    fun grantWebAsk(ask: WebPermAsk) {
        try {
            val req = ask.request
            if (req != null) {
                val grant = (req.resources ?: emptyArray()).filter { r ->
                    val k = WebPermissionStore.keyOf(r)
                    (k != null && k in ask.keys) || r == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
                }
                if (grant.isEmpty()) req.deny() else req.grant(grant.toTypedArray())
            } else {
                ask.geo?.invoke(ask.geoOrigin ?: ask.origin, true, false)
            }
        } catch (_: Throwable) {
            denyWebAsk(ask)
        }
    }

    var managerPermKeys by remember { mutableStateOf<Set<String>?>(null) }
    val managerPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val keys = managerPermKeys
        managerPermKeys = null
        if (keys != null) {
            toast = if (hasAppPermission(ctx, keys)) "系统权限已授予，网页这边允许才会真正生效"
            else "系统权限没有授予，网页这边即使允许也用不了"
        }
    }

    val notifyPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val a = pendingNotifyAsk
        val mode = pendingNotifyMode
        pendingNotifyAsk = null
        pendingNotifyMode = null
        if (a != null) {
            if (granted) {
                notifyBridge.allowOnce(a.origin)
                notifyBridge.complete(a.jsId, "granted")
                toast = "网页通知已开启"
            } else {
                // 用户对站点选了「始终允许」，但系统通知没给：保留站点选择，
                // 以后用户在系统设置里打开通知，这个站点就能直接发，不再重复问。
                if (mode == "allow" || mode == "system") {
                    WebPermissionStore.set(ctx, a.origin, WebPermissionStore.NOTIFY, WebPermissionStore.ALLOW)
                }
                notifyBridge.complete(a.jsId, "denied")
                toast = "系统通知权限没有授予，网页通知这次不能发"
            }
        }
    }

    fun finishNotifyChoice(a: WebNotifyAskData, mode: String) {
        webNotifyAsk = null
        when (mode) {
            "deny" -> {
                WebPermissionStore.set(ctx, a.origin, WebPermissionStore.NOTIFY, WebPermissionStore.DENY)
                notifyBridge.complete(a.jsId, "denied")
                toast = "已拒绝这个网页的通知"
            }
            else -> {
                if (mode == "allow" || mode == "system") {
                    WebPermissionStore.set(ctx, a.origin, WebPermissionStore.NOTIFY, WebPermissionStore.ALLOW)
                } else if (mode == "ask") {
                    WebPermissionStore.set(ctx, a.origin, WebPermissionStore.NOTIFY, WebPermissionStore.ASK)
                }
                if (WebNotify.systemAllowed(ctx)) {
                    notifyBridge.allowOnce(a.origin)
                    notifyBridge.complete(a.jsId, "granted")
                    toast = "网页通知已允许"
                    return
                }
                // Android 13+ 运行时权限还没给：先拉系统授权，回来再答复网页
                val needRuntime = Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(
                        ctx, Manifest.permission.POST_NOTIFICATIONS
                    ) != PackageManager.PERMISSION_GRANTED
                if (needRuntime) {
                    pendingNotifyAsk = a
                    pendingNotifyMode = mode
                    try {
                        notifyPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } catch (_: Throwable) {
                        pendingNotifyAsk = null
                        pendingNotifyMode = null
                        notifyBridge.complete(a.jsId, "denied")
                        toast = "系统通知权限弹窗打不开，请到系统设置里开启"
                    }
                } else {
                    // 通知被系统/通知渠道关掉了，运行时权限也救不了，只能去设置
                    openNotifySettings()
                    notifyBridge.complete(a.jsId, "denied")
                    toast = "系统通知被关闭，去设置里打开后再试"
                }
            }
        }
    }

    val webPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val p = pendingRuntime
        pendingRuntime = null
        if (p != null) {
            val stillPending = webPermAsk?.id == p.ask.id
            // 系统权限可能只授予了一部分（例如摄像头给了、麦克风没给）。
            // 以前这里用“整组是否全给”判断，会把已经给的那一项也一起拒绝。
            val granted = p.ask.keys.filter { hasAppPermission(ctx, setOf(it)) }.toSet()
            val missing = p.ask.keys - granted
            if (!stillPending || granted.isEmpty()) {
                // 页面已经切走 / 系统一项都没给：这个网页请求必须明确拒绝，不能悬着
                if (webPermAsk?.id == p.ask.id) webPermAsk = null
                denyWebAsk(p.ask)
                if (missing.isNotEmpty()) {
                    toast = "系统没有授予" + missing.joinToString("、") { webPermLabel(it) } + "，网页权限已拒绝"
                }
            } else {
                if (missing.isNotEmpty()) {
                    toast = "系统只授予了" + granted.joinToString("、") { webPermLabel(it) } +
                        "，" + missing.joinToString("、") { webPermLabel(it) } + "没有授予，本次只处理已授予的权限"
                }
                val ask2 = if (missing.isEmpty()) p.ask else p.ask.copy(keys = granted)
                if (ask2.autoGrant) {
                    // 这个网站之前已经「始终允许」，系统权限刚刚补上：直接放行，不再二次弹网页权限
                    grantWebAsk(ask2)
                    webPermAsk = null
                } else {
                    webPermAsk = ask2
                }
            }
        }
    }

    fun isLocalPage(): Boolean {
        val u = webRef?.url ?: return false
        return u.startsWith("file:") || u.startsWith("content:")
    }

    fun newBlobToken(): String {
        val now = SystemClock.uptimeMillis()
        val t = UUID.randomUUID().toString()
        // 数量很少；超过 64 个只淘汰最旧的几个，不能整体清空——
        // 已发给 fetch、还没被桥消费的 token 被清掉后，在途下载会静默消失（BUG-20）
        if (blobTokens.size >= 64) {
            blobTokens.entries.sortedBy { it.value }.take(blobTokens.size - 63)
                .forEach { blobTokens.remove(it.key) }
        }
        blobTokens[t] = now
        return t
    }

    fun consumeBlobToken(t: String?): Boolean {
        if (t.isNullOrBlank()) return false
        val at = blobTokens.remove(t) ?: return false
        return SystemClock.uptimeMillis() - at <= 300_000L
    }

    /** 只有“最近一次点击是用户真实点击、点在链接/按钮上，而且就在当前页”才算主动下载 */
    /** 最近是否发生过一次可信的页面内点击（OAuth 回调免确认的「用户手势」前提） */
 

    fun recentWebClick(downloadUrl: String): Boolean {
        val at = gestureAt.get()
        if (at <= 0L) return false
        if (SystemClock.uptimeMillis() - at > 5_000L) return false
        if (!gestureTrusted.get() || !gestureIntent.get()) return false
        val cur = currentPageUrl.get()
        val clickPage = gesturePageUrl.get()
        val clickHref = gestureHref.get()
        // 1) 用户就在当前页点的（按钮触发、同一页 script 下载）；
        // 2) 点中的 a 标签 href 正好就是这次下载地址（直链下载，即使 WebView 已跳到下载地址）。
        // 不走“当前页 == 下载地址”这种宽松判断，否则点普通链接后 meta refresh 自动下载会被误放行。
        return (cur.isNotBlank() && cur == clickPage) ||
            (clickHref.isNotBlank() && clickHref == downloadUrl)
    }

    fun sameAutoDownload(a: AutoDownloadAsk, b: AutoDownloadAsk): Boolean =
        a.url == b.url && a.name == b.name && a.mime == b.mime && a.host == b.host

    /** 当前自动下载处理完后，从队列里拿下一个继续问 */
    fun nextAutoDownload() {
        val next = autoDownloadQueue.firstOrNull() ?: return
        autoDownloadQueue = autoDownloadQueue.drop(1)
        pendingAutoDownload = next
    }

    /**
     * 用户点“取消”不是只取消眼前这一条：
     * 同一次网页爆发可能已经排了 2、3 条甚至更多相同的下载，逐条弹会让用户以为按钮失效。
     * 所以一次取消清空整批，并短暂静音自动下载；用户真正手点链接仍然直接下载。
     */
    fun cancelAllAutoDownloads() {
        val count = (if (pendingAutoDownload != null) 1 else 0) + autoDownloadQueue.size
        pendingAutoDownload = null
        autoDownloadQueue = emptyList()
        autoDownloadMuteUntil = SystemClock.uptimeMillis() + 2_000L
        toast = if (count > 1) "已取消这次网页的全部 $count 个自动下载" else "已取消自动下载"
    }

    /** 把点击监听注入当前页面；只装一次，页面重载后重新装 */
    fun injectGesture(v: WebView?) {
        val js = "(function(){var t=" + jsQuote(gestureToken) + ";" +
            "if(window.__lgGestureInstalled){return;}" +
            "window.__lgGestureInstalled=true;" +
            "document.addEventListener('click',function(e){" +
            "var it=false,hv='';try{var el=e.target;if(el&&el.closest){" +
            "var a=el.closest('a');if(a){hv=a.href||'';}" +
            "it=!!el.closest('a,button,input,label,[role=\"button\"]');}}catch(_){}" +
            "try{LuogenGesture.click(e.isTrusted?'1':'0',it?'1':'0',hv,t);}catch(_){}} ,true);" +
            "})()"
        try { v?.evaluateJavascript(js, null) } catch (_: Throwable) {}
    }

    /** 用户确认自动下载后，才真正把文件送进内置下载器 */
    fun startConfirmedDownload(p: AutoDownloadAsk) {
        val u = p.url
        when {
            u.startsWith("blob:") || u.startsWith("data:") -> {
                dlHint = "正在读取网页生成的文件…"
                val token = jsQuote(newBlobToken())
                val js = "(function(){var u=" + jsQuote(u) + ";" +
                    // 文件名/类型必须从下载确认框（浏览器回调里拿到的真实值）传进来：
                    // 以前 data: 分支全传空串，只能落成「网页下载_时间戳.bin」（BUG-12）
                    "var nm=" + jsQuote(p.name) + ",mt=" + jsQuote(p.mime) + ";" +
                    "if(u.indexOf('data:')===0){var p=u.split(',');" +
                    "if(u.indexOf(';base64,')>=0){AndroidBridge.saveBase64(" + token + ",nm,mt,p[1]||'');}" +
                    "else{try{AndroidBridge.saveTextData(" + token + ",nm,mt,decodeURIComponent(p.slice(1).join(',')))}catch(_){AndroidBridge.fail(" + token + ",'页面生成的文件读取失败')}}return;}" +
                    "fetch(u).then(function(r){return r.blob();}).then(function(b){" +
                    "var fr=new FileReader();fr.onload=function(){var d=fr.result;" +
                    // 桥方法签名是 (token,name,mime,b64) 四参：以前这里只传了三参，
                    // b64 落成 null，blob 下载 100% 报「下载失败：未知原因」（BUG-02）
                    "AndroidBridge.saveBase64(" + token + ",nm,''+b.type,d.substring(d.indexOf(',')+1));};" +
                    "fr.readAsDataURL(b);}).catch(function(e){AndroidBridge.fail(" + token + ",'页面生成的文件读取失败');});})()"
                try { webRef?.evaluateJavascript(js, null) } catch (_: Throwable) {
                    dlHint = "页面生成的文件读取失败"
                }
            }
            u.startsWith("http", true) -> {
                try {
                    // 用户明确要求：同一个链接也按每次点击各自下一条，不再因为
                    // 已有同 URL 的下载就拦截。并发下载的临时文件带 item.id，
                    // 最终文件由 unique() 自动加 (1)/(2)，不会互相覆盖。
                    DownloadHub.enqueue(
                        ctx, u, p.name, p.mime,
                        CookieManager.getInstance().getCookie(u),
                        webRef?.settings?.userAgentString ?: "",
                        // 带上当前页面地址：图床/网盘防盗链没有 Referer 会回 0 字节
                        referer = webRef?.url
                    )
                    showDownloads = true
                    dlHint = "已加入下载：${p.name}"
                } catch (e: Throwable) {
                    dlHint = "下载失败：${e.message ?: "未知原因"}"
                }
            }
            else -> dlHint = "这个下载链接不受支持：${u.take(40)}"
        }
    }

    fun cancelSslBlock() {
        sslHandlers.forEach { h -> try { h.cancel() } catch (_: Throwable) {} }
        sslHandlers.clear()
        sslBlock = null
    }

    fun noteBlocked(msg: String) {
        blockedCount++
        blockedNote = msg
        toast = msg
    }

    fun isLocalUrl(u: String?): Boolean =
        u != null && (u.startsWith("file:") || u.startsWith("content:"))

    /** 本地页面要打开文件访问；远程页面必须关掉，避免网页读本机文件 */
    fun applyFileAccessFor(u: String?, w: WebView? = webRef) {
        val local = isLocalUrl(u)
        try {
            w?.settings?.allowFileAccess = local
            w?.settings?.allowContentAccess = local
        } catch (_: Throwable) {}
    }

    fun loadUrlSafe(u: String, w: WebView? = webRef) {
        applyFileAccessFor(u, w)
        try { w?.loadUrl(u) } catch (_: Throwable) {}
    }

    /** 从 WebView 历史里找“上一条不是当前文档”的地址；只跳过同一文档的 #hash 记录 */
    fun previousHistoryUrl(w: WebView): String? {
        val list = w.copyBackForwardList()
        val idx = list.currentIndex
        if (idx <= 0) return null
        val cur = w.url ?: ""
        for (i in idx - 1 downTo 0) {
            val u = list.getItemAtIndex(i)?.url ?: continue
            if (u.isBlank() || u.startsWith("about:")) continue
            if (u == cur) continue
            // 同一文档的 hash 跳变不算“上一页”，防止强制返回又落回同一个陷阱
            if (u.substringBefore('#') == cur.substringBefore('#')) continue
            return u
        }
        return null
    }

    fun resetBackGuard() {
        backGuardAt = 0L
        backGuardUrl = null
        backGuardIndex = -1
        backGuardCount = 0
    }

    fun doBack() {
        val w = webRef
        if (w == null) { nav.pop(); return }
        val now = SystemClock.uptimeMillis()
        val list = w.copyBackForwardList()
        val curIndex = list.currentIndex
        // 上一次返回后，如果历史游标没有往前退，说明页面又把历史顶回来了
        val failed = backGuardAt > 0L && now - backGuardAt <= 8_000L &&
            backGuardIndex >= 0 && curIndex >= backGuardIndex
        backGuardCount = if (failed) backGuardCount + 1 else 1

        if (!w.canGoBack()) {
            resetBackGuard()
            nav.pop()
            return
        }

        if (backGuardCount >= 3) {
            // 第三次不再跟它耗：优先直接跳到上一条真实页面；没有就退回 App 首页
            val target = previousHistoryUrl(w)
            if (target != null) {
                try { w.stopLoading() } catch (_: Throwable) {}
                loadUrlSafe(target, w)
                resetBackGuard()
                toast = "网页反复阻止返回，已强制回到上一页"
                return
            }
            try { w.stopLoading(); w.loadUrl("about:blank") } catch (_: Throwable) {}
            resetBackGuard()
            toast = "网页反复阻止返回，已强制退出"
            nav.pop()
            return
        }
        if (backGuardCount == 2) toast = "网页在阻止返回，再按一次就强制回到上一页"

        val target = previousHistoryUrl(w)
        // 返回目标可能是本地 HTML；必须在 goBack 之前把文件访问打开，否则会报“网页无法打开”
        applyFileAccessFor(target ?: w.url, w)
        backGuardAt = now
        backGuardIndex = curIndex
        backGuardUrl = target
        try { w.goBack() } catch (_: Throwable) {}
    }

    fun finishWebAsk(
        ask: WebPermAsk,
        selected: Set<String>,
        remember: Boolean,
        allow: Boolean,
        persistMode: Int = if (allow) WebPermissionStore.ALLOW else WebPermissionStore.DENY
    ) {
        if (remember) {
            ask.keys.forEach { key ->
                WebPermissionStore.set(ctx, ask.origin, key,
                    if (allow && key in selected) persistMode else WebPermissionStore.DENY)
            }
        }
        if (!allow || selected.isEmpty()) {
            denyWebAsk(ask)
        } else {
            try {
                val req = ask.request
                if (req != null) {
                    val grant = (req.resources ?: emptyArray()).filter { r ->
                        val k = WebPermissionStore.keyOf(r)
                        (k != null && k in selected) || r == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
                    }
                    if (grant.isEmpty()) req.deny() else req.grant(grant.toTypedArray())
                } else {
                    ask.geo?.invoke(ask.geoOrigin ?: ask.origin, true, false)
                }
            } catch (_: Throwable) {
                denyWebAsk(ask)
            }
        }
        webPermAsk = null
    }

    fun askWebPermission(originRaw: String?, keys: Set<String>, request: PermissionRequest?, geo: GeolocationPermissions.Callback?) {
        val origin = WebPermissionStore.originOf(originRaw)
        // 同一时间只处理一个网页权限请求：上一个还没答复时，新的请求明确拒绝，避免把上一个请求弄丢
        if (webPermAsk != null || pendingRuntime != null) {
            try { request?.deny() } catch (_: Throwable) {}
            try { geo?.invoke(originRaw ?: origin, false, false) } catch (_: Throwable) {}
            toast = "正在处理上一个网页权限请求，请稍后再试"
            return
        }
        // 没有明确来源就不记权限，也不放行；否则会变成一个所有站点共用的空 origin 权限
        if (origin.isBlank()) {
            try { request?.deny() } catch (_: Throwable) {}
            try { geo?.invoke(originRaw ?: "", false, false) } catch (_: Throwable) {}
            return
        }
        // 先记录网站申请过什么，管理页能看到，即使其中某一项被拒绝
        WebPermissionStore.markSeen(ctx, origin, keys)
        val modes = keys.associateWith { WebPermissionStore.get(ctx, origin, it) }
        // 按单项处理：某网站把麦克风设成拒绝，不代表它的摄像头也必须一起拒绝。
        // 只有这次请求的所有权限都被拒绝时才整体拒绝；否则只对没被拒绝的权限走询问/允许。
        val denied = keys.filter { modes[it] == WebPermissionStore.DENY }.toSet()
        val usable = keys - denied
        if (usable.isEmpty()) {
            try { request?.deny() } catch (_: Throwable) {}
            try { geo?.invoke(originRaw ?: origin, false, false) } catch (_: Throwable) {}
            return
        }
        val allAllowed = usable.all { modes[it] == WebPermissionStore.ALLOW }
        val ask = WebPermAsk(System.currentTimeMillis(), origin, usable, request, geo, originRaw, allAllowed)
        if (allAllowed && hasAppPermission(ctx, usable)) {
            grantWebAsk(ask)
            return
        }
        webPermAsk = ask
        if (!hasAppPermission(ctx, usable)) {
            val need = appPermissionsFor(usable)
            pendingRuntime = PendingRuntime(ask, need)
            try { webPermLauncher.launch(need.toTypedArray()) } catch (_: Throwable) {
                pendingRuntime = null
                webPermAsk = null
                denyWebAsk(ask)
                toast = "系统权限弹窗打不开，已拒绝这个网页的请求"
            }
        }
    }

    fun cancelPendingWebPerm() {
        val ask = webPermAsk ?: return
        webPermAsk = null
        pendingRuntime = null
        denyWebAsk(ask)
    }

    fun openFromBar() {
        val q = addr.trim()
        if (q.isEmpty()) return
        val url = try {
            when (val r = SearchIntent.parse(q)) {
                is SearchIntent.Result.Url -> r.url
                is SearchIntent.Result.Search -> r.url
                null -> if (q.startsWith("http://", true) || q.startsWith("https://", true) ||
                    q.startsWith("file://", true)
                ) q else SearchIntent.buildUrl(SearchIntent.defaultEngine(), q)
            }
        } catch (_: Throwable) {
            if (q.startsWith("http")) q else "https://$q"
        }
        addrEditing = false
        addrErr = null
        addr = url
        try { keyboard?.hide() } catch (_: Throwable) {}
        AppState.webLastUrl[entryKey] = url
        webRef?.let { w ->
            try {
                applyFileAccessFor(url, w)
                w.loadUrl(url)
            } catch (t: Throwable) {
                addrErr = "打不开：${t.message ?: "地址有问题"}"
            }
        } ?: run { addrErr = "网页还没准备好，稍等一下再点" }
    }
    val pickLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        val cb = fileCb
        fileCb = null
        try {
            cb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res.resultCode, res.data))
        } catch (_: Throwable) {
            cb?.onReceiveValue(null)
        }
    }

    // 页面里点返回：优先退回上一页，退到头才离开这个页面；
    // 地址栏正在编辑时，第一下返回只收键盘，不要把页面或 App 一起退掉。
    // 有些网站用 popstate/reload 把返回吃掉，连续返回三次就强制回上一页或退出，不再被它困住。
    BackHandler(enabled = true) {
        if (addrEditing) {
            try { keyboard?.hide() } catch (_: Throwable) {}
            addrEditing = false
            return@BackHandler
        }
        doBack()
    }

    LaunchedEffect(toast) {
        val t = toast ?: return@LaunchedEffect
        kotlinx.coroutines.delay(2200)
        if (toast == t) toast = null
    }
    if (showClearCookie) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showClearCookie = false },
            title = { Text("清除网页登录状态？") },
            text = {
                Text("会退出所有网站的登录，包括从其它应用授权跳转进来的登录。已保存的密码不受影响。")
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    showClearCookie = false
                    runCatching {
                        val cm = CookieManager.getInstance()
                        cm.removeAllCookies { runCatching { cm.flush() } }
                    }
                    try { webRef?.reload() } catch (_: Throwable) {}
                    toast = "已清除网页登录状态"
                }) { Text("清除") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { showClearCookie = false }) { Text("取消") }
            }
        )
    }
    if (engineDlg) EngineSettingsDialog { engineDlg = false }
    if (pickPageLang) YyLangDialog(
        title = "把网页翻译成", selected = trPageTarget, allowAuto = false,
        onPick = { code -> pickPageLang = false; trTranslatePage(code) },
        onDismiss = { pickPageLang = false }
    )
    if (showDownloads) DownloadPanelDialog { showDownloads = false }
    if (showUa) UaSettingsDialog(
        onDismiss = { showUa = false },
        onChanged = { ua ->
            try {
                val desktop = com.rogan.cloudmail.data.WebUa.isDesktop()
                webRef?.settings?.apply {
                    userAgentString = ua
                    loadWithOverviewMode = !desktop
                    useWideViewPort = true
                    textZoom = 100
                    setSupportZoom(true)
                    builtInZoomControls = true
                    displayZoomControls = false
                }
                val cur = webRef?.url
                if (!cur.isNullOrBlank()) webRef?.loadUrl(cur) else webRef?.reload()
                addrErr = null
                toast = if (desktop) "已切到电脑版，可以左右拖动看完整页面" else "已切换浏览器标识"
            } catch (_: Throwable) {}
        }
    )
    openTargets?.let { list ->
        AlertDialog(
            onDismissRequest = { openTargets = null },
            confirmButton = {
                TextButton(onClick = { openTargets = null }) { Text("取消") }
            },
            title = { Text("用哪个应用打开") },
            text = {
                androidx.compose.foundation.lazy.LazyColumn(
                    modifier = Modifier.heightIn(max = 420.dp)
                ) {
                    items(list.size) { i ->
                        val t = list[i]
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                openTargets = null
                                try {
                                    val it2 = Intent(Intent.ACTION_VIEW, Uri.parse(openUrlForPick))
                                    it2.setClassName(t.pkg, t.cls)
                                    it2.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    ctx.startActivity(it2)
                                } catch (e: Throwable) {
                                    toast = "打不开：${e.message ?: t.label}"
                                }
                            }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (t.icon != null) {
                                Image(
                                    bitmap = t.icon.asImageBitmap(),
                                    contentDescription = null,
                                    modifier = Modifier.size(28.dp)
                                )
                            } else {
                                // 极少数 ROM 的 loadIcon 返回空；仍留出图标位，避免标题突然左移
                                Icon(Icons.Default.Android, null, tint = TextDim,
                                    modifier = Modifier.size(28.dp))
                            }
                            Spacer(Modifier.width(12.dp))
                            Text(t.label, fontSize = 14.sp, color = TextMain, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        )
    }
    if (showHistory) HistoryPanelDialog(
        onDismiss = { showHistory = false },
        onOpen = { u ->
            showHistory = false
            addrEditing = false
            addr = u
            try { keyboard?.hide() } catch (_: Throwable) {}
            webRef?.let { loadUrlSafe(u, it) }
        }
    )

    // 页面上有未加密资源时，即使主站证书没问题也不能说“安全”，降成“部分不安全”
    val shownSec = secInfo?.let { s ->
        if (s.level == SecLevel.SECURE && secMixed > 0)
            s.copy(level = SecLevel.WARN, title = "部分不安全", reason = "主站连接是加密的，但页面里还有 $secMixed 个未加密（http）的图片/脚本等资源，这部分可能被篡改。")
        else s
    }
    val chipLevel = if (secLoading) SecLevel.UNKNOWN else shownSec?.level ?: SecLevel.UNKNOWN

    if (showSecInfo) SiteSecurityDialog(
        sec = shownSec,
        loading = secLoading,
        mixed = secMixed,
        fallbackHost = try { Uri.parse(webRef?.url ?: addr).host ?: "" } catch (_: Throwable) { "" },
        blocked = blockedCount,
        blockedNote = blockedNote,
        localPage = isLocalPage(),
        onDismiss = { showSecInfo = false },
        onRecheck = {
            showSecInfo = true
            securityVerify(webRef?.url)
        }
    )

    sslBlock?.let { b ->
        AlertDialog(
            onDismissRequest = {
                cancelSslBlock(); toast = "已拦截不安全连接"
                try { webRef?.stopLoading() } catch (_: Throwable) {}
                try { webRef?.visibility = View.INVISIBLE } catch (_: Throwable) {}
                webError = WebErrorInfo(
                    b.url.ifBlank { webRef?.url ?: "" },
                    "安全连接失败",
                    "这个网站的证书有问题，已经取消连接。继续访问可能被窃听、篡改或被冒充。",
                    "SSL_ERROR · ${b.why}",
                    canViewContent = false
                )
            },
            shape = RoundedCornerShape(20.dp),
            title = { Text("这个网站证书有问题", fontSize = 16.sp, color = DangerRed) },
            text = {
                Column {
                    Text(b.why, fontSize = 12.5.sp, color = TextMain)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "目标：${b.url.take(300)}\n\n继续访问可能被同一网络里的人窃听、篡改，甚至冒充这个网站。建议返回，不要在这个页面输入密码、验证码或付款。",
                        fontSize = 11.5.sp, color = TextDim
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    cancelSslBlock(); toast = "已拦截不安全连接"
                    doBack()
                }) {
                    Text("返回安全页")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    val hs = sslHandlers.toList()
                    sslHandlers.clear()
                    sslBlock = null
                    try { webRef?.visibility = View.VISIBLE } catch (_: Throwable) {}
                    hs.forEach { h -> try { h.proceed() } catch (_: Throwable) {} }
                    toast = "你选择继续访问不安全网站，请勿输入密码或付款"
                }) { Text("仍要继续（不推荐）") }
            }
        )
    }

    jsDialog?.let { d ->
        var input by remember(d.id) { mutableStateOf(d.defaultValue) }
        AlertDialog(
            onDismissRequest = { finishJsDialog(d, d.kind == 0, input) },
            shape = RoundedCornerShape(20.dp),
            title = {
                Text(
                    when (d.kind) {
                        0 -> "网页提示"
                        1 -> "网页询问"
                        else -> "网页输入"
                    },
                    fontSize = 16.sp, color = TextMain
                )
            },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        d.message.ifBlank { "网页没有提供具体内容" },
                        fontSize = 13.sp, color = TextMain
                    )
                    if (d.kind == 2) {
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = input,
                            onValueChange = { input = it },
                            singleLine = false,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth(),
                            textStyle = TextStyle(fontSize = 13.sp, color = TextMain)
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { finishJsDialog(d, true, input) }) {
                    Text(if (d.kind == 0) "知道了" else "确定", color = BrandBlue)
                }
            },
            dismissButton = if (d.kind == 0) null else {
                {
                    TextButton(onClick = { finishJsDialog(d, false, input) }) {
                        Text("取消", color = TextDim)
                    }
                }
            }
        )
    }

    httpAuthAsk?.let { a ->
        var user by remember(a.id) { mutableStateOf("") }
        var pass by remember(a.id) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { cancelHttpAuth(true) },
            shape = RoundedCornerShape(20.dp),
            title = { Text("网站需要登录", fontSize = 16.sp, color = TextMain) },
            text = {
                Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        a.host.ifBlank { "这个网站" },
                        fontSize = 13.sp, color = BrandBlue, maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "网站要求输入用户名和密码（HTTP 401）。登录成功后才能继续访问。",
                        fontSize = 12.sp, color = TextDim
                    )
                    if (a.realm.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text("登录区域：${a.realm.take(120)}", fontSize = 10.5.sp, color = TextDim)
                    }
                    if (a.insecure) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "注意：当前是 HTTP 明文连接，用户名和密码可能被同一网络里的人看到。",
                            fontSize = 11.sp, color = DangerRed
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    OutlinedTextField(
                        value = user,
                        onValueChange = { user = it },
                        label = { Text("用户名") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Text, imeAction = ImeAction.Next
                        ),
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = TextStyle(fontSize = 13.sp, color = TextMain)
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = pass,
                        onValueChange = { pass = it },
                        label = { Text("密码") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password, imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(onDone = {
                            if (user.isNotBlank()) submitHttpAuth(a, user, pass)
                        }),
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = TextStyle(fontSize = 13.sp, color = TextMain)
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "密码只用于这次登录，不会保存到本地。",
                        fontSize = 10.5.sp, color = TextDim
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = user.isNotBlank(),
                    onClick = { submitHttpAuth(a, user, pass) }
                ) { Text("登录", color = BrandBlue) }
            },
            dismissButton = {
                TextButton(onClick = { cancelHttpAuth(true) }) {
                    Text("取消", color = TextDim)
                }
            }
        )
    }

    pendingLaunch?.let { p ->
        val title = when (p.kind) {
            "tel" -> "要拨打电话吗？"
            "mailto" -> "要发送邮件吗？"
            "sms" -> "要发送短信吗？"
            "market" -> "要打开应用商店吗？"
            else -> if (p.appLabel != null) "要用「${p.appLabel}」打开吗？" else "要打开其他应用吗？"
        }
        val action = when (p.kind) {
            "tel" -> "拨打"
            "mailto" -> "发邮件"
            "sms" -> "发短信"
            "market" -> "打开应用商店"
            else -> p.appLabel?.let { "打开「$it」" } ?: "允许打开"
        }
        AlertDialog(
            onDismissRequest = { pendingLaunch = null; toast = "已取消打开其他应用" },
            shape = RoundedCornerShape(20.dp),
            title = { Text(title, fontSize = 16.sp, color = TextMain) },
            text = {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (p.icon != null) {
                            Image(
                                bitmap = p.icon.asImageBitmap(),
                                contentDescription = null,
                                modifier = Modifier.size(36.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                p.appLabel?.let { "网页 ${p.sourceLabel} 想唤起「$it」" }
                                    ?: "网页 ${p.sourceLabel} 想唤起其他应用",
                                fontSize = 13.sp, color = TextMain
                            )
                            if (p.chooser) {
                                Text("有多个应用可以打开，确认后由系统让你选择。", fontSize = 10.5.sp, color = TextDim)
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "目标：${p.raw.take(320)}",
                        fontSize = 10.5.sp, color = TextDim
                    )
                    if (p.fallbackUrl != null) {
                        Spacer(Modifier.height(6.dp))
                        Text("如果没有安装对应应用，允许后会打开网页版。", fontSize = 10.5.sp, color = TextDim)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "只在你点“$action”后才跳转，不会自动打开；不认识的链接建议取消。",
                        fontSize = 11.sp, color = TextDim
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val launch = p
                    pendingLaunch = null
                    launchPending(launch)
                }) { Text(action) }
            },
            dismissButton = {
                TextButton(onClick = { pendingLaunch = null; toast = "已取消打开" }) { Text("取消") }
            }
        )
    }

    // 系统权限还没回来时先不显示网页权限窗，避免两个弹窗同时抢用户操作
    webPermAsk?.takeIf { pendingRuntime == null }?.let { ask ->
        WebPermissionDialog(
            ask = ask,
            onDecision = { selected, remember, allow, persistMode ->
                finishWebAsk(ask, selected, remember, allow, persistMode)
                permUiTick++
            },
            onDismiss = {
                // 点外面/返回：只拒绝这一次，不替用户记住
                finishWebAsk(ask, emptySet(), false, false, WebPermissionStore.DENY)
                permUiTick++
            }
        )
    }
    webNotifyAsk?.takeIf { pendingNotifyAsk == null }?.let { a ->
        WebNotifyPermissionDialog(
            ask = a,
            onPick = { mode -> finishNotifyChoice(a, mode) },
            onDismiss = {
                if (a.needsSystem) {
                    // 站点本身是「始终允许」，这里只是系统通知没开；
                    // 用户点取消不能反手把站点改成「拒绝」。
                    webNotifyAsk = null
                    notifyBridge.complete(a.jsId, "denied")
                } else {
                    finishNotifyChoice(a, "deny")
                }
            }
        )
    }
    if (showWebPerms) WebPermissionManagerDialog(
        origin = WebPermissionStore.originOf(webRef?.url ?: addr),
        tick = permUiTick,
        onNeedSystem = { keys ->
            managerPermKeys = keys
            try { managerPermLauncher.launch(appPermissionsFor(keys).toTypedArray()) }
            catch (_: Throwable) {
                managerPermKeys = null
                toast = "系统权限弹窗打不开，去系统设置里开"
            }
        },
        onRefresh = {
            showWebPerms = false
            try { webRef?.reload() } catch (_: Throwable) {}
            toast = "已刷新网页，新的权限规则现在生效"
        },
        onDismiss = { showWebPerms = false; permUiTick++ }
    )

    LaunchedEffect(dlHint) {
        val t = dlHint ?: return@LaunchedEffect
        kotlinx.coroutines.delay(3200)
        if (dlHint == t) dlHint = null
    }

    Scaffold(
        containerColor = BgDeep,
        topBar = {
            // 不再叠 statusBarsPadding：状态栏本身已经由系统按同色画好，再加一层留白就成了
            // 顶部一条空色带，看着像和下面断开的“白线”
            Column(Modifier.fillMaxWidth().background(SurfaceDark)) {
                Row(
                    Modifier.fillMaxWidth().height(38.dp)
                        .padding(horizontal = 2.dp, vertical = 0.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { doBack() }) {
                        Icon(Icons.Filled.ArrowBack, "返回", tint = TextMain)
                    }
                    Column(Modifier.weight(1f).padding(end = 4.dp)) {
                        if (isUrl) {
                            // 网址页：大标题就是当前网页标题（还没加载出来时显示域名）
                            val shown = title.ifBlank {
                                try { android.net.Uri.parse(addr).host ?: "网页" } catch (_: Throwable) { "网页" }
                            }
                            Text(
                                shown, fontSize = 15.5.sp, color = TextMain, maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                (webRef?.url ?: startUrl ?: "").let { u ->
                                    try { android.net.Uri.parse(u).host ?: "" } catch (_: Throwable) { "" }
                                }, fontSize = 10.sp, color = TextDim, maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        } else {
                            Text(
                                file.name, fontSize = 15.sp, color = TextMain, maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "本地 HTML", fontSize = 10.sp, color = TextDim, maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    IconButton(onClick = { showUa = true }) {
                        Icon(Icons.Filled.PhoneAndroid, "浏览器标识", tint = TextMain)
                    }
                    IconButton(onClick = { showDownloads = true }) {
                        Icon(Icons.Filled.Download, "下载记录", tint = TextMain)
                    }
                    IconButton(onClick = {
                        // 用当前地址重新请求，比 reload() 稳：大页面 / 视频页 reload 容易把渲染进程搞崩
                        val w = webRef
                        try {
                            if (w != null) {
                                val u = w.url
                                if (!u.isNullOrBlank() && u.startsWith("http")) w.loadUrl(u) else w.reload()
                            } else {
                                renderTick++
                            }
                        } catch (_: Throwable) {
                            renderTick++
                        }
                    }) {
                        Icon(Icons.Filled.Refresh, "刷新", tint = TextMain)
                    }
                    // 其余动作收进「更多」，把位置让给标题：网址页一眼能看清自己在哪个站
                    Box {
                        IconButton(onClick = { showMore = true }) {
                            Icon(Icons.Filled.MoreVert, "更多", tint = TextMain)
                        }
                        DropdownMenu(expanded = showMore, onDismissRequest = { showMore = false }) {
                            DropdownMenuItem(text = { Text("默认搜索") }, onClick = {
                                showMore = false; engineDlg = true
                            })
                            DropdownMenuItem(text = { Text("网站安全信息") }, onClick = {
                                showMore = false; showSecInfo = true
                            })
                            DropdownMenuItem(text = { Text("网页权限") }, onClick = {
                                showMore = false; showWebPerms = true
                            })
                            DropdownMenuItem(text = { Text("清除网页登录状态") }, onClick = {
                                showMore = false; showClearCookie = true
                            })
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        when {
                                            trPageBusy -> "正在翻译网页…"
                                            trPageOn -> "还原网页原文"
                                            else -> "翻译此网页"
                                        }
                                    )
                                },
                                onClick = {
                                    showMore = false
                                    when {
                                        trPageBusy -> {}
                                        trPageOn -> trRestorePage()
                                        else -> pickPageLang = true
                                    }
                                }
                            )
                            DropdownMenuItem(text = { Text("用其他应用打开") }, onClick = {
                                showMore = false
                                val live = webRef?.url
                                val url = when {
                                    live.isNullOrBlank() || live == "about:blank" -> startUrl
                                    live.startsWith("http", true) -> live
                                    else -> startUrl ?: live
                                }
                                if (isUrl || (url != null && url.startsWith("http"))) {
                                    // 先列清单让用户挑，不直接跳默认浏览器（有缓存就立刻弹）
                                    val target = url ?: ""
                                    val hit = OpenTargetCache.list
                                    val fresh = hit.isNotEmpty() && OpenTargetCache.url == target &&
                                        System.currentTimeMillis() - OpenTargetCache.at < 5 * 60_000L
                                    if (fresh) {
                                        openUrlForPick = target
                                        openTargets = hit
                                    } else {
                                        pickLoading = true
                                        toast = "正在查找能打开的应用…"
                                        pickScope.launch {
                                            val list = withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                try { cachedOpenTargets(ctx, target) } catch (_: Throwable) { emptyList() }
                                            }
                                            pickLoading = false
                                            if (list.isEmpty()) {
                                                // 包可见性/ROM 过滤可能让查询为空；系统选择器仍然能列出浏览器，
                                                // 不让用户被一句“没有应用”堵死。
                                                val fallback = Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply {
                                                    addCategory(Intent.CATEGORY_BROWSABLE)
                                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                }
                                                val opened = runCatching {
                                                    ctx.startActivity(Intent.createChooser(fallback, "用其他应用打开")
                                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                                    true
                                                }.getOrDefault(false)
                                                if (!opened) toast = "系统里没有能打开这个链接的应用"
                                            } else {
                                                openUrlForPick = target
                                                openTargets = list
                                            }
                                        }
                                    }
                                } else {
                                    val target = sourcePath ?: path
                                    val ok = try {
                                        FileOps.openWithOther(ctx, target, com.rogan.cloudmail.data.TypeDetect.mimeOf(File(target).name))
                                    } catch (_: Throwable) { false }
                                    toast = if (ok) null else "没有找到能打开这个文件的应用"
                                }
                            })
                            DropdownMenuItem(text = { Text("复制链接") }, onClick = {
                                showMore = false
                                val u = webRef?.url ?: if (isUrl) startUrl else ""
                                if (u.isNullOrBlank()) {
                                    toast = "现在还没有可复制的链接"
                                } else {
                                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("链接", u))
                                    toast = "链接已复制"
                                }
                            })
                            // 「看网页源码 / 编辑源码」暂时不提供：缘由这版没有 CodeView/TextView 的
                            // 渲染路由（NavStack.onOpenFile 是空实现、NavHost 里也没有对应页面），
                            // 点了只会收起菜单毫无反应，是死入口（BUG-09）。功能补上之前先隐藏，不做假实现。
                            if (!isUrl) DropdownMenuItem(text = { Text("分享这个文件") }, onClick = {
                                showMore = false
                                val share = sourcePath ?: path
                                FileOps.share(ctx, listOf(FileItem(path = share, name = File(share).name, mime = com.rogan.cloudmail.data.TypeDetect.mimeOf(File(share).name))))
                            })
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(start = 10.dp, end = 6.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val curWebUrl = webRef?.url ?: addr
                    val showChip = isUrl && (curWebUrl.startsWith("http://") || curWebUrl.startsWith("https://"))
                    if (showChip) {
                        SecurityChip(level = chipLevel, loading = secLoading) { showSecInfo = true }
                        Spacer(Modifier.width(4.dp))
                    }
                    Box(
                        Modifier.weight(1f)
                            .background(SurfaceDark2, RoundedCornerShape(50))
                            .padding(start = 14.dp, end = 4.dp, top = 7.dp, bottom = 7.dp)
                    ) {
                        if (addr.isEmpty()) {
                            Text("输入网址，或输入要搜的内容", fontSize = 12.5.sp, color = TextDim, maxLines = 1)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            BasicTextField(
                                value = addr,
                                onValueChange = { addr = it; addrEditing = true; addrErr = null },
                                singleLine = true,
                                textStyle = TextStyle(fontSize = 12.5.sp, color = TextMain),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                keyboardActions = KeyboardActions(onGo = {
                                    // 输入法回车 = 前往：不用再多点一下
                                    openFromBar()
                                    keyboard?.hide()
                                }),
                                modifier = Modifier
                                    .weight(1f)
                                    .focusRequester(addrFocus)
                                    .onFocusChanged { if (it.isFocused) addrEditing = true }
                            )
                            Icon(
                                Icons.Filled.History, "浏览历史",
                                tint = TextDim,
                                modifier = Modifier
                                    .size(26.dp)
                                    .clip(RoundedCornerShape(50))
                                    .clickable { showHistory = true }
                                    .padding(4.dp)
                            )
                        }
                    }
                    Text(
                        "前往",
                        fontSize = 13.sp,
                        color = BrandBlue,
                        modifier = Modifier
                            .clickable { openFromBar() }
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
                addrErr?.let { msg ->
                    Row(
                        Modifier.fillMaxWidth().padding(start = 14.dp, end = 10.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            msg, fontSize = 11.sp, color = DangerRed,
                            modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "重新加载", fontSize = 11.5.sp, color = BrandBlue,
                            modifier = Modifier.clickable {
                                addrErr = null
                                val cur = webRef?.url
                                try {
                                    if (!cur.isNullOrBlank()) webRef?.loadUrl(cur) else renderTick++
                                } catch (_: Throwable) { renderTick++ }
                            }.padding(6.dp)
                        )
                    }
                }
                if (progress in 1..99) {
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                        color = BrandBlue
                    )
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (!isUrl && !file.exists()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("这个网页文件已经不在了", color = TextDim)
                }
            } else {
                key(renderTick) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { c ->
                        MailWebView(c).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            val self = this
                            // 长按选中网页文字：系统浮条里多出「分享 / 搜索 / 写邮件」
                            onSelectionAction = { text, act ->
                                when (act) {
                                    MailWebView.SelAction.SEARCH -> {
                                        val u = com.rogan.cloudmail.data.SearchIntent.buildUrl(
                                            com.rogan.cloudmail.data.SearchIntent.defaultEngine(), text
                                        )
                                        addr = u
                                        self.loadUrl(u)
                                    }
                                    MailWebView.SelAction.COMPOSE -> runCatching { nav.compose(text) }
                                    MailWebView.SelAction.SHARE -> runCatching {
                                        val i = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(android.content.Intent.EXTRA_TEXT, text)
                                        }
                                        ctx.startActivity(
                                            android.content.Intent.createChooser(i, "分享文字")
                                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }
                                }
                            }
                            setBackgroundColor(0xFFFFFFFF.toInt())
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                databaseEnabled = true
                                // 默认不给文件访问；只有真正打开本地 HTML 的 onPageStarted 才临时打开
                                allowFileAccess = false
                                allowContentAccess = false
                                // 电脑版 UA：别把整页缩成一屏（缩了就字小还拖不动），保持原始宽度可以左右拖
                                loadWithOverviewMode = !com.rogan.cloudmail.data.WebUa.isDesktop()
                                useWideViewPort = true
                                setSupportZoom(true)
                                builtInZoomControls = true
                                displayZoomControls = false
                                cacheMode = WebSettings.LOAD_DEFAULT
                                // 系统安全浏览：遇到已知钓鱼/恶意软件站点直接拦
                                if (android.os.Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = true
                                // 别用 WebView 默认 UA（里面带 "; wv"），不少网站看到 wv 就直接拒绝/踢成错误页
                                userAgentString = WebUa.current()
                                defaultTextEncodingName = "UTF-8"
                                // 让网页里的视频/音乐能自己播，不要等用户再点一下（很多播放站点了没反应就是这个）
                                mediaPlaybackRequiresUserGesture = false
                                // 不允许网页不经过用户点击就自己弹窗；正常 window.open 仍可用
                                javaScriptCanOpenWindowsAutomatically = false
                                setGeolocationEnabled(true)
                                // 和 Chrome 一致：主动内容（脚本/框架）必须加密，被动内容（图片）允许但会标“部分不安全”。
                                // 以前是 ALWAYS_ALLOW，页面里混了 http 脚本也能跑，那种情况下再说“安全”就是骗人。
                                @Suppress("DEPRECATION")
                                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                // 本地网页只开文件访问用于渲染自己的资源；脚本读文件/跨源访问一律关闭
                                @Suppress("DEPRECATION")
                                allowFileAccessFromFileURLs = false
                                @Suppress("DEPRECATION")
                                allowUniversalAccessFromFileURLs = false
                            }
                            // OAuth/单点登录经常要在第三方站点之间传递登录态；
                            // 关闭第三方 Cookie 会让 GitHub、Google 等授权页一直回到未登录状态。
                            try { CookieManager.getInstance().setAcceptThirdPartyCookies(this, true) } catch (_: Throwable) {}
                            // 登录态默认保留：不清 Cookie，除非用户在这里主动清
                            try { CookieManager.getInstance().setAcceptCookie(true) } catch (_: Throwable) {}
                            webViewClient = object : WebViewClient() {
                                // 渲染进程崩了：默认行为是连 APP 一起杀掉（用户看到的就是“直接回到桌面”）。
                                // 这里接管，销毁这一个 WebView 再重建，APP 活着，页面自动重来。
                                override fun onRenderProcessGone(
                                    view: WebView?,
                                    detail: RenderProcessGoneDetail?
                                ): Boolean {
                                    cancelSslBlock()
                                    // 渲染进程被系统回收时，正在跑的翻译 JS 一起没了，回调不会再来（BUG-10）
                                    if (trPageBusy) trPageBusy = false
                                    if (trPageOn) trPageOn = false
                                    try { view?.destroy() } catch (_: Throwable) {}
                                    webRef = null
                                    toast = "网页渲染进程重启了一下，正在重新加载"
                                    renderTick++
                                    return true
                                }

                                override fun onPageStarted(v: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                    super.onPageStarted(v, url, favicon)
                                    // 换页后旧的文本节点已经销毁：网页翻译状态复位，避免菜单显示「还原原文」却还原不了。
                                    // 如果这一页本来正在翻译（用户切了链接/点了刷新/加载了新站点），
                                    // 就停止翻译、保持原文，并且这次加载不再自动翻（否则会在新页面上接着翻，体验很乱）
                                    if (trPageOn) { trPageOn = false; trAutoOffOnce = true }
                                    // 翻译进行到一半就换页/重载时，JS 回调永远回不来，trPageBusy 会一直是 true，
                                    // 之后再点「翻译网页」都被这道锁挡住，菜单显示「正在翻译网页…」永不结束（BUG-10）
                                    if (trPageBusy) trPageBusy = false
                                    // 本地 HTML / 本地文件要能读；远程页面必须关掉文件访问。
                                    // 这解决“本地文件 → 搜索 → 返回”时本地页被当成无法打开的问题。
                                    applyFileAccessFor(url, v)
                                    // 上一次返回真的到达目标页了：清掉连续返回计数。
                                    // 正常网页下一次返回重新计数；被弹回的页面不会命中这个地址。
                                    if (!url.isNullOrBlank() && url == backGuardUrl) resetBackGuard()
                                    // 换页了：上一页还没答复的权限请求必须立刻拒绝，不能带到新页面
                                    cancelPendingWebPerm()
                                    // 换页了，上一页的 alert/confirm/prompt 也必须结束，不能挂住页面
                                    cancelJsDialog()
                                    // 换页了，上一页的 HTTP 登录请求也要取消，不能把 handler 悬空
                                    cancelHttpAuth(false)
                                    // 换页了：上一页的自动下载确认作废，触摸时间也归零，
                                    // 这样“用户点了链接→新页面偷偷下载”不会被误当成手动下载。
                                    // 例外：如果新页面正是待确认的那个下载地址，保留确认框，
                                    // 避免 WebView 先回调 onPageStarted 再把刚弹出的确认框清掉。
                                    pendingAutoDownload?.let { p ->
                                        if (!url.isNullOrBlank() && url != p.url) {
                                            pendingAutoDownload = null
                                        }
                                    }
                                    // 跨页的排队项也作废，不能把上一页的自动下载带到新页面
                                    if (!url.isNullOrBlank()) autoDownloadQueue = emptyList()
                                    // 不在这里清点击记录：点击直链时 WebView 可能先报 onPageStarted 再报下载，
                                    // 清了就会把“用户手点”误判成自动下载。跨页判断改用 currentPageUrl/gesturePageUrl。
                                    currentPageUrl.set(url ?: "")
                                    // 换页了：上一页没答复的通知权限请求也要结束，并绑定新页面的来源
                                    cancelNotifyFlow()
                                    if (!url.isNullOrBlank()) {
                                        notifyBridge.bind(WebPermissionStore.originOf(url), url)
                                        notifyBridge.inject(v)
                                        injectGesture(v)
                                    }
                                    // 不在这里清空 blob token：换页时可能还有 fetch 正在读、桥还没消费的 token，
                                    // 一清就在途下载静默消失（BUG-20）。token 自带 5 分钟有效期 + LRU 上限，足够安全。
                                    if (!addrEditing && !url.isNullOrBlank() && !url.startsWith("about:")) addr = url
                                    // 换页/重试时把上一页的错误条清掉，别让「重新加载」一直挂着
                                    addrErr = null
                                    webError = null
                                    // 新页面开始加载时先藏住 WebView：系统默认错误页会先闪一下白底英文页，
                                    // 必须等 onPageCommitVisible / onPageFinished 确认没有错误后再显示自己的内容。
                                    try { v?.visibility = View.INVISIBLE } catch (_: Throwable) {}
                                    // 本地页面才允许 file:// 跨目录读；远程网页一律关掉，否则恶意网页能读全盘
                                    try {
                                        val local = url?.startsWith("file:") == true || url?.startsWith("content:") == true
                                        v?.settings?.allowFileAccess = local
                                        v?.settings?.allowContentAccess = local
                                        // 关键：本地 HTML 只允许渲染和加载自己的 css/js/图片，
                                        // 不允许页面脚本用 XHR/fetch 去读手机里任意文件，也不允许跨源访问。
                                        v?.settings?.allowFileAccessFromFileURLs = false
                                        v?.settings?.allowUniversalAccessFromFileURLs = false
                                    } catch (_: Throwable) {}
                                    // 换了另一个地址：上一页的证书告警不能继续挂着
                                    sslBlock?.let { b -> if (!url.isNullOrBlank() && url != b.url) cancelSslBlock() }
                                    // 换页第一件事：安全结论作废，防止上一页的“安全”标到这一页
                                    securityReset(url)
                                    if (!url.isNullOrBlank()) {
                                        if (url.startsWith("http")) AppState.webLastUrl[entryKey] = url
                                        try { BrowseHistory.record(ctx, url) } catch (_: Throwable) {}
                                    }
                                }

                                // 证书有问题默认不继续：先把请求挂住并弹窗说明，只有用户明确点“仍要继续”才放行。
                                // 以前直接 proceed 等于对中间人攻击开门，任何证书都能过。
                                override fun onReceivedSslError(
                                    v: WebView?,
                                    handler: SslErrorHandler?,
                                    error: android.net.http.SslError?
                                ) {
                                    val why = sslReasonText(error)
                                    val u = error?.url ?: v?.url
                                    markSslBad(u, why)
                                    // 先藏 WebView，避免证书错误时系统默认错误页先闪出来
                                    try { v?.visibility = View.INVISIBLE } catch (_: Throwable) {}
                                    if (handler != null && handler !in sslHandlers) sslHandlers.add(handler)
                                    if (sslBlock == null) {
                                        sslBlock = SslBlock(u ?: "", why)
                                        toast = "证书有问题，已拦截；确认风险后才能继续"
                                    }
                                }

                                override fun onReceivedHttpAuthRequest(
                                    view: WebView?,
                                    handler: android.webkit.HttpAuthHandler?,
                                    host: String?,
                                    realm: String?
                                ) {
                                    if (handler == null) return
                                    if (httpAuthAsk != null) {
                                        // 同一时间只处理一个登录框，后续挑战先取消，避免两个框互相覆盖
                                        try { handler.cancel() } catch (_: Throwable) {}
                                        toast = "正在处理上一个登录请求，请稍后再试"
                                        return
                                    }
                                    val u = view?.url ?: addr
                                    // 401 由 App 的账号密码面板接管；把可能同时出现的 401 错误卡片清掉，避免两层盖在一起
                                    webError = null
                                    try { view?.visibility = View.INVISIBLE } catch (_: Throwable) {}
                                    httpAuthAsk = HttpAuthAsk(
                                        SystemClock.uptimeMillis(),
                                        host?.takeIf { it.isNotBlank() }
                                            ?: (try { Uri.parse(u).host } catch (_: Throwable) { null }) ?: "",
                                        realm ?: "",
                                        u,
                                        u.startsWith("http://"),
                                        handler
                                    )
                                }

                                override fun onReceivedError(
                                    v: WebView?,
                                    request: android.webkit.WebResourceRequest?,
                                    error: android.webkit.WebResourceError?
                                ) {
                                    super.onReceivedError(v, request, error)
                                    if (request?.isForMainFrame == true) {
                                        // 主框架导航被我们自己取消（外链确认框、下载接管、data:/tel:/自定义协议拦截）
                                        // 时 Chromium 会回 ERROR_UNKNOWN + net::ERR_ABORTED。这不是网络错误，
                                        // 否则每点一次电话链接/直链下载都会叠一张「网页无法打开」并藏掉页面（BUG-05）
                                        if ((error?.description?.toString() ?: "").contains("ERR_ABORTED", true)) return
                                        val u = request.url?.toString()
                                        val code = error?.errorCode ?: WebViewClient.ERROR_UNKNOWN
                                        val desc = error?.description?.toString()
                                        // 主页面都没连上，安全结论只能是“无法验证”，不能留着“安全”
                                        secToken++
                                        secLoading = false
                                        secMixed = 0
                                        secInfo = SecResult(
                                            u ?: "", try { u?.let { Uri.parse(it).host } ?: "" } catch (_: Throwable) { "" },
                                            SecLevel.UNKNOWN, "无法验证", "页面没有加载成功，无法确认这个连接是否安全。"
                                        )
                                        if (u.isNullOrBlank()) {
                                            addrErr = "这个地址没打开：" + (desc ?: "网络不通")
                                        } else {
                                            addrErr = null
                                            // 先把 WebView 藏起来，再放我们的错误卡片：
                                            // 不让系统默认的白色错误页先闪一下。
                                            try { v?.visibility = View.INVISIBLE } catch (_: Throwable) {}
                                            webError = networkWebError(ctx, u, code, desc)
                                        }
                                    }
                                }

                                override fun onReceivedHttpError(
                                    v: WebView?,
                                    request: android.webkit.WebResourceRequest?,
                                    errorResponse: android.webkit.WebResourceResponse?
                                ) {
                                    super.onReceivedHttpError(v, request, errorResponse)
                                    if (request?.isForMainFrame != true) return
                                    val u = request.url?.toString() ?: return
                                    val code = errorResponse?.statusCode ?: return
                                    if (code < 400) return
                                    // 401/407 如果已经有账号密码面板，不要再叠一张 401 错误卡片
                                    if ((code == 401 || code == 407) && httpAuthAsk != null) return
                                    // 先藏 WebView，避免服务器错误页/系统错误页先闪出来
                                    try { v?.visibility = View.INVISIBLE } catch (_: Throwable) {}
                                    webError = httpWebError(u, code, errorResponse?.reasonPhrase)
                                }

                                override fun onPageCommitVisible(v: WebView?, url: String?) {
                                    super.onPageCommitVisible(v, url)
                                    // 页面已经有可显示内容；错误页/401/证书拦截时保持隐藏，交给 App 自己的面板
                                    if (webError == null && httpAuthAsk == null && sslBlock == null) {
                                        try { v?.visibility = View.VISIBLE } catch (_: Throwable) {}
                                    }
                                }

                                override fun onPageFinished(v: WebView?, url: String?) {
                                    super.onPageFinished(v, url)
                                    // 有些登录页（GitHub / Google 的授权中转页）不会回调 onPageCommitVisible，
                                    // 只靠 onPageStarted 里藏起来就会一直白屏。页面已经加载完成且没有错误时，
                                    // 这里必须兜底显示，否则用户看到的就是“空白一下就退回原 App”。
                                    if (webError == null && httpAuthAsk == null && sslBlock == null) {
                                        try { v?.visibility = android.view.View.VISIBLE } catch (_: Throwable) {}
                                    }
                                    applyFileAccessFor(url ?: v?.url, v)
                                    val pgTitle = v?.title
                                    if (!pgTitle.isNullOrBlank()) title = pgTitle
                                    // 文档开始注入没生效（老内核/缓存页）时，页面结束再补一次
                                    notifyBridge.inject(v)
                                    injectGesture(v)
                                    currentPageUrl.set(url ?: "")
                                    if (!addrEditing && !url.isNullOrBlank() && !url.startsWith("about:")) addr = url
                                    // 网页的 navigator.clipboard 在 WebView 里会被系统直接拒（就是你看到的那句“请开启剪贴板权限”）。
                                    // 装一个转发：网页以为复制成功了，实际写进系统剪贴板。
                                    // 用完再验一次：以最终地址（可能重定向过）为准，证书必须对得上这个域名
                                    securityVerify(v?.url ?: url)
                                    scanMixed(v)
                                    // HTTP 页面一旦出现密码框，明确警告：密码会明文传输，不是“看起来正常”就安全
                                    if (url?.startsWith("http://") == true && url != httpWarnedUrl) {
                                        try {
                                            v?.evaluateJavascript(
                                                "(function(){try{return document.querySelector('input[type=password]')?'1':'0';}catch(e){return '0';}})()"
                                            ) { raw ->
                                                if (raw?.contains("1") == true) {
                                                    httpWarnedUrl = url
                                                    toast = "警告：这个页面是 HTTP 明文传输，密码可能被同网络的人看到"
                                                }
                                            }
                                        } catch (_: Throwable) {}
                                    }
                                    // 所有网页都装剪贴板转发：网页里的“复制链接/复制代码”不再被 WebView 以
                                    // “请开启剪贴板权限”拒绝；只写纯文本，不读剪贴板。
                                    try {
                                        v?.evaluateJavascript(
                                            "(function(){try{" +
                                                "var w=function(t){try{return AndroidBridge.copyText(''+t)===true;}catch(e){return false;}};" +
                                                "if(navigator.clipboard){navigator.clipboard.writeText=function(t){return w(t)?Promise.resolve():Promise.reject(new Error('clipboard denied'));};" +
                                                "navigator.clipboard.write=function(it){try{var ps=[];it.forEach(function(c){ps.push(c.getType('text/plain').then(function(b){return b.text();}).then(function(t){if(!w(t))throw new Error('clipboard denied');}));});return Promise.all(ps);}catch(e){return Promise.reject(e);}};}" +
                                                // 同一文档可能被二次 onPageFinished（bfcache 返回）：没有守卫时
                                                // __oldExec 会被覆盖成 shim 自己，之后 execCommand 无限递归（BUG-15）
                                                "if(!window.__lgExecShimInstalled){window.__lgExecShimInstalled=1;" +
                                                "document.execCommand&&(window.__oldExec=document.execCommand);" +
                                                "document.execCommand=function(c){if(c==='copy'){var s='';try{s=window.getSelection().toString();}catch(e){}" +
                                                "if(s){return w(s);}}return window.__oldExec?window.__oldExec.apply(document,arguments):false;};}" +
                                                "}catch(e){}})()",
                                            null
                                        )
                                    } catch (_: Throwable) {}
                                    // 极少数内核没有回调 onPageCommitVisible 时兜底：确认没错误再显示
                                    if (webError == null && httpAuthAsk == null && sslBlock == null) {
                                        try { v?.visibility = View.VISIBLE } catch (_: Throwable) {}
                                    }
                                    // 网页自动翻译：外语页面一加载完就自动翻成默认译文语言（设置里可关；
                                    // 在这个站点手动还原过原文就不再自动翻，避免和用户对着干）
                                    val autoOn = com.rogan.cloudmail.data.Translate.webAuto()
                                    val hostNow = runCatching {
                                        android.net.Uri.parse(v?.url ?: url ?: "").host ?: ""
                                    }.getOrDefault("")
                                    val skipAutoThisLoad = trAutoOffOnce
                                    trAutoOffOnce = false
                                    if (autoOn && !skipAutoThisLoad && !trPageOn && hostNow.isNotBlank() && hostNow != trAutoOffHost) {
                                        try {
                                            v?.evaluateJavascript(
                                                "(function(){try{var t=(document.body&&document.body.innerText)||'';return t.substring(0,320);}catch(e){return '';}})()"
                                            ) { raw ->
                                                val sample = runCatching {
                                                    org.json.JSONTokener(raw).nextValue() as String
                                                }.getOrNull().orEmpty()
                                                if (sample.count { it.isLetter() } >= 25) {
                                                    val src = com.rogan.cloudmail.data.Translate.detect(sample)
                                                    val tgt = com.rogan.cloudmail.data.Translate.defaultTarget()
                                                    if (src.isNotBlank() && src.take(2) != tgt.take(2)) {
                                                        trTranslatePage(tgt)
                                                    }
                                                }
                                            }
                                        } catch (_: Throwable) {}
                                    }
                                }

                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: android.webkit.WebResourceRequest?
                                ): Boolean {
                                    val url = request?.url?.toString() ?: return false
                                    val scheme = try { Uri.parse(url).scheme?.lowercase() ?: "" } catch (_: Throwable) { "" }
                                    val mainFrame = request?.isForMainFrame != false
                                    // data:/javascript: 在主框架里等同于「页面自己换掉自己的内容」：
                                    // 恶意网页可以借此显示一个看着像登录框的假页面，或用 javascript: 执行脚本。
                                    // 以前主框架一并放行（BUG-31），现在只有本地预览页允许，其余直接拦。
                                    if (mainFrame && !isLocalPage() &&
                                        (scheme == "javascript" || scheme == "data" || scheme == "blob")) {
                                        noteBlocked("已拦截：远程网页试图跳转到 $scheme 地址")
                                        return true
                                    }
                                    // 网页内部协议：http/https/about/data/javascript/blob 留在本页
                                    if (scheme == "http" || scheme == "https" || scheme == "about" ||
                                        scheme == "data" || scheme == "javascript" || scheme == "blob"
                                    ) {
                                        // OAuth 的 https 通用链接回调：如果目标 App 能接这个链接，
                                        // 立刻交回 App；普通网页仍留在本页，不改变浏览行为。
                                        // 只有用户刚刚在页面里真实点过链接，才允许免确认交回原 App；
                                        // 恶意网页用 location=/meta refresh/302 自动跳到 ?code=1&state=1
                                        // 也能满足参数条件，以前会静默拉起任意 App（BUG-15）
                                        // OAuth 回调不再有「免确认」通道：以前点过页面任意位置后 10 秒内，
                                        // 构造出来的 ?code=&state= 就能静默拉起任意注册了该链接的 App（BUG-08）。
                                        // 现在一律先问一句「要用 XX 打开吗」，点允许才交回原应用（Chrome 对未验证 App Link 也是这样）
                                        if (mainFrame && isOAuthReturn(url)) {
                                            return offerExternal(url, view?.url ?: addr)
                                        }
                                        return false
                                    }
                                    // file/content 只允许本地预览页用；远程网页想跳本地文件直接拦掉
                                    if (scheme == "file" || scheme == "content") {
                                        if (isLocalPage()) return false
                                        noteBlocked("已拦截：远程网页试图打开本地文件")
                                        return true
                                    }
                                    // 子窗口/iframe 发起的应用跳转不弹，避免恶意页面在后台反复钓用户
                                    if (!mainFrame) return true
                                    // intent: / android-app: / tel: / mailto: / 淘宝等自定义协议：
                                    // 不直接拦，先展示要唤起哪个应用，用户点“允许打开”才真的跳。
                                    // 但 OAuth 回调（带 code/state/error）必须直接交回原 App，
                                    // 否则授权页会停在浏览器，GitHub 等 App 永远等不到登录结果。
                                    // 自定义 scheme 的 OAuth 深链同样走确认框，和普通深链同一套规则
                                    return offerExternal(url, view?.url ?: addr)
                                }
                            }
                            settings.setSupportMultipleWindows(true)
                            // 网页里的下载链接：http/https 交给系统下载器，blob:/data: 自己接住落盘
                            setDownloadListener { url, _, contentDisposition, mime, _ ->
                                val u = url ?: return@setDownloadListener
                                val supported = u.startsWith("blob:") || u.startsWith("data:") ||
                                    u.startsWith("http", true)
                                if (!supported) {
                                    dlHint = "这个下载链接不受支持：${u.take(40)}"
                                    return@setDownloadListener
                                }
                                val name = if (u.startsWith("blob:") || u.startsWith("data:")) {
                                    "网页生成的文件"
                                } else {
                                    android.webkit.URLUtil.guessFileName(u, contentDisposition, mime)
                                }
                                val pageHost = try {
                                    Uri.parse(webRef?.url ?: "").host.orEmpty()
                                } catch (_: Throwable) { "" }
                                val ask = AutoDownloadAsk(
                                    url = u,
                                    name = name.ifBlank { "下载文件" },
                                    mime = (mime ?: "").trim(),
                                    host = pageHost.ifBlank { "当前网页" }
                                )
                                // 网页一次动作可能把同一个下载回调多次：只保留一条，避免取消一次又弹一次
                                val duplicateAsk = pendingAutoDownload?.let { sameAutoDownload(it, ask) } == true ||
                                    autoDownloadQueue.any { sameAutoDownload(it, ask) }
                                if (duplicateAsk) {
                                    dlHint = "这个自动下载已经在等待确认，未重复弹出"
                                    return@setDownloadListener
                                }
                                // 只有网页内刚点过，才认为是你主动点的下载；否则先弹确认
                                if (recentWebClick(u)) {
                                    // 一次真实点击只授权一次下载；页面在同一次点击后
                                    // 再偷偷触发第二个下载，第二次开始仍然要确认。
                                    gestureAt.set(0L)
                                    gestureTrusted.set(false)
                                    gestureIntent.set(false)
                                    gestureHref.set("")
                                    startConfirmedDownload(ask)
                                } else if (SystemClock.uptimeMillis() < autoDownloadMuteUntil) {
                                    // 刚取消过整批自动下载：网页继续偷偷触发时先静音 2 秒，
                                    // 不让确认框立刻重新出现；用户自己点链接已经在上面直接下载。
                                    dlHint = "已取消自动下载，网页再次自动触发已忽略"
                                } else if (pendingAutoDownload != null) {
                                    if (autoDownloadQueue.size >= 8) {
                                        dlHint = "自动下载太多，后面的已忽略"
                                    } else {
                                        autoDownloadQueue = autoDownloadQueue + ask
                                        dlHint = "还有 ${autoDownloadQueue.size} 个自动下载排队，处理完当前确认框再问"
                                    }
                                } else {
                                    pendingAutoDownload = ask
                                    dlHint = null
                                }
                                return@setDownloadListener
                            }
                            addJavascriptInterface(gestureBridge, "LuogenGesture")
                            addJavascriptInterface(
                                BlobBridge(
                                    ctx,
                                    onDone = { msg -> dlHint = msg },
                                    onFile = { f, m -> DownloadHub.addLocalFile(ctx, f, m) },
                                    consumeToken = { t -> consumeBlobToken(t) },
                                    canCopy = {
                                        val at = gestureAt.get()
                                        // 除了「刚有可信点击」，还要求点击就发生在当前页：
                                        // 否则在 A 站点点一下，B 站点（或同页 iframe）可以借着这个
                                        // 手势令牌绕过「禁止复制」（BUG-51）
                                        val cur = currentPageUrl.get()
                                        at > 0L && SystemClock.uptimeMillis() - at < 6_000L &&
                                            gestureTrusted.get() && cur.isNotBlank() && cur == gesturePageUrl.get()
                                    }
                                ),
                                "AndroidBridge"
                            )
                            addJavascriptInterface(notifyBridge, "LuogenNotify")
                            webChromeClient = object : WebChromeClient() {
                                // 网页要摄像头/麦克风（扫码、语音、直播）就给它，不然点了没反应
                                override fun onPermissionRequest(request: PermissionRequest?) {
                                    if (request == null) return
                                    try {
                                        val resources = request.resources?.toSet() ?: emptySet()
                                        if (resources.isEmpty()) { request.deny(); return }
                                        // DRM（受保护媒体）不弹窗；其余未知资源一律拒绝，避免把没见过的能力直接放出去
                                        val unknown = resources.filter {
                                            it != PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID &&
                                                WebPermissionStore.keyOf(it) == null
                                        }
                                        if (unknown.isNotEmpty()) { request.deny(); return }
                                        val keys = resources.mapNotNull { WebPermissionStore.keyOf(it) }.toSet()
                                        if (keys.isEmpty()) { request.grant(resources.toTypedArray()); return }
                                        askWebPermission(request.origin?.toString(), keys, request, null)
                                    } catch (_: Throwable) {
                                        try { request.deny() } catch (_: Throwable) {}
                                    }
                                }

                                override fun onGeolocationPermissionsShowPrompt(
                                    origin: String?,
                                    callback: GeolocationPermissions.Callback?
                                ) {
                                    if (callback == null) return
                                    try {
                                        askWebPermission(origin, setOf(WebPermissionStore.LOCATION), null, callback)
                                    } catch (_: Throwable) {
                                        try { callback.invoke(origin, false, false) } catch (_: Throwable) {}
                                    }
                                }

                                // 网页 alert/confirm/prompt 统一走 App 自己的圆角弹窗，
                                // 不再让系统弹白色直角框；功能仍然是原来的确认/取消/输入
                                override fun onJsAlert(
                                    view: WebView?, url: String?, message: String?,
                                    result: android.webkit.JsResult?
                                ): Boolean {
                                    if (jsDialog != null) { result?.cancel(); return true }
                                    jsDialog = JsDialogState(
                                        SystemClock.uptimeMillis(), 0, message ?: "", "", result
                                    )
                                    return true
                                }

                                override fun onJsConfirm(
                                    view: WebView?, url: String?, message: String?,
                                    result: android.webkit.JsResult?
                                ): Boolean {
                                    if (jsDialog != null) { result?.cancel(); return true }
                                    jsDialog = JsDialogState(
                                        SystemClock.uptimeMillis(), 1, message ?: "", "", result
                                    )
                                    return true
                                }

                                override fun onJsPrompt(
                                    view: WebView?, url: String?, message: String?,
                                    defaultValue: String?, result: android.webkit.JsPromptResult?
                                ): Boolean {
                                    if (jsDialog != null) { result?.cancel(); return true }
                                    jsDialog = JsDialogState(
                                        SystemClock.uptimeMillis(), 2, message ?: "",
                                        defaultValue ?: "", prompt = result
                                    )
                                    return true
                                }

                                // 有些页面用 beforeunload 的“确定离开吗”把返回键卡住；浏览器不能被困死，直接放行
                                override fun onJsBeforeUnload(
                                    view: WebView?, url: String?, message: String?,
                                    result: android.webkit.JsResult?
                                ): Boolean {
                                    result?.confirm()
                                    return true
                                }

                                // 网页点「浏览 / 上传」时弹系统文件选择器；不实现这个回调，点了就完全没反应
                                override fun onShowFileChooser(
                                    webView: WebView?,
                                    cb: ValueCallback<Array<Uri>>?,
                                    params: FileChooserParams?
                                ): Boolean {
                                    fileCb?.onReceiveValue(null)
                                    fileCb = cb
                                    return try {
                                        val intent = params?.createIntent()
                                            ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                                                type = "*/*"
                                                addCategory(Intent.CATEGORY_OPENABLE)
                                            }
                                        pickLauncher.launch(intent)
                                        true
                                    } catch (_: Throwable) {
                                        // 不回调 null 的话网页的「上传」会永远卡在等待状态，
                                        // 用户只能杀进程（BUG-50）
                                        runCatching { cb?.onReceiveValue(null) }
                                        fileCb = null
                                        false
                                    }
                                }

                                override fun onProgressChanged(v: WebView?, newProgress: Int) {
                                    progress = newProgress
                                }

                                override fun onReceivedTitle(v: WebView?, t: String?) {
                                    if (!t.isNullOrBlank()) {
                                        title = t
                                        try { BrowseHistory.updateTitle(ctx, v?.url, t) } catch (_: Throwable) {}
                                    }
                                }

                                // target=_blank / window.open：不让它静默失联，拦下来在当前页打开
                                override fun onCreateWindow(
                                    view: WebView?,
                                    isDialog: Boolean,
                                    isUserGesture: Boolean,
                                    resultMsg: Message?
                                ): Boolean {
                                    // 没有用户点击的自动弹窗直接拒绝，避免网页自己开窗钓鱼
                                    if (!isUserGesture) {
                                        dlHint = "已拦截网页自动弹窗"
                                        return false
                                    }
                                    val temp = WebView(ctx)
                                    temp.webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(
                                            v: WebView?,
                                            request: WebResourceRequest?
                                        ): Boolean {
                                            val u = request?.url?.toString()
                                            if (u.isNullOrBlank()) {
                                                try { temp.destroy() } catch (_: Throwable) {}
                                                return true
                                            }
                                            val s = try { request?.url?.scheme?.lowercase() ?: "" } catch (_: Throwable) { "" }
                                            // 弹窗（window.open/target=_blank）以前把 data:/javascript: 直接 loadUrl 进来，
                                            // 绕过主框架的拦截规则，等于给远程页留了把脚本/钓鱼页塞进顶层的后门（BUG-06）
                                            if ((s == "javascript" || s == "data") && !isLocalPage()) {
                                                noteBlocked("已拦截：网页新窗口试图跳转到 $s 地址")
                                                runCatching { temp.destroy() }
                                                return true
                                            }
                                            when {
                                                s == "http" || s == "https" || s == "about" ||
                                                    s == "data" || s == "javascript" || s == "blob" -> {
                                                    if ((s == "http" || s == "https") && isOAuthReturn(u)) {
                                                        try { temp.destroy() } catch (_: Throwable) {}
                                                        offerExternal(u, view?.url ?: addr)
                                                        return true
                                                    }
                                                    try { view?.loadUrl(u) } catch (_: Throwable) {}
                                                }
                                                s == "file" || s == "content" -> {
                                                    if (isLocalPage()) {
                                                        try { view?.loadUrl(u) } catch (_: Throwable) {}
                                                    } else {
                                                        noteBlocked("已拦截：网页新窗口试图打开本地文件")
                                                    }
                                                }
                                                else -> offerExternal(u, view?.url ?: addr)
                                            }
                                            try { temp.destroy() } catch (_: Throwable) {}
                                            return true
                                        }
                                    }
                                    val transport = resultMsg?.obj as? WebView.WebViewTransport
                                    if (transport == null) {
                                        // 没有 transport 时临时 WebView 没人接管，必须立刻销毁，否则每弹一次泄漏一个
                                        runCatching { temp.destroy() }
                                        return false
                                    }
                                    transport.webView = temp
                                    runCatching { resultMsg.sendToTarget() }.onFailure { runCatching { temp.destroy() } }
                                    // document.write 填充的 about:blank 弹窗不会产生导航，temp 永远不会销毁，
                                    // 既不显示也泄漏 WebView。8 秒没被接管/没导航就兜底销毁（BUG-21）
                                    runCatching { temp.postDelayed({ runCatching { temp.destroy() } }, 8_000L) }
                                    return true
                                }
                            }
                            webRef = this
                            val remembered = AppState.webLastUrl[entryKey]
                            val firstUrl = when {
                                // 明确要打开某个网址时，必须以这个为准：
                                // 以前 remembered 优先，输错/新输的地址会被“上次打开过的网站”顶掉
                                startUrl != null -> if (startUrl.isBlank()) "about:blank" else startUrl
                                remembered != null && path.isBlank() -> remembered
                                else -> Uri.fromFile(file).toString()
                            }
                            // 第一次 loadUrl 前就按目标地址决定文件访问：
                            // 本地 HTML 必须有 allowFileAccess 才能加载；远程网页则一开始就关掉
                            val localFirst = firstUrl.startsWith("file:") || firstUrl.startsWith("content:")
                            settings.allowFileAccess = localFirst
                            settings.allowContentAccess = localFirst
                            loadUrl(firstUrl)
                        }
                    },
                    onRelease = { w ->
                        cancelSslBlock()
                        try {
                            w.stopLoading()
                            w.loadUrl("about:blank")
                            w.destroy()
                        } catch (_: Throwable) {}
                    }
                )
                webError?.let { e ->
                    Box(
                        Modifier.fillMaxSize().background(BgDeep),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            color = SurfaceDark,
                            shape = RoundedCornerShape(20.dp),
                            modifier = Modifier.fillMaxWidth().padding(20.dp)
                        ) {
                            Column(
                                Modifier.padding(20.dp).verticalScroll(rememberScrollState()),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    Icons.Filled.Warning, contentDescription = null,
                                    tint = DangerRed, modifier = Modifier.size(44.dp)
                                )
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    e.title,
                                    fontSize = 21.sp, fontWeight = FontWeight.Bold,
                                    color = TextMain, textAlign = TextAlign.Center
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    e.reasonZh,
                                    fontSize = 13.sp, color = TextDim,
                                    textAlign = TextAlign.Center, lineHeight = 20.sp
                                )
                                Spacer(Modifier.height(12.dp))
                                Surface(
                                    color = SurfaceDark2,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(Modifier.padding(12.dp)) {
                                        Text(
                                            "技术信息",
                                            fontSize = 10.5.sp, color = TextDim
                                        )
                                        Spacer(Modifier.height(3.dp))
                                        Text(
                                            e.technical,
                                            fontSize = 12.sp, color = TextMain
                                        )
                                        Spacer(Modifier.height(8.dp))
                                        Text(
                                            "链接：${e.url.take(280)}",
                                            fontSize = 10.5.sp, color = TextDim
                                        )
                                    }
                                }
                                Spacer(Modifier.height(18.dp))
                                val issue = e.netIssue
                                if (issue != null) {
                                    Button(
                                        onClick = { openNetworkSettings(issue) },
                                        colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth().height(46.dp)
                                    ) { Text(netIssueActionLabel(issue), fontSize = 14.sp) }
                                    Spacer(Modifier.height(8.dp))
                                    OutlinedButton(
                                        onClick = {
                                            webError = null
                                            loadUrlSafe(e.url)
                                        },
                                        enabled = e.url.isNotBlank(),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth().height(44.dp)
                                    ) { Text("重新加载", fontSize = 13.sp) }
                                } else {
                                    Button(
                                        onClick = {
                                            webError = null
                                            loadUrlSafe(e.url)
                                        },
                                        enabled = e.url.isNotBlank(),
                                        colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth().height(46.dp)
                                    ) { Text("重新加载", fontSize = 14.sp) }
                                }
                                if (e.canViewContent) {
                                    Spacer(Modifier.height(8.dp))
                                    OutlinedButton(
                                        onClick = {
                                            webError = null
                                            try { webRef?.visibility = View.VISIBLE } catch (_: Throwable) {}
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth().height(44.dp)
                                    ) { Text("仍要查看网页内容", fontSize = 13.sp) }
                                }
                                if (e.canLogin) {
                                    Spacer(Modifier.height(8.dp))
                                    OutlinedButton(
                                        onClick = {
                                            webError = null
                                            loadUrlSafe(e.url)
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth().height(44.dp)
                                    ) { Text("输入用户名密码", fontSize = 13.sp) }
                                }
                                Spacer(Modifier.height(6.dp))
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly
                                ) {
                                    TextButton(onClick = {
                                        try {
                                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            cm.setPrimaryClip(ClipData.newPlainText("网页地址", e.url))
                                            toast = "地址已复制"
                                        } catch (_: Throwable) { toast = "复制失败" }
                                    }) { Text("复制地址", fontSize = 12.sp, color = TextDim) }
                                    TextButton(onClick = {
                                        // 不关闭错误面板：把光标真正放进地址栏并拉起输入法，
                                        // 用户改完按“前往”，新页面开始时才清掉错误面板。
                                        focusAddressBar()
                                    }) { Text("修改地址", fontSize = 12.sp, color = TextDim) }
                                    TextButton(onClick = { doBack() }) {
                                        Text("返回", fontSize = 12.sp, color = TextDim)
                                    }
                                }
                            }
                        }
                    }
                }
                }
            }
            pendingAutoDownload?.let { a ->
                val isApk = a.name.endsWith(".apk", true) ||
                    a.mime.contains("package-archive", true)
                AlertDialog(
                    onDismissRequest = { cancelAllAutoDownloads() },
                    shape = RoundedCornerShape(20.dp),
                    title = {
                        Text("网页想自动下载文件", fontSize = 16.sp, color = TextMain)
                    },
                    text = {
                        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                            Text("文件：${a.name.take(180)}", fontSize = 13.sp, color = TextMain)
                            val batchCount = 1 + autoDownloadQueue.size
                            if (batchCount > 1) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "这次网页共触发 $batchCount 个自动下载，点“取消”会一次全部取消。",
                                    fontSize = 12.sp, color = BrandBlue, lineHeight = 18.sp
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "类型：" + if (isApk) "APK 安装包" else a.mime.ifBlank { "未知类型" },
                                fontSize = 12.sp, color = TextDim
                            )
                            Spacer(Modifier.height(4.dp))
                            Text("来源：${a.host.take(120)}", fontSize = 12.sp, color = TextDim)
                            Spacer(Modifier.height(12.dp))
                            Text(
                                "这不是你手动点击的下载，而是网页自动跳转或脚本触发的。确认后只会加入缘由下载列表，不会自动安装，也不会静默运行。",
                                fontSize = 12.sp, color = TextDim, lineHeight = 18.sp
                            )
                            if (isApk) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    "注意：这是 APK 安装包，下载完需要你自己点开安装。",
                                    fontSize = 12.sp, color = DangerRed, lineHeight = 18.sp
                                )
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            val p = a
                            pendingAutoDownload = null
                            startConfirmedDownload(p)
                            nextAutoDownload()
                        }) { Text("继续下载", color = BrandBlue) }
                    },
                    dismissButton = {
                        TextButton(onClick = { cancelAllAutoDownloads() }) {
                            Text(if (autoDownloadQueue.isEmpty()) "取消" else "全部取消", color = TextDim)
                        }
                    }
                )
            }
            (dlHint ?: toast)?.let {
                Surface(
                    color = SurfaceDark, shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp)
                ) { Text(it, fontSize = 12.sp, color = TextMain, modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) }
            }
        }
    }
}

/** WebView 报的证书错误码翻成人话（详情里的证书字段仍然来自真实握手） */
private fun sslReasonText(e: android.net.http.SslError?): String {
    if (e == null) return "证书验证失败"
    val base = when (e.primaryError) {
        android.net.http.SslError.SSL_IDMISMATCH -> "证书和当前域名不匹配"
        android.net.http.SslError.SSL_EXPIRED -> "证书已过期"
        android.net.http.SslError.SSL_DATE_INVALID -> "证书日期无效"
        android.net.http.SslError.SSL_NOTYETVALID -> "证书还没生效"
        android.net.http.SslError.SSL_UNTRUSTED -> "证书颁发机构不受系统信任"
        android.net.http.SslError.SSL_INVALID -> "证书格式/内容无效"
        android.net.http.SslError.SSL_MAX_ERROR -> "证书验证失败"
        else -> "证书验证失败"
    }
    val host = try { android.net.Uri.parse(e.url ?: "").host ?: "" } catch (_: Throwable) { "" }
    return if (host.isBlank()) base else "$base（$host）"
}

@Composable
private fun SecurityChip(level: SecLevel, loading: Boolean, onClick: () -> Unit) {
    val text = when {
        loading -> "验证中"
        level == SecLevel.SECURE -> "安全"
        level == SecLevel.WARN -> "部分不安全"
        level == SecLevel.DANGER -> "不安全"
        level == SecLevel.LOCAL -> "本地"
        else -> "无法验证"
    }
    val color = when {
        loading -> Color(0xFF6B778C)
        level == SecLevel.SECURE -> Color(0xFF15803D)
        level == SecLevel.WARN -> Color(0xFFB45309)
        level == SecLevel.DANGER -> DangerRed
        else -> Color(0xFF6B778C)
    }
    val icon = if (level == SecLevel.SECURE && !loading) Icons.Filled.Lock else Icons.Filled.Warning
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.10f))
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = color, modifier = Modifier.size(12.dp))
        Spacer(Modifier.width(3.dp))
        Text(text, fontSize = 10.sp, color = color, maxLines = 1)
    }
}

@Composable
private fun SecRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, fontSize = 11.sp, color = TextDim, modifier = Modifier.width(78.dp))
        Text(value, fontSize = 11.5.sp, color = TextMain, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun SiteSecurityDialog(
    sec: SecResult?,
    loading: Boolean,
    mixed: Int,
    fallbackHost: String,
    blocked: Int = 0,
    blockedNote: String? = null,
    localPage: Boolean = false,
    onDismiss: () -> Unit,
    onRecheck: () -> Unit
) {
    val level = sec?.level
    val color = when {
        loading -> Color(0xFF6B778C)
        level == SecLevel.SECURE -> Color(0xFF15803D)
        level == SecLevel.WARN -> Color(0xFFB45309)
        level == SecLevel.DANGER -> DangerRed
        else -> Color(0xFF6B778C)
    }
    val title = when {
        loading -> "正在验证…"
        level == SecLevel.SECURE -> "安全"
        level == SecLevel.WARN -> "部分不安全"
        level == SecLevel.DANGER -> "不安全"
        level == SecLevel.LOCAL -> "本地页面"
        else -> "无法验证"
    }
    val c = sec?.cert
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        title = { Text("网站安全信息", fontSize = 16.sp, color = TextMain) },
        text = {
            Column(
                Modifier.heightIn(max = 460.dp)
                    .verticalScroll(androidx.compose.foundation.rememberScrollState())
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (level == SecLevel.SECURE && !loading) Icons.Filled.Lock else Icons.Filled.Warning,
                        null, tint = color, modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(title, fontSize = 15.sp, color = color)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    sec?.reason ?: if (loading) "正在和这个网站做 TLS 握手，校验证书…" else "还没有可用的验证结果，点下面的「重新验证」。",
                    fontSize = 11.5.sp, color = TextDim
                )
                Spacer(Modifier.height(8.dp))
                HorizontalDivider(color = BorderSoft)
                Spacer(Modifier.height(6.dp))
                SecRow("网站", sec?.host?.ifBlank { fallbackHost } ?: fallbackHost.ifBlank { "—" })
                SecRow("连接状态", title)
                SecRow("加密协议", listOfNotNull(sec?.protocol, sec?.cipher).joinToString(" · ").ifBlank { "—" })
                SecRow(
                    "证书校验",
                    when {
                        sec == null -> "—"
                        sec.verified -> "证书链可信，域名匹配"
                        sec.level == SecLevel.DANGER && sec.cert != null -> "未通过（证书不可信或与域名不符）"
                        else -> "未通过"
                    }
                )
                if (mixed > 0) SecRow("未加密资源", "$mixed 个 http 资源（图片/脚本等）")
                SecRow(
                    "本地文件",
                    if (localPage) "本地预览页可加载自己的资源；脚本不能用 fetch/XHR 读其他文件"
                    else "已关闭：远程网页不能读你手机里的文件"
                )
                SecRow("防跟踪", "第三方 Cookie 按需开启（GitHub/Google 授权登录需要）")
                SecRow("安全浏览", "系统支持时已开启（钓鱼/恶意软件站点拦截）")
                if (blocked > 0) SecRow("已拦截", "$blocked 次危险请求")
                if (!blockedNote.isNullOrBlank()) SecRow("最近拦截", blockedNote)
                Spacer(Modifier.height(6.dp))
                HorizontalDivider(color = BorderSoft)
                Spacer(Modifier.height(6.dp))
                if (c == null) {
                    Text(
                        when {
                            loading -> "正在读取证书…"
                            sec?.level == SecLevel.DANGER -> "这次没能读到服务器证书（可能是连接被中断）。能读到证书时，这里会显示完整字段。"
                            sec?.level == SecLevel.LOCAL -> "本地文件/空白页不涉及证书。"
                            else -> "这个网站没有使用 HTTPS，内容以明文传输，没有证书。"
                        },
                        fontSize = 11.5.sp, color = TextDim
                    )
                } else {
                    SecRow("证书颁发给", c.subject)
                    SecRow("颁发机构", c.issuer)
                    SecRow(
                        "有效期",
                        WebSecurity.fmtTime(c.validFrom) + " 至 " + WebSecurity.fmtTime(c.validTo) +
                            if (WebSecurity.expired(c)) "（已过期/未生效）" else ""
                    )
                    SecRow("序列号", c.serial)
                    SecRow("签名算法", c.sigAlg)
                    SecRow("公钥", c.pubKey)
                    if (c.sans.isNotEmpty()) SecRow("备用名称", c.sans.take(8).joinToString("，") +
                        if (c.sans.size > 8) " 等 ${c.sans.size} 个" else "")
                    SecRow("SHA-256", c.sha256)
                }
                Spacer(Modifier.height(6.dp))
                HorizontalDivider(color = BorderSoft)
                Spacer(Modifier.height(6.dp))
                SecRow("验证时间", sec?.let { WebSecurity.fmtTime(it.checkedAt) } ?: "—")
                Spacer(Modifier.height(4.dp))
                Text(
                    "结论来自本机直接与该网站做 TLS 握手并校验证书；证书字段是从服务器实际出示的证书里读出来的，不用网页自定义的信息。",
                    fontSize = 10.5.sp, color = Color(0xFF8A93A3)
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
        dismissButton = { TextButton(onClick = onRecheck) { Text("重新验证") } }
    )
}

// ---------------- 网页权限弹窗 ----------------

private data class SslBlock(
    val url: String,
    val why: String
)

/** 网页 alert / confirm / prompt 统一交给 App 自己的弹窗，避免平台白色直角框 */
private data class JsDialogState(
    val id: Long,
    val kind: Int, // 0 alert, 1 confirm, 2 prompt
    val message: String,
    val defaultValue: String,
    val alert: android.webkit.JsResult? = null,
    val prompt: android.webkit.JsPromptResult? = null
)

/** 网页点击桥：只有带 token 的真实点击才被记录；页面无法伪造 token */
private class WebGestureBridge(
    private val token: String,
    private val onClick: (trusted: Boolean, intent: Boolean, href: String?) -> Unit
) {
    @JavascriptInterface
    fun click(trusted: String?, intent: String?, href: String?, t: String?) {
        if (t == null || t != token) return
        onClick(trusted == "1", intent == "1", href)
    }
}

/** 网页自动触发的下载；确认前不开始下载 */
private data class AutoDownloadAsk(
    val url: String,
    val name: String,
    val mime: String,
    val host: String
)

/** 网页自身错误页统一由 App 接管；中文说明 + 英文技术信息都保留 */
private data class WebErrorInfo(
    val url: String,
    val title: String,
    val reasonZh: String,
    val technical: String,
    val canViewContent: Boolean = false,
    val canLogin: Boolean = false,
    /**
     * 非空表示这次失败是“网络本身不可用”，不是网站故障。
     * none=没有连接网络，wifi=Wi-Fi 已连但没互联网，cell=移动数据已开但没互联网，other=VPN/代理/其他网络问题。
     */
    val netIssue: String? = null
)

/** HTTP 401 / 代理认证的账号密码请求；密码只放在内存，不落盘 */
private data class HttpAuthAsk(
    val id: Long,
    val host: String,
    val realm: String,
    val url: String,
    val insecure: Boolean,
    val handler: android.webkit.HttpAuthHandler
)

/** 识别“看起来像 IP、但其实写坏了”的地址，避免把格式错误说成 DNS 解析失败 */
private fun badIpReason(url: String): String? {
    return try {
        val rawHost = Uri.parse(url).host ?: return null
        val decoded = Uri.decode(rawHost)
        if (decoded.contains("%") || decoded.contains(" ")) {
            return "网址里的 IP 地址混入了空格或百分号编码，格式不对"
        }
        val parts = decoded.split(".")
        if (parts.size == 4 && parts.all { it.isNotEmpty() && it.all { c -> c.isDigit() } }) {
            if (parts.any { it.toIntOrNull()?.let { n -> n > 255 } == true }) {
                return "IP 地址的每一段必须在 0–255 之间，这个地址超出了范围"
            }
        }
        null
    } catch (_: Throwable) { null }
}

private data class NetSnapshot(
    val connected: Boolean,
    val internet: Boolean,
    val wifi: Boolean,
    val cellular: Boolean
)

/** 读取当前真正可用的网络，而不是只看“有没有信号图标”。拿不到状态就返回 null，不瞎猜。 */
private fun netSnapshot(ctx: Context): NetSnapshot? {
    return try {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        val active = cm.activeNetwork ?: return NetSnapshot(false, false, false, false)
        // 有 activeNetwork 但拿不到能力时不能硬说“没互联网”，返回未知交给错误码判断
        val caps = cm.getNetworkCapabilities(active) ?: return null
        // 只看系统是否真正验证过互联网；只看 INTERNET 能力会把“连上 Wi-Fi 但没外网”误判成可用
        val internet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        NetSnapshot(
            connected = true,
            internet = internet,
            wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            cellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        )
    } catch (_: Throwable) {
        null
    }
}

private fun netStateText(net: NetSnapshot?): String = when {
    net == null -> "网络状态：无法读取"
    !net.connected -> "网络状态：未连接"
    net.wifi -> "网络状态：Wi-Fi 已连接" + if (net.internet) "并已验证互联网" else "，但未验证互联网"
    net.cellular -> "网络状态：移动数据已连接" + if (net.internet) "并已验证互联网" else "，但未验证互联网"
    else -> "网络状态：已连接网络" + if (net.internet) "并已验证互联网" else "，但未验证互联网"
}

private fun netIssueKind(net: NetSnapshot?, errKey: String): String? {
    if (net == null) return if (errKey == "ERR_INTERNET_DISCONNECTED") "other" else null
    if (!net.connected) return "none"
    if (!net.internet) {
        return when {
            net.wifi -> "wifi"
            net.cellular -> "cell"
            else -> "other"
        }
    }
    // 系统已经验证过互联网，但 WebView 明确报“网络断开”：多半是刚切换网络/刚好掉线
    if (errKey == "ERR_INTERNET_DISCONNECTED") return "other"
    return null
}

private fun netIssueTitle(kind: String): String = when (kind) {
    "none" -> "没有连接网络"
    "wifi" -> "Wi-Fi 没有真正联网"
    "cell" -> "移动数据没有联网"
    else -> "当前网络不可用"
}

private fun netIssueReason(kind: String): String = when (kind) {
    "none" ->
        "手机现在没有连接 Wi-Fi，也没有可用移动数据。请先打开 Wi-Fi 或移动数据；如果刚关掉网络，等网络恢复后点“重新加载”。"
    "wifi" ->
        "Wi-Fi 已经连上，但当前无法访问互联网。可能是 Wi-Fi 需要网页登录/认证、宽带欠费，或路由器没有外网。可以先检查 Wi-Fi 设置，或切换到移动数据。"
    "cell" ->
        "移动数据已经开启，但当前没有可用互联网。可能是欠费、信号弱、流量用完，或运营商网络暂时故障。可以检查移动数据设置，或连接可用的 Wi-Fi。"
    else ->
        "设备连接了网络，但当前无法访问互联网。可能是 VPN、代理或网络认证的问题；检查网络设置后再试。"
}

private fun netIssueActionLabel(kind: String): String = when (kind) {
    "wifi" -> "检查 Wi-Fi 设置"
    "cell" -> "检查移动数据"
    else -> "打开网络设置"
}

private fun networkWebError(
    ctx: Context,
    url: String,
    code: Int,
    description: String?
): WebErrorInfo {
    val badIp = badIpReason(url)
    val rawTech = description?.trim().orEmpty()
    val errKey = rawTech.uppercase()
        .replace("NET::", "")
        .trim()
        .substringBefore(' ')
        .substringBefore('（')
    val net = netSnapshot(ctx)
    val isNetworkError = code == WebViewClient.ERROR_HOST_LOOKUP ||
        code == WebViewClient.ERROR_CONNECT ||
        code == WebViewClient.ERROR_TIMEOUT ||
        code == WebViewClient.ERROR_IO ||
        code == WebViewClient.ERROR_UNKNOWN
    val netIssue = if (isNetworkError && badIp == null) netIssueKind(net, errKey) else null

    val reason = if (netIssue != null) {
        netIssueReason(netIssue)
    } else when {
        badIp != null && (code == WebViewClient.ERROR_HOST_LOOKUP || code == WebViewClient.ERROR_BAD_URL) -> badIp
        code == WebViewClient.ERROR_HOST_LOOKUP ->
            "找不到这个网址对应的服务器。可能是域名写错了，或者 DNS 解析失败"
        code == WebViewClient.ERROR_CONNECT ->
            "连不上这个网站。可能是网络不稳定、网站暂时不可用，或者被防火墙拦住了"
        code == WebViewClient.ERROR_TIMEOUT ->
            "网站一直没响应，连接超时。可以稍后重试，或换一个网络"
        code == WebViewClient.ERROR_IO ->
            "读取网页数据时网络中断了，可能是信号不稳"
        errKey == "ERR_NETWORK_CHANGED" ->
            "网络刚刚切换或断开，当前连接被中断了，稍后重试"
        code == WebViewClient.ERROR_BAD_URL ->
            "网址格式不对，系统无法识别"
        code == WebViewClient.ERROR_FILE_NOT_FOUND ->
            "这个本地文件不存在，或者已经被移动、删除"
        code == WebViewClient.ERROR_FILE ->
            "没有权限读取这个本地文件"
        code == WebViewClient.ERROR_UNSUPPORTED_SCHEME ->
            "这个链接使用的协议当前不支持"
        code == WebViewClient.ERROR_UNSUPPORTED_AUTH_SCHEME ->
            "这个网站要求的登录/认证方式不支持"
        code == WebViewClient.ERROR_AUTHENTICATION ->
            "这个网站需要登录或身份验证"
        code == WebViewClient.ERROR_PROXY_AUTHENTICATION ->
            "代理服务器要求身份验证"
        code == WebViewClient.ERROR_REDIRECT_LOOP ->
            "这个网站重定向次数太多，可能是登录或跳转死循环"
        code == WebViewClient.ERROR_FAILED_SSL_HANDSHAKE ->
            "安全连接握手失败，可能是证书或加密协议有问题"
        code == WebViewClient.ERROR_TOO_MANY_REQUESTS ->
            "请求太频繁，被网站限流了，稍后再试"
        code == WebViewClient.ERROR_UNSAFE_RESOURCE ->
            "网页包含被系统安全浏览判定为不安全的资源"
        else ->
            "网页加载失败，系统没有给出更具体的原因"
    }
    val title = when {
        netIssue != null -> netIssueTitle(netIssue)
        code == WebViewClient.ERROR_BAD_URL || badIp != null -> "网址格式不对"
        code == WebViewClient.ERROR_FILE_NOT_FOUND || code == WebViewClient.ERROR_FILE -> "本地文件打不开"
        else -> "网页无法打开"
    }
    val tech = when {
        rawTech.startsWith("net::") -> rawTech
        rawTech.isNotBlank() -> "net::$rawTech"
        else -> "错误码 $code"
    }
    val techWithCode =
        if (tech.startsWith("错误码")) tech else "$tech（错误码 $code）"
    val technical = if (netIssue != null) {
        "${netStateText(net)} · $techWithCode"
    } else techWithCode
    return WebErrorInfo(
        url = url,
        title = title,
        reasonZh = reason,
        technical = technical,
        canViewContent = false,
        netIssue = netIssue
    )
}

private fun httpWebError(url: String, code: Int, phrase: String?): WebErrorInfo {
    val reason = when (code) {
        400 -> "网站认为这个请求有问题，无法处理"
        401 -> "这个页面需要登录或授权，当前没有通过验证"
        403 -> "网站拒绝访问，可能需要登录、没有权限，或触发了风控"
        404 -> "这个地址不存在，可能已经删除、改名，或者网址输错了"
        405 -> "网站不允许用这种方式访问这个地址"
        408 -> "网站等待请求超时了"
        410 -> "这个页面已经被永久删除"
        429 -> "访问太频繁，被网站限流了，稍后再试"
        451 -> "因为法律原因，这个页面无法访问"
        500 -> "网站服务器内部出错，不是你的网络问题"
        501 -> "网站服务器不支持这个请求"
        502 -> "网站网关出错，后端没有正常响应"
        503 -> "网站暂时不可用，可能在维护或访问人数太多"
        504 -> "网站网关超时，后端响应太慢"
        in 500..599 -> "网站服务器出错（${code}），可以稍后重试"
        in 400..499 -> "网站返回了 ${code}，这个请求无法完成"
        else -> "网站返回了 HTTP ${code}"
    }
    return WebErrorInfo(
        url = url,
        title = "网页返回 $code",
        reasonZh = reason,
        technical = "HTTP $code" + (phrase?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
        canViewContent = true,
        canLogin = code == 401 || code == 407
    )
}

private data class WebPermAsk(
    val id: Long,
    val origin: String,
    val keys: Set<String>,
    val request: PermissionRequest?,
    val geo: GeolocationPermissions.Callback?,
    val geoOrigin: String? = null,
    val autoGrant: Boolean = false
)

private data class PendingRuntime(
    val ask: WebPermAsk,
    val perms: List<String>
)

private val WEB_PERM_ORDER = listOf(
    WebPermissionStore.CAMERA,
    WebPermissionStore.MIC,
    WebPermissionStore.LOCATION,
    WebPermissionStore.NOTIFY
)

private fun webPermLabel(key: String): String = when (key) {
    WebPermissionStore.CAMERA -> "摄像头"
    WebPermissionStore.MIC -> "麦克风"
    WebPermissionStore.LOCATION -> "位置信息"
    WebPermissionStore.NOTIFY -> "网页通知"
    else -> key
}

private fun webPermDesc(key: String): String = when (key) {
    WebPermissionStore.CAMERA -> "网页想拍照、录像或扫码"
    WebPermissionStore.MIC -> "网页想录音、语音输入或通话"
    WebPermissionStore.LOCATION -> "网页想读取你当前的位置"
    WebPermissionStore.NOTIFY -> "网页想向系统通知栏发送提醒"
    else -> ""
}

private fun webOriginLabel(origin: String): String =
    if (origin == "local://file") "本地网页" else origin

private fun appPermissionsFor(keys: Set<String>): List<String> {
    val out = ArrayList<String>()
    if (WebPermissionStore.CAMERA in keys) out.add(Manifest.permission.CAMERA)
    if (WebPermissionStore.MIC in keys) out.add(Manifest.permission.RECORD_AUDIO)
    if (WebPermissionStore.LOCATION in keys) {
        out.add(Manifest.permission.ACCESS_FINE_LOCATION)
        out.add(Manifest.permission.ACCESS_COARSE_LOCATION)
    }
    if (WebPermissionStore.NOTIFY in keys) {
        out.add(Manifest.permission.POST_NOTIFICATIONS)
    }
    return out.distinct()
}

private fun hasAppPermission(ctx: Context, keys: Set<String>): Boolean {
    fun yes(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
    if (WebPermissionStore.CAMERA in keys && !yes(Manifest.permission.CAMERA)) return false
    if (WebPermissionStore.MIC in keys && !yes(Manifest.permission.RECORD_AUDIO)) return false
    if (WebPermissionStore.LOCATION in keys &&
        !yes(Manifest.permission.ACCESS_FINE_LOCATION) &&
        !yes(Manifest.permission.ACCESS_COARSE_LOCATION)
    ) return false
    if (WebPermissionStore.NOTIFY in keys && !WebNotify.systemAllowed(ctx)) return false
    return true
}

@Composable
private fun WebPermissionDialog(
    ask: WebPermAsk,
    onDecision: (selected: Set<String>, remember: Boolean, allow: Boolean, persistMode: Int) -> Unit,
    onDismiss: () -> Unit
) {
    val order = WEB_PERM_ORDER.filter { it in ask.keys }
    var selected by remember(ask) { mutableStateOf(order.toSet()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("网页请求权限") },
        text = {
            Column {
                Text(
                    webOriginLabel(ask.origin).ifBlank { "这个网页" },
                    fontSize = 13.sp, color = BrandBlue, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (order.size == 1) "它想使用下面这项权限：" else "它想同时使用下面这些权限：",
                    fontSize = 12.sp, color = TextDim
                )
                Spacer(Modifier.height(8.dp))
                order.forEach { key ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            selected = if (key in selected) selected - key else selected + key
                        }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = key in selected,
                            onCheckedChange = { on ->
                                selected = if (on) selected + key else selected - key
                            }
                        )
                        Column(Modifier.weight(1f)) {
                            Text(webPermLabel(key), fontSize = 14.sp, color = TextMain)
                            Text(webPermDesc(key), fontSize = 11.sp, color = TextDim)
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "「仅这次」只对本次生效，下次还会再问；「每次询问」会记住这个网站，但每次都重新弹；「始终允许」以后不再弹；「拒绝」以后直接拒绝。之后可在右上角「更多 → 网页权限」里改。",
                    fontSize = 11.sp, color = TextDim
                )
            }
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                Row(horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { onDecision(emptySet(), true, false, WebPermissionStore.DENY) }) {
                        Text("拒绝", color = DangerRed)
                    }
                    TextButton(
                        enabled = selected.isNotEmpty(),
                        onClick = { onDecision(selected, false, true, WebPermissionStore.ASK) }
                    ) { Text("仅这次") }
                }
                Row(horizontalArrangement = Arrangement.End) {
                    TextButton(
                        enabled = selected.isNotEmpty(),
                        onClick = { onDecision(selected, true, true, WebPermissionStore.ASK) }
                    ) { Text("每次询问") }
                    TextButton(
                        enabled = selected.isNotEmpty(),
                        onClick = { onDecision(selected, true, true, WebPermissionStore.ALLOW) }
                    ) { Text("始终允许", color = BrandBlue) }
                }
            }
        }
    )
}

@Composable
private fun WebNotifyPermissionDialog(
    ask: WebNotifyAskData,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val origin = webOriginLabel(ask.origin)
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        title = {
            Text(
                if (ask.needsSystem) "系统通知还没开启" else "网页请求通知权限",
                fontSize = 16.sp, color = TextMain
            )
        },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                Text(origin, fontSize = 13.sp, color = BrandBlue, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                Text(
                    if (ask.needsSystem)
                        "这个网站已经允许发通知，但缘由的系统通知被关闭了。去系统设置打开后，网站的通知才能显示。"
                    else
                        "网站想通过缘由向系统通知栏发送提醒。通知标题会显示，来源站点也会单独标注，避免冒充其他应用。",
                    fontSize = 12.sp, color = if (ask.needsSystem) DangerRed else TextDim
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "说明：这是网页通知，不是网站后台推送。只有网页正在运行并且主动调用通知时才会发；关掉网页后不会再收到网站的新消息。",
                    fontSize = 10.5.sp, color = TextDim
                )
                if (!ask.needsSystem) {
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = { onPick("allow") },
                        colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(44.dp)
                    ) { Text("始终允许", fontSize = 13.sp) }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { onPick("ask") },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(42.dp)
                    ) { Text("每次询问", fontSize = 13.sp) }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { onPick("once") },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(42.dp)
                    ) { Text("仅这次", fontSize = 13.sp) }
                    Spacer(Modifier.height(8.dp))
                    TextButton(
                        onClick = { onPick("deny") },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("拒绝", fontSize = 13.sp, color = DangerRed) }
                }
            }
        },
        confirmButton = {
            if (ask.needsSystem) {
                TextButton(onClick = { onPick("system") }) { Text("去开启", color = BrandBlue) }
            } else {
                TextButton(onClick = onDismiss) { Text("取消", color = TextDim) }
            }
        },
        dismissButton = if (ask.needsSystem) {
            { TextButton(onClick = onDismiss) { Text("取消", color = TextDim) } }
        } else {
            null
        }
    )
}

@Composable
private fun WebPermissionManagerDialog(
    origin: String,
    tick: Int = 0,
    onNeedSystem: (Set<String>) -> Unit = {},
    onRefresh: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    if (origin.isBlank()) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("网页权限") },
            text = {
                Text(
                    "当前页面没有可识别的网站来源（可能是空白页、about:blank 或 data: 页面），不能给它单独设置权限。先打开一个正常网页再试。",
                    fontSize = 12.sp, color = TextDim
                )
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text("知道了") } }
        )
        return
    }
    var modes by remember(origin, tick) { mutableStateOf(WebPermissionStore.all(ctx, origin)) }
    val seen = remember(origin, tick) { WebPermissionStore.seen(ctx, origin) }
    fun setMode(key: String, mode: Int) {
        WebPermissionStore.set(ctx, origin, key, mode)
        modes = modes + (key to mode)
        // 点“允许”时如果系统权限还没开，立即把系统弹窗拉起来；否则网页这边允许了也用不了
        if (mode == WebPermissionStore.ALLOW && !hasAppPermission(ctx, setOf(key))) {
            onNeedSystem(setOf(key))
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("网页权限") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                Text(
                    webOriginLabel(origin),
                    fontSize = 13.sp, color = BrandBlue, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (seen.isEmpty()) "这个网站还没有向本页申请过权限。"
                    else "本页申请过：" + seen.map { webPermLabel(it) }.distinct().joinToString("、"),
                    fontSize = 11.sp, color = TextDim
                )
                val missing = WEB_PERM_ORDER.filter { !hasAppPermission(ctx, setOf(it)) }
                if (missing.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "系统还没授权：" + missing.joinToString("、") { webPermLabel(it) } +
                            "。网页这边允许了也用不了，需要去系统设置开启。",
                        fontSize = 11.sp, color = DangerRed
                    )
                    TextButton(onClick = {
                        try {
                            ctx.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.parse("package:" + ctx.packageName))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        } catch (_: Throwable) {}
                    }) { Text("去系统设置开权限") }
                }
                Spacer(Modifier.height(10.dp))
                WEB_PERM_ORDER.forEach { key ->
                    val mode = modes[key] ?: WebPermissionStore.ASK
                    Text(webPermLabel(key), fontSize = 14.sp, color = TextMain)
                    Text(webPermDesc(key), fontSize = 10.5.sp, color = TextDim)
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        FilterChip(
                            selected = mode == WebPermissionStore.ALLOW,
                            onClick = { setMode(key, WebPermissionStore.ALLOW) },
                            label = { Text("允许") }
                        )
                        Spacer(Modifier.width(6.dp))
                        FilterChip(
                            selected = mode == WebPermissionStore.ASK,
                            onClick = { setMode(key, WebPermissionStore.ASK) },
                            label = { Text("每次询问") }
                        )
                        Spacer(Modifier.width(6.dp))
                        FilterChip(
                            selected = mode == WebPermissionStore.DENY,
                            onClick = { setMode(key, WebPermissionStore.DENY) },
                            label = { Text("拒绝") }
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }
                HorizontalDivider(color = BorderSoft)
                Spacer(Modifier.height(8.dp))
                Row {
                    TextButton(onClick = {
                        WEB_PERM_ORDER.forEach { setMode(it, WebPermissionStore.DENY) }
                    }) { Text("全部拒绝", color = DangerRed) }
                    TextButton(onClick = {
                        WEB_PERM_ORDER.forEach { setMode(it, WebPermissionStore.ASK) }
                    }) { Text("恢复每次询问") }
                }
                Text(
                    "已经打开的摄像头/麦克风不会立刻断开；改完设置后刷新网页，新规则才生效。",
                    fontSize = 10.5.sp, color = TextDim
                )
                TextButton(onClick = onRefresh) { Text("立即刷新网页生效") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}
