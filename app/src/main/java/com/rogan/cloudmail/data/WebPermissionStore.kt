package com.rogan.cloudmail.data

import android.content.Context
import android.net.Uri
import android.webkit.PermissionRequest

/**
 * 网页权限记忆：按「站点 + 摄像头/麦克风/位置/通知」分别保存。
 * 只存三种状态：每次询问 / 允许 / 拒绝。网页的真实授权仍由 WebView 的
 * PermissionRequest 控制，这里只决定要不要弹窗、以及弹窗的默认答案。
 */
object WebPermissionStore {
    const val ASK = 0
    const val ALLOW = 1
    const val DENY = 2

    const val CAMERA = "camera"
    const val MIC = "microphone"
    const val LOCATION = "location"
    const val NOTIFY = "notify"

    private const val PREFS = "web_permissions"
    private const val SEEN_PREFIX = "seen|"

    fun keyOf(resource: String): String? = when (resource) {
        PermissionRequest.RESOURCE_VIDEO_CAPTURE -> CAMERA
        PermissionRequest.RESOURCE_AUDIO_CAPTURE -> MIC
        else -> null
    }

    /** WebView 的 origin 可能带路径/参数；只按协议 + 域名记，避免每个页面都重新问 */
    fun originOf(url: String?): String {
        if (url.isNullOrBlank()) return ""
        return try {
            val u = Uri.parse(url)
            val scheme = u.scheme?.lowercase().orEmpty()
            // 只认真正的网页和本地文件页。about:blank / data: / blob: / null / 自定义协议
            // 都是不透明来源，不能共用一份权限，也不能写进存储。
            if (scheme !in setOf("http", "https", "file", "content")) return ""
            val host = u.host.orEmpty()
            when {
                scheme == "http" || scheme == "https" -> {
                    if (host.isEmpty()) return ""
                    val h = host.lowercase()
                    // 端口要算进 origin，否则同一个域名下不同端口的站点会共用一份权限
                    val p = u.port
                    val defaultPort = (scheme == "https" && p == 443) || (scheme == "http" && p == 80)
                    "$scheme://$h" + if (p > 0 && !defaultPort) ":$p" else ""
                }
                else -> "local://file"
            }
        } catch (_: Throwable) {
            ""
        }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun key(origin: String, perm: String) = "$origin|$perm"

    fun get(ctx: Context, origin: String, perm: String): Int =
        prefs(ctx).getInt(key(origin, perm), ASK)

    fun set(ctx: Context, origin: String, perm: String, mode: Int) {
        // 空来源一旦写进去，会变成所有“没有来源”的页面共用的一份权限
        if (origin.isBlank()) return
        try { prefs(ctx).edit().putInt(key(origin, perm), mode).apply() } catch (_: Throwable) {}
    }

    fun all(ctx: Context, origin: String): Map<String, Int> =
        listOf(CAMERA, MIC, LOCATION, NOTIFY).associateWith { get(ctx, origin, it) }

    fun markSeen(ctx: Context, origin: String, perms: Collection<String>) {
        if (origin.isBlank() || perms.isEmpty()) return
        try {
            val p = prefs(ctx)
            val old = p.getStringSet(SEEN_PREFIX + origin, emptySet())?.toMutableSet() ?: mutableSetOf()
            old.addAll(perms)
            p.edit().putStringSet(SEEN_PREFIX + origin, old).apply()
        } catch (_: Throwable) {}
    }

    fun seen(ctx: Context, origin: String): Set<String> =
        try { prefs(ctx).getStringSet(SEEN_PREFIX + origin, emptySet())?.toSet() ?: emptySet() }
        catch (_: Throwable) { emptySet() }
}
