package com.rogan.cloudmail.mail

/**
 * 从邮件主题/正文里提取「验证码/校验码/授权码/OTP」。
 *
 * 设计原则：宁可识别不出，也不能复制错。
 * - 必须出现明确的验证码类关键词，普通数字（金额、日期、电话、订单号）一律不碰
 * - 只取关键词附近 32 个字符内的候选；多个不同候选打平时放弃，不猜
 * - 纯数字 4~8 位、字母数字混合 4~8 位；11 位手机号、12 位以上单号、19xx/20xx 年份直接排除
 */
object OtpDetector {

    private val CN = listOf(
        "验证码", "校验码", "动态验证码", "动态码", "确认码", "安全码", "安全代码", "认证代码", "确认代码", "登录代码", "一次性代码", "单次代码", "动态安全码",
        "授权码", "激活码", "登录码", "验证代码", "一次性密码", "短信验证码", "邮箱验证码",
        "动态口令", "一次性口令", "单次密码", "单次口令", "令牌", "识别码", "认证码",
        "交易码", "动态密码", "验证口令", "校验口令", "授权验证码", "登录验证码", "临时密码",
        "验证令牌", "安全令牌", "授权令牌", "动态令牌", "短信口令", "语音验证码", "邮件验证码"
    )
    private val EN = listOf(
        "verification code", "security code", "one-time code", "one time code",
        "confirmation code", "verification pin", "one-time password", "one time password",
        "otp code", "passcode", "otp", "one-time pin", "one time pin", "otac",
        "single-use password", "single use password", "dynamic verification code",
        "dynamic code", "authentication code", "auth code", "access code",
        "login code", "verify code", "temporary password", "2fa code", "mfa code",
        "authorization code", "one-time authorization code", "single-use code", "dynamic password",
        "verification token", "security token", "access token", "one time passcode"
    )

    private data class Cand(val code: String, val score: Int)

    fun extract(subject: String, html: String): String? = extract(subject, html, relaxed = false)

    /** 短信专用：额外允许「your code / code: / code is」这类关键词，仍然要求码紧贴关键词 */
    fun extractSms(text: String): String? = extract(text, text, relaxed = true)

