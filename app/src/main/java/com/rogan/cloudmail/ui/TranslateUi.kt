package com.rogan.cloudmail.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.rogan.cloudmail.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/* ================= 语言选择弹窗 ================= */

/**
 * 选目标语言。allowAuto=true 时列表顶部多一项「自动检测」（只作源语言用）。
 */
@Composable
fun YyLangDialog(
    title: String,
    selected: String,
    allowAuto: Boolean = false,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val list = if (allowAuto) Translate.LANGS else Translate.TARGETS
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = InkRaised,
        title = { Text(title, fontSize = 15.sp, color = Cream, fontWeight = FontWeight.SemiBold) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(list) { l ->
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (l.code == selected) AmberWash else Color.Transparent)
                            .clickable { onPick(l.code) }
                            .padding(horizontal = 12.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            l.label, fontSize = 14.sp,
                            color = if (l.code == selected) Amber else Cream,
                            fontWeight = if (l.code == selected) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier.weight(1f)
                        )
                        Text(l.code, fontSize = 10.5.sp, color = CreamDim)
                        if (l.code == selected) Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = Amber)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭", color = CreamDim) } }
    )
}

/* ================= 读信页：译文面板 ================= */

/** 读信页译文面板（铺满正文区，原文 WebView 仍在下面，切回原文即时可见） */
@Composable
fun TranslatePanel(
    fromLabel: String,
    toLabel: String,
    engineLabel: String,
    loading: Boolean,
    error: String,
    bilingual: Boolean,
    pairs: List<Pair<String, String>>,
    onBilingual: (Boolean) -> Unit,
    onChangeTarget: () -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit
) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (fromLabel.isBlank() || fromLabel == toLabel) "译为 $toLabel" else "$fromLabel → $toLabel",
                    fontSize = 13.sp, color = Cream, fontWeight = FontWeight.SemiBold
                )
                Text(
                    if (engineLabel.isBlank()) "翻译中…" else "引擎：$engineLabel",
                    fontSize = 10.5.sp, color = CreamDim
                )
            }
            TextButton(onClick = { onBilingual(!bilingual) }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                Text(if (bilingual) "只看译文" else "原文对照", fontSize = 12.sp, color = Amber)
            }
            TextButton(onClick = onChangeTarget, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                Text("换语言", fontSize = 12.sp)
            }
            TextButton(onClick = onClose, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                Text("原文", fontSize = 12.sp, color = CreamDim)
            }
        }
        HorizontalDivider()
        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(Modifier.size(30.dp), strokeWidth = 3.dp)
                    Spacer(Modifier.height(12.dp))
                    Text("正在翻译…", fontSize = 12.5.sp, color = CreamDim)
                }
            }
            error.isNotBlank() -> Column(
                Modifier.fillMaxSize().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(Icons.Default.CloudOff, null, Modifier.size(30.dp), tint = CreamDim)
                Spacer(Modifier.height(10.dp))
                SelectionContainer {
                    Text(error, fontSize = 12.5.sp, color = CreamDim, lineHeight = 19.sp)
                }
                Spacer(Modifier.height(14.dp))
                Row {
                    YyButton("重试", onRetry, primary = true)
                    Spacer(Modifier.width(10.dp))
                    YyButton("原文", onClose, primary = false)
                }
            }
            else -> LazyColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
                items(pairs) { (src, dst) ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
                        SelectionContainer {
                            Text(dst, fontSize = 14.5.sp, color = Cream, lineHeight = 23.sp)
                        }
                        if (bilingual && src.isNotBlank() && src != dst) {
                            Spacer(Modifier.height(5.dp))
                            SelectionContainer {
                                Text(src, fontSize = 11.5.sp, color = CreamDim, lineHeight = 17.sp)
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

/* ================= 任意文字翻译页 ================= */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TextTranslateScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val clip = LocalClipboardManager.current
    var input by remember { mutableStateOf("") }
    var target by remember { mutableStateOf(Translate.defaultTarget()) }
    var out by remember { mutableStateOf<Translate.Out?>(null) }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf("") }
    var pickLang by remember { mutableStateOf(false) }
    var showOriginal by remember { mutableStateOf(false) }
    var useDefault by remember { mutableStateOf(false) }

    fun run() {
        val t = input.trim()
        if (t.isBlank()) { err = "先粘贴或输入要翻译的文字"; return }
        busy = true; err = ""; out = null
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { Translate.translate(t, target) }
            }
            busy = false
            r.onSuccess { out = it; if (useDefault) Translate.setDefaultTarget(target) }
                .onFailure { err = it.message ?: "翻译失败" }
        }
    }

    Scaffold(topBar = {
        YyTopBar(title = "翻译", subtitle = "粘贴任意文字，选语言即可翻译", onBack = { nav.safeBack() })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState())) {
            YySectionLabel("要翻译的文字")
            YyCard(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                Column(Modifier.padding(10.dp)) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it; if (err.isNotBlank()) err = "" },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 260.dp),
                        placeholder = { Text("粘贴或输入要翻译的内容（任何语言）", fontSize = 12.5.sp, color = CreamDim) },
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.5.sp, color = Cream)
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            runCatching {
                                val s = clip.getText()?.text.orEmpty()
                                if (s.isNotBlank()) { input = s; err = "" }
                            }
                        }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                            Text("粘贴", fontSize = 12.sp, color = Amber)
                        }
                        TextButton(onClick = { input = ""; out = null; err = "" },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                            Text("清空", fontSize = 12.sp, color = CreamDim)
                        }
                        Spacer(Modifier.weight(1f))
                        Text(
                            if (input.isBlank()) "" else "识别：" + Translate.langLabel(Translate.detect(input)),
                            fontSize = 11.sp, color = CreamDim
                        )
                    }
                }
            }

            YySectionLabel("翻译成")
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                YyCard(Modifier.weight(1f).clickable { pickLang = true }) {
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Translate, null, Modifier.size(18.dp), tint = Amber)
                        Text(Translate.langLabel(target), fontSize = 14.sp, color = Cream, modifier = Modifier.weight(1f).padding(start = 10.dp))
                        Icon(Icons.Default.ExpandMore, null, Modifier.size(18.dp), tint = CreamDim)
                    }
                }
                Spacer(Modifier.width(10.dp))
                YyButton(if (busy) "翻译中…" else "翻译", { run() }, enabled = !busy)
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = useDefault,
                    onCheckedChange = { useDefault = it },
                    colors = CheckboxDefaults.colors(checkedColor = Amber, uncheckedColor = CreamDim)
                )
                Text("把 $target 设为以后默认的翻译语言", fontSize = 11.5.sp, color = CreamDim)
            }

            if (err.isNotBlank()) {
                YySectionLabel("翻译失败")
                YyCard(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                    SelectionContainer {
                        Text(err, Modifier.padding(14.dp), fontSize = 12.5.sp, color = CreamDim, lineHeight = 19.sp)
                    }
                }
            }

            out?.let { o ->
                YySectionLabel("译文", trailing = {
                    Row {
                        TextButton(onClick = { showOriginal = !showOriginal },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                            Text(if (showOriginal) "只看译文" else "原文对照", fontSize = 11.sp, color = Amber)
                        }
                        TextButton(onClick = { clip.setText(AnnotatedString(o.text)) },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                            Text("复制", fontSize = 11.sp, color = CreamDim)
                        }
                    }
                })
                YyCard(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                    Column(Modifier.padding(14.dp)) {
                        SelectionContainer {
                            Text(o.text, fontSize = 14.5.sp, color = Cream, lineHeight = 23.sp)
                        }
                        if (showOriginal && o.text != input) {
                            Spacer(Modifier.height(10.dp))
                            HorizontalDivider()
                            Spacer(Modifier.height(8.dp))
                            SelectionContainer {
                                Text(input, fontSize = 11.5.sp, color = CreamDim, lineHeight = 18.sp)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            (if (o.fromLabel.isBlank()) "" else o.fromLabel + " → ") + Translate.langLabel(o.toCode) +
                                " · " + Translate.engineLabel(o.engine),
                            fontSize = 10.5.sp, color = CreamDim
                        )
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
    if (pickLang) {
        YyLangDialog("翻译成哪种语言", target, false, onPick = {
            target = it; pickLang = false
            if (input.isNotBlank()) run()
        }, onDismiss = { pickLang = false })
    }
}

/* ================= 翻译引擎设置 ================= */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranslateSettingsScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()

    // 没配置的引擎点了要说话：之前点了毫无反应，用户会以为「切换不了」，其实是缺密钥
    fun hintUnconfigured(id: String) {
        val e = Translate.ENGINES.firstOrNull { it.id == id } ?: return
        val what = when (id) {
            Translate.E_BAIDU -> "百度 appid 和密钥"
            Translate.E_DEEPL -> "DeepL 密钥"
            Translate.E_LIBRE -> "LibreTranslate 地址"
            else -> "密钥"
        }
        android.widget.Toast.makeText(
            ctx,
            "「" + e.label + "」还没配置：先在下面的「引擎参数」里填好" + what + "，才能选它",
            android.widget.Toast.LENGTH_LONG
        ).show()
        scope.launch { scroll.animateScrollTo(scroll.maxValue) }
    }
    var pref by remember { mutableStateOf(Translate.preferredEngine()) }
    var auto by remember { mutableStateOf(Translate.autoTranslate()) }
    var target by remember { mutableStateOf(Translate.defaultTarget()) }
    var pickTarget by remember { mutableStateOf(false) }
    var pickEngine by remember { mutableStateOf(false) }
    var checks by remember { mutableStateOf<Map<String, Translate.Check>>(emptyMap()) }
    var testing by remember { mutableStateOf(false) }

    fun testAll() {
        testing = true
        scope.launch {
            val res = HashMap<String, Translate.Check>()
            for (e in Translate.ENGINES.map { it.id }) {
                if (!Translate.configured(e)) { res[e] = Translate.Check(e, false, 0, "未配置"); continue }
            }
            // 逐个跑，互不并发，避免同一个出口被连坐限流
            for (e in Translate.ENGINES.map { it.id }) {
                if (!Translate.configured(e)) { res[e] = Translate.Check(e, false, 0, "未配置：缺少密钥或地址"); continue }
                res[e] = Translate.check(e)
                checks = res.toMap()
            }
            testing = false
        }
    }

    Scaffold(topBar = {
        YyTopBar(title = "翻译设置", subtitle = "引擎、默认语言与连通性自检", onBack = { nav.safeBack() })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(scroll)) {
            YySectionLabel("默认行为")
            YyCard(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("自动翻译外来邮件", fontSize = 14.sp, color = Cream, fontWeight = FontWeight.Medium)
                        Text(
                            "打开邮件时，如果不是「${Translate.langLabel(target)}」就自动出译文；随时可点「原文」切回",
                            fontSize = 11.sp, color = CreamDim, lineHeight = 16.sp
                        )
                    }
                    Switch(
                        checked = auto,
                        onCheckedChange = { auto = it; Translate.setAutoTranslate(it) },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color(0xFF23150A), checkedTrackColor = Amber,
                            uncheckedThumbColor = CreamDim, uncheckedTrackColor = InkHigh,
                            uncheckedBorderColor = InkLine
                        )
                    )
                }
                HorizontalDivider()
                Row(
                    Modifier.fillMaxWidth().clickable { pickTarget = true }.padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("默认翻译语言", fontSize = 14.sp, color = Cream, modifier = Modifier.weight(1f))
                    Text(Translate.langLabel(target), fontSize = 13.sp, color = Amber)
                    Icon(Icons.Default.ChevronRight, null, Modifier.size(18.dp), tint = CreamDim)
                }
            }

            YySectionLabel("引擎")
            YyCard(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                Translate.ENGINES.forEach { e ->
                    val on = e.id == pref
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            if (Translate.configured(e.id)) { pref = e.id; Translate.setPreferredEngine(e.id) }
                            else hintUnconfigured(e.id)
                        }.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = on,
                            onClick = {
                                if (Translate.configured(e.id)) { pref = e.id; Translate.setPreferredEngine(e.id) }
                                else hintUnconfigured(e.id)
                            },
                            colors = RadioButtonDefaults.colors(selectedColor = Amber, unselectedColor = CreamDim)
                        )
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(e.label, fontSize = 13.5.sp, color = if (Translate.configured(e.id)) Cream else CreamDim)
                                if (!Translate.configured(e.id)) {
                                    Spacer(Modifier.width(6.dp)); YyTag("未配置 · 点此填参数", Danger, InkHigh)
                                }
                            }
                            Text(e.note, fontSize = 10.5.sp, color = CreamDim, lineHeight = 15.sp)
                        }
                    }
                    HorizontalDivider()
                }
                Box(Modifier.padding(14.dp)) {
                    YyButton(
                        if (testing) "正在测试…" else "测试所有引擎",
                        { testAll() },
                        primary = false,
                        icon = Icons.Default.NetworkCheck,
                        enabled = !testing
                    )
                }
            }

            if (checks.isNotEmpty()) {
                YySectionLabel("连通性结果")
                YyCard(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                    Translate.ENGINES.forEach { e ->
                        val c = checks[e.id] ?: return@forEach
                        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (c.ok) Icons.Default.CheckCircle else Icons.Default.ErrorOutline, null,
                                Modifier.size(16.dp), tint = if (c.ok) Sage else Danger
                            )
                            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                                Text(e.label, fontSize = 12.sp, color = Cream)
                                Text(c.text, fontSize = 10.5.sp, color = CreamDim, lineHeight = 15.sp)
                            }
                            Text(if (c.ms > 0) "${c.ms}ms" else "", fontSize = 10.sp, color = CreamDim)
                        }
                    }
                }
            }

            YySectionLabel("引擎参数")
            YyCard(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "免密钥的三个引擎开箱可用（金山词霸 / MyMemory / Google），一个失败自动换下一个。" +
                            "想要更高质量或更大用量，推荐填百度翻译开放平台：注册后在控制台创建「通用翻译」应用，" +
                            "把 appid 和密钥填进来即可；标准版免费、不限字符量、国内最稳。",
                        fontSize = 11.sp, color = CreamDim, lineHeight = 17.sp
                    )
                    TrField("MyMemory 联系邮箱（可选，填了额度更高）", Translate.myEmail()) { Translate.setCfg("tr_my_email", it) }
                    TrField("百度 appid", Translate.baiduAppId()) { Translate.setCfg("tr_baidu_appid", it) }
                    TrField("百度密钥", Translate.baiduKey(), secret = true) { Translate.setCfg("tr_baidu_key", it) }
                    TrField("DeepL 密钥（:fx 结尾为免费版）", Translate.deeplKey(), secret = true) { Translate.setCfg("tr_deepl_key", it) }
                    TrField("LibreTranslate 地址", Translate.libreUrl()) { Translate.setCfg("tr_libre_url", it) }
                    TrField("LibreTranslate 密钥（可空）", Translate.libreKey(), secret = true) { Translate.setCfg("tr_libre_key", it) }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (pickTarget) YyLangDialog("默认翻译成", target, false, onPick = {
        target = it; Translate.setDefaultTarget(it); pickTarget = false
    }, onDismiss = { pickTarget = false })
}

/* ================= 设置里的单行输入 ================= */

@Composable
private fun TrField(
    label: String,
    value: String,
    secret: Boolean = false,
    onChange: (String) -> Unit
) {
    // 输入框必须能在离开页面时保住内容：这里直接写入 Prefs，不做延迟保存，
    // 用户填完切走再回来值还在（之前其它设置项丢过内容）。
    var text by remember(label) { mutableStateOf(value) }
    var visible by remember(label) { mutableStateOf(!secret) }
    Column(Modifier.fillMaxWidth()) {
        Text(label, fontSize = 11.sp, color = CreamDim)
        Spacer(Modifier.height(4.dp))
        OutlinedTextField(
            value = text,
            onValueChange = { text = it; onChange(it) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.5.sp, color = Cream),
            visualTransformation = if (visible) androidx.compose.ui.text.input.VisualTransformation.None
            else androidx.compose.ui.text.input.PasswordVisualTransformation(),
            trailingIcon = if (secret) {
                {
                    IconButton(onClick = { visible = !visible }) {
                        Icon(
                            if (visible) Icons.Default.VisibilityOff else Icons.Default.Visibility, null,
                            Modifier.size(17.dp), tint = CreamDim
                        )
                    }
                }
            } else null
        )
    }
}
