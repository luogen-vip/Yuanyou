package com.rogan.cloudmail.mail

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.drawable.toBitmap
import coil.Coil
import coil.request.ImageRequest

/**
 * 给系统通知准备"大图标"（通知右侧那块彩色图）。
 *
 * 规则：
 *  - 有发件人邮箱 → 按邮箱解析真实头像（QQ 头像 / Gravatar / 公司域名 logo），取到就用发件人头像；
 *  - 取不到 → 用 APP 自己的图标，这样通知里永远有"是谁发的"，并且一眼能认出是缘由。
 * 结果做内存缓存，同一发件人只解一次图，通知弹出不会卡。
 */
object AvatarLoader {

    private val cache = java.util.concurrent.ConcurrentHashMap<String, Bitmap?>()
    @Volatile private var appIcon: Bitmap? = null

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

    /** 发件人/收件人头像；解析不到返回 null（调用方自行回落到 APP 图标） */
    fun of(ctx: Context, email: String?): Bitmap? {
        val key = email?.trim()?.lowercase().orEmpty()
        if (key.isBlank()) return null
        cache[key]?.let { return it }
        if (cache.containsKey(key)) return null
        // 取图最多等 1.5 秒：通知要"立刻弹"，不能因为对方服务器慢把通知拖住；
        // 超时就先用 APP 图标，图在后台继续取，下次就能命中缓存
        val task = java.util.concurrent.FutureTask<Bitmap?> { fetch(ctx, key) }
        val th = Thread(task, "avatar-${key.hashCode()}").apply { isDaemon = true; start() }
        val bmp = runCatching { task.get(1500, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrNull()
        if (bmp != null) cache[key] = bmp
        return bmp
    }

    private fun fetch(ctx: Context, key: String): Bitmap? = runCatching {
        val urls = com.rogan.cloudmail.ui.avatarUrlsOf(key)
        val brand = {
            // 个人头像取不到：机构发件人就取域名官方 logo（ICO 自解码）
            val d = key.substringAfter("@", "")
            if (d.isBlank()) null else com.rogan.cloudmail.ui.BrandLogo.load(ctx, d)
        }
        if (urls.isEmpty()) return@runCatching brand()
        val loader = Coil.imageLoader(ctx)
        // Coil 2.x 的 execute 是挂起函数：这里本来就跑在独立线程上，用 runBlocking 桥一下即可
        kotlinx.coroutines.runBlocking {
            for (u in urls) {
                val req = ImageRequest.Builder(ctx)
                    .data(u)
                    .size(192, 192)
                    .allowHardware(false)
                    .build()
                val d = loader.execute(req).drawable ?: continue
                return@runBlocking d.toBitmap(192, 192)
            }
            brand()
        }
    }.getOrNull()
}
