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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Message
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.input.pointer.pointerInput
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
    val lastBody: String,
    val lastDate: Long,
    val unread: Int
)

private fun hasSmsPermission(ctx: Context): Boolean =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

private fun hasSendSms(ctx: Context): Boolean =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

/** 号码归一化：去掉空格/括号/横线，只留 + 和数字，用于把同一会话的号码合并 */
fun normalizePhone(raw: String): String {
    val sb = StringBuilder()
    raw.forEach { c ->
        if (c.isDigit() || c == '+') sb.append(c)
    }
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

private fun lookupName(ctx: Context, number: String): String {
    if (number.isBlank()) return ""
    var name = ""
    runCatching {
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        ctx.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) name = c.getString(0) ?: ""
        }
    }
    return name
}

private fun timeLabel(date: Long): String {
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = date }
    val sameDay = now.get(Calendar.YEAR) == then.get(Calendar.YEAR) &&
        now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)
    val f = SimpleDateFormat("HH:mm", Locale.CHINA)
    return when {
        sameDay -> f.format(Date(date))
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
    var threads by remember { mutableStateOf<List<SmsThread>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var query by remember { mutableStateOf("") }
    var reload by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(granted, reload) {
        if (!granted) { loading = false; threads = emptyList(); return@LaunchedEffect }
        loading = true
        threads = withContext(Dispatchers.IO) {
            val rows = readSms(ctx)
            val map = LinkedHashMap<String, MutableList<SmsRow>>()
            rows.forEach { r ->
                val key = normalizePhone(r.address)
                if (key.isBlank()) return@forEach
                map.getOrPut(key) { mutableListOf() }.add(r)
            }
            map.map { (addr, list) ->
                val last = list.maxByOrNull { it.date }!!
                SmsThread(
                    address = addr,
                    name = lookupName(ctx, addr),
                    lastBody = last.body,
                    lastDate = last.date,
                    unread = list.count { it.type == Telephony.Sms.MESSAGE_TYPE_INBOX && !it.read }
                )
            }.sortedByDescending { it.lastDate }
        }
        loading = false
    }

    val shown = remember(threads, query) {
        if (query.isBlank()) threads else threads.filter { t ->
            t.name.contains(query, true) || t.address.contains(query) || t.lastBody.contains(query, true)
        }
    }

    Scaffold(
        containerColor = Ink,
        topBar = { YyTopBar(title = "短信", subtitle = "系统短信库 · 与自带短信 App 同一份", onBack = { nav.popBackStack() }) }
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            if (granted) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    placeholder = { Text("搜号码、联系人名或短信内容", color = CreamDim, fontSize = 12.sp) },
                    leadingIcon = { Icon(Icons.Default.Search, null, tint = CreamDim) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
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
                        permLauncher.launch(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS))
                    }) { Text("去授权", color = Amber) }
                }

                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("正在读取短信…", color = CreamDim, fontSize = 12.sp)
                }

                shown.isEmpty() -> YyEmpty(
                    Icons.Default.Message, "还没有短信",
                    if (query.isBlank()) "收到或发出短信后会自动出现在这里" else "没有匹配的会话"
                )

                else -> LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)) {
                    items(shown, key = { it.address }) { t ->
                        SmsThreadRow(t) { nav.navigate("smsThread/${Uri.encode(t.address)}") }
                    }
                }
            }
        }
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
        AvatarCircle(t.name.ifBlank { t.address }, Modifier.size(38.dp))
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

