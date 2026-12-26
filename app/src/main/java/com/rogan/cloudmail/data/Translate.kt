package com.rogan.cloudmail.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 翻译引擎（缘由 3.9.41）
 *
 * 设计原则：不绑定任何一家、不需要用户先注册就能用。
 *  - 每个引擎是独立实现，失败自动换下一个（引擎链），任何一个活着就能出译文；
 *  - 默认只走「免密钥」的引擎（MyMemory / Google GTX），国内连不上的自动跳过；
 *  - 想要「不限量 + 国内最稳」可以在设置里填百度翻译开放平台的 appid/密钥（免费不限字符量）；
 *  - 也可以填自建 LibreTranslate / DeepL 密钥。
 * 所有请求都带超时、都做结果校验：永远不会把上游的错误文本当成译文返回。
 */
object Translate {

    /* ---------------- 语言 ---------------- */

    data class Lang(val code: String, val label: String)

    /** 支持的语种（第一项是「自动检测」，只作为源语言使用） */
    val LANGS: List<Lang> = listOf(
        Lang("auto", "自动检测"),
        Lang("zh-CN", "简体中文"),
        Lang("zh-TW", "繁體中文"),
        Lang("en", "英语"),
        Lang("ja", "日语"),
        Lang("ko", "韩语"),
        Lang("fr", "法语"),
        Lang("de", "德语"),
        Lang("es", "西班牙语"),
        Lang("ru", "俄语"),
        Lang("pt", "葡萄牙语"),
        Lang("it", "意大利语"),
        Lang("ar", "阿拉伯语"),
        Lang("th", "泰语"),
        Lang("vi", "越南语"),
        Lang("id", "印尼语"),
        Lang("ms", "马来语"),
        Lang("tr", "土耳其语"),
        Lang("hi", "印地语"),
        Lang("nl", "荷兰语"),
        Lang("pl", "波兰语"),
        Lang("uk", "乌克兰语")
    )

    /** 目标语言候选（去掉「自动检测」） */
    val TARGETS: List<Lang> = LANGS.filter { it.code != "auto" }

    fun langLabel(code: String): String =
        LANGS.firstOrNull { it.code.equals(code, true) }?.label ?: code

    fun isKnown(code: String): Boolean = LANGS.any { it.code.equals(code, true) }

    /* ---------------- 引擎 ---------------- */

    const val E_ICIBA = "iciba"
    const val E_GTX = "gtx"
    const val E_MY = "mymemory"
    const val E_BAIDU = "baidu"
    const val E_DEEPL = "deepl"
    const val E_LIBRE = "libre"

    data class Engine(val id: String, val label: String, val note: String, val needKey: Boolean)

    val ENGINES: List<Engine> = listOf(
        Engine(E_ICIBA, "金山词霸（免密钥）", "免密钥、免额度，国内可直连；中英/日英实测可用，长句质量一般但稳定", false),
        Engine(E_GTX, "Google 翻译（免密钥）", "免密钥；国内网络通常连不上，海外/代理下可用", false),
        Engine(E_MY, "MyMemory（免密钥）", "免密钥；国内可直连，每日有免费字符额度", false),
        Engine(E_BAIDU, "百度翻译开放平台", "需填 appid+密钥；国内最稳，标准版免费不限字符量", true),
        Engine(E_DEEPL, "DeepL", "需填 API 密钥；译文质量最好，国内可直连", true),
        Engine(E_LIBRE, "自建 LibreTranslate", "需填服务地址；自己的服务器，完全可控", true)
    )

    fun engineLabel(id: String): String = ENGINES.firstOrNull { it.id == id }?.label ?: id

    /** 短名：小屏上一行放得下，不被换行截断 */
    fun engineShort(id: String): String = when (id) {
        E_ICIBA -> "金山词霸"
        E_MY -> "MyMemory"
        E_GTX -> "Google"
        E_BAIDU -> "百度翻译"
        E_DEEPL -> "DeepL"
        E_LIBRE -> "LibreTranslate"
        else -> id
    }

    /* ---------------- 偏好 ---------------- */

    fun preferredEngine(): String {
        val v = Prefs.uiString("tr_engine", E_ICIBA)
        return if (ENGINES.any { it.id == v }) v else E_ICIBA
    }

    fun setPreferredEngine(id: String) = Prefs.setUiString("tr_engine", id)

    fun autoTranslate(): Boolean = Prefs.getBool("tr_auto", false)

    fun setAutoTranslate(on: Boolean) = Prefs.setBool("tr_auto", on)

    /** 网页自动翻译：外语网页一加载完就翻成默认译文语言 */
    fun webAuto(): Boolean = Prefs.getBool("tr_web_auto", true)
    fun setWebAuto(on: Boolean) = Prefs.setBool("tr_web_auto", on)

    fun defaultTarget(): String {
        val v = Prefs.uiString("tr_target", "zh-CN")
        return if (isKnown(v) && v != "auto") v else "zh-CN"
    }

    fun setDefaultTarget(code: String) = Prefs.setUiString("tr_target", code)

