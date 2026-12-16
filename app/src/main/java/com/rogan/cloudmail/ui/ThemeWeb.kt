package com.rogan.cloudmail.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// 浅色主题配色（默认）
val BrandBlue = Color(0xFF2563EB)
val BrandBlueDeep = Color(0xFF1D4ED8)
val BgDeep = Color(0xFFF5F7FB)          // 页面底色（浅灰蓝）
val SurfaceDark = Color(0xFFFFFFFF)     // 卡片/列表底色（白）
val SurfaceDark2 = Color(0xFFEDF1F8)    // 输入框/进度轨道
val TextDim = Color(0xFF6B778C)
val GoodGreen = Color(0xFF0E9F6E)
val WarnAmber = Color(0xFFD97706)
val DangerRed = Color(0xFFDC2626)
val TextMain = Color(0xFF101828)
val BorderSoft = Color(0xFFE4E9F2)

private val scheme = lightColorScheme(
    primary = BrandBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE8FF),
    onPrimaryContainer = BrandBlueDeep,
    secondary = Color(0xFF0E9F6E),
    onSecondary = Color.White,
    background = BgDeep,
    onBackground = TextMain,
    surface = SurfaceDark,
    onSurface = TextMain,
    surfaceVariant = SurfaceDark2,
    onSurfaceVariant = TextDim,
    outline = BorderSoft,
    error = DangerRed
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
fun SystemBars(dark: Boolean) {
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(dark) {
        val window = view.context.findActivity()?.window
        fun apply(d: Boolean) {
            if (window == null) return
            val bar = if (d) 0xFF000000.toInt() else 0xFFF5F7FB.toInt()
            try { window.statusBarColor = bar } catch (_: Throwable) {}
            try { window.navigationBarColor = bar } catch (_: Throwable) {}
            try {
                androidx.core.view.WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !d
                    isAppearanceLightNavigationBars = !d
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
