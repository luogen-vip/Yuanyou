package com.rogan.cloudmail.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.rogan.cloudmail.data.ApkArchive
import com.rogan.cloudmail.data.ApkArchiveInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.rogan.cloudmail.data.DlItem
import com.rogan.cloudmail.data.DownloadHub
import com.rogan.cloudmail.data.DownloadMirror
import com.rogan.cloudmail.data.FileOps
import com.rogan.cloudmail.data.TypeDetect
import com.rogan.cloudmail.model.Cat
import com.rogan.cloudmail.model.FileItem
import java.io.File

/** 下载记录面板：网页右上角「下载」点开的就是这一个 */
@Composable
fun DownloadPanelDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { DownloadHub.ensureLoaded(ctx) }
    val items = DownloadHub.list
    var tab by remember { mutableStateOf("全部") }
    var renaming by remember { mutableStateOf<DlItem?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<DlItem?>(null) }
    var settings by remember { mutableStateOf(false) }
    var apkInfo by remember { mutableStateOf<String?>(null) }

    val tabs = listOf("全部", "应用", "图片", "视频", "音频", "文档", "压缩包", "其他")
    val shown = remember(items.toList(), tab) {
        if (tab == "全部") items.toList() else items.filter { catOfDl(it) == tab }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            color = SurfaceDark,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier
                .fillMaxWidth(0.96f)
                .fillMaxHeight(0.86f)
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.Download, null, tint = BrandBlue, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("下载记录", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = TextMain)
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = { settings = true }) {
                        Icon(Icons.Filled.Settings, "下载设置", tint = TextDim, modifier = Modifier.size(19.dp))
                    }
                    Spacer(Modifier.width(4.dp))
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, "关", tint = TextDim, modifier = Modifier.size(19.dp))
                    }
                }

                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    tabs.forEach { t ->
                        val on = t == tab
                        Surface(
                            color = if (on) BrandBlue else SurfaceDark2,
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.clip(RoundedCornerShape(50)).clickable { tab = t }
                        ) {
                            Text(
                                t, fontSize = 12.sp,
                                color = if (on) androidx.compose.ui.graphics.Color.White else TextDim,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }

                if (shown.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            if (items.isEmpty()) "还没有下载记录。\n在网页里点下载，文件会直接下到这里，不用跳别的 APP。"
                            else "这个分类里没有下载记录",
                            fontSize = 13.sp, color = TextDim,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                } else {
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(shown, key = { it.id }) { d ->
                            DlRow(
                                d = d,
                                onRetry = { DownloadHub.retry(ctx, d.id) },
                                onInstall = {
                                    val p = d.path ?: return@DlRow
                                    // XAPK/APKS/APKM 是分包容器，交系统安装器会解析失败；
                                    // 统一走文件管家内的分包安装页（和安装包分类里点进去一样）。
                                    if (openSplitInstall(ctx, p)) {
                                        onDismiss()
                                        return@DlRow
                                    }
                                    val hint = FileOps.splitPackageHint(p)
                                    if (hint != null) {
                                        Toast.makeText(ctx, hint, Toast.LENGTH_LONG).show()
                                    } else if (!FileOps.installApk(ctx, p)) {
                                        Toast.makeText(ctx, "没能拉起安装器，去系统设置里给本应用「安装未知应用」权限", Toast.LENGTH_LONG).show()
                                    }
                                },
                                onCancel = { DownloadHub.cancel(ctx, d.id) },
                                onOpen = {
                                    val p = d.path ?: return@DlRow
                                    // 下载完点「打开」也不能把 XAPK/APKS/APKM 丢给系统安装器
                                    if (openSplitInstall(ctx, p)) {
                                        onDismiss()
                                        return@DlRow
                                    }
                                    FileOps.openWith(ctx, p, d.mime)
                                },
                                onCopy = {
                                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("链接", d.url))
                                    Toast.makeText(ctx, "下载链接已复制", Toast.LENGTH_SHORT).show()
                                },
                                onShare = {
                                    val p = d.path
                                    if (p != null && File(p).exists()) {
                                        FileOps.share(ctx, listOf(FileItem(path = p, name = File(p).name)))
                                    } else if (d.url.isNotBlank()) {
                                        ctx.startActivity(
                                            Intent(Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(Intent.EXTRA_TEXT, d.url)
                                            }
                                        )
                                    }
                                },
                                onRename = { renaming = d; renameText = d.name },
                                onDelete = { deleting = d },
                                onInfo = { p -> if (p.isNotBlank()) apkInfo = p }
                            )
                        }
                        if (items.any { it.finished }) {
                            item {
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    TextButton(onClick = { DownloadHub.clearFinished(ctx) }) {
                                        Text("清空已完成的记录", fontSize = 12.sp, color = TextDim)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (settings) DownloadSettingsDialog { settings = false }

    renaming?.let { d ->
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("重命名", fontSize = 15.sp, color = TextMain) },
            text = {
                BasicTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, color = TextMain),
                    modifier = Modifier.fillMaxWidth().background(SurfaceDark2, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val err = DownloadHub.rename(ctx, d.id, renameText)
                    Toast.makeText(ctx, err ?: "改好了", Toast.LENGTH_SHORT).show()
                    renameText = ""
                    renaming = null
                }) { Text("确定", color = BrandBlue) }
            },
            dismissButton = {
                TextButton(onClick = { renaming = null }) { Text("算了", color = TextDim) }
            }
        )
    }

    deleting?.let { d ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删掉这条下载？", fontSize = 15.sp, color = TextMain) },
            text = { Text("可以只删记录，也可以连下载好的文件一起删。", fontSize = 13.sp, color = TextDim) },
            confirmButton = {
                TextButton(onClick = {
                    DownloadHub.remove(ctx, d.id, deleteFile = false)
                    deleting = null
                }) { Text("只删记录", color = TextDim) }
            },
            dismissButton = {
                TextButton(onClick = {
                    DownloadHub.remove(ctx, d.id, deleteFile = true)
                    deleting = null
                }) { Text("连文件一起删", color = DangerRed) }
            }
        )
    }

    apkInfo?.let { p ->
        ApkDetailsDialog(
            item = FileItem(path = p, name = File(p).name),
            onDismiss = { apkInfo = null }
        )
    }
}

