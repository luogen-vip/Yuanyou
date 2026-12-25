package com.rogan.cloudmail.data

import java.net.URLEncoder

/**
 * 搜索框里的「意图」识别：
 *  - https://… / http://… / 裸域名      → 直接当网址打开
 *  - s:关键词、搜索:关键词、search:关键词 → 默认搜索引擎
 *  - 百度:关键词、bd:关键词、bing:…      → 指定引擎（中英文、拼音、加“搜索/浏览器”都认）
 *  - https://某站/search?q=:关键词       → 直接把关键词接到这个地址后面
 *  - 自定义引擎名:关键词                 → 用自定义地址（%s 或直接追加）
 * 冒号支持中文「：」和英文「:」；冒号后开头空格自动忽略。
 * 命中前缀时也可以继续本地搜索：本地有同名文件就同时提示，让用户选。
 */
object SearchIntent {

    data class Engine(
        val key: String,
        val label: String,
        /** %s 会被替换成编码后的关键词 */
        val template: String,
        val aliases: List<String>,
        val custom: Boolean = false
    )

    sealed class Result {
        data class Url(val url: String, val shown: String) : Result()
        data class Search(val engine: Engine, val keyword: String, val url: String) : Result()
    }

    // ---------- 内置引擎 ----------
    private val BUILTIN = listOf(
        Engine("baidu", "百度", "https://www.baidu.com/s?wd=%s", listOf("baidu", "bd", "百度", "度娘")),
        Engine("bing", "必应", "https://www.bing.com/search?q=%s", listOf("bing", "biying", "必应", "bing搜索")),
        Engine("sogou", "搜狗", "https://www.sogou.com/web?query=%s", listOf("sogou", "sougou", "搜狗")),
        Engine("360", "360", "https://www.so.com/s?q=%s", listOf("360", "so", "360搜索", "好搜")),
        Engine("google", "谷歌", "https://www.google.com/search?q=%s", listOf("google", "guge", "谷歌", "goog")),
        Engine("duckduckgo", "DuckDuckGo", "https://duckduckgo.com/?q=%s", listOf("duckduckgo", "duck", "ddg")),
        Engine("yahoo", "雅虎", "https://search.yahoo.com/search?p=%s", listOf("yahoo", "yahu", "雅虎")),
        Engine("bilibili", "B站", "https://search.bilibili.com/all?keyword=%s", listOf("b站", "bilibili", "哔哩", "哔哩哔哩", "bili")),
        Engine("douyin", "抖音", "https://www.douyin.com/search/%s", listOf("抖音", "douyin", "dy")),
        Engine("kuaishou", "快手", "https://www.kuaishou.com/search/video?searchKey=%s", listOf("快手", "kuaishou", "ks")),
        Engine("youtube", "YouTube", "https://www.youtube.com/results?search_query=%s", listOf("youtube", "yt", "油管")),
        Engine("github", "GitHub", "https://github.com/search?q=%s", listOf("github", "gh", "git")),
        Engine("gitee", "Gitee", "https://search.gitee.com/?q=%s", listOf("gitee", "码云")),
        Engine("stackoverflow", "Stack Overflow", "https://stackoverflow.com/search?q=%s", listOf("stackoverflow", "so搜索", "stack")),
        Engine("npm", "NPM", "https://www.npmjs.com/search?q=%s", listOf("npm")),
        Engine("pypi", "PyPI", "https://pypi.org/search/?q=%s", listOf("pypi", "pip")),
        Engine("bingimage", "必应图片", "https://www.bing.com/images/search?q=%s", listOf("bing图", "必应图片", "图片搜索")),
        Engine("pixiv", "Pixiv", "https://www.pixiv.net/search.php?word=%s", listOf("pixiv", "p站")),
        Engine("unsplash", "Unsplash", "https://unsplash.com/s/photos/%s", listOf("unsplash")),
        Engine("wiki", "维基百科", "https://zh.wikipedia.org/w/index.php?search=%s", listOf("wiki", "wikipedia", "维基", "维基百科")),
        Engine("cnki", "知网", "https://kns.cnki.net/kns8s/defaultresult/index?kw=%s", listOf("知网", "cnki")),
        Engine("mdn", "MDN", "https://developer.mozilla.org/zh-CN/search?q=%s", listOf("mdn")),
        Engine("taobao", "淘宝", "https://s.taobao.com/search?q=%s", listOf("淘宝", "taobao", "tb")),
        Engine("jd", "京东", "https://search.jd.com/Search?keyword=%s", listOf("京东", "jd")),
        Engine("pdd", "拼多多", "https://mobile.yangkeduo.com/search_result.html?search_key=%s", listOf("拼多多", "pdd")),
        Engine("netease", "网易云音乐", "https://music.163.com/#/search/m/?s=%s", listOf("网易云", "网易云音乐", "163")),
        Engine("qqmusic", "QQ音乐", "https://i.y.qq.com/n2/m/search/index.html?query=%s", listOf("qq音乐", "qqmusic")),
        Engine("zhihu", "知乎", "https://www.zhihu.com/search?type=content&q=%s", listOf("知乎", "zhihu")),
        Engine("weibo", "微博", "https://m.weibo.cn/search?containerid=100103type%3D1%26q%3D%s", listOf("微博", "weibo")),
        Engine("douban", "豆瓣", "https://www.douban.com/search?q=%s", listOf("豆瓣", "douban")),
        Engine("weixin", "微信", "https://weixin.sogou.com/weixin?type=2&query=%s", listOf("微信", "weixin", "搜一搜")),
        Engine("amap", "高德地图", "https://www.amap.com/search?query=%s", listOf("高德", "高德地图", "amap")),
        Engine("bdmap", "百度地图", "https://map.baidu.com/search/%s", listOf("百度地图", "bdmap"))
    )

