package com.rogan.cloudmail.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rogan.cloudmail.data.SearchIntent

/**
 * 搜索框里认出「要上网」时出现的一条：告诉你会用哪个引擎、搜什么。
 * 点一下才跳转（不会边打字边乱跳）；本地也有同名文件时，同一行会说明本地有几个结果。
 */
@Composable
fun SearchIntentBar(raw: String, localCount: Int, onOpen: (SearchIntent.Result) -> Unit) {
    val parsed = remember(raw) { try { SearchIntent.parse(raw) } catch (_: Throwable) { null } }
    val hit = parsed ?: return
    val title = when (hit) {
        is SearchIntent.Result.Url -> "打开网址：" + hit.shown
        is SearchIntent.Result.Search -> "用${hit.engine.label}搜索「${hit.keyword}」"
    }
    Surface(
        color = BrandBlue.copy(alpha = 0.10f),
        shape = RoundedCornerShape(14),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable { onOpen(hit) }
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Filled.Language, null, tint = BrandBlue, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 13.sp, color = TextMain, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (localCount > 0) {
                    Text(
                        "本地也匹配到 $localCount 个文件/文件夹，下面的列表就是；不想上网就直接点它们",
                        fontSize = 11.sp, color = TextDim, maxLines = 2
                    )
                }
            }
            Text("打开", fontSize = 12.sp, color = BrandBlue, fontWeight = FontWeight.Bold)
        }
    }
}

