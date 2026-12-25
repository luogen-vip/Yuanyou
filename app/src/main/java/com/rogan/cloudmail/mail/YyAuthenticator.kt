package com.rogan.cloudmail.mail

import android.accounts.AbstractAccountAuthenticator
import android.accounts.Account
import android.accounts.AccountAuthenticatorResponse
import android.accounts.AccountManager
import android.content.Context
import android.os.Bundle
import kotlinx.coroutines.runBlocking

/** 系统账户的鉴权器：只做「创建账户」，凭据由 App 自己的账号库管理 */
class YyAuthenticator(private val context: Context) : AbstractAccountAuthenticator(context) {

    override fun editProperties(resp: AccountAuthenticatorResponse?, accountType: String?): Bundle =
        Bundle().apply { putString(AccountManager.KEY_ACCOUNT_TYPE, accountType ?: YyAccount.TYPE) }

    override fun addAccount(
        resp: AccountAuthenticatorResponse?,
        accountType: String?,
        authTokenType: String?,
        requiredFeatures: Array<out String>?,
        options: Bundle?
    ): Bundle {
        // 账户名用 App 里的主邮箱；系统「添加账户 → 缘由」点一下就会落到这里
        val email = options?.getString("email")?.takeIf { it.contains("@") }
            ?: YyAccount.primaryEmail(context)
        val bundle = Bundle()
        if (email.isBlank() || !email.contains("@")) {
            // 还没登录邮箱：不伪造账户，明确让用户先回 App 里加邮箱
            return bundle.apply { putBoolean("yy_need_login", true) }
        }
        // 只允许给「App 里真实存在的邮箱」建系统账户：
        // 以前任何调用方传一个随意邮箱都能在系统设置里多出一个缘由账户，
        // 而且这个账户名和本机账号库毫无关系，点了同步也没反应（BUG-11）
        val known = runCatching {
            kotlinx.coroutines.runBlocking {
                com.rogan.cloudmail.data.AppDatabase.get(context).accounts().all()
                    .any { it.email.equals(email, ignoreCase = true) }
            }
        }.getOrDefault(false)
        if (!known) return bundle.apply { putBoolean("yy_need_login", true) }
        val ok = YyAccount.ensure(context, email)
        bundle.apply {
            putString(AccountManager.KEY_ACCOUNT_NAME, email)
            putString(AccountManager.KEY_ACCOUNT_TYPE, accountType ?: YyAccount.TYPE)
            putBoolean("yy_added", ok)
        }
        return bundle
    }

    override fun confirmCredentials(resp: AccountAuthenticatorResponse?, account: Account?, options: Bundle?): Bundle? = null

    override fun getAuthToken(
        resp: AccountAuthenticatorResponse?, account: Account?, authTokenType: String?, options: Bundle?
    ): Bundle = Bundle().apply {
        // 邮箱密码/授权码存在 App 自己的加密库里，系统令牌只回个占位类型
        putString(AccountManager.KEY_ACCOUNT_NAME, account?.name)
        putString(AccountManager.KEY_ACCOUNT_TYPE, account?.type)
        putString(AccountManager.KEY_AUTHTOKEN, null)
    }

    override fun getAuthTokenLabel(authTokenType: String?): String = "缘由邮箱"

    override fun updateCredentials(
        resp: AccountAuthenticatorResponse?, account: Account?, authTokenType: String?, options: Bundle?
    ): Bundle? = null

    override fun hasFeatures(
        resp: AccountAuthenticatorResponse?, account: Account?, features: Array<out String>?
    ): Bundle = Bundle().apply { putBoolean(AccountManager.KEY_BOOLEAN_RESULT, false) }
}
