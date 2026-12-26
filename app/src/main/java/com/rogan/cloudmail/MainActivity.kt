package com.rogan.cloudmail

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import com.rogan.cloudmail.ui.CloudMailTheme
import com.rogan.cloudmail.ui.RootNav

class MainActivity : ComponentActivity() {
    companion object {
        /** ShareEntryActivity 转发过来：直接打开写邮件页 */
        const val EXTRA_OPEN_COMPOSE = "openCompose"
    }

    var pendingMessageId by mutableStateOf(-1L)
    // 通知点进来要去的文件夹（发送成功→已发送 / 草稿→待发送），没有就留空
    var pendingFolder by mutableStateOf<String?>(null)
    // 桌面长按快捷方式要直达的页面：compose / search
    var pendingRoute by mutableStateOf<String?>(null)
    // 节日彩蛋：当天第一次打开 APP 自动弹，也可以点通知里的彩蛋再进来看
    var festivalEgg by mutableStateOf<com.rogan.cloudmail.ui.Festival?>(null)
    // 应用锁：开启后冷启动先停在解锁页；退后台超过 60 秒再回来也要求重新解锁
    var locked by mutableStateOf(com.rogan.cloudmail.ui.AppLockStore.enabled())
    private var lastStopAt = 0L
    private var lastPauseAt = 0L

    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        maybeAskSmsExtras()
    }
    // 3.9.21 及以前只申请了 RECEIVE_SMS；升级后老用户补 READ_SMS（收件箱兜底）和
    // READ_CONTACTS（短信通知显示真实联系人头像）。两个都是可选，拒绝不影响验证码复制。
    private val smsExtraPerm = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        fun granted(p: String) = result[p] ?: (checkSelfPermission(p) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED)
        if (granted(android.Manifest.permission.READ_SMS)) {
            com.rogan.cloudmail.mail.SmsInboxScanner.ensure(this)
        }
    }

    private fun maybeAskSmsExtras() {
        if (!com.rogan.cloudmail.data.Prefs.getBool("sms_otp_enabled", false)) return
        if (checkSelfPermission(android.Manifest.permission.RECEIVE_SMS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        val needRead = checkSelfPermission(android.Manifest.permission.READ_SMS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        val needContacts = checkSelfPermission(android.Manifest.permission.READ_CONTACTS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        val askRead = needRead && !com.rogan.cloudmail.data.Prefs.getBool("sms_read_prompted_3922", false)
        val askContacts = needContacts && !com.rogan.cloudmail.data.Prefs.getBool("sms_contacts_prompted_3922", false)
        if (!askRead && !askContacts) return
        val arr = ArrayList<String>(2)
        if (askRead) {
            com.rogan.cloudmail.data.Prefs.setBool("sms_read_prompted_3922", true)
            arr += android.Manifest.permission.READ_SMS
        }
        if (askContacts) {
            com.rogan.cloudmail.data.Prefs.setBool("sms_contacts_prompted_3922", true)
            arr += android.Manifest.permission.READ_CONTACTS
        }
        if (arr.isNotEmpty()) runCatching { smsExtraPerm.launch(arr.toTypedArray()) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 浏览历史在后台线程预读，避免第一次打开网页时在主线程解析 JSON（BUG-46）
        runCatching { com.rogan.cloudmail.data.BrowseHistory.preload(this) }
        // 小窗自愈(仅冷启动)：系统清后台后从桌面/最近任务恢复时，任务可能带着“自由窗口(小窗)”模式，
        // APP 就会在屏幕中间以小窗打开。此时用 NEW_TASK|CLEAR_TASK 以全新全屏任务重启自己。
        // 只在冷启动(savedInstanceState==null)时触发，用户主动的右上角滑动小窗/分屏是运行中切换模式、
        // 不走 onCreate 重建，不受影响，里面的编辑内容也原样保留。
        val retry = intent?.getBooleanExtra("fullscreenRetry", false) ?: false
        if (!retry && savedInstanceState == null && android.os.Build.VERSION.SDK_INT >= 24 && isInMultiWindowMode) {
            val i = intent?.let { android.content.Intent(it) } ?: android.content.Intent(this, MainActivity::class.java)
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
            i.putExtra("fullscreenRetry", true)
            startActivity(i)
            finish()
            return
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            notifPerm.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            maybeAskSmsExtras()
        }
        handleIntent(intent)
        // 节日当天：第一次打开弹一次彩蛋，并发一条通知；之后从通知点进来还能再看
        runCatching {
            val f = com.rogan.cloudmail.ui.todayFestival()
            if (f != null) {
                com.rogan.cloudmail.ui.notifyFestival(this, f)
                val key = "fest_egg_shown_" + f.tag + "_" + java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.CHINA).format(java.util.Date())
                if (!com.rogan.cloudmail.data.Prefs.getBool(key, false)) {
                    com.rogan.cloudmail.data.Prefs.setBool(key, true)
                    festivalEgg = f
                }
            }
        }
        // 装好桌面长按快捷方式（未读数稍后由首页刷新时同步）
        runCatching { com.rogan.cloudmail.mail.Shortcuts.install(this) }
        // 冷启动刷新桌面小组件，保证组件与 App 内数据一致
        runCatching { com.rogan.cloudmail.widget.PriorityWidgetStore.publish(this) }
        lifecycleScope.launch {
            runCatching {
                val db = com.rogan.cloudmail.data.AppDatabase.get(this@MainActivity)
                val unread = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    db.messages().totalUnread()
                }
                com.rogan.cloudmail.mail.Shortcuts.sync(this@MainActivity, unread)
            }
        }
        setContent {
            CloudMailTheme {
                // 锁屏期间禁止截屏/录屏，也避免最近任务里的缩略图露出邮件内容
                androidx.compose.runtime.DisposableEffect(locked) {
                    val w = window
                    if (locked) w.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                    else w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                    onDispose { if (locked) w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
                }
                if (locked) {
                    // 解锁前不构建邮件导航：通知/快捷方式带来的跳转先挂着，解锁后自然生效，
                    // 避免“点通知直接看到正文”绕过应用锁
                    com.rogan.cloudmail.ui.LockScreen { locked = false }
                } else {
                RootNav(
                    pendingMessageId = { pendingMessageId },
                    pendingFolder = { pendingFolder },
                    onConsumePending = {
                        pendingMessageId = -1
                        pendingFolder = null
                    },
                    pendingRoute = { pendingRoute },
                    onConsumeRoute = { pendingRoute = null }
                )
                festivalEgg?.let { f ->
                    com.rogan.cloudmail.ui.FestivalEggDialog(f) { festivalEgg = null }
                }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // 小于 60 秒的切换（回微信看一眼再回来）不重复要密码；超过则重新上锁，
        // 防止有人从最近任务直接把已解锁的界面翻出来
        if (com.rogan.cloudmail.ui.AppLockStore.enabled() &&
            lastStopAt > 0 && System.currentTimeMillis() - lastStopAt > 60_000) locked = true
        if (!com.rogan.cloudmail.ui.AppLockStore.enabled()) locked = false
        // 解锁回到前台且不需要重新上锁时，撤掉 onStop 补上的 FLAG_SECURE
        if (!locked) runCatching {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    override fun onPause() {
        lastPauseAt = System.currentTimeMillis()
        // 分屏/自由窗口里另一个应用获得焦点时，系统只给 onPause 不给 onStop：
        // 60 秒重锁不触发、FLAG_SECURE 也不补，邮件正文能和别的应用并排显示还能截屏（BUG-26）。
        // 这里在失去焦点时立即补保护，分屏下才真正和全屏一样安全。
        if (com.rogan.cloudmail.ui.AppLockStore.enabled()) {
            runCatching {
                window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            }
            if (isInMultiWindowMode) locked = true
        }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        // 普通切后台：超过 60 秒回来重新上锁（onPause 到 onResume 的间隔比 onStop 更准，
        // 分屏切换、对话框、系统权限页都走这条路径）
        if (com.rogan.cloudmail.ui.AppLockStore.enabled() &&
            !isInMultiWindowMode && lastPauseAt > 0 &&
            System.currentTimeMillis() - lastPauseAt > 60_000) locked = true
        // 系统权限弹窗、分享面板只触发 onPause→onResume（不走 onStop/onStart），
        // onPause 补上的 FLAG_SECURE 没人撤，解锁状态下截屏/录屏一直被禁（BUG-35）。
        // 这里在「当前未上锁」时对称清除，和 onStart 的处理保持一致。
        if (!locked) runCatching {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    override fun onStop() {
        lastStopAt = System.currentTimeMillis()
        // 只要开了应用锁，退后台前补上 FLAG_SECURE：仅跟随 locked 的话，
        // 用户解锁读信时标志已被清除，最近任务缩略图仍会拍下邮件正文。
        if (com.rogan.cloudmail.ui.AppLockStore.enabled()) runCatching {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
        super.onStop()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
        // 节日当天：第一次打开弹一次彩蛋，并发一条通知；之后从通知点进来还能再看
        runCatching {
            val f = com.rogan.cloudmail.ui.todayFestival()
            if (f != null) {
                com.rogan.cloudmail.ui.notifyFestival(this, f)
                val key = "fest_egg_shown_" + f.tag + "_" + java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.CHINA).format(java.util.Date())
                if (!com.rogan.cloudmail.data.Prefs.getBool(key, false)) {
                    com.rogan.cloudmail.data.Prefs.setBool(key, true)
                    festivalEgg = f
                }
            }
        }
    }

    private fun handleIntent(i: android.content.Intent?) {
        val id = i?.getLongExtra("openMessageId", -1L) ?: -1L
        if (id > 0) pendingMessageId = id
        // 发送类通知：跳到对应文件夹，别只是把首页打开
        i?.getStringExtra("openFolder")?.takeIf { it.isNotBlank() }?.let { pendingFolder = it }
        i?.getStringExtra("openFestival")?.takeIf { it.isNotBlank() }?.let { tag ->
            com.rogan.cloudmail.ui.festivalByTag(tag)?.let { festivalEgg = it }
            i.removeExtra("openFestival")
        }
        if (i?.getBooleanExtra(EXTRA_OPEN_COMPOSE, false) == true) {
            pendingRoute = "compose"
            i.removeExtra(EXTRA_OPEN_COMPOSE)
        }
        // 网页通知点击：直接打开通知所指的那个网页。以前这个 action 没有任何消费点，
        // 点网页通知只会停在首页，用户以为点了没反应（BUG-32）
        if (i?.action == "com.rogan.cloudmail.OPEN_WEB_NOTIFY") {
            val url = i.getStringExtra("open_web").orEmpty()
            val tokenOk = i.getStringExtra("open_web_token") == com.rogan.cloudmail.data.WebNotify.OPEN_TOKEN
            if (tokenOk && (url.startsWith("http://", true) || url.startsWith("https://", true))) {
                pendingRoute = "browser/" + android.net.Uri.encode(url)
            }
            i.removeExtra("open_web")
            i.removeExtra("open_web_token")
            i.action = null
        }
        // 桌面长按快捷方式
        when (i?.action) {
            com.rogan.cloudmail.mail.Shortcuts.ACTION_COMPOSE -> pendingRoute = "compose"
            com.rogan.cloudmail.mail.Shortcuts.ACTION_SEARCH -> pendingRoute = "search"
            com.rogan.cloudmail.mail.Shortcuts.ACTION_ALL -> pendingFolder = "all"
            com.rogan.cloudmail.mail.Shortcuts.ACTION_UNREAD -> pendingFolder = "unread"
        }
        // 处理过的 action 清掉，免得旋转屏幕/重建时重复触发
        if (i != null && i.action?.startsWith("com.rogan.yuanyou.SHORTCUT_") == true) i.action = null

        // 外部内容进来：mailto: 链接 / 系统分享（文字、链接、图片、文件）/ 选中文字菜单
        if (i != null && i.action in setOf(
                android.content.Intent.ACTION_SEND,
                android.content.Intent.ACTION_SEND_MULTIPLE,
                android.content.Intent.ACTION_SENDTO,
                android.content.Intent.ACTION_VIEW,
                com.rogan.cloudmail.ui.SharedIntake.ACTION_PROCESS_TEXT
            )
        ) {
            val incoming = android.content.Intent(i)
            i.action = null
            i.removeExtra(android.content.Intent.EXTRA_STREAM)
            i.removeExtra(android.content.Intent.EXTRA_TEXT)
            lifecycleScope.launch {
                // 解析/复制附件都要读文件，放后台；完成后让写邮件页自动填好
                val seed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { com.rogan.cloudmail.ui.SharedIntake.parse(this@MainActivity, incoming) }.getOrNull()
                }
                if (seed != null) {
                    com.rogan.cloudmail.ui.ComposeSeedBridge.push(seed)
                    pendingRoute = "compose"
                }
            }
        }
    }
}
