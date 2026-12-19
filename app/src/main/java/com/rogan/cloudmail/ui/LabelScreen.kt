package com.rogan.cloudmail.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Label
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.rogan.cloudmail.data.AppDatabase
import com.rogan.cloudmail.data.Label
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** 标签管理页：新建标签(数量无上限)、查看每个标签下有多少封邮件、
 *  长按进入多选勾选删除(支持全选)；删除标签后其下邮件自动解除关联(邮件本身不删) */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LabelsScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val db = AppDatabase.get(ctx)
    val scope = rememberCoroutineScope()
    var labels by remember { mutableStateOf<List<Label>>(emptyList()) }
    var counts by remember { mutableStateOf<Map<Long, Int>>(emptyMap()) }
    var newName by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<com.rogan.cloudmail.data.Label?>(null) }
    var renameText by remember { mutableStateOf("") }
    // 多选删除模式：长按某一行进入并默认勾选该行；全部取消勾选自动退出
    var selectionMode by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<Long>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    var toast by remember { mutableStateOf<String?>(null) }

    val snackbar = remember { androidx.compose.material3.SnackbarHostState() }
    LaunchedEffect(toast) { toast?.let { snackbar.showSnackbar(it); toast = null } }

    fun load() {
        scope.launch {
            val (ls, cs) = kotlinx.coroutines.withContext(Dispatchers.IO) {
                val l = db.labels().all()
                val c = mutableMapOf<Long, Int>()
                for (x in l) c[x.id] = db.mailLabels().countForLabel(x.id)
                l to c.toMap()
            }
            labels = ls; counts = cs
        }
    }
    LaunchedEffect(Unit) { load() }

    fun exitSelection() { selectionMode = false; selected = emptySet() }
    fun toggleSelect(id: Long, add: Boolean) {
        val s = if (add) selected + id else selected - id
        selected = s
        if (!add && s.isEmpty()) selectionMode = false
    }
    // 系统返回：多选模式下先退出多选，再退出页面
    androidx.activity.compose.BackHandler(enabled = selectionMode) { exitSelection() }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            YyTopBar(
                title = "标签管理",
                subtitle = "把信件归类，找起来更快",
                onBack = { nav.safeBack() },
                actions = {
                    if (selectionMode) {
                        YyTextAction("全选") { selected = labels.map { it.id }.toSet() }
                        YyTextAction("删除(${selected.size})", Danger) { if (selected.isNotEmpty()) confirmDelete = true }
                        YyTextAction("取消", CreamDim) { exitSelection() }
                    }
                }
            )
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            // 新建标签
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextField(value = newName, onValueChange = { newName = it },
                    placeholder = { Text("输入标签名，如：工作") },
                    modifier = Modifier.weight(1f), singleLine = true,
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent))
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    val n = newName.trim()
                    if (n.isEmpty()) { toast = "请先输入标签名"; return@Button }
                    scope.launch(Dispatchers.IO) {
                        // 同名标签不重复创建
                        if (db.labels().all().any { it.name == n }) {
                            kotlinx.coroutines.withContext(Dispatchers.Main) { toast = "已有同名标签「$n」"; newName = "" }
                            return@launch
                        }
                        db.labels().insert(Label(name = n, createdAt = System.currentTimeMillis()))
                        kotlinx.coroutines.withContext(Dispatchers.Main) { newName = ""; toast = "已创建标签「$n」"; load() }
                    }
                }) { Text("新建") }
            }
            if (!selectionMode) Text("长按标签可进入勾选删除；删除标签不会删除里面的邮件，只会解除关联。",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 14.dp))
            if (selectionMode) {
                Row(Modifier.fillMaxWidth().background(InkHigh).padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("已选 ${selected.size} 个标签", color = Cream, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { if (selected.isNotEmpty()) confirmDelete = true }) { Text("删除所选", color = Cream, fontSize = 12.sp) }
                }
            }
            if (labels.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("还没有标签，在上方输入名字点「新建」即可创建", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                }
                return@Column
            }
            LazyColumn {
                items(labels, key = { it.id }) { lb ->
                    val isSel = lb.id in selected
                    Row(
                        Modifier.fillMaxWidth()
                            .background(if (isSel) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                            .combinedClickable(
                                onClick = {
                                    if (selectionMode) toggleSelect(lb.id, !isSel)
                                    else {
                                        // 点标签直接打开该标签的邮件列表(回到主页并切换文件夹)
                                        FolderBridge.pendingFolder = "label:${lb.id}"
                                        // 主页一定在返回栈里(标签管理是从主页进来的)；万一不在就直接导航回主页
                                        if (nav.previousBackStackEntry != null) nav.safeBack() else nav.navigate("home") { popUpTo("home") { inclusive = true } }
                                    }
                                },
                                onLongClick = { selectionMode = true; selected = selected + lb.id }
                            )
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (selectionMode) Checkbox(checked = isSel, onCheckedChange = { toggleSelect(lb.id, it) })
                        Icon(Icons.Default.Label, null, tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(lb.name, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                            Text("${counts[lb.id] ?: 0} 封邮件 · 点击查看", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (!selectionMode) {
                            // 重命名入口：rename SQL 早就写好了却从来没接线，标签建错名字只能删了重建(会丢关联)
                            TextButton(onClick = { renameTarget = lb; renameText = lb.name }) { Text("改名", fontSize = 12.sp, color = Amber) }
                            // 删除单个标签：确认后删除(邮件保留，仅解除关联)
                            // 点标签行本身即可打开该标签的邮件列表(不用再放一个「打开」按钮)
                            TextButton(onClick = { selected = setOf(lb.id); confirmDelete = true }) { Text("删除", fontSize = 12.sp, color = Danger) }
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
        renameTarget?.let { lb ->
            AlertDialog(onDismissRequest = { renameTarget = null },
                title = { Text("标签改名") },
                text = {
                    TextField(value = renameText, onValueChange = { renameText = it }, singleLine = true,
                        placeholder = { Text("新的标签名") })
                },
                confirmButton = {
                    TextButton(onClick = {
                        val nn = renameText.trim()
                        val old = lb
                        if (nn.isEmpty()) { toast = "标签名不能为空"; return@TextButton }
                        scope.launch(Dispatchers.IO) {
                            if (db.labels().all().any { it.id != old.id && it.name == nn }) {
                                kotlinx.coroutines.withContext(Dispatchers.Main) { toast = "已有同名标签「$nn」" }
                                return@launch
                            }
                            db.labels().rename(old.id, nn)
                            kotlinx.coroutines.withContext(Dispatchers.Main) {
                                renameTarget = null; toast = "已改名为「$nn」"; load()
                            }
                        }
                    }) { Text("保存") }
                },
                dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("取消") } })
        }
        if (confirmDelete) {
            AlertDialog(onDismissRequest = { confirmDelete = false; exitSelection() },
                title = { Text("删除标签") },
                text = { Text("确定删除选中的 ${selected.size} 个标签吗？\n标签里的邮件不会被删除，只是移出该标签。") },
                confirmButton = {
                    TextButton(onClick = {
                        confirmDelete = false
                        scope.launch(Dispatchers.IO) {
                            selected.forEach { id ->
                                db.mailLabels().deleteByLabel(id)
                                db.labels().delete(id)
                            }
                            val n = selected.size
                            kotlinx.coroutines.withContext(Dispatchers.Main) { exitSelection(); toast = "已删除 $n 个标签"; load() }
                        }
                    }) { Text("删除", color = Danger) }
                },
                dismissButton = { TextButton(onClick = { confirmDelete = false; exitSelection() }) { Text("取消") } })
        }
    }
}
