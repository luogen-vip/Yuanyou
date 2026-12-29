package com.rogan.cloudmail.ui

import androidx.compose.runtime.mutableIntStateOf
import com.rogan.cloudmail.data.Prefs

/**
 * 侧边栏项目的可见性。
 *
 * 常驻项（不可关）：账号区、「全部邮件」「已发送」、设置、添加邮箱账号。
 * 关了「全部邮件/已发送/设置」软件就没入口了，反而更像 bug，所以不给关。
 *
 * 用一份全局 version 计数：设置页里一拨开关，version++，已经挂在界面上的抽屉
 * 立刻按新配置重排（不需要清后台、不需要返回再进）。
 */
object DrawerPrefs {

    data class Item(val key: String, val label: String, val desc: String = "")

    /** 可开关的项目，顺序就是设置页里的展示顺序 */
    val toggleable = listOf(
        Item("contacts", "联系人", "邮件联系人（可按姓名备注）"),
        Item("search", "搜索", "搜索邮件 / 联系人"),
        Item("translate", "翻译", "任意文字翻译"),
        Item("browser", "网页浏览", "内置浏览器首页"),
        Item("downloads", "下载管理", "下载面板"),
        Item("files", "附件库", "所有邮件附件"),
        Item("priority", "优先邮件", "按优先级挑出来的邮件"),
        Item("unread", "未读邮件", "只看未读"),
        Item("starred", "星标邮件", "只看星标"),
        Item("answered", "已回复", "只看已回复"),
        Item("outbox", "草稿/待发送", "草稿与发送队列"),
        Item("trash", "已删除(回收站)", "本机回收站"),
        Item("labels", "标签区", "所有标签文件夹"),
        Item("calendar", "日历提醒", "日历与提醒"),
        Item("sms", "短信", "系统短信，可收发"),
        Item("phonebook", "手机联系人", "系统通讯录")
    )

    private const val KEY = "drawer_hidden"
    private val hidden: MutableSet<String>
        get() = Prefs.uiString(KEY, "").split(',')
            .map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()

    /** 变更计数：抽屉 observe 它，改动后立刻重排 */
    val version = mutableIntStateOf(0)

    fun isVisible(key: String): Boolean = key !in hidden

    fun setVisible(key: String, on: Boolean) {
        val h = hidden
        if (on) h.remove(key) else h.add(key)
        Prefs.setUiString(KEY, h.joinToString(","))
        version.intValue++
    }

    /** 隐藏了几项（设置页右上角提示用） */
    fun hiddenCount(): Int = hidden.size

    fun resetAll() {
        Prefs.setUiString(KEY, "")
        version.intValue++
    }
}
