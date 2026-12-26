package com.rogan.cloudmail.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 用 Android Keystore 里的 AES-GCM 密钥保护远程存储密码。
 * 密钥由系统托管，不会以明文落在 SharedPreferences；换机/清应用数据后旧记录需要重新输密码。
 */
object SecretBox {
    private const val ALIAS = "lgfm_remote_credentials"
    // 新密文统一带 enc: 前缀；历史数据是 v1:…，解码时两种都认（BUG-02）
    private const val PREFIX = "enc:v1:"
    private const val LEGACY_PREFIX = "v1:"
    private const val TAG_BITS = 128

    // 两个线程同时首次取密钥会各自生成一把，后写的那把把先写的顶掉，先加密的数据就再也解不开。
    // 加锁保证整个进程里只生成一次（BUG-09）。
    @Synchronized
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val old = ks.getEntry(ALIAS, null)
        if (old is KeyStore.SecretKeyEntry) return old.secretKey
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String = try {
        if (plain.isEmpty()) "" else {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val iv = cipher.iv
            PREFIX + Base64.encodeToString(iv + cipher.doFinal(plain.toByteArray()), Base64.NO_WRAP)
        }
    } catch (_: Throwable) {
        // Keystore 异常时宁可让用户重输，也不把密码回退成明文
        ""
    }

    /** 解密失败返回 null：调用方必须保留原密文，绝不能拿空串回写覆盖（BUG-09） */
    fun tryDecrypt(stored: String): String? = try {
        if (stored.isEmpty()) "" else if (!stored.startsWith(PREFIX) && !stored.startsWith(LEGACY_PREFIX)) stored else {
            val body = stored.removePrefix(PREFIX).removePrefix(LEGACY_PREFIX)
            val raw = Base64.decode(body, Base64.NO_WRAP)
            if (raw.size < 13) null else {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, raw.copyOfRange(0, 12)))
                String(cipher.doFinal(raw.copyOfRange(12, raw.size)))
            }
        }
    } catch (_: Throwable) { null }

    /** 解不开时原样返回密文：登录会明确失败，但下次写库还是这把密文，不会被空串覆盖 */
    fun decrypt(stored: String): String = tryDecrypt(stored) ?: stored
}
