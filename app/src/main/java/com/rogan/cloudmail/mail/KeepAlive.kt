package com.rogan.cloudmail.mail

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 后台存活这套东西解决的问题：
 *  「APP 切后台/被划掉/手机重启之后，还能不能第一时间收到信」。
 *
 * 三条命一起兜：
 *  1) 开机自启：BOOT_COMPLETED / 应用被覆盖安装后，立刻把实时收信前台服务拉起来；
 *  2) 被划掉也能回来：任务从最近列表划掉时 onTaskRemoved 会触发，挂一个 1 秒后的闹钟把自己叫醒；
 *  3) 电池优化白名单：系统在深度睡眠时会掐掉后台网络，引导用户把缘由加入「不受限制」，
 *     长连接才不会被系统休眠断掉。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            "android.intent.action.HTC.QUICKBOOT_POWERON",
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                // 覆盖安装/开机后把短信收件箱兜底重新挂上；与后台收信开关无关
                runCatching { SmsInboxScanner.ensure(context) }
                if (!MailPushService.isEnabled(context)) return
                // 注意：PACKAGE_RESTARTED 只能动态注册接收，写进清单永远收不到，这里不再保留这类死分支
                MailPushService.startIfNeeded(context)
                KeepAlive.scheduleRestart(context, 8_000L)
            }
        }
    }
}

/** 由闹钟唤起的"复活"广播：只做一件事——把前台收信服务重新拉起来 */
class RestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        // 开关关着就彻底断链：不再拉起服务，也不再排下一个闹钟
        if (!MailPushService.isEnabled(context)) {
            KeepAlive.cancelRestart(context)
            return
        }
        // 没有账号时以前会每 12 分钟精确唤醒一次，只为了启动一个立刻 stopSelf 的服务：
        // 用户删掉最后一个账号后，这条链条会永久空转耗电。广播不能在主线程查库，
        // 用 goAsync 到 IO 线程确认账号表，再决定是否续命。
        val pending = goAsync()
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            try {
                val hasAccount = try {
                    com.rogan.cloudmail.data.AppDatabase.get(context).accounts().all().isNotEmpty()
                } catch (_: Throwable) { false }
                if (!hasAccount || !MailPushService.isEnabled(context)) {
                    KeepAlive.cancelRestart(context)
                    return@launch
                }
                // 后台启动被系统拒绝时不要继续排闹钟：否则每 12 分钟唤醒一次，服务却永远起不来
                if (!MailPushService.startIfNeeded(context)) {
                    KeepAlive.cancelRestart(context)
                    return@launch
                }
                // 服务已经在跑时这条是无害的幂等操作；被杀过就靠它复活
                KeepAlive.scheduleRestart(context, KeepAlive.WATCHDOG_MS)
            } finally {
                pending.finish()
            }
        }
    }
}

object KeepAlive {
    /** 看门狗心跳：即使系统把服务连同闹钟一起清了，下一次心跳还会再叫它一次 */
    const val WATCHDOG_MS = 12 * 60_000L
    private const val REQ_CODE = 0x9A01

    fun scheduleRestart(ctx: Context, delayMs: Long) {
        runCatching {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pi = PendingIntent.getBroadcast(
                ctx, REQ_CODE, Intent(ctx, RestartReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val at = System.currentTimeMillis() + delayMs.coerceAtLeast(1_000L)
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        }
    }

    /** 关掉「后台实时收信」时必须撤销看门狗闹钟：
     *  以前只 stop 服务，12 分钟一次的精确唤醒链还在自我续命，夜间持续唤醒设备耗电 */
    fun cancelRestart(ctx: Context) {
        runCatching {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pi = PendingIntent.getBroadcast(
                ctx, REQ_CODE, Intent(ctx, RestartReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            am.cancel(pi)
            pi.cancel()
        }
    }

    fun isIgnoringBatteryOptimizations(ctx: Context): Boolean = runCatching {
        (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .isIgnoringBatteryOptimizations(ctx.packageName)
    }.getOrDefault(false)

    /** 弹系统对话框申请「不受电池优化限制」，用户点允许后长连接就不会被系统掐断 */
    fun requestIgnoreBatteryOptimizations(ctx: Context) {
        runCatching {
            if (isIgnoringBatteryOptimizations(ctx)) {
                // 已经在白名单里：打开电池优化设置页，方便用户核对
                ctx.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } else {
                @Suppress("BatteryLife")
                ctx.startActivity(
                    Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(Uri.parse("package:${ctx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }.onFailure {
            runCatching {
                ctx.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
}
