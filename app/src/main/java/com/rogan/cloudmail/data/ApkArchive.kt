package com.rogan.cloudmail.data

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** APK 安装包里读出来的真实信息：名称、包名、版本、图标。 */
data class ApkArchiveInfo(
    val label: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val icon: Bitmap?
) {
    val versionText: String
        get() = buildString {
            if (versionName.isNotBlank()) append("v").append(versionName)
            if (versionCode > 0) {
                if (isNotEmpty()) append(" ")
                append("(").append(versionCode).append(")")
            }
            if (isEmpty()) append("版本未知")
        }
}

/**
 * 读取下载好的 APK 的真实应用信息。
 *
 * 用途：
 *  - 下载记录里显示真实 App 图标 + 版本
 *  - 下载完成通知的 largeIcon
 *  - 安装包详情弹窗
 *
 * 只对本地完整文件调用；下载中的 .part 不是完整 APK，读不到是正常的。
 * 结果按「路径 + 大小 + 修改时间」缓存，列表滚动不会反复解析同一个包。
 */
object ApkArchive {

    private val cache = ConcurrentHashMap<String, ApkArchiveInfo?>()

    fun read(ctx: Context, path: String?): ApkArchiveInfo? {
        if (path.isNullOrBlank()) return null
        val f = runCatching { File(path) }.getOrNull() ?: return null
        if (!f.isFile || f.length() <= 0L) return null
        val key = "${f.absolutePath}:${f.length()}:${f.lastModified()}"
        if (cache.containsKey(key)) return cache[key]
        val info = runCatching { readUncached(ctx.applicationContext, f) }.getOrNull()
        cache[key] = info
        // 列表可能翻很多页；限制缓存，避免 Bitmap 常驻过多
        if (cache.size > 64) cache.clear()
        return info
    }

    fun icon(ctx: Context, path: String?): Bitmap? = read(ctx, path)?.icon

    private fun readUncached(ctx: Context, file: File): ApkArchiveInfo? {
        val pm = ctx.packageManager
        @Suppress("DEPRECATION")
        val pkg = pm.getPackageArchiveInfo(
            file.absolutePath,
            PackageManager.GET_ACTIVITIES or PackageManager.GET_META_DATA
        ) ?: return null
        val app = pkg.applicationInfo ?: return null
        // Android 必须把 sourceDir 指到 APK 本身，否则 getApplicationIcon / getApplicationLabel
        // 会去读「已安装应用」的信息，未安装的包直接拿不到图标。
        app.sourceDir = file.absolutePath
        app.publicSourceDir = file.absolutePath

        val label = runCatching { pm.getApplicationLabel(app).toString() }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: pkg.packageName
        val versionCode = if (Build.VERSION.SDK_INT >= 28) {
            pkg.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            pkg.versionCode.toLong()
        }
        val icon = runCatching { drawableToBitmap(pm.getApplicationIcon(app)) }.getOrNull()
        return ApkArchiveInfo(
            label = label,
            packageName = pkg.packageName.orEmpty(),
            versionName = pkg.versionName.orEmpty(),
            versionCode = versionCode,
            icon = icon
        )
    }

    private fun drawableToBitmap(d: Drawable): Bitmap {
        if (d is BitmapDrawable && d.bitmap != null) return d.bitmap
        var w = d.intrinsicWidth.takeIf { it > 0 } ?: 96
        var h = d.intrinsicHeight.takeIf { it > 0 } ?: 96
        // 通知栏 largeIcon 会走 Binder；有些 APK 图标 intrinsic 1024，原样塞进去容易超限
        val max = 256
        if (w > max || h > max) {
            val scale = minOf(max.toFloat() / w, max.toFloat() / h)
            w = (w * scale).toInt().coerceAtLeast(1)
            h = (h * scale).toInt().coerceAtLeast(1)
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        d.setBounds(0, 0, w, h)
        d.draw(canvas)
        return bmp
    }
}
