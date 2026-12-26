package com.rogan.cloudmail.data

/**
 * 网页 UA（浏览器标识）。有些站按 UA 给不同页面：手机版/电脑版/微信版，
 * 打不开或排版乱的时候换一个往往就好了。全部真实写进 WebSettings.userAgentString，不是摆设。
 */
object WebUa {

    data class Item(val key: String, val label: String, val ua: String)

    val PRESETS = listOf(
        Item(
            "chrome", "安卓 Chrome（默认）",
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Mobile Safari/537.36"
        ),
        Item(
            "iphone", "iPhone Safari",
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Mobile/15E148 Safari/604.1"
        ),
        Item(
            "ipad", "iPad Safari",
            "Mozilla/5.0 (iPad; CPU OS 17_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Mobile/15E148 Safari/604.1"
        ),
        Item(
            "edge", "安卓 Edge",
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Mobile Safari/537.36 EdgA/122.0.0.0"
        ),
        Item(
            "firefox", "安卓 Firefox",
            "Mozilla/5.0 (Android 13; Mobile; rv:124.0) Gecko/124.0 Firefox/124.0"
        ),
        Item(
            "wechat", "微信内置浏览器",
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/116.0.0.0 Mobile Safari/537.36 MQQBrowser/6.2 TBS/047301 MicroMessenger/8.0.49.2600(0x2800313D) WeChat/arm64 Weixin NetType/WIFI Language/zh_CN ABI/arm64"
        ),
        Item(
            "pc-chrome", "电脑版 Chrome",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36"
        ),
        Item(
            "pc-edge", "电脑版 Edge",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36 Edg/122.0.0.0"
        ),
        Item(
            "mac-safari", "Mac Safari",
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Safari/605.1.15"
        )
    )

    private const val KEY = "web_ua_key"
    private const val CUSTOM = "web_ua_custom"

    /** 电脑版 UA：页面按电脑布局排，需要“不缩成一屏 + 可左右拖” */
    fun isDesktop(key: String = currentKey()): Boolean =
        key == "pc-chrome" || key == "pc-edge" || key == "mac-safari"

    fun currentKey(): String = Prefs.uiString(KEY, "chrome").ifBlank { "chrome" }

    fun custom(): String = Prefs.uiString(CUSTOM, "")

    fun current(): String {
        val k = currentKey()
        if (k == "custom") {
            val c = custom()
            if (c.isNotBlank()) return c
        }
        return PRESETS.firstOrNull { it.key == k }?.ua ?: PRESETS[0].ua
    }

    fun set(key: String) = Prefs.setUiString(KEY, key)

    /** 去掉会让请求头分裂的控制字符：存储、写入 WebView、透传给下载器必须用同一份清洗结果 */
    fun clean(ua: String): String =
        ua.replace(Regex("[\\r\\n\\t]"), " ").trim().ifBlank { PRESETS[0].ua }

    fun setCustom(ua: String) {
        // 换行/制表这类控制字符原样进 userAgentString，存在请求头分裂的风险（BUG-38）
        val clean = clean(ua)
        Prefs.setUiString(CUSTOM, clean)
        Prefs.setUiString(KEY, "custom")
    }
}
