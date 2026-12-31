package com.rogan.cloudmail.ui

import com.rogan.cloudmail.mail.OtpDetector

import androidx.compose.runtime.remember

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import com.rogan.cloudmail.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.rogan.cloudmail.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/* ================== 根导航 ================== */

@Composable
fun RootNav(
    pendingMessageId: () -> Long,
    pendingFolder: () -> String?,
    onConsumePending: () -> Unit,
    /** 桌面长按快捷方式带来的页面：compose / search，空表示没有 */
    pendingRoute: () -> String? = { null },
    onConsumeRoute: () -> Unit = {}
) {
    val nav = rememberNavController()
    // 点通知直达：以前这段逻辑放在主页的 LaunchedEffect(Unit) 里，
    // 只有「刚好从现在重建主页」才会跑；APP 已在前台(比如停在设置页)时点通知就只剩打开列表。
    // 放到导航根节点、用状态变化做键，任何时刻点通知都能进到对应邮件/文件夹。
    val tapMsgId = pendingMessageId()
    val tapFolder = pendingFolder()
    val tapRoute = pendingRoute()
    // 桌面快捷方式（长按图标）：写邮件 / 搜索 直接进对应页面
    androidx.compose.runtime.LaunchedEffect(tapRoute) {
        if (tapRoute.isNullOrBlank()) return@LaunchedEffect
        onConsumeRoute()
        when {
            tapRoute == "compose" -> nav.navigate("compose") { launchSingleTop = true }
            tapRoute == "search" -> nav.navigate("search") { launchSingleTop = true }
            // 网页通知点击：以前只写了状态、根节点没有这个分支，路由被静默丢弃（BUG-12）
            tapRoute.startsWith("browser/") -> runCatching { nav.navigate(tapRoute) { launchSingleTop = true } }
        }
    }
    androidx.compose.runtime.LaunchedEffect(tapMsgId, tapFolder) {
        if (tapMsgId > 0) {
            onConsumePending()
            nav.navigate("detail/$tapMsgId") { launchSingleTop = true }
        } else if (!tapFolder.isNullOrBlank()) {
            onConsumePending()
            FolderBridge.pendingFolder = tapFolder
            // 回到首页(已经在首页就什么都不做)，首页会消费 FolderBridge 并切到对应文件夹
            runCatching { nav.popBackStack("home", false) }
            if (nav.currentDestination?.route != "home") nav.navigate("home") { launchSingleTop = true }
        }
    }
    NavHost(nav, startDestination = "home") {
        composable("home") { HomeScreen(nav) }
        composable("detail/{id}") { back ->
            MessageDetailScreen(nav, back.arguments?.getString("id")?.toLong() ?: 0)
        }
        composable("compose") { ComposeScreen(nav, draftId = -1L, presetTo = "") }
        composable("compose/{draftId}") { back ->
            ComposeScreen(nav, draftId = back.arguments?.getString("draftId")?.toLong() ?: -1L, presetTo = "")
        }
        // kind 只在回复时为 reply，用来让通知说「正在回复」；其它入口不带该参数，行为与以前一致
        composable("composeTo/{to}?kind={kind}") { back ->
            ComposeScreen(
                nav, draftId = -1L,
                presetTo = back.arguments?.getString("to") ?: "",
                kind = back.arguments?.getString("kind").orEmpty()
            )
        }
        composable("forward/{id}") { back ->
            ComposeScreen(nav, draftId = -1L, presetTo = "", forwardId = back.arguments?.getString("id")?.toLong() ?: -1L)
        }
        composable("contacts") { ContactsScreen(nav) }
        composable("files") { AttachmentLibraryScreen(nav) }
        composable("contactEdit/{id}") { back ->
            ContactEditScreen(nav, back.arguments?.getString("id")?.toLong() ?: -1L)
        }
        composable("addAccount") { AddAccountScreen(nav) }
        composable("editAccount/{id}") { back ->
            EditAccountScreen(nav, back.arguments?.getString("id")?.toLong() ?: -1L)
        }
        composable("settings") { SettingsScreen(nav) }
        composable("permissions") { PermissionsScreen(nav) }
        composable("drawerSettings") { DrawerSettingsScreen(nav) }
        composable("calendar") { CalendarScreen(nav) }
        // 短信 / 手机通讯录（3.9.60）
        composable("sms") { SmsListScreen(nav) }
        // focus：点会话进来时要定位的那条短信 _ID（可选，默认 -1 表示不定位）
        composable(
            "smsThread/{address}?focus={focus}",
            arguments = listOf(androidx.navigation.navArgument("focus") {
                type = androidx.navigation.NavType.LongType
                defaultValue = -1L
            })
        ) { back ->
            SmsThreadScreen(
                nav,
                back.arguments?.getString("address").orEmpty(),
                back.arguments?.getLong("focus") ?: -1L
            )
        }
        composable("smsSent") { SmsSentScreen(nav) }
        composable("phonebook") { PhoneContactsScreen(nav) }
        // 翻译：任意文字翻译 + 翻译引擎设置（3.9.41）
        composable("translate") { TextTranslateScreen(nav) }
        composable("translateSettings") { TranslateSettingsScreen(nav) }
        composable("applock") { AppLockScreen { nav.safeBack() } }
        composable("notify") { NotifySettingsScreen { nav.safeBack() } }
        composable("legal/{kind}") { back ->
            LegalScreen(nav, back.arguments?.getString("kind") ?: "terms")
        }
        composable("labels") { LabelsScreen(nav) }
        composable("browser/{url}") { back ->
            // navigation-compose 已经把路径参数解过一次码，这里再 URLDecoder.decode 就是二次解码：
            // 链接里带 %25、%2B（或 +）的部分会被再解一层，+ 还会被还原成空格（BUG-14）
            val u = back.arguments?.getString("url") ?: ""
            // 完整网页浏览器（与「罗根文件管家」同一套页面：UA、下载记录、网站安全信息、网页权限）
            AppTheme {
                val webNav = remember(u) {
                    NavStack(
                        onBack = { nav.safeBack() },
                        onCompose = { text ->
                            ComposeSeedBridge.push(com.rogan.cloudmail.data.ComposeSeed(body = text))
                            nav.navigate("compose")
                        }
                    )
                }
                WebViewerScreen(
                    nav = webNav,
                    path = u,
                    startUrl = if (u.startsWith("http://") || u.startsWith("https://")) u else "https://$u"
                )
            }
        }
        composable("browserHome") {
            // 侧边栏「网页浏览」直达：不用先从邮件里找链接。地址栏仍然可以输入/搜索。
            AppTheme {
                val webNav = remember {
                    NavStack(
                        onBack = { nav.safeBack() },
                        onCompose = { text ->
                            ComposeSeedBridge.push(com.rogan.cloudmail.data.ComposeSeed(body = text))
                            nav.navigate("compose")
                        }
                    )
                }
                WebViewerScreen(
                    nav = webNav,
                    path = "https://www.baidu.com",
                    startUrl = "https://www.baidu.com"
                )
            }
        }
        composable("conv/{addr}") { back ->
            ConversationScreen(nav, back.arguments?.getString("addr") ?: "")
        }
        composable("reedit/{id}") { back ->
            ComposeScreen(nav, draftId = -1L, presetTo = "", reeditId = back.arguments?.getString("id")?.toLong() ?: -1L)
        }
        composable("search") { SearchScreen(nav) }
        composable("chat") { ChatListScreen(nav) }
        composable("chat/{addr}") { back ->
            ChatScreen(nav, addr = back.arguments?.getString("addr") ?: "")
        }
    }
}

/* ================== 主页(抽屉+列表) ================== */

// 跨页面文件夹跳转桥：标签管理页点某个标签→回主页并直接打开该标签的邮件列表
// 用 mutableStateOf：主页在后台栈里时也能被感知，不再依赖“只消费一次”的时机(之前标签管理点标签
// 偶发没反应，就是主页那次 LaunchedEffect 已经跑过、pending 值没人消费)
object FolderBridge {
    var pendingFolder by androidx.compose.runtime.mutableStateOf<String?>(null)
    fun consume(): String? = pendingFolder.also { pendingFolder = null }
}

