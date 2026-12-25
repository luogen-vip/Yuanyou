package com.rogan.cloudmail.ui

import android.os.Environment
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.rogan.cloudmail.data.Account
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

fun fmtTime(millis: Long, now: Long = System.currentTimeMillis()): String {
    val diff = now - millis
    return when {
        // 刚收到的邮件直接显示“刚刚/N分钟前”，用户一眼看出是最新邮件；过一会儿自动变成具体时间
        diff < 60_000L -> "刚刚"
        diff < 60_000L * 60 -> "${diff / 60_000L}分钟前"
        isSameDay(now, millis) ->
            SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(millis))
        isSameDay(now - 86_400_000L, millis) -> "昨天"
        else -> SimpleDateFormat("yyyy/MM/dd", Locale.getDefault()).format(Date(millis))
    }
}

fun fmtFull(millis: Long): String =
    SimpleDateFormat("yyyy年MM月dd日 HH:mm", Locale.getDefault()).format(Date(millis))

private fun isSameDay(a: Long, b: Long): Boolean {
    val c1 = Calendar.getInstance().apply { timeInMillis = a }
    val c2 = Calendar.getInstance().apply { timeInMillis = b }
    return c1.get(Calendar.YEAR) == c2.get(Calendar.YEAR) &&
            c1.get(Calendar.DAY_OF_YEAR) == c2.get(Calendar.DAY_OF_YEAR)
}

/** 头像：优先自定义图片，否则显示首字 */
@Composable
fun Avatar(acc: Account, size: Dp = 40.dp) {
    Box(
        modifier = Modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        if (acc.avatarPath != null && File(acc.avatarPath).exists()) {
            AsyncImage(
                model = File(acc.avatarPath), contentDescription = null,
                modifier = Modifier.size(size).background(MaterialTheme.colorScheme.primary, CircleShape),
                contentScale = ContentScale.Crop
            )
        } else {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary) {
                Box(modifier = Modifier.size(size), contentAlignment = Alignment.Center) {
                    Text(
                        (acc.nickname.ifBlank { acc.email }).take(1),
                        color = Color(0xFF23150A), fontWeight = FontWeight.Bold,
                        fontSize = (size.value / 2).sp
                    )
                }
            }
        }
    }
}

@Composable
fun AvatarOf(name: String, avatarPath: String?, size: Dp = 40.dp) {
    Box(modifier = Modifier.size(size), contentAlignment = Alignment.Center) {
        if (avatarPath != null && File(avatarPath).exists()) {
            AsyncImage(
                model = File(avatarPath), contentDescription = null,
                modifier = Modifier.size(size).background(MaterialTheme.colorScheme.secondary, CircleShape),
                contentScale = ContentScale.Crop
            )
        } else {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondary) {
                Box(modifier = Modifier.size(size), contentAlignment = Alignment.Center) {
                    Text(name.take(1), color = Color(0xFF10201B), fontWeight = FontWeight.Bold,
                        fontSize = (size.value / 2).sp)
                }
            }
        }
    }
}

/**
 * 发件人「真实头像」：
 *  - 自己给联系人存过头像 → 用本地图片；
 *  - QQ / Foxmail 的数字账号 → 取 QQ 头像(公开接口，命中率高)；
 *  - 其他邮箱 → 取 Gravatar(用邮箱 MD5，公开、免登录)，没有再退到 Cravatar 国内镜像；
 *  - 全都取不到(或离线) → 回落到首字母头像，和原来一致。
 * 取图走 Coil：内存 + 磁盘双缓存，滚动列表不会反复请求；失败也不会反复重试。
 */
