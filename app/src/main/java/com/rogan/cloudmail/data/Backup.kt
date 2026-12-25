package com.rogan.cloudmail.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * 本地数据备份：一个 zip。
 *   backup.json   账号配置(不含密码)、邮件、联系人、标签、草稿
 *   att/…         邮件与草稿里的附件原文件
 *   avatar/…      自定义头像
 *
 * 导入只写本机数据库，不向服务器写入任何东西；账号导入后需要重新填一次密码/授权码
 * （备份文件里刻意不存密码，避免备份被拿到就等于邮箱被拿走）。
 */
object Backup {
    private const val FORMAT = 1

    data class Result(val accounts: Int, val messages: Int, val contacts: Int, val drafts: Int, val attachments: Int)

    // ---------------- 导出 ----------------

    suspend fun export(ctx: Context, db: AppDatabase, out: OutputStream): Result {
        val accounts = db.accounts().all()
        val contacts = db.contacts().all()
        val labels = db.labels().all()
        val outbox = db.outbox().all()
        val accById = accounts.associateBy { it.id }
        val tmpJson = File(ctx.cacheDir, "export-${System.currentTimeMillis()}.json")
        val zip = ZipOutputStream(out.buffered())
        var attCount = 0
        val used = mutableSetOf<String>()
        var msgCount = 0
        try {
            val head = JSONObject()
            head.put("format", FORMAT)
            head.put("app", "Yuanyou")
            head.put("exportedAt", System.currentTimeMillis())

            val accArr = JSONArray()
            accounts.forEach { a ->
                var avatarZip = ""
                val av = a.avatarPath?.takeIf { it.isNotBlank() }?.let { File(it) }
                if (av != null && av.exists() && av.isFile) {
                    avatarZip = "avatar/" + UUID.randomUUID().toString().take(8) + "-" + safeName(av.name)
                    if (used.add(avatarZip)) {
                        runCatching {
                            zip.putNextEntry(ZipEntry(avatarZip)); av.inputStream().use { it.copyTo(zip) }
                            zip.closeEntry()
                        }.onFailure { used.remove(avatarZip); avatarZip = "" }
                    } else avatarZip = ""
                }
                accArr.put(JSONObject().apply {
                    put("email", a.email); put("imapHost", a.imapHost); put("imapPort", a.imapPort)
                    put("smtpHost", a.smtpHost); put("smtpPort", a.smtpPort); put("smtpSsl", a.smtpSsl)
                    put("provider", a.provider); put("nickname", a.nickname); put("isDefault", a.isDefault)
                    put("vcard", a.vcard); put("cardDefault", a.cardDefault)
                    // 不再导出设备内部绝对路径（/data/user/0/…）：备份常经第三方渠道分享，
                    // 这个字段导入端根本不读，纯泄漏（BUG-40）
                    put("avatarZip", avatarZip)
                })
            }
            head.put("accounts", accArr)

            val ctArr = JSONArray()
            contacts.forEach { c ->
                ctArr.put(JSONObject().apply {
                    put("email", c.email); put("remark", c.remark); put("phone", c.phone); put("org", c.org)
                    put("note", c.note); put("isImportant", c.isImportant)
                    put("lastReceivedAt", c.lastReceivedAt); put("createdAt", c.createdAt)
                })
            }
            head.put("contacts", ctArr)

            val labelArr = JSONArray()
            labels.forEach { labelArr.put(JSONObject().put("name", it.name).put("createdAt", it.createdAt)) }
            head.put("labels", labelArr)

            // 从这一行开始不再把全部邮件正文放进内存：消息按 200 封一批写入临时文件，
            // 附件边写边进 zip，最后再把 backup.json 放进 zip。几千封的邮箱也不会 OOM。
            tmpJson.bufferedWriter(Charsets.UTF_8).use { w ->
                w.write(head.toString().removeSuffix("}"))
                w.write(",\"messages\":[")
                var first = true
                var cursor = 0L
                while (true) {
                    val batch = db.messages().exportAfter(cursor, 200)
                    if (batch.isEmpty()) break
                    for (m in batch) {
                        cursor = m.id
                        val accEmail = accById[m.accountId]?.email ?: continue
                        val attArr = JSONArray()
                        AttInfo.fromJson(m.attachmentsJson).forEach { at ->
                            val src = File(at.path)
                            var zipPath = ""
                            if (at.path.isNotBlank() && src.exists() && src.isFile) {
                                zipPath = "att/" + UUID.randomUUID().toString().take(8) + "-" + safeName(at.name)
                                if (used.add(zipPath)) {
                                    runCatching {
                                        zip.putNextEntry(ZipEntry(zipPath)); src.inputStream().use { it.copyTo(zip) }
                                        zip.closeEntry(); attCount++
                                    }.onFailure { used.remove(zipPath); zipPath = "" }
                                } else zipPath = ""
                            }
                            attArr.put(JSONObject().apply {
                                put("name", at.name); put("mime", at.mime); put("isInline", at.isInline)
                                put("cid", at.cid); put("dur", at.dur); put("zip", zipPath)
                                put("idx", at.idx); put("size", at.size)
                            })
                        }
                        val labelIds = db.mailLabels().labelIdsOf(m.id)
                            .mapNotNull { id -> labels.firstOrNull { it.id == id }?.name }
                        val obj = JSONObject().apply {
                            put("acc", accEmail); put("folder", m.folder); put("uid", m.uid); put("messageId", m.messageId)
                            put("subject", m.subject); put("fromAddr", m.fromAddr); put("fromName", m.fromName)
                            put("toAddr", m.toAddr); put("ccAddr", m.ccAddr); put("bccAddr", m.bccAddr)
                            put("date", m.date); put("bodyHtml", m.bodyHtml); put("snippet", m.snippet)
                            put("isRead", m.isRead); put("isStarred", m.isStarred); put("isAd", m.isAd)
                            put("hasAttachments", m.hasAttachments); put("loaded", m.loaded); put("size", m.size)
                            put("pinnedAt", m.pinnedAt); put("originalFolder", m.originalFolder)
                            put("mdnAddr", m.mdnAddr); put("mdnSent", m.mdnSent)
                            put("atts", attArr); put("labels", JSONArray(labelIds))
                        }
                        if (!first) w.write(",")
                        first = false
                        w.write(obj.toString())
                        msgCount++
                    }
                }
                w.write("],\"drafts\":[")
                var firstDraft = true
                for (o in outbox) {
                    val accEmail = accById[o.accountId]?.email ?: continue
                    val attArr = JSONArray()
                    AttInfo.fromJson(o.attachmentsJson).forEach { at ->
                        val src = File(at.path)
                        var zipPath = ""
                        if (at.path.isNotBlank() && src.exists() && src.isFile) {
                            zipPath = "att/" + UUID.randomUUID().toString().take(8) + "-" + safeName(at.name)
                            if (used.add(zipPath)) {
                                runCatching {
                                    zip.putNextEntry(ZipEntry(zipPath)); src.inputStream().use { it.copyTo(zip) }
                                    zip.closeEntry(); attCount++
                                }.onFailure { used.remove(zipPath); zipPath = "" }
                            } else zipPath = ""
                        }
                        attArr.put(JSONObject().apply {
                            put("name", at.name); put("mime", at.mime); put("isInline", at.isInline)
                            put("cid", at.cid); put("dur", at.dur); put("zip", zipPath)
                            put("idx", at.idx); put("size", at.size)
                        })
                    }
                    val obj = JSONObject().apply {
                        put("acc", accEmail); put("toAddr", o.toAddr); put("ccAddr", o.ccAddr); put("bccAddr", o.bccAddr)
                        put("subject", o.subject); put("bodyHtml", o.bodyHtml); put("readReceipt", o.readReceipt)
                        put("cardMode", o.cardMode); put("scheduledAt", o.scheduledAt ?: JSONObject.NULL)
                        put("status", o.status); put("updatedAt", o.updatedAt); put("error", o.error)
                        put("atts", attArr)
                    }
                    if (!firstDraft) w.write(",")
                    firstDraft = false
                    w.write(obj.toString())
                }
                w.write("]}")
            }

            zip.putNextEntry(ZipEntry("backup.json"))
            tmpJson.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
            zip.finish(); zip.flush()
            return Result(accounts.size, msgCount, contacts.size, outbox.size, attCount)
        } finally {
            runCatching { zip.close() }
            runCatching { tmpJson.delete() }
        }
    }

