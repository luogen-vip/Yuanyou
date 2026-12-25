package com.rogan.cloudmail.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.rogan.cloudmail.MainActivity
import com.rogan.cloudmail.R
import com.rogan.cloudmail.data.AppDatabase
import com.rogan.cloudmail.data.MailMessage
import com.rogan.cloudmail.mail.OtpDetector
import com.rogan.cloudmail.ui.PriorityKind
import com.rogan.cloudmail.ui.priorityKinds
import com.rogan.cloudmail.ui.priorityScore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 桌面小组件的数据与渲染。
 *
 * 数据只来自本地数据库，不做网络请求；新邮件入库/删除后主动刷新，
 * 组件不依赖用户手动点刷新。验证码/授权码/安全代码等由 OtpDetector 统一提取，
 * 和通知栏「复制验证码」保持同一套识别规则。
 */
object PriorityWidgetStore {
    private const val PREFS = "priority_widget"
    private const val KEY = "items"
    private const val MAX = 12

    data class Item(
        val id: Long,
        val title: String,
        val from: String,
        val account: String,
        val code: String?,
        val label: String,
        val time: Long
    )

    fun read(ctx: Context): List<Item> = runCatching {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]"
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            Item(
                id = o.optLong("id"),
                title = o.optString("title"),
                from = o.optString("from"),
                account = o.optString("account"),
                code = o.optString("code").takeIf { it.isNotBlank() },
                label = o.optString("label", "邮件"),
                time = o.optLong("time")
            )
        }
    }.getOrDefault(emptyList())

    /** note/publish 共用的串行锁，防止整表重写互相覆盖（BUG-43） */
    private val storeLock = Any()

    private fun write(ctx: Context, items: List<Item>) {
        val arr = JSONArray()
        items.take(MAX).forEach { i ->
            arr.put(JSONObject().apply {
                put("id", i.id); put("title", i.title); put("from", i.from)
                put("account", i.account); put("code", i.code ?: ""); put("label", i.label)
                put("time", i.time)
            })
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }

    /** 新邮件通知时调用：把完整正文里识别出的码和标题立即送进组件，不等下一次全量刷新。 */
    fun note(ctx: Context, m: MailMessage, code: String?, account: String = "") {
        if (m.isAd) return
        // 普通已发送不进优先组件；自己发给自己的邮件是收件也是发件，应该显示
        if (m.folder == "SENT" && !isSelfSent(m, account)) return
        val label = priorityKinds(m, importantOf(ctx)).firstOrNull()?.label
            ?: if (code != null) PriorityKind.OTP.label else "新邮件"
        val item = Item(
            id = m.id,
            title = m.subject.ifBlank { "(无主题)" },
            from = m.fromName.ifBlank { m.fromAddr },
            account = account,
            code = code,
            label = label,
            time = m.date
        )
        // note 与 publish 会并发（推送和轮询同步同时到达很常见）：读改写必须串行，
        // 否则后写的旧快照会把刚记进来的验证码条目冲掉（BUG-43）
        synchronized(storeLock) {
            val old = read(ctx).filterNot { it.id == m.id }
            write(ctx, (listOf(item) + old).sortedByDescending { it.time }.take(MAX))
        }
        refreshAll(ctx)
    }

    /** 从本地库重算：优先邮件在前；没有任何优先项时仍显示最新邮件，组件不会空着。 */
    fun publish(ctx: Context) {
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                val db = AppDatabase.get(ctx)
                val accounts = db.accounts().all().associateBy { it.id }
                val important = db.contacts().important().map { it.email.lowercase(Locale.US) }.toSet()
                // 广告邮件不能上桌面组件：note() 明确跳过广告，publish 以前不过滤，
                // 未读少的邮箱里一条新广告就能排到组件第一位（BUG-52）
                val rows = db.messages().allMail()
                    .filterNot { it.isAd }
                    .filterNot { it.folder == "SENT" && !isSelfSent(it, accounts[it.accountId]?.email.orEmpty()) }
                val old = read(ctx).associateBy { it.id }
                val items = rows.map { m ->
                    val existing = old[m.id]
                    val code = OtpDetector.extract(m.subject, m.snippet) ?: existing?.code
                    val kinds = priorityKinds(m, important)
                    Item(
                        id = m.id,
                        title = m.subject.ifBlank { "(无主题)" },
                        from = m.fromName.ifBlank { m.fromAddr },
                        account = accounts[m.accountId]?.email.orEmpty(),
                        code = code,
                        label = kinds.firstOrNull()?.label ?: if (code != null) PriorityKind.OTP.label else "邮件",
                        time = m.date
                    )
                }.sortedWith(
                    compareByDescending<Item> { i ->
                        val m = rows.firstOrNull { it.id == i.id }
                        if (m != null) priorityScore(m, important) else 0
                    }.thenByDescending { it.time }
                ).take(MAX)
                synchronized(storeLock) { write(ctx, items) }
            }
            refreshAll(ctx)
        }
    }

    private fun importantOf(ctx: Context): Set<String> = runCatching {
        val db = AppDatabase.get(ctx)
        kotlinx.coroutines.runBlocking {
            db.contacts().important().map { it.email.lowercase(Locale.US) }.toSet()
        }
    }.getOrDefault(emptySet())

    fun refreshAll(ctx: Context) {
        val mgr = AppWidgetManager.getInstance(ctx)
        listOf(
            PriorityWidgetSmall::class.java,
            PriorityWidgetMedium::class.java,
            PriorityWidgetLarge::class.java
        ).forEach { cls ->
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, cls))
            ids.forEach { id -> runCatching { mgr.updateAppWidget(id, build(ctx, layoutFor(cls), id)) } }
        }
    }

    private fun layoutFor(cls: Class<*>): Int = when (cls) {
        PriorityWidgetSmall::class.java -> R.layout.widget_priority_small
        PriorityWidgetLarge::class.java -> R.layout.widget_priority_large
        else -> R.layout.widget_priority_medium
    }

    fun build(ctx: Context, layout: Int, widgetId: Int): RemoteViews {
        val items = read(ctx)
        val rv = RemoteViews(ctx.packageName, layout)
        // 应用锁开着的时候，桌面小组件也不能把验证码/发件人/主题摆出来：
        // 桌面谁都能看一眼，开着锁却把内容全显示在组件上等于锁了个寂寞（BUG-10）
        if (runCatching { com.rogan.cloudmail.ui.AppLockStore.enabled() }.getOrDefault(false)) {
            rv.setOnClickPendingIntent(R.id.widget_root, pendingOpen(ctx, -1L, widgetId * 10 + 99))
            if (layout == R.layout.widget_priority_small) {
                rv.setTextViewText(R.id.widget_label, "已锁定")
                rv.setTextViewText(R.id.widget_code, "解锁后查看")
                rv.setTextViewText(R.id.widget_from, "缘由邮箱")
            } else {
                rv.setTextViewText(R.id.widget_header, "优先邮件 · 已锁定")
                val rows = if (layout == R.layout.widget_priority_large)
                    intArrayOf(R.id.row1, R.id.row2, R.id.row3, R.id.row4, R.id.row5, R.id.row6)
                else intArrayOf(R.id.row1, R.id.row2, R.id.row3)
                rows.forEach { rv.setViewVisibility(it, android.view.View.GONE) }
            }
            return rv
        }
        val openRoot = pendingOpen(ctx, items.firstOrNull()?.id ?: -1L, widgetId * 10 + 99)
        rv.setOnClickPendingIntent(R.id.widget_root, openRoot)
        when (layout) {
            R.layout.widget_priority_small -> {
                val top = items.firstOrNull()
                // 只有真的提取到码才显示「验证/授权码」；否则会让人以为点一下能复制，
                // 实际却跳去邮件。没有码时明确显示“新邮件 + 主题”，点击进邮件才是正确预期。
                val label = if (top?.code == null && top?.label == PriorityKind.OTP.label) "新邮件" else top?.label ?: "缘由"
                rv.setTextViewText(R.id.widget_label, label)
                rv.setTextViewText(R.id.widget_code, top?.code ?: top?.title?.take(18) ?: "暂无新邮件")
                rv.setTextViewText(R.id.widget_from, top?.let { "${it.from} · ${shortTime(it.time)}" } ?: "收到新邮件会显示在这里")
                if (top?.code != null) rv.setOnClickPendingIntent(R.id.widget_code, pendingCopy(ctx, top.code, widgetId * 10 + 1))
                else rv.setOnClickPendingIntent(R.id.widget_code, openRoot)
            }
            else -> {
                val rowIds = if (layout == R.layout.widget_priority_large)
                    intArrayOf(R.id.row1, R.id.row2, R.id.row3, R.id.row4, R.id.row5, R.id.row6)
                else intArrayOf(R.id.row1, R.id.row2, R.id.row3)
                val titleIds = if (layout == R.layout.widget_priority_large)
                    intArrayOf(R.id.row1_title, R.id.row2_title, R.id.row3_title, R.id.row4_title, R.id.row5_title, R.id.row6_title)
                else intArrayOf(R.id.row1_title, R.id.row2_title, R.id.row3_title)
                val subIds = if (layout == R.layout.widget_priority_large)
                    intArrayOf(R.id.row1_sub, R.id.row2_sub, R.id.row3_sub, R.id.row4_sub, R.id.row5_sub, R.id.row6_sub)
                else intArrayOf(R.id.row1_sub, R.id.row2_sub, R.id.row3_sub)
                val copyIds = if (layout == R.layout.widget_priority_large)
                    intArrayOf(R.id.row1_copy, R.id.row2_copy, R.id.row3_copy, R.id.row4_copy, R.id.row5_copy, R.id.row6_copy)
                else intArrayOf(R.id.row1_copy, R.id.row2_copy, R.id.row3_copy)
                rv.setTextViewText(R.id.widget_header, "优先邮件")
                rowIds.indices.forEach { i ->
                    val item = items.getOrNull(i)
                    if (item == null) {
                        rv.setViewVisibility(rowIds[i], android.view.View.GONE)
                    } else {
                        rv.setViewVisibility(rowIds[i], android.view.View.VISIBLE)
                        rv.setTextViewText(titleIds[i], if (item.code != null) "${item.label} · ${item.code}" else item.title)
                        rv.setTextViewText(subIds[i], "${item.from} · ${item.account.ifBlank { "缘由" }} · ${shortTime(item.time)}")
                        val open = pendingOpen(ctx, item.id, widgetId * 100 + i)
                        rv.setOnClickPendingIntent(rowIds[i], open)
                        if (item.code != null) {
                            rv.setViewVisibility(copyIds[i], android.view.View.VISIBLE)
                            rv.setOnClickPendingIntent(copyIds[i], pendingCopy(ctx, item.code, widgetId * 100 + 50 + i))
                        } else rv.setViewVisibility(copyIds[i], android.view.View.GONE)
                    }
                }
            }
        }
        return rv
    }

    private fun isSelfSent(m: MailMessage, account: String): Boolean {
        if (m.folder != "SENT" || account.isBlank()) return false
        return m.toAddr.split(',', ';', '，', '；').any { it.trim().equals(account, ignoreCase = true) }
    }

    private fun shortTime(t: Long): String = runCatching {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(t))
    }.getOrDefault("")

    private fun pendingOpen(ctx: Context, msgId: Long, req: Int): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (msgId > 0) putExtra("openMessageId", msgId)
        }
        return PendingIntent.getActivity(ctx, req, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun pendingCopy(ctx: Context, code: String, req: Int): PendingIntent {
        val i = Intent(ctx, WidgetActionReceiver::class.java).apply {
            action = WidgetActionReceiver.ACTION_COPY
            putExtra("code", code)
        }
        return PendingIntent.getBroadcast(ctx, req, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}

open class BasePriorityWidget(private val layout: Int) : android.appwidget.AppWidgetProvider() {
    override fun onEnabled(context: Context) {
        // 刚添加到桌面时先算一次，别等用户下一次打开 App 才出内容
        runCatching { PriorityWidgetStore.publish(context) }
    }
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        ids.forEach { id -> runCatching { mgr.updateAppWidget(id, PriorityWidgetStore.build(ctx, layout, id)) } }
    }
    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, newOptions: android.os.Bundle) {
        runCatching { mgr.updateAppWidget(id, PriorityWidgetStore.build(ctx, layout, id)) }
    }
}

class PriorityWidgetSmall : BasePriorityWidget(R.layout.widget_priority_small)
class PriorityWidgetMedium : BasePriorityWidget(R.layout.widget_priority_medium)
class PriorityWidgetLarge : BasePriorityWidget(R.layout.widget_priority_large)

class WidgetActionReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            ACTION_COPY -> {
                val code = intent.getStringExtra("code").orEmpty()
                if (code.isNotBlank()) {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("验证码", code))
                    android.widget.Toast.makeText(ctx, "已复制：$code", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    companion object { const val ACTION_COPY = "com.rogan.cloudmail.WIDGET_COPY_CODE" }
}
