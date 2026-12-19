package com.rogan.cloudmail.data

import android.content.Context
import android.content.SharedPreferences
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/**
 * 浏览器模块（从「罗根文件管家」移植）用到的少量基础设施。
 *
 * 原工程里这些能力属于文件管理器（打开方式/分享/类型识别/原子写/主题），
 * 缘由只需要"网页用到的那一小部分"，这里按原签名实现等价能力，避免把整个文件管理器搬进来。
 */
object Prefs {
    private var sp: SharedPreferences? = null
    var appCtx: Context? = null
        private set

    fun init(c: Context) {
        appCtx = c.applicationContext
        sp = c.applicationContext.getSharedPreferences("browser_prefs", Context.MODE_PRIVATE)
    }

    private fun p(): SharedPreferences? {
        if (sp == null) appCtx?.let { init(it) }
        return sp
    }

    fun uiString(key: String, def: String = ""): String = p()?.getString("ui_$key", def) ?: def
    fun setUiString(key: String, v: String) { p()?.edit()?.putString("ui_$key", v)?.apply() }
    fun setUiStringSoft(key: String, v: String) = setUiString(key, v)

    fun getInt(key: String, def: Int = 0): Int = p()?.getInt(key, def) ?: def
    fun setInt(key: String, v: Int) { p()?.edit()?.putInt(key, v)?.apply() }
    fun getBool(key: String, def: Boolean = false): Boolean = p()?.getBoolean(key, def) ?: def
    fun setBool(key: String, v: Boolean) { p()?.edit()?.putBoolean(key, v)?.apply() }
}

/** 打开方式 / 分享：缘由里下载完的文件同样要能交给系统处理 */
object FileOps {
    fun openWithOther(ctx: Context, path: String, mime: String?): Boolean = runCatching {
            val f = File(path)
            if (!f.exists()) return@runCatching false
            val uri = uriOf(ctx, f)
            val i = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime?.takeIf { it.isNotBlank() } ?: "application/octet-stream")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(Intent.createChooser(i, "用其他应用打开").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)

    /** 下载面板的「打开」：apk 走安装器，其它交给系统 */
    fun openWith(ctx: Context, path: String, mime: String?): Boolean {
        val m = mime?.takeIf { it.isNotBlank() }
            ?: TypeDetect.mimeOf(File(path).name)
        if (m == "application/vnd.android.package-archive" || path.lowercase().endsWith(".apk")) {
            return installApk(ctx, path)
        }
        return openWithOther(ctx, path, m)
    }

    /** 拉起系统安装器（缘由没有分包安装器，xapk 之类交给系统处理） */
    /** XAPK/APKS/APKM 是分包容器，本应用没有分包安装器；返回给 UI 的准确提示 */
    fun splitPackageHint(path: String): String? {
        val ext = File(path).extension.lowercase()
        return if (ext == "xapk" || ext == "apks" || ext == "apkm")
            "这是 XAPK/APKS/APKM 分包安装包，缘由暂不支持直接安装；请先在文件管家中解包，再安装里面的 APK"
        else null
    }