/** 默认搜索引擎设置：常用几个随手点，也能自己加地址（%s 代表关键词） */
@Composable
fun EngineSettingsDialog(onDismiss: () -> Unit) {
    val scrollState = rememberScrollState()
    var defaultKey by remember { mutableStateOf(SearchIntent.defaultEngineKey()) }
    var customs by remember { mutableStateOf(SearchIntent.customEngines()) }
    var hidden by remember { mutableStateOf(SearchIntent.hiddenKeys()) }
    var showAll by remember { mutableStateOf(false) }
    var addOpen by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newUrl by remember { mutableStateOf("") }
    var editIndex by remember { mutableStateOf(-1) }
    // 点了“添加自定义搜索”就自动滚到新出现的输入框，不用自己往下摸
    LaunchedEffect(addOpen, editIndex) {
        if (addOpen) {
            delay(120)
            try { scrollState.animateScrollTo(scrollState.maxValue) } catch (_: Throwable) {}
        }
    }
    var toast by remember { mutableStateOf<String?>(null) }

    fun persist() {
        // 默认引擎如果正好被隐藏/删除，回落第一个仍可见的引擎，避免下次搜索用到一个不存在的项
        if (defaultKey in hidden) {
            defaultKey = SearchIntent.quickPicks().firstOrNull { it.key !in hidden }?.key ?: "baidu"
        }
        SearchIntent.setDefaultEngine(defaultKey)
        SearchIntent.saveCustomEngines(customs)
        toast = "已保存"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("默认搜索", fontSize = 16.sp) },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(scrollState)) {
                Text("不带前缀的 s: / 搜索: / search: 就用这里的默认引擎。", fontSize = 12.sp, color = TextDim)
                Spacer(Modifier.height(8.dp))
                SearchIntent.quickPicks().filter { it.key !in hidden }.forEach { e ->
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { defaultKey = e.key }
                            .padding(vertical = 6.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = defaultKey == e.key, onClick = { defaultKey = e.key })
                        Text(e.label, fontSize = 13.5.sp, color = TextMain)
                        Spacer(Modifier.weight(1f))
                        Text("${e.key}:关键词", fontSize = 10.5.sp, color = TextDim, maxLines = 1)
                    }
                }

                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { showAll = !showAll }) {
                        Text(if (showAll) "收起更多引擎" else "更多引擎（可删）", fontSize = 12.5.sp, color = BrandBlue)
                    }
                    Spacer(Modifier.weight(1f))
                    if (hidden.isNotEmpty()) {
                        TextButton(onClick = {
                            hidden = emptySet()
                            SearchIntent.restoreAllEngines()
                            toast = "已恢复全部默认搜索引擎"
                        }) { Text("恢复默认", fontSize = 12.5.sp, color = GoodGreen) }
                    }
                }
                if (showAll) {
                    SearchIntent.builtin().forEach { e ->
                        val gone = e.key in hidden
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(
                                selected = defaultKey == e.key && !gone,
                                onClick = { if (!gone) defaultKey = e.key },
                                enabled = !gone
                            )
                            Text(
                                e.label + if (gone) "（已删除）" else "",
                                fontSize = 13.sp,
                                color = if (gone) TextDim else TextMain,
                                modifier = Modifier.weight(1f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            IconButton(onClick = {
                                hidden = if (gone) hidden - e.key else {
                                    if (defaultKey == e.key) defaultKey = "baidu"
                                    SearchIntent.hideEngine(e.key)
                                    hidden + e.key
                                }
                                if (gone) {
                                    // 恢复这一个：重写隐藏表
                                    val keep = (hidden - e.key).joinToString(",")
                                    com.rogan.cloudmail.data.Prefs.setUiString("search_hidden_engines", keep)
                                }
                            }) {
                                Icon(
                                    if (gone) Icons.Filled.Add else Icons.Filled.Delete,
                                    if (gone) "恢复" else "删除",
                                    tint = if (gone) GoodGreen else DangerRed,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))
                Text("我添加的搜索", fontSize = 12.sp, color = TextDim)
                if (customs.isEmpty()) {
                    Text("还没有，点下面添加（地址里用 %s 表示关键词位置）", fontSize = 11.5.sp, color = TextDim)
                }
                customs.forEachIndexed { i, e ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = defaultKey == e.key, onClick = { defaultKey = e.key })
                        Column(Modifier.weight(1f)) {
                            Text(e.label, fontSize = 13.sp, color = TextMain)
                            Text(e.template, fontSize = 10.5.sp, color = TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = {
                            editIndex = i; newName = e.label; newUrl = e.template; addOpen = true
                        }) { Icon(Icons.Filled.Edit, "编辑", tint = BrandBlue, modifier = Modifier.size(17.dp)) }
                        IconButton(onClick = {
                            customs = customs.toMutableList().also { it.removeAt(i) }
                            if (defaultKey == e.key) defaultKey = "baidu"
                        }) { Icon(Icons.Filled.Delete, "删除", tint = DangerRed, modifier = Modifier.size(17.dp)) }
                    }
                }

                TextButton(onClick = {
                    editIndex = -1; newName = ""; newUrl = "https://"; addOpen = true
                }) {
                    Icon(Icons.Filled.Add, null, tint = BrandBlue, modifier = Modifier.size(16.dp))
                    Text(" 添加自定义搜索", fontSize = 12.5.sp, color = BrandBlue)
                }

                if (addOpen) {
                    Spacer(Modifier.height(6.dp))
                    FieldBox("名字（例如：知乎、贴吧）", newName) { newName = it }
                    Spacer(Modifier.height(6.dp))
                    FieldBox("地址，用 %s 表示关键词（https://www.zhihu.com/search?q=%s）", newUrl) { newUrl = it }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { addOpen = false }) { Text("取消", fontSize = 12.5.sp) }
                        TextButton(onClick = {
                            val n = newName.trim()
                            var u = newUrl.trim()
                            if (n.isEmpty() || u.isEmpty()) {
                                toast = "名字和地址都要填"
                                return@TextButton
                            }
                            if (!u.startsWith("http", true)) u = "https://$u"
                            val e = SearchIntent.Engine("custom:" + n, n, u, listOf(n), custom = true)
                            customs = customs.toMutableList().also {
                                if (editIndex >= 0 && editIndex < it.size) it[editIndex] = e else it.add(e)
                            }
                            if (editIndex < 0) defaultKey = e.key
                            addOpen = false
                        }) { Text(if (editIndex >= 0) "保存修改" else "添加", fontSize = 12.5.sp, color = BrandBlue) }
                    }
                }
                toast?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, fontSize = 11.5.sp, color = BrandBlue)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { persist(); onDismiss() }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

@Composable
private fun FieldBox(hint: String, value: String, onChange: (String) -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(SurfaceDark2)
            .padding(horizontal = 10.dp, vertical = 9.dp)
    ) {
        if (value.isEmpty()) Text(hint, fontSize = 12.sp, color = TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = TextMain, fontSize = 12.5.sp),
            modifier = Modifier.fillMaxWidth()
        )
    }
}
