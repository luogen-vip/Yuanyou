package com.rogan.cloudmail.ui

import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.navigation.NavHostController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 一条日历事件（系统日历里的，含其它 App 创建的） */
data class CalItem(
    val id: Long,
    val title: String,
    val begin: Long,
    val end: Long,
    val allDay: Boolean,
    val calName: String,
    val location: String,
    val priority: Int
)

private fun hasCalendarPermission(ctx: android.content.Context): Boolean =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED &&
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED

/** 读系统日历里「过去 7 天 ~ 未来 60 天」的所有事件（Instances 表，重复日程也会展开） */
private fun queryCalendar(ctx: android.content.Context): List<CalItem> {
    val now = System.currentTimeMillis()
    val from = now - 7L * 24 * 3600 * 1000
    val to = now + 60L * 24 * 3600 * 1000
    val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
        .appendPath(from.toString()).appendPath(to.toString()).build()
    val proj = arrayOf(
        CalendarContract.Instances.BEGIN,
        CalendarContract.Instances.END,
        CalendarContract.Instances.TITLE,
        CalendarContract.Instances.EVENT_ID,
        CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
        CalendarContract.Instances.ALL_DAY,
        CalendarContract.Instances.EVENT_LOCATION
    )
    val out = mutableListOf<CalItem>()
    runCatching {
        ctx.contentResolver.query(uri, proj, null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { c ->
            while (c.moveToNext()) {
                out.add(
                    CalItem(
                        id = c.getLong(3),
                        title = (c.getString(2) ?: "（无标题）").ifBlank { "（无标题）" },
                        begin = c.getLong(0),
                        end = c.getLong(1),
                        allDay = c.getInt(5) == 1,
                        calName = c.getString(4) ?: "",
                        location = c.getString(6) ?: "",
                        priority = 0
                    )
                )
            }
        }
    }
    return out
}

/** 我们自己的日历账户名：系统日历详情页「账户」那一栏就会显示这个名字 */
private const val OUR_ACCOUNT = "缘由"
private const val OUR_CAL_NAME = "yuanyou"
private const val ALLOWED_REMINDERS = "METHOD_ALERT,METHOD_ALARM,METHOD_DEFAULT"

/** 保证应用有自己的一条本地日历（账户名=缘由）。
 *  这样在系统日历/荣耀日历里，事件详情页「账户」显示「缘由」，而不是混在「我的日历」里。
 *  CalendarProvider 要求以 sync adapter 身份才能建账户级日历，所以带上
 *  CALLER_IS_SYNCADAPTER 参数；个别 ROM 禁止，失败时调用方退回系统已有日历。 */
private fun ensureOurCalendar(ctx: android.content.Context): Long {
    var found = -1L
    runCatching {
        ctx.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.NAME),
            "${CalendarContract.Calendars.ACCOUNT_NAME}=? AND ${CalendarContract.Calendars.ACCOUNT_TYPE}=?",
            arrayOf(OUR_ACCOUNT, CalendarContract.ACCOUNT_TYPE_LOCAL), null
        )?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(1) == OUR_CAL_NAME) { found = c.getLong(0); break }
            }
        }
    }
    if (found > 0) {
        // 老版本建出来的日历没有声明「允许闹钟提醒」，补上（失败不影响使用）
        runCatching {
            val upd = CalendarContract.Calendars.CONTENT_URI.buildUpon()
                .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
                .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, OUR_ACCOUNT)
                .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
                .build()
            ctx.contentResolver.update(
                ContentUris.withAppendedId(upd, found),
                ContentValues().apply { put(CalendarContract.Calendars.ALLOWED_REMINDERS, ALLOWED_REMINDERS) },
                null, null
            )
        }
        return found
    }
    val uri = CalendarContract.Calendars.CONTENT_URI.buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, OUR_ACCOUNT)
        .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
        .build()
    val v = ContentValues().apply {
        put(CalendarContract.Calendars.ACCOUNT_NAME, OUR_ACCOUNT)
        put(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
        put(CalendarContract.Calendars.NAME, OUR_CAL_NAME)
        put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, OUR_ACCOUNT)
        put(CalendarContract.Calendars.CALENDAR_COLOR, 0xFFE9A76D.toInt())
        put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER)
        put(CalendarContract.Calendars.OWNER_ACCOUNT, OUR_ACCOUNT)
        put(CalendarContract.Calendars.VISIBLE, 1)
        put(CalendarContract.Calendars.SYNC_EVENTS, 0)
        put(CalendarContract.Calendars.CALENDAR_TIME_ZONE, TimeZone.getDefault().id)
        // 不声明这一项时，CalendarProvider 只接受普通通知提醒，
        // 写 METHOD_ALARM 会被静默拒绝——「闹钟提醒」开关就等于没开
        put(CalendarContract.Calendars.ALLOWED_REMINDERS, ALLOWED_REMINDERS)
    }
    val created = runCatching { ctx.contentResolver.insert(uri, v) }.getOrNull() ?: return -1L
    return runCatching { ContentUris.parseId(created) }.getOrDefault(-1L)
}

