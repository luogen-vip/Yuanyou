package com.rogan.cloudmail.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallMade
import androidx.compose.material.icons.filled.CallReceived
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.rogan.cloudmail.data.AppDatabase
import com.rogan.cloudmail.data.MailMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 往来邮件：展示我和某个邮箱地址之间的全部往来(我发的 + TA 发的，含抄送)。
 *  从邮件详情页 / 联系人列表点「往来邮件」进入；点击任一封回到该邮件详情。
 *  长按进入多选：可以勾选、全选，然后批量删除（进回收站）或彻底删除。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ConversationScreen(nav: NavHostController, addr: String) {
    val ctx = LocalContext.current
    val db = AppDatabase.get(ctx)
    val scope = rememberCoroutineScope()
    var msgs by remember { mutableStateOf<List<MailMessage>>(emptyList()) }
    // 多选状态：和邮件列表一样，长按进入，返回键退出
    var selectMode by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var askTrash by remember { mutableStateOf(false) }
    var askForever by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    suspend fun load() {
        msgs = kotlinx.coroutines.withContext(Dispatchers.IO) {
            db.messages().conversation(addr, com.rogan.cloudmail.data.likeEscape(addr))
        }
    }
    LaunchedEffect(addr) { load() }

    fun exitSelect() {
        selectMode = false
        selected = emptySet()
    }

    // 删除：普通删除只进本机回收站（服务器副本保留，可在网页版还原）；
    // 彻底删除才连服务器删原件，和邮件列表的语义保持一致
    fun doDelete(forever: Boolean) {
        if (selected.isEmpty() || busy) return
        val ids = selected.toSet()
        busy = true
        scope.launch {
            if (forever) {
                val serverOk = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    runCatching {
                        com.rogan.cloudmail.mail.MailService.deleteOnServerQuietly(ctx, db, ids)
                    }.getOrDefault(false)
                }
                if (!serverOk) android.widget.Toast.makeText(
                    ctx, "本地已彻底删除，但服务器上没能删掉（断网/授权码失效？）请到网页版再删一次",
                    android.widget.Toast.LENGTH_LONG
                ).show()
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    runCatching { com.rogan.cloudmail.mail.MailService.purgeLocal(ctx, db, ids) }
                }
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    ids.forEach { id -> runCatching { db.messages().deleteForever(id) } }
                }
            } else {
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    runCatching { db.messages().moveToTrash(ids.toList()) }
                }
            }
            runCatching { com.rogan.cloudmail.mail.Badge.refresh(ctx) }
            load()
            exitSelect()
            busy = false
            android.widget.Toast.makeText(
                ctx, if (forever) "已彻底删除 ${ids.size} 封" else "已移入回收站 ${ids.size} 封，可随时还原",
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }

    Scaffold(
        topBar = {
            if (selectMode) {
                YyTopBar(
                    title = "已选 ${selected.size} 封",
                    subtitle = "长按进入多选，可勾选后批量删除",
                    onBack = { exitSelect() },
                    actions = {
                        YyIconBtn(
                            if (selected.size == msgs.size) Icons.Default.RadioButtonUnchecked else Icons.Default.CheckCircle,
                            if (selected.size == msgs.size) "取消全选" else "全选",
                            onClick = {
                                selected = if (selected.size == msgs.size) emptySet() else msgs.map { it.id }.toSet()
                            })
                    }
                )
            } else {
                YyTopBar(
                    title = "与 $addr 的往来",
                    subtitle = "共 ${msgs.size} 封，按时间排好",
                    onBack = { nav.safeBack() },
                    actions = {
                        if (msgs.isNotEmpty()) YyIconBtn(Icons.Default.CheckCircle, "多选",
                            onClick = { selectMode = true })
                    }
                )
            }
        },
        bottomBar = {
            if (selectMode) {
                Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("已选 ${selected.size} / ${msgs.size}", fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { askTrash = true }, enabled = selected.isNotEmpty() && !busy) {
                            Icon(Icons.Default.Delete, null, Modifier.size(16.dp))
                            Text("删除", fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp))
                        }
                        TextButton(onClick = { askForever = true }, enabled = selected.isNotEmpty() && !busy) {
                            Icon(Icons.Default.DeleteForever, null, Modifier.size(16.dp), tint = Danger)
                            Text("彻底删除", fontSize = 13.sp, color = Danger, modifier = Modifier.padding(start = 4.dp))
                        }
                    }
                }
            }
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Text(
                if (selectMode) "点任意一封勾选/取消，底部可批量删除"
                else "共 ${msgs.size} 封(按时间排序，含我发出的) · 长按可多选",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
            )
            if (msgs.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("还没有和这个地址的往来邮件", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                return@Column
            }
            LazyColumn {
                items(msgs, key = { it.id }) { m ->
                    val sent = m.folder == "SENT"
                    val picked = m.id in selected
                    Row(
                        Modifier.fillMaxWidth()
                            .combinedClickable(
                                onClick = {
                                    if (selectMode) {
                                        selected = if (picked) selected - m.id else selected + m.id
                                        if (selected.isEmpty()) selectMode = false
                                    } else nav.navigate("detail/${m.id}")
                                },
                                onLongClick = {
                                    if (!selectMode) selectMode = true
                                    selected = selected + m.id
                                }
                            )
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (selectMode) {
                            Icon(
                                if (picked) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                null, Modifier.size(20.dp).padding(end = 0.dp),
                                tint = if (picked) Amber else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.width(10.dp))
                        }
                        // 方向图标：↗ 我发出的 / ↘ 对方发来的
                        Icon(if (sent) Icons.Default.CallMade else Icons.Default.CallReceived, null,
                            Modifier.size(18.dp), tint = if (sent) Amber else Sage)
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(if (sent) "我 → ${m.toAddr.substringBefore(",")}" else m.fromName.ifBlank { m.fromAddr },
                                    fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text(fmtTime(m.date), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(m.subject.ifBlank { "(无主题)" }, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(cleanSnippet(m.snippet), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (m.pinnedAt > 0) Text("置顶", fontSize = 10.sp, color = MaterialTheme.colorScheme.primary)
                    }
                    HorizontalDivider()
                }
            }
        }

        if (askTrash) AlertDialog(
            onDismissRequest = { askTrash = false },
            title = { Text("删除这 ${selected.size} 封？") },
            text = { Text("会先移入本机回收站，随时能还原；服务器上的副本不受影响。") },
            confirmButton = { TextButton(onClick = { askTrash = false; doDelete(false) }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { askTrash = false }) { Text("取消") } }
        )
        if (askForever) AlertDialog(
            onDismissRequest = { askForever = false },
            title = { Text("彻底删除这 ${selected.size} 封？") },
            text = { Text("会同时从服务器删除原件，删掉后不可恢复。") },
            confirmButton = {
                TextButton(onClick = { askForever = false; doDelete(true) }) { Text("彻底删除", color = Danger) }
            },
            dismissButton = { TextButton(onClick = { askForever = false }) { Text("取消") } }
        )
    }
}
