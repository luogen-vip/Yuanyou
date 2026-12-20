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

        suspend fun notifyNew(ctx: Context, accId: Long, m: MailMessage) {
            val cdb = AppDatabase.get(ctx)
            val contact = cdb.contacts().byEmail(m.fromAddr)
            val sender = contact?.remark?.ifBlank { null } ?: m.fromName.ifBlank { m.fromAddr }
            val bounce = com.rogan.cloudmail.ui.isBounceMail(m.fromAddr, m.subject)
            val mdn = com.rogan.cloudmail.ui.isMdnMail(m)
            val accountEmail = cdb.accounts().byId(m.accountId)?.email.orEmpty()
            // 横幅排队：普通邮件和验证码同一入口，第一封立即，后面每封间隔 1.2 秒，
            // 避免 ROM 把连续第二封的横幅吞掉；必须在拉正文前等，保证「先弹后补」顺序不乱。
            // 先排队再记账：如果等待期间任务被系统取消，不会留下“已记账但没弹”的邮件。
            if (m.folder == "INBOX") AppNotify.awaitAlertSlot()
            // 同一封邮件只弹一次：同步/推送竞态不会重复响
            if (!claimNotify(m.id, m.messageId)) return
            val selfSent = m.folder == "SENT" && (m.toAddr + "," + m.ccAddr + "," + m.bccAddr)
                .split(',', ';', '，', '；')
                .any { it.trim().equals(accountEmail, ignoreCase = true) }
            // 自己发给自己时，服务器 INBOX 副本和 SENT 副本可能是两条不同的行/不同的 Message-ID：
            // 只靠 claimNotify 的 m+messageId 会漏，于是同一封信弹两次。这里再用
            // 「账号 + Message-ID（没有就用主题+分钟桶）」做跨文件夹记账，只留第一条真实服务器副本。
            val selfCopy = accountEmail.isNotBlank() && (
                m.fromAddr.equals(accountEmail, ignoreCase = true) ||
                    (m.toAddr + "," + m.ccAddr + "," + m.bccAddr)
                        .split(',', ';', '，', '；')
                        .any { it.trim().equals(accountEmail, ignoreCase = true) }
                )
            if (selfCopy) {
                val mid = m.messageId.trim().removePrefix("<").removeSuffix(">").trim().lowercase()
                val fp = if (mid.length >= 4) mid else m.subject + "|" + (m.date / 60_000L)
                if (!claimToken("s${m.accountId}:" + fp.hashCode())) return
            }
            if (!m.isAd && !mdn && !bounce && (m.folder == "INBOX" || selfSent)) {
                runCatching {
                    com.rogan.cloudmail.widget.PriorityWidgetStore.note(ctx, m, null, accountEmail)
                }
            }
            val deleteIntent = Intent(ctx, DeleteReceiver::class.java).apply { putExtra("msgId", m.id) }
            val dpi = PendingIntent.getBroadcast(ctx, m.id.hashCode(), deleteIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val unread = runCatching { cdb.messages().totalUnread() }.getOrDefault(0)
            // 普通邮件正文/附件大，loadTextOnly 可能慢好几秒甚至失败；3.9.24 是等正文回来才弹，
            // 于是验证码这种短正文秒弹，普通长邮件反而被拖没。现在先把「发件人+主题+摘要」弹出去，
            // 正文回来后在原通知上补验证码/优先级，绝不响第二声。
            // 所有收件箱新邮件都先弹「发件人+主题+摘要」，不等正文/验证码扫描：
            // 普通邮件正文可能有几 MB，OtpDetector 扫完要几百毫秒到数秒；以前只有未加载正文的
            // 邮件才先弹，已加载的大邮件会卡在扫描上，甚至同步任务被系统掐掉后一条通知都没有。
            // 验证码邮件同样先弹标题，正文回来再原地补「复制验证码」，不响第二声。
            val quickPosted = m.folder == "INBOX"
            var quickOk = false
            if (quickPosted) {
                val quickTitle = if (contact?.isImportant == true) "★ 重要联系人：$sender" else sender
                val quickText = buildString {
                    append(m.subject.ifBlank { "(无主题)" })
                    if (m.snippet.isNotBlank() && m.snippet != m.subject) append("\n").append(m.snippet.take(80))
                }
                quickOk = AppNotify.newMail(ctx, m.id, quickTitle, quickText, dpi, m.isAd, m.fromAddr, unread, null)
                Badge.apply(ctx, unread)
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
            // 先弹失败（极少见：系统瞬时拒绝/渠道异常）时，正文回来这步按“新通知”重试，
            // 不能因为 update=true 又没有活动通知而整封邮件静默丢失
            AppNotify.newMail(ctx, m.id, title, text, dpi, m.isAd, m.fromAddr, unread, otp,
                update = quickPosted && quickOk)
            Badge.apply(ctx, unread)
            runCatching {
                com.rogan.cloudmail.widget.PriorityWidgetStore.note(
                    ctx, full, otp, cdb.accounts().byId(full.accountId)?.email.orEmpty()
                )
            }
        }
    }
}
