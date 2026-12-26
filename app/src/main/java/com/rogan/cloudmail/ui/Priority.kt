package com.rogan.cloudmail.ui

import com.rogan.cloudmail.data.MailClassify
import com.rogan.cloudmail.data.MailMessage
import java.util.Locale

/**
 * 「优先邮件」的统一规则：列表标签、排序、通知、桌面小组件共用。
 * 只做本地关键词/联系人判断，不联网。广告和已发送不参与。
 */
enum class PriorityKind(
    val label: String,
    val weight: Int,
    val fg: Long,
    val bg: Long
) {
    OTP("验证", 12, 0xFFBFE3FF, 0x334D8DFF),
    SECURITY("安全", 10, 0xFFFFB4A4, 0x33E07761),
    CI("构建失败", 9, 0xFFD8C7FF, 0x336F5BD6),
    EXPIRY("到期", 8, 0xFFFFD9A8, 0x33E9A76D),
    BILL("账单", 7, 0xFFFFE7A3, 0x33C9A227),
    MEETING("日程", 6, 0xFFBFE3CF, 0x338FB3A3),
    MENTION("@我", 6, 0xFFBFD8FF, 0x334D7DFF),
    IMPORTANT("重要", 6, 0xFF23150A, 0xFFE9A76D),
    ACTION("待办", 3, 0xFFD8D5CC, 0x332B303C)
}

private val OTP_RE = Regex(
    "(验证码|校验码|确认码|安全码|安全代码|认证码|认证代码|授权码|激活码|登录码|登录代码|" +
        "一次性密码|一次性代码|单次密码|单次代码|动态码|动态密码|动态口令|临时密码|" +
        "verification code|security code|one[- ]?time (?:code|password|pin|passcode)|" +
        "confirmation code|auth(?:entication|orization)? code|otp|passcode|2fa|mfa)",
    RegexOption.IGNORE_CASE
)
private val SECURITY_RE = Regex(
    "(异地登录|异常登录|新设备登录|密码修改|密码重置|修改密码|账户安全|账号安全|安全提醒|安全预警|" +
        "支付安全|登录异常|登录提醒|风险提醒|反诈|反欺诈|账号异常|账户异常|账号被盗|账户被盗|" +
        "账户冻结|账号冻结|风控|security alert|password (?:changed|reset)|new device|" +
        // 裸词「诈骗/欺诈/钓鱼/fraud/phishing/suspicious」会把「钓鱼竿套装」这类普通邮件判成安全提醒，
        // 与 MailClassify 已收紧的口径保持一致（BUG-11）
        "(?:诈骗|钓鱼)(?:网站|邮件|链接|短信|电话|攻击|信息)|欺诈(?:行为|风险|团伙)|" +
        "(?:fraud|phishing)(?:\\s+(?:alert|warning|email|attempt|detected))|suspicious (?:login|activity|sign-in))",
    RegexOption.IGNORE_CASE
)
private val CI_RE = Regex(
    "(build failed|build failure|构建失败|ci failed|pipeline failed|workflow failed|job failed|" +
        "checks failed|deployment failed|部署失败|编译失败)",
    RegexOption.IGNORE_CASE
)
private val EXPIRY_RE = Regex(
    "(到期|过期|即将结束|试用期|试用即将|续费|自动续费|自动扣费|服务中断|欠费|" +
        "expir(?:e|es|ing|ed)|renew(?:al|s|ing)?|trial (?:ending|expires)|subscription (?:ending|expires))",
    RegexOption.IGNORE_CASE
)
private val BILL_RE = Regex(
    "(账单|发票|缴费|付款|扣款|消费提醒|信用卡|water bill|electricity bill|invoice|billing|payment due)",
    RegexOption.IGNORE_CASE
)
private val MEETING_RE = Regex(
    "(会议|邀请|面试|日程|行程|航班|车次|高铁|登机|会议邀请|calendar|meeting|interview|itinerary|flight|boarding)",
    RegexOption.IGNORE_CASE
)
private val MENTION_RE = Regex(
    "(@[A-Za-z0-9_.-]+|@你|@我|mentioned you|you were mentioned|you are mentioned)",
    RegexOption.IGNORE_CASE
)
private val ACTION_RE = Regex(
    "(合同|截止|deadline|offer|快递|物流|运单|退款|订单|支付|预约|报名|审核|确认|回复|待办|" +
        "action required|verify|confirm)",
    RegexOption.IGNORE_CASE
)

private fun textOf(m: MailMessage): String =
    (m.subject + " " + m.snippet).lowercase(Locale.US)

private fun blockedAsAd(m: MailMessage): Boolean =
    m.isAd && !MailClassify.riskAlert(m.subject, m.fromName, m.fromAddr, m.bodyHtml) &&
        !MailClassify.otpLike(m.subject, m.bodyHtml)

fun priorityKinds(m: MailMessage, important: Set<String>): List<PriorityKind> {
    if (blockedAsAd(m) || m.folder == "SENT") return emptyList()
    val text = textOf(m)
    val out = ArrayList<PriorityKind>(4)
    if (OTP_RE.containsMatchIn(text)) out += PriorityKind.OTP
    if (SECURITY_RE.containsMatchIn(text)) out += PriorityKind.SECURITY
    if (CI_RE.containsMatchIn(text)) out += PriorityKind.CI
    if (EXPIRY_RE.containsMatchIn(text)) out += PriorityKind.EXPIRY
    if (BILL_RE.containsMatchIn(text)) out += PriorityKind.BILL
    if (MEETING_RE.containsMatchIn(text)) out += PriorityKind.MEETING
    if (MENTION_RE.containsMatchIn(text)) out += PriorityKind.MENTION
    if (m.fromAddr.lowercase(Locale.US) in important) out += PriorityKind.IMPORTANT
    if (out.isEmpty() && ACTION_RE.containsMatchIn(text)) out += PriorityKind.ACTION
    return out
}

/** 置顶 +5、星标 +3、类别权重（同类取最高）；未读 +1。≥3 进入优先邮件。 */
fun priorityScore(m: MailMessage, important: Set<String>): Int {
    if (blockedAsAd(m) || m.folder == "SENT") return 0
    var s = 0
    if (m.pinnedAt > 0) s += 5
    if (m.isStarred) s += 3
    s += priorityKinds(m, important).maxOfOrNull { it.weight } ?: 0
    if (!m.isRead) s += 1
    return s
}

/** 验证码/授权码/安全代码/一次性代码：通知、桌面小组件和复制按钮的共同判断。 */
fun isOtpLike(m: MailMessage): Boolean =
    !blockedAsAd(m) && m.folder != "SENT" && OTP_RE.containsMatchIn(textOf(m))
