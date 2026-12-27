package com.rogan.cloudmail.ui

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Message
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.navigation.NavHostController
import com.rogan.cloudmail.data.AppDatabase
import com.rogan.cloudmail.data.SentSms
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/* ======================= 短信（系统短信库） ======================= */

data class SmsRow(
    val id: Long,
    val address: String,
    val body: String,
    val date: Long,
    val type: Int,      // 1=收到 2=发出
    val read: Boolean
)

data class SmsThread(
    val address: String,
    val name: String,
    val photo: String?,
    val lastBody: String,
    val lastDate: Long,
    val unread: Int,
    /** 这个会话最新一条短信的 _ID：点会话进去时用它定位到那一条 */
    val lastId: Long = 0L
)

/**
 * 进出短信页时复用同一份读取结果与滚动位置。
 * 以前每次从会话返回都会重新查一遍系统短信库，界面闪一下「正在读取短信」并且位置回到顶部。
 */
private object SmsCache {
    @Volatile var threads: List<SmsThread> = emptyList()
    @Volatile var threadsAt = 0L
    @Volatile var rows: List<SmsRow> = emptyList()
    @Volatile var rowsAt = 0L
    var index = 0
    var offset = 0
}

private fun hasSmsPermission(ctx: Context): Boolean =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

private fun hasSendSms(ctx: Context): Boolean =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

/** 号码归一化：去掉空格/括号/横线，只留 + 和数字，用于把同一会话的号码合并 */
fun normalizePhone(raw: String): String {
    val sb = StringBuilder()
    raw.forEach { c -> if (c.isDigit() || c == '+') sb.append(c) }
    return sb.toString()
}

/** 号码尾号匹配（+86 与不带前缀的同一个号） */
private fun sameNumber(a: String, b: String): Boolean {
    val x = normalizePhone(a)
    val y = normalizePhone(b)
    if (x.isEmpty() || y.isEmpty()) return false
    if (x == y) return true
    val n = minOf(x.length, y.length)
    return n >= 7 && x.takeLast(n) == y.takeLast(n)
}

private fun readSms(ctx: Context, limit: Int = 2500): List<SmsRow> {
    val out = mutableListOf<SmsRow>()
    runCatching {
        ctx.contentResolver.query(
            Telephony.Sms.CONTENT_URI,
            arrayOf(
                Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY,
                Telephony.Sms.DATE, Telephony.Sms.TYPE, Telephony.Sms.READ
            ),
            null, null, "${Telephony.Sms.DATE} DESC"
        )?.use { c ->
            var n = 0
            while (c.moveToNext() && n < limit) {
                n++
                val body = c.getString(2) ?: continue
                out.add(
                    SmsRow(
                        id = c.getLong(0),
                        address = c.getString(1) ?: "",
                        body = body,
                        date = c.getLong(3),
                        type = c.getInt(4),
                        read = c.getInt(5) == 1
                    )
                )
            }
        }
    }
    return out
}

/** 20 秒内复用上次读取结果，避免每次进会话都整库重查 */
private fun cachedSms(ctx: Context, force: Boolean = false): List<SmsRow> {
    val now = System.currentTimeMillis()
    val c = SmsCache.rows
    if (!force && c.isNotEmpty() && now - SmsCache.rowsAt < 20_000L) return c
    val r = readSms(ctx)
    SmsCache.rows = r
    SmsCache.rowsAt = now
    return r
}

/**
 * 短信库「指纹」：总条数 + 最新一条 _ID（可选只看某个号码）。
 * 轮询只用这个（一条 SQL、不读正文），指纹变了才整库重读，
 * 这样新短信进来能立刻出现在列表里，又不会像以前那样等 20 秒缓存过期。
 */
private fun smsFingerprint(ctx: Context, address: String? = null): String {
    var count = 0
    var maxId = 0L
    runCatching {
        ctx.contentResolver.query(
            Telephony.Sms.CONTENT_URI,
            arrayOf(Telephony.Sms._ID),
            if (address == null) null else "${Telephony.Sms.ADDRESS} = ?",
            if (address == null) null else arrayOf(address),
            "${Telephony.Sms.DATE} DESC"
        )?.use { c ->
            count = c.count
            if (c.moveToFirst()) maxId = c.getLong(0)
        }
    }
    return "$count:$maxId"
}

/** 系统联系人：号码 → 名字 + 头像 */
data class PhoneContact(
    val id: Long,
    val name: String,
    val number: String,
    val photoUri: String?,
    val email: String = "",
    val starred: Boolean = false
)

fun readPhoneContacts(ctx: Context): List<PhoneContact> {
    val out = mutableListOf<PhoneContact>()
    runCatching {
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.PHOTO_URI,
                ContactsContract.CommonDataKinds.Phone.STARRED
            ),
            null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
        )?.use { c ->
            while (c.moveToNext()) {
                out.add(
                    PhoneContact(
                        id = c.getLong(0),
                        name = (c.getString(1) ?: "").ifBlank { "（未命名）" },
                        number = c.getString(2) ?: "",
                        photoUri = c.getString(3),
                        starred = c.getInt(4) == 1
                    )
                )
            }
        }
    }
    return out
}

/** 通讯录索引缓存（60 秒）：头像靠它匹配，避免每条短信都去查一次 ContactsProvider */
@Volatile private var contactIdx: List<PhoneContact> = emptyList()
@Volatile private var contactIdxAt = 0L

