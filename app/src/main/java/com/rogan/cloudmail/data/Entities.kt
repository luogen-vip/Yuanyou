package com.rogan.cloudmail.data

import androidx.room.*

/* ============ 实体 ============ */

@Entity(tableName = "accounts")
data class Account(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val email: String,
    val password: String,           // 授权码或密码
    val imapHost: String,
    val imapPort: Int,
    val smtpHost: String,
    val smtpPort: Int,
    val smtpSsl: Boolean,
    val provider: String,           // QQ / 163 / 139 / Outlook / Gmail / 自定义
    val nickname: String,           // 自定义显示名
    val avatarPath: String?,        // 自定义头像路径
    val isDefault: Boolean,         // 主邮箱(默认发信)
    val vcard: String,              // 名片 JSON
    val cardDefault: Boolean,       // 该账号发信默认带名片
    val oauthToken: String = "",    // OAuth2 访问令牌(Outlook等)，空=密码登录
    val oauthRefresh: String = "",  // OAuth2 刷新令牌
    val oauthExpire: Long = 0       // 访问令牌过期时间(毫秒)
)

@Entity(tableName = "messages")
data class MailMessage(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: Long,
    val folder: String,             // INBOX / SENT / TRASH
    val uid: String,
    val messageId: String,
    val subject: String,
    val fromAddr: String,
    val fromName: String,
    val toAddr: String,
    val ccAddr: String,
    val date: Long,
    var bodyHtml: String,           // 渲染用正文
    var snippet: String,
    var isRead: Boolean,
    var isStarred: Boolean,
    var isAd: Boolean,              // 广告邮件标记
    var hasAttachments: Boolean,
    var attachmentsJson: String,    // [{name,path,mime,isInline,cid}]
    var loaded: Boolean,            // 正文是否已拉取
    var size: Long = 0,             // 邮件大小(字节)
    var pinnedAt: Long = 0,         // 置顶时间(0=未置顶；置顶多封时按置顶时间倒序依次排列)
    val bccAddr: String = "",       // 密送地址(自己发出的邮件才有；以前没存，再次编辑会把密送丢掉)
    val originalFolder: String = "", // 删进回收站之前所在的文件夹(INBOX/SENT)，还原时回到原处
    val mdnAddr: String = "",       // 对方显式要求已读回执时的回执地址(Disposition-Notification-To)；空=没要求
    val mdnSent: Boolean = false,   // 我已经给这封发过回执：再进来不再显示「发送回执」按钮
    val answered: Boolean = false   // 服务器 \Answered 标记：我回复过这封（与网页端双向同步）
)

@Entity(tableName = "contacts")
data class Contact(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val email: String,
    val remark: String,             // 备注名(显示优先)
    val phone: String,
    val org: String,
    val note: String,
    val isImportant: Boolean,       // 重要联系人
    val lastReceivedAt: Long,       // 最后来信时间(排序用)
    val createdAt: Long
)

/** 启动时纠正旧版本误标广告：只取分类需要的轻量字段，不读正文 */
data class AdCandidate(
    val id: Long,
    val subject: String,
    val fromName: String,
    val fromAddr: String
)

@Entity(tableName = "outbox")
data class OutboxItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: Long,
    val toAddr: String,
    val ccAddr: String,
    val bccAddr: String,
    val subject: String,
    val bodyHtml: String,
    val attachmentsJson: String,    // [{name,path,mime,isInline}]
    val readReceipt: Boolean,
    val cardMode: Boolean,
    val scheduledAt: Long?,         // null=普通草稿; 有值=定时发送
    val status: String,             // DRAFT / SCHEDULED / SENDING / FAILED
    /** 这封信的来源：空=新写、reply=回复、forward=转发。只用于通知文案，不影响投递 */
    val kind: String = "",
    val updatedAt: Long,
    val error: String = "",         // 发送失败原因
    val serverMid: String = ""      // 上传到服务器草稿箱时用的 Message-ID（空=还没上传过）
)

/** 本机发出的短信：非默认短信 App 没有 WRITE_SMS，写不进系统 /sent，
 *  所以自己存一份，保证「发出的短信」在缘由里看得到 */
@Entity(tableName = "sms_out")
data class SentSms(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val address: String,
    val body: String,
    val date: Long
)

