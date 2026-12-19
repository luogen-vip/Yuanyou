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
            // 再加一个不含时间的稳定指纹：服务器副本日期/时区有偏差也能拦住
            tokens += selfFingerprint(m, Long.MIN_VALUE)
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
            wanted += selfFingerprint(m, Long.MIN_VALUE)
            return com.rogan.cloudmail.data.Prefs.uiString(SELF_SENT_KEY, "")
                .split(',').any { e ->
                    val tok = e.substringBeforeLast(':')
                    val t = e.substringAfterLast(':', "0").toLongOrNull() ?: 0L
                    tok in wanted && now - t < 7L * 24 * 60 * 60 * 1000
                }
        }

        suspend fun notifyNew(ctx: Context, accId: Long, m: MailMessage) {
            val cdb = AppDatabase.get(ctx)
            val contact = cdb.contacts().byEmail(m.fromAddr)
            val sender = contact?.remark?.ifBlank { null } ?: m.fromName.ifBlank { m.fromAddr }
            val bounce = com.rogan.cloudmail.ui.isBounceMail(m.fromAddr, m.subject)
            val mdn = com.rogan.cloudmail.ui.isMdnMail(m)
            val accountEmail = cdb.accounts().byId(m.accountId)?.email.orEmpty()
            // 自己发给自己的服务器副本（INBOX/SENT 都算）：发送成功时已经用「发送成功」提示过，
            // 这里不再当成新邮件弹第二条。只拦自己发的，别人发来的正常弹。
            val mineToSelf = m.fromAddr.equals(accountEmail, ignoreCase = true) &&
                (m.toAddr + "," + m.ccAddr + "," + m.bccAddr)
                    .split(',', ';', '，', '；')
                    .any { it.trim().equals(accountEmail, ignoreCase = true) }
            if (mineToSelf && isSelfSentNotified(ctx, m)) return
            // 同一封邮件只弹一次：同步/推送竞态不会重复响
            if (!claimNotify(m.id, m.messageId)) return
            val selfSent = m.folder == "SENT" && (m.toAddr + "," + m.ccAddr + "," + m.bccAddr)
                .split(',', ';', '，', '；')
                .any { it.trim().equals(accountEmail, ignoreCase = true) }
            if (!m.isAd && !mdn && !bounce && (m.folder == "INBOX" || selfSent)) {
                runCatching {
                    com.rogan.cloudmail.widget.PriorityWidgetStore.note(ctx, m, null, accountEmail)
                }
            }
            // 新邮件入库时只存了主题(正文是空的)，不先拉正文就永远识别不到“正文里才有验证码”的邮件。
            // 只对收件箱、非广告/退信/回执拉一次正文；失败就退回主题+snippet，不影响通知。
            var full = m
            if (!m.loaded && !m.isAd && !mdn && !bounce && m.folder == "INBOX") {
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
            val title = when {
                otp != null -> "验证码 · $sender"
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
            val deleteIntent = Intent(ctx, DeleteReceiver::class.java).apply { putExtra("msgId", m.id) }
            val dpi = PendingIntent.getBroadcast(ctx, m.id.hashCode(), deleteIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val unread = runCatching { cdb.messages().totalUnread() }.getOrDefault(0)
            AppNotify.newMail(ctx, m.id, title, text, dpi, m.isAd, m.fromAddr, unread, otp)
            Badge.apply(ctx, unread)
            runCatching {
                com.rogan.cloudmail.widget.PriorityWidgetStore.note(
                    ctx, full, otp, cdb.accounts().byId(full.accountId)?.email.orEmpty()
                )
            }
        }
    }
}
