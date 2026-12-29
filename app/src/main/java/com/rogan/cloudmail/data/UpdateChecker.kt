package com.rogan.cloudmail.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 检查更新：直接问 GitHub 仓库的最新 Release。
 *
 * 不经过任何中转，用的就是仓库自己的 Release 列表：
 * 只要 GitHub 上挂了新版本（v3.9.xx），这里点一下就能看到。
 * GitHub 在国内可能连不上，这种情况如实报错，不假装「已是最新」。
 */
object UpdateChecker {

    private const val OWNER = "luogen-vip"
    private const val REPO = "Yuanyou"

    data class Release(
        val version: String,      // 3.9.65
        val tag: String,          // v3.9.65
        val notes: String,        // 更新说明（Markdown 原文）
        val apkUrl: String,       // 为空表示这次 Release 没挂 APK
        val apkName: String,
        val apkSize: Long,
        val pageUrl: String       // Release 页面
    )

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    fun currentVersionName(ctx: Context): String = runCatching {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
    }.getOrNull() ?: "0"

    /** 3.9.61 与 3.9.6 → 前者新；不等长时缺的位当 0 */
    fun isNewer(remote: String, current: String): Boolean {
        fun nums(s: String) = s.trim().removePrefix("v").removePrefix("V")
            .split('.', '-', '+')
            .map { it.filter { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val a = nums(remote)
        val b = nums(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    suspend fun latest(): Result<Release> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("https://api.github.com/repos/$OWNER/$REPO/releases/latest")
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Yuanyou-Android")
                .build()
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException(
                        when (resp.code) {
                            404 -> "仓库还没有发布过版本（404）"
                            403 -> "GitHub 拒绝了请求（403），可能是访问过于频繁"
                            else -> "GitHub 返回 ${resp.code}"
                        }
                    )
                }
                val j = JSONObject(body)
                val tag = j.optString("tag_name").ifBlank { j.optString("name") }
                val version = tag.removePrefix("v").removePrefix("V")
                var apkUrl = ""
                var apkName = ""
                var apkSize = 0L
                val arr = j.optJSONArray("assets")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val a = arr.optJSONObject(i) ?: continue
                        val n = a.optString("name")
                        if (n.endsWith(".apk", true) && !n.contains("debug", true)) {
                            apkUrl = a.optString("browser_download_url")
                            apkName = n
                            apkSize = a.optLong("size")
                            break
                        }
                    }
                }
                Release(
                    version = version,
                    tag = tag,
                    notes = j.optString("body").orEmpty(),
                    apkUrl = apkUrl,
                    apkName = apkName,
                    apkSize = apkSize,
                    pageUrl = j.optString("html_url").orEmpty()
                )
            }
        }
    }

    /** 下载到应用自己的目录（不打扰系统下载列表），完成后交给系统安装器 */
    suspend fun download(ctx: Context, url: String, name: String, onProgress: (Int) -> Unit): File =
        withContext(Dispatchers.IO) {
            val dir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "update").apply { mkdirs() }
            // 清理上一版留下的安装包，避免几份 19MB 堆着
            dir.listFiles()?.forEach { if (it.name != name) runCatching { it.delete() } }
            val out = File(dir, name.ifBlank { "yuanyou-update.apk" })
            val req = Request.Builder().url(url).header("User-Agent", "Yuanyou-Android").build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("下载失败：HTTP ${resp.code}")
                val total = resp.body?.contentLength() ?: 0L
                val tmp = File(dir, "tmp.download")
                tmp.outputStream().use { os ->
                    resp.body?.byteStream()?.use { ins ->
                        val buf = ByteArray(64 * 1024)
                        var read: Int
                        var done = 0L
                        var lastPct = -1
                        while (true) {
                            read = ins.read(buf)
                            if (read <= 0) break
                            os.write(buf, 0, read)
                            done += read
                            if (total > 0) {
                                val pct = (done * 100 / total).toInt()
                                if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                            }
                        }
                    }
                }
                if (out.exists()) out.delete()
                if (!tmp.renameTo(out)) {
                    tmp.copyTo(out, overwrite = true)
                    tmp.delete()
                }
                out
            }
        }
}
