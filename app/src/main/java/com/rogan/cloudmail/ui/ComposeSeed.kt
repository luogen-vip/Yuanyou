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
            Intent.ACTION_SENDTO,
            Intent.ACTION_VIEW -> parseMailto(intent.data)
            Intent.ACTION_SEND -> parseSend(ctx, intent, intent.getParcelableExtra(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> {
                val list: List<Uri> = runCatching {
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.filterNotNull().orEmpty()
                }.getOrDefault(emptyList())
                parseSend(ctx, intent, null, list)
            }
            ACTION_PROCESS_TEXT -> {
                val t = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty()
                if (t.isBlank()) null else ComposeSeed(body = t.trim())
            }
            else -> null
        }
    }

    /** mailto:2437431045@qq.com?subject=xx&body=yy */
    private fun parseMailto(uri: Uri?): ComposeSeed? {
        if (uri == null) return null
        if (!uri.scheme.equals("mailto", true)) return null
        val to = uri.schemeSpecificPart.substringBefore("?")
            .split(",", ";")
            .map { it.trim() }
            .filter { it.isNotBlank() && it.contains("@") }
        // 有的客户端把地址放在列表里（mailto:?to=a@b.com）
        val q = { k: String -> uri.getQueryParameter(k)?.trim().orEmpty() }
        val allTo = (to + q("to").split(",", ";").map { it.trim() }).filter { it.contains("@") }.distinct()
        val cc = q("cc").split(",", ";").map { it.trim() }.filter { it.contains("@") }
        val bcc = q("bcc").split(",", ";").map { it.trim() }.filter { it.contains("@") }
        return ComposeSeed(
            to = allTo,
            cc = cc.distinct(),
            bcc = bcc.distinct(),
            subject = q("subject"),
            body = q("body")
        )
    }

    private fun parseSend(
        ctx: Context,
        intent: Intent,
        single: Uri?,
        multiple: List<Uri> = emptyList()
    ): ComposeSeed? {
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
        // 分享网页时经常把标题塞在 EXTRA_SUBJECT / EXTRA_TITLE 里
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
            ?: intent.getStringExtra(Intent.EXTRA_TITLE)
            ?: ""
        val uris = (listOfNotNull(single) + multiple).distinct()
        val files = uris.mapNotNull { copyIn(ctx, it) }
        if (text.isBlank() && files.isEmpty()) return null
        return ComposeSeed(
            to = emptyList(),
            subject = subject.orEmpty(),
            body = text,
            files = files
        )
    }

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