@Dao
interface SmsOutDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insert(s: SentSms): Long
    @Query("SELECT * FROM sms_out ORDER BY date") suspend fun all(): List<SentSms>
    @Query("SELECT * FROM sms_out WHERE address = :addr ORDER BY date")
    suspend fun byAddress(addr: String): List<SentSms>
    @Query("DELETE FROM sms_out WHERE id = :id") suspend fun delete(id: Long)
}

/* ============ 标签 ============ */

@Entity(tableName = "labels")
data class Label(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long
)

// 邮件↔标签 多对多关联
@Entity(tableName = "mail_labels", primaryKeys = ["labelId", "messageId"])
data class MailLabel(
    val labelId: Long,
    val messageId: Long
)

@Dao
interface LabelDao {
    @Query("SELECT * FROM labels ORDER BY createdAt ASC") suspend fun all(): List<Label>
    @Query("SELECT * FROM labels WHERE id = :id") suspend fun byId(id: Long): Label?
    @Insert suspend fun insert(l: Label): Long
    @Query("UPDATE labels SET name = :name WHERE id = :id") suspend fun rename(id: Long, name: String)
    @Query("DELETE FROM labels WHERE id = :id") suspend fun delete(id: Long)
}

@Dao
interface MailLabelDao {
    @Query("SELECT m.* FROM messages m INNER JOIN mail_labels ml ON m.id = ml.messageId " +
            "WHERE ml.labelId = :labelId AND m.folder IN ('INBOX','SENT') ORDER BY m.date DESC")
    suspend fun messagesForLabel(labelId: Long): List<MailMessage>
    @Query("SELECT labelId FROM mail_labels WHERE messageId = :messageId")
    suspend fun labelIdsOf(messageId: Long): List<Long>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(ml: MailLabel)
    @Query("DELETE FROM mail_labels WHERE labelId = :labelId AND messageId = :messageId")
    suspend fun remove(labelId: Long, messageId: Long)
    // 删除标签时自动解除其下所有邮件的关联
    @Query("DELETE FROM mail_labels WHERE labelId = :labelId") suspend fun deleteByLabel(labelId: Long)
    @Query("DELETE FROM mail_labels WHERE messageId = :messageId") suspend fun deleteByMessage(messageId: Long)
    @Query("SELECT COUNT(*) FROM mail_labels ml INNER JOIN messages m ON m.id = ml.messageId " +
            "WHERE ml.labelId = :labelId AND m.folder IN ('INBOX','SENT')")
    suspend fun countForLabel(labelId: Long): Int
}

/* ============ DAO ============ */

@Dao
interface AccountDao {
    // Room 只处理抽象查询；下面同名的 all/byId/... 是对外的“明文视图”，
    // 写库统一在这里封口、读库统一在这里解密，业务层不用每个调用点都记得加密。
    @Query("SELECT * FROM accounts ORDER BY id") suspend fun allRaw(): List<Account>
    @Query("SELECT * FROM accounts WHERE id = :id") suspend fun byIdRaw(id: Long): Account?
    @Query("SELECT * FROM accounts WHERE lower(email) = lower(:email) LIMIT 1") suspend fun byEmailRaw(email: String): Account?
    @Query("SELECT * FROM accounts WHERE isDefault = 1 LIMIT 1") suspend fun getDefaultRaw(): Account?
    @Insert suspend fun insertRaw(a: Account): Long
    @Update suspend fun updateRaw(a: Account)

    suspend fun all(): List<Account> = allRaw().map { it.openCredentials() }
    suspend fun byId(id: Long): Account? = byIdRaw(id)?.openCredentials()
    suspend fun byEmail(email: String): Account? = byEmailRaw(email)?.openCredentials()
    suspend fun getDefault(): Account? = getDefaultRaw()?.openCredentials()
    suspend fun insert(a: Account): Long = insertRaw(a.sealCredentials())
    suspend fun update(a: Account) = updateRaw(a.sealCredentials())

    /** 启动时把旧版本留下的明文凭据就地加密；已是密文的行不动，失败的行保持原样 */
    suspend fun migrateCredentials() {
        allRaw().forEach { row ->
            if (!AccountCrypto.isEncrypted(row.password) ||
                !AccountCrypto.isEncrypted(row.oauthToken) ||
                !AccountCrypto.isEncrypted(row.oauthRefresh)
            ) {
                val sealed = row.sealCredentials()
                if (sealed != row) runCatching { updateRaw(sealed) }
            }
        }
    }

