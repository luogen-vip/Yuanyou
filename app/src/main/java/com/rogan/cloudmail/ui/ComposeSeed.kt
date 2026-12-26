package com.rogan.cloudmail.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.mutableIntStateOf
import com.rogan.cloudmail.data.ComposeSeed
import com.rogan.cloudmail.data.SharedFile
import java.io.File

/**
 * 外部内容进入「写邮件」的入口集合：
 *  - mailto: 链接（点别人发来的邮箱地址、网页上的「给我们发邮件」）
 *  - 系统分享面板（分享文字/链接/图片/文件 → 选缘由）
 *  - 选中文字菜单（复制/分享/全选那个浮条 → 更多 → 缘由）
 * 全部解析成 ComposeSeed，写邮件页一打开就把收件人/主题/正文/附件填好，用户直接改、直接发。
 */
object ComposeSeedBridge {
    /** 0 表示还没有内容；每次有新内容 +1，写邮件页据此重新取一次 */
    val version = mutableIntStateOf(0)

    private var pending: ComposeSeed? = null

    fun push(seed: ComposeSeed) {
        pending = seed
        version.intValue = version.intValue + 1
    }

    fun consume(): ComposeSeed? = pending.also { pending = null }

    fun peek(): Boolean = pending != null
}

/** 把外部 intent 解析成写邮件页要的内容；附件会立刻复制到应用私有目录，避免授权过期读不到 */
object SharedIntake {

    const val ACTION_PROCESS_TEXT = "android.intent.action.PROCESS_TEXT"

    fun parse(ctx: Context, intent: Intent?): ComposeSeed? {
        if (intent == null) return null
        return when (intent.action) {
            // 浏览器「发送到邮箱」最常见的写法：ACTION_SENDTO + mailto:，主题/正文却放在
            // EXTRA_SUBJECT / EXTRA_TEXT 里。旧逻辑只解析 URI，等于把主题正文全丢了。
            Intent.ACTION_SENDTO -> parseMailtoIntent(ctx, intent)
            // 有些应用点邮箱地址时发 ACTION_VIEW + mailto:；也有应用发 VIEW + EXTRA_TEXT
            Intent.ACTION_VIEW -> parseMailtoIntent(ctx, intent)
            Intent.ACTION_SEND -> parseSend(ctx, intent)
            Intent.ACTION_SEND_MULTIPLE -> {
                val list: List<Uri> = runCatching {
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.filterNotNull().orEmpty()
                }.getOrDefault(emptyList())
                parseSend(ctx, intent, multiple = list)
            }
            ACTION_PROCESS_TEXT -> {
                // 选中文字菜单：标准字段是 EXTRA_PROCESS_TEXT，但个别 ROM/输入法会把它放进
                // EXTRA_TEXT 或 ClipData；三个地方都读，避免用户点了只看到“没读懂”。
                val t = listOfNotNull(
                    charSequenceExtra(intent, Intent.EXTRA_PROCESS_TEXT),
                    charSequenceExtra(intent, Intent.EXTRA_TEXT),
                    clipText(intent)
                ).firstOrNull { it.isNotBlank() }.orEmpty()
                if (t.isBlank()) null else ComposeSeed(body = t.trim())
            }
            else -> {
                // 兜底：有些分享器把内容塞在 data/ClipData 里，action 却是自定义值
                if (intent.data?.scheme.equals("mailto", true)) parseMailtoIntent(ctx, intent)
                else parseSend(ctx, intent, allowEmpty = false)
            }
        }
    }

    /**
     * mailto: 与 extras 合并。
     *
     * 浏览器/网页的「发送到邮箱」通常两种写法：
     *  1. ACTION_SENDTO + mailto:2437431045@qq.com，主题正文放进 EXTRA_SUBJECT/EXTRA_TEXT
     *  2. mailto:2437431045@qq.com?subject=...&body=...
     * 只解析其中一种都会出现“明明有内容却没读懂”，所以两边都读、两边合并。
     */
    private fun parseMailtoIntent(ctx: Context, intent: Intent): ComposeSeed? {
        val fromUri = parseMailto(intent.data)
        val fromExtra = parseSend(ctx, intent)
        if (fromUri == null) return fromExtra
        if (fromExtra == null) return fromUri
        return fromUri.copy(
            to = (fromUri.to + fromExtra.to).distinct(),
            cc = (fromUri.cc + fromExtra.cc).distinct(),
            bcc = (fromUri.bcc + fromExtra.bcc).distinct(),
            subject = fromUri.subject.ifBlank { fromExtra.subject },
            body = fromUri.body.ifBlank { fromExtra.body },
            files = fromUri.files + fromExtra.files
        )
    }

