package com.rogan.cloudmail.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import androidx.navigation.NavHostController
import com.rogan.cloudmail.data.*
import com.rogan.cloudmail.mail.MailService
import com.rogan.cloudmail.mail.SendWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import java.io.File
import java.util.*

/* ================== 正文块模型 ==================
   正文由「文本块 / 图片块 / 链接块 / 卡片块」顺序组成：
   - 图片块：正文里直接显示图片本身，点击可全屏预览或从正文删除
   - 链接块：正文里显示蓝色高亮链接文字，点击可编辑或删除；发送时真实生成 <a> 标签
   - 卡片块：插入一张预设样式的 HTML 卡片(可填标题/正文/链接)，编辑时预览效果，
     收件人在 QQ/163/Outlook 等邮箱里看到的是同一张卡片(内联样式，兼容性好)
   插入位置 = 当前光标所在文本块的光标处 */
sealed class BodyBlock {
    abstract val id: Long
    // color: 空串=默认黑色；font: 空串=默认字体，其他值为通用字体族(serif/monospace/cursive/fantasy/sans-serif)
    data class T(override val id: Long, val tv: TextFieldValue, val color: String = "", val font: String = "") : BodyBlock()
    data class Img(override val id: Long, val att: AttInfo) : BodyBlock()
    data class Lk(override val id: Long, val txt: String, val url: String) : BodyBlock()
    data class Card(override val id: Long, val html: String) : BodyBlock()
}