    // 这些后缀既是别名也算“搜索”的同义词
    private val SEARCH_SUFFIX = listOf("搜索", "浏览器", "search", "搜", "检索")

    fun builtin(): List<Engine> = BUILTIN

    // 被用户“删掉”的内置引擎（只是隐藏，随时可恢复默认）
    fun hiddenKeys(): Set<String> =
        Prefs.uiString("search_hidden_engines", "").split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    fun hideEngine(key: String) {
        val s = hiddenKeys().toMutableSet().apply { add(key) }
        Prefs.setUiString("search_hidden_engines", s.joinToString(","))
    }

    fun restoreAllEngines() = Prefs.setUiString("search_hidden_engines", "")

    fun visibleBuiltin(): List<Engine> = BUILTIN.filter { it.key !in hiddenKeys() }

    fun defaultEngineKey(): String = Prefs.uiString("search_default_engine", "baidu").ifBlank { "baidu" }

    fun setDefaultEngine(key: String) = Prefs.setUiString("search_default_engine", key)

    /** 自定义引擎：每行 “名字|地址模板”，地址里用 %s 表示关键词位置；不写 %s 就追加到末尾 */
    fun customEngines(): List<Engine> {
        val raw = Prefs.uiString("search_custom_engines", "")
        if (raw.isBlank()) return emptyList()
        return raw.split("\n").mapNotNull { line ->
            // 模板 URL 本身可能带 |（少数站点参数/正则），只按第一个竖线分名字和地址
            val parts = line.split("|", limit = 2)
            if (parts.size < 2) return@mapNotNull null
            val name = parts[0].trim()
            val tpl = parts[1].trim()
            if (name.isEmpty() || tpl.isEmpty()) return@mapNotNull null
            Engine("custom:" + name, name, tpl, listOf(name), custom = true)
        }
    }

    fun saveCustomEngines(list: List<Engine>) {
        val text = list.filter { it.custom }.joinToString("\n") { it.label + "|" + it.template }
        Prefs.setUiString("search_custom_engines", text)
    }

    fun allEngines(): List<Engine> = visibleBuiltin() + customEngines()

    fun engineByKey(key: String): Engine? =
        allEngines().firstOrNull { it.key == key } ?: allEngines().firstOrNull { it.key == "baidu" }

    fun defaultEngine(): Engine = engineByKey(defaultEngineKey()) ?: BUILTIN[0]

    /** 设置里给用户随手选的常用几个 */
    fun quickPicks(): List<Engine> = listOf("baidu", "bing", "sogou", "360", "google", "douyin", "bilibili", "github")
        .mapNotNull { k -> BUILTIN.firstOrNull { it.key == k } }

    // ---------- 解析 ----------
    private fun enc(s: String): String = try { URLEncoder.encode(s, "UTF-8") } catch (_: Throwable) { s }

    private fun looksLikeHost(s: String): Boolean {
        val t = s.trim()
        if (t.isEmpty() || t.contains(' ')) return false
        if (t.startsWith("/") || t.startsWith("file:")) return false
        val host = t.substringBefore('/').substringBefore('?')
        if (!host.contains('.')) return false
        val tld = host.substringAfterLast('.')
        return tld.length in 2..24 && tld.all { it.isLetter() }
    }

    /** 前缀候选：去掉“搜索/浏览器/search”等后缀后再比对 */
    private fun stripSuffix(word: String): List<String> {
        val out = ArrayList<String>()
        out.add(word)
        for (suf in SEARCH_SUFFIX) {
            if (word.length > suf.length && word.endsWith(suf, true)) {
                out.add(word.dropLast(suf.length))
            }
        }
        return out
    }

