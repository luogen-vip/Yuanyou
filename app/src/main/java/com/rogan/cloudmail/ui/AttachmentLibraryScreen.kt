package com.rogan.cloudmail.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import com.rogan.cloudmail.data.MailMessage
import com.rogan.cloudmail.mail.MailService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 附件库里的一条：邮件 + 附件 + 在原始 attachmentsJson 中的真实下标（下载远程附件要用） */
private data class LibAtt(val mail: MailMessage, val att: AttInfo, val idx: Int)

private enum class LibFilter(val label: String, val kinds: Set<AttKind>?) {
    ALL("全部", null),
    IMAGE("图片", setOf(AttKind.IMAGE)),
    VIDEO("视频", setOf(AttKind.VIDEO)),
    AUDIO("音频", setOf(AttKind.AUDIO)),
    DOC("文档", setOf(AttKind.PDF, AttKind.WORD, AttKind.SHEET, AttKind.SLIDE, AttKind.TEXT)),
    ARCHIVE("压缩包", setOf(AttKind.ARCHIVE, AttKind.APK)),
    OTHER("其他", setOf(AttKind.OTHER))
}

private fun LibFilter.match(a: AttInfo): Boolean =
    kinds == null || attKind(a.name, a.mime) in kinds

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
@Composable
fun AttachmentLibraryScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val db = AppDatabase.get(ctx)
    val scope = rememberCoroutineScope()
    var filter by remember { mutableStateOf(LibFilter.ALL) }
    var all by remember { mutableStateOf<List<LibAtt>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<AttInfo?>(null) }
    var toast by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(reload) {
        loading = true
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
        if (local != null && local.exists() && local.length() > 0L) { preview = a.att; return }
        if (busy.isNotBlank()) return
        busy = a.att.name
        scope.launch {
            val got = withContext(Dispatchers.IO) {
                runCatching {
                    kotlinx.coroutines.withTimeout(45_000) {
                        val acc = db.accounts().byId(a.mail.accountId) ?: return@withTimeout null
                        MailService.fetchAttachment(ctx, acc, a.mail, a.idx, db, a.att.name)
                    }
                }.getOrNull()
            }
            busy = ""
            if (got == null || got.path.isBlank() || !File(got.path).exists() || File(got.path).length() == 0L) {
                toast = "附件下载失败或超时，请检查网络/账号授权码，或点右侧箭头用其他应用打开"
            } else {
                toast = "已下载"; preview = got; reload++
            }
        }
    }

    val shown = all.filter { filter.match(it.att) }
    Scaffold(
        containerColor = Ink,
        topBar = {
            YyTopBar("附件库", subtitle = "所有收件与已发送里的文件 · ${all.size} 个",
                onBack = { nav.safeBack() })
        },
        bottomBar = { LibraryBottomBar(nav, filesSelected = true) }
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            LazyRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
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
                    Text("还没有附件", color = Cream, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 12.dp))
                    Text("收到的图片、PDF、录音，还有你发出去的文件，都会汇总在这里", color = CreamDim,
                        fontSize = 12.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 6.dp))
                }
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 20.dp)) {
                    items(shown, key = { "${it.mail.id}_${it.idx}_${it.att.name}" }) { a ->
                        val exists = a.att.path.isNotBlank() && File(a.att.path).exists() && File(a.att.path).length() > 0L
                        val size = if (exists) File(a.att.path).length() else a.att.size
                        val kind = attKind(a.att.name, a.att.mime)
                        Row(Modifier.fillMaxWidth().clickable { open(a) }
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
                                    else -> Icon(attIcon(kind), null, tint = attTint(kind), modifier = Modifier.size(27.dp))
                                }
                            }
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(a.att.name, color = Cream, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${niceSize(size)} · ${a.att.mime.substringAfter('/', "file")}" +
                                        if (!exists) " · 点开下载" else "",
                                    color = CreamDim, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 3.dp))
                                Text((if (a.mail.folder == "SENT") "发给 " else "来自 ") +
                                        (if (a.mail.folder == "SENT") a.mail.toAddr else a.mail.fromAddr) +
                                        " · " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(a.mail.date)),
                                    color = CreamDim.copy(alpha = 0.75f), fontSize = 10.5.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                            }
                            if (busy == a.att.name) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Amber)
                            else Icon(Icons.Default.ChevronRight, null, tint = CreamDim, modifier = Modifier.size(20.dp))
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
    preview?.let { a ->
        AttachmentPreviewDialog(a, onDismiss = { preview = null }, onOpenExternal = {
            runCatching { openWithProvider(ctx, File(a.path), a.mime, a.name) }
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