private fun catOfDl(d: DlItem): String = when (TypeDetect.catOf(d.name, d.mime)) {
    Cat.APP -> "应用"
    Cat.IMAGE -> "图片"
    Cat.VIDEO -> "视频"
    Cat.AUDIO -> "音频"
    Cat.DOC -> "文档"
    Cat.ARCHIVE -> "压缩包"
    else -> "其他"
}

private fun sizeText(n: Long): String = when {
    n < 0 -> "大小未知"
    n < 1024 -> "$n B"
    n < 1024 * 1024 -> String.format("%.1f KB", n / 1024.0)
    n < 1024L * 1024 * 1024 -> String.format("%.2f MB", n / 1024.0 / 1024.0)
    else -> String.format("%.2f GB", n / 1024.0 / 1024.0 / 1024.0)
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun DlRow(
    d: DlItem,
    onRetry: () -> Unit,
    onInstall: () -> Unit,
    onCancel: () -> Unit,
    onOpen: () -> Unit,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onInfo: (String) -> Unit
) {
    val state = when (d.status) {
        DlItem.RUN -> if (d.total > 0) "下载中 ${(d.percent * 100).toInt()}% · ${sizeText(d.done)} / ${sizeText(d.total)}"
        else "下载中 · 已下 ${sizeText(d.done)}"
        DlItem.DONE -> {
            val sz = if (d.total > 0) d.total else d.done
            if (sz <= 0L) "已完成 · 0 B（空文件，服务器没给内容）" else "已完成 · ${sizeText(sz)}"
        }
        DlItem.FAIL -> d.err ?: "下载失败"
        else -> "等待中"
    }
    val ctx = LocalContext.current
    val apkLike = d.path?.let { p ->
        val n = p.lowercase()
        n.endsWith(".apk") || n.endsWith(".xapk") || n.endsWith(".apks") || n.endsWith(".apkm")
    } == true
    val kind = attKind(d.name, d.mime, d.path)
    val path = d.path
    val fileOk = path != null && runCatching { File(path).isFile && File(path).length() > 0L }.getOrDefault(false)
    var apkInfo by remember(path, d.status) { mutableStateOf<ApkArchiveInfo?>(null) }
    LaunchedEffect(path, d.status) {
        apkInfo = if (fileOk && kind == AttKind.APK) {
            withContext(Dispatchers.IO) { ApkArchive.read(ctx, path) }
        } else null
    }
    Surface(
        color = SurfaceDark2.copy(alpha = 0.6f), shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().combinedClickable(
            onClick = {},
            onLongClick = { if (apkLike) d.path?.let(onInfo) }
        )
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Top
        ) {
            // 下载记录也显示真实缩略图/应用图标/文件类型图标，而不是清一色文字
            Box(
                Modifier.size(46.dp).clip(RoundedCornerShape(10.dp)).background(SurfaceDark),
                contentAlignment = Alignment.Center
            ) {
                when {
                    fileOk && kind == AttKind.IMAGE -> AsyncImage(
                        model = File(path!!), contentDescription = d.name,
                        modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop
                    )
                    fileOk && kind == AttKind.VIDEO -> VideoThumb(path!!, Modifier.fillMaxSize())
                    fileOk && kind == AttKind.AUDIO -> AudioCover(path!!, Modifier.fillMaxSize())
                    fileOk && kind == AttKind.APK -> ApkIcon(path!!, Modifier.fillMaxSize(), reloadKey = d.status)
                    else -> Icon(attIcon(kind), null, tint = attTint(kind), modifier = Modifier.size(25.dp))
                }
            }
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text(d.name, fontSize = 13.5.sp, color = TextMain, maxLines = 1, overflow = TextOverflow.Ellipsis)
            apkInfo?.let { info ->
                Text(
                    "${info.label} · ${info.versionText}",
                    fontSize = 11.sp, color = Amber, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            Spacer(Modifier.height(5.dp))
            if (d.status == DlItem.RUN || (d.status == DlItem.FAIL && d.total > 0)) {
                LinearProgressIndicator(
                    progress = { d.percent },
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(4.dp)),
                    color = if (d.status == DlItem.FAIL) DangerRed else BrandBlue,
                    trackColor = SurfaceDark2
                )
                Spacer(Modifier.height(5.dp))
            }
            Text(
                buildString {
                    append(state)
                    if (d.threads > 1 && d.status != DlItem.FAIL) append(" · ${d.threads} 线程")
                    if (!d.viaMirror.isNullOrBlank()) append(" · 镜像加速")
                },
                fontSize = 11.5.sp,
                color = when (d.status) {
                    DlItem.DONE -> GoodGreen
                    DlItem.FAIL -> DangerRed
                    else -> TextDim
                },
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            // 按钮多，用会自动换行的 FlowRow：以前挤在一行里，「删除」被挤出屏幕看不见
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.spacedBy(0.dp)
            ) {
                val isApk = d.name.endsWith(".apk", true) || d.mime.contains("android.package-archive")
                if (d.status == DlItem.DONE && isApk) OpText("立即安装", BrandBlue) { onInstall() }
                if (d.status == DlItem.DONE) OpText("打开") { onOpen() }
                if (d.status == DlItem.FAIL && d.err != "已取消下载") OpText("重试", GoodGreen) { onRetry() }
                if (d.status == DlItem.RUN || d.status == DlItem.WAIT) OpText("取消", DangerRed) { onCancel() }
                if (d.status == DlItem.DONE) OpText("分享") { onShare() }
                if (d.url.startsWith("http")) OpText("复制链接") { onCopy() }
                OpText("重命名") { onRename() }
                OpText("删除", DangerRed) { onDelete() }
            }
            }
        }
    }
}

