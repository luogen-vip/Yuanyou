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
    // 前缀必须足够“不像用户会打出来的密码”：以前只有 v1:，用户真以 v1: 开头设的密码
    // 会被当成密文（不加密落库、还被误判为损坏）（BUG-38）。旧数据仍按 v1: 兼容读取。
    private const val PREFIX = "enc:v1:"
    private const val LEGACY_PREFIX = "v1:"

    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return plain
        // 带密文前缀的一律不再加密：能解开就是密文；解不开（换机/密钥失效）也必须原样保留，
        // 否则会被再包一层，业务层只剥一层就拿到内层密文，账号彻底登不上（BUG-02）
        if (looksEncrypted(plain)) return plain
        val sealed = SecretBox.encrypt(plain)
        // SecretBox 失败会返回空串；此时退回明文，保证登录/发信不被加密故障拖死
        return sealed.ifBlank { plain }
    }

    /** 解不开（换机/密钥失效/数据损坏）就原样返回密文：
     *  以前返回空串，随后任何一次 update 都会把空串当新密码写回库，
     *  密文被覆盖后即使密钥恢复也再取不回来（BUG-09）。 */
    fun decrypt(stored: String): String {
        if (stored.isEmpty() || !looksEncrypted(stored)) return stored
        return SecretBox.tryDecrypt(stored) ?: stored
    }

    /** 这串凭据现在是否解不开（解不开时 UI 应提示重新输入密码，而不是拿乱码去登录） */
    fun unreadable(stored: String): Boolean =
        looksEncrypted(stored) && SecretBox.tryDecrypt(stored) == null

    /** 必须「像密文」且真能解开才算已加密：SecretBox 对明文原样返回，以前任何明文都算已加密，
     *  启动时的明文凭据迁移永远不会触发（BUG-02） */
    fun isEncrypted(v: String): Boolean = looksEncrypted(v) && SecretBox.tryDecrypt(v) != null

    private fun looksEncrypted(v: String) = v.startsWith(PREFIX) || v.startsWith(LEGACY_PREFIX)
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
