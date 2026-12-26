package com.rogan.cloudmail.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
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
import com.rogan.cloudmail.data.Contact
import kotlinx.coroutines.launch

/* ============ 联系人列表(按最后来信时间优先排序) ============ */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactsScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val db = AppDatabase.get(ctx)
    var contacts by remember { mutableStateOf<List<Contact>>(emptyList()) }
    var sortMode by remember { mutableStateOf(0) } // 0=最近来信优先 1=按字母 2=添加时间
    var importantFirst by remember { mutableStateOf(true) }
    var pendingDelete by remember { mutableStateOf<Contact?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(sortMode, importantFirst) {
        contacts = db.contacts().all()
    }
    val sorted = remember(contacts, sortMode, importantFirst) {
        val list = contacts.toMutableList()
        when (sortMode) {
            0 -> list.sortWith(compareByDescending<Contact> { it.lastReceivedAt }.thenByDescending { it.createdAt })
            1 -> {
                // 按字母排序：字母开头在前(按字母顺序)；非字母(数字等)排在后面，数字按数值大小排
                fun sortKey(c: Contact): Pair<Int, String> {
                    val name = (c.remark.ifBlank { c.email }).trim()
                    val first = name.firstOrNull() ?: 'z'
                    return if (first.isLetter()) 0 to name.uppercase()
                    else 1 to name  // 数字/符号备注统一排在字母之后
                }
                list.sortWith(compareBy({ sortKey(it).first }, { sortKey(it).second }))
                // 纯数字备注按数值排序(避免 100 排在 20 前面)
                val digitGroup = list.filter { (it.remark.ifBlank { it.email }).trim().isNotEmpty() &&
                        (it.remark.ifBlank { it.email }).trim().first().isDigit() }
                        .sortedBy { (it.remark.ifBlank { it.email }).trim().takeWhile { ch -> ch.isDigit() }.toLongOrNull() ?: Long.MAX_VALUE }
                if (digitGroup.size > 1) {
                    val others = list.filterNot { (it.remark.ifBlank { it.email }).trim().firstOrNull()?.isDigit() == true }
                    val digitNames = digitGroup.map { it.id }.toSet()
                    val digitsInOrder = digitGroup.filter { it.id in digitNames }
                    list.clear(); list.addAll(others + digitsInOrder)
                }
            }
            // 按添加时间：最早添加的在最上面，后面依次往下(第一次加的排第一，符合直觉)，
            // 重要联系人优先仍然生效
            2 -> list.sortBy { it.createdAt }
        }
        if (importantFirst) {
            val imp = list.filter { it.isImportant }
            val rest = list.filterNot { it.isImportant }
            imp + rest
        } else list
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("联系人(${sorted.size})", fontSize = 18.sp) },
                navigationIcon = { IconButton(onClick = { nav.safeBack() }) { Icon(Icons.Default.ArrowBack, "返回") } },
                actions = {
                    // 排序方式切换
                    var expanded by remember { mutableStateOf(false) }
                    IconButton(onClick = { expanded = true }) { Icon(Icons.Default.Sort, "排序") }
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        DropdownMenuItem(text = { Text("最近来信优先") }, onClick = { sortMode = 0; expanded = false })
                        DropdownMenuItem(text = { Text("按字母排序") }, onClick = { sortMode = 1; expanded = false })
                        DropdownMenuItem(text = { Text("按添加时间") }, onClick = { sortMode = 2; expanded = false })
                        HorizontalDivider()
                        // 重要联系人置顶以前写死在代码里（永远 true），没有开关，等于摆设
                        DropdownMenuItem(
                            text = { Text(if (importantFirst) "重要联系人置顶：已开启" else "重要联系人置顶：已关闭") },
                            onClick = { importantFirst = !importantFirst; expanded = false }
                        )
                    }
                }
            )
        },
        containerColor = Ink,
        floatingActionButton = {
            YyFab("添加联系人", Icons.Default.PersonAdd) { nav.navigate("contactEdit/-1") }
        }
    ) { pad ->
        // 切换排序方式后强制回到列表绝对顶部
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        androidx.compose.runtime.LaunchedEffect(sortMode, importantFirst) { listState.scrollToItem(0) }
        // 空状态：没有联系人时明确告诉用户，而不是白屏；添加/删除联系人后自动出现/消失
        if (sorted.isEmpty()) {
            Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) {
                YyEmpty(
                    Icons.Default.People, "还没有联系人",
                    "点右下角手动添加。收到的来信不会再自动出现在这里"
                )
            }
        } else LazyColumn(
            state = listState,
            modifier = Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(top = 4.dp, bottom = 110.dp)
        ) {
            items(sorted, key = { it.id }) { c ->
                YyCard(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)
                        .clickable { nav.navigate("contactEdit/${c.id}") }
                ) {
                    Row(
                        Modifier.padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SenderAvatar(c.remark.ifBlank { c.email }, c.email, 40.dp)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    c.remark.ifBlank { c.email }, fontSize = 14.sp, color = Cream,
                                    fontWeight = FontWeight.Medium, maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (c.isImportant) {
                                    Spacer(Modifier.width(6.dp))
                                    YyTag("重要", fg = Color(0xFFFFB4A4), bg = Color(0x26E07761))
                                }
                            }
                            Text(
                                c.email, fontSize = 11.5.sp, color = CreamDim, maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                            val extra = listOfNotNull(
                                c.phone.takeIf { it.isNotBlank() },
                                c.org.takeIf { it.isNotBlank() },
                                c.lastReceivedAt.takeIf { it > 0 }?.let { "最后来信 ${fmtTime(it)}" }
                            ).joinToString(" · ")
                            if (extra.isNotBlank()) Text(
                                extra, fontSize = 10.5.sp, color = CreamDim,
                                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }
                        // 往来邮件：一条入口看这个地址跟我的全部往来（我发的 + TA 发的），
                        // 不用先写邮件再翻收件箱找历史（BUG-66）
                        YyIconBtn(Icons.Default.History, "往来邮件", tint = CreamDim, size = 36,
                            onClick = { nav.navigate("conv/" + android.net.Uri.encode(c.email)) })
                        YyIconBtn(Icons.Default.Edit, "写邮件", tint = Amber, size = 36,
                            onClick = { nav.navigate("composeTo/${c.email}") })
                        YyIconBtn(Icons.Default.Delete, "删除", tint = CreamDim, size = 36,
                            onClick = { pendingDelete = c })
                    }
                }
            }
        }
        // 删除确认：误触一次就是永久删除联系人
        pendingDelete?.let { c ->
            AlertDialog(onDismissRequest = { pendingDelete = null },
                title = { Text("删除联系人") },
                text = { Text("确定删除「${c.remark.ifBlank { c.email }}」吗？备注等信息将不可恢复。") },
                confirmButton = {
                    TextButton(onClick = {
                        val target = c
                        pendingDelete = null
                        scope.launch { db.contacts().delete(target.id); contacts = db.contacts().all() }
                    }) { Text("删除") }
                },
                dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("取消") } })
        }
    }
}