@Composable
private fun OpText(label: String, color: androidx.compose.ui.graphics.Color = TextDim, onClick: () -> Unit) {
    Text(
        label, fontSize = 12.sp, color = color,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 6.dp)
    )
}


/** 下载设置：线程数 + GitHub 加速镜像（预置已实测可用） */
@Composable
fun DownloadSettingsDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var threads by remember { mutableStateOf(DownloadMirror.threads()) }
    var customs by remember { mutableStateOf(DownloadMirror.custom()) }
    var input by remember { mutableStateOf("") }
    var tip by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("下载设置", fontSize = 16.sp, color = TextMain) },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                Text("同时下载的线程数", fontSize = 12.5.sp, color = TextDim)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DownloadMirror.threadPresets().forEach { n ->
                        val on = n == threads
                        Surface(
                            color = if (on) BrandBlue else SurfaceDark2,
                            shape = RoundedCornerShape(50),
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .clickable {
                                    threads = n
                                    DownloadMirror.setThreads(n)
                                }
                        ) {
                            Text(
                                if (n == 1) "单线程" else "$n",
                                fontSize = 12.sp,
                                color = if (on) androidx.compose.ui.graphics.Color.White else TextDim,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "服务器支持分段才会分段下（GitHub、大部分下载站都支持），小文件或不支持分段的会自动单线程，按正常速度下。",
                    fontSize = 11.sp, color = TextDim
                )

                Spacer(Modifier.height(14.dp))
                Text("GitHub 加速镜像", fontSize = 12.5.sp, color = TextMain)
                Spacer(Modifier.height(4.dp))
                Text(
                    "只对 github.com / raw.githubusercontent.com 这类链接生效，其它网站直连。会按顺序试，哪个通用哪个。",
                    fontSize = 11.sp, color = TextDim
                )
                Spacer(Modifier.height(6.dp))
                DownloadMirror.PRESETS.forEach { m ->
                    Text("· $m", fontSize = 11.5.sp, color = TextDim, modifier = Modifier.padding(vertical = 2.dp))
                }

                Spacer(Modifier.height(8.dp))
                Text("我自己加的（优先用）", fontSize = 12.sp, color = TextDim)
                customs.forEachIndexed { i, m ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            m, fontSize = 11.5.sp, color = TextMain,
                            modifier = Modifier.weight(1f), maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        IconButton(onClick = {
                            customs = customs.toMutableList().also { it.removeAt(i) }
                            DownloadMirror.saveCustom(customs)
                            tip = "已删除"
                        }) {
                            Icon(Icons.Filled.Delete, "删", tint = DangerRed, modifier = Modifier.size(16.dp))
                        }
                    }
                }
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.5.sp, color = TextMain),
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SurfaceDark2, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 9.dp)
                )
                if (input.isEmpty()) {
                    Text("粘贴镜像前缀，例如 https://ghfast.top/", fontSize = 11.sp, color = TextDim)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = {
                        var u = input.trim()
                        if (u.isEmpty()) {
                            tip = "先把镜像地址粘进来"
                            return@TextButton
                        }
                        if (!u.startsWith("http", true)) u = "https://$u"
                        if (!u.endsWith("/")) u += "/"
                        if (customs.contains(u)) {
                            tip = "这个已经有了"
                        } else {
                            customs = customs + u
                            DownloadMirror.saveCustom(customs)
                            input = ""
                            tip = "已添加，下次下载 GitHub 文件会先试它"
                        }
                    }) { Text("添加镜像", fontSize = 12.5.sp, color = BrandBlue) }
                }
                tip?.let { Text(it, fontSize = 11.5.sp, color = BrandBlue) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("好了", color = BrandBlue) } }
    )
}

