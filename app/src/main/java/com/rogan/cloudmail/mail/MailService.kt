package com.rogan.cloudmail.mail

import android.content.Context
import com.rogan.cloudmail.data.*
import kotlinx.coroutines.sync.withLock
import java.util.*
import javax.mail.BodyPart
import javax.mail.FetchProfile
import javax.mail.Flags
import javax.mail.Folder
import javax.mail.Message
import javax.mail.Part
import javax.mail.Session
import javax.mail.Store
import javax.mail.Transport
import javax.mail.internet.*
import com.sun.mail.imap.IMAPFolder

object MailService {

    /* ---------- OAuth2 (Outlook 等) ---------- */

    const val MS_CLIENT_ID = "9e5f94bc-e8a4-4e73-b8be-63364c29d753"   // Thunderbird 公开客户端
    const val MS_REDIRECT = "https://localhost"
    const val MS_SCOPES = "openid profile email offline_access https://outlook.office.com/IMAP.AccessAsUser.All https://outlook.office.com/SMTP.Send"

    fun msAuthorizeUrl(codeChallenge: String) = "https://login.microsoftonline.com/common/oauth2/v2.0/authorize" +
            "?client_id=$MS_CLIENT_ID&response_type=code&redirect_uri=$MS_REDIRECT" +
            "&response_mode=query&scope=${java.net.URLEncoder.encode(MS_SCOPES, "UTF-8")}" +
            "&code_challenge=$codeChallenge&code_challenge_method=S256&prompt=select_account"

    /** OAuth 令牌(含 id_token)：id_token 中的 email/preferred_username 比访问令牌更可靠 */
    data class MsTokens(val access: String, val refresh: String, val expire: Long, val idToken: String)

    /** 用授权码换取令牌(需携带 PKCE 校验器)，返回完整令牌信息 */
    fun msExchangeToken(code: String, verifier: String): MsTokens {
        val body = "client_id=$MS_CLIENT_ID&grant_type=authorization_code" +
                "&code=${java.net.URLEncoder.encode(code, "UTF-8")}&redirect_uri=$MS_REDIRECT" +
                "&code_verifier=${java.net.URLEncoder.encode(verifier, "UTF-8")}"
        return msTokenRequest(body)
    }

    /** 用刷新令牌续期 */
    fun msRefreshToken(refresh: String): MsTokens {
        val body = "client_id=$MS_CLIENT_ID&grant_type=refresh_token" +
                "&refresh_token=${java.net.URLEncoder.encode(refresh, "UTF-8")}" +
                "&scope=${java.net.URLEncoder.encode(MS_SCOPES, "UTF-8")}"
        return msTokenRequest(body)
    }

    private fun msTokenRequest(form: String): MsTokens {
        val url = java.net.URL("https://login.microsoftonline.com/common/oauth2/v2.0/token")
        val conn = (url.openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connectTimeout = 20000; readTimeout = 20000
        }
        conn.outputStream.use { it.write(form.toByteArray()) }
        // 微软在授权失败时返回 HTTP 400，必须读 errorStream 才能拿到真实错误(否则只会显示 URL)
        val respText = try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            val errBody = runCatching { conn.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull()
            val desc = errBody?.let {
                runCatching { org.json.JSONObject(it).optString("error_description") }.getOrNull()
            }
            throw Exception(desc?.takeIf { it.isNotBlank() } ?: "网络请求失败(${e.message ?: "未知错误"})，请检查网络后重试")
        }
        val json = org.json.JSONObject(respText)
        if (json.has("error")) throw Exception("OAuth 失败：${json.optString("error_description")}")
        return MsTokens(
            access = json.getString("access_token"),
            refresh = json.optString("refresh_token", ""),
            expire = System.currentTimeMillis() + (json.optLong("expires_in", 3600) - 120) * 1000,
            idToken = json.optString("id_token", "")
        )
    }

    /** 内存令牌缓存：email -> 令牌信息 */
    private val tokenCache = java.util.concurrent.ConcurrentHashMap<String, MsTokens>()

    /** 返回可用令牌：过期前自动用刷新令牌续期 */
    /** 重新授权后丢掉内存里的旧令牌，下一次连接立刻用新授权 */
    fun invalidateToken(email: String) {
        tokenCache.remove(email)
        invalidateStore(email)
    }

    private val tokenLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    fun ensureToken(acc: Account): String {
        if (acc.oauthRefresh.isBlank()) return acc.password
        // 微软的刷新令牌是一次性的：两个线程同时拿同一个旧令牌去换，后一个必得 invalid_grant，
        // 并且会把新令牌写坏，用户被迫重新授权（BUG-21）。同一账号串行刷新，进锁后再看一次缓存。
        val lock = tokenLocks.getOrPut(acc.email) { Any() }
        synchronized(lock) {
        val cached = tokenCache[acc.email]
        if (cached != null && cached.expire > System.currentTimeMillis() + 60_000) return cached.access
        val t = msRefreshToken(cached?.refresh ?: acc.oauthRefresh)
        val newRefresh = t.refresh.ifBlank { acc.oauthRefresh }
        tokenCache[acc.email] = t.copy(refresh = newRefresh)
        // 微软的刷新令牌会「轮换」：换过一次新的，旧的就作废。
        // 以前只留在内存里，进程一重启又拿旧令牌去换 → invalid_grant，用户被迫重新授权。
        // 这里把新令牌、新刷新令牌、过期时间都写回账号表。
        runCatching {
            val c = com.rogan.cloudmail.data.Prefs.appCtx ?: return@runCatching
            val db = AppDatabase.get(c)
            kotlinx.coroutines.runBlocking {
                db.accounts().byEmail(acc.email)?.let { row ->
                    db.accounts().update(row.copy(
                        oauthToken = t.access,
                        oauthRefresh = newRefresh,
                        oauthExpire = t.expire
                    ))
                }
            }
        }
        return t.access
        }
    }

    /* ---------- 会话/连接 ---------- */

    private fun imapProps(acc: Account) = Properties().apply {
        put("mail.store.protocol", "imaps")
        put("mail.imaps.host", acc.imapHost)
        put("mail.imaps.port", acc.imapPort.toString())
        put("mail.imaps.ssl.enable", "true")
        put("mail.imaps.connectiontimeout", "15000")
        put("mail.imaps.timeout", "25000")
        // TCP 保活：让系统内核定期探测长连接，静默断网(切换基站/WiFi)时能尽快发现并重建，
        // 不再出现"连接看着还在、其实早就死了"导致新邮件迟迟不到
        put("mail.imaps.socket.keepalive", "true")
        put("mail.imaps.usesocketchannels", "false")
        put("mail.imaps.peek", "true")
        // 证书必须与主机名严格匹配：不校验的话，公共 WiFi 上用任意证书就能冒充
        // imap.qq.com 截获授权码与 OAuth 令牌
        put("mail.imaps.ssl.checkserveridentity", "true")
        put("mail.mime.decodetext.strict", "false")
        if (acc.oauthToken.isNotBlank() || acc.oauthRefresh.isNotBlank())
            put("mail.imaps.auth.mechanisms", "XOAUTH2")
    }

    /** 一条发信通道：服务器地址 + 端口 + 加密方式(ssl=465 直连加密 / starttls=587 明文升级加密) */
    private data class SmtpRoute(val host: String, val port: Int, val mode: String)

    /**
     * 发信通道候选：先按账号里配置的那条走；万一那条走不通(端口被运营商封、服务商不支持该加密方式、
     * 老配置端口写错)，自动换另一条常见通道再试。用户不需要懂 465/587 的区别，能发出去就行。
     */
    private fun smtpRoutes(acc: Account): List<SmtpRoute> {
        val host = acc.smtpHost.trim()
        val out = mutableListOf<SmtpRoute>()
        if (host.isNotBlank()) {
            out += SmtpRoute(host, acc.smtpPort, if (acc.smtpPort == 465) "ssl" else "starttls")
            if (acc.smtpPort != 465) out += SmtpRoute(host, 465, "ssl")
            if (acc.smtpPort != 587) out += SmtpRoute(host, 587, "starttls")
        }
        // 微软邮箱：个人号(outlook.com/hotmail/live)与商业号(365)的发信主机不同，
        // 老配置里写错一个字符就永远发不出去。这里把两个官方主机都补上，谁能通走谁。
        if (isMicrosoft(acc)) {
            listOf("smtp-mail.outlook.com", "smtp.office365.com").forEach { h ->
                out += SmtpRoute(h, 587, "starttls")
                out += SmtpRoute(h, 465, "ssl")
            }
        }
        return out.distinctBy { it.host.lowercase() + ":" + it.port }
    }

    /** 是否微软系邮箱(看服务商名与收发信主机，任何一项命中都算) */
    fun isMicrosoft(acc: Account): Boolean {
        val p = acc.provider.lowercase()
        val ih = acc.imapHost.lowercase()
        val sh = acc.smtpHost.lowercase()
        return p.contains("outlook") || p.contains("hotmail") || p.contains("live") ||
            p.contains("office365") || p.contains("microsoft") ||
            ih.contains("outlook") || ih.contains("office365") || ih.contains("hotmail") ||
            sh.contains("outlook") || sh.contains("office365") || sh.contains("hotmail")
    }

    private fun smtpProps(acc: Account, route: SmtpRoute, useOauth: Boolean = hasOauth(acc)) = Properties().apply {
        put("mail.transport.protocol", "smtp")
        put("mail.smtp.host", route.host)
        put("mail.smtp.port", route.port.toString())
        put("mail.smtp.auth", "true")
        put("mail.smtp.ssl.enable", (route.mode == "ssl").toString())
        put("mail.smtp.starttls.enable", (route.mode == "starttls").toString())
        // 只有服务器真的支持 STARTTLS 才继续：否则 587 通道会明文传密码
        put("mail.smtp.starttls.required", (route.mode == "starttls").toString())
        // 发信超时放宽：附件大、对方服务器慢的时候，超时太短会误判成"发送失败"
        put("mail.smtp.connectiontimeout", "10000")
        put("mail.smtp.timeout", "60000")
        put("mail.smtp.writetimeout", "60000")
        put("mail.smtp.socket.keepalive", "true")
        // 服务器证书与主机名严格匹配，避免中间人偷令牌。
        // 之前这行注释写着"严格匹配"、代码却是 false(还配了 ssl.trust 信任该主机的一切证书)，
        // 等于把注释里说的防护全关了 —— 现在改成真的开启。
        put("mail.smtp.ssl.checkserveridentity", "true")
        if (useOauth && hasOauth(acc)) {
            put("mail.smtp.auth.mechanisms", "XOAUTH2")
            put("mail.smtp.auth.xoauth2.disable", "false")
        }
    }

    private fun hasOauth(acc: Account) = acc.oauthToken.isNotBlank() || acc.oauthRefresh.isNotBlank()

    fun connectImap(acc: Account): Store {
        val token = ensureToken(acc)
        val session = Session.getInstance(imapProps(acc))
        val store = session.getStore("imaps")
        store.connect(acc.imapHost, acc.imapPort, acc.email, token)
        return store
    }

    /** 各服务商「已发送」文件夹名称不同，逐一尝试 */
    private fun sentFolder(store: Store): Folder? {
        for (name in listOf("Sent", "Sent Messages", "Sent Items", "已发送")) {
            val f = runCatching { store.getFolder(name) }.getOrNull()
            if (f != null && f.exists()) return f
        }
        return null
    }

    /** 登录验证，失败抛异常(消息可直接展示给用户) */
    fun verify(acc: Account) {
        connectImap(acc).use { it.getFolder("INBOX").open(Folder.READ_ONLY) }
    }

    /* ---------- 收件同步 ---------- */

    // IMAP 长连接复用(email -> Store)：避免每轮同步都重建 SSL+登录(每次要好几秒，收新邮件动辄20多秒)。
    // 连接保持不断，每秒轮询只做一次轻量增量检查，新邮件 1~3 秒即可到达列表。
    private val storeCache = java.util.concurrent.ConcurrentHashMap<String, Store>()
    // 每个账号已拉取过的最大 UID：下一轮只拉这个 UID 之后的新邮件(增量同步)
    private val lastSeenUid = java.util.concurrent.ConcurrentHashMap<String, Long>()
    // 已发送文件夹改为低频扫描(每 30 轮一次)，不拖慢高频收信检查
    private val sentScanCounter = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private fun getStore(acc: Account): Store {
        val c = storeCache[acc.email]
        if (c != null && runCatching { c.isConnected }.getOrDefault(false)) return c
        runCatching { c?.close() }
        val s = connectImap(acc)
        storeCache[acc.email] = s
        return s
    }

    /** 丢弃某个账号缓存的连接：长连接可能"看着还在、其实已经断了"，
     *  出错后必须彻底重建，否则每轮同步都在同一条死连接上失败，表现为邮件迟迟不到 */
    private fun invalidateStore(email: String) {
        runCatching { storeCache.remove(email)?.let { st -> runCatching { st.close() } } }
    }

    // 每账号一把互斥锁：轮询同步与打开正文共用同一条长连接，同一 IMAPFolder 并发 open/close
    // 会协议冲突，表现为“正文一直加载不出来/等一会没反应”，返回重进又正常。串行化后彻底解决。
    private val folderMutexes = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()
    private fun mutexFor(email: String) =
        folderMutexes.computeIfAbsent(email) { kotlinx.coroutines.sync.Mutex() }

    /** 同步单个账号，返回新收到的邮件(用于通知)。连接复用+增量 UID，速度极快。
     *  每账号互斥：避免与 loadFull 并发操作同一 IMAP 连接。
     *  自愈：任何一次同步失败，立刻丢掉这条(可能早已静默断开的)长连接并用全新连接重试一次，
     *  保证"网络抖动一次不会让收信卡住十几秒"。 */
    suspend fun syncAccount(ctx: Context, acc: Account, db: AppDatabase): List<MailMessage> =
        mutexFor(acc.email).withLock {
            try {
                syncOnce(ctx, acc, db)
            } catch (first: Throwable) {
                invalidateStore(acc.email)
                try {
                    syncOnce(ctx, acc, db)
                } catch (second: Throwable) {
                    throw second
                }
            }
        }