private var blockSeq = System.currentTimeMillis()
private fun nextBlockId(): Long = ++blockSeq

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun ComposeScreen(
    nav: NavHostController, draftId: Long, presetTo: String,
    forwardId: Long = -1, reeditId: Long = -1,
    /** 空=新写、reply=回复、forward=转发。只影响系统通知的措辞（正在回复 / 正在转发 / 正在发送） */
    kind: String = ""
) {
    // 转发有 forwardId，来源就是转发；其余按调用方传的 kind 走。
    // 从聊天列表长按「转发」进来的是 seed（走 compose 路由、没有 forwardId），
    // 以前 kind 就在这里丢了，通知只剩「正在发送」。
    var seededKind by remember { mutableStateOf("") }
    val kindOf = remember(forwardId, kind, seededKind) {
        if (forwardId > 0) "forward" else kind.ifBlank { seededKind }
    }
    // 本页在回退栈里的条目：发信/存草稿成功后自动返回时，只有当前仍停在本页才退，
    // 防止用户已手动退出、几秒后又被“自动返回”多弹一层(把主页也弹掉变黑屏)
    val selfEntry = remember { nav.currentBackStackEntry }
    val ctx = LocalContext.current
    val db = AppDatabase.get(ctx)
    val scope = rememberCoroutineScope()
    var accounts by remember { mutableStateOf<List<Account>>(emptyList()) }
    var contacts by remember { mutableStateOf<List<Contact>>(emptyList()) }
    var sendAccId by remember { mutableStateOf(-1L) }
    var showAccMenu by remember { mutableStateOf(false) }
    var showContactMenu by remember { mutableStateOf(false) }

    // 自动填入的收件人(联系人/草稿/转发/预置)：不算用户亲手输入的内容，返回时不应触发“保存草稿”提醒
    val autoTo = remember { mutableStateListOf<String>() }
    remember(presetTo) {
        if (presetTo.isNotBlank()) autoTo.addAll(
            presetTo.split(",", ";", "，", "；").map { it.trim() }.filter { it.isNotBlank() })
        Unit
    }
    // 收件人：一行一个邮箱，发送时同时发给所有人。
    // 预置值可能是逗号/分号串（回复一封发给多人的「已发送」邮件就是这样），必须拆成多行：
    // 整串塞进一行时发送校验的正则不认逗号，回复必然失败（BUG-16）
    val toRows = remember {
        val parts = presetTo.split(",", ";", "，", "；").map { it.trim() }.filter { it.isNotBlank() }
        mutableStateListOf<String>().apply { addAll(parts.ifEmpty { listOf(presetTo) }) }
    }

    var cc by remember { mutableStateOf(TextFieldValue("")) }
    var bcc by remember { mutableStateOf(TextFieldValue("")) }
    var showCc by remember { mutableStateOf(false) }
    var subject by remember { mutableStateOf(TextFieldValue("")) }
    val blocks = remember { mutableStateListOf<BodyBlock>(BodyBlock.T(nextBlockId(), TextFieldValue(""))) }
    var focusBlockId by remember { mutableStateOf<Long?>(null) }
    // 插入图片/链接/卡片后自动把光标定位到新块后面的文本块：用户可直接继续输入文字，
    // 不用再手动点一下下面才知道哪里能输入(autoFocusId 匹配的文本块会自动请求焦点并弹键盘)
    // 实时记录真实光标位置(哪个文本块+第几个字)：每次输入/聚焦都更新。
    // 之前只记 focusBlockId，点插入链接弹窗后焦点丢到弹窗上，插入位置回退逻辑可能算错，
    // 导致链接插到离正文几行远的地方；记录真实光标后插入位置永远精确
    var cursorBlockId by remember { mutableStateOf<Long?>(null) }
    var cursorPos by remember { mutableStateOf(0) }
    var autoFocusId by remember { mutableStateOf<Long?>(null) }
    var atts by remember { mutableStateOf(listOf<AttInfo>()) }
    // 本页新建的本地副本（分享带入/选图/选文件/拍照/录像/录音）。只清理这些，
    // 转发或草稿带来的既有附件绝不能被“不保存离开”误删。
    val newLocalPaths = remember { java.util.concurrent.ConcurrentHashMap.newKeySet<String>() }
    // 写邮件附件：点标题从底部弹出一层，往上展开、可滚动，不再把正文往下顶
    var showAttSheet by remember { mutableStateOf(false) }
    var readReceipt by remember { mutableStateOf(false) }
    var cardMode by remember { mutableStateOf(false) }
    var showCardPreview by remember { mutableStateOf(false) }
    // 整封邮件的「真实预览」：按发送时的同一套 HTML 渲染，看到什么样发出去就是什么样
    var showPreview by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    var savingDraft by remember { mutableStateOf(false) }
    var toast by remember { mutableStateOf<String?>(null) }
    var showExit by remember { mutableStateOf(false) }
    // 用户是否手动输入过内容(收件人/主题/正文/附件等)；从联系人点进去自动填入的不算，返回时不误弹保存提醒
    var userEdited by remember { mutableStateOf(false) }
    // 从外部带进来的内容：mailto: 点开、系统分享（文字/链接/图片/文件）、选中文字菜单里选「缘由」。
    // 一进页面就把收件人/主题/正文/附件填好，用户只需补一句就发，不用自己粘贴。
    val seedVersion = ComposeSeedBridge.version.intValue
    LaunchedEffect(seedVersion) {
        val seed = ComposeSeedBridge.consume() ?: return@LaunchedEffect
        if (seed.kind.isNotBlank()) seededKind = seed.kind
        seed.to.forEach { addr ->
            if (addr.isNotBlank() && toRows.none { it.trim().equals(addr, true) }) {
                if (toRows.size == 1 && toRows[0].isBlank()) toRows[0] = addr else toRows.add(addr)
                autoTo.add(addr)
            }
        }
        if (seed.cc.isNotEmpty()) {
            showCc = true
            val merged = (cc.text.split(",", ";").map { it.trim() }.filter { it.isNotBlank() } + seed.cc)
                .distinct().joinToString(", ")
            cc = TextFieldValue(merged)
        }
        if (seed.bcc.isNotEmpty()) {
            showCc = true
            val merged = (bcc.text.split(",", ";").map { it.trim() }.filter { it.isNotBlank() } + seed.bcc)
                .distinct().joinToString(", ")
            bcc = TextFieldValue(merged)
        }
        if (seed.subject.isNotBlank() && subject.text.isBlank()) subject = TextFieldValue(seed.subject)
        if (seed.body.isNotBlank()) {
            val first = blocks.firstOrNull()
            if (first is BodyBlock.T && first.tv.text.isBlank()) {
                blocks[0] = first.copy(tv = TextFieldValue(seed.body))
            } else {
                blocks.add(BodyBlock.T(nextBlockId(), TextFieldValue(seed.body)))
            }
        }
        if (seed.files.isNotEmpty()) {
            val added = seed.files.map { f ->
                newLocalPaths.add(f.path)
                AttInfo(f.shownName, f.path, f.mime, false, "")
            }
            atts = atts + added
            toast = "已带入 ${added.size} 个分享文件，将作为附件发送"
        }
        // 分享进来的文件因超出附件上限被跳过时如实说明，不让它无声消失（BUG-36）
        SharedIntake.copySkipNote?.let { note ->
            toast = note
            SharedIntake.copySkipNote = null
        }
        // 外部带进来的内容同样算“已写内容”：直接点返回时要像手写邮件一样询问是否存草稿，
        // 否则这段分享内容会一声不响地消失
        userEdited = true
        toast = toast ?: "已自动填入分享内容，确认后可直接发送"
    }
    var showLink by remember { mutableStateOf(false) }
    var showSchedule by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf(false) }
    var recSeconds by remember { mutableStateOf(0) }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var recFile by remember { mutableStateOf<File?>(null) }
    var loadedDraft by remember { mutableStateOf(false) }
    // 打开已有草稿时的原始快照：「不保存离开」要把原内容写回（BUG-19）；声明放在最前面供加载逻辑使用
    var originalDraft by remember { mutableStateOf<OutboxItem?>(null) }
    var previewAtt by remember { mutableStateOf<AttInfo?>(null) }
    var editImg by remember { mutableStateOf<BodyBlock.Img?>(null) }
    var editLink by remember { mutableStateOf<BodyBlock.Lk?>(null) }
    var showCardTpl by remember { mutableStateOf(false) }
    var editCard by remember { mutableStateOf<BodyBlock.Card?>(null) }
    var showFestival by remember { mutableStateOf(false) }
    // 插入图片/卡片/链接后自动把光标落到它下面新加的文本块，直接就能接着打字
    var pendingFocusId by remember { mutableStateOf<Long?>(null) }
    // 发送前的硬校验用弹窗(而不是底部 Snackbar)：键盘弹出时 Snackbar 会被输入法挡住，
    // 用户看不到「请填写收件人」这类提示，误以为点了发送没反应
    var alertMsg by remember { mutableStateOf<String?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    // 内置字体(子集化后的衬线/楷体，各约1.7MB)：编辑区即时用真实字体渲染，
    // 不再依赖设备系统有没有对应中文字体(很多国产 ROM 没有 serif/cursive 中文，选了看不出变化)
    // 1.7MB 字体首次使用要复制到私有目录：放到 IO 线程，先用系统同族字体顶上，
    // 复制完自动换真实字体，进写信页不再卡一下主线程。
    val fontSerifFam by produceState<androidx.compose.ui.text.font.FontFamily>(
        initialValue = androidx.compose.ui.text.font.FontFamily.Serif, ctx
    ) { value = withContext(Dispatchers.IO) { assetFontFamily(ctx, "serif_sc.otf", androidx.compose.ui.text.font.FontFamily.Serif) } }
    val fontKaiFam by produceState<androidx.compose.ui.text.font.FontFamily>(
        initialValue = androidx.compose.ui.text.font.FontFamily.Cursive, ctx
    ) { value = withContext(Dispatchers.IO) { assetFontFamily(ctx, "kai_sc.otf", androidx.compose.ui.text.font.FontFamily.Cursive) } }

    LaunchedEffect(Unit) {
        accounts = db.accounts().all()
        contacts = db.contacts().all()
        val def = accounts.firstOrNull { it.isDefault } ?: accounts.firstOrNull()
        sendAccId = def?.id ?: -1
        cardMode = def?.cardDefault ?: false
        if (draftId > 0) {
            db.outbox().byId(draftId)?.let { o ->
                originalDraft = o   // 「不保存离开」用它把原内容写回，不然自动保存已经把旧版本覆盖了
                cc = TextFieldValue(o.ccAddr); bcc = TextFieldValue(o.bccAddr)
                // 草稿里存了抄送/密送却不打开显示行：用户看不到也删不掉，但发送时照样发出去（BUG-08）
                if (o.ccAddr.isNotBlank() || o.bccAddr.isNotBlank()) showCc = true
                subject = TextFieldValue(o.subject)
                atts = AttInfo.fromJson(o.attachmentsJson).filterNot {
                    it.cid == com.rogan.cloudmail.mail.SendWorker.CARD_AVATAR_CID
                }
                readReceipt = o.readReceipt; cardMode = o.cardMode; sendAccId = o.accountId
                val rows = o.toAddr.split(",", ";", "，", "；").map { it.trim() }.filter { it.isNotBlank() }
                toRows.clear(); toRows.addAll(rows.ifEmpty { listOf("") })
                autoTo.clear(); autoTo.addAll(rows) // 草稿里带入的收件人同样不算手动输入
                // 草稿里若已把名片 HTML 存进正文，还原成「名片开关打开」，正文不再重复一张名片
                val hadVcardDraft = o.bodyHtml.contains("<!--VCARD-->")
                blocks.clear(); blocks.addAll(htmlToBlocks(if (hadVcardDraft) stripVcard(o.bodyHtml) else o.bodyHtml, atts))
                if (hadVcardDraft) cardMode = true
            }
        } else if (reeditId > 0) {
            // 再次编辑(已发送)：收件人/抄送/主题/正文原样带入，可改可删，再点发送就是重新发一封
            db.messages().byId(reeditId)?.let { m ->
                toRows.clear(); toRows.addAll(m.toAddr.split(",", ";", "，", "；").map { it.trim() }.filter { it.isNotBlank() }.ifEmpty { listOf("") })
                if (m.ccAddr.isNotBlank()) { cc = TextFieldValue(m.ccAddr); showCc = true }
                // 密送以前没存进邮件实体，再次编辑就凭空丢了整批密送对象
                if (m.bccAddr.isNotBlank()) { bcc = TextFieldValue(m.bccAddr); showCc = true }
                subject = TextFieldValue(m.subject)
                sendAccId = m.accountId
                if (!m.loaded) {
                    db.accounts().byId(m.accountId)?.let { a ->
                        runCatching { kotlinx.coroutines.withContext(Dispatchers.IO) {
                            com.rogan.cloudmail.mail.MailService.loadFull(ctx, a, m, db) } }
                    }
                }
                val fresh = db.messages().byId(reeditId) ?: m
                atts = AttInfo.fromJson(fresh.attachmentsJson).filterNot {
                    it.cid == com.rogan.cloudmail.mail.SendWorker.CARD_AVATAR_CID
                }
                blocks.clear()
                // 再次编辑要还原「当时怎么发的」：名片不塞进正文，而是把名片开关打开；
                // 当时要了已读回执，这次也保持勾选。
                val hadVcard = fresh.bodyHtml.contains("<!--VCARD-->")
                blocks.addAll(htmlToBlocks(if (hadVcard) stripVcard(fresh.bodyHtml) else fresh.bodyHtml, atts))
                cardMode = hadVcard
                readReceipt = fresh.mdnAddr == com.rogan.cloudmail.mail.SendWorker.READ_RECEIPT_MARK
            }
        } else if (forwardId > 0) {
            // 转发：原样带入原邮件(可编辑主题/正文，附件同样带入)
            db.messages().byId(forwardId)?.let { m ->
                subject = TextFieldValue("转发：" + m.subject.ifBlank { "(无主题)" })
                if (!m.loaded) {
                    db.accounts().byId(m.accountId)?.let { a ->
                        runCatching { kotlinx.coroutines.withContext(Dispatchers.IO) {
                            com.rogan.cloudmail.mail.MailService.loadFull(ctx, a, m, db) } }
                    }
                }
                val fresh = db.messages().byId(forwardId) ?: m
                val allAtts = AttInfo.fromJson(fresh.attachmentsJson).filterNot {
                    it.cid == com.rogan.cloudmail.mail.SendWorker.CARD_AVATAR_CID
                }
                // 转发时大附件常常只有元数据、path 为空；不能静默丢掉让收件人以为附件还在
                val notDownloaded = allAtts.filter { !it.isInline && it.path.isBlank() }
                atts = allAtts.filterNot { !it.isInline && it.path.isBlank() }
                if (notDownloaded.isNotEmpty()) {
                    alertMsg = "有 ${notDownloaded.size} 个附件还没下载，转发不会带上它们：" +
                        notDownloaded.joinToString("、") { it.name } + "。请先回到原邮件点开附件下载后再转发。"
                }
                val hdrText = buildString {
                    appendLine("---------- 转发的邮件 ----------")
                    appendLine("发件人：${m.fromName.ifBlank { m.fromAddr }} <${m.fromAddr}>")
                    if (m.toAddr.isNotBlank()) appendLine("收件人：${m.toAddr}")
                    appendLine("日期：${fmtFull(m.date)}")
                    appendLine()
                }
                blocks.clear()
                blocks.add(BodyBlock.T(nextBlockId(), TextFieldValue(hdrText)))
                // 原邮件若带名片，正文里的名片引用的是原名片头像 cid；转发过滤掉头像附件后
                // 保留这块 HTML 只会得到裂图/空卡，整块剥掉，且不偷偷替换成转发人的名片
                val hadVcardFwd = fresh.bodyHtml.contains("<!--VCARD-->")
                blocks.addAll(htmlToBlocks(if (hadVcardFwd) stripVcard(fresh.bodyHtml) else fresh.bodyHtml, atts))
                if (hadVcardFwd) cardMode = false
            }
        }
        loadedDraft = true
    }

    // 录音计时(真实时长)
    LaunchedEffect(recording) {
        recSeconds = 0
        while (recording) { kotlinx.coroutines.delay(1000); recSeconds++ }
    }

    val acc = accounts.firstOrNull { it.id == sendAccId }

    /* ---------- 正文块操作 ---------- */

    /** 在光标处插入块：把光标所在文本块在光标处拆开，中间插入新块。
     *  - 光标位置用实时记录的 cursorBlockId/cursorPos(精确到字)，不再依赖弹窗打开后已丢失的焦点状态
     *  - 拆分后若光标后面只剩空白，不再生成空文本块(否则链接下面会多出几行空白)
     *  - 插入完成后自动把光标定位到新块后面的文本块(没有就在新块后面补一个)，直接可输入文字 */
    fun insertIntoBody(b: BodyBlock) {
        val cid = cursorBlockId
        val idx = if (cid != null) blocks.indexOfFirst { it.id == cid && it is BodyBlock.T } else -1
        var newTextId = -1L
        if (idx >= 0) {
            val t = blocks[idx] as BodyBlock.T
            val pos = cursorPos.coerceIn(0, t.tv.text.length)
            val before = t.tv.text.substring(0, pos)
            val after = t.tv.text.substring(pos)
            when {
                before.isEmpty() && after.isEmpty() -> {
                    // 光标所在的空正文块直接换成插入的内容，下面补一段同款样式的新正文
                    blocks[idx] = b
                    newTextId = nextBlockId()
                    blocks.add(idx + 1, BodyBlock.T(newTextId, TextFieldValue(""), t.color, t.font))
                }
                before.isEmpty() -> {
                    blocks[idx] = b
                    newTextId = nextBlockId()
                    blocks.add(idx + 1, BodyBlock.T(newTextId, TextFieldValue(after), t.color, t.font))
                }
                else -> {
                    blocks[idx] = BodyBlock.T(t.id, TextFieldValue(before), t.color, t.font)
                    blocks.add(idx + 1, b)
                    // 光标后面本来就有空正文块时直接复用它，避免反复插入后堆出一串空块
                    val nxt = blocks.getOrNull(idx + 2)
                    if (after.isBlank() && nxt is BodyBlock.T && nxt.tv.text.isBlank()) {
                        newTextId = nxt.id
                    } else {
                        newTextId = nextBlockId()
                        blocks.add(idx + 2, BodyBlock.T(newTextId, TextFieldValue(after), t.color, t.font))
                    }
                }
            }
        } else {
            // 找不到光标记录(如刚打开页面还没点进正文)：
            // - 正文只有唯一空块 → 插入内容排在最上面，正文块跟在后面
            // - 已有正文 → 插到最后一段非空正文紧后面，紧贴正文内容
            val onlyBlank = blocks.size == 1 && blocks[0] is BodyBlock.T && (blocks[0] as BodyBlock.T).tv.text.isBlank()
            if (onlyBlank) {
                blocks[0] = b
                newTextId = nextBlockId()
                blocks.add(1, BodyBlock.T(newTextId, TextFieldValue("")))
            } else {
                val lastIdx = blocks.indexOfLast { it is BodyBlock.T && it.tv.text.isNotBlank() }
                val at = if (lastIdx >= 0) lastIdx + 1 else blocks.size
                blocks.add(at, b)
                val nxt = blocks.getOrNull(at + 1)
                if (nxt is BodyBlock.T && nxt.tv.text.isBlank()) {
                    newTextId = nxt.id
                } else {
                    newTextId = nextBlockId()
                    blocks.add(at + 1, BodyBlock.T(newTextId, TextFieldValue("")))
                }
            }
        }
        // 插入后自动光标：找到新块后面的第一个文本块；没有就在新块正下方补一个(继承旁边的字体/字色)，
        // 并把光标定位过去 → 插入图片/卡片/链接后立刻就能继续打字，不用再找哪里能点
        run {
            val bi = blocks.indexOfFirst { it.id == b.id }
            var target: BodyBlock.T? = null
            if (bi >= 0) {
                for (i in bi + 1 until blocks.size) { val x = blocks[i]; if (x is BodyBlock.T) { target = x; break } }
                if (target == null) {
                    val prev = blocks.getOrNull(bi - 1) as? BodyBlock.T
                    val nt = BodyBlock.T(nextBlockId(), TextFieldValue(""), prev?.color ?: "", prev?.font ?: "")
                    blocks.add(bi + 1, nt); target = nt
                }
                target.let { t2 -> autoFocusId = t2!!.id; cursorBlockId = t2!!.id; cursorPos = 0 }
            }
        }
    }

    /** 删除图片/链接块后把正文重新合并成一个连续输入区：
     *  相邻的文本块合二为一，多余的空文本块去掉，避免出现“两个正文内容中间一条线”。 */
    fun normalizeBlocks() {
        // 1) 合并相邻文本块
        var i = 0
        while (i < blocks.size - 1) {
            val a = blocks[i]; val n = blocks[i + 1]
            if (a is BodyBlock.T && n is BodyBlock.T) {
                val merged = a.tv.text + n.tv.text
                // 相同颜色/字体才合并，否则保留前块的样式(边界文本少，几乎不影响)
                blocks[i] = BodyBlock.T(a.id, TextFieldValue(merged, androidx.compose.ui.text.TextRange(merged.length)),
                    a.color.ifBlank { n.color }, a.font.ifBlank { n.font })
                blocks.removeAt(i + 1)
            } else i++
        }
        // 2) 只剩图片/链接/卡片块时补一个文本块方便继续输入
        if (blocks.none { it is BodyBlock.T }) blocks.add(BodyBlock.T(nextBlockId(), TextFieldValue("")))
        // 3) 最后一个块不是文本块时，末尾再补一个空文本块：
        //    以前「名片卡/图片」卡在正文最底部，下面没有输入区，点卡片下方想让光标落到末尾
        //    完全没反应（转发带名片的邮件、给自己写信最容易遇到）
        if (blocks.lastOrNull() !is BodyBlock.T) {
            val prev = blocks.lastOrNull { it is BodyBlock.T } as? BodyBlock.T
            blocks.add(BodyBlock.T(nextBlockId(), TextFieldValue(""), prev?.color ?: "", prev?.font ?: ""))
        }
    }

    // 自动草稿 id：删图/删附件时要知道「本地这份副本还被哪条草稿引用」，判断前置（BUG-26）
    var autosaveDraftId by remember { mutableStateOf(-1L) }

    fun removeImgBlock(b: BodyBlock.Img) {
        blocks.remove(b)
        val gone = atts.firstOrNull { it.cid == b.att.cid }
        atts = atts.filter { it.cid != b.att.cid }
        // 本页自己复制进来的图片（拍照/选图）删掉块以后文件也要删，否则几十 MB 一直留在 filesDir
        if (gone != null && newLocalPaths.remove(gone.path)) {
            // 自动草稿里可能记着这份副本（快照已在 DB 写入），口径必须和 removeAtt 一致（BUG-26）。
            // deleteLocalAttachment 内部是 runBlocking + 两次 LIKE 全表扫描：点击回调在主线程，必须挪到 IO（BUG-17）
            val skipId = if (draftId > 0) draftId else autosaveDraftId
            kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) {
                com.rogan.cloudmail.mail.MailService.deleteLocalAttachment(ctx, gone.path, skipOutbox = skipId)
            }
        }
        normalizeBlocks()
    }

    fun removeLinkBlock(b: BodyBlock.Lk) {
        blocks.remove(b)
        normalizeBlocks()
    }

    /** 全部块 → 发送用 HTML */
    fun blocksToHtml(): String = blocks.mapNotNull { b ->
        when (b) {
            is BodyBlock.T -> if (b.tv.text.isBlank()) null else {
                // 彩色字体/字体样式：包一层 span 内联样式，对方邮箱原样显示同样颜色/字体；
                // font-family 写真实字体名+各平台回退(宋体/楷体)，不再只写泛型名导致对方端看不出变化
                val style = buildString {
                    if (b.color.isNotBlank()) append("color:${b.color};")
                    val ff = fontFamilyCss(b.font)
                    if (ff.isNotBlank()) append("font-family:$ff;")
                }
                if (style.isBlank()) plainToHtml(b.tv.text)
                else "<span style=\"$style\">${plainToHtml(b.tv.text)}</span>"
            }
            is BodyBlock.Img -> "<img src=\"cid:${b.att.cid}\" style=\"max-width:96%;border-radius:8px\"/>"
            // href 里的引号/尖括号必须转义：邮件正文是不可信输出，
            // 以前原样拼接，构造 https://a.com/x" onmouseover="..." 就能注入属性
            is BodyBlock.Lk -> "<a href=\"${escAttr(b.url)}\">${escXml(b.txt)}</a>"
            is BodyBlock.Card -> b.html
        }
    }.joinToString("<br/>")

    val fileAtts = atts.filter { !it.isInline }
    val hasContent = toRows.any { it.isNotBlank() } || cc.text.isNotBlank() || bcc.text.isNotBlank() ||
            subject.text.isNotBlank() || blocks.any { it !is BodyBlock.T || it.tv.text.isNotBlank() } || atts.isNotEmpty()

    // 用户亲手输入的内容(不含联系人/草稿/转发自动填入的收件人)：
    // 输入后全部删空(正文/主题/收件人/附件/链接/图片)则视为没输入过内容：返回不弹「保存草稿」提醒、也不自动存草稿；
    // 只有仍保留着至少一项手动输入的内容时才提醒/存草稿
    val hasManualContent = cc.text.isNotBlank() || bcc.text.isNotBlank() ||
            subject.text.isNotBlank() || blocks.any { it !is BodyBlock.T || it.tv.text.isNotBlank() } ||
            atts.isNotEmpty() || toRows.any { r ->
                val v = r.trim()
                v.isNotBlank() && toRows.count { it.trim() == v } > autoTo.count { it.trim() == v }
            }

    // 自动保存产生的草稿 id：首次自动保存创建草稿行后记下来，后续都更新这一行，避免重复插入多份草稿

    var savedOnExit by remember { mutableStateOf(false) }
    // 最近一次「真的写进草稿库」时的内容指纹：返回时拿它和当前内容比，
    // 一样就说明已经存过了，不再重复弹「要保存草稿吗」
    var savedSig by remember { mutableStateOf("") }
    // 点了「不保存离开」：之后任何自动保存/兜底保存都不许再落库，否则刚删掉的草稿会自己复活
    var noSave by remember { mutableStateOf(false) }
    // 存不了草稿时的真实原因（正在发送/已发出/正在重试），避免「已存入」的假提示（BUG-17）
    var saveNote by remember { mutableStateOf("") }
    // 自动保存、发送写库、退出删草稿共用一把锁：避免旧草稿覆盖刚写入的 DRAFT/SENDING/SCHEDULED
    val outboxWriteMutex = remember { Mutex() }

    // 当前这封邮件的全部可编辑内容压成一个字符串，用来判断「有没有未保存的改动」
    fun contentSig(): String = buildString {
        append(toRows.joinToString("|")); append('#')
        append(cc.text); append('#'); append(bcc.text); append('#'); append(subject.text); append('#')
        blocks.forEach { b -> when (b) {
            is BodyBlock.T -> { append('t'); append(b.tv.text); append(b.color); append(b.font); append('|') }
            is BodyBlock.Img -> { append('i'); append(b.att.path); append('|') }
            is BodyBlock.Lk -> { append('l'); append(b.url); append('|') }
            is BodyBlock.Card -> { append('c'); append(b.html.hashCode()); append('|') }
        } }
        append('#'); atts.forEach { append(it.name); append('@'); append(it.path); append('|') }
        append('#'); append(sendAccId); append('#'); append(readReceipt); append(cardMode)
    }

    var sending by remember { mutableStateOf(false) }

    // 是否弹「保存草稿」提醒：只有用户亲手输入过且当前仍保留着内容才算：
    // - 从联系人选的收件人 / 切换发件账号 / 打开已有草稿未再编辑：都不提醒，直接返回
    // - 输入后全选删空再返回：不算输入过内容，不提醒
    // - 手动输入的收件人/主题/正文/附件/录音仍保留着：提醒(防误丢内容)
    val shouldAskSave = !sending && !savedOnExit &&
        userEdited && hasManualContent && contentSig() != savedSig

    // 改为 suspend：不再 runBlocking 卡主线程。之前自动保存草稿用 runBlocking 在主线程同步写库，
    // 停止输入 1.5 秒后主线程被卡住，此时点发送/滑动列表都会没反应(点击被吞)，这是“点发送没反应/滑动顿一下”的根因
    suspend fun saveDraftNow(force: Boolean = false): Long {
        // 三种「没存」的原因要分开：草稿还没加载完/没写内容/用户选了不保存。
        // 以前一律 return -1 且不留原因，界面只能兜底说「可能正在发送或已被删除」（BUG-60）
        if (!loadedDraft) return -1L
        if (noSave) return -1L
        if (!hasContent) { saveNote = "还没写内容，存不了草稿"; return -1L }
        if (!force && sending) return -1L
        return try {
            outboxWriteMutex.withLock {
                val bodyHtml = blocksToHtml()
                val effId = if (draftId > 0) draftId else autosaveDraftId
                val existing = if (effId > 0) db.outbox().byId(effId) else null
                if (existing != null) {
                    // 正在发送/已入队/定时等待的邮件绝不能被自动保存改回 DRAFT；
                    // 之前这里把 SENDING/SCHEDULED 覆盖回 DRAFT，导致不发或重复投递。
                    // 正在发送/自动重试中：绝不能把内容改成 DRAFT，也不能谎报「已存入」；
                    // 返回 -1 让调用方给出真实原因（此前的实现返回 effId，界面提示「已存入」但什么都没写）
                    if (existing.status in setOf("SENDING", "QUEUED")) {
                        saveNote = "这封信正在发送或自动重试中，这次改动暂时存不进草稿"
                        return@withLock -1L
                    }
                    db.outbox().update(existing.copy(
                        accountId = sendAccId,
                        toAddr = toRows.map { it.trim() }.filter { it.isNotBlank() }.joinToString(","),
                        ccAddr = cc.text.trim(), bccAddr = bcc.text.trim(),
                        subject = subject.text, bodyHtml = bodyHtml,
                        attachmentsJson = atts.joinToString(",", "[", "]") { it.toJson() },
                        readReceipt = readReceipt, cardMode = cardMode,
                        // FAILED 的失败原因要保留，不能改一个字就变成“草稿”并把 error 清空
                        status = existing.status,
                        scheduledAt = existing.scheduledAt, error = existing.error,
                        updatedAt = System.currentTimeMillis()))
                    // 手动保存后刷新「打开时的快照」：否则之后选「不保存离开」会把刚保存的版本
                    // 一起回滚成打开时的旧内容，「不保存」应只丢弃未保存的改动（BUG-06）
                    runCatching { db.outbox().byId(existing.id)?.let { originalDraft = it } }
                    effId
                } else {
                    // effId 指向的那行已经不在了 = 定时邮件到点已真实发出（或已被别处删除）：
                    // 这时再 INSERT 会凭空多出一封「内容一模一样的草稿」，还可能被二次发出（BUG-18）
                    if (effId > 0) {
                        saveNote = "这封邮件已经发出（或已被删除），不再另存草稿"
                        return@withLock -1L
                    }
                    val newId = db.outbox().insert(OutboxItem(
                        accountId = sendAccId,
                        toAddr = toRows.map { it.trim() }.filter { it.isNotBlank() }.joinToString(","),
                        ccAddr = cc.text.trim(), bccAddr = bcc.text.trim(),
                        subject = subject.text, bodyHtml = bodyHtml,
                        attachmentsJson = atts.joinToString(",", "[", "]") { it.toJson() },
                        readReceipt = readReceipt, cardMode = cardMode,
                        scheduledAt = null, status = "DRAFT", updatedAt = System.currentTimeMillis()))
                    autosaveDraftId = newId
                    newId
                }
            }
        } catch (e: Exception) {
            saveNote = "草稿保存失败：${e.message ?: "存储空间可能不足"}"
            -1L
        }
    }

    // 进程被清理也能保住内容：内容停止变化 1.5 秒后自动存入草稿库(后台被杀前已落库，
    // 重新打开 APP 侧边栏「草稿/待发送」里原样保留，可继续编辑或直接发送)。未发送的邮件只要编辑过就一定会出现在草稿里。
    LaunchedEffect(Unit) {
        var lastSig = ""
        androidx.compose.runtime.snapshotFlow { contentSig() }.collect { sig ->
            if (loadedDraft && !noSave && sig != lastSig && sig.isNotEmpty()) {
                lastSig = sig
                kotlinx.coroutines.delay(1500) // 停止输入 1.5 秒后落库，避免每敲一个字都写库
                // 自动保存只负责「防丢内容」，不改变返回时的提示：
                // 用户自己点了「存草稿」才算已保存，之后返回不再追问；纯手写内容返回仍然问一次
                if (!noSave && !sending && userEdited && hasManualContent && sendAccId > 0 &&
                    contentSig() == sig) runCatching { saveDraftNow() }
            }
        }
    }

    // 离开页面/进程被回收前自动保存草稿，保证内容不丢
    DisposableEffect(Unit) {
        onDispose {
            // 只有用户手动输入过内容才自动存草稿；从联系人/转发自动带入的内容不算，返回时不误存也不误弹
            // 必须在后台线程写库：之前用 runBlocking 在主线程同步写库，切换到其他 APP 再回来时
            // 主线程可能正被这次写库占住，点发送的点击全被吞掉(看起来就是“完全没反应”)
            if (!noSave && !sending && loadedDraft && userEdited && hasManualContent && sendAccId > 0)
                kotlinx.coroutines.GlobalScope.launch { runCatching { saveDraftNow() } }
            runCatching { player?.release() }
        }
    }
    BackHandler(enabled = shouldAskSave) { showExit = true }

    // 一次可以选多张图片(最多 9 张)：以前 GetContent 只能选一张，发一组照片要反复点好几次
    val imagePick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNullOrEmpty()) return@rememberLauncherForActivityResult
        val overImages = (uris.size - 9).coerceAtLeast(0)
        scope.launch(Dispatchers.IO) {
            var added = 0; var skipped = 0; var lastErr = ""
            for (u in uris.take(9)) {
                runCatching {
                    // 用户可能在文件管理器里绕到「文件」页选到音频/压缩包：按真实 MIME 校验，
                    // 不是图片就明确提示并跳过，而不是假装“图片已上传”却什么都看不到
                    val shown0 = displayNameOf(ctx, u)
                    val mime0 = ctx.contentResolver.getType(u) ?: guessMime(shown0)
                    if (!mime0.startsWith("image/")) { skipped++; return@runCatching }
                    // 复制到一半用户退出页面时，页面 scope 会被取消：NonCancellable 让这次拷贝做完，
                    // 否则 filesDir 里留半个图片（BUG-29）
                    val f = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        copyUriToFile(ctx, u, "img_${System.currentTimeMillis()}_$added")
                    }
                    if (f.length() <= 0L) throw IllegalStateException("文件是 0 字节，可能来源已失效")
                    val cid = "img${System.currentTimeMillis()}$added"
                    val ai = AttInfo(shown0, f.absolutePath, mime0, true, cid)
                    kotlinx.coroutines.withContext(Dispatchers.Main) {
                        newLocalPaths.add(ai.path)
                        atts = atts + ai
                        userEdited = true
                        insertIntoBody(BodyBlock.Img(nextBlockId(), ai))
                    }
                    added++
                }.onFailure { lastErr = it.message ?: "" }
            }
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                toast = when {
                    overImages > 0 && added > 0 -> "已插入 $added 张图片，另有 $overImages 个超出单次 9 个限制，请再选一次"
                    added > 0 && skipped > 0 -> "已插入 $added 张图片，跳过 $skipped 个非图片文件"
                    added > 0 -> "已插入 $added 张图片，点击图片可预览或删除"
                    skipped > 0 -> "选中的不是图片，已跳过（要发文件请用「文件」）"
                    else -> "图片添加失败${if (lastErr.isBlank()) "" else "：$lastErr"}"
                }
            }
        }
    }
    // 文件也支持一次选多个(最多 9 个)，图片/视频/音频/文档/压缩包都可以
    val filePick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNullOrEmpty()) return@rememberLauncherForActivityResult
        val overFiles = (uris.size - 9).coerceAtLeast(0)
        scope.launch(Dispatchers.IO) {
            var added = 0
            var lastErr = ""
            for (u in uris.take(9)) {
                runCatching {
                    val shown = displayNameOf(ctx, u)
                    val mime = ctx.contentResolver.getType(u) ?: guessMime(shown)
                    // 先读 SIZE 再复制：几百 MB 的视频先全量复制进私有目录、复制完才被上限拦住，
                    // 既浪费时间又把存储写满（BUG-44）。读取中断/查不到才走复制后复检。
                    val declared = runCatching {
                        ctx.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)
                            ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L } ?: -1L
                    }.getOrDefault(-1L)
                    val accPre = acc
                    if (accPre != null && declared > 0) {
                        val already0 = atts.sumOf { x -> runCatching { File(x.path).length() }.getOrDefault(0L) }
                        if (already0 + declared > MailService.attachmentLimitBytes(accPre)) {
                            kotlinx.coroutines.withContext(Dispatchers.Main) {
                                alertMsg = "「$shown」${fmtSize(declared)}，加上已有附件会超过 " +
                                    "${accPre.email.substringAfter("@")} 普通附件上限${MailService.attachmentLimitText(accPre)}。" +
                                    "第三方客户端发不了「超大附件」：请压缩/分卷，或登录邮箱网页版用超大附件发送。"
                            }
                            return@runCatching
                        }
                    }
                    val f = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        copyUriToFile(ctx, u, "file_${System.currentTimeMillis()}_$added")
                    }
                    if (f.length() <= 0L) throw IllegalStateException("文件是 0 字节，可能来源已失效")
                    // 加附件时立刻按当前发件账号的普通附件上限拦截：70MB 这种文件不要等
                    // SMTP 上传半天再被服务器断开，用户只会看到“网络中断”。
                    val accNow = acc
                    if (accNow != null) {
                        val already = atts.sumOf { a -> runCatching { File(a.path).length() }.getOrDefault(0L) }
                        val limit = MailService.attachmentLimitBytes(accNow)
                        if (already + f.length() > limit) {
                            val thisSize = f.length()
                            f.delete()
                            kotlinx.coroutines.withContext(Dispatchers.Main) {
                                alertMsg = "「${shown}」${fmtSize(thisSize)}，加上已有附件会超过 " +
                                    "${accNow.email.substringAfter("@")} 普通附件上限${MailService.attachmentLimitText(accNow)}。" +
                                    "第三方客户端发不了「超大附件」：请压缩/分卷，或登录邮箱网页版用超大附件发送。"
                            }
                            return@runCatching
                        }
                    }
                    kotlinx.coroutines.withContext(Dispatchers.Main) {
                        newLocalPaths.add(f.absolutePath)
                        atts = atts + AttInfo(shown, f.absolutePath, mime, false, "")
                        userEdited = true
                    }
                    added++
                }.onFailure { lastErr = it.message ?: it.javaClass.simpleName }
            }
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                toast = when {
                    overFiles > 0 && added > 0 -> "已添加 $added 个附件，另有 $overFiles 个超出单次 9 个限制，请再选一次"
                    added > 0 -> "已添加 $added 个附件"
                    lastErr.isNotBlank() -> "附件添加失败：$lastErr"
                    else -> "附件添加失败：文件是 0 字节或已失效"
                }
            }
        }
    }
    // 拍照 / 录像：直接调用系统相机，拍完返回就插进正文(照片)或作为附件(视频)
    // 相机/录像会短暂把 APP 推到后台，部分系统（荣耀等）会回收 Activity；
    // 临时文件路径必须可保存，否则回来时变量已是 null，录好的视频被当成没录
    var camPhotoPath by rememberSaveable { mutableStateOf("") }
    var camVideoPath by rememberSaveable { mutableStateOf("") }
    var camPhotoPending by rememberSaveable { mutableStateOf(false) }
    var camPhotoHandled by rememberSaveable { mutableStateOf(false) }
    fun ingestPhoto(f: File) {
        if (camPhotoHandled) return
        if (!f.exists() || f.length() == 0L) {
            if (camPhotoPending) toast = "照片没有保存成功，请重试（相机可能没有写入文件）"
            // 失败也要收尾：否则 camPhotoPending 一直是 true，每次回到前台都重复弹这条提示（BUG-27）
            camPhotoPending = false; camPhotoHandled = true
            return
        }
        camPhotoHandled = true; camPhotoPending = false
        scope.launch(Dispatchers.IO) {
            val cid = "img${System.currentTimeMillis()}"
            // 相机输出在 cacheDir：系统清缓存/用户清缓存后附件就没了。先复制进 filesDir 再入正文。
            val keep = runCatching {
                val target = File(ctx.filesDir, "cam_${System.currentTimeMillis()}.jpg")
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    f.copyTo(target, overwrite = true)
                }
                runCatching { f.delete() }
                target
            }.getOrDefault(f)
            val ai = AttInfo("照片_${System.currentTimeMillis()}.jpg", keep.absolutePath, "image/jpeg", true, cid)
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                newLocalPaths.add(ai.path)
                atts = atts + ai; userEdited = true
                insertIntoBody(BodyBlock.Img(nextBlockId(), ai))
                toast = "照片已插入正文"
            }
        }
    }
    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { _ ->
        if (camPhotoPath.isNotBlank()) ingestPhoto(File(camPhotoPath))
    }
    // TakeVideo 的回调值是缩略图 Bitmap，很多相机不返回缩略图（返回 null），
    // 以前把 null 当成“没录成功”，把已经写好的视频删掉了，所以点勾后什么都没发生。
    // 现在只看输出文件本身是否存在、有没有内容；并且额外监听 ON_RESUME 兜底：
    // 荣耀/部分相机点勾后不回传 result，只把 Activity 还回来，靠回调永远收不到。
    var camVideoPending by rememberSaveable { mutableStateOf(false) }
    var camVideoHandled by rememberSaveable { mutableStateOf(false) }
    fun ingestVideo(f: File) {
        if (camVideoHandled) return
        if (!f.exists() || f.length() == 0L) {
            if (camVideoPending) toast = "录像没有保存成功，请重试（相机可能没有写入文件）"
            camVideoPending = false; camVideoHandled = true
            return
        }
        camVideoHandled = true; camVideoPending = false
        scope.launch(Dispatchers.IO) {
            // 同拍照：录像也在 cacheDir，先搬进 filesDir，避免清缓存后草稿/已发送里的视频失效
            val keep = runCatching {
                val target = File(ctx.filesDir, "vid_${System.currentTimeMillis()}.mp4")
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    f.copyTo(target, overwrite = true)
                }
                runCatching { f.delete() }
                target
            }.getOrDefault(f)
            val ai = AttInfo("录像_${System.currentTimeMillis()}.mp4", keep.absolutePath, "video/mp4", false, "", 0)
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                newLocalPaths.add(ai.path)
                atts = atts + ai; userEdited = true; toast = "录像已添加为附件"
            }
        }
    }
    val takeVideo = rememberLauncherForActivityResult(ActivityResultContracts.TakeVideo()) { _ ->
        if (camVideoPath.isNotBlank()) ingestVideo(File(camVideoPath))
    }
    val composeLifecycle = LocalLifecycleOwner.current
    DisposableEffect(composeLifecycle, camVideoPath) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (camPhotoPending && !camPhotoHandled && camPhotoPath.isNotBlank()) {
                    scope.launch { kotlinx.coroutines.delay(350); ingestPhoto(File(camPhotoPath)) }
                }
                if (camVideoPending && !camVideoHandled && camVideoPath.isNotBlank()) {
                    scope.launch { kotlinx.coroutines.delay(400); ingestVideo(File(camVideoPath)) }
                }
            }
        }
        composeLifecycle.lifecycle.addObserver(obs)
        onDispose { composeLifecycle.lifecycle.removeObserver(obs) }
    }
    val cameraPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) { toast = "需要相机权限才能拍照/录像"; return@rememberLauncherForActivityResult }
        val f = File(ctx.cacheDir, "cam_${System.currentTimeMillis()}.jpg")
        camPhotoPath = f.absolutePath
        camPhotoHandled = false
        camPhotoPending = true
        runCatching {
            takePicture.launch(androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f))
        }.onFailure { toast = "无法打开相机：${it.message ?: "相机不可用"}" }
    }
    fun launchVideo() {
        val f = File(ctx.cacheDir, "vid_${System.currentTimeMillis()}.mp4")
        camVideoPath = f.absolutePath
        camVideoHandled = false
        camVideoPending = true
        runCatching {
            takeVideo.launch(androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f))
        }.onFailure { toast = "无法打开录像：${it.message ?: "相机不可用"}" }
    }
    // 录像也要先拿 CAMERA 权限：以前只给拍照申请，点录像会直接
    // SecurityException(revoked permission CAMERA)，界面弹一大段英文
    val videoPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchVideo() else toast = "需要相机权限才能录像，请在系统设置里允许「缘由」使用相机"
    }
    val micPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            val f = File(ctx.cacheDir, "rec_${System.currentTimeMillis()}.m4a")
            recFile = f
            runCatching {
                MediaRecorder().apply {
                    setAudioSource(MediaRecorder.AudioSource.MIC)
                    setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setOutputFile(f.absolutePath)
                    prepare(); start()
                }.also { recorder = it }
                recording = true
            }.onFailure { toast = "录音启动失败：${it.message}" }
        } else toast = "需要麦克风权限才能录音"
    }

    fun stopRecording(save: Boolean) {
        val secs = recSeconds
        runCatching { recorder?.stop() }
        recorder?.release(); recorder = null
        recording = false
        if (save && recFile != null && recFile!!.exists() && recFile!!.length() > 0) {
            val mm = secs / 60; val ss = secs % 60
            val name = "录音(${mm}分${ss}秒).m4a"
            val src = recFile!!
            val target = File(ctx.filesDir, "rec_${System.currentTimeMillis()}.m4a")
            // 整份复制几百 MB 的录音不能放主线程：录音无时长上限，ON_STOP（锁屏/切后台）时
            // 主线程同步 copyTo 数秒起，极易 ANR（BUG-18）
            newLocalPaths.add(target.absolutePath)
            kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) {
                runCatching {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        src.copyTo(target, overwrite = true)
                        src.delete() // cacheDir 原件不再留一份同样大小的副本
                    }
                }
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    if (target.exists() && target.length() > 0L) {
                        atts = atts + AttInfo(name, target.absolutePath, "audio/mp4", false, "", dur = secs)
                        userEdited = true
                        toast = "录音已添加(${mm}分${ss}秒)"
                    } else {
                        newLocalPaths.remove(target.absolutePath)
                        toast = "录音保存失败：存储空间可能不足"
                    }
                }
            }
        } else recFile?.delete()
        recFile = null
    }

    // 录音中离开页面或切到后台/锁屏：MediaRecorder 不会自己停，麦克风一直占着、cache 里越录越大（BUG-17）。
    // ON_STOP 时按「保存」收尾，音频不丢；页面销毁时同样兜底，避免静默占用麦克风。
    DisposableEffect(composeLifecycle) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && recording) runCatching { stopRecording(true) }
        }
        composeLifecycle.lifecycle.addObserver(obs)
        onDispose {
            composeLifecycle.lifecycle.removeObserver(obs)
            if (recording) runCatching { stopRecording(false) }
            runCatching { recorder?.release() }
            recorder = null
        }
    }

    fun removeAtt(a: AttInfo) {
        atts = atts - a
        // 只删本页复制进来的临时副本；转发/草稿里的原附件只从列表移除，不动磁盘文件
        if (newLocalPaths.remove(a.path)) {
            // 草稿行里可能还记着这份副本：把自己这一条排除掉再判断引用，才不会误留垃圾也不会误删
            val skipId = if (draftId > 0) draftId else autosaveDraftId
            kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) {
                com.rogan.cloudmail.mail.MailService.deleteLocalAttachment(ctx, a.path, skipOutbox = skipId)
            }
        }
        // 从正文中移除对应图片块，并把正文重新合并为一个连续输入区
        val had = blocks.removeAll {
            (it is BodyBlock.Img && it.att.cid == a.cid) ||
                (it is BodyBlock.Card && a.cid.isNotBlank() && it.html.contains("cid:${a.cid}"))
        }
        if (had) normalizeBlocks()
    }

    // 发送看门狗：万一发送流程被异常卡住(数据库/系统繁忙)，45 秒后自动恢复发送按钮并提示，
    // 避免“发送图标永远变成转圈、再点没反应”卡死
    LaunchedEffect(sending) {
        if (sending) {
            kotlinx.coroutines.delay(45000)
            // 45 秒只恢复按钮，不能把 savedOnExit 清掉：邮件可能已入队正在发，
            // 清掉后用户再点发送会重复投递。提示先去已发送确认。
            if (sending) { sending = false; toast = "发送状态未知，请先到「已发送」确认，别急着重发" }
        }
    }

    fun doSend(scheduledAt: Long?) {
        // 发送中重复点击：给出可见提示而不是静默忽略(之前静默 return 会被误解为“点了没反应”)
        if (sending) { toast = "正在发送中，请稍候…"; return }
        val rcpt = toRows.map { it.trim() }.filter { it.isNotBlank() }
        // 收件人为空：必须弹窗明确提示(不能只靠底部 Snackbar，键盘挡住用户根本看不见)
        if (rcpt.isEmpty()) { alertMsg = "请填写收件人邮箱地址"; return }
        val bad = rcpt.filter { !emailRegex.matches(it) }
        if (bad.isNotEmpty()) { alertMsg = "这些不是有效的邮箱地址：${bad.joinToString("、")}，请检查后重试"; return }
        if (cc.text.isNotBlank()) {
            val badCc = cc.text.split(",", ";", "，", "；").map { it.trim() }.filter { it.isNotBlank() && !emailRegex.matches(it) }
            if (badCc.isNotEmpty()) { alertMsg = "抄送地址无效：${badCc.joinToString("、")}"; return }
        }
        if (bcc.text.isNotBlank()) {
            val badBcc = bcc.text.split(",", ";", "，", "；").map { it.trim() }.filter { it.isNotBlank() && !emailRegex.matches(it) }
            if (badBcc.isNotEmpty()) { alertMsg = "密送地址无效：${badBcc.joinToString("、")}"; return }
        }
        if (sendAccId <= 0 || acc == null) { alertMsg = "请先在侧边栏「添加邮箱账号」里添加一个邮箱账号"; return }
        // 普通附件上限：QQ/163 约 50MB，Outlook/Apple 约 20MB。第三方 SMTP 直发用不了
        // 网页版「超大附件」，所以这里在发送前就明确拦住，避免上传很久后“网络中断”
        val attTotal = atts.sumOf { a ->
            runCatching { java.io.File(a.path).length() }.getOrDefault(0L)
        }
        if (attTotal > MailService.attachmentLimitBytes(acc)) {
            alertMsg = "附件总大小 ${fmtSize(attTotal)}，超过 ${acc.email.substringAfter("@")} 普通附件上限" +
                "${MailService.attachmentLimitText(acc)}。第三方客户端发不了「超大附件」：" +
                "请把附件压缩/分卷，或登录邮箱网页版用超大附件发送。"
            return
        }
        val finalTo = rcpt.joinToString(",")
        // 立即给出“发送中”反馈(右上角转圈)，避免“点了发送没反应”；整个过程 try/catch，任何异常都会提示原因而不是默默无反应
        sending = true
        savedOnExit = true
        // 页面可能在写库/入队前被返回键销毁；rememberCoroutineScope 会一起取消，
        // 结果点了发送却什么都没发生。用进程级协程保证 SendWorker 一定被排上。
        kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) {
          try {
            val bodyHtml = blocksToHtml()
            var busySending = false
            var goneOnSend = false
            // 与自动保存共用锁：自动保存拿到旧行后不能覆盖这里刚写入的 SCHEDULED/DRAFT 状态
            val itemId = outboxWriteMutex.withLock {
                val effId = if (draftId > 0) draftId else autosaveDraftId
                val base = if (effId > 0) db.outbox().byId(effId) else null
                // 定时信到点时 Worker 已把这一行抢占成 SENDING 并开始投递；此时再点「发送」
                // 会把状态改回 DRAFT，第二个 Worker 又能抢到 → 收件人收到两封（BUG-04）
                if (base != null && base.status in setOf("SENDING", "QUEUED")) {
                    busySending = true
                    return@withLock -1L
                }
                // 打开这封定时信编辑期间，到点已被 Worker 真实发出并删行：这里再新建一行就是
                // 同一封信二次投递（saveDraftNow 早有守卫，doSend 漏了）（BUG-08）
                if (effId > 0 && base == null) {
                    goneOnSend = true
                    return@withLock -1L
                }
                val item = if (base != null) {
                    base.copy(
                        accountId = sendAccId, toAddr = finalTo, ccAddr = cc.text.trim(), bccAddr = bcc.text.trim(),
                        subject = subject.text, bodyHtml = bodyHtml,
                        attachmentsJson = atts.joinToString(",", "[", "]") { it.toJson() },
                        readReceipt = readReceipt, cardMode = cardMode,
                        scheduledAt = scheduledAt,
                        // 立即发送必须写成 DRAFT/待发送：SendWorker 要靠「抢占发送权」把状态从非 SENDING
                        // 改成 SENDING 才真的发。以前这里直接写 SENDING，Worker 抢占失败就退出，
                        // 结果所有立即发送（新邮件/回复/转发/再编辑/预览发送/草稿重发）全部不发出（3.9.5 回归）
                        status = if (scheduledAt != null) "SCHEDULED" else "DRAFT",
                        error = "", updatedAt = System.currentTimeMillis(),
                        kind = kindOf.ifBlank { base.kind })
                } else {
                    OutboxItem(
                        accountId = sendAccId, toAddr = finalTo, ccAddr = cc.text.trim(), bccAddr = bcc.text.trim(),
                        subject = subject.text, bodyHtml = bodyHtml,
                        attachmentsJson = atts.joinToString(",", "[", "]") { it.toJson() },
                        readReceipt = readReceipt, cardMode = cardMode,
                        scheduledAt = scheduledAt,
                        status = if (scheduledAt != null) "SCHEDULED" else "DRAFT",
                        updatedAt = System.currentTimeMillis(), kind = kindOf)
                }
                if (item.id > 0) { db.outbox().update(item); item.id } else db.outbox().insert(item)
            }
            if (goneOnSend) {
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    sending = false
                    savedOnExit = false
                    alertMsg = "这封信已经发出（或已被删除），不能再发一次。需要再发请另写一封"
                }
                return@launch
            }
            if (busySending) {
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    sending = false
                    savedOnExit = false
                    alertMsg = "这封信正在发送（或正在自动重试），等这次发送结束再点发送，避免收件人收到两封"
                }
                return@launch
            }
            // 这是一封「定时发送」的草稿改成立即发送：必须先把旧定时任务撤掉，
            // 否则到点它会再发一次(收件人收到两封)，或者把之后改过/失败的版本悄悄发出去
            if (scheduledAt == null) runCatching {
                com.rogan.cloudmail.mail.SendWorker.cancelScheduled(ctx, itemId)
            } else runCatching {
                // 对称补齐：正在自动重试的邮件改成定时后，必须撤掉那条 send_now 重试任务
                com.rogan.cloudmail.mail.SendWorker.cancelNow(ctx, itemId)
            }
            if (scheduledAt != null) {
                SendWorker.sendAt(ctx, itemId, scheduledAt)
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    toast = "定时发送已设置：${fmtFull(scheduledAt)}，APP 关闭后到点仍会自动真实发送"
                    kotlinx.coroutines.delay(1200); nav.backIfCurrent(selfEntry)
                }
            } else {
                SendWorker.sendNow(ctx, itemId)
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    // 发送状态由系统通知栏真实展示(正在发送/发送成功/失败)，不再在 APP 内弹文字提示
                    kotlinx.coroutines.delay(600); nav.backIfCurrent(selfEntry)
                }
            }
          } catch (e: Throwable) {
            // 捕获 Throwable：任何异常(包括罕见系统错误)都必须恢复按钮并给出提示，绝不静默无反应
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                sending = false
                savedOnExit = false
                toast = "发送失败：${e.message ?: "未知错误"}，请重试"
            }
          }
        }
    }

    // 提示条放在 Scaffold 的 snackbarHost 槽位(不会被顶栏遮住，之前“未填收件人点发送没提示”就是这个原因)。
    // 时长缩短：Snackbar 默认一挂就是 4 秒左右，插入图片/卡片后挡着正文没法马上接着打字；
    // 改成自绘小黑条 1.5 秒自动消失，想继续写正文直接点正文区域即可
    Scaffold(
        snackbarHost = {
            LaunchedEffect(toast) {
                // 成功类提示(录音/附件/图片已添加)0.7 秒刚好能看见又不拖沓，之前 1.5 秒太久；
                // 失败/错误类仍保留 1.5 秒，太短会来不及看清原因
                if (toast != null) { delay(if (toast!!.endsWith("已添加)") || toast!!.endsWith("已添加")) 700L else 1500L); toast = null }
            }
            toast?.let { t ->
                Surface(
                    shape = RoundedCornerShape(18.dp), color = InkHigh,
                    border = androidx.compose.foundation.BorderStroke(1.dp, InkLine),
                    shadowElevation = 6.dp, modifier = Modifier.padding(bottom = 72.dp)
                ) {
                    Text(t, color = Cream, fontSize = 12.5.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
                }
            }
        },
        topBar = {
            YyTopBar(
                title = if (draftId > 0) "继续写" else "写邮件",
                subtitle = acc?.let { "从 ${it.nickname.ifBlank { it.email }} 发出" } ?: "选择发件账号后发送",
                onBack = { if (shouldAskSave) showExit = true else nav.safeBack() },
                leading = { YyIconBtn(Icons.Default.Close, "关闭", onClick = { if (shouldAskSave) showExit = true else nav.safeBack() }) },
                actions = {
                    // 预览：随时看“发出去长什么样”，内容改一次预览就跟着变
                    YyIconBtn(Icons.Default.Visibility, "预览邮件") { showPreview = true }
                    // 存草稿：以前只能靠返回时的弹窗保存，现在有独立按钮，点完直接落库
                    YyIconBtn(
                        Icons.Default.Save, "存草稿",
                        tint = if (savingDraft) Amber else Cream,
                        onClick = {
                            if (savingDraft) return@YyIconBtn
                            savingDraft = true
                            scope.launch {
                                val id = saveDraftNow()
                                savingDraft = false
                                toast = if (id > 0) "已存入「草稿/待发送」，返回不会再问是否保存"
                                        else saveNote.ifBlank { "还没写内容，存不了草稿" }
                                if (id > 0) { savedOnExit = true; savedSig = contentSig() }
                            }
                        }
                    )
                    Box {
                        YyIconBtn(Icons.Default.MoreVert, "更多") { moreMenu = true }
                        DropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }) {
                            DropdownMenuItem(text = { Text("🔗 插入链接") },
                                onClick = { moreMenu = false; showLink = true })
                            DropdownMenuItem(text = { Text(if (recording) "⏹ 结束录音" else "🎙 录音") },
                                onClick = {
                                    moreMenu = false
                                    if (recording) stopRecording(true)
                                    else micPerm.launch(Manifest.permission.RECORD_AUDIO)
                                })
                            DropdownMenuItem(text = { Text("📷 拍照") },
                                onClick = { moreMenu = false; cameraPerm.launch(Manifest.permission.CAMERA) })
                            DropdownMenuItem(text = { Text("🎥 录像") },
                                onClick = { moreMenu = false; videoPerm.launch(Manifest.permission.CAMERA) })
                            DropdownMenuItem(text = { Text("🎏 节日模板") },
                                onClick = { moreMenu = false; showFestival = true })
                            DropdownMenuItem(text = { Text("🕘 定时发送 / ⏳ 写给未来") },
                                onClick = { moreMenu = false; showSchedule = true })
                        }
                    }
                    if (sending) {
                        CircularProgressIndicator(
                            Modifier.size(20.dp).padding(end = 8.dp), strokeWidth = 2.dp, color = Amber
                        )
                    } else {
                        Box(Modifier.padding(start = 4.dp)) {
                            YyButton("发送", { doSend(null) }, icon = Icons.Default.Send, enabled = !sending)
                        }
                    }
                }
            )
        }
    ) { pad ->
        if (recording) {
            AlertDialog(onDismissRequest = {},
                title = { Text("正在录音…") },
                text = { Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${recSeconds / 60}:${(recSeconds % 60).toString().padStart(2, '0')}", fontSize = 32.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text("录音时长实时计时，无上限", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } },
                confirmButton = { TextButton(onClick = { stopRecording(true) }) { Text("保存") } },
                dismissButton = { TextButton(onClick = { stopRecording(false) }) { Text("取消录音") } })
        }
        // imePadding：弹出键盘时整个编辑区自动上移，键盘永远不挡住正在输入的正文光标处。
        // 键盘弹出时再把正在输入的正文块滚进可视区：之前插入图片/卡片后正文被推到键盘下面，
        // 继续打字看不见自己输了什么；现在键盘一弹出/切换输入块就自动滚到正在编辑的那一块
        val bodyListState = androidx.compose.foundation.lazy.rememberLazyListState()
        val imeBottom = androidx.compose.foundation.layout.WindowInsets.ime
            .getBottom(androidx.compose.ui.platform.LocalDensity.current)
        // 键盘跟随(彻底版)：不止键盘弹出时滚一次，而是每次输入/光标落到某个正文块时都检查：
        // 该块整块不在可视区→按 key 精确滚到它；块底部被键盘/屏幕裁掉→把被裁的部分滚上来。
        // 这样不管是纯文字、图片/卡片/链接下面接着输入、还是多块混排，输入内容永远在键盘上方可见。
        val scrollScope = androidx.compose.runtime.rememberCoroutineScope()
        fun ensureBlockVisible(id: Long) {
            val info = bodyListState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }
            if (info == null) {
                val idx = blocks.indexOfFirst { it.id == id }
                if (idx >= 0) {
                    // 固定区块数=账号/收件人/名片行/主题/工具行共 5 个，抄送/密送打开时再多 2 个
                    val header = 5 + if (showCc) 2 else 0
                    scrollScope.launch { runCatching { bodyListState.animateScrollToItem(idx + header) } }
                }
            } else {
                val overflow = info.offset + info.size + 60 - bodyListState.layoutInfo.viewportSize.height
                if (overflow > 0) scrollScope.launch { runCatching { bodyListState.animateScrollBy(overflow.toFloat()) } }
            }
        }
        LaunchedEffect(imeBottom, focusBlockId) {
            if (imeBottom > 0 && focusBlockId != null) {
                androidx.compose.runtime.withFrameNanos { }
                ensureBlockVisible(focusBlockId!!)
            }
        }
        LazyColumn(state = bodyListState, modifier = Modifier.padding(pad).fillMaxSize().imePadding().padding(horizontal = 14.dp)) {
            // 发件账号选择
            item {
                if (accounts.isEmpty()) {
                    Text("还没有添加邮箱账号，请先在侧边栏「添加邮箱账号」中添加",
                        color = Amber, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
                } else {
                    // 发件账号选择。账号一多，原来那种「名字 <邮箱> (主)」一行文字很容易读串：
                    // 邮箱一长就被截断、主账号标记挤在行尾，几个账号看着都差不多。
                    // 现在做成两行卡片：上面名字（主账号带标记），下面完整邮箱，点开是同样排版的候选列表。
                    Box {
                        Surface(
                            onClick = { showAccMenu = true },
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AccountFace(acc)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            acc?.nickname?.ifBlank { acc.email } ?: "选择发件账号",
                                            fontSize = 14.sp, fontWeight = FontWeight.Medium,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        if (acc?.isDefault == true) {
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                "主账号", fontSize = 10.sp, color = Amber,
                                                modifier = Modifier
                                                    .background(AmberWash, RoundedCornerShape(6.dp))
                                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        acc?.email ?: "点击选择", fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Icon(Icons.Default.ExpandMore, "展开", Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        DropdownMenu(
                            expanded = showAccMenu,
                            onDismissRequest = { showAccMenu = false },
                            modifier = Modifier.widthIn(min = 260.dp, max = 340.dp)
                        ) {
                            accounts.forEach { a ->
                                val chosen = a.id == sendAccId
                                DropdownMenuItem(
                                    text = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            AccountFace(a)
                                            Spacer(Modifier.width(10.dp))
                                            Column(Modifier.weight(1f)) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Text(
                                                        a.nickname.ifBlank { a.email },
                                                        fontSize = 14.sp,
                                                        fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal,
                                                        color = if (chosen) Amber else MaterialTheme.colorScheme.onSurface,
                                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f, fill = false)
                                                    )
                                                    if (a.isDefault) {
                                                        Spacer(Modifier.width(6.dp))
                                                        Text(
                                                            "主", fontSize = 10.sp, color = Amber,
                                                            modifier = Modifier
                                                                .background(AmberWash, RoundedCornerShape(6.dp))
                                                                .padding(horizontal = 5.dp, vertical = 1.dp)
                                                        )
                                                    }
                                                }
                                                Text(
                                                    a.email, fontSize = 12.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            if (chosen) {
                                                Spacer(Modifier.width(6.dp))
                                                Icon(Icons.Default.Check, "当前", Modifier.size(16.dp), tint = Amber)
                                            }
                                        }
                                    },
                                    onClick = {
                                        sendAccId = a.id
                                        cardMode = a.cardDefault
                                        showAccMenu = false
                                    }
                                )
                            }
                        }
                    }
                    HorizontalDivider()
                }
            }
            // 收件人：一行一个邮箱，可添加/删除多行
            item {
                Column {
                    toRows.forEachIndexed { i, _ ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (i == 0) "收件人" else "", fontSize = 14.sp, modifier = Modifier.width(56.dp))
                            // 收件人前显示真实头像：地址一改，头像跟着换；不是合法邮箱就不显示，
                            // 这样一眼能确认自己到底发给了谁（机构显示 logo，个人显示 QQ/Gravatar）
                            val addrNow = toRows[i].trim()
                            if (emailRegex.matches(addrNow)) {
                                SenderAvatar(addrNow.substringBefore("@"), addrNow, 26.dp)
                                Spacer(Modifier.width(8.dp))
                            }
                            TextField(value = toRows[i], onValueChange = { toRows[i] = it; userEdited = true },
                                placeholder = { Text("输入邮箱地址", fontSize = 13.sp) },
                                modifier = Modifier.weight(1f), singleLine = true,
                                isError = toRows[i].isNotBlank() && !emailRegex.matches(toRows[i].trim()),
                                colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent))
                            if (toRows.size > 1) IconButton(onClick = { toRows.removeAt(i); userEdited = true }) {
                                Icon(Icons.Default.RemoveCircleOutline, "删除此收件人", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { toRows.add("") }) {
                            Icon(Icons.Default.Add, null, Modifier.size(16.dp)); Text(" 添加收件人", fontSize = 13.sp)
                        }
                        TextButton(onClick = { showContactMenu = !showContactMenu }) {
                            Icon(Icons.Default.Contacts, null, Modifier.size(16.dp)); Text(" 从联系人选", fontSize = 13.sp)
                        }
                    }
                    if (showContactMenu) {
                        // 多联系人时原来是一条条纯文字往下堆，名字长一点就和 <邮箱> 折成两三行、
                        // 没有头像也分不清谁是谁。改成独立的选择弹窗：头像 + 名字/邮箱两行、可搜索、可滚动。
                        ContactPickerDialog(
                            contacts = contacts,
                            preselect = toRows.filter { it.isNotBlank() }.map { it.trim().lowercase() }.toSet(),
                            onDismiss = { showContactMenu = false },
                            onPick = { c ->
                                val blankIdx = toRows.indexOfFirst { it.isBlank() }
                                if (blankIdx >= 0) toRows[blankIdx] = c.email else toRows.add(c.email)
                                autoTo.add(c.email) // 从联系人选的不算手动输入
                                showContactMenu = false
                            }
                        )
                    }
                }
            }
            item {
                // FlowRow 自动换行：不管抄送/密送有没有打开，名片开关/「预览」都完整可见可点，
                // 不再因为一行挤不下被裁掉(之前预览按钮被挤出屏幕，用户以为只有打开抄送才能预览名片)
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(0.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp)) {
                    TextButton(onClick = { showCc = !showCc }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)) {
                        Text(if (showCc) "隐藏抄送/密送" else "抄送/密送", fontSize = 13.sp) }
                    // 每个开关和它的文字捆在同一个 Row：FlowRow 换行时开关绝不会单独跑到另一行，
                    // 之前「名片」开关被换到第二行、正好落在「名片预览」前面，被误当成预览的开关
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("已读回执", fontSize = 13.sp)
                        Switch(checked = readReceipt, onCheckedChange = { readReceipt = it; userEdited = true })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("名片", fontSize = 13.sp)
                        Switch(checked = cardMode, onCheckedChange = { cardMode = it })
                    }
                    Spacer(Modifier.width(4.dp))
                    // 名片预览做成蓝色加粗+眼睛图标的醒目按钮，和普通开关一眼区分开
                    TextButton(onClick = { showCardPreview = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary)) {
                        Icon(Icons.Default.Visibility, null, Modifier.size(15.dp))
                        Text("名片预览", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Text("名片内容在「设置→点击邮箱账号→名片(资料卡)信息」中编辑", fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
            }
            if (showCc) {
                item { FieldRow("抄送", cc, { cc = it; userEdited = true }) }
                item { FieldRow("密送", bcc, { bcc = it; userEdited = true }) }
            }
            item {
                // 主题行用 BasicTextField(不带 M3 TextField 的固定内边距)：固定 height(46.dp) 会把
                // 「主题」两个字纵向裁掉一半，BasicTextField 高度自适应，占位文字完整显示，行高保持紧凑
                androidx.compose.foundation.text.BasicTextField(
                    value = subject, onValueChange = { subject = it; userEdited = true },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onSurface),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    decorationBox = { inner ->
                        androidx.compose.foundation.layout.Box {
                            if (subject.text.isEmpty()) Text("主题", fontSize = 15.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f))
                            inner()
                        }
                    })
                HorizontalDivider()
            }
            // 常驻样式工具行(在正文上方，不用滑动就能看到)：图片/文件/卡片 + 字色/字体。
            // 之前放在页面最底部，用户根本不知道下面还有这些功能
            item { ComposeStyleToolbar(
                blocks = blocks, cursorBlockId = cursorBlockId,
                onPickImage = { imagePick.launch(arrayOf("image/*")) },
                onPickFile = { filePick.launch(arrayOf("*/*")) },
                onShowCard = { showCardTpl = true },
                onUserEdit = { userEdited = true }) }
            // 正文块(文本/图片/链接/卡片)
            // 正文：块式编辑(文本/图片/链接)；正文块默认更高，方便写长内容
            items(blocks, key = { it.id }) { b ->
                when (b) {
                    is BodyBlock.T -> {
                        // 本块的彩色字体/字体样式：编辑时即时生效，发送后对方看到一样的颜色/字体
                        val tvColor = if (b.color.isNotBlank()) {
                            runCatching { androidx.compose.ui.graphics.Color(android.graphics.Color.parseColor(b.color)) }.getOrDefault(Color.Unspecified)
                        } else Color.Unspecified
                        val tvFont = when (b.font) {
                            "serif" -> androidx.compose.ui.text.font.FontFamily.Serif
                            "monospace" -> androidx.compose.ui.text.font.FontFamily.Monospace
                            "cursive" -> androidx.compose.ui.text.font.FontFamily.Cursive
                            "sans-serif" -> androidx.compose.ui.text.font.FontFamily.SansSerif
                            else -> androidx.compose.ui.text.font.FontFamily.Default
                        }
                        // 插入图片/卡片/链接后自动把光标定位到这个文本块：直接可继续输入文字，
                        // 不用再手动点下面哪里能输入；点其他任意位置输入也仍然照常可用
                        val focusReq = remember { FocusRequester() }
                        androidx.compose.runtime.LaunchedEffect(autoFocusId) {
                            if (autoFocusId == b.id) {
                                runCatching { focusReq.requestFocus() }
                                if (autoFocusId == b.id) autoFocusId = null
                            }
                        }
                        TextField(
                        value = b.tv,
                        onValueChange = { i ->
                            val idx = blocks.indexOfFirst { it.id == b.id }
                            if (idx >= 0) blocks[idx] = BodyBlock.T(b.id, i, b.color, b.font)
                            // 每次输入都记录真实光标位置：插入链接时永远精确落在这里
                            cursorBlockId = b.id; cursorPos = i.selection.end
                            userEdited = true
                            runCatching { ensureBlockVisible(b.id) } // 每次输入都跟随：光标所在行永远在键盘上方
                        },
                        placeholder = {
                            // 空占位文字只在唯一正文块显示：插入链接/图片后拆出的空块不再显示
                            // “正文内容…”，避免看起来像链接下面又多了一个正文
                            if (blocks.size == 1) Text("正文内容…", fontSize = 14.sp) else Spacer(Modifier.height(0.dp))
                        },
                        // 所见即所得：正文里的 [文字](链接) 显示成蓝色下划线的「文字」(括号/地址不显示)，
                        // 发送时仍真实转成 <a> 超链接。光标/选区偏移在 MdLinkOffsetMap 中精确映射，编辑不受影响
                        visualTransformation = mdLinkVisual(),
                        modifier = Modifier.fillMaxWidth().defaultMinSize(
                            // 只有唯一正文块(空邮件初始)才撑满高度；链接/图片插入后拆出的相邻文本块保持紧凑，
                            // 视觉上仍是一个连续正文区，不再出现“两个大正文块”的观感
                            minHeight = if (blocks.size == 1) 180.dp else 40.dp)
                            .focusRequester(focusReq)
                            .onFocusChanged {
                                if (it.isFocused) {
                                    focusBlockId = b.id
                                    cursorBlockId = b.id
                                    cursorPos = b.tv.selection.end
                                }
                            },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                            // 底部指示线透明：多块正文(草稿中的图片/链接)之间不再显示一条横线，视觉上就是一个连续的正文区
                            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                            disabledIndicatorColor = Color.Transparent),
                        textStyle = androidx.compose.material3.LocalTextStyle.current.copy(
                            color = if (tvColor == Color.Unspecified) MaterialTheme.colorScheme.onSurface else tvColor,
                            fontFamily = when (b.font) {
                                "serif" -> fontSerifFam; "cursive" -> fontKaiFam; else -> tvFont }))
                    }
                    // 编辑视图与发送效果一致：图片块就只显示图片本身，下方不再挂“删除/预览”文字行；
                    // 点击图片=全屏预览(弹窗里可删除)，长按图片=直接从正文删除。
                    // 点击热区严格限定在图片自身的显示范围：图片后面/下面的空白属于正文输入区，
                    // 之前热区跟着整行/整块走，点图片下面两三行也会弹出图片编辑，挡住了接着打字
                    is BodyBlock.Img -> Box(
                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        contentAlignment = Alignment.Center) {
                        // 图片块加圆角+淡描边(只在编辑区显示)：一眼看出“这是一张图片块”不是文字，
                        // 点它=编辑图片，点旁边空白=继续打字
                        AsyncImage(model = File(b.att.path), contentDescription = b.att.name,
                            modifier = Modifier.clip(RoundedCornerShape(10.dp))
                                .border(1.dp, Color(0x33808080), RoundedCornerShape(10.dp))
                                .combinedClickable(
                                onClick = { editImg = b },
                                onLongClick = { removeImgBlock(b); toast = "已从正文中删除这张图片" }),
                            contentScale = ContentScale.FillWidth)
                    }
                    // 编辑视图与发送效果一致：链接块就只显示蓝色下划线的链接文字(发送后就是这个样子)；
                    // 点击=用内置浏览器打开链接，长按=弹出编辑/删除(编辑弹窗里可改文字地址或删除)
                    // 链接块加淡蓝底+圆角(只在编辑区显示)：一眼看出“这是一个链接块”不是正文文字
                    is BodyBlock.Lk -> Text(b.txt, color = Amber, fontSize = 15.sp,
                        textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
                            .background(AmberWash, RoundedCornerShape(8.dp))
                            .combinedClickable(
                            onClick = {
                                runCatching { nav.navigate("browser/" + android.net.Uri.encode(b.url)) }.onFailure {
                                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(b.url))) }
                                }
                            },
                            onLongClick = { editLink = b }))
                    // 编辑视图与发送效果一致：卡片块就只显示卡片本身，下方不再挂“重新编辑/删除”文字行；
                    // 点击卡片=弹出操作菜单(重新编辑/删除)，长按卡片=直接重新编辑。
                    // 点击热区精确到卡片本身：WebView 用 wrap-content 自身量内容高(之前手动量一次、
                    // 量偏大/失败时卡片下方多出一截“空白却点得出菜单”的区域)，内容到哪热区就到哪，
                    // 卡片下面第一行就能直接打字
                    is BodyBlock.Card -> {
                        var cardMenu by remember(b.id) { mutableStateOf(false) }
                        val previewHtml = buildString {
                            var h = b.html
                            atts.filter { it.cid.isNotBlank() && it.path.isNotBlank() && File(it.path).exists() }
                                .forEach { a -> h = h.replace(Regex("""cid:${Regex.escape(a.cid)}(?=["')\s>])"""), "file://${a.path}") }
                            append("<html><head><meta name='viewport' content='width=device-width,initial-scale=1'/>${fontFaceCss()}</head>")
                            append("<body style='margin:0;font-family:sans-serif'>")
                            append(h)
                            append("</body></html>")
                        }
                        Box(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            AndroidView(factory = { vctx ->
                                android.webkit.WebView(vctx).apply {
                                    settings.javaScriptEnabled = false
                                    settings.allowFileAccess = true
                                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                                    // 不抢触摸/焦点：首次点卡片的响应更快，也不会被 WebView 吞掉第一次点击
                                    isFocusable = false; isClickable = false; isLongClickable = false
                                    isHapticFeedbackEnabled = false
                                    // 卡片里的链接一律走 APP 内置浏览器(可复制链接/再用系统浏览器打开)，
                                        // 不再一点就跳出 APP
                                    webViewClient = object : android.webkit.WebViewClient() {
                                        override fun shouldOverrideUrlLoading(view: android.webkit.WebView, u: String): Boolean {
                                            return if (u.startsWith("http://") || u.startsWith("https://")) {
                                                runCatching { nav.navigate("browser/" + android.net.Uri.encode(u)) }
                                                true
                                            } else false
                                        }
                                    }
                                }
                            }, update = { wv ->
                                // 内容没变就不重复 loadData(避免每次重组整页重载，点卡片时更跟手)
                                if (wv.tag != previewHtml) {
                                    wv.tag = previewHtml
                                    wv.loadDataWithBaseURL("file:///android_asset/", previewHtml, "text/html", "utf-8", null)
                                }
                            }, onRelease = { wv ->
                                // Compose 销毁 AndroidView 不会自动 destroy WebView；卡片删掉/退出写信页后
                                // 渲染进程仍常驻，反复编辑大卡片会越积越多。先停加载再清引用。
                                runCatching {
                                    wv.stopLoading()
                                    wv.loadUrl("about:blank")
                                    wv.removeAllViews()
                                    wv.destroy()
                                }
                            }, modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp))
                            Box(Modifier.matchParentSize().combinedClickable(
                                onClick = { cardMenu = true },
                                onLongClick = { editCard = b }))
                        }
                        androidx.compose.material3.DropdownMenu(expanded = cardMenu, onDismissRequest = { cardMenu = false }) {
                            androidx.compose.material3.DropdownMenuItem(text = { Text("✎ 重新编辑") },
                                onClick = { cardMenu = false; editCard = b })
                            androidx.compose.material3.DropdownMenuItem(text = { Text("🗑 删除卡片") },
                                onClick = { cardMenu = false; blocks.remove(b); normalizeBlocks(); toast = "卡片已删除" })
                        }
                    }
                }
            }
            // 附件：默认就把所有附件摊开成一行横向缩略卡，不再点“展开”往下顶正文。
            // 附件多时横向滑动即可；点卡片直接预览，长按移除。
            if (fileAtts.isNotEmpty()) {
                item {
                    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.AttachFile, null, Modifier.size(17.dp), tint = Amber)
                            Text("附件 (${fileAtts.size})", fontSize = 13.sp, fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(start = 7.dp))
                            Spacer(Modifier.weight(1f))
                            Text("点卡片预览", fontSize = 11.sp, color = CreamDim)
                        }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)) {
                            items(fileAtts) { a ->
                                val sz = File(a.path).takeIf { it.exists() }?.length() ?: 0L
                                Column(Modifier.width(128.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(InkRaised)
                                    .border(1.dp, Color(0xFF2B303C), RoundedCornerShape(14.dp))
                                    .clickable { previewAtt = a }
                                    .padding(8.dp)) {
                                    Box(Modifier.fillMaxWidth().height(70.dp).clip(RoundedCornerShape(10.dp))
                                        .background(Color(0xFF232833)), contentAlignment = Alignment.Center) {
                                        val kind = attKind(a.name, a.mime, a.path)
                                        val file = File(a.path)
                                        when {
                                            file.exists() && file.length() > 0 && kind == AttKind.IMAGE -> AsyncImage(
                                                model = file, contentDescription = a.name,
                                                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop
                                            )
                                            // 录像/相册视频：显示真实首帧，而不是一个默认播放三角
                                            file.exists() && file.length() > 0 && kind == AttKind.VIDEO -> VideoThumb(
                                                a.path, Modifier.fillMaxSize()
                                            )
                                            file.exists() && file.length() > 0 && kind == AttKind.AUDIO -> AudioCover(
                                                a.path, Modifier.fillMaxSize()
                                            )
                                            file.exists() && file.length() > 0 && kind == AttKind.APK -> ApkIcon(
                                                a.path, Modifier.fillMaxSize()
                                            )
                                            else -> Icon(
                                                when (kind) {
                                                    AttKind.VIDEO -> Icons.Default.PlayCircle
                                                    AttKind.AUDIO -> Icons.Default.Headphones
                                                    else -> attIcon(kind)
                                                }, null, tint = Amber, modifier = Modifier.size(28.dp)
                                            )
                                        }
                                    }
                                    Text(a.name, fontSize = 11.5.sp, color = Cream, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(if (sz > 0) fmtSize(sz) else "待发送", fontSize = 10.sp, color = CreamDim,
                                            modifier = Modifier.weight(1f))
                                        Icon(Icons.Default.Close, "移除", tint = Danger, modifier = Modifier.size(16.dp)
                                            .clickable { removeAtt(a) })
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(30.dp)) }
        }

        // 正文图片：全屏预览 / 删除
        editImg?.let { b ->
            AlertDialog(onDismissRequest = { editImg = null },
                title = { Text(b.att.name, fontSize = 15.sp) },
                text = {
                    AsyncImage(model = File(b.att.path), contentDescription = null,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp), contentScale = ContentScale.Fit)
                },
                confirmButton = { TextButton(onClick = { removeImgBlock(b); editImg = null; toast = "已从正文中删除这张图片" }) { Text("从正文删除", color = Amber) } },
                dismissButton = { TextButton(onClick = { editImg = null }) { Text("关闭") } })
        }

        // 链接：编辑 / 删除
        editLink?.let { lk ->
            var lt by remember(lk.id) { mutableStateOf(TextFieldValue(lk.txt)) }
            var lu by remember(lk.id) { mutableStateOf(TextFieldValue(lk.url)) }
            var linkErr by remember { mutableStateOf<String?>(null) }
            AlertDialog(onDismissRequest = { editLink = null },
                title = { Text("编辑超链接") },
                text = {
                    Column {
                        TextField(value = lt, onValueChange = { lt = it }, label = { Text("显示的文字") })
                        TextField(value = lu, onValueChange = { lu = it }, label = { Text("链接地址") })
                        linkErr?.let { Text(it, fontSize = 12.sp, color = Amber) }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val u = lu.text.trim()
                        val okUrl = Regex("^https?://[A-Za-z0-9.-]+\\.[A-Za-z]{2,}[^\\s\"<>]*$").matches(u)
                        when {
                            lt.text.isBlank() -> linkErr = "请填写要显示的文字"
                            !okUrl -> linkErr = "链接地址无效：必须以 http:// 或 https:// 开头且域名可访问"
                            else -> {
                                val idx = blocks.indexOfFirst { it.id == lk.id }
                                if (idx >= 0) blocks[idx] = BodyBlock.Lk(lk.id, lt.text.trim(), u)
                                editLink = null
                            }
                        }
                    }) { Text("保存") }
                },
                dismissButton = { Row {
                    TextButton(onClick = { removeLinkBlock(lk); editLink = null; toast = "链接已删除" }) { Text("删除链接", color = Amber) }
                    TextButton(onClick = { editLink = null }) { Text("关闭") }
                } })
        }

        // 附件/录音预览。录音/音频附件点击即直接播放(不再需要弹窗里再点一次「播放」)
        previewAtt?.let { a ->
            // 按真实内容识别文件类型(读文件头魔数)：有些文件没有后缀/系统没认出类型，
            // 只凭 mime 会把图片当成“未知文件”弹“重新播放”；现在图片/视频/音频都能认出来
            val sniffed = runCatching { sniffKind(a.path) }.getOrNull() ?: ""
            val isImage = isImageAttachment(a.name, a.mime) || sniffed == "image"
            val isAudio = isAudioAttachment(a.name, a.mime) || sniffed == "audio"
            val isVideo = !isAudio && (isVideoAttachment(a.name, a.mime) || sniffed == "video")
            fun startPlay(p: AttInfo) {
                runCatching {
                    player?.release()
                    player = MediaPlayer().apply {
                        setAudioAttributes(AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                        setDataSource(p.path); prepare(); start()
                        setOnCompletionListener { it.release(); player = null }
                    }
                }.onFailure { toast = "播放失败：${it.message}" }
            }
            // 「点击试听」一键出声：点列表里的录音立刻开始播放，弹窗里显示播放状态，可停止/重播
            LaunchedEffect(a.path) { if (isAudio) startPlay(a) }
            AlertDialog(onDismissRequest = {
                runCatching { player?.stop(); player?.release() }; player = null; previewAtt = null
            }, title = { Text(a.name, fontSize = 15.sp) },
                text = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        if (isImage) {
                            // 图片(含没写后缀但实际是图片的文件)：直接预览这张图
                            AsyncImage(model = File(a.path), contentDescription = null,
                                modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp), contentScale = ContentScale.Fit)
                        } else if (isVideo) {
                            InlineVideoPlayer(a.path, Modifier.fillMaxWidth().height(230.dp)) { toast = it }
                        } else {
                            Text(when {
                                isAudio && player != null -> "正在播放中…"
                                isAudio -> "播放已结束，可点下方「重新播放」再听一次"
                                else -> "此类型暂不支持内嵌预览"
                            }, fontSize = 13.sp)
                        }
                        val sz = File(a.path).takeIf { it.exists() }?.length() ?: 0L
                        if (sz > 0) Text("大小：${fmtSize(sz)}${if (a.dur > 0) " · 时长 ${a.dur / 60}分${a.dur % 60}秒" else ""}",
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                    }
                },
                confirmButton = {
                    // 播放按钮只给音频/视频(图片弹“重新播放”是错的)；其他类型给“用其他应用打开”
                    when {
                        isAudio -> TextButton(onClick = {
                            if (player != null) {
                                runCatching { player?.stop(); player?.release() }; player = null
                            } else startPlay(a)
                        }) { Text(if (player != null) "停止" else "重新播放") }
                        else -> TextButton(onClick = {
                            runCatching { ShareUtils.openFile(ctx, File(a.path), a.mime.ifBlank { "application/octet-stream" }) }
                                .onFailure { toast = "打开失败：${it.message}" }
                            previewAtt = null
                        }) { Text("用其他应用打开") }
                    }
                },
                dismissButton = { TextButton(onClick = {
                    runCatching { player?.stop(); player?.release() }; player = null; previewAtt = null
                }) { Text("关闭") } })
        }

        // 整封邮件的真实预览（与发送同源：同样的 HTML、同样的名片、同样的内联图片）
        if (showPreview) {
            val previewAcc = acc
            val cardHtml = if (cardMode && previewAcc != null) {
                runCatching { com.rogan.cloudmail.mail.SendWorker.cardBlock(previewAcc) }.getOrDefault("")
            } else ""
            val previewAtts = buildList {
                addAll(atts)
                val ap = previewAcc?.avatarPath
                if (cardMode && cardHtml.isNotBlank() && ap != null && File(ap).exists()) {
                    add(AttInfo("avatar.jpg", ap, "image/jpeg", true,
                        com.rogan.cloudmail.mail.SendWorker.CARD_AVATAR_CID))
                }
            }
            ComposePreviewDialog(
                acc = previewAcc,
                toLine = toRows.map { it.trim() }.filter { it.isNotBlank() }.joinToString(", "),
                ccLine = cc.text.trim(),
                bccLine = bcc.text.trim(),
                subjectText = subject.text,
                html = mailHtmlFor(blocksToHtml() + cardHtml, previewAtts),
                atts = fileAtts,
                sending = sending,
                onSend = { showPreview = false; doSend(null) },
                onClose = { showPreview = false }
            )
        }

        // 名片预览
        if (showCardPreview && acc != null) {
            val cardHtml = remember(acc.id, acc.vcard, acc.avatarPath) {
                // 头像解码成位图后重编码为 PNG 内嵌(data URI)：PNG 是一次性解码，
                // 不会像 JPEG(尤其是渐进式)那样先画出上半部分再补下半部分；
                // AvatarPng 带(路径+修改时间)缓存，第二次打开预览不用重新编码，几乎秒出
                val avatarData = AvatarPng.get(acc.avatarPath)
                SendWorker.cardBlock(acc).replace(
                    "cid:${SendWorker.CARD_AVATAR_CID}",
                    avatarData ?: "noavatar")
            }
            AlertDialog(onDismissRequest = { showCardPreview = false },
                title = { Text("名片预览(收件人将看到的效果)") },
                text = {
                    // 与卡片预览/正文共用同一预览组件：baseUrl 指向 assets + allowFileAccess。
                    // 名片只用系统字体，不引 fontFaceCss(两个内置 .otf 字体有几 MB，
                    // WebView 要把字体加载完才触发 onPageFinished → 之前预览要 1 秒多才显示)
                    CardPreviewWebView(nav,
                        "<html><head><meta name='viewport' content='width=device-width,initial-scale=1'/></head>" +
                        "<body style=\"font-family:sans-serif\">$cardHtml</body></html>",
                        220.dp, "file:///android_asset/")
                },
                confirmButton = { TextButton(onClick = { showCardPreview = false; nav.navigate("editAccount/${acc.id}") }) { Text("去编辑名片") } },
                dismissButton = { TextButton(onClick = { showCardPreview = false }) { Text("关闭") } })
        }

        // 插入超链接(插到光标处)
        if (showLink) {
            var lt by remember { mutableStateOf(TextFieldValue("")) }
            var lu by remember { mutableStateOf(TextFieldValue("")) }
            var linkErr by remember { mutableStateOf<String?>(null) }
            AlertDialog(
                onDismissRequest = { showLink = false },
                title = { Text("插入超链接") },
                text = {
                    Column {
                        TextField(value = lt, onValueChange = { lt = it }, placeholder = { Text("显示的文字，如：点我打开") })
                        TextField(value = lu, onValueChange = { lu = it }, placeholder = { Text("链接地址，如：https://example.com") })
                        linkErr?.let { Text(it, fontSize = 12.sp, color = Amber) }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val u = lu.text.trim()
                        val okUrl = Regex("^https?://[A-Za-z0-9.-]+\\.[A-Za-z]{2,}[^\\s\"<>]*$").matches(u)
                        when {
                            lt.text.isBlank() -> linkErr = "请填写要显示的文字"
                            !u.startsWith("http") -> linkErr = "链接地址无效：必须以 http:// 或 https:// 开头"
                            !okUrl -> linkErr = "链接地址无效：请输入可访问的网址(如 https://www.example.com)"
                            else -> {
                                // 改回独立的链接块(发送时真实生成 <a>，收件人可点击)：
                                // 之前把 [文字](链接) 塞进文本块，输入法在映射边界插入文字会悄悄破坏标记，
                                // 导致发送后链接丢失；链接块所见即所得且发送路径稳定可靠
                                val blk = BodyBlock.Lk(nextBlockId(), lt.text.trim(), u)
                                insertIntoBody(blk)
                                userEdited = true
                                showLink = false
                                toast = "链接已插入到光标处(蓝色高亮)"
                            }
                        }
                    }) { Text("插入到光标位置") }
                },
                dismissButton = { TextButton(onClick = { showLink = false }) { Text("取消") } }
            )
        }
        // 插入卡片：选一种样式，填标题/正文/链接，生成一张 HTML 卡片插到光标处。
        // 内联样式渲染，QQ/163/Outlook/Gmail 等主流邮箱都能原样显示；
        // 弹窗里实时预览：输入什么立刻看到什么，预览用的就是真实发送的那段 HTML
        if (showFestival) {
            FestivalSheet(onDismiss = { showFestival = false }) { f ->
                showFestival = false
                val img = festivalImage(ctx, f)
                val cid = if (img != null) "fest_${f.tag}" else ""
                if (img != null) atts = atts + AttInfo("节日-${f.name}.jpg", img.absolutePath, "image/jpeg", true, cid)
                // 节日卡也要带卡片标记，否则草稿重新打开时会被当成普通正文文本，无法再作为卡片编辑
                blocks.add(BodyBlock.Card(nextBlockId(), "<!--CARD:0-->${festivalHtml(f, cid.ifBlank { null })}<!--/CARD-->"))
                blocks.add(BodyBlock.T(nextBlockId(), TextFieldValue("")))
                normalizeBlocks()
                userEdited = true
                autoFocusId = blocks.lastOrNull()?.id
                toast = "已插入「${f.name}」模板，可以在下面继续写想说的话"
            }
        }
        if (showCardTpl || editCard != null) {
            val editing = editCard
            var tpl by remember(editing?.id) { mutableStateOf(if (editing != null) cardTplOf(editing.html) else 0) }
            var ct by remember(editing?.id) { mutableStateOf(TextFieldValue(cardField(editing?.html, "t"))) }
            var cb by remember(editing?.id) { mutableStateOf(TextFieldValue(cardField(editing?.html, "b"))) }
            var clt by remember(editing?.id) { mutableStateOf(TextFieldValue(cardField(editing?.html, "lt"))) }
            var clu by remember(editing?.id) { mutableStateOf(TextFieldValue(cardField(editing?.html, "lu"))) }
            // 链接文字颜色跟随模板背景：深色模板用白色，浅色模板用深色，
            // 之前一律用白色，浅色背景上链接文字“看不见”(但点击有效)，看起来像链接丢了
            fun linkHtmlNow(): String =
                if (clt.text.isNotBlank() && clu.text.trim().startsWith("http"))
                    "<a href=\"${clu.text.trim()}\" style=\"color:${cardLinkColor(tpl)};text-decoration:underline\">${escXml(clt.text.trim())}</a>" else ""
            // 弹窗预览用的整页 HTML(样式小预览/底部实时预览共用同一段，所见即对方所得)
            fun cardPreviewPageHtml(): String =
                "<html><head><meta name='viewport' content='width=device-width,initial-scale=1'/>${fontFaceCss()}</head>" +
                "<body style='margin:0;font-family:sans-serif'>" +
                buildCardHtml(tpl, escXml(ct.text.trim()), escXml(cb.text.trim()).replace("\n", "<br/>"), linkHtmlNow()) +
                "</body></html>"
            AlertDialog(onDismissRequest = { showCardTpl = false; editCard = null },
                title = { Text(if (editing == null) "插入卡片" else "重新编辑卡片") },
                text = {
                    // 样式选择和实时预览同屏：上面选样式/填内容(内容多时内部滚动)，预览固定在下方，不用来回滑动找。
                    // 整个弹窗限高，保证小屏手机上「插入/保存」按钮不会被挤出屏幕
                    Column(Modifier.heightIn(max = 460.dp)
                        .verticalScroll(androidx.compose.foundation.rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        // 8 种样式分两行排开(不再横向滑动)，一眼能看全所有样式
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            (0..7).forEach { i ->
                                FilterChip(selected = tpl == i, onClick = { tpl = i },
                                    label = { Text(cardName(i), fontSize = 12.sp) })
                            }
                        }
                        // 样式即时小预览：点哪个样式名，这里立刻显示该样式的真实长相(带当前填的标题/正文/链接)，
                        // 不用再滑到底部才能看到；位置紧贴样式选择行，弹窗一打开就能看见
                        Text("当前样式预览", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        CardPreviewWebView(nav, cardPreviewPageHtml(), 120.dp, "file:///android_asset/")
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextField(value = ct, onValueChange = { ct = it }, placeholder = { Text("卡片标题") },
                                singleLine = true, textStyle = MaterialTheme.typography.bodySmall)
                            TextField(value = cb, onValueChange = { cb = it },
                                placeholder = { Text("卡片正文") },
                                minLines = 4, textStyle = MaterialTheme.typography.bodySmall)
                            TextField(value = clt, onValueChange = { clt = it }, placeholder = { Text("链接文字(留空则卡片不带链接)") },
                                singleLine = true, textStyle = MaterialTheme.typography.bodySmall)
                            if (clt.text.isNotBlank())
                                TextField(value = clu, onValueChange = { clu = it }, placeholder = { Text("链接地址 https://…") },
                                    singleLine = true, textStyle = MaterialTheme.typography.bodySmall)
                        }
                        // 实时预览：和真实发送的 HTML 完全同一段，所见即对方所得
                        Text("实时预览", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        CardPreviewWebView(nav, cardPreviewPageHtml(), 170.dp, "file:///android_asset/")
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (ct.text.isBlank() && cb.text.isBlank() && clt.text.isBlank()) {
                            toast = "卡片还是空的：标题/正文/链接任意填一项就能插入"; return@TextButton }
                        val linkHtml = if (clt.text.isNotBlank() && clu.text.trim().startsWith("http"))
                            "<a href=\"${escAttr(clu.text.trim())}\" style=\"color:${cardLinkColor(tpl)};text-decoration:underline\">${escXml(clt.text.trim())}</a>" else ""
                        val html = buildCardHtml(tpl, escXml(ct.text.trim()), escXml(cb.text.trim()).replace("\n", "<br/>"), linkHtml)
                        val wrapped = "<!--CARD:$tpl-->$html<!--/CARD-->"
                        if (editing != null) {
                            val idx = blocks.indexOfFirst { it.id == editing.id }
                            if (idx >= 0) blocks[idx] = BodyBlock.Card(editing.id, wrapped)
                        } else {
                            insertIntoBody(BodyBlock.Card(nextBlockId(), wrapped))
                        }
                        userEdited = true
                        showCardTpl = false
                        editCard = null
                        toast = if (editing == null) "卡片已插入到光标处，发送后对方看到同样的卡片" else "卡片已更新"
                    }) { Text(if (editing == null) "插入到光标位置" else "保存") }
                },
                dismissButton = { TextButton(onClick = { showCardTpl = false; editCard = null }) { Text("取消") } }
            )
        }
        if (showSchedule) {
            val cal = Calendar.getInstance()
            var yr by remember { mutableStateOf(cal.get(Calendar.YEAR)) }
            var mo by remember { mutableStateOf(cal.get(Calendar.MONTH) + 1) }
            var dy by remember { mutableStateOf(cal.get(Calendar.DAY_OF_MONTH)) }
            var hh by remember { mutableStateOf(cal.get(Calendar.HOUR_OF_DAY)) }
            var mi by remember { mutableStateOf(cal.get(Calendar.MINUTE)) }
            val maxYear = cal.get(Calendar.YEAR) + 5
            fun validDate(m: Int, d: Int): Boolean {
                // 2 月要按年份判闰：以前一律给 29 天，非闰年选 2/29 会静默落到 3/1 才发出
                val max = when (m) {
                    1,3,5,7,8,10,12 -> 31
                    4,6,9,11 -> 30
                    else -> if ((yr % 4 == 0 && yr % 100 != 0) || yr % 400 == 0) 29 else 28
                }
                return d in 1..max
            }
            // 每秒刷新一次当前时间。宽限 61 秒：弹窗默认时间=当前时间的整分(秒被清 0)，
            // 实际当前秒最多 59 秒，之前只留 30 秒宽限，打开弹窗就报“早于当前时间超过 1 分钟”
            // 且确定一直灰着；现在 61 秒内都算有效，默认状态直接可点「确定定时发送」(= 立即发送)
            var nowTick by remember { mutableStateOf(System.currentTimeMillis()) }
            LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(1000); nowTick = System.currentTimeMillis() } }
            val target: Long = run {
                val c = Calendar.getInstance()
                c.set(yr, mo - 1, dy, hh, mi, 0)
                c.set(Calendar.MILLISECOND, 0)
                c.timeInMillis
            }
            val invalid = !validDate(mo, dy)
            val inPast = target < nowTick - 61_000
            AlertDialog(
                onDismissRequest = { showSchedule = false },
                title = { Text("定时发送 / 写给未来的一封信") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("目标时间：${fmtFull(target)}", fontSize = 14.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        // 写给未来：常用跨度一键选，不用一年一年点
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(1, 3, 5).forEach { y ->
                                TextButton(onClick = {
                                    val c = Calendar.getInstance(); c.add(Calendar.YEAR, y)
                                    yr = c.get(Calendar.YEAR); mo = c.get(Calendar.MONTH) + 1
                                    dy = c.get(Calendar.DAY_OF_MONTH); hh = c.get(Calendar.HOUR_OF_DAY); mi = c.get(Calendar.MINUTE)
                                }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                                    Text("$y 年后", fontSize = 12.sp)
                                }
                            }
                        }
                        Text("写给未来：到点由系统闹钟唤醒自动发送，APP 关掉也生效；但手机长期关机、卸载 APP 或禁止自启动时不保证送达。",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 17.sp)
                        Stepper("年份", yr, cal.get(Calendar.YEAR), maxYear) { yr = it }
                        Stepper("月份", mo, 1, 12) { mo = it }
                        Stepper("日期", dy, 1, 31) { dy = it }
                        if (invalid) Text("$mo 月没有 $dy 日，请修改", fontSize = 12.sp, color = Amber)
                        Stepper("小时", hh, 0, 23) { hh = it }
                        Stepper("分钟", mi, 0, 59) { mi = it }
                        if (!invalid && inPast) Text("所选时间早于当前时间，请重选(可选今天稍晚/明天/后天等)；不改时间直接点确定 = 立即发送",
                            fontSize = 12.sp, color = Amber)
                    }
                },
                confirmButton = {
                    TextButton(enabled = !invalid && !inPast, onClick = {
                        showSchedule = false
                        // 若所选时间已过(含宽限内的同分钟)，到点改为 1 分钟后发送，保证一定能发出
                        val t = if (target <= System.currentTimeMillis()) System.currentTimeMillis() + 60_000 else target
                        doSend(t)
                    }) { Text("确定定时发送") }
                },
                dismissButton = { TextButton(onClick = { showSchedule = false }) { Text("取消") } }
            )
        }
        // 发送前的硬性校验(收件人为空/地址格式不对/没账号)：用弹窗提示，一定看得见
        alertMsg?.let { am ->
            AlertDialog(
                onDismissRequest = { alertMsg = null },
                title = { Text("无法发送") },
                text = { Text(am, fontSize = 14.sp) },
                confirmButton = { TextButton(onClick = { alertMsg = null }) { Text("知道了") } })
        }
        if (showExit) {
            AlertDialog(
                onDismissRequest = { showExit = false },
                title = { Text("返回") },
                text = { Text("你已输入内容，离开前要保存草稿吗？(草稿在侧边栏「草稿/待发送」中，随时可继续编辑发送；即使 APP 被清理后台，草稿也会自动保留)") },
                confirmButton = {
                    TextButton(onClick = {
                        showExit = false
                        // 页面马上返回、rememberCoroutineScope 会被取消；用进程级协程保证草稿真的落库。
                        // 必须等落库结果：正在发送/自动重试的信存不进草稿，以前点了「保存草稿」直接返回，
                        // 改动被静默丢掉、提示没人展示（BUG-10）
                        kotlinx.coroutines.GlobalScope.launch {
                            val id = kotlinx.coroutines.withContext(Dispatchers.IO) { saveDraftNow(force = true) }
                            kotlinx.coroutines.withContext(Dispatchers.Main) {
                                if (id > 0) {
                                    savedOnExit = true
                                    nav.safeBack()
                                } else {
                                    // 保存失败就把真实原因摆出来，绝不假装已经存了
                                    sending = false
                                    toast = saveNote.ifBlank { "草稿保存失败，请稍后重试" }
                                }
                            }
                        }
                    }) { Text("保存草稿") }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = {
                            showExit = false; savedOnExit = true; noSave = true
                            // 自动保存可能已经把内容落进草稿箱；选「不保存」就要把这条自动草稿删掉，
                            // 否则过几天草稿箱里又冒出来，和按钮字面承诺相反。
                            // 已有草稿：自动保存可能已经把改动写进原行了，「不保存」就把原始快照写回去
                            // 还原原快照、删自动草稿、删本页临时附件必须在同一个协程里按顺序做：
                            // 以前是三个互不等待的协程，删文件可能先跑，于是「草稿行还引用着」而放弃删除（BUG-16）
                            val orig = originalDraft
                            originalDraft = null
                            val autoId = if (draftId <= 0 && autosaveDraftId > 0) autosaveDraftId else -1L
                            if (autoId > 0) autosaveDraftId = -1
                            val ownId = if (draftId > 0) draftId else -1L
                            val leftovers = newLocalPaths.toList()
                            newLocalPaths.clear()
                            if (orig != null || autoId > 0 || leftovers.isNotEmpty()) {
                                kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) {
                                    outboxWriteMutex.withLock {
                                        // 定时信(SCHEDULED)、失败信(FAILED)也会被自动保存写回改过的内容，
                                        // 只还原 DRAFT 会让「放弃的修改」到点仍被发出（BUG-05）
                                        orig?.takeIf { it.status in setOf("DRAFT", "SCHEDULED", "FAILED") }?.let { r ->
                                            // 快照里的状态是打开页面时的：到点已被 Worker 抢占成 SENDING/QUEUED 时
                                            // 整行写回会覆盖抢占位，还会用 REPLACE 掐掉正在投递的 Worker 造成重复投递（BUG-07）
                                            val cur = db.outbox().byId(r.id)
                                            if (cur != null && cur.status in setOf("SENDING", "QUEUED")) return@let
                                            runCatching { db.outbox().update(r.copy(updatedAt = System.currentTimeMillis())) }
                                            // 还原成 SCHEDULED 时原定时任务可能已经结束（甚至已过期）：
                                            // 不重新排期就再没有任何任务会认领它，这封信静默卡死在待发送箱（BUG-23）
                                            if (r.status == "SCHEDULED") runCatching {
                                                com.rogan.cloudmail.mail.SendWorker.sendAt(
                                                    ctx, r.id,
                                                    maxOf(r.scheduledAt ?: 0L, System.currentTimeMillis() + 60_000L)
                                                )
                                            }
                                        }
                                        if (autoId > 0) runCatching { db.outbox().delete(autoId) }
                                    }
                                    leftovers.forEach { p ->
                                        com.rogan.cloudmail.mail.MailService.deleteLocalAttachment(
                                            ctx, p, skipOutbox = ownId)
                                    }
                                }
                            }
                            nav.safeBack()
                        }) { Text("不保存离开") }
                        TextButton(onClick = { showExit = false }) { Text("继续编辑") }
                    }
                }
            )
        }
    }
}

