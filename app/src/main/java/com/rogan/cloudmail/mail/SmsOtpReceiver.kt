package com.rogan.cloudmail.mail

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Telephony
import com.rogan.cloudmail.data.Prefs

/**
 * 短信验证码通知。
 *
 * 只监听「新到短信」的 SMS_RECEIVED 广播，不读取短信数据库、不轮询、不上传内容。
 * 只有识别出验证码/授权码/安全代码等一次性代码时才发通知；通知里不展示短信全文，
 * 只展示发件号码和识别出的码，点「复制验证码」才写入剪贴板。
 *
 * 需要用户手动开启设置开关并授予 RECEIVE_SMS 运行时权限；未开启时广播直接忽略。
 * 注意：Google Play 对 SMS 权限有严格政策，本应用通过 GitHub 侧载分发；
 * 若以后上架 Play，需要按「短信验证码自动填充/辅助」类目单独申报，不能当普通邮件应用提审。
 */
class SmsOtpReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        if (!Prefs.getBool("sms_otp_enabled", false)) return
        if (context.checkSelfPermission(Manifest.permission.RECEIVE_SMS) != PackageManager.PERMISSION_GRANTED) return

        val parts = runCatching { Telephony.Sms.Intents.getMessagesFromIntent(intent) }.getOrNull()
            ?: return
        if (parts.isEmpty()) return
        val sender = parts.firstOrNull()?.originatingAddress?.trim().orEmpty()
        val body = parts.joinToString(separator = "") { it.messageBody.orEmpty() }.trim()
        if (body.isBlank()) return
        val code = OtpDetector.extract(body, body) ?: return

        // 部分双卡/系统实现会把同一段短信拆成多个广播；1.5 秒内同号同文只提醒一次。
        val key = sender + "|" + body.hashCode()
        val now = System.currentTimeMillis()
        synchronized(recent) {
            val last = recent[key] ?: 0L
            if (now - last < 1_500L) return
            recent[key] = now
            if (recent.size > 20) recent.entries.removeAll { now - it.value > 60_000L }
        }

        val title = if (body.contains("授权码")) "短信授权码" else "短信验证码"
        AppNotify.newSms(context, sender, code, title)
    }

    private companion object {
        val recent = HashMap<String, Long>()
    }
}