    private suspend fun syncOnce(ctx: Context, acc: Account, db: AppDatabase): List<MailMessage> {
        val newInbox = mutableListOf<MailMessage>()
        val store = getStore(acc)
        val inbox = store.getFolder("INBOX")
        if (!inbox.isOpen) inbox.open(Folder.READ_ONLY)
        val uidFolder = inbox as UIDFolder
        // 基线必须持久化：以前只放在内存 lastSeenUid 里，进程一重启就又按「最新 50 封」重新建，
        // 离线期间积压超过 50 封时，第 51 封及更早的新邮件永远落在基线之外、再也同步不到。
        // 现在把每轮看到的最高 UID 写进 Prefs，重启后直接从这个 UID 往后增量拉，一封都不跳。
        val baseKey = "uid_base_" + acc.email
        val validityKey = "uid_validity_" + acc.email
        val resetKey = "uid_validity_reset_" + acc.email
        val uidValidity = runCatching { uidFolder.uidValidity }.getOrNull()
        val oldValidity = runCatching { com.rogan.cloudmail.data.Prefs.uiString(validityKey, "").toLongOrNull() }.getOrNull()
        var validityChanged = false
        if (uidValidity != null && oldValidity != null && oldValidity != uidValidity) {
            // RFC 3501：UIDVALIDITY 变化意味着旧 UID 全部失效。绝不能拿旧 UID 去判「服务器没有」，
            // 否则会把本地最多 300 封整批永久删除。这里把基线推到当前最新 UID，只接收之后的新信，
            // 本地旧邮件保留；并在一段时间内跳过删除对账，给用户留出自行清理的时间。
            validityChanged = true
            val uidNextNow = runCatching { uidFolder.uidNext }.getOrDefault(1L)
            val newBase = (uidNextNow - 1L).coerceAtLeast(0L)
            lastSeenUid[acc.email] = newBase
            runCatching { com.rogan.cloudmail.data.Prefs.setUiString(baseKey, newBase.toString()) }
            runCatching { com.rogan.cloudmail.data.Prefs.setUiString(resetKey, System.currentTimeMillis().toString()) }
        }
        if (uidValidity != null) runCatching { com.rogan.cloudmail.data.Prefs.setUiString(validityKey, uidValidity.toString()) }
        val seen0 = lastSeenUid[acc.email] ?: com.rogan.cloudmail.data.Prefs.uiString(baseKey).toLongOrNull()
        if (seen0 != null && lastSeenUid[acc.email] == null) lastSeenUid[acc.email] = seen0
        if (seen0 == null) {
            // 只在「这台设备第一次同步这个账号」时进入：从最新往回拉 300 封建立基线
            // (分块拉取，大邮箱也不会卡住)，同时把库里缺的补进来
            var maxUid = 0L
            val uidNext = runCatching { uidFolder.uidNext }.getOrDefault(1L)
            val want = 300L
            val start = maxOf(1L, uidNext - want)
            // 失败后 2 分钟内不再重试首同步：8 秒一轮的兜底轮询否则会反复拉 300 封，越拉越慢
            val retryKey = "uid_retry_" + acc.email
            val lastFail = com.rogan.cloudmail.data.Prefs.uiString(retryKey).toLongOrNull() ?: 0L
            if (lastFail > 0 && System.currentTimeMillis() - lastFail < 120_000L) {
                runCatching { if (inbox.isOpen) inbox.close(false) }
                return emptyList()
            }
            val fetched = runCatching { uidFolder.getMessagesByUID(start, uidNext - 1) }
                .getOrNull()?.toList()
            // 拉取失败时绝不能把基线写死：以前异常被吞成空列表，仍把基线持久化为 uidNext-1，
            // 结果是整个邮箱的历史邮件永远落在基线之外，之后再也同步不到，只能删账号重加
            if (fetched == null) {
                runCatching {
                    com.rogan.cloudmail.data.Prefs.setUiString(retryKey, System.currentTimeMillis().toString())
                }
                runCatching { if (inbox.isOpen) inbox.close(false) }
                throw java.io.IOException("首次同步拉取历史邮件失败，稍后自动重试")
            }
            runCatching { com.rogan.cloudmail.data.Prefs.setUiString(retryKey, "") }
            val recent = fetched
            for (m in recent) {
                if (m.isExpunged) continue
                val uid = uidFolder.getUID(m)
                if (uid > maxUid) maxUid = uid
                // 判重不看文件夹：删进回收站的邮件 folder 已不是 INBOX，
                // 按 (账号+INBOX+uid) 查会查不到 → 又被插回收件箱（删了重启就复活）
                if (db.messages().countByUidAny(acc.id, uid.toString()) > 0) continue
                if (dupByMessageId(db, acc.id, m)) continue
                val ent = toEntity(acc.id, "INBOX", uid.toString(), m, ctx)
                // 关键：把数据库返回的自增 id 挂回实体。
                // 以前丢了这一步，返回给通知的邮件 id 恒为 0 →
                // 通知点开只带不到 openMessageId(于是只打开列表)、通知编号全是 0(新信互相顶掉)、
                // 通知上的「删除」也删不到东西。
                val rowId = db.messages().insert(ent)
                val row = ent.copy(id = rowId)
                rememberSender(db, row)
                // 首次建立基线拉到的都是邮箱里的存量信，不是「刚到达的新邮件」：
                // 以前把它们全当新邮件逐条弹通知，添加一个 40 封未读的账号会一次性响 40 次。
                // 现在基线导入不产生通知，只有基线之后真正新到的邮件才提醒。
            }
            lastSeenUid[acc.email] = maxOf(maxUid, uidNext - 1)
            // 只有在完整拉取并成功入库后，才把基线固化到本地
            runCatching { com.rogan.cloudmail.data.Prefs.setUiString(baseKey, lastSeenUid[acc.email].toString()) }
        } else {
            // 之后每一轮：只拉基线 UID 之后的新邮件(通常 0 封，一次轻量查询，亚秒级完成)
            val fresh = uidFolder.getMessagesByUID((seen0 ?: 0L) + 1, UIDFolder.LASTUID)
            newInbox += insertNew(ctx, acc, db, uidFolder, fresh)
            lastSeenUid[acc.email]?.let {
                runCatching { com.rogan.cloudmail.data.Prefs.setUiString(baseKey, it.toString()) }
            }
        }
        // 每 30 轮做一次服务器删除对账（在关闭 folder 之前）
        val reconcileRound = ((sentScanCounter[acc.email] ?: 0) + 1) >= 30
        val resetAt = runCatching { com.rogan.cloudmail.data.Prefs.uiString(resetKey, "0").toLongOrNull() }.getOrNull() ?: 0L
        val recentlyReset = resetAt > 0L && System.currentTimeMillis() - resetAt < 30L * 24 * 60 * 60 * 1000
        if (reconcileRound && !validityChanged && !recentlyReset) {
            runCatching { reconcileInboxDeletions(ctx, acc, db, uidFolder) }
        }
        runCatching { if (inbox.isOpen) inbox.close(false) }

        // 同步服务器上已有的已发送邮件：低频(每 30 轮一次)，收信检查保持最快
        val n = (sentScanCounter[acc.email] ?: 0) + 1
        if (n >= 30) {
            sentScanCounter[acc.email] = 0
            runCatching {
                val sent = sentFolder(store)
                if (sent != null) {
                    sent.open(Folder.READ_ONLY)
                    for (m in sent.messages.toList().takeLast(50)) {
                        if (m.isExpunged) continue
                        val uid = (sent as UIDFolder).getUID(m).toString()
                        if (db.messages().byUid(acc.id, "SENT", uid) == null && !dupByMessageId(db, acc.id, m))
                            db.messages().insert(toEntity(acc.id, "SENT", uid, m, ctx))
                    }
                    sent.close(false)
                }
            }
        } else sentScanCounter[acc.email] = n
        // 本地已发送副本 vs 服务器已同步副本：Message-ID 被服务器重写时，
        // 同一封自发/已发送邮件会留下两条。这里只清理“本地 local_ 副本 + 服务器副本
        // 同主题/同收件人/10 分钟内”的情况，保留服务器那份，不误删正常已发送。
        runCatching { dedupeLocalSentCopies(ctx, acc, db) }
        // 服务器 → 本机：已读/星标/已回复对账（网页端操作过的东西，本机也要跟着变）
        runCatching { refreshFlags(ctx, acc, db) }
        return newInbox
    }

    private suspend fun dedupeLocalSentCopies(ctx: Context, acc: Account, db: AppDatabase) {
        val rows = runCatching { db.messages().byAccount(acc.id) }.getOrDefault(emptyList())
        val locals = rows.filter { it.folder == "SENT" && it.uid.startsWith("local_") }
        if (locals.isEmpty()) return
        val servers = rows.filter { it.folder == "SENT" && !it.uid.startsWith("local_") }
        if (servers.isEmpty()) return
        for (local in locals) {
            val twin = servers.firstOrNull {
                // 主题+收件人+10 分钟太宽：同一线程连续两条回复会被当成同一封，第二封的本地副本
                // 被删掉、服务器副本还没回来，「已发送」里短暂少一封（服务商不存已发送则永久丢失）（BUG-41）。
                // 两边都有 Message-ID 时必须一致才算同一封。
                val midOk = local.messageId.isBlank() || it.messageId.isBlank() ||
                    local.messageId.trim().equals(it.messageId.trim(), ignoreCase = true)
                midOk &&
                    it.subject.trim() == local.subject.trim() &&
                    it.toAddr.trim().equals(local.toAddr.trim(), ignoreCase = true) &&
                    kotlin.math.abs(it.date - local.date) < 10 * 60_000L
            } ?: continue
            runCatching { purgeLocal(ctx, db, listOf(local.id)) }
            runCatching { db.messages().deleteForever(local.id) }
        }
    }


    /**
     * 服务器对账：用户在网页/其他客户端把邮件从收件箱删除后，本地也要消失。
     * 只对最近 300 封、每 30 轮同步做一次，避免每轮 300 次 UID 查询拖慢收信；
     * 只有 getMessageByUID 成功返回 null（确认服务器没有）才删，网络异常不动本地。
     */
    private suspend fun reconcileInboxDeletions(
        ctx: Context, acc: Account, db: AppDatabase, uidFolder: UIDFolder
    ) {
        val local = runCatching { db.messages().inboxForAccount(acc.id) }.getOrDefault(emptyList())
        if (local.isEmpty()) return
        val gone = mutableListOf<Long>()
        for (m in local.take(300)) {
            val uid = m.uid.toLongOrNull() ?: continue
            if (uid <= 0L) continue
            val res = runCatching { uidFolder.getMessageByUID(uid) }
            if (res.isSuccess && res.getOrNull() == null) gone += m.id
        }
        if (gone.isEmpty()) return
        // 一律先进本机回收站，绝不在这里永久删除。以前 ≤20 封走 purgeLocal + deleteForever，
        // 只要对账判断错了（UIDVALIDITY 变化、服务端迁移、代理返回异常），用户的邮件和附件
        // 就被不可恢复地删掉（BUG-06）。进回收站同样从列表消失，用户想清空自己清空即可。
        runCatching { db.messages().moveToTrash(gone) }
        if (gone.isNotEmpty()) runCatching { com.rogan.cloudmail.widget.PriorityWidgetStore.publish(ctx) }
    }

    /** 增量入库：把 UID 大于基线且库里没有的邮件插入，返回新邮件并推进基线(轮询与推送线程共用，幂等) */
    private suspend fun insertNew(ctx: Context, acc: Account, db: AppDatabase,
                                  uidFolder: UIDFolder, msgs: Array<out Message>): List<MailMessage> {
        val out = mutableListOf<MailMessage>()
        val seen = lastSeenUid[acc.email] ?: 0L
        var maxUid = seen
        for (m in msgs) {
            if (m == null || m.isExpunged) continue
            val uid = uidFolder.getUID(m)
            if (uid > maxUid) maxUid = uid
            if (uid <= seen) continue
            if (db.messages().countByUidAny(acc.id, uid.toString()) > 0) continue
            // 同一封邮件已经在库里(自己给自己发信/推送与同步竞态)：不再插第二条。
            // 如果是自己发给自己的信，本地 SENT 副本已存在，但用户仍应收到一次新邮件通知，
            // 所以把已有的 SENT 行交给通知层（只新增通知，不新增重复行）。
            val midNorm = normMessageId(runCatching { m.getHeader("Message-ID")?.firstOrNull() }.getOrNull())
            if (midNorm.length >= 4) {
                val existing = db.messages().byNormMessageId(acc.id, midNorm)
                if (existing != null) {
                    if (isSelfAddressed(m, acc.email)) out.add(existing)
                    continue
                }
            }
            val ent = toEntity(acc.id, "INBOX", uid.toString(), m, ctx)
            val rowId = db.messages().insert(ent)
            val row = ent.copy(id = rowId)
            rememberSender(db, row)
            if (!row.isRead) out.add(row)
        }
        if (maxUid > (lastSeenUid[acc.email] ?: 0L)) {
            lastSeenUid[acc.email] = maxUid
            runCatching {
                com.rogan.cloudmail.data.Prefs.setUiString("uid_base_" + acc.email, maxUid.toString())
            }
        }
        return out
    }

    /** 收件人里是否包含自己的地址（给自己发信） */
    private fun isSelfAddressed(m: Message, email: String): Boolean = runCatching {
        m.allRecipients?.any { (it as? InternetAddress)?.address.equals(email, ignoreCase = true) } == true
    }.getOrDefault(false)

    /** 收到来信只刷新「已有联系人」的最后来信时间，不再自动新增联系人。 */
    /**
     * 记住发件人：只更新「已经存在」的联系人的往来时间，绝不自动新建联系人。
     *
     * 以前这里会把每个来信地址都 ensureContact 成联系人——只要收到一次陌生人来信/机构通知，
     * 联系人里就凭空多出一条，用户没手动添加却越积越多。现在新地址不建档，联系人列表只放用户自己加的人。
     */
    private fun rememberSender(db: AppDatabase, m: MailMessage) {
        val addr = m.fromAddr.trim()
        if (addr.isBlank() || !addr.contains("@")) return
        runCatching {
            kotlinx.coroutines.runBlocking {
                if (db.contacts().byEmail(addr) != null) db.contacts().touch(addr, m.date)
            }
        }
    }

    /* ---------- IMAP IDLE 推送(比轮询更快) ---------- */

    // 推送版本号：IDLE 线程每收到新邮件就 +1，界面检测到变化立即刷新列表并回顶
    @Volatile var pushVersion = 0
    private val pushStarted = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    // 每条 IDLE 长连接的实际对象与进入空闲的时刻：看门狗按这两个表判断"是真在等推送，还是卡死在死连接上"
    private val idleStores = java.util.concurrent.ConcurrentHashMap<String, Store>()
    private val idleEnteredAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val idleFolderRef = java.util.concurrent.ConcurrentHashMap<String, com.sun.mail.imap.IMAPFolder>()

