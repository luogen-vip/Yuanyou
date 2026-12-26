package com.rogan.cloudmail.data

import android.content.Context
import android.content.Intent
import android.os.Environment
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateListOf
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** 一条下载记录 */
data class DlItem(
    val id: Long,
    val url: String,
    val name: String,
    val mime: String,
    val total: Long = -1L,
    val done: Long = 0L,
    val status: Int = WAIT,       // WAIT / RUN / DONE / FAIL
    val path: String? = null,
    val err: String? = null,
    val viaMirror: String? = null,
    val threads: Int = 1,
    /** 需要登录/防盗链的下载：Cookie 和 UA 必须跟着条目一起存，
     *  否则点「重试」时丢了 Cookie，必然 403（以前就是这样，重试等于必失败） */
    val cookie: String? = null,
    val ua: String? = null,
    /** 发起下载时所在页面地址：很多图床/网盘校验 Referer，不带就返回 0 字节空响应 */
    val referer: String? = null,
    /** 首响应的 ETag/Last-Modified：续传时用它做 If-Range，远端文件换了就整份重下（BUG-30） */
    val etag: String? = null
) {
    companion object {
        const val WAIT = 0
        const val RUN = 1
        const val DONE = 2
        const val FAIL = 3
    }

    val finished get() = status == DONE
    val percent: Float
        get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else if (status == DONE) 1f else 0f
}

/**
 * APP 内置下载器：多线程分段（服务器支持 Range 才分段）、GitHub 镜像加速、
 * 前台服务保活（切去别的 APP 也继续下）、通知栏真实进度。
 */
object DownloadHub {
    private val saveLock = Any()

    val list = mutableStateListOf<DlItem>()
    private val jobs = ConcurrentHashMap<Long, Job>()
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loaded = false
    // 从 1 开始：0 会被通知栏取消按钮当成「没有 id」，全新安装第一条下载就取消不掉（BUG-28）
    private val seq = AtomicLong(1)

    /** 小于这个大小不分段：分段反而更慢 */
    private const val SEGMENT_MIN = 512L * 1024
    private const val CONNECT_TIMEOUT = 15000
    private const val READ_TIMEOUT = 25000

    fun hasActive(): Boolean = list.any { it.status == DlItem.RUN || it.status == DlItem.WAIT }

    /** 目录探测（写探针文件）结果缓存：一次进程只测一次，别在主线程每次点击都做文件 IO（BUG-31） */
    @Volatile private var dirCache: File? = null

    fun dirOf(ctx: Context): File {
        dirCache?.let { if (it.exists()) return it }
        // 优先公共「下载」目录（用户文件管理器里一眼能找到）。
        // Android 10 起分区存储会静默拒绝写入，canWrite() 仍可能返回 true，
        // 所以这里真的写一个探针文件试一次，写不进去立刻退到应用专属目录，不让下载到 99% 才失败。
        val root = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        // 统一放进 下载/Yuanyou：以前散落在公共下载目录根下，和别的 App 的文件混在一起
        val pub = root?.let { File(it, "Yuanyou") }
        if (pub != null && (pub.exists() || pub.mkdirs()) && probeWritable(pub)) {
            dirCache = pub; return pub
        }
        val ext = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.let { File(it, "Yuanyou") }
        val dir = ext ?: File(ctx.filesDir, "downloads")
        if (!dir.exists()) dir.mkdirs()
        dirCache = dir
        return dir
    }

    private fun probeWritable(dir: File): Boolean = try {
        val t = File(dir, ".yy_write_test")
        t.writeText("1")
        t.delete()
        true
    } catch (_: Throwable) {
        false
    }

