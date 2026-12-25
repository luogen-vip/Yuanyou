package com.rogan.cloudmail.data

/**
 * GitHub 加速镜像 + 下载线程数设置。
 *
 * 镜像都是「前缀式」代理：镜像地址 + 原始 GitHub 链接。只对 GitHub 相关域名生效，
 * 别的网站一律直连，避免把普通下载也绕一圈。
 * 预置的几个是实际拉过真实 Release 资源验证能下、且支持 Range（分段）的。
 */
object DownloadMirror {

    /** 预置镜像（按实测速度/可用性排序；拉不动会自动轮下一个，最后回退直连） */
    val PRESETS = listOf(
        "https://ghfast.top/",
        "https://gh-proxy.com/",
        "https://ghproxy.net/"
    )

    fun custom(): List<String> =
        Prefs.uiString("dl_mirrors_custom", "")
            .split('\n', ',')
            .map { it.trim() }
            .filter { it.startsWith("http") }

    fun saveCustom(list: List<String>) {
        Prefs.setUiString("dl_mirrors_custom", list.joinToString("\n"))
    }

    fun isGithub(url: String): Boolean {
        val host = try {
            java.net.URI(url).host?.lowercase() ?: return false
        } catch (_: Throwable) {
            return url.contains("github.com/") || url.contains("githubusercontent.com/")
        }
        return host == "github.com" || host.endsWith(".github.com") ||
            host == "githubusercontent.com" || host.endsWith(".githubusercontent.com") ||
            host == "codeload.github.com" || host == "objects.githubusercontent.com"
    }

    /** 候选地址：先原始直连，直连失败再依次走自定义镜像、预置镜像。
     *  以前无论直连能不能用都先把整包流量交给第三方加速站，等于把下载内容（含私有 Release）
     *  全部过一遍别人的服务器，既不必要也不安全（BUG-12）。直连成功就完全不经第三方。 */
    fun candidates(url: String): List<String> {
        if (!isGithub(url)) return listOf(url)
        val out = LinkedHashSet<String>()
        out.add(url)
        (custom() + PRESETS).forEach { m ->
            val prefix = if (m.endsWith("/")) m else "$m/"
            out.add(prefix + url)
        }
        return out.toList()
    }

    fun threads(): Int = Prefs.uiString("dl_threads", "8").toIntOrNull()?.coerceIn(1, 32) ?: 8

    fun setThreads(n: Int) = Prefs.setUiString("dl_threads", n.coerceIn(1, 32).toString())

    fun threadPresets() = listOf(1, 4, 8, 16, 32)
}
