package com.rogan.cloudmail.mail

import android.accounts.Account
import android.accounts.AccountManager
import android.content.ContentResolver
import android.content.Context
import android.os.Bundle

/**
 * 系统账户（设置 → 账户）：
 * 把「缘由邮箱」注册成一个真正的系统账户类型，账户名就是主邮箱地址。
 * 不是假入口：系统里能删、能看同步、点同步会真的走一次收信。
 */
object YyAccount {
    const val TYPE = "com.rogan.yuanyou.account"
    const val AUTHORITY = "com.rogan.yuanyou.sync"

    fun am(ctx: Context): AccountManager = AccountManager.get(ctx)

    fun accounts(ctx: Context): List<Account> =
        runCatching { am(ctx).getAccountsByType(TYPE).toList() }.getOrDefault(emptyList())

    fun primaryEmail(ctx: Context): String {
        val saved = runCatching { com.rogan.cloudmail.data.Prefs.uiString("tr_my_email", "") }.getOrDefault("")
        if (saved.contains("@")) return saved
        return runCatching {
            kotlinx.coroutines.runBlocking {
                com.rogan.cloudmail.data.AppDatabase.get(ctx).accounts().all()
                    .firstOrNull { it.email.contains("@") }?.email.orEmpty()
            }
        }.getOrDefault("")
    }

    /** 幂等：已存在就返回 true；邮箱换了就把旧账户换成新的，不留重复 */
    fun ensure(ctx: Context, email: String = primaryEmail(ctx)): Boolean {
        if (email.isBlank() || !email.contains("@")) return false
        val manager = am(ctx)
        val existing = accounts(ctx)
        if (existing.any { it.name.equals(email, true) }) return true
        existing.forEach { runCatching { manager.removeAccountExplicitly(it) } }
        val acc = Account(email, TYPE)
        val ok = runCatching {
            manager.addAccountExplicitly(acc, null, Bundle().apply {
                putString("email", email)
                putString("host", "缘由邮箱")
            })
        }.getOrDefault(false)
        if (ok) runCatching {
            com.rogan.cloudmail.data.Prefs.setBool("sys_acct_added", true)
            ContentResolver.setIsSyncable(acc, AUTHORITY, 1)
            ContentResolver.setSyncAutomatically(acc, AUTHORITY, true)
        }
        return ok
    }

    fun removeAll(ctx: Context): Boolean = runCatching {
        val manager = am(ctx)
        val list = accounts(ctx)
        list.forEach { runCatching { manager.removeAccountExplicitly(it) } }
        true
    }.getOrDefault(false)
}
