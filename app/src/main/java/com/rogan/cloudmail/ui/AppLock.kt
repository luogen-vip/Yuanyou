package com.rogan.cloudmail.ui

import android.content.Context
import android.util.Base64
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backspace
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rogan.cloudmail.data.Prefs
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlin.math.sqrt

/**
 * 应用锁。
 *
 * 设计目标：挡住“拿到手机的人直接点开缘由看邮件”，包括从通知/快捷方式冷启动绕过。
 * - 数字密码 & 图案密码各自独立加盐哈希（PBKDF2-HMAC-SHA256，12 万次），不存明文
 * - 任一种凭据正确即可进入；两种都设置时，其中一个就是备用密码
 * - 连续输错 5 次进入冷却，冷却时间随失败次数翻倍（30 秒起，最长 10 分钟），冷却中也无法试错
 * - 解锁前不构建邮件界面与导航，通知深链也要先解锁，避免“点通知直接进正文”
 * - 退到后台超过 60 秒再次进入需要重新解锁；刚切出去马上回来不用重输
 */
object AppLockStore {
    private const val K_ON = "lock_on"
    private const val K_PIN = "lock_pin_hash"
    private const val K_PIN_SALT = "lock_pin_salt"
    private const val K_PAT = "lock_pat_hash"
    private const val K_PAT_SALT = "lock_pat_salt"
    private const val K_PRIMARY = "lock_primary" // pin / pattern
    private const val K_FAIL = "lock_fail"
    private const val K_UNTIL = "lock_until"

    fun enabled(): Boolean = Prefs.getBool(K_ON, false)
    fun primary(): String = runCatching { Prefs.uiString(K_PRIMARY, "pin") }.getOrDefault("pin").ifBlank { "pin" }
    fun hasPin(): Boolean = Prefs.uiString(K_PIN, "").isNotBlank()
    fun hasPattern(): Boolean = Prefs.uiString(K_PAT, "").isNotBlank()

    fun setEnabled(on: Boolean) = Prefs.setBool(K_ON, on)

    fun setPin(pin: String) {
        val salt = randomSalt()
        Prefs.setUiString(K_PIN_SALT, salt)
        Prefs.setUiString(K_PIN, hash(pin, salt))
        if (!hasPattern()) Prefs.setUiString(K_PRIMARY, "pin")
        resetTries()
    }

    fun setPattern(pattern: String) {
        val salt = randomSalt()
        Prefs.setUiString(K_PAT_SALT, salt)
        Prefs.setUiString(K_PAT, hash(pattern, salt))
        if (!hasPin()) Prefs.setUiString(K_PRIMARY, "pattern")
        resetTries()
    }

    fun clearPin() { Prefs.setUiString(K_PIN, ""); Prefs.setUiString(K_PIN_SALT, "") }
    fun clearPattern() { Prefs.setUiString(K_PAT, ""); Prefs.setUiString(K_PAT_SALT, "") }
    fun setPrimary(which: String) = Prefs.setUiString(K_PRIMARY, which)

    fun clearAll() {
        clearPin(); clearPattern(); setEnabled(false); resetTries()
    }

    fun fails(): Int = Prefs.getInt(K_FAIL, 0)
    fun lockedUntil(): Long = runCatching { Prefs.uiString(K_UNTIL, "0").toLong() }.getOrDefault(0L)
    fun resetTries() { Prefs.setInt(K_FAIL, 0); Prefs.setUiString(K_UNTIL, "0") }

    /** 验证成功返回 true；失败会累计次数并可能进入冷却 */
    fun verify(kind: String, value: String): Boolean {
        if (lockedUntil() > System.currentTimeMillis()) return false
        // 冷却结束后保留失败次数：只有解锁成功才清零。
        // 以前冷却一结束就 resetTries，失败数永远到不了 10，60s/120s/…/10min 的翻倍冷却全是死代码。
        val stored = Prefs.uiString(if (kind == "pin") K_PIN else K_PAT, "")
        val salt = Prefs.uiString(if (kind == "pin") K_PIN_SALT else K_PAT_SALT, "")
        val ok = stored.isNotBlank() && MessageDigest.isEqual(
            stored.toByteArray(), hash(value, salt).toByteArray()
        )
        if (ok) { resetTries(); return true }
        val f = fails() + 1
        Prefs.setInt(K_FAIL, f)
        if (f >= 5) {
            val step = (f / 5) - 1
            // 步数上限 4 时最大只到 30s×16=8 分钟，和界面写的「最长 10 分钟」不一致（BUG-45）；
            // 放到 5 刚好封顶 30s×32=16 分钟，再被 10 分钟上限截住
            val wait = (30_000L shl step.coerceIn(0, 5)).coerceAtMost(10 * 60_000L)
            Prefs.setUiString(K_UNTIL, (System.currentTimeMillis() + wait).toString())
        }
        return false
    }