    fun parse(raw: String): Result? {
        val text = raw.trim()
        if (text.isEmpty()) return null

        // 1) 完整网址最高优先
        if (text.startsWith("http://", true) || text.startsWith("https://", true)) {
            val u = text.substringBefore(' ')
            if (!u.contains(' ')) return Result.Url(u, u.substringAfter("://"))
        }
        // 2) 裸域名（www.xxx.com / xxx.com/path）
        if (!text.contains(' ') && looksLikeHost(text)) {
            val host = text.substringBefore('/')
            // 纯文件名形如 a.b（没有 http）也可能是文件，交给上层并列提示，这里只在有 www./路径/常见域名时认定
            val domainLike = host.startsWith("www.", true) || text.contains('/') ||
                host.substringAfterLast('.').lowercase() in setOf(
                    "com", "cn", "net", "org", "io", "me", "tv", "cc", "xyz", "top", "dev", "app",
                    "info", "gov", "edu", "co", "hk", "jp", "us", "uk", "de", "ru", "ai", "so"
                )
            if (domainLike) return Result.Url("https://$text", text)
        }

        // 2.5) 裸域名/本地地址 + 端口：example.com:8080、127.0.0.1:8080
        //     冒号在这里是端口，不是「引擎:关键词」。以前会掉进第 3 步拼成 https://example.com8080（BUG-11）
        // 但「baidu:12345」「tb:88」这类是引擎:关键词，不能被端口分支劫持成网址（BUG-53）
        if (!text.contains(' ') && HOST_PORT.matches(text) &&
            matchEngine(text.substringBefore(':')) == null) {
            return Result.Url("https://$text", text)
        }

        // 3) 前缀:关键词（中文冒号也认）
        val colonIdx = text.indexOfFirst { it == ':' || it == '：' }
        if (colonIdx > 0) {
            val head = text.substring(0, colonIdx).trim()
            val keyword = text.substring(colonIdx + 1).trim()   // 冒号后的开头空格忽略
            if (keyword.isNotEmpty()) {
                // 前缀本身是一个搜索地址（例如 https://www.zhihu.com/search?q=）
                if (head.startsWith("http://", true) || head.startsWith("https://", true) || looksLikeHost(head)) {
                    // startsWith("http") 会把 httpbin.org 这类域名也当成带 scheme，
                    // 拼出没有协议的非法 URL（BUG-53）
                    val base = if (head.startsWith("http://", true) || head.startsWith("https://", true)) head
                    else "https://$head"
                    val url = when {
                        base.contains("%s") -> base.replace("%s", enc(keyword))
                        base.contains('=') -> base + enc(keyword)
                        base.endsWith("?") -> base + enc(keyword)
                        else -> base + enc(keyword)
                    }
                    return Result.Url(url, keyword)
                }
                val engine = matchEngine(head) ?: defaultForKeyword(head)
                if (engine != null) return Result.Search(engine, keyword, buildUrl(engine, keyword))
            }
        }

        // 4) 引擎名 + 空格 + 关键词（只认已知引擎，避免把普通文件名当搜索）
        val sp = text.indexOfFirst { it == ' ' || it == '　' }
        if (sp > 0) {
            val head = text.substring(0, sp).trim()
            val keyword = text.substring(sp + 1).trim()
            if (keyword.isNotEmpty()) {
                val e = matchEngine(head)
                if (e != null) return Result.Search(e, keyword, buildUrl(e, keyword))
            }
        }
        return null
    }

    private val HOST_PORT = Regex(
        // host 必须像主机：含点（域名/IP）或就是 localhost；端口后允许路径与查询串。
        // 以前 [A-Za-z0-9-]* 什么都不要求，且不认 ?query，example.com:8080?a=1 会落回拼接（BUG-53）
        "^(?:localhost|127\\.0\\.0\\.1|[A-Za-z0-9][A-Za-z0-9.\\-]*\\.[A-Za-z0-9]+|\\[[0-9a-fA-F:]+]):\\d{2,5}(?:[/?][^\\s]*)?$")

    private fun defaultForKeyword(head: String): Engine? {
        // 只写「s/搜/搜索/search」时用默认引擎
        val plain = head.lowercase()
        return if (plain in setOf("s", "搜", "搜索", "search", "查", "找")) defaultEngine() else null
    }

    fun matchEngine(head: String): Engine? {
        val names = stripSuffix(head).map { it.lowercase() }
        val engines = allEngines()
        // 自定义优先（用户可以覆盖内置名字）
        engines.firstOrNull { e -> e.custom && e.aliases.any { it.lowercase() in names } }?.let { return it }
        return engines.firstOrNull { e -> e.aliases.any { it.lowercase() in names } }
            ?: engines.firstOrNull { e -> e.label.lowercase() in names }
    }

    fun buildUrl(e: Engine, keyword: String): String {
        val k = enc(keyword)
        return if (e.template.contains("%s")) e.template.replace("%s", k) else e.template + k
    }
}