private fun cachedContacts(ctx: Context): List<PhoneContact> {
    val now = System.currentTimeMillis()
    if (contactIdx.isNotEmpty() && now - contactIdxAt < 60_000L) return contactIdx
    val list = readPhoneContacts(ctx)
    if (list.isNotEmpty()) { contactIdx = list; contactIdxAt = now }
    return list
}

/**
 * 号码 → (联系人名, 头像地址)。
 * 双路匹配：先用本地通讯录（号码归一化后按尾号 7 位比，能吃掉 +86 / 空格 / 括号差异），
 * 再退回系统 PhoneLookup。以前只走 PhoneLookup，国内 ROM 对 +86 前缀号码常匹配不上，
 * 结果全是首字圆标——系统短信 App 能显示头像，是因为它自己也有号码归一化。
 */
private fun lookupContact(ctx: Context, number: String): Pair<String, String?> {
    if (number.isBlank()) return "" to null
    val target = normalizePhone(number)
    if (target.length >= 7) {
        val hit = cachedContacts(ctx).firstOrNull { c ->
            val n = normalizePhone(c.number)
            n.isNotEmpty() && (n == target ||
                (minOf(n.length, target.length) >= 7 && n.takeLast(7) == target.takeLast(7)))
        }
        if (hit != null && (hit.name.isNotBlank() || hit.photoUri != null)) return hit.name to hit.photoUri
    }
    var name = ""
    var photo: String? = null
    runCatching {
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        ctx.contentResolver.query(
            uri,
            arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME, ContactsContract.PhoneLookup.PHOTO_URI),
            null, null, null
        )?.use { c ->
            if (c.moveToFirst()) {
                name = c.getString(0) ?: ""
                photo = c.getString(1)
            }
        }
    }
    return name to photo
}

/* ---------- 本机记下的「短信已读」 ----------
 * 非默认短信应用没有 WRITE_SMS，往系统短信库写「已读」会被系统直接拒绝。
 * 那至少在本 App 里：打开过的会话，返回列表时不该再显示未读数，
 * 也不该过 20 秒缓存失效后又变回未读。这里记一份本地标记（保留 7 天）。 */
private const val SMS_READ_PREF = "sms_local_read"

private fun localReadKeys(): Set<String> {
    val now = System.currentTimeMillis()
    return com.rogan.cloudmail.data.Prefs.uiString(SMS_READ_PREF, "")
        .split(',').mapNotNull { e ->
            val k = e.substringBeforeLast(':')
            val t = e.substringAfterLast(':', "0").toLongOrNull() ?: 0L
            if (k.isBlank() || now - t > 7L * 24 * 3600 * 1000) null else k
        }.toSet()
}

private fun markLocalRead(address: String) {
    val key = normalizePhone(address)
    if (key.isBlank()) return
    val now = System.currentTimeMillis()
    val kept = com.rogan.cloudmail.data.Prefs.uiString(SMS_READ_PREF, "")
        .split(',').filter { it.isNotBlank() && !it.startsWith("$key:") }.takeLast(300)
    com.rogan.cloudmail.data.Prefs.setUiString(SMS_READ_PREF, (kept + "$key:$now").joinToString(","))
}

private fun timeLabel(date: Long): String {
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = date }
    val sameDay = now.get(Calendar.YEAR) == then.get(Calendar.YEAR) &&
        now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)
    return when {
        sameDay -> SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(date))
        now.get(Calendar.YEAR) == then.get(Calendar.YEAR) ->
            SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(date))
        else -> SimpleDateFormat("yyyy年M月d日", Locale.CHINA).format(Date(date))
    }
}

