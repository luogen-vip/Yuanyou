package com.rogan.cloudmail

import android.app.Application
import androidx.work.*
import com.rogan.cloudmail.mail.SyncWorker
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

class CloudMailApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // 内置浏览器(从罗根文件管家移植)的偏好/下载记录需要应用上下文
        runCatching { com.rogan.cloudmail.data.Prefs.init(this) }
        // 先把通知渠道建出来：这样系统设置里能逐项看到「新邮件/发送成功/发送失败/实时收信」，
        // 不会因为还没发过通知就显示空白或全部关闭
        runCatching { com.rogan.cloudmail.mail.AppNotify.ensureChannels(this) }
        // 崩溃留档：真机上偶发闪退时，把堆栈写进 files/crash.log（只留最近一次）。
        // 用户能在「设置 → 关于缘由」里看到，反馈问题不用再靠猜。
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                java.io.File(filesDir, "crash.log").writeText(
                    "时间: " + java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
                        .format(java.util.Date()) + "\n" +
                        "线程: " + t.name + "\n" +
                        android.util.Log.getStackTraceString(e)
                )
            }
            prev?.uncaughtException(t, e)
        }
        // 老版本升级上来的库里可能有「同一封邮件存了两条」(自己给自己发信时最常见)：
        // 启动后静默清理一次，列表立刻恢复正常，不用用户自己去删
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            // 翻译引擎的免费额度按「联系邮箱」算：首次启动时把主邮箱填进 MyMemory 的 de 参数，
            // 匿名额度只有 5000 字符/天，填了邮箱是 50000 字符/天（用户可在设置里改）
            runCatching {
                if (com.rogan.cloudmail.data.Translate.myEmail().isBlank()) {
                    val mails = com.rogan.cloudmail.data.AppDatabase.get(this@CloudMailApp).accounts().all()
                    mails.firstOrNull { it.email.contains("@") }?.let {
                        com.rogan.cloudmail.data.Translate.setCfg("tr_my_email", it.email)
                    }
                }
            }
            // 旧版本账号密码/OAuth 令牌是明文，升级后启动即就地加密；已是密文的行不会重复处理
            runCatching { com.rogan.cloudmail.data.AppDatabase.get(this@CloudMailApp).accounts().migrateCredentials() }
            // 进程在自动保存前被杀/分享目标页没打开时，写邮件页内存清单会丢；
            // 启动兜底清理 7 天以上且没有任何邮件/草稿引用的临时附件副本
            runCatching { com.rogan.cloudmail.mail.TempAttachmentCleaner.clean(this@CloudMailApp) }
            // 系统账户：第一次装好后自动在「设置 → 账户」里挂上缘由邮箱（账户名=主邮箱）；
            // 用户自己删掉后不再强行加回来（sys_acct_added 记住"已经加过"），设置页可手动再加
            if (!com.rogan.cloudmail.data.Prefs.getBool("sys_acct_added", false)) {
                runCatching { com.rogan.cloudmail.mail.YyAccount.ensure(this@CloudMailApp) }
            }
            runCatching { com.rogan.cloudmail.data.AppDatabase.get(this@CloudMailApp).messages().dedupeByMessageId() }
            // 3.9.39 修正旧版本误标广告：QQ/银行等的安全提醒带 List-Unsubscribe，
            // 同步阶段会被标成广告；启动时按主题/发件人重判一次，不改正文、不联网。
            runCatching {
                val dao = com.rogan.cloudmail.data.AppDatabase.get(this@CloudMailApp).messages()
                dao.adCandidates().forEach { c ->
                    if (com.rogan.cloudmail.data.MailClassify.riskAlert(c.subject, c.fromName, c.fromAddr) ||
                        com.rogan.cloudmail.data.MailClassify.otpLike(c.subject)
                    ) dao.clearAd(c.id)
                }
            }
            // 3.9.5 的发送回归会让条目卡死在「正在发送」：启动时把超过 10 分钟没推进的复位成「发送失败」，
            // 用户可以点进去重发，而不是只能删掉整封邮件
            runCatching {
                val now = System.currentTimeMillis()
                com.rogan.cloudmail.data.AppDatabase.get(this@CloudMailApp)
                    .messages().resetStaleSending(now - 10 * 60_000L, now)
            }
        }
        // 后台定时收信(每15分钟真实 IMAP 轮询, 触发系统通知)
        val req = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "cloudmail_sync", ExistingPeriodicWorkPolicy.KEEP, req
        )
        // 每次进程起来都确保实时收信前台服务在跑：既覆盖"开机自启"，也覆盖"被系统回收后重开 APP"
        runCatching { com.rogan.cloudmail.mail.MailPushService.startIfNeeded(this) }
        // 冷启动先把角标对上未读数（进程被系统杀掉后角标可能停在旧值）
        runCatching { com.rogan.cloudmail.mail.Badge.refresh(this) }
        // 短信验证码：进程活着用 ContentObserver，进程没起来用 JobScheduler ContentUriTrigger 兜底
        runCatching { com.rogan.cloudmail.mail.SmsInboxScanner.ensure(this) }
    }
}