/** 取第一个可写日历（没有就用主日历/本地日历） */
private fun firstWritableCalendar(ctx: android.content.Context): Long {
    var id = -1L
    runCatching {
        val proj = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
            CalendarContract.Calendars.VISIBLE
        )
        val sel = "${CalendarContract.Calendars.VISIBLE}=1 AND " +
            "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL}>=${CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR}"
        ctx.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, proj, sel, null, null)?.use { c ->
            if (c.moveToFirst()) id = c.getLong(0)
        }
    }
    if (id < 0) {
        runCatching {
            ctx.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(CalendarContract.Calendars._ID),
                "${CalendarContract.Calendars.VISIBLE}=1", null, null
            )?.use { c -> if (c.moveToFirst()) id = c.getLong(0) }
        }
    }
    return id
}


/** 插一条提醒；日历不认「闹钟」时退回普通提醒，别让这条提醒整条消失 */
private fun insertReminder(
    ctx: android.content.Context, eventId: Long, minutes: Int, alarm: Boolean
): Boolean {
    fun put(method: Int): Boolean = runCatching {
        ctx.contentResolver.insert(
            CalendarContract.Reminders.CONTENT_URI,
            ContentValues().apply {
                put(CalendarContract.Reminders.EVENT_ID, eventId)
                put(CalendarContract.Reminders.MINUTES, minutes)
                put(CalendarContract.Reminders.METHOD, method)
            }
        )
    }.getOrNull() != null
    val method = if (alarm) CalendarContract.Reminders.METHOD_ALARM else CalendarContract.Reminders.METHOD_ALERT
    if (put(method)) return true
    return method == CalendarContract.Reminders.METHOD_ALARM &&
        put(CalendarContract.Reminders.METHOD_ALERT)
}

/** 在系统日历里新建一条带提醒的事件。
 *  priority：0=普通、9=重要、-1=忽略（忽略就不写优先级、也不插提醒）
 *  alarm=true → 用 METHOD_ALARM（系统日历里的「闹钟提醒」），false → 普通通知提醒
 *  secondMin>=0 → 再插一条第二次提醒 */
fun createCalendarEvent(
    ctx: android.content.Context,
    title: String,
    desc: String,
    startAt: Long,
    durationMin: Int,
    remindMin: Int,
    secondMin: Int,
    priority: Int,
    alarm: Boolean
): String {
    if (title.isBlank()) return "请先写标题"
    var calId = ensureOurCalendar(ctx)
    if (calId < 0) calId = firstWritableCalendar(ctx)
    if (calId < 0) return "系统里没有可写的日历，请先在系统日历里建一个（或检查日历账户）"
    val values = ContentValues().apply {
        put(CalendarContract.Events.CALENDAR_ID, calId)
        put(CalendarContract.Events.TITLE, title)
        if (desc.isNotBlank()) put(CalendarContract.Events.DESCRIPTION, desc)
        put(CalendarContract.Events.DTSTART, startAt)
        put(CalendarContract.Events.DTEND, startAt + durationMin * 60_000L)
        put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
        put(CalendarContract.Events.HAS_ALARM, if (priority < 0) 0 else 1)
    }
    val uri = runCatching { ctx.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values) }
        .getOrNull() ?: return "写入日历失败（权限被拒或日历提供者不可用）"
    val id = runCatching { ContentUris.parseId(uri) }.getOrDefault(-1L)
    if (id <= 0) return "写入日历失败"
    // 优先级：CalendarProvider 没有 priority 列（写它会整条 insert 失败），
    // 改存到 ExtendedProperties 里，由缘由自己读、自己展示；不进标准列也就不会把事件写坏。
    if (priority >= 0) {
        runCatching {
            ctx.contentResolver.insert(
                CalendarContract.ExtendedProperties.CONTENT_URI,
                ContentValues().apply {
                    put(CalendarContract.ExtendedProperties.EVENT_ID, id)
                    put(CalendarContract.ExtendedProperties.NAME, "yuanyou_priority")
                    put(CalendarContract.ExtendedProperties.VALUE, priority.toString())
                }
            )
        }
    }
    if (priority >= 0) {
        listOfNotNull(remindMin.takeIf { it >= 0 }, secondMin.takeIf { it >= 0 }).forEach { minutes ->
            insertReminder(ctx, id, minutes, alarm)
        }
    }
    return ""
}

