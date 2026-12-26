package com.rogan.cloudmail.ui

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.app.NotificationCompat
import java.io.File
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/**
 * 节日：模板 + 当天彩蛋。
 *
 * 农历节日每年公历日期都不一样，这里内置 2026 / 2027 / 2028 三年的准确日期（2028 数据取自香港天文台/紫金山历表）；
 * 超出范围时按「农历固定」的说明展示，不会乱报“今天就是中秋”。
 */
data class Festival(
    val tag: String,          // spring / midautumn / dragon / newyear / qixi / christmas ...
    val name: String,
    val emoji: String,
    val asset: String?,       // assets/festival/xxx.jpg，为空则用 CSS 渐变 + emoji 设计
    val accent: Long,         // 主色
    val greeting: String,     // 模板标题句
    val wish: String,         // 模板祝福语
    val dates: Map<Int, String>, // 年份 -> MM-dd（农历节日）
    val fixed: String? = null,   // 公历固定节日 MM-dd
) {
    /** 展示用日期文案：今年/明年都给出来 */
    fun dateLabel(year: Int): String {
        if (fixed != null) {
            val (m, d) = fixed.split("-")
            return "每年 ${m.toInt()} 月 ${d.toInt()} 日"
        }
        val thisYear = dates[year]
        return if (thisYear != null) {
            val (m, d) = thisYear.split("-")
            "农历 · $year 年 ${m.toInt()} 月 ${d.toInt()} 日"
        } else "农历节日（公历每年不同）"
    }
}

val Festivals: List<Festival> = listOf(
    Festival("newyear", "元旦", "🎆", "newyear", 0xFF5B8DEF, "新年好，愿你万事顺意",
        "新的一年，愿你所求皆如愿，所行化坦途。", emptyMap(), fixed = "01-01"),
    Festival("spring", "春节", "🧨", "spring", 0xFFE07761, "新春快乐，阖家安康",
        "愿新岁胜旧岁，灯火可亲，人间皆安。", mapOf(2026 to "02-17", 2027 to "02-06", 2028 to "01-26")),
    Festival("lantern", "元宵节", "🏮", null, 0xFFE9A76D, "元宵安康，月圆人团圆",
        "一碗汤圆，一盏花灯，愿日子甜甜蜜蜜。", mapOf(2026 to "03-03", 2027 to "02-20", 2028 to "02-09")),
    Festival("valentine", "情人节", "💐", null, 0xFFE07761, "愿你被爱，也懂得爱",
        "愿有情人终成眷属，愿你的心意都有回应。", emptyMap(), fixed = "02-14"),
    Festival("women", "妇女节", "🌷", null, 0xFFD98BA6, "愿你自在如风，明媚如花",
        "愿你被世界温柔以待，也始终有力量做自己。", emptyMap(), fixed = "03-08"),
    Festival("qingming", "清明节", "🌿", null, 0xFF8FB3A3, "清明时节，思念绵长",
        "慎终追远，珍惜眼前人。", mapOf(2026 to "04-05", 2027 to "04-05", 2028 to "04-04")),
    Festival("labor", "劳动节", "🛠", null, 0xFFE9A76D, "劳动节快乐，辛苦了",
        "愿你的付出都有回响，也别忘了给自己放个假。", emptyMap(), fixed = "05-01"),
    Festival("children", "儿童节", "🎈", null, 0xFF6FB3E0, "儿童节快乐，愿你永远天真",
        "愿我们都能保留一点孩子气，对世界保持好奇。", emptyMap(), fixed = "06-01"),
    Festival("dragon", "端午节", "🐉", "dragon", 0xFF4FA98A, "端午安康，粽香情长",
        "愿你平安顺遂，所念皆安，所行皆坦。", mapOf(2026 to "06-19", 2027 to "06-09", 2028 to "05-28")),
    Festival("qixi", "七夕", "🌌", "qixi", 0xFFB98BD9, "七夕快乐，星河为证",
        "愿你所念之人，恰好在灯火阑珊处等你。", mapOf(2026 to "08-19", 2027 to "08-08", 2028 to "08-26")),
    Festival("midautumn", "中秋节", "🌕", "midautumn", 0xFFE9C46A, "中秋快乐，月圆人团圆",
        "但愿人长久，千里共婵娟。", mapOf(2026 to "09-25", 2027 to "09-15", 2028 to "10-03")),
    Festival("teacher", "教师节", "📚", null, 0xFFB08968, "教师节快乐，师恩难忘",
        "感谢每一盏为我们点亮的灯。", emptyMap(), fixed = "09-10"),
    Festival("national", "国庆节", "🇨🇳", null, 0xFFE07761, "国庆快乐，山河锦绣",
        "愿山河无恙，人间皆安。", emptyMap(), fixed = "10-01"),
    Festival("chongyang", "重阳节", "🍂", null, 0xFFC9824A, "重阳安康，岁岁长安",
        "登高望远，愿家中长辈安康顺遂。", mapOf(2026 to "10-18", 2027 to "10-08", 2028 to "10-26")),
    Festival("christmas", "圣诞节", "🎄", "christmas", 0xFF4FA98A, "圣诞快乐，愿你被温暖包围",
        "愿这个冬天有雪、有灯，也有想你的人。", emptyMap(), fixed = "12-25"),
)

