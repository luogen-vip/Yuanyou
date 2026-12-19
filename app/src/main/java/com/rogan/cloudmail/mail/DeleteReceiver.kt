package com.rogan.cloudmail.mail

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.rogan.cloudmail.data.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** 通知上的"删除"按钮：直接把该邮件移入已删除 */
class DeleteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra("msgId", -1)
        if (id <= 0) return
        // Room 为 suspend 调用：goAsync() + 协程，完成后 finish 释放
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // 用 moveToTrash：记录原来在收件箱还是已发送，还原时才能回到原处
                AppDatabase.get(context).messages().moveToTrash(id)
                AppNotify.cancelMail(context, id)
                Badge.refresh(context)
                runCatching { com.rogan.cloudmail.widget.PriorityWidgetStore.publish(context) }
            } finally {
                pending.finish()
            }
        }
    }
}
