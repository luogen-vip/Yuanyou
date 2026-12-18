package com.rogan.cloudmail.mail

/**
 * 从邮件主题/正文里提取「验证码/校验码/授权码/OTP」。
 *
 * 设计原则：宁可识别不出，也不能复制错。
 * - 必须出现明确的验证码类关键词，普通数字（金额、日期、电话、订单号）一律不碰
 * - 只取关键词附近 24 个字符内的候选；多个不同候选打平时放弃，不猜
 * - 纯数字 4~8 位、字母数字混合 4~8 位；11 位手机号、12 位以上单号、19xx/20xx 年份直接排除
 */
object OtpDetector {

    private val CN = listOf(
        "验证码", "校验码", "动态验证码", "动态码", "确认码", "安全码",
        "授权码", "激活码", "登录码", "验证代码", "一次性密码", "短信验证码", "邮箱验证码"
    )
    private val EN = listOf(
        "verification code", "security code", "one-time code", "one time code",
        "confirmation code", "verification pin", "one-time password", "otp code", "passcode", "otp"
    )

    private data class Cand(val code: String, val score: Int)

    fun extract(subject: String, html: String): String? {
        val body = plain(html).take(30000)
        val sub = subject.replace(Regex("\\s+"), " ").trim()
        val cands = mutableListOf<Cand>()
        val strong = CN.map { it to 100 } + EN.map { it to 85 }

        fun scan(text: String, isSubject: Boolean) {
            if (text.isBlank()) return
            strong.forEach { (kw, base) ->
                var from = 0
                while (true) {
                    val at = text.indexOf(kw, from, ignoreCase = true)
                    if (at < 0) break
                    from = at + kw.length
                    // 关键词之后：验证码为/是/：123456
                    val after = text.substring(from, (from + 48).coerceAtMost(text.length))
                    var best: Pair<String, Int>? = null
                    tokenRegex.findAll(after).forEach { m ->
                        val gap = m.range.first
                        if (gap <= 24) {
                            val v = normalize(m.value)
                            val q = quality(v, kw, text)
                            if (q > 0) {
                                val sc = base + (if (isSubject) 30 else 0) +
                                    when { gap <= 3 -> 25; gap <= 10 -> 15; else -> 5 } + q
                                if (best == null || sc > best!!.second) best = v to sc
                            }
                        }
                    }
                    // 关键词之前：123456 是您的验证码
                    val before = text.substring((at - 30).coerceAtLeast(0), at)
                    tokenRegex.findAll(before).lastOrNull()?.let { m ->
                        val gap = before.length - m.range.last - 1
                        if (gap <= 8) {
                            val v = normalize(m.value)
                            val q = quality(v, kw, text)
                            if (q > 0) {
                                val sc = base - 10 + (if (isSubject) 30 else 0) + q
                                if (best == null || sc > best!!.second) best = v to sc
                            }
                        }
                    }
                    best?.let { cands += Cand(it.first, it.second) }
                }
            }
        }

        scan(sub, true)
        scan(body, false)
        // 主题只写「验证码」、正文第一行才是数字：把主题和正文拼起来再扫一次
        if (cands.isEmpty() && strong.any { sub.contains(it.first, true) }) scan(sub + "\n" + body, false)
        if (cands.isEmpty()) return null
        val top = cands.maxByOrNull { it.score } ?: return null
        if (top.score < 95) return null
        // 两个不同验证码同分：宁可不出按钮，也不猜错
        val rivals = cands.filter { it.code != top.code && it.score >= top.score }
        if (rivals.isNotEmpty()) return null
        // 同一个码在正文出现多次，加分（避免只提了一次的干扰数字）
        return top.code
    }

    private fun quality(v: String, kw: String, all: String): Int {
        if (v.length !in 4..8) return -100
        if (v.none { it.isDigit() }) {
            // 纯字母：只在中文「验证码」附近才接受（英文 code 附近的单词太容易误判）
            if (kw.any { it.code in 0x4E00..0x9FFF } && v.length in 5..8 && v.all { it.isUpperCase() }) return 5
            return -100
        }
        if (v.all { it.isDigit() }) {
            if (v.length >= 9) return -100
            if (v.length == 4 && (v.startsWith("19") || v.startsWith("20"))) return -100
        }
        val low = v.lowercase()
        if (low in setOf("http", "https", "www", "html", "code", "your", "this", "that", "with", "from")) return -100
        // 英文句子里 "is 987654" 会被粘成 is987654：小写单词+数字不是验证码
        if (Regex("^[a-z]{2,}\\d+$").matches(v)) return -100
        // 避免把「有效期 10 分钟」「订单 2024」里的数字当码
        if (all.contains("$v%") || all.contains("¥$v") || all.contains("${v}元")) return -100
        var q = 0
        if (v.all { it.isDigit() }) q += when (v.length) { 6 -> 22; 4, 8 -> 12; else -> 6 }
        else q += 14
        if (v.any { it.isLetter() } && v.any { it.isDigit() }) q += 6
        val occurrences = Regex("(?<![A-Za-z0-9])" + Regex.escape(v) + "(?![A-Za-z0-9])")
            .findAll(all).count()
        if (occurrences >= 2) q += 8
        return q
    }

    private fun normalize(raw: String): String = raw.replace(Regex("[\\s\\-]"), "")

    // 必须以数字或大写字母开头：避免把英文句子里的 "is 987 654" 整体粘成候选；
    // 支持 123456 / A1B2C3 / 123-456 / 123 456
    private val tokenRegex = Regex(
        "(?<![A-Za-z0-9])((?:[0-9][A-Za-z0-9]{3,7})|(?:[A-Z][A-Za-z0-9]{3,7})|(?:[0-9]{2,4}[ \\-][0-9]{2,4}(?:[ \\-][0-9]{2,4})?))(?![A-Za-z0-9])"
    )

    private fun plain(s: String): String {
        var x = s.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
        x = x.replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</tr>|</li>"), "\n")
        x = x.replace(Regex("(?s)<[^>]+>"), " ")
        x = x.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
            .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
        x = x.replace(Regex("&#(\\d+);")) { m ->
            runCatching { m.groupValues[1].toInt().toChar().toString() }.getOrDefault(" ")
        }
        return x.replace('\u00A0', ' ').replace(Regex("[ \\t]+"), " ")
    }
}
