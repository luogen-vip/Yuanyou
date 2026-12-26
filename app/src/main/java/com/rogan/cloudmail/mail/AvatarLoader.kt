package com.rogan.cloudmail.mail

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.drawable.toBitmap
import coil.Coil
import coil.request.ImageRequest

/**
 * 给系统通知准备"大图标"（通知右侧那块彩色图）。
 *
 * 规则与列表里的 SenderAvatar 完全对齐，否则会出现"列表里有 logo、通知里是个信封"：
 *  - 机构 / 企业发件人（微软账号安全、银行、快递、GitHub 这类）→ 直接取域名官方 logo，
 *    不再先去 Gravatar 空跑（对方根本没注册，只会返回灰色默认图或超时）；
 *  - 个人邮箱（QQ / 163 / Gmail…）→ 先取 QQ 头像 / Gravatar / Cravatar 等真实头像，
 *    都取不到再退域名 logo；
 *  - 还是取不到 → 用 APP 自己的图标，通知里永远有"是谁发的"。
 *
 * 通知要"立刻弹"，所以分两步：先用内存缓存（列表滚动时往往已经解好了）出图并立即弹通知，
 * 没缓存就先用 APP 图标，同时后台把图取回来，取到了再原地补一次（不重复响铃、不复活已划掉的通知）。
 */
object AvatarLoader {

    // 通知头像只保留最近 80 个发件人：营销邮件地址高度分散，以前 ConcurrentHashMap
    // 永久累积 192x192 位图，长年运行会占几十 MB，增加推送进程被系统回收的概率。
    private val cache = object : android.util.LruCache<String, Bitmap>(80) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1
    }
    private fun cached(key: String): Bitmap? = synchronized(cache) { cache.get(key) }
    private fun remember(key: String, bmp: Bitmap) { synchronized(cache) { cache.put(key, bmp) } }
    /** 取图失败的时间戳：5 分钟内不重复撞墙，避免每封邮件都卡一次超时 */
    private val failedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val inflight = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    @Volatile private var appIcon: Bitmap? = null

    private fun keyOf(email: String?): String = email?.trim()?.lowercase().orEmpty()

    fun appIcon(ctx: Context): Bitmap? {
        appIcon?.let { return it }
        val b = runCatching {
            val d = androidx.core.content.ContextCompat.getDrawable(ctx, com.rogan.cloudmail.R.mipmap.ic_launcher_round)
                ?: androidx.core.content.ContextCompat.getDrawable(ctx, com.rogan.cloudmail.R.mipmap.ic_launcher)
                ?: return@runCatching null
            d.toBitmap(192, 192)
        }.getOrNull()
        appIcon = b
        return b
    }

    /** 只查内存缓存，立刻返回（列表里已经解过的头像会命中） */
    fun peek(email: String?): Bitmap? {
        val key = keyOf(email)
        if (key.isBlank()) return null
        return cached(key)
    }

    /** 后台取图，取到就回调（在子线程回调）；已在取或刚失败过就直接返回 */
    fun warm(ctx: Context, email: String?, onReady: (Bitmap) -> Unit) {
        val key = keyOf(email)
        if (key.isBlank()) return
        cached(key)?.let { return onReady(it) }
        val fail = failedAt[key]
        if (fail != null && System.currentTimeMillis() - fail < 5 * 60_000L) return
        if (inflight.putIfAbsent(key, true) != null) return
        Thread {
            try {
                val b = fetch(ctx, key)
                if (b != null) {
                    remember(key, b)
                    failedAt.remove(key)
                    runCatching { onReady(b) }
                } else {
                    failedAt[key] = System.currentTimeMillis()
                }
            } finally {
                inflight.remove(key)
            }
        }.apply { isDaemon = true }.start()
    }

    /** 发件人/收件人头像；解析不到返回 null（调用方自行回落到 APP 图标）。
     *  最多等 2 秒：缓存命中是毫秒级，没命中时不把通知拖太久。 */
    fun of(ctx: Context, email: String?): Bitmap? {
        val key = keyOf(email)
        if (key.isBlank()) return null
        cached(key)?.let { return it }
        val fail = failedAt[key]
        if (fail != null && System.currentTimeMillis() - fail < 5 * 60_000L) return null
        // 主线程绝不等网络：未命中就返回 null 并在后台回填，避免点击/撤回时界面卡 2 秒（BUG-15）
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            warm(ctx, email) { }
            return null
        }
        val task = java.util.concurrent.FutureTask<Bitmap?> { fetch(ctx, key) }
        Thread(task, "avatar-${key.hashCode()}").apply { isDaemon = true; start() }
        val bmp = runCatching { task.get(2000, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrNull()
        if (bmp != null) {
            remember(key, bmp)
            failedAt.remove(key)
        } else {
            failedAt[key] = System.currentTimeMillis()
        }
        return bmp
    }

    private fun brandOf(ctx: Context, key: String): Bitmap? {
        val d = key.substringAfter("@", "").trim()
        if (d.isBlank() || !d.contains(".")) return null
        return com.rogan.cloudmail.ui.BrandLogo.load(ctx, d)
    }

    private fun fetch(ctx: Context, key: String): Bitmap? = runCatching {
        val institutional = com.rogan.cloudmail.ui.isInstitution(key)
        // 机构：域名 logo 才是它的"头像"，直接取，别拿 Gravatar 的空跑耽误时间
        if (institutional) {
            brandOf(ctx, key)?.let { return@runCatching it }
        }
        val urls = com.rogan.cloudmail.ui.avatarUrlsOf(key)
        if (urls.isNotEmpty()) {
            val loader = Coil.imageLoader(ctx)
            // Coil 2.x 的 execute 是挂起函数：这里本来就跑在独立线程上，用 runBlocking 桥一下
            val bmp = kotlinx.coroutines.runBlocking {
                for (u in urls) {
                    val req = ImageRequest.Builder(ctx)
                        .data(u)
                        .size(192, 192)
                        .allowHardware(false)
                        .build()
                    val d = loader.execute(req).drawable ?: continue
                    val b = runCatching { d.toBitmap(192, 192) }.getOrNull() ?: continue
                    return@runBlocking b
                }
                null
            }
            if (bmp != null) return@runCatching bmp
        }
        // 个人头像都取不到，最后再试域名 logo（比如某个人用的是公司邮箱）
        if (!institutional) brandOf(ctx, key)?.let { return@runCatching it }
        null
    }.getOrNull()
}
