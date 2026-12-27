package com.rogan.cloudmail.mail

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.rogan.cloudmail.MainActivity
import com.rogan.cloudmail.R

/**
 * 统一通知管理：
 *  - 收到新邮件：提示音 + 横幅(高优先级)
 *  - 发送成功：提示音
 *  - 发送失败：与成功不同的提示音(警示音)，让用户一听就能区分
 */
object AppNotify {

    const val CH_MAIL = "mail"            // 新邮件(默认提示音)
    const val CH_MAIL_BELL = "mail_bell"  // 新邮件(清脆铃声)
    const val CH_MAIL_ALARM = "mail_alarm"// 新邮件(警报音)
    const val CH_MAIL_SILENT = "mail_silent" // 新邮件(静音/免打扰)
    const val CH_SEND_OK = "send_ok_v2"   // 发送成功(横幅，旧 send_ok 为 DEFAULT，升级后不再复用)
    const val CH_SEND_FAIL = "send_fail"  // 发送失败
    const val CH_SENDING = "sending_v2"   // 发送中(可见，旧 sending 为 LOW 不够明显)
    const val CH_PUSH = "push"            // 实时收信前台服务(静默常驻)
    const val CH_SMS = "sms_otp"           // 短信验证码(与邮件分开，避免用户误解)

    private val smsSeq = java.util.concurrent.atomic.AtomicInteger(2_000_000)

    // Android/部分 ROM 对同一应用短时间内的连续横幅有限流：第二封只响铃不弹。
    // 这里把“会提醒的通知”按 1.2 秒串起来，第一封立即弹，后面的排队弹，保证每封都能看到横幅。
    private val alertLock = Any()
    private var nextAlertAt = 0L
    // 同一封邮件的通知可能先弹“标题版”，正文回来再原地补验证码；
    // 头像异步回来时必须是“最新一版”才允许覆盖，否则会把验证码盖回旧标题。
    private val mailSeq = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    /** 新邮件横幅排队：第一封立即，后面每封间隔 1.2 秒，避免系统把第二封横幅吞掉只响铃。
     *  注意：等槽位要在拉正文之前，否则正文快的邮件会先更新、后弹旧内容，顺序会乱。 */
    suspend fun awaitAlertSlot() {
        val wait = reserveAlertSlot()
        if (wait > 0L) kotlinx.coroutines.delay(wait)
    }

    /** 同步版本的横幅排队：SendWorker 的“发送成功/失败”是普通函数，不能 suspend；
     *  它只会在后台 Worker 线程调用，不会卡主线程。 */
    fun awaitAlertSlotBlocking() {
        val wait = reserveAlertSlot()
        if (wait > 0L) SystemClock.sleep(wait)
    }

    private fun reserveAlertSlot(): Long = synchronized(alertLock) {
        val now = SystemClock.elapsedRealtime()
        val at = if (nextAlertAt > now) nextAlertAt else now
        nextAlertAt = at + 1200L
        at - now
    }