    /**
     * mailto:2437431045@qq.com?subject=xx&body=yy
     *
     * 注意：mailto: 是 opaque URI，Android 的 Uri.getQueryParameter() 对 opaque URI 会直接
     * 抛 UnsupportedOperationException。以前这里用了它，导致所有 mailto 分享都在外层被
     * runCatching 吞掉，表现就是「没读懂要分享的内容」。这里改成手工拆 query。
     */
    private fun parseMailto(uri: Uri?): ComposeSeed? {
        if (uri == null) return null
        if (!uri.scheme.equals("mailto", true)) return null
        val raw = uri.encodedSchemeSpecificPart.orEmpty()
        val addressPart = raw.substringBefore('?').removePrefix("//").substringBefore('/')
        val queryPart = raw.substringAfter('?', "")
        val params = parseQuery(queryPart)
        val to = splitAddresses(decodeMailto(addressPart)) + params["to"].orEmpty().flatMap(::splitAddresses)
        val cc = params["cc"].orEmpty().flatMap(::splitAddresses)
        val bcc = params["bcc"].orEmpty().flatMap(::splitAddresses)
        return ComposeSeed(
            to = to.distinct(),
            cc = cc.distinct(),
            bcc = bcc.distinct(),
            // 只有一个 subject；以前取 lastOrNull，配合按 ';' 切分，会把 "Hello;World" 截成 World（BUG-35）
            subject = params["subject"].orEmpty().firstOrNull().orEmpty(),
            body = params["body"].orEmpty().joinToString("\n")
        )
    }

    /** 手工解析 query：支持重复键、&/; 分隔，值里的 %26 不会被当成参数分隔符 */
    private fun parseQuery(query: String): Map<String, List<String>> {
        if (query.isBlank()) return emptyMap()
        val out = linkedMapOf<String, MutableList<String>>()
        // RFC 6068 的 hfields 只用 '&' 分隔；以前也按 ';' 切，主题里的分号被截断、和正文口径不一致（BUG-35）
        query.split('&').forEach { pair ->
            if (pair.isBlank()) return@forEach
            val key = decodeQuery(pair.substringBefore('=')).trim().lowercase()
            if (key.isBlank()) return@forEach
            // to/cc/bcc 是地址，+ 是合法的 plus addressing，不能解成空格（BUG-35）
            val value = if (key in setOf("to", "cc", "bcc")) decodeMailto(pair.substringAfter('=', ""))
            else decodeQuery(pair.substringAfter('=', ""))
            out.getOrPut(key) { mutableListOf() }.add(value)
        }
        return out
    }

    /** 地址里的 + 是合法的（plus addressing），不能按普通 query 把 + 解成空格 */
    private fun decodeMailto(s: String): String = runCatching { Uri.decode(s) }.getOrDefault(s)

    /** 主题/正文用 URL 编码时 + 常代表空格；先还原再 decode */
    private fun decodeQuery(s: String): String =
        runCatching { Uri.decode(s.replace("+", "%20")) }.getOrDefault(s)

    private fun splitAddresses(s: String): List<String> = s
        .split(",", ";", "，", "；")
        // 支持 RFC 6068 的 "显示名 <addr@spec>"：以前整串带着显示名当地址，发送校验报「不是有效邮箱」（BUG-35）
        .map { part ->
            val p = part.trim()
            Regex("<([^<>]+@[^<>]+)>").find(p)?.groupValues?.get(1)?.trim()
                ?: p.removeSurrounding("\"")
        }
        .filter { it.isNotBlank() && it.contains("@") }