@Composable
fun SenderAvatar(name: String, email: String, size: Dp = 40.dp, avatarPath: String? = null) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val domain = remember(email) { email.substringAfter("@", "").trim().lowercase() }
    // 机构/企业发件人：域名有官方 logo 就先显示 logo，别去 Gravatar 空跑两轮(对方根本没注册)
    val institutional = remember(email) { isInstitution(email) }
    val urls = remember(email) { if (institutional) emptyList() else avatarUrlsOf(email) }
    var idx by remember(email) { mutableIntStateOf(0) }
    var brand by remember(email) { androidx.compose.runtime.mutableStateOf<android.graphics.Bitmap?>(null) }
    androidx.compose.runtime.LaunchedEffect(domain) {
        if (domain.isBlank()) return@LaunchedEffect
        // 首次失败多半是网络抖了一下，静默重试两次，不让用户永远停在首字母上
        repeat(3) { attempt ->
            val b = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                BrandLogo.load(ctx, domain, ignoreFailCache = attempt > 0)
            }
            if (b != null) { brand = b; return@LaunchedEffect }
            kotlinx.coroutines.delay(1200L + attempt * 1800L)
        }
    }
    Box(modifier = Modifier.size(size), contentAlignment = Alignment.Center) {
        when {
            avatarPath != null && File(avatarPath).exists() ->
                AsyncImage(
                    model = File(avatarPath), contentDescription = null,
                    modifier = Modifier.size(size).clip(CircleShape),
                    contentScale = ContentScale.Crop
                )
            // 机构 logo 优先于其它在线头像
            brand != null -> androidx.compose.foundation.Image(
                bitmap = brand!!.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.size(size).clip(CircleShape),
                contentScale = ContentScale.Crop
            )
            urls.isNotEmpty() && idx < urls.size ->
                coil.compose.SubcomposeAsyncImage(
                    model = urls[idx],
                    contentDescription = null,
                    modifier = Modifier.size(size).clip(CircleShape),
                    contentScale = ContentScale.Crop,
                    loading = { InitialAvatar(name, size) },
                    error = {
                        // 这张取不到就换下一个源；都取不到自然落到首字母头像
                        LaunchedEffect(urls[idx]) { idx += 1 }
                        InitialAvatar(name, size)
                    }
                )
            else -> InitialAvatar(name, size)
        }
    }
}

/**
 * 判断是不是「机构/企业」发件人（微软账号安全通知、银行、快递这类）。
 * 免费邮箱与 QQ 数字号不算，避免把服务商自己的 logo 盖到个人头上。
 */
fun isInstitution(email: String): Boolean {
    val d = email.substringAfter("@", "").trim().lowercase()
    if (d.isBlank() || !d.contains(".")) return false
    if (d in FREEMAIL_DOMAINS) return false
    if (d.endsWith(".qq.com")) return false
    val local = email.substringBefore("@")
    if (local.all { it.isDigit() }) return false // QQ 号 / 纯数字账号走 QQ 头像
    return true
}

@Composable
private fun InitialAvatar(name: String, size: Dp) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondary) {
        Box(modifier = Modifier.size(size), contentAlignment = Alignment.Center) {
            Text(
                name.trim().take(1).ifBlank { "?" },
                color = Color(0xFF10201B), fontWeight = FontWeight.Bold,
                fontSize = (size.value / 2).sp
            )
        }
    }
}

/** 按邮箱推导可用的头像地址(顺序即优先级) */
fun avatarUrlsOf(email: String): List<String> {
    val e = email.trim().lowercase()
    if (e.isBlank() || !e.contains("@")) return emptyList()
    val local = e.substringBefore("@")
    val domain = e.substringAfter("@")
    val out = mutableListOf<String>()
    if ((domain == "qq.com" || domain == "foxmail.com" || domain == "vip.qq.com") &&
        local.isNotEmpty() && local.all { it.isDigit() }
    ) {
        out += "https://q1.qlogo.cn/g?b=sdk&nk=$local&s=160"
    }
    val md5 = runCatching {
        java.security.MessageDigest.getInstance("MD5")
            .digest(e.toByteArray()).joinToString("") { String.format("%02x", it) }
    }.getOrDefault("")
    if (md5.isNotBlank()) {
        out += "https://www.gravatar.com/avatar/$md5?d=404&s=160"
        out += "https://cravatar.cn/avatar/$md5?d=404&s=160"
    }
    return out
}

