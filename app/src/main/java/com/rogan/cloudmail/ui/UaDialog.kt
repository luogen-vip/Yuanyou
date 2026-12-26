package com.rogan.cloudmail.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rogan.cloudmail.data.WebUa

/** 浏览器标识（UA）切换：换一个身份，网站给的页面就不一样 */
@Composable
fun UaSettingsDialog(onDismiss: () -> Unit, onChanged: (String) -> Unit) {
    var key by remember { mutableStateOf(WebUa.currentKey()) }
    var custom by remember { mutableStateOf(WebUa.custom()) }
    var tip by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("浏览器标识（UA）", fontSize = 16.sp, color = TextMain) },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
                Text(
                    "有些网站按 UA 给不同版本：打不开、排版乱、只给下载页的时候，换一个再刷一下就正常了。选完立即生效并重新加载当前页。",
                    fontSize = 11.5.sp, color = TextDim
                )
                Spacer(Modifier.height(8.dp))
                WebUa.PRESETS.forEach { item ->
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                key = item.key
                                WebUa.set(item.key)
                                onChanged(item.ua)
                            }
                            .padding(vertical = 6.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = key == item.key, onClick = {
                            key = item.key
                            WebUa.set(item.key)
                            onChanged(item.ua)
                        })
                        Column(Modifier.weight(1f)) {
                            Text(item.label, fontSize = 13.sp, color = TextMain)
                            Text(
                                item.ua, fontSize = 9.5.sp, color = TextDim,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
                Text("自定义 UA", fontSize = 12.sp, color = TextDim)
                Box(
                    Modifier.fillMaxWidth()
                        .background(SurfaceDark2, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 9.dp)
                ) {
                    if (custom.isEmpty()) {
                        Text("把要用的 UA 整串粘进来", fontSize = 12.sp, color = TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    BasicTextField(
                        value = custom,
                        onValueChange = { custom = it },
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 11.5.sp, color = TextMain),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = {
                        if (custom.trim().length < 10) {
                            tip = "UA 太短了，整串复制过来"
                        } else {
                            WebUa.setCustom(custom)
                            key = "custom"
                            // 回调必须与存储同源清洗：否则含换行的 UA 进了 WebView，
                            // 再透传给下载器会让请求头非法、所有下载失败（BUG-16）
                            onChanged(com.rogan.cloudmail.data.WebUa.clean(custom))
                            tip = "自定义 UA 已生效"
                        }
                    }) { Text("用这个 UA", fontSize = 12.5.sp, color = BrandBlue) }
                }
                tip?.let { Text(it, fontSize = 11.5.sp, color = BrandBlue) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("好了", color = BrandBlue) } }
    )
}
