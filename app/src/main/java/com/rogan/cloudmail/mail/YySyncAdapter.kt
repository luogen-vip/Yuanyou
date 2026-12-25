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
                // 以前完全忽略传进来的 account，任何账户（哪怕是别的邮箱/伪造账户）触发同步
                // 都会把所有邮箱全拉一遍：耗流量、被服务商限流，系统设置里那个账户也看不出同步了什么（BUG-24）。
                // 现在只同步这一个账户；账户不在本机账号库里就直接报错，不偷偷全量同步。
                val name = account?.name.orEmpty()
                val acc = db.accounts().all().firstOrNull { it.email.equals(name, ignoreCase = true) }
                if (acc == null) {
                    syncResult?.stats?.numAuthExceptions = (syncResult?.stats?.numAuthExceptions ?: 0L) + 1
                } else {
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