fun escXml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

/** HTML 属性值转义：属性里还要额外挡掉双引号，否则能把 href 提前闭合 */
fun escAttr(s: String) = escXml(s).replace("\"", "&quot;").replace("'", "&#39;")

/** 读文件头魔数识别真实类型(有些附件没写后缀/系统认不出 mime)：返回 "image"/"video"/"audio"/""(认不出) */
fun sniffKind(path: String): String = runCatching {
    java.io.RandomAccessFile(path, "r").use { raf ->
        val b = ByteArray(16); val n = raf.read(b)
        if (n < 4) return@runCatching ""
        fun at(off: Int, s: String) = n >= off + s.length && String(b, off, s.length, Charsets.US_ASCII) == s
        when {
            b[0] == 0xFF.toByte() && (b[1] == 0xD8.toByte()) -> "image"                    // JPEG
            b[0] == 0x89.toByte() && b[1] == 0x50.toByte() -> "image"                      // PNG
            b[0] == 'G'.code.toByte() && b[1] == 'I'.code.toByte() -> "image"              // GIF
            b[0] == 'B'.code.toByte() && b[1] == 'M'.code.toByte() -> "image"              // BMP
            String(b, 0, 4, Charsets.US_ASCII) == "RIFF" && at(8, "WEBP") -> "image"       // WebP
            at(4, "ftyp") -> {                                                             // MP4/MOV/M4A 等容器
                val brand = if (n >= 12) String(b, 8, 4, Charsets.US_ASCII) else ""
                // m4a/m4b 也是 ftyp 容器，不能一律当视频，否则录音会弹黑色视频框
                if (brand.startsWith("M4A") || brand.startsWith("M4B") || brand.startsWith("F4A")) "audio" else "video"
            }
            at(0, "ID3") || (b[0] == 0xFF.toByte() && (b[1].toInt() and 0xE0) == 0xE0) -> "audio" // MP3
            String(b, 0, 4, Charsets.US_ASCII) == "RIFF" && at(8, "WAVE") -> "audio"       // WAV
            String(b, 0, 4, Charsets.US_ASCII) == "OggS" -> "audio"                        // OGG
            at(0, "flac") || (b[0] == 'f'.code.toByte() && b[1] == 'L'.code.toByte()) -> "audio"
            else -> ""
        }
    }
}.getOrDefault("")