/** 短信会话列表 */
@Composable
fun SmsListScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(hasSmsPermission(ctx)) }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted = hasSmsPermission(ctx) }
    var threads by remember { mutableStateOf(SmsCache.threads) }
    var loading by remember { mutableStateOf(SmsCache.threads.isEmpty()) }
    var query by remember { mutableStateOf("") }
    var reload by remember { mutableStateOf(0) }
    var writing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val state = rememberLazyListState(
        initialFirstVisibleItemIndex = SmsCache.index,
        initialFirstVisibleItemScrollOffset = SmsCache.offset
    )

    // 离开页面时记住列表位置，回来接着显示原来那一屏
    DisposableEffect(Unit) {
        onDispose {
            SmsCache.index = state.firstVisibleItemIndex
            SmsCache.offset = state.firstVisibleItemScrollOffset
        }
    }

    // 常驻轻量轮询：外部（系统短信 App / 来新短信）一动，列表马上跟着变
    LaunchedEffect(granted) {
        if (!granted) return@LaunchedEffect
        var last = withContext(Dispatchers.IO) { smsFingerprint(ctx) }
        while (true) {
            kotlinx.coroutines.delay(1500)
            val cur = withContext(Dispatchers.IO) { smsFingerprint(ctx) }
            if (cur != last) { last = cur; reload++ }
        }
    }

    LaunchedEffect(granted, reload) {
        if (!granted) { loading = false; threads = emptyList(); return@LaunchedEffect }
        // 缓存还新鲜：直接显示上次的结果，不再闪「正在读取短信」
        val fresh = System.currentTimeMillis() - SmsCache.threadsAt < 20_000L
        if (reload == 0 && fresh && SmsCache.threads.isNotEmpty()) {
            threads = SmsCache.threads
            loading = false
            return@LaunchedEffect
        }
        loading = threads.isEmpty()
        val rows = withContext(Dispatchers.IO) { cachedSms(ctx, force = reload > 0) }
        val list = withContext(Dispatchers.Default) {
            val map = LinkedHashMap<String, MutableList<SmsRow>>()
            rows.forEach { r ->
                val key = normalizePhone(r.address)
                if (key.isBlank()) return@forEach
                map.getOrPut(key) { mutableListOf() }.add(r)
            }
            val readLocal = localReadKeys()
            map.map { (addr, items) ->
                val last = items.maxByOrNull { it.date }!!
                val (n, p) = lookupContact(ctx, addr)
                SmsThread(
                    address = addr, name = n, photo = p,
                    lastBody = last.body, lastDate = last.date,
                    // 本机已读标记优先：系统库里读不到写回了，但用户确实点进去看过
                    unread = if (normalizePhone(addr) in readLocal) 0
                    else items.count { it.type == Telephony.Sms.MESSAGE_TYPE_INBOX && !it.read },
                    lastId = last.id
                )
            }.sortedByDescending { it.lastDate }
        }
        threads = list
        SmsCache.threads = list
        SmsCache.threadsAt = System.currentTimeMillis()
        loading = false
    }

    val shown = remember(threads, query) {
        if (query.isBlank()) threads else threads.filter { t ->
            t.name.contains(query, true) || t.address.contains(query) || t.lastBody.contains(query, true)
        }
    }

    Scaffold(
        containerColor = Ink,
        topBar = {
            YyTopBar(
                title = "短信", subtitle = "系统短信库 · 与自带短信 App 同一份",
                onBack = { nav.popBackStack() },
                actions = {
                    YyIconBtn(Icons.Default.Create, "新建短信") { writing = true }
                    YyIconBtn(Icons.Default.Send, "已发送") { nav.navigate("smsSent") }
                }
            )
        }
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
        Column(Modifier.fillMaxSize()) {
            if (granted) {
                YySearchField(
                    value = query, onValueChange = { query = it },
                    placeholder = "搜号码、联系人名或短信内容",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }
            when {
                !granted -> Column(
                    Modifier.fillMaxSize().padding(28.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(Icons.Default.Message, null, Modifier.size(46.dp), tint = CreamDim)
                    Spacer(Modifier.height(16.dp))
                    Text("需要短信权限", color = Cream, fontSize = 15.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "授权后这里显示手机里所有短信（收件与已发），可以直接回复、复制、删除，链接用内置浏览器打开。",
                        color = CreamDim, fontSize = 12.sp
                    )
                    Spacer(Modifier.height(18.dp))
                    TextButton(onClick = {
                        permLauncher.launch(
                            arrayOf(
                                Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS,
                                Manifest.permission.READ_CONTACTS
                            )
                        )
                    }) { Text("去授权", color = Amber) }
                }

                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("正在读取短信…", color = CreamDim, fontSize = 12.sp)
                }

                shown.isEmpty() -> YyEmpty(
                    Icons.Default.Message, "还没有短信",
                    if (query.isBlank()) "收到或发出短信后会自动出现在这里" else "没有匹配的会话"
                )

                else -> LazyColumn(
                    state = state,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    items(shown, key = { it.address }) { t ->
                        // 带上这一条最新短信的 id：进去自动滚到它的位置，而不是每次都停在最上面
                        SmsThreadRow(t) {
                            nav.navigate("smsThread/${Uri.encode(t.address)}?focus=${t.lastId}")
                        }
                    }
                }
            }
        }
        // 所有短信列表也能一键回到顶部：往下滑过就出现
        if (state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 0) {
            SmallFloatingActionButton(
                onClick = { scope.launch { runCatching { state.animateScrollToItem(0) } } },
                containerColor = InkHigh, contentColor = Amber,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 18.dp, bottom = 24.dp)
            ) { Icon(Icons.Default.KeyboardArrowUp, "回到顶部") }
        }
        }
    }

    if (writing) {
        NewSmsDialog(
            onDismiss = { writing = false },
            onSent = { addr ->
                writing = false
                SmsCache.threadsAt = 0L   // 让列表下次重新聚一次，新会话立刻出现
                reload++
                nav.navigate("smsThread/${Uri.encode(addr)}")
            }
        )
    }
}

@Composable
private fun SmsThreadRow(t: SmsThread, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp)
            .background(InkRaised, RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AvatarCircle(t.name.ifBlank { t.address }, Modifier.size(38.dp), t.photo)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    t.name.ifBlank { t.address }, color = Cream, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                )
                Text(timeLabel(t.lastDate), color = CreamDim, fontSize = 11.sp)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    t.lastBody.replace('\n', ' '), color = if (t.unread > 0) Cream else CreamDim, fontSize = 12.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                )
                if (t.unread > 0) {
                    Box(
                        Modifier.padding(start = 6.dp).clip(CircleShape).background(Amber)
                            .padding(horizontal = 6.dp, vertical = 1.dp)
                    ) { Text("${t.unread}", color = Ink, fontSize = 10.sp) }
                }
            }
        }
    }
}

