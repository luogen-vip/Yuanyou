package com.rogan.cloudmail.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 「更新已下载完成」通知点一下 → 拉起系统安装器。
 *
 * 没允许「安装未知应用」时，[com.rogan.cloudmail.data.FileOps.installApk] 会先跳到那个开关页。
 */
class UpdateActionReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent?) {
        if (intent?.action != UpdateService.ACTION_INSTALL) return
        val path = intent.getStringExtra("path") ?: return
        runCatching { com.rogan.cloudmail.data.FileOps.installApk(ctx, path) }
        // 点过通知就把它收掉
        runCatching {
            (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager)
                ?.cancel(UpdateService.N_DONE)
        }
    }
}