    private fun parseSend(
        ctx: Context,
        intent: Intent,
        single: Uri? = null,
        multiple: List<Uri> = emptyList(),
        allowEmpty: Boolean = false
    ): ComposeSeed? {
        val text = directText(intent)
        val subject = extraString(intent, Intent.EXTRA_SUBJECT)
            .ifBlank { extraString(intent, Intent.EXTRA_TITLE) }
            .trim()
        val to = extraAddresses(intent, Intent.EXTRA_EMAIL)
        val cc = extraAddresses(intent, Intent.EXTRA_CC)
        val bcc = extraAddresses(intent, Intent.EXTRA_BCC)
        val uris = linkedSetOf<Uri>()
        single?.let { uris += it }
        multiple.forEach { uris += it }
        // ACTION_SEND 的单附件在 EXTRA_STREAM；有的分享器会误放成 ArrayList，两种都兼容
        runCatching { intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) }.getOrNull()?.let { uris += it }
        runCatching { intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) }
            .getOrNull()?.filterNotNull()?.forEach { uris += it }
        intent.data?.let { d ->
            // 分享一个 http 链接时，data 本身就是正文；文件/内容 URI 才当附件
            if (d.scheme.equals("content", true) || d.scheme.equals("file", true)) uris += d
        }
        clipUris(intent).forEach { uris += it }
        val files = uris.mapNotNull { copyIn(ctx, it) }
        val body = text.ifBlank {
            // 某些分享器只给 data 里的 http 链接
            intent.data?.takeIf { it.scheme.equals("http", true) || it.scheme.equals("https", true) }
                ?.toString().orEmpty()
        }
        if (body.isBlank() && files.isEmpty() && subject.isBlank() && to.isEmpty() && cc.isEmpty() && bcc.isEmpty()) {
            if (!allowEmpty) return null
        }
        return ComposeSeed(
            to = to,
            cc = cc,
            bcc = bcc,
            subject = subject,
            body = body,
            files = files
        )
    }

    /** 任意类型的 extra 转字符串；分享器把 String/Spanned/String[] 塞进来都不至于整条解析崩掉 */
    private fun extraString(intent: Intent, key: String): String {
        val v = runCatching { intent.extras?.get(key) }.getOrNull() ?: return ""
        return when (v) {
            is Array<*> -> v.mapNotNull { it?.toString() }.joinToString("\n")
            is CharSequence -> v.toString()
            else -> v.toString()
        }.trim()
    }

    private fun charSequenceExtra(intent: Intent, key: String): String =
        runCatching { intent.getCharSequenceExtra(key)?.toString() }.getOrNull().orEmpty()

    /** EXTRA_TEXT / EXTRA_HTML_TEXT / ClipData 三处取正文；HTML 只取一次并转纯文本 */
    private fun directText(intent: Intent): String {
        charSequenceExtra(intent, Intent.EXTRA_TEXT).takeIf { it.isNotBlank() }?.let { return it }
        val html = charSequenceExtra(intent, Intent.EXTRA_HTML_TEXT)
        if (html.isNotBlank()) htmlToPlain(html).takeIf { it.isNotBlank() }?.let { return it }
        return clipText(intent)
    }

    private fun clipText(intent: Intent): String {
        val clip = intent.clipData ?: return ""
        val out = StringBuilder()
        for (i in 0 until clip.itemCount) {
            val item = clip.getItemAt(i)
            item.text?.toString()?.takeIf { it.isNotBlank() }?.let {
                if (out.isNotEmpty()) out.append('\n')
                out.append(it)
            }
            if (out.isEmpty()) {
                item.htmlText?.let { htmlToPlain(it.toString()).takeIf { t -> t.isNotBlank() } }?.let {
                    out.append(it)
                }
            }
            if (out.isEmpty()) {
                item.uri?.toString()?.takeIf { u ->
                    u.startsWith("http://", true) || u.startsWith("https://", true)
                }?.let { out.append(it) }
            }
        }
        return out.toString()
    }

    private fun clipUris(intent: Intent): List<Uri> {
        val clip = intent.clipData ?: return emptyList()
        val out = mutableListOf<Uri>()
        for (i in 0 until clip.itemCount) {
            val u = clip.getItemAt(i).uri ?: continue
            if (u.scheme.equals("content", true) || u.scheme.equals("file", true)) out += u
        }
        return out
    }

    /** EXTRA_EMAIL/CC/BCC 可能是 String[]、String、ArrayList；统一拆成地址 */
    private fun extraAddresses(intent: Intent, key: String): List<String> {
        val v = runCatching { intent.extras?.get(key) }.getOrNull() ?: return emptyList()
        val raw = when (v) {
            is Array<*> -> v.mapNotNull { it?.toString() }
            is Iterable<*> -> v.mapNotNull { it?.toString() }
            else -> listOf(v.toString())
        }
        return raw.flatMap { it.split(",", ";", "，", "；") }
            .map { it.trim() }
            .filter { it.contains("@") }
            .distinct()
    }

    private fun htmlToPlain(html: String): String = html
        .replace(Regex("(?i)<br\\s*/?>"), "\n")
        .replace(Regex("(?i)</p\\s*>"), "\n\n")
        .replace(Regex("(?s)<[^>]+>"), "")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .trim()

    /** 复制到 filesDir：分享方给的临时读权限随时会失效，复制一份最稳 */
    private fun copyIn(ctx: Context, uri: Uri): SharedFile? = runCatching {
        val name = displayName(ctx, uri)
        val mime = ctx.contentResolver.getType(uri) ?: guessMime(name)
        // 复制前先看大小：以前 2GB 视频也会先全量复制进私有目录，把 /data 写满以后
        // 才在写信页被附件上限拦住（BUG-36）。普通附件上限 20~50MB，这里按 60MB 预检。
        val declared = runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
            } ?: -1L
        }.getOrDefault(-1L)
        if (declared > 60L * 1024 * 1024) {
            copySkipNote = "「$name」有 ${declared / (1024 * 1024)}MB，超过普通邮件附件上限（约 20~50MB），没有复制进来"
            return null
        }
        val safe = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(80).ifBlank { "shared_file" }
        // 同一毫秒分享多张图会撞名互相覆盖（BUG-42），用自增序号保证唯一
        val seq = java.util.concurrent.atomic.AtomicInteger(0)
        val dst = File(ctx.filesDir, "share_${System.currentTimeMillis()}_${seq.incrementAndGet()}_$safe")
        // SIZE 查不到时常给 -1，以前直接放行 → 网盘/相册的大文件照样全量复制把 /data 写满（BUG-41）。
        // 改成边复制边计数，硬上限 60MB，超了立刻中止并删掉半截。
        val capBytes = 60L * 1024 * 1024
        val copied = runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { ins ->
                dst.outputStream().use { os ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > capBytes) throw IllegalStateException("too large")
                        os.write(buf, 0, n)
                    }
                }
            } != null
        }.getOrDefault(false)
        if (!copied) {
            dst.delete()
            if (declared < 0) copySkipNote = "「$name」超过 60MB 或读取中断，没有复制进来"
            return null
        }
        if (dst.length() <= 0) {
            dst.delete()
            return null
        }
        SharedFile(dst.name, dst.absolutePath, mime, name)
    }.getOrNull()

    /** 分享文件因超限被跳过时的提示，由写信页取走后清空 */
    var copySkipNote: String? = null

    private fun displayName(ctx: Context, uri: Uri): String = displayNameOf(ctx, uri)
}

/**
 * 取文件在选择器/分享来源里的真实文件名（"合同.pdf"），拿不到再退回路径末段。
 *
 * 写邮件加附件以前一律用 img_17123.../file_17123... 当名字：收件人看到的附件名是一串时间戳，
 * 自己回头看草稿也认不出哪个是哪个。现在本地副本仍用随机名（避免重名覆盖），显示名一律用真实文件名。
 */
fun displayNameOf(ctx: Context, uri: Uri): String {
    runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0)?.takeIf { it.isNotBlank() }?.let { return it } }
    }
    return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "shared_file"
}
