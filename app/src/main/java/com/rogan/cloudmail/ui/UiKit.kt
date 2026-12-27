package com.rogan.cloudmail.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/* ============================================================
   缘由 · 通用组件
   整套界面的按钮、顶栏、卡片、标签、空状态、输入框都走这里，
   保证每一处细节同一套圆角、同一套留白、同一套光。
   ============================================================ */

/** 圆形图标按钮：40dp 触感区，透明底，选中/激活时琥珀淡底 */
@Composable
fun YyIconBtn(
    icon: ImageVector,
    desc: String,
    tint: Color = Cream,
    active: Boolean = false,
    size: Int = 40,
    onClick: () -> Unit
) {
    Box(
        Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(if (active) AmberWash else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, desc, Modifier.size((size - 19).coerceAtLeast(16).dp), tint = if (active) Amber else tint)
    }
}

/** 页面顶栏：返回 + 标题(+副标题) + 右侧动作；无阴影无分割线，靠留白分层 */
@Composable
fun YyTopBar(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    leading: @Composable (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(
                start = if (onBack != null || leading != null) 6.dp else 20.dp,
                end = 8.dp, top = 6.dp, bottom = 6.dp
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leading != null) leading()
        else if (onBack != null) YyIconBtn(Icons.Rounded.ArrowBack, "返回", onClick = onBack)
        Column(
            Modifier
                .weight(1f)
                .padding(start = if (onBack != null || leading != null) 2.dp else 0.dp)
        ) {
            Text(
                title, fontSize = 21.sp, fontWeight = FontWeight.SemiBold, color = Cream,
                letterSpacing = 0.2.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) Text(
                subtitle, fontSize = 11.sp, color = CreamDim,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

/** 卡片：浮起面 + 极细描边，全站用卡片代替分割线 */
@Composable
fun YyCard(
    modifier: Modifier = Modifier,
    color: Color = InkRaised,
    border: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = color,
        border = if (border) BorderStroke(1.dp, InkLine) else null
    ) { Column(content = content) }
}

/** 侧边栏/设置里的行进项：圆角命中区，选中时琥珀淡底 */
@Composable
fun YyNavRow(
    icon: ImageVector,
    title: String,
    selected: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 1.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) AmberWash else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(19.dp), tint = if (selected) Amber else CreamDim)
        Text(
            title, Modifier.weight(1f).padding(start = 12.dp), fontSize = 14.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) Amber else Cream, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        trailing?.invoke()
    }
}

/** 主按钮：琥珀渐变胶囊；次按钮：细描边幽灵 */
@Composable
fun YyButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    icon: ImageVector? = null,
    enabled: Boolean = true
) {
    if (primary) {
        Row(
            modifier
                .height(46.dp)
                .clip(CircleShape)
                .background(
                    if (enabled) Brush.horizontalGradient(listOf(Amber, AmberDeep))
                    else Brush.horizontalGradient(listOf(InkHigh, InkHigh))
                )
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                Icon(icon, null, Modifier.size(18.dp), tint = Color(0xFF23150A))
                Spacer(Modifier.width(7.dp))
            }
            Text(text, color = Color(0xFF23150A), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
    } else {
        Row(
            modifier
                .height(46.dp)
                .clip(CircleShape)
                .border(1.dp, InkLine, CircleShape)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                Icon(icon, null, Modifier.size(17.dp), tint = if (enabled) Cream else CreamDim)
                Spacer(Modifier.width(7.dp))
            }
            Text(text, color = if (enabled) Cream else CreamDim, fontSize = 14.sp)
        }
    }
}

/** 小标签：广告/退信/草稿/定时/附件等 */
@Composable
fun YyTag(
    text: String,
    fg: Color = Amber,
    bg: Color = AmberWash,
    modifier: Modifier = Modifier
) {
    Text(
        text, fontSize = 10.sp, color = fg, fontWeight = FontWeight.Medium,
        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

/** 空状态：图标圆底 + 标题 + 说明 + 可选动作 */
@Composable
fun YyEmpty(
    icon: ImageVector,
    title: String,
    desc: String? = null,
    action: (@Composable () -> Unit)? = null
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.size(64.dp).clip(CircleShape).background(InkRaised),
            contentAlignment = Alignment.Center
        ) { Icon(icon, null, Modifier.size(26.dp), tint = CreamDim) }
        Spacer(Modifier.height(14.dp))
        Text(title, fontSize = 14.sp, color = Cream, fontWeight = FontWeight.Medium)
        if (!desc.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(desc, fontSize = 12.sp, color = CreamDim, textAlign = TextAlign.Center, lineHeight = 18.sp)
        }
        if (action != null) {
            Spacer(Modifier.height(18.dp))
            action()
        }
    }
}