    private fun soundUri(uri: Uri?): AudioAttributes? = uri?.let {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
    }

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val default = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val alarm = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)

        nm.createNotificationChannel(NotificationChannel(CH_MAIL, "新邮件", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "收到新邮件时立即提醒，带提示音与横幅"
            // 渠道级也按私密处理：系统「锁屏隐藏敏感内容」关闭时，渠道默认仍可能全显
            lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
            setSound(default, soundUri(default))
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 300, 200, 300)
        })
        nm.createNotificationChannel(NotificationChannel(CH_MAIL_BELL, "新邮件 · 清脆铃声", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "新邮件使用铃声提示"
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE), soundUri(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)))
            enableVibration(true)
        })
        nm.createNotificationChannel(NotificationChannel(CH_MAIL_ALARM, "新邮件 · 警报音", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "新邮件使用警报音提示"
            setSound(alarm, soundUri(alarm))
            enableVibration(true)
        })
        nm.createNotificationChannel(NotificationChannel(CH_MAIL_SILENT, "新邮件 · 静音", NotificationManager.IMPORTANCE_LOW).apply {
            description = "新邮件静默到达，不响铃、不振动（免打扰时段自动使用）"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(true)
        })
        // 旧渠道 send_ok 是 IMPORTANCE_DEFAULT：有声音但不会弹横幅，用户会以为“通知没生效”。
        // Android 不允许应用升级已有渠道的重要性，只能换新渠道；旧渠道删掉，避免设置里出现两个“发送成功”。
        runCatching { nm.deleteNotificationChannel("send_ok") }
        nm.createNotificationChannel(NotificationChannel(CH_SEND_OK, "发送成功", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "邮件发送成功时立即横幅提示"
            setSound(default, soundUri(default))
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 200, 120, 200)
        })
        nm.createNotificationChannel(NotificationChannel(CH_SEND_FAIL, "发送失败", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "邮件发送失败时用警示音提醒"
            setSound(alarm, soundUri(alarm))
            enableVibration(true)
        })
        // 旧 sending 是 LOW：只在通知栏最底部，用户点了发送却看不到。
        // Android 不能升级已建渠道，换 sending_v2 高优先级、无声音、不振动；仍然只占一条。
        runCatching { nm.deleteNotificationChannel("sending") }
        nm.createNotificationChannel(NotificationChannel(CH_SENDING, "发送中", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "邮件正在发送，显示进度，不响铃"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_PUSH, "实时收信", NotificationManager.IMPORTANCE_MIN).apply {
            description = "保持与邮箱服务器的长连接，新邮件即时到达"
            setSound(null, null)
            setShowBadge(false)
            enableVibration(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_SMS, "短信验证码", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "收到含验证码/授权码的短信时提醒，可直接复制验证码，不显示短信全文"
            setSound(default, soundUri(default))
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 250, 150, 250)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
            setShowBadge(true)
        })
        nm.createNotificationChannel(NotificationChannel("cloudmail_festival", "节日彩蛋", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "节日当天的彩蛋提醒"
        })
    }

    /** 设置页试听：点哪个就立刻响哪个，不等真来一封邮件；警报音最多响 3.5 秒后强制停 */
    fun previewSound(ctx: Context, key: String) {
        if (key == "silent") return
        val uri = when (key) {
            "bell" -> RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            "alarm" -> RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            else -> RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        } ?: return
        val r = runCatching { RingtoneManager.getRingtone(ctx, uri) }.getOrNull() ?: return
        runCatching {
            r.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            r.play()
        }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            runCatching { if (r.isPlaying) r.stop() }
        }, 3500)
    }

    /** 实时收信常驻通知：低优先级、无声音、不打扰，只为把进程保活 */
    fun pushService(ctx: Context, text: String, unread: Int = 0): android.app.Notification {
        ensureChannels(ctx)
        // 状态栏常驻卡片直接给两个动作：写信 / 收件箱，不用先点进 APP 再找
        val compose = Intent(ctx, MainActivity::class.java).apply {
            action = Shortcuts.ACTION_COMPOSE
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val composePi = PendingIntent.getActivity(
            ctx, 9602, compose,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(ctx, CH_PUSH)
            .setSmallIcon(R.drawable.ic_stat_brand)
            .setLargeIcon(AvatarLoader.appIcon(ctx))
            .setContentTitle("缘由 · 实时收信")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openApp(ctx))
            .setNumber(unread)
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
            .addAction(0, "写信", composePi)
            .addAction(0, "收件箱", openApp(ctx, folder = "all"))
            .build()
    }

    /**
     * 点通知要跳到哪：
     *  - 新邮件 → 直接进那封邮件的正文(openMessageId)
     *  - 发送成功 → 已发送列表；发送中/草稿 → 草稿/待发送
     *  - 常驻通知 → 首页
     * 之前只带了 openMessageId，但主页那个 LaunchedEffect 只在首次进入时跑一次，
     * APP 已经在前台时再点通知就“只打开列表”，现在改由导航根节点监听状态变化。
     */
    private fun openApp(ctx: Context, msgId: Long = -1, folder: String? = null): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (msgId > 0) putExtra("openMessageId", msgId)
            if (!folder.isNullOrBlank()) putExtra("openFolder", folder)
        }
        // requestCode 分命名空间：邮件 / 文件夹 / 首页各占一段。
        // 以前直接用 msgId 和 folder.hashCode()，两者数值会撞（撞了以后点“某封邮件”
        // 实际会打开另一封，或点“文件夹”打开某封邮件），FLAG_UPDATE_CURRENT 还会悄悄改掉旧的
        val code = when {
            msgId > 0 -> 1_100_000 + (msgId % 500_000L).toInt()
            folder != null -> 1_700_000 + (folder.hashCode() and 0xffff)
            else -> 1_960_100
        }
        return PendingIntent.getActivity(ctx, code, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** 新邮件通知号：必须和 newMail 用同一公式，否则通知按钮永远撤不掉自己的通知 */
    fun mailNotificationId(msgId: Long): Int =
        1_000_000 + ((if (msgId > 0) msgId else System.currentTimeMillis()) % 500_000L).toInt()

    fun cancelMail(ctx: Context, msgId: Long) {
        if (msgId <= 0) return
        val nid = mailNotificationId(msgId)
        mailSeq.remove(nid)
        runCatching {
            (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .cancel(nid)
        }
    }

    /**
     * 短信验证码通知：与邮件通知彻底分开。
     *  - 不显示短信全文，只显示「短信验证码/授权码」、发件号码和识别出的码
     *  - 锁屏默认隐藏具体内容(公开版本不含号码/验证码)，解锁后才看得到
     *  - 只有用户点「复制验证码」才写入剪贴板；通知本身不自动复制
     */
    fun newSms(
        ctx: Context,
        sender: String,
        code: String,
        title: String = "短信验证码",
        preferredName: String? = null
    ): Boolean {
        return runCatching {
            ensureChannels(ctx)
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val who = sender.ifBlank { "未知号码" }
            // 有通讯录权限时，标题优先显示联系人姓名；没有就显示号码
            val person = SmsAvatar.resolve(ctx, who)
            // 联系人姓名优先；短信签名（【豆包】/【中国银行】）其次；最后才显示号码
            val shown = person?.name ?: preferredName?.takeIf { it.isNotBlank() } ?: who
            // 没有联系人照片但有品牌签名时，用品牌首字生成头像，而不是默认号码尾号
            val icon = when {
                person?.name != null -> person.avatar
                !preferredName.isNullOrBlank() -> SmsAvatar.letterAvatar(preferredName, who)
                else -> person?.avatar ?: AvatarLoader.appIcon(ctx)
            }
            val nid = 2_000_000 + (smsSeq.incrementAndGet() % 20_000)
            val copy = Intent(ctx, OtpCopyReceiver::class.java).apply {
                putExtra("code", code)
                // 短信没有本地邮件行 id，传 -1：只复制，不碰邮件已读状态
                putExtra("msgId", -1L)
                putExtra("notifyId", nid)
            }
            val cpi = PendingIntent.getBroadcast(
                ctx, nid, copy,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            // 点通知正文：优先打开系统短信应用看这条短信；没有短信应用就回落到缘由首页。
            // 通知本身仍然只显示「短信验证码」，不会写成邮件。
            val smsView = Intent(Intent.ACTION_VIEW, Uri.parse("sms:" + Uri.encode(who))).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val open = if (runCatching { smsView.resolveActivity(ctx.packageManager) != null }.getOrDefault(false)) {
                PendingIntent.getActivity(
                    ctx, nid + 7, smsView,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            } else openApp(ctx)
            val full = NotificationCompat.Builder(ctx, CH_SMS)
                .setSmallIcon(R.drawable.ic_stat_brand)
                .setLargeIcon(icon)
                .setContentTitle("$title · $shown")
                .setContentText("验证码：$code")
                .setStyle(NotificationCompat.BigTextStyle().bigText("来自 $shown 的$title\n验证码：$code"))
                .setSubText("短信验证码 · 点右侧按钮复制")
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setLocalOnly(true)
                .setAutoCancel(true)
                .setOnlyAlertOnce(false)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(open)
                .addAction(0, "复制验证码", cpi)
                .setGroup("sms_otp")
            val public = NotificationCompat.Builder(ctx, CH_SMS)
                .setSmallIcon(R.drawable.ic_stat_brand)
                .setContentTitle("新短信验证码")
                .setContentText("解锁后查看并复制")
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setLocalOnly(true)
                .setAutoCancel(true)
                .setContentIntent(open)
                .setGroup("sms_otp")
            full.setPublicVersion(public.build())
            nm.notify(nid, full.build())
            true
        }.getOrDefault(false)
    }

    /** 新邮件通知：点击跳转对应邮件 */
    fun newMail(
        ctx: Context, msgId: Long, title: String, text: String,
        deletePi: PendingIntent? = null, ad: Boolean = false, fromAddr: String? = null,
        unread: Int = 0, otpCode: String? = null, update: Boolean = false
    ): Boolean {
        return runCatching {
            ensureChannels(ctx)
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            // 新邮件通知编号必须避开固定通知：9100(实时收信)、9200(发送)、9210(测试)、8800+(节日)。
            // 直接拿邮件行 id 当编号，累计/导入到 9100 后就会把常驻通知顶掉；这里统一映射到 100 万以上。
            val base = if (msgId > 0) msgId else System.currentTimeMillis()
            val nid = mailNotificationId(base)
            val mySeq = (mailSeq[nid] ?: 0L) + 1L
            mailSeq[nid] = mySeq

            // 通知必须"立刻弹"：头像走内存缓存，命中(列表里已经解过)就是零延迟；
            // 没命中先挂缘由图标弹出去，图在后台取回来再原地补一次。
            fun post(icon: Bitmap?, onlyAlertOnce: Boolean): Boolean = runCatching {
                val dnd = NotifyDnd.isActive()
                val soundMode = com.rogan.cloudmail.data.Prefs.uiString("mail_sound", "default")
                val channel = when {
                    dnd -> CH_MAIL_SILENT
                    soundMode == "bell" -> CH_MAIL_BELL
                    soundMode == "alarm" -> CH_MAIL_ALARM
                    soundMode == "silent" -> CH_MAIL_SILENT
                    else -> CH_MAIL
                }
                val b = NotificationCompat.Builder(ctx, channel)
                    .setSmallIcon(R.drawable.ic_stat_brand)
                    // 右侧大图：是谁发来的，一眼可见（个人头像 / 机构 logo 都会尽量取）
                    .setLargeIcon(icon ?: AvatarLoader.appIcon(ctx))
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    .setAutoCancel(true)
                    .setContentIntent(openApp(ctx, msgId))
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setCategory(NotificationCompat.CATEGORY_EMAIL)
                    .setNumber(unread)
                    .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
                if (dnd) b.setSilent(true)
                if (onlyAlertOnce) b.setOnlyAlertOnce(true)
                // 只有识别出验证码的邮件才挂「复制验证码」：普通邮件/新闻订阅不会出现这个按钮
                if (!otpCode.isNullOrBlank()) {
                    val copy = Intent(ctx, OtpCopyReceiver::class.java).apply {
                        putExtra("code", otpCode)
                        putExtra("msgId", msgId)
                    }
                    val cpi = PendingIntent.getBroadcast(
                        ctx, msgId.hashCode(), copy,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    b.addAction(0, "复制验证码", cpi)
                    b.setSubText("验证码：$otpCode")
                }
                deletePi?.let { b.addAction(0, "删除", it) }
                if (ad) b.setSubText("广告邮件")
                run {
                    // 无论应用锁开没开都设 PRIVATE：邮件里常有验证码，锁屏/下拉预览不该露出
                    // 发件人、主题、验证码。以前只在应用锁开启时才隐藏，多数用户锁屏直接看全（BUG-15）
                    // 以前没有 publicVersion，系统"锁屏隐藏敏感内容"对所有渠道生效，
                    // 用户以为锁了，验证码其实还摆在锁屏上（BUG-10）
                    b.setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    b.setPublicVersion(
                        NotificationCompat.Builder(ctx, channel)
                            .setSmallIcon(R.drawable.ic_stat_brand)
                            .setContentTitle("缘由邮箱")
                            .setContentText(if (unread > 0) "有 $unread 封未读邮件，解锁后查看" else "收到新邮件，解锁后查看")
                            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                            .build()
                    )
                }
                nm.notify(nid, b.build())
                true
            }.getOrDefault(false)

            // update=true 表示“正文补回来了，原地补验证码/优先级”，不能第二次响铃/弹横幅。
            // 但如果第一次提交其实失败了（系统瞬时拒绝/渠道异常），活动列表里没有这条通知，
            // 这里必须按“新通知”补发一次，不能直接当成功返回——否则整封邮件静默丢失。
            val cached = AvatarLoader.peek(fromAddr)
            if (update && nm.activeNotifications.none { it.id == nid }) {
                return@runCatching post(cached, false)
            }
            val ok = post(cached, update)
            if (!ok && !update) {
                // 系统偶发拒收（如短时间内通知过多被限流、渠道瞬时异常）时不能整封邮件彻底静默：
                // 2.5 秒后确认活动通知里仍没有这一条就补发一次（只补一次，避免被系统反复拒收时空转）
                Thread {
                    runCatching {
                        Thread.sleep(2_500)
                        if (nm.activeNotifications.none { it.id == nid }) post(cached, false)
                    }
                }.start()
            }
            if (cached == null && !update) {
                AvatarLoader.warm(ctx, fromAddr) { bmp ->
                    // 用户已经把这条通知划掉了就别再弹回来
                    val alive = runCatching {
                        nm.activeNotifications.any { it.id == nid }
                    }.getOrDefault(false)
                    if (alive && mailSeq[nid] == mySeq) post(bmp, true)
                }
            }
            if (mailSeq.size > 512) mailSeq.clear()
            ok
        }.getOrDefault(false)
    }

    /** 发送中(常驻，随后被成功/失败通知替换) */
    fun sending(ctx: Context, subject: String, toAddr: String? = null, kind: String = "") {
        runCatching {
            ensureChannels(ctx)
            val to = toAddr?.split(",")?.firstOrNull()?.trim().orEmpty()
            // 回复 / 转发 / 新写三种来源分开说，用户扫一眼就知道这次是在干什么
            val doing = when (kind) {
                "reply" -> "正在回复"
                "forward" -> "正在转发给"
                else -> "正在发送给"
            }
            val b = NotificationCompat.Builder(ctx, CH_SENDING)
                .setSmallIcon(R.drawable.ic_stat_brand)
                .setLargeIcon(AvatarLoader.of(ctx, to) ?: AvatarLoader.appIcon(ctx))
                .setContentTitle(if (to.isBlank()) "正在发送…" else "$doing $to")
                .setContentText("《${subject.blank()}》" + when (kind) {
                    "reply" -> "正在回复中"
                    "forward" -> "正在转发中"
                    else -> "正在投递"
                })
                .setOngoing(true)
                .setProgress(0, 0, true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(openApp(ctx, folder = "outbox"))
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(9200, b.build())
        }
    }

    /** 撤回中(常驻)：撤回要连服务器、翻已发送、再发撤回通知，几秒钟没反馈用户会以为没反应 */
    fun recalling(ctx: Context, subject: String, toAddr: String? = null) {
        runCatching {
            ensureChannels(ctx)
            val to = toAddr?.split(",")?.firstOrNull()?.trim().orEmpty()
            val b = NotificationCompat.Builder(ctx, CH_SENDING)
                .setSmallIcon(R.drawable.ic_stat_brand)
                .setLargeIcon(AvatarLoader.of(ctx, to) ?: AvatarLoader.appIcon(ctx))
                .setContentTitle(if (to.isBlank()) "正在撤回…" else "正在撤回发给 $to 的邮件")
                .setContentText("《${subject.blank()}》正在从服务器已发送中删除并通知对方")
                .setOngoing(true)
                .setProgress(0, 0, true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(openApp(ctx, folder = "sent"))
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(9201, b.build())
        }
    }

    /** 撤回结果：成功/未完全成功都用横幅，和发送结果同一套排队，不会被 ROM 吞掉 */
    fun recallDone(ctx: Context, subject: String, ok: Boolean, note: String, toAddr: String? = null) {
        val to = toAddr?.split(",")?.firstOrNull()?.trim().orEmpty()
        replace(
            ctx, if (ok) CH_SEND_OK else CH_SEND_FAIL,
            if (ok) "撤回成功" else "撤回未完全成功",
            "《${subject.blank()}》" + (if (to.isBlank()) "" else "（发给 $to）") + "：" + note,
            silent = false, peer = to, folder = "sent"
        )
    }

    private fun replace(
        ctx: Context, ch: String, title: String, text: String, silent: Boolean,
        peer: String? = null, folder: String? = null
    ) {
        // 发送结果也是带声横幅；以前直接发，和紧随其后的“新邮件”背靠背，
        // 第二条必被 ROM 吞掉横幅。这里和邮件提醒共用同一个 1.2 秒排队器。
        awaitAlertSlotBlocking()
        runCatching {
            ensureChannels(ctx)
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(9200) // 撤掉"发送中"
            nm.cancel(9201) // 撤掉"正在撤回"
            val b = NotificationCompat.Builder(ctx, ch)
                .setSmallIcon(R.drawable.ic_stat_brand)
                .setLargeIcon(AvatarLoader.of(ctx, peer) ?: AvatarLoader.appIcon(ctx))
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(openApp(ctx, folder = folder))
            if (silent) b.setSilent(true)
            nm.notify(9300, b.build())
        }
    }

    fun sendOk(ctx: Context, subject: String, toAddr: String? = null, kind: String = "") {
        val to = toAddr?.split(",")?.firstOrNull()?.trim().orEmpty()
        val title = when (kind) {
            "reply" -> "回复成功"
            "forward" -> "转发成功"
            else -> "邮件发送成功"
        }
        val text = when (kind) {
            "reply" -> "《${subject.blank()}》已回复给${if (to.isBlank()) "对方" else " $to"}"
            "forward" -> "《${subject.blank()}》已转发给${if (to.isBlank()) "对方" else " $to"}"
            else -> "《${subject.blank()}》已成功送达${if (to.isBlank()) "对方服务器" else " $to"}"
        }
        replace(ctx, CH_SEND_OK, title, text, silent = false, peer = to, folder = "sent")
    }

    /** 部分收件人未送达：区别于「完全失败」，避免用户以为没发出去又重发一遍 */
    fun sendPartial(ctx: Context, subject: String, note: String, toAddr: String? = null, kind: String = "") {
        val to = toAddr?.split(",")?.firstOrNull()?.trim().orEmpty()
        val title = when (kind) {
            "reply" -> "回复部分收件人未送达"
            "forward" -> "转发部分收件人未送达"
            else -> "邮件部分收件人未送达"
        }
        replace(ctx, CH_SEND_FAIL, title, "《${subject.blank()}》" +
            (if (to.isBlank()) "" else "（发给 $to）") + "：$note", silent = false, peer = to,
            folder = "outbox")
    }

    fun sendFail(ctx: Context, subject: String, reason: String, toAddr: String? = null, kind: String = "") {
        val to = toAddr?.split(",")?.firstOrNull()?.trim().orEmpty()
        val title = when (kind) {
            "reply" -> "回复失败"
            "forward" -> "转发失败"
            else -> "邮件发送失败"
        }
        replace(ctx, CH_SEND_FAIL, title, "《${subject.blank()}》" +
            (if (to.isBlank()) "" else "（发给 $to）") + "：$reason", silent = false, peer = to,
            folder = "outbox")
    }

    private fun String?.blank() = this?.takeIf { it.isNotBlank() } ?: "(无主题)"

    fun cancelSending(ctx: Context) {
        runCatching {
            (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(9200)
        }
    }
}
