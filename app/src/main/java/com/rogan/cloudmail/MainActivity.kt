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

    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
