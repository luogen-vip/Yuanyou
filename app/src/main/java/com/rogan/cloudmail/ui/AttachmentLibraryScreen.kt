package com.rogan.cloudmail.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import coil.compose.AsyncImage
import com.rogan.cloudmail.data.Account
import com.rogan.cloudmail.data.AppDatabase
import com.rogan.cloudmail.data.AttInfo
import com.rogan.cloudmail.data.ApkArchive
import com.rogan.cloudmail.data.ApkArchiveInfo
import com.rogan.cloudmail.data.ComposeSeed
import com.rogan.cloudmail.data.SharedFile
import com.rogan.cloudmail.data.FileOps
import com.rogan.cloudmail.data.MailMessage
import com.rogan.cloudmail.mail.MailService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 附件库里的一条：邮件 + 附件 + 在原始 attachmentsJson 中的真实下标（下载远程附件要用） */
private data class LibAtt(val mail: MailMessage, val att: AttInfo, val idx: Int)

private fun LibAtt.key(): String = "${mail.id}_${idx}_${att.name}_${att.path}"

private enum class LibFilter(val label: String, val kinds: Set<AttKind>?) {
    ALL("全部", null),
    IMAGE("图片", setOf(AttKind.IMAGE)),
    VIDEO("视频", setOf(AttKind.VIDEO)),
    AUDIO("音频", setOf(AttKind.AUDIO)),
    DOC("文档", setOf(AttKind.PDF, AttKind.WORD, AttKind.SHEET, AttKind.SLIDE, AttKind.TEXT)),
    ARCHIVE("压缩包", setOf(AttKind.ARCHIVE)),
    APK("安装包", setOf(AttKind.APK)),
    OTHER("其他", setOf(AttKind.OTHER))
}

private fun LibFilter.match(a: AttInfo): Boolean =
    kinds == null || attKind(a.name, a.mime, a.path) in kinds

private fun niceSize(bytes: Long): String = when {
    bytes <= 0 -> "未知大小"
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
    else -> String.format(Locale.US, "%.2f GB", bytes / 1024.0 / 1024.0 / 1024.0)
}