    private fun manifest(ctx: Context) = File(ctx.filesDir, "downloads.json")
    // 清单落盘不能占主线程：下载中每 200ms 更新一次进度，同步写 JSON 会让列表/按钮发涩
    private val manifestIo = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "download-manifest").apply { isDaemon = true }
    }

    /** 启动时预热下载清单：别让首页第一帧在主线程同步读整份 JSON（BUG-32） */
    fun preload(ctx: Context) {
        manifestIo.execute { runCatching { ensureLoaded(ctx) } }
    }

    @Synchronized
    fun ensureLoaded(ctx: Context) {
        if (loaded) return
        try {
            val f = manifest(ctx)
            if (!f.exists()) { loaded = true; return }
            val arr = JSONArray(f.readText())
            val out = ArrayList<DlItem>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val st = o.optInt("status", DlItem.DONE)
                val fixed = if (st == DlItem.RUN || st == DlItem.WAIT) DlItem.FAIL else st
                out += DlItem(
                    id = o.optLong("id"),
                    url = o.optString("url"),
                    name = o.optString("name"),
                    mime = o.optString("mime"),
                    total = o.optLong("total", -1L),
                    done = o.optLong("done", 0L),
                    status = fixed,
                    path = o.optString("path").ifBlank { null },
                    err = if (fixed == DlItem.FAIL) "上次没下完（点重试接着下）" else null,
                    viaMirror = o.optString("mirror").ifBlank { null },
                    threads = o.optInt("threads", 1),
                    // 这里必须用 tryDecrypt：decrypt 解不开会原样返回密文，密文被当 Cookie 头发出去
                    // 必然 403，提示却指向「需要登录」，用户无从判断（BUG-39）
                    cookie = SecretBox.tryDecrypt(o.optString("cookie"))?.ifBlank { null },
                    ua = o.optString("ua").ifBlank { null },
                    // referer 以前只写不读：重启后接着下会被防盗链站点当成盗链，直接 403 断掉
                    referer = o.optString("referer").ifBlank { null },
                    etag = o.optString("etag").ifBlank { null }
                )
            }
            val apply: () -> Unit = {
                list.clear(); list.addAll(out.sortedByDescending { it.id })
            }
            // 通知栏 Receiver 在新进程里是主线程调用：必须当场装好，不能 post 完就去 save 空列表
            if (Looper.myLooper() == Looper.getMainLooper()) apply() else main.post(apply)
            seq.set((out.maxOfOrNull { it.id } ?: 0L) + 1)
            loaded = true
        } catch (_: Throwable) {
            // 清单损坏不能让「正在下载」角标永久恒为 0：复位后下次还能再读一次（BUG-32）
            loaded = false
        }
    }

    private fun save(ctx: Context) {
        // update() 都是 post 到主线程的；如果这里立刻在后台读 list，会把“刚完成”写成“下载中”，
        // 下次启动就变成“上次没下完”。统一排到主线程队列最后，保证先改状态再落盘。
        val job = Runnable {
        try {
            synchronized(saveLock) {
            val arr = JSONArray()
            list.forEach { d ->
                arr.put(JSONObject().apply {
                    put("id", d.id); put("url", d.url); put("name", d.name); put("mime", d.mime)
                    put("total", d.total); put("done", d.done); put("status", d.status)
                    put("path", d.path ?: ""); put("err", d.err ?: "")
                    put("mirror", d.viaMirror ?: ""); put("threads", d.threads)
                    put("cookie", SecretBox.encrypt(d.cookie ?: "")); put("ua", d.ua ?: "")
                put("referer", d.referer ?: "")
                put("etag", d.etag ?: "")
                })
            }
                val text = arr.toString()
                val f = manifest(ctx)
                manifestIo.execute {
                    if (!AtomicWrite.text(f, text)) {
                        // 写失败就保留旧清单，别把全部下载记录清空
                    }
                }
            }
        } catch (_: Throwable) {
        }
        }
        main.post(job)
    }

    private fun update(id: Long, f: (DlItem) -> DlItem) {
        main.post {
            val i = list.indexOfFirst { it.id == id }
            if (i >= 0) list[i] = f(list[i])
        }
    }

    @Synchronized
    private fun unique(dir: File, name: String): File {
        // 用 createNewFile 原子占位，两个同名下载并发时不会拿到同一个目标互相覆盖
        var t = File(dir, name)
        var n = 1
        val base = name.substringBeforeLast('.', name)
        val dot = if (name.contains('.')) "." + name.substringAfterLast('.') else ""
        // 目录不可写/磁盘满时 createNewFile 会一直失败，旧实现 while(true) 会卡死下载线程
        repeat(100) {
            try {
                if (t.createNewFile()) return t
            } catch (_: Throwable) {}
            t = File(dir, "$base(${n++})$dot")
        }
        return File(dir, "$base-${System.currentTimeMillis()}$dot")
    }

    /** 前台服务：切到别的 APP、锁屏也继续下 */
    private fun startService(ctx: Context) {
        try {
            ContextCompat.startForegroundService(
                ctx, Intent(ctx, com.rogan.cloudmail.service.DownloadService::class.java)
            )
        } catch (_: Throwable) {
        }
    }

    fun enqueue(
        ctx: Context,
        url: String,
        name: String,
        mime: String,
        cookie: String? = null,
        ua: String? = null,
        referer: String? = null
    ): DlItem {
        ensureLoaded(ctx)
        val id = seq.getAndIncrement()
        // 服务器给的文件名常是 %E8%A7%86%E9%A2%91... 这种编码，还原成中文更好认
        val shown = try {
            val d = android.net.Uri.decode(name)
            if (d.isBlank()) name else d
        } catch (_: Throwable) {
            name
        }
        val item = DlItem(
            id = id, url = url, name = shown, mime = mime, status = DlItem.WAIT,
            cookie = cookie?.takeIf { it.isNotBlank() }, ua = ua,
            referer = referer?.takeIf { it.startsWith("http") }
        )
        val addAndStart = {
            if (list.none { it.id == item.id }) list.add(0, item)
            save(ctx)
            start(ctx, item, cookie, ua)
            startService(ctx)
        }
        // 必须先加到列表，再启动下载；否则第一帧进度更新找不到这一条，界面会一直停在“等待中”
        if (Looper.myLooper() == Looper.getMainLooper()) addAndStart() else main.post(addAndStart)
        return item
    }

    fun retry(ctx: Context, id: Long) {
        ensureLoaded(ctx)
        val d = list.firstOrNull { it.id == id } ?: return
        if (d.status == DlItem.RUN) return
        update(id) { it.copy(status = DlItem.WAIT, err = null) }
        // 重试必须带上原来那份 Cookie/UA，登录才能下的文件才下得动
        start(ctx, d.copy(status = DlItem.WAIT, err = null), d.cookie, d.ua)
        startService(ctx)
    }

    fun cancel(ctx: Context, id: Long) {
        ensureLoaded(ctx)
        jobs.remove(id)?.cancel()
        val d = list.firstOrNull { it.id == id }
        if (d != null) {
            val dir = dirOf(ctx)
            main.post {
                // 清理时必须用和 start() 同一套命名（safeName 会替换非法字符，直接用原名删不掉）
                val safe = fileName(d.name, d.id)
                runCatching { partOf(dir, safe, d.id).delete() }
                runCatching { partsOf(dir, safe, d.id).deleteRecursively() }
            }
        }
        update(id) { it.copy(status = DlItem.FAIL, err = "已取消下载") }
        save(ctx)
        DownloadNotify.cancelled(ctx, id)
    }

    private fun open(base: String, cookie: String?, ua: String?, range: String?, referer: String? = null, ifRange: String? = null): HttpURLConnection {
        val c = (URL(base).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT
            readTimeout = READ_TIMEOUT
            instanceFollowRedirects = true
            // 自定义 UA 可能带换行（用户整串粘贴）：直接进请求头会抛 IllegalArgumentException，
            // 表现为所有下载直接失败（BUG-16）
            setRequestProperty("User-Agent",
                WebUa.clean(ua ?: "").ifBlank { "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36" })
            setRequestProperty("Accept", "*/*")
            setRequestProperty("Accept-Encoding", "identity")
            if (!cookie.isNullOrBlank()) setRequestProperty("Cookie", cookie)
            if (!referer.isNullOrBlank()) {
                setRequestProperty("Referer", referer)
                // 部分站点按 Sec-Fetch-Site 判断是不是从自己的页面点的
                setRequestProperty("Sec-Fetch-Site", "same-origin")
            }
            if (range != null) setRequestProperty("Range", range)
            // 断点续传必须声明「只要这个版本」：远端文件变了服务器会回 200 整份，
            // 否则新旧内容会被拼成一个标「已完成」的坏文件（BUG-30）
            if (ifRange != null && range != null) setRequestProperty("If-Range", ifRange)
        }
        c.connect()
        return c
    }

    /** 探一下：能不能下、多大、支不支持分段 */
    private fun probe(base: String, cookie: String?, ua: String?, referer: String? = null): Triple<Long, Boolean, String>? {
        var conn: HttpURLConnection? = null
        return try {
            conn = open(base, cookie, ua, "bytes=0-0", referer)
            val code = conn.responseCode
            if (code !in 200..299) return null
            val len = conn.contentLengthLong
            val cr = conn.getHeaderField("Content-Range")
            val total = when {
                cr != null && cr.contains('/') -> cr.substringAfterLast('/').toLongOrNull() ?: -1L
                len > 0 -> len
                else -> -1L
            }
            // 只有服务器真的对 Range 请求回了 206 才算支持分段。
            // 有些服务器嘴上写 Accept-Ranges: bytes，实际仍回 200 全量，按分段下必然全失败。
            val acceptRanges = code == 206
            Triple(total, acceptRanges && total > 0, base)
        } catch (_: Throwable) {
            null
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    /** 临时文件必须带条目 id：两个同名文件同时下载时，共用 .part/.parts 会互相写坏 */
    private fun partOf(dir: File, safeName: String, id: Long) = File(dir, "$safeName.$id.part")
    private fun partsOf(dir: File, safeName: String, id: Long) = File(dir, ".$safeName.$id.parts")

    /** 服务器给的名字不可信：去掉路径、控制字符和系统不允许的符号，免得写到下载目录外面 */
    private fun fileName(raw: String, id: Long): String {
        var n = raw.replace('\\', '/').substringAfterLast('/')
        n = n.map { c -> if (c.code < 32 || c in "\u0000:*?\"<>|") '_' else c }.joinToString("")
        n = n.trim().trimEnd('.')
        if (n.isEmpty() || n == "." || n == "..") n = "文件_$id"
        // 文件系统限制的是 255 字节不是 255 字符；中文名 take(180) 会变 540 字节直接写失败
        if (n.toByteArray(Charsets.UTF_8).size <= 180) return n
        val ext = if (n.contains('.')) "." + n.substringAfterLast('.') else ""
        var base = n.substringBeforeLast('.', n)
        while (base.isNotEmpty() && (base + ext).toByteArray(Charsets.UTF_8).size > 180) base = base.dropLast(1)
        return base.ifBlank { "文件_$id" } + ext
    }

    private fun start(ctx: Context, item: DlItem, cookie: String?, ua: String?) {
        val appCtx = ctx.applicationContext
        // 连点「重试」时列表状态还没上屏，第二次仍读到 WAIT，会为同一个 .part 起第二个写入协程，
        // 两个流交错写同一文件、各自达标后都改名成正式文件——文件已损坏还被标已完成（BUG-34）
        // 旧任务先 join 再开新的：只 cancel 不等的窗口里，旧协程还在 read()，
        // 醒来后会和新任务交错写同一个 .part（BUG-22）
        val old = jobs.remove(item.id)
        old?.cancel()
        val job = scope.launch {
            old?.join()
            val dir = dirOf(appCtx)
            val safeName = fileName(item.name, item.id)
            val part = partOf(dir, safeName, item.id)
            val partsDir = partsOf(dir, safeName, item.id)
            try {
                update(item.id) { it.copy(status = DlItem.RUN, err = null) }

                // 把所有候选地址都探一遍：能用的留成一个列表，下的时候哪个 5xx/断了就换下一个
                val bases = ArrayList<String>()
                var total = -1L
                var ranges = false
                for (cand in DownloadMirror.candidates(item.url)) {
                    if (!isActive) return@launch
                    val p = probe(cand, if (cand == item.url) cookie else null, ua, if (cand == item.url) item.referer else null) ?: continue
                    bases.add(cand)
                    if (total <= 0) total = p.first
                    if (p.second) ranges = true
                    if (bases.size >= 4) break
                }
                if (bases.isEmpty()) {
                    update(item.id) {
                        it.copy(
                            status = DlItem.FAIL,
                            err = "下载地址连不上（镜像和直连都试过了）。如果这个文件必须登录 GitHub 才能下，镜像也用不了，得先在浏览器登录再下。"
                        )
                    }
                    save(appCtx)
                    return@launch
                }

                val want = DownloadMirror.threads()
                val threads = if (ranges && total >= SEGMENT_MIN) {
                    want.coerceAtMost((total / (256L * 1024)).toInt().coerceAtLeast(1))
                } else 1
                update(item.id) {
                    it.copy(
                        total = total,
                        threads = threads,
                        viaMirror = if (bases[0] != item.url) bases[0] else null
                    )
                }

                if (threads > 1) {
                    try {
                        downloadSegmented(appCtx, item, bases, total, threads, partsDir, dir, safeName, cookie, ua)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        // 分段中途被服务器掐断：清掉临时分段，退回单连接续传，不能直接判失败
                        try { partsDir.deleteRecursively() } catch (_: Throwable) {}
                        try { part.delete() } catch (_: Throwable) {}
                        update(item.id) { it.copy(done = 0L, threads = 1) }
                        downloadSingle(appCtx, item, bases, part, dir, safeName, cookie, ua)
                    }
                } else {
                    downloadSingle(appCtx, item, bases, part, dir, safeName, cookie, ua)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // 用户取消：状态由 cancel() 写
            } catch (e: Throwable) {
                val msg = e.message ?: e.javaClass.simpleName
                update(item.id) {
                    it.copy(status = DlItem.FAIL, err = "下载中断：$msg（点重试接着下）")
                }
                save(appCtx)
            } finally {
                // 双参版本：只移除自己，避免把用户随后重试注册的新任务从表里删掉，
                // 导致新任务的「取消」按钮彻底失效（BUG-22）
                coroutineContext[kotlinx.coroutines.Job]?.let { self -> jobs.remove(item.id, self) }
            }
        }
        jobs[item.id] = job
    }

    private suspend fun downloadSegmented(
        ctx: Context,
        item: DlItem,
        bases: List<String>,
        total: Long,
        n: Int,
        partsDir: File,
        dir: File,
        safeName: String,
        cookie: String?,
        ua: String?
    ) {
        partsDir.mkdirs()
        val segSize = total / n
        val done = AtomicLong(0)
        var lastUpdate = 0L

        fun report() {
            val now = System.currentTimeMillis()
            if (now - lastUpdate > 300) {
                lastUpdate = now
                val d = done.get()
                update(item.id) { it.copy(done = d, total = total, status = DlItem.RUN) }
            }
        }

        coroutineScope {
            val segJobs = (0 until n).map { i ->
                launch(Dispatchers.IO) {
                    val start = i.toLong() * segSize
                    val end = if (i == n - 1) total - 1 else (i + 1).toLong() * segSize - 1
                    val need = end - start + 1
                    val f = File(partsDir, "p$i")
                    if (f.exists() && f.length() == need) {
                        done.addAndGet(need)
                        report()
                        return@launch
                    }
                    if (f.exists()) f.delete()

                    var lastErr: Throwable? = null
                    // 一段最多两轮；每轮把候选镜像挨个试过去（某个镜像 503 就换下一个）
                    for (attempt in 1..2) {
                        for (base in bases) {
                            if (!isActive) return@launch
                            var conn: HttpURLConnection? = null
                            var got = 0L
                            try {
                                conn = open(base, if (base == item.url) cookie else null, ua, "bytes=$start-$end", if (base == item.url) item.referer else null)
                                val code = conn.responseCode
                                if (code != 206) throw IllegalStateException("分段请求返回 HTTP $code")
                                // 分段同样要核对起点：镜像无视 Range 却回 206 时，每段都从 0 开始，
                                // 段内容会重复 n 遍并最终被标为「下载完成」（BUG-13）
                                val crStart = conn.getHeaderField("Content-Range")
                                    ?.substringAfter("bytes", "")?.trim()
                                    ?.substringBefore('-')?.trim()?.toLongOrNull()
                                if (crStart != null && crStart != start)
                                    throw IllegalStateException("这一段起点不对（服务器从 $crStart 开始）")
                                conn.inputStream.use { input ->
                                    BufferedOutputStream(FileOutputStream(f), 64 * 1024).use { out ->
                                        val buf = ByteArray(64 * 1024)
                                        while (isActive) {
                                            val r = input.read(buf)
                                            if (r <= 0) break
                                            out.write(buf, 0, r)
                                            got += r
                                            done.addAndGet(r.toLong())
                                            report()
                                        }
                                    }
                                }
                                if (f.length() != need) throw IllegalStateException("这一段只拿到 ${f.length()}/$need")
                                return@launch
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                lastErr = e
                                done.addAndGet(-got)
                                got = 0
                                f.delete()
                            } finally {
                                try { conn?.disconnect() } catch (_: Throwable) {}
                            }
                        }
                    }
                    throw lastErr ?: IllegalStateException("这一段的地址都不通")
                }
            }
            segJobs.joinAll()
        }

        // 合段：每一步都要响应取消，否则用户点取消后合段继续跑，最后还会把状态写成 DONE。
        // 合并先写临时文件、成功后再落到正式名：以前直接写正式名，中途失败/取消会在下载目录里
        // 留下一个「看起来下完了」的半截文件（BUG-27）
        val mergeTmp = File(dir, ".$safeName.${item.id}.merging")
        runCatching { mergeTmp.delete() }
        try {
            RandomAccessFile(mergeTmp, "rw").use { raf ->
                for (i in 0 until n) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val f = File(partsDir, "p$i")
                    if (!f.exists()) throw IllegalStateException("第 ${i + 1} 段没下完")
                    // 分块拷贝，不把整段读进内存（大文件分段后一段也可能几十 MB）
                    java.io.FileInputStream(f).use { ins ->
                        val buf = ByteArray(256 * 1024)
                        while (true) {
                            kotlinx.coroutines.currentCoroutineContext().ensureActive()
                            val r = ins.read(buf)
                            if (r <= 0) break
                            raf.write(buf, 0, r)
                        }
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            runCatching { mergeTmp.delete() }
            throw e
        } catch (e: Throwable) {
            // 磁盘满 / 单段损坏：临时文件一起清掉，绝不留半截正式文件
            runCatching { mergeTmp.delete() }
            throw e
        }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val size = mergeTmp.length()
        if (size != total) {
            runCatching { mergeTmp.delete() }
            update(item.id) {
                it.copy(status = DlItem.FAIL, done = size, total = total, err = "合并后大小不对（$size/$total），点重试重新下")
            }
            save(ctx)
            return
        }
        val target = unique(dir, safeName)
        if (!mergeTmp.renameTo(target)) {
            runCatching { mergeTmp.delete() }
            update(item.id) {
                it.copy(status = DlItem.FAIL, done = size, total = total, err = "合并完成后改名失败，点重试重新下")
            }
            save(ctx)
            return
        }
        partsDir.deleteRecursively()
        // 之前单线程阶段留下的 .part（探测失败后重试改走分段时最常见），一并清掉
        runCatching { partOf(dir, safeName, item.id).delete() }
        update(item.id) {
            it.copy(status = DlItem.DONE, done = total, total = total, path = target.absolutePath, err = null)
        }
        save(ctx)
        try { com.rogan.cloudmail.ui.AppState.markDataChanged() } catch (_: Throwable) {}
        DownloadNotify.done(ctx, item.copy(status = DlItem.DONE, done = total, total = total, path = target.absolutePath))
    }

    private suspend fun downloadSingle(
        ctx: Context,
        item: DlItem,
        bases: List<String>,
        part: File,
        dir: File,
        safeName: String,
        cookie: String?,
        ua: String?
    ) {
        var lastReason = "下载失败"
        for (base in bases) {
            if (!kotlinx.coroutines.currentCoroutineContext().isActive) return
            var conn: HttpURLConnection? = null
            var existing = if (part.exists()) part.length() else 0L
            // 本候选是否已经为了「服务器不按断点续传」而就地重开过一次，避免死循环
            var retriedFromHead = false
            try {
                conn = open(base, if (base == item.url) cookie else null, ua,
                    if (existing > 0) "bytes=$existing-" else null,
                    if (base == item.url) item.referer else null,
                    if (existing > 0) item.etag else null)
                var code = conn.responseCode
                if (code == 416) {
                    part.delete(); existing = 0
                    conn.disconnect()
                    conn = open(base, if (base == item.url) cookie else null, ua, null, if (base == item.url) item.referer else null)
                    code = conn.responseCode
                }
                if (code !in 200..299) {
                    lastReason = when (code) {
                        401, 403 -> "服务器不让下（HTTP $code，可能要登录或链接已过期）"
                        404 -> "链接失效了（HTTP 404）"
                        in 500..599 -> "对方服务器出错（HTTP $code）"
                        else -> "下载被拒绝（HTTP $code）"
                    }
                    // 要登录/文件不存在：换镜像也没用，直接停
                    if (code == 401 || code == 403 || code == 404) break
                    continue
                }
                if (code == 206 && existing > 0) {
                    // 续传必须核对服务器真的从断点开始给数据：有些镜像/代理无视 Range，
                    // 依然从头返回 206，直接 append 会把前半段重复写进去，文件变大且内容错乱（BUG-13）
                    val start = conn.getHeaderField("Content-Range")
                        ?.substringAfter("bytes", "")?.trim()?.substringBefore('-')?.trim()?.toLongOrNull()
                    if (start == null || start != existing) {
                        // 206 却没给 Content-Range，或给的起点不等于本地断点：都当作「这段数据不可信」。
                        // 以前直接 continue，单候选（非 GitHub 直链）时就此结束 → 文案承诺「已从头重新下载」
                        // 但实际什么都没下，用户还得手动再点一次重试（BUG-20）
                        part.delete(); existing = 0
                        lastReason = "服务器没有按断点续传，已从头重新下载"
                        if (retriedFromHead) continue
                        retriedFromHead = true
                        conn.disconnect()
                        conn = open(base, if (base == item.url) cookie else null, ua, null,
                            if (base == item.url) item.referer else null)
                        code = conn.responseCode
                        if (code !in 200..299) {
                            lastReason = "从头重新下载失败（HTTP $code）"
                            continue
                        }
                    }
                }
                if (code == 200 && existing > 0) {
                    part.delete(); existing = 0
                }
                val len = conn.contentLengthLong
                val total = if (len > 0) existing + len else -1L
                // 记住这次响应代表的文件版本，下次续传用它（BUG-30）
                val ver = conn.getHeaderField("ETag") ?: conn.getHeaderField("Last-Modified")
                update(item.id) { it.copy(status = DlItem.RUN, total = total, done = existing, threads = 1,
                    etag = ver ?: it.etag) }
                var done = existing
                var last = 0L
                conn.inputStream.use { input ->
                    FileOutputStream(part, code == 206).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (!kotlinx.coroutines.currentCoroutineContext().isActive) {
                                throw kotlinx.coroutines.CancellationException("已取消")
                            }
                            val r = input.read(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                            done += r
                            val now = System.currentTimeMillis()
                            if (now - last > 280) {
                                last = now
                                val d = done
                                update(item.id) { it.copy(done = d, total = total) }
                            }
                        }
                    }
                }
                if (total > 0 && done < total) {
                    // 连接干净关闭（read 返回 -1）时不能把已下好的断点整段删掉：
                    // 与读超时/重置路径（保留 .part 可续传）保持一致，下一轮按新断点接着下（BUG-29）
                    lastReason = "只下到 $done/$total 字节就断了，点重试接着下"
                    continue
                }
                // 服务器回 200 但一个字节都没给（防盗链、链接过期、需要登录）：绝不能标成「已完成」
                if (part.length() <= 0L) {
                    part.delete()
                    lastReason = "服务器返回了空文件（0 字节），链接可能已失效或需要登录"
                    continue
                }
                val target = unique(dir, safeName)
                if (!part.renameTo(target)) {
                    // 不直接 copyTo 目标：失败会把最终文件名写成半截文件
                    val ok = AtomicWrite.write(target) { out -> part.inputStream().use { it.copyTo(out) } }
                    if (!ok || target.length() != part.length()) {
                        try { target.delete() } catch (_: Throwable) {}
                        lastReason = "写入最终文件失败，临时文件保留可重试"
                        continue
                    }
                    part.delete()
                }
                // 落最终文件后、写 DONE 前再查一次：用户可能在 rename 的瞬间点了取消，
                // 之前这里会无条件写 DONE，把「已取消」覆盖成「下载完成」
                if (!kotlinx.coroutines.currentCoroutineContext().isActive) {
                    runCatching { target.delete() }
                    throw kotlinx.coroutines.CancellationException("已取消")
                }
                update(item.id) {
                    it.copy(
                        status = DlItem.DONE, done = done, total = if (total > 0) total else done,
                        path = target.absolutePath,
                        err = if (total <= 0) "服务器没给文件长度，无法确认是否完整；打不开就点重试" else null
                    )
                }
                save(ctx)
                try { com.rogan.cloudmail.ui.AppState.markDataChanged() } catch (_: Throwable) {}
                DownloadNotify.done(ctx, item.copy(
                    status = DlItem.DONE, done = done, total = if (total > 0) total else done,
                    path = target.absolutePath,
                    err = if (total <= 0) "服务器没给文件长度，无法确认是否完整" else null
                ))
                return
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastReason = "下载中断：${e.message ?: e.javaClass.simpleName}"
            } finally {
                try { conn?.disconnect() } catch (_: Throwable) {}
            }
        }
        update(item.id) { it.copy(status = DlItem.FAIL, err = "$lastReason（点重试再下）") }
        save(ctx)
    }

    /** 网页 JS 现场生成的文件（blob:) 已经落盘，补一条“已完成”记录 */
    fun addLocalFile(ctx: Context, file: File, mime: String, fromUrl: String = "") {
        ensureLoaded(ctx)
        // 空文件不进下载记录：以前会把 0 字节记成「已完成」，用户以为下好了
        if (!file.exists() || file.length() <= 0L) return
        val id = seq.getAndIncrement()
        val item = DlItem(
            id = id, url = fromUrl, name = file.name, mime = mime,
            total = file.length(), done = file.length(),
            status = DlItem.DONE, path = file.absolutePath
        )
        val add = {
            if (list.none { it.id == item.id }) list.add(0, item)
            save(ctx)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) add() else main.post(add)
    }

    fun remove(ctx: Context, id: Long, deleteFile: Boolean) {
        ensureLoaded(ctx)
        jobs.remove(id)?.cancel()
        val d = list.firstOrNull { it.id == id }
        if (deleteFile && d?.path != null) {
            try { File(d.path).delete() } catch (_: Throwable) {}
        }
        if (d != null) {
            val dir = dirOf(ctx)
            val safe = fileName(d.name, d.id)
            try { partOf(dir, safe, d.id).delete() } catch (_: Throwable) {}
            try { partsOf(dir, safe, d.id).deleteRecursively() } catch (_: Throwable) {}
        }
        main.post {
            list.removeAll { it.id == id }
            save(ctx)
        }
    }

    fun rename(ctx: Context, id: Long, newName: String): String? {
        ensureLoaded(ctx)
        val d = list.firstOrNull { it.id == id } ?: return "记录不见了"
        val raw = newName.trim()
        if (raw.isEmpty()) return "名字不能是空的"
        // 下载中改名会删掉正在写入的 .part/.parts：进度全丢、最终文件名与记录不一致（BUG-14）
        if (d.status == DlItem.RUN || d.status == DlItem.WAIT) {
            return "下载中不能改名，请先取消下载或等它下完"
        }
        val name = NameSanitizer.file(raw, "未命名", 180)
        if (name != raw) return "名字里不能有 /、.. 或系统不允许的符号，请换一个"
        val old = d.path?.let { File(it) }
        if (d.status == DlItem.DONE && old != null && old.exists()) {
            val target = File(old.parentFile, name)
            if (target.exists() && target.absolutePath != old.absolutePath) return "这个名字已经有一个文件了，换一个"
            if (!old.renameTo(target)) return "改名失败：系统不让改这个文件"
            update(id) { it.copy(name = name, path = target.absolutePath) }
        } else {
            update(id) { it.copy(name = name) }
        }
        // 临时文件名是按旧名字派生的：改名后必须顺手把旧的 .part/.parts 删掉，
        // 否则之后按新名字清理永远找不到它们（BUG-27）
        val dlDir = dirOf(ctx)
        val oldSafe = fileName(d.name, id)
        runCatching { partOf(dlDir, oldSafe, id).delete() }
        runCatching { partsOf(dlDir, oldSafe, id).deleteRecursively() }
        save(ctx)
        return null
    }

    fun clearFinished(ctx: Context) {
        ensureLoaded(ctx)
        val gone = list.filter { it.finished }.map { it.id }.toSet()
        main.post {
            list.removeAll { it.id in gone }
            save(ctx)
        }
    }
}