// 排序模式: 0=最新优先 1=最早优先 2=大小大→小 3=大小小→大
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val db = AppDatabase.get(ctx)
    val scope = rememberCoroutineScope()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    // folder/sortMode 用 rememberSaveable：进入详情页返回后仍保留当前文件夹(星标/未读/已发送/回收站)，不再重置回“全部邮件”
    var folder by rememberSaveable { mutableStateOf("all") } // all/unread/starred/sent/outbox/trash/account:ID/label:ID
    var labels by remember { mutableStateOf<List<com.rogan.cloudmail.data.Label>>(emptyList()) }
    var accounts by remember { mutableStateOf<List<Account>>(emptyList()) }
    // 账号是否已经从库里读出来了：没读出来之前绝不显示「欢迎/添加账号」引导，
    // 否则每次冷启动或从别的页面回来都会先闪一下登录引导，像是掉登录了
    var accountsLoaded by remember { mutableStateOf(false) }
    var unreadMap by remember { mutableStateOf<Map<Long, Int>>(emptyMap()) }
    // 侧边栏上的汇总数字：未读总数、星标总数（没有就是 0，不显示角标）
    var unreadTotal by remember { mutableStateOf(0) }
    var starredTotal by remember { mutableStateOf(0) }
    var syncing by remember { mutableStateOf(false) }
    // 「检查 syncing → 置 true」以前不是原子操作：3 秒兜底轮询和手动「补一次」同时判断时
    // 会各起一轮 IMAP 全量同步，弱网下连接成倍堆积（BUG-37）
    val syncGate = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    var outboxCount by remember { mutableStateOf(0) }
    var allCount by remember { mutableStateOf(0) }
    var sentCount by remember { mutableStateOf(0) }
    var trashCount by remember { mutableStateOf(0) }
    var answeredCount by remember { mutableStateOf(0) }
    var priorityTotal by remember { mutableStateOf(0) }
    var labelCounts by remember { mutableStateOf<Map<Long, Int>>(emptyMap()) }
    var sortMode by rememberSaveable { mutableStateOf(0) }
    val selActive = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var sortNonce by remember { mutableStateOf(0) } // 每次点排序菜单都 +1：即使重复点同一排序也强制重排+回顶
    var scrollNonce by remember { mutableStateOf(0) } // 有新邮件/手动刷新时 +1：列表强制跳回绝对顶部显示最新邮件
    var showSortMenu by remember { mutableStateOf(false) }
    // 侧边栏直接打开下载记录；不再需要先进邮件、点链接、进浏览器右上角
    var showDownloads by remember { mutableStateOf(false) }
    var reloadKey by remember { mutableStateOf(0) }
    var syncMsg by remember { mutableStateOf<String?>(null) }
    var lastAutoSync by remember { mutableStateOf(0L) }
    var lastRefreshAt by remember { mutableStateOf(0L) }
    var manualSync by remember { mutableStateOf(false) } // 只有手动点刷新才显示顶部进度条
    // 粘性的“首次同步未完成”状态：首次登录同步期间空文件夹连续显示“正在同步”，
    // 不再在两轮同步间隙闪“暂无邮件”；同步完成(或超时兑底)后才显示真实的空状态文案
    var initialSyncDone by remember { mutableStateOf(false) }
    var dbEmpty by remember { mutableStateOf(true) }

    // 提示条用 Scaffold 标准的 SnackbarHost：之前直接把 Snackbar 放在内容层顶部，
    // 会被顶栏遮住看不见(与写邮件页同样的 bug)，改用标准宿主后提示一定可见
    val snackbar = remember { androidx.compose.material3.SnackbarHostState() }
    LaunchedEffect(syncMsg) {
        syncMsg?.let { snackbar.showSnackbar(it); syncMsg = null }
    }

    // 下载记录从磁盘加载一次，侧边栏才能显示“正在下载”的角标
    LaunchedEffect(Unit) {
        // 预热放后台：主线程不读整份清单；清单坏了也不会让角标永远为 0（BUG-32）
        com.rogan.cloudmail.data.DownloadHub.preload(ctx)
    }
    val dlActive = com.rogan.cloudmail.data.DownloadHub.list.count {
        it.status == com.rogan.cloudmail.data.DlItem.WAIT || it.status == com.rogan.cloudmail.data.DlItem.RUN
    }

    val refresh = {
        scope.launch {
            // 数据库查询移到 IO 线程：之前在主线程读库，账号/邮件多时会卡顿一下，
            // 表现为滑动列表偶发顿住、点击没反应，再操作一次才正常
            // 加固：整块包上 runCatching，数据库偶发异常不能让 APP 闪退；失败时 2 秒后的轮询会自动重试
            val result = kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching {
                    val a = db.accounts().all()
                    a.forEach { com.rogan.cloudmail.mail.MailService.startPush(ctx, it, db) }
                    // 后台预取最新几封未读正文的完整内容(60 秒节流)：点开邮件基本秒开，
                    // 之前首次点开要去服务器拉 1~2 秒正文
                    a.forEach { com.rogan.cloudmail.mail.MailService.prefetchLatest(ctx, it, db) }
                    val u = a.associate { it.id to db.messages().unreadCount(it.id) }
                    val ut = db.messages().totalUnread()
                    val st = db.messages().totalStarred()
                    val o = db.outbox().all().size
                    val e = db.messages().countAll() == 0
                    val l = db.labels().all()
                    val all = db.messages().countAllMail()
                    val sent = db.messages().countSent()
                    val trash = db.messages().countTrash()
                    val ans = runCatching { db.messages().countAnswered() }.getOrDefault(0)
                    val lc = l.associate { it.id to runCatching { db.mailLabels().countForLabel(it.id) }.getOrDefault(0) }
                    // 优先邮件数量：和「优先邮件」列表用的是同一套评分(priorityScore>=3) + 同一套去重口径，
                    // 侧边栏数字才能和点进去看到的封数一致
                    val imp = runCatching { db.contacts().important().map { it.email.lowercase() }.toSet() }
                        .getOrDefault(emptySet())
                    val prio = runCatching {
                        db.messages().allMail()
                            .filter { priorityScore(it, imp) >= 3 }
                            .distinctBy {
                                it.messageId.trim().removePrefix("<").removeSuffix(">").trim().lowercase()
                                    .ifBlank { "k:${it.accountId}|${it.folder}|${it.uid}" }
                            }.size
                    }.getOrDefault(0)
                    listOf(a, u, ut, st, o, e, l, all, sent, trash, lc, prio, ans)
                }.getOrDefault(null)
            }
            if (result == null) return@launch
            val accs = result[0] as List<com.rogan.cloudmail.data.Account>
            val uMap = result[1] as Map<Long, Int>
            val uTot = result[2] as Int
            val sTot = result[3] as Int
            val ob = result[4] as Int
            val empty = result[5] as Boolean
            val lbs = result[6] as List<com.rogan.cloudmail.data.Label>
            // 主邮箱永远排在最上面：账号再多也不会被挤下去
            accountsLoaded = true
            accounts = accs
                .sortedWith(compareByDescending<com.rogan.cloudmail.data.Account> { it.isDefault }.thenBy { it.id })
            // 有账号就拉起前台实时收信服务：IDLE 长连接在后台也保持，新邮件秒级到达
            if (accounts.isNotEmpty()) com.rogan.cloudmail.mail.MailPushService.startIfNeeded(ctx)
            unreadMap = uMap
            unreadTotal = uTot
            starredTotal = sTot
            // 桌面长按「未读邮件」快捷方式的胶囊文字跟着变
            runCatching { com.rogan.cloudmail.mail.Shortcuts.sync(ctx, unreadTotal) }
            outboxCount = ob
            dbEmpty = empty
            labels = lbs
            allCount = result[7] as Int
            sentCount = result[8] as Int
            trashCount = result[9] as Int
            @Suppress("UNCHECKED_CAST")
            labelCounts = result[10] as Map<Long, Int>
            priorityTotal = result[11] as Int
            answeredCount = result[12] as Int
            if (folder.startsWith("account:") && accounts.none { it.id.toString() == folder.substringAfter(":") }) folder = "all"
            // 标签被删掉后 label:<id> 会悬空：列表恒空、用户要手动再切一次才恢复（BUG-45）
            if (folder.startsWith("label:") &&
                folder.substringAfter(":").toLongOrNull()?.let { id -> lbs.none { it.id == id } } == true
            ) folder = "all"
        }
        Unit
    }
    LaunchedEffect(Unit) { refresh() }

    // 标签管理页点标签后跳转：持续监听 pending 值(而不是只在进入主页那一次消费)，
    // 保证从「标签管理」点任意标签都能立刻打开对应标签的邮件列表，不会点了没反应
    val pendingFolder = FolderBridge.pendingFolder
    LaunchedEffect(pendingFolder) {
        pendingFolder?.let { f ->
            FolderBridge.pendingFolder = null
            folder = f
            reloadKey++
            scrollNonce++
            // snapTo 直接跳到关闭态(不带动画)：之前用 close() 动画从标签管理页回来时
            // 会被导航恢复过程打断，抽屉停在展开状态挡住列表(看起来“点了标签弹出的是侧边栏”)
            runCatching { drawer.snapTo(androidx.compose.material3.DrawerValue.Closed) }
        }
    }

    // 系统返回键逻辑：
    // 1) 侧边栏打开 → 关闭侧边栏(若刚才是“全部邮件页按返回打开的侧边栏”且间隔很短，视为要退出 APP)
    // 2) 在分类(星标/未读/已发送/草稿/回收站/账号/标签)里 → 先回「全部邮件」
    // 3) 在「全部邮件」且侧边栏关闭 → 打开侧边栏方便去其他文件夹，并提示“再按一次退出”；
    //    2 秒内再按一次才真正退出 APP(不会误触直接退出)
    var lastBackAt by remember { mutableStateOf(0L) }
    fun currentActivity(): android.app.Activity? {
        var c: android.content.Context = ctx
        while (c is android.content.ContextWrapper) {
            if (c is android.app.Activity) return c
            c = c.baseContext
        }
        return null
    }
    BackHandler(enabled = drawer.isOpen) {
        val exitNow = folder == "all" && System.currentTimeMillis() - lastBackAt < 2000
        scope.launch { drawer.close() }
        if (exitNow) currentActivity()?.finishAffinity()
    }
    BackHandler(enabled = !drawer.isOpen && folder != "all") { folder = "all"; reloadKey++; scrollNonce++ }
    BackHandler(enabled = !drawer.isOpen && folder == "all") {
        val now = System.currentTimeMillis()
        if (now - lastBackAt < 2000) {
            currentActivity()?.finishAffinity()
        } else {
            lastBackAt = now
            syncMsg = "再按一次返回键退出缘由；侧边栏还有别的文件夹"
            scope.launch { drawer.open() }
        }
    }

    // 真实立即同步：必须在 IO 线程执行 IMAP 网络请求(主线程会被系统拦截导致“刷新没反应”)
    // showBar=只有手动点刷新按钮才显示顶部进度条；后台自动同步静默进行，不打扰浏览
    val doSync = { showBar: Boolean ->
        if (accounts.isNotEmpty() && syncGate.compareAndSet(false, true)) {
            syncing = true
            if (showBar) {
                manualSync = true
                syncMsg = "正在刷新收件箱…" // 手动刷新立刻给出可见反馈，用户知道刷新已生效
            }
            scope.launch(Dispatchers.IO) {
              // 加固：无论同步过程中抛出什么异常，都必须在 finally 里复位状态。
              // 之前一旦中途异常，syncing 会永久卡在 true，之后所有自动同步都被跳过(表现为邮件迟迟不到)
              try {
                val accs = runCatching {
                    if (folder.startsWith("account:"))
                        listOfNotNull(db.accounts().byId(folder.substringAfter(":").toLong()))
                    else db.accounts().all()
                }.getOrDefault(emptyList())
                val newMails = mutableListOf<com.rogan.cloudmail.data.MailMessage>()
                for (a in accs) runCatching {
                    newMails += com.rogan.cloudmail.mail.MailService.syncAccount(ctx, a, db)
                }
                // 同步到的新邮件立即弹通知(与后台同步一致，不漏提醒)。
                // 自己发给自己的信在库里是 folder=SENT 的已读行，也必须放行，否则前台同步
                // 抢到同步权时这条新邮件通知会永久丢失。
                newMails.filter { it.folder == "INBOX" || it.folder == "SENT" }
                    .forEach { com.rogan.cloudmail.mail.SyncWorker.notifyNew(ctx, it.accountId, it) }
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    syncing = false
                    manualSync = false
                    val wasEmpty = dbEmpty
                    val firstDone = !initialSyncDone
                    initialSyncDone = true
                    refresh()
                    // 按需重建列表：首次同步完成/数据库从空变非空/手动刷新/有新邮件才重建；
                    // 之前“每轮都重建”导致列表每秒重组一次，滑动顿一下没反应
                    if (showBar || newMails.isNotEmpty() || firstDone || (wasEmpty && !dbEmpty)) {
                        reloadKey++
                        if (newMails.isNotEmpty()) scrollNonce++
                    }
                    if (showBar) {
                        // 手动刷新一定给结果反馈
                        syncMsg = if (newMails.isEmpty()) "已刷新，暂无新邮件" else "已刷新，收到 ${newMails.size} 封新邮件"
                    } else if (newMails.isNotEmpty()) {
                        syncMsg = "收到 ${newMails.size} 封新邮件"
                    }
                }
              } catch (t: Throwable) {
                kotlinx.coroutines.withContext(Dispatchers.Main) { syncing = false; manualSync = false }
              } finally {
                // 极端情况下(协程被取消等)也把状态放开，避免自动同步被永久锁死
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    kotlinx.coroutines.withContext(Dispatchers.Main) { syncing = false; manualSync = false }
                }
                syncGate.set(false)
              }
            }
        } else if (showBar) {
            // 已有同步在进行：等它结束后立刻再补一次真实拉取，保证手动刷新一定拿到最新
            syncMsg = "正在刷新收件箱…"
            scope.launch(Dispatchers.IO) {
                while (syncing) kotlinx.coroutines.delay(200)
                // 抢占补同步的闸门；抢不到说明另一轮已经起来了，直接放弃（不再叠加连接）
                if (!syncGate.compareAndSet(false, true)) return@launch
                // 「补一次」也是一轮真实全量同步，必须占用同一把 syncing 状态位。
                // 以前这里不置位，3 秒兜底轮询会同时再起一轮，弱网下 IMAP 连接成倍堆积（BUG-19）
                // 整个补同步过程包在 try/finally 里：只要拿到闸门，退出时一定放开。
                // 之前只有成功路径复位 syncGate，一旦中途抛异常(协程意外取消、withContext 抛错)，
                // 闸门和 syncing 会双双卡在「同步中」，前台 3 秒自动同步从此彻底停摆，
                // 表现为「邮件要很久才出现、通知成批才弹」这类假故障（BUG-65）
                var nmDone = false
                try {
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    syncing = true; manualSync = true; syncMsg = "正在刷新收件箱…"
                }
                val nm = mutableListOf<com.rogan.cloudmail.data.MailMessage>()
                runCatching {
                    // 和主同步分支一致：在「某个账号」视图下手动刷新只同步这个账号，
                    // 以前固定 all() 会把其他账号也全量拉一遍（BUG-42）
                    val cur = folder
                    val accs = db.accounts().all().let { list ->
                        val onlyId = if (cur.startsWith("account:")) cur.removePrefix("account:").toLongOrNull() else null
                        if (onlyId == null) list else list.filter { it.id == onlyId }
                    }
                    for (a in accs) runCatching { nm += com.rogan.cloudmail.mail.MailService.syncAccount(ctx, a, db) }
                    nm.filter { it.folder == "INBOX" || it.folder == "SENT" }
                        .forEach { com.rogan.cloudmail.mail.SyncWorker.notifyNew(ctx, it.accountId, it) }
                }
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    manualSync = false
                    syncing = false
                    syncGate.set(false)
                    refresh()
                    reloadKey++
                    if (nm.isNotEmpty()) scrollNonce++
                    syncMsg = if (nm.isEmpty()) "已刷新，暂无新邮件" else "已刷新，收到 ${nm.size} 封新邮件"
                    nmDone = true
                }
                } catch (t: Throwable) {
                    // 异常也要把状态位收干净，不能让首页永远停在「正在刷新」
                    if (t is kotlinx.coroutines.CancellationException) throw t
                    syncMsg = "刷新失败，请稍后再试"
                } finally {
                    if (!nmDone) {
                        kotlinx.coroutines.withContext(Dispatchers.Main) {
                            manualSync = false
                            syncing = false
                        }
                        syncGate.set(false)
                    }
                }
            }
        }
        Unit
    }

    // 前台保底同步 + 推送感知：IDLE 推送线程收到新邮件后入库并递增 pushVersion，
    // 这里检测到变化立即刷新列表+回顶(接近 QQ 邮箱体验)。
    // 轮询兑底降频到每 3 秒一次(推送已经在毫秒级收信，高频轮询只会争抢 IMAP 连接和刷新列表，
    // 造成滑动顿住/正文加载等待)，pushVersion 检查仍保持 500ms
    LaunchedEffect(accounts.isNotEmpty()) {
        // 初始就取当前值：从详情页返回是全新组合，若从 -1 开始会把返回前就存在的 pushVersion
        // 误判为“刚有新邮件”而回顶；只有本组合存活期间 pushVersion 真增长(真新邮件)才回顶
        var lastPush = com.rogan.cloudmail.mail.MailService.pushVersion
        var lastSyncAt = 0L
        while (accounts.isNotEmpty()) {
            kotlinx.coroutines.delay(500)
            val pv = com.rogan.cloudmail.mail.MailService.pushVersion
            if (pv != lastPush) {
                lastPush = pv
                refresh(); reloadKey++
                // 只有收件类文件夹才回顶：在已发送/回收站/标签里浏览到一半，
                // 后台来一封新邮件或通知正文预取完成都会被强行拉回顶部（BUG-09）
                if (folder in setOf("all", "unread", "starred", "priority", "answered")) scrollNonce++
            } else if (System.currentTimeMillis() - lastSyncAt > 3000) {
                lastSyncAt = System.currentTimeMillis()
                doSync(false)
            }
        }
    }

    // 超时兑底：即使同步一直不成功，20 秒后也恢复正常空状态提示，不永远转圈
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(20000)
        initialSyncDone = true
    }

    // 待发送条数实时轮询(每 2 秒)：发送成功后顶部“待发送邮件 N 封”横条立即消失，
    // 不再等下一次同步/切页面才更新
    val lifeForPoll = androidx.compose.ui.platform.LocalLifecycleOwner.current
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(2000)
            // 后台不查库：熄屏/切走但组合还活着时，1–2 秒一次的查询纯属白耗电（BUG-33）
            if (!lifeForPoll.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) continue
            runCatching { outboxCount = kotlinx.coroutines.withContext(Dispatchers.IO) { db.outbox().all().size } }
            // 标签列表也实时刷新：详情页里新建/删除标签后抽屉马上同步
            runCatching { labels = kotlinx.coroutines.withContext(Dispatchers.IO) { db.labels().all() } }
        }
    }

    // 回到前台/进入主页时自动同步(8秒节流)，保证新邮件马上可见
    val life = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(life) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                if (System.currentTimeMillis() - lastAutoSync > 8_000) {
                    lastAutoSync = System.currentTimeMillis()
                    doSync(false)
                }
                // 刷新节流(1 秒)：从详情页返回时立即全量刷新会引发重组风暴，
                // 是“返回后点击下一封邮件第一下没反应”的推手之一；轮询本身已保证数据实时，这里只做兑底
                if (System.currentTimeMillis() - lastRefreshAt > 1_000) {
                    lastRefreshAt = System.currentTimeMillis()
                    refresh()
                }
                // 从标签管理页点了某个标签回来：切到该标签的邮件列表，并收起侧边栏
                // (snapTo 直接关闭不带动画，不会被恢复过程打断；下一帧再兜底一次)
                FolderBridge.consume()?.let { folder = it; reloadKey++
                    scope.launch {
                        runCatching { drawer.snapTo(androidx.compose.material3.DrawerValue.Closed) }
                        kotlinx.coroutines.delay(120)
                        runCatching { drawer.snapTo(androidx.compose.material3.DrawerValue.Closed) }
                    } }
            }
        }
        life.lifecycle.addObserver(obs)
        onDispose { life.lifecycle.removeObserver(obs) }
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        scrimColor = Color(0xCC000000),
        drawerContent = {
            // 侧栏显示项：设置页拨一下开关，这里下一次组合就按新配置重排，不用重启
            // （读 version 是为了让抽屉订阅这个状态，配置一变立刻重排）
            DrawerPrefs.version.intValue
            ModalDrawerSheet(
                drawerContainerColor = InkSurface,
                drawerContentColor = Cream,
                drawerShape = RoundedCornerShape(topEnd = 26.dp, bottomEnd = 26.dp),
                modifier = Modifier.width(302.dp)
            ) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
                    // 品牌头：缘由
                    Row(
                        Modifier.fillMaxWidth().padding(start = 22.dp, end = 18.dp, top = 30.dp, bottom = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Image(
                            painter = painterResource(R.drawable.ic_brand),
                            contentDescription = "缘由",
                            modifier = Modifier.size(44.dp).clip(RoundedCornerShape(14.dp))
                        )
                        Column(Modifier.padding(start = 12.dp)) {
                            Text("缘由", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Cream)
                            Text("每一封，都有缘由", fontSize = 11.sp, color = CreamDim)
                        }
                    }
                    // 账号区
                    accounts.forEach { acc ->
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .padding(horizontal = 10.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .clickable {
                                    folder = "account:${acc.id}"
                                    reloadKey++
                                    scope.launch { drawer.close() }
                                }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Avatar(acc, 38.dp)
                            Column(Modifier.weight(1f).padding(start = 11.dp)) {
                                Text(
                                    acc.nickname.ifBlank { acc.email }, fontSize = 14.5.sp, color = Cream,
                                    fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    acc.email, fontSize = 11.sp, color = CreamDim,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (acc.isDefault) YyTag("主邮箱")
                            val un = unreadMap[acc.id] ?: 0
                            if (un > 0) Text(
                                "$un", fontSize = 11.sp, color = Amber, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 6.dp)
                            )
                        }
                    }
                    YySectionLabel("邮箱")
                    YyNavRow(Icons.Default.PersonAdd, "添加邮箱账号") { nav.navigate("addAccount") }
if (DrawerPrefs.isVisible("contacts")) {
                        YyNavRow(Icons.Default.People, "联系人") { nav.navigate("contacts") }
}
if (DrawerPrefs.isVisible("search")) {
                        YyNavRow(Icons.Default.Search, "搜索") { nav.navigate("search") }
}
if (DrawerPrefs.isVisible("translate")) {
                        YyNavRow(Icons.Default.Translate, "翻译") {
                            scope.launch { drawer.close() }
                            nav.navigate("translate")
                        }
}
if (DrawerPrefs.isVisible("browser")) {
                        YyNavRow(Icons.Default.Public, "网页浏览") { nav.navigate("browserHome") }
}
if (DrawerPrefs.isVisible("downloads")) {
                        YyNavRow(
                            Icons.Default.Download, "下载管理",
                            trailing = if (dlActive > 0) {
                                {
                                    Text(
                                        if (dlActive > 99) "99+" else "$dlActive",
                                        fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Amber,
                                        modifier = Modifier
                                            .background(AmberWash, RoundedCornerShape(9.dp))
                                            .padding(horizontal = 7.dp, vertical = 2.dp)
                                    )
                                }
                            } else null
                        ) {
                            scope.launch { drawer.close() }
                            showDownloads = true
                        }
}
if (DrawerPrefs.isVisible("files")) {
                        YyNavRow(Icons.Default.Folder, "附件库") { nav.navigate("files") }
}
                    YyNavRow(Icons.Default.Settings, "设置") { nav.navigate("settings") }
                    YySectionLabel("文件夹")
                    FolderItem(Icons.Default.Mail, "全部邮件", folder == "all", badge = allCount) { folder = "all"; reloadKey++; scrollNonce++; scope.launch { drawer.close() } }
if (DrawerPrefs.isVisible("priority")) {
                        FolderItem(Icons.Default.PriorityHigh, "优先邮件", folder == "priority", badge = priorityTotal) { folder = "priority"; reloadKey++; scrollNonce++; scope.launch { drawer.close() } }
}
if (DrawerPrefs.isVisible("unread")) {
                        FolderItem(Icons.Default.MarkEmailUnread, "未读邮件", folder == "unread", badge = unreadTotal) { folder = "unread"; reloadKey++; scrollNonce++; scope.launch { drawer.close() } }
}
if (DrawerPrefs.isVisible("starred")) {
                        FolderItem(Icons.Default.Star, "星标邮件", folder == "starred", badge = starredTotal) { folder = "starred"; reloadKey++; scrollNonce++; scope.launch { drawer.close() } }
}
                    FolderItem(Icons.Default.Send, "已发送", folder == "sent") { folder = "sent"; reloadKey++; scrollNonce++; scope.launch { drawer.close() } }
if (DrawerPrefs.isVisible("answered")) {
                        FolderItem(Icons.Default.Reply, "已回复", folder == "answered", badge = answeredCount) { folder = "answered"; reloadKey++; scrollNonce++; scope.launch { drawer.close() } }
}
                    // 草稿/待发送也显示实时数量（outboxCount 本来就每 2 秒刷一次，只是侧栏以前没用它）
if (DrawerPrefs.isVisible("outbox")) {
                        FolderItem(Icons.Default.Schedule, "草稿/待发送", folder == "outbox", badge = outboxCount) { folder = "outbox"; reloadKey++; scrollNonce++; scope.launch { drawer.close() } }
}
if (DrawerPrefs.isVisible("trash")) {
                        FolderItem(Icons.Default.Delete, "已删除(回收站)", folder == "trash", badge = trashCount) { folder = "trash"; reloadKey++; scrollNonce++; scope.launch { drawer.close() } }
}
                    // 标签区：每个标签像一个文件夹，点进去只看打上该标签的邮件；
                    // “管理/新建”进入标签管理页(新建/勾选删除/全选删除)
if (DrawerPrefs.isVisible("labels")) {
                        YySectionLabel("标签") {
                            Text(
                                "管理/新建", fontSize = 11.sp, color = Amber,
                                modifier = Modifier.clickable { nav.navigate("labels") }.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        if (labels.isEmpty()) {
                            Text(
                                "还没有标签，点「管理/新建」创建", fontSize = 11.sp, color = CreamDim,
                                modifier = Modifier.padding(start = 32.dp, top = 2.dp, bottom = 6.dp)
                            )
                        }
                        labels.forEach { lb ->
                            FolderItem(Icons.Default.Label, lb.name, folder == "label:${lb.id}", badge = labelCounts[lb.id] ?: 0) {
                                folder = "label:${lb.id}"; reloadKey++; scrollNonce++; scope.launch { drawer.close() }
                            }
                        }
}
                    Spacer(Modifier.height(14.dp))
                    Box(Modifier.padding(horizontal = 22.dp).fillMaxWidth().height(1.dp).background(InkLine))
                    Spacer(Modifier.height(6.dp))
if (DrawerPrefs.isVisible("calendar")) {
                        FolderItem(Icons.Default.DateRange, "日历提醒", false) {
                            scope.launch { drawer.close() }
                            nav.navigate("calendar")
                        }
}
if (DrawerPrefs.isVisible("sms")) {
                        FolderItem(Icons.Default.Message, "短信", false) {
                            scope.launch { drawer.close() }
                            nav.navigate("sms")
                        }
}
if (DrawerPrefs.isVisible("phonebook")) {
                        FolderItem(Icons.Default.Contacts, "手机联系人", false) {
                            scope.launch { drawer.close() }
                            nav.navigate("phonebook")
                        }
}
                    Spacer(Modifier.height(6.dp))
                    Box(
                        Modifier.padding(horizontal = 22.dp).fillMaxWidth().height(1.dp).background(InkLine)
                    )
                    Text(
                        "作者：罗根 · 缘由 v" + runCatching {
                            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
                        }.getOrNull().orEmpty().ifBlank { "3.7.0" }, modifier = Modifier.padding(start = 22.dp, top = 12.dp),
                        fontSize = 11.sp, color = CreamDim
                    )
                }
            }
        }
    ) {
        Scaffold(
            containerColor = Ink,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = { LibraryBottomBar(nav, filesSelected = false) },
            topBar = {
                Column {
                    YyTopBar(
                        title = when {
                            folder.startsWith("account:") ->
                                accounts.firstOrNull { it.id.toString() == folder.substringAfter(":") }
                                    ?.let { it.nickname.ifBlank { it.email } } ?: "邮箱邮件"
                            folder.startsWith("label:") ->
                                labels.firstOrNull { it.id.toString() == folder.substringAfter(":") }?.name ?: "标签邮件"
                            else -> folderTitle(folder)
                        },
                        subtitle = folderSubtitle(folder),
                        leading = {
                            YyIconBtn(Icons.Default.Menu, "打开侧边栏") {
                                scope.launch { if (drawer.isClosed) drawer.open() else drawer.close() }
                            }
                        },
                        actions = {
                            YyIconBtn(Icons.Default.Search, "搜索") { nav.navigate("search") }
                            YyIconBtn(Icons.Default.Refresh, "刷新收件", tint = if (syncing) Amber else Cream, onClick = { doSync(true) })
                            // 更多：聊天模式 / 排序 / 联系人 / 设置，常规操作只留在顶栏三个位置
                            Box {
                                YyIconBtn(Icons.Default.MoreVert, "更多") { showSortMenu = true }
                                DropdownMenu(
                                    expanded = showSortMenu,
                                    onDismissRequest = { showSortMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("聊天模式", fontSize = 13.sp) },
                                        leadingIcon = { Icon(Icons.Default.Chat, null, Modifier.size(18.dp)) },
                                        onClick = { showSortMenu = false; nav.navigate("chat") }
                                    )
                                    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = InkLine)
                                    listOf("最新优先", "最早优先", "未读优先", "发件人 A→Z")
                                        .forEachIndexed { i, s ->
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        s, fontSize = 13.sp,
                                                        color = if (sortMode == i) Amber else Cream,
                                                        fontWeight = if (sortMode == i) FontWeight.SemiBold else FontWeight.Normal
                                                    )
                                                },
                                                trailingIcon = {
                                                    if (sortMode == i) Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = Amber)
                                                },
                                                onClick = {
                                                    if (sortMode != i) { sortMode = i; sortNonce++ }
                                                    showSortMenu = false
                                                }
                                            )
                                        }
                                    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = InkLine)
                                    DropdownMenuItem(
                                        text = { Text("联系人", fontSize = 13.sp) },
                                        leadingIcon = { Icon(Icons.Default.People, null, Modifier.size(18.dp)) },
                                        onClick = { showSortMenu = false; nav.navigate("contacts") }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("设置", fontSize = 13.sp) },
                                        leadingIcon = { Icon(Icons.Default.Settings, null, Modifier.size(18.dp)) },
                                        onClick = { showSortMenu = false; nav.navigate("settings") }
                                    )
                                }
                            }
                        }
                    )
                    if (manualSync) LinearProgressIndicator(
                        Modifier.fillMaxWidth().height(2.dp),
                        color = Amber,
                        trackColor = Color.Transparent
                    )
                }
            },
            floatingActionButton = {
                // 多选时收起「写邮件」：原来这颗悬浮球正好压在多选操作条右侧，
                // 把"删除/取消"整块挡在下面，用户只看得到"全选"
                if (folder != "outbox" && folder != "trash" && !selActive.value)
                    YyFab("写邮件", Icons.Default.Edit) { nav.navigate("compose") }
            }
        ) { pad ->
            Box(Modifier.padding(pad).fillMaxSize()) {
                Column(Modifier.fillMaxSize()) {
                    // 待发送状态卡：发送中/待发送的邮件在顶部以一张小卡提示，点击进入草稿/待发送
                    if (outboxCount > 0 && folder != "outbox") {
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)
                                .clickable { folder = "outbox"; reloadKey++ },
                            shape = RoundedCornerShape(16.dp),
                            color = AmberWash,
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x33E9A76D))
                        ) {
                            Row(
                                Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Schedule, null, Modifier.size(16.dp), tint = Amber)
                                Text(
                                    "待发送 ${outboxCount} 封（含草稿/定时/发送中）",
                                    fontSize = 12.sp, color = Amber, fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f).padding(start = 8.dp)
                                )
                                Icon(Icons.Default.ChevronRight, null, Modifier.size(16.dp), tint = Amber)
                            }
                        }
                    }
                    if (folder == "outbox") OutboxList(nav, refresh) else MessageList(nav, folder, refresh, sortMode, reloadKey, sortNonce, scrollNonce, selectionActive = selActive,
                        syncingEmpty = !initialSyncDone && dbEmpty)
                }
            }
        }
        // 首次使用引导：还没有任何账号时，一块干净的引导卡，不弹窗打断
        if (!accountsLoaded) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                androidx.compose.material3.CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Amber)
            }
        }
        if (accountsLoaded && accounts.isEmpty()) {
            Box(Modifier.fillMaxSize().background(Ink.copy(alpha = 0.96f)), contentAlignment = Alignment.Center) {
                YyCard(Modifier.padding(28.dp)) {
                    Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Image(
                            painter = painterResource(R.drawable.ic_brand),
                            contentDescription = "缘由",
                            modifier = Modifier.size(60.dp).clip(RoundedCornerShape(18.dp))
                        )
                        Spacer(Modifier.height(16.dp))
                        Text("欢迎来到缘由", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Cream)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "先添加一个邮箱账号才能收发信件。\nQQ / 163 / 139 / Outlook / Gmail 都可以，\n密码一栏填「授权码」即可。",
                            fontSize = 12.sp, color = CreamDim, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            lineHeight = 19.sp
                        )
                        Spacer(Modifier.height(20.dp))
                        YyButton("添加邮箱账号", { nav.navigate("addAccount") }, icon = Icons.Default.PersonAdd)
                    }
                }
            }
        }
        // 这里原有一个 LaunchedEffect(Unit) { refresh() }，与文件上半部分那处重复：
        // 首页首次组合会跑两遍全量刷新（全账号查询 + startPush + 十余项统计），纯浪费（BUG-33）
        if (showDownloads) {
            DownloadPanelDialog { showDownloads = false }
        }
    }
}