/** 名片头像 PNG data URI 缓存：键=路径+文件修改时间，头像没换过就直接复用上次编码结果，
 *  打开名片预览不再每次都解码+重编码，几乎秒出 */
object AvatarPng {
    private var key: String? = null
    private var uri: String? = null
    fun get(path: String?): String? {
        if (path == null) return null
        val f = java.io.File(path)
        if (!f.exists()) return null
        val k = path + ":" + f.lastModified()
        if (k == key) return uri
        val v = runCatching {
            val bmp = android.graphics.BitmapFactory.decodeFile(f.absolutePath) ?: return null
            val out = java.io.ByteArrayOutputStream()
            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            "data:image/png;base64," + android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
        }.getOrNull() ?: return null
        key = k; uri = v
        return v
    }
}

/** 卡片预览 WebView(名片弹窗/卡片弹窗共用)：加载整页 HTML，链接走 APP 内置浏览器。
 *  高度跟随网页内容自适应：内容多高 WebView 就撑多高，整块交给外层滚动容器滚动。
 *  之前固定高度，卡片文字一多下半部分被裁掉，WebView 内部想滚手势又被外层抢走 → 滑不动 */
@Composable
fun CardPreviewWebView(nav: NavHostController, pageHtml: String, h: androidx.compose.ui.unit.Dp, baseUrl: String? = null) {
    var contentH by remember { mutableStateOf(h) }
    AndroidView(factory = { vctx ->
        android.webkit.WebView(vctx).apply {
            settings.javaScriptEnabled = false
            settings.allowFileAccess = true
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            alpha = 0f
            webViewClient = object : android.webkit.WebViewClient() {
                override fun shouldOverrideUrlLoading(view: android.webkit.WebView, u: String): Boolean {
                    return if (u.startsWith("http://") || u.startsWith("https://")) {
                        nav.navigate("browser/" + android.net.Uri.encode(u)); true
                    } else false
                }
                // 渲染完成(含头像等资源加载完)后整页淡入：之前渐进绘制，头像先露上半部分再闪下半部分
                override fun onPageFinished(view: android.webkit.WebView, url: String) {
                    view.post {
                        view.animate().alpha(1f).setDuration(80).start()
                        // 按实际内容高度撑开(scale 换算成 dp)，最小不低于调用方给定值，上限 2400dp 防异常值
                        runCatching {
                            if (view.contentHeight > 0) {
                                val d = view.resources.displayMetrics.density
                                contentH = (view.contentHeight * view.scale / d)
                                    .dp.coerceAtLeast(h).coerceAtMost(2400.dp)
                            }
                        }
                    }
                }
            }
        }
    }, update = { wv ->
        // 内容没变不重载：之前每次重组都重新 load，头像反复“上半身→下半身”闪现
        if (wv.tag != pageHtml) {
            wv.tag = pageHtml
            wv.alpha = 0f
            contentH = h  // 换内容时先回最小高度，等新页面量完再撑开
            wv.loadDataWithBaseURL(baseUrl, pageHtml, "text/html", "utf-8", null)
        }
    }, onRelease = { wv ->
        // 名片/卡片预览弹窗关闭后必须销毁：否则每开一次弹窗就多留一个 WebView 渲染进程
        runCatching {
            wv.stopLoading()
            wv.loadUrl("about:blank")
            wv.removeAllViews()
            wv.destroy()
        }
    }, modifier = Modifier.fillMaxWidth().height(contentH))
}

