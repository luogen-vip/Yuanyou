package com.rogan.cloudmail.data

/**
 * 账号凭据的落库保护。
 *
 * 以前 password/oauthToken/oauthRefresh 在 Room 里是明文；现在统一在 DAO 入口加密、
 * 出口解密。SecretBox 已有 Android Keystore AES-GCM，这里只补一层“失败也不阻断登录”的兜底：
 *  - 加密失败时保留原文写库，至少不把用户挡在登录外面；
 *  - 读到没有 v1: 前缀的旧明文照常返回，下次写库自动变成密文；
 *  - 已经是 v1: 的绝不重复加密，避免 update 读出来再写回去时套娃。
 */
object AccountCrypto {
    private const val PREFIX = "v1:"

    fun encrypt(plain: String): String {
        if (plain.isEmpty() || plain.startsWith(PREFIX)) return plain
        val sealed = SecretBox.encrypt(plain)
        // SecretBox 失败会返回空串；此时退回明文，保证登录/发信不被加密故障拖死
        return sealed.ifBlank { plain }
    }

    fun decrypt(stored: String): String {
        if (stored.isEmpty() || !stored.startsWith(PREFIX)) return stored
        return SecretBox.decrypt(stored)
    }

    fun isEncrypted(v: String): Boolean = v.startsWith(PREFIX)
}

/** 数据库里是密文，业务层拿到的是明文 */
fun Account.openCredentials(): Account = copy(
    password = AccountCrypto.decrypt(password),
    oauthToken = AccountCrypto.decrypt(oauthToken),
    oauthRefresh = AccountCrypto.decrypt(oauthRefresh)
)

/** 写库前封口；已经是密文的字段原样保留 */
fun Account.sealCredentials(): Account = copy(
    password = AccountCrypto.encrypt(password),
    oauthToken = AccountCrypto.encrypt(oauthToken),
    oauthRefresh = AccountCrypto.encrypt(oauthRefresh)
)
