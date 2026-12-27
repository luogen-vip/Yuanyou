package com.rogan.cloudmail.mail

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.rogan.cloudmail.data.*
import java.util.Calendar

/** 真实发信 Worker：即时发送与定时发送共用；发送状态真实反映 SMTP 结果 */
class SendWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val db = AppDatabase.get(applicationContext)
        val itemId = inputData.getLong("itemId", -1)
        // 定时任务标记：只有它能把 SCHEDULED 抢成 SENDING；立即发送/自动重试永远不能碰定时信
        val scheduledJob = inputData.getBoolean("scheduled", false)
        if (itemId <= 0) return Result.success()
        val item = db.outbox().byId(itemId) ?: return Result.success()
        val acc = db.accounts().byId(item.accountId) ?: run {
            AppNotify.sendFail(applicationContext, item.subject, "发件账号不存在，可能已被删除", item.toAddr)
            return Result.failure()
        }

        // 抢占发送权：定时任务与「立即发送」各自是独立任务名，同一封邮件可能被两边同时拿到。
        // 只有把状态从「非发送中」改成「发送中」成功的那个 Worker 才继续发，另一个直接退出，
        // 从根上避免重复投递 / 定时任务把已经失败、已改稿的邮件偷偷发出去
        // 10 分钟还没变状态说明上次发送被系统杀掉了，允许重新接管，避免卡死在「发送中」
        val claimed = runCatching {
            val stale = System.currentTimeMillis() - 10 * 60 * 1000L
            if (scheduledJob) db.outbox().claimScheduled(itemId, stale) else db.outbox().claimSending(itemId, stale)
        }.getOrDefault(0)
        if (claimed <= 0) return Result.success()

        // 发送中状态：本地数据库 + 系统通知栏真实显示「正在发送…」(发送成功/失败后自动被替换)
        db.outbox().update(item.copy(status = "SENDING", error = "", updatedAt = System.currentTimeMillis()))
        AppNotify.sending(applicationContext, item.subject, item.toAddr, item.kind)

        return try {
            val atts = AttInfo.fromJson(item.attachmentsJson).toMutableList()
            // 附件文件被清缓存/误删时不能静默发一封“看起来带了附件”的信：明确失败，让用户重新添加
            val missing = atts.filter { !it.isInline && (it.path.isBlank() || !java.io.File(it.path).exists()) }
            if (missing.isNotEmpty()) {
                val why = "附件未下载或文件已丢失：" + missing.joinToString("、") { it.name } +
                    "。请先下载附件再发送/转发"
                db.outbox().update(item.copy(status = "FAILED", error = why, scheduledAt = null, updatedAt = System.currentTimeMillis()))
                AppNotify.sendFail(applicationContext, item.subject, why, item.toAddr, item.kind)
                return Result.failure()
            }
            // 发送前再按服务商上限拦一次：定时发送/待发送箱重试也走这里，不能只在写邮件页拦
            val attTotal = atts.sumOf { a ->
                runCatching { java.io.File(a.path).length() }.getOrDefault(0L)
            }
            val limit = MailService.attachmentLimitBytes(acc)
            if (attTotal > limit) {
                val why = "附件总大小 " + String.format(java.util.Locale.US, "%.1fMB", attTotal / 1048576.0) +
                    "，超过 ${acc.email.substringAfter("@")} 普通附件上限${MailService.attachmentLimitText(acc)}。" +
                    "第三方客户端用不了「超大附件」：请压缩/分卷，或登录邮箱网页版用超大附件发送"
                db.outbox().update(item.copy(status = "FAILED", error = why, scheduledAt = null, updatedAt = System.currentTimeMillis()))
                AppNotify.sendFail(applicationContext, item.subject, why, item.toAddr, item.kind)
                return Result.failure()
            }
            val cardHtml = if (item.cardMode) cardBlock(acc) else ""
            // 名片头像作为内联图片(带 Content-ID)发送，对方客户端才能显示头像
            if (item.cardMode && acc.avatarPath != null && java.io.File(acc.avatarPath).exists()) {
                val f = java.io.File(acc.avatarPath)
                val mime = when (f.extension.lowercase()) {
                    "png" -> "image/png"; "webp" -> "image/webp"; "bmp" -> "image/bmp"; else -> "image/jpeg"
                }
                if (atts.none { it.cid == CARD_AVATAR_CID })
                    atts.add(AttInfo("avatar.${f.extension.ifBlank { "jpg" }}", f.absolutePath, mime, true, CARD_AVATAR_CID))
            }
            val mid = MailService.sendMail(acc, MailService.SendRequest(
                to = item.toAddr.split(",", ";", "，", "；").map { it.trim() }.filter { it.isNotBlank() },
                cc = item.ccAddr.split(",", ";", "，", "；").map { it.trim() }.filter { it.isNotBlank() },
                bcc = item.bccAddr.split(",", ";", "，", "；").map { it.trim() }.filter { it.isNotBlank() },
                subject = item.subject,
                bodyHtml = item.bodyHtml,
                attachments = atts,
                readReceipt = item.readReceipt,
                cardHtml = cardHtml
            ))
            // 真实发送成功：Transport.send 未抛异常 = 对方 SMTP 服务器已接收
            // 邮件大小：之前不写 size 列表里就不显示大小(有的显示有的没有)；
            // 现在按 正文HTML字节数+全部附件文件大小 估算，保证每封已发送邮件都有真实大小可显示
            val midNorm = mid.trim().removePrefix("<").removeSuffix(">").trim().lowercase()
            val already = if (midNorm.length >= 4) db.messages().byNormMessageId(acc.id, midNorm) else null
            if (already != null) {
                // 服务器那边已经把这封信同步回来了：不再重复插本地副本(否则列表会出现两封)
                db.outbox().delete(itemId)
                // 不管是不是发给自己，发送中常驻通知必须先撤掉，否则会一直卡在通知栏
                AppNotify.cancelSending(applicationContext)
                // 3.9.24 的发送提示：发送成功就是发送成功，不再用本地副本装“新邮件”。
                val partial = MailService.lastPartialNote
            if (partial.isNotBlank()) {
                // 有收件人被拒、但有效收件人已收到：这是真实结果，不能谎报"全部成功"，
                // 也不能标失败（标失败会诱导用户再发一遍）
                MailService.lastPartialNote = ""
                AppNotify.sendPartial(applicationContext, item.subject, partial, item.toAddr, item.kind)
            } else {
                AppNotify.sendOk(applicationContext, item.subject, item.toAddr, item.kind)
            }
                runCatching { SyncWorker.syncAllNow(applicationContext) }
                return Result.success()
            }
            val approxSize = item.bodyHtml.toByteArray(Charsets.UTF_8).size +
                atts.filter { it.cid.isBlank() }.sumOf { java.io.File(it.path).takeIf { f -> f.exists() }?.length() ?: 0L }
            val rowId = db.messages().insert(MailMessage(
                accountId = acc.id, folder = "SENT", uid = "local_$mid", messageId = mid,
                subject = item.subject, fromAddr = acc.email,
                fromName = acc.nickname.ifBlank { acc.email },
                toAddr = item.toAddr, ccAddr = item.ccAddr, bccAddr = item.bccAddr,
                date = System.currentTimeMillis(),
                // 名片段用 <!--VCARD--> 标记包起来：再次编辑/转发时能整块还原成名片(含头像图片和样式)，
                // HTML 注释对收件人不可见，不影响任何邮箱的显示效果
                bodyHtml = item.bodyHtml + (if (cardHtml.isNotBlank()) "<!--VCARD-->$cardHtml<!--/VCARD-->" else ""),
                snippet = item.subject, isRead = true, isStarred = false, isAd = false,
                hasAttachments = atts.isNotEmpty(),
                attachmentsJson = atts.joinToString(",", "[", "]") { it.toJson() }, loaded = true,
                size = approxSize,
                // 把这封信「当时要了已读回执」记下来：已发送邮件再编辑时
                // mdnAddr 恒为空会让回执勾选永远还原不了（BUG-25）。用不可见标记，避免影响回执解析
                mdnAddr = if (item.readReceipt) READ_RECEIPT_MARK else ""
            ))
            db.outbox().delete(itemId)
            // 先撤「正在发送…」常驻通知：自己发给自己时以前会跳过 sendOk，导致它一直留在通知栏
            AppNotify.cancelSending(applicationContext)
            // 3.9.24：统一只给「发送成功」提示；自己发给自己也不再弹一条本地“新邮件”。
            val partial = MailService.lastPartialNote
            if (partial.isNotBlank()) {
                // 有收件人被拒、但有效收件人已收到：这是真实结果，不能谎报"全部成功"，
                // 也不能标失败（标失败会诱导用户再发一遍）
                MailService.lastPartialNote = ""
                AppNotify.sendPartial(applicationContext, item.subject, partial, item.toAddr)
            } else {
                AppNotify.sendOk(applicationContext, item.subject, item.toAddr)
            }
            // 发送成功后立即拉取服务器最新邮件，保证列表马上可见(不等通知)
            runCatching { SyncWorker.syncAllNow(applicationContext) }
            Result.success()
        } catch (e: Exception) {
            // 真实失败原因(分类为可读中文)
            val reason = MailService.smtpErrorText(e)
            // MailService 内部已经重试过 3 次仍失败：区分「临时故障」与「真实拒收」。
            // 临时故障(超时/断网/服务器 4xx/令牌过期)交给 WorkManager 退避再试，不直接判死，
            // 保证网络恢复后邮件仍会自动发出去；邮件保留在待发送箱里，界面能看到。
            if (MailService.isTransientSend(e) && runAttemptCount < 3) {
                // 定时信不能改成 QUEUED：下一次重试仍走 claimScheduled，而它只认 SCHEDULED/SENDING，
                // QUEUED 会抢占 0 次、Worker 直接结束 → 这封信经历一次网络抖动就永远不再发（BUG-03）。
                // 保留 SCHEDULED（连同原 scheduledAt）让重试链路还能认领；立即发送才用 QUEUED。
                runCatching {
                    db.outbox().update(item.copy(
                        status = if (scheduledJob) "SCHEDULED" else "QUEUED",
                        error = reason, updatedAt = System.currentTimeMillis()))
                }
                AppNotify.cancelSending(applicationContext)
                Result.retry()
            } else {
                db.outbox().update(item.copy(status = "FAILED", error = reason, scheduledAt = null, updatedAt = System.currentTimeMillis()))
                AppNotify.sendFail(applicationContext, item.subject, reason, item.toAddr, item.kind)
                Result.failure()
            }
        }
    }

    companion object {
        const val CHANNEL = "send"
        /** SENT 行 mdnAddr 里表示「发信时要过已读回执」的不可见标记 */
        const val READ_RECEIPT_MARK = "rrt-requested"
        const val CARD_AVATAR_CID = "cloudmail_vcard_avatar"

        /**
         * 名片(资料卡) HTML 块：头像 + 姓名，邮箱另起一行，每个字段一行；
         * 头像用 cid 引用内联图片(发送时作为内联附件)，未设置头像时显示首字圆标
         */
        /** 名片里的姓名/电话/备注是用户自己填的，直接拼进 HTML 会把版面弄乱甚至注入标签 */
        private fun escCard(s: String): String = s
            .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

        fun cardBlock(acc: Account): String {
            val v = VCard.fromJson(acc.vcard)
            // 姓名优先级：显示名称(昵称) > 名片姓名 > 邮箱前缀。
            // 之前优先用名片姓名，而建号时名片姓名被写成了邮箱前缀且之后不再跟随显示名称更新，
            // 导致用户改了「显示名称」后名片预览/发出的名片最上面还是邮箱地址
            val name = acc.nickname.ifBlank { v.name.ifBlank { acc.email.substringBefore("@") } }
            val rows = buildList {
                if (v.phone.isNotBlank()) add("电话：${escCard(v.phone)}")
                if (v.org.isNotBlank()) add("单位：${escCard(v.org)}")
                if (v.title.isNotBlank()) add("职务：${escCard(v.title)}")
                if (v.address.isNotBlank()) add("地址：${escCard(v.address)}")
                if (v.note.isNotBlank()) add("备注：${escCard(v.note)}")
            }
            if (rows.isEmpty() && name.isBlank()) return ""
            val avatarFile = acc.avatarPath?.let { java.io.File(it) }?.takeIf { it.exists() }
            val avatarHtml = if (avatarFile != null) {
                "<img src=\"cid:$CARD_AVATAR_CID\" width=\"64\" height=\"64\" alt=\"头像\" style=\"border-radius:32px\"/>"
            } else {
                "<div style=\"width:64px;height:64px;line-height:64px;text-align:center;background:#1565C0;color:#ffffff;font-size:28px;font-weight:bold;border-radius:32px;\">${escCard(name.take(1))}</div>"
            }
            val rowHtml = rows.joinToString("") {
                "<div style=\"color:#555;font-size:13px;line-height:22px\">$it</div>"
            }
            return """
            <div style="margin-top:24px;border-top:1px solid #e0e0e0;padding-top:14px;font-family:sans-serif">
              <table style="border-collapse:collapse"><tr>
                <td style="vertical-align:top;padding-right:12px">${avatarHtml}</td>
                <td style="vertical-align:top">
                  <div style="font-size:16px;font-weight:bold;color:#333;line-height:22px">${escCard(name)}</div>
                  <div style="color:#666;font-size:13px;line-height:22px">${escCard(acc.email)}</div>
                  ${rowHtml}
                </td>
              </tr></table>
            </div>
            """.trimIndent()
        }

        /** 立即发送：同一封邮件只用唯一任务名入队，连点发送按钮不会重复投递 */
        fun sendNow(context: Context, itemId: Long) {
            val req = androidx.work.OneTimeWorkRequest.Builder(SendWorker::class.java)
                .setInputData(androidx.work.Data.Builder().putLong("itemId", itemId).build())
                .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 20, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            androidx.work.WorkManager.getInstance(context)
                .enqueueUniqueWork("send_now_$itemId", androidx.work.ExistingWorkPolicy.KEEP, req)
        }

        /** 定时发送：到点真实触发(WorkManager 持久化，APP 被清理后到点仍会发送) */
        fun sendAt(context: Context, itemId: Long, whenMillis: Long) {
            val delay = (whenMillis - System.currentTimeMillis()).coerceAtLeast(0)
            val req = androidx.work.OneTimeWorkRequest.Builder(SendWorker::class.java)
                .setInputData(androidx.work.Data.Builder().putLong("itemId", itemId).putBoolean("scheduled", true).build())
                .setInitialDelay(delay, java.util.concurrent.TimeUnit.MILLISECONDS)
                .build()
            androidx.work.WorkManager.getInstance(context)
                .enqueueUniqueWork("send_$itemId", androidx.work.ExistingWorkPolicy.REPLACE, req)
        }

        /** 取消定时发送 */
        fun cancelScheduled(context: Context, itemId: Long) {
            androidx.work.WorkManager.getInstance(context).cancelUniqueWork("send_$itemId")
        }

        /** 撤销立即发送/自动重试任务：邮件改成定时后，旧的重试任务不能再把它提前发出去 */
        fun cancelNow(context: Context, itemId: Long) {
            androidx.work.WorkManager.getInstance(context).cancelUniqueWork("send_now_$itemId")
        }
    }
}
