package com.rogan.cloudmail.ui

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.rogan.cloudmail.data.BrowseHistory
import com.rogan.cloudmail.data.HistItem
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 浏览历史面板：点一条就回到那个页面，单条能删，也能一键全清 */
@Composable
fun HistoryPanelDialog(onDismiss: () -> Unit, onOpen: (String) -> Unit) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { BrowseHistory.ensureLoaded(ctx) }
    val items = BrowseHistory.list
    var confirmClear by remember { mutableStateOf(false) }
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.CHINA) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            color = SurfaceDark,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.8f)
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.History, null, tint = BrandBlue, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("浏览历史", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = TextMain)
                    Spacer(Modifier.weight(1f))
                    if (items.isNotEmpty()) {
                        TextButton(onClick = { confirmClear = true }) {
                            Text("全部清除", fontSize = 12.sp, color = DangerRed)
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, "关", tint = TextDim, modifier = Modifier.size(19.dp))
                    }
                }
                Text(
                    "打开过的网页都会记在这里，点一条直接回到那个页面",
                    fontSize = 11.sp, color = TextDim,
                    modifier = Modifier.padding(start = 16.dp, bottom = 6.dp)
                )
                if (items.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("还没有浏览记录", fontSize = 13.sp, color = TextDim)
                    }
                } else {
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(items, key = { it.url }) { h ->
                            HistRow(
                                h = h,
                                timeText = fmt.format(Date(h.time)),
                                onOpen = { onOpen(h.url) },
                                onDelete = { BrowseHistory.remove(ctx, h.url) }
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清除全部浏览记录？", fontSize = 15.sp, color = TextMain) },
            text = { Text("网页本身不会被删，只是不再记录。", fontSize = 13.sp, color = TextDim) },
            confirmButton = {
                TextButton(onClick = {
                    BrowseHistory.clear(ctx)
                    confirmClear = false
                }) { Text("清除", color = DangerRed) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("算了", color = TextDim) }
            }
        )
    }
}

@Composable
private fun HistRow(h: HistItem, timeText: String, onOpen: () -> Unit, onDelete: () -> Unit) {
    Surface(
        color = SurfaceDark2.copy(alpha = 0.6f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable { onOpen() }
            ) {
                Text(
                    h.title.ifBlank { h.url },
                    fontSize = 13.sp, color = TextMain,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    h.url, fontSize = 10.5.sp, color = TextDim,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Text(timeText, fontSize = 10.sp, color = TextDim)
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Filled.Delete, "删除", tint = DangerRed, modifier = Modifier.size(17.dp))
            }
        }
    }
}
