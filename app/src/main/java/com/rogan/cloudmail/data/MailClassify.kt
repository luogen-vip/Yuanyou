package com.rogan.cloudmail.data

import java.util.Locale

/**
 * 邮件粗分类：广告 / 安全风险 / 诈骗风险。
 *
 * 只做本地规则，不联网。目标不是“精确审计”，而是避免把银行、邮箱服务商的
 * 安全提醒误标成广告，同时把真正的营销邮件识别出来。
 */
object MailClassify {

    // 强风险词：命中就不当广告，优先按安全提醒处理
    private val RISK_RE = Regex(
        // 裸词「钓鱼/诈骗/欺诈」会把「钓鱼竿大促销」这种主题当成安全提醒并因此永远不当广告，
        // 必须带上下文才认定（BUG-51）
        "(安全提醒|安全预警|安全通知|风险提醒|风险提示|反诈|反欺诈|" +
            "(?:诈骗|钓鱼)(?:网站|邮件|链接|短信|电话|攻击|信息)|欺诈(?:行为|风险|团伙)|" +
            "账号异常|账户异常|账号被盗|账户被盗|异常登录|异地登录|新设备登录|" +
            "密码修改|密码重置|修改密码|账户冻结|账号冻结|风控|可疑登录|" +
            "security alert|security notice|fraud|phishing|suspicious (?:login|activity)|" +
            "password (?:changed|reset)|new device|account (?:alert|security))",
        RegexOption.IGNORE_CASE
    )

    // 验证码/授权码也属于安全类，不能被当成广告
    private val OTP_RE = Regex(
        "(验证码|校验码|确认码|安全码|认证码|授权码|激活码|登录码|一次性密码|动态码|动态密码|" +
            "verification code|security code|one[- ]?time (?:code|password|pin)|otp|passcode)",
        RegexOption.IGNORE_CASE
    )

    // 营销词：只在主题/退订头/正文前部出现时参与判断，避免把账单里的“优惠”误伤
    private val AD_RE = Regex(
        // 「下单/购买」是电商交易通知的常用词（您的订单已下单成功），不能当广告判据（BUG-51）
        "(促销|广告|退订|营销|推广|优惠券|折扣|特价|秒杀|限时|满减|福利价|专享|" +
            "unsubscribe|promotion|sale|discount|coupon|limited time|buy now)",
        RegexOption.IGNORE_CASE
    )

    // 常见官方安全发件人/团队名；这些地址发来的安全提醒一律不当广告
    private val OFFICIAL_SAFETY_SENDER = Regex(
        "(^|@)(security|account-security|account|safety|fraud|abuse|service|10000)@" +
            "(qq|vip\\.qq|tencent|163|126|139|189|outlook|microsoft|google|apple|alipay)\\.(com|cn|net)$",
        RegexOption.IGNORE_CASE
    )
    private val OFFICIAL_SAFETY_NAME = Regex(
        "(安全中心|安全团队|账户安全|账号安全|反诈|反欺诈|QQ邮箱团队|邮箱团队|" +
            "security team|account security|fraud team)",
        RegexOption.IGNORE_CASE
    )

    /** 强风险/安全提醒：主题、发件人名称、发件地址，必要时再看正文。 */
    fun riskAlert(
        subject: String,
        fromName: String = "",
        fromAddr: String = "",
        body: String = ""
    ): Boolean {
        val head = "$subject $fromName".lowercase(Locale.US)
        val addr = fromAddr.trim().lowercase(Locale.US)
        if (RISK_RE.containsMatchIn(head)) return true
        // QQ 邮箱官方安全提醒固定从 10000@qq.com 发出；即使发件人显示名缺失
        // （fromName 退回成地址），也不能因为 List-Unsubscribe 被标成广告。
        if ((addr == "10000@qq.com" || addr == "10000@vip.qq.com") && head.contains("qq邮箱")) return true
        if (OFFICIAL_SAFETY_SENDER.matches(addr) && RISK_RE.containsMatchIn(head)) {
            return true
        }
        if (OFFICIAL_SAFETY_NAME.containsMatchIn(fromName) &&
            (RISK_RE.containsMatchIn(head) || head.contains("提醒") || head.contains("通知"))
        ) return true
        // 正文只在明确提到“此类邮件被举报/诈骗/不要转账”等安全提醒时参与，
        // 避免普通营销邮件正文里出现一个“安全”就被放过。
        if (body.isNotBlank()) {
            val b = body.take(6000)
            if (Regex("(此类邮件.*(举报|诈骗|欺诈)|反欺诈系统|反诈系统|不要转账|不要提供.*(密码|验证码|银行卡)|" +
                        "请仔细验证对方身份|谨防诈骗|防范诈骗|诈骗邮件|钓鱼邮件)", RegexOption.IGNORE_CASE)
                    .containsMatchIn(b)
            ) return true
        }
        return false
    }

    /** 验证码/授权码类：也属于安全内容，不能被归为广告。 */
    fun otpLike(subject: String, body: String = ""): Boolean =
        OTP_RE.containsMatchIn(subject) || (body.isNotBlank() && OTP_RE.containsMatchIn(body.take(8000)))

    /**
     * 是否标为广告。
     *
     * 规则：
     *  - 安全提醒/验证码/官方安全团队 => 绝不标广告
     *  - 有 List-Unsubscribe 头，或主题明确营销词 => 广告
     *  - 仅正文出现“优惠/福利”不单独判广告，避免银行账单/运营商通知误伤
     */
    fun isAd(
        subject: String,
        fromName: String = "",
        fromAddr: String = "",
        listUnsubscribe: Boolean = false,
        body: String = ""
    ): Boolean {
        if (riskAlert(subject, fromName, fromAddr, body)) return false
        if (otpLike(subject, body)) return false
        if (AD_RE.containsMatchIn(subject)) return true
        if (!listUnsubscribe) return false
        // 有退订头但正文是纯通知/账单：不急着标广告；只有主题或正文前部出现营销词才标
        val sample = (subject + "\n" + body.take(3000)).lowercase(Locale.US)
        return AD_RE.containsMatchIn(sample)
    }

    /** 疑似诈骗/钓鱼的补充提示；真正的链接域名不一致仍由 MailSmart.suspicious 判断。 */
    fun fraudHint(subject: String, body: String = ""): Boolean {
        val text = (subject + "\n" + body.take(6000)).lowercase(Locale.US)
        val lure = Regex(
            "(刷单|兼职|试岗|入职培训|下载.*(软件|app)|点击.*链接.*(领取|退款|验证)|" +
                "转账|汇款|保证金|解冻|安全账户|提供.*(验证码|密码|银行卡)|" +
                "中奖|退款|理赔|冒充客服|公检法|通缉|涉嫌洗钱)",
            RegexOption.IGNORE_CASE
        )
        return lure.containsMatchIn(text)
    }
}