/** 短信会话详情：气泡 + 发送 + 长按菜单 + 链接高亮 */
@Composable
fun SmsThreadScreen(nav: NavHostController, address: String) {
    val ctx = LocalContext.current
    val db = remember { AppDatabase.get(ctx) }
    var granted by remember { mutableStateOf(hasSmsPermission(ctx)) }
    var canSend by remember { mutableStateOf(hasSendSms(ctx)) }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted = hasSmsPermission(ctx); canSend = hasSendSms(ctx) }
    var rows by remember { mutableStateOf<List<SmsRow>>(emptyList()) }
    var local by remember { mutableStateOf<List<SentSms>>(emptyList()) }
    var reload by remember { mutableStateOf(0) }
    var input by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val name = remember(address) { lookupName(ctx, address) }

    fun load() {
        scope.launch {
            val sys = withContext(Dispatchers.IO) {
                readSms(ctx, 4000).filter { sameNumber(it.address, address) }
            }
            val mine = withContext(Dispatchers.IO) {
                runCatching { db.smsOut().byAddress(address) }.getOrDefault(emptyList())
            }
            rows = sys
            local = mine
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

    LaunchedEffect(granted, reload) { load() }

    // 短信库变化（新短信到达）自动刷新
    DisposableEffect(granted) {
        val obs = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { reload++ }
        }
        runCatching { ctx.contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, obs) }
        onDispose { runCatching { ctx.contentResolver.unregisterContentObserver(obs) } }
    }

    val merged = remember(rows, local) {
        (rows.map { SmsItem(it.id, it.date, it.type == Telephony.Sms.MESSAGE_TYPE_INBOX, it.body, false) } +
            local.map { SmsItem(it.id, it.date, false, it.body, true) }).sortedBy { it.date }
    }

    Scaffold(
        containerColor = Ink,
        topBar = {
            YyTopBar(
                title = name.ifBlank { address },
                subtitle = if (name.isBlank()) null else address,
                onBack = { nav.popBackStack() },
                actions = {
                    YyIconBtn(Icons.Default.Call, "打电话") {
                        callNumber(ctx, address)
                    }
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
        Column(Modifier.fillMaxSize().padding(pad)) {
            if (!granted) {
                Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("需要短信权限才能看这条会话", color = Cream, fontSize = 14.sp)
                    Spacer(Modifier.height(12.dp))
                    TextButton(onClick = {
                        permLauncher.launch(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS))
                    }) { Text("去授权", color = Amber) }
                }
            } else {
                LazyColumn(
                    Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    items(merged.size) { idx ->
                        SmsBubble(merged[idx], nav) { reload++ }
                    }
                }
                Text(
                    "长按气泡：复制 / 删除 / 转发；链接点开用内置浏览器",
                    color = CreamDim, fontSize = 10.sp, modifier = Modifier.padding(start = 14.dp, bottom = 4.dp)
                )
            }
        }
    }
}

data class SmsItem(val id: Long, val date: Long, val incoming: Boolean, val body: String, val local: Boolean)

@Composable
private fun SmsBubble(item: SmsItem, nav: NavHostController, onChanged: () -> Unit) {
    val ctx = LocalContext.current
    val db = remember { AppDatabase.get(ctx) }
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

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
            text = {
                Text(item.body, color = CreamDim, fontSize = 12.sp, maxLines = 8, overflow = TextOverflow.Ellipsis)
            },
            confirmButton = {
                Row {
                    TextButton(onClick = {
                        menu = false
                        copyToClipboard(ctx, item.body)
                        Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
                    }) { Text("复制", color = Amber) }
                    TextButton(onClick = {
                        menu = false
                        runCatching {
                            val i = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(android.content.Intent.EXTRA_TEXT, item.body)
                            }
                            ctx.startActivity(
                                android.content.Intent.createChooser(i, "转发短信").addFlags(
                                    android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                                )
                            )
                        }
                    }) { Text("转发", color = Amber) }
                    TextButton(onClick = { menu = false; confirmDelete = true }) {
                        Text("删除", color = Color(0xFFFF6B6B))
                    }
                }
            },
            dismissButton = { TextButton(onClick = { menu = false }) { Text("关闭", color = CreamDim) } }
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

/** 文本里的 http/https 链接自动高亮，点击回调 */
@Composable
fun LinkText(body: String, onOpen: (String) -> Unit) {
    val urlRegex = remember { Regex("""https?://[^\s\u4e00-\u9fa5]+""") }
    val annotated = remember(body) {
        buildAnnotatedString {
            append(body)
            urlRegex.findAll(body).forEach { m ->
                addStyle(SpanStyle(color = Amber, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline), m.range.first, m.range.last + 1)
                addStringAnnotation("url", m.value, m.range.first, m.range.last + 1)
            }
        }
    }
    val hasUrl = remember(annotated) { annotated.getStringAnnotations("url", 0, annotated.length).isNotEmpty() }
    if (!hasUrl) {
        Text(body, color = Cream, fontSize = 13.sp)
    } else {
        ClickableText(
            text = annotated, style = androidx.compose.ui.text.TextStyle(color = Cream, fontSize = 13.sp),
            onClick = { offset ->
                annotated.getStringAnnotations("url", offset, offset).firstOrNull()?.let { onOpen(it.item) }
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

/** 联系人头像圆：有照片就用照片，没有就用首字 */
@Composable
fun AvatarCircle(label: String, modifier: Modifier = Modifier, photoUri: String? = null) {
    val ctx = LocalContext.current
    Box(
        modifier.clip(CircleShape).background(InkHigh),
        contentAlignment = Alignment.Center
    ) {
        if (photoUri != null) {
            coil.compose.AsyncImage(
                model = photoUri, contentDescription = null,
                modifier = Modifier.fillMaxSize().clip(CircleShape)
            )
        } else {
            Text(
                label.take(1).uppercase().ifBlank { "?" },
                color = Amber, fontSize = 16.sp, fontWeight = FontWeight.Medium
            )
        }
    }
}

/** 气泡长按：单击不做事，长按弹菜单 */
private fun Modifier.longPress(onLong: () -> Unit): Modifier = this.then(
    Modifier.pointerInput(Unit) {
        detectTapGestures(onLongPress = { onLong() })
    }
)
