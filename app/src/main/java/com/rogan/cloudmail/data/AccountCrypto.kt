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

    /** 解不开（换机/密钥失效/数据损坏）就原样返回密文：
     *  以前返回空串，随后任何一次 update 都会把空串当新密码写回库，
     *  密文被覆盖后即使密钥恢复也再取不回来（BUG-09）。 */
    fun decrypt(stored: String): String {
        if (stored.isEmpty() || !stored.startsWith(PREFIX)) return stored
        return SecretBox.tryDecrypt(stored) ?: stored
    }

    /** 这串凭据现在是否解不开（解不开时 UI 应提示重新输入密码，而不是拿乱码去登录） */
    fun unreadable(stored: String): Boolean =
        stored.startsWith(PREFIX) && SecretBox.tryDecrypt(stored) == null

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
