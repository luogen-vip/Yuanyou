package com.rogan.cloudmail.mail

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.rogan.cloudmail.data.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** 通知栏「复制验证码」：写剪贴板 + 提示 + 把这封信标为已读（只影响用户点过复制的那封） */
class OtpCopyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val code = intent.getStringExtra("code")?.trim().orEmpty()
        if (code.isBlank()) return
        val id = intent.getLongExtra("msgId", -1)
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("验证码", code))
        }
        Toast.makeText(context, "验证码已复制", Toast.LENGTH_SHORT).show()
        if (id <= 0) {
            // 短信通知：复制后把这条通知收掉；邮件仍保留，由下面的已读/撤销逻辑处理
            val nid = intent.getIntExtra("notifyId", -1)
            if (nid > 0) runCatching {
                (context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).cancel(nid)
            }
            return
        }
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // 同上：验证码已经复制成功，后面的已读回写失败不该让 APP 崩（BUG-40）
                runCatching {
                    val db = AppDatabase.get(context)
                    val m = db.messages().byId(id)
                    db.messages().setRead(id, true)
                    m?.let { msg ->
                        db.accounts().byId(msg.accountId)?.let { acc ->
                            // 本地先变已读；服务器已读回写自己会开后台线程，失败也不影响复制
                            MailService.markSeenOnServer(acc, msg.folder, msg.uid)
                        }
                    }
                    Badge.refresh(context)
                    AppNotify.cancelMail(context, id)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
