package com.rogan.cloudmail.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.navigation.NavHostController
import com.rogan.cloudmail.data.Prefs

/**
 * 权限总览：把所有用得到的权限列在一屏，开启状态实时刷新。
 *
 * 关键点是「不靠重进页面」：从系统设置页返回时用 ON_RESUME 重新读一遍，
 * 用户在里面开了或关了，回到这里状态立刻变。
 *
 * 每项分两种通道：
 * - 普通运行时权限：点一下直接弹系统授权框（已经拒绝两次的会静默失败，那时提示去系统设置）；
 * - 特殊权限（通知、电池优化、通知使用权、安装未知应用）：只能跳系统页，回来靠 ON_RESUME 刷新。
 */
private data class PermRow(
    val key: String,
    val title: String,
    val desc: String,
    val icon: ImageVector,
    /** 运行时权限名；空表示只能跳系统页 */
    val manifestPerm: String = "",
    /** 是否已开启 */
    val granted: (Context) -> Boolean,
    /** 跳系统页（关闭/开启都在那里） */
    val openSystem: (Context) -> Unit = { ctx -> openAppDetail(ctx) },
    /** 只用来展示状态，不提供申请（比如定位这种可选能力） */
    val optional: Boolean = false
)

private fun openAppDetail(ctx: Context) {
    runCatching {
        ctx.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", ctx.packageName, null)
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

private fun runtimeGranted(ctx: Context, perm: String): Boolean =
    ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED

private val ALL_PERMS: List<PermRow> = listOf(
    PermRow(
        key = "notif",
        title = "通知",
        desc = "新邮件、发送结果、验证码、提醒都靠它送达；关掉后只能在 App 内看到",
        icon = Icons.Default.Notifications,
        granted = { ctx -> androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled() },
        openSystem = { ctx ->
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    ),
    PermRow(
        key = "battery",
        title = "后台不被休眠",
        desc = "加入电池优化白名单，息屏久了也能持续收信（不然系统会掐断长连接）",
        icon = Icons.Default.BatterySaver,
        granted = { ctx -> com.rogan.cloudmail.mail.KeepAlive.isIgnoringBatteryOptimizations(ctx) },
        openSystem = { ctx -> com.rogan.cloudmail.mail.KeepAlive.requestIgnoreBatteryOptimizations(ctx) }
    ),
    PermRow(
        key = "read_sms",
        title = "读取短信",
        desc = "短信页要读系统短信库才能显示会话与验证码",
        icon = Icons.Default.Sms,
        manifestPerm = Manifest.permission.READ_SMS,
        granted = { ctx -> runtimeGranted(ctx, Manifest.permission.READ_SMS) }
    ),
    PermRow(
        key = "send_sms",
        title = "发送短信",
        desc = "回复、转发、新建短信都要它；不授权就只能看不能发",
        icon = Icons.Default.Sms,
        manifestPerm = Manifest.permission.SEND_SMS,
        granted = { ctx -> runtimeGranted(ctx, Manifest.permission.SEND_SMS) }
    ),
    PermRow(
        key = "receive_sms",
        title = "接收短信",
        desc = "验证码到达时立刻提取并推送通知，不用等 App 自己去读",
        icon = Icons.Default.Sms,
        manifestPerm = Manifest.permission.RECEIVE_SMS,
        granted = { ctx -> runtimeGranted(ctx, Manifest.permission.RECEIVE_SMS) }
    ),
    PermRow(
        key = "notif_access",
        title = "通知使用权（读取验证码）",
        desc = "「通知使用权」里勾选缘由，才能从别的 App 通知里抓验证码"
            + "（部分国产系统短信不走短信库，只能从通知里读）",
        icon = Icons.Default.AccessTime,
        granted = { ctx -> com.rogan.cloudmail.mail.SmsNotificationListener.isEnabled(ctx) },
        openSystem = { ctx ->
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    ),
    PermRow(
        key = "read_contacts",
        title = "读取通讯录",
        desc = "短信列表显示真实头像、转发时选联系人、聊天备注名",
        icon = Icons.Default.Contacts,
        manifestPerm = Manifest.permission.READ_CONTACTS,
        granted = { ctx -> runtimeGranted(ctx, Manifest.permission.READ_CONTACTS) }
    ),
    PermRow(
        key = "write_contacts",
        title = "修改通讯录",
        desc = "为陌生号码新建联系人、改头像、删头像",
        icon = Icons.Default.Contacts,
        manifestPerm = Manifest.permission.WRITE_CONTACTS,
        granted = { ctx -> runtimeGranted(ctx, Manifest.permission.WRITE_CONTACTS) }
    ),
    PermRow(
        key = "call",
        title = "拨打电话",
        desc = "短信页点电话图标直接拨号（不授权时会跳系统拨号盘）",
        icon = Icons.Default.Call,
        manifestPerm = Manifest.permission.CALL_PHONE,
        granted = { ctx -> runtimeGranted(ctx, Manifest.permission.CALL_PHONE) }
    ),
    PermRow(
        key = "calendar",
        title = "日历读写",
        desc = "新建/修改/删除提醒，与系统日历同一份",
        icon = Icons.Default.CalendarMonth,
        manifestPerm = Manifest.permission.WRITE_CALENDAR,
        granted = { ctx ->
            runtimeGranted(ctx, Manifest.permission.READ_CALENDAR) &&
                runtimeGranted(ctx, Manifest.permission.WRITE_CALENDAR)
        }
    ),
    PermRow(
        key = "install",
        title = "安装未知应用",
        desc = "检查更新后直接安装新版本；不授权只能下载，再手动去文件管理器装",
        icon = Icons.Default.Android,
        granted = { ctx ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ctx.packageManager.canRequestPackageInstalls()
            else true
        },
        openSystem = { ctx ->
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ctx.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${ctx.packageName}")
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } else openAppDetail(ctx)
            }
        }
    ),
    PermRow(
        key = "exact_alarm",
        title = "精确闹钟",
        desc = "日历提醒要准时响；Android 12+ 不授权时提醒可能晚几分钟",
        icon = Icons.Default.AccessTime,
        granted = { ctx ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                android.app.AlarmManager::class.java.let {
                    runCatching {
                        (ctx.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager)
                            .canScheduleExactAlarms()
                    }.getOrDefault(false)
                }
            else true
        },
        openSystem = { ctx ->
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    ctx.startActivity(
                        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                            .setData(Uri.parse("package:${ctx.packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } else openAppDetail(ctx)
            }
        }
    ),
    PermRow(
        key = "camera",
        title = "相机",
        desc = "网页里拍照上传、扫码等场景按需询问，不用时不弹",
        icon = Icons.Default.CameraAlt,
        manifestPerm = Manifest.permission.CAMERA,
        granted = { ctx -> runtimeGranted(ctx, Manifest.permission.CAMERA) },
        optional = true
    ),
    PermRow(
        key = "mic",
        title = "麦克风",
        desc = "网页语音输入、语音搜索按需询问",
        icon = Icons.Default.Mic,
        manifestPerm = Manifest.permission.RECORD_AUDIO,
        granted = { ctx -> runtimeGranted(ctx, Manifest.permission.RECORD_AUDIO) },
        optional = true
    ),
    PermRow(
        key = "location",
        title = "位置",
        desc = "网页里定位服务（如地图、附近门店）按需询问",
        icon = Icons.Default.Place,
        manifestPerm = Manifest.permission.ACCESS_FINE_LOCATION,
        granted = { ctx ->
            runtimeGranted(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ||
                runtimeGranted(ctx, Manifest.permission.ACCESS_COARSE_LOCATION)
        },
        optional = true
    )
)

@Composable
fun PermissionsScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    // 全量重算的状态：每次 ON_RESUME 加一个 nonce，整屏状态重新读
    var nonce by remember { mutableStateOf(0) }
    var pendingKey by remember { mutableStateOf("") }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        nonce++
        // 系统不给弹框（拒绝过两次）时 result 里就是 false，此时引导去系统设置
        val ok = result.values.any { it }
        if (!ok && pendingKey.isNotBlank()) {
            val row = ALL_PERMS.firstOrNull { it.key == pendingKey }
            if (row != null && !row.granted(ctx)) {
                android.widget.Toast.makeText(
                    ctx,
                    "系统没有弹出授权框，可能已被拒绝过两次；点右侧「设置」在系统页面里手动开启",
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
        pendingKey = ""
    }

    // 从系统权限页/设置页返回：立刻重读所有状态
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) nonce++
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    val rows = remember(nonce) {
        // 状态在组合时求值（nonce 变化就是一次新的读取）
        ALL_PERMS.map { it to it.granted(ctx) }
    }
    val okCount = rows.count { it.second }
    val allCount = rows.size

    Scaffold(
        containerColor = Ink,
        topBar = {
            YyTopBar(
                title = "权限",
                subtitle = "已开启 $okCount / $allCount · 点一行直接申请或去系统页",
                onBack = { nav.safeBack() },
                actions = {
                    YyIconBtn(Icons.Default.AccessTime, "跳系统应用设置") { openAppDetail(ctx) }
                }
            )
        }
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
        ) {
            item {
                Text(
                    "这里列出缘由用到的全部权限。开关可能在系统里（通知、电池优化、通知使用权），"
                        + "点击对应行会跳到那页；从系统返回时这里会立刻刷新，不用退出重进。",
                    fontSize = 11.5.sp, color = CreamDim, lineHeight = 17.sp,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp)
                )
            }
            items(rows, key = { it.first.key }) { pair ->
                val row = pair.first
                val on = pair.second
                PermCard(row, on) {
                    if (row.optional && !on) {
                        // 可选权限：点了就申请，但说明里写清「不用时不弹」
                        pendingKey = row.key
                        launcher.launch(arrayOf(row.manifestPerm))
                    } else if (row.manifestPerm.isNotBlank() && !on) {
                        pendingKey = row.key
                        if (row.key == "calendar") {
                            launcher.launch(
                                arrayOf(
                                    Manifest.permission.READ_CALENDAR,
                                    Manifest.permission.WRITE_CALENDAR
                                )
                            )
                        } else launcher.launch(arrayOf(row.manifestPerm))
                    } else {
                        row.openSystem(ctx)
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun PermCard(row: PermRow, on: Boolean, onClick: () -> Unit) {
    YyCard(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClick)
                .padding(horizontal = 13.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(36.dp).clip(RoundedCornerShape(12.dp))
                    .background(if (on) AmberWash else InkHigh),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    row.icon, null, Modifier.size(18.dp),
                    tint = if (on) Amber else CreamDim
                )
            }
            Column(Modifier.weight(1f).padding(start = 11.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        row.title, fontSize = 14.sp, color = Cream, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (row.optional) {
                        Spacer(Modifier.width(6.dp))
                        YyTag("按需", CreamDim, InkHigh)
                    }
                }
                Text(
                    row.desc, fontSize = 11.sp,
                    color = if (on) CreamDim else Amber.copy(alpha = 0.85f),
                    lineHeight = 16.sp, modifier = Modifier.padding(top = 2.dp)
                )
            }
            Spacer(Modifier.width(8.dp))
            if (on) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.CheckCircle, null, Modifier.size(15.dp), tint = Amber)
                    Text(" 已开启", fontSize = 11.sp, color = Amber)
                }
            } else {
                YyTag(if (row.manifestPerm.isNotBlank()) "去开启" else "去设置", Amber, AmberWash)
            }
        }
    }
}
