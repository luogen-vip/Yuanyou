package com.rogan.cloudmail.ui

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.rogan.cloudmail.MainActivity
import com.rogan.cloudmail.R
import com.rogan.cloudmail.mail.AppNotify

/**
 * 通知管理：把系统里每个通知渠道的真实状态摊开给用户看。
 * 3.9.9 收到“全部通知都关闭”的反馈，实际是重装后 Android 13+ 把通知权限重置成关闭，
 * 应用无法自己打开，只能引导到系统设置；这里同时提供一条测试通知，点一下就能验证是否恢复。
 */
@Composable
fun NotifySettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var tick by remember { mutableStateOf(0) }
    var toast by remember { mutableStateOf<String?>(null) }
    val nm = remember { ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager }
    val enabled = remember(tick) { NotificationManagerCompat.from(ctx).areNotificationsEnabled() }
    // 渠道只需要建一次。以前直接写在组合体里，页面每 0.7 秒的 tick 重组都会再查/再建一遍渠道，
    // 停留十秒就是十几次 NotificationManager 的 Binder 调用（BUG-32）
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 26) AppNotify.ensureChannels(ctx)
        ensureFestivalChannel(ctx)
    }

    // 从系统设置/单个渠道设置返回时必须重新读一次：以前只有点「测试通知」才刷新，
    // 用户改完开关回来看到的还是旧状态，以为没生效
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START || event == Lifecycle.Event.ON_RESUME) tick++
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    // 部分系统(荣耀/鸿蒙)从渠道设置返回时不会给页面发 ON_RESUME，只给 Activity；
    // 页面停留期间轻量轮询一次系统状态，保证开关改完回来立刻是新状态，不用退出再进。
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(700)
            tick++
        }
    }

    // 自检：未读到的渠道补建一次，保证系统设置里能逐项看到
    val channels = remember(tick) {
        if (Build.VERSION.SDK_INT >= 26) nm.notificationChannels
            .filter { it.id in setOf(AppNotify.CH_MAIL, AppNotify.CH_MAIL_BELL, AppNotify.CH_MAIL_ALARM, AppNotify.CH_MAIL_SILENT, AppNotify.CH_SEND_OK, AppNotify.CH_SEND_FAIL, AppNotify.CH_SENDING, AppNotify.CH_PUSH, "cloudmail_festival") }
        else emptyList()
    }

    Scaffold(topBar = { YyTopBar("通知管理", subtitle = "逐项查看系统里的真实开关", onBack = onBack) }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 8.dp)
        ) {
            YyCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Notifications, null, tint = if (enabled) Sage else Danger)
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text("允许通知", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (enabled) "已开启" else "已关闭：新邮件、发送结果、节日提醒都不会出现",
                                fontSize = 11.5.sp, color = if (enabled) CreamDim else Danger, lineHeight = 17.sp
                            )
                        }
                        TextButton(onClick = {
                            runCatching {
                                ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                    putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                })
                            }
                        }) { Text(if (enabled) "系统设置" else "去开启", color = Amber) }
                    }
                    if (!enabled) Text(
                        "提示：卸载重装或系统清理后，Android 13 及以上会把通知权限恢复成关闭，需要手动允许一次；" +
                            "应用自己没有权限替你打开。",
                        fontSize = 11.sp, color = CreamDim, lineHeight = 17.sp,
                        modifier = Modifier.padding(top = 10.dp)
                    )
                    Spacer(Modifier.height(10.dp))
                    YyButton("发一条测试通知", {
                        runCatching {
                            AppNotify.ensureChannels(ctx)
                            ensureFestivalChannel(ctx)
                            val pi = PendingIntent.getActivity(
                                ctx, 9201, Intent(ctx, MainActivity::class.java),
                                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                            )
                            val n = NotificationCompat.Builder(ctx, AppNotify.CH_MAIL)
                                .setSmallIcon(R.drawable.ic_stat_brand)
                                .setContentTitle("缘由 · 通知测试")
                                .setContentText("看到这条说明新邮件通知是通的")
                                .setPriority(NotificationCompat.PRIORITY_HIGH)
                                .setAutoCancel(true)
                                .setContentIntent(pi)
                                .build()
                            NotificationManagerCompat.from(ctx).notify(9210, n)
                            toast = if (NotificationManagerCompat.from(ctx).areNotificationsEnabled())
                                "已发送测试通知；没看到请检查上方总开关和新邮件渠道"
                            else "系统仍禁止通知，请先在系统设置里允许"
                        }.onFailure { toast = "发送失败：${it.message ?: it.javaClass.simpleName}" }
                        tick++
                    }, primary = false, icon = Icons.Default.Notifications)
                }
            }

            Spacer(Modifier.height(12.dp))
            Text("各渠道状态", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Cream,
                modifier = Modifier.padding(start = 6.dp, top = 4.dp, bottom = 6.dp))
            val meta = listOf(
                Triple(AppNotify.CH_MAIL, "新邮件 · 默认", "收到新邮件：横幅 + 系统提示音"),
                Triple(AppNotify.CH_MAIL_BELL, "新邮件 · 铃声", "设置里选「铃声」时使用"),
                Triple(AppNotify.CH_MAIL_ALARM, "新邮件 · 警报", "设置里选「警报」时使用"),
                Triple(AppNotify.CH_MAIL_SILENT, "新邮件 · 静音", "设置里选「静音」或免打扰时段自动使用"),
                Triple(AppNotify.CH_SEND_OK, "发送成功", "邮件寄出后的确认提示"),
                Triple(AppNotify.CH_SEND_FAIL, "发送失败", "用警示音提醒，避免以为已发出"),
                Triple(AppNotify.CH_SENDING, "发送中", "发送过程的低优先级状态"),
                Triple(AppNotify.CH_PUSH, "实时收信", "常驻静音通知，用于保持长连接（设计上就是静默）"),
                Triple("cloudmail_festival", "节日彩蛋", "节日当天的提醒")
            )
            meta.forEach { (id, name, desc) ->
                val ch = channels.firstOrNull { it.id == id }
                val state = when {
                    !enabled -> "已关闭"
                    ch == null -> "未创建"
                    ch.importance == NotificationManager.IMPORTANCE_NONE -> "已关闭"
                    ch.importance <= NotificationManager.IMPORTANCE_MIN -> "静默"
                    ch.importance == NotificationManager.IMPORTANCE_LOW -> "低优先级"
                    ch.importance == NotificationManager.IMPORTANCE_DEFAULT -> "默认"
                    else -> "重要（横幅+声音）"
                }
                YyCard(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            if (Build.VERSION.SDK_INT >= 26 && ch != null) runCatching {
                                ctx.startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                                    putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                                    putExtra(Settings.EXTRA_CHANNEL_ID, id)
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                })
                            } else runCatching {
                                ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                    putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                })
                            }
                        }.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(name, fontSize = 14.sp, color = Cream, fontWeight = FontWeight.Medium)
                            Text(desc, fontSize = 11.sp, color = CreamDim, lineHeight = 16.sp)
                        }
                        Text(
                            state, fontSize = 11.5.sp,
                            color = when (state) {
                                "已关闭", "未创建" -> Danger
                                "静默", "低优先级" -> Amber
                                else -> Sage
                            }
                        )
                        Text("  ›", fontSize = 16.sp, color = CreamDim)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.padding(horizontal = 6.dp)) {
                Icon(Icons.Default.Info, null, tint = CreamDim, modifier = Modifier.size(15.dp))
                Text(
                    "「发送中」是低优先级状态通知，设计上只显示在通知栏、不弹横幅也不响铃，这是正常的；" +
                        "真正的新邮件/发送成功/发送失败才会提醒。\n" +
                        "如果「新邮件」这一行显示「重要」但实测只响铃不弹横幅：点进去检查系统里的「弹出通知/允许打扰」是否被单独关掉。" +
                        "Android 8 以上这个开关由系统渠道控制，应用无法替你强制打开。",
                    fontSize = 10.5.sp, color = CreamDim, lineHeight = 16.sp,
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
            toast?.let {
                Text(it, color = Amber, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp, start = 6.dp))
            }
            Spacer(Modifier.height(26.dp))
        }
    }
}

private fun ensureFestivalChannel(ctx: Context) {
    if (Build.VERSION.SDK_INT < 26) return
    runCatching {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel("cloudmail_festival") == null) {
            nm.createNotificationChannel(
                NotificationChannel("cloudmail_festival", "节日彩蛋", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "节日当天的彩蛋提醒"
                }
            )
        }
    }
}
