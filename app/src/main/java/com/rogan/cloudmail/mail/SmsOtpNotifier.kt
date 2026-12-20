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
 * 现在分成两层：
 *  - 同一条短信：按短信自身时间戳 / 收件箱行号 / 通知 key 识别，10 分钟内只弹一次，
 *    广播、收件箱、通知监听三条链路都认这个身份；
 *  - 新短信：即使验证码数字和正文跟上一模一样，只要短信身份不同，就正常弹。
 *    以前用「验证码 + 正文哈希」当唯一键，会把用户重新获取到的同码新短信误判成重复。
 * 另外保留 2 秒内容兜底，只防止同一时刻两条链路重复弹同一条短信，不会拦截正常的再次获取。
 */
object SmsOtpNotifier {
    private const val WINDOW_MS = 10 * 60_000L
    private const val FALLBACK_WINDOW_MS = 5_000L
    private const val CONTENT_GUARD_MS = 2_000L
    private const val MAX_KEYS = 60
    // v2：旧日志是纯内容键，会误伤“同码新短信”，升级时不再读取
    private const val LOG_KEY = "sms_notified_log_v2"

    private val recent = HashMap<String, Long>()
    private val contentRecent = HashMap<String, Long>()
    private val lock = Any()

    /**
     * @param smsId 短信自身身份：广播用短信时间戳，收件箱用行号/时间戳，通知监听用通知 key。
     *              空值时退回内容键，只做 5 秒短去重（旧调用/拿不到身份时）。
     */
    fun deliver(ctx: Context, sender: String, body: String, smsId: String = ""): Boolean {
        // 通知监听/广播/收件箱三条链路统一闸门：设置里关掉后，系统「通知读取」授权还在也不能再弹
        if (!Prefs.getBool("sms_otp_enabled", false)) return false
        if (body.isBlank()) return false
        val code = OtpDetector.extractSms(body) ?: return false
        // 内容指纹只做 2 秒兜底：同一时刻广播/收件箱/通知监听可能同时拿到同一条短信；
        // 不参与 10 分钟持久去重，避免把“同码新短信”当成重复。
        val contentKey = code + "|" + body.replace(Regex("\\s+"), "").hashCode()
        val key = smsId.ifBlank { "content:$contentKey" }
        val window = if (smsId.isBlank()) FALLBACK_WINDOW_MS else WINDOW_MS
        val now = System.currentTimeMillis()

        synchronized(lock) {
            pruneMemory(now)
            val lastContent = contentRecent[contentKey] ?: 0L
            if (now - lastContent < CONTENT_GUARD_MS) return false
            if (recent.containsKey(key)) return false
            val log = readLog()
            if (log.any { it.first == key && now - it.second < window }) {
                // 进程重启后内存表为空，但持久日志里已有：补回内存，后续链路直接命中。
                // 不刷新 contentRecent：否则旧短信的重复回调会把 2 秒内容窗续上，误伤下一条同码新短信。
                recent[key] = now
                return false
            }
            // 先占位再发通知，避免广播和收件箱同时到达时两边都通过检查
            recent[key] = now
            contentRecent[contentKey] = now
            if (smsId.isNotBlank()) writeLog((log + (key to now)).takeLast(MAX_KEYS))
        }

        val title = if (body.contains("授权码")) "短信授权码" else "短信验证码"
        // 【豆包】/【百度】/【中国银行】这类短信签名显示成“谁发来的”
        val brand = SmsSender.brandFrom(body)
        val shown = AppNotify.newSms(ctx, sender, code, title, brand)
        if (!shown) {
            // 通知被系统拦截/渠道关闭时不记已通知，下一次收件箱扫描还能再试一次
            synchronized(lock) {
                recent.remove(key)
                contentRecent.remove(contentKey)
                if (smsId.isNotBlank()) writeLog(readLog().filterNot { it.first == key })
            }
        }
        return shown
    }

    private fun pruneMemory(now: Long) {
        recent.entries.removeAll { now - it.value > WINDOW_MS }
        contentRecent.entries.removeAll { now - it.value > CONTENT_GUARD_MS }
        if (recent.size > MAX_KEYS * 3) recent.clear()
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
        return out
    }

    private fun writeLog(log: List<Pair<String, Long>>) {
        Prefs.setUiString(LOG_KEY, log.joinToString(";") { "${it.first}:${it.second}" })
    }
}
