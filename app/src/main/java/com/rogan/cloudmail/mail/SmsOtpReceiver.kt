package com.rogan.cloudmail.mail

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Telephony
import com.rogan.cloudmail.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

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

        // 联系人查询 + 头像解码都是 IO/CPU 活，不能放在广播主线程；goAsync 让系统知道
        // 这次广播还要继续处理，处理完再 finish，避免拖住同一条有序广播。
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val parts = runCatching { Telephony.Sms.Intents.getMessagesFromIntent(intent) }.getOrNull()
                    ?: return@launch
                if (parts.isEmpty()) return@launch
                val first = parts.firstOrNull()
                val sender = first?.originatingAddress?.trim().orEmpty()
                val body = parts.joinToString(separator = "") { it.messageBody.orEmpty() }.trim()
                // 短信自身时间戳就是最可靠的身份：同一条短信被广播/收件箱重复处理时时间戳一致；
                // 用户重新获取到一条内容完全相同的新短信时，时间戳不同，必须正常再弹。
                val ts = first?.timestampMillis ?: 0L
                val smsId = if (ts > 0L) "sms:${sender.hashCode()}:${ts / 1000L}"
                else "broadcast:${System.currentTimeMillis() / 1000L}"
                if (body.isNotBlank()) SmsOtpNotifier.deliver(app, sender, body, smsId)
            } finally {
                runCatching { pending.finish() }
            }
        }
    }

}