    @Query("DELETE FROM accounts WHERE id = :id") suspend fun delete(id: Long)
    @Query("UPDATE accounts SET isDefault = :def WHERE id = :id") suspend fun setDefault(id: Long, def: Boolean)
}

@Dao
interface MessageDao {
    // 列表查询不取正文：0.8 秒轮询一次，SELECT * 会把每封几 MB 的 bodyHtml 全读出来，
    // 列表只需要摘要；打开详情时再按 id 取完整正文（loaded=0 会触发 loadFull）
    @Query("SELECT id, accountId, folder, uid, messageId, subject, fromAddr, fromName, toAddr, ccAddr, date, \"\" AS bodyHtml, snippet, isRead, isStarred, isAd, hasAttachments, attachmentsJson, 0 AS loaded, size, pinnedAt, bccAddr, originalFolder, mdnAddr, mdnSent, answered FROM messages WHERE folder IN ('INBOX','SENT') ORDER BY date DESC LIMIT 300")
    suspend fun allMail(): List<MailMessage>
    /** 导出备份用：不截断，所有文件夹的每一封都带走（旧接口，保留兼容） */
    @Query("SELECT * FROM messages ORDER BY date DESC") suspend fun exportAll(): List<MailMessage>
    /** 流式导出：按 id 游标分批取，避免几千封正文一次性进内存 OOM */
    @Query("SELECT * FROM messages WHERE id > :after ORDER BY id LIMIT :limit")
    suspend fun exportAfter(after: Long, limit: Int): List<MailMessage>
    @Query("SELECT * FROM messages WHERE folder = 'INBOX' ORDER BY date DESC LIMIT 300")
    suspend fun inbox(): List<MailMessage>
    /** 服务器对账：某账号本地收件箱行（只取定位字段，避免读正文） */
    @Query("SELECT id, accountId, folder, uid, messageId, subject, fromAddr, fromName, toAddr, ccAddr, date, \"\" AS bodyHtml, snippet, isRead, isStarred, isAd, hasAttachments, attachmentsJson, 0 AS loaded, size, pinnedAt, bccAddr, originalFolder, mdnAddr, mdnSent, answered FROM messages WHERE accountId = :acc AND folder = 'INBOX' ORDER BY date DESC LIMIT 300")
    suspend fun inboxForAccount(acc: Long): List<MailMessage>
    @Query("SELECT id, accountId, folder, uid, messageId, subject, fromAddr, fromName, toAddr, ccAddr, date, \"\" AS bodyHtml, snippet, isRead, isStarred, isAd, hasAttachments, attachmentsJson, 0 AS loaded, size, pinnedAt, bccAddr, originalFolder, mdnAddr, mdnSent, answered FROM messages WHERE folder = 'INBOX' AND isRead = 0 ORDER BY date DESC")
    suspend fun unread(): List<MailMessage>
    @Query("SELECT id, accountId, folder, uid, messageId, subject, fromAddr, fromName, toAddr, ccAddr, date, \"\" AS bodyHtml, snippet, isRead, isStarred, isAd, hasAttachments, attachmentsJson, 0 AS loaded, size, pinnedAt, bccAddr, originalFolder, mdnAddr, mdnSent, answered FROM messages WHERE isStarred = 1 AND folder IN ('INBOX','SENT') ORDER BY date DESC")
    suspend fun starred(): List<MailMessage>
    @Query("SELECT id, accountId, folder, uid, messageId, subject, fromAddr, fromName, toAddr, ccAddr, date, \"\" AS bodyHtml, snippet, isRead, isStarred, isAd, hasAttachments, attachmentsJson, 0 AS loaded, size, pinnedAt, bccAddr, originalFolder, mdnAddr, mdnSent, answered FROM messages WHERE folder = 'SENT' ORDER BY date DESC")
    suspend fun sent(): List<MailMessage>
    @Query("SELECT id, accountId, folder, uid, messageId, subject, fromAddr, fromName, toAddr, ccAddr, date, \"\" AS bodyHtml, snippet, isRead, isStarred, isAd, hasAttachments, attachmentsJson, 0 AS loaded, size, pinnedAt, bccAddr, originalFolder, mdnAddr, mdnSent, answered FROM messages WHERE folder = 'TRASH' ORDER BY date DESC")
    suspend fun trash(): List<MailMessage>
    @Query("SELECT id, accountId, folder, uid, messageId, subject, fromAddr, fromName, toAddr, ccAddr, date, \"\" AS bodyHtml, snippet, isRead, isStarred, isAd, hasAttachments, attachmentsJson, 0 AS loaded, size, pinnedAt, bccAddr, originalFolder, mdnAddr, mdnSent, answered FROM messages WHERE accountId = :acc AND folder IN ('INBOX','SENT') ORDER BY date DESC LIMIT 300")
    suspend fun byAccount(acc: Long): List<MailMessage>
    /** 附件库：只取带附件的收件/已发送邮件，按时间倒序；不在主线程做，页面自己 withContext(IO) */
    @Query("SELECT * FROM messages WHERE folder IN ('INBOX','SENT') AND (hasAttachments = 1 OR (attachmentsJson IS NOT NULL AND attachmentsJson != '' AND attachmentsJson != '[]')) ORDER BY date DESC")
    suspend fun withAttachments(): List<MailMessage>
    /** 只取附件 JSON 做孤儿文件清理，不把每封正文读进内存 */
    @Query("SELECT attachmentsJson FROM messages WHERE attachmentsJson IS NOT NULL AND attachmentsJson != '' AND attachmentsJson != '[]'")
    suspend fun attachmentJsonAll(): List<String>
    /** 附件引用计数：删除草稿/邮件前确认文件还有没有别的行在用（LIKE 只会多匹配，方向是多保留） */
    @Query("SELECT COUNT(*) FROM messages WHERE attachmentsJson LIKE '%' || :p || '%' AND id != :skip")
    suspend fun countAttachmentRefs(p: String, skip: Long): Int
    @Query("SELECT * FROM messages WHERE id = :id") suspend fun byId(id: Long): MailMessage?
    @Query("SELECT * FROM messages WHERE accountId = :acc AND folder = :folder AND uid = :uid LIMIT 1")
    suspend fun byUid(acc: Long, folder: String, uid: String): MailMessage?
    /** 同一 UID 的邮件是否已存在(不看文件夹)：删进回收站的邮件 folder 已不是 INBOX，
     *  基线补拉若仍按 (账号+INBOX+uid) 判重就会把它再插一遍 → 已删邮件"复活"。 */
    @Query("SELECT COUNT(*) FROM messages WHERE accountId = :acc AND uid = :uid")
    suspend fun countByUidAny(acc: Long, uid: String): Int

