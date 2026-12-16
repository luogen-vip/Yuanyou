package com.rogan.cloudmail.mail

import android.content.Context
import com.rogan.cloudmail.data.AppDatabase
import java.util.concurrent.Executors

/**
 * 桌面图标角标（数字角标 / 小红点）。
 *
 * 安卓没有统一的角标 API，各家桌面自己定规矩：
 *  - 华为 / 荣耀 / 小米 / 三星 / vivo / OPPO / 索尼 / HTC / 中兴 / 华硕 / Nova / Apex…
 *    各自有 ContentProvider 或广播，ShortcutBadger 已经把这一套实现齐了，这里直接复用；
 *  - 原生安卓（Pixel / 类原生桌面）只认「通知上的数字」，所以新邮件通知和常驻通知都设了 setNumber，
 *    桌面支持数字角标时就会显示未读数；
 *  - 实在不支持的桌面（部分极简启动器）不会显示，这是系统能力边界，不是 APP 没做。
 *
 * 更新策略：角标 = 全部账号「收件箱里未读」的总数。
 * 只在数字真正变化时才写一次，避免每 8 秒反复刷桌面；
 * 读信、删信、同步收信后都会立刻刷新，所以点开一封未读，角标当场减一。
 */
object Badge {

    private val pool = Executors.newSingleThreadExecutor()

    @Volatile private var last = -1

    /** 查库后刷新：任何线程调用都安全 */
    fun refresh(ctx: Context) {
        val app = ctx.applicationContext
        pool.execute {
            runCatching {
                // 这里是自己的后台线程，直接阻塞等待 Room 的 IO 查询即可
                val n = kotlinx.coroutines.runBlocking {
                    AppDatabase.get(app).messages().totalUnread()
                }
                if (n != last) apply(app, n)
            }
        }
    }

    /** 已知数量时直接刷新（避免再查一次库） */
    fun apply(ctx: Context, count: Int) {
        val app = ctx.applicationContext
        val n = count.coerceAtLeast(0)
        last = n
        // 1) 厂商桌面：ContentProvider / 广播
        runCatching {
            if (n <= 0) me.leolin.shortcutbadger.ShortcutBadger.removeCount(app)
            else me.leolin.shortcutbadger.ShortcutBadger.applyCount(app, n)
        }
        // 2) 华为 / 荣耀：部分 HarmonyOS 版本 ShortcutBadger 打不到，这里再补一次官方 provider
        runCatching { huaweiBadge(app, n) }
    }

    /** 华为 / 荣耀桌面角标 provider：change_badge */
    private fun huaweiBadge(ctx: Context, count: Int) {
        val cls = launchClass(ctx)
        val authorities = arrayOf(
            "com.huawei.android.launcher.settings/badge/",
            "com.hihonor.android.launcher.settings/badge/"
        )
        for (a in authorities) {
            runCatching {
                val extras = android.os.Bundle().apply {
                    putString("package", ctx.packageName)
                    putString("class", cls)
                    putInt("badgenumber", count)
                }
                ctx.contentResolver.call(
                    android.net.Uri.parse("content://$a"), "change_badge", null, extras
                )
            }
        }
    }

    private fun launchClass(ctx: Context): String =
        ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.component?.className
            ?: (ctx.packageName + ".MainActivity")
}