/** 公共免费邮箱域名：这些域名下的每个用户都不同，取域名 logo 会张冠李戴 */
private val FREEMAIL_DOMAINS = setOf(
    "qq.com", "foxmail.com", "vip.qq.com", "163.com", "126.com", "yeah.net",
    "sina.com", "sina.cn", "sohu.com", "139.com", "189.cn", "21cn.com", "aliyun.com",
    "gmail.com", "googlemail.com", "outlook.com", "hotmail.com", "live.com", "msn.com",
    "yahoo.com", "yahoo.co.jp", "icloud.com", "me.com", "aol.com", "protonmail.com",
    "gmx.com", "mail.ru", "yandex.com", "zoho.com", "fastmail.com", "naver.com", "daum.net"
)

/**
 * 列表摘要清洗。
 * 老数据里摘要可能直接存了 CSS/HTML（形如 `link:link, .link:active{...}`），显示出来像乱码。
 * 这里在展示层再洗一遍：既修新数据，也顺手修历史数据，不用重建数据库。
 */
fun cleanSnippet(raw: String, max: Int = 120): String {
    if (raw.isBlank()) return ""
    var s = raw
    s = s.replace(Regex("(?is)<style[^>]*>.*?</style>"), " ")
    s = s.replace(Regex("(?is)<script[^>]*>.*?</script>"), " ")
    s = s.replace(Regex("(?is)<!--.*?-->"), " ")
    // 裸露的 CSS 规则块直接丢掉（有 { } 且含 : 与 ; 的片段基本只可能是样式）
    if (s.contains("{") && s.contains("}")) {
        s = s.replace(Regex("(?s)[^{}<]{0,200}\\{[^{}]{0,2000}\\}"), " ")
    }
    s = s.replace(Regex("(?i)<br\\s*/?>"), " ")
    s = s.replace(Regex("(?i)</p>"), " ")
    s = s.replace(Regex("<[^>]+>"), " ")
    s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
        .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
    s = s.replace(Regex("\\s+"), " ").trim()
    // 还是明显像 CSS 的（大量冒号分号）就干脆不显示摘要
    val punct = s.count { it == ':' || it == ';' || it == '{' || it == '}' }
    if (s.length > 8 && punct * 4 > s.length) return ""
    return s.take(max)
}

/** 显示名清洗：去掉重复的同一名字（"罗根 罗根"）、去掉夹在里面的邮箱地址 */
fun prettyName(raw: String, email: String = ""): String {
    var s = raw.trim()
    if (s.isBlank()) s = email.substringBefore("@")
    if (email.isNotBlank()) s = s.replace(email, " ").trim()
    val parts = s.split(Regex("\\s+")).filter { it.isNotBlank() }
    val dedup = ArrayList<String>()
    for (p in parts) if (dedup.lastOrNull() != p) dedup.add(p)
    val out = dedup.joinToString(" ").trim()
    return out.ifBlank { email.substringBefore("@").ifBlank { "未知发件人" } }
}

fun displayName(remark: String?, email: String, fallbackName: String = "") =
    remark?.takeIf { it.isNotBlank() } ?: fallbackName.ifBlank { email }

val emailRegex = Regex("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")

/** 判断是否为系统退信(DSN)：发件人是 mailer-daemon/postmaster，或主题命中常见退信关键词。
 *  退信说明对方地址/域名可能不存在或已满/拒收——列表、详情、通知都要明确提示，
 *  不能像普通新邮件一样只显示发件人(否则用户以为发送成功，其实是被退回了) */