/**
 * 附件库：不按邮件、而按“文件”聚合所有收发附件。
 * 图片/视频直接显示缩略图，点开就地预览；没下载过的大附件点一下按需拉取。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AttachmentLibraryScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val db = AppDatabase.get(ctx)
    val scope = rememberCoroutineScope()
    var filter by remember { mutableStateOf(LibFilter.ALL) }
    var all by remember { mutableStateOf<List<LibAtt>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busyKey by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var downloadControl by remember { mutableStateOf<MailService.DownloadControl?>(null) }
    var query by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<AttInfo?>(null) }
    var toast by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var accounts by remember { mutableStateOf<Map<Long, String>>(emptyMap()) }
    var delTarget by remember { mutableStateOf<LibAtt?>(null) }

    LaunchedEffect(reload) {
        loading = true
        accounts = withContext(Dispatchers.IO) {
            runCatching { db.accounts().all().associate { it.id to it.email } }.getOrDefault(emptyMap())
        }
        all = withContext(Dispatchers.IO) {
            runCatching {
                db.messages().withAttachments().flatMap { m ->
                    val arr = runCatching { AttInfo.fromJson(m.attachmentsJson) }.getOrDefault(emptyList())
                    arr.mapIndexedNotNull { i, a ->
                        if (a.cid == com.rogan.cloudmail.mail.SendWorker.CARD_AVATAR_CID) return@mapIndexedNotNull null
                        LibAtt(m, a, if (a.idx >= 0) a.idx else i)
                    }
                }
            }.getOrDefault(emptyList())
        }
        loading = false
    }

    fun open(a: LibAtt) {
        val local = a.att.path.takeIf { it.isNotBlank() }?.let { File(it) }
        // 0 字节的“已下载”文件其实是失败残留；以前直接进预览，PDF 一直转圈
        if (local != null && local.exists() && local.length() > 0L) {
            // 安装包不弹预览：点一下直接交给系统安装器，装不装由系统确认
            if (attKind(a.att.name, a.att.mime, local.path) == AttKind.APK) {
                val hint = FileOps.splitPackageHint(local.path)
                if (hint != null) toast = hint
                else if (!FileOps.installApk(ctx, local.path)) toast = "无法打开系统安装器，请检查是否允许缘由安装未知应用"
                return
            }
            preview = a.att; return
        }
        if (busyKey.isNotBlank()) {
            toast = if (busyKey == a.key()) "正在下载「${a.att.name}」…" else "正在下载其他附件，请稍候或先取消"
            return
        }
        val myKey = a.key()
        busyKey = myKey
        progress = null
        val control = MailService.DownloadControl()
        downloadControl = control
        // 大文件给 5 分钟，小文件 90 秒；进度会实时刷新，不再靠一个没有信息的转圈硬等
        // size=-1 表示服务器没给长度，以前会被当小文件只等 90 秒，慢网下必然超时失败（BUG-28）
        val waitMs = if (a.att.size <= 0L || a.att.size > 5L * 1024 * 1024) 300_000L else 90_000L
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        var lastUi = 0L
        scope.launch {
            val job = async(Dispatchers.IO) {
                val acc = db.accounts().byId(a.mail.accountId)
                if (acc == null) null else runCatching {
                    MailService.fetchAttachment(ctx, acc, a.mail, a.idx, db, a.att.name,
                        control = control,
                        onProgress = { done, total ->
                            val now = System.currentTimeMillis()
                            if (now - lastUi >= 180) {
                                lastUi = now
                                main.post { if (busyKey == myKey) progress = done to total }
                            }
                        })
                }.getOrNull()
            }
            val startedAt = System.currentTimeMillis()
            val got = withTimeoutOrNull(waitMs) { job.await() }
            val waitedMs = System.currentTimeMillis() - startedAt
            // 三种结束态必须分开：用户主动取消 / 真超时 / 快速失败。
            // 以前超时路径也走 control.cancel() 再被下面的 cancelled 早退拦掉，
            // 于是「下载超时（已等…）」这条提示在真超时时永远显示不出来（BUG-05）
            val userCancelled = control.cancelled
            // 提前返回 null（服务器拒绝/uid 失效）通常秒级结束，不能套用「超时」文案
            val timedOut = got == null && !userCancelled && waitedMs >= waitMs - 2_000L
            if (timedOut) { job.cancel(); control.cancel() }
            if (userCancelled) {
                // 只有自己仍是当前句柄才置空：以前旧下载清理时无条件置 null，
                // 会把用户随后发起的另一个下载覆盖掉，导致它的「取消」失效（BUG-17）
                if (downloadControl === control) downloadControl = null
                if (busyKey == myKey) { busyKey = ""; progress = null }
                return@launch
            }
            if (downloadControl === control) downloadControl = null
            if (busyKey == myKey) { busyKey = ""; progress = null }
            if (got == null || got.path.isBlank() || !File(got.path).exists() || File(got.path).length() == 0L) {
                toast = if (timedOut) {
                    // 90 秒别显示成 1 分钟：以前整除 60000，用户以为刚等一分钟就失败（BUG-27）
                    val waited = if (waitMs % 60_000L == 0L) "${waitMs / 60_000} 分钟" else "${waitMs / 1000} 秒"
                    "下载超时（已等 $waited）：网络较慢或服务器不支持按需下载；可重试，或点右侧箭头用其他应用打开"
                }
                        else "附件下载失败：文件为空或网络/账号授权码异常"
            } else {
                reload++
                if (attKind(got.name, got.mime, got.path) == AttKind.APK) {
                    toast = "已下载，正在打开安装器"
                    val hint = FileOps.splitPackageHint(got.path)
                    if (hint != null) toast = hint
                    else if (!FileOps.installApk(ctx, got.path)) toast = "已下载，但无法打开系统安装器"
                } else {
                    toast = "已下载"; preview = got
                }
            }
        }
    }

    /** 收到的附件直接带入写邮件页：已下载的立即可用，未下载的先提示下载。 */
    fun composeWith(a: LibAtt) {
        val local = a.att.path.takeIf { it.isNotBlank() }?.let { File(it) }
        if (local == null || !local.exists() || local.length() <= 0L) {
            toast = "请先点一下下载「${a.att.name}」，下载完成后即可带入写邮件"
            return
        }
        ComposeSeedBridge.push(ComposeSeed(
            subject = "转发附件：${a.att.name}",
            files = listOf(SharedFile(local.name, local.absolutePath, a.att.mime, a.att.name))
        ))
        nav.navigate("compose") { launchSingleTop = true }
    }

    val q = query.trim().lowercase(Locale.US)
    // 过滤结果按「数据 + 筛选 + 关键词」缓存：以前每次重组都对全部附件重新 attKind/sniff 文件
    val shown = remember(all, filter, q, accounts) {
        all.filter { a ->
            filter.match(a.att) && (q.isBlank() || run {
                // 只按「名字 + MIME」判断类型：带 path 会去读文件头，搜关键字时在重组里
                // 对全部附件做文件 IO，长列表搜索卡顿明显（BUG-56）
                val kind = attKind(a.att.name, a.att.mime, "")
                listOf(a.att.name, kind.label, a.mail.subject, a.mail.fromAddr, a.mail.toAddr,
                    accounts[a.mail.accountId].orEmpty())
                    .joinToString(" ").lowercase(Locale.US).contains(q)
            })
        }
    }
    Scaffold(
        containerColor = Ink,
        topBar = {
            YyTopBar("附件库", subtitle = "所有收件与已发送里的文件 · ${all.size} 个",
                onBack = { nav.safeBack() })
        },
        bottomBar = { LibraryBottomBar(nav, filesSelected = true) }
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            // 附件库搜索：文件名、类型、发件人、收件人、邮件主题都能搜
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(14.dp)).background(InkRaised)
                .padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Search, null, tint = CreamDim, modifier = Modifier.size(18.dp))
                BasicTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(color = Cream, fontSize = 13.sp),
                    cursorBrush = SolidColor(Amber),
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    decorationBox = { inner ->
                        if (query.isBlank()) Text("搜索附件名、类型、发件人", color = CreamDim, fontSize = 13.sp)
                        inner()
                    })
                if (query.isNotBlank()) IconButton(onClick = { query = "" }, modifier = Modifier.size(24.dp)) {
                    Icon(Icons.Default.Close, "清空", tint = CreamDim, modifier = Modifier.size(17.dp))
                }
            }
            LazyRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(LibFilter.values()) { f ->
                    FilterChip(selected = filter == f, onClick = { filter = f },
                        label = { Text(f.label, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Amber.copy(alpha = 0.22f),
                            selectedLabelColor = Amber,
                            containerColor = InkRaised,
                            labelColor = CreamDim
                        ))
                }
            }
            if (loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Amber) }
            } else if (shown.isEmpty()) {
                Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center) {
                    Icon(Icons.Default.FolderOpen, null, tint = CreamDim, modifier = Modifier.size(54.dp))
                    Text(if (q.isNotBlank() || filter != LibFilter.ALL) "没有匹配的附件" else "还没有附件",
                        color = Cream, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 12.dp))
                    Text(if (q.isNotBlank() || filter != LibFilter.ALL) "换个关键词，或切回「全部」看看"
                        else "收到的图片、PDF、录音，还有你发出去的文件，都会汇总在这里", color = CreamDim,
                        fontSize = 12.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 6.dp))
                }
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 20.dp)) {
                    items(shown, key = { "${it.mail.id}_${it.idx}_${it.att.name}" }) { a ->
                        val exists = a.att.path.isNotBlank() && File(a.att.path).exists() && File(a.att.path).length() > 0L
                        val size = if (exists) File(a.att.path).length() else a.att.size
                        val kind = attKind(a.att.name, a.att.mime, a.att.path)
                        val p = if (busyKey == a.key()) progress else null
                        val sizeText = when {
                            exists -> "已下载 · ${niceSize(size)}"
                            size > 0 -> niceSize(size)
                            else -> "未下载"
                        }
                        var libApk by remember(a.att.path, exists) { mutableStateOf<ApkArchiveInfo?>(null) }
                        LaunchedEffect(a.att.path, exists) {
                            libApk = if (exists && kind == AttKind.APK) {
                                withContext(Dispatchers.IO) { ApkArchive.read(ctx, a.att.path) }
                            } else null
                        }
                        Row(Modifier.fillMaxWidth().combinedClickable(
                                onClick = { open(a) },
                                onLongClick = {
                                    val f = File(a.att.path)
                                    if (a.att.path.isNotBlank() && f.exists()) delTarget = a
                                    else toast = "「${a.att.name}」还没下载，没有本地文件可删"
                                }
                            )
                            .padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(54.dp).clip(RoundedCornerShape(12.dp)).background(InkRaised),
                                contentAlignment = Alignment.Center) {
                                when {
                                    exists && kind == AttKind.IMAGE -> AsyncImage(
                                        model = File(a.att.path), contentDescription = a.att.name,
                                        modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop
                                    )
                                    exists && kind == AttKind.VIDEO -> VideoThumb(
                                        a.att.path, Modifier.fillMaxSize()
                                    )
                                    exists && kind == AttKind.AUDIO -> AudioCover(
                                        a.att.path, Modifier.fillMaxSize()
                                    )
                                    exists && kind == AttKind.APK -> ApkIcon(
                                        a.att.path, Modifier.fillMaxSize()
                                    )
                                    else -> Icon(attIcon(kind), null, tint = attTint(kind), modifier = Modifier.size(27.dp))
                                }
                            }
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(a.att.name, color = Cream, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                libApk?.let { info ->
                                    Text("${info.label} · ${info.versionText}", color = Amber, fontSize = 10.5.sp,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 1.dp))
                                }
                                val busy = busyKey == a.key()
                                val progressText = when {
                                    !busy -> null
                                    p == null || p.first <= 0L -> "连接服务器…"
                                    p.second > 0L -> "下载中 ${niceSize(p.first)} / ${niceSize(p.second)} (${(p.first * 100 / p.second).coerceIn(0, 100)}%)"
                                    else -> "下载中 ${niceSize(p.first)}"
                                }
                                val account = accounts[a.mail.accountId].orEmpty().ifBlank { "未命名邮箱" }
                                Text(progressText ?: ("$sizeText · ${kind.label} · $account" + if (!exists) " · 点开下载" else ""),
                                    color = if (busy) Amber else CreamDim, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 3.dp))
                                Text((if (a.mail.folder == "SENT") "发给 " else "来自 ") +
                                        (if (a.mail.folder == "SENT") a.mail.toAddr else a.mail.fromAddr) +
                                        " · " + a.mail.subject.ifBlank { "(无主题)" } +
                                        " · " + SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(a.mail.date)),
                                    color = CreamDim.copy(alpha = 0.75f), fontSize = 10.5.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                            }
                            if (busyKey == a.key()) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (p != null && p.second > 0L) {
                                        CircularProgressIndicator(progress = { (p.first.toFloat() / p.second).coerceIn(0f, 1f) },
                                            Modifier.size(22.dp), strokeWidth = 2.2.dp, color = Amber)
                                    } else CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Amber)
                                    IconButton(onClick = {
                                        downloadControl?.cancel()
                                        busyKey = ""; progress = null
                                        toast = "已取消下载"
                                    }, modifier = Modifier.size(30.dp)) {
                                        Icon(Icons.Default.Close, "取消下载", tint = Danger, modifier = Modifier.size(17.dp))
                                    }
                                }
                            } else Row(verticalAlignment = Alignment.CenterVertically) {
                                // 直接看这封邮件 / 把附件带入写邮件
                                IconButton(onClick = { nav.navigate("detail/${a.mail.id}") { launchSingleTop = true } },
                                    modifier = Modifier.size(30.dp)) {
                                    Icon(Icons.Default.MailOutline, "查看邮件", tint = CreamDim, modifier = Modifier.size(17.dp))
                                }
                                IconButton(onClick = { composeWith(a) }, modifier = Modifier.size(30.dp)) {
                                    Icon(Icons.Default.Edit, "用此附件写邮件", tint = Amber, modifier = Modifier.size(17.dp))
                                }
                                Icon(Icons.Default.ChevronRight, null, tint = CreamDim, modifier = Modifier.size(20.dp))
                            }
                        }
                        HorizontalDivider(color = InkLine, modifier = Modifier.padding(start = 80.dp))
                    }
                }
            }
            toast?.let {
                Text(it, color = Amber, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            }
        }
    }
    delTarget?.let { a ->
        AlertDialog(
            onDismissRequest = { delTarget = null },
            title = { Text("删除本地文件？") },
            text = { Text("只删除手机里已下载的「${a.att.name}」，原邮件和服务器上的附件不受影响；以后仍可重新下载。") },
            confirmButton = {
                TextButton(onClick = {
                    // 删除目标只是 DB 里记下的路径：必须校验它确实在应用沙盒内，
                    // 否则被篡改的备份/旧版脏数据能删到沙盒外的文件（BUG-27）
                    runCatching {
                        val f = File(a.att.path).canonicalFile
                        val inside = listOf(ctx.filesDir, ctx.cacheDir).any { root ->
                            val rp = runCatching { root.canonicalPath }.getOrDefault(root.absolutePath)
                            f.path.startsWith(rp + File.separator)
                        }
                        if (inside) f.delete() else toast = "这个文件不在应用目录内，已拒绝删除"
                    }
                    delTarget = null
                    toast = "已删除本地文件，可随时重新下载"
                    reload++
                }) { Text("删除", color = Danger) }
            },
            dismissButton = { TextButton(onClick = { delTarget = null }) { Text("取消", color = CreamDim) } },
            containerColor = InkRaised
        )
    }
    preview?.let { a ->
        AttachmentPreviewDialog(a, onDismiss = { preview = null }, onOpenExternal = {
            if (!openWithProvider(ctx, File(a.path), a.mime, a.name))
                toast = "没有应用能打开「${a.name}」，请先保存到下载目录"
        })
    }
}