    private fun extract(subject: String, html: String, relaxed: Boolean): String? {
        val body = plain(html).take(30000)
        val sub = halfWidth(subject).replace(Regex("\\s+"), " ").trim()
        val cands = mutableListOf<Cand>()
        val strong = (CN.map { it to 100 } + EN.map { it to 85 }).toMutableList()
        if (relaxed) {
            strong += listOf(
                "your code" to 70, "code:" to 70, "code：" to 70, "code is" to 70
            )
        }

        fun scan(text: String, isSubject: Boolean) {
            if (text.isBlank()) return
            strong.forEach { (kw, base) ->
                var from = 0
                while (true) {
                    val at = text.indexOf(kw, from, ignoreCase = true)
                    if (at < 0) break
                    from = at + kw.length
                    // 关键词之后：验证码为/是/：123456
                    val after = text.substring(from, (from + 80).coerceAtMost(text.length))
                    var best: Pair<String, Int>? = null
                    tokenRegex.findAll(after).forEach { m ->
                        val gap = m.range.first
                        if (gap <= 40) {
                            val v = normalize(m.value)
                            // 「code:」这类宽松英文关键词只接受至少 3 位数字的码，
                            // 避免把 "Use code: SAVE20" 的折扣码当短信验证码；
                            // 9 位以上纯数字必须紧贴关键词（gap<=3），避免订单号/参考号混进来。
                            if (kw in setOf("your code", "code:", "code：", "code is") &&
                                v.count { it.isDigit() } < 3) return@forEach
                            if (v.length >= 9 && v.all { it.isDigit() } && gap > 3) return@forEach
                            val q = quality(v, kw, text)
                            if (q > 0) {
                                val sc = base + (if (isSubject) 30 else 0) +
                                    when { gap <= 3 -> 25; gap <= 10 -> 15; else -> 5 } + q
                                if (best == null || sc > best!!.second) best = v to sc
                            }
                        }
                    }
                    // 关键词之前：123456 是您的验证码
                    val before = text.substring((at - 60).coerceAtLeast(0), at)
                    tokenRegex.findAll(before).lastOrNull()?.let { m ->
                        val gap = before.length - m.range.last - 1
                        if (gap <= 24) {
                            val v = normalize(m.value)
                            if (kw in setOf("your code", "code:", "code：", "code is") &&
                                v.count { it.isDigit() } < 3) return@forEach
                            if (v.length >= 9 && v.all { it.isDigit() } && gap > 3) return@forEach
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

    private val ENGLISH_STOP = setOf(
        "invalid", "expired", "required", "please", "below", "above", "account", "security",
        "verification", "confirm", "continue", "minutes", "minute", "hours", "hour",
        "hello", "world", "email", "login", "submit", "cancel", "error", "failed",
        "success", "thanks", "thank", "privacy", "policy", "support", "service",
        "your", "this", "that", "with", "from", "http", "https", "www", "html"
    )

    private fun quality(v: String, kw: String, all: String): Int {
        val compact = v.replace(Regex("[\\s._\\-·•]"), "")
        val len = compact.length
        val cjk = kw.any { it.code in 0x4E00..0x9FFF }
        // 绝大多数是 4 位以上；少数服务用 3 位码，中文关键词附近也放行
        if (len !in 4..32 && !(len == 3 && cjk)) return -100
        val letters = compact.count { it.isLetter() }
        val digits = compact.count { it.isDigit() }

        if (digits == 0) {
            // 纯英文：全大写、大小写混合（1 个大写也接受）、
            // 或中文关键词附近的纯小写短码（如 abcdef）都接受；英文关键词附近的
            // 全小写单词太容易误判，仍然拒绝。
            if (!cjk || len !in 4..12) return -100
            val up = compact.count { it.isUpperCase() }
            val low = compact.count { it.isLowerCase() }
            val lowerOnly = low == len
            if (!(compact.all { it.isUpperCase() } || (up >= 1 && low >= 1) ||
                    (lowerOnly && len in 4..12 && compact.lowercase() !in ENGLISH_STOP))
            ) return -100
        } else if (letters == 0) {
            // 纯数字：允许 4~32 位（用户实测有很长的授权码），但排除手机号、日期和信用卡号
            if (len == 11 && compact.startsWith("1")) return -100
            if (len == 8 && isYyyyMmDd(compact)) return -100
            if (len in 13..19 && luhn(compact)) return -100
            if (len == 4 && (compact.startsWith("19") || compact.startsWith("20"))) return -100
        } else {
            if (len > 32) return -100
            val prefix = compact.takeWhile { it.isLetter() }.lowercase()
            if (prefix in setOf(
                    "code", "token", "password", "passcode", "otp", "pin", "verify", "login",
                    "http", "https", "www", "your", "this", "that", "with", "from", "security"
                )) return -100
        }

        val low = compact.lowercase()
        if (low in setOf("http", "https", "www", "html", "code", "your", "this", "that", "with", "from")) return -100
        // 避免把「有效期 10 分钟」「订单 2024」「¥123456」里的数字当码
        if (all.contains("$v%") || all.contains("¥$v") || all.contains("${v}元")) return -100
        // 数字后面紧跟金额/时长单位：是账单里的数字，不是验证码
        if (Regex("(?<![0-9])" + Regex.escape(v) + "\\s*(元|块|分钟|小时|天|年|月|日|%|％)").containsMatchIn(all)) return -100
        var q = 0
        if (digits == len) {
            q += when (len) {
                4, 5, 6 -> 22
                7, 8 -> 12
                in 9..12 -> 8
                else -> 5
            }
        } else if (letters == len) {
            q += 12
        } else {
            q += 14
            if (digits > 0 && letters > 0) q += 8
        }
        val occurrences = Regex("(?<![A-Za-z0-9])" + Regex.escape(v) + "(?![A-Za-z0-9])")
            .findAll(all).count()
        if (occurrences >= 2) q += 8
        return q
    }

    private fun isYyyyMmDd(c: String): Boolean {
        if (c.length != 8) return false
        val y = c.substring(0, 4).toIntOrNull() ?: return false
        val mo = c.substring(4, 6).toIntOrNull() ?: return false
        val d = c.substring(6, 8).toIntOrNull() ?: return false
        return y in 1990..2099 && mo in 1..12 && d in 1..31
    }

    /** 13~19 位信用卡号按 Luhn 校验；真卡号不当作验证码复制 */
    private fun luhn(c: String): Boolean {
        var sum = 0
        var alt = false
        for (i in c.indices.reversed()) {
            var n = c[i] - '0'
            if (alt) { n *= 2; if (n > 9) n -= 9 }
            sum += n; alt = !alt
        }
        return sum % 10 == 0
    }

    private fun normalize(raw: String): String {
        val noSpace = halfWidth(raw).trim().replace(Regex("\\s+"), "")
        return noSpace
            .replace('－', '-').replace('—', '-').replace('–', '-')
            .replace('．', '.').replace('。', '.')
            .replace('／', '/').replace('：', ':')
            .trim('-', '.', '_', '·', '•', '/', ':')
    }

    /** 全角数字/字母转半角；短信和部分网页会用全角字符排版验证码 */
    private fun halfWidth(s: String): String {
        val b = StringBuilder(s.length)
        for (ch in s) {
            b.append(
                when (ch) {
                    in '０'..'９' -> '0' + (ch - '０')
                    in 'Ａ'..'Ｚ' -> 'A' + (ch - 'Ａ')
                    in 'ａ'..'ｚ' -> 'a' + (ch - 'ａ')
                    '－' -> '-'
                    '．' -> '.'
                    '。' -> '.'
                    '／' -> '/'
                    '：' -> ':'
                    else -> ch
                }
            )
        }
        return b.toString()
    }

    // 必须以数字或大写字母开头：避免把英文句子里的 "is 987 654" 整体粘成候选；
    // 支持 123456 / A1B2C3 / 123-456 / 123 456
    // 支持：123456 / 123-456 / 123.456 / 123_456 / 123 456 / 1 2 3 4 5 6 /
    // A1B2C3 / abcd1234 / ABCD-EFGH / 长数字授权码；纯单词由 quality() 过滤
    private val tokenRegex = Regex(
        "(?<![A-Za-z0-9])(" +
            "(?:[0-9]{1,8}(?:[ ._\\-·•/\n][0-9]{1,8}){1,15})" + // 纯数字，可带空格/横杠/点/框
            "|(?:[A-Za-z]{1,2}[- ]?[0-9]{4,8})" + // 运营商前缀码：G-123456、FB 123456
            "|(?:[0-9A-Za-z]{2,8}(?:[-._\n/][0-9A-Za-z]{2,8}){1,4})" + // 字母数字混合，带横杠/点/下划线
            "|(?:[0-9A-Za-z]{3,32})" + // 紧凑的 123456 / A1B2C3 / abcd1234 / 长数字
            ")(?![A-Za-z0-9])"
    )

    private fun plain(s: String): String {
        var x = s.replace(Regex("(?is)<!--.*?-->"), " ")
        x = x.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
        // 块级标签换行；像 <span>1</span><span>2</span> 这种被标签拆开的验证码不能插空格，
        // 否则会被拆成单个数字，永远拼不回 6 位。内联标签直接删掉，文本节点自然相邻。
        x = x.replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</tr>|</li>|</h[1-6]>|</td>|</th>"), "\n")
        x = x.replace(Regex("(?s)<[^>]+>"), "")
        x = x.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
            .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
        x = x.replace(Regex("&#x([0-9a-fA-F]+);")) { m ->
            runCatching { m.groupValues[1].toInt(16).toChar().toString() }.getOrDefault(" ")
        }
        x = x.replace(Regex("&#(\\d+);")) { m ->
            runCatching { m.groupValues[1].toInt().toChar().toString() }.getOrDefault(" ")
        }
        return x.replace('\u00A0', ' ').replace(Regex("[ \\t]+"), " ").replace(Regex("\\n{3,}"), "\n\n")
    }
}
