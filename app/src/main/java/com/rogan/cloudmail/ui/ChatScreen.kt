package com.rogan.cloudmail.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Attachment
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.rogan.cloudmail.data.AppDatabase
import com.rogan.cloudmail.data.MailMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** ===== 聊天模式 =====
 *  把邮件渲染成聊天气泡：底层仍是真实 IMAP/SMTP 邮件(不需要自建服务器)，
 *  只是"另一种看法"——同一批邮件随时可以切回传统邮件界面。
 *  纯新增模块，不改动任何邮件收发/详情/搜索逻辑。 */

data class ChatSession(
    val addr: String,
    val name: String,
    val lastSnippet: String,
    val lastDate: Long,
    val unread: Int,
    val isMine: Boolean   // 最后一条是我发的
)

/** 聊天会话列表：按对方邮箱分组(INBOX→发件人 / SENT→第一个收件人)，
 *  广告邮件不出现在聊天里；头像=联系人备注首字圆标；显示最后一条消息预览+未读数 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ChatListScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val db = AppDatabase.get(ctx)
    val scope = rememberCoroutineScope()
    var sessions by remember { mutableStateOf<List<ChatSession>>(emptyList()) }
    var contacts by remember { mutableStateOf(listOf<com.rogan.cloudmail.data.Contact>()) }
    var tick by remember { mutableStateOf(0) }
    // 会话置顶：存本地偏好（逗号分隔的小写地址），置顶排在列表最前，可随时取消置顶
    var pinsRaw by remember { mutableStateOf(com.rogan.cloudmail.data.Prefs.uiString("chat_pinned", "")) }
    val pinned = remember(pinsRaw) {
        pinsRaw.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
    }
    fun setPinned(addr: String, on: Boolean) {
        val next = if (on) pinned + addr.lowercase() else pinned - addr.lowercase()
        pinsRaw = next.joinToString(",")
        com.rogan.cloudmail.data.Prefs.setUiString("chat_pinned", pinsRaw)
    }
    var sheetFor by remember { mutableStateOf<ChatSession?>(null) }
    // 长按会话 → 为这个邮箱建/改联系人（备注名，聊天列表与会话标题都用它）
    var contactFor by remember { mutableStateOf<ChatSession?>(null) }
    var confirmDeleteConv by remember { mutableStateOf<ChatSession?>(null) }
    val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle

    fun reload() {
        tick++
    }
    // key 用 tick：置顶/已读/删除后立刻重算列表，不必等下一个轮询周期
    LaunchedEffect(tick) {
        while (true) {
            val msgs = withContext(Dispatchers.IO) {
                db.messages().allMail().filter { !it.isAd }
            }
            contacts = withContext(Dispatchers.IO) { db.contacts().all() }
            val map = linkedMapOf<String, MutableList<MailMessage>>()
            for (m in msgs) {
                // 群发要出现在每个收件人的会话里，不能只归第一个；中文逗号/分号/空格也要拆开。
                // 抄送人也建会话；密送不建，避免泄露密送关系。
                val peers = if (m.folder == "SENT")
                    (m.toAddr + "," + m.ccAddr).split(",", ";", "，", "；", " ")
                        .map { it.trim() }.filter { it.contains("@") }.distinctBy { it.lowercase() }
                else listOf(m.fromAddr.trim()).filter { it.isNotBlank() }
                for (peer in peers) {
                    if (peer.isBlank()) continue
                    val list = map.getOrPut(peer.lowercase()) { mutableListOf() }
                    if (list.none { it.id == m.id }) list.add(m)
                }
            }
            sessions = map.mapNotNull { (addr, list) ->
                val last = list.maxByOrNull { it.date } ?: return@mapNotNull null
                // 备注允许留空字符串：elvis 对 "" 不生效，会话标题会变成空白（BUG-34）
                val remark = contacts.firstOrNull { it.email.lowercase() == addr }?.remark?.ifBlank { null }
                ChatSession(
                    addr = addr,
                    name = remark ?: if (last.folder == "SENT") {
                        // 已发送邮件的 fromName 是我自己，拿它当会话名会把每个会话都叫成我的名字
                        addr.substringBefore("@")
                    } else last.fromName.ifBlank { addr },
                    lastSnippet = last.snippet.ifBlank { last.subject.ifBlank { "(无正文)" } },
                    lastDate = last.date,
                    unread = list.count { it.folder == "INBOX" && !it.isRead },
                    isMine = last.folder == "SENT"
                )
            }.sortedWith(
                compareByDescending<ChatSession> { it.addr.lowercase() in pinned }
                    .thenByDescending { it.lastDate }
            )
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
                kotlinx.coroutines.delay(1200) else kotlinx.coroutines.delay(2500) // 1.2 秒轮询本地库：收信推送/发送完成后会话自动刷新
        }
    }

    Scaffold(topBar = {
        YyTopBar(
            title = "聊天",
            subtitle = "把邮件按联系人叠成对话",
            onBack = { nav.safeBack() }
        )
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Text("聊天消息底层仍是真实邮件，对方用 QQ/163 等任何邮箱都能正常收发",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
            if (sessions.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("还没有聊天：收发一封邮件后，这里会按联系人自动生成会话",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                }
                return@Column
            }
            LazyColumn {
                items(sessions, key = { it.addr }) { s ->
                    Row(Modifier.fillMaxWidth().combinedClickable(
                        onClick = { nav.navigate("chat/" + android.net.Uri.encode(s.addr)) },
                        onLongClick = { sheetFor = s }
                    )
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        SenderAvatar(s.name, s.addr, 44.dp)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (s.addr.lowercase() in pinned) {
                                    Text("置顶 ", fontSize = 10.sp, color = Amber)
                                }
                                Text(s.name, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text(fmtChatTime(s.lastDate), fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text((if (s.isMine) "我: " else "") + s.lastSnippet.replace("\n", " "),
                                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (s.unread > 0) {
                            Surface(shape = RoundedCornerShape(10.dp), color = Danger) {
                                Text("${s.unread}", color = Color.White, fontSize = 11.sp,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp))
                            }
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
    // 会话长按菜单：置顶/取消置顶、标为已读、删除会话（删除只移进本机回收站，服务器副本不动）
    sheetFor?.let { s ->
        val isPinned = s.addr.lowercase() in pinned
        ModalBottomSheet(onDismissRequest = { sheetFor = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().padding(bottom = 18.dp)) {
                Text(s.name, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                Text(s.addr, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp))
                TextButton(onClick = {
                    setPinned(s.addr, !isPinned); sheetFor = null
                }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (isPinned) "取消置顶" else "置顶这个会话", fontSize = 15.sp)
                }
                val existed = contacts.firstOrNull { c ->
                    c.email.lowercase() == s.addr.lowercase()
                }
                TextButton(onClick = { contactFor = s; sheetFor = null },
                    modifier = Modifier.fillMaxWidth()) {
                    Text(if (existed != null) "编辑联系人（备注名）" else "添加为联系人", fontSize = 15.sp)
                }
                TextButton(onClick = {
                    val target = s
                    sheetFor = null
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            val list = db.messages().conversation(target.addr,
                                com.rogan.cloudmail.data.likeEscape(target.addr))
                            list.filter { it.folder == "INBOX" && !it.isRead }.forEach { m ->
                                runCatching { db.messages().setRead(m.id, true) }
                                db.accounts().byId(m.accountId)?.let { a ->
                                    runCatching { com.rogan.cloudmail.mail.MailService.markSeenOnServer(a, m.folder, m.uid) }
                                }
                            }
                        }
                        com.rogan.cloudmail.mail.Badge.refresh(ctx)
                        reload()
                    }
                }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (s.unread > 0) "标为已读（${s.unread} 封未读）" else "全部标为已读", fontSize = 15.sp)
                }
                TextButton(onClick = { confirmDeleteConv = s; sheetFor = null },
                    modifier = Modifier.fillMaxWidth()) {
                    Text("删除这个会话", fontSize = 15.sp, color = Danger)
                }
                Text("删除只是把本地这份对话移进「回收站」，服务器上的邮件不受影响，随时能还原。",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            }

    // 联系人编辑：邮箱地址写死（会话就是按它归堆的），只改备注名/手机号
    contactFor?.let { s ->
        val existed = contacts.firstOrNull { c ->
            c.email.lowercase() == s.addr.lowercase()
        }
        var cName by remember(s.addr) { mutableStateOf(existed?.remark ?: "") }
        var cPhone by remember(s.addr) { mutableStateOf(existed?.phone ?: "") }
        AlertDialog(
            onDismissRequest = { contactFor = null },
            title = { Text(if (existed != null) "编辑联系人" else "添加为联系人", fontSize = 15.sp) },
            text = {
                Column {
                    Text(s.addr, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = cName, onValueChange = { cName = it },
                        label = { Text("备注名（显示用）") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = cPhone, onValueChange = { cPhone = it },
                        label = { Text("手机号（可空）") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = s
                    val name = cName.trim()
                    val phone = cPhone.trim()
                    contactFor = null
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            val now = System.currentTimeMillis()
                            val cur = db.contacts().byEmail(target.addr)
                            if (cur != null) db.contacts().update(cur.copy(remark = name, phone = phone))
                            else db.contacts().insert(
                                com.rogan.cloudmail.data.Contact(
                                    email = target.addr, remark = name, phone = phone,
                                    org = "", note = "", isImportant = false,
                                    lastReceivedAt = target.lastDate, createdAt = now
                                )
                            )
                        }
                        reload()
                        android.widget.Toast.makeText(ctx, "已保存", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }) { Text("保存") }
            },
            dismissButton = {
                // 已存在的联系人允许从这里直接删掉（只删本地备注，邮件不动）
                if (existed != null) TextButton(onClick = {
                    val id = existed.id
                    contactFor = null
                    scope.launch {
                        withContext(Dispatchers.IO) { db.contacts().delete(id) }
                        reload()
                        android.widget.Toast.makeText(ctx, "已删除联系人备注", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }) { Text("删除联系人", color = Danger) }
                else TextButton(onClick = { contactFor = null }) { Text("取消") }
            }
        )
    }
        }
    }
    confirmDeleteConv?.let { s ->
        AlertDialog(onDismissRequest = { confirmDeleteConv = null },
            title = { Text("删除会话？") },
            text = { Text("「${s.name}」的本地对话会移进回收站（服务器上的邮件保留）。", fontSize = 14.sp) },
            confirmButton = {
                TextButton(onClick = {
                    val target = s
                    confirmDeleteConv = null
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            val list = db.messages().conversation(target.addr,
                                com.rogan.cloudmail.data.likeEscape(target.addr))
                            if (list.isNotEmpty()) db.messages().moveToTrash(list.map { it.id })
                        }
                        com.rogan.cloudmail.mail.Badge.refresh(ctx)
                        reload()
                    }
                }) { Text("删除", color = Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteConv = null }) { Text("取消") } })
    }
    // tick 仅用于保持 reload 可用性(轮询在 LaunchedEffect 内完成)
    LaunchedEffect(tick) {}
}

/** 与某人的聊天页：对方邮件靠左气泡、我发的靠右气泡；气泡点击看完整邮件详情；
 *  底部输入框直接发消息(底层=真实邮件，主题自动取消息首行，方便对方邮件客户端识别) */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(nav: NavHostController, addr: String) {
    val db = AppDatabase.get(LocalContext.current)
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var msgs by remember { mutableStateOf<List<MailMessage>>(emptyList()) }
    // 本地回显的「我发的」气泡：发送成功到服务器同步回来之间有 3-10 秒空窗，
    // 之前轮询直接 msgs = 数据库列表，刚发的气泡会突然消失，看起来像发送失败
    // 多个在途回显：连发两条时用单槽会被第二条覆盖，第一条气泡凭空消失、失败原因也看不到（BUG-25）
    var echoes by remember(addr) { mutableStateOf<List<MailMessage>>(emptyList()) }
    var echoOutbox by remember(addr) { mutableStateOf<Map<Long, Long>>(emptyMap()) }
    var echoErrors by remember(addr) { mutableStateOf<Map<Long, String>>(emptyMap()) }
    var peerName by remember { mutableStateOf(addr.substringBefore("@")) }
    var myAcc by remember { mutableStateOf<com.rogan.cloudmail.data.Account?>(null) }
    var input by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    // 长按消息菜单：这一条正在操作的消息
    var menuMsg by remember(addr) { mutableStateOf<MailMessage?>(null) }
    // 长按「回复这条」：下面输入框发出去时带上引用
    var replyTo by remember(addr) { mutableStateOf<MailMessage?>(null) }
    var confirmRecallMsg by remember { mutableStateOf<MailMessage?>(null) }
    var recallBusy by remember { mutableStateOf(false) }
    // 输入草稿按会话保存：返回/切后台/切到别的会话再回来，刚才打的字还在（APP 被清理则随进程消失）
    val draftKey = "chat_draft_" + addr.lowercase()
    LaunchedEffect(addr) {
        input = com.rogan.cloudmail.data.Prefs.uiString(draftKey, "")
    }
    val listState = rememberLazyListState()
    val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
    var lastCount by remember(addr) { androidx.compose.runtime.mutableIntStateOf(-1) }

    LaunchedEffect(addr) {
        val c = withContext(Dispatchers.IO) { db.contacts().byEmail(addr) }
        peerName = c?.remark?.ifBlank { null } ?: addr.substringBefore("@")
        // 跟随这段会话真正的账号：之前固定取主邮箱，多账号时会把工作号的消息
        // 用私人号身份发出去（对方看到的发件人全变了）
        myAcc = withContext(Dispatchers.IO) {
            val list = db.messages().conversation(addr, com.rogan.cloudmail.data.likeEscape(addr))
            val accId = list.firstOrNull()?.accountId
            (accId?.let { db.accounts().byId(it) }) ?: db.accounts().getDefault()
        }
        while (true) {
            val list = withContext(Dispatchers.IO) {
                db.messages().conversation(addr, com.rogan.cloudmail.data.likeEscape(addr))
                    .filter { it.folder == "INBOX" || it.folder == "SENT" }
                    .sortedBy { it.date }
            }
            // 一条真实记录只能抹掉一条回显：连发两条同样的「好的」时，
            // 以前第一条落库就把两条气泡一起匹配掉，表现为一次闪烁（BUG-36）
            val claimedReal = mutableSetOf<Long>()
            val kept = echoes.filter { echo ->
                // 发送失败时保留气泡并标出原因，不能 120 秒后无声消失；
                // 成功则等真实 SENT 记录出现后替换。只有既没失败也没成功（队列卡住）才超时清理。
                val real = list.asSequence()
                    .filter {
                        it.folder == "SENT" && it.subject == echo.subject &&
                            it.id !in claimedReal &&
                            kotlin.math.abs(it.date - echo.date) < 300_000L
                    }
                    .minByOrNull { kotlin.math.abs(it.date - echo.date) }
                if (real != null) {
                    claimedReal.add(real.id)
                    echoErrors = echoErrors - echo.id
                    false
                } else {
                    val oid = echoOutbox[echo.id]
                    var err = echoErrors[echo.id]
                    if (oid != null && err == null) {
                        val o = withContext(Dispatchers.IO) { db.outbox().byId(oid) }
                        if (o?.status == "FAILED") err = o.error.ifBlank { "发送失败" }
                        if (err != null) echoErrors = echoErrors + (echo.id to err!!)
                    }
                    err != null || System.currentTimeMillis() - echo.date <= 120_000L
                }
            }
            echoes = kept
            echoOutbox = echoOutbox.filterKeys { id -> kept.any { it.id == id } }
            msgs = (list + kept).sortedBy { it.date }
            // 进入聊天即把对方来信标为已读(和 IM 聊天一致)；
            // 但页面退到后台时绝不能把没看过的信标已读，否则通知和角标都被悄悄清掉
            val resumed = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
            if (resumed && list.any { it.folder == "INBOX" && !it.isRead }) {
                list.filter { it.folder == "INBOX" && !it.isRead }.forEach { m ->
                    runCatching {
                        withContext<Unit>(Dispatchers.IO) {
                            db.messages().setRead(m.id, true)
                            // 聊天的「已读」也要同步到服务器，否则网页端一直显示未读
                            db.accounts().byId(m.accountId)?.let { a ->
                                runCatching {
                                    com.rogan.cloudmail.mail.MailService.markSeenOnServer(a, m.folder, m.uid)
                                }
                            }
                            Unit
                        }
                    }
                }
                com.rogan.cloudmail.mail.Badge.refresh(ctx)
            }
            // 只有真的来了新消息才滚到底：原来每 4 秒无条件滚一次，
            // 用户往上翻记录时会被硬拽回去，还在后台白跑滚动动画
            if (list.size != lastCount) {
                lastCount = list.size
                if (list.isNotEmpty()) runCatching { listState.animateScrollToItem(list.size - 1) }
            }
            // 后台时放慢查库：聊天页留着也不该每秒抢 CPU
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
                kotlinx.coroutines.delay(2000) else kotlinx.coroutines.delay(15000)
        }
    }

    Scaffold(topBar = {
        YyTopBar(
            title = peerName,
            subtitle = "底层是真实邮件，对方用任何邮箱都能收到",
            onBack = { nav.safeBack() }
        )
    }, bottomBar = {
        // 输入栏：发出去的就是一封真实邮件(HTML 正文，换行=换行标签)
        Surface(shadowElevation = 8.dp) {
            Column {
            // 正在回复某条消息：输入框上方显示引用条，可随时取消
            replyTo?.let { q ->
                Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("回复 ${if (q.folder == "SENT") "我的消息" else q.fromName.ifBlank { addr }}：" +
                        cleanSnippet(q.snippet).replace("\n", " ").take(40),
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    TextButton(onClick = { replyTo = null }) { Text("取消", fontSize = 11.sp) }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.Bottom) {
                TextField(value = input, onValueChange = {
                    input = it
                    com.rogan.cloudmail.data.Prefs.setUiString(draftKey, it)
                },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp, max = 120.dp),
                    placeholder = { Text("输入消息，直接发送(底层是真实邮件)", fontSize = 13.sp) },
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 15.sp),
                    maxLines = 4)
                IconButton(onClick = {
                    val text = input.trim()
                    if (text.isEmpty() || sending) return@IconButton
                    sending = true
                    scope.launch(Dispatchers.IO) {
                        try {
                            val acc = myAcc ?: db.accounts().getDefault()
                            if (acc == null) {
                                withContext(Dispatchers.Main) {
                                    android.widget.Toast.makeText(ctx, "还没有可用邮箱账号，请先添加账号",
                                        android.widget.Toast.LENGTH_SHORT).show()
                                }
                                return@launch
                            }
                            val esc = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                            var bodyHtml = "<div style=\"font-family:sans-serif;font-size:15px;white-space:pre-wrap\">" +
                                esc.replace("\n", "<br/>") + "</div>"
                            // 主题取消息首行(截 40 字)：对方邮件客户端里看得懂，不写"(无主题)"
                            var subject = text.lineSequence().firstOrNull { it.isNotBlank() }?.take(40) ?: "聊天消息"
                            // 长按「回复这条」：带上原消息引用，对方一眼知道在回哪封
                            val quoted = replyTo
                            if (quoted != null) {
                                val q = com.rogan.cloudmail.ui.MailSmart.plain(quoted.bodyHtml).take(1200)
                                    .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                                    .replace("\n", "<br/>")
                                subject = if (quoted.subject.isBlank()) subject else
                                    "Re: " + quoted.subject.removePrefix("Re: ").take(80)
                                val who = if (quoted.folder == "SENT") "我" else (quoted.fromName.ifBlank { quoted.fromAddr })
                                bodyHtml += "<div style=\"margin-top:10px;padding-left:10px;border-left:2px solid #bbb;color:#666;font-size:13px\">" +
                                    "在 ${fmtChatTime(quoted.date)}，$who 写道：<br/>" + q + "</div>"
                            }
                            // 记录这次真正发出去的文本：清空输入框前要确认内容没变，
                            // 否则入队等待期间用户新打的字会被静默清掉（BUG-35）
                            val sentText = text
                            val itemId = db.outbox().insert(com.rogan.cloudmail.data.OutboxItem(
                                accountId = acc.id, toAddr = addr, ccAddr = "", bccAddr = "",
                                subject = subject, bodyHtml = bodyHtml, attachmentsJson = "[]",
                                readReceipt = false, cardMode = false, scheduledAt = null,
                                // 聊天里长按「回复这条」发出去的也是回复：通知要说「正在回复/回复成功」，
                                // 以前这里固定留空，只在邮件详情页按回复按钮才生效
                                status = "DRAFT", updatedAt = System.currentTimeMillis(),
                                kind = if (quoted != null) "reply" else ""))
                            com.rogan.cloudmail.mail.SendWorker.sendNow(ctx, itemId)
                            withContext(Dispatchers.Main) {
                                if (input.trim() == sentText) {
                                    input = ""
                                    com.rogan.cloudmail.data.Prefs.setUiString(draftKey, "")
                                }
                                replyTo = null
                                // 立即本地回显一条"我发的"气泡(不等服务器已发送同步)，发完 4 秒内自动被真实记录替换
                                val now = System.currentTimeMillis()
                                val echoMsg = MailMessage(
                                    id = -now, accountId = acc.id, folder = "SENT", uid = "local",
                                    messageId = "", subject = subject, fromAddr = acc.email, fromName = acc.nickname,
                                    toAddr = addr, ccAddr = "", date = now,
                                    bodyHtml = bodyHtml,
                                    snippet = cleanSnippet(bodyHtml, 200),
                                    isRead = true, isStarred = false, isAd = false,
                                    hasAttachments = false, attachmentsJson = "[]", loaded = true)
                                echoes = echoes + echoMsg
                                echoOutbox = echoOutbox + (echoMsg.id to itemId)
                                msgs = msgs + echoMsg
                                runCatching { listState.animateScrollToItem(msgs.size - 1) }
                            }
                        } finally { withContext(Dispatchers.Main) { sending = false } }
                    }
                }, enabled = input.isNotBlank() && !sending) {
                    Icon(Icons.AutoMirrored.Filled.Send, "发送",
                        tint = if (input.isNotBlank()) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            }
        }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Text("与 $addr 的全部往来(共 ${msgs.size} 条) · 点气泡看完整邮件",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
            if (msgs.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("还没有往来消息，在下方输入框发第一条吧",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                }
                return@Column
            }
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(msgs, key = { it.id }) { m ->
                    val mine = m.folder == "SENT"
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                        if (!mine) {
                            SenderAvatar(peerName, addr, 34.dp)
                            Spacer(Modifier.width(8.dp))
                        }
                        Column(if (mine) Modifier.fillMaxWidth(0.82f) else Modifier.weight(1f),
                            horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
                            if (m.subject.isNotBlank() && m.subject != subjectOf(m.snippet))
                                Text(m.subject, fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Surface(shape = RoundedCornerShape(
                                topStart = 14.dp, topEnd = 14.dp,
                                bottomStart = if (mine) 14.dp else 3.dp,
                                bottomEnd = if (mine) 3.dp else 14.dp),
                                color = if (mine) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.combinedClickable(
                                    onClick = { if (m.id > 0) nav.navigate("detail/${m.id}") },
                                    onLongClick = { menuMsg = m }
                                )) {
                                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                    Text(cleanSnippet(m.snippet).replace("\n", "\n"), fontSize = 15.sp,
                                        color = if (mine) Color(0xFF23150A) else MaterialTheme.colorScheme.onSurface)
                                    if (m.hasAttachments) {
                                        Spacer(Modifier.height(2.dp))
                                        Icon(Icons.Default.Attachment, "附件", Modifier.size(14.dp),
                                            tint = if (mine) Color(0xFF23150A).copy(alpha = 0.75f)
                                            else MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                            val stateText = when {
                                m.id < 0 && echoErrors[m.id] != null -> " 发送失败：${echoErrors[m.id]!!.take(36)}"
                                m.id < 0 -> " 发送中…"
                                else -> ""
                            }
                            Text(fmtChatTime(m.date) + stateText,
                                fontSize = 10.sp,
                                color = if (m.id < 0 && echoErrors[m.id] != null) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 2.dp))
                        }
                        if (mine) {
                            Spacer(Modifier.width(8.dp))
                            AvatarOf(myAcc?.nickname?.ifBlank { myAcc?.email?.substringBefore("@") ?: "我" } ?: "我",
                                myAcc?.avatarPath, 34.dp)
                        }
                    }
                }
            }
        }
    }

    // 长按消息：复制 / 回复这条 / 转发 / 删除 / 撤回（只有自己发的能撤回，且是真撤回）
    menuMsg?.let { m ->
        val mine = m.folder == "SENT"
        val isReal = m.id > 0
        ModalBottomSheet(onDismissRequest = { menuMsg = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                Text(cleanSnippet(m.snippet).replace("\n", " ").take(60).ifBlank { "（无内容）" },
                    fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
                Text((if (mine) "我发的 · " else "对方发的 · ") + fmtChatTime(m.date),
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp))
                TextButton(onClick = { menuMsg = null; copyMessage(ctx, m) },
                    modifier = Modifier.fillMaxWidth()) { Text("复制", fontSize = 15.sp) }
                TextButton(onClick = { replyTo = m; menuMsg = null },
                    modifier = Modifier.fillMaxWidth()) { Text("回复这条", fontSize = 15.sp) }
                TextButton(onClick = { menuMsg = null; forwardMessage(nav, m) },
                    modifier = Modifier.fillMaxWidth()) { Text("转发", fontSize = 15.sp) }
                if (isReal) TextButton(onClick = {
                    menuMsg = null
                    val id = m.id
                    // 先在本屏移除这条气泡并给提示，再落库：以前要等 4 秒轮询，
                    // 只有一条消息时点完像「什么都没发生」，返回后会话才消失
                    val wasOnly = msgs.count { it.id > 0 } <= 1
                    msgs = msgs.filterNot { it.id == id }
                    echoes = echoes.filterNot { it.id == id }
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            runCatching { db.messages().moveToTrash(id) }.isSuccess
                        }
                        com.rogan.cloudmail.mail.Badge.refresh(ctx)
                        android.widget.Toast.makeText(
                            ctx,
                            when {
                                !ok -> "删除失败：本地库写入出错，这封邮件还在"
                                wasOnly -> "已删除，这是与 TA 的最后一条消息；会话已从聊天列表移除，要联系可直接在这里发新消息"
                                else -> "已移入回收站（本机），服务器上的邮件不受影响"
                            },
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                }, modifier = Modifier.fillMaxWidth()) {
                    Text("删除这条（本机回收站）", fontSize = 15.sp, color = Danger)
                }
                if (mine) {
                    TextButton(enabled = isReal && m.messageId.isNotBlank() && !recallBusy,
                        onClick = { confirmRecallMsg = m; menuMsg = null },
                        modifier = Modifier.fillMaxWidth()) {
                        Text("撤回这条邮件", fontSize = 15.sp)
                    }
                    if (!isReal || m.messageId.isNotBlank().not())
                        Text("这条还在队列里/没有服务器编号，暂时不能撤回", fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 20.dp))
                } else {
                    Text("对方发来的邮件不能撤回（撤回只能撤回自己发出的）", fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
                }
            }
        }
    }
    confirmRecallMsg?.let { m ->
        AlertDialog(onDismissRequest = { confirmRecallMsg = null },
            title = { Text("撤回这封邮件？") },
            text = {
                Text("会先从服务器删掉原件，再给对方发一封撤回通知。对方已经用别的客户端下载过的话，撤不回来。",
                    fontSize = 14.sp)
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = m
                    confirmRecallMsg = null
                    recallBusy = true
                    // 撤回是几秒级的阻塞网络活：挂页面 scope 时退出页面会被取消，
                    // 「正在撤回」常驻通知永远撤不掉、本地行不移回收站、再点还会重复发撤回通知（BUG-10）
                    kotlinx.coroutines.GlobalScope.launch {
                        try {
                        // 通知里的头像是网络取图（未命中要等 2 秒），不能放在主线程（BUG-15）
                        withContext(Dispatchers.IO) {
                            com.rogan.cloudmail.mail.AppNotify.recalling(ctx, target.subject, target.toAddr)
                        }
                        val r = withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                            runCatching {
                                // 不能回退到默认账号：那会用错邮箱去删原件（必然删不到），
                                // 还以别的账号身份给对方发「已撤回」通知（BUG-24）
                                val acc = db.accounts().byId(target.accountId)
                                if (acc == null) false to "原发件账号已删除，这封邮件没法撤回了"
                                else com.rogan.cloudmail.mail.MailService.recall(
                                    acc, target.messageId, addr, target.subject)
                            }.getOrElse { false to (it.message ?: "撤回失败") }
                        }
                        withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                            com.rogan.cloudmail.mail.MailService.moveLocalToTrash(ctx, db, target.id)
                        }
                        val noticed = r.second.contains("已向收件人发送撤回通知")
                        val ok = r.first && noticed
                        // recallDone 里有 1.2 秒的提醒排队等待与头像取图，必须离开主线程（BUG-15）
                        withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                            com.rogan.cloudmail.mail.AppNotify.recallDone(ctx, target.subject, ok, r.second, target.toAddr)
                        }
                        com.rogan.cloudmail.mail.Badge.refresh(ctx)
                        withContext(Dispatchers.Main) {
                            recallBusy = false
                            android.widget.Toast.makeText(ctx,
                                if (ok) "撤回成功" else "撤回未完全成功：" + r.second.take(40),
                                android.widget.Toast.LENGTH_LONG).show()
                        }
                        } finally {
                            // 任何异常/取消都兜底撤掉「正在撤回」常驻通知
                            runCatching {
                                (ctx.getSystemService(android.content.Context.NOTIFICATION_SERVICE)
                                    as android.app.NotificationManager).cancel(9201)
                            }
                        }
                    }
                }) { Text("撤回", color = Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmRecallMsg = null }) { Text("取消") } })
    }
}