/** 编辑时用来预填的事件原始内容 */
private data class EventDraft(val title: String, val desc: String, val startAt: Long, val endAt: Long)

private fun readEvent(ctx: android.content.Context, id: Long): EventDraft? {
    var out: EventDraft? = null
    runCatching {
        ctx.contentResolver.query(
            ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id),
            arrayOf(
                CalendarContract.Events.TITLE, CalendarContract.Events.DESCRIPTION,
                CalendarContract.Events.DTSTART, CalendarContract.Events.DTEND
            ), null, null, null
        )?.use { c ->
            if (c.moveToFirst()) {
                val st = c.getLong(2)
                val en = runCatching { c.getLong(3) }.getOrDefault(0L).takeIf { it > 0 } ?: (st + 30 * 60_000L)
                out = EventDraft(c.getString(0) ?: "", c.getString(1) ?: "", st, en)
            }
        }
    }
    return out
}

/** 改一条已有事件：标题/备注/起止/提醒/优先级全部按新值写回系统日历，删掉的旧提醒也一并清掉 */
fun updateCalendarEvent(
    ctx: android.content.Context, id: Long, title: String, desc: String,
    startAt: Long, endAt: Long, remindMin: Int, secondMin: Int, priority: Int, alarm: Boolean
): String {
    if (title.isBlank()) return "请先写标题"
    val values = ContentValues().apply {
        put(CalendarContract.Events.TITLE, title)
        put(CalendarContract.Events.DESCRIPTION, desc)
        put(CalendarContract.Events.DTSTART, startAt)
        put(CalendarContract.Events.DTEND, endAt)
        put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
        put(CalendarContract.Events.HAS_ALARM, if (priority < 0) 0 else 1)
    }
    val n = runCatching {
        ctx.contentResolver.update(
            ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), values, null, null
        )
    }.getOrDefault(0)
    if (n <= 0) return "更新失败（权限被拒或这条日程已不存在）"
    // 旧提醒全部清掉再按新设置重建，避免出现「改完还是老提醒」
    runCatching {
        ctx.contentResolver.delete(
            CalendarContract.Reminders.CONTENT_URI,
            "${CalendarContract.Reminders.EVENT_ID}=?", arrayOf(id.toString())
        )
    }
    if (priority >= 0) {
        listOfNotNull(remindMin.takeIf { it >= 0 }, secondMin.takeIf { it >= 0 }).forEach { minutes ->
            insertReminder(ctx, id, minutes, alarm)
        }
    }
    runCatching {
        ctx.contentResolver.delete(
            CalendarContract.ExtendedProperties.CONTENT_URI,
            "${CalendarContract.ExtendedProperties.EVENT_ID}=? AND ${CalendarContract.ExtendedProperties.NAME}=?",
            arrayOf(id.toString(), "yuanyou_priority")
        )
    }
    if (priority >= 0) runCatching {
        ctx.contentResolver.insert(
            CalendarContract.ExtendedProperties.CONTENT_URI,
            ContentValues().apply {
                put(CalendarContract.ExtendedProperties.EVENT_ID, id)
                put(CalendarContract.ExtendedProperties.NAME, "yuanyou_priority")
                put(CalendarContract.ExtendedProperties.VALUE, priority.toString())
            }
        )
    }
    return ""
}