/** 短信会话详情：气泡 + 发送 + 长按菜单（复制 / 转发 / 分享 / 删除）+ 链接高亮 */
@Composable
fun SmsThreadScreen(nav: NavHostController, address: String, focus: Long = -1L) {
    val ctx = LocalContext.current
    val db = remember { AppDatabase.get(ctx) }
    var granted by remember { mutableStateOf(hasSmsPermission(ctx)) }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted = hasSmsPermission(ctx) }
    var rows by remember { mutableStateOf<List<SmsRow>>(emptyList()) }
    var local by remember { mutableStateOf<List<SentSms>>(emptyList()) }
    var reload by remember { mutableStateOf(0) }
    var input by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var photo by remember { mutableStateOf<String?>(null) }
    var creatingContact by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun loadName() {
        val (n, p) = lookupContact(ctx, address)
        name = n
        photo = p
    }

    fun load(force: Boolean = false) {
        scope.launch {
            val sys = withContext(Dispatchers.IO) {
                cachedSms(ctx, force).filter { sameNumber(it.address, address) }
            }
            val mine = withContext(Dispatchers.IO) {
                runCatching { db.smsOut().byAddress(address) }.getOrDefault(emptyList())
            }
            rows = sys
            local = mine
            loadName()
            // 立刻把「已读」落到本地标记与内存缓存：返回列表时未读数马上消失，不等下一次读库
            markLocalRead(address)
            runCatching {
                SmsCache.rows = SmsCache.rows.map {
                    if (sameNumber(it.address, address) && it.type == Telephony.Sms.MESSAGE_TYPE_INBOX)
                        it.copy(read = true) else it
                }
                SmsCache.threads = SmsCache.threads.map {
                    if (sameNumber(it.address, address)) it.copy(unread = 0) else it
                }
                SmsCache.threadsAt = System.currentTimeMillis()
            }
            // 打开会话即把收件标为已读（与系统短信 App 一样）；没有写权限时静默失败
            withContext(Dispatchers.IO) {
                sys.filter { it.type == Telephony.Sms.MESSAGE_TYPE_INBOX && !it.read }.forEach { r ->
                    runCatching {
                        ctx.contentResolver.update(
                            ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, r.id),
                            ContentValues().apply { put(Telephony.Sms.READ, 1) }, null, null
                        )
                    }
                }
            }
        }
    }

    LaunchedEffect(granted, reload) { if (granted) load(force = reload > 0) }

    // 这个号码有新短信（或系统里被读/删）时立刻重读这一条会话，不用退出再进
    LaunchedEffect(granted, address) {
        if (!granted) return@LaunchedEffect
        var last = withContext(Dispatchers.IO) { smsFingerprint(ctx, address) }
        while (true) {
            kotlinx.coroutines.delay(1500)
            val cur = withContext(Dispatchers.IO) { smsFingerprint(ctx, address) }
            if (cur != last) { last = cur; reload++ }
        }
    }

    val merged = remember(rows, local) {
        (rows.map { SmsItem(it.id, it.date, it.type == Telephony.Sms.MESSAGE_TYPE_INBOX, it.body, false) } +
            local.map { SmsItem(it.id, it.date, false, it.body, true) }).sortedBy { it.date }
    }
    val listState = rememberLazyListState()

    // 从短信列表点进来时定位到被点的那条：进来先滚到它，不再每次停在这一屏最上面
    var focusedOnce by remember(address) { mutableStateOf(false) }
    LaunchedEffect(merged.size, focus) {
        if (focusedOnce || merged.isEmpty()) return@LaunchedEffect
        if (focus <= 0) { focusedOnce = true; return@LaunchedEffect }
        val idx = merged.indexOfFirst { it.id == focus }
        if (idx >= 0) {
            focusedOnce = true
            kotlinx.coroutines.delay(80)   // 等这一帧布局完成再滚，否则位置会算偏
            runCatching { listState.scrollToItem(idx) }
        }
    }

    Scaffold(
        containerColor = Ink,
        topBar = {
            YyTopBar(
                title = name.ifBlank { address },
                subtitle = if (name.isBlank()) null else address,
                onBack = { nav.popBackStack() },
                actions = {
                    if (name.isBlank()) {
                        // 这个号码还不在通讯录里：直接为它建一个联系人，号码已经填好
                        YyIconBtn(Icons.Default.PersonAdd, "新建联系人") { creatingContact = true }
                    }
                    YyIconBtn(Icons.Default.Call, "打电话") { callNumber(ctx, address) }
                }
            )
        },
        bottomBar = {
            Row(
                Modifier.fillMaxWidth().background(InkSurface).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = input, onValueChange = { input = it },
                    placeholder = { Text("短信内容", color = CreamDim, fontSize = 12.sp) },
                    modifier = Modifier.weight(1f), maxLines = 4
                )
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = {
                    val body = input.trim()
                    if (body.isEmpty()) return@TextButton
                    if (!hasSendSms(ctx)) { permLauncher.launch(arrayOf(Manifest.permission.SEND_SMS)); return@TextButton }
                    val ok = sendSms(ctx, address, body)
                    if (ok) {
                        val now = System.currentTimeMillis()
                        input = ""
                        scope.launch {
                            runCatching { db.smsOut().insert(SentSms(address = address, body = body, date = now)) }
                            reload++
                        }
                    } else {
                        Toast.makeText(ctx, "发送失败：检查短信权限或运营商状态", Toast.LENGTH_LONG).show()
                    }
                }) { Text("发送", color = Amber) }
            }
        }
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
        Column(Modifier.fillMaxSize()) {
            if (!granted) {
                Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("需要短信权限才能看这条会话", color = Cream, fontSize = 14.sp)
                    Spacer(Modifier.height(12.dp))
                    TextButton(onClick = {
                        permLauncher.launch(
                            arrayOf(
                                Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS,
                                Manifest.permission.READ_CONTACTS
                            )
                        )
                    }) { Text("去授权", color = Amber) }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    items(merged.size) { idx -> SmsBubble(merged[idx], nav) { reload++ } }
                }
                Text(
                    "长按气泡：复制 / 转发 / 分享 / 删除；链接点开用内置浏览器",
                    color = CreamDim, fontSize = 10.sp,
                    modifier = Modifier.padding(start = 14.dp, bottom = 4.dp)
                )
            }
        }
        // 一键回到顶部：只要这屏有内容就显示（以前挂在 canScrollBackward 上，
        // 消息不满一屏或停在最上面时按钮根本不出现，看起来像没做）
        if (merged.isNotEmpty()) {
            SmallFloatingActionButton(
                onClick = { scope.launch { runCatching { listState.animateScrollToItem(0) } } },
                containerColor = InkHigh, contentColor = Amber,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 18.dp, bottom = 88.dp)
            ) { Icon(Icons.Default.KeyboardArrowUp, "回到顶部") }
        }
        }
    }

    if (creatingContact) {
        var cName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { creatingContact = false },
            containerColor = InkSurface,
            title = { Text("为 $address 新建联系人", color = Cream, fontSize = 14.sp) },
            text = {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AvatarCircle(name.ifBlank { address }, Modifier.size(42.dp), photo)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text("号码：$address", color = CreamDim, fontSize = 12.sp)
                            Text("姓名可以留空", color = CreamDim, fontSize = 10.sp)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = cName, onValueChange = { cName = it },
                        label = { Text("姓名") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val err = createPhoneContact(ctx, cName.trim(), address)
                    if (err.isNotBlank()) {
                        Toast.makeText(ctx, err, Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(ctx, "已加入通讯录", Toast.LENGTH_SHORT).show()
                        creatingContact = false
                        loadName()
                        reload++
                    }
                }) { Text("保存", color = Amber) }
            },
            dismissButton = { TextButton(onClick = { creatingContact = false }) { Text("取消", color = CreamDim) } }
        )
    }
}