    fun installApk(ctx: Context, path: String): Boolean = runCatching {
        val f = File(path)
        if (!f.exists() || f.length() <= 0L) return@runCatching false
        val ext = f.extension.lowercase()
        // 缘由没有 XAPK/APKS 分包安装器：直接交给系统只会报「解析失败」。
        if (ext == "xapk" || ext == "apks" || ext == "apkm") return@runCatching false
        // Android 8+ 必须允许「安装未知应用」。没有声明 REQUEST_INSTALL_PACKAGES 时
        // 系统设置里根本没有缘由这一项；已声明但未授权时，直接拉起安装器会被静默拒绝。
        // 这里先跳到本应用的「安装未知应用」页面，用户打开开关回来再点一次即可。
        if (android.os.Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
            runCatching {
                ctx.startActivity(Intent(
                    android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    android.net.Uri.parse("package:${ctx.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            return@runCatching false
        }
        val uri = uriOf(ctx, f)
        val i = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(i)
        true
    }.getOrDefault(false)

    /** 原工程有内建分包安装页；缘由不提供，返回 false 让上层回落到系统安装器 */
    fun openSplitInstall(ctx: Context, path: String): Boolean = false

    fun share(ctx: Context, items: List<com.rogan.cloudmail.model.FileItem>) {
        runCatching {
            val uris = items.map { uriOf(ctx, File(it.path)) }.toTypedArray()
            val i = if (uris.size == 1)
                Intent(Intent.ACTION_SEND).apply {
                    type = items.first().mime.ifBlank { "application/octet-stream" }
                    putExtra(Intent.EXTRA_STREAM, uris.first())
                }
            else Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris.toList()))
            }
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(Intent.createChooser(i, "分享").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun uriOf(ctx: Context, f: File): Uri = runCatching {
        FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
    }.getOrElse { Uri.fromFile(f) }
}

/** 类型识别：只保留浏览器下载/预览需要的两个能力 */
object TypeDetect {
    /** 按扩展名/类型归类，下载面板据此分组显示 */
    fun catOf(name: String, mime: String = ""): com.rogan.cloudmail.model.Cat {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when {
            mime.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "ico", "heic") -> com.rogan.cloudmail.model.Cat.IMAGE
            mime.startsWith("video/") || ext in setOf("mp4", "mkv", "mov", "webm", "avi", "ts", "flv") -> com.rogan.cloudmail.model.Cat.VIDEO
            mime.startsWith("audio/") || ext in setOf("mp3", "m4a", "flac", "wav", "ogg", "aac", "ape") -> com.rogan.cloudmail.model.Cat.AUDIO
            ext in setOf("apk", "xapk", "apks", "apkm", "aab") -> com.rogan.cloudmail.model.Cat.APP
            ext in setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz") -> com.rogan.cloudmail.model.Cat.ARCHIVE
            ext in setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "epub") -> com.rogan.cloudmail.model.Cat.DOC
            else -> com.rogan.cloudmail.model.Cat.FILE
        }
    }

    private val map = mapOf(
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "gif" to "image/gif",
        "webp" to "image/webp", "svg" to "image/svg+xml", "bmp" to "image/bmp", "ico" to "image/x-icon",
        "mp4" to "video/mp4", "webm" to "video/webm", "mkv" to "video/x-matroska", "mov" to "video/quicktime",
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "wav" to "audio/wav", "flac" to "audio/flac",
        "ogg" to "audio/ogg", "aac" to "audio/aac",
        "pdf" to "application/pdf", "apk" to "application/vnd.android.package-archive",
        "zip" to "application/zip", "rar" to "application/vnd.rar", "7z" to "application/x-7z-compressed",
        "txt" to "text/plain", "html" to "text/html", "htm" to "text/html", "css" to "text/css",
        "js" to "application/javascript", "json" to "application/json", "xml" to "application/xml",
        "doc" to "application/msword", "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" to "application/vnd.ms-excel", "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "ppt" to "application/vnd.ms-powerpoint", "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "epub" to "application/epub+zip", "csv" to "text/csv", "md" to "text/markdown"
    )

    fun mimeOf(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return map[ext] ?: "application/octet-stream"
    }

    /** 是否看起来是文本（浏览器里只有文本才允许"看源码/编辑"） */
    fun looksText(f: File): Boolean {
        if (!f.exists() || !f.isFile) return false
        val ext = f.extension.lowercase()
        if (ext in setOf("txt", "html", "htm", "css", "js", "json", "xml", "md", "csv", "log",
                "ini", "yml", "yaml", "eml", "srt", "ics", "vcf", "diff", "patch")) return true
        return runCatching {
            f.inputStream().use { ins ->
                val buf = ByteArray(512)
                val n = ins.read(buf)
                if (n <= 0) return@runCatching false
                buf.copyOf(n).none { it == 0.toByte() }
            }
        }.getOrDefault(false)
    }
}

/** 代码高亮类型识别：缘由没有代码查看器，返回 null 即可隐藏「看源码」入口 */
object CodeLang {
    fun of(ext: String): String? = null
}

/** 邮件原文预览：缘由本身就是邮箱，不需要"把 eml 重新渲染成网页"这条路径 */
object MailView {
    fun supports(name: String): Boolean = false
    fun refresh(ctx: Context, f: File) {}
}

object AtomicWrite {
    fun text(target: File, content: String): Boolean = bytes(target, content.toByteArray())

    fun write(target: File, block: (java.io.OutputStream) -> Unit): Boolean = runCatching {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.outputStream().use { block(it) }
        // 同目录 rename 在 Android/Linux 上是原子替换；先 delete 再 rename 的窗口里
        // 进程被杀/断电，旧文件和新文件都没了
        tmp.renameTo(target)
    }.getOrDefault(false)

    fun bytes(target: File, data: ByteArray): Boolean = runCatching {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeBytes(data)
        tmp.renameTo(target)
    }.getOrDefault(false)
}

object NameSanitizer {
    fun file(name: String, fallback: String = "下载文件", maxLen: Int = 180): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1F]"), "_").trim()
        val safe = cleaned.ifBlank { fallback }
        // 按 UTF-8 字节截断：中文一个字 3 字节，直接 take(180) 字符会到 540 字节，
        // 超过文件系统 255 字节上限，保存时抛 ENAMETOOLONG
        if (safe.toByteArray(Charsets.UTF_8).size <= maxLen) return safe
        val dot = safe.lastIndexOf('.')
        val ext = if (dot > 0) safe.substring(dot) else ""
        var base = if (dot > 0) safe.substring(0, dot) else safe
        while (base.isNotEmpty() && (base + ext).toByteArray(Charsets.UTF_8).size > maxLen) base = base.dropLast(1)
        return (base.ifBlank { "文件" } + ext)
    }
}
