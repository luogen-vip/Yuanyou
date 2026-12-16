package com.rogan.cloudmail.service

import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import com.rogan.cloudmail.data.DownloadHub
import com.rogan.cloudmail.data.DownloadNotify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 下载保活：有下载在跑就前台服务常驻，切到别的 APP、锁屏都继续下，
 * 通知栏里是真实进度条（已下/总量），下完自动退出。
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var loop: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        DownloadNotify.ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startFg()
        if (loop?.isActive != true) {
            loop = scope.launch {
                while (isActive) {
                    try {
                        val nm = getSystemService(NotificationManager::class.java)
                        nm?.notify(DownloadNotify.SVC_ID, DownloadNotify.progress(this@DownloadService))
                    } catch (_: Throwable) {
                    }
                    if (!DownloadHub.hasActive()) break
                    delay(700)
                }
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun startFg() {
        val n = DownloadNotify.progress(this)
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ServiceCompat.startForeground(
                    this, DownloadNotify.SVC_ID, n,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(DownloadNotify.SVC_ID, n)
            }
        } catch (_: Throwable) {
        }
    }

    override fun onDestroy() {
        try { loop?.cancel() } catch (_: Throwable) {}
        super.onDestroy()
    }
}
