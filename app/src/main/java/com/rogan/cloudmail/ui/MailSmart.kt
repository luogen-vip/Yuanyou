package com.rogan.cloudmail.ui

import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import com.rogan.cloudmail.data.MailMessage
import java.util.Calendar
import java.util.Locale

data class SmartEvent(val title: String, val begin: Long, val end: Long, val place: String)

/**
 * 邮件里的“顺手操作”识别：退订、日程、物流、可疑钓鱼。
 * 全部本地正则/规则，不联网、不上传正文；识别不到就不显示按钮。
 */
object MailSmart {

    fun plain(html: String): String {
        var x = html.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
        x = x.replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</tr>|</li>"), "\n")
        x = x.replace(Regex("(?s)<[^>]+>"), " ")
        x = x.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
            .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
        return x.replace('\u00A0', ' ').replace(Regex("[ \\t]+"), " ").trim()
    }

    /** 把正文变成"适合朗读"的纯文本：去标签/脚本/样式、去网址与邮箱地址（念出来没有意义）、
     *  去零宽/控制字符、跳过超长无空格串（base64/哈希/追踪 token），保留正常句子与换行。
     *  HTML、纯文本正文都走这一条路径，保证朗读内容是用户看得到的正文。 */
    fun speakable(body: String): String {
        var t = plain(body)
        t = t.replace(Regex("(?i)data:[^\\s)]{40,}"), " ")
        t = t.replace(Regex("(?i)https?:\\/\\/[^\\s<>\"']+"), " ")
        t = t.replace(Regex("(?i)\\b[\\w.+-]+@[\\w.-]+\\b"), " ")
        t = t.replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]"), "")
        t = t.replace(Regex("[\\u200B-\\u200F\\u202A-\\u202E\\uFEFF\\uFFFD]"), "")
        // 连续 30 个以上无空格字符：base64/token/哈希，整段略过（里面夹中文的除外）
        t = Regex("\\S{30,}").replace(t) { mm ->
            if (mm.value.any { it.code in 0x4E00..0x9FFF }) mm.value else " "
        }
        t = t.replace(Regex("[ \\t]+"), " ")
        t = t.replace(Regex("\\n{3,}"), "\n\n")
        // 纯 HTML 实体残留
        t = t.replace("&nbsp;", " ").replace("&#8203;", "").replace("&zwnj;", "")
        return t.trim()
    }

    /** 邮件底部的退订链接：优先 <a> 文案里带“退订/unsubscribe”的 href */
    fun unsubscribeUrl(m: MailMessage): String? {
        val html = m.bodyHtml
        val anchor = Regex("(?is)<a[^>]+href=[\"']([^\"']+)[\"'][^>]*>(.*?)</a>").findAll(html)
            .firstOrNull { it.groupValues[2].contains("退订", true) || it.groupValues[2].contains("unsubscribe", true) }
            ?.groupValues?.get(1)
        val raw = anchor ?: Regex("(?i)https?://[^\\s\"'<>]+").findAll(html)
            .map { it.value }.firstOrNull { it.contains("unsubscribe", true) || it.contains("optout", true) || it.contains("opt-out", true) }
            ?: return null
        return raw.replace("&amp;", "&").trim().takeIf { it.startsWith("http", true) }
    }

    /** 识别“明天/今天 15:30”“下周一 09:00”“2026年3月5日 09:00”这类时间，生成可直接写入日历的事件 */
    fun event(m: MailMessage): SmartEvent? {
        val text = (m.subject + "\n" + plain(m.bodyHtml)).take(12000)
        fun placeOf(): String =
            Regex("(?:地点|地址|会议室)[:：]\\s*([^\\n，。;；]{2,40})").find(text)?.groupValues?.get(1)?.trim().orEmpty()

        // 相对日期：今天/明天/后天/大后天/周N/下周N + 时间。旧注释宣称支持，正则却只认“X月X日”，
        // 所以“明天 15:30”永远不出「添加到日历」按钮。
        val rel = Regex("(今天|明天|后天|大后天|(?:下)?周[一二三四五六日天])\\s*(?:(上午|下午|晚上|中午)\\s*)?(\\d{1,2})[:：](\\d{2})").find(text)
        if (rel != null) {
            val h0 = rel.groupValues[3].toIntOrNull() ?: return null
            val mi0 = rel.groupValues[4].toIntOrNull() ?: 0
            var h = h0
            val ap = rel.groupValues[2]
            if ((ap == "下午" || ap == "晚上") && h in 1..11) h += 12
            // 中文「晚上12点」是次日 0 点，不是中午 12 点
            if (ap == "晚上" && h == 12) h = 0
            if (ap == "中午" && h < 11) h += 12
            if (h !in 0..23 || mi0 !in 0..59) return null
            val now = Calendar.getInstance()
            val c = (now.clone() as Calendar).apply {
                set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, mi0)
                set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }
            val word = rel.groupValues[1]
            when {
                word == "明天" -> c.add(Calendar.DAY_OF_MONTH, 1)
                word == "后天" -> c.add(Calendar.DAY_OF_MONTH, 2)
                word == "大后天" -> c.add(Calendar.DAY_OF_MONTH, 3)
                word.contains("周") -> {
                    val target = when (word.last()) {
                        '一' -> Calendar.MONDAY; '二' -> Calendar.TUESDAY; '三' -> Calendar.WEDNESDAY
                        '四' -> Calendar.THURSDAY; '五' -> Calendar.FRIDAY; '六' -> Calendar.SATURDAY
                        else -> Calendar.SUNDAY
                    }
                    // 周一为首日换算：中文「下周五」不是本周五，而是下一周的周五。
                    // 旧公式只在 add==0 时 +7，今天周三说“下周五”会错误落到本周五。
                    val cur = (now.get(Calendar.DAY_OF_WEEK) + 5) % 7
                    val tgt = (target + 5) % 7
                    var add = if (word.startsWith("下")) 7 - cur + tgt else (tgt - cur + 7) % 7
                    // 「周五 09:00」而今天正是周五且时间已过：顺延到下周同一星期
                    if (!word.startsWith("下") && add == 0 && c.timeInMillis < now.timeInMillis - 60_000L) add = 7
                    c.add(Calendar.DAY_OF_MONTH, add)
                }
            }
            // “今天 09:00”已经过了就顺延到明天，避免一添加就是过去事件
            if (c.timeInMillis < now.timeInMillis - 60_000L && word == "今天") c.add(Calendar.DAY_OF_MONTH, 1)
            return SmartEvent(m.subject.ifBlank { "邮件日程" }, c.timeInMillis, c.timeInMillis + 60 * 60_000L, placeOf())
        }

        val re = Regex("(?:(20\\d{2})[年./-])?(\\d{1,2})[月./-](\\d{1,2})日?\\s*(?:(上午|下午|晚上|中午)\\s*)?(\\d{1,2})[:：](\\d{2})")
        val hit = re.find(text) ?: return null
        val y = hit.groupValues[1].toIntOrNull()
        val mo = hit.groupValues[2].toIntOrNull() ?: return null
        val d = hit.groupValues[3].toIntOrNull() ?: return null
        var h = hit.groupValues[5].toIntOrNull() ?: return null
        val mi = hit.groupValues[6].toIntOrNull() ?: 0
        val ap = hit.groupValues[4]
        if ((ap == "下午" || ap == "晚上") && h in 1..11) h += 12
        if (ap == "中午" && h < 11) h += 12
        if (mo !in 1..12 || d !in 1..31 || h !in 0..23 || mi !in 0..59) return null
        val now = Calendar.getInstance()
        val c = Calendar.getInstance().apply {
            isLenient = false
            runCatching {
                set(Calendar.YEAR, y ?: now.get(Calendar.YEAR))
                set(Calendar.MONTH, mo - 1); set(Calendar.DAY_OF_MONTH, d)
                set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, mi); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }.onFailure { return null }
        }
        // 非宽松 Calendar 的合法性检查是在读 timeInMillis 时才做的：set() 不会抛。
        // 「2月30日」「平年2月29日」这类组合以前就在这里抛 IllegalArgumentException，
        // 异常从 produceState 协程里冒出、直接让 App 闪退（BUG-01）。取值必须自己兜住。
        val ts = runCatching { c.timeInMillis }.getOrNull() ?: return null
        // 没写年份且日期已过去：认为是明年的同一日期，避免一添加就跑到去年
        if (y == null && ts < System.currentTimeMillis() - 86_400_000L) {
            runCatching { c.add(Calendar.YEAR, 1) }
        }
        val begin = runCatching { c.timeInMillis }.getOrNull() ?: return null
        return SmartEvent(m.subject.ifBlank { "邮件日程" }, begin, begin + 60 * 60_000L, placeOf())
    }

    fun addToCalendar(ctx: Context, e: SmartEvent) {
        val i = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, e.title)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, e.begin)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, e.end)
            if (e.place.isNotBlank()) putExtra(CalendarContract.Events.EVENT_LOCATION, e.place)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { ctx.startActivity(i) }
    }

    /** 顺丰/EMS/京东/四通一达等单号；只在正文出现“快递/运单/物流/单号”时才认 */
    fun trackingNo(m: MailMessage): String? {
        val text = (m.subject + "\n" + plain(m.bodyHtml)).take(12000)
        if (!Regex("快递|物流|运单|包裹|单号|tracking|shipment", RegexOption.IGNORE_CASE).containsMatchIn(text)) return null
        val re = Regex("\\b(?:SF|EMS|JD|YT|YTO|ZTO|STO|YD|JTSD|DEPPON)[A-Z0-9]{8,18}\\b|\\b\\d{12,18}\\b")
        return re.findAll(text).map { it.value }.firstOrNull { it.length >= 10 }
    }

    fun trackingUrl(no: String) = "https://m.kuaidi100.com/result.jsp?nu=" + java.net.URLEncoder.encode(no, "UTF-8")

    /** 轻量钓鱼判断：正文出现账号/密码/银行卡等敏感词，且“可点击的操作链接”域名和发件人域名不一致。
     *  只看 <a href> 的可见链接，不再把正文里的图片、像素、退订/隐私链接也算进去，
     *  避免正常营销邮件、Steam 通知等被误报。 */
    fun suspicious(m: MailMessage): Boolean {
        if (m.folder != "INBOX" || m.fromAddr.isBlank()) return false
        val text = plain(m.bodyHtml)
        val sensitive = Regex("密码|账号|账户|银行卡|验证码|中奖|冻结|解冻|安全中心|立即验证|重新登录|password|verify your account|suspend", RegexOption.IGNORE_CASE)
        if (!sensitive.containsMatchIn(text)) return false
        val senderDomain = normHost(m.fromAddr.substringAfter('@', ""))
        if (senderDomain.isBlank()) return false
        val senderRoot = rootDomain(senderDomain)
        val anchors = Regex("(?is)<a\\b[^>]*href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a>")
            .findAll(m.bodyHtml).map { it.groupValues[1] to stripTags(it.groupValues[2]) }.toList()
        if (anchors.isEmpty()) return false
        val action = Regex("登录|登入|验证|确认|领取|立即|点击|查看|重置|解锁|更新|管理|安全|login|sign in|verify|confirm|click|review|secure|account", RegexOption.IGNORE_CASE)
        val ignoreLabel = Regex("退订|取消订阅|隐私|条款|帮助|客服|反馈|unsubscribe|opt.?out|privacy|terms|help|contact|view in browser|在浏览器", RegexOption.IGNORE_CASE)
        // 只能用"精确的 ESP 自有域名"，不能用 click\..* / links\..* 这类前缀通配：
        // 否则钓鱼页放在 click.bank-verify-xxx.com 就完全不再提示风险（BUG-24）
        val ignoreHost = Regex(
            "(^|\\.)(list-manage\\.com|sendgrid\\.net|mailchimp\\.com|hubspotlinks\\.com|constantcontact\\.com" +
                "|rs6\\.net|mailgun\\.org|cmail\\d*\\.com|mandrillapp\\.com|sparkpostmail\\.com" +
                "|t\\.pstmrk\\.it|mailtrack\\.io|sendibm\\d*\\.com|mktomail\\.com)$",
            RegexOption.IGNORE_CASE
        )
        // 只有“用户会去点的操作链接”才参与判断；图片/退订/隐私/社交图标全部跳过
        return anchors.any { (href, label) ->
            if (!href.startsWith("http://", true) && !href.startsWith("https://", true)) return@any false
            if (ignoreLabel.containsMatchIn(label)) return@any false
            val host = normHost(runCatching { java.net.URI(href).host ?: "" }.getOrDefault(""))
                .substringBefore(':').removePrefix("www.")
            if (host.isBlank() || ignoreHost.containsMatchIn(host)) return@any false
            if (rootDomain(host) == senderRoot) return@any false
            // 正文里有敏感词 + 这个外域链接本身是“登录/验证/领取”等动作，才算可疑
            action.containsMatchIn(label) || action.containsMatchIn(href)
        }
    }

    private fun stripTags(s: String): String = s
        .replace(Regex("(?is)<[^>]+>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&")
        .replace(Regex("\\s+"), " ").trim()

    /** IDN/punycode 归一化：xn-- 与 Unicode 域名必须映射到同一形式再比较，否则同站误报、异站漏报（BUG-24） */
    private fun normHost(raw: String): String {
        val h = raw.trim().lowercase(Locale.US)
        return runCatching { java.net.IDN.toUnicode(h) }.getOrDefault(h)
    }

    private fun rootDomain(host: String): String {
        val h = normHost(host).substringBefore(':').removePrefix("www.")
        val p = h.split('.').filter { it.isNotBlank() }
        if (p.size <= 2) return h
        val last2 = p.takeLast(2).joinToString(".")
        val twoLevel = setOf("co.uk", "com.cn", "net.cn", "org.cn", "com.au", "co.jp", "com.br", "com.tw", "com.hk", "co.kr")
        return if (last2 in twoLevel) p.takeLast(3).joinToString(".") else last2
    }
}