// ---- 缘由适配：原工程这两个能力来自文件管理器（分包安装页、安装包详情页），
// 邮箱客户端不需要，这里给最小等价实现，保证下载面板逻辑与外观不变。

private fun openSplitInstall(ctx: Context, path: String): Boolean =
    runCatching { FileOps.openSplitInstall(ctx, path) }.getOrDefault(false)

@Composable
private fun ApkDetailsDialog(item: FileItem, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var info by remember(item.path) { mutableStateOf<ApkArchiveInfo?>(null) }
    LaunchedEffect(item.path) {
        info = withContext(Dispatchers.IO) { ApkArchive.read(ctx, item.path) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(info?.label ?: File(item.path).name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(SurfaceDark2),
                        contentAlignment = Alignment.Center
                    ) { ApkIcon(item.path, Modifier.fillMaxSize()) }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(File(item.path).name, color = TextMain, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            info?.let { "${it.versionText} · ${it.packageName}" } ?: "正在读取安装包信息…",
                            color = Amber, fontSize = 11.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 3.dp)
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("安装包已下载完成", color = TextDim, fontSize = 13.sp)
                Spacer(Modifier.height(4.dp))
                Text(item.path, color = TextDim, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val hint = FileOps.splitPackageHint(item.path)
                if (hint != null) {
                    Toast.makeText(ctx, hint, Toast.LENGTH_LONG).show()
                } else if (!FileOps.installApk(ctx, item.path)) {
                    Toast.makeText(ctx, "没能拉起安装器，请检查「安装未知应用」权限", Toast.LENGTH_LONG).show()
                }
                onDismiss()
            }) { Text("安装", color = BrandBlue) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消", color = TextDim) } },
        containerColor = SurfaceDark
    )
}
