package com.rogan.cloudmail.mail

import android.content.Context
import com.rogan.cloudmail.data.Prefs

/**
 * 短信验证码统一出口：广播、收件箱兜底、系统短信通知监听三条链路都走这里。
 *
 * 以前只持久化「最后一条键」，去重窗口 30 秒：
 *  - 新短信 B 到来会覆盖 A 的键；30 秒后系统通知更新/收件箱重扫再处理 A，就找不到 A 的记录，
 *    于是同一个验证码又弹一次（用户看到的“刚才通知过，过一会又通知”）；
 *  - 三条链路各自触发的时间差可能超过 30 秒，窗口太短。
 *
 * 现在改成最近 10 分钟的「多条指纹日志」：内存 + SharedPreferences 双层，最多保留 60 条。
 * 同一条短信（识别出的码 + 去空白正文哈希）只弹一次；新验证码不受旧记录影响。
 * 只保存哈希和识别出的码，不保存短信正文。
 */
object SmsOtpNotifier {
    private const val WINDOW_MS = 10 * 60_000L
    private const val MAX_KEYS = 60
    private const val LOG_KEY = "sms_notified_log"

    private val recent = HashMap<String, Long>()
    private val lock = Any()

    fun deliver(ctx: Context, sender: String, body: String): Boolean {
        // 通知监听/广播/收件箱三条链路统一闸门：设置里关掉后，系统「通知读取」授权还在也不能再弹
        if (!Prefs.getBool("sms_otp_enabled", false)) return false
        if (body.isBlank()) return false
        val code = OtpDetector.extractSms(body) ?: return false
        // 同一条短信的正文哈希 + 识别出的码；sender 在三条链路里可能是号码/联系人姓名，不纳入
        val key = code + "|" + body.replace(Regex("\\s+"), "").hashCode()
        val now = System.currentTimeMillis()

        synchronized(lock) {
            pruneMemory(now)
            if (recent.containsKey(key)) return false
            val log = readLog()
            if (log.any { it.first == key && now - it.second < WINDOW_MS }) {
                // 进程重启后内存表为空，但持久日志里已有：补回内存，后续链路直接命中
                recent[key] = now
                return false
            }
            // 先占位再发通知，避免广播和收件箱同时到达时两边都通过检查
            recent[key] = now
            writeLog((log + (key to now)).takeLast(MAX_KEYS))
        }

        val title = if (body.contains("授权码")) "短信授权码" else "短信验证码"
        // 【豆包】/【百度】/【中国银行】这类短信签名显示成“谁发来的”
        val brand = SmsSender.brandFrom(body)
        val shown = AppNotify.newSms(ctx, sender, code, title, brand)
        if (!shown) {
            // 通知被系统拦截/渠道关闭时不记已通知，下一次收件箱扫描还能再试一次
            synchronized(lock) {
                recent.remove(key)
                writeLog(readLog().filterNot { it.first == key })
            }
        }
        return shown
    }

    private fun pruneMemory(now: Long) {
        recent.entries.removeAll { now - it.value > WINDOW_MS }
    }

    /** 日志格式：key:ts;key:ts（key 本身含 | 和数字，不含分号） */
    private fun readLog(): List<Pair<String, Long>> {
        val out = mutableListOf<Pair<String, Long>>()
        val now = System.currentTimeMillis()
        val raw = Prefs.uiString(LOG_KEY, "")
        if (raw.isNotBlank()) {
            raw.split(';').forEach { item ->
                val at = item.lastIndexOf(':')
                if (at <= 0) return@forEach
                val k = item.substring(0, at)
                val t = item.substring(at + 1).toLongOrNull() ?: return@forEach
                if (k.isNotBlank() && now - t < WINDOW_MS) out += k to t
            }
        }
        // 兼容 3.9.30 及以前只存最后一条的旧格式，升级后不会立刻重弹
        if (out.isEmpty()) {
            val oldKey = Prefs.uiString("sms_last_notified_key", "")
            val oldAt = Prefs.uiString("sms_last_notified_at", "0").toLongOrNull() ?: 0L
            if (oldKey.isNotBlank() && now - oldAt < WINDOW_MS) out += oldKey to oldAt
        }
        return out
    }

    private fun writeLog(log: List<Pair<String, Long>>) {
        Prefs.setUiString(LOG_KEY, log.joinToString(";") { "${it.first}:${it.second}" })
    }
}
