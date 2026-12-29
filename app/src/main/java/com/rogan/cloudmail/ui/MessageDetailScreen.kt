package com.rogan.cloudmail.ui

import java.nio.charset.Charset

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import androidx.core.content.FileProvider
import com.rogan.cloudmail.data.*
import com.rogan.cloudmail.mail.MailService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private data class SmartBits(
    val unsub: String? = null,
    val event: SmartEvent? = null,
    val tracking: String? = null,
    val suspicious: Boolean = false
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MessageDetailScreen(nav: NavHostController, id: Long) {
    val ctx = LocalContext.current
    val db = AppDatabase.get(ctx)
    val scope = rememberCoroutineScope()
    var msg by remember { mutableStateOf<MailMessage?>(null) }
    var acc by remember { mutableStateOf<Account?>(null) }
    var loading by remember { mutableStateOf(true) }
    var toast by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmRecall by remember { mutableStateOf(false) }
    var recalling by remember { mutableStateOf(false) }
    var showImg by remember { mutableStateOf<File?>(null) }
    // 附件就地预览：图片/录音/视频不再甩给外部应用，直接在缘由里看/听
    var previewAtt by remember { mutableStateOf<AttInfo?>(null) }
    var starBusy by remember { mutableStateOf(false) }
    var showRemark by remember { mutableStateOf(false) }
    var showLabels by remember { mutableStateOf(false) }
    var contact by remember { mutableStateOf<Contact?>(null) }
    var m0 by remember { mutableStateOf<MailMessage?>(null) }
    var recallResult by remember { mutableStateOf<String?>(null) }
    var loadKey by remember { mutableStateOf(0) } // 失败重试：+1 后重新拉取正文
    var showShare by remember { mutableStateOf(false) }
    var showRemind by remember { mutableStateOf(false) }
    // 正文缩放：以前 WebView 没开缩放，字大或宽表格只能认命溢出屏。
    // 用 WebSettings.textZoom（不需要 JS，也不重载页面，点了立刻变），并记住偏好。
    var textZoom by remember { mutableStateOf(Prefs.getInt("mail_text_zoom", 100)) }
    var zoomMenu by remember { mutableStateOf(false) }
    // 把邮件变成日历提醒：预填主题和发件人摘要，只让用户挑时间
    var showCalReminder by remember { mutableStateOf(false) }
    var busyShare by remember { mutableStateOf(false) }
    var fileExported by remember { mutableStateOf<Pair<File, String>?>(null) }
    var previewLong by remember { mutableStateOf<File?>(null) }
    // 正文滚动位置：点图片预览/内置浏览器返回后恢复到之前的位置，不回顶
    var bodyScrollY by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
    var bodyWebView by remember { mutableStateOf<android.webkit.WebView?>(null) }
    // 图片/附件预览关闭后强制把正文恢复到打开前的位置：WebView 在外层重组时偶发自己回到顶部
    LaunchedEffect(previewAtt, showImg, previewLong) {
        if (previewAtt == null && showImg == null && previewLong == null) {
            kotlinx.coroutines.delay(120)
            bodyWebView?.scrollTo(0, bodyScrollY)
        }
    }
    var mdnEggFest by remember { mutableStateOf<com.rogan.cloudmail.ui.Festival?>(null) }
    var showSummary by remember { mutableStateOf(false) }
    // —— 翻译（3.9.41）：面板铺在正文区，原文 WebView 仍在下面，点「原文」立刻切回 ——
    var trOpen by remember { mutableStateOf(false) }
    // 只读模式：一键把头部其它东西全收起来，正文可视区最大化
    var headSlim by remember { mutableStateOf(false) }
    var headOpen by remember { mutableStateOf(false) }
    var trBusy by remember { mutableStateOf(false) }
    var trErr by remember { mutableStateOf("") }
    var trEngine by remember { mutableStateOf("") }
    var trFrom by remember { mutableStateOf("") }
    var trTo by remember { mutableStateOf(Translate.defaultTarget()) }
    var trPairs by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var trBilingual by remember { mutableStateOf(Translate.bilingual()) }
    var pickTrLang by remember { mutableStateOf(false) }
    var trAutoDone by remember { mutableStateOf(false) }
    // 原位译文（默认）：把正文里的文字就地换成译文，排版/图片/链接都留在原位；
    // 对照模式才用纯文字面板
    var trHtml by remember { mutableStateOf<String?>(null) }
    var trLayout by remember { mutableStateOf(true) }

    // —— 朗读整封邮件：读的是正文本身（HTML/纯文本都先滤成可朗读文本），不是摘要 ——
    var reading by remember { mutableStateOf(false) }
    var ttsReady by remember { mutableStateOf(false) }
    val tts = remember {
        android.speech.tts.TextToSpeech(ctx) { ok -> ttsReady = ok == android.speech.tts.TextToSpeech.SUCCESS }
    }
    val audioManager = remember { ctx.getSystemService(android.content.Context.AUDIO_SERVICE)
        as? android.media.AudioManager }
    // 系统收回焦点（用户开了别的播放器/来电）时也要真停，不能只是还握着 focus
    val audioFocusListener = remember {
        android.media.AudioManager.OnAudioFocusChangeListener { change ->
            if (change == android.media.AudioManager.AUDIOFOCUS_LOSS ||
                change == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                runCatching { tts.stop() }
                reading = false
            }
        }
    }
    // 长正文会切成 N 段依次入队：每段都会回调 onDone，必须全部读完才算读完（BUG-03）
    val pendingSegments = remember { java.util.concurrent.atomic.AtomicInteger(0) }
    DisposableEffect(tts) {
        onDispose { runCatching { tts.stop() }; runCatching { tts.shutdown() } }
    }
    LaunchedEffect(ttsReady) {
        if (!ttsReady) return@LaunchedEffect
        runCatching { tts.language = java.util.Locale.CHINA }
        tts.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { reading = true }
            override fun onDone(utteranceId: String?) {
                if (pendingSegments.decrementAndGet() > 0) return
                reading = false
                runCatching { audioManager?.abandonAudioFocus(audioFocusListener) }
            }
            private fun failed() {
                pendingSegments.set(0)
                reading = false
                runCatching { audioManager?.abandonAudioFocus(audioFocusListener) }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = failed()
            override fun onError(utteranceId: String?, errorCode: Int) = failed()
        })
    }
    // APP 退到后台就停：锁屏/切走还在念，既打扰也费电（BUG-55）
    fun stopRead() {
        pendingSegments.set(0)
        runCatching { tts.stop() }
        reading = false
        runCatching { audioManager?.abandonAudioFocus(audioFocusListener) }
    }
    fun toggleRead() {
        if (reading) { stopRead(); return }
        val mm = msg ?: return
        if (!ttsReady) { toast = "系统语音还没准备好，请稍后再试"; return }
        val text = com.rogan.cloudmail.ui.MailSmart.speakable(
            mm.bodyHtml.ifBlank { mm.snippet }
        )
        if (text.isBlank()) { toast = "这封邮件没有可朗读的正文"; return }
        if (runCatching { tts.isLanguageAvailable(java.util.Locale.CHINA) }.getOrDefault(-2) < 0) {
            toast = "手机没有安装中文语音包，可在系统「文字转语音」里安装后再试"; return
        }
        runCatching {
            audioManager?.requestAudioFocus(audioFocusListener,
                android.media.AudioManager.STREAM_MUSIC,
                android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        }
        // Android 对单次 speak() 有硬上限（现行实现 4000 字符）：超长不抛异常、直接返回 ERROR 且
        // 不回调任何监听 → 长邮件会「没声音 + 按钮永远红色停止」。按上限切段依次入队，并检查返回值。
        val maxLen = runCatching {
            android.speech.tts.TextToSpeech.getMaxSpeechInputLength()
        }.getOrDefault(4000).coerceAtLeast(200)
        val chunks = text.chunked(maxLen)
        pendingSegments.set(0)
        var queued = 0
        for ((i, seg) in chunks.withIndex()) {
            val mode = if (i == 0) android.speech.tts.TextToSpeech.QUEUE_FLUSH
            else android.speech.tts.TextToSpeech.QUEUE_ADD
            val r = runCatching { tts.speak(seg, mode, null, "mail-${mm.id}-$i") }.getOrNull()
            if (r == android.speech.tts.TextToSpeech.SUCCESS) {
                queued++
                pendingSegments.incrementAndGet()
            } else if (i == 0) break
        }
        if (queued == 0) {
            pendingSegments.set(0)
            runCatching { audioManager?.abandonAudioFocus(audioFocusListener) }
            toast = "朗读失败：系统语音引擎没有接受这段文本"
            return
        }
        reading = true
        if (chunks.size > 1) toast = "正文较长，已分 ${chunks.size} 段连续朗读"
    }
    // 退到后台（onStop）就停：锁屏/切走还在念，既打扰也费电
    val readLifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(readLifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) stopRead()
        }
        readLifecycle.lifecycle.addObserver(obs)
        onDispose { readLifecycle.lifecycle.removeObserver(obs); stopRead() }
    }

    // 提示条用 Scaffold 标准 SnackbarHost：之前直接放内容层顶部被顶栏遮住看不见
    val snackbar = remember { androidx.compose.material3.SnackbarHostState() }
    LaunchedEffect(toast) {
        toast?.let { snackbar.showSnackbar(it); toast = null }
    }

    LaunchedEffect(id, loadKey) {
        val m = db.messages().byId(id)
        m0 = m
        if (m == null) { loading = false; return@LaunchedEffect }
        msg = m
        acc = db.accounts().byId(m.accountId)
        contact = db.contacts().byEmail(m.fromAddr)
        if (!m.isRead) {
            db.messages().setRead(id, true)
            com.rogan.cloudmail.mail.Badge.refresh(ctx)
            // 已读状态要回写服务器：以前只有「从列表点开」这一条路会回写，
            // 从通知、搜索、往来邮件点进来都只改本地，网页邮箱和其他设备上还是未读
            val a = acc
            if (a != null) launch {
                withContext(Dispatchers.IO) {
                    runCatching { MailService.markSeenOnServer(a, m.folder, m.uid) }
                }
            }
        }
        if (!m.loaded && acc != null) {
            loading = true
            // 鉴权过期/授权码被改/uid 非法时 loadFull 会抛异常，之前这里没兜住 → 直接闪退
            val loaded = withContext(Dispatchers.IO) {
                runCatching { MailService.loadFull(ctx, acc!!, m, db) }.getOrNull()
            }
            if (loaded != null) msg = loaded
            else toast = "正文加载失败，请检查该账号的密码/授权码是否仍然有效"
        }
        loading = false
    }

    val m = msg

    // 翻译正文：按段落翻，段落和译文一一对上，长邮件也不会被压成一整块。
    // 只把正文纯文本送出去（不动 HTML 结构），所以「原文」永远还在。
    // 翻译序号：连点「翻译/换引擎」时只认最后一次的结果，旧请求回来不会覆盖新译文（BUG-28 的防重入）
    var trSeq by remember { mutableIntStateOf(0) }

    fun runTranslate(tgt: String) {
        val my = ++trSeq
        val html = m?.let { htmlForWebView(it) }.orEmpty()
        trOpen = true
        trErr = ""
        trEngine = ""
        trHtml = null
        if (html.isBlank()) { trBusy = false; trPairs = emptyList(); trLayout = false; trErr = "这封邮件没有可翻译的正文"; return }
        trBusy = true
        scope.launch {
            // 原位翻译：只把可见文字段送出去翻，回来按原区间替换，排版一个像素都不变
            val res = withContext(Dispatchers.IO) { runCatching { Translate.translateHtml(html, tgt) } }
            if (my != trSeq) return@launch
            trBusy = false
            res.onSuccess { r ->
                trEngine = r.engine
                trFrom = r.fromLabel
                trTo = if (r.toCode.isNotBlank()) r.toCode else tgt
                trHtml = r.html
                trPairs = if (r.truncated)
                    r.pairs + ("" to "（正文较长，以上是前面部分的译文；点「原文」查看完整内容）") else r.pairs
            }.onFailure {
                // 失败时切到纯文字面板，那里有错误原因和重试按钮
                trLayout = false
                trErr = it.message ?: "翻译失败"
            }
        }
    }

    // 自动翻译：只在这封邮件正文真正落地后跑一次，且当前不是目标语言才翻
    LaunchedEffect(m?.id, m?.loaded) {
        val mm = m ?: return@LaunchedEffect
        if (trAutoDone || !mm.loaded || mm.bodyHtml.isBlank()) return@LaunchedEffect
        if (trOpen || !Translate.autoTranslate()) return@LaunchedEffect
        val plain = Translate.plainTextOf(mm.bodyHtml)
        if (plain.isBlank() || Translate.isAlready(plain, trTo)) return@LaunchedEffect
        trAutoDone = true
        runTranslate(trTo)
    }
    // 已读回执状态提到页面级：菜单「发送回执」和头部按钮共用，避免菜单发完头部还显示“发送回执”
    var mdnState by remember(m?.id) { mutableIntStateOf(if (m?.mdnSent == true) 2 else 0) }
    // 本地识别退订/日程/物流/可疑链接；只读正文，不联网。
    // 全文正则放 Dispatchers.Default 异步跑：大邮件打开不再先卡主线程几秒再显示。
    val smart by produceState<SmartBits>(initialValue = SmartBits(), m?.id, m?.bodyHtml) {
        value = withContext(Dispatchers.Default) {
            m?.let {
                SmartBits(
                    MailSmart.unsubscribeUrl(it),
                    MailSmart.event(it),
                    MailSmart.trackingNo(it),
                    MailSmart.suspicious(it)
                )
            } ?: SmartBits()
        }
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                // 标题位换成 置顶+分享 两个图标(与返回箭头留足间距不误触)：
                // 之前置顶文字按钮紧贴返回箭头，点返回常误触置顶；␣⋮ 折叠菜单里的置顶/分享也提到明面上，
                // 不用再展开菜单；标题「邮件详情」从正文头部已能看出，这里不再重复占位
                title = {
                    // 标题位只放主题，按钮全部挪到右侧：之前置顶/分享塞在标题行，右侧又有六个图标，
                    // 屏幕一窄标题行被压成 0 宽——收件邮件根本看不到置顶/分享，分享图标还被挤成一条细线
                    Text(
                        if (m == null) "邮件详情" else m.subject.ifBlank { "(无主题)" },
                        fontSize = 16.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 10.dp, end = 4.dp)
                    )
                },
                navigationIcon = { IconButton(onClick = { nav.safeBack() }) { Icon(Icons.Default.ArrowBack, "返回") } },
                actions = {
                    if (m != null) {
                        // 正文缩放：80→200，点一下换一档；长按弹完整选项
                        Box {
                            IconButton(onClick = { zoomMenu = true }) {
                                Icon(
                                    Icons.Default.FormatSize, "正文缩放",
                                    tint = if (textZoom != 100) Amber else MaterialTheme.colorScheme.onSurface
                                )
                            }
                            androidx.compose.material3.DropdownMenu(
                                expanded = zoomMenu, onDismissRequest = { zoomMenu = false }
                            ) {
                                Text(
                                    "字号 ${textZoom}%（也可以双指捏合缩放）",
                                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                                )
                                listOf(80, 90, 100, 115, 130, 150, 175, 200).forEach { z ->
                                    androidx.compose.material3.DropdownMenuItem(
                                        text = {
                                            Text(
                                                "$z%", fontSize = 13.sp,
                                                color = if (z == textZoom) Amber else MaterialTheme.colorScheme.onSurface,
                                                fontWeight = if (z == textZoom) FontWeight.SemiBold else FontWeight.Normal
                                            )
                                        },
                                        onClick = {
                                            textZoom = z
                                            Prefs.setInt("mail_text_zoom", z)
                                            zoomMenu = false
                                        }
                                    )
                                }
                                HorizontalDivider(color = InkLine)
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text("缩小一档", fontSize = 13.sp) },
                                    onClick = {
                                        textZoom = (textZoom - 10).coerceAtLeast(70)
                                        Prefs.setInt("mail_text_zoom", textZoom)
                                        zoomMenu = false
                                    }
                                )
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text("放大一档", fontSize = 13.sp) },
                                    onClick = {
                                        textZoom = (textZoom + 10).coerceAtMost(220)
                                        Prefs.setInt("mail_text_zoom", textZoom)
                                        zoomMenu = false
                                    }
                                )
                            }
                        }
                        IconButton(onClick = {
                            if (starBusy) return@IconButton
                            starBusy = true
                            val nv = !m.isStarred
                            scope.launch {
                                db.messages().setStar(m.id, nv)
                                msg = m.copy(isStarred = nv)
                                m0 = m0?.copy(isStarred = nv)
                                starBusy = false
                                // 星标写回服务器：网页端/其它设备也要亮起来
                                withContext(Dispatchers.IO) {
                                    db.accounts().byId(m.accountId)?.let { a ->
                                        MailService.setFlagOnServer(a, m.folder, m.uid, javax.mail.Flags.Flag.FLAGGED, nv)
                                    }
                                }
                            }
                        }) { Icon(if (m.isStarred) Icons.Default.Star else Icons.Default.StarBorder, "星标",
                            tint = if (m.isStarred) Amber else MaterialTheme.colorScheme.onSurface) }
                        // 置顶对每一封邮件都生效（收件/已发送/回收站都能钉住），不再只有已发送才有
                        IconButton(onClick = {
                            scope.launch {
                                val nv = if (m.pinnedAt > 0) 0L else System.currentTimeMillis()
                                db.messages().setPinned(m.id, nv)
                                msg = m.copy(pinnedAt = nv)
                                m0 = m0?.copy(pinnedAt = nv)
                                toast = if (nv > 0) "已置顶，会显示在列表最上面" else "已取消置顶"
                            }
                        }) {
                            Icon(Icons.Default.PushPin, if (m.pinnedAt > 0) "取消置顶" else "置顶",
                                tint = if (m.pinnedAt > 0) MaterialTheme.colorScheme.primary
                                       else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = if (m.pinnedAt > 0) Modifier.size(22.dp) else Modifier.size(22.dp).rotate(45f))
                        }
                        IconButton(onClick = {
                            scope.launch {
                                // 已发送邮件的「回复」应该回给全部收件人（原来只回第一个）
                                val to = if (m.folder == "SENT") m.toAddr else m.fromAddr
                                // 回复即标 \Answered（和 Gmail/QQ 网页端一致），并写回服务器，
                                // 「已回复」板块和网页端才是同一份事实
                                if (m.folder != "SENT" && !m.answered) {
                                    runCatching { db.messages().setAnswered(m.id, true) }
                                    runCatching {
                                        withContext(Dispatchers.IO) {
                                            db.accounts().byId(m.accountId)?.let { a ->
                                                MailService.setFlagOnServer(a, m.folder, m.uid, javax.mail.Flags.Flag.ANSWERED, true)
                                            }
                                        }
                                    }
                                }
                                nav.navigate("composeTo/$to?kind=reply")
                            }
                        }) { Icon(Icons.Default.Reply, "回复") }
                        IconButton(onClick = { nav.navigate("forward/${m.id}") }) { Icon(Icons.Default.Shortcut, "转发") }
                        var moreMenu by remember { mutableStateOf(false) }
                        IconButton(onClick = { moreMenu = true }) { Icon(Icons.Default.MoreVert, "更多操作") }
                        androidx.compose.material3.DropdownMenu(expanded = moreMenu,
                            onDismissRequest = { moreMenu = false }) {
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text("⏰ 设为日历提醒") },
                                onClick = { moreMenu = false; showCalReminder = true }
                            )
                            androidx.compose.material3.DropdownMenuItem(text = { Text("⤴ 分享 / 导出") },
                                onClick = { moreMenu = false; showShare = true })
                            if (m.folder == "SENT") {
                                androidx.compose.material3.DropdownMenuItem(text = { Text("✎ 再次编辑") },
                                    onClick = { moreMenu = false; nav.navigate("reedit/${m.id}") })
                                androidx.compose.material3.DropdownMenuItem(text = { Text("↩ 撤回") },
                                    onClick = { moreMenu = false; confirmRecall = true })
                            } else {
                                androidx.compose.material3.DropdownMenuItem(text = { Text("✉ 发送已读回执") },
                                    onClick = {
                                        moreMenu = false
                                        val a = acc
                                        if (a == null) toast = "该账号不存在" else scope.launch {
                                            val r = withContext(Dispatchers.IO) {
                                                MailService.sendReceiptOnDemand(ctx, a, m)
                                            }
                                            if (r.startsWith("已向")) {
                                                runCatching { db.messages().markMdnSent(m.id) }
                                                mdnState = 2
                                            } else mdnState = 0
                                            toast = r
                                        }
                                    })
                            }
                            androidx.compose.material3.DropdownMenuItem(text = {
                                Text(if (headSlim) "📖 展开头部信息" else "📖 只看正文（收起头部）")
                            }, onClick = { moreMenu = false; headSlim = !headSlim })
                            androidx.compose.material3.DropdownMenuItem(text = { Text("🗑 删除邮件") },
                                onClick = { moreMenu = false; confirmDelete = true })
                        }
                    }
                }
            )
        }
    ) { pad ->
        if (m == null) {
            // 加载占位：之前这里完全空白，从列表点进来那一瞬间像“点了没反应”；
            // 加载结束后仍为空（detail/0、邮件刚被删除/彻底清理）必须给结论，不能永远转圈
            Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) {
                if (loading) {
                    androidx.compose.material3.CircularProgressIndicator(Modifier.size(34.dp), strokeWidth = 3.dp)
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("这封邮件不存在或已被删除", color = CreamDim, fontSize = 14.sp)
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = { nav.safeBack() }) { Text("返回邮件列表") }
                    }
                }
            }
            return@Scaffold
        }
        Column(Modifier.padding(pad).fillMaxSize()) {
            // 头部信息：做成一块信笺卡，和列表里的卡片同一套圆角与描边
            Column(
                Modifier
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .fillMaxWidth()
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(18.dp))
                    .background(InkSurface)
                    .padding(horizontal = 14.dp, vertical = 12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(m.subject.ifBlank { "(无主题)" }, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Cream,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (m.size > 0) Text(fmtSize(m.size), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SenderAvatar(displayName(contact?.remark, m.fromAddr, m.fromName), m.fromAddr, 34.dp)
                    Column(Modifier.weight(1f).padding(start = 8.dp)) {
                        Text(displayName(contact?.remark, m.fromAddr, m.fromName) + " <" + m.fromAddr + ">",
                            fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${if (m.folder == "SENT") "发送至 " else ""}${m.toAddr}  ${fmtFull(m.date)}",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                // 功能按钮改成自动换行的 FlowRow(单独一行)：之前全挤在发件人那一行，
                // 发件人名字一长「稍后提醒」就被挤出屏幕外看不见(是布局裁掉了，功能还在)；
                // 现在一行放不下会自动折到下一行，备注/加联系人/标签/往来邮件/稍后提醒全部可见
                // 开了翻译就把整排功能按钮收起来：头部少两行，正文/译文可读区多出四五行
                if (!trOpen && !headSlim && !headOpen) { FlowRow(horizontalArrangement = Arrangement.spacedBy(0.dp),
                    modifier = Modifier.fillMaxWidth()) {
                    // 一键总结：放在信息区的工具行，不占顶栏、不会把标题/分享图标挤小；点开是底部抽屉
                    TextButton(onClick = { showSummary = true }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp)) {
                        Icon(Icons.Default.AutoAwesome, null, Modifier.size(14.dp), tint = Amber)
                        Text("一键总结", fontSize = 11.sp, color = Amber, modifier = Modifier.padding(start = 2.dp))
                    }
                    // 翻译：邮件是外语时一键出译文；再点一次回到原文
                    TextButton(onClick = {
                        if (trOpen) { trOpen = false } else { runTranslate(trTo) }
                    }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp)) {
                        Icon(Icons.Default.Translate, null, Modifier.size(14.dp), tint = Amber)
                        Text(if (trOpen) "看原文" else "翻译", fontSize = 11.sp, color = Amber, modifier = Modifier.padding(start = 2.dp))
                    }
                    // 朗读整封正文：和「一键总结」的朗读不同，这里读的是原文，不做摘要
                    TextButton(onClick = { toggleRead() }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp)) {
                        Icon(
                            if (reading) Icons.Default.Stop else Icons.Default.VolumeUp,
                            null, Modifier.size(14.dp),
                            tint = if (reading) Danger else Amber
                        )
                        Text(if (reading) "停止" else "朗读", fontSize = 11.sp,
                            color = if (reading) Danger else Amber, modifier = Modifier.padding(start = 2.dp))
                    }
                    // 按钮统一压缩高度(28dp)：之前默认高度太高，第二行按钮把邮件正文滑动区压矮
                    if (m.folder == "INBOX") {
                        TextButton(onClick = { showRemark = true }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            modifier = Modifier.height(28.dp)) {
                            Text(if (contact?.remark.isNullOrBlank()) "备注" else "改备注", fontSize = 11.sp)
                        }
                        OutlinedButton(onClick = {
                            scope.launch {
                                val c = db.contacts().byEmail(m.fromAddr)
                                if (c != null) nav.navigate("contactEdit/${c.id}")
                                else {
                                    // 只打开编辑页并预填，点「保存」才真正写库（以前先 insert 再跳转，等于点一下就多一个联系人）
                                    ContactDraft.email = m.fromAddr
                                    ContactDraft.name = m.fromName
                                    nav.navigate("contactEdit/-1")
                                }
                            }
                        }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            modifier = Modifier.height(28.dp)) { Text("加联系人", fontSize = 11.sp) }
                    }
                    // 标签入口：所有文件夹的邮件都可以打标签(可多选；没有标签时可直接新建并自动加入)
                    TextButton(onClick = { showLabels = true }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp)) {
                        Text("标签", fontSize = 11.sp)
                    }
                    // 往来邮件：一键查看和这个地址的全部往来(我发的+TA发的)
                    TextButton(onClick = {
                        val addr = if (m.folder == "SENT") m.toAddr.substringBefore(",").trim() else m.fromAddr
                        if (addr.isNotBlank()) nav.navigate("conv/" + android.net.Uri.encode(addr))
                    }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp)) {
                        Text("往来邮件", fontSize = 11.sp)
                    }
                    // 稍后提醒：到点后系统通知再把这封邮件提醒一遍(点击直达本邮件)
                    TextButton(onClick = { showRemind = true }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp)) {
                        Text("稍后提醒", fontSize = 11.sp)
                    }
                    // —— 本地智能识别：识别不到就不显示，不堆无意义按钮 ——
                    smart.unsub?.let { url ->
                        TextButton(onClick = { nav.navigate("browser/" + android.net.Uri.encode(url)) },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            modifier = Modifier.height(28.dp)) { Text("一键退订", fontSize = 11.sp, color = Amber) }
                    }
                    smart.event?.let { e ->
                        TextButton(onClick = { MailSmart.addToCalendar(ctx, e) },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            modifier = Modifier.height(28.dp)) { Text("添加到日历", fontSize = 11.sp, color = Amber) }
                    }
                    smart.tracking?.let { no ->
                        TextButton(onClick = { nav.navigate("browser/" + android.net.Uri.encode(MailSmart.trackingUrl(no))) },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            modifier = Modifier.height(28.dp)) { Text("查物流", fontSize = 11.sp, color = Amber) }
                    }
                    if (m.folder == "INBOX") {
                        val replyTo = m.fromAddr
                        listOf("好的，收到" to "好的，收到。", "稍后回复你" to "收到，我稍后回复你。", "谢谢" to "谢谢！").forEach { (label, body) ->
                            TextButton(onClick = {
                                ComposeSeedBridge.push(com.rogan.cloudmail.data.ComposeSeed(
                                    to = listOf(replyTo), subject = "Re: " + m.subject, body = body))
                                nav.navigate("compose") { launchSingleTop = true }
                            }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                modifier = Modifier.height(28.dp)) { Text(label, fontSize = 11.sp, color = Sage) }
                        }
                    }
                }
                }
                // 收件人/抄送：默认折叠成一行，不挤占头部；点“展开”看完整收件人/抄送详情，
                // 保证下方正文浏览区始终足够大
                // 已发送的邮件同样显示收件人行：之前排除了 SENT，自己发给自己时只看到抄送看不到收件人
                val hasToLine = m.toAddr.isNotBlank()
                val hasCcLine = m.ccAddr.isNotBlank()
                if (!trOpen && !headSlim && (hasToLine || hasCcLine)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            if (headOpen) {
                                if (hasToLine) Text("收件人：${m.toAddr}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (hasCcLine) Text("抄送：${m.ccAddr}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else {
                                Text(if (hasToLine) "收件人：${m.toAddr}" + (if (hasCcLine) " 等" else "") else "抄送：${m.ccAddr}",
                                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        TextButton(onClick = { headOpen = !headOpen }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                            modifier = Modifier.height(28.dp)) {
                            Text(if (headOpen) "收起 ▴" else "展开 ▾", fontSize = 11.sp)
                        }
                    }
                }
                // 节日模板发出去的邮件：正文带节日插画，这里给一个「播放节日动画」入口
                val festTag = remember(m.attachmentsJson) {
                    AttInfo.fromJson(m.attachmentsJson).firstOrNull { it.cid.startsWith("fest_") }
                        ?.cid?.removePrefix("fest_")
                }
                val fest = remember(festTag) { festivalByTag(festTag) }
                if (fest != null && !headSlim) {
                    TextButton(onClick = { mdnEggFest = fest }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp)) {
                        Text("${fest.emoji} 播放节日动画", fontSize = 11.sp)
                    }
                }
                // 分类标签：安全提醒优先于“广告”；诈骗广告单独提示。旧版本把带退订头的
                // QQ 邮箱安全提醒也标成广告，这里按主题/发件人/正文再纠一次，保证读信页与通知一致。
                val riskAlert = remember(m.id, m.subject, m.fromName, m.fromAddr, m.bodyHtml) {
                    MailClassify.riskAlert(m.subject, m.fromName, m.fromAddr, m.bodyHtml)
                }
                val fraudHint = remember(m.id, m.subject, m.bodyHtml) {
                    MailClassify.fraudHint(m.subject, m.bodyHtml)
                }
                when {
                    smart.suspicious && m.isAd -> Text("此邮件疑似诈骗广告：请勿点击链接或转账",
                        fontSize = 11.sp, color = Danger, fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(top = 2.dp))
                    m.isAd && !riskAlert -> Text("此邮件疑似广告邮件", fontSize = 11.sp, color = Amber,
                        modifier = Modifier.padding(top = 2.dp))
                    riskAlert -> Text("安全提醒邮件（非广告）：请优先核实发件人，不要点陌生链接",
                        fontSize = 11.sp, color = Amber, modifier = Modifier.padding(top = 2.dp))
                    fraudHint -> Text("风险提示：邮件提到下载软件/转账/提供验证码等，请先核实",
                        fontSize = 11.sp, color = Amber, modifier = Modifier.padding(top = 2.dp))
                }
                if (smart.suspicious) {
                    Text("⚠ 安全提醒：这封邮件提到账号/密码/验证码，但正文里的链接不属于发件人域名。" +
                            "不要点陌生链接，更不要在网页里输入密码；需要办理请从官方 App 进入。",
                        fontSize = 11.5.sp, color = Danger, fontWeight = FontWeight.Medium, lineHeight = 17.sp,
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                            .background(Danger.copy(alpha = 0.10f))
                            .padding(horizontal = 10.dp, vertical = 7.dp))
                }
                // 退信提示(判断逻辑与列表/通知共用同一个函数，保证三处一致)；
                // 并解析退信正文给出具体失败原因(域名不存在/地址不存在/已满/被拒收…)
                if (isBounceMail(m.fromAddr, m.subject)) {
                    // 紧凑横幅：默认只占 2 行，点一下展开全部原因；不把正文滑动区挤得只剩一小块
                    var bounceOpen by remember(m.id) { mutableStateOf(false) }
                    val reason = remember(m.id, m.bodyHtml) {
                        bounceReason(m.snippet + " " + m.bodyHtml.take(8000))
                    }
                    val fa = remember(m.id, m.bodyHtml) {
                        bounceFailedAddr(m.snippet + " " + m.bodyHtml.take(8000))
                    }
                    Text(buildString {
                        append("⚠ 退信：邮件未真正送达。原因：$reason")
                        if (fa != null) append("｜失败地址：$fa")
                    }, fontSize = 12.sp, color = Danger, fontWeight = FontWeight.Bold,
                        maxLines = if (bounceOpen) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().clickable { bounceOpen = !bounceOpen }
                            .padding(top = 4.dp))
                    Text(if (bounceOpen) "收起 ▴(下方正文是服务器退信原文)" else "展开详情 ▾",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable { bounceOpen = !bounceOpen }.padding(top = 1.dp))
                }
                // 对方真的要求了已读回执（Disposition-Notification-To 存在）才提示：
                // 以前只有点「⋮ → 发送已读回执」才知道对方要没要求，用户根本不知道有这件事
                if (m.folder != "SENT" && m.mdnAddr.isNotBlank()) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.MarkEmailRead, null, Modifier.size(16.dp), tint = Amber)
                        Text(
                            when (mdnState) {
                                1 -> "正在发送已读回执…"
                                2 -> "回执已发出（对方是否阅读由对方客户端决定）"
                                else -> "对方希望收到已读回执"
                            },
                            fontSize = 12.sp, color = if (mdnState == 2) Sage else Amber,
                            modifier = Modifier.weight(1f).padding(start = 6.dp)
                        )
                        if (mdnState == 0) TextButton(
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            onClick = {
                                val a = acc ?: return@TextButton
                                mdnState = 1
                                scope.launch {
                                    val r = withContext(Dispatchers.IO) {
                                        runCatching {
                                            MailService.sendReceiptOnDemand(ctx, a, msg ?: m)
                                        }.getOrElse { "发送回执失败：${it.message ?: "网络不可用"}" }
                                    }
                                    mdnState = if (r.startsWith("已向")) 2 else 0
                                    if (mdnState == 2) runCatching { db.messages().markMdnSent(m.id) }
                                    toast = r
                                }
                            }
                        ) { Text("发送回执", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                    }
                }
            }
            HorizontalDivider()
            // 原位译文时的一条细工具条：不占地方，随时能切对照/换语言/回原文
            if (trOpen && trLayout) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Translate, null, Modifier.size(14.dp), tint = Amber)
                    Text(
                        if (trBusy) "正在翻译…"
                        else "译文 · " + Translate.engineShort(trEngine) + " · " + Translate.langLabel(trTo),
                        fontSize = 11.5.sp, color = Amber,
                        modifier = Modifier.weight(1f).padding(start = 6.dp),
                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                    )
                    TextButton(onClick = { trLayout = false },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp)) { Text("对照", fontSize = 11.sp) }
                    TextButton(onClick = { pickTrLang = true },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp)) { Text("换语言", fontSize = 11.sp) }
                    TextButton(onClick = { trOpen = false },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp)) { Text("原文", fontSize = 11.sp, color = CreamDim) }
                }
            }
            // 加载中不显示“无正文内容”(避免误以为邮件没内容)：正文拉取完成前显示加载状态，
            // 只有确实加载完且正文为空才显示“无正文内容”
            // 正文 HTML 要跑 5 遍全文正则替换：营销邮件几 MB 时在组合线程直接卡住开信（BUG-20）
            val baseHtmlState = androidx.compose.runtime.produceState("", m.id, m.bodyHtml, m.loaded) {
                value = withContext(Dispatchers.Default) { runCatching { htmlForWebView(m) }.getOrDefault("") }
            }
            val baseHtml = baseHtmlState.value
            // 译文模式下直接加载「文字已替换成译文」的 HTML：还是原来的排版，不是另开一个纯文本页
            val html = if (trOpen && trLayout && trHtml != null) trHtml!! else baseHtml
            // 远程图片默认不自动加载：营销邮件常埋 1x1 追踪像素，加载即暴露 IP/打开时间。
            // 只有正文里出现 http(s) 图片时才需要拦截；纯本机内嵌图片不受影响。
            val remoteState = androidx.compose.runtime.produceState(false, html) {
                value = withContext(Dispatchers.Default) {
                // 追踪像素不只藏在 <img src>：iframe/video/svg/object 的远端资源、CSS 的 @import、
                // background-image 都能在加载时把 IP/打开时间送出去（BUG-13）
                Regex(
                    "(?i)(" +
                        "<(?:img|iframe|video|audio|source|object|embed|svg|link|track)\\b[^>]*" +
                        "\\b(?:src|href|poster|data-src|srcset|xlink:href|background)\\s*=\\s*[\"']?https?://" +
                        // 老式营销邮件最经典的埋点是 <td background="…">：标签名不在上面列表里，
                        // 以前直接漏判 → 追踪像素静默加载、连「已拦截」横幅都不出现（BUG-11）
                        "|\\bbackground\\s*=\\s*[\"']?https?://" +
                        // <base href="http://…"> 配相对路径 <img src="pixel.gif"> 同样能绕过
                        "|<base\\b[^>]*\\bhref\\s*=\\s*[\"']?https?://" +
                        "|url\\(\\s*[\"']?https?://" +
                        "|@import\\s+[\"']?https?://" +
                        ")"
                ).containsMatchIn(html)
                }
            }
            val hasRemoteImages = remoteState.value
            var allowRemoteImages by remember(m.id, hasRemoteImages) {
                mutableStateOf(!hasRemoteImages || Prefs.getBool("remote_images_auto", false))
            }
            // WebView 常驻不拆装：之前“加载中/失败/正文”三个分支互切会整体销毁重建视图，
            // 只用透明度和覆盖层控制显示，消除闪白
            Box(Modifier.fillMaxWidth().weight(1f)) {
                androidx.compose.runtime.key(loadKey) {
                androidx.compose.ui.viewinterop.AndroidView(
                factory = { viewCtx ->
                    MailWebView(viewCtx).apply {
                        // 长按正文选中文字后，系统浮条上会有「复制/全选/粘贴」；
                        // 这里再追加「分享 / 搜索 / 写邮件」，选中文字直接能用（JS 仍保持关闭）
                        onSelectionAction = { text, act ->
                            when (act) {
                                MailWebView.SelAction.SHARE -> runCatching {
                                    val send = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, text)
                                        putExtra(Intent.EXTRA_SUBJECT, m.subject.ifBlank { "来自缘由邮箱的邮件片段" })
                                    }
                                    viewCtx.startActivity(
                                        Intent.createChooser(send, "分享选中文字").apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                    )
                                }
                                MailWebView.SelAction.SEARCH -> runCatching {
                                    // 用设置里选定的搜索引擎，直接进内置浏览器搜索这段文字
                                    val url = com.rogan.cloudmail.data.SearchIntent.buildUrl(
                                        com.rogan.cloudmail.data.SearchIntent.defaultEngine(), text
                                    )
                                    nav.navigate("browser/" + android.net.Uri.encode(url))
                                }
                                MailWebView.SelAction.COMPOSE -> runCatching {
                                    // 选中文字直接填进正文，收件人留空由用户填
                                    ComposeSeedBridge.push(
                                        com.rogan.cloudmail.data.ComposeSeed(body = text)
                                    )
                                    nav.navigate("compose")
                                }
                            }
                        }
                        settings.javaScriptEnabled = false
                        settings.allowFileAccess = true
                        settings.domStorageEnabled = true
                        settings.loadsImagesAutomatically = true
                        // 默认拦截 http(s) 图片请求；本机 file:// 内嵌图仍正常显示
                        settings.blockNetworkLoads = !allowRemoteImages
                        // 邮件里的图片常是 http://：file:// 基址下默认会被当混合内容拦掉，这里放开，避免整封图裂
                        runCatching {
                            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                        }
                        settings.loadWithOverviewMode = true
                        settings.useWideViewPort = true
                        // 双指缩放：宽表格、大图、长截图邮件可以自己放大缩小看
                        runCatching {
                            settings.setSupportZoom(true)
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false   // 用双指，不要那两个 +/- 按钮
                            settings.setSupportMultipleWindows(false)
                        }
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        webViewClient = object : android.webkit.WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: android.webkit.WebView, url: String): Boolean {
                                when {
                                    // 邮件里的链接默认用内置浏览器打开：不跳出 APP，返回键即回到邮件正文
                                    url.startsWith("http://") || url.startsWith("https://") -> {
                                        nav.navigate("browser/" + android.net.Uri.encode(url))
                                        return true
                                    }
                            // 只放行打电话/发短信/发邮件这类用户明确预期的协议。
                                    // 以前任何协议都直接 startActivity：一封恶意邮件里的
                                    // intent:// 或自定义 scheme 就能静默把用户带进任意 App（BUG-29）
                                    else -> {
                                        val scheme = runCatching {
                                            android.net.Uri.parse(url).scheme?.lowercase()
                                        }.getOrNull().orEmpty()
                                        if (scheme in setOf("tel", "mailto", "sms", "smsto", "geo")) {
                                            runCatching {
                                                viewCtx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                                            }
                                        } else {
                                            runCatching {
                                                android.widget.Toast.makeText(
                                                    viewCtx, "已拦截：这封邮件里的 $scheme 链接会打开其他应用，请确认来源后再打开",
                                                    android.widget.Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        }
                                        return true
                                    }
                                }
                            }
                            // S-03：只允许加载 APP 自己的 assets 与私有目录里的资源。
                            // 邮件正文 HTML 是不可信内容，之前 allowFileAccess=true 时它可以引用
                            // 本机任意 file:// 路径（/data/data/... 下的附件、其它缓存）。这里在拦截层
                            // 把越界的 file:// 请求直接挡掉，正常的内嵌图片不受影响。
                            override fun shouldInterceptRequest(
                                view: android.webkit.WebView,
                                request: android.webkit.WebResourceRequest?
                            ): android.webkit.WebResourceResponse? {
                                val u = request?.url?.toString().orEmpty()
                                if (u.startsWith("file://")) {
                                    val allowedAsset = u.startsWith("file:///android_asset/")
                                    val f = runCatching { java.io.File(java.net.URI(u)) }.getOrNull()
                                    // 只放行「这封邮件自己的附件目录」：以前整个 filesDir 都放行，
                                    // 一封恶意邮件可以内嵌另一封邮件的 att/<id>/ 图片，诱导「保存到相册」把隐私附件带出沙盒（BUG-21）
                                    val ownDir = java.io.File(viewCtx.filesDir, "att/${m.id}").absolutePath
                                    val allowedFile = f != null && f.absolutePath.startsWith(ownDir + java.io.File.separator)
                                    if (!allowedAsset && !allowedFile) {
                                        return android.webkit.WebResourceResponse(
                                            "text/plain", "utf-8",
                                            java.io.ByteArrayInputStream(ByteArray(0))
                                        )
                                    }
                                }
                                return null
                            }

                            // 渲染进程崩溃时接管：不让系统杀掉整个 APP，恢复后位置不丢
                            override fun onRenderProcessGone(view: android.webkit.WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                                runCatching {
                                    (view.parent as? android.view.ViewGroup)?.removeView(view)
                                    view.destroy()
                                }
                                loadKey++
                                return true
                            }
                        }
                        // 点击正文中的图片 → 全屏预览/保存。
                        // 必须用 GestureDetector 的 onSingleTapConfirmed：之前直接监听 ACTION_UP，
                        // 滑动浏览正文抬手时只要手指落在图片上就会误弹预览，严重影响浏览
                        val wv = this
                        val gd = android.view.GestureDetector(viewCtx, object : android.view.GestureDetector.SimpleOnGestureListener() {
                            override fun onSingleTapConfirmed(e: android.view.MotionEvent): Boolean {
                                // WebView 已被 onRelease destroy 后，getHitTestResult() 会在厂商内核里
                                // 空指针崩溃（用户上报的 MessageDetailScreen.kt:508）。这里必须容错。
                                val hr = runCatching { wv.getHitTestResult() }.getOrNull() ?: return false
                                if (hr.type == android.webkit.WebView.HitTestResult.IMAGE_TYPE ||
                                    hr.type == android.webkit.WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
                                    val src = hr.extra ?: return false
                                    val f = File(src.removePrefix("file://").substringBefore("?"))
                                    if (f.exists()) { showImg = f; return true }
                                }
                                return false
                            }
                        })
                        setOnTouchListener { _, ev ->
                            gd.onTouchEvent(ev)
                            false
                        }
                        // 实时记录正文滚动位置：预览/浏览器返回后恢复到原位置
                        setOnScrollChangeListener { v, _, _, _, _ ->
                            bodyScrollY = v.scrollY
                        }
                        bodyWebView = this
                    }
                },
                update = { wv ->
                    // 用户在正文顶部点了「显示图片」：放开网络加载后必须重新灌入同一份 HTML。
                    // 这里绝对不能用 wv.reload()：正文是 loadDataWithBaseURL 灌进来的，
                    // reload 会去重新加载「基址」file:///android_asset/（那是一个目录、不是网页），
                    // 结果就是整页变黑、什么都没有（BUG-67）。改成 loadDataWithBaseURL + 恢复滚动位置。
                    val block = !allowRemoteImages
                    var needReload = false
                    if (wv.settings.blockNetworkLoads != block) {
                        wv.settings.blockNetworkLoads = block
                        needReload = true
                    }
                    // 只在正文真正变化时才重载：之前弹窗开关等任何重组都会 loadDataWithBaseURL 导致回到顶部
                    if (wv.tag != html || needReload) {
                        wv.tag = html
                        wv.loadDataWithBaseURL("file:///android_asset/", html, "text/html", "utf-8", null)
                        // 页面重建后恢复之前的阅读位置
                        wv.postDelayed({ runCatching { wv.scrollTo(0, bodyScrollY) } }, 250)
                    }
                    // textZoom 直接改字号缩放：不需要重载 HTML，也不会把阅读位置弄丢
                    if (wv.settings.textZoom != textZoom) {
                        runCatching { wv.settings.textZoom = textZoom }
                    }
                    wv.alpha = if (loading || !m.loaded || (trOpen && !trLayout)) 0f else 1f
                },
                // Compose 销毁 AndroidView 不会自动 destroy WebView：之前退出邮件详情后
                // 渲染进程和正文 HTML 还常驻（尤其大邮件），反复进出会越积越多。
                onRelease = { wv ->
                    if (bodyWebView === wv) bodyWebView = null
                    runCatching {
                        wv.stopLoading()
                        wv.loadUrl("about:blank")
                        wv.removeAllViews()
                        wv.destroy()
                    }
                },
                modifier = Modifier.fillMaxSize())
                }
                if (!allowRemoteImages && hasRemoteImages && m.loaded && !trOpen) {
                    // 不自动请求远程图片；用户主动点一下才加载。只影响当前邮件，不改全局设置。
                    // 铺满整行、文案单行不折行：之前窄屏上「显示图片」会被折成「显示图/片」两行
                    Surface(
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                        shape = RoundedCornerShape(14.dp),
                        tonalElevation = 2.dp,
                        modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(10.dp)
                    ) {
                        Row(
                            Modifier.padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("远程图片已拦截，保护隐私", fontSize = 11.5.sp, color = CreamDim,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            TextButton(
                                onClick = { allowRemoteImages = true },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) { Text("显示图片", fontSize = 12.sp, color = Amber, fontWeight = FontWeight.Bold,
                                maxLines = 1, softWrap = false) }
                        }
                    }
                }
                if (loading) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            androidx.compose.material3.CircularProgressIndicator(Modifier.size(36.dp), strokeWidth = 3.dp)
                            Spacer(Modifier.height(12.dp))
                            Text("正在加载邮件内容…", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else if (!m.loaded) {
                    // 拉取失败(网络抖动/连接被服务器断开)：给出明确状态和一键重试，不再无限转圈
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("正文加载失败，可能是网络波动", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(10.dp))
                            Button(onClick = { loading = true; loadKey++ }) { Text("重新加载") }
                        }
                    }
                }
                // 译文面板盖在正文之上（不销毁 WebView）：点「原文」立刻回到原来的阅读位置
                if (trOpen && !trLayout) {
                    TranslatePanel(
                        fromLabel = trFrom,
                        toLabel = Translate.langLabel(trTo),
                        engineLabel = Translate.engineShort(trEngine),
                        loading = trBusy,
                        error = trErr,
                        bilingual = trBilingual,
                        pairs = trPairs,
                        onBilingual = { trBilingual = it; Translate.setBilingual(it) },
                        onChangeTarget = { pickTrLang = true },
                        onRetry = { runTranslate(trTo) },
                        onClose = { trOpen = false; trLayout = true }
                    )
                }
            }
            // 附件区：默认折叠成一行，不再挤占正文浏览区(附件多时正文区域明显变小)；
            // 点一下展开完整列表，再点收起
            // 名片头像（发信时随名片内嵌的那张图）不是用户上传的附件：
            // 它只该出现在名片卡里，以前会被当成普通附件列在「附件(1) avatar.jpg」里，让人以为多传了东西
            var attRev by remember(m.id) { mutableIntStateOf(0) }
            var attBusy by remember(m.id) { mutableStateOf("") }
            var attBusyName by remember(m.id) { mutableStateOf("") }
            // 读信页附件也要有真实进度和取消：原来只有一个最长 45 秒的无声转圈，
            // 且 attBusy 非空时点其他附件直接 return，用户看到的就是「眼睛/分享/下载全没反应」
            var attProg by remember(m.id) { mutableFloatStateOf(-1f) }
            var attCopied by remember(m.id) { mutableLongStateOf(0L) }
            var attTotal by remember(m.id) { mutableLongStateOf(-1L) }
            var attControl by remember(m.id) { mutableStateOf<com.rogan.cloudmail.mail.MailService.DownloadControl?>(null) }
            // rawAtts 保留「未过滤」的原始顺序：老数据 idx=-1 时，服务器 collectParts 也是按
            // 原始部件顺序排的。以前拿过滤后的 atts.indexOf 去定位，前面有名片头像/内嵌图时
            // 会把 PDF 下载成头像。这里按对象身份回到原始列表取真实下标。
            val rawAtts = remember(m.attachmentsJson, attRev) {
                AttInfo.fromJson(m.attachmentsJson)
            }
            val atts = remember(rawAtts) {
                rawAtts.filterNot {
                    it.cid == com.rogan.cloudmail.mail.SendWorker.CARD_AVATAR_CID
                }.filterNot {
                    // 正文里已经用 cid 直接显示的图片，不再在「附件」里重复列一遍
                    it.isInline && it.cid.isNotBlank() && m.bodyHtml.contains("cid:${it.cid}")
                }
            }
            // 大附件打开正文时只记了元数据（path 为空），点开/预览/保存时再单独下载这一个
            fun withAtt(a: AttInfo, action: (AttInfo) -> Unit) {
                val local = a.path.takeIf { it.isNotBlank() }?.let { File(it) }
                if (local != null && local.exists() && local.length() > 0L) { action(a); return }
                val aAcc = acc
                if (aAcc == null) { toast = "账号信息还没加载好，请稍后再点一次"; return }
                // 忙态按 attKey（含 idx）精确匹配：一封邮件里两个同名附件（同名 PDF 改版重发很常见）
                // 以前按文件名匹配，两行会同时显示进度/取消，第二个永远下不动（BUG-29）
                val myKey = "att:${m.id}:${a.idx}:${a.name}"
                if (attBusy.isNotBlank()) {
                    toast = if (attBusy == myKey) "正在下载「${a.name}」…" else "正在下载「${attBusyName}」，请稍候或先取消"
                    return
                }
                attBusy = myKey
                attBusyName = a.name
                attProg = 0f; attCopied = 0L; attTotal = a.size.takeIf { it > 0 }?.toLong() ?: -1L
                val control = com.rogan.cloudmail.mail.MailService.DownloadControl()
                attControl = control
                val attKey = myKey
                com.rogan.cloudmail.mail.AttachmentTasks.register(attKey, control)
                com.rogan.cloudmail.mail.AttachmentTasks.progress(ctx, attKey, a.name, 0L, a.size.takeIf { it > 0 } ?: -1L)
                // 进程级协程：以前挂在页面 scope 上，退出详情页就被取消——下载中断、进度通知成孤儿
                // （ongoing 撤不掉、「取消下载」按钮失灵、完成/失败通知永远不来）（BUG-13）
                kotlinx.coroutines.GlobalScope.launch {
                    try {
                        val idx = if (a.idx >= 0) a.idx else {
                            val p = rawAtts.indexOfFirst { it === a }
                            if (p >= 0) p else rawAtts.indexOfFirst { it.name == a.name && it.cid == a.cid }
                        }
                        var timedOut = false
                        val got = withContext(Dispatchers.IO) {
                            runCatching {
                                kotlinx.coroutines.withTimeout(180_000) {
                                    MailService.fetchAttachment(
                                        ctx, aAcc, m, idx, db, a.name,
                                        onProgress = { copied, total ->
                                            attCopied = copied; attTotal = total
                                            attProg = if (total > 0) (copied.toFloat() / total).coerceIn(0f, 1f) else -1f
                                            com.rogan.cloudmail.mail.AttachmentTasks.progress(ctx, attKey, a.name, copied, total)
                                        },
                                        control = control
                                    )
                                }
                            }.onFailure {
                                if (it is kotlinx.coroutines.TimeoutCancellationException) timedOut = true
                            }.getOrNull()
                        }
                        // 超时只取消协程不会打断阻塞读：必须显式关流，否则它会在后台把整包下完，
                        // 既占住账号锁又因为已取消的 Job 写不了库，下次重试还要整包重下（BUG-04）
                        if (timedOut) control.cancel()
                        if (control.cancelled) {
                            toast = if (timedOut) "附件下载超时（已等 3 分钟）：网络较慢或服务器不支持按需下载，可重试"
                            else "已取消下载「${a.name}」"
                            com.rogan.cloudmail.mail.AttachmentTasks.cancelled(ctx, attKey)
                        } else if (got == null || got.path.isBlank() || !File(got.path).exists() || File(got.path).length() == 0L) {
                            toast = "附件下载失败或超时，请检查网络/账号授权码，或点「打开」交给其他应用"
                            com.rogan.cloudmail.mail.AttachmentTasks.failed(ctx, attKey, a.name, "网络中断或服务器拒绝")
                        } else {
                            // 下完在状态栏留一条「完成」：APK 可直接点「立即安装」
                            com.rogan.cloudmail.mail.AttachmentTasks.done(ctx, attKey, got.name, got.path, got.mime)
                            // 把数据库里的新附件路径读回页面状态，否则下次点击仍认为没下载
                            db.messages().byId(m.id)?.let { msg = it }
                            attRev++
                            action(got)
                        }
                    } finally {
                        com.rogan.cloudmail.mail.AttachmentTasks.unregister(attKey)
                        // 只有自己还是当前那个下载时才清 UI，避免把后来发起的下载状态抹掉
                        if (attBusy == attKey) {
                            attBusy = ""; attBusyName = ""; attProg = -1f; attControl = null
                        }
                    }
                }
            }
            if (atts.isNotEmpty()) {
                HorizontalDivider()
                var attOpen by remember(m.id) { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().clickable { attOpen = !attOpen }.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.AttachFile, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                    Text("附件 (${atts.size})", fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp))
                    Spacer(Modifier.weight(1f))
                    Text(if (attOpen) "收起 ▴" else "展开 ▾", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                }
                if (attOpen) {
                    // 附件列表要自成一块「卡片」：以前它没有底色、直接贴在正文 WebView 下面，
                    // 正文大字号 + 附件文件名/大小/按钮叠在一起，看起来像文字互相穿透。
                    // 现在给独立的墨色卡片背景 + 描边 + 圆角，并限制最大高度内部滚动，
                    // 附件再多也不会把正文挤到看不见。
                    Column(
                        Modifier
                            .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
                            .heightIn(max = 260.dp)
                            .verticalScroll(androidx.compose.foundation.rememberScrollState())
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        atts.forEach { a ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable {
                                        withAtt(a) { got ->
                                            if (attKind(got.name, got.mime, got.path) == AttKind.APK) {
                                                val hint = FileOps.splitPackageHint(got.path)
                                                if (hint != null) toast = hint
                                                else if (!FileOps.installApk(ctx, got.path))
                                                    toast = "无法打开系统安装器，请检查是否允许缘由安装未知应用"
                                            } else previewAtt = got
                                        }
                                    }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val ak = attKind(a.name, a.mime, a.path)
                                val aFile = File(a.path)
                                val aExists = a.path.isNotBlank() && aFile.exists() && aFile.length() > 0L
                                if (aExists && ak == AttKind.IMAGE) {
                                    // 图片附件显示真实缩略图：一眼知道是哪张图，找不到文件才退回图标
                                    coil.compose.AsyncImage(
                                        model = aFile, contentDescription = a.name,
                                        modifier = Modifier.size(38.dp).clip(RoundedCornerShape(8.dp)),
                                        contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                                } else if (aExists && ak == AttKind.VIDEO) {
                                    VideoThumb(a.path, Modifier.size(38.dp).clip(RoundedCornerShape(8.dp)))
                                } else if (aExists && ak == AttKind.AUDIO) {
                                    AudioCover(a.path, Modifier.size(38.dp).clip(RoundedCornerShape(8.dp)))
                                } else if (aExists && ak == AttKind.APK) {
                                    ApkIcon(a.path, Modifier.size(38.dp).clip(RoundedCornerShape(8.dp)))
                                } else Icon(
                                    attIcon(ak), null, tint = attTint(ak), modifier = Modifier.size(24.dp))
                                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                    Text(a.name, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val sz = File(a.path).takeIf { it.exists() }?.length()
                                    // 副标题也压成一行：文件名很长时以前会折成三四行、右边按钮被挤成一竖列，
                                    // 整行高度忽高忽低、留一大片空白
                                    Text("${sz?.let { fmtSize(it) } ?: if (a.size > 0) fmtSize(a.size) + " · 点开下载" else "未知大小"} · ${a.mime.substringAfter('/', "file")}" +
                                            if (a.dur > 0) " · 时长 ${a.dur / 60}分${a.dur % 60}秒" else "",
                                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                // 正在下载这个附件：显示真实字节进度 + 取消，而不是无限转圈
                                if (attBusy == "att:${m.id}:${a.idx}:${a.name}") {
                                    Column(Modifier.width(74.dp).padding(start = 4.dp)) {
                                        if (attProg >= 0f) {
                                            androidx.compose.material3.LinearProgressIndicator(
                                                progress = { attProg }, modifier = Modifier.fillMaxWidth().height(4.dp))
                                            Text("${(attProg * 100).toInt()}%", fontSize = 9.sp, color = Amber)
                                        } else {
                                            androidx.compose.material3.LinearProgressIndicator(
                                                modifier = Modifier.fillMaxWidth().height(4.dp))
                                            Text(
                                                if (attCopied > 0) fmtSize(attCopied) + (if (attTotal > 0) "/" + fmtSize(attTotal) else "") else "连接中…",
                                                fontSize = 9.sp, color = Amber, maxLines = 1)
                                        }
                                    }
                                }
                                // 操作改成紧凑图标按钮：三个文字按钮在窄屏上必然折行，图标固定 32dp 不会变形
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (attBusy == "att:${m.id}:${a.idx}:${a.name}") {
                                        IconButton(onClick = { attControl?.cancel() }, modifier = Modifier.size(32.dp)) {
                                            Icon(Icons.Default.Close, "取消下载", Modifier.size(18.dp), tint = Danger)
                                        }
                                    } else {
                                    IconButton(onClick = { withAtt(a) { previewAtt = it } }, modifier = Modifier.size(32.dp)) {
                                        Icon(Icons.Default.Visibility, "预览", Modifier.size(17.dp), tint = Amber)
                                    }
                                    IconButton(onClick = { withAtt(a) { got ->
                                        if (attKind(got.name, got.mime, got.path) == AttKind.APK) {
                                            val hint = FileOps.splitPackageHint(got.path)
                                            if (hint != null) toast = hint
                                            else if (!FileOps.installApk(ctx, got.path)) toast = "无法打开系统安装器，请检查安装未知应用权限"
                                        } else if (!openWithProvider(ctx, File(got.path), got.mime, got.name)) {
                                            toast = "没有应用能打开「${got.name}」，请先保存到下载目录"
                                        }
                                    } }, modifier = Modifier.size(32.dp)) {
                                        Icon(if (attKind(a.name, a.mime, a.path) == AttKind.APK) Icons.Default.Android else Icons.Default.OpenInNew,
                                            if (attKind(a.name, a.mime, a.path) == AttKind.APK) "安装" else "打开",
                                            Modifier.size(17.dp), tint = Amber)
                                    }
                                    IconButton(onClick = {
                                        withAtt(a) { got ->
                                            scope.launch(Dispatchers.IO) {
                                                val saved = ShareUtils.saveToDownloads(ctx, File(got.path), got.mime, got.name)
                                                withContext(Dispatchers.Main) { toast = saved }
                                            }
                                        }
                                    }, modifier = Modifier.size(32.dp)) {
                                        Icon(Icons.Default.SaveAlt, "保存", Modifier.size(17.dp), tint = Amber)
                                    }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        // 附件就地预览：录音直接播、图片直接看、视频直接放，不用再选别的应用
        previewAtt?.let { a ->
            AttachmentPreviewDialog(
                att = a,
                onDismiss = { previewAtt = null },
                onOpenExternal = {
                    if (!openWithProvider(ctx, File(a.path), a.mime, a.name))
                        toast = "没有应用能打开「${a.name}」，请先保存到下载目录"
                }
            )
        }
        mdnEggFest?.let { f -> com.rogan.cloudmail.ui.FestivalEggDialog(f) { mdnEggFest = null } }
        previewLong?.let { f ->
            androidx.compose.ui.window.Dialog(onDismissRequest = { previewLong = null },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
                Box(Modifier.fillMaxSize().background(Color(0xFF070A12))) {
                    var scale by remember { mutableFloatStateOf(1f) }
                    var off by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
                    val st = androidx.compose.foundation.gestures.rememberTransformableState { z, p, _ ->
                        scale = (scale * z).coerceIn(1f, 5f); off += p
                    }
                    coil.compose.AsyncImage(
                        model = f, contentDescription = "长图预览",
                        modifier = Modifier.fillMaxSize()
                            .graphicsLayer(scaleX = scale, scaleY = scale, translationX = off.x, translationY = off.y)
                            .transformable(st),
                        contentScale = androidx.compose.ui.layout.ContentScale.Fit)
                    Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("长图已生成 · 双指可放大", color = Color(0xFFA3A2AE), fontSize = 12.sp,
                            modifier = Modifier.align(Alignment.CenterVertically))
                        TextButton(onClick = { previewLong = null }) { Text("返回", color = Amber) }
                    }
                }
            }
        }
        // 大图查看
        showImg?.let { img ->
            AlertDialog(onDismissRequest = { showImg = null },
                title = { Text(img.name, fontSize = 15.sp) },
                text = {
                    coil.compose.AsyncImage(model = img, contentDescription = null,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
                },
                confirmButton = {
                    TextButton(onClick = {
                        scope.launch(Dispatchers.IO) {
                            val saved = ShareUtils.saveToDownloads(ctx, File(img.path), "", img.name)
                            withContext(Dispatchers.Main) { toast = saved }
                        }
                    }) { Text("保存到相册/下载") }
                },
                dismissButton = { TextButton(onClick = { showImg = null }) { Text("关闭") } })
        }
        // 删除确认
        if (confirmDelete) {
            AlertDialog(
                onDismissRequest = { confirmDelete = false },
                title = { Text("删除邮件") },
                text = {
                    Text(if (m.folder == "TRASH") "将彻底删除这封邮件，不可恢复。"
                         else "将移入本机「已删除」，服务器副本暂时保留；在回收站里彻底删除时才同步删除服务器。")
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmDelete = false
                        scope.launch {
                            if (m.folder == "TRASH") {
                                // 只有彻底删除才同步服务器；普通删除只移入本机回收站
                                val srv = kotlinx.coroutines.withContext(Dispatchers.IO) {
                                    runCatching {
                                        com.rogan.cloudmail.mail.MailService.deleteOnServerQuietly(ctx, db, listOf(m.id))
                                    }.getOrNull()
                                }
                                kotlinx.coroutines.withContext(Dispatchers.IO) {
                                    com.rogan.cloudmail.mail.MailService.purgeLocal(ctx, db, listOf(m.id))
                                }
                                db.messages().deleteForever(m.id)
                                // 服务器删除失败时不能装作已经删干净：本地副本已删、服务器上还留着（BUG-23）
                                if (srv == null || !srv.ok) toast = "本地已删除，但服务器上这封没删掉（断网/授权码失效？）请到服务商网页版再删一次"
                            } else {
                                db.messages().moveToTrash(m.id)
                            }
                            nav.safeBack()
                        }
                    }) { Text(if (m.folder == "TRASH") "彻底删除" else "删除") }
                },
                dismissButton = {
                    TextButton(onClick = {
                        confirmDelete = false
                        scope.launch {
                            if (m.folder == "TRASH") {
                                db.messages().restoreFromTrash(m.id)
                                toast = "已恢复"
                            }
                        }
                    }) { Text(if (m.folder == "TRASH") "恢复邮件" else "取消") }
                }
            )
        }
        // 撤回确认：点下去立刻变成「正在撤回…」，撤回是真实网络操作(删服务器副本+发撤回通知)，
        // 以前点了弹窗就消失、界面几秒没任何反应，用户以为没生效——现在进行中有明确转圈与文案。
        if (confirmRecall && acc != null) {
            AlertDialog(
                onDismissRequest = { if (!recalling) confirmRecall = false },
                title = { Text(if (recalling) "正在撤回…" else "撤回邮件") },
                text = {
                    if (recalling) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.CircularProgressIndicator(
                                modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = Amber
                            )
                            Spacer(Modifier.width(12.dp))
                            Text("正在从服务器撤回这封邮件，请稍候…\n跨服务商可能需要几秒。", fontSize = 13.sp)
                        }
                    } else {
                        Text("将从您的服务器已发送中删除该邮件，并向收件人发送撤回通知。\n\n注意：跨服务商邮件受邮件协议限制，无法从对方服务器物理移除；同一服务商(如QQ→QQ)效果最佳。")
                    }
                },
                confirmButton = {
                    TextButton(enabled = !recalling, onClick = {
                        if (recalling) return@TextButton
                        recalling = true
                        // 撤回要连服务器 + 发撤回通知，几秒钟没反馈像卡死：系统通知栏给「正在撤回」。
                        // 通知头像要走网络取图，且撤回不能在页面销毁时被取消（否则常驻通知成孤儿、本地不移回收站）
                        kotlinx.coroutines.GlobalScope.launch {
                          try {
                            withContext(Dispatchers.IO) {
                                com.rogan.cloudmail.mail.AppNotify.recalling(ctx, m.subject, m.toAddr)
                            }
                            val r = withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                                runCatching {
                                    // 多收件人时撤回通知要发给全部收件人，以前只发第一个
                                    MailService.recall(acc!!, m.messageId, m.toAddr, m.subject)
                                }.getOrElse { false to "撤回失败：${it.message ?: "网络或服务器错误"}" }
                            }
                            recalling = false
                            confirmRecall = false
                            // r.first 现在是「服务器上真的删掉了原邮件」；还要通知发出去了才算完整撤回（BUG-22）
                            val noticed = r.second.contains("已向收件人发送撤回通知")
                            recallResult = (if (r.first && noticed) "撤回成功！" else "撤回未完全成功。") + "\n" + r.second
                            withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                                com.rogan.cloudmail.mail.AppNotify.recallDone(
                                    ctx, m.subject, r.first && noticed, r.second, m.toAddr)
                            }
                            if (r.first || r.second.contains("已从")) {
                                // 撤回后要进回收站，但必须记下原文件夹：
                                // 以前直接 setFolder("TRASH") 把 originalFolder 写成空，
                                // 用户点「还原」就被塞回收件箱，自己发出的信跑到了收件箱里
                                // moveLocalToTrash 内部是 runBlocking：必须放到 IO 线程，
                                // 否则在主线程 continuation 上把 UI 卡住等写库（BUG-31）
                                withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                                    com.rogan.cloudmail.mail.MailService.moveLocalToTrash(ctx, db, m.id)
                                }
                            }
                          } finally {
                            runCatching {
                                (ctx.getSystemService(android.content.Context.NOTIFICATION_SERVICE)
                                    as android.app.NotificationManager).cancel(9201)
                            }
                          }
                        }
                    }) { Text(if (recalling) "撤回中…" else "确认撤回") }
                },
                dismissButton = {
                    if (!recalling) TextButton(onClick = { confirmRecall = false }) { Text("取消") }
                }
            )
        }
        // 撤回结果醒目弹窗
        recallResult?.let { r ->
            AlertDialog(onDismissRequest = { recallResult = null },
                title = { Text(if (r.startsWith("撤回成功")) "✓ 撤回成功" else "撤回结果") },
                text = { Text(r, fontSize = 14.sp) },
                confirmButton = { TextButton(onClick = { recallResult = null }) { Text("知道了") } })
        }
        // 分享/导出面板：系统分享、复制摘要、导出 EML/HTML/长图(全部本地完成，不需要服务器)
        if (showSummary) {
            SummarySheet(m) { showSummary = false }
        }

        // 邮件 → 日历提醒：主题与发件人摘要预填好，用户只挑时间（和「稍后提醒」是两套：
        // 稍后提醒是本 App 弹通知，日历提醒是写进系统日历，到点在系统日历里也看得到）
        if (showCalReminder) {
            val plain = com.rogan.cloudmail.ui.MailSmart.plain(m.bodyHtml).ifBlank { m.snippet }
            ReminderDialog(
                ctx = ctx,
                initial = null,
                onDismiss = { showCalReminder = false },
                onSaved = { showCalReminder = false },
                presetTitle = m.subject.ifBlank { "处理邮件" },
                presetDesc = buildString {
                    append("来自：").append(if (m.folder == "SENT") m.toAddr else m.fromName.ifBlank { m.fromAddr })
                    if (plain.isNotBlank()) {
                        append("\n\n")
                        append(plain.take(600))
                    }
                }
            )
        }

        if (showShare) {
            AlertDialog(onDismissRequest = { if (!busyShare) showShare = false },
                title = { Text("分享 / 导出") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("「分享」会弹出微信/QQ 等面板，直接把邮件内容发过去；导出的文件也可在分享面板里选应用发送。",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = { ShareUtils.shareText(ctx, m); showShare = false }) {
                            Icon(Icons.Default.Share, null, Modifier.size(16.dp)); Text(" 系统分享(微信/QQ/短信…)") }
                        TextButton(onClick = {
                            ShareUtils.copyToClipboard(ctx, ShareUtils.summaryText(m))
                            toast = "已复制：主题+发件人+正文，可直接粘贴"; showShare = false
                        }) { Icon(Icons.Default.ContentCopy, null, Modifier.size(16.dp)); Text(" 复制邮件摘要/全部内容") }
                        HorizontalDivider()
                        TextButton(onClick = {
                            showShare = false
                            scope.launch(Dispatchers.IO) {
                                val f = ShareUtils.exportEml(ctx, m, acc)
                                withContext(Dispatchers.Main) { fileExported = f to "application/octet-stream" }
                            }
                        }) { Icon(Icons.Default.Email, null, Modifier.size(16.dp)); Text(" 导出为 EML 邮件文件") }
                        TextButton(onClick = {
                            showShare = false
                            scope.launch(Dispatchers.IO) {
                                val f = ShareUtils.exportHtml(ctx, m)
                                withContext(Dispatchers.Main) { fileExported = f to "text/html" }
                            }
                        }) { Icon(Icons.Default.Code, null, Modifier.size(16.dp)); Text(" 导出为 HTML 网页文件") }
                        TextButton(onClick = {
                            showShare = false; busyShare = true
                            toast = "正在生成长图…"
                            scope.launch(Dispatchers.IO) {
                                val f = ShareUtils.exportLongImage(ctx, m)
                                withContext(Dispatchers.Main) {
                                    busyShare = false
                                    if (f != null) {
                                        fileExported = f to "image/png"
                                        // 导出完立刻全屏看效果：不用先分享/保存才知道这张长图长什么样
                                        previewLong = f
                                    } else toast = "长图生成失败，请重试"
                                }
                            }
                        }) { Icon(Icons.Default.Image, null, Modifier.size(16.dp)); Text(" 导出为长图(清晰完整)") }
                    }
                },
                confirmButton = { TextButton(onClick = { showShare = false }) { Text("关闭") } })
        }
        // 导出文件完成后的选择：分享给微信/QQ 等、用应用打开、或直接保存到手机「下载」文件夹
        fileExported?.let { (f, mime) ->
            AlertDialog(onDismissRequest = { fileExported = null },
                title = { Text("已导出：${f.name}") },
                text = { Text("可以把文件分享给微信/QQ 等应用，也可以直接保存到手机的「下载」文件夹(文件管理器里能找到)，或用其他应用打开查看。") },
                confirmButton = { TextButton(onClick = { ShareUtils.shareFile(ctx, f, mime); fileExported = null }) { Text("分享给其他应用") } },
                dismissButton = { Row {
                    TextButton(onClick = {
                        // 大文件(EML/长图可达数十 MB)绝不能在组合线程里复制，否则界面直接冻住
                        val file = f
                        fileExported = null
                        toast = "正在保存…"
                        scope.launch(Dispatchers.IO) {
                            val msg = ShareUtils.saveToDownloads(ctx, file, mime)
                            withContext(Dispatchers.Main) { toast = msg }
                        }
                    }) { Text("保存到手机") }
                    if (mime == "text/html") TextButton(onClick = { ShareUtils.openFile(ctx, f, mime); fileExported = null }) { Text("用浏览器打开") }
                } })
        }
        // 稍后提醒：选一个时间，到点系统通知把这封邮件再提醒一遍(点击直达邮件)。
        // 快捷 10/30 分钟 + 自定义年月日时分(想提多久都行)；已有提醒可一键取消后再重新设
        if (showRemind) {
            val cal0 = java.util.Calendar.getInstance()
            var ry by remember { mutableStateOf(cal0.get(java.util.Calendar.YEAR)) }
            var rmo by remember { mutableStateOf(cal0.get(java.util.Calendar.MONTH) + 1) }
            var rdy by remember { mutableStateOf(cal0.get(java.util.Calendar.DAY_OF_MONTH)) }
            var rh by remember { mutableStateOf(cal0.get(java.util.Calendar.HOUR_OF_DAY)) }
            var rmi by remember { mutableStateOf(cal0.get(java.util.Calendar.MINUTE)) }
            // 查询这封邮件是否已有进行中的提醒(WorkManager 唯一任务 reminder_<id>)
            var hasReminder by remember(m.id) { mutableStateOf(false) }
            LaunchedEffect(m.id) {
                runCatching {
                    val wis = androidx.work.WorkManager.getInstance(ctx)
                        .getWorkInfosForUniqueWork("reminder_${m.id}").get()
                    hasReminder = wis.any { !it.state.isFinished }
                }
            }
            val target: Long = run {
                val c = java.util.Calendar.getInstance()
                c.set(ry, rmo - 1, rdy, rh, rmi, 0)
                c.set(java.util.Calendar.MILLISECOND, 0)
                c.timeInMillis
            }
            val maxD = when (rmo) {
                1, 3, 5, 7, 8, 10, 12 -> 31
                4, 6, 9, 11 -> 30
                // 2 月按年份判闰，否则非闰年选 2/29 会静默变成 3/1
                else -> if ((ry % 4 == 0 && ry % 100 != 0) || ry % 400 == 0) 29 else 28
            }
            val dateBad = rdy > maxD
            // 错误提示显示在弹窗内部：之前用 Snackbar，被弹窗盖住看不见，用户以为点了没反应
            var remindErr by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(ry, rmo, rdy, rh, rmi) { remindErr = null }
            AlertDialog(onDismissRequest = { showRemind = false },
                title = { Text("稍后提醒") },
                text = {
                    Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                        Text("到点后 APP 会发一条提醒通知，点开就是这封邮件(即使 APP 已关闭后台也生效)。",
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(6.dp))
                        if (hasReminder) {
                            Text("⏰ 这封邮件已设置了稍后提醒(进行中)。可在下面重新设定新时间覆盖，或点「取消提醒」关掉。",
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
                        } else {
                            Text("当前没有设置提醒。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.height(8.dp))
                        // 关闭提醒做成醒目大按钮：之前只有个不起眼的「取消提醒」小字按钮，很多用户找不到关闭入口；
                        // 关闭后到点不再提醒，随时可以重新打开/重新设时间
                        if (hasReminder) {
                            Button(onClick = {
                                com.rogan.cloudmail.mail.ReminderWorker.cancel(ctx, m.id)
                                hasReminder = false
                                toast = "已关闭这封邮件的提醒，到点不再通知；可随时重新设置"
                            }, colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                                containerColor = InkHigh, contentColor = Amber),
                                modifier = Modifier.fillMaxWidth()) { Text("✕ 关闭提醒", fontSize = 13.sp) }
                            Spacer(Modifier.height(6.dp))
                        }
                        // 快捷选项一屏排开(不再需要往下滑才看到确认按钮)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("10分钟" to 10L, "30分钟" to 30L).forEach { (name, min) ->
                                OutlinedButton(onClick = {
                                    com.rogan.cloudmail.mail.ReminderWorker.schedule(ctx, m.id, System.currentTimeMillis() + min * 60_000)
                                    hasReminder = true
                                    toast = "已设置：${min}分钟后提醒这封邮件"
                                    showRemind = false
                                }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) { Text(name, fontSize = 12.sp) }
                            }
                            OutlinedButton(onClick = {
                                com.rogan.cloudmail.mail.ReminderWorker.schedule(ctx, m.id, System.currentTimeMillis() + 60 * 60_000)
                                hasReminder = true
                                toast = "已设置：1小时后提醒这封邮件"
                                showRemind = false
                            }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) { Text("1小时", fontSize = 12.sp) }
                            if (hasReminder) OutlinedButton(onClick = {
                                com.rogan.cloudmail.mail.ReminderWorker.cancel(ctx, m.id)
                                hasReminder = false
                                toast = "已取消这封邮件的稍后提醒，之后可重新设定"
                            }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                                Text("取消提醒", fontSize = 12.sp, color = Amber) }
                        }
                        Spacer(Modifier.height(10.dp))
                        HorizontalDivider()
                        Spacer(Modifier.height(6.dp))
                        Text("自定义提醒时间(想提多久都可以，含年月日)：", fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        com.rogan.cloudmail.ui.Stepper("年份", ry, cal0.get(java.util.Calendar.YEAR), cal0.get(java.util.Calendar.YEAR) + 5) { ry = it }
                        com.rogan.cloudmail.ui.Stepper("月份", rmo, 1, 12) { rmo = it }
                        com.rogan.cloudmail.ui.Stepper("日期", rdy, 1, 31) { rdy = it }
                        if (dateBad) Text("$rmo 月没有 $rdy 日，请修改", fontSize = 12.sp, color = Amber)
                        com.rogan.cloudmail.ui.Stepper("小时", rh, 0, 23) { rh = it }
                        com.rogan.cloudmail.ui.Stepper("分钟", rmi, 0, 59) { rmi = it }
                        Text("将提醒：${fmtFull(target)}", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        remindErr?.let {
                            Spacer(Modifier.height(6.dp))
                            Text("⚠ $it", fontSize = 13.sp, color = Danger, fontWeight = FontWeight.Bold)
                        }
                    }
                },
                // 确认按钮固定在弹窗底栏(不再藏在滚动区最下面)：打开弹窗一眼就能看到「按这个时间提醒」
                confirmButton = {
                    TextButton(onClick = {
                        when {
                            dateBad -> remindErr = "${rmo} 月没有 ${rdy} 日，请修改日期"
                            target <= System.currentTimeMillis() -> remindErr = "所选时间早于现在(${fmtFull(System.currentTimeMillis())})，请把时间往后调"
                            else -> {
                                com.rogan.cloudmail.mail.ReminderWorker.schedule(ctx, m.id, target)
                                hasReminder = true
                                showRemind = false
                                toast = "已设置：${fmtFull(target)} 提醒这封邮件"
                            }
                        }
                    }) { Text("按这个时间提醒") }
                },
                dismissButton = { TextButton(onClick = { showRemind = false }) { Text("关闭") } })
        }
        // 标签对话框：勾选/取消该邮件所属标签；还没有标签时可直接新建，邮件自动加入
        if (showLabels) {
            var labelIds by remember(showLabels) { mutableStateOf<Set<Long>>(emptySet()) }
            var allLabels by remember(showLabels) { mutableStateOf<List<Label>>(emptyList()) }
            var newName by remember { mutableStateOf("") }
            LaunchedEffect(showLabels) {
                val (ls, ids) = withContext(Dispatchers.IO) {
                    db.labels().all() to db.mailLabels().labelIdsOf(m.id).toSet()
                }
                allLabels = ls; labelIds = ids
            }
            AlertDialog(onDismissRequest = { showLabels = false },
                title = { Text("移入标签") },
                text = {
                    Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                        if (allLabels.isEmpty()) {
                            Text("还没有标签。在下面直接新建一个，这封邮件会自动加入。",
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        allLabels.forEach { lb ->
                            // 整行可点：点行=切换勾选(与勾选框等效)，操作方便
                            Row(Modifier.fillMaxWidth().clickable {
                                val add = lb.id !in labelIds
                                scope.launch(Dispatchers.IO) {
                                    if (add) db.mailLabels().insert(MailLabel(lb.id, m.id))
                                    else db.mailLabels().remove(lb.id, m.id)
                                }
                                labelIds = if (add) labelIds + lb.id else labelIds - lb.id
                            }.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = lb.id in labelIds,
                                    onCheckedChange = { add ->
                                        scope.launch(Dispatchers.IO) {
                                            if (add) db.mailLabels().insert(MailLabel(lb.id, m.id))
                                            else db.mailLabels().remove(lb.id, m.id)
                                        }
                                        labelIds = if (add) labelIds + lb.id else labelIds - lb.id
                                    })
                                Text(lb.name, fontSize = 14.sp)
                            }
                        }
                        HorizontalDivider(Modifier.padding(vertical = 6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextField(value = newName, onValueChange = { newName = it },
                                placeholder = { Text("新建标签名") }, singleLine = true,
                                modifier = Modifier.weight(1f))
                            TextButton(onClick = {
                                val n = newName.trim()
                                if (n.isEmpty()) return@TextButton
                                scope.launch(Dispatchers.IO) {
                                    val existing = db.labels().all().firstOrNull { it.name == n }
                                    val lid = existing?.id ?: db.labels().insert(Label(name = n, createdAt = System.currentTimeMillis()))
                                    db.mailLabels().insert(MailLabel(lid, m.id))
                                    withContext(Dispatchers.Main) {
                                        allLabels = db.labels().all()
                                        labelIds = labelIds + lid
                                        newName = ""
                                        toast = "已创建标签「$n」并加入这封邮件"
                                    }
                                }
                            }) { Text("新建并加入") }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { showLabels = false }) { Text("完成") } })
        }
        // 备注对话框：无需添加联系人也能备注/取消备注
        if (showRemark) {
            var remarkText by remember { mutableStateOf(contact?.remark ?: "") }
            AlertDialog(onDismissRequest = { showRemark = false },
                title = { Text("给 ${m.fromAddr} 备注") },
                text = {
                    Column {
                        TextField(value = remarkText, onValueChange = { remarkText = it },
                            placeholder = { Text("备注名(留空即取消备注，显示对方原名)") }, singleLine = true)
                        Text("备注后，这位发件人在所有邮件列表(全部/未读/星标等)中都显示备注名。",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        showRemark = false
                        scope.launch(Dispatchers.IO) {
                            val c = db.contacts().byEmail(m.fromAddr)
                            if (c != null) {
                                db.contacts().update(c.copy(remark = remarkText.trim()))
                            } else {
                                db.contacts().insert(Contact(
                                    email = m.fromAddr, remark = remarkText.trim(), phone = "", org = "", note = "",
                                    isImportant = false, lastReceivedAt = m.date, createdAt = System.currentTimeMillis()))
                            }
                            withContext(Dispatchers.Main) {
                                contact = db.contacts().byEmail(m.fromAddr)
                                toast = if (remarkText.isBlank()) "已取消备注，恢复显示对方原名" else "备注成功：${remarkText.trim()}"
                            }
                        }
                    }) { Text(if (remarkText.isBlank()) "取消备注" else "保存备注") }
                },
                dismissButton = { TextButton(onClick = { showRemark = false }) { Text("关闭") } })
        }
        // 译文换语言：选完立刻重翻（只影响这次阅读，不改默认）
        if (pickTrLang) {
            YyLangDialog(
                title = "翻译成", selected = trTo, allowAuto = false,
                onPick = { code ->
                    pickTrLang = false
                    if (code != trTo || trPairs.isEmpty()) { trTo = code; runTranslate(code) }
                },
                onDismiss = { pickTrLang = false }
            )
        }
    }
}

/** 把 cid 引用换成本地文件路径，插入基础样式 */
fun htmlForWebView(m: MailMessage): String =
    if (isMdnMail(m)) mailHtmlFor(mdnCardHtml(m), AttInfo.fromJson(m.attachmentsJson), m.snippet)
    else mailHtmlFor(m.bodyHtml, AttInfo.fromJson(m.attachmentsJson), cleanSnippet(m.snippet))

/**
 * 邮件正文渲染（详情页与「写邮件→预览」共用同一份实现）：
 * 只要传进去的 bodyHtml 和三方一致，出来的效果就完全一致——预览才敢说“看到的就是对方看到的”。
 */
fun mailHtmlFor(bodyHtml: String, atts: List<AttInfo>, plainSnippet: String = ""): String {
    var html = bodyHtml
    // 纯文本邮件(没有标签)按纯文本排版：否则整封信用一段横排文字挤成一坨
    if (html.isBlank() || !html.contains("<")) {
        val text = html.ifBlank { plainSnippet }
        html = if (text.isBlank()) "<p style=\"opacity:.6\">(无正文内容)</p>"
        else "<div class=\"plain\">" + text
            .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\r\n", "\n").replace("\n", "<br/>") + "</div>"
    }
    // 内联图片(cid:xxx)换成本地文件；本地文件存在才换，避免裂图
    atts.filter { it.isInline && it.cid.isNotBlank() }.forEach { a ->
        if (a.path.isNotBlank() && java.io.File(a.path).exists())
            html = html.replace(Regex("""cid:${Regex.escape(a.cid)}(?=["')\s>])"""), "file://${a.path}")
    }
    // 找不到实体的 cid 图片直接去掉，不留裂图图标
    html = html.replace(Regex("<img[^>]*src=[\\\"']cid:[^\\\"']*[\\\"'][^>]*>?"), "")
    // 没写协议的图片地址补 https，否则 file:// 基址下会被当成相对路径，整张图裂掉
    html = html.replace(Regex("(<img[^>]*src=[\\\"'])//"), "$1https://")
    // 懒加载图片：正文里 JS 是关掉的，很多营销邮件只写 data-src / data-original / srcset，
    // 真 src 留空或是 1x1 占位图 → 用户点「显示图片」后仍然一片裂图（BUG-68）。
    // 这里把常见懒加载属性和 srcset 的第一个候选补进 src，让图片能真正加载出来。
    html = html.replace(Regex("(?i)<img\\b[^>]*>")) { mt ->
        var tag = mt.value
        val hasSrc = Regex("(?i)\\bsrc\\s*=").containsMatchIn(tag)
        val srcIsPlaceholder = Regex("(?i)\\bsrc\\s*=\\s*[\"']?(?:data:|about:blank|#)").containsMatchIn(tag)
        if (!hasSrc || srcIsPlaceholder) {
            val lazy = Regex("(?i)\\b(?:data-src|data-original|data-lazy-src|data-actualsrc|data-echo)\\s*=\\s*[\"']([^\"']+)[\"']")
                .find(tag)?.groupValues?.get(1)
                ?: Regex("(?i)\\bsrcset\\s*=\\s*[\"']([^\"',\\s]+)").find(tag)?.groupValues?.get(1)
            if (!lazy.isNullOrBlank()) {
                tag = if (hasSrc) {
                    Regex("(?i)\\bsrc\\s*=\\s*[\"'][^\"']*[\"']").replaceFirst(tag, "src=\"" + lazy + "\"")
                } else tag.replaceFirst(Regex("(?i)<img"), "<img src=\"" + lazy + "\"")
            }
        }
        tag
    }
    // 邮件自带的内联/内嵌 CSS 经常写死 font-size:60px、line-height:0 之类，
    // 在手机窄屏上会把正文放大成巨型字、或撑出大片空白。这里统一剥掉字号/行高，
    // 由下面的信笺样式接管，保证每封邮件都能正常阅读。
    html = html.replace(Regex("(?i)(font-size|line-height)\\s*:\\s*[^;}\"'<>]+;?"), "")
    // 老式 <font size="7"> 同样会让字巨大：只去 size，保留 color/face
    html = html.replace(Regex("(?i)(<font\\b[^>]*?)\\s+size\\s*=\\s*[\"']?[^\\s>\"']+[\"']?"), "$1")

    return """
    <!doctype html><html><head><meta charset="utf-8"/>
    <meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=3"/>
    <meta name="color-scheme" content="light"/>
    ${fontFaceCss()}
    <style>
      html,body{margin:0;padding:0;background:transparent}
      body{color:#23262B;word-break:break-word;overflow-wrap:anywhere;-webkit-text-size-adjust:100%;font-size:15px;line-height:1.55}
      .paper{font-size:15px;line-height:1.55}
      .paper p,.paper div,.paper span,.paper td,.paper th,.paper li{font-size:15px;line-height:1.55}
      .paper h1{font-size:20px;line-height:1.35;margin:.6em 0 .4em}
      .paper h2{font-size:18px;line-height:1.35;margin:.6em 0 .4em}
      .paper h3{font-size:16px;line-height:1.35;margin:.6em 0 .4em}
      /* 信笺：邮件 HTML 基本都按浅底写的，这里给一张"纸"，避免深色界面下出现黑字黑底 */
      .paper{background:#FFFFFF;border-radius:12px;padding:14px;color:#23262B}
      .paper a{color:#B4601A}
      .plain{white-space:normal;line-height:1.7;color:#23262B;background:#FFFFFF;border-radius:12px;padding:14px}
      img{max-width:100%!important;height:auto!important;border-radius:8px}
      table{max-width:100%!important;border-collapse:collapse}
      td,th{max-width:100%!important}
      pre{white-space:pre-wrap;word-break:break-all;overflow-x:auto;background:#F4F4F4;padding:10px;border-radius:8px}
      blockquote{margin:8px 0;padding:6px 12px;border-left:3px solid #D9CFC2;color:#55606B}
      *{max-width:100%}
    </style></head><body><div class="paper">$html</div></body></html>
    """.trimIndent()
}

fun openWithProvider(ctx: android.content.Context, f: File, mime: String, name: String): Boolean {
    return runCatching {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f)
        val i = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime.ifBlank { "application/octet-stream" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        // 真正的「用其他应用打开」：弹系统选择器；没有应用能处理时给出明确提示，
        // 而不是 runCatching 吞掉异常，用户点分享/打开看起来完全没反应。
        val chooser = Intent.createChooser(i, "打开「${name}」")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(chooser)
        true
    }.getOrDefault(false)
}

/**
 * 附件就地预览。
 *
 * 以前录音/图片/视频点「打开」都要弹一个「选择应用」，跳到系统播放器或图库，
 * 回来还得重新进邮件。现在直接在缘由里放：录音转成可拖动的进度条，视频内嵌播放，
 * 图片全屏看；「用其他应用打开」仍然保留给特殊格式。
 */
@Composable
fun AttachmentPreviewDialog(
    att: AttInfo,
    onDismiss: () -> Unit,
    onOpenExternal: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // 保存反馈做成弹窗内部的提示：以前是弹窗外的 Snackbar，被弹窗整个盖住，
    // 点「保存」看着像没反应，关掉弹窗才看到「已保存」——现在就在按钮上方显示。
    var saving by remember(att.path) { mutableStateOf(false) }
    var savedMsg by remember(att.path) { mutableStateOf<String?>(null) }
    var savedOk by remember(att.path) { mutableStateOf(true) }
    val f = remember(att.path) { File(att.path) }
    val sniffed = remember(att.path) { runCatching { sniffKind(att.path) }.getOrDefault("") }
    val sniffedAtt = remember(att.path) { runCatching { sniffAttKind(att.path) }.getOrNull() }
    val isImage = isImageAttachment(att.name, att.mime) || sniffed == "image"
    // 先判定音频：m4a/mp4 容器在文件头里都带 ftyp，旧逻辑会把录音当成视频，
    // 弹出一个黑色 VideoView，用户以为是视频。后缀/嗅探任一命中音频就优先走音频。
    val isAudio = isAudioAttachment(att.name, att.mime) || sniffed == "audio"
    val isVideo = !isAudio && (isVideoAttachment(att.name, att.mime) || sniffed == "video")
    val isApk = attKind(att.name, att.mime, att.path) == AttKind.APK || sniffedAtt == AttKind.APK
    val lowerName = att.name.lowercase()
    val isPdf = att.mime.equals("application/pdf", true) || lowerName.endsWith(".pdf") || sniffedAtt == AttKind.PDF
    val textExt = listOf(".txt", ".md", ".csv", ".json", ".xml", ".log", ".ini", ".html", ".htm", ".yaml", ".yml", ".srt", ".vtt")
    val isText = att.mime.startsWith("text/") || textExt.any { lowerName.endsWith(it) }
    val officeExt = listOf(".docx", ".xlsx", ".pptx", ".odt", ".ods", ".odp")
    val isOffice = officeExt.any { lowerName.endsWith(it) } ||
        sniffedAtt in setOf(AttKind.WORD, AttKind.SHEET, AttKind.SLIDE)
    var officeBody by remember(att.path) { mutableStateOf<String?>(null) }
    var pdfPages by remember(att.path) { mutableStateOf<List<androidx.compose.ui.graphics.ImageBitmap>>(emptyList()) }
    var pdfErr by remember(att.path) { mutableStateOf<String?>(null) }
    var textBody by remember(att.path) { mutableStateOf<String?>(null) }
    LaunchedEffect(att.path, isPdf, isText) {
        if (isPdf) {
            withContext(Dispatchers.IO) {
                runCatching {
                    kotlinx.coroutines.withTimeout(20_000) {
                    val pfd = android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
                    try {
                        val r = android.graphics.pdf.PdfRenderer(pfd)
                        try {
                            val out = mutableListOf<androidx.compose.ui.graphics.ImageBitmap>()
                            val count = r.pageCount.coerceAtMost(12)
                            for (i in 0 until count) {
                                r.openPage(i).use { page ->
                                    val w = 1000
                                    val h = (w.toFloat() * page.height / page.width).toInt().coerceAtLeast(1)
                                    val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                                    bmp.eraseColor(android.graphics.Color.WHITE)
                                    page.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                    out += bmp.asImageBitmap()
                                }
                            }
                            withContext(Dispatchers.Main) { pdfPages = out }
                        } finally { runCatching { r.close() } }
                    } finally { runCatching { pfd.close() } }
                    }
                }.onFailure { withContext(Dispatchers.Main) { pdfErr = "PDF 预览失败或超时：${it.message ?: "文件已损坏"}" } }
            }
        } else if (isText) {
            textBody = withContext(Dispatchers.IO) {
                runCatching {
                    // 以前 readText() 先把整个文件读进内存再 take(200k)：超大日志直接 OOM（BUG-30）。
                    // 现在只读前 200KB；编码按 BOM 识别 UTF-8/UTF-16，其余按 GB18030 兜底（中文老文本不再是乱码）
                    val head = ByteArray(200_000)
                    var n = 0
                    f.inputStream().use { ins ->
                        while (n < head.size) {
                            val r = ins.read(head, n, head.size - n)
                            if (r <= 0) break
                            n += r
                        }
                    }
                    val bytes = head.copyOf(n)
                    val cs = when {
                        n >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() ->
                            Charset.forName("UTF-8") to 3
                        n >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
                            Charset.forName("UTF-16LE") to 2
                        n >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
                            Charset.forName("UTF-16BE") to 2
                        else -> runCatching {
                            // 严格 UTF-8 解码失败说明不是 UTF-8，用 GB18030（兼容 GBK/GB2312）
                            Charset.forName("UTF-8").newDecoder()
                                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                                .decode(java.nio.ByteBuffer.wrap(bytes))
                            Charset.forName("UTF-8") to 0
                        }.getOrElse { Charset.forName("GB18030") to 0 }
                    }
                    String(bytes, cs.second, n - cs.second, cs.first)
                }.getOrElse { "读取失败：${it.message}" }
            }
        } else if (isOffice) {
            officeBody = withContext(Dispatchers.IO) {
                runCatching { OfficeText.extract(f) }.getOrNull() ?: "这个文档没有可提取的文字，或文件已损坏；可用「打开」交给其他应用。"
            }
        }
    }

    var player by remember(att.path) { mutableStateOf<android.media.MediaPlayer?>(null) }
    var playing by remember(att.path) { mutableStateOf(false) }
    var posMs by remember(att.path) { mutableLongStateOf(0L) }
    var durMs by remember(att.path) { mutableLongStateOf(0L) }
    var errText by remember(att.path) { mutableStateOf<String?>(null) }

    val playAudio = ctx.getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager
    val playFocus = remember { android.media.AudioManager.OnAudioFocusChangeListener { change ->
        if (change == android.media.AudioManager.AUDIOFOCUS_LOSS ||
            change == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            runCatching { player?.pause() }; playing = false
        }
    } }
    fun stopPlayback() {
        runCatching { playAudio?.abandonAudioFocus(playFocus) }
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        playing = false
    }

    // 打开音频就自动开始播；离开弹窗一定释放，避免退出后还在后台响
    androidx.compose.runtime.DisposableEffect(att.path) {
        var disposed = false
        if (isAudio) {
            runCatching {
                val p = android.media.MediaPlayer().apply {
                    setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    setOnPreparedListener {
                        if (disposed) return@setOnPreparedListener
                        // 申请焦点：来电/别的播放器开始时自动让路，不硬混音（BUG-21）
                        runCatching {
                            playAudio?.requestAudioFocus(playFocus,
                                android.media.AudioManager.STREAM_MUSIC,
                                android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        }
                        runCatching { start() }
                        playing = true
                        durMs = runCatching { duration.toLong() }.getOrDefault(0L)
                    }
                    setOnCompletionListener { playing = false; posMs = durMs }
                    setOnErrorListener { _, what, extra ->
                        errText = "播放失败（$what/$extra），文件可能已损坏"
                        playing = false
                        true
                    }
                    setDataSource(att.path)
                    // prepare 会把主线程卡住：大音频/网络文件直接让弹窗「点了没反应」；用异步准备
                    prepareAsync()
                }
                player = p
            }.onFailure { errText = "播放失败：${it.message ?: "文件可能已损坏"}" }
        }
        onDispose {
            disposed = true
            stopPlayback()
        }
    }
    // 切后台/锁屏停播：附件预览弹窗不销毁，以前会一直在后台放（BUG-21）
    val playLife = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(playLife, att.path) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                runCatching { player?.pause() }; playing = false
                runCatching { playAudio?.abandonAudioFocus(playFocus) }
            }
        }
        playLife.lifecycle.addObserver(obs)
        onDispose { playLife.lifecycle.removeObserver(obs) }
    }

    // 播放位置：只在播放中走时钟，暂停就停
    LaunchedEffect(playing, att.path) {
        while (playing) {
            posMs = runCatching { player?.currentPosition?.toLong() ?: 0L }.getOrDefault(0L)
            kotlinx.coroutines.delay(200)
        }
    }

    fun togglePlay() {
        val p = player ?: return
        runCatching {
            if (p.isPlaying) { p.pause(); playing = false } else {
                // 播完再点播放：从头开始
                if (durMs > 0 && posMs >= durMs - 200) p.seekTo(0)
                p.start(); playing = true
            }
        }.onFailure { errText = "播放失败：${it.message ?: "未知原因"}" }
    }

    fun fmtMs(ms: Long): String {
        val s = (ms / 1000).toInt()
        return "%d:%02d".format(s / 60, s % 60)
    }

    AlertDialog(
        onDismissRequest = { stopPlayback(); onDismiss() },
        shape = RoundedCornerShape(22.dp),
        containerColor = InkHigh,
        title = {
            Column {
                Text(att.name, fontSize = 15.sp, color = Cream, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val size = if (f.exists()) f.length() else 0L
                Text(
                    listOfNotNull(
                        fmtSize(size),
                        att.mime.substringAfter('/', "").ifBlank { "文件" },
                        if (att.dur > 0) "时长 ${att.dur / 60}分${att.dur % 60}秒" else null
                    ).joinToString(" · "),
                    fontSize = 11.sp, color = CreamDim
                )
            }
        },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                when {
                    isImage -> coil.compose.AsyncImage(
                        model = f, contentDescription = null,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                        contentScale = androidx.compose.ui.layout.ContentScale.Fit
                    )

                    isVideo -> InlineVideoPlayer(
                        path = att.path,
                        modifier = Modifier.fillMaxWidth().height(260.dp),
                        onError = { errText = it }
                    )

                    isPdf -> Column(Modifier.fillMaxWidth()) {
                        pdfErr?.let { Text(it, fontSize = 12.sp, color = Danger) }
                        if (pdfPages.isEmpty() && pdfErr == null) {
                            Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.5.dp, color = Amber)
                            }
                        } else {
                            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 430.dp)) {
                                items(pdfPages.size) { i ->
                                    androidx.compose.foundation.Image(
                                        bitmap = pdfPages[i], contentDescription = "第 ${i + 1} 页",
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                    )
                                }
                            }
                        }
                        if (pdfPages.size >= 12) Text("仅预览前 12 页，完整内容请用其他应用打开",
                            fontSize = 11.sp, color = CreamDim, modifier = Modifier.padding(top = 4.dp))
                    }

                    isText -> androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(textBody ?: "正在读取…", fontSize = 12.sp, color = Cream,
                            modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)
                                .verticalScroll(rememberScrollState()))
                    }

                    isOffice -> androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(officeBody ?: "正在读取…", fontSize = 12.sp, color = Cream,
                            modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)
                                .verticalScroll(rememberScrollState()))
                    }

                    isApk -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        ApkIcon(att.path, Modifier.size(72.dp))
                        Text("这是安卓安装包", fontSize = 14.sp, color = Cream, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 8.dp))
                        Text("点下方「安装」直接交给系统安装器；也可以用其他应用打开或先保存。",
                            fontSize = 12.sp, color = CreamDim, modifier = Modifier.padding(top = 4.dp))
                    }

                    isAudio -> Column(Modifier.fillMaxWidth()) {
                        AudioArtwork(att.path, att.name, Modifier.fillMaxWidth().height(150.dp))
                        Spacer(Modifier.height(10.dp))
                        Slider(
                            value = if (durMs > 0) (posMs.toFloat() / durMs).coerceIn(0f, 1f) else 0f,
                            onValueChange = { v ->
                                if (durMs > 0) runCatching {
                                    val target = (v * durMs).toLong()
                                    player?.seekTo(target.toInt())
                                    posMs = target
                                }
                            },
                            enabled = durMs > 0
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(fmtMs(posMs), fontSize = 11.sp, color = CreamDim)
                            Text(fmtMs(if (durMs > 0) durMs else att.dur * 1000L), fontSize = 11.sp, color = CreamDim)
                        }
                        Spacer(Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FilledTonalButton(onClick = { togglePlay() }) {
                                Icon(
                                    if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, null,
                                    Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(if (playing) "暂停" else "播放", fontSize = 13.sp)
                            }
                            Spacer(Modifier.width(8.dp))
                            TextButton(onClick = {
                                runCatching { player?.seekTo(0); if (!playing) { player?.start(); playing = true } }
                            }) { Text("重播", fontSize = 13.sp) }
                        }
                    }

                    else -> Text(
                        "这个格式没法在邮件里直接看，可以用「打开」交给其他应用。",
                        fontSize = 12.sp, color = CreamDim
                    )
                }
                errText?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, fontSize = 12.sp, color = Danger)
                }
            }
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                savedMsg?.let { msg ->
                    Text(
                        msg, fontSize = 12.sp,
                        color = if (savedOk) Sage else Danger,
                        modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 6.dp)
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        enabled = !saving,
                        onClick = {
                            if (saving) return@TextButton
                            saving = true
                            savedMsg = null
                            scope.launch {
                                val r = withContext(Dispatchers.IO) {
                                    runCatching {
                                        ShareUtils.saveToDownloads(ctx, File(att.path), att.mime, att.name)
                                    }.getOrElse { "保存失败：${it.message ?: "未知原因"}" }
                                }
                                saving = false
                                savedOk = !r.contains("失败")
                                savedMsg = r
                            }
                        }
                    ) { Text(if (saving) "保存中…" else "保存", color = Amber, maxLines = 1) }
                    if (isApk) TextButton(onClick = {
                        val hint = FileOps.splitPackageHint(att.path)
                        if (hint != null) errText = hint
                        else if (!FileOps.installApk(ctx, att.path)) errText = "无法打开系统安装器，请检查是否允许缘由安装未知应用"
                    }) { Text("安装", color = Sage, maxLines = 1, fontWeight = FontWeight.SemiBold) }
                    TextButton(onClick = onOpenExternal) {
                        Text(if (isApk) "其他应用" else "用其他应用打开", color = Amber, maxLines = 1, fontSize = 13.sp)
                    }
                    TextButton(onClick = { stopPlayback(); onDismiss() }) {
                        Text("关闭", color = CreamDim, maxLines = 1, fontSize = 13.sp)
                    }
                }
            }
        }
    )
}
