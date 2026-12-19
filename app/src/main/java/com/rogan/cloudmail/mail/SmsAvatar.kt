package com.rogan.cloudmail.mail

import android.Manifest
import android.content.ContentUris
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
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.PhoneLookup
import android.telephony.PhoneNumberUtils
/**
 * 短信通知头像：
 *  - 有通讯录权限时，按发件号码查联系人姓名/头像；
 *  - 联系人没有头像，或没有通讯录权限，或陌生号码：生成首字母/尾号头像；
 *  - 全部本地查询，不上传号码，不写数据库。
 *
 * 国内联系人号码经常带 +86、空格、横杠，或者短信里是 106 开头、联系人是 11 位手机号；
 * 这里会先生成规范化号码，再用 PhoneLookup、Phone 表、PHOTO_URI 多路查，尽量把真实头像取出来。
 */
object SmsAvatar {
    data class Resolved(val name: String?, val avatar: Bitmap)

    fun of(ctx: Context, address: String): Bitmap? = resolve(ctx, address)?.avatar

    fun resolve(ctx: Context, address: String): Resolved? {
        val key = address.trim()
        if (key.isBlank()) return null
        // 不做进程内缓存：用户可能刚授权通讯录，下一次通知必须重新查真实头像
        val contact = lookupContact(ctx, key)
        val bmp = contact?.second ?: letter(contact?.first, key)
        return Resolved(contact?.first?.takeIf { it.isNotBlank() }, bmp)
    }

    /** 号码查联系人：返回「姓名 to 头像」；没有权限或查不到返回 null */
    private fun lookupContact(ctx: Context, number: String): Pair<String, Bitmap?>? {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val candidates = candidates(number)
        // 1) PhoneLookup：系统会按号码格式做匹配，这是最可靠的一路
        for (n in candidates) {
            lookupByPhoneLookup(ctx, n)?.let { return it }
        }
        // 2) Phone 表：有些 ROM 的 PhoneLookup 对 +86/空格匹配不好，再用规范化号码查
        for (n in candidates) {
            lookupByPhoneTable(ctx, n)?.let { return it }
        }
        return null
    }

    private fun lookupByPhoneLookup(ctx: Context, number: String): Pair<String, Bitmap?>? = runCatching {
        val uri = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        // PHOTO_URI 是联系人头像最直接的地址；部分老 ROM 没有这一列时回退到只查 _ID/DISPLAY_NAME
        val projection = arrayOf(
            PhoneLookup._ID, PhoneLookup.DISPLAY_NAME,
            PhoneLookup.PHOTO_ID, PhoneLookup.PHOTO_URI, PhoneLookup.PHOTO_THUMBNAIL_URI
        )
        val row = queryRow(ctx, uri, projection)
            ?: queryRow(ctx, uri, arrayOf(PhoneLookup._ID, PhoneLookup.DISPLAY_NAME))
            ?: return@runCatching null
        row.use { r ->
            val id = r.getLong(0)
            val name = r.getString(1)?.trim().orEmpty()
            val photo = if (r.columnCount > 4) {
                decodeUri(ctx, r.getString(3))
                    ?: decodeUri(ctx, r.getString(4))
                    ?: loadContactPhoto(ctx, id)
            } else {
                loadContactPhoto(ctx, id)
            }
            return@runCatching name to photo
        }
    }.getOrNull()

    private fun lookupByPhoneTable(ctx: Context, number: String): Pair<String, Bitmap?>? = runCatching {
        // 先精确匹配 NORMALIZED_NUMBER / NUMBER；最后才用尾号 LIKE，避免把别的联系人认错
        val exact = "${Phone.NORMALIZED_NUMBER}=? OR ${Phone.NUMBER}=?"
        var row = queryRow(
            ctx, Phone.CONTENT_URI,
            arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME, Phone.PHOTO_ID, Phone.PHOTO_URI),
            exact, arrayOf(number, number)
        )
        if (row == null && number.length >= 7) {
            row = queryRow(
                ctx, Phone.CONTENT_URI,
                arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME, Phone.PHOTO_ID, Phone.PHOTO_URI),
                "${Phone.NUMBER} LIKE ?", arrayOf("%" + number.takeLast(11) + "%")
            )
        }
        row ?: return@runCatching null
        row.use { r ->
            val contactId = r.getLong(0)
            val name = r.getString(1)?.trim().orEmpty()
            val photo = decodeUri(ctx, r.getString(3)) ?: loadContactPhoto(ctx, contactId)
            return@runCatching name to photo
        }
    }.getOrNull()

    private fun queryRow(
        ctx: Context, uri: Uri, projection: Array<String>,
        selection: String? = null, args: Array<String>? = null
    ): android.database.Cursor? {
        val c = runCatching { ctx.contentResolver.query(uri, projection, selection, args, null) }.getOrNull() ?: return null
        return if (c.moveToFirst()) c else { c.close(); null }
    }

    private fun loadContactPhoto(ctx: Context, contactId: Long): Bitmap? {
        if (contactId <= 0) return null
        val contactUri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId)
        return runCatching {
            ContactsContract.Contacts.openContactPhotoInputStream(ctx.contentResolver, contactUri, true)
                ?.use { input -> circle(BitmapFactory.decodeStream(input)) }
        }.getOrNull()
    }

    private fun decodeUri(ctx: Context, uri: String?): Bitmap? {
        if (uri.isNullOrBlank()) return null
        return runCatching {
            ctx.contentResolver.openInputStream(Uri.parse(uri))?.use { input ->
                circle(BitmapFactory.decodeStream(input))
            }
        }.getOrNull()
    }

    /** 规范化号码：去掉 +86/0086、空格、横杠、括号；保留原始和尾号候选 */
    private fun candidates(raw: String): List<String> {
        val digits = PhoneNumberUtils.normalizeNumber(raw).filter { it.isDigit() }
        val list = linkedSetOf<String>()
        if (raw.isNotBlank()) list += raw
        if (digits.isNotBlank()) {
            list += digits
            var n = digits
            if (n.startsWith("0086")) n = n.drop(4)
            else if (n.startsWith("86") && n.length == 13) n = n.drop(2)
            if (n.length >= 7) list += n
            if (n.length > 11) list += n.takeLast(11)
        }
        return list.toList()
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

    /** 没有联系人照片时，用短信签名/品牌名生成首字头像 */
    fun letterAvatar(name: String?, address: String): Bitmap = letter(name, address)

    private fun letter(name: String?, address: String): Bitmap {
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
