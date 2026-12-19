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
                val id = intent.getLongExtra("id", 0L)
                if (id != 0L) {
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