    /** 译文/双语 的默认显示方式：0=只显示译文 1=原文与译文对照 */
    fun bilingual(): Boolean = Prefs.getBool("tr_bilingual", false)
    fun setBilingual(on: Boolean) = Prefs.setBool("tr_bilingual", on)

    fun cfg(key: String): String = Prefs.uiString(key, "")
    fun setCfg(key: String, v: String) = Prefs.setUiString(key, v.trim())

    fun myEmail(): String = cfg("tr_my_email")
    fun baiduAppId(): String = cfg("tr_baidu_appid")
    fun baiduKey(): String = cfg("tr_baidu_key")
    fun deeplKey(): String = cfg("tr_deepl_key")
    fun libreUrl(): String = cfg("tr_libre_url")
    fun libreKey(): String = cfg("tr_libre_key")

    /** 该引擎此刻是否具备调用条件 */
    fun configured(id: String): Boolean = when (id) {
        E_ICIBA, E_GTX, E_MY -> true
        E_BAIDU -> baiduAppId().isNotBlank() && baiduKey().isNotBlank()
        E_DEEPL -> deeplKey().isNotBlank()
        E_LIBRE -> libreUrl().isNotBlank()
        else -> false
    }

    /**
     * 刚失败的引擎短时间内不再排队：连不上的（Google 在国内）不该让每次翻译都等十几秒，
     * 额度用完的也不该每次再撞一次墙。冷却结束后自动恢复，不需要用户手动干预。
     */
    private val downUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun isDown(id: String): Boolean = (downUntil[id] ?: 0L) > System.currentTimeMillis()
    private fun markDown(id: String, ms: Long) { downUntil[id] = System.currentTimeMillis() + ms }
    private fun clearDown(id: String) { downUntil.remove(id) }

    /** 引擎链：首选引擎优先，其余可用的按顺序兜底；全部在冷却里时仍然给一次机会 */
    fun chain(): List<String> {
        val first = preferredEngine()
        val all = ENGINES.map { it.id }.filter { configured(it) }
        if (all.isEmpty()) return emptyList()
        val alive = all.filter { !isDown(it) }
        fun order(list: List<String>) =
            (if (list.contains(first)) listOf(first) else emptyList()) + list.filter { it != first }
        return order(if (alive.isNotEmpty()) alive else all)
    }

    /* ---------------- 结果 ---------------- */

    data class Out(
        val text: String,
        val engine: String,
        /** 引擎报回来的源语言（可能为空） */
        val detected: String,
        /** 本地/引擎检测到的源语言名称，用于「英语→简体中文」这种提示 */
        val fromLabel: String,
        val toCode: String
    )

    class TrException(msg: String) : Exception(msg)

