package com.rogan.cloudmail.ui

import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.webkit.WebView

/**
 * 邮件正文 WebView：在系统「复制/全选/粘贴」浮条上追加「分享 / 搜索 / 写邮件」。
 *
 * 为什么不用 evaluateJavascript 取选中文字：正文里 JavaScript 是关掉的（邮件脚本一律不执行），
 * evaluateJavascript 在关闭 JS 时拿不到结果。这里的做法是：用户点我们的菜单项时，
 * 先借系统自己的「复制」把选中文字放进剪贴板，再读剪贴板——JS 全程保持关闭，安全边界不变。
 */
class MailWebView(context: Context) : WebView(context) {

    enum class SelAction { SHARE, SEARCH, COMPOSE }

    /** 选中文字后的自定义动作；文字已去掉首尾空白，为空不会回调 */
    var onSelectionAction: ((String, SelAction) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())

    override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? =
        super.startActionMode(wrap(callback), type)

    override fun startActionMode(callback: ActionMode.Callback?): ActionMode? =
        super.startActionMode(wrap(callback))

    private fun wrap(cb: ActionMode.Callback?): ActionMode.Callback? =
        if (cb == null) null else SelectionCallback(cb)

    private fun Menu.addOwn() {
        if (findItem(ID_TEXT_SHARE) == null) add(Menu.NONE, ID_TEXT_SHARE, 300, "分享")
        if (findItem(ID_TEXT_SEARCH) == null) add(Menu.NONE, ID_TEXT_SEARCH, 301, "搜索")
        if (findItem(ID_TEXT_COMPOSE) == null) add(Menu.NONE, ID_TEXT_COMPOSE, 302, "写邮件")
    }

    /** 系统浮条里的「复制」按钮：不同 ROM 文案不同（复制 / Copy / 拷贝），三个都认 */
    private fun findCopy(menu: Menu?): MenuItem? {
        if (menu == null) return null
        for (i in 0 until menu.size()) {
            val it = menu.getItem(i)
            val t = it.title?.toString().orEmpty().trim().lowercase()
            if (t == "复制" || t == "拷贝" || t == "copy") return it
        }
        return null
    }

    private fun readClipText(): String = runCatching {
        val cm = context.getSystemService(ClipboardManager::class.java)
        val clip = cm?.primaryClip
        if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(context).toString() else ""
    }.getOrDefault("")

    private inner class SelectionCallback(private val inner: ActionMode.Callback) : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode?, menu: Menu?): Boolean {
            val ok = inner.onCreateActionMode(mode, menu)
            if (ok) menu?.addOwn()
            return ok
        }

        override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?): Boolean {
            val changed = inner.onPrepareActionMode(mode, menu)
            menu?.addOwn()
            return changed
        }

        override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?): Boolean {
            val act = when (item?.itemId) {
                ID_TEXT_SHARE -> SelAction.SHARE
                ID_TEXT_SEARCH -> SelAction.SEARCH
                ID_TEXT_COMPOSE -> SelAction.COMPOSE
                else -> null
            }
            if (act == null) return inner.onActionItemClicked(mode, item)
            // 借系统的「复制」得到选中文字（不改剪贴板语义：用户点了分享/搜索，剪贴板里就是这段文字）
            val before = readClipText().trim()
            val copy = findCopy(mode?.menu)
            if (copy != null) runCatching { inner.onActionItemClicked(mode, copy) }
            main.postDelayed({
                val text = readClipText().trim()
                runCatching { mode?.finish() }
                // 复制没生效时剪贴板还是旧内容：宁可不弹菜单，也不拿上一次的文字去分享/搜索
                if (text.isNotEmpty() && text != before) runCatching { onSelectionAction?.invoke(text, act) }
            }, 260)
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode?) = inner.onDestroyActionMode(mode)
    }

    private companion object {
        const val ID_TEXT_SHARE = 0x7101
        const val ID_TEXT_SEARCH = 0x7102
        const val ID_TEXT_COMPOSE = 0x7103
    }
}