data class SmsItem(val id: Long, val date: Long, val incoming: Boolean, val body: String, val local: Boolean)

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun SmsBubble(item: SmsItem, nav: NavHostController, onChanged: () -> Unit) {
    val ctx = LocalContext.current
    val db = remember { AppDatabase.get(ctx) }
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var forwarding by remember { mutableStateOf(false) }

    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        horizontalArrangement = if (item.incoming) Arrangement.Start else Arrangement.End
    ) {
        Column(horizontalAlignment = if (item.incoming) Alignment.Start else Alignment.End) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (item.incoming) InkRaised else AmberWash)
                    .longPress { menu = true }
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                LinkText(item.body) { url -> nav.navigate("browser/${Uri.encode(url)}") }
            }
            Text(timeLabel(item.date), color = CreamDim, fontSize = 10.sp, modifier = Modifier.padding(top = 2.dp))
        }
    }

    if (menu) {
        AlertDialog(
            onDismissRequest = { menu = false },
            containerColor = InkSurface,
            title = { Text("短信操作", color = Cream) },
            text = { Text(item.body, color = CreamDim, fontSize = 12.sp, maxLines = 8, overflow = TextOverflow.Ellipsis) },
            confirmButton = {
                // 一行放不下就换行，不把按钮挤成竖排
                androidx.compose.foundation.layout.FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = {
                        menu = false
                        copyToClipboard(ctx, item.body)
                        Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
                    }) { Text("复制", color = Amber) }
                    TextButton(onClick = { menu = false; forwarding = true }) {
                        Text("转发", color = Amber)
                    }
                    TextButton(onClick = {
                        menu = false
                        shareText(ctx, item.body)
                    }) { Text("分享", color = Amber) }
                    TextButton(onClick = { menu = false; confirmDelete = true }) {
                        Text("删除", color = Color(0xFFFF6B6B))
                    }
                }
            },
            dismissButton = { TextButton(onClick = { menu = false }) { Text("关闭", color = CreamDim) } }
        )
    }

    if (forwarding) {
        ForwardDialog(
            body = item.body,
            onDismiss = { forwarding = false },
            onSend = { target ->
                forwarding = false
                val ok = sendSms(ctx, target, item.body)
                if (ok) {
                    val now = System.currentTimeMillis()
                    scope.launch {
                        runCatching { db.smsOut().insert(SentSms(address = target, body = item.body, date = now)) }
                        Toast.makeText(ctx, "已转发给 $target", Toast.LENGTH_SHORT).show()
                        onChanged()
                    }
                } else {
                    Toast.makeText(ctx, "转发失败：检查短信权限或信号", Toast.LENGTH_LONG).show()
                }
            },
            onShare = { forwarding = false; shareText(ctx, item.body) }
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = InkSurface,
            title = { Text("删除这条短信？", color = Cream) },
            text = { Text(item.body, color = CreamDim, fontSize = 12.sp, maxLines = 4, overflow = TextOverflow.Ellipsis) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch {
                        val res = withContext(Dispatchers.IO) {
                            if (item.local) {
                                runCatching { db.smsOut().delete(item.id) }.isSuccess
                            } else {
                                runCatching {
                                    ctx.contentResolver.delete(
                                        ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, item.id), null, null
                                    ) > 0
                                }.getOrDefault(false)
                            }
                        }
                        Toast.makeText(
                            ctx,
                            if (res) "已删除" else "删除失败：系统短信库只允许默认短信应用删除（可在系统设置里把缘由设为默认短信应用）",
                            Toast.LENGTH_LONG
                        ).show()
                        onChanged()
                    }
                }) { Text("删除", color = Color(0xFFFF6B6B)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消", color = CreamDim) } }
        )
    }
}