    fun cooldownLeftMs(): Long = (lockedUntil() - System.currentTimeMillis()).coerceAtLeast(0)

    private fun randomSalt(): String {
        val b = ByteArray(16); SecureRandom().nextBytes(b)
        return Base64.encodeToString(b, Base64.NO_WRAP)
    }

    private fun hash(value: String, saltB64: String): String {
        val salt = runCatching { Base64.decode(saltB64, Base64.NO_WRAP) }.getOrDefault(ByteArray(0))
        val spec = PBEKeySpec(value.toCharArray(), salt, 120_000, 256)
        val out = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    /** 密码强度：数字至少 6 位，不能是 6 个相同或连续递增/递减 */
    fun pinWeak(p: String): String? {
        if (p.length < 6) return "数字密码至少 6 位"
        if (p.all { it == p[0] }) return "不能全部是同一个数字"
        var inc = true; var dec = true
        for (i in 1 until p.length) {
            val d = p[i] - p[i - 1]
            if (d != 1) inc = false
            if (d != -1) dec = false
        }
        if (inc || dec) return "不能是连续递增/递减的数字"
        if (p in setOf("123456", "654321", "000000", "111111", "888888", "123123", "112233")) return "这个密码太常见了"
        return null
    }

    fun patternWeak(p: String): String? {
        val n = p.split("-").size
        if (n < 4) return "图案至少连接 4 个点"
        return null
    }
}

/* ==================== 解锁界面 ==================== */

@Composable
fun LockScreen(onUnlocked: () -> Unit) {
    // 默认用主方式；主方式对应的密码被删掉时自动回退到另一种，避免界面空白
    var mode by remember {
        mutableStateOf(
            if (AppLockStore.primary() == "pin" && AppLockStore.hasPin()) "pin"
            else if (AppLockStore.hasPattern()) "pattern" else "pin"
        )
    }
    var err by remember { mutableStateOf<String?>(null) }
    var coolLeft by remember { mutableStateOf(AppLockStore.cooldownLeftMs()) }
    // 数据损坏/升级异常导致「开关开着但一个密码都没有」时不能把人锁死在门外：
    // 这种情况等同于没设置过应用锁，直接放行并关闭开关
    LaunchedEffect(Unit) {
        if (!AppLockStore.hasPin() && !AppLockStore.hasPattern()) {
            AppLockStore.setEnabled(false)
            onUnlocked()
        }
    }
    LaunchedEffect(coolLeft) {
        while (coolLeft > 0) {
            kotlinx.coroutines.delay(1000)
            coolLeft = AppLockStore.cooldownLeftMs()
            if (coolLeft <= 0) { err = null; coolLeft = 0 }
        }
    }
    val verifyScope = rememberCoroutineScope()
    var verifying by remember { mutableStateOf(false) }
    fun submit(kind: String, value: String) {
        if (coolLeft > 0 || verifying) return
        verifying = true
        // PBKDF2-HMAC-SHA256 12 万轮在中端机要 100~300ms，放主线程时每次按确认都要顿一下，
        // 冷却期内连续尝试尤其明显（BUG-31）。算哈希挪到后台线程，判定回主线程。
        verifyScope.launch {
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                AppLockStore.verify(kind, value)
            }
            verifying = false
            if (ok) onUnlocked()
            else {
                err = if (AppLockStore.cooldownLeftMs() > 0) "错误次数过多，请稍后再试" else "密码错误，请重试（还可尝试 ${(5 - AppLockStore.fails()).coerceAtLeast(1)} 次）"
                coolLeft = AppLockStore.cooldownLeftMs()
            }
        }
    }
    Box(Modifier.fillMaxSize().background(Color(0xFF0F1116)), contentAlignment = Alignment.Center) {
        Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("缘由", color = Color(0xFFF3EEE5), fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text("应用已上锁", color = Color(0xFFA3A2AE), fontSize = 12.sp)
            Spacer(Modifier.height(28.dp))
            when (mode) {
                "pattern" -> PatternPad(enabled = coolLeft <= 0) { p -> submit("pattern", p) }
                else -> PinPad(enabled = coolLeft <= 0) { p -> submit("pin", p) }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                when {
                    coolLeft > 0 -> "冷却中，请等待 ${(coolLeft + 999) / 1000} 秒"
                    err != null -> err!!
                    else -> "输入${if (mode == "pin") "数字密码" else "图案密码"}解锁"
                },
                color = if (err != null || coolLeft > 0) Color(0xFFE07761) else Color(0xFFA3A2AE),
                fontSize = 12.5.sp, textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(18.dp))
            // 备用方式：两种都设置了才显示切换
            val canSwap = AppLockStore.hasPin() && AppLockStore.hasPattern() && coolLeft <= 0
            if (canSwap) TextButton(onClick = { mode = if (mode == "pin") "pattern" else "pin"; err = null }) {
                Text("改用${if (mode == "pin") "图案" else "数字密码"}解锁", color = Color(0xFFE9A76D), fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun PinPad(enabled: Boolean, onDone: (String) -> Unit) {
    var pin by remember { mutableStateOf("") }
    val keys = listOf("1","2","3","4","5","6","7","8","9")
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            repeat(6) { i ->
                Box(Modifier.size(11.dp).clip(CircleShape)
                    .background(if (i < pin.length) Color(0xFFE9A76D) else Color(0xFF2B303C)))
            }
        }
        Spacer(Modifier.height(26.dp))
        fun tapKey(k: String) {
            if (!enabled) return
            if (k == "⌫") { if (pin.isNotEmpty()) pin = pin.dropLast(1) }
            else if (pin.length < 12) { pin += k }
            if (pin.length == 6 && k != "⌫") { val p = pin; pin = ""; onDone(p) }
        }
        keys.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.padding(vertical = 7.dp)) {
                row.forEach { k ->
                    Box(Modifier.size(66.dp).clip(CircleShape).background(Color(0xFF1D212B))
                        .clickableNoRipple { tapKey(k) }, contentAlignment = Alignment.Center) {
                        Text(k, color = Color(0xFFF3EEE5), fontSize = 22.sp)
                    }
                }
            }
        }
        // 最后一行不再用空格子占位：0 做成宽胶囊，退格单独放右边，整体居中，不会看起来往右偏
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(146.dp).height(66.dp).clip(CircleShape).background(Color(0xFF1D212B))
                .clickableNoRipple { tapKey("0") }, contentAlignment = Alignment.Center) {
                Text("0", color = Color(0xFFF3EEE5), fontSize = 22.sp)
            }
            Box(Modifier.size(66.dp).clip(CircleShape).background(Color(0xFF1D212B))
                .clickableNoRipple { tapKey("⌫") }, contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Backspace, "删除", tint = Color(0xFFF3EEE5))
            }
        }
    }
}