/** 删一条日程：真删系统日历里的那一行，删完系统日历/其它 App 里一起消失 */
fun deleteCalendarEvent(ctx: android.content.Context, id: Long): String {
    val n = runCatching {
        ctx.contentResolver.delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), null, null)
    }.getOrDefault(0)
    return if (n > 0) "" else "删除失败：系统日历拒绝（权限被拒，或这条日程归其它账户管）"
}

/** 一行选项：放不下自动换行，不会被挤成竖排（3.9.60 截图里「30 分钟」被压成竖字就是这个原因） */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun OptionRow(label: String, options: List<Pair<Int, String>>, selected: Int, onSelect: (Int) -> Unit) {
    androidx.compose.foundation.layout.FlowRow(
        Modifier.fillMaxWidth().padding(vertical = 1.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            label, color = CreamDim, fontSize = 12.sp,
            modifier = Modifier.padding(end = 6.dp, top = 5.dp, bottom = 5.dp)
        )
        options.forEach { (v, t) ->
            Text(
                t, fontSize = 12.sp,
                color = if (selected == v) Amber else CreamDim,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (selected == v) AmberWash else Color.Transparent)
                    .clickable { onSelect(v) }
                    .padding(horizontal = 9.dp, vertical = 5.dp)
            )
        }
    }
}

private fun openInSystemCalendar(ctx: android.content.Context, id: Long, begin: Long, end: Long): Boolean {
    val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id)
    // 带上起止时间：部分厂商日历 App 只认带 extras 的 ACTION_VIEW
    val candidates = listOf(
        Intent(Intent.ACTION_VIEW).setData(uri)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end),
        Intent(Intent.ACTION_VIEW).setData(uri),
        Intent(Intent.ACTION_EDIT).setData(uri)
    )
    candidates.forEach { i ->
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { ctx.startActivity(i) }.isSuccess) return true
    }
    return false
}

