package com.rogan.cloudmail.mail

import android.accounts.Account
import android.content.AbstractThreadedSyncAdapter
import android.content.ContentProviderClient
import android.content.Context
import android.content.SyncResult
import android.os.Bundle
import com.rogan.cloudmail.data.AppDatabase

/** 真正执行同步：把每个邮箱账号拉一次新邮件（和 App 内「刷新」同一条链路） */
class YySyncAdapter(context: Context) : AbstractThreadedSyncAdapter(context.applicationContext, true) {
    private val ctx: Context = context.applicationContext

    override fun onPerformSync(
        account: Account?,
        extras: Bundle?,
        authority: String?,
        provider: ContentProviderClient?,
        syncResult: SyncResult?
    ) {
        runCatching {
            kotlinx.coroutines.runBlocking {
                val db = AppDatabase.get(ctx)
                db.accounts().all().forEach { acc ->
                    runCatching {
                        val fresh = MailService.syncAccount(ctx, acc, db)
                        if (fresh.isNotEmpty()) MailService.pushVersion++
                    }.onFailure {
                        syncResult?.stats?.numParseExceptions = (syncResult?.stats?.numParseExceptions ?: 0L) + 1
                    }
                }
            }
        }.onFailure { syncResult?.stats?.numIoExceptions = (syncResult?.stats?.numIoExceptions ?: 0L) + 1 }
        runCatching { com.rogan.cloudmail.widget.PriorityWidgetStore.publish(ctx) }
    }
}