@Composable
private fun PatternPad(enabled: Boolean, onDone: (String) -> Unit) {
    var picked by remember { mutableStateOf(listOf<Int>()) }
    var dragging by remember { mutableStateOf(false) }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.size(300.dp).pointerInput(enabled) {
            detectDragGestures(
                onDragStart = { if (enabled) { picked = listOf(); dragging = true } },
                onDragEnd = {
                    if (dragging) {
                        dragging = false
                        val p = picked.joinToString("-")
                        picked = listOf()
                        if (p.split("-").size >= 4) onDone(p) else picked = listOf()
                    }
                },
                onDragCancel = { dragging = false; picked = listOf() }
            ) { change, _ ->
                if (!enabled || !dragging) return@detectDragGestures
                change.consume()
                val cell = size.width / 3f
                val c = (change.position.x / cell).toInt().coerceIn(0, 2)
                val r = (change.position.y / cell).toInt().coerceIn(0, 2)
                val idx = r * 3 + c
                if (idx !in picked) picked = picked + idx
            }
        }) {
            val cell = size.width / 3f
            // 圆点放大并加描边/外圈：300dp 画布里 0.215 的半径约 43dp 直径，和 66dp 数字键更协调
            val rr = cell * 0.215f
            // 连线
            for (i in 1 until picked.size) {
                val a = picked[i - 1]; val b = picked[i]
                val ax = (a % 3 + 0.5f) * cell; val ay = (a / 3 + 0.5f) * cell
                val bx = (b % 3 + 0.5f) * cell; val by = (b / 3 + 0.5f) * cell
                drawLine(Color(0x99E9A76D), Offset(ax, ay), Offset(bx, by), strokeWidth = 5f)
            }
            for (i in 0..8) {
                val cx = (i % 3 + 0.5f) * cell; val cy = (i / 3 + 0.5f) * cell
                val on = i in picked
                // 未选中：深底 + 细描边；选中：暖橙实心 + 深色内点 + 外发光圈
                if (on) {
                    drawCircle(Color(0x33E9A76D), radius = rr * 1.42f, center = Offset(cx, cy))
                    drawCircle(Color(0xFFE9A76D), radius = rr, center = Offset(cx, cy))
                    drawCircle(Color(0xFF0F1116), radius = rr * 0.36f, center = Offset(cx, cy))
                } else {
                    drawCircle(Color(0xFF232833), radius = rr, center = Offset(cx, cy))
                    drawCircle(Color(0xFF3A4150), radius = rr, center = Offset(cx, cy),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.2f))
                }
            }
            // 当前手指位置连到最后一个点
            if (dragging && picked.isNotEmpty()) {
                val a = picked.last()
                val ax = (a % 3 + 0.5f) * cell; val ay = (a / 3 + 0.5f) * cell
                drawCircle(Color(0x33E9A76D), radius = cell * 0.25f, center = Offset(ax, ay))
            }
        }
        Spacer(Modifier.height(10.dp))
        Text("至少连接 4 个点", color = Color(0xFF8A8A96), fontSize = 11.sp)
    }
}