@Composable
private fun FolderItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    sel: Boolean,
    badge: Int = 0,
    onClick: () -> Unit
) {
    YyNavRow(
        icon = icon, title = title, selected = sel, onClick = onClick,
        trailing = if (badge > 0) {
            {
                // 有未读/星标才显示数字，0 就不显示，避免侧边栏一排 0 干扰
                Text(
                    if (badge > 99) "99+" else "$badge",
                    fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                    color = if (sel) Amber else Cream,
                    modifier = Modifier
                        .background(if (sel) Color.Transparent else AmberWash, RoundedCornerShape(9.dp))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
        } else null
    )
}

private fun folderSubtitle(f: String) = when {
    f == "all" -> "所有账号的信件，按时间排好"
    f == "priority" -> "重要联系人、会议、航班、账单等需要处理的事"
    f == "unread" -> "还没读过的信"
    f == "starred" -> "你标记过的信"
    f == "sent" -> "你寄出的信"
    f == "answered" -> "你回复过的信（和网页端同步）"
    f == "outbox" -> "草稿、定时与发送中的信"
    f == "trash" -> "删掉的信，还能找回"
    f.startsWith("account:") -> "该账号的收发记录"
    f.startsWith("label:") -> "打了这个标签的信"
    else -> ""
}

/**
 * 「优先邮件」的纳入标准由 Priority.kt 统一维护：
 * 验证码/授权码/安全代码、账号安全、服务到期、账单、会议日程、CI 构建失败、
 * @提及、重要联系人、置顶/星标/未读。广告和已发送不参与。
 */
private fun folderTitle(f: String) = when {
    f == "all" -> "全部邮件"
    f == "priority" -> "优先邮件"
    f == "unread" -> "未读邮件"
    f == "starred" -> "星标邮件"
    f == "sent" -> "已发送"
    f == "answered" -> "已回复"
    f == "outbox" -> "草稿/待发送"
    f == "trash" -> "已删除(回收站)"
    f.startsWith("account:") -> "邮箱邮件"
    f.startsWith("label:") -> "标签邮件"
    else -> "邮件"
}

/* ================== 邮件列表(支持多选删除/排序/计数) ================== */

// 列表内存缓存：从详情页返回时 MessageList 会整体重建，若无缓存那一瞬间列表为空(显示加载转圈)，
// 用户此刻的第一次滑动会落空——正是“返回后立刻滑动顿一下没反应”的根因。
// 有缓存时返回瞬间立即渲染原列表，滑动无缝衔接；后台轮询继续保证数据实时
private val msgListCache = mutableMapOf<String, List<MailMessage>>()

@Composable
@OptIn(ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
fun MessageList(nav: NavHostController, folder: String, refreshParent: () -> Unit,
                sortMode: Int = 0, reloadKey: Int = 0, sortNonce: Int = 0, scrollNonce: Int = 0,
                syncingEmpty: Boolean = false,
                selectionActive: androidx.compose.runtime.MutableState<Boolean>? = null) {
    val ctx = LocalContext.current
    val db = AppDatabase.get(ctx)
    var msgs by remember(folder) { mutableStateOf(msgListCache[folder] ?: emptyList()) }
    // 「全部邮件」列表只取最近 300 封，但角标是库内总数：这里补一个总数，文案说清两者口径
    var allTotal by remember(folder) { mutableStateOf(0) }
    // 轮询协程是长驻的，必须读「最新」的排序值：之前 LaunchedEffect 只按 folder 启动，
    // 捕获的是启动那一刻的 sortMode(默认最新优先)，用户点了「最早优先」后 0.8 秒内就被轮询按旧排序重算覆盖，
    // 表现为“刚排好又变回去 / 列表自己跳到某封邮件”。
    val sortModeNow by androidx.compose.runtime.rememberUpdatedState(sortMode)
    // 首次加载数据库完成前显示加载状态，避免闪烁“暂无邮件”误导用户；有缓存则认为已加载
    var firstLoad by remember(folder) { mutableStateOf(msgListCache[folder] == null) }
    val scope = rememberCoroutineScope()
    suspend fun loadList(): List<MailMessage> = kotlinx.coroutines.withContext(Dispatchers.IO) {
        if (folder == "all") allTotal = db.messages().countAllMail()
        val rows = when {
            folder == "all" -> db.messages().allMail()
            folder == "unread" -> db.messages().unread()
            folder == "starred" -> db.messages().starred()
            folder == "sent" -> db.messages().sent()
            folder == "trash" -> db.messages().trash()
            folder == "answered" -> db.messages().answeredMail()
            folder == "priority" -> {
                val important = runCatching { db.contacts().important().map { it.email.lowercase() }.toSet() }
                    .getOrDefault(emptySet())
                db.messages().allMail().filter { priorityScore(it, important) >= 3 }
            }
            folder.startsWith("account:") -> db.messages().byAccount(folder.substringAfter(":").toLong())
            folder.startsWith("label:") -> db.mailLabels().messagesForLabel(folder.substringAfter(":").toLong())
            else -> db.messages().allMail()
        }
        // 同一封邮件只显示一条(按 Message-ID 合并)：
        // - 给自己发邮件时，服务器同时存在「已发送(SENT)」和「收件箱(INBOX)」两份副本，列表出现两条一模一样的；
        // - 推送+同步竞态偶尔也会往 INBOX 插入两条同一封。
        // 合并规则：保留先出现的一条；若已保留的是 SENT 而当前是 INBOX，用 INBOX 那条替换(收件箱视角更对)
        val seen = mutableMapOf<String, Int>() // key -> dedup 中的下标
        val dedup = mutableListOf<MailMessage>()
        for (m in rows) {
            val key = m.messageId.trim().removePrefix("<").removeSuffix(">").trim().lowercase()
                .ifBlank { "k:${m.accountId}|${m.folder}|${m.uid}" }
            val prev = seen[key]
            if (prev == null) {
                seen[key] = dedup.size
                dedup.add(m)
            } else if (dedup[prev].folder == "SENT" && m.folder == "INBOX") {
                dedup[prev] = m
            }
        }
        when {
            // 优先邮件：重要联系人、会议/航班/账单/验证码等有明确行动项的排前面
            folder == "priority" -> {
                val important = runCatching { db.contacts().important().map { it.email.lowercase() }.toSet() }
                    .getOrDefault(emptySet())
                dedup.sortedWith(compareByDescending<MailMessage> { priorityScore(it, important) }.thenByDescending { it.date })
            }
            else -> when (sortModeNow) {
            // 最早优先：最早的排最上面（顶部就是最旧的一封）
            1 -> dedup.sortedBy { it.date }
            // 未读优先：未读在前，同类按时间从新到旧
            2 -> dedup.sortedWith(compareByDescending<MailMessage> { !it.isRead }.thenByDescending { it.date })
            // 发件人 A→Z：中文按拼音（Collator），英文按字母；同一个人再按时间从新到旧
            3 -> {
                val coll = java.text.Collator.getInstance(java.util.Locale.CHINA)
                dedup.sortedWith(java.util.Comparator { a, b ->
                    val c = coll.compare(
                        a.fromName.ifBlank { a.fromAddr }.trim(),
                        b.fromName.ifBlank { b.fromAddr }.trim()
                    )
                    if (c != 0) c else b.date.compareTo(a.date)
                })
            }
            else -> dedup.sortedByDescending { it.date }
        }
        }.let { sorted ->
            // 置顶就是「钉子」：不管选哪种排序，置顶邮件永远固定在列表最上面（按置顶先后，后置顶的更靠上），
            // 其余邮件严格按当前所选排序。只有全部取消置顶时，列表才完全按排序走。
            val pinned = sorted.filter { it.pinnedAt > 0 }.sortedByDescending { it.pinnedAt }
            val rest = sorted.filter { it.pinnedAt <= 0 }
            pinned + rest
        }
    }
    // 关键修复：加载数据和回顶放在同一个协程里顺序执行。
    // reloadKey(后台同步/操作后刷新)不回顶，避免正在浏览时被强行拉回顶部；
    // 换文件夹/点排序/新邮件到达才回顶
    fun applyList(n: List<MailMessage>) { msgListCache[folder] = n; msgs = n; firstLoad = false }
    // 从详情页返回的时刻：返回后 1.5 秒内轮询发现的数据变化只写缓存不立即赋值，
    // 避免刚返回的第一次重组与用户的第一下点击/滑动撞车(表现为“第一下没反应，第二下才行”)
    var lastResumeAt by remember { mutableStateOf(0L) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    // 加固：首次加载失败(数据库偶发忙碌/异常)时自动重试最多 3 次；
    // 且「全部邮件」查出来是空的但数据库其实有邮件时也重试，
    // 杜绝“打开 APP 全部邮件一直显示暂无邮件、切到别的文件夹再回来才恢复”的问题
    LaunchedEffect(folder, reloadKey) {
        for (attempt in 1..3) {
            val n = runCatching { loadList() }.getOrNull()
            if (n != null) {
                applyList(n)
                // 「全部邮件」查出来是空的但数据库其实有邮件：等一下重试，防止偶发查询异常
                val needRetry = folder == "all" && n.isEmpty() &&
                    runCatching { db.messages().countAll() > 0 }.getOrDefault(false)
                if (!needRetry) break
            }
            kotlinx.coroutines.delay(500)
        }
    }
    // 记住本组合上次的触发键：从详情页返回时是全新组合（键值与上轮相同），
    // 不能误判为“用户换了文件夹/点了排序”而强行回顶；只有本组合内键真的变化才回顶
    var prevSortKeys by remember { mutableStateOf(folder to sortMode to sortNonce to scrollNonce) }
    LaunchedEffect(sortMode, sortNonce, scrollNonce) {
        val keys = folder to sortMode to sortNonce to scrollNonce
        val userChanged = keys != prevSortKeys
        prevSortKeys = keys
        // 首次进入由上面的 LaunchedEffect(folder, reloadKey) 负责加载；
        // 这里只处理用户真的改了排序/手动刷新，避免同一帧发两次全量查询
        if (!userChanged) return@LaunchedEffect
        val n = runCatching { loadList() }.getOrNull()
        if (n != null && n != msgs) applyList(n)
        // 等一帧让新列表先上屏再回顶：之前 scrollToItem 和新数据重组赛跑，
        // 偶发“点了排序但没回到顶部”；再补一次延迟回顶双保险
        androidx.compose.runtime.withFrameNanos { }
        runCatching { listState.scrollToItem(0) }
        kotlinx.coroutines.delay(100)
        runCatching { listState.scrollToItem(0) }
    }
    // 实时轮询数据库(每 0.8 秒，IO 线程，纯本地查询开销极小)：同步入库/已读状态变化后，
    // 当前文件夹(包括正在浏览的“全部邮件”)自动更新，不再出现“未读文件夹有邮件、全部文件夹还空着”的错位；
    // 数据没变化时不赋值，不触发多余重组
    val lifeOwnerForPoll = androidx.compose.ui.platform.LocalLifecycleOwner.current
    LaunchedEffect(folder, sortMode, sortNonce) {
        while (true) {
            kotlinx.coroutines.delay(800)
            // APP 在后台时不查库：后台只剩推送服务在收信，列表没人看，
            // 还每 0.8 秒全量查一次库只会白耗电、在低内存设备上被系统杀掉
            if (!lifeOwnerForPoll.lifecycle.currentState
                    .isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) continue
            runCatching {
                val n = loadList()
                if (n != msgs) {
                    // 真有新邮件到达(顶部出现了之前不存在的邮件 id)：立即上屏+回顶，
                    // 不管是否刚从详情页返回。用户看到“有一封新邮件”提示后，
                    // 全部邮件顶部就要立刻出现这封信，不再需要点通知/切未读文件夹才能触发
                    // 置顶邮件永远排最前：拿列表第一条判断「有没有新邮件」会被置顶行永久短路，
                    // 要在非置顶部分里找新出现的 id（BUG-38）
                    val newTop = (n.firstOrNull { it.pinnedAt <= 0 } ?: n.firstOrNull())?.id
                    val arrived = newTop != null && msgs.isNotEmpty() && msgs.none { it.id == newTop }
                    if (System.currentTimeMillis() - lastResumeAt < 1500 && !arrived) {
                        // 刚从详情页返回：先只更新缓存，下一轮再赋值，不与返回后的首次交互抢主线程
                        msgListCache[folder] = n
                    } else {
                        applyList(n)
                        if (arrived && folder != "sent" && folder != "trash" && folder != "outbox") {
                            // 有新邮件：立即回到列表顶部，让最新邮件直接出现在眼前
                            androidx.compose.runtime.withFrameNanos { }
                            runCatching { listState.scrollToItem(0) }
                            kotlinx.coroutines.delay(100)
                            runCatching { listState.scrollToItem(0) }
                        }
                    }
                }
            }
        }
    }
    // 供删除/标已读等操作后局部刷新列表(保持当前浏览位置，不强行回顶)
    val reload = { scope.launch { runCatching { loadList() }.getOrNull()?.let { applyList(it) } }; Unit }
    // 从详情页返回(ON_RESUME)的时刻：记录下来供轮询防抖用，返回后 1.5 秒内不立即重建列表，
    // 避免“返回后第一下点击/滑动没反应”
    val life = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(life, folder) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                lastResumeAt = System.currentTimeMillis()
                com.rogan.cloudmail.mail.Badge.refresh(ctx)
            }
        }
        life.lifecycle.addObserver(obs)
        onDispose { life.lifecycle.removeObserver(obs) }
    }

    // 联系人备注整表一次查询(不再每行各查一次库)：返回列表重建时多行同时发查询会导致
    // 多次重组集中爆发，正是“返回后第一下滑动没反应”的推手之一
    var contactMap by remember { mutableStateOf<Map<String, Contact>>(emptyMap()) }
    LaunchedEffect(Unit) {
        runCatching {
            contactMap = kotlinx.coroutines.withContext(Dispatchers.IO) {
                db.contacts().all().associateBy { it.email.lowercase() }
            }
        }
    }

    // 重要联系人集合：优先邮件评分和列表标签共用；联系人变更后自动重算
    val importantSenders = remember(contactMap) {
        contactMap.values.filter { it.isImportant }.map { it.email.lowercase() }.toSet()
    }

    // 时间文本随“刚刚/N分钟前”自动更新(每 30 秒重算一次当前时间)
    var nowTick by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(30000); nowTick = System.currentTimeMillis() } }

    // 多选模式
    var selectionMode by remember { mutableStateOf(false) }
    // 同步给主页：多选时收起右下角「写邮件」，不然它正压在多选操作条上
    androidx.compose.runtime.LaunchedEffect(selectionMode) { selectionActive?.value = selectionMode }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { selectionActive?.value = false } }
    var selected by remember { mutableStateOf(setOf<Long>()) }
    var showClearTrash by remember { mutableStateOf(false) }
    var showPurgeSelected by remember { mutableStateOf(false) }
    fun exitSelection() { selectionMode = false; selected = emptySet() }
    // 取消勾选：若全部取消(一个都没选)，自动退出多选回到正常浏览状态
    fun toggleSelect(id: Long, add: Boolean) {
        val s = if (add) selected + id else selected - id
        selected = s
        if (!add && s.isEmpty()) selectionMode = false
    }

    // 系统返回键：多选模式下先退出多选，而不是退出 APP
    androidx.activity.compose.BackHandler(enabled = selectionMode) { exitSelection() }

    // 点击防抖：避免连点同一行重复压栈；用“短锁”而不是时间窗拦截，
    // 并且每次回到列表(ON_RESUME)都会清锁——之前用 700ms 时间窗且状态跨页面残留，
    // 出现“看完一封退回列表，点下一封第一下没反应、要再点一下才进得去”的现象
    var navLock by remember { mutableStateOf(false) }
    val listLife = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(listLife) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) navLock = false
        }
        listLife.lifecycle.addObserver(obs)
        onDispose { listLife.lifecycle.removeObserver(obs) }
    }

    // 删除进度：勾选几百封时给真实进度（写库一封一封推进），不再「点了没反应」
    var delTotal by remember { mutableStateOf(0) }
    var delDone by remember { mutableStateOf(0) }
    var delForever by remember { mutableStateOf(false) }
    // 0=正在服务器删原件（不确定进度），1=正在本机逐封落库（有进度）
    var delStage by remember { mutableStateOf(1) }

    val deleteIds = { ids: Set<Long>, forever: Boolean ->
        if (ids.isNotEmpty() && delTotal == 0) {
            delForever = forever
            delTotal = ids.size
            delDone = 0
            delStage = if (forever) 0 else 1
            scope.launch {
                try {
                    // 只有「彻底删除」才同步删服务器；普通删除只移入本机回收站，
                    // 服务器副本保留，用户还能在网页版/其它设备看到并还原。
                    if (forever) {
                        val srv = kotlinx.coroutines.withContext(Dispatchers.IO) {
                            runCatching { com.rogan.cloudmail.mail.MailService.deleteOnServerQuietly(ctx, db, ids) }
                                .getOrNull()
                        }
                        if (srv == null || !srv.ok) android.widget.Toast.makeText(
                            ctx,
                            if (srv == null) "本地已彻底删除，但服务器删不掉（断网/授权码失效？）请到网页版再删一次"
                            else "本地已删，服务器上只删掉 ${srv.deleted}/${srv.total} 封，剩 ${srv.failed} 封还在（可再点一次彻底删除）",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                        kotlinx.coroutines.withContext(Dispatchers.IO) {
                            com.rogan.cloudmail.mail.MailService.purgeLocal(ctx, db, ids)
                        }
                    }
                    delStage = 1
                    ids.forEach { id ->
                        kotlinx.coroutines.withContext(Dispatchers.IO) {
                            runCatching {
                                if (forever) db.messages().deleteForever(id) else db.messages().moveToTrash(id)
                            }
                        }
                        delDone += 1
                        kotlinx.coroutines.yield()
                    }
                    com.rogan.cloudmail.mail.Badge.refresh(ctx)
                    exitSelection(); refreshParent(); reload()
                } finally {
                    delTotal = 0
                    delDone = 0
                }
            }
        }
        Unit
    }

    Box(Modifier.fillMaxSize()) {
        if (msgs.isEmpty()) {
            Box(Modifier.fillMaxSize()) {
                if (firstLoad || syncingEmpty) {
                    Column(
                        Modifier.align(Alignment.Center).padding(bottom = 40.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(
                            Modifier.size(30.dp), strokeWidth = 2.5.dp, color = Amber, trackColor = InkLine
                        )
                        Spacer(Modifier.height(14.dp))
                        Text("正在收取信件…", fontSize = 12.sp, color = CreamDim, letterSpacing = 0.4.sp)
                    }
                } else {
                    val (ic, tt, ds) = when {
                        folder == "trash" -> Triple(Icons.Default.Delete, "回收站是空的", "删掉的信会先放到这里，随时能还原")
                        folder.startsWith("label:") -> Triple(Icons.Default.Label, "这个标签还没有信", "打开一封信，点「标签」就能归类到这里")
                        folder == "starred" -> Triple(Icons.Default.Star, "还没有星标信件", "点开一封信，点右上角星标即可收藏到这里")
                        folder == "sent" -> Triple(Icons.Default.Send, "还没有寄出的信", null)
                        folder == "answered" -> Triple(Icons.Default.Reply, "还没有回复过的信", "回复一封信后会自动出现在这里，网页端也一样")
                        folder == "unread" -> Triple(Icons.Default.MarkEmailUnread, "全部读完了", "没有未读信件")
                        else -> Triple(Icons.Default.Mail, "这里还很安静", "新信件会自动出现在这里")
                    }
                    Box(Modifier.align(Alignment.Center)) { YyEmpty(ic, tt, ds) }
                }
            }
            return
        }
        Column(Modifier.fillMaxSize()) {
            // 统计条：封数 + 该文件夹的快捷动作
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 2.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (folder == "all" && allTotal > msgs.size)
                        "共 ${msgs.size} 封（显示最近 300 封，共 $allTotal 封）"
                    else "共 ${msgs.size} 封",
                    fontSize = 11.sp, color = CreamDim, letterSpacing = 0.5.sp
                )
                Spacer(Modifier.weight(1f))
                if (folder == "unread") YyTextAction("全部标为已读") {
                    scope.launch {
                        // 先把要标的那批从库里取出来，稍后逐条回写服务器
                        val pending = msgs.filter { it.folder == "INBOX" && !it.isRead }
                        db.messages().markAllRead()
                        com.rogan.cloudmail.mail.Badge.refresh(ctx)
                        refreshParent(); reload()
                        // 「全部标为已读」以前只改本地，网页邮箱里还是满屏未读。这里后台补回写，
                        // 限制 50 条、逐个吞异常，网络不好也不会卡住界面
                        launch {
                            // 同一账号合成一次批量回写：一条 IMAP 连接、每个文件夹只开一次。
                            // 以前每封起线程/建连接，20 封同时打过去会触发服务商并发限制，失败还没提示。
                            pending.groupBy { it.accountId }.forEach { (aid, group) ->
                                val a = db.accounts().byId(aid) ?: return@forEach
                                runCatching {
                                    kotlinx.coroutines.withContext(Dispatchers.IO) {
                                        com.rogan.cloudmail.mail.MailService.markSeenBatch(
                                            a, group.map { it.folder to it.uid }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (folder == "trash") {
                    YyTextAction("还原全部") {
                        scope.launch { db.messages().restoreAllTrash(); refreshParent(); reload() }
                    }
                    YyTextAction("清空回收站", Danger) { showClearTrash = true }
                }
            }
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(top = 2.dp, bottom = if (selectionMode) 96.dp else 112.dp)
            ) {
                items(msgs, key = { it.id }) { m ->
                    // 已发送列表以前一律显示「我自己」的名字和头像：连着发几封、尤其发给自己时，
                    // 根本分不清哪封发给了谁。现在发出去的邮件改为显示「发给 对方」+ 对方头像。
                    val isSentRow = m.folder == "SENT"
                    val peerAddr: String = if (isSentRow) {
                        m.toAddr.split(",", ";", "，", "；").map { it.trim() }
                            .firstOrNull { it.contains("@") } ?: m.toAddr.trim()
                    } else m.fromAddr
                    // 映射统一用小写邮箱做键：不再每行都对整张联系人表做一次忽略大小写的线性扫描
                    val peerRemark = contactMap[peerAddr.lowercase()]?.remark?.takeIf { it.isNotBlank() }
                    val peerName = peerRemark
                        ?: if (isSentRow) peerAddr.substringBefore("@") else m.fromName.ifBlank { peerAddr }
                    val peerShown = prettyName(peerName, peerAddr)
                    val shownName = if (isSentRow) "发给 $peerShown" else peerShown
                    MailRow(
                        m = m,
                        shownName = shownName,
                        peerAddr = peerAddr,
                        avatarName = peerShown,
                        isSel = m.id in selected,
                        selectionMode = selectionMode,
                        nowTick = nowTick,
                        important = importantSenders,
                        onClick = {
                            if (selectionMode) {
                                toggleSelect(m.id, m.id !in selected)
                            } else if (!navLock) {
                                navLock = true
                                // 点开即立刻置为已读：先更新本行(琥珀点瞬间消失)并异步落库，再进详情
                                if (!m.isRead) {
                                    msgs = msgs.map { if (it.id == m.id) it.copy(isRead = true) else it }
                                    scope.launch {
                                        runCatching { db.messages().setRead(m.id, true) }
                                        // 已读回写服务器：网页端/其它设备才不会一直显示未读
                                        runCatching {
                                            db.accounts().byId(m.accountId)?.let { a ->
                                                com.rogan.cloudmail.mail.MailService
                                                    .markSeenOnServer(a, m.folder, m.uid)
                                            }
                                        }
                                    }
                                    com.rogan.cloudmail.mail.Badge.refresh(ctx)
                                }
                                nav.navigate("detail/${m.id}")
                                scope.launch { kotlinx.coroutines.delay(400); navLock = false }
                            }
                        },
                        onLongClick = { selectionMode = true; selected = selected + m.id },
                        onReedit = {
                            if (!navLock) {
                                navLock = true
                                nav.navigate("reedit/${m.id}")
                                scope.launch { kotlinx.coroutines.delay(400); navLock = false }
                            }
                        }
                    )
                }
            }
        }
        // 多选：底部浮起的胶囊操作条(替代原来压在列表上方的蓝条)
        if (selectionMode) {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                YySelectionBar(count = selected.size) {
                    YyTextAction(
                        if (selected.size == msgs.size) "取消全选" else "全选"
                    ) {
                        selected = if (selected.size == msgs.size) emptySet() else msgs.map { it.id }.toSet()
                    }
                    if (folder == "starred") YyTextAction("取消星标") {
                        scope.launch {
                            selected.forEach { db.messages().setStar(it, false) }
                            // 星标要同步到服务器：否则网页端还是亮着的，下次对账又被拉回来
                            val ids = selected.toSet()
                            kotlinx.coroutines.withContext(Dispatchers.IO) {
                                ids.forEach { id ->
                                    val m = runCatching { db.messages().byId(id) }.getOrNull() ?: return@forEach
                                    val a = runCatching { db.accounts().byId(m.accountId) }.getOrNull() ?: return@forEach
                                    com.rogan.cloudmail.mail.MailService.setFlagOnServer(
                                        a, m.folder, m.uid, javax.mail.Flags.Flag.FLAGGED, false
                                    )
                                }
                            }
                            exitSelection(); refreshParent(); reload()
                        }
                    }
                    if (folder == "trash") YyTextAction("还原") {
                        scope.launch {
                            selected.forEach { db.messages().restoreFromTrash(it) }
                            exitSelection(); refreshParent(); reload()
                        }
                    }
                    if (folder.startsWith("label:")) YyTextAction("移出标签") {
                        scope.launch(Dispatchers.IO) {
                            val lid = folder.substringAfter(":").toLong()
                            selected.forEach { db.mailLabels().remove(lid, it) }
                            kotlinx.coroutines.withContext(Dispatchers.Main) {
                                exitSelection(); refreshParent(); reload()
                            }
                        }
                    }
                    YyTextAction(if (folder == "trash") "彻底删除" else "删除", Danger) {
                        if (folder == "trash") showPurgeSelected = true else deleteIds(selected, false)
                    }
                    YyTextAction("取消", CreamDim) { exitSelection() }
                }
            }
        }
        // 回收站多选「彻底删除」确认：误触一次就是多封不可恢复
        if (showPurgeSelected) {
            AlertDialog(onDismissRequest = { showPurgeSelected = false },
                title = { Text("彻底删除 ${selected.size} 封邮件") },
                text = { Text("这些邮件会被永久删除，不可恢复。确定吗？") },
                confirmButton = {
                    TextButton(onClick = {
                        showPurgeSelected = false
                        deleteIds(selected, true)
                    }) { Text("彻底删除") }
                },
                dismissButton = { TextButton(onClick = { showPurgeSelected = false }) { Text("取消") } })
        }
        // 清空回收站确认
        if (showClearTrash) {
            AlertDialog(onDismissRequest = { showClearTrash = false },
                title = { Text("清空回收站") },
                text = { Text("将彻底删除回收站里的全部邮件，不可恢复。确定吗？") },
                confirmButton = {
                    TextButton(onClick = {
                        showClearTrash = false
                        scope.launch {
                            // 清空回收站：先删本机（立刻见效、有进度），再按快照删服务器原件。
                            // 以前是「先连服务器删几百封、再清本机」，全过程没有进度，
                            // 用户看到的就是点了没反应（BUG-71）
                            val snapshot = kotlinx.coroutines.withContext(Dispatchers.IO) {
                                runCatching { db.messages().trashAll() }.getOrDefault(emptyList())
                            }
                            if (snapshot.isEmpty()) {
                                android.widget.Toast.makeText(ctx, "回收站已经是空的", android.widget.Toast.LENGTH_SHORT).show()
                                return@launch
                            }
                            delForever = true
                            delTotal = snapshot.size
                            delDone = 0
                            delStage = 1
                            var localOk = false
                            try {
                                // 第 1 步：本机回收站立刻清空（附件、标签关联一并清理）
                                localOk = kotlinx.coroutines.withContext(Dispatchers.IO) {
                                    runCatching {
                                        com.rogan.cloudmail.mail.MailService.purgeLocal(ctx, db, snapshot.map { it.id })
                                        db.messages().emptyTrash()
                                        true
                                    }.getOrDefault(false)
                                }
                                delDone = snapshot.size
                                refreshParent(); reload()
                                // 第 2 步：按快照删服务器原件（本机行已删掉，必须用快照里的 uid/Message-ID）
                                delStage = 0
                                val srv = kotlinx.coroutines.withContext(Dispatchers.IO) {
                                    runCatching {
                                        com.rogan.cloudmail.mail.MailService.deleteOnServerForMessages(ctx, db, snapshot)
                                    }.getOrNull()
                                }
                                android.widget.Toast.makeText(
                                    ctx,
                                    when {
                                        !localOk -> "本机清空失败，请稍后再试"
                                        srv == null -> "本机已清空 ${snapshot.size} 封，但服务器删不掉（断网/授权码失效？）"
                                        !srv.ok -> "本机已清空 ${snapshot.size} 封；服务器上删掉 ${srv.deleted}/${srv.total} 封，剩 ${srv.failed} 封还在（可再点一次清空）"
                                        else -> "已清空回收站 ${snapshot.size} 封（含服务器原件 ${srv.deleted} 封）"
                                    },
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                                com.rogan.cloudmail.mail.Badge.refresh(ctx)
                                refreshParent(); reload()
                            } finally {
                                delTotal = 0
                                delDone = 0
                            }
                        }
                    }) { Text("清空") }
                },
                dismissButton = { TextButton(onClick = { showClearTrash = false }) { Text("取消") } })
        }
        // 删除/彻底删除进度：列表里勾选很多封时也能看见「删到第几封」；
        // 删除期间不响应返回，避免删一半退出留下半成品
        if (delTotal > 0) {
            AlertDialog(onDismissRequest = { },
                title = { Text(if (delForever) "正在彻底删除…" else "正在移入回收站…") },
                text = {
                    Column {
                        if (delStage == 0) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Spacer(Modifier.height(10.dp))
                            Text("共 $delTotal 封", fontSize = 13.sp)
                            Spacer(Modifier.height(6.dp))
                            Text("第 1 步：正在服务器上删除原件，完成后会自动按封推进…",
                                fontSize = 11.5.sp, color = CreamDim)
                        } else {
                            LinearProgressIndicator(
                                progress = { if (delTotal <= 0) 0f else delDone.toFloat() / delTotal.toFloat() },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(Modifier.height(10.dp))
                            Text("$delDone / $delTotal 封", fontSize = 13.sp)
                            if (delForever) {
                                Spacer(Modifier.height(6.dp))
                                Text("第 2 步：正在从本机移除…", fontSize = 11.5.sp, color = CreamDim)
                            }
                        }
                    }
                },
                confirmButton = {})
        }
        // 一键回到顶部：列表不在最顶部就显示(不管是因为滚动还是刚来了新邮件)；
        // 点一下平滑滚回顶部。第 0 项永远是最新邮件(默认最新优先排序)，
        // 回顶时即使刚来了新邮件，也回到的是新邮件所在的新顶部
        if (listState.canScrollBackward) {
            SmallFloatingActionButton(
                onClick = { scope.launch { runCatching { listState.animateScrollToItem(0) } } },
                containerColor = InkHigh,
                contentColor = Amber,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 96.dp)
            ) { Icon(Icons.Default.KeyboardArrowUp, "回到顶部") }
        }
    }
}

/* ================== 待发送列表(草稿/定时/失败) ================== */

@Composable
fun OutboxList(nav: NavHostController, refreshParent: () -> Unit) {
    val ctx = LocalContext.current
    val db = AppDatabase.get(ctx)
    var items by remember { mutableStateOf<List<OutboxItem>>(emptyList()) }
    val scope = rememberCoroutineScope()
    val reload = {
        scope.launch { items = db.outbox().all(); refreshParent() }
        Unit
    }
    LaunchedEffect(Unit) { items = db.outbox().all() }
    // 实时轮询(每 1 秒)：SendWorker 改库后这里立即把「正在发送」变成真实结果
    val life = androidx.compose.ui.platform.LocalLifecycleOwner.current
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(1000)
            if (!life.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) continue
            runCatching {
                val n = kotlinx.coroutines.withContext(Dispatchers.IO) { db.outbox().all() }
                if (n != items) items = n
            }
        }
    }
    DisposableEffect(life) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) scope.launch { items = db.outbox().all() }
        }
        life.lifecycle.addObserver(obs)
        onDispose { life.lifecycle.removeObserver(obs) }
    }
    var deleteTarget by remember { mutableStateOf<OutboxItem?>(null) }
    deleteTarget?.let { o ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = InkHigh,
            shape = RoundedCornerShape(22.dp),
            title = { Text("删除这封草稿？", color = Cream) },
            text = { Text("「${o.subject.ifBlank { "(无主题)" }}」将不再保留。", color = CreamDim, fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    scope.launch {
                        // 弹窗打开期间可能刚好开始投递：SENDING 时绝不能删，否则邮件发到一半行没了
                        if (db.outbox().byId(o.id)?.status == "SENDING") { reload(); return@launch }
                        if (o.scheduledAt != null) com.rogan.cloudmail.mail.SendWorker.cancelScheduled(ctx, o.id)
                        // 单封草稿删除也要清附件文件，否则 img_*/file_*/rec_* 永远留在私有目录。
                        // deleteLocalAttachment 内部是 runBlocking 查库 + 文件 IO：必须放 IO 线程（BUG-50）
                        kotlinx.coroutines.withContext(Dispatchers.IO) {
                            runCatching {
                                com.rogan.cloudmail.data.AttInfo.fromJson(o.attachmentsJson).forEach {
                                    com.rogan.cloudmail.mail.MailService.deleteLocalAttachment(ctx, it.path, skipOutbox = o.id)
                                }
                            }
                            db.outbox().delete(o.id)
                        }
                        reload()
                    }
                }) { Text("删除", color = Danger) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("取消", color = CreamDim) } }
        )
    }
    if (items.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            YyEmpty(Icons.Default.Schedule, "没有待发送的草稿", "写邮件时点「更多 → 存草稿」，会留在这里")
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        Text(
            "共 ${items.size} 条 · 草稿 / 定时 / 发送结果",
            fontSize = 11.sp, color = CreamDim, letterSpacing = 0.4.sp,
            modifier = Modifier.padding(start = 20.dp, top = 4.dp, bottom = 6.dp)
        )
        LazyColumn(contentPadding = PaddingValues(bottom = 110.dp)) {
            items(items, key = { it.id }) { o ->
                val acc = remember { mutableStateOf<Account?>(null) }
                LaunchedEffect(o.accountId) { acc.value = db.accounts().byId(o.accountId) }
                YyCard(
                    Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
                        // 正在投递的草稿不响应点击：避免用户点进去再发一次，造成重复投递
                        .clickable(enabled = o.status != "SENDING") { nav.navigate("compose/${o.id}") }
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                o.subject.ifBlank { "(无主题)" }, fontSize = 14.5.sp, color = Cream,
                                fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            when {
                                o.status == "FAILED" -> YyTag("发送失败", fg = Color(0xFFFFB4A4), bg = Color(0x26E07761))
                                o.scheduledAt != null -> YyTag("定时")
                                o.status == "SENDING" -> YyTag("正在发送")
                                o.status == "QUEUED" -> YyTag("等待重试", fg = Color(0xFFFFD9A8), bg = Color(0x26E9A76D))
                                else -> YyTag("草稿", fg = CreamDim, bg = Color(0x1AFFFFFF))
                            }
                            // 正在投递的条目不给删除入口，避免发送到一半把整行删掉
                            if (o.status != "SENDING") {
                                YyIconBtn(Icons.Default.Delete, "删除草稿", tint = CreamDim, size = 34, onClick = { deleteTarget = o })
                            }
                        }
                        if (o.status == "FAILED" && o.error.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text("原因：${o.error}", fontSize = 11.5.sp, color = Danger, lineHeight = 17.sp)
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "收件人：${o.toAddr}", fontSize = 11.5.sp, color = CreamDim,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            when {
                                o.status == "FAILED" -> "点一下改好再发"
                                o.status == "SENDING" -> "正在投递中，稍等片刻…"
                                o.status == "QUEUED" -> "网络异常，正在自动重试，不用管它"
                                o.scheduledAt != null -> "${fmtFull(o.scheduledAt)} 自动寄出，点一下可改"
                                else -> "已存着没发，点一下继续写"
                            },
                            fontSize = 11.5.sp, color = Amber
                        )
                        if (!acc.value?.email.isNullOrBlank()) Text(
                            "发件：${acc.value?.email}", fontSize = 10.5.sp, color = CreamDim
                        )
                    }
                }
            }
        }
    }
}