fun festivalByTag(tag: String?): Festival? = Festivals.firstOrNull { it.tag == tag }

/** 今天是什么节日（用于开屏彩蛋与通知） */
fun todayFestival(): Festival? {
    val c = Calendar.getInstance()
    val y = c.get(Calendar.YEAR)
    // 必须固定 Locale.US：阿拉伯语等区域会把 %02d 格式化成阿拉伯数字，
    // "02-14" 变成「٠٢-١٤」，所有节日（含公历固定节日）都永远匹配不上（BUG-53）
    val md = String.format(java.util.Locale.US, "%02d-%02d",
        c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
    return Festivals.firstOrNull { f ->
        (f.fixed != null && f.fixed == md) || f.dates[y] == md
    }
}

/** 节日模板正文（卡片 HTML）：顶部大幅插画 + 祝福语 + 装饰边框，QQ/163/Outlook 都能正常显示 */
fun festivalHtml(f: Festival, cid: String?): String {
    val accent = String.format("#%06X", 0xFFFFFF and f.accent.toInt())
    val img = if (!cid.isNullOrBlank())
        "<img src=\"cid:$cid\" style=\"display:block;width:100%;height:auto;border-radius:14px 14px 0 0\" alt=\"${f.name}\"/>"
    else
        "<div style=\"padding:34px 16px;text-align:center;font-size:52px;background:linear-gradient(135deg,$accent,#1D212B);border-radius:14px 14px 0 0\">${f.emoji}</div>"
    return """
    <div style="max-width:100%;border-radius:16px;overflow:hidden;border:1px solid ${accent}66;background:#FFFDF8;font-family:sans-serif" data-yy-festival="${f.tag}">
      $img
      <div style="padding:18px 18px 6px 18px;text-align:center">
        <div style="font-size:19px;font-weight:700;color:#2B2118;letter-spacing:1px">${f.emoji} ${f.greeting}</div>
        <div style="height:10px"></div>
        <div style="font-size:13.5px;line-height:24px;color:#6B5B4B">${f.wish}</div>
      </div>
      <div style="padding:10px 18px 16px 18px;text-align:center">
        <span style="display:inline-block;padding:3px 12px;border-radius:99px;background:${accent}1A;color:$accent;font-size:11px">缘由 · ${f.name}</span>
      </div>
    </div>
    """.trimIndent()
}

/** 把 assets 里的节日插画复制到 filesDir，作为内嵌图片随邮件发出 */
fun festivalImage(ctx: Context, f: Festival): File? {
    val a = f.asset ?: return null
    return runCatching {
        val dir = File(ctx.filesDir, "att").apply { mkdirs() }
        val out = File(dir, "fest_${f.tag}.jpg")
        if (!out.exists() || out.length() == 0L) {
            ctx.assets.open("festival/$a.jpg").use { ins -> out.outputStream().use { ins.copyTo(it) } }
        }
        out.takeIf { it.exists() && it.length() > 0 }
    }.getOrNull()
}

/** 节日当天通知：每天只提醒一次，点开进 APP 看彩蛋 */
fun notifyFestival(ctx: Context, f: Festival) {
    val key = "fest_notified_${f.tag}_${java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.CHINA).format(java.util.Date())}"
    if (com.rogan.cloudmail.data.Prefs.getBool(key, false)) return
    com.rogan.cloudmail.data.Prefs.setBool(key, true)
    runCatching {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = "cloudmail_festival"
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(ch) == null) {
            nm.createNotificationChannel(NotificationChannel(ch, "节日彩蛋", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "节日当天的彩蛋提醒"
            })
        }
        val it = Intent(ctx, com.rogan.cloudmail.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("openFestival", f.tag)
        }
        val pi = PendingIntent.getActivity(ctx, 9100 + f.tag.hashCode().and(0xff), it,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, ch)
            .setSmallIcon(com.rogan.cloudmail.R.drawable.ic_brand)
            .setContentTitle("${f.emoji} 今天是${f.name}")
            .setContentText("缘由给你留了一个节日彩蛋，点开看看")
            .setStyle(NotificationCompat.BigTextStyle().bigText("${f.greeting}。${f.wish}"))
            .setAutoCancel(true).setContentIntent(pi).build()
        // 原 8800+0..255 会落在 9001 —— 正好是 DownloadService 的前台通知 ID，
        // 节日提醒会把正在下载的前台通知顶掉（部分机型直接判前台服务失联）。
        // 挪到独立高位段，远离 9001/9100/9200/9201/9210/9300（BUG-39）
        nm.notify(6_800_000 + f.tag.hashCode().and(0xff), n)
    }
}

