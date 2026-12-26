package com.rogan.cloudmail.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.rogan.cloudmail.data.DownloadHub
import com.rogan.cloudmail.data.DownloadNotify

/** 通知栏上的「取消下载」「立即安装」按钮 */
class DownloadActionReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_CANCEL = "com.rogan.cloudmail.DL_CANCEL"
        const val ACTION_INSTALL = "com.rogan.cloudmail.DL_INSTALL"
        const val ACTION_ATT_CANCEL = "com.rogan.cloudmail.ATT_CANCEL"
    }

    override fun onReceive(ctx: Context, intent: Intent?) {
        when (intent?.action) {
            ACTION_CANCEL -> {
                val id = intent.getLongExtra("id", -1L)
                // 用 hasExtra 判存在：旧版第一条下载的 id 恰好是 0，被当成「没有 id」而永远取消不掉（BUG-28）
                if (intent.hasExtra("id") && id >= 0L) {
                    try { DownloadHub.cancel(ctx, id) } catch (_: Throwable) {}
                }
            }
            ACTION_INSTALL -> {
                val path = intent.getStringExtra("path") ?: return
                try { DownloadNotify.installFromNotification(ctx, path) } catch (_: Throwable) {}
            }
            ACTION_ATT_CANCEL -> {
                intent.getStringExtra("key")?.let {
                    try { com.rogan.cloudmail.mail.AttachmentTasks.cancel(it) } catch (_: Throwable) {}
                }
            }
        }
    }
}