/* ================== 列表里的单封邮件卡片 ================== */

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MailRow(
    m: MailMessage,
    shownName: String,
    peerAddr: String,
    avatarName: String,
    isSel: Boolean,
    selectionMode: Boolean,
    nowTick: Long,
    important: Set<String>,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onReedit: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(18.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        shape = RoundedCornerShape(18.dp),
        color = if (isSel) Color(0xFF2B2519) else InkRaised,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (isSel) Color(0x66E9A76D) else InkLine)
    ) {
        Row(
            Modifier.padding(
                start = if (selectionMode) 4.dp else 14.dp, end = 14.dp, top = 13.dp, bottom = 13.dp
            ),
            verticalAlignment = Alignment.Top
        ) {
            if (selectionMode) {
                Checkbox(
                    checked = isSel,
                    onCheckedChange = { onClick() },
                    colors = CheckboxDefaults.colors(
                        checkedColor = Amber, uncheckedColor = CreamDim, checkmarkColor = Color(0xFF23150A)
                    )
                )
            } else {
                SenderAvatar(avatarName, peerAddr, 40.dp)
            }
            Column(Modifier.weight(1f).padding(start = if (selectionMode) 0.dp else 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!m.isRead) Box(
                        Modifier.padding(end = 5.dp).size(6.dp).clip(CircleShape).background(Amber)
                    )
                    // 手动置顶的邮件：名字前挂一个琥珀色图钉，扫一眼就知道这封是自己钉上去的，
                    // 而不是「碰巧排在第一条」
                    if (m.pinnedAt > 0) Icon(
                        Icons.Default.PushPin, "已置顶",
                        Modifier.padding(end = 4.dp).size(13.dp), tint = Amber
                    )
                    Text(
                        shownName, fontSize = 14.sp,
                        fontWeight = if (!m.isRead) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (!m.isRead) Cream else Cream.copy(alpha = 0.86f),
                        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        fmtTime(m.date, nowTick), fontSize = 10.5.sp, color = CreamDim,
                        maxLines = 1, softWrap = false,
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    m.subject.ifBlank { "(无主题)" }, fontSize = 14.sp,
                    fontWeight = if (!m.isRead) FontWeight.Medium else FontWeight.Normal,
                    color = if (!m.isRead) Cream else Cream.copy(alpha = 0.9f),
                    maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis
                )
                val mdn = isMdnMail(m)
                val snippetClean = if (mdn) "对方已阅读你发送的邮件 · 点开查看回执详情" else cleanSnippet(m.snippet)
                if (snippetClean.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        snippetClean, fontSize = 11.5.sp, color = CreamDim,
                        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (mdn) YyTag("已读回执", fg = Color(0xFFBFE3CF), bg = Color(0x268FB3A3))
                    if (m.isAd) YyTag("广告", fg = Color(0xFFE9B37D), bg = Color(0x26E9A76D))
                    // 优先邮件类别标签：验证/安全/构建失败/到期/账单/日程/@我/重要
                    // 不同颜色扫一眼就知道轻重缓急；最多显示两个，避免把操作按钮挤掉
                    priorityKinds(m, important).take(2).forEach { k ->
                        val code = if (k == PriorityKind.OTP) OtpDetector.extract(m.subject, m.snippet) else null
                        // 列表里只显示短码：长授权码曾把右侧大小/附件信息挤成竖排，整张卡片被撑高
                        val label = if (code != null) "验证 ${code.take(14)}${if (code.length > 14) "…" else ""}" else k.label
                        YyTag(label, fg = Color(k.fg), bg = Color(k.bg), modifier = Modifier.widthIn(max = 150.dp))
                    }
                    if (isBounceMail(m.fromAddr, m.subject)) YyTag("退信", fg = Color(0xFFFFB4A4), bg = Color(0x26E07761))
                    if (m.pinnedAt > 0) YyTag("置顶", fg = Color(0xFF23150A), bg = Amber)
                    if (m.isStarred) Icon(Icons.Default.Star, null, Modifier.size(13.dp), tint = Amber)
                    if (m.hasAttachments) Icon(
                        Icons.Default.AttachFile, null, Modifier.size(13.dp), tint = CreamDim
                    )
                    if (m.size > 0) Text(
                        fmtSize(m.size), fontSize = 10.sp, color = CreamDim,
                        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis
                    )
                    if (m.folder == "SENT") Text(
                        "→ ${m.toAddr}", fontSize = 10.5.sp, color = CreamDim,
                        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(Modifier.weight(1f))
                    if (m.folder == "SENT" && !selectionMode) Text(
                        "再次编辑", fontSize = 10.5.sp, color = Amber,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onReedit)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }
    }
}
