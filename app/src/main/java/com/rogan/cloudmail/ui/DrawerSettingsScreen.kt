package com.rogan.cloudmail.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController

/**
 * 侧栏显示项：每一项一个开关，拨完立刻生效。
 *
 * 实现上不靠「重进页面」：DrawerPrefs.version 是全局状态，抽屉里 observe 它，
 * 这里一拨，已经挂在界面上的抽屉下一次组合就按新列表重排。
 */
@Composable
fun DrawerSettingsScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    // 读一次 version，拨开关时整屏也跟着刷（比如右上角「已隐藏 N 项」）
    val ver by DrawerPrefs.version
    var tick by remember { mutableStateOf(0) }

    Scaffold(
        containerColor = Ink,
        topBar = {
            YyTopBar(
                title = "侧栏显示项",
                subtitle = "拨一下立刻生效，不用重启 App",
                onBack = { nav.safeBack() }
            )
        }
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
        ) {
            item {
                Text(
                    "常驻项不给关：账号区、「全部邮件」「已发送」「设置」「添加邮箱账号」。"
                        + "关掉「全部邮件」或「设置」等于把软件入口藏起来了，那样只会更像出问题。",
                    fontSize = 11.5.sp, color = CreamDim, lineHeight = 17.sp,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp)
                )
            }
            item {
                YyCard(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Row(
                        Modifier.fillMaxWidth()
                            .clickableRow { DrawerPrefs.resetAll(); tick++ }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Check, null, Modifier.size(18.dp), tint = Amber)
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text("全部显示", fontSize = 14.sp, color = Cream, fontWeight = FontWeight.Medium)
                            Text("把所有项恢复成显示", fontSize = 11.sp, color = CreamDim)
                        }
                    }
                }
            }
            items(DrawerPrefs.toggleable, key = { it.key }) { item ->
                val on = remember(ver, tick) { DrawerPrefs.isVisible(item.key) }
                YyCard(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Row(
                        Modifier.fillMaxWidth()
                            .clickableRow { DrawerPrefs.setVisible(item.key, !on); tick++ }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(item.label, fontSize = 14.sp, color = Cream, fontWeight = FontWeight.Medium)
                            if (item.desc.isNotBlank()) {
                                Text(item.desc, fontSize = 11.sp, color = CreamDim,
                                    modifier = Modifier.padding(top = 2.dp))
                            }
                        }
                        Switch(
                            checked = on,
                            onCheckedChange = { DrawerPrefs.setVisible(item.key, it); tick++ },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Amber, checkedTrackColor = AmberWash
                            )
                        )
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

/** 行内点按：统一圆角命中区，和 YyNavRow 一个手感 */
private fun Modifier.clickableRow(onClick: () -> Unit): Modifier =
    this.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick)