    /* ---------------- 网络 ---------------- */

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    private const val UA =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    private fun get(url: String): String {
        val req = Request.Builder().url(url).header("User-Agent", UA)
            .header("Accept", "application/json,text/plain,*/*").get().build()
        http.newCall(req).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw TrException("HTTP ${r.code}")
            return body
        }
    }

    private fun postForm(url: String, form: Map<String, String>): String {
        val sb = StringBuilder()
        form.forEach { (k, v) ->
            if (sb.isNotEmpty()) sb.append('&')
            sb.append(URLEncoder.encode(k, "UTF-8")).append('=').append(URLEncoder.encode(v, "UTF-8"))
        }
        val req = Request.Builder().url(url).header("User-Agent", UA)
            .post(sb.toString().toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .build()
        http.newCall(req).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw TrException("HTTP ${r.code}")
            return body
        }
    }

    private fun postJson(url: String, json: String, headers: Map<String, String> = emptyMap()): String {
        val b = Request.Builder().url(url).header("User-Agent", UA)
            .header("Content-Type", "application/json")
        headers.forEach { (k, v) -> b.header(k, v) }
        val req = b.post(json.toRequestBody("application/json".toMediaType())).build()
        http.newCall(req).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw TrException("HTTP ${r.code} ${body.take(120)}")
            return body
        }
    }

    /* ---------------- 语言检测（本地，无网络） ---------------- */

    private val FR_HINTS = listOf(" le ", " la ", " les ", " des ", " est ", " vous ", " nous ", " pour ", " avec ", " que ")
    private val DE_HINTS = listOf(" der ", " die ", " das ", " und ", " ist ", " nicht ", " sie ", " mit ", " für ", " ein ")
    private val ES_HINTS = listOf(" el ", " los ", " las ", " que ", " por ", " con ", " para ", " una ", " es ", " su ")
    private val PT_HINTS = listOf(" não ", " você ", " para ", " com ", " uma ", " isso ", " dos ", " das ", " por ", " mais ")
    private val IT_HINTS = listOf(" che ", " non ", " per ", " con ", " una ", " sono ", " questo ", " degli ", " della ", " più ")
    private val ID_HINTS = listOf(" yang ", " dan ", " untuk ", " dengan ", " tidak ", " dari ", " adalah ", " kita ", " saya ", " akan ")
    private val VI_HINTS = listOf(" của ", " và ", " không ", " được ", " trong ", " những ", " người ", " cho ", " với ", " một ")
    private val TR_HINTS = listOf(" ve ", " bir ", " için ", " bu ", " ile ", " olarak ", " daha ", " çok ", " gibi ", " ama ")
    private val NL_HINTS = listOf(" het ", " een ", " van ", " niet ", " zijn ", " voor ", " met ", " dat ", " ook ", " maar ")
    private val PL_HINTS = listOf(" się ", " nie ", " jest ", " oraz ", " dla ", " który ", " jako ", " przez ", " tego ", " także ")

    private fun hit(s: String, hints: List<String>): Int = hints.count { s.contains(it) }

    /** 粗粒度语言检测：只用于决定「要不要自动翻译」和给 MyMemory 提供源语言 */
    fun detect(text: String): String {
        val t = text.take(4000)
        if (t.isBlank()) return "en"
        var han = 0; var kana = 0; var hangul = 0; var cyr = 0; var arab = 0
        var thai = 0; var deva = 0; var latin = 0
        for (ch in t) {
            when {
                ch.code in 0x3040..0x30FF -> kana++
                ch.code in 0xAC00..0xD7AF -> hangul++
                ch.code in 0x4E00..0x9FFF -> han++
                ch.code in 0x0400..0x04FF -> cyr++
                ch.code in 0x0600..0x06FF -> arab++
                ch.code in 0x0E00..0x0E7F -> thai++
                ch.code in 0x0900..0x097F -> deva++
                ch.code in 'a'.code..'z'.code || ch.code in 'A'.code..'Z'.code -> latin++
            }
        }
        if (hangul > 0 && hangul * 4 >= han) return "ko"
        if (kana > 2) return "ja"
        if (han > 0) return "zh-CN"
        if (arab > 0) return "ar"
        if (thai > 0) return "th"
        if (deva > 0) return "hi"
        if (cyr > 0) {
            val low = t.lowercase()
            return if (low.contains('і') || low.contains('ї') || low.contains('є') || low.contains('ґ')) "uk" else "ru"
        }
        if (latin == 0) return "en"
        val s = " " + t.lowercase().replace(Regex("[^\\p{L}]+"), " ") + " "
        // 越南语有大量声调附加符号，先判
        // 'ă'..'ỹ' 整个范围把波兰/土耳其/罗马尼亚/捷克等拉丁扩展字母全算成越南语，
        // 且命中即返回，连斯瓦希里语都会被判 vi。只认越南语特有的声调/字母组合（BUG-37）
        // 只取越南语专用/声调字母：ă â ê ô 与罗马尼亚语、土耳其语共用，不能再当判据
        val viOnly = "ơưạảấầẩẫậắằẳẵặẹẻẽếềểễệỉịọỏốồổỗộớờởỡợụủứừửữựỳỵỷỹ"
        if (t.lowercase().any { it in viOnly } || hit(s, VI_HINTS) >= 2) return "vi"
        val scores = listOf(
            "fr" to hit(s, FR_HINTS), "de" to hit(s, DE_HINTS), "es" to hit(s, ES_HINTS),
            "pt" to hit(s, PT_HINTS), "it" to hit(s, IT_HINTS), "id" to hit(s, ID_HINTS),
            "tr" to hit(s, TR_HINTS), "nl" to hit(s, NL_HINTS), "pl" to hit(s, PL_HINTS)
        )
        val best = scores.maxByOrNull { it.second }!!
        return if (best.second >= 2) best.first else "en"
    }

    /** 语言是否已经是目标语言（用于「不重复翻译同一语种」） */
    fun isAlready(text: String, target: String): Boolean = detect(text) == target

    /* ---------------- 分块 ---------------- */

    /** 按字节上限切块（MyMemory 单次只收 ~500 字节），优先在句末/换行处断开 */
    private fun splitByBytes(text: String, maxBytes: Int): List<String> {
        if (text.toByteArray(Charsets.UTF_8).size <= maxBytes) return listOf(text)
        val out = ArrayList<String>()
        var start = 0
        var lastCut = -1
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val len = Character.charCount(cp)
            i += len
            val bytes = text.substring(start, i).toByteArray(Charsets.UTF_8).size
            if (bytes >= maxBytes) {
                // 优先在最近的句末标点/空白处断开
                var cut = lastCut.takeIf { it > start } ?: (i - 1)
                if (cut <= start) cut = i
                out.add(text.substring(start, cut))
                start = cut
                lastCut = -1
                i = start
                continue
            }
            val c = text[i - 1]
            if (c == '\n' || c == '。' || c == '！' || c == '？' || c == '.' || c == '!' || c == '?' || c == '；' || c == ';') {
                lastCut = i
            }
        }
        if (start < text.length) out.add(text.substring(start))
        return out.filter { it.isNotBlank() }
    }

    /* ---------------- 结果缓存 ---------------- */

    // accessOrder=true 的 LinkedHashMap 本身不是线程安全的：翻译会在多个协程/线程里读写，
    // 并发访问会让链表结构错乱（读取时死循环、CPU 打满）。外面套一层同步包装（BUG-28）
    private val cache = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > 220
        }
    )

    private fun cacheKey(engine: String, src: String, dst: String, text: String) =
        engine + "|" + src + "|" + dst + "|" + text.hashCode()

    /* ---------------- 主入口 ---------------- */

    /**
     * 翻译任意文本。target 为目标语言代码；失败会抛 [TrException]，消息可直接展示给用户。
     */
    suspend fun translate(text: String, target: String, prefer: String? = null): Out {
        val raw = text
        if (raw.isBlank()) throw TrException("没有可翻译的文字")
        val dst = if (isKnown(target) && target != "auto") target else defaultTarget()
        val detected0 = detect(raw)
        // 首选引擎：用户这次点「换成某个引擎」时优先用它，其余照常兜底
        val base = chain()
        val chain = if (prefer != null && base.contains(prefer)) listOf(prefer) + base.filter { it != prefer } else base
        if (chain.isEmpty()) throw TrException("没有可用的翻译引擎，请到「设置 - 翻译」里检查")
        var lastErr = ""
        for (e in chain) {
            try {
                val (s, det) = call(e, raw, detected0, dst)
                val srcName = langLabel(if (det.isBlank()) detected0 else det)
                return Out(s, e, if (det.isBlank()) detected0 else det, srcName, dst)
            } catch (t: Throwable) {
                // 调用方离开页面会取消协程：取消不是「引擎失败」，必须原样抛出，
                // 否则后面每个引擎还会真发一次网络请求（含阻塞 sleep），走了还在耗流量（BUG-19）
                if (t is kotlinx.coroutines.CancellationException) throw t
                lastErr = describe(t, e)
                val m = t.message.orEmpty()
                when {
                    // 连不上/超时：10 分钟内不再排队（Google 在国内就是这种）
                    m.contains("timeout", true) || m.contains("failed to connect", true) ||
                        m.contains("Unable to resolve host", true) || m.contains("连接不上", true) ->
                        markDown(e, 10 * 60_000L)
                    // 免费额度用完：20 分钟后自动再试（额度按天恢复）
                    m.contains("QUOTA", true) || m.contains("额度", true) -> markDown(e, 20 * 60_000L)
                }
            }
        }
        throw TrException(lastErr.ifBlank { "翻译失败：所有引擎都不可用" })
    }

    private fun describe(t: Throwable, engine: String): String {
        val m = t.message.orEmpty()
        val name = engineLabel(engine)
        return when {
            engine == E_MY && m.contains("QUOTA", true) -> "MyMemory 今日免费额度用完了，明天自动恢复；可在设置里换百度翻译（免费不限量）"
            engine == E_MY && m.contains("MYMEMORY WARNING", true) -> "MyMemory 返回告警：$m"
            engine == E_GTX && (m.contains("timeout", true) || m.contains("HTTP 000")) -> "Google 翻译在国内连不上，已自动跳过"
            engine == E_ICIBA && (m.contains("503", true) || m.contains("timeout", true)) -> "金山词霸通道临时繁忙（上游超时），稍等一下再试"
            m.contains("timeout", true) || m.contains("failed to connect", true) || m.contains("Unable to resolve host", true) ->
                "$name 连接不上（网络或该服务不可达）"
            m.startsWith("HTTP") -> "$name 返回 $m"
            else -> "$name：${m.ifBlank { t.javaClass.simpleName }}"
        }
    }

    /** 单个引擎调用，返回 (译文, 引擎检测到的源语言) */
    private suspend fun call(engine: String, text: String, srcHint: String, dst: String): Pair<String, String> =
        withContext(Dispatchers.IO) {
            when (engine) {
                E_ICIBA -> iciba(text, srcHint, dst)
                E_GTX -> gtx(text, dst)
                E_MY -> myMemory(text, srcHint, dst)
                E_BAIDU -> baidu(text, srcHint, dst)
                E_DEEPL -> deepl(text, dst)
                E_LIBRE -> libre(text, srcHint, dst)
                else -> throw TrException("未知引擎 $engine")
            }
        }

    /* ---- 金山词霸（免密钥，经 SimplyTranslate 公共代理） ---- */

    private fun icibaCode(c: String): String = when {
        c.startsWith("zh-CN", true) -> "zh-CN"
        c.startsWith("zh-TW", true) -> "zh-TW"
        c.startsWith("zh", true) -> "zh-CN"
        else -> c
    }

    /** 该通道偶发 503（上游超时）：自动重试一次再放弃，成功率明显提升 */
    private fun icibaOnce(src: String, dst: String, text: String): String {
        val url = "https://simplytranslate.org/api/translate/?engine=iciba&from=" +
            URLEncoder.encode(src, "UTF-8") + "&to=" + URLEncoder.encode(dst, "UTF-8") +
            "&text=" + URLEncoder.encode(text, "UTF-8")
        var last: Throwable? = null
        for (attempt in 1..2) {
            try {
                val body = get(url)
                val jo = JSONObject(body)
                val t = jo.optString("translated_text", "")
                if (t.isNotBlank()) return t
                last = TrException("空译文")
            } catch (t: Throwable) {
                last = t
                if (attempt == 1) Thread.sleep(250)
            }
        }
        throw (last ?: TrException("空译文"))
    }

    private fun iciba(text: String, srcHint: String, dst: String): Pair<String, String> {
        val src = if (srcHint == "auto") detect(text) else srcHint
        val to = icibaCode(dst)
        val from = icibaCode(src)
        val chunks = splitByBytes(text, 1200)
        val sb = StringBuilder()
        var det = ""
        for (c in chunks) {
            val key = cacheKey(E_ICIBA, from, to, c)
            val hit = cache[key]
            if (hit != null) { sb.append(hit); continue }
            val t = icibaOnce(from, to, c)
            cache[key] = t
            sb.append(t)
        }
        if (det.isBlank()) det = src
        return sb.toString() to det
    }

    /* ---- Google GTX（免密钥） ---- */
    private fun gtx(text: String, dst: String): Pair<String, String> {
        val chunks = splitByBytes(text, 3500)
        val sb = StringBuilder()
        var det = ""
        for (c in chunks) {
            val key = cacheKey(E_GTX, "auto", dst, c)
            val hit_key = cache[key]
            if (hit_key != null) { sb.append(hit_key); continue }
            val url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=" +
                URLEncoder.encode(dst, "UTF-8") + "&dt=t&q=" + URLEncoder.encode(c, "UTF-8")
            val body = get(url)
            val arr = runCatching { JSONArray(body) }.getOrElse { throw TrException("返回无法解析") }
            val seg = arr.optJSONArray(0) ?: throw TrException("返回格式不对")
            val out = StringBuilder()
            for (i in 0 until seg.length()) {
                val row = seg.optJSONArray(i) ?: continue
                out.append(row.optString(0, ""))
            }
            if (det.isBlank()) det = arr.optString(2, "")
            val t = out.toString()
            if (t.isBlank()) throw TrException("空译文")
            cache[key] = t
            sb.append(t)
        }
        return sb.toString() to det
    }

    /* ---- MyMemory（免密钥，官方免费额度） ---- */
    private fun myCode(c: String): String = when {
        c.startsWith("zh-CN", true) -> "zh-CN"
        c.startsWith("zh-TW", true) -> "zh-TW"
        c.startsWith("zh", true) -> "zh-CN"
        c.startsWith("pt", true) -> "pt-PT"
        else -> c.substringBefore('-').lowercase()
    }

    private fun myMemory(text: String, srcHint: String, dst: String): Pair<String, String> {
        val src = myCode(if (srcHint == "auto") detect(text) else srcHint)
        val tgt = myCode(dst)
        if (src == tgt) return text to src
        val chunks = splitByBytes(text, 460)
        val sb = StringBuilder()
        var det = ""
        for (c in chunks) {
            val key = cacheKey(E_MY, src, tgt, c)
            val hit_key = cache[key]
            if (hit_key != null) { sb.append(hit_key); continue }
            val sbUrl = StringBuilder("https://api.mymemory.translated.net/get?q=")
                .append(URLEncoder.encode(c, "UTF-8"))
                .append("&langpair=").append(URLEncoder.encode("$src|$tgt", "UTF-8"))
            val de = myEmail()
            if (de.isNotBlank()) sbUrl.append("&de=").append(URLEncoder.encode(de, "UTF-8"))
            val body = get(sbUrl.toString())
            val jo = runCatching { JSONObject(body) }.getOrElse { throw TrException("返回无法解析") }
            val data = jo.optJSONObject("responseData")
            val t = data?.optString("translatedText", "").orEmpty()
            val status = jo.optInt("responseStatus", 200)
            if (t.isBlank()) throw TrException("空译文")
            if (t.contains("MYMEMORY WARNING", true) || t.contains("QUOTA", true) || status == 403 || status == 429)
                throw TrException(t)
            if (det.isBlank()) {
                det = runCatching { data?.optString("detectedLang", "") ?: "" }.getOrDefault("")
                if (det.isBlank()) det = runCatching {
                    jo.optJSONArray("matches")?.optJSONObject(0)?.optString("segment", "") ?: ""
                }.getOrDefault("")
                if (!isKnown(det)) det = ""
            }
            val clean = t.replace("&#39;", "'").replace("&quot;", "\"").replace("&amp;", "&")
            cache[key] = clean
            sb.append(clean)
        }
        return sb.toString() to det
    }

    /* ---- 百度翻译开放平台（免费不限量，需 appid+密钥） ---- */
    private fun baiduCode(c: String): String = when {
        c.startsWith("zh-CN", true) -> "zh"
        c.startsWith("zh-TW", true) -> "cht"
        c.startsWith("zh", true) -> "zh"
        c == "ja" -> "jp"
        c == "ko" -> "kor"
        c == "fr" -> "fra"
        c == "es" -> "spa"
        c == "ar" -> "ara"
        c == "th" -> "th"
        c == "vi" -> "vie"
        c == "id" -> "id"
        c == "ms" -> "may"
        else -> c.lowercase()
    }

    private fun md5(s: String): String {
        val d = MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder()
        d.forEach { sb.append(String.format("%02x", it)) }
        return sb.toString()
    }

    private fun baidu(text: String, srcHint: String, dst: String): Pair<String, String> {
        val appid = baiduAppId(); val key = baiduKey()
        if (appid.isBlank() || key.isBlank()) throw TrException("还没填百度 appid/密钥")
        val from = if (srcHint == "auto") "auto" else baiduCode(srcHint)
        val to = baiduCode(dst)
        val chunks = splitByBytes(text, 1800)
        val sb = StringBuilder()
        var det = ""
        for (c in chunks) {
            val key0 = cacheKey(E_BAIDU, from, to, c)
            val hit_key0 = cache[key0]
            if (hit_key0 != null) { sb.append(hit_key0); continue }
            val salt = (System.currentTimeMillis() % 1000000000L).toString()
            val form = mapOf(
                "q" to c, "from" to from, "to" to to,
                "appid" to appid, "salt" to salt, "sign" to md5(appid + c + salt + key)
            )
            val body = postForm("https://fanyi-api.baidu.com/api/trans/vip/translate", form)
            val jo = runCatching { JSONObject(body) }.getOrElse { throw TrException("返回无法解析") }
            jo.optString("error_code").takeIf { it.isNotBlank() && it != "52000" }?.let {
                throw TrException("百度错误 " + it + "：" + jo.optString("error_msg", ""))
            }
            val res = jo.optJSONArray("trans_result") ?: throw TrException("没有译文")
            val out = StringBuilder()
            for (i in 0 until res.length()) out.append(res.optJSONObject(i)?.optString("dst", "") ?: "")
            if (det.isBlank()) det = jo.optString("from", "")
            val t = out.toString()
            if (t.isBlank()) throw TrException("空译文")
            cache[key0] = t
            sb.append(t)
        }
        return sb.toString() to det
    }

    /* ---- DeepL（需密钥，国内直连） ---- */
    private fun deeplCode(c: String): String = when {
        c.startsWith("zh-CN", true) -> "ZH"
        c.startsWith("zh-TW", true) -> "ZH"
        c.startsWith("zh", true) -> "ZH"
        c == "en" -> "EN"
        else -> c.substringBefore('-').uppercase()
    }

    private fun deepl(text: String, dst: String): Pair<String, String> {
        val key = deeplKey()
        if (key.isBlank()) throw TrException("还没填 DeepL 密钥")
        val endpoint = if (key.endsWith(":fx")) "https://api-free.deepl.com/v2/translate"
        else "https://api.deepl.com/v2/translate"
        val to = deeplCode(dst)
        val chunks = splitByBytes(text, 2500)
        val sb = StringBuilder()
        var det = ""
        for (c in chunks) {
            val k = cacheKey(E_DEEPL, "auto", to, c)
            val hit_k = cache[k]
            if (hit_k != null) { sb.append(hit_k); continue }
            val form = mapOf("text" to c, "target_lang" to to)
            val req = Request.Builder().url(endpoint)
                .header("Authorization", "DeepL-Auth-Key $key")
                .header("User-Agent", UA)
                .post(buildForm(form).toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                .build()
            val body = http.newCall(req).execute().use { r ->
                val b = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw TrException("HTTP ${r.code} ${b.take(120)}")
                b
            }
            val jo = runCatching { JSONObject(body) }.getOrElse { throw TrException("返回无法解析") }
            val arr = jo.optJSONArray("translations") ?: throw TrException("没有译文")
            val t = arr.optJSONObject(0)?.optString("text", "").orEmpty()
            if (t.isBlank()) throw TrException("空译文")
            if (det.isBlank()) det = arr.optJSONObject(0)?.optString("detected_source_language", "") ?: ""
            cache[k] = t
            sb.append(t)
        }
        return sb.toString() to det
    }

    private fun buildForm(form: Map<String, String>): String {
        val sb = StringBuilder()
        form.forEach { (k, v) ->
            if (sb.isNotEmpty()) sb.append('&')
            sb.append(URLEncoder.encode(k, "UTF-8")).append('=').append(URLEncoder.encode(v, "UTF-8"))
        }
        return sb.toString()
    }

    /* ---- 自建 LibreTranslate ---- */
    private fun libre(text: String, srcHint: String, dst: String): Pair<String, String> {
        var base = libreUrl().trim().trimEnd('/')
        if (base.isBlank()) throw TrException("还没填 LibreTranslate 地址")
        if (!base.startsWith("http")) base = "https://$base"
        val endpoint = if (base.endsWith("/translate")) base else base + "/translate"
        val src = if (srcHint == "auto") "auto" else srcHint.substringBefore('-').lowercase()
        val tgt = when {
            dst.startsWith("zh-CN", true) -> "zh"
            dst.startsWith("zh-TW", true) -> "zt"
            else -> dst.substringBefore('-').lowercase()
        }
        val chunks = splitByBytes(text, 2500)
        val sb = StringBuilder()
        var det = ""
        for (c in chunks) {
            val k = cacheKey(E_LIBRE, src, tgt, c)
            val hit_k = cache[k]
            if (hit_k != null) { sb.append(hit_k); continue }
            val jo = JSONObject()
            jo.put("q", c); jo.put("source", src); jo.put("target", tgt); jo.put("format", "text")
            libreKey().takeIf { it.isNotBlank() }?.let { jo.put("api_key", it) }
            val body = postJson(endpoint, jo.toString())
            val r = runCatching { JSONObject(body) }.getOrElse { throw TrException("返回无法解析") }
            r.optString("error").takeIf { it.isNotBlank() }?.let { throw TrException(it) }
            val t = r.optString("translatedText", "")
            if (t.isBlank()) throw TrException("空译文")
            if (det.isBlank()) det = r.optJSONObject("detectedLanguage")?.optString("language", "") ?: ""
            cache[k] = t
            sb.append(t)
        }
        return sb.toString() to det
    }

    /* ---------------- HTML 原位翻译（邮件正文） ---------------- */

    /** 可翻译的文本段：只覆盖去掉首尾空白后的内容，前后空白/标签原样保留 */
    data class Seg(val start: Int, val end: Int, val text: String)

    /**
     * 找出 HTML 里真正该翻的文字段：跳过 script/style/注释/标签本身。
     * 返回的是原字符串里的区间，回填时按区间替换，标签、属性、图片、链接一个都不会动。
     */
    fun textSegments(html: String): List<Seg> {
        val out = ArrayList<Seg>()
        var i = 0
        val n = html.length
        while (i < n) {
            val lt = html.indexOf('<', i)
            val textEnd = if (lt < 0) n else lt
            if (textEnd > i) {
                var st = i
                while (st < textEnd && html[st].isWhitespace()) st++
                var en = textEnd
                while (en > st && html[en - 1].isWhitespace()) en--
                if (en > st) out.add(Seg(st, en, html.substring(st, en)))
            }
            if (lt < 0) break
            if (html.startsWith("<!--", lt)) {
                val e = html.indexOf("-->", lt)
                i = if (e < 0) n else e + 3
                continue
            }
            if (lt + 1 < n && (html[lt + 1] == '!' || html[lt + 1] == '?')) {
                val g = html.indexOf('>', lt)
                i = if (g < 0) n else g + 1
                continue
            }
            val gt = html.indexOf('>', lt)
            if (gt < 0) { i = lt + 1; continue }
            val tag = html.substring(lt + 1, gt)
            val closing = tag.startsWith("/")
            val name = tag.trimStart('/').takeWhile { it.isLetterOrDigit() }.lowercase()
            i = gt + 1
            if (!closing && (name == "script" || name == "style")) {
                val endTag = html.indexOf("</$name", i, ignoreCase = true)
                if (endTag >= 0) {
                    val g2 = html.indexOf('>', endTag)
                    i = if (g2 < 0) n else g2 + 1
                } else i = n
            }
        }
        return out
    }

    // 必须先转 &：否则正文里的 "&lt;" 会被浏览器再解一次，显示成 "<"（BUG-54）
    private fun esc(t: String) = t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private val ENT = Regex("&(#x?[0-9a-fA-F]+|nbsp|amp|lt|gt|quot|apos|#39);?")

    /** 送翻前把常见 HTML 实体还原成真字符，否则引擎会把 &#160; 当正文翻出来 */
    private fun unent(t: String): String {
        if (!t.contains('&')) return t
        return ENT.replace(t) { mm ->
            val k = mm.groupValues[1]
            when {
                k.equals("nbsp", true) -> " "
                k.equals("amp", true) -> "&"
                k.equals("lt", true) -> "<"
                k.equals("gt", true) -> ">"
                k.equals("quot", true) -> "\""
                k.equals("apos", true) || k == "#39" -> "'"
                k.startsWith("#x", true) || k.startsWith("#X", true) -> {
                    val code = k.substring(2).toIntOrNull(16)
                    // 代理区 0xD800-0xDFFF 不能单独成字符，Character.toChars 会抛异常，
                    // 一封构造邮件就能让整封翻译失败（BUG-36）
                    if (code != null && code in 32..0x10FFFF && code !in 0xD800..0xDFFF)
                        String(Character.toChars(code)) else mm.value
                }
                k.startsWith("#") -> {
                    val code = k.substring(1).toIntOrNull()
                    if (code != null && code in 32..0x10FFFF && code !in 0xD800..0xDFFF)
                        String(Character.toChars(code)) else mm.value
                }
                else -> mm.value
            }
        }
    }

    data class HtmlResult(
        val html: String,
        val pairs: List<Pair<String, String>>,
        val engine: String,
        val fromLabel: String,
        val toCode: String,
        val truncated: Boolean
    )

    /**
     * 把整段 HTML 的可见文字就地换成译文：排版、图片、链接原位保留，
     * 「原文」就是原 HTML，切回去不需要重新下载任何东西。
     * 与目标语言相同的片段不送出去翻，省请求也省额度。
     */
    suspend fun translateHtml(html: String, target: String, maxSegs: Int = 320): HtmlResult =
        withContext(Dispatchers.IO) {
            val segs = textSegments(html)
            val cut = segs.size > maxSegs
            val use = segs.take(maxSegs)
            val needIdx = ArrayList<Int>()
            val needText = ArrayList<String>()
            val clean = use.map { unent(it.text) }
            use.forEachIndexed { k, sg ->
                val txt = clean[k]
                // 纯实体/符号/空格（如 &#160;、&nbsp;、--）没有可翻的东西，原样留着，
                // 否则会被当成正文送出去翻，回来变成字面 "&#160;"（3.9.42 的 bug）
                if (txt.any { it.isLetter() } && detect(txt) != target && txt.length > 1) {
                    needIdx.add(k); needText.add(txt)
                }
            }
            val batch = if (needText.isEmpty()) Batch(needText, preferredEngine(), langLabel(detect(html)), target)
            else translateBatch(needText, target)
            val translated = HashMap<Int, String>()
            needIdx.forEachIndexed { k, segIdx -> translated[segIdx] = batch.items.getOrElse(k) { use[segIdx].text } }
            val sb = StringBuilder(html.length + 256)
            var last = 0
            use.forEachIndexed { k, sg ->
                sb.append(html, last, sg.start)
                val t = translated[k]
                sb.append(if (t.isNullOrBlank()) sg.text else esc(t))
                last = sg.end
            }
            sb.append(html, last, html.length)
            val pairs = use.mapIndexed { k, sg -> clean[k].trim() to (translated[k]?.trim() ?: clean[k].trim()) }
                .filter { it.first.isNotBlank() && it.first != it.second }
            HtmlResult(sb.toString(), pairs, batch.engine, batch.fromLabel, batch.toCode, cut)
        }

    /* ---------------- 批量（网页整页 / 邮件段落） ---------------- */

    data class Batch(
        val items: List<String>,
        val engine: String,
        val fromLabel: String,
        val toCode: String
    )

    /**
     * 批量翻译若干段文字：把短句合并进一个请求减少次数，结果按行切回；
     * 切不开（引擎把换行吃了）就单独重译该组，保证每一段都有对应译文。
     */
    suspend fun translateBatch(parts: List<String>, target: String): Batch = withContext(Dispatchers.IO) {
        val out = arrayOfNulls<String>(parts.size)
        var engine = ""
        var fromLabel = ""
        var to = target
        suspend fun one(i: Int) {
            runCatching { translate(parts[i], target) }.onSuccess {
                out[i] = it.text
                if (engine.isBlank()) { engine = it.engine; fromLabel = it.fromLabel; to = it.toCode }
            }
        }
        val groups = ArrayList<MutableList<Int>>()
        var cur = ArrayList<Int>(); var curLen = 0
        parts.forEachIndexed { i, s ->
            val t = s.trim()
            if (t.isBlank()) { out[i] = s; return@forEachIndexed }
            if (t.length > 1500) { groups.add(arrayListOf(i)); return@forEachIndexed }
            if (curLen + t.length > 1200 && cur.isNotEmpty()) { groups.add(cur); cur = ArrayList(); curLen = 0 }
            cur.add(i); curLen += t.length + 1
        }
        if (cur.isNotEmpty()) groups.add(cur)
        for (g in groups) {
            if (g.size == 1) { one(g[0]); continue }
            val joined = g.joinToString("\n") { parts[it] }
            val r = runCatching { translate(joined, target) }.getOrNull()
            val lines = r?.text?.split("\n")
            if (r != null && lines != null && lines.size == g.size) {
                if (engine.isBlank()) { engine = r.engine; fromLabel = r.fromLabel; to = r.toCode }
                g.forEachIndexed { k, idx -> out[idx] = lines[k] }
            } else {
                for (idx in g) one(idx)
            }
        }
        Batch(out.mapIndexed { i, s -> s ?: parts[i] }, engine, fromLabel, to)
    }

    /* ---------------- 连通性自检 ---------------- */

    data class Check(val id: String, val ok: Boolean, val ms: Long, val text: String)

    suspend fun check(id: String): Check = withContext(Dispatchers.IO) {
        clearDown(id)
        val t0 = System.currentTimeMillis()
        if (!configured(id)) return@withContext Check(id, false, 0, "未配置：缺少密钥或地址")
        try {
            val (s, _) = call(id, "Hello, this is a translation test.", "en", "zh-CN")
            Check(id, s.isNotBlank(), System.currentTimeMillis() - t0, s.take(60))
        } catch (t: Throwable) {
            Check(id, false, System.currentTimeMillis() - t0, describe(t, id))
        }
    }

    /* ---------------- HTML 取纯文本 ---------------- */

    fun plainTextOf(html: String): String {
        if (html.isBlank()) return ""
        val s = if (html.contains("<")) {
            runCatching {
                android.text.Html.fromHtml(html, android.text.Html.FROM_HTML_MODE_LEGACY).toString()
            }.getOrDefault(html)
        } else html
        return s.replace("\u00A0", " ")
            .replace(Regex("[ \\t]+"), " ")
            .replace(Regex("\n\\s*\n\\s*\n+"), "\n\n")
            .trim()
    }

    /** 拆成段落：译文按段对齐，读起来和原文一样有结构 */
    fun paragraphs(text: String): List<String> =
        text.split(Regex("\n+")).map { it.trim() }.filter { it.isNotBlank() }

}