/* ==================== 彩蛋动画 ==================== */

private data class Spark(val x: Float, val y: Float, val r: Float, val phase: Float, val speed: Float)

/**
 * 节日彩蛋：全屏渐变夜空 + Canvas 粒子动画。
 * 春节/元旦=烟花，七夕=星河流星，中秋=月华与玉兔，端午=江浪龙舟，圣诞=飘雪。
 * 不是静态贴图：每一帧都在动。
 */
@Composable
fun FestivalEggDialog(f: Festival, onClose: () -> Unit) {
    val t = rememberInfiniteTransition(label = "fest")
    val time by t.animateFloat(0f, 1f, infiniteRepeatable(tween(9000, easing = LinearEasing), RepeatMode.Restart), label = "t")
    val sparks = remember(f.tag) {
        val r = Random(f.tag.hashCode())
        List(46) { Spark(r.nextFloat(), r.nextFloat(), r.nextFloat() * 2.2f + 0.8f, r.nextFloat(), 0.4f + r.nextFloat()) }
    }
    val accent = Color(f.accent)
    // 进入彩蛋就播对应节日的合成音效，关掉弹窗立即停
    DisposableEffect(f.tag) {
        val gen = FestivalSound.play(f.tag)
        onDispose { FestivalSound.stopIf(gen) }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(Color(0xFF070A12), Color(0xFF101728), Color(0xFF1B1524)))
        )) {
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width; val h = size.height
                // 星空
                sparks.forEach { s ->
                    val tw = 0.35f + 0.65f * abs(sin((time * s.speed + s.phase) * 2 * PI).toFloat())
                    drawCircle(Color.White.copy(alpha = 0.55f * tw), radius = s.r, center = Offset(s.x * w, s.y * h * 0.85f))
                }
                when (f.tag) {
                    "spring", "newyear" -> {
                        // 三簇烟花，错峰爆开：先扩散再落下
                        repeat(3) { k ->
                            val cyc = (time + k * 0.33f) % 1f
                            val grow = if (cyc < 0.45f) cyc / 0.45f else 1f
                            val fade = if (cyc < 0.45f) 1f else (1f - (cyc - 0.45f) / 0.55f).coerceIn(0f, 1f)
                            val cx = w * (0.22f + k * 0.28f); val cy = h * (0.22f + (k % 2) * 0.10f)
                            val rr = 18.dp.toPx() + 92.dp.toPx() * grow
                            repeat(28) { i ->
                                val ang = i * (2 * PI / 28)
                                val px = cx + (rr * kotlin.math.cos(ang)).toFloat()
                                val py = cy + (rr * kotlin.math.sin(ang) + 26.dp.toPx() * grow * grow).toFloat()
                                drawCircle(if (i % 2 == 0) Color(0xFFFFD89B) else Color(0xFFFF9A6B),
                                    radius = 2.6.dp.toPx() * (1.1f - grow * 0.35f), center = Offset(px, py),
                                    alpha = fade)
                            }
                        }
                        // 灯笼：两盏左右轻摆
                        listOf(0.14f to 0.10f, 0.86f to 0.13f).forEachIndexed { i, (x, y) ->
                            val swing = sin((time * 2 + i) * 2 * PI).toFloat() * 6.dp.toPx()
                            drawRoundRect(Color(0xFFE0452F), topLeft = Offset(x * w - 26.dp.toPx() + swing, y * h),
                                size = Size(52.dp.toPx(), 62.dp.toPx()), cornerRadius = androidx.compose.ui.geometry.CornerRadius(22.dp.toPx()),
                                alpha = 0.9f)
                            drawRect(Color(0xFFE9C46A), topLeft = Offset(x * w - 9.dp.toPx() + swing, y * h + 62.dp.toPx()),
                                size = Size(18.dp.toPx(), 10.dp.toPx()))
                        }
                    }
                    "midautumn" -> {
                        val cx = w * 0.5f; val cy = h * 0.30f
                        // 月华：多层半透明圆
                        for (i in 8 downTo 1) drawCircle(
                            Color(0xFFFFF1C9).copy(alpha = 0.035f),
                            radius = 64.dp.toPx() * (1f + i * 0.22f), center = Offset(cx, cy))
                        drawCircle(Color(0xFFFFF3CC), radius = 60.dp.toPx(), center = Offset(cx, cy), alpha = 0.96f)
                        drawCircle(Color(0xFFEAD9A8), radius = 46.dp.toPx(), center = Offset(cx + 14.dp.toPx(), cy - 10.dp.toPx()), alpha = 0.25f)
                        // 桂花瓣飘落
                        sparks.take(22).forEach { s ->
                            val yy = ((s.y + time * s.speed) % 1f) * h
                            drawCircle(Color(0xFFFFE3A3), radius = 2.4.dp.toPx(), center = Offset(s.x * w, yy), alpha = 0.7f)
                        }
                    }
                    "dragon" -> {
                        // 层叠江浪
                        for (k in 0..3) {
                            val path = androidx.compose.ui.graphics.Path()
                            val base = h * (0.72f + k * 0.07f)
                            path.moveTo(0f, h)
                            var x = 0f
                            while (x <= w) {
                                val yy = base + sin((x / w * 3 + time * 4 + k) * 2 * PI).toFloat() * 12.dp.toPx()
                                path.lineTo(x, yy); x += 8f
                            }
                            path.lineTo(w, h); path.close()
                            drawPath(path, Color(0xFF3E8E7E).copy(alpha = 0.10f + k * 0.05f))
                        }
                    }
                    "qixi" -> {
                        // 流星
                        repeat(4) { k ->
                            val cyc = (time + k * 0.25f) % 1f
                            val sx = w * (0.1f + k * 0.2f) + cyc * w * 0.5f
                            val sy = h * (0.12f + k * 0.06f) + cyc * h * 0.25f
                            drawLine(Color.White.copy(alpha = (1f - cyc) * 0.8f), Offset(sx, sy),
                                Offset(sx - 46.dp.toPx(), sy - 26.dp.toPx()), strokeWidth = 1.6.dp.toPx())
                        }
                    }
                    "christmas" -> {
                        // 飘雪
                        sparks.forEach { s ->
                            val yy = ((s.y + time * s.speed) % 1f) * h
                            val xx = (s.x * w + sin((time * 2 + s.phase) * 2 * PI).toFloat() * 18.dp.toPx())
                            drawCircle(Color.White.copy(alpha = 0.85f), radius = s.r * 1.5f, center = Offset(xx, yy))
                        }
                    }
                    else -> {
                        sparks.take(18).forEach { s ->
                            val yy = ((s.y + time * s.speed) % 1f) * h
                            drawCircle(accent.copy(alpha = 0.5f), radius = 3.dp.toPx(), center = Offset(s.x * w, yy))
                        }
                    }
                }
                // 底部光晕
                drawCircle(accent.copy(alpha = 0.12f), radius = w * 0.7f, center = Offset(w * 0.5f, h * 0.95f))
            }
            Column(Modifier.fillMaxSize().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(46.dp))
                Text(f.emoji, fontSize = 58.sp)
                Spacer(Modifier.height(10.dp))
                Text(f.name, color = Color(0xFFF3EEE5), fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Text(f.greeting, color = accent, fontSize = 15.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(10.dp))
                Text(f.wish, color = Color(0xFFA3A2AE), fontSize = 13.sp, lineHeight = 22.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.weight(1f))
                Text("今天是 ${f.name} · ${f.dateLabel(Calendar.getInstance().get(Calendar.YEAR))}",
                    color = Color(0xFFA3A2AE), fontSize = 11.5.sp)
                Spacer(Modifier.height(16.dp))
                Box(Modifier.clip(RoundedCornerShape(99.dp)).background(accent).clickableNoRipple(onClose)
                    .padding(horizontal = 40.dp, vertical = 12.dp)) {
                    Text("收下祝福", color = Color(0xFF23150A), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

internal fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier = this.clickable(
    interactionSource = androidx.compose.foundation.interaction.MutableInteractionSource(),
    indication = null, onClick = onClick)

/** 写邮件时的节日模板选择面板 */
@Composable
fun FestivalSheet(onDismiss: () -> Unit, onPick: (Festival) -> Unit) {
    val year = Calendar.getInstance().get(Calendar.YEAR)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.BottomCenter) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(0.86f)
                .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
                .background(Color(0xFF161922))) {
                Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("节日模板", color = Color(0xFFF3EEE5), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Text("选一个节日，插画 + 祝福语直接写进正文", color = Color(0xFFA3A2AE), fontSize = 11.5.sp)
                    }
                    Text("关闭", color = Color(0xFFE9A76D), fontSize = 13.sp,
                        modifier = Modifier.clickableNoRipple(onDismiss).padding(8.dp))
                }
                androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize()) {
                    items(Festivals.size) { i ->
                        val f = Festivals[i]
                        Row(Modifier.fillMaxWidth().clickableNoRipple { onPick(f) }.padding(horizontal = 16.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(52.dp).clip(RoundedCornerShape(12.dp))
                                .background(Brush.linearGradient(listOf(Color(f.accent), Color(0xFF1D212B)))),
                                contentAlignment = Alignment.Center) {
                                Text(f.emoji, fontSize = 24.sp)
                            }
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(f.name, color = Color(0xFFF3EEE5), fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                                Text(f.greeting, color = Color(0xFFA3A2AE), fontSize = 11.5.sp, maxLines = 1)
                                Text(f.dateLabel(year), color = Color(0xFF8A8A96), fontSize = 10.5.sp)
                            }
                            Text("使用", color = Color(0xFFE9A76D), fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}
