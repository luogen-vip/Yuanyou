package com.rogan.cloudmail.mail

import android.Manifest
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.rogan.cloudmail.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 短信收件箱兜底。
 *
 * 有些机型（尤其国内 ROM）只把 SMS_RECEIVED 发给默认短信应用，或者干脆不弹通知；
 * 这时只靠广播会“短信列表里已经有了，缘由完全没反应”。开启 READ_SMS 后：
 *  - App 进程活着：ContentObserver 监听 content://sms/inbox，插入后立即读新行；
 *  - App 没运行：JobScheduler 的 ContentUriTrigger 唤醒进程读新行；
 *  - 只读开启功能之后的新行（_id > 基线），不读历史、不保存短信正文、不上传。
 */
object SmsInboxScanner {
    private const val LAST_ID = "sms_inbox_last_id"
    private const val BASELINE_DONE = "sms_inbox_baseline_done"
    private const val JOB_ID = 90211
    private val URI = Uri.parse("content://sms/inbox")
    private var observer: ContentObserver? = null

    fun enabled(ctx: Context): Boolean =
        Prefs.getBool("sms_otp_enabled", false) &&
            ctx.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    /** 用户刚开启短信通知/刚授予读短信权限：以当前收件箱为基线，旧短信不补弹 */
    fun onEnabled(ctx: Context) {
        if (!enabled(ctx)) {
            stop(ctx)
            return
        }
        Prefs.setBool(BASELINE_DONE, false)
        initBaseline(ctx)
        ensure(ctx)
    }

    fun ensure(ctx: Context) {
        if (!enabled(ctx)) {
            stop(ctx)
            return
        }
        if (!Prefs.getBool(BASELINE_DONE, false)) initBaseline(ctx)
        registerObserver(ctx)
        schedule(ctx)
    }

    fun stop(ctx: Context) {
        runCatching { observer?.let { ctx.applicationContext.contentResolver.unregisterContentObserver(it) } }
        observer = null
        runCatching {
            (ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler).cancel(JOB_ID)
        }
    }

    private fun initBaseline(ctx: Context) {
        if (ctx.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) return
        // 查询失败（权限刚授予但 provider 还没就绪）时不要把基线写成 0，否则下一次扫描会把
        // 收件箱里的历史短信全部当成新短信弹一遍。等下次 ensure/scan 再初始化。
        // query 返回 null 和抛异常一样：provider 还没就绪，绝不能把基线写成 0，
        // 否则下一次扫描会把收件箱里的历史短信全部当新短信补弹。
        val max = runCatching {
            val c = ctx.contentResolver.query(URI, arrayOf("_id"), null, null, "_id DESC")
                ?: return@runCatching null
            c.use { if (it.moveToFirst()) it.getLong(0) else 0L }
        }.getOrNull() ?: return
        Prefs.setUiString(LAST_ID, max.toString())
        Prefs.setBool(BASELINE_DONE, true)
    }

    /** 读基线之后的新短信；OtpDetector 识别到码才通知。返回本次实际读到的行数 */
    fun scanNew(ctx: Context): Int {
        if (!enabled(ctx)) return 0
        if (!Prefs.getBool(BASELINE_DONE, false)) {
            initBaseline(ctx)
            return 0
        }
        val last = Prefs.uiString(LAST_ID, "0").toLongOrNull() ?: 0L
        var max = last
        var found = 0
        runCatching {
            ctx.contentResolver.query(
                URI,
                arrayOf("_id", "address", "body", "date"),
                "_id > ?", arrayOf(last.toString()), "_id ASC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val sender = c.getString(1).orEmpty()
                    val body = c.getString(2).orEmpty()
                    val date = c.getLong(3)
                    if (id > max) max = id
                    // 与广播用同一套身份：短信时间戳（秒）+ 发件人；没有日期才退回数据库行号。
                    // 这样同一条短信两条链路只弹一次，而同码的新短信（时间戳不同）照常弹。
                    val smsId = if (date > 0L) "sms:${sender.hashCode()}:${date / 1000L}"
                    else "inbox:$id"
                    if (runCatching { SmsOtpNotifier.deliver(ctx, sender, body, smsId) }.getOrDefault(false)) found++
                }
            }
        }
        if (max > last) Prefs.setUiString(LAST_ID, max.toString())
        return found
    }

    /**
     * ContentObserver 有时在短信事务提交前就回调，第一次查询可能看不到新行；
     * 这里在 0/350/1200ms 各扫一次，看到新行后立即停止，避免“系统短信已弹、缘由偶尔没反应”。
     */
    fun scanWithRetry(ctx: Context) {
        val app = ctx.applicationContext
        for (delay in longArrayOf(0L, 350L, 1_200L)) {
            if (delay > 0) runCatching { Thread.sleep(delay) }
            val n = runCatching { scanNew(app) }.getOrDefault(0)
            if (n > 0) return
        }
    }

    private fun registerObserver(ctx: Context) {
        if (observer != null) return
        runCatching {
            val o = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean, uri: Uri?) {
                    CoroutineScope(Dispatchers.IO).launch { scanWithRetry(ctx.applicationContext) }
                }
            }
            ctx.applicationContext.contentResolver.registerContentObserver(URI, true, o)
            observer = o
        }
    }

    private fun schedule(ctx: Context) {
        runCatching {
            val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            val info = JobInfo.Builder(JOB_ID, ComponentName(ctx, SmsInboxJobService::class.java))
                .addTriggerContentUri(
                    JobInfo.TriggerContentUri(URI, JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS)
                )
                .setTriggerContentUpdateDelay(0L)
                .setTriggerContentMaxDelay(5_000L)
                .setPersisted(true)
                .build()
            js.schedule(info)
        }
    }
}

/** JobScheduler 的 ContentUriTrigger：App 不在运行时也能被短信库插入唤醒 */
class SmsInboxJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        Thread {
            try {
                SmsInboxScanner.scanWithRetry(this)
            } finally {
                jobFinished(params, false)
                // ContentUriTrigger 是一次性的，处理完重新挂上
                SmsInboxScanner.ensure(this)
            }
        }.apply { isDaemon = true }.start()
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = true
}