    /** 同一封邮件是否已经存在(不限文件夹)：自己给自己发信时，服务器上同时有「已发送」和「收件箱」两份副本，
     *  只按 uid 判重会把它们当成两封不同的信，列表里就出现两条一模一样的。按规范化 Message-ID 判重才能合并成一条。
     *  规范化 = 去尖括号、去空格、转小写(SQL 侧同样处理，保证本地那条和服务器那条能对上)。 */
    @Query("SELECT COUNT(*) FROM messages WHERE accountId = :acc AND messageId != '' " +
            "AND lower(trim(replace(replace(messageId,'<',''),'>',''))) = :norm LIMIT 1")
    suspend fun countByNormMessageId(acc: Long, norm: String): Int

    /** 按规范化 Message-ID 取已有行：自发邮件在本地 SENT 与服务器 INBOX 之间合并/通知用 */
    @Query("SELECT * FROM messages WHERE accountId = :acc AND messageId != '' " +
            "AND lower(trim(replace(replace(messageId,'<',''),'>',''))) = :norm LIMIT 1")
    suspend fun byNormMessageId(acc: Long, norm: String): MailMessage?

    /** 历史遗留的重复邮件清理：同一账号下规范化 Message-ID 相同的多条，只保留最早的一条(通常就是本地已发送那条)。
     *  从旧版本升级上来的库里已经有重复条目，不清一次的话列表里仍然是两封。 */
    @Query("DELETE FROM messages WHERE messageId != '' AND id NOT IN (" +
            "SELECT MIN(id) FROM messages WHERE messageId != '' " +
            "GROUP BY accountId, lower(trim(replace(replace(messageId,'<',''),'>',''))) )")
    suspend fun dedupeByMessageId()
    @Query("SELECT COUNT(*) FROM messages WHERE accountId = :acc AND folder = 'INBOX' AND isRead = 0")
    suspend fun unreadCount(acc: Long): Int
    /** 全部账号的未读总数：桌面角标显示的就是这个数 */
    @Query("SELECT COUNT(*) FROM messages WHERE folder = 'INBOX' AND isRead = 0")
    suspend fun totalUnread(): Int
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insert(m: MailMessage): Long
    @Update suspend fun update(m: MailMessage)
    /** 只回写正文相关字段：整行 @Update 会把刚改的 isRead（已读）、mdnSent（已回执）、
     *  星标/置顶等并发部分更新按打开页面时的旧快照覆盖回去（BUG-03） */
    @Query("UPDATE messages SET bodyHtml = :body, snippet = :snip, isAd = :isAd, mdnAddr = :mdn, hasAttachments = :has, attachmentsJson = :atts, loaded = 1 WHERE id = :id")
    suspend fun updateLoaded(id: Long, body: String, snip: String, isAd: Boolean, mdn: String, has: Boolean, atts: String)

