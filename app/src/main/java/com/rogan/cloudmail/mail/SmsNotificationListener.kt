package com.rogan.cloudmail.mail

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 第三条兜底：监听系统短信应用自己发出的通知。
 *
 * 有些机型/运营商走 RCS/5G 消息，短信应用会弹通知，但既不发 SMS_RECEIVED，
 * 也不一定立刻写进 content://sms/inbox。用户手动开启「通知读取」后，这里只处理
 * 短信类应用的通知，提取标题/正文交给与广播、收件箱扫描完全相同的 SmsOtpNotifier；
 * 不保存通知、不上传，只在识别到验证码/授权码时弹自己的「可复制」通知。
 */
class SmsNotificationListener : NotificationListenerService() {
    companion object {
        /** 用户是否已在系统设置里勾选「缘由」的通知读取权限 */
        fun isEnabled(ctx: Context): Boolean = runCatching {
            val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")
                ?: return false
            flat.split(':').any { part ->
                ComponentName.unflattenFromString(part)?.packageName == ctx.packageName
            }
        }.getOrDefault(false)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val n = sbn?.notification ?: return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return
        if (!isSmsSource(pkg)) return
        val e = n.extras ?: return

        var sender = text(e, Notification.EXTRA_TITLE)
        var body = text(e, Notification.EXTRA_TEXT)
        val big = text(e, Notification.EXTRA_BIG_TEXT)
        if (big.length > body.length) body = big
        val sub = text(e, Notification.EXTRA_SUB_TEXT)

        // MessagingStyle：取最后一条消息的正文和发送人，通常比 EXTRA_TEXT 更完整
        @Suppress("DEPRECATION")
        val messages = e.getParcelableArray(Notification.EXTRA_MESSAGES)
        var messageTs = 0L
        if (messages != null) {
            for (i in messages.indices.reversed()) {
                val b = messages[i] as? Bundle ?: continue
                val t = b.getCharSequence("text")?.toString().orEmpty()
                if (t.isBlank()) continue
                body = t
                val s = b.get("sender")?.toString().orEmpty()
                if (s.isNotBlank()) sender = s
                messageTs = b.getLong("timestamp", 0L)
                break
            }
        }
        // 通知里带 tel: 时优先用号码，这样联系人头像还能按号码匹配
        val tel = peopleTel(e)
        if (tel.isNotBlank()) sender = tel
        if (body.isBlank()) body = sub
        if (body.isBlank()) return
        // 有些短信应用把发送人放在 subText，标题只是「信息」
        if (sender.isBlank() || sender == "信息" || sender == "短信") {
            if (sub.isNotBlank() && !sub.contains("短信")) sender = sub
        }
        val bodyForMatch = body
        if (OtpDetector.extractSms(bodyForMatch) == null) return
        // 通知 key 对“同一会话”是稳定的，不能单独当身份；优先用最后一条消息的时间戳，
        // 没有就用本次通知的 postTime。这样同一会话里新来的验证码短信不会被 10 分钟去重误拦。
        val ts = if (messageTs > 0L) messageTs else sbn.postTime
        val smsId = "notif:${sbn.key.orEmpty()}:${ts / 1000L}"
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { SmsOtpNotifier.deliver(applicationContext, sender, bodyForMatch, smsId) }
        }
    }

    private fun isSmsSource(pkg: String): Boolean {
        val def = runCatching { Telephony.Sms.getDefaultSmsPackage(this) }.getOrNull()
        if (!def.isNullOrBlank() && pkg == def) return true
        val p = pkg.lowercase()
        if (p.contains("sms") || p.contains("mms")) return true
        // 只放已知的短信/信息应用，避免把 Slack/Teams 等「message」通知也拿来识别
        return p in setOf(
            "com.google.android.apps.messaging", "com.samsung.android.messaging",
            "com.android.messaging", "com.miui.smsextra", "com.huawei.message",
            "com.coloros.sms", "com.oppo.mms", "com.vivo.mms", "com.oneplus.mms",
            "com.bbk.mms", "com.android.mms"
        )
    }

    private fun text(e: Bundle, key: String): String =
        e.getCharSequence(key)?.toString()?.trim().orEmpty()

    @Suppress("DEPRECATION")
    private fun peopleTel(e: Bundle): String {
        if (Build.VERSION.SDK_INT >= 28) {
            val list = e.getParcelableArrayList<android.app.Person>(Notification.EXTRA_PEOPLE_LIST)
            list?.forEach { p ->
                val u = p.uri.orEmpty()
                if (u.startsWith("tel:")) return u.removePrefix("tel:")
            }
        }
        val arr = e.getCharSequenceArray(Notification.EXTRA_PEOPLE)
        arr?.forEach { p ->
            val u = p?.toString().orEmpty()
            if (u.startsWith("tel:")) return u.removePrefix("tel:")
        }
        return ""
    }
}