fun fontLabel(f: String) = when (f) {
    // 按钮上直接显示所选字体的真实名字(不带头缀/括号)：默认时显示「默认字体」，
    // 选了哪个立刻变成哪个的名字，一眼看清当前用的字体
    "sans-serif" -> "黑体"; "serif" -> "宋体"; "monospace" -> "等宽"
    "cursive" -> "楷体"
    else -> "默认字体"
}

/** 字体选项 → 发送 HTML 里的 CSS font-family(真实字体名+各平台回退：收件方电脑/手机上
 *  宋体/楷体都能正确落到对应风格，不再因为只写泛型名看不出变化) */
fun fontFamilyCss(f: String) = when (f) {
    "serif" -> "'Noto Serif SC','Songti SC','SimSun',serif"
    "cursive" -> "'LXGW WenKai','KaiTi','STKaiti','Kaiti SC',cursive"
    "monospace" -> "'Sarasa Mono SC','Menlo','Consolas',monospace"
    "sans-serif" -> "'MiSans','HarmonyOS Sans SC','PingFang SC','Microsoft YaHei',sans-serif"
    else -> ""
}

/** 给 WebView 正文包一层 @font-face：收到的邮件/卡片预览/长图都用 APP 内置的衬线/楷体
 *  字体渲染，和发送时编辑区看到的完全一致(不依赖手机系统有没有这些字体)。
 *  字体文件在 assets/fonts/ 下，配合 loadDataWithBaseURL("file:///android_asset/",…) 相对路径加载 */