    /** 为每个账号启动 IMAP IDLE 长连接推送线程：服务器一有新邮件毫秒级主动通知。
     *  关键修复：
     *  1) 断线重连退避从 2→4→8…→60 秒改成 0.4→1→2→3→5 秒(封顶 5 秒)：之前一次抖动就退到 16/32 秒，
     *     正好表现为"邮件要等十几二十秒才出现"；
     *  2) 加看门狗：IDLE 卡在一条已静默死亡的连接上(手机切网/基站切换最常见)时，
     *     120 秒内没有收到任何服务器事件就强制掐断这条连接，立刻重建；
     *  3) 每轮进入 IDLE 前先做一次增量追赶，重建连接期间的邮件不会漏。 */
    private val pushThreads = java.util.concurrent.ConcurrentHashMap<String, Thread>()

    /** 上一次投递是否"部分收件人未送达"：SendWorker 据此提示用户，而不是谎报全部成功 */
    @Volatile var lastPartialNote: String = ""

    /** startPush 与 stopPush/stopAllPush 必须互斥：
     *  否则「刚 putIfAbsent 还没登记线程」时被 stopAllPush 摘掉，线程随后启动后就永远退不出去
     *  （pushStarted 已空、pushThreads 里却挂着一条 IDLE 线程），关掉实时收信后仍在耗电重连（BUG-20） */
    private val pushLock = Any()

    fun startPush(ctx: Context, acc: Account, db: AppDatabase) {
        // 设置里关掉「后台实时收信」后，任何调用方（包括主页每次刷新）都不该再拉起长连接
        if (!MailPushService.isEnabled(ctx)) return
        synchronized(pushLock) {
        if (pushStarted.putIfAbsent(acc.email, true) != null) return
        val worker = Thread {
            var backoff = 400L
            var authBackoff = 60_000L
            // 退出条件：这条线程被 stopPush 从表里摘掉（或已换成新线程 / 开关已关）就结束
            while (pushThreads[acc.email] === Thread.currentThread() && pushStarted[acc.email] == true) {
                var store: Store? = null
                val sessionStart = System.currentTimeMillis()
                try {
                    // 进入 IDLE 前先追赶一次：上一次连接断开期间到达的邮件在这里补齐
                    kotlinx.coroutines.runBlocking { runCatching { syncAccount(ctx, acc, db) } }
                    store = connectImap(acc)
                    idleStores[acc.email] = store
                    val f = store.getFolder("INBOX") as com.sun.mail.imap.IMAPFolder
                    idleFolderRef[acc.email] = f
                    if (!f.isOpen) f.open(Folder.READ_ONLY)
                    while (f.isOpen) {
                        idleEnteredAt[acc.email] = System.currentTimeMillis()
                        try {
                            f.idle() // 阻塞直到服务器推送(新邮件/状态变化)或连接被掐断
                        } catch (e: Exception) {
                            break
                        }
                        idleEnteredAt[acc.email] = 0L
                        // 服务器有新事件 → 立刻走一次标准增量同步(独立连接、自带去重与自愈)，
                        // 避免在这里直接操作正在 IDLE 的那条连接造成协议冲突
                        val newOnes = kotlinx.coroutines.runBlocking {
                            runCatching { syncAccount(ctx, acc, db) }.getOrDefault(emptyList())
                        }
                        kotlinx.coroutines.runBlocking {
                            // 自己发给自己的信：本地 SENT 行和服务器 INBOX 副本是同一条记录，
                            // insertNew 只把已有的 SENT 行交回来。这里必须和 SyncWorker 一样放行 SENT，
                            // 否则 IDLE 先抢到同步权时这封新邮件通知会被永久丢掉。
                            newOnes.filter { it.folder == "INBOX" || it.folder == "SENT" }
                                .forEach { SyncWorker.notifyNew(ctx, it.accountId, it) }
                        }
                        if (newOnes.isNotEmpty()) pushVersion++
                    }
                    runCatching { if (f.isOpen) f.close(false) }
                } catch (t: Throwable) {
                    // 授权码/令牌已失效时必须退到分钟级：以前一律 0.4→5 秒重连，
                    // 密码错了就每 5 秒被服务器拒一次（部分服务商连续失败会临时封 IP / 锁定账号）
                    if (isAuthError(t)) {
                        try { Thread.sleep(authBackoff) } catch (e: InterruptedException) {
                            pushStarted.remove(acc.email); return@Thread
                        }
                        authBackoff = minOf(authBackoff * 2, 15 * 60_000L)
                        continue
                    }
                } finally {
                    idleEnteredAt[acc.email] = 0L
                    idleFolderRef.remove(acc.email)
                    idleStores.remove(acc.email)
                    runCatching { store?.close() }
                }
                // 连接曾经稳定跑过一段时间(>60 秒) → 退避归零，重新抖动时还是秒级恢复
                if (System.currentTimeMillis() - sessionStart > 60_000) { backoff = 400L; authBackoff = 60_000L }
                try { Thread.sleep(backoff) } catch (e: InterruptedException) { pushStarted.remove(acc.email); return@Thread }
                backoff = minOf(backoff * 2, 5000L)
            }
        }
        worker.isDaemon = true
        worker.name = "cloudmail-idle-${acc.email}"
        pushThreads[acc.email] = worker
        worker.start()
        }

        // 看门狗：每分钟检查一次，某账号在 IDLE 里"无声无息"超过 120 秒说明连接已死(RFC 里服务器
        // 30 分钟内必回事件，正常情况下不会有 2 分钟静默)，直接掐断连接让上面的循环立刻重建
        if (watchdogStarted.compareAndSet(false, true)) {
            Thread {
                while (true) {
                    try { Thread.sleep(20_000) } catch (e: InterruptedException) { return@Thread }
                    for (email in idleStores.keys.toList()) {
                        val entered = idleEnteredAt[email] ?: 0L
                        if (entered > 0L && System.currentTimeMillis() - entered > 120_000L) {
                            runCatching { idleFolderRef[email]?.close(false) }
                            runCatching { idleStores[email]?.close() }
                        }
                    }
                }
            }.apply { isDaemon = true; name = "cloudmail-idle-watchdog" }.start()
        }
    }

    private val watchdogStarted = java.util.concurrent.atomic.AtomicBoolean(false)

    /** 停掉某个账号的 IDLE 长连接线程（关闭实时收信、删除账号时调用） */
    fun stopPush(email: String) {
        synchronized(pushLock) {
            val t = pushThreads.remove(email)
            pushStarted.remove(email)
            runCatching { t?.interrupt() }
            kickPush(email)
        }
    }

    /** 关掉实时收信：所有账号的长线程一起停 */
    fun stopAllPush() {
        pushThreads.keys.toList().forEach { stopPush(it) }
    }

    /** 删除账号后彻底清内存状态：IDLE 线程、缓存连接、UID 基线、令牌、互斥锁。
     *  以前只删数据库，线程还在以 0.4→5 秒退避无限重连，既耗电又可能触发服务商风控。 */
    fun forgetAccount(email: String) {
        // 删账号后重新添加同一邮箱，旧 UID 基线/UIDVALIDITY 还留在 Prefs 里，
        // 新账号会以为"已经同步到某个很靠后的 UID"，历史邮件一封都导不进来（BUG-08）
        listOf("uid_base_", "uid_validity_", "uid_validity_reset_", "uid_retry_").forEach { k ->
            runCatching { com.rogan.cloudmail.data.Prefs.setUiString(k + email, "") }
        }
        stopPush(email)
        runCatching { storeCache.remove(email)?.close() }
        lastSeenUid.remove(email)
        sentScanCounter.remove(email)
        prefetchAt.remove(email)
        tokenCache.remove(email)
        folderMutexes.remove(email)
    }

    /** 主动踢一下某个账号：设置页"立即重连"、网络恢复广播都可调用 */
    fun kickPush(email: String) {
        // 关闭 IMAP Store 可能等网络超时（IDLE 连接尤其明显）。以前在设置页开关里
        // 主线程直接调用，界面就卡住甚至 ANR；这里统一丢到后台线程，调用方立即返回。
        Thread {
            runCatching { idleFolderRef.remove(email)?.close(false) }
            runCatching { idleStores.remove(email)?.close() }
        }.apply { isDaemon = true; name = "cloudmail-kick-${email}" }.start()
    }

    /** 异常链里是否是「登录被拒」类错误（授权码错、令牌失效、账号被临时限制） */
    private fun isAuthError(t: Throwable): Boolean {
        var e: Throwable? = t
        var depth = 0
        while (e != null && depth < 6) {
            if (e is javax.mail.AuthenticationFailedException) return true
            val m = (e.message ?: "")
            if (listOf("AUTHENTICATE", "authentication failed", "auth failed", "Invalid credentials",
                       "invalid login", "LOGIN failed", "认证失败", "授权码", "用户名或密码").any {
                    m.contains(it, ignoreCase = true)
                }) return true
            e = e.cause
            depth++
        }
        return false
    }

    /** 把「已读」写回服务器：网页端/其它设备才不会一直显示未读。
     *  用独立连接做，避免与正在 IDLE 的那条长连接抢协议状态；失败静默（不影响本地已读）。 */
    private val seenGate = java.util.concurrent.Semaphore(2)

