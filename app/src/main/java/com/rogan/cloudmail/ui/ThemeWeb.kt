package com.rogan.cloudmail.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// 浏览器页面配色：直接沿用缘由自己的「墨夜 · 信笺灯」令牌，
// 不再搬文件管家的浅蓝白，避免从邮件列表点链接后整屏突然变白、像换了个 APP。
val BrandBlue = Amber                // 主色（链接/按钮）
val BrandBlueDeep = AmberDeep
val BgDeep = Ink                     // 页面底
val SurfaceDark = InkRaised          // 卡片/顶栏
val SurfaceDark2 = InkHigh           // 输入框/进度轨道
val TextDim = CreamDim
val GoodGreen = Sage
val WarnAmber = Color(0xFFD9A441)
val DangerRed = Danger
val TextMain = Cream
val BorderSoft = InkLine

private val scheme = darkColorScheme(
    primary = Amber,
    onPrimary = Color(0xFF23150A),
    primaryContainer = Color(0xFF3A2A1B),
    onPrimaryContainer = Color(0xFFFFD9B0),
    secondary = Sage,
    onSecondary = Color(0xFF0E1F1A),
    secondaryContainer = Color(0xFF1E2C27),
    onSecondaryContainer = Color(0xFFCDE3D8),
    tertiary = Color(0xFF9BB0CE),
    onTertiary = Color(0xFF0F1826),
    background = Ink,
    onBackground = Cream,
    surface = InkRaised,
    onSurface = Cream,
    surfaceVariant = InkHigh,
    onSurfaceVariant = CreamDim,
    surfaceTint = Amber,
    inverseSurface = Cream,
    inverseOnSurface = Ink,
    error = Danger,
    onError = Color(0xFF2A0D07),
    errorContainer = Color(0xFF3A1A13),
    onErrorContainer = Color(0xFFFFD8CE),
    outline = InkLine,
    outlineVariant = Color(0xFF232834)
)

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(26.dp)
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, shapes = shapes, content = content)
}


/**
 * 让状态栏 / 导航栏跟着当前页面走：
 * 浅色页面用页面同色 + 深色图标，纯黑背景的图片、视频页用黑色 + 白色图标。
 * 离开这个页面自动恢复成浅色，不会把别的页面也刷黑。
 */
@Composable
fun SystemBars(dark: Boolean, barColor: Int = if (dark) 0xFF0F1116.toInt() else 0xFFF5F7FB.toInt()) {
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(dark, barColor) {
        val window = view.context.findActivity()?.window
        fun apply(d: Boolean) {
            if (window == null) return
            // 离开浏览器时回到缘由的墨色，而不是浅色：#F5F7FB 那条白底正是“上面白一条、下面全黑”的根源，
            // 去浏览器逛一圈再回来，状态栏就一直是白的，怎么改页面都割裂。
            val bar = if (d) barColor else 0xFF0F1116.toInt()
            try { window.statusBarColor = bar } catch (_: Throwable) {}
            try { window.navigationBarColor = bar } catch (_: Throwable) {}
            try {
                androidx.core.view.WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
            } catch (_: Throwable) {}
        }
        apply(dark)
        onDispose { apply(false) }
    }
}

private fun android.content.Context.findActivity(): android.app.Activity? {
    var c: android.content.Context = this
    while (c is android.content.ContextWrapper) {
        if (c is android.app.Activity) return c
        c = c.baseContext
    }
    return null
}