fun fontFaceCss(): String = "<style>" +
    "@font-face{font-family:'Noto Serif SC';src:url('fonts/serif_sc.otf')}" +
    "@font-face{font-family:'LXGW WenKai';src:url('fonts/kai_sc.otf')}" +
    "</style>"

/** 从 assets 加载内置字体文件(首次使用时复制到私有目录，Compose 的 Font 可以从文件读)。
 *  加载失败时回退到系统对应字体族，保证不崩 */
fun assetFontFamily(ctx: Context, assetName: String, fallback: androidx.compose.ui.text.font.FontFamily): androidx.compose.ui.text.font.FontFamily {
    return runCatching {
        val dir = File(ctx.filesDir, "fonts").apply { mkdirs() }
        val f = File(dir, assetName)
        if (!f.exists() || f.length() == 0L)
            ctx.assets.open("fonts/$assetName").use { ins -> f.outputStream().use { ins.copyTo(it) } }
        androidx.compose.ui.text.font.Font(f)
            .let { androidx.compose.ui.text.font.FontFamily(it) }
    }.getOrDefault(fallback)
}

/** 常驻样式工具行(正文上方)：图片/文件/卡片 + 字色色板 + 字体。
 *  字色直观化：色球下方显示当前颜色名字，选中的色球带描边圈，一眼看出选了哪个色 */