    /** 附件下载完成后只回写附件字段，不动 isRead/mdnSent/置顶等 */
    @Query("UPDATE messages SET attachmentsJson = :atts, hasAttachments = :has WHERE id = :id")
    suspend fun updateAttachments(id: Long, atts: String, has: Boolean)
    @Query("UPDATE messages SET isRead = :read WHERE id = :id") suspend fun setRead(id: Long, read: Boolean)
    @Query("UPDATE messages SET mdnSent = 1 WHERE id = :id") suspend fun markMdnSent(id: Long)
    @Query("UPDATE messages SET isStarred = :star WHERE id = :id") suspend fun setStar(id: Long, star: Boolean)
    @Query("UPDATE messages SET pinnedAt = :t WHERE id = :id") suspend fun setPinned(id: Long, t: Long)
    // 某个地址的全部往来邮件(我发的+TA发的，含抄送)
    // 大小写必须都不敏感：会话键是小写地址，而库里 fromAddr 保留原始大小写(Outlook/Gmail 常见首字母大写)。
    // 以前 fromAddr 用等号精确比较，对方来信在聊天页直接消失，只剩我自己发的气泡
    @Query("SELECT * FROM messages WHERE folder IN ('INBOX','SENT') AND " +
            "(lower(fromAddr) = lower(:addr) " +
            " OR (','||replace(lower(toAddr),' ','')||',') LIKE '%,'||lower(:addrLike)||',%' ESCAPE '\\' " +
            " OR (','||replace(lower(ccAddr),' ','')||',') LIKE '%,'||lower(:addrLike)||',%' ESCAPE '\\') " +
            "ORDER BY pinnedAt > 0 DESC, pinnedAt DESC, date DESC")
    suspend fun conversation(addr: String, addrLike: String): List<MailMessage>
    @Query("UPDATE messages SET folder = :folder WHERE id = :id") suspend fun setFolder(id: Long, folder: String)
    /** 删进回收站：顺手记住原来在收件箱还是已发送，还原时才回得去 */
    @Query("UPDATE messages SET originalFolder = CASE WHEN folder = 'TRASH' THEN originalFolder ELSE folder END, " +
            "folder = 'TRASH' WHERE id = :id")
    suspend fun moveToTrash(id: Long)
    @Query("UPDATE messages SET folder = CASE WHEN originalFolder IN ('INBOX','SENT') THEN originalFolder ELSE 'INBOX' END, " +
            "originalFolder = '' WHERE id = :id AND folder = 'TRASH'")
    suspend fun restoreFromTrash(id: Long)
    @Query("UPDATE messages SET originalFolder = CASE WHEN folder = 'TRASH' THEN originalFolder ELSE folder END, " +
            "folder = 'TRASH' WHERE id IN (:ids)")
    suspend fun moveToTrash(ids: List<Long>)
    @Query("DELETE FROM messages WHERE id = :id") suspend fun deleteForever(id: Long)
    @Query("DELETE FROM messages WHERE folder = 'TRASH'") suspend fun emptyTrash()
    @Query("UPDATE messages SET folder = CASE WHEN originalFolder IN ('INBOX','SENT') THEN originalFolder ELSE 'INBOX' END, " +
            "originalFolder = '' WHERE folder = 'TRASH'")
    suspend fun restoreAllTrash()
    @Query("DELETE FROM messages WHERE accountId = :acc") suspend fun deleteByAccount(acc: Long)
    @Query("SELECT id FROM messages WHERE folder = 'TRASH'") suspend fun trashIds(): List<Long>
    /** 清空回收站前的快照：本机先删干净，服务器按这份快照删原件 */
    @Query("SELECT * FROM messages WHERE folder = 'TRASH'") suspend fun trashAll(): List<MailMessage>
    /** 「已回复」板块：标了 \Answered 的信（收件/已发送），与服务器双向同步 */
    // 投影列（不取正文）：列表页不该把每封几 MB 的 bodyHtml 全读出来
    @Query("SELECT id, accountId, folder, uid, messageId, subject, fromAddr, fromName, toAddr, ccAddr, date, " +
            "\"\" AS bodyHtml, snippet, isRead, isStarred, isAd, hasAttachments, attachmentsJson, 0 AS loaded, size, " +
            "pinnedAt, bccAddr, originalFolder, mdnAddr, mdnSent, answered FROM messages " +
            "WHERE answered = 1 AND folder IN ('INBOX','SENT') " +
            "ORDER BY pinnedAt > 0 DESC, pinnedAt DESC, date DESC")
    suspend fun answeredMail(): List<MailMessage>
    @Query("SELECT COUNT(*) FROM messages WHERE answered = 1 AND folder IN ('INBOX','SENT')")
    suspend fun countAnswered(): Int
    @Query("UPDATE messages SET answered = :ans WHERE id = :id") suspend fun setAnswered(id: Long, ans: Boolean)
    @Query("UPDATE messages SET isStarred = :star, answered = :ans WHERE id = :id")
    suspend fun setFlags(id: Long, star: Boolean, ans: Boolean)
    @Query("UPDATE outbox SET serverMid = :mid WHERE id = :id") suspend fun setServerMid(id: Long, mid: String)
    @Query("SELECT id FROM messages WHERE accountId = :acc") suspend fun idsOfAccount(acc: Long): List<Long>
    // 3.9.5 的发送回归会让条目永久卡在「正在发送」：启动时把超时未推进的复位成失败，用户可点重发
    @Query("UPDATE outbox SET status = 'FAILED', error = '上次发送被中断，点一下重新发送', updatedAt = :now " +
            "WHERE status = 'SENDING' AND updatedAt < :staleBefore")
    suspend fun resetStaleSending(staleBefore: Long, now: Long): Int
    @Query("UPDATE messages SET isRead = 1 WHERE folder IN ('INBOX','SENT') AND isRead = 0") suspend fun markAllRead()
    @Query("SELECT COUNT(*) FROM messages WHERE folder IN ('INBOX','SENT')") suspend fun countAll(): Int
    // 侧边栏计数：与列表实际查询口径完全一致，避免「显示 50、点进去 49」
    @Query("SELECT COUNT(*) FROM messages WHERE folder IN ('INBOX','SENT')") suspend fun countAllMail(): Int
    @Query("SELECT COUNT(*) FROM messages WHERE isStarred = 1 AND folder IN ('INBOX','SENT')") suspend fun countStarred(): Int
    @Query("SELECT COUNT(*) FROM messages WHERE folder = 'SENT'") suspend fun countSent(): Int
    @Query("SELECT COUNT(*) FROM messages WHERE folder = 'TRASH'") suspend fun countTrash(): Int
    @Query("SELECT COUNT(*) FROM messages WHERE folder = 'INBOX'") suspend fun countInbox(): Int
    /** 星标总数：侧边栏「星标邮件」的角标 */
    @Query("SELECT COUNT(*) FROM messages WHERE isStarred = 1 AND folder IN ('INBOX','SENT')")
    suspend fun totalStarred(): Int
    @Query("SELECT * FROM messages WHERE (subject LIKE '%'||:q||'%' ESCAPE '\\' " +
            "OR bodyHtml LIKE '%'||:q||'%' ESCAPE '\\' " +
            "OR fromName LIKE '%'||:q||'%' ESCAPE '\\' " +
            "OR fromAddr LIKE '%'||:q||'%' ESCAPE '\\' " +
            "OR toAddr LIKE '%'||:q||'%' ESCAPE '\\' " +
            "OR ccAddr LIKE '%'||:q||'%' ESCAPE '\\' " +
            "OR bccAddr LIKE '%'||:q||'%' ESCAPE '\\') AND folder IN ('INBOX','SENT','TRASH') " +
            "ORDER BY date DESC LIMIT 300")
    suspend fun search(q: String): List<MailMessage>

