package com.rogan.cloudmail.data

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 一条浏览记录：网址 + 网页标题 + 时间 */
data class HistItem(
    val url: String,
    val title: String,
    val time: Long
)

/**
 * 浏览历史：网页里真正打开过的 http/https 页面都记一笔。
 * 能单条删、能全清、点一条就回到那个页面。
 */
object BrowseHistory {

    val list = mutableStateListOf<HistItem>()
    private var loaded = false
    private const val MAX = 300
    // 磁盘写不能占主线程：每次打开网页都同步写 JSON，列表滑动/返回会卡一下
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "browse-history").apply { isDaemon = true }
    }

    private fun file(ctx: Context) = File(ctx.filesDir, "browse_history.json")

    /** 进程启动时就把历史读进内存（后台线程），别等第一次打开网页在
     *  onPageStarted 里同步 readText + JSON 解析（低端机首帧可感知）（BUG-46） */
    fun preload(ctx: Context) {
        io.execute { runCatching { ensureLoaded(ctx.applicationContext) } }
    }

    @Synchronized
    fun ensureLoaded(ctx: Context) {
        if (loaded) return
        loaded = true
        try {
            val f = file(ctx)
            if (!f.exists()) return
            val arr = JSONArray(f.readText())
            val out = ArrayList<HistItem>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val u = o.optString("url")
                if (u.isBlank()) continue
                out += HistItem(u, o.optString("title"), o.optLong("time"))
            }
            list.clear()
            list.addAll(out.sortedByDescending { it.time })
        } catch (_: Throwable) {
        }
    }

    private fun save(ctx: Context) {
        try {
            // 先在主线程拍快照（list 只能在主线程读），磁盘写排到后台单线程，保证顺序
            val arr = JSONArray()
            list.take(MAX).forEach { h ->
                arr.put(JSONObject().apply {
                    put("url", h.url); put("title", h.title); put("time", h.time)
                })
            }
            val text = arr.toString()
            val f = file(ctx)
            io.execute { runCatching { AtomicWrite.text(f, text) } }
        } catch (_: Throwable) {
        }
    }

    /** 打开一个页面就记一条；同一个地址不重复堆，改成提到最前面并更新时间 */
    fun record(ctx: Context, url: String) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        ensureLoaded(ctx)
        val i = list.indexOfFirst { it.url == url }
        val old = if (i >= 0) list[i] else null
        val item = HistItem(url, old?.title ?: url, System.currentTimeMillis())
        if (i >= 0) list.removeAt(i)
        list.add(0, item)
        while (list.size > MAX) list.removeAt(list.size - 1)
        save(ctx)
    }

    /** 网页标题到了就补上，列表里看标题比看一长串网址舒服 */
    fun updateTitle(ctx: Context, url: String?, title: String?) {
        if (url.isNullOrBlank() || title.isNullOrBlank()) return
        ensureLoaded(ctx)
        val i = list.indexOfFirst { it.url == url }
        if (i < 0) return
        if (list[i].title == title) return
        list[i] = list[i].copy(title = title)
        save(ctx)
    }

    fun remove(ctx: Context, url: String) {
        ensureLoaded(ctx)
        list.removeAll { it.url == url }
        save(ctx)
    }

    fun clear(ctx: Context) {
        ensureLoaded(ctx)
        list.clear()
        save(ctx)
    }
}