private fun copyMessage(ctx: android.content.Context, m: MailMessage) {
    val text = buildString {
        if (m.subject.isNotBlank()) append("主题：").append(m.subject).append("\n")
        append("时间：").append(fmtChatTime(m.date)).append("\n\n")
        append(com.rogan.cloudmail.ui.MailSmart.plain(m.bodyHtml).ifBlank { cleanSnippet(m.snippet) })
    }
    runCatching {
        val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("邮件内容", text))
        android.widget.Toast.makeText(ctx, "已复制", android.widget.Toast.LENGTH_SHORT).show()
    }
}

/** 转发：带原正文和本机已有附件路径直接进写信页，收件人自己填、可改主题再发 */
private fun forwardMessage(nav: androidx.navigation.NavHostController, m: MailMessage) {
    val body = buildString {
        append(com.rogan.cloudmail.ui.MailSmart.plain(m.bodyHtml).ifBlank { cleanSnippet(m.snippet) })
        append("\n\n---------- 转发的邮件 ----------\n")
        append("发件人：").append(if (m.folder == "SENT") "我" else m.fromName.ifBlank { m.fromAddr }).append("\n")
        append("时间：").append(fmtChatTime(m.date)).append("\n")
        if (m.subject.isNotBlank()) append("主题：").append(m.subject).append("\n")
    }
    val files = com.rogan.cloudmail.data.AttInfo.fromJson(m.attachmentsJson)
        .filter { !it.isInline && it.path.isNotBlank() && java.io.File(it.path).exists() }
        .map { com.rogan.cloudmail.data.SharedFile(it.name, it.path, it.mime, it.name) }
    com.rogan.cloudmail.ui.ComposeSeedBridge.push(com.rogan.cloudmail.data.ComposeSeed(
        subject = ("转发：" + m.subject).take(120), body = body, files = files, kind = "forward"))
    nav.navigate("compose")
}