/** 输入框：填充式圆角，无下划线，聚焦时琥珀描边 */
@Composable
fun YyTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = "",
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    leading: ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null,
    enabled: Boolean = true
) {
    TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        placeholder = { Text(placeholder, fontSize = 14.sp, color = CreamDim) },
        singleLine = singleLine,
        enabled = enabled,
        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 15.sp, color = Cream),
        shape = RoundedCornerShape(14.dp),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
        leadingIcon = leading?.let { { Icon(it, null, Modifier.size(18.dp), tint = CreamDim) } },
        trailingIcon = trailing,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = InkHigh,
            unfocusedContainerColor = InkRaised,
            disabledContainerColor = InkSurface,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
            cursorColor = Amber,
            focusedTextColor = Cream,
            unfocusedTextColor = Cream,
            focusedPlaceholderColor = CreamDim,
            unfocusedPlaceholderColor = CreamDim
        )
    )
}

/** 搜索框：矮胶囊、内嵌放大镜，输入即搜（40dp，比原来 TextField 的 56dp 矮一档，方角也更统一） */
@Composable
fun YySearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = "搜索邮件、联系人",
    modifier: Modifier = Modifier
) {
    Row(
        modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(CircleShape)
            .background(InkRaised)
            .border(1.dp, InkLine, CircleShape)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Rounded.Search, null, Modifier.size(16.dp), tint = CreamDim)
        Spacer(Modifier.width(8.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
            singleLine = true,
            textStyle = TextStyle(fontSize = 13.sp, color = Cream),
            cursorBrush = SolidColor(Amber),
            decorationBox = { inner ->
                if (value.isEmpty()) Text(placeholder, fontSize = 13.sp, color = CreamDim)
                inner()
            }
        )
        if (value.isNotEmpty()) {
            Icon(
                Icons.Rounded.Search, "清空", Modifier.size(14.dp).clickable { onValueChange("") },
                tint = CreamDim
            )
        }
    }
}

/** 主悬浮按钮：琥珀渐变胶囊 + 写邮件图标 */
@Composable
fun YyFab(text: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        Modifier
            .height(52.dp)
            .clip(CircleShape)
            .background(Brush.horizontalGradient(listOf(Amber, AmberDeep)))
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(19.dp), tint = Color(0xFF23150A))
        Spacer(Modifier.width(8.dp))
        Text(text, color = Color(0xFF23150A), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * 多选状态条：底部浮起的深色胶囊。
 * 结构改成两行——上面「已选 N 项」，下面动作自动换行(FlowRow)。
 * 原来单行硬排，动作一多就被挤出屏幕右侧，"删除/取消"整片看不见，只剩一个"全选"。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun YySelectionBar(
    count: Int,
    info: String = "已选 $count 项",
    actions: @Composable FlowRowScope.() -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
        shape = RoundedCornerShape(20.dp),
        color = InkHigh,
        border = BorderStroke(1.dp, InkLine),
        shadowElevation = 12.dp
    ) {
        Column(Modifier.padding(start = 16.dp, end = 10.dp, top = 9.dp, bottom = 8.dp)) {
            Text(info, fontSize = 12.5.sp, color = CreamDim, fontWeight = FontWeight.Medium)
            FlowRow(
                Modifier.fillMaxWidth().padding(top = 2.dp),
                horizontalArrangement = Arrangement.End
            ) { actions() }
        }
    }
}

/** 选区里的文字动作 */
@Composable
fun YyTextAction(text: String, color: Color = Amber, onClick: () -> Unit) {
    Text(
        text, fontSize = 13.sp, color = color, fontWeight = FontWeight.Medium, maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp)
    )
}

/** 分区小标题：左侧细竖光条 + 文案 */
@Composable
fun YySectionLabel(text: String, trailing: (@Composable () -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 14.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(width = 3.dp, height = 12.dp).clip(CircleShape).background(Amber))
        Text(
            text, Modifier.weight(1f).padding(start = 8.dp), fontSize = 11.sp,
            color = CreamDim, fontWeight = FontWeight.Medium, letterSpacing = 0.6.sp
        )
        trailing?.invoke()
    }
}
