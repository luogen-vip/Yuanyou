package com.rogan.cloudmail.ui

import androidx.navigation.NavHostController

/**
 * 统一的「返回」入口。
 *
 * 为什么需要：详情页左上角箭头原来直接 nav.safeBack()。
 * 手快连点两下、三下，就会连弹两层——详情页弹掉之后又弹掉了主页，
 * 回退栈变空，NavHost 没有可显示的页面，整屏变黑；再按一下返回，活动被 finish，
 * APP 直接回到桌面（用户看到的就是「黑屏之后 APP 被销毁」）。
 *
 * 这里做两件事：
 *   1) 500ms 内的重复返回直接忽略（连点只认第一下）；
 *   2) 栈里只剩根页面时不弹（不会把自己弹成空白）。
 */
private var lastBackAt = 0L
private const val BACK_GAP_MS = 500L

fun NavHostController.safeBack(): Boolean {
    val now = System.currentTimeMillis()
    if (now - lastBackAt < BACK_GAP_MS) return false
    lastBackAt = now
    if (previousBackStackEntry == null) return false
    return runCatching { popBackStack() }.getOrDefault(false)
}

/** 程序内部主动回退（发信完成、登录完成等）：同样受连点保护，避免和用户手点撞车多弹一层 */
fun NavHostController.goBack(): Boolean = safeBack()

/** 只有当前还停留在这个页面时才回退：发信/保存成功后自动返回用它，避免用户早已手动退出时误弹上一层 */
fun NavHostController.backIfCurrent(entry: androidx.navigation.NavBackStackEntry?): Boolean =
    if (entry != null && currentBackStackEntry === entry) safeBack() else false