    /** 联系人备注/邮箱搜到后，把这些人发来的信也带出来（即使信里没写这个备注） */
    @Query("SELECT * FROM messages WHERE lower(fromAddr) IN (:emails) " +
            "AND folder IN ('INBOX','SENT','TRASH') ORDER BY date DESC LIMIT 300")
    suspend fun bySenders(emails: List<String>): List<MailMessage>

    @Query("SELECT id, subject, fromName, fromAddr FROM messages WHERE isAd = 1")
    suspend fun adCandidates(): List<AdCandidate>

    @Query("UPDATE messages SET isAd = 0 WHERE id = :id")
    suspend fun clearAd(id: Long)
}

@Dao
interface ContactDao {
    @Query("SELECT * FROM contacts ORDER BY lastReceivedAt DESC, createdAt DESC") suspend fun all(): List<Contact>
    @Query("SELECT * FROM contacts WHERE id = :id") suspend fun byId(id: Long): Contact?
    // 邮箱大小写不敏感：以前 A@x.com 和 a@x.com 会被当成两个人
    @Query("SELECT * FROM contacts WHERE lower(email) = lower(:email) LIMIT 1") suspend fun byEmail(email: String): Contact?
    @Query("SELECT * FROM contacts WHERE isImportant = 1 ORDER BY lastReceivedAt DESC") suspend fun important(): List<Contact>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(c: Contact): Long
    /** 手动建档用（收信不再自动调用）：没有才插，避免重复 */
    @Query("INSERT INTO contacts(email, remark, phone, org, note, isImportant, lastReceivedAt, createdAt) " +
            "SELECT :email, :remark, '', '', '', 0, :t, :t " +
            "WHERE NOT EXISTS(SELECT 1 FROM contacts WHERE lower(email) = lower(:email))")
    suspend fun ensureContact(email: String, remark: String, t: Long)
    @Update suspend fun update(c: Contact)
    @Query("DELETE FROM contacts WHERE id = :id") suspend fun delete(id: Long)
    @Query("UPDATE contacts SET lastReceivedAt = :t WHERE lower(email) = lower(:email)") suspend fun touch(email: String, t: Long)
    // 和邮件搜索一样要 ESCAPE：否则搜 "a_b" 会把下划线当通配符，搜 "\" 还会直接让 SQL 语法报错
    @Query("SELECT * FROM contacts WHERE email LIKE '%'||:q||'%' ESCAPE '\\' OR remark LIKE '%'||:q||'%' ESCAPE '\\' " +
            "OR phone LIKE '%'||:q||'%' ESCAPE '\\' OR org LIKE '%'||:q||'%' ESCAPE '\\' " +
            "OR note LIKE '%'||:q||'%' ESCAPE '\\' LIMIT 50")
    suspend fun search(q: String): List<Contact>
}