    // ---------------- 导入 ----------------

    suspend fun import(ctx: Context, db: AppDatabase, input: InputStream): Result {
        val tmpZip = File(ctx.cacheDir, "import-${System.currentTimeMillis()}.zip")
        // 外层整包也要封顶：任意大的文件先被整个拷进 cacheDir 就能把设备磁盘写满
        input.use { ins ->
            CappedStream(ins, 1024L * 1024 * 1024).use { capped ->
                tmpZip.outputStream().use { capped.copyTo(it) }
            }
        }
        val unpacked = File(ctx.cacheDir, "import-${System.currentTimeMillis()}")
        unpacked.mkdirs()
        var rootJson: JSONObject? = null
        var attCount = 0
        try {
        ZipFile(tmpZip).use { zf ->
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                if (e.isDirectory) continue
                if (e.name == "backup.json") {
                    // 导入端过去把整个 backup.json 一次 readBytes 再 JSONObject 全量解析，
                    // 几千封带正文的备份在低内存机上会 OOM。先在读取前做明确上限保护，
                    // 超过上限给出可操作的提示，而不是让 APP 直接闪退。
                    if (e.size > 64L * 1024 * 1024) {
                        throw IllegalArgumentException(
                            "备份内容过大（${e.size / 1024 / 1024} MB），当前设备无法一次导入。请分账号导出，或换用内存更大的设备。"
                        )
                    }
                    // zip 头里声明的大小可以伪造：必须按"真实读到的字节数"封顶，
                    // 否则一个几十 KB 的压缩炸弹能把低内存机直接撑爆（BUG-26）
                    rootJson = JSONObject(
                        CappedStream(zf.getInputStream(e), 64L * 1024 * 1024).readBytes()
                            .toString(Charsets.UTF_8)
                    )
                } else if (e.name.startsWith("att/")) {
                    // 导出条目名是「8 位 UUID-原始文件名」，这里只消毒路径字符，绝不能再截 60 字：
                    // 否则净化后 >=52 字的条目会被截短，和 backup.json 里记录的完整 zip 名对不上，
                    // 导入时附件就静默丢了。旧备份的条目名也按完整名落盘，兼容恢复。
                    val f = File(unpacked, e.name.removePrefix("att/").let { safeEntryName(it) })
                    runCatching {
                        CappedStream(zf.getInputStream(e), 512L * 1024 * 1024).use { i ->
                            f.outputStream().use { i.copyTo(it) }
                        }
                    }; attCount++
                } else if (e.name.startsWith("avatar/")) {
                    val f = File(unpacked, e.name.removePrefix("avatar/").let { safeEntryName(it) })
                    // 头像只该是几 MB：以前这条分支没有字节封顶，一个几 KB 的压缩炸弹就能把磁盘撑满
                    runCatching {
                        CappedStream(zf.getInputStream(e), 8L * 1024 * 1024).use { i ->
                            f.outputStream().use { i.copyTo(it) }
                        }
                    }
                }
            }
        }
        val root = rootJson ?: run { tmpZip.delete(); throw IllegalArgumentException("备份文件里没有 backup.json，可能不是缘由导出的备份") }
        if (root.optInt("format", 0) != FORMAT) throw IllegalArgumentException("备份格式版本不支持（format=${root.optInt("format")}）")

        // 1) 账号：同邮箱已存在就复用，绝不覆盖本机密码
        val accMap = mutableMapOf<String, Long>()
        val accArr = root.optJSONArray("accounts") ?: JSONArray()
        var accNew = 0
        for (i in 0 until accArr.length()) {
            val o = accArr.getJSONObject(i)
            val email = o.optString("email").trim()
            if (email.isBlank()) continue
            val exist = db.accounts().byEmail(email)
            if (exist != null) { accMap[email.lowercase()] = exist.id; continue }
            var restoredAvatar: String? = null
            val avatarZip = o.optString("avatarZip")
            if (avatarZip.isNotBlank()) {
                val src = File(unpacked, File(avatarZip).name)
                if (src.exists()) {
                    val dst = File(ctx.filesDir, "avatar_${System.currentTimeMillis()}_${safeName(src.name)}")
                    if (runCatching { src.copyTo(dst, overwrite = true) }.isSuccess) restoredAvatar = dst.absolutePath
                }
            }
            val id = db.accounts().insert(
                Account(
                    email = email, password = "", imapHost = o.optString("imapHost"),
                    imapPort = o.optInt("imapPort", 993), smtpHost = o.optString("smtpHost"),
                    smtpPort = o.optInt("smtpPort", 465), smtpSsl = o.optBoolean("smtpSsl", true),
                    provider = o.optString("provider"), nickname = o.optString("nickname"),
                    avatarPath = restoredAvatar, isDefault = false, vcard = o.optString("vcard"),
                    cardDefault = o.optBoolean("cardDefault", false)
                )
            )
            accMap[email.lowercase()] = id; accNew++
        }
        if (db.accounts().getDefault() == null) {
            db.accounts().all().firstOrNull()?.let { db.accounts().setDefault(it.id, true) }
        }

        // 2) 联系人：按邮箱去重，不覆盖已有备注
        val ctArr = root.optJSONArray("contacts") ?: JSONArray()
        var ctNew = 0
        for (i in 0 until ctArr.length()) {
            val o = ctArr.getJSONObject(i)
            val email = o.optString("email").trim()
            if (email.isBlank() || db.contacts().byEmail(email) != null) continue
            db.contacts().insert(
                Contact(
                    email = email, remark = o.optString("remark"), phone = o.optString("phone"),
                    org = o.optString("org"), note = o.optString("note"),
                    isImportant = o.optBoolean("isImportant"),
                    lastReceivedAt = o.optLong("lastReceivedAt"), createdAt = o.optLong("createdAt", System.currentTimeMillis())
                )
            ); ctNew++
        }

        // 3) 标签：同名复用
        val labelArr = root.optJSONArray("labels") ?: JSONArray()
        val labelMap = mutableMapOf<String, Long>()
        db.labels().all().forEach { labelMap[it.name] = it.id }
        for (i in 0 until labelArr.length()) {
            val o = labelArr.getJSONObject(i)
            val name = o.optString("name").trim()
            if (name.isBlank() || labelMap.containsKey(name)) continue
            labelMap[name] = db.labels().insert(Label(name = name, createdAt = o.optLong("createdAt", System.currentTimeMillis())))
        }

        // 4) 邮件：uid 可能重，直接作为本地副本插入；附件复制进应用私有目录
        val attDir = File(ctx.filesDir, "attachments").apply { mkdirs() }
        val msgArr = root.optJSONArray("messages") ?: JSONArray()
        var msgNew = 0
        for (i in 0 until msgArr.length()) {
            val o = msgArr.getJSONObject(i)
            val accId = accMap[o.optString("acc").lowercase()] ?: continue
            val folder = o.optString("folder", "INBOX")
            // 重复导入同一份备份时不要一封封复制：同账号同文件夹同 UID 视为同一封
            val uid = o.optString("uid")
            if (uid.isNotBlank() && db.messages().byUid(accId, folder, uid) != null) continue
            val atts = mutableListOf<AttInfo>()
            val attArr = o.optJSONArray("atts") ?: JSONArray()
            for (j in 0 until attArr.length()) {
                val a = attArr.getJSONObject(j)
                val zipPath = a.optString("zip")
                var path = ""
                if (zipPath.isNotBlank()) {
                    val src = File(unpacked, File(zipPath).name)
                    if (src.exists()) {
                        val dst = File(attDir, "bk-" + UUID.randomUUID().toString().take(8) + "-" + safeName(a.optString("name")))
                        if (runCatching { src.copyTo(dst, overwrite = true) }.isSuccess) path = dst.absolutePath
                    }
                }
                atts += AttInfo(
                    a.optString("name"), path, a.optString("mime"),
                    a.optBoolean("isInline"), a.optString("cid"), a.optInt("dur", 0),
                    a.optInt("idx", -1), a.optLong("size", -1)
                )
            }
            val id = db.messages().insert(
                MailMessage(
                    accountId = accId, folder = folder, uid = uid,
                    messageId = o.optString("messageId"), subject = o.optString("subject"),
                    fromAddr = o.optString("fromAddr"), fromName = o.optString("fromName"),
                    toAddr = o.optString("toAddr"), ccAddr = o.optString("ccAddr"), bccAddr = o.optString("bccAddr"),
                    date = o.optLong("date"), bodyHtml = o.optString("bodyHtml"), snippet = o.optString("snippet"),
                    isRead = o.optBoolean("isRead", true), isStarred = o.optBoolean("isStarred"),
                    isAd = o.optBoolean("isAd"), hasAttachments = atts.isNotEmpty(),
                    attachmentsJson = atts.joinToString(",", "[", "]") { it.toJson() },
                    loaded = o.optBoolean("loaded", true), size = o.optLong("size"),
                    pinnedAt = o.optLong("pinnedAt"), originalFolder = o.optString("originalFolder"),
                    mdnAddr = o.optString("mdnAddr"), mdnSent = o.optBoolean("mdnSent")
                )
            )
            msgNew++
            val lj = o.optJSONArray("labels") ?: JSONArray()
            for (k in 0 until lj.length()) {
                val lid = labelMap[lj.optString(k)] ?: continue
                db.mailLabels().insert(MailLabel(lid, id))
            }
        }

        // 5) 草稿：状态一律恢复成 DRAFT，避免带着旧的「发送中」卡住
        val drArr = root.optJSONArray("drafts") ?: JSONArray()
        var drNew = 0
        for (i in 0 until drArr.length()) {
            val o = drArr.getJSONObject(i)
            val accId = accMap[o.optString("acc").lowercase()] ?: continue
            // 重复导入同一份备份时不要重复种草稿：账号+收件人+主题+正文完全相同就跳过
            val sameDraft = db.outbox().all().any {
                it.accountId == accId && it.toAddr == o.optString("toAddr") &&
                    it.subject == o.optString("subject") && it.bodyHtml == o.optString("bodyHtml")
            }
            if (sameDraft) continue
            val atts = mutableListOf<AttInfo>()
            val attArr = o.optJSONArray("atts") ?: JSONArray()
            for (j in 0 until attArr.length()) {
                val a = attArr.getJSONObject(j)
                val zipPath = a.optString("zip")
                var path = ""
                if (zipPath.isNotBlank()) {
                    val src = File(unpacked, File(zipPath).name)
                    if (src.exists()) {
                        val dst = File(attDir, "bk-" + UUID.randomUUID().toString().take(8) + "-" + safeName(a.optString("name")))
                        if (runCatching { src.copyTo(dst, overwrite = true) }.isSuccess) path = dst.absolutePath
                    }
                }
                atts += AttInfo(a.optString("name"), path, a.optString("mime"), a.optBoolean("isInline"),
                    a.optString("cid"), a.optInt("dur", 0), a.optInt("idx", -1), a.optLong("size", -1))
            }
            db.outbox().insert(
                OutboxItem(
                    accountId = accId, toAddr = o.optString("toAddr"), ccAddr = o.optString("ccAddr"),
                    bccAddr = o.optString("bccAddr"), subject = o.optString("subject"), bodyHtml = o.optString("bodyHtml"),
                    attachmentsJson = atts.joinToString(",", "[", "]") { it.toJson() },
                    readReceipt = o.optBoolean("readReceipt"), cardMode = o.optBoolean("cardMode"),
                    scheduledAt = if (o.isNull("scheduledAt")) null else o.optLong("scheduledAt"),
                    status = "DRAFT", updatedAt = System.currentTimeMillis(), error = ""
                )
            ); drNew++
        }

        return Result(accNew, msgNew, ctNew, drNew, attCount)
        } finally {
            // 正常结束、格式不支持、JSON 解析中途异常都清掉 cacheDir 解包目录，别把几十 MB 留给系统
            runCatching { unpacked.deleteRecursively() }
            runCatching { tmpZip.delete() }
        }
    }

    private fun safeName(n: String): String {
        val base = safeEntryName(n)
        // 导出时条目名会再加 8 位 UUID + "-"；保留 60 字让附件名在 zip 里仍可读。
        // 注意：导入端不能用这个截断版，必须用 safeEntryName 按完整条目名落盘。
        return if (base.isBlank()) "file" else base.take(60)
    }

    /** 只把路径/非法字符换成下划线，不截长度：导入端按 zip 里的完整条目名落盘，
     *  再根据 backup.json 的 zip 字段找文件，长文件名附件不会因为二次截断而丢失。 */
    private fun safeEntryName(n: String): String {
        val base = n.replace(Regex("[\\\\/:*?\"<>|\\r\\n]"), "_").trim()
        return if (base.isBlank()) "file" else base
    }
}

/** 按真实读到的字节数封顶的输入流：zip 条目声明的大小不可信 */
private class CappedStream(private val src: java.io.InputStream, private val cap: Long) : java.io.InputStream() {
    private var n = 0L
    override fun read(): Int {
        val b = src.read()
        if (b >= 0) { n++; check() }
        return b
    }
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val r = src.read(b, off, len)
        if (r > 0) { n += r; check() }
        return r
    }
    private fun check() {
        if (n > cap) throw IllegalArgumentException("备份内容异常膨胀（单条目超过 ${cap / 1024 / 1024} MB），已停止导入")
    }
    override fun available(): Int = src.available()
    override fun close() = src.close()
}