    fun markSeenOnServer(acc: Account, mailbox: String, uid: String) {
        val u = uid.toLongOrNull() ?: return
        Thread {
            if (!runCatching { seenGate.tryAcquire(10, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(false)) return@Thread
            try {
            runCatching {
                connectImap(acc).use { store ->
                    val f = if (mailbox == "SENT") sentFolder(store) ?: return@use else store.getFolder("INBOX")
                    if (!f.exists()) return@use
                    f.open(Folder.READ_WRITE)
                    runCatching {
                        (f as UIDFolder).getMessageByUID(u)?.setFlag(Flags.Flag.SEEN, true)
                    }
                    // 只标记已读，绝不能 close(true)：那会把整个文件夹里其他客户端标记待删的信一起 expunge
                    runCatching { f.close(false) }
                }
            }
            } finally { seenGate.release() }
        }.apply { isDaemon = true; name = "cloudmail-seen-${acc.email}" }.start()
    }

    /** 批量把「已读」写回服务器：同一账号只建一条连接，同一文件夹只开一次。
     *  「全部标为已读」以前每封起一个线程、各自新建 IMAP 连接，20+ 并发会被
     *  QQ/163 等服务商限流，失败又被静默吞掉，网页端仍一片未读。 */
    fun markSeenBatch(acc: Account, items: List<Pair<String, String>>) {
        if (items.isEmpty()) return
        Thread {
            runCatching {
                connectImap(acc).use { store ->
                    items.groupBy { it.first }.forEach { (mailbox, group) ->
                        runCatching {
                            val f = if (mailbox == "SENT") sentFolder(store) ?: return@runCatching else store.getFolder("INBOX")
                            if (!f.exists()) return@runCatching
                            f.open(Folder.READ_WRITE)
                            group.mapNotNull { it.second.toLongOrNull() }.forEach { u ->
                                runCatching { (f as UIDFolder).getMessageByUID(u)?.setFlag(Flags.Flag.SEEN, true) }
                            }
                            runCatching { f.close(false) }
                        }
                    }
                }
            }
        }.apply { isDaemon = true; name = "cloudmail-seen-batch-${acc.email}" }.start()
    }

    private val flagGate = java.util.concurrent.Semaphore(2)

    /** 邮箱名 → 真正的 IMAP 文件夹 */
    private fun folderForMailbox(store: Store, mailbox: String): Folder? = when (mailbox) {
        "SENT" -> sentFolder(store)
        "DRAFT" -> mailboxFolder(store, "DRAFT")
        "TRASH" -> runCatching { store.getFolder("INBOX") }.getOrNull()
        else -> runCatching { store.getFolder("INBOX") }.getOrNull()
    }

    /** 服务器「永久 flags」里是否支持这个标记：QQ/163 都支持 \Seen / \Flagged / \Answered，
     *  但个别自建服务器不支持，写不进去就别假装写成功。 */
    private fun supportsFlag(f: Folder, flag: Flags.Flag): Boolean = runCatching {
        (f as IMAPFolder).permanentFlags?.contains(flag) == true
    }.getOrDefault(true)

    /** 通用 flags 回写（已读 / 星标 / 已回复，value=false 表示清掉）。
     *  失败静默：本地状态不被拖住，但也不会谎称同步成功。 */
    fun setFlagOnServer(acc: Account, mailbox: String, uid: String, flag: Flags.Flag, value: Boolean) {
        val u = uid.toLongOrNull() ?: return
        Thread {
            if (!runCatching { flagGate.tryAcquire(10, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(false)) return@Thread
            try {
                runCatching {
                    connectImap(acc).use { store ->
                        val f = folderForMailbox(store, mailbox) ?: return@use
                        if (!f.exists()) return@use
                        f.open(Folder.READ_WRITE)
                        if (supportsFlag(f, flag)) {
                            runCatching { (f as UIDFolder).getMessageByUID(u)?.setFlag(flag, value) }
                        }
                        runCatching { f.close(false) }
                    }
                }
            } finally { flagGate.release() }
        }.apply { isDaemon = true; name = "cloudmail-flag-${acc.email}" }.start()
    }

    /** 服务器 → 本机：把已读 / 星标 / 已回复拉回来（每 20 轮做一次，避免频繁大 FETCH）。
     *  以前只拉新邮件，网页端读过、标过星、回复过的信，这边永远不变，等于单向同步。 */
    private val flagsLastAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    suspend fun refreshFlags(ctx: Context, acc: Account, db: AppDatabase) {
        // 按时间节流（25 秒），不再按「第 20 轮」：以前 20 轮在后台可能要几小时，
        // 别的 App 里读完邮件，这边一直显示未读。IDLE 每次收到服务器事件都会走到这里，
        // 所以对方读完 25 秒内这边就会变成已读。
        val now = System.currentTimeMillis()
        val last = flagsLastAt[acc.email] ?: 0L
        if (now - last < 25_000L) return
        flagsLastAt[acc.email] = now
        runCatching {
            connectImap(acc).use { store ->
                listOf("INBOX" to 220L, "SENT" to 90L).forEach { (mailbox, span) ->
                    runCatching {
                        val f = folderForMailbox(store, mailbox) ?: return@runCatching
                        if (!f.exists()) return@runCatching
                        f.open(Folder.READ_ONLY)
                        val uidf = f as UIDFolder
                        val lastUid = uidf.uidNext - 1
                        if (lastUid <= 0) { runCatching { f.close(false) }; return@runCatching }
                        val from = (lastUid - span).coerceAtLeast(1L)
                        val arr = runCatching { uidf.getMessagesByUID(from, lastUid) }.getOrNull()
                        if (arr == null) { runCatching { f.close(false) }; return@runCatching }
                        val list: List<Message> = arr.toList()
                        val fp = FetchProfile()
                        fp.add(FetchProfile.Item.FLAGS)
                        runCatching { (f as IMAPFolder).fetch(list.toTypedArray(), fp) }
                        val byUid = db.messages().byAccount(acc.id)
                            .filter { it.folder == mailbox }
                            .associateBy { it.uid }
                        list.forEach { msg ->
                            val uid = runCatching { uidf.getUID(msg) }.getOrNull() ?: return@forEach
                            val row = byUid[uid.toString()] ?: return@forEach
                            val seen = runCatching { msg.isSet(Flags.Flag.SEEN) }.getOrDefault(row.isRead)
                            val star = runCatching { msg.isSet(Flags.Flag.FLAGGED) }.getOrDefault(row.isStarred)
                            val ans = runCatching { msg.isSet(Flags.Flag.ANSWERED) }.getOrDefault(row.answered)
                            if (seen != row.isRead) runCatching { db.messages().setRead(row.id, seen) }
                            if (star != row.isStarred) runCatching { db.messages().setStar(row.id, star) }
                            if (ans != row.answered) runCatching { db.messages().setAnswered(row.id, ans) }
                        }
                        runCatching { f.close(false) }
                    }
                }
            }
        }
    }

    /** 规范化 Message-ID：去掉尖括号/空白并转小写，用于跨文件夹判重 */
    private fun normMessageId(raw: String?) =
        (raw ?: "").trim().removePrefix("<").removeSuffix(">").trim().lowercase()

    /** 这封信是否已经存过(任一文件夹)。Message-ID 缺失时返回 false，退回按 uid 判重 */
    private suspend fun dupByMessageId(db: AppDatabase, accId: Long, m: Message): Boolean {
        val mid = runCatching { m.getHeader("Message-ID")?.firstOrNull() }.getOrNull()
        val norm = normMessageId(mid)
        if (norm.length < 4) return false
        return runCatching { db.messages().countByNormMessageId(accId, norm) > 0 }.getOrDefault(false)
    }

    private fun toEntity(accId: Long, folder: String, uid: String, m: Message, ctx: Context): MailMessage {
        val from = m.from?.firstOrNull() as? InternetAddress
        val subject = runCatching { m.subject ?: "" }.getOrDefault("")
        val date = runCatching { m.sentDate?.time ?: m.receivedDate?.time ?: System.currentTimeMillis() }
            .getOrDefault(System.currentTimeMillis())
        val to = runCatching { m.getRecipients(Message.RecipientType.TO)?.joinToString(",") { (it as InternetAddress).address } }.getOrDefault("")
        val cc = runCatching { m.getRecipients(Message.RecipientType.CC)?.joinToString(",") { (it as InternetAddress).address } }.getOrDefault("")
        // 统一分类：安全提醒/验证码绝不标广告；营销邮件仍保留广告标记。
        // 以前只看 List-Unsubscribe，QQ 邮箱团队的安全提醒也带退订头，结果被误标广告。
        val listUnsub = runCatching { m.getHeader("List-Unsubscribe")?.isNotEmpty() == true }.getOrDefault(false)
        val ad = com.rogan.cloudmail.data.MailClassify.isAd(
            subject = subject,
            fromName = from?.personal ?: "",
            fromAddr = from?.address ?: "",
            listUnsubscribe = listUnsub
        )
        return MailMessage(
            accountId = accId, folder = folder, uid = uid,
            messageId = runCatching { m.getHeader("Message-ID")?.firstOrNull() ?: "" }.getOrDefault(""),
            subject = subject,
            fromAddr = from?.address ?: "", fromName = from?.personal ?: from?.address ?: "",
            toAddr = to ?: "", ccAddr = cc ?: "", date = date,
            bodyHtml = "", snippet = subject,
            isRead = runCatching { m.isSet(Flags.Flag.SEEN) }.getOrDefault(false),
            answered = runCatching { m.isSet(Flags.Flag.ANSWERED) }.getOrDefault(false),
            isStarred = false, isAd = ad, hasAttachments = false,
            attachmentsJson = "[]", loaded = false,
            size = runCatching { m.size.toLong() }.getOrDefault(0L)
        )
    }

    /* ---------- 正文与附件 ---------- */

    /** 拉取完整正文+附件到本地，返回更新后的实体。
     *  复用长连接(不再每次新建 SSL+登录，省 2~5 秒)：首次打开正文明显更快 */
    // 正文预取节流：同一账号 60 秒内只跑一轮，避免频繁占用 IMAP 连接
    private val prefetchAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** 后台预取最近未拉取正文的收件箱邮件(默认最新 3 封)：点开邮件时正文已在本地，基本秒开。
     *  之前首次点开一封邮件要等 1~2 秒(实时去服务器拉正文)，尤其是刚收到的新邮件。 */
    fun prefetchLatest(ctx: Context, acc: Account, db: AppDatabase, count: Int = 3) {
        val now = System.currentTimeMillis()
        val last = prefetchAt[acc.email] ?: 0L
        if (now - last < 60_000) return
        prefetchAt[acc.email] = now
        Thread {
            runCatching {
                kotlinx.coroutines.runBlocking {
                    // 只预取「本账号」的收件箱：以前用 inbox()（全账号混合），A 账号的预取线程
                    // 会拿 B 账号未加载的行去 A 的信箱里按 uid 取信，把无关正文写进 B 那行（跨账号串号）
                    val targets = db.messages().inboxForAccount(acc.id).filter { !it.loaded }.take(count)
                    for (m in targets) {
                        runCatching { loadFull(ctx, acc, m, db) }
                    }
                }
            }
        }.apply { isDaemon = true; name = "cloudmail-prefetch-${acc.email}" }.start()
    }

    suspend fun loadFull(ctx: Context, acc: Account, msg: MailMessage, db: AppDatabase): MailMessage {
        if (msg.loaded) return msg
        // 防御：这行不属于传入账号时直接放弃，绝不用别的账号的连接按 uid 去取（uid 是各文件夹独立的，必然取错信）
        if (msg.accountId != acc.id) return msg
        return mutexFor(acc.email).withLock {
        var lastE: Exception? = null
        var result: MailMessage? = null
        var attempt = 0
        // 最多 3 次尝试：连接可能"看着还在、其实已被服务器断开"(半死连接)，第一次失败后
        // 必须彻底丢弃旧连接重建再试，否则点重新加载用的还是同一条死连接，必然再失败；
        // 退出重进页面时恰好缓存失效新建了连接才"看起来正常"
        while (attempt < 3 && result == null) {
            if (attempt > 0) {
                invalidateStore(acc.email)
                kotlinx.coroutines.delay(400L * attempt)
            }
            attempt++
            var opened: javax.mail.Folder? = null
            try {
                val store = getStore(acc)
                val f = if (msg.folder == "SENT") sentFolder(store) ?: return msg else store.getFolder("INBOX")
                if (!f.exists()) return msg
                f.open(Folder.READ_ONLY)
                opened = f
                val uidFolder = f as UIDFolder
                val m = uidFolder.getMessageByUID(msg.uid.toLong()) ?: return msg
                val atts = mutableListOf<AttInfo>()
                val body = extractBody(ctx, m, msg.id, atts, downloadAttachments = true)
                // 服务器上这封信确实有文字部件、却一个字都没解出来 → 按失败处理（不写 loaded=true），
                // 让上层重试；否则就是永久空白（BUG-04）
                if (body.isBlank() && hasTextPart(m)) throw java.io.IOException("正文没有取到，连接可能已中断")
                // 对方有没有要求已读回执，只在拉正文时顺手记下来（不自动回发）
                val mdn = runCatching {
                    m.getHeader("Disposition-Notification-To")?.firstOrNull()?.trim().orEmpty()
                }.getOrDefault("")
                val updated = msg.copy(
                    mdnAddr = mdn,
                    bodyHtml = body,
                    snippet = snippetOf(body),
                    // 正文里出现“反欺诈系统/诈骗邮件/不要转账”等安全提醒时，纠正同步阶段
                    // 因为 List-Unsubscribe 造成的误标广告
                    isAd = com.rogan.cloudmail.data.MailClassify.isAd(
                        subject = msg.subject,
                        fromName = msg.fromName,
                        fromAddr = msg.fromAddr,
                        listUnsubscribe = runCatching {
                            m.getHeader("List-Unsubscribe")?.isNotEmpty() == true
                        }.getOrDefault(false),
                        body = body
                    ),
                    hasAttachments = atts.isNotEmpty(),
                    attachmentsJson = org.json.JSONArray().apply { atts.forEach { put(org.json.JSONObject(it.toJson())) } }.toString(),
                    loaded = true
                )
                db.messages().updateLoaded(
                    id = msg.id,
                    body = updated.bodyHtml,
                    snip = updated.snippet,
                    isAd = updated.isAd,
                    mdn = updated.mdnAddr,
                    has = updated.hasAttachments,
                    atts = updated.attachmentsJson
                )
                f.close(false)
                opened = null
                result = updated
                // 已读回执必须由用户自己决定：这里不再自动回发。
                // 以前 loadFull 拉到正文就顺手 sendMdn，而后台 prefetchLatest 也会走 loadFull——
                // 用户根本没打开邮件，对方就收到「已读」回执。现在只在详情页手动点「发送已读回执」时才发
                // (sendReceiptOnDemand)，回执对象也从对方头里的 Disposition-Notification-To 现取。
            } catch (e: Exception) {
                lastE = e
                // 失败即彻底丢弃该账号缓存连接，下次尝试走全新连接
                invalidateStore(acc.email)
                if (!isTransient(e)) throw e
            } finally {
                // getMessageByUID 返回 null 时会在 try 里直接 return，之前没有 finally，
                // 已打开的文件夹永远不会 close，反复点开一封已被服务器删除的信会耗尽连接
                runCatching { opened?.close(false) }
            }
        }
        result ?: msg
        }
    }

    /** 轻量拉正文：只解析文字，不下载内嵌图/小附件。通知预取识别验证码用，
     *  避免一封图多的营销邮件在蜂窝网络下偷跑数 MB 流量（L-06）。不写数据库，不改 loaded。 */
    suspend fun loadTextOnly(ctx: Context, acc: Account, msg: MailMessage): MailMessage {
        return mutexFor(acc.email).withLock {
            var opened: javax.mail.Folder? = null
            try {
                val store = getStore(acc)
                val f = if (msg.folder == "SENT") sentFolder(store) ?: return@withLock msg else store.getFolder("INBOX")
                if (!f.exists()) return@withLock msg
                f.open(Folder.READ_ONLY)
                opened = f
                val m = (f as UIDFolder).getMessageByUID(msg.uid.toLong()) ?: return@withLock msg
                val atts = mutableListOf<AttInfo>()
                val body = extractBody(ctx, m, msg.id, atts, downloadAttachments = false)
                val mdn = runCatching {
                    m.getHeader("Disposition-Notification-To")?.firstOrNull()?.trim().orEmpty()
                }.getOrDefault("")
                f.close(false); opened = null
                msg.copy(bodyHtml = body, snippet = snippetOf(body), mdnAddr = mdn)
            } catch (_: Exception) {
                msg
            } finally {
                runCatching { opened?.close(false) }
            }
        }
    }

    private fun fileStore(ctx: Context, msgId: Long) =
        java.io.File(ctx.filesDir, "att/$msgId").apply { mkdirs() }

    private fun extractBody(
        ctx: Context, part: Part, msgId: Long, atts: MutableList<AttInfo>,
        downloadAttachments: Boolean = true
    ): String {
        return try {
            if (part.isMimeType("multipart/*")) {
                val mp = part.content as javax.mail.Multipart
                // 正文与附件必须分开判断：text/plain、text/html 既可能是正文，也可能是
                // Content-Disposition: attachment 的 .txt/.html 附件。以前只看 MIME，
                // 会把这类附件吞进正文，还会让后续附件 idx 与 collectParts 错位。
                var htmlFallback = ""
                var plainFallback = ""
                var vcardHtml = ""
                var nested = ""
                for (i in 0 until mp.count) {
                    val p = mp.getBodyPart(i)
                    if (p.isMimeType("multipart/*")) {
                        nested += extractBody(ctx, p, msgId, atts, downloadAttachments)
                        continue
                    }
                    if (p.isMimeType("text/vcard") || p.isMimeType("text/x-vcard")) {
                        // 别人发来的 vCard 名片(.vcf)：正文里渲染成完整资料卡(含头像)，同时保留为附件
                        vcardHtml += runCatching { vcardToHtml(p.content.toString()) }.getOrDefault("")
                        collectAttachment(ctx, p, msgId, atts, downloadAttachments)
                        continue
                    }
                    if (isAttachmentLike(p)) {
                        collectAttachment(ctx, p, msgId, atts, downloadAttachments)
                        continue
                    }
                    when {
                        p.isMimeType("text/html") -> htmlFallback = p.content.toString()
                        p.isMimeType("text/plain") && plainFallback.isBlank() -> plainFallback = p.content.toString()
                        else -> collectAttachment(ctx, p, msgId, atts, downloadAttachments)
                    }
                }
                if (htmlFallback.isNotEmpty()) return htmlFallback + nested + vcardHtml
                if (nested.isNotEmpty()) return nested + vcardHtml
                if (plainFallback.isNotBlank()) {
                    return "<pre style=\"white-space:pre-wrap;font-family:sans-serif\">${esc(plainFallback)}</pre>" + vcardHtml
                }
                htmlFallback + vcardHtml
            } else if (part.isMimeType("text/vcard") || part.isMimeType("text/x-vcard")) {
                val h = runCatching { vcardToHtml(part.content.toString()) }.getOrDefault("")
                collectAttachment(ctx, part, msgId, atts, downloadAttachments)
                h
            } else if (isAttachmentLike(part)) {
                // text/plain、text/html 附件绝不参与正文判定
                collectAttachment(ctx, part, msgId, atts, downloadAttachments)
                ""
            } else if (part.isMimeType("text/html")) {
                part.content.toString()
            } else if (part.isMimeType("text/plain")) {
                val t = part.content.toString()
                "<pre style=\"white-space:pre-wrap;font-family:sans-serif\">${esc(t)}</pre>"
            } else {
                collectAttachment(ctx, part, msgId, atts, downloadAttachments)
                ""
            }
        } catch (e: Exception) {
            // 以前一律吞成空串：网络在读正文时断了，loadFull 会把「空正文」当作加载成功写进库，
            // 这封邮件从此永久空白、也没有任何重试入口（BUG-04）。
            // 网络/连接类异常必须抛出去让 loadFull 重试；个别畸形部件的解析错误仍然降级为空。
            if (isTransient(e)) throw e
            ""
        }
    }

    /** 这封信里是否真的有文字部件（用于判断"空正文"是真空还是抓取失败） */
    private fun hasTextPart(p: javax.mail.Part): Boolean {
        runCatching {
            if (p.isMimeType("text/plain") || p.isMimeType("text/html")) return true
            if (p.isMimeType("multipart/*")) {
                val mp = p.content as? javax.mail.Multipart ?: return@runCatching
                for (i in 0 until mp.count) {
                    val child = runCatching { mp.getBodyPart(i) }.getOrNull() ?: continue
                    if (!isAttachmentLike(child) && hasTextPart(child)) return true
                }
            }
        }
        return false
    }

    /** 是否为附件部件：有 attachment 处置，或 inline 且带文件名，或带文件名但没有处置。
     *  extractBody / collectAttachment / collectParts 共用这一判断，保证“正文集合”与
     *  “可下载部件列表”顺序完全一致，idx 不会再错位。 */
    private fun isAttachmentLike(p: Part): Boolean {
        val disp = runCatching { p.disposition }.getOrNull()
        val name = runCatching { p.fileName }.getOrNull()
        val cid = runCatching { p.getHeader("Content-ID")?.firstOrNull() }.getOrNull()
        return when {
            // 别的客户端「作为附件转发」的内嵌邮件（message/rfc822）通常没有文件名和处置，
            // 以前三条判断都不满足，正文看不到、附件列表也没有，整封邮件静默消失（BUG-39）
            p.isMimeType("message/rfc822") -> true
            disp?.equals(Part.ATTACHMENT, true) == true -> true
            disp?.equals(Part.INLINE, true) == true -> !name.isNullOrBlank() || !cid.isNullOrBlank()
            disp == null -> !name.isNullOrBlank() || !cid.isNullOrBlank()
            else -> false
        }
    }

    /** 解析他人发来的 vCard(.vcf) 名片：渲染成资料卡(头像/姓名/电话/邮箱/单位/地址)，
     *  之前只当附件列出，正文里看不到名片信息和头像 */
    fun vcardToHtml(vcf: String): String {
        return runCatching {
            // 折行合并(vCard 规范：换行后以空格开头的是续行)
            val unfolded = vcf.replace(Regex("\r?\n[ \t]"), "")
            var name = ""; var phone = ""; var email = ""; var org = ""; var title = ""; var adr = ""; var photo = ""
            for (line in unfolded.lines()) {
                val idx = line.indexOf(':')
                if (idx <= 0) continue
                val key = line.substring(0, idx).uppercase()
                val value = line.substring(idx + 1)
                when {
                    key == "FN" && name.isBlank() -> name = value
                    key == "N" && name.isBlank() -> name = value.split(';').filter { it.isNotBlank() }.joinToString(" ")
                    key.startsWith("TEL") && phone.isBlank() -> phone = value
                    key.startsWith("EMAIL") && email.isBlank() -> email = value
                    key.startsWith("ORG") && org.isBlank() -> org = value.replace(';', ' ')
                    key.startsWith("TITLE") && title.isBlank() -> title = value
                    key.startsWith("ADR") && adr.isBlank() -> adr = value.split(';').filter { it.isNotBlank() }.joinToString(" ")
                    key.startsWith("PHOTO") && photo.isBlank() -> {
                        val raw = when {
                            value.startsWith("http") -> value
                            key.contains("BASE64") || value.length > 100 -> "data:image/jpeg;base64," + value.replace(" ", "")
                            else -> ""
                        }
                        // base64 头像统一重编码为 PNG data URI：PNG 一次性解码，头像和卡片同一帧完整出现；
                        // 直接内嵌 JPEG(尤其渐进式)会先画出上半部分再补下半部分
                        photo = raw.takeIf { it.startsWith("data:image") }?.let { reencodeAsPng(it) } ?: raw
                        if (photo.length > 900_000) photo = ""  // 过大不内嵌，避免 WebView 卡顿
                    }
                }
            }
            val avatar = if (photo.isNotBlank())
                "<img src=\"$photo\" style=\"width:52px;height:52px;border-radius:50%;object-fit:cover\"/>"
            else
                "<div style=\"width:52px;height:52px;border-radius:50%;background:#3F7BF6;color:#fff;display:flex;align-items:center;justify-content:center;font-size:22px;flex:none\">${esc(name.firstOrNull()?.toString() ?: "?")}</div>"
            fun row(label: String, v: String): String =
                if (v.isBlank()) "" else "<div style=\"font-size:12px;color:#555;margin-top:2px\"><b style=\"color:#333\">$label</b> ${esc(v)}</div>"
            "<div style=\"border:1px solid #e0e0e0;border-radius:12px;padding:12px;margin:8px 0\">" +
                "<div style=\"display:flex;align-items:center;gap:12px\">" + avatar +
                "<div style=\"font-size:15px;font-weight:bold\">" + esc(name.ifBlank { "名片" }) + "</div></div>" +
                row("电话", phone) + row("邮箱", email) + row("单位", org) + row("职务", title) + row("地址", adr) +
            "</div>"
        }.getOrDefault("")
    }

    /** 把 data:image/...;base64 头像重编码为 PNG data URI：PNG 一次性解码，
     *  避免 WebView 渐进绘制导致头像先显示上半部分再闪下半部分。失败返回 null(用原图) */
    private fun reencodeAsPng(dataUri: String): String? = runCatching {
        val b64 = dataUri.substringAfter("base64,", "")
        if (b64.isEmpty()) return null
        val bmp = android.graphics.BitmapFactory.decodeByteArray(
            android.util.Base64.decode(b64, android.util.Base64.NO_WRAP), 0, 0) ?: return null
        val out = java.io.ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        "data:image/png;base64," + android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
    }.getOrNull()

    /** 附件落盘文件名：替换非法字符并按字节安全地截到 80 字符以内，
     *  否则超长标题型附件名会 ENAMETOOLONG，重试多少次都失败（BUG-24） */
    private fun safeAttName(fileName: String, fallback: String): String {
        val base = fileName.replace(Regex("[/\\\\:*?\"<>|]"), "_").trim().ifBlank { fallback }
        if (base.length <= 80) return base
        val dot = base.lastIndexOf('.')
        val ext = if (dot > 0 && base.length - dot <= 8) base.substring(dot) else ""
        return base.take((80 - ext.length).coerceAtLeast(20)) + ext
    }

    private fun collectAttachment(
        ctx: Context, p: Part, msgId: Long, atts: MutableList<AttInfo>,
        download: Boolean = true
    ) {
        runCatching {
            if (!isAttachmentLike(p)) return
            val cid = runCatching { p.getHeader("Content-ID")?.firstOrNull()?.trim('"', '<', '>') ?: "" }.getOrDefault("")
            val rawName = p.fileName ?: if (p.isMimeType("message/rfc822")) "内嵌邮件_${atts.size}.eml" else "附件"
            val fileName = javax.mail.internet.MimeUtility.decodeText(rawName)
            val idx = atts.size
            val size = runCatching { p.size.toLong() }.getOrDefault(-1L)
            val safe = safeAttName(fileName, "file_$idx")
            val mime = p.contentType.substringBefore(';').trim()
            // 通知预取只需要正文文本：这里只记元数据，不下载内嵌图/小附件，避免一封营销邮件偷跑几 MB
            if (!download) {
                atts.add(AttInfo(safe, "", mime, cid.isNotEmpty(), cid, 0, idx, size))
                return
            }
            // 大附件先记元数据、不下载：几百 KB 以上的视频/压缩包以前会在打开正文时
            // 全部走一遍 IMAP，5MB 的邮件就要等好几分钟。点开附件时再单独取。
            if (cid.isEmpty() && size > 400_000) {
                atts.add(AttInfo(safe, "", mime, false, "", 0, idx, size))
                return
            }
            val dir = fileStore(ctx, msgId)
            val out = java.io.File(dir, "${idx}_$safe")
            // 复制中断不能整条静默消失：至少留一条「未下载」占位，用户能看到并点开重试（BUG-23）
            val copied = runCatching {
                p.dataHandler?.inputStream?.use { ins -> out.outputStream().use { ins.copyTo(it) } }
            }.isSuccess && out.length() > 0
            if (!copied) runCatching { out.delete() }
            atts.add(AttInfo(safe, if (copied) out.absolutePath else "", mime, cid.isNotEmpty(), cid, 0, idx, size))
        }
    }

    /** 可取消的附件下载：关闭底层流能立刻打断 IMAP 的阻塞 read，而不是只把 UI 转圈关掉。 */
    class DownloadControl {
        @Volatile var cancelled: Boolean = false
            private set
        @Volatile var stream: java.io.InputStream? = null

        fun cancel() {
            cancelled = true
            runCatching { stream?.close() }
        }
    }

    /** 按需下载单个附件：只把这一个 part 拉下来，正文不用重新等全部附件 */
    suspend fun fetchAttachment(ctx: android.content.Context, acc: Account, msg: MailMessage, wantIdx: Int, db: AppDatabase, wantName: String? = null, onProgress: ((Long, Long) -> Unit)? = null, control: DownloadControl? = null): AttInfo? {
        return mutexFor(acc.email).withLock {
            var result: AttInfo? = null
            var opened: javax.mail.Folder? = null
            var outFile: java.io.File? = null
            try {
                val store = getStore(acc)
                val f = if (msg.folder == "SENT") sentFolder(store) ?: return@withLock null else store.getFolder("INBOX")
                if (!f.exists()) return@withLock null
                f.open(javax.mail.Folder.READ_ONLY)
                opened = f
                val m = (f as javax.mail.UIDFolder).getMessageByUID(msg.uid.toLong()) ?: return@withLock null
                val parts = mutableListOf<javax.mail.Part>()
                collectParts(m, parts)
                // 老数据 idx=-1 时不能拿「过滤后的列表下标」猜：要在全量 parts 里按文件名找，
                // 否则带内嵌图的邮件会下载到错的那一个部件
                val actualIdx = if (wantIdx >= 0) wantIdx else {
                    if (wantName.isNullOrBlank()) -1 else parts.indexOfFirst { p ->
                        runCatching {
                            javax.mail.internet.MimeUtility.decodeText(p.fileName ?: "") == wantName
                        }.getOrDefault(false)
                    }
                }
                if (actualIdx < 0) return@withLock null
                val p = parts.getOrNull(actualIdx) ?: return@withLock null
                val fileName = runCatching { javax.mail.internet.MimeUtility.decodeText(p.fileName ?: "附件") }.getOrDefault("附件")
                val safe = safeAttName(fileName, "file_$actualIdx")
                val dir = fileStore(ctx, msg.id)
                val out = java.io.File(dir, "${actualIdx}_$safe")
                outFile = out
                // 按 64KB 块复制并回报真实字节数：大附件不再只有一个无信息的转圈，UI 能看到下了多少
                val total = runCatching { p.size.toLong() }.getOrDefault(-1L)
                var copied = 0L
                var lastCb = 0L
                p.dataHandler?.inputStream?.use { ins ->
                    control?.stream = ins
                    try {
                        out.outputStream().use { os ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                if (control?.cancelled == true) throw java.io.InterruptedIOException("download cancelled")
                                val r = ins.read(buf)
                                if (r < 0) break
                                os.write(buf, 0, r)
                                copied += r
                                val now = System.currentTimeMillis()
                                if (now - lastCb >= 200) { lastCb = now; onProgress?.invoke(copied, total) }
                            }
                            os.flush()
                        }
                    } finally { control?.stream = null }
                }
                if (control?.cancelled == true) {
                    outFile?.delete()
                    return@withLock null
                }
                onProgress?.invoke(copied, if (total > 0) total else copied)
                val mime = p.contentType.substringBefore(';').trim()
                val old = AttInfo.fromJson(msg.attachmentsJson)
                val mine = old.firstOrNull { it.idx == actualIdx }
                    ?: old.firstOrNull { it.idx < 0 && wantName != null && it.name == wantName }
                    ?: old.getOrNull(actualIdx)
                val fresh = (mine ?: AttInfo(safe, "", mime, false, "", 0, actualIdx, out.length()))
                    .copy(path = out.absolutePath, name = safe, size = out.length())
                val list = old.map { if ((it.idx == actualIdx) || (it.idx < 0 && it === mine)) fresh else it }
                db.messages().updateAttachments(
                    id = msg.id,
                    atts = list.joinToString(",", "[", "]") { it.toJson() },
                    has = list.isNotEmpty()
                )
                result = fresh
            } catch (_: Exception) {
                result = null
            } finally {
                if (control?.cancelled == true) runCatching { outFile?.delete() }
                runCatching { opened?.close(false) }
            }
            result
        }
    }

    /** 与 extractBody 的收集顺序完全一致，才能用 idx 定位到同一个 part。 */
    private fun collectParts(p: javax.mail.Part, out: MutableList<javax.mail.Part>) {
        runCatching {
            if (p.isMimeType("multipart/*")) {
                val mp = p.content as javax.mail.Multipart
                for (i in 0 until mp.count) collectParts(mp.getBodyPart(i), out)
            } else if (isAttachmentLike(p)) {
                out.add(p)
            }
        }
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    /* ---------- 发送 ---------- */

    data class SendRequest(
        val to: List<String>,
        val cc: List<String>,
        val bcc: List<String>,
        val subject: String,
        val bodyHtml: String,
        val attachments: List<AttInfo>,
        val readReceipt: Boolean,
        val cardHtml: String
    )

    /** 地址清洗：拆分隔符、去空格、去重复、过滤明显不合法的地址 */
    private fun normalizeAddrs(raw: List<String>): List<String> =
        raw.flatMap { it.split(",", ";", "，", "；") }
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .filter { it.contains("@") && !it.contains(" ") }
            .distinct()

    /** 发送一封邮件。失败自动重试 3 次(网络抖动/服务器临时拒绝/令牌过期)，
     *  全部失败才抛异常给上层，保证"能发出去就一定发出去"，不会因为一次超时就判失败。 */
    fun sendMail(acc: Account, req: SendRequest): String {
        val to = normalizeAddrs(req.to)
        val cc = normalizeAddrs(req.cc)
        val bcc = normalizeAddrs(req.bcc)
        if (to.isEmpty() && cc.isEmpty() && bcc.isEmpty())
            throw IllegalArgumentException("没有有效的收件人地址，请检查收件人邮箱")

        var lastError: Exception? = null
        for (attempt in 1..3) {
            try {
                return sendOnce(acc, req.copy(to = to, cc = cc, bcc = bcc))
            } catch (e: Exception) {
                lastError = e
                if (!isTransientSend(e) || attempt == 3) throw e
                // 可能是 OAuth 令牌过期/连接被服务端限流：丢掉缓存令牌与连接，退避后再试一次
                tokenCache.remove(acc.email)
                invalidateStore(acc.email)
                try { Thread.sleep(if (attempt == 1) 1500L else 3000L) } catch (ignore: InterruptedException) {}
            }
        }
        throw lastError ?: Exception("发送失败：未知错误")
    }

    private fun sendOnce(acc: Account, req: SendRequest): String {
        val routes = smtpRoutes(acc)
        if (routes.isEmpty()) throw Exception("这个账号没有配置发信服务器(SMTP)，请到账号设置里补 SMTP 地址和端口")
        val session = Session.getInstance(smtpProps(acc, routes.first(), hasOauth(acc)))
        val mime = buildMime(session, acc, req)
        sendWithFallback(acc, mime, routes)

        // 真实已读回执的替代：保存到已发送 (IMAP APPEND)。失败不影响"已成功发出"的结论。
        // 用独立连接，避免和同步线程共用一条连接造成协议冲突
        runCatching {
            connectImap(acc).use { store ->
                val f = sentFolder(store)
                if (f != null) {
                    f.open(Folder.READ_WRITE)
                    f.appendMessages(arrayOf(mime))
                    f.close(false)
                }
            }
        }
        return mime.messageID ?: ""
    }

    /** 组一封完整的 MIME 邮件：正文(纯文本 + HTML 双份) + 内联图片 + 附件 */
    private fun buildMime(session: Session, acc: Account, req: SendRequest): MimeMessage {
        val mime = MimeMessage(session)
        mime.setFrom(InternetAddress(acc.email, acc.nickname.ifBlank { acc.email }))
        req.to.forEach { mime.addRecipient(Message.RecipientType.TO, InternetAddress(it.trim())) }
        req.cc.forEach { mime.addRecipient(Message.RecipientType.CC, InternetAddress(it.trim())) }
        req.bcc.forEach { mime.addRecipient(Message.RecipientType.BCC, InternetAddress(it.trim())) }
        mime.subject = req.subject
        mime.sentDate = Date()
        mime.setHeader("MIME-Version", "1.0")
        if (req.readReceipt) mime.setHeader("Disposition-Notification-To", acc.email)

        val container = MimeMultipart("mixed")
        val content = MimeMultipart("alternative")

        val fullBody = req.bodyHtml + req.cardHtml
        val textPart = MimeBodyPart()
        textPart.setText(plainOf(fullBody), "utf-8")
        val htmlPart = MimeBodyPart()
        htmlPart.setContent(fullBody, "text/html;charset=utf-8")
        content.addBodyPart(textPart)
        content.addBodyPart(htmlPart)
        val wrap = MimeBodyPart()
        wrap.setContent(content)
        container.addBodyPart(wrap)

        // 附件(内联图片用 cid 引用)
        req.attachments.forEach { a ->
            try {
                val bp = MimeBodyPart()
                bp.attachFile(java.io.File(a.path))
                bp.fileName = MimeUtility.encodeText(a.name)
                if (a.isInline && a.cid.isNotBlank()) {
                    bp.contentID = "<${a.cid}>"
                    bp.disposition = Part.INLINE
                }
                container.addBodyPart(bp)
            } catch (e: Exception) {
                // 单个附件读取失败(文件被删/权限丢失)不能让整封邮件发不出去
            }
        }
        mime.setContent(container)
        // 明确生成 Message-ID：以前依赖 JavaMail 自动生成，个别服务器/账号下返回空串，
        // 本地 SENT 副本就没有 messageId，后来 IMAP 同步回来的同一封信无法按 ID 合并，
        // 已发送/全部邮件里会出现两封一模一样的。这里自己保证一封一 ID。
        if (mime.getHeader("Message-ID").isNullOrEmpty()) {
            val domain = acc.email.substringAfter('@', "yuanyou.local")
            mime.setHeader("Message-ID", "<${java.util.UUID.randomUUID()}@$domain>")
        }
        mime.saveChanges()
        return mime
    }

    /**
     * 真正把信投出去：按通道逐条尝试，认证失败强制换新令牌再试，任何一条通道成功即返回。
     *
     * 为什么不再只试一条：
     *  - 用户的账号可能是老配置(端口写错)、也可能碰上运营商封了某个端口、或服务商不支持某种加密方式；
     *    一条不通就判"发送失败"太脆弱。这里 465 / 587 / 已配置端口 全部试一遍。
     *  - 微软这类服务商只认 OAuth 令牌，QQ/163 只认授权码。OAuth 账号如果令牌过期，
     *    先刷新令牌重试；令牌彻底失效才回落到密码/授权码。
     */
    private fun sendWithFallback(
        acc: Account,
        mime: MimeMessage,
        routes: List<SmtpRoute>,
        report: MutableList<String>? = null
    ) {
        var authFail: Exception? = null
        var lastFail: Exception? = null
        lastPartialNote = ""
        var passwordTried = false
        val oauthFirst = hasOauth(acc)
        // 先把整封信序列化成字节：换通道重试时用它重建，Message-ID / Date 保持完全一致，
        // 不会因为重试产生"两封不同的信"
        val raw = java.io.ByteArrayOutputStream().also { mime.writeTo(it) }.toByteArray()
        fun fresh(session: Session) = MimeMessage(session, java.io.ByteArrayInputStream(raw))
        route@ for (route in routes) {
            val creds = if (oauthFirst) listOf(true, false) else listOf(false, true)
            for (useOauth in creds) {
                if (useOauth && !hasOauth(acc)) continue
                if (!useOauth) {
                    if (passwordTried || acc.password.isBlank()) continue
                    passwordTried = true
                }
                val session = Session.getInstance(smtpProps(acc, route, useOauth))
                val label = "${route.host}:${route.port}(${if (useOauth) "令牌" else "授权码"})"
                try {
                    deliver(session, fresh(session), acc, route,
                        if (useOauth) ensureToken(acc) else acc.password)
                    report?.add("✅ $label 连接并投递成功")
                    return
                } catch (e: javax.mail.SendFailedException) {
                    // 收件人地址被拒（典型：一个有效 + 一个写错的地址）。此时服务器通常已经收下整封信，
                    // 有效收件人真实收到了。以前这类异常落进下面的通用 catch，被判成"这条通道连不上"，
                    // 接着换端口重新投递 → 同一封信重复发送（BUG-03）。只要有人收到了就绝不重投。
                    val sentCount = runCatching { e.validSentAddresses?.size ?: 0 }.getOrDefault(0)
                    val badAddrs = runCatching { e.invalidAddresses?.toList().orEmpty() }.getOrDefault(emptyList())
                    if (sentCount > 0) {
                        lastPartialNote = "部分收件人未送达" +
                            (badAddrs.takeIf { it.isNotEmpty() }?.joinToString("、", "：") { it.toString() } ?: "") +
                            "，其余已送达，请勿重复发送"
                        report?.add("⚠️ " + lastPartialNote)
                        return
                    }
                    lastFail = e
                    report?.add("❌ 收件人被拒：${shortErr(e)}")
                    continue@route
                } catch (e: javax.mail.AuthenticationFailedException) {
                    // 这一条通道「连得上、但登录被拒」：先判断是不是令牌过期，换新令牌再试一次
                    authFail = e
                    report?.add("❌ $label 登录被拒：${shortErr(e)}")
                    if (useOauth) {
                        val retried = runCatching {
                            tokenCache.remove(acc.email)
                            deliver(session, fresh(session), acc, route, ensureToken(acc))
                        }
                        if (retried.isSuccess) return
                        lastFail = (retried.exceptionOrNull() as? Exception) ?: e
                    }
                    // 认证类失败继续试同一通道的另一种凭据(令牌↔授权码)，不行再换端口
                    continue
                } catch (e: Exception) {
                    // 端口不通 / 被运营商拦截 / 服务器要求另一种加密：两种凭据都不用再试，直接换下一条通道，
                    // 免得用户在"正在发送"里干等好几分钟
                    lastFail = e
                    report?.add("❌ $label 连不上：${shortErr(e)}")
                    continue@route
                }
            }
        }
        throw (authFail ?: lastFail ?: Exception("发送失败：未知错误"))
    }

    private fun shortErr(e: Throwable): String {
        val m = (e.message ?: e.javaClass.simpleName).replace("\n", " ").trim()
        return m.take(120)
    }

    /**
     * 发信自检：真的走一遍完整投递流程，把每条通道的结果原样列出来。
     * 用户看到的不再是一句笼统的「登录失败」，而是"哪台服务器、哪个端口、什么原因"。
     */
    fun diagnoseSend(acc: Account): String {
        val routes = smtpRoutes(acc)
        if (routes.isEmpty()) return "这个账号没有配置发信服务器(SMTP)，请补上 smtp 地址与端口"
        val report = mutableListOf<String>()
        return try {
            val session = Session.getInstance(smtpProps(acc, routes.first(), hasOauth(acc)))
            val req = SendRequest(
                to = listOf(acc.email), cc = emptyList(), bcc = emptyList(),
                subject = "缘由 · 发信自检",
                bodyHtml = "<p>这封测试信由缘由的发信自检发出。收到即说明该账号发信通道正常。</p>",
                attachments = emptyList(), readReceipt = false, cardHtml = ""
            )
            val mime = buildMime(session, acc, req)
            sendWithFallback(acc, mime, routes, report)
            "发信通道正常，测试信已寄出。\n" + report.joinToString("\n")
        } catch (e: Exception) {
            val head = smtpErrorText(e)
            (listOf(head, "") + report + listOf("", if (isMicrosoft(acc))
                "微软账号建议：先点「重新授权登录」重新授权一次(需要同意发信权限)，再自检。"
            else
                "建议：确认「授权码」不是登录密码；QQ/163/139 需要到网页版邮箱设置里单独生成授权码。")).joinToString("\n")
        }
    }

    private fun deliver(session: Session, msg: MimeMessage, acc: Account, route: SmtpRoute, secret: String) {
        val tr = session.getTransport("smtp")
        try {
            tr.connect(route.host, route.port, acc.email, secret)
            tr.sendMessage(msg, msg.allRecipients)
        } finally {
            runCatching { tr.close() }
        }
    }

    /** 发信是否能安全重试：超时一律不重发。
     *  SMTP 的 DATA 阶段超时，服务器很可能已经收下并投递了这封信，客户端却判失败再重发，
     *  对方就会收到 2 封甚至更多（内层 3 次 × 外层 WorkManager 3 次）。 */
    fun isTransientSend(e: Exception): Boolean {
        if (e is java.net.SocketTimeoutException) return false
        if (e is javax.mail.MessagingException) {
            val msg = (e.message ?: "") + (e.cause?.message ?: "")
            if (msg.contains("timed out", true) || msg.contains("timeout", true)) return false
        }
        return isTransient(e)
    }

    /** 临时性错误(值得自动重试)：超时、连接中断、被限流、鉴权过期、4xx 软退信 */
    fun isTransient(e: Exception): Boolean = when (e) {
        is java.net.SocketTimeoutException -> true
        is java.net.ConnectException -> true
        // 认证失败已经在校验环节内部刷新令牌重试过一次了，再外层重试三遍只是让用户干等
        is javax.mail.AuthenticationFailedException -> false
        // 没网 / DNS 暂时不可用 / socket 被重置：都可恢复，等网络回来要继续发
        is java.net.UnknownHostException -> true
        is java.net.SocketException -> true
        is java.io.IOException -> true
        is com.sun.mail.smtp.SMTPAddressFailedException -> e.returnCode in 400..499
        is com.sun.mail.smtp.SMTPSendFailedException -> e.returnCode in 400..499
        is javax.mail.SendFailedException -> false
        is javax.mail.MessagingException -> {
            val msg = (e.message ?: "") + (e.cause?.message ?: "")
            e.cause is java.io.IOException ||
                listOf("Could not connect", "Exception reading response", "EOF", "Connection reset",
                       "timed out", "Temporary", "try again", "421", "454", "Connection closed").any {
                    msg.contains(it, ignoreCase = true)
                }
        }
        else -> false
    }

    /**
     * 摘要：先去掉 style/script 与裸 CSS 规则，再去标签、解实体、压空白。
     * 之前只去标签，Style 块里的 `link:link,.link:active{...}` 会原样当成摘要显示，列表像乱码。
     */
    private fun snippetOf(html: String, max: Int = 120): String {
        var s = html
        s = s.replace(Regex("(?is)<style[^>]*>.*?</style>"), " ")
        s = s.replace(Regex("(?is)<script[^>]*>.*?</script>"), " ")
        s = s.replace(Regex("(?is)<!--.*?-->"), " ")
        if (s.contains("{") && s.contains("}"))
            s = s.replace(Regex("(?s)[^{}<]{0,200}\\{[^{}]{0,2000}\\}"), " ")
        s = s.replace(Regex("(?i)<br\\s*/?>"), "\n").replace(Regex("(?i)</p>"), "\n")
        s = s.replace(Regex("<[^>]+>"), " ")
        s = android.text.Html.fromHtml(s, android.text.Html.FROM_HTML_MODE_LEGACY).toString()
        s = s.replace(Regex("\\s+"), " ").trim()
        val punct = s.count { it == ':' || it == ';' || it == '{' || it == '}' }
        if (s.length > 8 && punct * 4 > s.length) return ""
        return s.take(max)
    }

    private fun plainOf(html: String): String =
        html.replace(Regex("<br\\s*/?>"), "\n").replace(Regex("<[^>]+>"), "").let { android.text.Html.fromHtml(it, android.text.Html.FROM_HTML_MODE_LEGACY).toString() }

    /* ---------- 撤回 ---------- */

    /**
     * 邮件协议本身不支持真正"从对方收件箱移除"。撤回采取两层真实操作：
     * 1) 从本方服务器 Sent 文件夹删除原始邮件（服务器级真实删除）；
     * 2) 向原收件人发送一封系统样式的「邮件撤回」通知（与 QQ 邮箱内部撤回提示一致的体验）。
     * 同域邮箱（如 QQ→QQ、163→163）部分服务商网页端可真正撤回，第三方客户端无法调用其私有接口，此处为协议内的最大能力。
     */
    /** 彻底删除前的本地清理：标签关联 + 附件目录。
     *  以前永久删除只删数据库行，mail_labels 留下孤儿行（标签计数虚高），
     *  filesDir/att/<id> 下的附件永远不删（APP 占用只增不减）。 */
    suspend fun purgeLocal(ctx: Context, db: AppDatabase, ids: Collection<Long>) {
        if (ids.isEmpty()) return
        // 以前是 runBlocking：UI 主线程直接调它，删除一封带几百个附件/上万封清空回收站时整屏卡死（BUG-07）。
        // 改成 suspend，调用方统一在 Dispatchers.IO 里跑。
        run {
            ids.forEach { id ->
                val m = runCatching { db.messages().byId(id) }.getOrNull()
                runCatching { db.mailLabels().deleteByMessage(id) }
                runCatching { java.io.File(ctx.filesDir, "att/$id").deleteRecursively() }
                // 备份导入的附件在 filesDir/attachments/，拍照/录像/外发附件在 filesDir 根，
                // 以前只删 att/<id> 目录，这些文件永久残留。按 attachmentsJson 里记录的真实路径逐个删。
                m?.let { msg ->
                    runCatching {
                        AttInfo.fromJson(msg.attachmentsJson).forEach {
                            deleteLocalAttachment(ctx, it.path, skipMessage = msg.id)
                        }
                    }
                }
            }
        }
    }

    /** 只删应用私有目录里的附件文件，绝不碰用户自己选的外部文件。
     *  skipOutbox/skipMessage：正在删除的这行自己的 id（它自己不算引用）。
     *  只要还有别的邮件/草稿记录着同一路径就跳过不删——「再次编辑/转发」产生的草稿和原邮件
     *  共用同一份附件文件，以前删草稿会连原邮件附件一起删掉（BUG-02）。 */
    fun deleteLocalAttachment(ctx: Context, path: String, skipOutbox: Long = -1L, skipMessage: Long = -1L) {
        if (path.isBlank()) return
        runCatching {
            val f = java.io.File(path).canonicalFile
            if (!f.isFile) return
            val roots = listOf(ctx.filesDir.canonicalFile, ctx.cacheDir.canonicalFile)
            val inside = roots.any { r ->
                f == r || f.path.startsWith(r.path + java.io.File.separator)
            }
            if (!inside) return
            val refs = runCatching {
                kotlinx.coroutines.runBlocking {
                    val db = AppDatabase.get(ctx)
                    db.messages().countAttachmentRefs(f.path, skipMessage) +
                        db.outbox().countAttachmentRefs(f.path, skipOutbox)
                }
            }.getOrDefault(0)
            if (refs > 0) return   // 还被别的邮件/草稿引用着，删了就是连坐丢附件
            f.delete()
        }
    }

    /** 本地移入回收站，但记下原文件夹（还原时才能回原位）。撤回成功、详情页删除都走这里 */
    fun moveLocalToTrash(ctx: Context, db: AppDatabase, id: Long) {
        kotlinx.coroutines.runBlocking {
            runCatching { db.messages().moveToTrash(id) }
        }
    }

    fun recall(acc: Account, messageId: String, originalTo: String, subject: String): Pair<Boolean, String> {
        val targets = originalTo.split(",", ";", "，", "；")
            .map { it.trim() }.filter { it.contains("@") }.distinct()
        var deletedFromServer = false
        if (messageId.isNotBlank()) {
            runCatching {
                connectImap(acc).use { store ->
                    val f = sentFolder(store)
                    if (f != null) {
                        f.open(Folder.READ_WRITE)
                        val msgs = f.search(javax.mail.search.MessageIDTerm(messageId))
                        msgs.forEach { it.setFlag(Flags.Flag.DELETED, true) }
                        deletedFromServer = msgs.isNotEmpty()
                        if (msgs.isNotEmpty()) {
                            runCatching { (f as IMAPFolder).expunge(msgs) }
                        }
                        f.close(false)
                    }
                }
            }
        }
        // 发送撤回通知
        val html = """
        <div style="border:1px solid #ddd;padding:16px;border-radius:8px;font-family:sans-serif">
          <h3 style="color:#1565C0;margin:0 0 8px">邮件撤回通知</h3>
          <p>发件人 <b>${esc(acc.nickname.ifBlank { acc.email })}</b> 已撤回此前发送的邮件：<br/>
          <b>《${esc(subject)}》</b></p>
          <p style="color:#888;font-size:13px">此邮件内容已被发件人撤回，请勿参考其中内容。</p>
        </div>
        """.trimIndent()
        val req = SendRequest(
            to = targets.ifEmpty { listOf(originalTo.trim()) }, cc = emptyList(), bcc = emptyList(),
            subject = "【撤回】$subject", bodyHtml = html,
            attachments = emptyList(), readReceipt = false, cardHtml = ""
        )
        val notified = runCatching { sendMail(acc, req); true }.getOrDefault(false)
        val tips = buildString {
            if (deletedFromServer) append("已从您的服务器「已发送」中删除原邮件。")
            else append("原邮件在服务器上未能删除(可能已被服务器清理)。")
            append(if (notified) "已向收件人发送撤回通知。" else "撤回通知发送失败。")
            if (targets.all { sameDomain(acc.email, it) })
                append("双方为同一邮箱服务商，服务商网页版可能支持彻底撤回。")
            else append("跨服务商邮件受协议限制，无法从对方服务器物理移除，只能通知对方。")
        }
        // 返回值第一个必须代表「服务器上有没有删掉原邮件」：以前返回的是「通知邮件是否发出」，
        // 界面拿它当标题判断，服务器删除失败但通知成功时会显示「撤回成功！」，正文却写着未能删除（BUG-22）
        return deletedFromServer to tips
    }

    fun sameDomain(a: String, b: String): Boolean =
        a.substringAfter('@').lowercase() == b.substringAfter('@').lowercase()

    /* ---------- 服务器端删除 ---------- */

    /** 把本地删除同步到服务器：QQ/163/Outlook 上也要真的进已删除/彻底消失，
     *  而不是只删本地库、网页版还能看到这封信。folder 按本地文件夹映射到对应 IMAP 文件夹。 */
    fun deleteMessageOnServer(acc: Account, m: MailMessage): Boolean = runCatching {
        connectImap(acc).use { store ->
            // 回收站里的本地 uid 是「还在收件箱时」的 uid；服务器把信搬进已删除后 uid 已经变了。
            // 再拿旧 uid 去回收站取件，轻则删不掉，重则撞号误删无关邮件。改为按 Message-ID 精确匹配。
            if (m.folder == "TRASH") {
                val mid = m.messageId.trim().removePrefix("<").removeSuffix(">").trim()
                if (mid.isBlank()) return false
                val folders = trashCandidates(store)
                for (f in folders) {
                    runCatching {
                        if (!f.exists()) return@runCatching
                        f.open(Folder.READ_WRITE)
                        val hit = f.messages.filter { msg ->
                            runCatching {
                                val h = (msg.getHeader("Message-ID")?.firstOrNull() ?: "")
                                    .trim().removePrefix("<").removeSuffix(">")
                                h.equals(mid, true)
                            }.getOrDefault(false)
                        }
                        hit.forEach { it.setFlag(Flags.Flag.DELETED, true) }
                        if (hit.isNotEmpty()) runCatching { (f as IMAPFolder).expunge(hit.toTypedArray()) }
                        runCatching { f.close(false) }
                        return (hit.isNotEmpty())
                    }
                }
                return false
            }
            val uid = m.uid.toLongOrNull() ?: return false
            val f = when (m.folder) {
                "SENT" -> sentFolder(store)
                "DRAFT" -> listOf("Drafts", "草稿箱", "草稿")
                    .mapNotNull { runCatching { store.getFolder(it) }.getOrNull() }
                    .firstOrNull { it.exists() } ?: store.getFolder("INBOX")
                else -> store.getFolder("INBOX")
            } ?: return false
            if (!f.exists()) return false
            f.open(Folder.READ_WRITE)
            val msg = runCatching { (f as UIDFolder).getMessageByUID(uid) }.getOrNull()
            // UIDVALIDITY 变化后旧 uid 可能指向另一封毫不相关的信，直接删就是误删别人的邮件。
            // 有 Message-ID 就先核对身份，对不上就宁可不删（BUG-07）。
            if (msg != null) {
                val expect = m.messageId.trim().removePrefix("<").removeSuffix(">").trim().lowercase()
                val got = runCatching {
                    ((msg.getHeader("Message-ID")?.firstOrNull() ?: "")
                        .trim().removePrefix("<").removeSuffix(">").trim().lowercase())
                }.getOrDefault("")
                if (expect.length >= 4 && got.isNotBlank() && got != expect) {
                    runCatching { f.close(false) }
                    return false
                }
            }
            msg?.setFlag(Flags.Flag.DELETED, true)
            if (msg != null) runCatching { (f as IMAPFolder).expunge(arrayOf(msg)) }
            runCatching { f.close(false) }
            msg != null
        }
    }.getOrDefault(false)

    /** 服务器上可能的「已删除」文件夹：不同服务商叫法不同，逐层列出后按名字匹配 */
    private fun trashCandidates(store: Store): List<Folder> {
        val out = mutableListOf<Folder>()
        val seen = mutableSetOf<String>()
        fun walk(parent: Folder?, depth: Int) {
            if (parent == null || depth > 3) return
            val list = runCatching { parent.list("*") }.getOrNull() ?: return
            list.forEach { f ->
                val n = runCatching { f.fullName }.getOrDefault("")
                if (n.isNotBlank() && seen.add(n)) {
                    if (Regex("trash|deleted|已删除|垃圾|deleted items|deleted messages", RegexOption.IGNORE_CASE)
                            .containsMatchIn(n)) out.add(f)
                }
                if (runCatching { f.type }.getOrDefault(0) and Folder.HOLDS_FOLDERS != 0) walk(f, depth + 1)
            }
        }
        walk(store.defaultFolder, 0)
        if (out.isEmpty()) {
            listOf("Trash", "Deleted Messages", "已删除", "Deleted Items").forEach { n ->
                runCatching { store.getFolder(n) }.getOrNull()?.let { if (it.exists()) out.add(it) }
            }
        }
        return out
    }

    /** 批量：删除前先尽量同步服务器，失败不影响本地删除(离线也能整理邮箱)。
     *  按账号复用一条 IMAP 连接；回收站只扫描一次服务器「已删除」文件夹，避免
     *  N 封邮件 = N 次登录 + N 次全量 FETCH。 */
    /**
     * 在已打开的文件夹里按 Message-ID 找邮件：每 20 个 Message-ID 组成一个 OR 查询交给服务器。
     * 以前的做法是把文件夹全部邮件 FETCH 回信封再本地比对，收件箱几千封时会卡到用户以为死机。
     */
    private fun searchByMessageIds(folder: Folder, mids: List<String>): List<Message> {
        val clean = mids.map { it.trim().removePrefix("<").removeSuffix(">") }.filter { it.length >= 4 }.distinct()
        if (clean.isEmpty()) return emptyList()
        val out = LinkedHashMap<String, Message>()
        clean.chunked(20).forEach { chunk ->
            val term = chunk
                .map { javax.mail.search.HeaderTerm("Message-ID", it) as javax.mail.search.SearchTerm }
                .reduce { a, b -> javax.mail.search.OrTerm(a, b) }
            runCatching { folder.search(term) }.getOrNull()?.forEach { m ->
                val key = normMessageId(m.getHeader("Message-ID")?.firstOrNull())
                if (key.isNotBlank()) out[key] = m
            }
        }
        return out.values.toList()
    }

    /** 服务器彻底删除的实况：total=要删的、deleted=真删掉的、failed=仍留在服务器上的 */
    data class ServerDel(val total: Int, val deleted: Int, val failed: Int) {
        val ok: Boolean get() = failed == 0
    }

    suspend fun deleteOnServerQuietly(ctx: Context, db: AppDatabase, ids: Collection<Long>): ServerDel {
        if (ids.isEmpty()) return ServerDel(0, 0, 0)
        val msgs = ids.mapNotNull { runCatching { db.messages().byId(it) }.getOrNull() }
        return deleteOnServerForMessages(ctx, db, msgs)
    }

    /** 按「邮件快照」删服务器原件：给「先删本机、后删服务器」的清空回收站流程用——
     *  本机行已经删掉了，再按 id 查库就查不到，必须先把账号/文件夹/uid/Message-ID 留在内存里。 */
    suspend fun deleteOnServerForMessages(ctx: Context, db: AppDatabase, msgs: List<MailMessage>): ServerDel {
        if (msgs.isEmpty()) return ServerDel(0, 0, 0)
        var total = 0; var deleted = 0; var failed = 0
        msgs.groupBy { it.accountId }.forEach { (accId, list) ->
            val acc = runCatching { db.accounts().byId(accId) }.getOrNull()
            if (acc == null) {
                total += list.size; failed += list.size
            } else {
                val r = runCatching { deleteOnServerForAccount(acc, list) }
                    .getOrElse { ServerDel(list.size, 0, list.size) }
                total += r.total; deleted += r.deleted; failed += r.failed
            }
        }
        return ServerDel(total, deleted, failed)
    }

    /** 单账号真实删除：按本地存下的 uid 精确 UID FETCH → STORE \Deleted → EXPUNGE，删完复验。
     *  以前是让服务器 SEARCH HEADER Message-ID 去找邮件，QQ/163 这类服务商经常直接返回空，
     *  结果「APP 提示删完了、网页端一封没少」（BUG-72）。
     *  注意 QQ/163 的坏毛病：服务端收到 EXPUNGE 常常只是把信搬进「已删除」，
     *  网页端照样列着；所以再对「已删除」类文件夹按 Message-ID 补删一次，才算真彻底（BUG-73）。 */
    private fun deleteOnServerForAccount(acc: Account, list: List<MailMessage>): ServerDel {
        var residual = 0
        var purged = 0
        connectImap(acc).use { store ->
            // 第一轮：邮件的原始信箱（移进回收站的邮件，服务器原件还躺在 INBOX / 已发送里）
            val groups = LinkedHashMap<String, MutableList<MailMessage>>()
            list.forEach { m ->
                val key = when {
                    m.folder == "TRASH" -> when (m.originalFolder) {
                        "SENT" -> "SENT"; "DRAFT" -> "DRAFT"; else -> "INBOX"
                    }
                    m.folder == "SENT" -> "SENT"
                    m.folder == "DRAFT" -> "DRAFT"
                    else -> "INBOX"
                }
                groups.getOrPut(key) { mutableListOf() }.add(m)
            }
            groups.forEach { (key, group) ->
                residual += deleteInFolder(mailboxFolder(store, key), group)
            }
            // 第二轮：把这批 Message-ID 在服务器「已删除」类文件夹里再删一遍
            val mids = list.map { normMessageId(it.messageId) }.filter { it.length >= 4 }.toSet()
            if (mids.isNotEmpty()) {
                trashCandidates(store).forEach { tf -> purged += purgeByMessageIds(tf, mids) }
            }
        }
        val deleted = (list.size - residual).coerceAtLeast(0)
        // purged 只是额外清理量，不改变「这批里还剩几封」的统计，靠日志/提示体现
        if (purged > 0) runCatching { android.util.Log.i("MailService", "已删除文件夹二次清理 $purged 封") }
        return ServerDel(list.size, deleted, residual)
    }

    private fun mailboxFolder(store: Store, key: String): Folder? = when (key) {
        "SENT" -> sentFolder(store)
        "DRAFT" -> listOf("Drafts", "草稿箱", "草稿")
            .mapNotNull { runCatching { store.getFolder(it) }.getOrNull() }
            .firstOrNull { runCatching { it.exists() }.getOrDefault(false) }
            ?: runCatching { store.getFolder("INBOX") }.getOrNull()
        else -> runCatching { store.getFolder("INBOX") }.getOrNull()
    }

    /** 在一个信箱里按 uid 删这批邮件，返回「仍留在服务器上的封数」。
     *  删完必须复验：setFlag 成功不代表服务器真的 expunge 了。 */
    private fun deleteInFolder(f: Folder?, group: List<MailMessage>): Int {
        if (f == null || group.isEmpty()) return 0
        if (!runCatching { f.exists() }.getOrDefault(false)) return 0
        if (runCatching { f.open(Folder.READ_WRITE) }.isFailure) return group.size
        val uidFolder = runCatching { f as UIDFolder }.getOrNull()
        val hits = mutableListOf<Pair<MailMessage, Message>>()
        group.forEach { m ->
            var got: Message? = null
            val uid = m.uid.toLongOrNull()
            if (uidFolder != null && uid != null) {
                got = runCatching { uidFolder.getMessageByUID(uid) }.getOrNull()
            }
            if (got == null && m.messageId.isNotBlank()) {
                // uid 不可用：先让服务器搜，搜不到再退到小文件夹全量比对
                got = searchByMessageIds(f, listOf(m.messageId)).firstOrNull()
                if (got == null) got = scanByMessageIds(f, setOf(normMessageId(m.messageId))).firstOrNull()
            }
            // 命中后核对 Message-ID：uid 被服务器重组时不能删错别人的信
            val hitMsg = got
            var keep = hitMsg
            if (hitMsg != null) {
                val expect = normMessageId(m.messageId)
                val real = normMessageId(runCatching { hitMsg.getHeader("Message-ID")?.firstOrNull() }.getOrNull())
                if (expect.length >= 4 && real.isNotBlank() && expect != real) keep = null
            }
            if (keep != null) hits.add(m to keep)
            // 找不到 = 该文件夹里本来就没有它（网页端早已删掉/被移走），不算失败
        }
        if (hits.isEmpty()) { runCatching { f.close(false) }; return 0 }
        hits.forEach { (_, msg) -> runCatching { msg.setFlag(Flags.Flag.DELETED, true) } }
        // 优先 UID EXPUNGE（只删我们标的这几封），服务器不支持时退回整体 expunge
        val partOk = runCatching {
            (f as IMAPFolder).expunge(hits.map { it.second }.toTypedArray())
        }.isSuccess
        if (!partOk || hits.any { (_, msg) -> !isGone(msg) }) {
            runCatching { f.expunge() }
        }
        var closed = false
        // 还没落地：带 expunge 关闭（部分服务商要等 CLOSE 才真正提交删除）
        if (hits.any { (_, msg) -> !isGone(msg) }) {
            closed = runCatching { f.close(true) }.isSuccess
        }
        if (!closed) runCatching { f.close(false) }
        return hits.count { (_, msg) -> !isGone(msg) }
    }

    /** 在「已删除」类文件夹里按 Message-ID 精确删一批，返回真删掉的封数 */
    private fun purgeByMessageIds(f: Folder?, mids: Set<String>): Int {
        if (f == null || mids.isEmpty()) return 0
        if (!runCatching { f.exists() }.getOrDefault(false)) return 0
        if (runCatching { f.open(Folder.READ_WRITE) }.isFailure) return 0
        val hits = (searchByMessageIds(f, mids.toList()) + scanByMessageIds(f, mids))
            .distinctBy { runCatching { normMessageId(it.getHeader("Message-ID")?.firstOrNull()) }.getOrDefault("") }
        if (hits.isEmpty()) { runCatching { f.close(false) }; return 0 }
        hits.forEach { runCatching { it.setFlag(Flags.Flag.DELETED, true) } }
        val partOk = runCatching { (f as IMAPFolder).expunge(hits.toTypedArray()) }.isSuccess
        if (!partOk || hits.any { !isGone(it) }) runCatching { f.expunge() }
        var closed = false
        if (hits.any { !isGone(it) }) closed = runCatching { f.close(true) }.isSuccess
        if (!closed) runCatching { f.close(false) }
        return hits.count { isGone(it) }
    }

    /** expunge 已落地：JavaMail 只在服务器确认删除后才把 Message 标成 isExpunged */
    private fun isGone(msg: Message): Boolean =
        runCatching { msg.isExpunged }.getOrDefault(false)

    /** 兜底：服务器 SEARCH 不可靠时，分批 FETCH 信封+头，在本地按 Message-ID 比对。
     *  上限 2000 封：再大就太慢，交给 uid / 服务器 SEARCH 主路径。 */
    private fun scanByMessageIds(folder: Folder, mids: Set<String>): List<Message> {
        if (mids.isEmpty()) return emptyList()
        val list = runCatching { folder.messages }?.getOrNull() ?: return emptyList()
        if (list.size > 2000) return emptyList()
        val out = mutableListOf<Message>()
        list.toList().chunked(100).forEach { chunk ->
            val fp = FetchProfile()
            runCatching { fp.add(FetchProfile.Item.ENVELOPE) }
            runCatching { fp.add(IMAPFolder.FetchProfileItem.HEADERS) }
            runCatching { folder.fetch(chunk.toTypedArray(), fp) }
            chunk.forEach { msg ->
                val key = normMessageId(runCatching { msg.getHeader("Message-ID")?.firstOrNull() }.getOrNull())
                if (key.isNotBlank() && key in mids) out.add(msg)
            }
        }
        return out
    }

    /** 用户手动点「发送已读回执」：先确认原邮件真的要求了回执，再发。
     *  自动发送已移除——后台预取时发回执等于替用户谎报「已阅读」。 */
    fun sendReceiptOnDemand(ctx: Context, acc: Account, msg: MailMessage): String = runCatching {
        val rrt = connectImap(acc).use { store ->
            val f = if (msg.folder == "SENT") sentFolder(store) else store.getFolder("INBOX")
            if (f == null || !f.exists()) return@use null
            if (!f.isOpen) f.open(Folder.READ_ONLY)
            val uid = msg.uid.toLongOrNull()
            val m = if (uid == null) null else (f as UIDFolder).getMessageByUID(uid)
            val h = m?.getHeader("Disposition-Notification-To")?.firstOrNull()
            runCatching { f.close(false) }
            h
        }
        if (rrt.isNullOrBlank()) "这封邮件没有要求已读回执"
        else if (sendMdn(ctx, acc, msg, rrt)) "已向对方发送已读回执"
        // 回执发不出去必须如实说：断网/授权码失效时以前一律报成功，还把 mdnSent 永久写库、
        // 按钮消失无法重试，用户和对方都被误导（BUG-12）
        else "发送回执失败：网络不可用或发件服务器拒绝了这封回执，请检查网络后再试"
    }.getOrElse { "发送回执失败：${it.message ?: "网络或服务器不可用"}" }

    /** 真实发送 MDN 已读回执(按 RFC 2298)；返回是否真的发出去了 */
    fun sendMdn(ctx: Context, acc: Account, msg: MailMessage, rrt: String): Boolean {
        return runCatching {
            val routes = smtpRoutes(acc)
            if (routes.isEmpty()) return@runCatching false
            val session = Session.getInstance(smtpProps(acc, routes.first()))
            val mdn = MimeMessage(session)
            mdn.setFrom(InternetAddress(acc.email, acc.nickname.ifBlank { acc.email }))
            mdn.setRecipient(Message.RecipientType.TO, InternetAddress(rrt.trim()))
            mdn.subject = "已读：${msg.subject.ifBlank { "(无主题)" }}"
            mdn.setHeader("Content-Type", "multipart/report; report-type=disposition-notification")
            val mp = MimeMultipart("report")
            val notif = MimeBodyPart()
            notif.setContent(
                "Reporting-UA: Yuanyou/3.9\r\n" +
                // 按 RFC 2298：Final-Recipient 是「读这封信的人」，也就是本机账号，
                // 不是原邮件的收件人列表（多收件人/密送时会是一串地址，语义完全错）
                "Final-Recipient: rfc822; ${acc.email}\r\n" +
                "Original-Message-ID: ${if (msg.messageId.startsWith("<")) msg.messageId else "<${msg.messageId}>"}\r\n" +
                // 这是用户手动点出来的回执，必须声明 manual-action/MDN-sent-manually
                "Disposition: manual-action/MDN-sent-manually; displayed\r\n",
                "text/plain; charset=utf-8")
            mp.addBodyPart(notif)
            val human = MimeBodyPart()
            human.setText("${acc.nickname.ifBlank { acc.email }} 已阅读您的邮件《${msg.subject.ifBlank { "(无主题)" }}》。", "utf-8")
            mp.addBodyPart(human)
            mdn.setContent(mp)
            mdn.saveChanges()
            sendWithFallback(acc, mdn, routes)
            true
        }.getOrDefault(false)
    }

    /** SMTP/网络错误转成用户能看懂的中文原因 */
    /**
     * 普通附件的发送上限（原始文件总字节，未算 Base64 膨胀）。
     * 第三方客户端走 SMTP 直发，用不了 QQ 网页版的「超大附件」；超过这个值就在发送前
     * 明确拦住，而不是上传半天后被服务器断开。QQ/163 官方普通附件上限约 50MB，
     * 这里按 45MB 留出编码余量；Outlook/Apple 按 20MB。
     */
    fun attachmentLimitBytes(acc: Account): Long {
        val d = acc.email.substringAfter("@", "").lowercase(Locale.US)
        return when {
            d == "qq.com" || d == "foxmail.com" -> 45L * 1024 * 1024
            d in setOf("163.com", "126.com", "yeah.net", "188.com") -> 45L * 1024 * 1024
            d in setOf("outlook.com", "hotmail.com", "live.com", "msn.com", "outlook.cn") -> 20L * 1024 * 1024
            d in setOf("icloud.com", "me.com", "mac.com") -> 20L * 1024 * 1024
            else -> 50L * 1024 * 1024
        }
    }

    fun attachmentLimitText(acc: Account): String {
        val mb = attachmentLimitBytes(acc) / 1024 / 1024
        return "约 ${mb}MB"
    }

    fun smtpErrorText(e: Exception): String {
        val raw = (e.message ?: "").lowercase(Locale.US)
        if (raw.contains("too large") || raw.contains("message size") || raw.contains("maximum") ||
            raw.contains("exceed") || raw.contains("size limit")) {
            return "邮件/附件超过邮箱服务器的单封大小上限，被服务器拒收。请压缩附件、分卷发送，或登录邮箱网页版使用「超大附件」"
        }
        return when (e) {
        is com.sun.mail.smtp.SMTPAddressFailedException ->
            when {
                e.returnCode == 550 && e.message?.contains("quotation") == true -> "对方邮箱不存在或已停用"
                e.returnCode == 550 -> "对方服务器拒收(邮箱不存在/被拉黑/不收外部邮件)：${e.address ?: ""}"
                e.returnCode == 552 -> "对方邮箱存储已满，无法投递"
                e.returnCode == 551 -> "对方地址已变更，服务器拒绝接收"
                e.returnCode == 553 -> "对方服务器拒绝，可能本方邮箱/域名被列入黑名单"
                e.returnCode == 451 -> "对方服务器临时故障，请稍后重试"
                else -> "对方服务器拒绝投递(${e.returnCode})：${e.message ?: ""}"
            }
        is com.sun.mail.smtp.SMTPSendFailedException ->
            when (e.returnCode) {
                550 -> "对方邮箱不存在或服务器拒收"
                552 -> "对方邮箱存储已满"
                553, 554 -> "服务器拒绝发送(可能邮箱/域名被限制)"
                else -> "服务器返回错误(${e.returnCode})：${e.message ?: ""}"
            }
        is javax.mail.AuthenticationFailedException -> {
            val raw = e.message?.replace("\n", " ")?.trim().orEmpty()
            buildString {
                append("发信被服务器拒绝登录")
                if (raw.isNotBlank()) append("：${raw.take(160)}")
                append("（收信正常只代表 IMAP 通过，发信走的是 SMTP，两者授权可能不同："
                    + "QQ/163/139 请用「授权码」而不是登录密码；Outlook/Hotmail 必须用「微软账号授权登录」）")
            }
        }
        is java.net.UnknownHostException -> "收件邮箱域名不存在(服务器地址无法解析)"
        is java.net.ConnectException -> "无法连接对方服务器(网络或服务器不可用)"
        is java.net.SocketTimeoutException -> "连接对方服务器超时，请稍后重试"
        is javax.mail.SendFailedException -> {
            val inv = e.invalidAddresses?.joinToString("、") { it.toString() } ?: ""
            val vali = e.validSentAddresses?.joinToString("、") { it.toString() } ?: ""
            buildString {
                append("发送失败")
                if (inv.isNotBlank()) append("，以下地址无效：$inv")
                if (vali.isNotBlank()) append("，以下地址已成功送达：$vali")
                append(e.message?.takeIf { it.isNotBlank() }?.let { "：${it.take(120)}" } ?: "")
            }
        }
        is javax.mail.MessagingException -> "邮件发送失败：${e.message ?: "未知协议错误"}"
        else -> "发送失败：${e.message ?: e.javaClass.simpleName}"
        }
    }
}

private typealias UIDFolder = com.sun.mail.imap.IMAPFolder
