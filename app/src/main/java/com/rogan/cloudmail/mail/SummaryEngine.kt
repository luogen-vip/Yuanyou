package com.rogan.cloudmail.mail

import kotlin.math.abs
import kotlin.math.ln

/**
 * 本地轻量摘要引擎（不联网、不上传正文）。
 *
 * 做法是抽取式摘要：把邮件拆成句子，按「关键词覆盖 + 位置 + 是否含数字/行动项」打分，
 * 选最关键的 2~5 句，再按用户选的风格重组。它不是生成式大模型，但速度快、零流量、
 * 对验证码/航班/账单/会议通知这类邮件足够准；正文为空、只有链接、只有图片也能给出明确说明。
 */
object SummaryEngine {

    data class Result(val text: String, val bullets: List<String>)

    fun summarize(subject: String, html: String, style: String = "标准", variant: Int = 0): Result {
        val text = plain(html).trim()
        val sub = subject.trim()
        if (text.isBlank()) {
            val onlyLink = Regex("(?i)https?://[^\\s\"'<>]+").find(html)?.value
            return when {
                onlyLink != null -> Result("这封邮件没有正文文字，正文主要是一个链接：$onlyLink\n（缘由不会自动打开陌生链接，请确认发件人可信后再点。）", emptyList())
                sub.isNotBlank() -> Result("这封邮件没有正文内容，主题是「$sub」。", emptyList())
                else -> Result("这封邮件没有主题，也没有正文内容。", emptyList())
            }
        }
        val clean = text
            .replace(Regex("(?is)(-{2,}\\s*原始邮件\\s*-{2,}|-{2,}\\s*Original Message\\s*-{2,})[\\s\\S]*"), " ")
            .replace(Regex("(?m)^(>|＞).*$"), " ")
            .replace(Regex("(?i)unsubscribe|退订|隐私政策|版权所有|copyright|此邮件由.*发送"), " ")
        val sents = splitSentences(clean).filter { it.length in 8..180 }.take(80)
        if (sents.isEmpty()) {
            return Result(clean.take(180).ifBlank { "这封邮件没有可读的文字内容。" }, emptyList())
        }
        val freq = wordFreq(sents.joinToString(" "))
        val subWords = words(sub)
        val scored = sents.mapIndexed { i, s ->
            val ws = words(s)
            var score = 0.0
            ws.forEach { w -> score += (freq[w] ?: 0) * (if (w.length >= 2) 1.0 else 0.2) }
            score /= (ws.size.coerceAtLeast(1)).toDouble().let { ln(it + 2.0) }
            score += when (i) { 0 -> 2.2; 1 -> 1.1; in 2..4 -> 0.5; else -> 0.0 }
            if (ws.any { it in subWords }) score += 1.4
            if (Regex("\\d").containsMatchIn(s)) score += 0.7
            if (Regex("请|需要|务必|截止|时间|地点|会议|验证码|订单|金额|航班|车次|快递|回复|确认|deadline|please|confirm", RegexOption.IGNORE_CASE).containsMatchIn(s)) score += 1.0
            if (s.length > 110) score -= 0.8
            // 重新生成时给近似句一点确定性微扰，避免每次都一模一样；不会改变最关键的句子
            score += ((i * 31 + variant * 17) % 7) * 0.012
            s to score
        }
        val take = when {
            style.contains("短") || style.contains("简") -> 2
            style.contains("详细") || style.contains("完整") -> 5
            else -> 3
        }
        val chosen = scored.sortedByDescending { it.second }.take(take)
            .sortedBy { sents.indexOf(it.first) }
            .map { it.first.trim().trim('。', '，', '；', ' ') }
            .filter { it.isNotBlank() }
            .distinct()
        if (chosen.isEmpty()) return Result(clean.take(180), emptyList())
        val bullets = chosen.map { it.take(150) }
        val body = bullets.joinToString("\n") { "• $it" }
        val head = when {
            style.contains("幽默") || style.contains("轻松") -> "别慌，重点就这几句：\n"
            style.contains("正式") -> "邮件要点如下：\n"
            else -> "这封邮件主要说了：\n"
        }
        return Result(head + body, bullets)
    }

    private fun splitSentences(s: String): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        s.forEach { c ->
            when (c) {
                '\n', '。', '！', '？', '；', '!', '?', ';', '.' -> {
                    if (sb.length >= 6) out += sb.toString().trim()
                    sb.clear()
                }
                else -> sb.append(c)
            }
        }
        if (sb.length >= 6) out += sb.toString().trim()
        return out
    }

    private fun words(s: String): List<String> {
        val out = mutableListOf<String>()
        // 中文按 2 字滑窗 + 英文/数字整词；比单字更能代表主题
        val cn = Regex("[\\u4e00-\\u9fff]+").findAll(s).map { it.value }.toList()
        cn.forEach { seg ->
            if (seg.length <= 2) out += seg
            else for (i in 0 until seg.length - 1) out += seg.substring(i, i + 2)
        }
        Regex("[A-Za-z0-9]{2,}").findAll(s).forEach { out += it.value.lowercase() }
        return out
    }

    private fun wordFreq(s: String): Map<String, Int> = words(s).groupingBy { it }.eachCount()

    private fun plain(html: String): String {
        var x = html.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
        x = x.replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</tr>|</li>|</h[1-6]>"), "\n")
        x = x.replace(Regex("(?s)<[^>]+>"), " ")
        x = x.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
            .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
            .replace(Regex("&#(\\d+);")) { m -> runCatching { m.groupValues[1].toInt().toChar().toString() }.getOrDefault(" ") }
        return x.replace('\u00A0', ' ').replace(Regex("[ \\t]+"), " ").replace(Regex("\\n{3,}"), "\n\n").trim()
    }
}