/* ============ 联系人编辑/新建 ============ */

/** 「从邮件里加联系人」只是打开编辑页预填，**不**提前写库：点保存才真正出现在联系人列表。
 *  以前先 insert 再跳转，等于编辑页形同虚设，点一下「加联系人」就多出一条（还可能是误触）。 */
object ContactDraft {
    var email: String? = null
    var name: String? = null
    fun clear() { email = null; name = null }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactEditScreen(nav: NavHostController, id: Long) {
    val ctx = LocalContext.current
    val db = AppDatabase.get(ctx)
    val scope = rememberCoroutineScope()
    var email by remember { mutableStateOf("") }
    var remark by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var org by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var important by remember { mutableStateOf(false) }
    var isNew by remember { mutableStateOf(id <= 0) }
    var toast by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(id) {
        if (id > 0) db.contacts().byId(id)?.let { c ->
            email = c.email; remark = c.remark; phone = c.phone; org = c.org
            note = c.note; important = c.isImportant
        } else {
            // 从邮件正文点「加联系人」进来：预填姓名/邮箱，保存前不进库
            ContactDraft.email?.let { email = it }
            ContactDraft.name?.let { if (remark.isBlank()) remark = it }
            ContactDraft.clear()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (isNew) "添加联系人" else "编辑联系人", fontSize = 18.sp) },
                navigationIcon = { IconButton(onClick = { nav.safeBack() }) { Icon(Icons.Default.ArrowBack, "返回") } },
                actions = {
                    TextButton(onClick = {
                        if (!emailRegex.matches(email.trim())) { toast = "请输入正确的邮箱地址"; return@TextButton }
                        scope.launch {
                            // 同一邮箱只能有一条：重复插入会让 byEmail LIMIT 1 取到哪条变得不确定
                            val dup = db.contacts().byEmail(email.trim())
                            // 新建、以及「编辑时把邮箱改成了另一个已有联系人」都要拦住
                            if (dup != null && dup.id != id) {
                                toast = "这个邮箱已经在联系人里了"
                                return@launch
                            }
                            val old = if (id > 0) db.contacts().byId(id) else null
                            val c = Contact(
                                id = if (id > 0) id else 0,
                                email = email.trim(), remark = remark.trim(), phone = phone.trim(),
                                org = org.trim(), note = note.trim(), isImportant = important,
                                lastReceivedAt = old?.lastReceivedAt ?: 0,
                                createdAt = old?.createdAt ?: System.currentTimeMillis())
                            // 编辑已有联系人必须 update：用 insert(REPLACE) 会把 id 覆盖后再插入，
                            // 主键虽同，但 REPLACE 是「删了再建」，语义上更容易丢字段
                            if (id > 0) db.contacts().update(c) else db.contacts().insert(c)
                            nav.safeBack()
                        }
                    }) { Text("保存") }
                }
            )
        }
    ) { pad ->
        Column(Modifier.padding(pad).padding(16.dp)) {
            Labeled("邮箱地址(必填)", email) { email = it }
            Labeled("备注名(显示优先)", remark) { remark = it }
            Labeled("电话", phone) { phone = it }
            Labeled("单位", org) { org = it }
            Labeled("备注信息", note) { note = it }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = important, onCheckedChange = { important = it })
                Text("设为重要联系人(来信时明确提示)", fontSize = 14.sp)
            }
            if (!isNew) {
                var confirmDel by remember { mutableStateOf(false) }
                TextButton(onClick = { confirmDel = true }) { Text("删除此联系人", color = Amber) }
                if (confirmDel) {
                    AlertDialog(onDismissRequest = { confirmDel = false },
                        title = { Text("删除联系人") },
                        text = { Text("将删除这个联系人的备注信息，不可恢复。确定吗？") },
                        confirmButton = {
                            TextButton(onClick = {
                                confirmDel = false
                                scope.launch {
                                    db.contacts().delete(id)
                                    nav.safeBack()
                                }
                            }) { Text("删除") }
                        },
                        dismissButton = { TextButton(onClick = { confirmDel = false }) { Text("取消") } })
                }
            }
            toast?.let { Text(it, color = Amber, fontSize = 13.sp) }
            Spacer(Modifier.height(20.dp))
            Text("重要联系人来信时，通知会明确标注为重要联系人。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun Labeled(label: String, value: String, onChange: (String) -> Unit) {
    Column {
        Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextField(value = value, onValueChange = onChange,
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            singleLine = true)
    }
}