/** 转发短信：选通讯录里的联系人，或直接手输号码；另外给一个「分享」走系统面板 */
@Composable
private fun ForwardDialog(
    body: String,
    onDismiss: () -> Unit,
    onSend: (String) -> Unit,
    onShare: () -> Unit
) {
    val ctx = LocalContext.current
    var contacts by remember { mutableStateOf<List<PhoneContact>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var manual by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        contacts = withContext(Dispatchers.IO) {
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED)
                readPhoneContacts(ctx).filter { it.number.isNotBlank() }.distinctBy { normalizePhone(it.number) }
            else emptyList()
        }
    }
    val shown = remember(contacts, query) {
        if (query.isBlank()) contacts.take(60)
        else contacts.filter {
            it.name.contains(query, true) || normalizePhone(it.number).contains(normalizePhone(query))
        }.take(60)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = InkSurface,
        title = { Text("转发给谁", color = Cream, fontSize = 15.sp) },
        text = {
            Column(Modifier.height(380.dp)) {
                Text(body, color = CreamDim, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(8.dp))
                YySearchField(value = query, onValueChange = { query = it }, placeholder = "搜联系人姓名或号码")
                Spacer(Modifier.height(6.dp))
                if (shown.isEmpty()) {
                    Text(
                        if (contacts.isEmpty()) "读不到联系人（未授权通讯录），可以直接在下面输号码" else "没有匹配的联系人",
                        color = CreamDim, fontSize = 11.sp, modifier = Modifier.padding(vertical = 10.dp)
                    )
                } else {
                    LazyColumn(Modifier.weight(1f)) {
                        items(shown, key = { "${it.id}-${it.number}" }) { c ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable { onSend(normalizePhone(c.number)) }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AvatarCircle(c.name, Modifier.size(32.dp), c.photoUri)
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text(c.name, color = Cream, fontSize = 13.sp, maxLines = 1)
                                    Text(c.number, color = CreamDim, fontSize = 11.sp, maxLines = 1)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = manual, onValueChange = { manual = it },
                        label = { Text("手动输入号码", fontSize = 11.sp) },
                        singleLine = true, modifier = Modifier.weight(1f),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone)
                    )
                    Spacer(Modifier.width(6.dp))
                    TextButton(
                        onClick = {
                            val n = normalizePhone(manual)
                            if (n.isNotBlank()) onSend(n)
                        },
                        enabled = normalizePhone(manual).isNotBlank()
                    ) { Text("发送", color = Amber) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onShare) { Text("改为分享到其它应用", color = Amber, fontSize = 12.sp) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消", color = CreamDim) } }
    )
}

private fun shareText(ctx: Context, body: String) {
    runCatching {
        val i = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(android.content.Intent.EXTRA_TEXT, body)
        }
        ctx.startActivity(
            android.content.Intent.createChooser(i, "分享短信").addFlags(
                android.content.Intent.FLAG_ACTIVITY_NEW_TASK
            )
        )
    }
}

/**
 * 短信里的链接高亮。
 * 以前只认带 http/https 的完整地址，像「点击 src.cn/NeIByL 去APP」这种裸域名一点反应都没有，
 * 系统短信 App 是认的。这里同时认裸域名（常见顶级域 + 可选路径），点击时自动补 https://。
 */
private val SMS_URL_REGEX = Regex(
    "(?i)(" +
        "(?:https?://|www\\.)[^\\s\\u4e00-\\u9fa5<>\\u3000，。！？、；：\"'（）]+" + "|" +
        "(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\\.)+" +
        "(?:com|cn|net|org|io|me|cc|tv|top|xyz|info|app|dev|link|site|online|shop|vip|club|pro|biz|edu|gov|so|co|hk|tw|us|uk|jp|kr|sg|my)" +
        "(?:\\.(?:cn|com|hk|tw|jp|kr))?" +
        "(?::\\d+)?" +
        "(?:/[^\\s\\u4e00-\\u9fa5<>\\u3000，。！？、；：\"'（）]*)?" +
        ")"
)

fun linkifyText(body: String): AnnotatedString = buildAnnotatedString {
    append(body)
    SMS_URL_REGEX.findAll(body).forEach { m ->
        // 邮箱地址里的域名不算链接（abc@qq.com 的 qq.com）
        val prev = if (m.range.first > 0) body[m.range.first - 1] else ' '
        if (prev == '@' || prev == '.') return@forEach
        val raw = m.value.trimEnd('.', ',', ';', ')', ']', '。', '，')
        if (raw.length < 4) return@forEach
        val end = m.range.first + raw.length
        addStyle(SpanStyle(color = Amber, textDecoration = TextDecoration.Underline), m.range.first, end)
        addStringAnnotation("url", raw, m.range.first, end)
    }
}

private fun urlWithScheme(u: String): String = when {
    u.startsWith("http://", true) || u.startsWith("https://", true) -> u
    u.startsWith("www.", true) -> "https://$u"
    else -> "https://$u"
}

/** 文本里的链接自动高亮，点击用内置浏览器打开 */
@Composable
fun LinkText(body: String, onOpen: (String) -> Unit) {
    val annotated = remember(body) { linkifyText(body) }
    val hasUrl = remember(annotated) { annotated.getStringAnnotations("url", 0, annotated.length).isNotEmpty() }
    if (!hasUrl) {
        Text(body, color = Cream, fontSize = 13.sp)
    } else {
        ClickableText(
            text = annotated,
            style = TextStyle(color = Cream, fontSize = 13.sp),
            onClick = { offset ->
                annotated.getStringAnnotations("url", offset, offset).firstOrNull()?.let {
                    onOpen(urlWithScheme(it.item))
                }
            }
        )
    }
}

fun copyToClipboard(ctx: Context, text: String) {
    runCatching {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("短信", text))
    }
}

/** 发短信：长短信按段发 */
fun sendSms(ctx: Context, address: String, body: String): Boolean = runCatching {
    val sm = if (android.os.Build.VERSION.SDK_INT >= 31)
        ctx.getSystemService(SmsManager::class.java) else SmsManager.getDefault()
    val parts = sm.divideMessage(body)
    if (parts.size > 1) sm.sendMultipartTextMessage(address, null, parts, null, null)
    else sm.sendTextMessage(address, null, body, null, null)
    true
}.getOrDefault(false)

/** 拨号：有 CALL_PHONE 就直接拨，没有就跳系统拨号盘 */
fun callNumber(ctx: Context, number: String) {
    val n = normalizePhone(number)
    if (n.isBlank()) { Toast.makeText(ctx, "没有可拨的号码", Toast.LENGTH_SHORT).show(); return }
    if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
        val intent = android.content.Intent(android.content.Intent.ACTION_CALL, Uri.parse("tel:$n"))
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(intent) }
            .onFailure { Toast.makeText(ctx, "拨号失败：${it.message}", Toast.LENGTH_SHORT).show() }
    } else {
        val intent = android.content.Intent(android.content.Intent.ACTION_DIAL, Uri.parse("tel:$n"))
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(intent) }
    }
}