fun isBounceMail(fromAddr: String, subject: String): Boolean {
    // 1) 系统退信人：这一条最可靠，退信几乎都来自这几个地址
    val sys = fromAddr.contains("mailer-daemon", true) ||
            fromAddr.contains("mail-daemon", true) ||
            fromAddr.contains("postmaster", true)
    if (sys) return true
    // 2) 主题模板：必须是退信专用的完整措辞。
    //    以前把裸「退回」「退信」当关键词，用户写「退货退回地址」「退信说明」也会被误标成退信，
    //    详情页顶部直接挂红字「邮件未真正送达」，把正常邮件吓一跳。
    val s = subject.trim()
    if (s.isEmpty()) return false
    fun has(vararg p: String) = p.any { s.contains(it, true) }
    return has(
        "undeliverable", "undelivered mail", "undelivered message",
        "mail delivery failed", "mail delivery subsystem", "mail delivery system",
        "delivery status notification", "delivery failure", "returned mail", "failure notice",
        "投递失败", "发送失败通知", "退信通知", "无法投递"
    )
}

/** 从退信正文解析出具体失败原因(中文说明)：域名不存在/收件地址不存在/邮箱已满/被拒收/暂时无法连接。
 *  邮件协议下 SMTP 服务器先受理、之后才异步回发退信(DSN)，所以"已发送"并不代表真的送达；
 *  APP 收到退信后用这个函数把服务器给的英文错误翻译成用户看得懂的原因 */