private val PALETTE = listOf(
    "" to "默认黑", "#D32F2F" to "红色", "#E64A19" to "橙色", "#F9A825" to "黄色",
    "#2E7D32" to "绿色", "#1565C0" to "蓝色", "#6A1FB0" to "紫色", "#795548" to "棕色")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ComposeStyleToolbar(blocks: MutableList<BodyBlock>, cursorBlockId: Long?,
                        onPickImage: () -> Unit, onPickFile: () -> Unit, onShowCard: () -> Unit,
                        onUserEdit: () -> Unit) {
    // 当前光标所在文本块；没记录时用最后一个文本块
    val curT = blocks.firstOrNull { it.id == cursorBlockId && it is BodyBlock.T } as? BodyBlock.T
        ?: blocks.lastOrNull { it is BodyBlock.T } as? BodyBlock.T
    var fontMenu by remember { mutableStateOf(false) }
    Column {
        // 第 1 行：图片/文件/卡片 + 字体(右侧)。整行固定宽度内放得下，不用横向滑动
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onPickImage, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                Icon(Icons.Default.Image, null, Modifier.size(16.dp)); Text(" 图片", fontSize = 12.sp) }
            TextButton(onClick = onPickFile, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                Icon(Icons.Default.AttachFile, null, Modifier.size(16.dp)); Text(" 文件", fontSize = 12.sp) }
            TextButton(onClick = onShowCard, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                Icon(Icons.Default.Style, null, Modifier.size(16.dp)); Text(" 卡片", fontSize = 12.sp) }
            Spacer(Modifier.weight(1f))
            Box {
                TextButton(onClick = { fontMenu = true }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    enabled = curT != null) {
                    // 直接显示当前选中的字体名(冒号去掉、名称完整)，不用猜冒号后面藏了什么
                    Text(fontLabel(curT?.font ?: ""), fontSize = 12.sp, fontWeight = FontWeight.Medium,
                        maxLines = 1)
                }
                DropdownMenu(expanded = fontMenu, onDismissRequest = { fontMenu = false }) {
                    listOf("" to "默认字体", "sans-serif" to "黑体", "serif" to "宋体",
                        "monospace" to "等宽", "cursive" to "楷体").forEach { (v, name) ->
                        DropdownMenuItem(text = { Text(name, fontSize = 13.sp,
                            fontWeight = if ((curT?.font ?: "") == v) FontWeight.Bold else FontWeight.Normal) },
                            onClick = {
                                val idx = blocks.indexOfFirst { it.id == (curT?.id ?: -1L) }
                                if (idx >= 0 && blocks[idx] is BodyBlock.T) {
                                    val t = blocks[idx] as BodyBlock.T
                                    blocks[idx] = BodyBlock.T(t.id, t.tv, t.color, v)
                                }
                                fontMenu = false
                                onUserEdit()
                            })
                    }
                }
            }
        }
        // 第 2 行：8 个色球 + 当前颜色名。缩紧间距后一屏内全部可见，
        // 不再需要向左滑动才能看到最右边的字体/颜色(观感更整齐)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center) {
            PALETTE.forEach { (c, name) ->
                val selected = (curT?.color ?: "") == c
                Box(Modifier.padding(horizontal = 2.dp)
                    .size(24.dp)
                    .then(if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary,
                        androidx.compose.foundation.shape.CircleShape) else Modifier)
                    .padding(2.dp)
                    .background(if (c.isBlank()) MaterialTheme.colorScheme.onSurface
                        else androidx.compose.ui.graphics.Color(android.graphics.Color.parseColor(c)),
                        androidx.compose.foundation.shape.CircleShape)
                    .clickable {
                        val idx = blocks.indexOfFirst { it.id == (curT?.id ?: -1L) }
                        if (idx >= 0 && blocks[idx] is BodyBlock.T) {
                            val t = blocks[idx] as BodyBlock.T
                            blocks[idx] = BodyBlock.T(t.id, t.tv, c, t.font)
                        }
                        onUserEdit()
                    })
            }
            Spacer(Modifier.width(6.dp))
            // 直接显示当前选中的颜色名(完整、不带冒号)，一眼知道现在用的是什么颜色
            Text(PALETTE.firstOrNull { it.first == (curT?.color ?: "") }?.second ?: "自定义",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

/** 卡片 HTML(内联样式)：主流邮箱兼容。
 *  样式 index：0=蓝紫渐变 1=简约蓝条 2=深色 3=暖橙渐变 4=清新绿 5=粉紫渐变 6=米金描边 7=极简黑框 */
fun cardName(tpl: Int) = when (tpl) {
    0 -> "蓝紫渐变"; 1 -> "简约蓝条"; 2 -> "深色"; 3 -> "暖橙渐变"; 4 -> "清新绿"
    5 -> "粉紫渐变"; 6 -> "米金描边"; else -> "极简黑框"
}

/** 卡片链接文字颜色跟随模板：深色背景用白色、浅色背景用深色/蓝色，保证链接文字肉眼可见 */
fun cardLinkColor(tpl: Int) = when (tpl) {
    1 -> "#1565C0"; 6 -> "#EF6C00"; 7 -> "#1565C0"; else -> "#ffffff"
}

fun buildCardHtml(tpl: Int, title: String, body: String, linkHtml: String): String {
    // 链接文字颜色必须跟卡片底色有对比度：
    // 之前所有样式都统一写白色，浅色卡片(简约蓝条/米金描边/极简黑框)上白字白底 → 链接文字看不见，
    // 只能点到位置才跳转(用户反馈“链接文字不显示但点击有效”)
    val linkColor = when (tpl) { 1, 6, 7 -> "#1565C0"; else -> "#ffffff" }
    val link = linkHtml.replace("color:#ffffff", "color:$linkColor")
    val inner = buildString {
        if (title.isNotBlank()) append("<div style='font-size:18px;font-weight:bold;line-height:26px'>")
            .append(title).append("</div>")
        if (body.isNotBlank()) append("<div style='font-size:14px;line-height:24px;margin-top:8px'>")
            .append(body).append("</div>")
        if (link.isNotBlank()) append("<div style='margin-top:14px'>")
            .append(link).append("</div>")
    }
    val table = { bg: String -> """<table width="100%" cellpadding="0" cellspacing="0" style="border-collapse:collapse"><tr><td style="$bg;font-family:sans-serif">$inner</td></tr></table>""" }
    return when (tpl) {
        0 -> table("background:linear-gradient(135deg,#1565C0,#6A1FB0);border-radius:14px;padding:20px 22px;color:#ffffff")
        1 -> table("background:#f5f7fa;border:1px solid #e0e0e0;border-left:4px solid #1565C0;border-radius:10px;padding:18px 20px;color:#333333")
        2 -> table("background:#263238;border-radius:14px;padding:20px 22px;color:#eceff1")
        3 -> table("background:linear-gradient(135deg,#EF6C00,#E53935);border-radius:14px;padding:20px 22px;color:#ffffff")
        4 -> table("background:linear-gradient(135deg,#2E7D32,#66BB6A);border-radius:14px;padding:20px 22px;color:#ffffff")
        5 -> table("background:linear-gradient(135deg,#EC407A,#8E24AA);border-radius:14px;padding:20px 22px;color:#ffffff")
        6 -> table("background:#FFF8E1;border:1px solid #F9A825;border-left:5px solid #F9A825;border-radius:10px;padding:18px 20px;color:#5D4037")
        else -> table("background:#ffffff;border:2px solid #212121;border-radius:6px;padding:18px 20px;color:#212121")
    }
}

/** 从已保存的卡片 HTML 里还原模板号/各字段(重新编辑用)；不是卡片 HTML 时返回默认值 */
fun cardTplOf(html: String): Int = Regex("<!--CARD:(\\d)-->").find(html)?.groupValues?.get(1)?.toIntOrNull() ?: 0
/** escXml 的逆操作：&amp; 必须最后还原，否则 &amp;lt; 会被解成 < 而不是字面 &lt; */
fun unescXml(s: String): String = s
    .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
    .replace("&#39;", "'").replace("&nbsp;", " ")
    .replace("&amp;", "&")

fun cardField(html: String?, key: String): String {
    if (html == null) return ""
    val inner = html.substringAfter("<!--", "").let { if (it.contains("-->") && html.contains("CARD:")) html.substringAfter("-->").substringBefore("<!--/CARD") else html }
    val plain = htmlToPlain(inner)
    return when (key) {
        "t" -> Regex("font-size:18px[^>]*>([^<]*)").find(inner)?.groupValues?.get(1)?.let { unescXml(it) } ?: ""
        "b" -> {
            // 标题里的 &amp; 在 inner 里是转义形式，plain 里已经是 &：拿转义串去匹配必然找不到，
            // substringAfter 会把整段（标题+正文+链接）都当成正文回填（BUG-18）
            val rawTitle = Regex("font-size:18px[^>]*>([^<]*)").find(inner)?.groupValues?.get(1) ?: ""
            val needle = unescXml(rawTitle).trim()
            if (needle.isNotEmpty() && plain.contains(needle)) plain.substringAfter(needle).trim() else plain.trim()
        }
        "lt" -> Regex("<a [^>]*>([^<]*)</a>").find(inner)?.groupValues?.get(1)?.let { unescXml(it) } ?: ""
        "lu" -> Regex("<a href=\"([^\"]+)\"").find(inner)?.groupValues?.get(1)?.let { unescXml(it) } ?: ""
        else -> ""
    }
}

@Composable
internal fun Stepper(label: String, value: Int, min: Int, max: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, fontSize = 14.sp, modifier = Modifier.width(52.dp))
        IconButton(onClick = { if (value > min) onChange(value - 1) }, modifier = Modifier.size(30.dp)) { Icon(Icons.Default.Remove, null, Modifier.size(18.dp)) }
        Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceVariant) {
            Text(value.toString().padStart(2, '0'), fontSize = 15.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
        }
        IconButton(onClick = { if (value < max) onChange(value + 1) }, modifier = Modifier.size(30.dp)) { Icon(Icons.Default.Add, null, Modifier.size(18.dp)) }
    }
}

