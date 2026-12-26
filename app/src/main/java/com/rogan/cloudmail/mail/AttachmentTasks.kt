package com.rogan.cloudmail.mail

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.rogan.cloudmail.MainActivity
import com.rogan.cloudmail.R
import com.rogan.cloudmail.data.DownloadNotify
import com.rogan.cloudmail.service.DownloadActionReceiver
import java.util.concurrent.ConcurrentHashMap

/**
 * 邮件附件下载（IMAP）的通知栏进度与取消。
 *
 * 邮件附件走 IMAP，不能像网页 HTTP 那样按 Range 分段并发；这里至少保证：
 *  - 下载时状态栏有真实字节进度
 *  - 通知栏可直接取消，底层流会被关闭，不会「UI 关了后台还在读」
 *  - APK 下完直接给「立即安装」
 */
object AttachmentTasks {
    private val controls = ConcurrentHashMap<String, MailService.DownloadControl>()

    fun register(key: String, c: MailService.DownloadControl) { controls[key] = c }

    fun unregister(key: String) { controls.remove(key) }

    fun cancel(key: String) {
        controls[key]?.cancel()
    }

    // 编号按 key 顺序分配，不再用 hashCode % 20000：两个下载任务撞号时，后一个进度会顶掉
    // 前一个的通知（前一个永远停在 0%，还取消不掉）
    private val nidMap = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val nidSeq = java.util.concurrent.atomic.AtomicInteger(4_000_100)
    private fun nid(key: String): Int {
        nidMap[key]?.let { return it }
        synchronized(nidMap) {
            nidMap[key]?.let { return it }
            // 只淘汰已经结束的任务映射：整表 clear 会让正在下载的通知编号易主，
            // 旧「正在下载」通知从此无人能取消（BUG-26）
            if (nidMap.size > 500) {
                val removable = nidMap.keys.filter { !controls.containsKey(it) }.take(nidMap.size - 400)
                removable.forEach { nidMap.remove(it) }
            }
            val v = nidSeq.incrementAndGet()
            nidMap[key] = v
            return v
        }
    }

    private fun human(n: Long): String = when {
        n < 0 -> "?"
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> String.format("%.1f KB", n / 1024.0)
        n < 1024L * 1024 * 1024 -> String.format("%.2f MB", n / 1024.0 / 1024.0)
        else -> String.format("%.2f GB", n / 1024.0 / 1024.0 / 1024.0)
    }

    fun progress(ctx: Context, key: String, name: String, done: Long, total: Long) {
        runCatching {
            DownloadNotify.ensureChannels(ctx)
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val cancel = Intent(ctx, DownloadActionReceiver::class.java).apply {
                action = DownloadActionReceiver.ACTION_ATT_CANCEL
                putExtra("key", key)
            }
            val cpi = PendingIntent.getBroadcast(
                ctx, nid(key), cancel,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val open = PendingIntent.getActivity(
                ctx, 9701, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val text = if (total > 0) "${(done * 100 / total).coerceIn(0, 100)}% · ${human(done)} / ${human(total)}" else "已下载 ${human(done)}"
            val b = NotificationCompat.Builder(ctx, DownloadNotify.CH_RUN)
                .setSmallIcon(R.drawable.ic_stat_brand)
                .setContentTitle("正在下载附件：$name")
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .addAction(0, "取消下载", cpi)
            if (total > 0) b.setProgress(100, (done * 100 / total).toInt().coerceIn(0, 100), false)
            else b.setProgress(0, 0, true)
            nm.notify(nid(key), b.build())
        }
    }

    fun done(ctx: Context, key: String, name: String, path: String, mime: String) {
        runCatching {
            DownloadNotify.ensureChannels(ctx)
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val isApk = name.endsWith(".apk", true) || mime.contains("android.package-archive")
            val apkInfo = if (isApk) com.rogan.cloudmail.data.ApkArchive.read(ctx, path) else null
            val title = when {
                apkInfo != null -> "附件下载完成：${apkInfo.label}"
                isApk -> "附件下载完成，可以安装"
                else -> "附件下载完成"
            }
            val detail = apkInfo?.let { "${it.versionText} · $name" } ?: name
            val b = NotificationCompat.Builder(ctx, DownloadNotify.CH_DONE)
                .setSmallIcon(R.drawable.ic_stat_brand)
                .setContentTitle(title)
                .setContentText(detail)
                .setAutoCancel(true)
                .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            apkInfo?.icon?.let { b.setLargeIcon(it) }
            b.setContentIntent(
                PendingIntent.getActivity(
                    ctx, 9702, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            if (isApk) {
                val ins = Intent(ctx, DownloadActionReceiver::class.java).apply {
                    action = DownloadActionReceiver.ACTION_INSTALL
                    putExtra("path", path)
                }
                b.addAction(
                    0, "立即安装",
                    PendingIntent.getBroadcast(
                        ctx, nid(key), ins,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                )
            }
            nm.notify(nid(key), b.build())
        }
    }

    fun cancelled(ctx: Context, key: String) {
        runCatching {
            (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(nid(key))
        }
    }

    fun failed(ctx: Context, key: String, name: String, reason: String) {
        runCatching {
            DownloadNotify.ensureChannels(ctx)
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val b = NotificationCompat.Builder(ctx, DownloadNotify.CH_DONE)
                .setSmallIcon(R.drawable.ic_stat_brand)
                .setContentTitle("附件下载失败")
                .setContentText("$name：$reason")
                .setAutoCancel(true)
            nm.notify(nid(key), b.build())
        }
    }
}
