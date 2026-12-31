package com.rogan.cloudmail.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue

/**
 * 浏览器页面用到的全局状态。
 *
 * 原工程这里是整个文件管理器的大状态机；缘由只保留网页部分真正用到的三个：
 * 当前网址记忆、文件版本号（本地网页源码被改写后要重建）、数据变更通知。
 */
object AppState {
    /** 每个入口（网址/本地路径）上次停留的地址，返回时还能接着看 */
    val webLastUrl = mutableStateMapOf<String, String>()

    /** 文件内容版本号：+1 表示"有文件被改写"，打开着的预览要重新加载 */
    var fileVersion by mutableIntStateOf(0)
        private set

    fun markDataChanged() {
        fileVersion += 1
    }
}

/** 浏览器页面只用到「返回上一页」和「打开文本预览」这两件事，用最小导航壳子接进缘由的 NavHost */
class NavStack(
    private val onBack: () -> Unit,
    private val onOpenFile: (Screen) -> Unit = {},
    /** 把选中的网页文字带进写邮件页；由主界面接进真正的写邮件路由 */
    private val onCompose: (String) -> Unit = {}
) {
    fun compose(body: String) = onCompose(body)

    val stack = mutableListOf<Any>(Screen.Home)

    fun push(s: Screen) {
        stack.add(s)
        onOpenFile(s)
    }

    fun pop() {
        if (stack.size > 1) {
            stack.removeAt(stack.size - 1)
            onBack()
        } else {
            onBack()
        }
    }
}

sealed class Screen {
    object Home : Screen()
    data class CodeView(val path: String) : Screen()
    data class TextView(val path: String, val readOnly: Boolean = false) : Screen()
}
