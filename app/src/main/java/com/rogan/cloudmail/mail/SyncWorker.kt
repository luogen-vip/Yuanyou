package com.rogan.cloudmail.mail

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkerParameters
import androidx.work.WorkManager
import com.rogan.cloudmail.data.AppDatabase
import com.rogan.cloudmail.data.MailMessage

class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val db = AppDatabase.get(ctx)
        val accounts = db.accounts().all()
        for (acc in accounts) {
            runCatching {
                val fresh = MailService.syncAccount(ctx, acc, db)
                // 先让首页/桌面小组件看到新邮件，再去做可能很慢的正文抓取和通知；
                // 否则验证码邮件要等 IMAP 正文加载完才出现在优先列表里，用户会觉得“慢半拍”。
                if (fresh.isNotEmpty()) MailService.pushVersion++
                // insertNew 只返回未读收件箱；额外返回的已读 SENT 只可能是“自己发给自己”的副本，
                // 也应弹一次通知，否则用户会觉得发送成功但没有收到信。
                fresh.filter { it.folder == "INBOX" || it.folder == "SENT" }.forEach { notifyNew(ctx, acc.id, it) }
            }
        }
        // 全量刷新一次桌面小组件：刚到的验证码在 note() 里已即时写入，
        // 这里补上到期/账单/构建失败等其它优先邮件，以及没有优先项时的最新普通邮件。
        runCatching { com.rogan.cloudmail.widget.PriorityWidgetStore.publish(ctx) }
        return Result.success()
    }

    companion object {
        /** 立即同步一次全部账号(前台刷新按钮 / 登录后首同步共用) */
        fun syncAllNow(context: Context) {
            val req = OneTimeWorkRequest.Builder(SyncWorker::class.java).build()
            WorkManager.getInstance(context).enqueueUniqueWork("sync_now", ExistingWorkPolicy.REPLACE, req)
        }

        /** 新邮件弹通知(发件人备注优先 + 摘要 + 点击跳转)；手动同步与后台同步共用。
         *  退信(DSN)单独文案：明确告知“邮件没送达”，不再像普通新邮件一样只显示发件人 */
        /** 同一封邮件只允许提醒一次：自发信会先本地提醒，服务器 SENT 副本同步回来时不能再响一次。
         *  同时按「本地行 id」和「Message-ID」去重：服务器 SENT 副本可能换成另一条行记录。 */
        private fun claimToken(token: String): Boolean = synchronized(SyncWorker::class.java) {
            val key = "notified_msg_tokens_v2"
            val now = System.currentTimeMillis()
            val old = com.rogan.cloudmail.data.Prefs.uiString(key, "")
                .split(',').mapNotNull { e ->
                    val tok = e.substringBeforeLast(':')
                    val t = e.substringAfterLast(':', "0").toLongOrNull() ?: 0L
                    if (tok.isNotBlank() && now - t < 7L * 24 * 60 * 60 * 1000) tok to t else null
                }
            if (old.any { it.first == token }) return false
            val kept = (old + (token to now)).takeLast(240)
            com.rogan.cloudmail.data.Prefs.setUiString(key, kept.joinToString(",") { "${it.first}:${it.second}" })
            true
        }

        private fun claimNotify(id: Long, mid: String): Boolean {
            if (!claimToken("i$id")) return false
            val norm = mid.trim().removePrefix("<").removeSuffix(">").trim().lowercase()
            return norm.length < 4 || claimToken("m$norm")
        }

        private const val SELF_SENT_KEY = "self_sent_notified_v1"

        /** 自发信指纹：主题+收件人+10 分钟时间桶。服务器副本即使换了 Message-ID，也能认出来。 */
        private fun selfFingerprint(m: MailMessage, bucket: Long): String {
            val to = (m.toAddr + "," + m.ccAddr + "," + m.bccAddr)
                .lowercase().replace(" ", "").replace("，", ";").replace("；", ";").replace(",", ";")
            return "f" + Integer.toHexString((m.subject.trim().lowercase() + "|" + to + "|" + bucket).hashCode())
        }

        /** 发送成功时先记账：本地副本可以立刻弹，之后服务器 SENT 副本同步回来一律不再弹。 */
        fun markSelfSent(ctx: Context, m: MailMessage) = synchronized(SyncWorker::class.java) {
            val now = System.currentTimeMillis()
            val tokens = mutableListOf<String>()
            val norm = m.messageId.trim().removePrefix("<").removeSuffix(">").trim().lowercase()
            if (norm.length >= 4) tokens += "m$norm"
            val b = m.date / 600_000L
            for (d in -1L..1L) tokens += selfFingerprint(m, b + d)
            val old = com.rogan.cloudmail.data.Prefs.uiString(SELF_SENT_KEY, "")
                .split(',').mapNotNull { e ->
                    val tok = e.substringBeforeLast(':')
                    val t = e.substringAfterLast(':', "0").toLongOrNull() ?: 0L
                    if (tok.isNotBlank() && now - t < 7L * 24 * 60 * 60 * 1000) tok to t else null
                }
            val kept = (old + tokens.distinct().map { it to now }).takeLast(300)
            com.rogan.cloudmail.data.Prefs.setUiString(SELF_SENT_KEY, kept.joinToString(",") { "${it.first}:${it.second}" })
        }

        private fun isSelfSentNotified(ctx: Context, m: MailMessage): Boolean {
            val now = System.currentTimeMillis()
            val wanted = mutableSetOf<String>()
            val norm = m.messageId.trim().removePrefix("<").removeSuffix(">").trim().lowercase()
            if (norm.length >= 4) wanted += "m$norm"
            val b = m.date / 600_000L
            for (d in -1L..1L) wanted += selfFingerprint(m, b + d)
            return com.rogan.cloudmail.data.Prefs.uiString(SELF_SENT_KEY, "")
                .split(',').any { e ->
                    val tok = e.substringBeforeLast(':')
                    val t = e.substringAfterLast(':', "0").toLongOrNull() ?: 0L
                    tok in wanted && now - t < 7L * 24 * 60 * 60 * 1000
                }
        }

        suspend fun notifyNew(ctx: Context, accId: Long, m: MailMessage, forceSelf: Boolean = false) {
            // 自发信的服务器 SENT 副本：发送成功那一刻已经用本地真实发送结果弹过，这里绝不再弹第二条。
            if (!forceSelf && m.folder == "SENT" && !m.uid.startsWith("local_") && isSelfSentNotified(ctx, m)) return
            // 幂等：同一条本地/服务器记录只弹一次，避免自发信第二封触发同步时把第一封补弹一遍
            if (!claimNotify(m.id, m.messageId)) return
            val cdb = AppDatabase.get(ctx)
            val contact = cdb.contacts().byEmail(m.fromAddr)
            val sender = contact?.remark?.ifBlank { null } ?: m.fromName.ifBlank { m.fromAddr }
            val bounce = com.rogan.cloudmail.ui.isBounceMail(m.fromAddr, m.subject)
            val mdn = com.rogan.cloudmail.ui.isMdnMail(m)
            val accountEmail = cdb.accounts().byId(m.accountId)?.email.orEmpty()
            val selfSent = m.folder == "SENT" && (m.toAddr + "," + m.ccAddr + "," + m.bccAddr)
                .split(',', ';', '，', '；')
                .any { it.trim().equals(accountEmail, ignoreCase = true) }
            if (!m.isAd && !mdn && !bounce && (m.folder == "INBOX" || selfSent)) {
                runCatching {
                    com.rogan.cloudmail.widget.PriorityWidgetStore.note(ctx, m, null, accountEmail)
                }
            }

            val deleteIntent = Intent(ctx, DeleteReceiver::class.java).apply { putExtra("msgId", m.id) }
            val dpi = PendingIntent.getBroadcast(ctx, m.id.hashCode(), deleteIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val unread = runCatching { cdb.messages().totalUnread() }.getOrDefault(0)
            // 只有「收件箱且正文没拉过」才需要等 IMAP。先按主题/摘要立刻弹，正文回来后再原地补验证码；
            // 这样通知是 0 等待，不用为了识别验证码把“新邮件到了”本身压后几秒。
            val needsBody = !m.loaded && !m.isAd && !mdn && !bounce && m.folder == "INBOX"
            if (needsBody) {
                val quickTitle = if (contact?.isImportant == true) "★ 重要联系人：$sender" else sender
                val quickText = buildString {
                    append(m.subject.ifBlank { "(无主题)" })
                    if (m.snippet.isNotBlank() && m.snippet != m.subject) append("\n").append(m.snippet.take(80))
                }
                AppNotify.newMail(ctx, m.id, quickTitle, quickText, dpi, m.isAd, m.fromAddr, unread, null)
                Badge.apply(ctx, unread)
            }

            var full = m
            if (needsBody) {
                val acc = cdb.accounts().byId(m.accountId)
                if (acc != null) full = runCatching { MailService.loadTextOnly(ctx, acc, m) }.getOrDefault(m)
                if (full !== m && full.bodyHtml.isNotBlank()) {
                    runCatching { cdb.messages().update(full) }
                    MailService.pushVersion++
                }
            }
            val otp = if (!mdn && !bounce && !full.isAd &&
                (full.folder == "INBOX" || full.folder == "SENT"))
                runCatching { OtpDetector.extract(full.subject, full.bodyHtml + "\n" + full.snippet) }.getOrNull()
            else null
            val important = runCatching {
                cdb.contacts().important().map { it.email.lowercase() }.toSet()
            }.getOrDefault(emptySet())
            val kind = com.rogan.cloudmail.ui.priorityKinds(full, important).firstOrNull()
            val selfLocal = m.folder == "SENT" && m.uid.startsWith("local_")
            val title = when {
                otp != null -> "验证码 · $sender"
                selfLocal -> "已发送 · $sender"
                mdn -> "已读回执：$sender 已阅读你的邮件"
                bounce -> "⚠️ 邮件退信：发送未送达"
                kind == com.rogan.cloudmail.ui.PriorityKind.SECURITY -> "安全提醒 · $sender"
                kind == com.rogan.cloudmail.ui.PriorityKind.CI -> "构建失败 · $sender"
                kind == com.rogan.cloudmail.ui.PriorityKind.EXPIRY -> "到期提醒 · $sender"
                kind == com.rogan.cloudmail.ui.PriorityKind.BILL -> "账单提醒 · $sender"
                kind == com.rogan.cloudmail.ui.PriorityKind.MEETING -> "日程提醒 · $sender"
                contact?.isImportant == true -> "★ 重要联系人：$sender"
                else -> sender
            }
            val text = buildString {
                if (mdn) {
                    append("对方已阅读你发送的邮件")
                    val who = com.rogan.cloudmail.ui.mdnRecipient(m)
                    if (who.isNotBlank()) append("\n收件人：").append(who)
                } else if (bounce) {
                    append("邮件未送达：")
                    append(com.rogan.cloudmail.ui.bounceReason(m.snippet + " " + m.bodyHtml.take(4000)))
                    val fa = com.rogan.cloudmail.ui.bounceFailedAddr(m.snippet + " " + m.bodyHtml.take(4000))
                    if (fa != null && fa != m.fromAddr) append("\n失败地址：").append(fa)
                } else {
                    append(full.subject.ifBlank { "(无主题)" })
                    if (full.snippet.isNotBlank() && full.snippet != full.subject) append("\n").append(full.snippet.take(80))
                    if (otp != null) append("\n验证码：").append(otp)
                }
            }
            // needsBody 时上面已经弹过一条，这里只原地补内容，不再响第二声；
            // 其余情况（自发信/已加载/退信/回执）本来就不慢，直接一次弹完。
            AppNotify.newMail(ctx, m.id, title, text, dpi, m.isAd, m.fromAddr, unread, otp, update = needsBody)
            Badge.apply(ctx, unread)
            runCatching {
                com.rogan.cloudmail.widget.PriorityWidgetStore.note(
                    ctx, full, otp, cdb.accounts().byId(full.accountId)?.email.orEmpty()
                )
            }
        }
    }
}
