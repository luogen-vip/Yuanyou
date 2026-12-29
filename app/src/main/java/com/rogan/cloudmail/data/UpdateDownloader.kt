package com.rogan.cloudmail.data

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.rogan.cloudmail.service.UpdateService
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/**
 * 更新包的下载状态与入口。
 *
 * 真正干活的是 [UpdateService]（前台服务）：这里只保存进度、记录已下好的包、
 * 提供几个可替换的下载通道，供 UI 显示进度与「点一下安装」。
 * UI 对外只说「正在下载 N%」，不解释走了哪个通道、开几条连接。
 */
object UpdateDownloader {

    enum class Phase { IDLE, RUNNING, DONE, FAILED }

    data class St(
        val phase: Phase = Phase.IDLE,
        val version: String = "",
        val done: Long = 0L,
        val total: Long = 0L,
        val error: String = "",
        val path: String = "",
        val name: String = ""
    ) {
        val pct: Int get() = if (total > 0) ((done * 100 / total).toInt()).coerceIn(0, 100) else 0
        val running: Boolean get() = phase == Phase.RUNNING
    }

    val st = MutableStateFlow(St())

    // ------------------------------------------------------------------ 通道

    /**
     * 同一个 GitHub 发行包地址，可以换几种前缀去取。
     * 手机网络对 github.com 的可达性差别很大，所以这里只给候选，
     * 具体用哪个由 [UpdateService] 下载前实测决定，失败自动换下一个。
     */
    fun mirrors(ghUrl: String): List<String> {
        if (ghUrl.isBlank()) return emptyList()
        val list = mutableListOf(ghUrl)
        val prefixes = listOf(
            "https://gh-proxy.com/",
            "https://gh-proxy.org/",
            "https://ghproxy.net/",
            "https://ghfast.top/",
            "https://ghproxy.cc/"
        )
        prefixes.forEach { p ->
            // 有的是「前缀 + 完整地址」，有的要求去掉协议头；两种都放进去，探测时自然筛掉错的
            list.add(p + ghUrl)
            list.add(p + ghUrl.removePrefix("https://").removePrefix("http://"))
        }
        return list.distinct()
    }

    // ------------------------------------------------------------------ 入口

    fun start(ctx: Context, version: String, url: String, name: String, size: Long) {
        val cur = st.value
        if (cur.phase == Phase.RUNNING && cur.version == version) return
        st.value = St(phase = Phase.RUNNING, version = version, total = size)
        val i = Intent(ctx, UpdateService::class.java).apply {
            putExtra(UpdateService.EXTRA_VERSION, version)
            putExtra(UpdateService.EXTRA_URL, url)
            putExtra(UpdateService.EXTRA_NAME, name)
            putExtra(UpdateService.EXTRA_SIZE, size)
        }
        runCatching { ContextCompat.startForegroundService(ctx, i) }
    }

    // ------------------------------------------------------------------ 已下好的包

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("update_state", Context.MODE_PRIVATE)

    fun remember(ctx: Context, s: St) {
        prefs(ctx).edit()
            .putString("version", s.version)
            .putString("path", s.path)
            .putString("name", s.name)
            .putLong("size", s.total)
            .apply()
    }

    /** 上次下好、还没装的包；文件不在了就当没有 */
    fun saved(ctx: Context): St {
        val p = prefs(ctx)
        val path = p.getString("path", "").orEmpty()
        val f = File(path)
        return if (path.isNotBlank() && f.exists() && f.length() > 0) {
            St(
                phase = Phase.DONE,
                version = p.getString("version", "").orEmpty(),
                path = path,
                name = p.getString("name", "").orEmpty(),
                total = f.length(),
                done = f.length()
            )
        } else {
            forget(ctx)
            St()
        }
    }

    /** 安装已下好的包；返回 false 表示安装器没被拉起（多半是没开「安装未知应用」） */
    fun install(ctx: Context, path: String): Boolean =
        FileOps.installApk(ctx, path)

    fun installSaved(ctx: Context): Boolean {
        val s = saved(ctx)
        if (s.path.isBlank()) return false
        return install(ctx, s.path)
    }

    /** 删掉已下载的包与记录（装完、或用户不想装了） */
    fun forget(ctx: Context) {
        val p = prefs(ctx)
        val path = p.getString("path", "").orEmpty()
        if (path.isNotBlank()) runCatching { File(path).delete() }
        p.edit().clear().apply()
        val cur = st.value
        if (cur.phase != Phase.RUNNING) st.value = St()
    }

    /** 应用退出重启后，把「已下好」的状态接着显示出来 */
    fun restore(ctx: Context) {
        if (st.value.phase == Phase.RUNNING) return
        if (st.value.phase == Phase.IDLE) {
            val s = saved(ctx)
            if (s.phase == Phase.DONE) st.value = s
        }
    }
}