fun bounceReason(body: String): String {
    // 去 HTML 标签/压缩空白，只留纯文本再匹配关键词
    val b = body.replace(Regex("<[^>]{1,300}>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace(Regex("\\s+"), " ")
    fun has(p: String): Boolean = runCatching { Regex(p, RegexOption.IGNORE_CASE).containsMatchIn(b) }.getOrDefault(false)
    return when {
        // 1. 域名问题最优先：@ 后面的域名根本不存在/DNS 解析不到
        has("Host or domain name not found|Name or service not known|domain not found|" +
                "domain [^. ]{1,60} (?:does not |)exist|unknown domain|NXDOMAIN|" +
                "no.{0,15}(?:MX|mail exchanger)|DNS Lookup Failed|unrouteable address") ->
            "收件域名不存在或无法解析（请核对邮箱 @ 后面的部分是否写错）"
        // 2. 收件账号不存在（550 user unknown 是最常见的退信）
        has("user unknown|unknown user|unknown recipient|no such (?:user|mailbox|address|recipient)|" +
                "user (?:not found|doesn't exist|does not exist)|recipient (?:not found|unknown|rejected)|" +
                "address (?:does not exist|not exist|rejected|invalid)|invalid (?:recipient|mailbox|address)|" +
                "bad destination|non-?existent|mailbox unavailable|recipient deferred|" +
                "address not found|mailbox not found|not our customer") ->
            "收件邮箱地址不存在（对方服务器确认没有这个账号）"
        // 3. 邮箱已满
        has("quota|mailbox (?:is )?full|over ?quota|insufficient (?:storage|system storage)|storage exceeded") ->
            "对方邮箱已满，暂时收不下新邮件"
        // 4. 被拒收/被判为垃圾邮件
        has("spam|blacklist|black ?list|block ?list|blocked|banned|policy|denied|refused|" +
                "not allowed|security|authentication|filter") ->
            "被对方服务器拒收（可能被判为垃圾邮件或被对方策略拦截）"
        // 5. 临时故障（4xx 类：稍后服务器会自动重试投递）
        has("timed? ?out|time ?out|connection (?:refused|failed|reset|dropped)|unreachable|" +
                "temporar|try (?:again )?later|greylist|deferr|\\b4\\d\\d\\b") ->
            "对方服务器暂时无法连接，系统稍后会自动重试投递"
        // 6. 其他永久失败(5xx)
        has("\\b5\\d\\d\\b") ->
            "对方服务器拒绝接收（错误码 5xx，邮件未送达）"
        else -> "对方服务器退回了邮件（未能成功送达）"
    }
}

/** 从退信正文里提取失败的收件地址(第一条 @ 地址)，找不到返回 null */
fun bounceFailedAddr(body: String): String? {
    // 先把 <foo@bar.com> 里的邮箱原样保留，再剥其它 HTML 标签；
    // 以前一刀切删掉所有 <...>，恰好把退信正文里最关键的失败地址也删了。
    val keepMail = body.replace(Regex("<([^<>\\s]{3,320})>")) { m ->
        if (m.groupValues[1].contains('@')) " ${m.groupValues[1]} " else " "
    }
    val b = keepMail.replace(Regex("</?[A-Za-z][^>]{0,300}>"), " ")
    return Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}").find(b)?.value
}

/**
 * 保存附件/图片到手机(真正能被相册/文件管理器看到的公共目录)：
 * - 图片 → 相册 Pictures/Yuanyou(系统图库立刻能看到)
 * - 视频/文档/压缩包等 → 下载 Download/Yuanyou
 * Android 10+ 走 MediaStore(分区存储，无需存储权限)；Android 9 及以下写公共目录并触发媒体扫描。
 * 之前直接 copy 到 Download 目录：Android 10+ 分区存储下写入失败/或写进了应用沙盒，
 * 提示“已保存成功”但在图库/文件管理器里根本找不到，就是这个原因。
 */
fun saveAttachment(ctx: android.content.Context, src: File, name: String, mime: String): String {
    if (!src.exists() || src.length() == 0L) throw IllegalStateException("文件内容为空，无法保存")
    val safeName = name.ifBlank { "attachment_${System.currentTimeMillis()}" }
    val m = mime.ifBlank { guessMime(safeName) }
    val isImg = m.startsWith("image/")
    val sub = if (isImg) android.os.Environment.DIRECTORY_PICTURES else android.os.Environment.DIRECTORY_DOWNLOADS
    if (android.os.Build.VERSION.SDK_INT >= 29) {
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, safeName)
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE, m)
            put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "$sub/Yuanyou")
            put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = if (isImg) android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        else android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val resolver = ctx.contentResolver
        val uri = resolver.insert(collection, values) ?: throw IllegalStateException("系统未允许创建这个文件")
        val os = resolver.openOutputStream(uri) ?: throw IllegalStateException("无法写入这个文件")
        os.use { out -> src.inputStream().use { it.copyTo(out) } }
        values.clear()
        values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return if (isImg) "已保存到相册 Pictures/Yuanyou：$safeName（打开图库「最近」即可看到）"
        else "已保存到 下载/Yuanyou 文件夹：$safeName（用文件管理器打开「下载」即可看到）"
    } else {
        val dir = File(Environment.getExternalStoragePublicDirectory(sub), "Yuanyou").apply { mkdirs() }
        var out = File(dir, safeName)
        var i = 1
        while (out.exists()) {
            val base = safeName.substringBeforeLast('.')
            val ext = safeName.substringAfterLast('.', "")
            out = File(dir, "${base}_$i.${ext.ifBlank { "bin" }}")
            i++
        }
        src.inputStream().use { ins -> out.outputStream().use { ins.copyTo(it) } }
        runCatching { android.media.MediaScannerConnection.scanFile(ctx, arrayOf(out.absolutePath), arrayOf(m), null) }
        return "已保存：${out.absolutePath}"
    }
}


/* ==================== 已读回执（MDN）中文呈现 ====================
   已读回执本质是一封带 RFC 822 头部的回执邮件，正文就是
   Reporting-UA / Final-Recipient / Original-Message-ID / Disposition 这几行英文。
   直接把它当普通邮件渲染，用户只能看到一堆看不懂的英文头 ——
   这里识别出来，换成一张中文回执卡：谁读了、读的是哪封、什么时候、用的什么客户端。 */

