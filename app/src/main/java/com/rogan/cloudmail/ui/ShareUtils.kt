package com.rogan.cloudmail.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.webkit.WebView
import androidx.core.content.FileProvider
import com.rogan.cloudmail.data.Account
import com.rogan.cloudmail.data.AttInfo
import com.rogan.cloudmail.data.MailMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import kotlin.coroutines.resume

/** 分享/导出工具：系统分享、导出 EML / HTML / 长图、复制摘要、保存到下载文件夹。
 *  导出的文件放在 cacheDir/exports 下，通过 FileProvider 分享给微信/QQ 等(不依赖任何服务器) */
object ShareUtils {

    private fun exportDir(ctx: Context): File = File(ctx.cacheDir, "exports").apply { mkdirs() }

    /** 同名已存在时自动加 -1/-2：同一秒内连点两次导出不会互相覆盖（BUG-57） */
    private fun uniqueOut(ctx: Context, base: String, ext: String): File {
        val dir = exportDir(ctx)
        var f = File(dir, "$base.$ext")
        var i = 1
        while (f.exists()) { f = File(dir, "${base}_$i.$ext"); i++ }
        return f
    }

    private fun safeName(m: MailMessage): String {
        // 精确到秒：只到分钟时，同一封邮件一分钟内导出两次会静默覆盖前一张（BUG-57）
        val t = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date(m.date))
        val base = (m.subject.ifBlank { "邮件" }).take(20).replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
        return "${base}_$t"
    }

    /** 复制邮件摘要/全部内容到剪贴板(主题+发件人+正文纯文本，直接可粘贴到微信/备忘录) */
    fun summaryText(m: MailMessage): String = buildString {
        append("【邮件】${m.subject.ifBlank { "(无主题)" }}\n")
        append("发件人：${m.fromName.ifBlank { m.fromAddr }} <${m.fromAddr}>\n")
        append("时间：${fmtFull(m.date)}\n")
        append("──────────────\n")
        append(htmlToPlain(m.bodyHtml).ifBlank { m.snippet })
    }

    fun copyToClipboard(ctx: Context, text: String, label: String = "cloudmail") {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
    }

    /** 系统分享：弹出微信/QQ 等分享面板，直接把邮件内容发过去 */
    fun shareText(ctx: Context, m: MailMessage) {
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, m.subject.ifBlank { "(无主题)" })
            putExtra(Intent.EXTRA_TEXT, summaryText(m))
        }
        ctx.startActivity(Intent.createChooser(i, "分享邮件"))
    }

    /** 导出 HTML 网页文件：样式与邮件正文一致(内联图片换成真实文件路径)，浏览器直接打开，完全离线 */
    suspend fun exportHtml(ctx: Context, m: MailMessage): File = withContext(Dispatchers.IO) {
        var html = m.bodyHtml.ifBlank { "<p>(无正文内容)</p>" }
        AttInfo.fromJson(m.attachmentsJson).filter { it.isInline && it.cid.isNotBlank() }.forEach { a ->
            if (a.path.isNotBlank() && File(a.path).exists()) html = html.replace(Regex("""cid:${Regex.escape(a.cid)}(?=["')\s>])"""), "file://${a.path}")
        }
        val full = """
            <html><head><meta charset="utf-8"/>
            <meta name="viewport" content="width=device-width, initial-scale=1"/>
            <title>${escXml(m.subject.ifBlank { "(无主题)" })}</title>
            <style>body{font-family:sans-serif;max-width:760px;margin:0 auto;padding:16px;color:#222;word-break:break-word}
            img{max-width:100%;height:auto;border-radius:6px} a{color:#1565C0}
            .hdr{border-bottom:1px solid #e0e0e0;padding-bottom:10px;margin-bottom:14px;color:#666;font-size:14px}</style>
            </head><body>
            <div class="hdr"><b>${escXml(m.subject.ifBlank { "(无主题)" })}</b><br/>
            发件人：${escXml(m.fromName.ifBlank { m.fromAddr })} &lt;${escXml(m.fromAddr)}&gt;<br/>
            收件人：${escXml(m.toAddr)}<br/>${fmtFull(m.date)}</div>
            $html</body></html>
        """.trimIndent()
        val out = uniqueOut(ctx, safeName(m), "html")
        out.writeText(full)
        out
    }

    /** 导出 EML 标准邮件文件(Outlook/Thunderbird/Windows Mail 可直接打开)。
     *  内联图片转 base64 嵌入，正文样式与 APP 里看到的一致 */
    suspend fun exportEml(ctx: Context, m: MailMessage, acc: Account?): File = withContext(Dispatchers.IO) {
        val atts = AttInfo.fromJson(m.attachmentsJson)
        val boundary = "----cloudmail-boundary-${System.currentTimeMillis()}"
        val sb = StringBuilder()
        // messageId 入库时已自带尖括号，再包一层会变成 <<xxx@host>>（非法头，Outlook/Thunderbird 解析出错）
        val mid = m.messageId.ifBlank { "local-${System.currentTimeMillis()}@cloudmail" }
        sb.append("Message-ID: ${if (mid.startsWith("<")) mid else "<$mid>"}\r\n")
        sb.append("Date: ${SimpleDateFormat("EEE, d MMM yyyy HH:mm:ss Z", Locale.US).format(Date(m.date))}\r\n")
        sb.append("From: ${mimeHeader(m.fromName.ifBlank { m.fromAddr })} <${m.fromAddr}>\r\n")
        if (m.toAddr.isNotBlank()) sb.append("To: ${mimeHeader(m.toAddr)}\r\n")
        if (m.ccAddr.isNotBlank()) sb.append("Cc: ${m.ccAddr}\r\n")
        if (m.bccAddr.isNotBlank()) sb.append("Bcc: ${m.bccAddr}\r\n")
        sb.append("Subject: ${mimeHeader(m.subject.ifBlank { "(无主题)" })}\r\n")
        sb.append("MIME-Version: 1.0\r\n")
        sb.append("Content-Type: multipart/related; boundary=\"$boundary\"\r\n\r\n")

        val html = m.bodyHtml.ifBlank { "<p>(无正文内容)</p>" }
        sb.append("--$boundary\r\n")
        sb.append("Content-Type: text/html; charset=utf-8\r\n")
        sb.append("Content-Transfer-Encoding: 8bit\r\n\r\n")
        sb.append(html.replace("\r\n", "\n").replace("\n", "\r\n"))
        sb.append("\r\n")

        val out = uniqueOut(ctx, safeName(m), "eml")
        // 流式写 base64：以前 File.readBytes() + encodeToString + StringBuilder 会把
        // 「附件大小 × 3」同时驻留内存，导出上百 MB 邮件直接 OOM。
        /** MIME 头参数：ASCII 名字用引号包裹并转义引号/反斜杠；非 ASCII 走 RFC 2231（filename*=UTF-8''…），
         *  否则 Outlook/Thunderbird 打开导出的 EML 时附件名乱码，含引号的名字还会直接把头写坏（BUG-37） */
        fun mimeParam(key: String, raw: String): String {
            val clean = raw.ifBlank { "attachment" }
            val ascii = clean.all { it.code in 32..126 }
            return if (ascii) {
                "$key=\"" + clean.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
            } else {
                val enc = java.net.URLEncoder.encode(clean, "UTF-8").replace("+", "%20")
                "$key*=UTF-8''$enc"
            }
        }
        java.io.FileOutputStream(out).buffered().use { fos ->
            val writer = java.io.OutputStreamWriter(fos, Charsets.UTF_8)
            writer.write(sb.toString()); writer.flush()
            fun part(a: AttInfo, inline: Boolean) {
                val f = File(a.path)
                if (!f.exists() || f.length() <= 0L) return
                writer.write("--$boundary\r\n")
                writer.write("Content-Type: ${a.mime.ifBlank { "application/octet-stream" }}; ${mimeParam("name", a.name)}\r\n")
                writer.write("Content-Transfer-Encoding: base64\r\n")
                if (inline) writer.write("Content-ID: <${a.cid}>\r\n")
                writer.write("Content-Disposition: ${if (inline) "inline" else "attachment"}; ${mimeParam("filename", a.name)}\r\n\r\n")
                writer.flush()
                writeBase64(f, fos)
                fos.write("\r\n".toByteArray())
            }
            atts.filter { it.isInline && it.cid.isNotBlank() && File(it.path).exists() }.forEach { part(it, true) }
            atts.filter { !it.isInline && File(it.path).exists() }.forEach { part(it, false) }
            writer.write("--$boundary--\r\n"); writer.flush()
        }
        out
    }

    /** 57 字节 → 76 个 base64 字符（MIME 标准行宽），逐块读写，不把整个附件读进内存 */
    private fun writeBase64(f: File, out: java.io.OutputStream) {
        val enc = java.util.Base64.getEncoder()
        val buf = ByteArray(57)
        f.inputStream().buffered().use { ins ->
            while (true) {
                var n = 0
                while (n < buf.size) {
                    val r = ins.read(buf, n, buf.size - n)
                    if (r < 0) break
                    n += r
                }
                if (n <= 0) break
                val line = enc.encodeToString(if (n == buf.size) buf else buf.copyOf(n))
                out.write(line.toByteArray(Charsets.US_ASCII))
                out.write("\r\n".toByteArray())
                if (n < buf.size) break
            }
        }
    }

    private fun mimeHeader(s: String): String =
        if (s.all { it.code in 33..126 }) s else "=?UTF-8?B?${Base64.getEncoder().encodeToString(s.toByteArray())}?="

    /** 用系统分享面板把导出的文件发给微信/QQ(不需要服务器) */
    fun shareFile(ctx: Context, f: File, mime: String): Boolean {
        return runCatching {
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f)
            val i = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(Intent.createChooser(i, "分享「${f.name}」"))
            true
        }.getOrDefault(false)
    }

    /** 打开导出的文件(HTML 用浏览器打开) */
    fun openFile(ctx: Context, f: File, mime: String): Boolean {
        return runCatching {
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f)
            val i = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(i)
            true
        }.getOrDefault(false)
    }

    /** 保存文件到手机(不需要存储权限)：
     *  - 图片 → MediaStore.Images(Pictures/Yuanyou)，图库里能直接看到；
     *  - 视频 → MediaStore.Video(Movies/Yuanyou)；
     *  - 其他文件 → MediaStore.Downloads(Download/Yuanyou)，文件管理器里能找到。
     *  之前用 File API 直接写公共 Download 目录，Android 10+ 有限制，容易“提示保存成功但实际没写进去”；
     *  现在全部走 MediaStore，写入成功才提示成功，失败会给出真实原因 */
    fun saveToDownloads(ctx: Context, f: File, mime: String, displayName: String? = null): String = runCatching {
        val shown = displayName?.takeIf { it.isNotBlank() } ?: f.name
        if (!f.exists() || f.length() == 0L)
            return@runCatching "保存失败：文件不存在或为空(${f.name})，可能是正文还没加载完，请重新打开这封邮件再试"
        val mime2 = mime.ifBlank { guessMime(f.name) }
        val resolver = ctx.contentResolver
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, shown)
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime2)
                put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
            }
            // 按文件类型分门别类落到公共目录：图片进相册、视频进视频库、其它进「下载」，
            // 这样保存完在图库/文件管理器里都能直接看到(不再"提示已保存但找不到")
            val isImg = mime2.startsWith("image/")
            val isVid = mime2.startsWith("video/")
            val uri: android.net.Uri = (if (isImg) {
                values.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Yuanyou")
                resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            } else if (isVid) {
                values.put(android.provider.MediaStore.Video.Media.RELATIVE_PATH, "Movies/Yuanyou")
                resolver.insert(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            } else {
                values.put(android.provider.MediaStore.Downloads.RELATIVE_PATH, "Download/Yuanyou")
                resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            }) ?: throw IllegalStateException("无法创建保存条目")
            // 写入中途失败必须把刚插进 MediaStore 的 IS_PENDING 条目删掉，
            // 否则图库里留下一条永远转圈/打不开的空白项（BUG-58）
            try {
                val os = resolver.openOutputStream(uri) ?: throw IllegalStateException("无法写入文件")
                os.use { outs -> f.inputStream().use { ins -> ins.copyTo(outs) } }
            } catch (e: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
            values.clear()
            values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            when {
                isImg -> "已保存到图库(相册里的 Pictures/Yuanyou)：${shown}"
                isVid -> "已保存到视频库(Movies/Yuanyou)：${shown}"
                else -> "已保存到手机「下载/Yuanyou」文件夹(文件管理器里能找到)：${shown}"
            }
        } else {
            val dir = java.io.File(android.os.Environment.getExternalStoragePublicDirectory(
                android.os.Environment.DIRECTORY_DOWNLOADS), "Yuanyou")
            dir.mkdirs()
            val out = java.io.File(dir, shown)
            f.inputStream().use { ins -> out.outputStream().use { outs -> ins.copyTo(outs) } }
            android.media.MediaScannerConnection.scanFile(ctx, arrayOf(out.absolutePath), arrayOf(mime2), null)
            if (mime2.startsWith("image/")) "已保存到下载/Yuanyou(图库稍后自动收录)：${out.absolutePath}"
            else "已保存到下载/Yuanyou：${out.absolutePath}"
        }
    }.getOrElse {
        val shown = displayName?.takeIf { it.isNotBlank() } ?: f.name
        val dir = File(ctx.getExternalFilesDir(null), "Download").apply { mkdirs() }
        val out = File(dir, shown)
        runCatching { f.inputStream().use { ins -> out.outputStream().use { outs -> ins.copyTo(outs) } } }
        if (out.exists() && out.length() > 0) "已保存到应用文件夹(文件管理器→Android/data/${ctx.packageName}/files/Download)：${shown}"
        else "保存失败：${it.message ?: "未知错误"}，请重试"
    }

    private fun widthPxOf(ctx: Context): Int {
        val density = ctx.resources.displayMetrics.density
        // 上限 1080 物理像素：之前 720dp*density 在高分屏上是 2000+ 像素宽，
        // 乘上长邮件的高度后位图内存过大，易导致下半部分渲染失败留白
        return (720 * density).toInt()
            .coerceAtMost(ctx.resources.displayMetrics.widthPixels * 2)
            .coerceAtMost(1080)
    }

    /** 正文渲染成长图(清晰完整)：把整封邮件(含主题/发件人头部)渲染成一张 PNG。
     *
     *  之前的问题：按内容高度把 WebView 一次性撑到 totalH 再 draw，硬件渲染有纹理尺寸上限，
     *  超出屏幕视口的部分根本没画出来 —— 表现就是“长图很长，但下面一大截是空白”。
     *  现在改成「滚动分块拼接」：WebView 保持屏幕视口高度，逐屏滚动到底，把每一屏画到长图对应位置，
     *  这样内容是真实滚过去的，不会再有空白；内容再长也完整。
     *  另外整图像素总量做了上限保护(过大时等比缩小)，避免超大图 OOM。 */
    suspend fun exportLongImage(ctx: Context, m: MailMessage): File? = withContext(Dispatchers.Main) {
        val inlineAtts = AttInfo.fromJson(m.attachmentsJson).filter { it.isInline && it.cid.isNotBlank() }
        var html = m.bodyHtml.ifBlank { "<p style='color:#999'>(无正文内容)</p>" }
        inlineAtts.forEach { a ->
            if (a.path.isNotBlank() && File(a.path).exists()) html = html.replace(Regex("""cid:${Regex.escape(a.cid)}(?=["')\s>])"""), "file://${a.path}")
        }
        val full = """
            <html><head><meta charset="utf-8"/>
            ${fontFaceCss()}
            <style>body{font-family:sans-serif;padding:16px;color:#222;word-break:break-word;background:#ffffff}
            img{max-width:100%;height:auto;border-radius:6px} a{color:#1565C0}
            .hdr{border-bottom:1px solid #e0e0e0;padding-bottom:10px;margin-bottom:14px;color:#666;font-size:14px}</style></head>
            <body><div class="hdr"><b style="color:#111;font-size:17px">${escXml(m.subject.ifBlank { "(无主题)" })}</b><br/>
            发件人：${escXml(m.fromName.ifBlank { m.fromAddr })} ｜ ${fmtFull(m.date)}</div>$html</body></html>
        """.trimIndent()
        val out = uniqueOut(ctx, safeName(m), "png")
        // 找到当前 Activity 的根布局，把 WebView 挂上去(移到屏幕外)才能真实渲染、真实滚动
        var c: Context = ctx
        var act: android.app.Activity? = null
        while (c is android.content.ContextWrapper) {
            if (c is android.app.Activity) { act = c; break }
            c = c.baseContext
        }
        val root = act?.window?.decorView as? android.view.ViewGroup
        val widthPx = widthPxOf(ctx)
        captureLongImage(ctx, root, full, widthPx, out)
        out.takeIf { it.exists() && it.length() > 0 }
    }

    /** 整页截取：把 WebView 撑到内容全高后用「软件层」一次性画进一张位图。
     *
     *  之前用「逐屏滚动拼接」：WebView 被移到屏幕外、靠 scrollTo 逐屏 draw。
     *  实际在真机上，移出屏幕的 WebView 很多机型直接不绘制，于是导出的长图整张空白或只截到一两屏。
     *  现在改成：视图只隐藏透明度（alpha=0）但仍在布局里，高度设成内容真实高度，
     *  并强制 LAYER_TYPE_SOFTWARE —— 软件渲染没有硬件纹理尺寸上限，一次 draw 就是完整内容。
     *  最后在底部补一条「图片由 缘由 生成」的水印（APP 图标 + 文字），和主流邮箱的长图一致。 */
    private suspend fun captureLongImage(ctx: Context, root: android.view.ViewGroup?, full: String,
                                         widthPx: Int, out: File) {
        val wv = WebView(ctx)
        wv.settings.javaScriptEnabled = false
        wv.settings.allowFileAccess = true
        wv.setBackgroundColor(android.graphics.Color.WHITE)
        wv.isVerticalScrollBarEnabled = false
        wv.isHorizontalScrollBarEnabled = false
        wv.overScrollMode = android.view.View.OVER_SCROLL_NEVER
        // 关键：软件层渲染，超高内容也能整页画出来
        runCatching { wv.setLayerType(android.view.View.LAYER_TYPE_SOFTWARE, null) }
        val vpH = ctx.resources.displayMetrics.heightPixels.coerceAtLeast(600)
        var attached = false
        if (root != null) {
            wv.alpha = 0f                        // 只隐藏，不脱离布局：真正移出屏幕反而不绘制
            root.addView(wv, android.widget.FrameLayout.LayoutParams(widthPx, vpH))
            attached = true
        } else {
            wv.layout(0, 0, widthPx, vpH)
        }
        try {
            val loaded = kotlinx.coroutines.withTimeoutOrNull(20000) {
                suspendCancellableCoroutine { cont ->
                    var lastH = -1
                    var stable = 0
                    var tries = 0
                    fun tick() {
                        tries++
                        val h = wv.contentHeight
                        if (h == lastH) stable++ else { stable = 0; lastH = h }
                        if (stable >= 3 || tries > 60) { if (cont.isActive) cont.resume(Unit) }
                        else wv.postDelayed({ tick() }, 300)
                    }
                    wv.webViewClient = object : android.webkit.WebViewClient() {
                        // 长截图用的是一个独立 WebView，以前没做 file:// 拦截（正文页那边有 S-03）：
                        // 邮件正文是不可信 HTML，可以引用本机私有目录里的任意图片，截出来的长图
                        // 就把这些本地文件带出去了（BUG-30）。这里只放行 assets 与 App 私有目录内的文件。
                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: android.webkit.WebResourceRequest?
                        ): android.webkit.WebResourceResponse? {
                            val u = request?.url?.toString().orEmpty()
                            if (u.startsWith("file://")) {
                                val ok = u.startsWith("file:///android_asset/") ||
                                    u.startsWith("file://" + ctx.filesDir.absolutePath + "/")
                                if (!ok) {
                                    return android.webkit.WebResourceResponse(
                                        "text/plain", "utf-8", java.io.ByteArrayInputStream(ByteArray(0))
                                    )
                                }
                            }
                            return null
                        }

                        override fun onPageFinished(view: WebView, u: String) {
                            view.postDelayed({ tick() }, 400)
                        }
                    }
                    wv.loadDataWithBaseURL("file:///android_asset/", full, "text/html", "utf-8", null)
                }
            }
            if (loaded == null) return
            val scale = wv.scale.takeIf { it > 0f } ?: 1f
            val cssH = wv.contentHeight.coerceIn(300, 200000)
            val fullH = (cssH * scale).toInt().coerceAtLeast(400)
            // 把视图拉到内容全高，再等一帧布局完成
            if (attached) {
                val lp = wv.layoutParams
                lp.height = fullH
                wv.layoutParams = lp
            } else {
                wv.layout(0, 0, widthPx, fullH)
            }
            wv.scrollTo(0, 0)
            kotlinx.coroutines.delay(450)
            // 像素总量封顶，超长邮件等比缩小，避免 OOM 后只剩一张白图
            val maxPixels = 12_000_000L
            var k = 1f
            if (widthPx.toLong() * fullH > maxPixels) {
                k = Math.sqrt(maxPixels.toDouble() / (widthPx.toDouble() * fullH)).toFloat()
            }
            val bmpW = (widthPx * k).toInt().coerceAtLeast(1)
            val bmpH = (fullH * k).toInt().coerceAtLeast(1)
            val content = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
            val cvs = android.graphics.Canvas(content)
            cvs.drawColor(android.graphics.Color.WHITE)
            cvs.scale(k, k)
            wv.draw(cvs)
            // 内容高度估算偏大时（contentHeight 与密度换算不一致），底部会留一大片纯白：
            // 从下往上找到最后一行真正有内容的像素，直接裁掉，保证导出图和正文一样长
            // 逐行像素扫描与 PNG 压缩很重（12MP 1–3 秒），必须离开主线程：
            // 调用方本来就包了 IO，这里是函数内强制 Main 把包裹抵消掉了（BUG-22）
            val trimmedH = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                trimBottomWhite(content, bmpW, bmpH)
            }
            val contentOut = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                if (trimmedH < bmpH && trimmedH > bmpH / 4) {
                    Bitmap.createBitmap(content, 0, 0, bmpW, trimmedH).also { content.recycle() }
                } else content
            }
            val bmpH2 = contentOut.height
            // 底部水印条：细分割线 + APP 图标 + 「图片由 缘由 生成」
            val density = ctx.resources.displayMetrics.density
            val footerH = (66 * density).toInt()
            val finalBmp = Bitmap.createBitmap(bmpW, bmpH2 + footerH, Bitmap.Config.ARGB_8888)
            val fc = android.graphics.Canvas(finalBmp)
            fc.drawColor(android.graphics.Color.WHITE)
            fc.drawBitmap(contentOut, 0f, 0f, null)
            contentOut.recycle()
            drawWatermark(ctx, fc, bmpW, bmpH2, footerH, density)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                out.outputStream().use { finalBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                finalBmp.recycle()
            }
        } catch (_: Throwable) {
            // 渲染失败就交给上层提示，绝不让 APP 崩
        } finally {
            runCatching { if (attached) root?.removeView(wv) }
            runCatching { wv.destroy() }
        }
    }

    /** 从底部往上找最后一行非纯白像素，返回裁剪后的高度（找不到就原样返回） */
    private fun trimBottomWhite(bmp: Bitmap, w: Int, h: Int): Int {
        if (w <= 0 || h <= 0) return h
        val row = IntArray(w)
        var y = h - 1
        var scanned = 0
        while (y > h / 2 && scanned < 4000) {
            bmp.getPixels(row, 0, w, 0, y, w, 1)
            for (px in row) {
                val a = (px ushr 24) and 0xFF
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                if (a > 8 && (r < 250 || g < 250 || b < 250)) return y + 1
            }
            y--; scanned++
        }
        return if (scanned >= 4000) h else y + 1
    }

    /** 长图右下角水印：「图片由 (图标) 缘由 生成」 */
    private fun drawWatermark(ctx: Context, c: android.graphics.Canvas, w: Int, top: Int,
                              footerH: Int, density: Float) {
        val linePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFEDEDED.toInt(); strokeWidth = density
        }
        c.drawLine(0f, top.toFloat(), w.toFloat(), top.toFloat(), linePaint)
        val text = "图片由 缘由 生成"
        val tp = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF9AA0A6.toInt()
            textSize = 13 * density
            textAlign = android.graphics.Paint.Align.RIGHT
            typeface = android.graphics.Typeface.DEFAULT
        }
        val right = w - 16 * density
        val baseline = top + footerH / 2f + tp.textSize / 3f
        c.drawText(text, right, baseline, tp)
        // 文字左边画 APP 图标（和 QQ 邮箱长图同样的「图标 + 生成于」样式）
        runCatching {
            val icon = ctx.applicationInfo.loadIcon(ctx.packageManager)
            val size = (16 * density).toInt()
            val textW = tp.measureText(text)
            val left = (right - textW - 6 * density - size).toInt()
            val t = top + (footerH - size) / 2f
            icon.setBounds(left, t.toInt(), left + size, t.toInt() + size)
            icon.draw(c)
        }
    }
}
