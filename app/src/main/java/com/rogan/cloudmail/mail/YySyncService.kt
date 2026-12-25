package com.rogan.cloudmail.mail

import android.app.Service
import android.content.Intent
import android.os.IBinder

/** 系统同步服务：设置 → 账户 → 缘由邮箱 → 同步，点一次就真的走一次收信 */
class YySyncService : Service() {
    private val adapter by lazy { YySyncAdapter(this) }
    override fun onBind(intent: Intent?): IBinder = adapter.syncAdapterBinder
}
