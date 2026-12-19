package com.rogan.cloudmail.mail

/** 从短信正文里抽服务名：【豆包】/【百度】/【中国银行】这类签名，或“来自XX” */
object SmsSender {
    private val generic = setOf(
        "短信", "验证码", "校验码", "动态码", "授权码", "通知", "消息", "系统", "服务",
        "官方", "客服", "用户", "您", "尊敬的用户", "温馨提示", "安全中心", "信息"
    )

    fun brandFrom(body: String): String? {
        if (body.isBlank()) return null
        // 国内短信最常见的签名：【豆包】、【中国银行】
        Regex("【([^】\\n]{1,20})】").find(body)?.groupValues?.getOrNull(1)?.let { raw ->
            clean(raw)?.let { return it }
        }
        // 英文/混合短信：From: XXX / 来自 XXX
        Regex("(?i)(?:from|sender)\\s*[:：]\\s*([A-Za-z0-9][A-Za-z0-9 .&_-]{1,24})")
            .find(body)?.groupValues?.getOrNull(1)?.let { raw -> clean(raw)?.let { return it } }
        Regex("(?:来自|发送方|服务商)\\s*[:：]?\\s*([\\u4e00-\\u9fa5A-Za-z0-9][\\u4e00-\\u9fa5A-Za-z0-9 .&_-]{1,16})")
            .find(body)?.groupValues?.getOrNull(1)?.let { raw -> clean(raw)?.let { return it } }
        return null
    }

    private fun clean(raw: String): String? {
        var s = raw.trim().trim('【', '】', '[', ']', '（', '）', '(', ')', ':', '：', '-', ' ')
        // 去掉签名里常见的尾部说明词
        s = s.replace(Regex("(?i)(官方|客服|服务号|短信|通知|消息|验证码|校验码|授权码)$"), "").trim()
        if (s.length !in 2..12) return null
        if (s in generic) return null
        // 纯数字签名多半是端口号，不是品牌
        if (s.all { it.isDigit() }) return null
        return s
    }
}