/* ==================== 设置页 ==================== */

@Composable
fun AppLockScreen(onBack: () -> Unit) {
    var enabled by remember { mutableStateOf(AppLockStore.enabled()) }
    var hasPin by remember { mutableStateOf(AppLockStore.hasPin()) }
    var hasPat by remember { mutableStateOf(AppLockStore.hasPattern()) }
    var primary by remember { mutableStateOf(AppLockStore.primary()) }
    var err by remember { mutableStateOf<String?>(null) }
    // 弹窗：setup_pin / setup_pattern / verify_off / verify_change_pin / verify_change_pattern
    var dialog by remember { mutableStateOf<String?>(null) }
    var verifiedFor by remember { mutableStateOf<String?>(null) }
    val ctx = androidx.compose.ui.platform.LocalContext.current

    Scaffold(topBar = {
        YyTopBar("应用锁", subtitle = "打开缘由前先验证密码", onBack = onBack)
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).padding(16.dp)) {
            YyCard {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("应用锁", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            Text("开启后，进入缘由、点通知或快捷方式都要先解锁", fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = enabled, onCheckedChange = { want ->
                            err = null
                            if (want) {
                                // 开启前必须先设置一种密码
                                if (!hasPin && !hasPat) dialog = "setup_pin"
                                else { AppLockStore.setEnabled(true); enabled = true }
                            } else {
                                if (AppLockStore.hasPin() || AppLockStore.hasPattern()) dialog = "verify_off"
                                else { AppLockStore.setEnabled(false); enabled = false }
                            }
                        })
                    }
                    if (enabled) {
                        Spacer(Modifier.height(10.dp))
                        Text("出错 5 次会进入冷却（30 秒起，最长 10 分钟）；退到后台超过 60 秒需重新解锁。",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 17.sp)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            SettingRow("数字密码", if (hasPin) "已设置" else "未设置") { dialog = if (hasPin) "verify_change_pin" else "setup_pin" }
            SettingRow("图案密码", if (hasPat) "已设置" else "未设置") { dialog = if (hasPat) "verify_change_pattern" else "setup_pattern" }
            if (hasPin && hasPat) {
                SettingRow("默认解锁方式", if (primary == "pin") "数字密码" else "图案密码") {
                    primary = if (primary == "pin") "pattern" else "pin"
                    AppLockStore.setPrimary(primary)
                }
                SettingRow("删除备用密码", "删除${if (primary == "pin") "图案" else "数字"}密码", danger = true) {
                    dialog = "verify_remove_backup"
                }
            }
            err?.let { Spacer(Modifier.height(8.dp)); Text(it, color = Color(0xFFE07761), fontSize = 12.sp) }
            Spacer(Modifier.weight(1f))
            Text("忘记密码只能清除应用数据重新登录邮箱；建议同时设置数字与图案，互为备用。",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    fun finishSetup(kind: String, value: String) {
        if (kind == "pin") AppLockStore.setPin(value) else AppLockStore.setPattern(value)
        if (kind == "pin") hasPin = true else hasPat = true
        if (!AppLockStore.enabled()) { AppLockStore.setEnabled(true); enabled = true }
        primary = AppLockStore.primary()
        dialog = null; err = null
    }

    when (dialog) {
        "setup_pin" -> PinSetupDialog(onDismiss = { dialog = null; err = null },
            onDone = { finishSetup("pin", it) })
        "setup_pattern" -> PatternSetupDialog(onDismiss = { dialog = null },
            onDone = { finishSetup("pattern", it) })
        "verify_off", "verify_change_pin", "verify_change_pattern", "verify_remove_backup" -> {
            val action = dialog!!
            VerifyAnyDialog(onDismiss = { dialog = null },
                onOk = {
                    dialog = null
                    when (action) {
                        "verify_off" -> { AppLockStore.clearAll(); enabled = false; hasPin = false; hasPat = false }
                        "verify_change_pin" -> dialog = "setup_pin"
                        "verify_change_pattern" -> dialog = "setup_pattern"
                        "verify_remove_backup" -> {
                            if (primary == "pin") { AppLockStore.clearPattern(); hasPat = false }
                            else { AppLockStore.clearPin(); hasPin = false }
                            primary = AppLockStore.primary()
                            if (!hasPin && !hasPat) { AppLockStore.setEnabled(false); enabled = false }
                        }
                    }
                })
        }
    }
}

@Composable
private fun SettingRow(title: String, sub: String, danger: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickableNoRipple(onClick).padding(vertical = 14.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.5.sp, color = if (danger) Color(0xFFE07761) else MaterialTheme.colorScheme.onSurface)
            Text(sub, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text("›", fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    HorizontalDivider(color = Color(0x222B303C))
}

@Composable
private fun PinSetupDialog(onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var p1 by remember { mutableStateOf("") }
    var p2 by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    var stage by remember { mutableStateOf(1) }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(if (stage == 1) "设置数字密码" else "再输一次确认") },
        text = {
            Column {
                OutlinedTextField(value = if (stage == 1) p1 else p2,
                    onValueChange = { v -> if (v.length <= 12 && v.all { it.isDigit() }) { if (stage == 1) p1 = v else p2 = v; err = null } },
                    label = { Text(if (stage == 1) "6 位数字" else "确认密码") },
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth())
                err?.let { Text(it, color = Color(0xFFE07761), fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)) }
                if (stage == 2) Text("两次输入要一致", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (stage == 1) {
                    val weak = AppLockStore.pinWeak(p1)
                    if (p1.length != 6) err = "数字密码请设置为 6 位"
                    else if (weak != null) err = weak else stage = 2
                } else {
                    if (p2 != p1) { err = "两次输入不一致"; p2 = "" }
                    else onDone(p1)
                }
            }) { Text(if (stage == 1) "下一步" else "保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}

@Composable
private fun PatternSetupDialog(onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var first by remember { mutableStateOf<String?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(if (first == null) "绘制图案密码" else "再画一次确认") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PatternPad(enabled = true) { p ->
                    if (first == null) {
                        val weak = AppLockStore.patternWeak(p)
                        if (weak != null) err = weak else { first = p; err = null }
                    } else {
                        if (p != first) { err = "两次图案不一致，请重新绘制"; first = null }
                        else onDone(p)
                    }
                }
                err?.let { Text(it, color = Color(0xFFE07761), fontSize = 12.sp) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}

@Composable
private fun VerifyAnyDialog(onDismiss: () -> Unit, onOk: () -> Unit) {
    var mode by remember {
        mutableStateOf(
            if (AppLockStore.primary() == "pin" && AppLockStore.hasPin()) "pin"
            else if (AppLockStore.hasPattern()) "pattern" else "pin"
        )
    }
    var err by remember { mutableStateOf<String?>(null) }
    var cool by remember { mutableStateOf(AppLockStore.cooldownLeftMs()) }
    LaunchedEffect(cool) { while (cool > 0) { kotlinx.coroutines.delay(1000); cool = AppLockStore.cooldownLeftMs() } }
    val checkScope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    fun check(kind: String, v: String) {
        if (cool > 0 || checking) return
        checking = true
        // 同上：验证在后台线程算，避免改密码/关锁前的确认卡顿（BUG-31）
        checkScope.launch {
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                AppLockStore.verify(kind, v)
            }
            checking = false
            if (ok) onOk() else { err = "密码错误"; cool = AppLockStore.cooldownLeftMs() }
        }
    }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text("验证当前密码") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                when (mode) {
                    "pattern" -> PatternPad(enabled = cool <= 0) { check("pattern", it) }
                    else -> PinPad(enabled = cool <= 0) { check("pin", it) }
                }
                err?.let { Text(it, color = Color(0xFFE07761), fontSize = 12.sp) }
                if (cool > 0) Text("请等待 ${(cool + 999) / 1000} 秒", color = Color(0xFFE07761), fontSize = 12.sp)
                if (AppLockStore.hasPin() && AppLockStore.hasPattern())
                    TextButton(onClick = { mode = if (mode == "pin") "pattern" else "pin"; err = null }) {
                        Text("改用${if (mode == "pin") "图案" else "数字密码"}", fontSize = 12.sp)
                    }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}
