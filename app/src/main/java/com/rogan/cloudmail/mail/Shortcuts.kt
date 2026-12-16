package com.rogan.cloudmail.mail

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.rogan.cloudmail.MainActivity
import com.rogan.cloudmail.R

/**
 * 桌面长按图标的快捷方式：写邮件 / 全部邮件 / 未读邮件 / 搜索邮件。
 *
 * 「未读邮件」的文字会跟着真实未读数变（例：未读 12 封），没有未读时回到普通的「未读邮件」，
 * 这样不用打开 APP 也知道有几封没看。全部走动态快捷方式，各品牌桌面通用。
 */
object Shortcuts {
    private const val ID_COMPOSE = "yy_compose"
    private const val ID_ALL = "yy_all"
    private const val ID_UNREAD = "yy_unread"
    private const val ID_SEARCH = "yy_search"

    const val ACTION_COMPOSE = "com.rogan.yuanyou.SHORTCUT_COMPOSE"
    const val ACTION_ALL = "com.rogan.yuanyou.SHORTCUT_ALL"
    const val ACTION_UNREAD = "com.rogan.yuanyou.SHORTCUT_UNREAD"
    const val ACTION_SEARCH = "com.rogan.yuanyou.SHORTCUT_SEARCH"

    /** 安装快捷方式（每次启动都可安全重复调用） */
    @Synchronized
    fun install(ctx: Context, unread: Int = -1) {
        val u = if (unread >= 0) unread else lastUnread
        if (unread >= 0) lastUnread = unread
        runCatching {
            if (!ShortcutManagerCompat.isRequestPinShortcutSupported(ctx) &&
                ShortcutManagerCompat.getShortcuts(ctx, ShortcutManagerCompat.FLAG_MATCH_DYNAMIC).isEmpty()
            ) {
                // 有些桌面不支持固定快捷方式，但长按列表仍然会显示动态快捷方式，继续设置即可
            }
            val list = listOf(
                shortcut(
                    ctx, ID_COMPOSE, "写邮件", "新建一封邮件",
                    R.drawable.ic_short_compose, ACTION_COMPOSE, rank = 0
                ),
                shortcut(
                    ctx, ID_ALL, "全部邮件", "打开所有账号的收件箱",
                    R.drawable.ic_short_mail, ACTION_ALL, rank = 1
                ),
                shortcut(
                    ctx, ID_UNREAD,
                    if (u > 0) "未读 $u 封" else "未读邮件",
                    if (u > 0) "还有 $u 封邮件没看" else "所有邮件都看过了",
                    R.drawable.ic_short_unread, ACTION_UNREAD, rank = 2
                ),
                shortcut(
                    ctx, ID_SEARCH, "搜索邮件", "按发件人/主题/正文搜",
                    R.drawable.ic_short_search, ACTION_SEARCH, rank = 3
                )
            )
            ShortcutManagerCompat.setDynamicShortcuts(ctx, list)
        }
    }

    /** 未读数变化时只更新文案，不重新拉一遍其他快捷方式 */
    @Synchronized
    fun sync(ctx: Context, unread: Int) {
        if (unread == lastUnread && installed) return
        lastUnread = unread
        install(ctx, unread)
        installed = true
    }

    @Volatile
    private var lastUnread: Int = -1

    @Volatile
    private var installed: Boolean = false

    private fun shortcut(
        ctx: Context,
        id: String,
        short: String,
        long: String,
        icon: Int,
        action: String,
        rank: Int
    ): ShortcutInfoCompat {
        val i = Intent(ctx, MainActivity::class.java).apply {
            this.action = action
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return ShortcutInfoCompat.Builder(ctx, id)
            .setShortLabel(short)
            .setLongLabel(long)
            .setIcon(IconCompat.createWithResource(ctx, icon))
            .setIntent(i)
            .setRank(rank)
            .build()
    }
}
