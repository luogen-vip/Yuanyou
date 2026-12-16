package com.rogan.cloudmail.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * 机构/企业发件人的「官方 logo」。
 *
 * 为什么要自己写：站点图标绝大多数是 `.ico`（微软、银行、快递都是），
 * 系统的 BitmapFactory 不认 ICO，Coil 也就解不出来——这就是"头像一直显示首字母"的真正原因。
 * 这里做了三件事：
 *   1) 直接抓 `域名/favicon.ico`，内置 ICO 解析（PNG 内嵌 与 BMP 两种格式都支持），取最大一张，清晰；
 *   2) 失败换 `www.域名`，再失败用 Yandex 的 favicon 代理（返回 PNG）；
 *   3) 成功结果落盘缓存，第二次打开列表直接读本地，秒出且离线可见。
 * 个人邮箱域名（qq/163/gmail…）不在这里处理，避免把服务商 logo 当成个人头像。
 */
object BrandLogo {

    private val mem = ConcurrentHashMap<String, Bitmap>()
    // 取不到不能永久记住：网络抖一下、并发排队一次没抢到，就会一直显示首字母。
    // 失败只记 3 分钟，之后重新尝试；成功才永久记住。
    private val failAt = ConcurrentHashMap<String, Long>()
    private const val FAIL_TTL_MS = 3 * 60 * 1000L

    /** 大厂 logo 直连地址：这些站点 favicon.ico 会 301 或返回空，直接给确定的图标地址更稳 */
    private val PINNED = mapOf(
        "microsoft.com" to "https://www.microsoft.com/favicon.ico",
        "office.com" to "https://www.microsoft.com/favicon.ico",
        "office365.com" to "https://www.microsoft.com/favicon.ico",
        "live.com" to "https://www.microsoft.com/favicon.ico",
        "outlook.com" to "https://www.microsoft.com/favicon.ico",
        "apple.com" to "https://www.apple.com/favicon.ico",
        "github.com" to "https://github.githubassets.com/favicons/favicon.png",
        "google.com" to "https://www.google.com/favicon.ico",
        "paypal.com" to "https://www.paypal.com/favicon.ico",
        "amazon.com" to "https://www.amazon.com/favicon.ico",
        "alipay.com" to "https://www.alipay.com/favicon.ico",
        "taobao.com" to "https://www.taobao.com/favicon.ico",
        "jd.com" to "https://www.jd.com/favicon.ico",
        "tencent.com" to "https://www.tencent.com/favicon.ico",
        "qq.com" to "https://www.qq.com/favicon.ico",
        "baidu.com" to "https://www.baidu.com/favicon.ico",
        "aliyun.com" to "https://www.aliyun.com/favicon.ico"
    )

