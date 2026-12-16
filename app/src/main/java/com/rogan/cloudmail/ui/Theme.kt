package com.rogan.cloudmail.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/* ============================================================
   缘由 · 设计令牌
   「墨夜 + 信笺灯」：近黑的墨底、暖琥珀的光、米白的字。
   圆角卡片代替分割线；所有页面共用这一套令牌，不再各自写死颜色。
   ============================================================ */

val Ink = Color(0xFF0F1116)          // 页面底(墨)
val InkSurface = Color(0xFF161922)   // 次级面
val InkRaised = Color(0xFF1D212B)    // 卡片面
val InkHigh = Color(0xFF262B37)      // 更高一层(输入/选中)
val InkLine = Color(0xFF2B303C)      // 细描边
val Amber = Color(0xFFE9A76D)        // 主色(信笺灯)
val AmberDeep = Color(0xFFC9824A)    // 主色深
val AmberWash = Color(0x26E9A76D)    // 主色淡底
val Cream = Color(0xFFF3EEE5)        // 主文字(米白)
val CreamDim = Color(0xFFA3A2AE)     // 次要文字
val Sage = Color(0xFF8FB3A3)         // 辅助色(青)
val Danger = Color(0xFFE07761)       // 危险/退信

// 兼容旧代码里对 Blue 的引用
val Blue = Amber
val BlueDark = AmberDeep

private val YyColors = darkColorScheme(
    primary = Amber,
    onPrimary = Color(0xFF23150A),
    primaryContainer = Color(0xFF3A2A1B),
    onPrimaryContainer = Color(0xFFFFD9B0),
    inversePrimary = AmberDeep,
    secondary = Sage,
    onSecondary = Color(0xFF0E1F1A),
    secondaryContainer = Color(0xFF1E2C27),
    onSecondaryContainer = Color(0xFFCDE3D8),
    tertiary = Color(0xFF9BB0CE),
    onTertiary = Color(0xFF0F1826),
    background = Ink,
    onBackground = Cream,
    surface = Ink,
    onSurface = Cream,
    surfaceVariant = InkRaised,
    onSurfaceVariant = CreamDim,
    surfaceTint = Amber,
    inverseSurface = Cream,
    inverseOnSurface = Ink,
    error = Danger,
    onError = Color(0xFF2A0D07),
    errorContainer = Color(0xFF3B1B14),
    onErrorContainer = Color(0xFFFFD5CB),
    outline = InkLine,
    outlineVariant = Color(0xFF22262F),
    scrim = Color(0xCC000000)
)

private val YyType = Typography(
    titleLarge = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.2.sp),
    titleMedium = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.1.sp),
    titleSmall = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.3.sp),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 10.sp, letterSpacing = 0.4.sp)
)

private val YyShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp)
)

@Composable
fun CloudMailTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = YyColors, typography = YyType, shapes = YyShapes, content = content)
}