/** 联系人头像圆：有照片就用照片，没有就用首字。photoBytes 用于「刚选的图还没保存」的即时预览 */
@Composable
fun AvatarCircle(label: String, modifier: Modifier = Modifier, photoUri: String? = null, photoBytes: ByteArray? = null) {
    Box(modifier.clip(CircleShape).background(InkHigh), contentAlignment = Alignment.Center) {
        when {
            photoBytes != null -> coil.compose.AsyncImage(
                model = photoBytes, contentDescription = null,
                modifier = Modifier.fillMaxSize().clip(CircleShape)
            )
            photoUri != null -> coil.compose.AsyncImage(
                model = photoUri, contentDescription = null,
                modifier = Modifier.fillMaxSize().clip(CircleShape)
            )
            else -> Text(
                label.take(1).uppercase().ifBlank { "?" },
                color = Amber, fontSize = 16.sp, fontWeight = FontWeight.Medium
            )
        }
    }
}


/** 新建短信：选联系人（可搜索）或直接手输号码，写完内容就能真发出去 */
@Composable
fun NewSmsDialog(onDismiss: () -> Unit, onSent: (String) -> Unit) {
    val ctx = LocalContext.current
    val db = remember { AppDatabase.get(ctx) }
    val scope = rememberCoroutineScope()
    var contacts by remember { mutableStateOf<List<PhoneContact>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    fun loadContacts() {
        scope.launch {
            contacts = withContext(Dispatchers.IO) {
                if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) ==
                    PackageManager.PERMISSION_GRANTED
                ) readPhoneContacts(ctx).filter { it.number.isNotBlank() }.distinctBy { normalizePhone(it.number) }
                else emptyList()
            }
        }
    }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { loadContacts() }

    LaunchedEffect(Unit) {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) !=
            PackageManager.PERMISSION_GRANTED
        ) permLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS))
        else loadContacts()
    }
    val shown = remember(contacts, query) {
        if (query.isBlank()) contacts.take(50)
        else contacts.filter {
            it.name.contains(query, true) || normalizePhone(it.number).contains(normalizePhone(query))
        }.take(50)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = InkSurface,
        title = { Text("新建短信", color = Cream, fontSize = 15.sp) },
        text = {
            Column(Modifier.height(420.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = target, onValueChange = { target = it },
                        label = { Text("发送给（号码）", fontSize = 11.sp) },
                        singleLine = true, modifier = Modifier.weight(1f),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone)
                    )
                }
                Spacer(Modifier.height(8.dp))
                YySearchField(
                    value = query, onValueChange = { query = it },
                    placeholder = if (contacts.isEmpty()) "读不到联系人，直接在上面输号码" else "搜联系人姓名或号码"
                )
                Spacer(Modifier.height(4.dp))
                LazyColumn(Modifier.weight(1f)) {
                    items(shown, key = { "${it.id}-${it.number}" }) { c ->
                        Row(
                            Modifier.fillMaxWidth().clickable { target = normalizePhone(c.number) }
                                .padding(vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AvatarCircle(c.name, Modifier.size(30.dp), c.photoUri)
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(c.name, color = Cream, fontSize = 13.sp, maxLines = 1)
                                Text(c.number, color = CreamDim, fontSize = 11.sp, maxLines = 1)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = body, onValueChange = { body = it },
                    label = { Text("短信内容", fontSize = 11.sp) },
                    modifier = Modifier.fillMaxWidth(), maxLines = 4
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val addr = normalizePhone(target)
                val text = body.trim()
                if (addr.isBlank() || text.isBlank()) return@TextButton
                if (!hasSendSms(ctx)) {
                    Toast.makeText(ctx, "请先授予发送短信权限", Toast.LENGTH_SHORT).show()
                    return@TextButton
                }
                val ok = sendSms(ctx, addr, text)
                if (!ok) {
                    Toast.makeText(ctx, "发送失败：检查短信权限或运营商状态", Toast.LENGTH_LONG).show()
                    return@TextButton
                }
                scope.launch {
                    runCatching {
                        db.smsOut().insert(SentSms(address = addr, body = text, date = System.currentTimeMillis()))
                    }
                    Toast.makeText(ctx, "已发出", Toast.LENGTH_SHORT).show()
                    SmsCache.rowsAt = 0L
                    onSent(addr)
                }
            }) { Text("发送", color = Amber) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消", color = CreamDim) } }
    )
}

/** 已发送：本机发出的短信（系统已发 + 缘由自己发出并记录的），点进去看对方回了没有 */
private data class SentRow(val address: String, val body: String, val date: Long, val local: Boolean)

@Composable
fun SmsSentScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val db = remember { AppDatabase.get(ctx) }
    var granted by remember { mutableStateOf(hasSmsPermission(ctx)) }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted = hasSmsPermission(ctx) }
    var rows by remember { mutableStateOf<List<SentRow>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(granted) {
        if (!granted) { loading = false; rows = emptyList(); return@LaunchedEffect }
        loading = true
        val sys = withContext(Dispatchers.IO) { cachedSms(ctx) }
            .filter { it.type == Telephony.Sms.MESSAGE_TYPE_SENT }
            .map { SentRow(it.address, it.body, it.date, false) }
        val mine = withContext(Dispatchers.IO) {
            runCatching { db.smsOut().all() }.getOrDefault(emptyList())
        }.map { SentRow(it.address, it.body, it.date, true) }
        rows = (sys + mine).sortedByDescending { it.date }
        loading = false
    }

    val shown = remember(rows, query) {
        if (query.isBlank()) rows else rows.filter {
            it.body.contains(query, true) || it.address.contains(query)
        }
    }

    Scaffold(
        containerColor = Ink,
        topBar = {
            YyTopBar(
                title = "已发送", subtitle = "本机发出的短信，点开看对方有没有回",
                onBack = { nav.popBackStack() }
            )
        }
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            if (!granted) {
                Column(
                    Modifier.fillMaxSize().padding(28.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("需要短信权限才能列出已发送", color = Cream, fontSize = 14.sp)
                    Spacer(Modifier.height(12.dp))
                    TextButton(onClick = {
                        permLauncher.launch(
                            arrayOf(
                                Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS,
                                Manifest.permission.READ_CONTACTS
                            )
                        )
                    }) { Text("去授权", color = Amber) }
                }
                return@Column
            }
            YySearchField(
                value = query, onValueChange = { query = it },
                placeholder = "搜号码或已发送内容",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
            when {
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("正在读取…", color = CreamDim, fontSize = 12.sp)
                }
                shown.isEmpty() -> YyEmpty(
                    Icons.Default.Send, "还没有已发送的短信",
                    "在短信页点右上角「新建短信」或直接回复，都会记在这里"
                )
                else -> LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)) {
                    items(shown.size) { idx ->
                        val r = shown[idx]
                        val (nm, ph) = remember(r.address) { lookupContact(ctx, r.address) }
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp)
                                .background(InkRaised, RoundedCornerShape(12.dp))
                                .clickable { nav.navigate("smsThread/${Uri.encode(r.address)}") }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AvatarCircle(nm.ifBlank { r.address }, Modifier.size(32.dp), ph)
                            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                Text(
                                    nm.ifBlank { r.address }, color = Cream, fontSize = 13.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    r.body.replace('\n', ' '), color = CreamDim, fontSize = 11.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                timeLabel(r.date) + if (r.local) "＊" else "",
                                color = CreamDim, fontSize = 10.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 气泡长按：单击不做事，长按弹菜单 */
/** 气泡长按：单击不做事，长按弹菜单 */

private fun Modifier.longPress(onLong: () -> Unit): Modifier = this.then(
    Modifier.pointerInput(Unit) { detectTapGestures(onLongPress = { onLong() }) }
)
