package com.rogan.cloudmail.mail

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.provider.ContactsContract
import java.util.concurrent.ConcurrentHashMap

/**
 * 短信通知头像：
 *  - 有通讯录权限时，按发件号码查联系人姓名/头像；
 *  - 联系人没有头像，或没有通讯录权限，或陌生号码：生成首字母/尾号头像；
 *  - 全部本地查询，不上传号码，不写数据库。
 */
object SmsAvatar {
    private val cache = ConcurrentHashMap<String, Bitmap?>()

    data class Resolved(val name: String?, val avatar: Bitmap)

    fun of(ctx: Context, address: String): Bitmap? = resolve(ctx, address)?.avatar

    /** 返回联系人姓名（有通讯录权限且能匹配时）和头像；都用本地查询 */
    fun resolve(ctx: Context, address: String): Resolved? {
        val key = address.trim()
        if (key.isBlank()) return null
        val contact = lookupContact(ctx, key)
        val bmp = contact?.second ?: letter(ctx, contact?.first, key)
        cache[key] = bmp
        return Resolved(contact?.first?.takeIf { it.isNotBlank() }, bmp)
    }

    /** 号码查联系人：返回「姓名 to 头像」；没有权限或查不到返回 null */
    private fun lookupContact(ctx: Context, number: String): Pair<String, Bitmap?>? {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        return runCatching {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
            ctx.contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup._ID, ContactsContract.PhoneLookup.DISPLAY_NAME),
                null, null, null
            )?.use { c ->
                if (!c.moveToFirst()) return@use null
                val id = c.getLong(0)
                val name = c.getString(1)?.trim().orEmpty()
                val photoUri = Uri.withAppendedPath(
                    ContactsContract.Contacts.CONTENT_URI, id.toString()
                )
                val photo = runCatching {
                    ContactsContract.Contacts.openContactPhotoInputStream(ctx.contentResolver, photoUri, true)
                        ?.use { input -> circle(BitmapFactory.decodeStream(input)) }
                }.getOrNull()
                name to photo
            }
        }.getOrNull()
    }

    private fun circle(src: Bitmap?): Bitmap? {
        if (src == null) return null
        val out = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val side = minOf(src.width, src.height).toFloat()
        val left = (src.width - side) / 2f
        val top = (src.height - side) / 2f
        val dst = RectF(0f, 0f, 192f, 192f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = true }
        val path = android.graphics.Path().apply { addOval(dst, android.graphics.Path.Direction.CW) }
        c.clipPath(path)
        c.drawBitmap(src, Rect(left.toInt(), top.toInt(), (left + side).toInt(), (top + side).toInt()), dst, paint)
        return out
    }

    private fun letter(ctx: Context, name: String?, address: String): Bitmap {
        val digits = address.filter { it.isDigit() }
        val label = when {
            !name.isNullOrBlank() -> name.trim().take(1).uppercase()
            digits.length >= 4 -> digits.takeLast(2)
            address.isNotBlank() -> address.trim().take(1).uppercase()
            else -> "?"
        }
        val palette = intArrayOf(
            0xFFC9824A.toInt(), 0xFF8FB3A3.toInt(), 0xFFE9A76D.toInt(),
            0xFF6E8FB3.toInt(), 0xFFB36E8F.toInt(), 0xFF7E8FA3.toInt()
        )
        val bg = palette[(address.hashCode() and 0x7fffffff) % palette.size]
        val out = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bg }
        c.drawCircle(96f, 96f, 96f, p)
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF3EEE5.toInt()
            textSize = if (label.length > 1) 72f else 92f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        val fm = tp.fontMetrics
        val baseline = 96f - (fm.ascent + fm.descent) / 2f
        c.drawText(label, 96f, baseline, tp)
        return out
    }
}