private val dayFmt = SimpleDateFormat("M月d日 EEEE", Locale.CHINA)
private val timeFmt = SimpleDateFormat("HH:mm", Locale.CHINA)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun CalendarScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(hasCalendarPermission(ctx)) }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted = hasCalendarPermission(ctx) }

    var items by remember { mutableStateOf<List<CalItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var reload by remember { mutableStateOf(0) }
    var showNew by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<CalItem?>(null) }
    var menuFor by remember { mutableStateOf<CalItem?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(granted, reload) {
        if (!granted) { loading = false; items = emptyList(); return@LaunchedEffect }
        loading = true
        items = withContext(Dispatchers.IO) { queryCalendar(ctx) }
        loading = false
    }

    Scaffold(
        containerColor = Ink,
        topBar = {
            YyTopBar(
                title = "日历提醒",
                subtitle = if (granted) "系统日历里的全部日程，可直接新建" else "需要系统日历权限",
                onBack = { nav.popBackStack() },
                actions = {
                    if (granted) YyIconBtn(Icons.Default.Add, "新建提醒") { showNew = true }
                }
            )
        }
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            when {
                !granted -> Column(
                    Modifier.fillMaxSize().padding(28.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(Icons.Default.DateRange, null, Modifier.size(46.dp), tint = CreamDim)
                    Spacer(Modifier.height(16.dp))
                    Text("需要读取和写入系统日历", color = Cream, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "授权后这里会显示你所有日历里的日程，也能直接新建提醒。",
                        color = CreamDim, fontSize = 12.sp
                    )
                    Spacer(Modifier.height(20.dp))
                    TextButton(onClick = {
                        permLauncher.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
                    }) { Text("去授权", color = Amber) }
                }

                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(30.dp), strokeWidth = 2.5.dp, color = Amber)
                }

                items.isEmpty() -> YyEmpty(
                    Icons.Default.DateRange, "还没有日程",
                    "点右上角 + 新建一条提醒；也可以在系统日历或其它 App 里建，这里会一起显示"
                )

                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
                    var lastDay = ""
                    items.forEach { it0 ->
                        val day = dayFmt.format(Date(it0.begin))
                        if (day != lastDay) {
                            lastDay = day
                            item(key = "d-$day") {
                                Text(
                                    day, color = Amber, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 6.dp)
                                )
                            }
                        }
                        item(key = "e-${it0.id}-${it0.begin}") {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp)
                                    .background(InkRaised, RoundedCornerShape(12.dp))
                                    .combinedClickable(
                                        onClick = {
                                            if (!openInSystemCalendar(ctx, it0.id, it0.begin, it0.end)) {
                                                Toast.makeText(ctx, "没找到能打开日历的应用，长按可在这里编辑或删除", Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        onLongClick = { menuFor = it0 }
                                    )
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.width(56.dp)) {
                                    Text(
                                        if (it0.allDay) "全天" else timeFmt.format(Date(it0.begin)),
                                        color = Cream, fontSize = 13.sp, fontWeight = FontWeight.Medium
                                    )
                                    if (!it0.allDay) Text(
                                        timeFmt.format(Date(it0.end)), color = CreamDim, fontSize = 11.sp
                                    )
                                }
                                Column(Modifier.weight(1f).padding(start = 6.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            it0.title, color = Cream, fontSize = 14.sp,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    val sub = listOfNotNull(
                                        it0.calName.takeIf { it.isNotBlank() },
                                        it0.location.takeIf { it.isNotBlank() }
                                    ).joinToString(" · ")
                                    if (sub.isNotBlank()) Text(
                                        sub, color = CreamDim, fontSize = 11.sp, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 长按日程：编辑 / 删除 / 打开（都在本页完成，改完立刻写回系统日历）
    val menuItem = menuFor
    if (menuItem != null) {
        AlertDialog(
            onDismissRequest = { menuFor = null },
            containerColor = InkSurface,
            title = { Text(menuItem.title, color = Cream, fontSize = 15.sp) },
            text = {
                Column {
                    Text(
                        SimpleDateFormat("yyyy年M月d日 HH:mm", Locale.CHINA).format(Date(menuItem.begin)) +
                            " · " + (menuItem.calName.ifBlank { "未知账户" }),
                        color = CreamDim, fontSize = 12.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    Text("长按的操作会直接改系统日历，改完本页与系统日历一起生效。", color = CreamDim, fontSize = 11.sp)
                }
            },
            confirmButton = {
                androidx.compose.foundation.layout.FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = { menuFor = null; editing = menuItem }) {
                        Text("重新编辑", color = Amber)
                    }
                    TextButton(onClick = {
                        menuFor = null
                        if (!openInSystemCalendar(ctx, menuItem.id, menuItem.begin, menuItem.end)) {
                            Toast.makeText(ctx, "没找到能打开日历的应用", Toast.LENGTH_SHORT).show()
                        }
                    }) { Text("打开", color = CreamDim) }
                    TextButton(onClick = {
                        menuFor = null
                        val err = deleteCalendarEvent(ctx, menuItem.id)
                        if (err.isNotBlank()) Toast.makeText(ctx, err, Toast.LENGTH_LONG).show()
                        else { Toast.makeText(ctx, "已删除（系统日历同步消失）", Toast.LENGTH_SHORT).show(); reload++ }
                    }) { Text("删除", color = Color(0xFFFF6B6B)) }
                }
            },
            dismissButton = { TextButton(onClick = { menuFor = null }) { Text("取消", color = CreamDim) } }
        )
    }

    if (showNew || editing != null) {
        ReminderDialog(
            ctx = ctx,
            initial = editing,
            onDismiss = { showNew = false; editing = null },
            onSaved = { showNew = false; editing = null; reload++ }
        )
    }
}

/**
 * 新建 / 编辑提醒的统一对话框：新建写新事件，编辑改原事件。
 *
 * presetTitle / presetDesc：从邮件详情「设为日历提醒」进来时预填主题与发件人摘要，
 * 用户只需要挑时间。public 是因为邮件详情页也要直接调它。
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ReminderDialog(
    ctx: android.content.Context,
    initial: CalItem?,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
    presetTitle: String = "",
    presetDesc: String = ""
) {
    val isEdit = initial != null
    var title by remember(initial, presetTitle) {
        mutableStateOf(initial?.title?.takeIf { it.isNotBlank() } ?: presetTitle)
    }
    var desc by remember(initial, presetDesc) {
        mutableStateOf(if (initial == null) presetDesc else "")
    }
    val defaultStart = remember(initial) {
        initial?.begin ?: Calendar.getInstance().apply {
            add(Calendar.HOUR_OF_DAY, 1); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
        }.timeInMillis
    }
    var startAt by remember(initial) { mutableStateOf(defaultStart) }
    var duration by remember(initial) {
        mutableStateOf(
            if (initial != null) (((initial.end - initial.begin) / 60_000L).toInt()).coerceAtLeast(5) else 30
        )
    }
    var remind by remember(initial) { mutableStateOf(if (isEdit) -1 else 10) }
    var second by remember(initial) { mutableStateOf(-1) }
    var priority by remember(initial) { mutableStateOf(0) }
    var alarm by remember(initial) { mutableStateOf(false) }

    LaunchedEffect(initial) {
        if (initial != null) {
            desc = withContext(Dispatchers.IO) { readEvent(ctx, initial.id)?.desc.orEmpty() }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = InkSurface,
        title = { Text(if (isEdit) "编辑提醒" else "新建提醒", color = Cream) },
        text = {
            // 内容超过弹窗高度时可以滚动：以前最下面「闹钟提醒」的文字被直接切掉，还滚不动
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = title, onValueChange = { title = it },
                    label = { Text("要提醒什么") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = desc, onValueChange = { desc = it },
                    label = { Text("备注（可空）") }, modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    "时间：" + SimpleDateFormat("yyyy年M月d日 HH:mm", Locale.CHINA).format(Date(startAt)),
                    color = Cream, fontSize = 13.sp,
                    modifier = Modifier.fillMaxWidth().clickable {
                        val c0 = Calendar.getInstance().apply { timeInMillis = startAt }
                        DatePickerDialog(ctx, { _, y, m, d ->
                            c0.set(y, m, d)
                            TimePickerDialog(ctx, { _, hh, mm ->
                                c0.set(Calendar.HOUR_OF_DAY, hh); c0.set(Calendar.MINUTE, mm)
                                startAt = c0.timeInMillis
                            }, c0.get(Calendar.HOUR_OF_DAY), c0.get(Calendar.MINUTE), true).show()
                        }, c0.get(Calendar.YEAR), c0.get(Calendar.MONTH), c0.get(Calendar.DAY_OF_MONTH)).show()
                    }.padding(vertical = 8.dp)
                )
                OptionRow("提醒提前", listOf(0 to "准时", 5 to "5分", 10 to "10分", 30 to "30分", 60 to "1时"), remind) { remind = it }
                OptionRow("时长", listOf(15 to "15分", 30 to "30分", 60 to "60分", 120 to "120分"), duration) { duration = it }
                OptionRow("优先级", listOf(0 to "普通", 9 to "重要", -1 to "忽略"), priority) { priority = it }
                OptionRow("第二次提醒", listOf(-1 to "无", 5 to "5分", 15 to "15分", 30 to "30分"), second) { second = it }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    Text("闹钟提醒", color = CreamDim, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Switch(
                        checked = alarm, onCheckedChange = { alarm = it },
                        colors = SwitchDefaults.colors(checkedThumbColor = Amber, checkedTrackColor = AmberWash)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val err = if (isEdit) {
                    updateCalendarEvent(
                        ctx, initial!!.id, title, desc, startAt, startAt + duration * 60_000L,
                        remind, second, priority, alarm
                    )
                } else {
                    createCalendarEvent(ctx, title, desc, startAt, duration, remind, second, priority, alarm)
                }
                if (err.isNotBlank()) {
                    Toast.makeText(ctx, err, Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(ctx, if (isEdit) "已更新（系统日历同步生效）" else "已写入系统日历", Toast.LENGTH_SHORT).show()
                    onSaved()
                }
            }) { Text(if (isEdit) "保存" else "创建", color = Amber) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消", color = CreamDim) } }
    )
}