@Dao
interface OutboxDao {
    @Query("SELECT * FROM outbox ORDER BY updatedAt DESC") suspend fun all(): List<OutboxItem>
    /** 附件引用计数：删草稿前确认文件还有没有别的行在用（BUG-02） */
    @Query("SELECT COUNT(*) FROM outbox WHERE attachmentsJson LIKE '%' || :p || '%' AND id != :skip")
    suspend fun countAttachmentRefs(p: String, skip: Long): Int
    @Query("SELECT attachmentsJson FROM outbox WHERE attachmentsJson IS NOT NULL AND attachmentsJson != '' AND attachmentsJson != '[]'")
    suspend fun attachmentJsonAll(): List<String>
    @Query("SELECT * FROM outbox WHERE id = :id") suspend fun byId(id: Long): OutboxItem?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insert(o: OutboxItem): Long
    @Update suspend fun update(o: OutboxItem)
    @Query("DELETE FROM outbox WHERE id = :id") suspend fun delete(id: Long)
    @Query("DELETE FROM outbox WHERE accountId = :acc") suspend fun deleteByAccount(acc: Long)
    /** 抢占发送权：只有从「非发送中」改成「发送中」的那个 Worker 才真的发，避免两套任务同时投递同一封 */
    @Query("UPDATE outbox SET status = 'SENDING' WHERE id = :id AND (status NOT IN ('SENDING','SCHEDULED') OR updatedAt < :staleBefore)")
    suspend fun claimSending(id: Long, staleBefore: Long): Int
    /** 只有到点的定时任务能抢 SCHEDULED；立即任务/重试任务不能把定时信提前发出去 */
    @Query("UPDATE outbox SET status = 'SENDING' WHERE id = :id AND (status = 'SCHEDULED' OR (status = 'SENDING' AND updatedAt < :staleBefore))")
    suspend fun claimScheduled(id: Long, staleBefore: Long): Int
}