@Composable
fun LibraryBottomBar(nav: NavHostController, filesSelected: Boolean) {
    NavigationBar(containerColor = InkSurface, tonalElevation = 0.dp, modifier = Modifier.height(62.dp)) {
        NavigationBarItem(
            selected = !filesSelected,
            onClick = { nav.navigate("home") { launchSingleTop = true; popUpTo("home") { inclusive = false } } },
            icon = { Icon(Icons.Default.MailOutline, null) }, label = { Text("邮件", fontSize = 10.sp) },
            colors = NavigationBarItemDefaults.colors(selectedIconColor = Amber, selectedTextColor = Amber,
                unselectedIconColor = CreamDim, unselectedTextColor = CreamDim, indicatorColor = Color.Transparent)
        )
        NavigationBarItem(
            selected = filesSelected,
            onClick = { if (!filesSelected) nav.navigate("files") { launchSingleTop = true } },
            icon = { Icon(Icons.Default.Folder, null) }, label = { Text("文件", fontSize = 10.sp) },
            colors = NavigationBarItemDefaults.colors(selectedIconColor = Amber, selectedTextColor = Amber,
                unselectedIconColor = CreamDim, unselectedTextColor = CreamDim, indicatorColor = Color.Transparent)
        )
        NavigationBarItem(
            selected = false,
            onClick = { nav.navigate("compose") { launchSingleTop = true } },
            icon = { Icon(Icons.Default.Edit, null) }, label = { Text("写信", fontSize = 10.sp) },
            colors = NavigationBarItemDefaults.colors(unselectedIconColor = CreamDim, unselectedTextColor = CreamDim,
                selectedIconColor = Amber, selectedTextColor = Amber, indicatorColor = Color.Transparent)
        )
    }
}