fun isMdnMail(m: com.rogan.cloudmail.data.MailMessage): Boolean {
    val sub = m.subject.trim()
    val body = m.bodyHtml
    val prefix = sub.startsWith("已读:") || sub.startsWith("已读：") || sub.startsWith("Read:", true)
    // 收紧判定：必须同时具备回执头的三个关键字段，且回执头出现在正文开头；
    // 不能只因为正文提到 Final-Recipient 就把整封信替换成回执卡（讨论回执/转发回执的普通邮件会被误伤）
    val hasAll = body.contains("Reporting-UA", true) &&
        body.contains("Final-Recipient", true) &&
        (body.contains("Disposition", true) || body.contains("Disposition-Notification", true))
    // 正文经 extractBody 一定被包进 <pre>…</pre>，直接 startsWith("Reporting-UA") 永远为假，
    // 判定退化成只看主题前缀。这里先去标签再看开头（BUG-30）
    val headText = body.trimStart()
        .replace(Regex("^<pre[^>]*>", RegexOption.IGNORE_CASE), "")
        .trimStart()
        .take(600)
    val atHead = headText.startsWith("Reporting-UA", true) ||
        headText.startsWith("Disposition-Notification", true)
    return hasAll && (prefix || atHead)
}

private fun mdnField(body: String, key: String): String {
    val plain = body.replace(Regex("<[^>]+>"), "\n")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
    val line = plain.lines().firstOrNull { it.trim().startsWith(key, true) } ?: return ""
    return line.substringAfter(":", "").trim()
}

/** 回执里记录的收件人（通知/列表用） */
fun mdnRecipient(m: com.rogan.cloudmail.data.MailMessage): String =
    mdnField(m.bodyHtml, "Final-Recipient").substringAfter(";").trim()

fun mdnCardHtml(m: com.rogan.cloudmail.data.MailMessage): String {
    val b = m.bodyHtml
    val who = mdnField(b, "Final-Recipient").substringAfter(";").trim().ifBlank {
        m.fromAddr.ifBlank { "对方" }
    }
    val ua = mdnField(b, "Reporting-UA").ifBlank { "对方邮箱客户端" }
    val oid = mdnField(b, "Original-Message-ID").trim('<', '>', ' ')
    val disp = mdnField(b, "Disposition")
    val time = java.text.SimpleDateFormat("yyyy年M月d日 HH:mm", java.util.Locale.CHINA).format(java.util.Date(m.date))
    val read = if (disp.contains("displayed", true) || disp.contains("manual", true)) "已阅读" else "已处理"
    return """
    <div style="font-family:sans-serif;background:#FFFDF8;border:1px solid #E9DCC8;border-radius:14px;padding:18px">
      <div style="font-size:12px;color:#B4601A;letter-spacing:1px">已读回执</div>
      <div style="font-size:19px;font-weight:700;color:#2B2118;margin-top:6px">✓ 对方${read}你发送的邮件</div>
      <div style="height:14px"></div>
      <table style="width:100%;font-size:13px;line-height:26px;color:#4A4036;border-collapse:collapse">
        <tr><td style="width:74px;color:#8A7A68">收件人</td><td>${escXml(who)}</td></tr>
        <tr><td style="color:#8A7A68">阅读时间</td><td>$time</td></tr>
        <tr><td style="color:#8A7A68">阅读客户端</td><td>${escXml(ua)}</td></tr>
        ${if (oid.isNotBlank()) "<tr><td style=\"color:#8A7A68\">原邮件</td><td style=\"word-break:break-all;font-size:11.5px;color:#8A7A68\">${escXml(oid)}</td></tr>" else ""}
      </table>
      <div style="margin-top:12px;font-size:11.5px;color:#A08D78;line-height:20px">
        这是对方邮箱在阅读你的邮件后自动发出的回执，不需要回复。
      </div>
      <details style="margin-top:12px">
        <summary style="font-size:12px;color:#8A6A45">查看原始邮件</summary>
        <pre style="white-space:pre-wrap;word-break:break-all;font-size:11px;color:#6B5B4A;background:#F7F1E7;padding:10px;border-radius:8px;margin-top:8px">${escXml(b.take(60000))}</pre>
      </details>
    </div>
    """.trimIndent()
}
