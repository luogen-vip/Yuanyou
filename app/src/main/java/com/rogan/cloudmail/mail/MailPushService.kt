package com.rogan.cloudmail.mail

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.rogan.cloudmail.data.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 实时收信前台服务。
 *
 * 为什么需要它：
 *  - IMAP IDLE 是"服务器主动推"的长连接，能做到毫秒级收信；但 APP 退到后台后进程会被系统冻结/回收，
 *    长连接随之失效，新邮件只能等下一轮低频后台任务，于是出现"十几秒才到"甚至收不到。
 *  - 用一个低优先级常驻通知的前台服务把进程保活，IDLE 连接就能一直在线，后台也是秒级到达。
 *
 * 这个服务只做两件事：
 *  1) 为每个账号拉起 IDLE 推送线程(服务被系统重启后也会自动补建)；
 *  2) 每 8 秒做一次极轻量的增量兜底检查，IDLE 万一被服务器断开，最多 8 秒内也能收到，不会漏。
 */
class MailPushService : Service() {

    // 每条通知/轮询都挂在这个 job 上：服务销毁时必须整棵取消，
    // 否则 loop() 会在进程里继续每 8 秒同步一次、把 9100 号常驻通知重新贴回来（用户关了也关不掉）
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)
    @Volatile private var destroyed = false
    private var running = false
    private var netCallback: android.net.ConnectivityManager.NetworkCallback? = null

    override fun onCreate() {
        super.onCreate()
        AppNotify.ensureChannels(this)
        runCatching { startForeground(NOTIFY_ID, AppNotify.pushService(this, "长连接已建立，新邮件即时到达", 0)) }
        // 角标在后台线程先算一次，别占着主线程做数据库查询
        scope.launch {
            val n = runCatching { AppDatabase.get(this@MailPushService).messages().totalUnread() }.getOrDefault(0)
            Badge.apply(this@MailPushService, n)
            runCatching {
                (getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager)
                    .notify(NOTIFY_ID, AppNotify.pushService(this@MailPushService, "长连接已建立，新邮件即时到达", n))
            }
        }
        registerNetworkWatcher()
    }

    /** 网络切换(WiFi↔流量、断网恢复)后，旧的长连接基本都是死的：立刻踢掉重建，
     *  不用等看门狗 2 分钟，也不用等上一轮退避，新邮件马上就能进来 */
    private fun registerNetworkWatcher() {
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val cb = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    scope.launch {
                        val db = AppDatabase.get(this@MailPushService)
                        val accs = runCatching { db.accounts().all() }.getOrDefault(emptyList())
                        for (a in accs) runCatching { MailService.kickPush(a.email) }
                        kotlinx.coroutines.delay(1200)
                        for (a in accs) runCatching { MailService.syncAccount(this@MailPushService, a, db) }
                    }
                }
            }
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                cm.registerDefaultNetworkCallback(cb)
            } else {
                // registerDefaultNetworkCallback 是 API 31 才有的；8~11 以前被 runCatching
                // 吞掉，网络恢复后不会立即重连。低版本用显式 NetworkRequest。
                cm.registerNetworkCallback(
                    android.net.NetworkRequest.Builder()
                        .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build(), cb
                )
            }
            netCallback = cb
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!running) {
            running = true
            scope.launch { loop() }
        }
        // 看门狗：每 12 分钟续一次闹钟，服务万一被系统连根拔掉，闹钟还能把它叫回来
        KeepAlive.scheduleRestart(this, KeepAlive.WATCHDOG_MS)
        return START_STICKY
    }

    /**
     * 用户在最近任务里把 APP 划掉时，系统会先走这里。
     * 直接把闹钟挂到 1 秒后，把自己重新拉起来——收信服务不因为"手滑划掉"就断线。
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        KeepAlive.scheduleRestart(this, 1_000L)
        super.onTaskRemoved(rootIntent)
    }

    private suspend fun loop() {
        while (!destroyed && scope.isActive) {
            val db = AppDatabase.get(this)
            val accs = runCatching { db.accounts().all() }.getOrDefault(emptyList())
            if (accs.isEmpty()) {
                // 没有账号就不要让看门狗继续 12 分钟一次把自己叫醒：先撤闹钟再停服务
                runCatching { KeepAlive.cancelRestart(this) }
                stopSelf()
                return
            }
            // IDLE 推送线程：幂等，已经在跑就直接返回
            for (a in accs) runCatching { MailService.startPush(this, a, db) }
            // 轻量兜底：只拉基线 UID 之后的新邮件，正常情况 0 封、一次往返
            for (a in accs) {
                val fresh = runCatching { MailService.syncAccount(this, a, db) }.getOrDefault(emptyList())
                // 与 IDLE / SyncWorker / 前台同步统一：收件箱新信 + 自己发给自己的 SENT 副本都要通知。
                // 以前这里只放行未读 INBOX，抢到同步权时自发信的新邮件通知会被静默丢掉。
                fresh.filter { it.folder == "INBOX" || it.folder == "SENT" }.forEach {
                    runCatching { SyncWorker.notifyNew(this, it.accountId, it) }
                    MailService.pushVersion++
                }
            }
            // 角标跟着未读总数走：这里每 8 秒兜底一次，数量没变就不动桌面
            Badge.refresh(this)
            // 常驻通知上的数字也同步（原生安卓桌面只认通知上的 setNumber）
            // 只有服务还活着才更新：销毁后不得把刚移除的常驻通知又贴回去
            if (!destroyed) runCatching {
                val unread = db.messages().totalUnread()
                (getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager)
                    .notify(NOTIFY_ID, AppNotify.pushService(this, "长连接已建立，新邮件即时到达", unread))
            }
            delay(POLL_MS)
        }
    }

    override fun onDestroy() {
        running = false
        destroyed = true
        // 真正停掉轮询：以前这里写的是 scope.launch { }（空协程），等于什么都没做
        runCatching { job.cancel() }
        runCatching { MailService.stopAllPush() }
        // 服务被销毁（尤其是用户关掉开关）后，看门狗闹钟必须一起撤掉，否则链条永续
        if (!isEnabled(this)) runCatching { KeepAlive.cancelRestart(this) }
        runCatching {
            netCallback?.let {
                (getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager)
                    .unregisterNetworkCallback(it)
            }
        }
        netCallback = null
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching {
            (getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).cancel(NOTIFY_ID)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val NOTIFY_ID = 9100
        /** 兜底检查间隔：IDLE 正常时这段代码什么都不做，只花一次极轻量查询 */
        const val POLL_MS = 8_000L

        /** 有账号就拉起服务；没有账号直接不启（避免空跑耗电）。
         *  返回是否成功发起启动：Android 12+ 后台被拒时 startForegroundService 会抛异常，
         *  调用方（看门狗）据此决定不要再排下一次闹钟。 */
        fun startIfNeeded(ctx: Context): Boolean {
            if (!isEnabled(ctx)) return false
            return runCatching {
                val i = Intent(ctx, MailPushService::class.java)
                if (android.os.Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
                true
            }.getOrDefault(false)
        }

        fun stop(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, MailPushService::class.java)) }
        }

        // ---- 开关(设置页可关)：关掉后不再常驻，收信回落到前台轮询/后台定时任务 ----
        private const val PREF = "cloudmail_prefs"
        private const val KEY_REALTIME = "realtime_push"

        fun isEnabled(ctx: Context): Boolean =
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(KEY_REALTIME, true)

        private val toggleGen = java.util.concurrent.atomic.AtomicInteger(0)
        // 串行执行：开/关都排在同一条后台线程上，彻底消除「旧关闭线程停掉新开启服务」的毫秒级竞态
        private val toggleExec = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "cloudmail-push-toggle").apply { isDaemon = true }
        }

        fun setEnabled(ctx: Context, on: Boolean) {
            val gen = toggleGen.incrementAndGet()
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean(KEY_REALTIME, on).apply()
            toggleExec.execute {
                if (toggleGen.get() != gen) return@execute
                if (on) {
                    // 启服务本身是异步的，但放到后台更稳：部分系统在 startForegroundService 时
                    // 会同步做权限/通知校验，主线程偶发卡顿
                    startIfNeeded(ctx)
                } else {
                    // 关闭必须整条链路在后台做：停 IDLE 线程、关 Store、撤闹钟、停服务都可能等网络，
                    // 以前在 Switch 回调里同步执行，界面直接冻住（用户只能划掉重进）
                    runCatching { MailService.stopAllPush() }
                    runCatching { KeepAlive.cancelRestart(ctx) }
                    if (toggleGen.get() == gen) runCatching { stop(ctx) }
                }
            }
        }
    }
}
