package com.rogan.cloudmail.ui

import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.rogan.cloudmail.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/* ============ 设置页 ============ */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val db = AppDatabase.get(ctx)
    var accounts by remember { mutableStateOf<List<Account>>(emptyList()) }
    var showCrash by remember { mutableStateOf(false) }
    // 检查更新：null=还没查过，busy=正在查，checked=结果
    var updateBusy by remember { mutableStateOf(false) }
    var updateText by remember { mutableStateOf("") }
    var updateRelease by remember { mutableStateOf<com.rogan.cloudmail.data.UpdateChecker.Release?>(null) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var showReadyDialog by remember { mutableStateOf(false) }
    // 下载由前台服务在后台跑，这里只订阅它的进度
    val dst by UpdateDownloader.st.collectAsState()
    val curVersion = remember { com.rogan.cloudmail.data.UpdateChecker.currentVersionName(ctx) }
    val savedNewer = dst.phase == UpdateDownloader.Phase.DONE &&
        com.rogan.cloudmail.data.UpdateChecker.isNewer(dst.version, curVersion)
    // 刚下完就把安装窗口递到眼前；App 在后台则由系统通知兜住
    var lastPhase by remember { mutableStateOf(UpdateDownloader.Phase.IDLE) }
    LaunchedEffect(Unit) { UpdateDownloader.restore(ctx) }
    LaunchedEffect(dst.phase) {
        if (lastPhase == UpdateDownloader.Phase.RUNNING && dst.phase == UpdateDownloader.Phase.DONE) {
            showUpdateDialog = false
            showReadyDialog = true
        }
        if (dst.phase == UpdateDownloader.Phase.DONE &&
            !com.rogan.cloudmail.data.UpdateChecker.isNewer(dst.version, curVersion)
        ) {
            // 这版已经装上了，安装包留着没意义
            UpdateDownloader.forget(ctx)
        }
        lastPhase = dst.phase
    }
    // 点「下载并安装」：交给前台服务，弹窗关掉也继续下
    val startDownload: (com.rogan.cloudmail.data.UpdateChecker.Release) -> Unit = { rel ->
        if (rel.apkUrl.isBlank()) {
            android.widget.Toast.makeText(ctx, "这个版本没有上传安装包，请到 Release 页面看看",
                android.widget.Toast.LENGTH_LONG).show()
        } else {
            UpdateDownloader.start(ctx, rel.version, rel.apkUrl, rel.apkName, rel.apkSize)
        }
    }
    val installDownloaded = {
        val p = dst.path
        val ok = p.isNotBlank() && UpdateDownloader.install(ctx, p)
        if (!ok) {
            android.widget.Toast.makeText(
                ctx,
                "安装包已下载到：" + p + "\n如果没弹出安装界面，先允许「安装未知应用」再点一次",
                android.widget.Toast.LENGTH_LONG
            ).show()
        }
        ok
    }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf("") }
    var pendingImport by remember { mutableStateOf<android.net.Uri?>(null) }
    // 短信验证码通知：默认关闭，必须用户主动开启并授予 RECEIVE_SMS 才生效
    var smsOtp by remember { mutableStateOf(Prefs.getBool("sms_otp_enabled", false)) }
    var readSmsOk by remember {
        mutableStateOf(ctx.checkSelfPermission(android.Manifest.permission.READ_SMS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED)
    }
    var notifAccessOk by remember {
        mutableStateOf(com.rogan.cloudmail.mail.SmsNotificationListener.isEnabled(ctx))
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_200)
            notifAccessOk = com.rogan.cloudmail.mail.SmsNotificationListener.isEnabled(ctx)
        }
    }
    // 通讯录权限只用于把短信发件号码匹配成联系人头像；拒绝不影响验证码通知
    var contactsOk by remember {
        mutableStateOf(ctx.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED)
    }
    val contactsPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        contactsOk = granted
        android.widget.Toast.makeText(
            ctx,
            if (granted) "已允许匹配联系人头像" else "未允许通讯录，短信通知将使用默认头像",
            android.widget.Toast.LENGTH_SHORT
        ).show()
    }
    fun askContactsForSmsAvatar() {
        if (contactsOk) return
        if (ctx.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) contactsOk = true
        else contactsPermLauncher.launch(android.Manifest.permission.READ_CONTACTS)
    }
    val smsPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        fun granted(p: String) = result[p] ?: (ctx.checkSelfPermission(p) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED)
        val recv = granted(android.Manifest.permission.RECEIVE_SMS)
        val read = granted(android.Manifest.permission.READ_SMS)
        readSmsOk = read
        smsOtp = recv
        Prefs.setBool("sms_otp_enabled", recv)
        if (recv) {
            // read=false 时广播接收仍然可用；read=true 时再加收件箱兜底扫描
            com.rogan.cloudmail.mail.SmsInboxScanner.onEnabled(ctx)
            askContactsForSmsAvatar()
        } else {
            com.rogan.cloudmail.mail.SmsInboxScanner.stop(ctx)
        }
        android.widget.Toast.makeText(
            ctx,
            when {
                !recv -> "未授予短信权限，短信验证码通知保持关闭"
                !read -> "广播已开启；未允许读取新短信，部分机型可能收不到验证码"
                else -> "短信验证码通知已开启（广播 + 收件箱兜底）"
            },
            android.widget.Toast.LENGTH_LONG
        ).show()
    }

    // 导出：系统「另存为」，默认进下载目录，文件名带日期
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = "正在打包备份…"
        scope.launch {
            val msg = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.openOutputStream(uri)?.use { out ->
                        val r = Backup.export(ctx, db, out)
                        "备份完成：邮件 ${r.messages} 封、联系人 ${r.contacts} 位、草稿 ${r.drafts} 封、附件 ${r.attachments} 个（账号 ${r.accounts} 个，不含密码）"
                    } ?: "无法写入所选位置"
                }.getOrElse { "导出失败：${it.message ?: it.javaClass.simpleName}" }
            }
            busy = ""
            android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show()
        }
    }
    // 导入：选 zip，先确认再写入，避免误覆盖
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pendingImport = uri
    }

    if (busy.isNotBlank()) {
        AlertDialog(
            onDismissRequest = {}, confirmButton = {},
            title = { Text("请稍候", color = Cream) },
            text = { Text(busy, color = CreamDim) }
        )
    }
    pendingImport?.let { uri ->
        AlertDialog(
            onDismissRequest = { pendingImport = null },
            title = { Text("导入这份备份？", color = Cream) },
            text = {
                Text(
                    "会把备份里的账号配置、邮件、联系人、标签、草稿合并进本机：同邮箱的账号不会覆盖你现在的密码，" +
                        "已存在的联系人和标签不会重复创建。服务器上的邮件不受影响。",
                    color = CreamDim, fontSize = 12.5.sp, lineHeight = 20.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingImport = null
                    busy = "正在导入…"
                    scope.launch {
                        val msg = withContext(Dispatchers.IO) {
                            runCatching {
                                ctx.contentResolver.openInputStream(uri)?.use { ins ->
                                    val r = Backup.import(ctx, db, ins)
                                    "导入完成：新增账号 ${r.accounts} 个、邮件 ${r.messages} 封、联系人 ${r.contacts} 位、草稿 ${r.drafts} 封、附件 ${r.attachments} 个。" +
                                        if (r.accounts > 0) "新增账号请在「我的邮箱」里补填一次密码/授权码。" else ""
                                } ?: "无法读取所选文件"
                            }.getOrElse { "导入失败：${it.message ?: it.javaClass.simpleName}" }
                        }
                        busy = ""
                        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show()
                    }
                }) { Text("导入", color = Amber) }
            },
            dismissButton = { TextButton(onClick = { pendingImport = null }) { Text("取消", color = CreamDim) } },
            containerColor = InkRaised
        )
    }

    LaunchedEffect(Unit) { accounts = db.accounts().all().sortedWith(compareByDescending<Account> { it.isDefault }.thenBy { it.id }) }

    Scaffold(
        topBar = {
            YyTopBar(
                title = "设置",
                subtitle = "账号、签名、提醒与存储",
                onBack = { nav.safeBack() }
            )
        }
    ) { pad ->
        val versionName = remember {
            runCatching {
                ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "3.9.21"
            }.getOrDefault("3.9.21")
        }
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState())) {
            YySectionLabel("我的邮箱")
            accounts.forEach { a ->
                YyCard(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)
                        .clickable { nav.navigate("editAccount/${a.id}") }
                ) {
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(a, 38.dp)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    a.nickname.ifBlank { a.email }, fontSize = 14.sp, color = Cream,
                                    fontWeight = FontWeight.Medium, maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (a.isDefault) {
                                    Spacer(Modifier.width(6.dp)); YyTag("主邮箱")
                                }
                            }
                            Text(
                                a.email, fontSize = 11.5.sp, color = CreamDim, maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }
                        Icon(Icons.Default.ChevronRight, null, Modifier.size(18.dp), tint = CreamDim)
                    }
                }
            }
            if (accounts.isEmpty()) Text(
                "尚未添加邮箱账号", fontSize = 12.sp, color = CreamDim,
                modifier = Modifier.padding(start = 20.dp, top = 4.dp)
            )
            Box(Modifier.padding(start = 14.dp, top = 8.dp)) {
                YyButton("添加邮箱账号", { nav.navigate("addAccount") }, primary = false, icon = Icons.Default.PersonAdd)
            }

            YySectionLabel("收信")
            val realtime0 = remember { mutableStateOf(com.rogan.cloudmail.mail.MailPushService.isEnabled(ctx)) }
            YyCard(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(36.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).background(AmberWash),
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Default.Bolt, null, Modifier.size(18.dp), tint = Amber) }
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text("后台实时收信", fontSize = 14.sp, color = Cream, fontWeight = FontWeight.Medium)
                        Text(
                            "与服务器保持长连接，新信秒到；开启后状态栏有一条静音常驻通知",
                            fontSize = 11.sp, color = CreamDim, lineHeight = 16.sp
                        )
                    }
                    Switch(
                        checked = realtime0.value,
                        onCheckedChange = {
                            // 先把开关状态反馈给用户，真正的启停丢到后台，避免卡住设置页
                            realtime0.value = it
                            com.rogan.cloudmail.mail.MailPushService.setEnabled(ctx, it)
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color(0xFF23150A), checkedTrackColor = Amber,
                            uncheckedThumbColor = CreamDim, uncheckedTrackColor = InkHigh,
                            uncheckedBorderColor = InkLine
                        )
                    )
                }
            }

            // 正文远程图片：默认不自动加载，避免营销邮件的 1x1 追踪像素泄露 IP/打开时间。
            // 需要看图时在正文顶部点「显示图片」，只对当前这封生效；也可以在下面打开自动加载。
            var remoteAuto by remember { mutableStateOf(Prefs.getBool("remote_images_auto", false)) }
            YyCard(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(36.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).background(AmberWash),
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Default.Image, null, Modifier.size(18.dp), tint = Amber) }
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text("自动加载邮件图片", fontSize = 14.sp, color = Cream, fontWeight = FontWeight.Medium)
                        Text(
                            "默认关闭：远程图片不自动请求，点正文顶部「显示图片」才加载，避免追踪像素；打开后所有邮件图片自动加载",
                            fontSize = 11.sp, color = CreamDim, lineHeight = 16.sp
                        )
                    }
                    Switch(
                        checked = remoteAuto,
                        onCheckedChange = { remoteAuto = it; Prefs.setBool("remote_images_auto", it) },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color(0xFF23150A), checkedTrackColor = Amber,
                            uncheckedThumbColor = CreamDim, uncheckedTrackColor = InkHigh,
                            uncheckedBorderColor = InkLine
                        )
                    )
                }
            }

            // 短信验证码：和邮件通知分开，标题明确写「短信」，避免用户误以为是邮件
            YyCard(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(36.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).background(AmberWash),
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Default.Message, null, Modifier.size(18.dp), tint = Amber) }
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text("短信验证码通知", fontSize = 14.sp, color = Cream, fontWeight = FontWeight.Medium)
                        Text(
                            "优先监听新到短信广播；部分机型只把短信发给默认短信应用，可再允许「读取新短信」做收件箱兜底。只读开启后的新短信行，不读历史、不保存正文、不上传。锁屏默认隐藏验证码，点「复制验证码」才写入剪贴板",
                            fontSize = 11.sp, color = CreamDim, lineHeight = 16.sp
                        )
                        Text(
                            if (contactsOk) "联系人头像：已授权，号码能匹配到联系人时显示真实头像；没有照片才用姓名首字"
                            else "联系人头像：未授权，当前显示首字母/尾号默认头像。点下方「允许显示联系人头像」后即可匹配真实头像",
                            fontSize = 10.5.sp,
                            color = if (contactsOk) Sage else Amber,
                            lineHeight = 15.sp,
                            modifier = Modifier.padding(top = 3.dp)
                        )
                        Text(
                            if (notifAccessOk) "系统短信通知监听：已开启（广播/收件箱都漏掉时的第三重兜底）"
                            else "系统短信通知监听：未开启（RCS/5G 或广播被 ROM 拦截时，可再开这一重兜底）",
                            fontSize = 10.5.sp,
                            color = if (notifAccessOk) Sage else CreamDim,
                            lineHeight = 15.sp,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                    Switch(
                        checked = smsOtp,
                        onCheckedChange = { want ->
                            if (!want) {
                                smsOtp = false
                                Prefs.setBool("sms_otp_enabled", false)
                            } else {
                                val recv = ctx.checkSelfPermission(android.Manifest.permission.RECEIVE_SMS) ==
                                    android.content.pm.PackageManager.PERMISSION_GRANTED
                                val read = ctx.checkSelfPermission(android.Manifest.permission.READ_SMS) ==
                                    android.content.pm.PackageManager.PERMISSION_GRANTED
                                if (recv && read) {
                                    smsOtp = true
                                    Prefs.setBool("sms_otp_enabled", true)
                                    com.rogan.cloudmail.mail.SmsInboxScanner.onEnabled(ctx)
                                    askContactsForSmsAvatar()
                                } else smsPermLauncher.launch(
                                    arrayOf(
                                        android.Manifest.permission.RECEIVE_SMS,
                                        android.Manifest.permission.READ_SMS
                                    )
                                )
                            }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color(0xFF23150A), checkedTrackColor = Amber,
                            uncheckedThumbColor = CreamDim, uncheckedTrackColor = InkHigh,
                            uncheckedBorderColor = InkLine
                        )
                    )
                }
            }

            if (smsOtp) Row(
                Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!contactsOk) TextButton(
                    onClick = { askContactsForSmsAvatar() },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                ) { Text("允许显示联系人头像（可选）", fontSize = 11.5.sp, color = Amber) }
                if (!readSmsOk) TextButton(
                    onClick = { smsPermLauncher.launch(arrayOf(android.Manifest.permission.READ_SMS)) },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                ) { Text("开启短信收件箱兜底（可选）", fontSize = 11.5.sp, color = Amber) }
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = {
                        com.rogan.cloudmail.mail.AppNotify.newSms(ctx, "10086", "123456", "短信验证码")
                        android.widget.Toast.makeText(ctx, "已发测试通知，若看不到请检查通知权限", android.widget.Toast.LENGTH_SHORT).show()
                    },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                ) { Text("测试短信通知", fontSize = 11.5.sp, color = CreamDim) }
            }

            if (smsOtp && !notifAccessOk) Row(
                Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = {
                        runCatching {
                            ctx.startActivity(
                                android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                        android.widget.Toast.makeText(ctx, "在系统列表里勾选「缘由 · 短信验证码」", android.widget.Toast.LENGTH_LONG).show()
                    },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                ) { Text("开启通知读取兜底（可选）", fontSize = 11.5.sp, color = Amber) }
                Text("用于广播和收件箱都漏掉的短信", fontSize = 10.5.sp, color = CreamDim)
            }

            // 新邮件音效 / 夜间免打扰：系统通知渠道按音效分轨，选择后立即生效
            var mailSound by remember { mutableStateOf(Prefs.uiString("mail_sound", "default")) }
            var dndOn by remember { mutableStateOf(Prefs.getBool("dnd_enabled", false)) }
            var dndStart by remember { mutableIntStateOf(Prefs.getInt("dnd_start", 22)) }
            var dndEnd by remember { mutableIntStateOf(Prefs.getInt("dnd_end", 8)) }
            YyCard(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.MusicNote, null, Modifier.size(19.dp), tint = Amber)
                        Text("新邮件提示音", fontSize = 14.sp, color = Cream, fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(start = 8.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 8.dp)) {
                        listOf("default" to "默认", "bell" to "铃声", "alarm" to "警报", "silent" to "静音").forEach { (k, label) ->
                            val sel = mailSound == k
                            Text(label, fontSize = 11.5.sp, color = if (sel) Ink else CreamDim,
                                modifier = Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(18.dp))
                                    .background(if (sel) Amber else InkHigh)
                                    .clickable {
                                        mailSound = k
                                        Prefs.setUiString("mail_sound", k)
                                        com.rogan.cloudmail.mail.AppNotify.previewSound(ctx, k)
                                    }
                                    .padding(horizontal = 11.dp, vertical = 5.dp))
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(InkLine))
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                        Icon(Icons.Default.Bedtime, null, Modifier.size(19.dp), tint = Amber)
                        Column(Modifier.weight(1f).padding(start = 8.dp)) {
                            Text("夜间免打扰", fontSize = 14.sp, color = Cream, fontWeight = FontWeight.Medium)
                            val activeNow = com.rogan.cloudmail.mail.NotifyDnd.isActive()
                            Text("${dndStart.toString().padStart(2, '0')}:00 – ${dndEnd.toString().padStart(2, '0')}:00 新邮件静默到达，发送结果照常提醒" +
                                    if (dndOn) (if (activeNow) " · 当前静默中" else " · 当前不在时段") else "",
                                fontSize = 11.sp, color = if (dndOn && activeNow) Amber else CreamDim, lineHeight = 16.sp)
                        }
                        Switch(checked = dndOn, onCheckedChange = {
                            dndOn = it; Prefs.setBool("dnd_enabled", it)
                        }, colors = SwitchDefaults.colors(checkedThumbColor = Color(0xFF23150A), checkedTrackColor = Amber,
                            uncheckedThumbColor = CreamDim, uncheckedTrackColor = InkHigh, uncheckedBorderColor = InkLine))
                    }
                    if (dndOn) Row(Modifier.padding(start = 28.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("开始", fontSize = 11.sp, color = CreamDim)
                        TextButton(onClick = {
                            android.app.TimePickerDialog(ctx, { _, h, _ ->
                                dndStart = h; Prefs.setInt("dnd_start", h)
                            }, dndStart, 0, true).show()
                        }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                            Text("${dndStart.toString().padStart(2, '0')}:00", fontSize = 12.sp, color = Amber)
                        }
                        Text("结束", fontSize = 11.sp, color = CreamDim)
                        TextButton(onClick = {
                            android.app.TimePickerDialog(ctx, { _, h, _ ->
                                dndEnd = h; Prefs.setInt("dnd_end", h)
                            }, dndEnd, 0, true).show()
                        }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                            Text("${dndEnd.toString().padStart(2, '0')}:00", fontSize = 12.sp, color = Amber)
                        }
                    }
                }
            }

            // 后台存活：电池优化白名单。系统一休眠就会掐后台网络，长连接随之断掉，
            // 所以把「不受限制」这一项单独拎出来给用户点
            val batt = remember { mutableStateOf(com.rogan.cloudmail.mail.KeepAlive.isIgnoringBatteryOptimizations(ctx)) }
            // 从系统「电池优化」页返回时立刻重新读一遍状态：用户点完允许，这里马上变「已开启」，
            // 反过来用户去系统里关掉，回来也会马上变回「去设置」，不需要退出页面再进
            val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
            androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
                val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
                    if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                        batt.value = com.rogan.cloudmail.mail.KeepAlive.isIgnoringBatteryOptimizations(ctx)
                    }
                }
                lifecycleOwner.lifecycle.addObserver(obs)
                onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
            }
            YyCard(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                Row(
                    Modifier.fillMaxWidth().clickable {
                        com.rogan.cloudmail.mail.KeepAlive.requestIgnoreBatteryOptimizations(ctx)
                    }.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(36.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).background(AmberWash),
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Default.BatterySaver, null, Modifier.size(18.dp), tint = Amber) }
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text("后台不被系统休眠", fontSize = 14.sp, color = Cream, fontWeight = FontWeight.Medium)
                        Text(
                            if (batt.value) "已加入「不受限制」，休眠状态下也能持续收信"
                            else "点一下把缘由加入「不受限制」，否则息屏久了会被系统掐断长连接",
                            fontSize = 11.sp,
                            color = if (batt.value) CreamDim else Amber,
                            lineHeight = 16.sp
                        )
                    }
                    YyTag(if (batt.value) "已开启" else "去设置")
                }
            }

            YySectionLabel("管理")
            YyCard(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                val notifOn = androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled()
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { nav.navigate("notify") }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Notifications, null, Modifier.size(20.dp), tint = Amber)
                    Column(Modifier.weight(1f).padding(start = 10.dp)) {
                        Text("通知管理", fontSize = 14.sp, color = Cream, fontWeight = FontWeight.Medium)
                        Text(
                            if (notifOn) "新邮件、发送结果、节日提醒按渠道分别设置"
                            else "通知已被系统关闭，点这里去开启",
                            fontSize = 11.sp, color = if (notifOn) CreamDim else Danger
                        )
                    }
                    Text("›", fontSize = 18.sp, color = CreamDim)
                }
                Box(Modifier.padding(start = 52.dp).fillMaxWidth().height(1.dp).background(InkLine))
                // 权限总览：一屏看全所有权限的开关状态，点一行直接申请或跳系统页，返回即时刷新
                YyNavRow(Icons.Default.VerifiedUser, "权限总览", trailing = {
                    YyTag("查看 / 申请", CreamDim, InkHigh)
                }) { nav.navigate("permissions") }
                Box(Modifier.padding(start = 52.dp).fillMaxWidth().height(1.dp).background(InkLine))
                // 侧栏显示项：哪些显示哪些不显示，改完侧栏立刻变，不用重启
                YyNavRow(Icons.Default.MenuOpen, "侧栏显示项", trailing = {
                    // 读一下全局 version：在侧栏设置里拨完开关回来，这里的「已隐藏 N 项」也跟着变
                    DrawerPrefs.version.intValue
                    val hidden = com.rogan.cloudmail.ui.DrawerPrefs.hiddenCount()
                    YyTag(if (hidden > 0) "已隐藏 $hidden 项" else "全部显示", CreamDim, InkHigh)
                }) { nav.navigate("drawerSettings") }
                Box(Modifier.padding(start = 52.dp).fillMaxWidth().height(1.dp).background(InkLine))
                YyNavRow(Icons.Default.People, "联系人") { nav.navigate("contacts") }
                Box(Modifier.padding(start = 52.dp).fillMaxWidth().height(1.dp).background(InkLine))
                YyNavRow(Icons.Default.Search, "搜索邮件 / 联系人") { nav.navigate("search") }
            }

            YySectionLabel("系统账户")
            var sysAcc by remember { mutableStateOf(com.rogan.cloudmail.mail.YyAccount.accounts(ctx).isNotEmpty()) }
            YyCard(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.AccountCircle, null, Modifier.size(19.dp), tint = Amber)
                    Column(Modifier.weight(1f).padding(start = 8.dp)) {
                        Text("在「设置 → 账户」里显示缘由邮箱", fontSize = 14.sp, color = Cream, fontWeight = FontWeight.Medium)
                        Text(
                            if (sysAcc) "已接入：账户名是主邮箱 " + (com.rogan.cloudmail.mail.YyAccount.accounts(ctx).firstOrNull()?.name ?: "") +
                                "，系统里可查看/移除/点同步收信"
                            else "未接入：打开开关后，系统设置 → 账户 里会出现「缘由」",
                            fontSize = 11.sp, color = CreamDim, lineHeight = 16.sp
                        )
                    }
                    Switch(checked = sysAcc, onCheckedChange = { want ->
                        scope.launch {
                            if (want) {
                                val email = withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    // 用「主邮箱」而不是最早添加的那个：多账号时会把系统账户挂到废弃账号上（BUG-46）
                                    db.accounts().all().sortedByDescending { it.isDefault }
                                        .firstOrNull { it.email.contains("@") }?.email
                                        ?: Translate.myEmail()
                                }
                                val ok = withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    com.rogan.cloudmail.mail.YyAccount.ensure(ctx, email.orEmpty())
                                }
                                sysAcc = com.rogan.cloudmail.mail.YyAccount.accounts(ctx).isNotEmpty()
                                android.widget.Toast.makeText(
                                    ctx,
                                    if (ok) "已接入系统账户：设置 → 账户 里能看到缘由邮箱了"
                                    else "还没添加邮箱账号，先在「邮箱账户」里加一个再打开这个开关",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            } else {
                                withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    com.rogan.cloudmail.mail.YyAccount.removeAll(ctx); Prefs.setBool("sys_acct_added", true)
                                }
                                sysAcc = false
                                android.widget.Toast.makeText(ctx, "已从系统账户中移除", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    }, colors = SwitchDefaults.colors(checkedThumbColor = Color(0xFF23150A), checkedTrackColor = Amber,
                        uncheckedThumbColor = CreamDim, uncheckedTrackColor = InkHigh, uncheckedBorderColor = InkLine))
                }
                Box(Modifier.padding(start = 42.dp).fillMaxWidth().height(1.dp).background(InkLine))
                YyNavRow(Icons.Default.Settings, "打开系统账户设置（查看缘由邮箱账户）") {
                    runCatching {
                        ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_SYNC_SETTINGS)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.onFailure {
                        android.widget.Toast.makeText(ctx, "这台手机没有开放的账户设置页", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }

            YySectionLabel("翻译")
            var trAuto by remember { mutableStateOf(Translate.autoTranslate()) }
            var trDef by remember { mutableStateOf(Translate.defaultTarget()) }
            var showDefLang by remember { mutableStateOf(false) }
            YyCard(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Translate, null, Modifier.size(19.dp), tint = Amber)
                    Column(Modifier.weight(1f).padding(start = 8.dp)) {
                        Text("自动翻译外来邮件", fontSize = 14.sp, color = Cream, fontWeight = FontWeight.Medium)
                        Text(
                            "打开邮件时，不是「${Translate.langLabel(trDef)}」就自动出译文；读信页随时可点「看原文」",
                            fontSize = 11.sp, color = CreamDim, lineHeight = 16.sp
                        )
                    }
                    Switch(checked = trAuto, onCheckedChange = {
                        trAuto = it; Translate.setAutoTranslate(it)
                    }, colors = SwitchDefaults.colors(checkedThumbColor = Color(0xFF23150A), checkedTrackColor = Amber,
                        uncheckedThumbColor = CreamDim, uncheckedTrackColor = InkHigh, uncheckedBorderColor = InkLine))
                }
                Box(Modifier.padding(start = 42.dp).fillMaxWidth().height(1.dp).background(InkLine))
                var webAuto by remember { mutableStateOf(Translate.webAuto()) }
                Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Language, null, Modifier.size(19.dp), tint = Amber)
                    Column(Modifier.weight(1f).padding(start = 8.dp)) {
                        Text("网页自动翻译", fontSize = 14.sp, color = Cream, fontWeight = FontWeight.Medium)
                        Text("浏览器打开外语网页时自动翻成「${Translate.langLabel(trDef)}」，滚动/下拉加载的新内容会接着翻；点「还原网页原文」后这个站点不再自动翻",
                            fontSize = 11.sp, color = CreamDim, lineHeight = 16.sp)
                    }
                    Switch(checked = webAuto, onCheckedChange = { webAuto = it; Translate.setWebAuto(it) },
                        colors = SwitchDefaults.colors(checkedThumbColor = Color(0xFF23150A), checkedTrackColor = Amber,
                            uncheckedThumbColor = CreamDim, uncheckedTrackColor = InkHigh, uncheckedBorderColor = InkLine))
                }
                Box(Modifier.padding(start = 42.dp).fillMaxWidth().height(1.dp).background(InkLine))
                Row(Modifier.fillMaxWidth().clickable { showDefLang = true }.padding(horizontal = 14.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("默认翻译语言", fontSize = 14.sp, color = Cream)
                        Text("邮件译文、网页翻译、文字翻译都用它作为默认目标语言", fontSize = 11.sp, color = CreamDim)
                    }
                    Text(Translate.langLabel(trDef), fontSize = 13.sp, color = Amber)
                    Text("›", fontSize = 18.sp, color = CreamDim, modifier = Modifier.padding(start = 6.dp))
                }
                Box(Modifier.padding(start = 42.dp).fillMaxWidth().height(1.dp).background(InkLine))
                YyNavRow(Icons.Default.Tune, "翻译引擎（免密钥 / 填密钥 / 连通性自检）") { nav.navigate("translateSettings") }
            }
            if (showDefLang) YyLangDialog("默认翻译成", trDef, false, onPick = {
                trDef = it; Translate.setDefaultTarget(it); showDefLang = false
            }, onDismiss = { showDefLang = false })

            YySectionLabel("智能摘要")
            var sumRead by remember { mutableStateOf(Prefs.getBool("summary_tts", true)) }
            var sumVoice by remember { mutableIntStateOf(Prefs.getInt("summary_voice", 1).coerceIn(0, 3)) }
            YyCard(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.AutoAwesome, null, Modifier.size(19.dp), tint = Amber)
                        Column(Modifier.weight(1f).padding(start = 8.dp)) {
                            Text("打开摘要时自动朗读", fontSize = 14.sp, color = Cream, fontWeight = FontWeight.Medium)
                            Text("本地生成摘要，用系统语音朗读；不联网、不上传邮件正文", fontSize = 11.sp, color = CreamDim)
                        }
                        Switch(checked = sumRead, onCheckedChange = {
                            sumRead = it; Prefs.setBool("summary_tts", it)
                        }, colors = SwitchDefaults.colors(checkedThumbColor = Color(0xFF23150A), checkedTrackColor = Amber,
                            uncheckedThumbColor = CreamDim, uncheckedTrackColor = InkHigh, uncheckedBorderColor = InkLine))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(start = 27.dp, top = 8.dp)) {
                        listOf("低沉男声", "自然", "明亮女声", "温柔").forEachIndexed { i, label ->
                            val sel = sumVoice == i
                            Text(label, fontSize = 10.5.sp, color = if (sel) Ink else CreamDim,
                                modifier = Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                                    .background(if (sel) Amber else InkHigh)
                                    .clickable { sumVoice = i; Prefs.setInt("summary_voice", i) }
                                    .padding(horizontal = 8.dp, vertical = 4.dp))
                        }
                    }
                }
            }

            YySectionLabel("安全与隐私")
            YyCard(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                YyNavRow(Icons.Default.Lock, "应用锁") { nav.navigate("applock") }
                Box(Modifier.padding(start = 52.dp).fillMaxWidth().height(1.dp).background(InkLine))
                YyNavRow(Icons.Default.Share, "导出数据备份") {
                    val name = "yuanyou-backup-" + java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.CHINA).format(java.util.Date()) + ".zip"
                    runCatching { exportLauncher.launch(name) }
                }
                Box(Modifier.padding(start = 52.dp).fillMaxWidth().height(1.dp).background(InkLine))
                YyNavRow(Icons.Default.Refresh, "导入数据备份") {
                    runCatching { importLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) }
                }
            }
            Text(
                "备份包含账号配置（不含密码）、邮件正文与附件、联系人、标签、草稿。导入后新增的账号需补填密码。",
                fontSize = 10.5.sp, color = CreamDim, lineHeight = 16.sp,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp)
            )

            YySectionLabel("功能说明")
            YyCard(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    val tips = listOf(
                        "回收站：侧边栏进入，可还原或彻底删除，列表内还能一键清空。",
                        "未读邮件：侧边栏进入，可「全部标为已读」；已读状态保存在本机，重启不会回退。",
                        "撤回：协议限制下会删除服务器原邮件并给对方发撤回通知，同服务商效果最好。",
                        "已读回执：写信时开启；同域邮箱更可靠，跨域无法保证。",
                        "定时发送：写信页点时钟图标，到点自动真实寄出。",
                        "Outlook / Hotmail：微软已停用密码登录，添加账号时请走「微软账号授权」。",
                        "重要联系人：来信通知会注明身份。"
                    )
                    tips.forEachIndexed { i, t ->
                        if (i > 0) Spacer(Modifier.height(8.dp))
                        Row {
                            Box(Modifier.padding(top = 6.dp).size(4.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Amber))
                            Text(t, fontSize = 11.5.sp, color = CreamDim, lineHeight = 17.sp, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            }

            YySectionLabel("关于与条款")
            YyCard(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                // 检查更新：问仓库的最新 Release；已下好的包直接给安装入口
                YyNavRow(
                    Icons.Default.SystemUpdate, "检查更新",
                    trailing = {
                        Text(
                            when {
                                dst.phase == UpdateDownloader.Phase.RUNNING -> "下载中 ${dst.pct}%"
                                savedNewer -> "可安装 v${dst.version}"
                                updateBusy -> "检查中…"
                                updateRelease != null -> "发现 ${updateRelease?.version}"
                                updateText.isNotBlank() -> updateText
                                else -> "v$versionName"
                            },
                            fontSize = 11.sp,
                            color = if (dst.phase == UpdateDownloader.Phase.RUNNING || savedNewer ||
                                updateRelease != null) Amber else CreamDim,
                            maxLines = 1
                        )
                    }
                ) {
                    if (dst.phase == UpdateDownloader.Phase.RUNNING) {
                        showUpdateDialog = true
                        return@YyNavRow
                    }
                    if (savedNewer) {
                        showReadyDialog = true
                        return@YyNavRow
                    }
                    if (updateBusy) {
                        android.widget.Toast.makeText(ctx, "正在检查…", android.widget.Toast.LENGTH_SHORT).show()
                        return@YyNavRow
                    }
                    updateBusy = true
                    updateText = ""
                    updateRelease = null
                    scope.launch {
                        val r = com.rogan.cloudmail.data.UpdateChecker.latest()
                        updateBusy = false
                        r.fold(
                            onSuccess = { rel ->
                                if (com.rogan.cloudmail.data.UpdateChecker.isNewer(rel.version, curVersion)) {
                                    updateRelease = rel
                                    showUpdateDialog = true
                                } else {
                                    updateText = "已是最新"
                                    android.widget.Toast.makeText(
                                        ctx, "已是最新：v$curVersion", android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            onFailure = { e ->
                                updateText = "检查失败"
                                android.widget.Toast.makeText(
                                    ctx,
                                    "检查失败：" + (e.message ?: e.javaClass.simpleName) +
                                        "。可换个网络再试，或直接看 Release 页面。",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                        )
                    }
                }
                Box(Modifier.padding(start = 52.dp).fillMaxWidth().height(1.dp).background(InkLine))
                YyNavRow(Icons.Default.Info, "用户协议") { nav.navigate("legal/terms") }
                Box(Modifier.padding(start = 52.dp).fillMaxWidth().height(1.dp).background(InkLine))
                YyNavRow(Icons.Default.Lock, "隐私政策") { nav.navigate("legal/privacy") }
                Box(Modifier.padding(start = 52.dp).fillMaxWidth().height(1.dp).background(InkLine))
                YyNavRow(Icons.Default.Warning, "权限使用说明") { nav.navigate("legal/permissions") }
            }

            // 关于
            YyCard(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp),
                color = InkSurface
            ) {
                Column(Modifier.padding(20.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.foundation.Image(
                            painter = androidx.compose.ui.res.painterResource(com.rogan.cloudmail.R.drawable.ic_brand),
                            contentDescription = "缘由",
                            modifier = Modifier.size(44.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp))
                        )
                        Column(Modifier.padding(start = 12.dp)) {
                            Text("缘由", fontSize = 16.sp, color = Cream, fontWeight = FontWeight.SemiBold)
                            Text("每一封，都有缘由", fontSize = 11.sp, color = CreamDim)
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("版本 $versionName", fontSize = 11.5.sp, color = CreamDim)
                    // 真机偶发闪退时把现象+堆栈留档，这里可看可复制，反馈不用靠猜
                    val crashFile = java.io.File(ctx.filesDir, "crash.log")
                    if (crashFile.exists()) {
                        Text(
                            "上次异常已留档 · 点击查看",
                            fontSize = 11.5.sp, color = Danger, modifier = Modifier.padding(top = 4.dp)
                                .clickable { showCrash = true }
                        )
                    }
                    Text("作者：罗根", fontSize = 11.5.sp, color = Amber, modifier = Modifier.padding(top = 4.dp))
                    Text(
                        "多账号、多服务商的真实邮箱客户端 · 邮件直连 IMAP / SMTP，不经任何中转服务器",
                        fontSize = 11.sp, color = CreamDim, lineHeight = 16.sp, modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }
            Spacer(Modifier.height(40.dp))
        }
        // 发现新版本：说明 + 下载进度（关掉弹窗后台继续下）
        updateRelease?.let { rel ->
            if (showUpdateDialog) {
                val notes = remember(rel) {
                    rel.notes.lines()
                        .filter { it.isNotBlank() }
                        .joinToString("\n") { it.trim() }
                        .take(4000)
                }
                AlertDialog(
                    onDismissRequest = { showUpdateDialog = false },
                    containerColor = InkSurface,
                    title = { Text("发现新版本 v${rel.version}", color = Cream, fontSize = 16.sp) },
                    text = {
                        Column {
                            Text(
                                "当前 v$curVersion"
                                    + (if (rel.apkSize > 0) " · 新版本 ${rel.apkSize / 1024 / 1024} MB" else ""),
                                fontSize = 11.5.sp, color = CreamDim
                            )
                            Spacer(Modifier.height(8.dp))
                            if (notes.isNotBlank()) {
                                Box(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                                    Text(notes, fontSize = 11.5.sp, color = Cream, lineHeight = 17.sp)
                                }
                            }
                            when (dst.phase) {
                                UpdateDownloader.Phase.RUNNING -> {
                                    Spacer(Modifier.height(10.dp))
                                    LinearProgressIndicator(
                                        progress = { dst.pct / 100f },
                                        modifier = Modifier.fillMaxWidth(),
                                        color = Amber
                                    )
                                    Text(
                                        "正在下载 ${dst.pct}%" +
                                            (if (dst.total > 0) "　${fmtMb(dst.done)} / ${fmtMb(dst.total)}" else ""),
                                        fontSize = 11.sp, color = CreamDim, modifier = Modifier.padding(top = 6.dp)
                                    )
                                }
                                UpdateDownloader.Phase.DONE -> {
                                    Spacer(Modifier.height(10.dp))
                                    Text("下载完成 · ${fmtMb(dst.total)}", fontSize = 11.5.sp, color = Amber)
                                }
                                UpdateDownloader.Phase.FAILED -> {
                                    Spacer(Modifier.height(10.dp))
                                    Text(dst.error.ifBlank { "下载失败，请重试" }, fontSize = 11.5.sp, color = Danger)
                                }
                                else -> Unit
                            }
                        }
                    },
                    confirmButton = {
                        when (dst.phase) {
                            UpdateDownloader.Phase.RUNNING ->
                                TextButton(onClick = {}, enabled = false) {
                                    Text("下载中 ${dst.pct}%", color = CreamDim)
                                }
                            UpdateDownloader.Phase.DONE ->
                                TextButton(onClick = { showUpdateDialog = false; installDownloaded() }) {
                                    Text("立即安装", color = Amber)
                                }
                            UpdateDownloader.Phase.FAILED ->
                                TextButton(onClick = { startDownload(rel) }) { Text("重试", color = Amber) }
                            else ->
                                TextButton(onClick = { startDownload(rel) }) { Text("下载并安装", color = Amber) }
                        }
                    },
                    dismissButton = {
                        Row {
                            TextButton(onClick = {
                                showUpdateDialog = false
                                nav.navigate("browser/" + android.net.Uri.encode(rel.pageUrl))
                            }) { Text("浏览器打开", color = CreamDim) }
                            TextButton(onClick = { showUpdateDialog = false }) { Text("关闭", color = CreamDim) }
                        }
                    }
                )
            }
        }

        // 安装包已下好（本次下完，或上次下完还没装）：随时装、随时删
        if (showReadyDialog && dst.path.isNotBlank()) {
            AlertDialog(
                onDismissRequest = { showReadyDialog = false },
                containerColor = InkSurface,
                title = { Text("v${dst.version} 已下载完成", color = Cream, fontSize = 16.sp) },
                text = {
                    Column {
                        Text("安装包 ${fmtMb(dst.total)}，已存到手机", fontSize = 11.5.sp, color = CreamDim)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "装完这个窗口会自动消失；现在不想装也可以，安装包会留着，下次点「检查更新」直接装。",
                            fontSize = 11.5.sp, color = CreamDim, lineHeight = 17.sp
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showReadyDialog = false; installDownloaded() }) {
                        Text("立即安装", color = Amber)
                    }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = {
                            UpdateDownloader.forget(ctx)
                            showReadyDialog = false
                        }) { Text("删除", color = Danger) }
                        TextButton(onClick = { showReadyDialog = false }) { Text("稍后", color = CreamDim) }
                    }
                }
            )
        }

        if (showCrash) {
            val text = remember {
                runCatching { java.io.File(ctx.filesDir, "crash.log").readText() }.getOrDefault("没有记录")
            }
            AlertDialog(
                onDismissRequest = { showCrash = false },
                title = { Text("上次异常记录", color = Cream) },
                text = {
                    Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                        Text(text, fontSize = 11.sp, color = CreamDim, lineHeight = 15.sp)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        runCatching {
                            val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                                as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("crash", text))
                        }
                        showCrash = false
                    }) { Text("复制", color = Amber) }
                },
                dismissButton = { TextButton(onClick = { showCrash = false }) { Text("关闭") } }
            )
        }
    }
}

/* ============ 全局搜索(输入即实时显示结果) ============ */

// 搜索状态全局持有：点进邮件再返回不清空，无需重新搜索
object SearchState {
    var q by mutableStateOf("")
    var msgs by mutableStateOf<List<MailMessage>>(emptyList())
    var contacts by mutableStateOf<List<Contact>>(emptyList())
    var searched by mutableStateOf(false)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val db = AppDatabase.get(ctx)
    val scope = rememberCoroutineScope()

    // 实时搜索：输入变化后 300ms 自动搜索，无需手动点击；状态存在 SearchState（全局），点进邮件返回不清空
    LaunchedEffect(SearchState.q) {
        val kw = SearchState.q.trim()
        if (kw.isBlank()) { SearchState.msgs = emptyList(); SearchState.contacts = emptyList(); SearchState.searched = false; return@LaunchedEffect }
        kotlinx.coroutines.delay(300)
        val safe = com.rogan.cloudmail.data.likeEscape(kw)
        val contacts = db.contacts().search(safe)
        // 联系人备注搜到后，把这个人/机构发来的信也带出来：即使邮件本身只有
        // 发件地址、没有这个备注，搜“张三”也能看到张三的来信。
        val fromContacts = if (contacts.isEmpty()) emptyList() else {
            db.messages().bySenders(contacts.map { it.email.lowercase() }.distinct())
        }
        SearchState.msgs = (db.messages().search(safe) + fromContacts)
            .distinctBy { it.id }
            .sortedByDescending { it.date }
            .take(300)
        SearchState.contacts = contacts
        SearchState.searched = true
    }

    Scaffold(
        topBar = {
            YyTopBar(
                title = "搜索",
                onBack = { SearchState.q = ""; SearchState.searched = false; nav.safeBack() }
            )
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            // 搜索框：胶囊、内嵌放大镜，输入即搜
            YySearchField(
                value = SearchState.q,
                onValueChange = { SearchState.q = it },
                placeholder = "搜索主题 / 正文 / 发件人 / 联系人",
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
            )
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
                if (SearchState.contacts.isNotEmpty()) {
                    item { YySectionLabel("联系人 ${SearchState.contacts.size}") }
                    items(SearchState.contacts, key = { "c${it.id}" }) { c ->
                        YyCard(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 3.dp)
                                .clickable { nav.navigate("contactEdit/${c.id}") }
                        ) {
                            Row(
                                Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                // 搜索结果里也要显示真实头像（机构 logo / QQ / Gravatar），
                                // 之前传 null 只显示首字母，和邮件列表里的头像对不上
                                SenderAvatar(c.remark.ifBlank { c.email }, c.email, 36.dp)
                                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                    Text(
                                        c.remark.ifBlank { c.email }, fontSize = 13.5.sp, color = Cream,
                                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                    )
                                    Text(
                                        c.email, fontSize = 11.sp, color = CreamDim, maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                    )
                                }
                                YyTextAction("发信") { nav.navigate("composeTo/${c.email}") }
                            }
                        }
                    }
                }
                if (SearchState.msgs.isNotEmpty()) {
                    item { YySectionLabel("邮件 ${SearchState.msgs.size}") }
                    items(SearchState.msgs, key = { "m${it.id}" }) { m ->
                        YyCard(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 3.dp)
                                .clickable { nav.navigate("detail/${m.id}") }
                        ) {
                            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
                                Box(
                                    Modifier.size(34.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(11.dp)).background(AmberWash),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        if (m.folder == "SENT") Icons.Default.Send else Icons.Default.Email,
                                        null, Modifier.size(16.dp), tint = Amber
                                    )
                                }
                                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                    Text(
                                        m.subject.ifBlank { "(无主题)" }, fontSize = 13.5.sp, color = Cream,
                                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                    )
                                    Text(
                                        (if (m.folder == "SENT") "发送至 ${m.toAddr}"
                                        else m.fromName.ifBlank { m.fromAddr }) + " · ${fmtTime(m.date)}",
                                        fontSize = 11.sp, color = CreamDim, maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                    )
                                    if (m.snippet.isNotBlank()) Text(
                                        cleanSnippet(m.snippet), fontSize = 11.sp, color = CreamDim, maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
                if (SearchState.searched && SearchState.msgs.isEmpty() && SearchState.contacts.isEmpty()) {
                    item {
                        YyEmpty(Icons.Default.SearchOff, "没有找到相关的信", "换个关键词，或者只输入发件人的几个字试试")
                    }
                }
                if (!SearchState.searched) {
                    item {
                        YyEmpty(Icons.Default.Search, "搜点什么", "输入主题、正文或联系人，边打字边出结果")
                    }
                }
            }
        }
    }
}

private fun fmtMb(n: Long): String =
    if (n >= 1024L * 1024) String.format(java.util.Locale.US, "%.1f MB", n / 1024.0 / 1024.0)
    else String.format(java.util.Locale.US, "%.0f KB", n / 1024.0)
