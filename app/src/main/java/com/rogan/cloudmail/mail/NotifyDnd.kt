package com.rogan.cloudmail.mail

import com.rogan.cloudmail.data.Prefs
import java.util.Calendar

/** 夜间免打扰：只影响新邮件通知，发送成功/失败等结果通知仍然照常提醒 */
object NotifyDnd {
    fun enabled(): Boolean = Prefs.getBool("dnd_enabled", false)
    fun startHour(): Int = Prefs.getInt("dnd_start", 22).coerceIn(0, 23)
    fun endHour(): Int = Prefs.getInt("dnd_end", 8).coerceIn(0, 23)

    fun isActive(now: Calendar = Calendar.getInstance()): Boolean {
        if (!enabled()) return false
        val h = now.get(Calendar.HOUR_OF_DAY)
        val s = startHour(); val e = endHour()
        return if (s == e) false
        else if (s < e) h in s until e
        else h >= s || h < e   // 跨午夜：22:00–08:00
    }
}
