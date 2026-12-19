package com.rogan.cloudmail.mail

import android.content.Context
import com.rogan.cloudmail.data.Prefs

/**
 * 短信验证码统一出口：广播和收件箱兜底都走这里，避免同一条短信弹两次。
 * 30 秒内同一条短信只弹一次；只在本地保存「最后一条的去重键」，不保存短信正文。
 */
object SmsOtpNotifier {
    private val recent = HashMap<String, Long>()

    fun deliver(ctx: Context, sender: String, body: String): Boolean {
        // 通知监听/广播/收件箱三条链路统一闸门：设置里关掉后，系统「通知读取」授权还在也不能再弹
        if (!Prefs.getBool("sms_otp_enabled", false)) return false
        if (body.isBlank()) return false
        val code = OtpDetector.extractSms(body) ?: return false
        // 广播/收件箱/通知监听三条链路的 sender 可能分别是号码和联系人姓名，
        // 去重键只用「识别出的码 + 去掉空白的正文哈希」，保证同一条短信只弹一次
        val key = code + "|" + body.replace(Regex("\\s+"), "").hashCode()
        val now = System.currentTimeMillis()
        synchronized(recent) {
            val last = recent[key] ?: 0L
            if (now - last < 30_000L) return false
            recent[key] = now
            if (recent.size > 30) recent.entries.removeAll { now - it.value > 120_000L }
        }
        // 进程被系统杀掉再被收件箱兜底唤醒时，内存去重表会清空；持久化最后一条键避免重复弹
        val savedKey = Prefs.uiString("sms_last_notified_key", "")
        val savedAt = Prefs.uiString("sms_last_notified_at", "0").toLongOrNull() ?: 0L
        if (savedKey == key && now - savedAt < 30_000L) return false
        Prefs.setUiString("sms_last_notified_key", key)
        Prefs.setUiString("sms_last_notified_at", now.toString())
        val title = if (body.contains("授权码")) "短信授权码" else "短信验证码"
        // 【豆包】/【百度】/【中国银行】这类短信签名显示成“谁发来的”
        val brand = SmsSender.brandFrom(body)
        val shown = AppNotify.newSms(ctx, sender, code, title, brand)
        if (!shown) {
            // 通知被系统拦截/渠道关闭时不记已通知，下一次收件箱扫描还能再试一次
            Prefs.setUiString("sms_last_notified_key", "")
            Prefs.setUiString("sms_last_notified_at", "0")
        }
        return shown
    }
}
