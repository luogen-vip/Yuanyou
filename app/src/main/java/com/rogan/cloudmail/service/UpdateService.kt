package com.rogan.cloudmail.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.rogan.cloudmail.R
import com.rogan.cloudmail.data.UpdateDownloader
import com.rogan.cloudmail.data.UpdateDownloader.Phase
import com.rogan.cloudmail.data.UpdateDownloader.St
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * 更新包下载：前台服务常驻，切 App、锁屏都继续下；下完发一条通知，点一下就能装。
 *
 * 网络这块不依赖单一线路：先实测几条通道取快的，再把文件切成几段并行取，
 * 任意一段断了就从断点接着下、必要时换一条通道，全不通才报失败（进度保留，重试接着来）。
 * 界面上始终只显示「正在下载 N%」。
 */
class UpdateService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (job?.isActive == true) {
            val cur = UpdateDownloader.st.value
            startFg(cur.pct, human(cur.done) + " / " + human(cur.total))
            return START_NOT_STICKY
        }
        startFg(0, "准备下载…")
        val v = intent?.getStringExtra(EXTRA_VERSION).orEmpty()
        val url = intent?.getStringExtra(EXTRA_URL).orEmpty()
        val name = intent?.getStringExtra(EXTRA_NAME).orEmpty()
        val size = intent?.getLongExtra(EXTRA_SIZE, 0L) ?: 0L
        if (v.isBlank() || url.isBlank()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (job?.isActive == true) return START_NOT_STICKY
        job = scope.launch {
            try {
                download(v, url, name, size)
            } catch (t: Throwable) {
                fail("下载失败：" + (t.message ?: t.javaClass.simpleName))
            } finally {
                withContext(Dispatchers.Main) { stopSelf() }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { job?.cancel() }
        super.onDestroy()
    }

    // ------------------------------------------------------------------ 主流程

    private suspend fun download(version: String, ghUrl: String, name: String, expectSize: Long) {
        val dir = File(getExternalFilesDir(null) ?: filesDir, "update").apply { mkdirs() }
        val key = version.replace(Regex("[^0-9A-Za-z._-]"), "_")
        val finalFile = File(dir, name.ifBlank { "Yuanyou-$key.apk" })
        val partPrefix = "part-$key-"
        // 清掉其它版本的残留；本版本的断点分片留着，用来续传
        dir.listFiles()?.forEach { f ->
            if (f.name != finalFile.name && !f.name.startsWith(partPrefix)) runCatching { f.delete() }
        }

        publish(St(phase = Phase.RUNNING, version = version, total = expectSize, done = 0L))

        val mirrors = UpdateDownloader.mirrors(ghUrl)
        if (mirrors.isEmpty()) {
            fail("这个版本没有可用的安装包地址")
            return
        }

        // 1) 实测通道：并行各取一小段，谁快排前面；同时拿到文件总长
        val probes = probeAll(mirrors)
        if (probes.isEmpty()) {
            fail("连不上更新服务器，请检查网络后重试")
            return
        }
        val total = probes.map { it.total }.filter { it > 0 }.maxOrNull()
            ?: expectSize.takeIf { it > 0 } ?: 0L
        val urls = probes.map { it.url }

        if (total <= 0L) {
            // 拿不到总长：单路整取，进度按已下字节显示（总量未知时按百分比 0 处理）
            val part = File(dir, partPrefix + "whole")
            val ok = fetchWhole(urls, part, version)
            if (!ok) {
                fail("下载中断，请重试（会接着上次的进度继续）")
                return
            }
            finishFile(dir, part, finalFile, version, name, part)
            return
        }

        // 2) 分段：大文件并行取，一段断了只重下这一段
        val n = when {
            total >= 8L * 1024 * 1024 -> 3
            total >= 2L * 1024 * 1024 -> 2
            else -> 1
        }
        val segs = (0 until n).map { i ->
            val start = total * i / n
            val end = total * (i + 1) / n - 1
            Seg(i, start, end, File(dir, partPrefix + i))
        }
        segs.forEach { s ->
            val have = s.file.length().coerceAtMost(s.end - s.start + 1)
            s.have = have
        }
        publishProgress(version, segs, total, expectSize)

        var attempt = 0
        while (attempt < 4 && segs.any { !it.complete }) {
            for (seg in segs) {
                if (seg.complete) continue
                for (k in urls.indices) {
                    val u = urls[(k + attempt) % urls.size]
                    if (fetchSeg(u, seg, total, version, segs, expectSize)) break
                }
            }
            attempt++
            if (segs.all { it.complete }) break
            delay(700)
        }

        if (!segs.all { it.complete }) {
            // 断点留在盘上，用户点「重试」时接着下
            val have = segs.sumOf { it.have }
            UpdateDownloader.st.value = St(
                phase = Phase.FAILED, version = version, done = have, total = total,
                error = "下载中断（已存 $have / $total 字节），点重试会从断点继续"
            )
            stopFgSafely()
            return
        }

        // 3) 合并 + 校验：包名必须是缘由自己，防某条通道返回错误内容
        val merged = File(dir, partPrefix + "merged")
        runCatching {
            FileOutputStream(merged).use { os ->
                segs.forEach { s -> s.file.inputStream().use { it.copyTo(os) } }
            }
        }.onFailure {
            merged.delete()
            fail("合并下载分片失败，请重试")
            return
        }
        if (merged.length() != total) {
            merged.delete()
            fail("下载不完整（${merged.length()} / $total 字节），请重试")
            return
        }
        finishFile(dir, merged, finalFile, version, name, null, segs)
    }

    /** 整包校验并落成正式文件名，然后报完成 */
    private fun finishFile(
        dir: File, src: File, finalFile: File, version: String, name: String,
        wholePart: File?, segs: List<Seg>? = null
    ) {
        val info = runCatching {
            packageManager.getPackageArchiveInfo(src.absolutePath, 0)
        }.getOrNull()
        if (info == null || info.packageName != packageName) {
            // 拿到的不是有效的安装包（通道返回了网页/错误页）：清干净，让用户重试
            src.delete()
            wholePart?.delete()
            segs?.forEach { it.file.delete() }
            fail("下载到的内容不是有效的安装包，请重试")
            return
        }
        if (finalFile.exists()) finalFile.delete()
        val ok = src.renameTo(finalFile) || runCatching {
            src.copyTo(finalFile, overwrite = true); src.delete(); true
        }.getOrDefault(false)
        if (!ok) {
            fail("保存安装包失败，请检查存储空间")
            return
        }
        wholePart?.delete()
        segs?.forEach { it.file.delete() }
        val st = St(
            phase = Phase.DONE, version = version, done = finalFile.length(),
            total = finalFile.length(), path = finalFile.absolutePath,
            name = name.ifBlank { finalFile.name }
        )
        UpdateDownloader.st.value = st
        UpdateDownloader.remember(this, st)
        stopFgSafely()
        postDone(st)
    }

    // ------------------------------------------------------------------ 通道探测

    private data class Probe(val url: String, val ms: Long, val total: Long)

    private suspend fun probeAll(mirrors: List<String>): List<Probe> = coroutineScope {
        val jobs = mirrors.take(8).map { u ->
            async(Dispatchers.IO) { probeOne(u) }
        }
        jobs.awaitAll().filterNotNull().sortedBy { it.ms }
    }

    private fun probeOne(url: String): Probe? = runCatching {
        val req = Request.Builder().url(url)
            .header("User-Agent", UA)
            .header("Range", "bytes=0-262143")
            .build()
        val t0 = System.currentTimeMillis()
        http.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(7, TimeUnit.SECONDS)
            .build()
            .newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val stream = resp.body?.byteStream() ?: return null
                val buf = ByteArray(32 * 1024)
                var got = 0L
                while (got < 262144L) {
                    val r = stream.read(buf)
                    if (r <= 0) break
                    got += r
                    if (System.currentTimeMillis() - t0 > 8000) break
                }
                if (got <= 0) return null
                val total = parseTotal(resp.header("Content-Range"), resp.header("Content-Length"), resp.code)
                Probe(url, System.currentTimeMillis() - t0, total)
            }
    }.getOrNull()

    private fun parseTotal(contentRange: String?, contentLength: String?, code: Int): Long {
        contentRange?.substringAfter('/', "")?.trim()?.toLongOrNull()?.let { if (it > 0) return it }
        if (code == 200) contentLength?.toLongOrNull()?.let { if (it > 0) return it }
        return 0
    }

    // ------------------------------------------------------------------ 分段下载

    private class Seg(val idx: Int, val start: Long, val end: Long, val file: File) {
        @Volatile var have: Long = 0L
        val size: Long get() = end - start + 1
        val complete: Boolean get() = have >= size && file.length() >= size
    }

    /** 取一段；成功返回 true，失败保留已写入部分（下次从这里续） */
    private fun fetchSeg(
        url: String, seg: Seg, total: Long, version: String, all: List<Seg>, expectSize: Long
    ): Boolean {
        val from = seg.start + seg.file.length().coerceAtMost(seg.size)
        if (from > seg.end) { seg.have = seg.size; return true }
        return runCatching {
            val req = Request.Builder().url(url)
                .header("User-Agent", UA)
                .header("Range", "bytes=$from-${seg.end}")
                .build()
            http.newCall(req).execute().use { resp ->
                if (resp.code != 206) {
                    // 有的通道不支持分段：只能整包单路，交给调用方换通道
                    return false
                }
                val body = resp.body ?: return false
                val append = from > seg.start
                FileOutputStream(seg.file, append).use { os ->
                    body.byteStream().use { ins ->
                        val buf = ByteArray(64 * 1024)
                        var lastPush = 0L
                        while (true) {
                            val left = seg.size - seg.file.length()
                            if (left <= 0) break
                            val r = ins.read(buf)
                            if (r <= 0) break
                            os.write(buf, 0, minOf(r.toLong(), left).toInt())
                            val now = System.currentTimeMillis()
                            if (now - lastPush > 400) {
                                lastPush = now
                                seg.have = seg.file.length()
                                publishProgress(version, all, total, expectSize)
                            }
                        }
                    }
                }
            }
            seg.have = seg.file.length()
            publishProgress(version, all, total, expectSize)
            seg.complete
        }.getOrDefault(false).also {
            if (it) seg.have = seg.size
        }
    }

    /** 总长未知时整包取；失败保留已下部分 */
    private fun fetchWhole(urls: List<String>, part: File, version: String): Boolean {
        for (u in urls) {
            val ok = runCatching {
                val req = Request.Builder().url(u).header("User-Agent", UA).build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return false
                    val body = resp.body ?: return false
                    val total = body.contentLength()
                    FileOutputStream(part, false).use { os ->
                        body.byteStream().use { ins ->
                            val buf = ByteArray(64 * 1024)
                            var done = 0L
                            var lastPush = 0L
                            while (true) {
                                val r = ins.read(buf)
                                if (r <= 0) break
                                os.write(buf, 0, r)
                                done += r
                                val now = System.currentTimeMillis()
                                if (now - lastPush > 400) {
                                    lastPush = now
                                    UpdateDownloader.st.value = St(
                                        phase = Phase.RUNNING, version = version, done = done, total = total
                                    )
                                    startFg(
                                        if (total > 0) (done * 100 / total).toInt() else 0,
                                        human(done) + if (total > 0) " / " + human(total) else ""
                                    )
                                }
                            }
                        }
                    }
                    total <= 0 || part.length() == total
                }
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    /* 进度合并推到 UI 与通知栏，最多 3 次/秒 */
    @Volatile private var lastPushAt = 0L

    private fun publishProgress(version: String, segs: List<Seg>, total: Long, expectSize: Long) {
        val done = segs.sumOf { it.file.length().coerceAtMost(it.size) }
        val now = System.currentTimeMillis()
        if (now - lastPushAt < 320 && done < total) return
        lastPushAt = now
        publish(St(phase = Phase.RUNNING, version = version, done = done, total = total))
        val pct = if (total > 0) (done * 100 / total).toInt() else 0
        startFg(pct, human(done) + " / " + human(if (total > 0) total else expectSize))
    }

    private fun publish(s: St) {
        UpdateDownloader.st.value = s
    }

    private fun fail(msg: String) {
        val cur = UpdateDownloader.st.value
        UpdateDownloader.st.value = cur.copy(phase = Phase.FAILED, error = msg)
        stopFgSafely()
    }

    // ------------------------------------------------------------------ 通知

    private fun ensureChannels() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CH_RUN) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CH_RUN, "更新下载", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "正在下载新版本时的进度"
                    setShowBadge(false)
                }
            )
        }
        if (nm.getNotificationChannel(CH_DONE) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CH_DONE, "更新已下载", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "新版本下载完成，点击安装"
                    setShowBadge(true)
                }
            )
        }
    }

    private fun openApp(): PendingIntent {
        val i = Intent(this, com.rogan.cloudmail.MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(
            this, 51, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun progressNotif(pct: Int, text: String): Notification =
        NotificationCompat.Builder(this, CH_RUN)
            .setSmallIcon(R.drawable.ic_stat_brand)
            .setContentTitle("正在下载更新")
            .setContentText(text)
            .setProgress(100, pct.coerceIn(0, 100), pct <= 0)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(openApp())
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

    private fun startFg(pct: Int, text: String) {
        val n = progressNotif(pct, text)
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                ServiceCompat.startForeground(
                    this, N_RUN, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(N_RUN, n)
            }
        }
    }

    private fun stopFgSafely() {
        runCatching {
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
            else @Suppress("DEPRECATION") stopForeground(true)
        }
    }

    /** 下完：一条「点击安装」的通知（App 在后台时这是主要入口） */
    private fun postDone(st: St) {
        val i = Intent(this, UpdateActionReceiver::class.java).apply {
            action = ACTION_INSTALL
            putExtra("path", st.path)
        }
        val pi = PendingIntent.getBroadcast(
            this, 52, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, CH_DONE)
            .setSmallIcon(R.drawable.ic_stat_brand)
            .setContentTitle("缘由 v${st.version} 已下载完成")
            .setContentText("点击安装，或回到 App 稍后再装")
            .setStyle(NotificationCompat.BigTextStyle().bigText("缘由 v${st.version} 已下载完成，点击安装。"))
            .setAutoCancel(true)
            .setOngoing(false)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .build()
        runCatching {
            getSystemService(NotificationManager::class.java)?.notify(N_DONE, n)
        }
    }

    private fun human(n: Long): String = when {
        n <= 0 -> "0 B"
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> String.format("%.1f KB", n / 1024.0)
        else -> String.format("%.1f MB", n / 1024.0 / 1024.0)
    }

    companion object {
        const val EXTRA_VERSION = "ver"
        const val EXTRA_URL = "url"
        const val EXTRA_NAME = "name"
        const val EXTRA_SIZE = "size"

        const val CH_RUN = "update_run_v1"
        const val CH_DONE = "update_done_v1"
        const val N_RUN = 7710
        const val N_DONE = 7711
        const val ACTION_INSTALL = "com.rogan.cloudmail.UPDATE_INSTALL"

        private const val UA = "Yuanyou-Android"
    }
}