private fun subjectOf(snippet: String) = snippet.take(40)

private fun dayDiff(a: java.util.Calendar, b: java.util.Calendar): Long {
    fun startOfD(c: java.util.Calendar) = c.clone() as java.util.Calendar
    val x = startOfD(a).apply {
        set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
    }
    val y = startOfD(b).apply {
        set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
    }
    return (x.timeInMillis - y.timeInMillis) / 86_400_000L
}

/** 聊天时间：今天显示 时:分，昨天显示"昨天"，更早显示 月/日 */
fun fmtChatTime(t: Long): String {
    if (t <= 0) return ""
    val cal = java.util.Calendar.getInstance()
    val now = cal.clone() as java.util.Calendar
    cal.timeInMillis = t
    return when {
        now.get(java.util.Calendar.YEAR) == cal.get(java.util.Calendar.YEAR) &&
            now.get(java.util.Calendar.DAY_OF_YEAR) == cal.get(java.util.Calendar.DAY_OF_YEAR) ->
            "%02d:%02d".format(cal.get(java.util.Calendar.HOUR_OF_DAY), cal.get(java.util.Calendar.MINUTE))
        // 用「整日差」比较：直接减 DAY_OF_YEAR 在跨年时会算成 -364（12/31 → 1/1）
        dayDiff(now, cal) == 1L -> "昨天"
        else -> "%d/%d".format(cal.get(java.util.Calendar.MONTH) + 1, cal.get(java.util.Calendar.DAY_OF_MONTH))
    }
}