    private val client by lazy {
        okhttp3.OkHttpClient.Builder()
            .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun load(ctx: Context, rawDomain: String?, ignoreFailCache: Boolean = false): Bitmap? {
        val d = rawDomain?.trim()?.lowercase()?.removePrefix("www.") ?: return null
        if (d.isBlank() || !d.contains(".")) return null
        if (d in FREEMAIL) return null
        mem[d]?.let { return it }
        if (!ignoreFailCache) failAt[d]?.let { if (System.currentTimeMillis() - it < FAIL_TTL_MS) return null }

        val disk = File(File(ctx.cacheDir, "brandlogo"), d.replace('/', '_') + ".png")
        if (disk.exists()) {
            val b = runCatching { BitmapFactory.decodeFile(disk.absolutePath) }.getOrNull()
            if (b != null) { mem[d] = b; return b }
        }

        // 不再用信号量“抢不到就放弃”：列表里同时冒几十个域名时，抢不到的那几个会被当成永久失败。
        // OkHttp 自带连接池与并发上限(同一 host 最多 5 个)，足够稳。
        var bmp: Bitmap? = null
        for (url in candidates(d)) {
            val bytes = http(url) ?: continue
            val b = decode(bytes) ?: continue
            if (b.width >= 8 && b.height >= 8) { bmp = b; break }
        }
        if (bmp != null) {
            runCatching {
                disk.parentFile?.mkdirs()
                FileOutputStream(disk).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            mem[d] = bmp
            failAt.remove(d)
        } else {
            failAt[d] = System.currentTimeMillis()
        }
        return bmp
    }

    private fun candidates(d: String): List<String> {
        val out = mutableListOf<String>()
        val parts = d.split(".")
        val root = if (parts.size > 2) parts.takeLast(2).joinToString(".") else d
        // 1) 已知大厂：直连确定地址（微软账号安全通知这类子域名 accountprotection.microsoft.com，
        //    自己那个子域名下根本没有 favicon，必须回到 www.microsoft.com 才拿得到四色方块）
        PINNED[d]?.let { out += it }
        PINNED[root]?.let { out += it }
        // 2) 本站点常规位置
        out += "https://$d/favicon.ico"
        out += "https://$d/apple-touch-icon.png"
        out += "https://$d/favicon.png"
        if (d.startsWith("www.")) out += "https://$d/apple-touch-icon-precomposed.png"
        // 3) 子域名退主域名
        if (root != d) {
            out += "https://$root/favicon.ico"
            out += "https://$root/apple-touch-icon.png"
            out += "https://www.$root/favicon.ico"
        } else if (!d.startsWith("www.")) {
            out += "https://www.$d/favicon.ico"
        }
        // 4) 公共图标代理（返回 PNG，不依赖 ICO 解析）
        out += "https://favicon.yandex.net/favicon/$root?size=128"
        out += "https://icons.duckduckgo.com/ip3/$root.ico"
        return out.distinct()
    }

    private fun http(url: String): ByteArray? = runCatching {
        val req = okhttp3.Request.Builder().url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
            .header("Accept", "image/*,*/*;q=0.8")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val body = resp.body ?: return@use null
            if (body.contentLength() > 2_000_000) return@use null
            val b = body.bytes()
            if (b.size < 16) null else b
        }
    }.getOrNull()

    private fun decode(b: ByteArray): Bitmap? {
        // PNG / JPEG / WebP 直接交给系统解
        BitmapFactory.decodeByteArray(b, 0, b.size)?.let { return it }
        return decodeIco(b)
    }

    /** ICO：目录 + 每条目(可能是内嵌 PNG，也可能是 BMP 位图) */
    private fun decodeIco(b: ByteArray): Bitmap? {
        if (b.size < 22) return null
        fun u8(i: Int) = b[i].toInt() and 0xFF
        fun u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
        fun u32(i: Int) = u16(i) or (u16(i + 2) shl 16)
        if (u16(0) != 0 || u16(2) != 1) return null // 保留位 / 类型=1(图标)
        val count = u16(4)
        if (count <= 0) return null

        var bestOff = -1; var bestLen = 0; var bestScore = -1
        for (i in 0 until count) {
            val p = 6 + i * 16
            if (p + 16 > b.size) break
            val w = u8(p).let { if (it == 0) 256 else it }
            val h = u8(p + 1).let { if (it == 0) 256 else it }
            val bpp = u16(p + 6)
            val len = u32(p + 8)
            val off = u32(p + 12)
            if (len <= 0 || off <= 0 || off + len > b.size) continue
            val score = w * h * (if (bpp == 0) 32 else bpp)
            if (score > bestScore) { bestScore = score; bestOff = off; bestLen = len }
        }
        if (bestOff < 0) return null
        val data = b.copyOfRange(bestOff, bestOff + bestLen)

        // 内嵌 PNG
        if (data.size > 8 && data[0] == 0x89.toByte() && data[1] == 0x50.toByte())
            return BitmapFactory.decodeByteArray(data, 0, data.size)

        // BMP(DIB)：补一个 BITMAPFILEHEADER 就能被系统解码
        if (data.size < 40) return null
        val headerSize = data[0].toInt() and 0xFF or ((data[1].toInt() and 0xFF) shl 8) or
            ((data[2].toInt() and 0xFF) shl 16) or ((data[3].toInt() and 0xFF) shl 24)
        if (headerSize < 40) return null
        val bpp = (data[14].toInt() and 0xFF) or ((data[15].toInt() and 0xFF) shl 8)
        val colorsUsed = (data[32].toInt() and 0xFF) or ((data[33].toInt() and 0xFF) shl 8) or
            ((data[34].toInt() and 0xFF) shl 16) or ((data[35].toInt() and 0xFF) shl 24)
        val palette = if (bpp <= 8) (if (colorsUsed == 0) 1 shl bpp else colorsUsed) * 4 else 0
        val offBits = 14 + headerSize + palette
        val out = ByteArrayOutputStream(data.size + 14)
        out.write(byteArrayOf('B'.code.toByte(), 'M'.code.toByte()))
        val fileSize = data.size + 14
        out.write(byteArrayOf(
            (fileSize and 0xFF).toByte(), (fileSize shr 8 and 0xFF).toByte(),
            (fileSize shr 16 and 0xFF).toByte(), (fileSize shr 24 and 0xFF).toByte(),
            0, 0, 0, 0
        ))
        out.write(byteArrayOf(
            (offBits and 0xFF).toByte(), (offBits shr 8 and 0xFF).toByte(),
            (offBits shr 16 and 0xFF).toByte(), (offBits shr 24 and 0xFF).toByte()
        ))
        out.write(data)
        val bmpBytes = out.toByteArray()
        // ICO 里的 DIB 高度是"图像高 + 掩码高"，是真实高度的两倍；不改会被解成上下两张拼一起。
        val realH = ((data[8].toInt() and 0xFF) or ((data[9].toInt() and 0xFF) shl 8) or
            ((data[10].toInt() and 0xFF) shl 16) or ((data[11].toInt() and 0xFF) shl 24)) / 2
        if (realH > 0) {
            bmpBytes[22] = (realH and 0xFF).toByte()
            bmpBytes[23] = (realH shr 8 and 0xFF).toByte()
            bmpBytes[24] = (realH shr 16 and 0xFF).toByte()
            bmpBytes[25] = (realH shr 24 and 0xFF).toByte()
        }
        val decoded = BitmapFactory.decodeByteArray(bmpBytes, 0, bmpBytes.size) ?: return null
        // 兜底：万一某些机型仍按双倍高解码，直接裁掉下半张
        return if (realH > 0 && decoded.height > realH) {
            runCatching { Bitmap.createBitmap(decoded, 0, 0, decoded.width, realH) }.getOrDefault(decoded)
        } else decoded
    }

    private val FREEMAIL = setOf(
        "qq.com", "foxmail.com", "vip.qq.com", "163.com", "126.com", "yeah.net",
        "sina.com", "sina.cn", "sohu.com", "139.com", "189.cn", "21cn.com", "aliyun.com",
        "gmail.com", "googlemail.com", "outlook.com", "hotmail.com", "live.com", "msn.com",
        "yahoo.com", "yahoo.co.jp", "icloud.com", "me.com", "aol.com", "protonmail.com",
        "gmx.com", "mail.ru", "yandex.com", "zoho.com", "fastmail.com", "naver.com", "daum.net"
    )
}
