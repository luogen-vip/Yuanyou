package com.rogan.cloudmail.ui

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings

/** 系统「默认浏览器」这件事：既能判断现在是不是，也能把系统的选择框拉起来 */
object BrowserRole {
    private const val ROLE = "android.app.role.BROWSER"
    private const val PROBE = "https://example.com/"

    /** 现在是不是系统默认浏览器（Android 10+ 直接问角色管理器；老系统按 https 链接的默认处理者判断） */
    fun isDefault(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                val rm = ctx.getSystemService(RoleManager::class.java)
                if (rm != null && rm.isRoleAvailable(ROLE) && rm.isRoleHeld(ROLE)) return true
            } catch (_: Throwable) {}
        }
        return try {
            val i = Intent(Intent.ACTION_VIEW, Uri.parse(PROBE))
                .addCategory(Intent.CATEGORY_BROWSABLE)
            val r = ctx.packageManager.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY)
            r?.activityInfo?.packageName == ctx.packageName
        } catch (_: Throwable) {
            false
        }
    }

    /** 拉起系统选择：Android 10+ 用官方角色请求框；角色不可用或本机没把我们列进去时，退到「默认应用」设置页，绝不崩 */
    fun requestIntent(ctx: Context): Intent? {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                val rm = ctx.getSystemService(RoleManager::class.java)
                if (rm != null && rm.isRoleAvailable(ROLE)) {
                    val i = rm.createRequestRoleIntent(ROLE)
                    if (ctx.packageManager.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY) != null) return i
                }
            } catch (_: Throwable) {}
        }
        try {
            val i = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
            if (ctx.packageManager.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY) != null) return i
        } catch (_: Throwable) {}
        return try { Intent(Settings.ACTION_SETTINGS) } catch (_: Throwable) { null }
    }
}