@Composable
private fun FieldRow(label: String, value: TextFieldValue, onChange: (TextFieldValue) -> Unit,
                     placeholder: String = "", isError: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 14.sp, modifier = Modifier.width(56.dp))
        TextField(value = value, onValueChange = onChange, placeholder = { Text(placeholder, fontSize = 13.sp) },
            modifier = Modifier.fillMaxWidth(), isError = isError,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent))
    }
}

fun fmtSize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
    bytes >= 1024 -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}

/** 正文里的 [文字](链接) 编辑区所见即所得变换：显示成蓝色下划线的「文字」，隐藏括号/地址。
 *  内部精确维护原始↔显示双向光标偏移映射，编辑、选区、插入均不受影响 */
fun mdLinkVisual(): VisualTransformation = VisualTransformation { tfv ->
    val src = tfv.text
    val re = Regex("\\[([^\\]]+)\\]\\((https?://[^)\\s]+)\\)")
    val b = AnnotatedString.Builder()
    val o2t = IntArray(src.length + 1)
    val t2o = IntArray(src.length + 1)
    var oi = 0   // 原始文本下标
    var ti = 0   // 显示文本下标
    for (m in re.findAll(src)) {
        // 链接前的普通文本逐字映射
        while (oi < m.range.first) {
            o2t[oi] = ti; t2o[ti] = oi
            b.append(src[oi]); oi++; ti++
        }
        // '['：原位置映射到链接文字开头(光标停在链接前)
        o2t[oi] = ti; oi++
        val labelStart = ti
        val label = m.groupValues[1]
        for (ch in label) { o2t[oi] = ti; t2o[ti] = oi; b.append(ch); oi++; ti++ }
        // 边界也必须显式写入：否则两个链接紧挨着时边界映射停留在默认值 0，光标会跳到开头
        t2o[ti] = oi
        b.addStyle(SpanStyle(color = Amber, textDecoration = TextDecoration.Underline), labelStart, ti)
        // ']','(',url,')' 全部隐藏：原位置都映射到链接文字结尾
        o2t[oi] = ti; oi++ // ']'
        o2t[oi] = ti; oi++ // '('
        repeat(m.groupValues[2].length) { o2t[oi] = ti; oi++ }
        o2t[oi] = ti; oi++ // ')'
        t2o[ti] = oi
    }
    while (oi < src.length) {
        o2t[oi] = ti; t2o[ti] = oi
        b.append(src[oi]); oi++; ti++
    }
    o2t[oi] = ti          // 原文末尾 → 显示末尾
    t2o[ti] = oi          // 显示末尾 → 原文末尾
    val om = object : OffsetMapping {
        override fun originalToTransformed(offset: Int): Int = o2t[offset.coerceIn(0, src.length)]
        override fun transformedToOriginal(offset: Int): Int = t2o[offset.coerceIn(0, ti)]
    }
    TransformedText(b.toAnnotatedString(), om)
}

/** 单段纯文本 → HTML：转义、换行、[文字](链接)、自动高亮真实URL */
fun plainToHtml(plain: String): String {
    val esc = escXml(plain)
    val mdLink = Regex("\\[([^\\]]+)]\\((https?://[^)\\s]+)\\)")
    val url = Regex("https?://[A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=%-]+")
    // URL 必须 escAttr：原来直接拼引号，[点我](https://a.com/x"onmouseover=...) 能注入属性
    var html = mdLink.replace(esc) { mr -> "<a href=\"${escAttr(mr.groupValues[2])}\">${mr.groupValues[1]}</a>" }
    val parts = Regex("(<a href=\"[^\"]+\">[^<]*</a>)").split(html)
    val out = parts.joinToString("") { seg ->
        if (seg.startsWith("<a href=")) seg
        else url.replace(seg) { mr ->
            val u = mr.value.trimEnd('.', ',', ')', '，', '。')
            "<a href=\"$u\">${u}</a>"
        }
    }
    return out.replace("\n", "<br/>")
}

/** HTML → 正文块列表：图片块(cid) / 链接块(a 标签) / 卡片块(CARD 标记) / 名片块(VCARD 标记) /
 *  彩色字体块(span style color/font-family) / 文本块 */
fun htmlToBlocks(html: String, atts: List<AttInfo>): MutableList<BodyBlock> {
    val out = mutableListOf<BodyBlock>()
    // 先把 <style>/<script>/<head> 整块剥掉：转发营销邮件时 CSS 源码会整段落进正文变成文本块，
    // 收件人收到一大段 CSS（BUG-19）
    val cleaned = html
        .replace(Regex("(?is)<style[^>]*>.*?</style>"), "")
        .replace(Regex("(?is)<script[^>]*>.*?</script>"), "")
        .replace(Regex("(?is)<head[^>]*>.*?</head>"), "")
        .replace(Regex("(?is)<title[^>]*>.*?</title>"), "")
    val tagRe = Regex("<!--CARD:(\\d)-->((?s).*?)<!--/CARD-->|<!--VCARD-->((?s).*?)<!--/VCARD-->|" +
            // cid 内联图单引号写法同样要认，否则转发时静默丢图（BUG-19）
            "<img[^>]*?src=[\"']cid:([^\"']+)[\"'][^>]*>|<a href=\"([^\"]+)\">([^<]*)</a>|" +
            "<span style=\"([^\"]*)\">((?:[^<]|<br/>)*)</span>")
    val html2 = cleaned
    var last = 0
    fun addText(seg: String, color: String = "", font: String = "") {
        val plain = htmlToPlain(seg)
        if (plain.isNotBlank()) out.add(BodyBlock.T(nextBlockId(), TextFieldValue(plain), color, font))
    }
    for (mr in tagRe.findAll(html2)) {
        val g = mr.groupValues
        addText(html2.substring(last, mr.range.first))
        when {
            g[2].isNotEmpty() -> out.add(BodyBlock.Card(nextBlockId(), mr.value))
            g[3].isNotEmpty() -> out.add(BodyBlock.Card(nextBlockId(), mr.value))
            g[4].isNotEmpty() -> {
                atts.firstOrNull { it.cid == g[4] }?.let { out.add(BodyBlock.Img(nextBlockId(), it)) }
            }
            g[5].isNotEmpty() -> out.add(BodyBlock.Lk(nextBlockId(),
                g[6].replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">"),
                g[5].replace("&amp;", "&")))
            g[7].isNotEmpty() -> addText(g[8],
                Regex("color:([^;\"]+)").find(g[7])?.groupValues?.get(1)?.trim() ?: "",
                cssToFontKey(Regex("font-family:([^;\"]+)").find(g[7])?.groupValues?.get(1)?.trim() ?: ""))
        }
        last = mr.range.last + 1
    }
    addText(html2.substring(last.coerceAtMost(html2.length)))
    if (out.isEmpty()) out.add(BodyBlock.T(nextBlockId(), TextFieldValue("")))
    return out
}

/** 去掉正文里内嵌的名片块：再次编辑时名片由「名片开关」表示，不再重复留在正文里 */
fun stripVcard(html: String): String =
    html.replace(Regex("<!--VCARD-->(?s).*?<!--/VCARD-->"), "")

fun htmlToPlain(html: String): String = html
    .replace(Regex("(?is)<style[^>]*>.*?</style>"), "")
    .replace(Regex("(?is)<script[^>]*>.*?</script>"), "")
    .replace(Regex("(?is)<head[^>]*>.*?</head>"), "")
    .replace(Regex("<img[^>]*>"), "")
    .replace("<br/>", "\n").replace(Regex("<[^>]+>"), "")
    .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")

/** HTML 里的 CSS font-family(真实字体名或泛型名) → 编辑器字体选项 key(serif/cursive/monospace/sans-serif)。
 *  再次编辑已发送邮件时用：发送出去的是 'Noto Serif SC','Songti SC',serif 这类真实字体名，要归一化回来 */
fun cssToFontKey(raw: String): String {
    val r = raw.trim().lowercase()
    if (r.isBlank()) return ""
    return when {
        "sans-serif" in r || "misans" in r || "harmonyos" in r || "pingfang" in r || "yahei" in r -> "sans-serif"
        "mono" in r || "menlo" in r || "consolas" in r -> "monospace"
        "wenkai" in r || "kaiti" in r || "cursive" in r -> "cursive"
        "serif" in r || "simsun" in r || "songti" in r -> "serif"
        else -> ""
    }
}

fun guessMime(name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "gif" -> "image/gif"; "webp" -> "image/webp"
        "mp4" -> "video/mp4"; "avi" -> "video/x-msvideo"; "mkv" -> "video/x-matroska"
        "mp3" -> "audio/mpeg"; "m4a" -> "audio/mp4"; "wav" -> "audio/wav"; "aac" -> "audio/aac"
        "pdf" -> "application/pdf"; "txt" -> "text/plain"; "doc" -> "application/msword"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "zip" -> "application/zip"
        else -> "application/octet-stream"
    }
}

fun copyUriToFile(ctx: Context, uri: Uri, name: String): File {
    val f = File(ctx.filesDir, name)
    ctx.contentResolver.openInputStream(uri)?.use { ins -> f.outputStream().use { ins.copyTo(it) } }
    return f
}

/**
 * 选择联系人弹窗。
 *
 * 之前是直接写在表单里的十几行纯文字：联系人一多就变成"· 名字 <邮箱>"上下堆叠，
 * 名字长一点自动折行，没有头像也难分清谁是谁。这里改成标准选择器：
 * 每行 = 头像 + 名字(独占一行) + 邮箱(独占一行)，顶部可搜索，列表内部滚动，不撑页面。
 */
@Composable
private fun ContactPickerDialog(
    contacts: List<Contact>,
    preselect: Set<String>,
    onDismiss: () -> Unit,
    onPick: (Contact) -> Unit
) {
    var q by remember { mutableStateOf("") }
    val shown = remember(contacts, q) {
        val key = q.trim().lowercase()
        val list = if (key.isEmpty()) contacts else contacts.filter {
            it.email.lowercase().contains(key) || it.remark.lowercase().contains(key) ||
                it.org.lowercase().contains(key)
        }
        // 已填进收件人的排后面，常用的（最后来信时间晚）排前面
        list.sortedWith(compareBy({ it.email.trim().lowercase() in preselect }, { -it.lastReceivedAt }))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("选择联系人", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text("共 ${contacts.size} 位", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = q, onValueChange = { q = it },
                    placeholder = { Text("搜索名字或邮箱", fontSize = 13.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        if (q.isNotEmpty()) IconButton(onClick = { q = "" }) {
                            Icon(Icons.Default.Clear, "清空", Modifier.size(18.dp))
                        }
                    }
                )
                Spacer(Modifier.height(8.dp))
                if (shown.isEmpty()) {
                    Text(
                        if (contacts.isEmpty()) "还没有联系人，可在「加联系人」或联系人页添加" else "没有匹配的联系人",
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                        items(shown, key = { it.id }) { c ->
                            val name = c.remark.ifBlank { c.email.substringBefore("@") }
                            val added = c.email.trim().lowercase() in preselect
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .clickable { onPick(c) }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                SenderAvatar(name = name, email = c.email, size = 34.dp)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        name, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        c.email, fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (added) {
                                    Spacer(Modifier.width(6.dp))
                                    Icon(Icons.Default.CheckCircle, "已添加", Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}


/**
 * 发件账号头像：和收件人一样显示真实头像——
 *  1) 自己在「设置→邮箱账号」上传过头像 → 用上传的图片；
 *  2) 没上传过 → 试 QQ 头像 / Gravatar / 域名 logo（和列表里发件人头像同一套逻辑）；
 *  3) 全都取不到，才退回名字首字母圆点。
 */
@Composable
private fun AccountFace(acc: Account?, size: Dp = 32.dp) {
    if (acc == null) {
        Box(
            Modifier.size(size).background(MaterialTheme.colorScheme.surface, androidx.compose.foundation.shape.CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text("@", fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    SenderAvatar(
        name = acc.nickname.ifBlank { acc.email },
        email = acc.email,
        size = size,
        avatarPath = acc.avatarPath
    )
}


/**
 * 邮件预览（写邮件页的「眼睛」）：
 * 渲染用的是发送时同一份 HTML（blocksToHtml + 名片块），正文渲染器也和收信页是同一套
 * （mailHtmlFor），所以这里看到的长相 = 对方收到的长相，字号/颜色/字体/卡片/图片/链接全一致。
 * 每次打开都按当前内容重新生成，改了内容或关掉名片开关后再看，预览立刻跟着变。
 */
@Composable
private fun ComposePreviewDialog(
    acc: Account?,
    toLine: String,
    ccLine: String,
    bccLine: String,
    subjectText: String,
    html: String,
    atts: List<AttInfo>,
    sending: Boolean,
    onSend: () -> Unit,
    onClose: () -> Unit
) {
    val now = remember { System.currentTimeMillis() }
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onClose,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = Ink) {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                // 顶栏：关闭 / 标题 / 发送
                Row(
                    Modifier.fillMaxWidth().padding(start = 4.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onClose) { Icon(Icons.Default.Close, "关闭预览", tint = Cream) }
                    Column(Modifier.weight(1f)) {
                        Text("邮件预览", fontSize = 16.sp, color = Cream, fontWeight = FontWeight.SemiBold)
                        Text("和收件人看到的完全一样", fontSize = 10.5.sp, color = CreamDim)
                    }
                    if (sending) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Amber)
                    } else {
                        YyButton("发送", onSend, icon = Icons.Default.Send, enabled = !sending)
                    }
                }
                // 信封信息：发件人/收件人/抄送/密送/主题/时间/附件，和收到时头部一致
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                        .background(InkSurface, RoundedCornerShape(16.dp))
                        .padding(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (acc != null) SenderAvatar(acc.nickname.ifBlank { acc.email }, acc.email, 34.dp, acc.avatarPath)
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(
                                acc?.let { "${it.nickname.ifBlank { it.email }} <${it.email}>" } ?: "(未选择发件账号)",
                                fontSize = 13.sp, color = Cream, maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "发送至 ${toLine.ifBlank { "(未填写收件人)" }}",
                                fontSize = 11.5.sp, color = CreamDim, maxLines = 2, overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(fmtClock(now), fontSize = 11.sp, color = CreamDim)
                    }
                    if (ccLine.isNotBlank()) Text("抄送：$ccLine", fontSize = 11.5.sp, color = CreamDim,
                        modifier = Modifier.padding(top = 4.dp))
                    if (bccLine.isNotBlank()) Text("密送：$bccLine", fontSize = 11.5.sp, color = CreamDim,
                        modifier = Modifier.padding(top = 2.dp))
                    Text(
                        subjectText.ifBlank { "(无主题)" },
                        fontSize = 16.sp, color = Cream, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                    if (atts.isNotEmpty()) {
                        Text(
                            "附件 ${atts.size}：" + atts.joinToString("、") { it.name },
                            fontSize = 11.sp, color = Amber, modifier = Modifier.padding(top = 6.dp),
                            maxLines = 3, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                // 正文：与读信页同一个渲染器，白纸信笺样式
                Box(Modifier.fillMaxWidth().weight(1f).padding(12.dp)) {
                    androidx.compose.ui.viewinterop.AndroidView(
                        factory = { c ->
                            android.webkit.WebView(c).apply {
                                settings.javaScriptEnabled = false
                                settings.allowFileAccess = true
                                settings.domStorageEnabled = true
                                settings.loadsImagesAutomatically = true
                                runCatching {
                                    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                                }
                                settings.loadWithOverviewMode = true
                                settings.useWideViewPort = true
                                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                                webViewClient = object : android.webkit.WebViewClient() {
                                    // 预览里点链接不跳转：避免把预览页导航走，误以为正文没了
                                    override fun shouldOverrideUrlLoading(
                                        view: android.webkit.WebView, url: String
                                    ): Boolean = true
                                }
                                // baseUrl 必须给：null 时正文里的相对路径（cid 图片、assets 字体）全失效
                                loadDataWithBaseURL("file:///android_asset/", html, "text/html", "utf-8", null)
                                tag = html
                            }
                        },
                        update = { w ->
                            // 只在内容真的变了才重载：以前每次重组(比如输了个字)都无条件重载，
                            // 预览会不停闪回顶部、图片反复重解码
                            if (w.tag != html) {
                                w.tag = html
                                w.loadDataWithBaseURL("file:///android_asset/", html, "text/html", "utf-8", null)
                            }
                        },
                        onRelease = { w ->
                            // 真实预览弹窗里是整封大邮件，关掉后不 destroy 会一直占着渲染内存
                            runCatching {
                                w.stopLoading()
                                w.loadUrl("about:blank")
                                w.removeAllViews()
                                w.destroy()
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }
}

/** 预览用时间：HH:mm */
private fun fmtClock(ms: Long): String {
    val c = java.util.Calendar.getInstance().apply { timeInMillis = ms }
    return "%02d:%02d".format(c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE))
}
