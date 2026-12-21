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
            Intent.ACTION_SENDTO -> parseMailto(intent.data) ?: parseSend(ctx, intent)
            // 有些应用点邮箱地址时发 ACTION_VIEW + mailto:；也有应用发 VIEW + EXTRA_TEXT
            Intent.ACTION_VIEW -> parseMailto(intent.data) ?: parseSend(ctx, intent)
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
                    intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString(),
                    intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString(),
                    clipText(intent)
                ).firstOrNull { it.isNotBlank() }.orEmpty()
                if (t.isBlank()) null else ComposeSeed(body = t.trim())
            }
            else -> {
                // 兜底：有些分享器把内容塞在 data/ClipData 里，action 却是自定义值
                if (intent.data?.scheme.equals("mailto", true)) parseMailto(intent.data)
                else parseSend(ctx, intent, allowEmpty = false)
            }
        }
    }

    /** mailto:2437431045@qq.com?subject=xx&body=yy */
    private fun parseMailto(uri: Uri?): ComposeSeed? {
        if (uri == null) return null
        if (!uri.scheme.equals("mailto", true)) return null
        val to = uri.schemeSpecificPart.substringBefore("?")
            .split(",", ";", "，", "；")
            .map { it.trim() }
            .filter { it.isNotBlank() && it.contains("@") }
        // 有的客户端把地址放在列表里（mailto:?to=a@b.com），且 to 可能出现多次
        val q = { k: String -> uri.getQueryParameter(k)?.trim().orEmpty() }
        val qAll = { k: String ->
            runCatching { uri.getQueryParameters(k) }.getOrDefault(emptyList())
                .flatMap { it.split(",", ";", "，", "；") }
                .map { it.trim() }
                .filter { it.contains("@") }
        }
        val allTo = (to + q("to").split(",", ";", "，", "；").map { it.trim() } + qAll("to"))
            .filter { it.contains("@") }.distinct()
        val cc = (q("cc").split(",", ";", "，", "；").map { it.trim() } + qAll("cc"))
            .filter { it.contains("@") }.distinct()
        val bcc = (q("bcc").split(",", ";", "，", "；").map { it.trim() } + qAll("bcc"))
            .filter { it.contains("@") }.distinct()
        return ComposeSeed(
            to = allTo,
            cc = cc,
            bcc = bcc,
            subject = q("subject"),
            body = q("body")
        )
    }

    private fun parseSend(
        ctx: Context,
        intent: Intent,
        single: Uri? = null,
        multiple: List<Uri> = emptyList(),
        allowEmpty: Boolean = false
    ): ComposeSeed? {
        val text = directText(intent)
        val subject = (intent.getStringExtra(Intent.EXTRA_SUBJECT)
            ?: intent.getCharSequenceExtra(Intent.EXTRA_TITLE)?.toString()
            ?: "").trim()
        val to = extraAddresses(intent, Intent.EXTRA_EMAIL)
        val cc = extraAddresses(intent, Intent.EXTRA_CC)
        val bcc = extraAddresses(intent, Intent.EXTRA_BCC)
        val uris = linkedSetOf<Uri>()
        single?.let { uris += it }
        multiple.forEach { uris += it }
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

    /** EXTRA_TEXT / EXTRA_HTML_TEXT / ClipData 三处取正文；HTML 只取一次并转纯文本 */
    private fun directText(intent: Intent): String {
        intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }?.let { return it }
        val html = intent.getCharSequenceExtra(Intent.EXTRA_HTML_TEXT)?.toString()
            ?: intent.getStringExtra(Intent.EXTRA_HTML_TEXT)
        if (!html.isNullOrBlank()) htmlToPlain(html).takeIf { it.isNotBlank() }?.let { return it }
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
        val v = intent.extras?.get(key) ?: return emptyList()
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
        val safe = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(80).ifBlank { "shared_file" }
        val dst = File(ctx.filesDir, "share_${System.currentTimeMillis()}_$safe")
        ctx.contentResolver.openInputStream(uri)?.use { ins ->
            dst.outputStream().use { ins.copyTo(it) }
        } ?: return null
        if (dst.length() <= 0) {
            dst.delete()
            return null
        }
        SharedFile(dst.name, dst.absolutePath, mime, name)
    }.getOrNull()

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
