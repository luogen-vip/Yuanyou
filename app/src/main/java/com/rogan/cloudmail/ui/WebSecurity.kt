package com.rogan.cloudmail.ui

import android.net.Uri
import java.net.IDN
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** 一个网站到底安不安全：只按真实 TLS 握手结果下结论，验证不了就说验证不了，绝不假装安全 */
enum class SecLevel { SECURE, WARN, DANGER, UNKNOWN, LOCAL }

data class CertInfo(
    val subject: String,
    val issuer: String,
    val validFrom: Long,
    val validTo: Long,
    val serial: String,
    val sha256: String,
    val sigAlg: String,
    val pubKey: String,
    val sans: List<String>
)

data class SecResult(
    val url: String,
    val host: String,
    val level: SecLevel,
    val title: String,
    val reason: String,
    val protocol: String? = null,
    val cipher: String? = null,
    val cert: CertInfo? = null,
    val verified: Boolean = false,
    val checkedAt: Long = System.currentTimeMillis()
) {
    val hostMatch: Boolean get() = verified
}

object WebSecurity {

    private val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)

    fun fmtTime(ms: Long): String = try { dateFmt.format(Date(ms)) } catch (_: Throwable) { "?" }

    /** 只看地址就该知道的结论（http / file），不用联网 */
    fun quick(url: String?): SecResult? {
        if (url.isNullOrBlank()) return null
        val u = try { Uri.parse(url) } catch (_: Throwable) { return null }
        val scheme = u.scheme?.lowercase() ?: return null
        val host = u.host ?: ""
        return when (scheme) {
            "http" -> SecResult(
                url, host, SecLevel.DANGER, "不安全 · 未加密",
                "这是 HTTP 明文连接，传输内容可能被同一网络里的人看到或篡改，也没有证书可查。"
            )
            "file", "content" -> SecResult(
                url, "", SecLevel.LOCAL, "本地文件", "这是本机文件，不经过网络，不涉及证书。"
            )
            "about" -> SecResult(url, "", SecLevel.LOCAL, "空白页", "还没有打开网站。")
            "https" -> null
            else -> null
        }
    }

    /**
     * 真的去和这个域名做一次 TLS 握手：
     * - 第一次强制校验域名（和浏览器同标准）
     * - 失败再握手一次只为把服务器出示的证书读出来，同时判定是“证书不受信任”还是“证书和域名不匹配”
     * 全部结论都来自这次握手，不用猜。
     */
    fun probe(url: String): SecResult {
        quick(url)?.let { return it }
        val u = try { Uri.parse(url) } catch (_: Throwable) { return unknown(url, "", "地址解析失败") }
        val hostRaw = u.host ?: return unknown(url, "", "地址里没有域名")
        val host = try { IDN.toASCII(hostRaw).lowercase() } catch (_: Throwable) { hostRaw.lowercase() }
        val port = if (u.port > 0) u.port else 443

        val strict = handshake(host, port, true)
        if (strict.session != null) {
            val cert = (strict.chain?.firstOrNull() ?: strict.session.peerCertificates.firstOrNull() as? X509Certificate)
            return SecResult(
                url = url, host = host, level = SecLevel.SECURE, title = "安全",
                reason = "连接已加密，证书由受信任机构签发，且与当前域名匹配。",
                protocol = strict.session.protocol,
                cipher = strict.session.cipherSuite,
                cert = cert?.let { certInfo(it) },
                verified = true,
                checkedAt = System.currentTimeMillis()
            )
        }

        // 第二次：不校验域名，只为拿到证书和区分原因（仍然用系统信任库校验证书链）
        val loose = handshake(host, port, false)
        val cert = (loose.chain?.firstOrNull()
            ?: loose.session?.peerCertificates?.firstOrNull() as? X509Certificate
            ?: strict.chain?.firstOrNull())
        val certText = cert?.let { certInfo(it) }

        val session = loose.session
        if (session != null) {
            // 证书链本身没问题，那就是“证书不是发给这个域名的”
            val hostOk = try {
                HttpsURLConnection.getDefaultHostnameVerifier().verify(host, session)
            } catch (_: Throwable) { false }
            return SecResult(
                url = url, host = host, level = SecLevel.DANGER,
                title = "不安全 · 证书和域名不匹配",
                reason = "服务器出示的证书不是发给 $host 的（证书只对别的域名有效），继续访问可能被冒充。",
                protocol = session.protocol, cipher = session.cipherSuite,
                cert = certText, verified = false
            ).also { if (hostOk) { /* 理论到不了这里，到这说明二次握手判定异常，仍按不匹配处理 */ } }
        }

        val (why, certIssue) = reasonOf(strict.error ?: loose.error)
        // 证书本身的问题才算“不安全”；纯粹连不上/握手被打断只能算“无法验证”，不能冤枉好网站
        return SecResult(
            url = url, host = host,
            level = if (certIssue) SecLevel.DANGER else SecLevel.UNKNOWN,
            title = if (certIssue) "不安全 · 证书有问题" else "无法验证",
            reason = why,
            protocol = null, cipher = null, cert = certText, verified = false
        )
    }

    /** WebView 自己报的证书错误优先采信：它看到的就是这次真实连接 */
    fun withSslError(base: SecResult?, url: String, errorText: String): SecResult {
        val host = try { Uri.parse(url).host ?: "" } catch (_: Throwable) { "" }
        val cert = base?.cert
        return SecResult(
            url = url, host = host, level = SecLevel.DANGER,
            title = "不安全 · 证书有问题",
            reason = errorText.ifBlank { "系统判定这个网站的证书不可信。" },
            protocol = base?.protocol, cipher = base?.cipher,
            cert = cert, verified = false
        )
    }

    private data class Hs(
        val session: javax.net.ssl.SSLSession?,
        val chain: Array<X509Certificate>?,
        val error: Throwable?
    )

    private fun handshake(host: String, port: Int, verifyHost: Boolean): Hs {
        var captured: Array<X509Certificate>? = null
        var socket: SSLSocket? = null
        return try {
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(null as java.security.KeyStore?)
            val base = tmf.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
            val wrapper = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    base?.checkClientTrusted(chain, authType) ?: throw java.security.cert.CertificateException("没有系统信任库")
                }
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    if (chain != null) captured = Array(chain.size) { chain[it] }
                    base?.checkServerTrusted(chain, authType) ?: throw java.security.cert.CertificateException("没有系统信任库")
                }
                override fun getAcceptedIssuers(): Array<X509Certificate> = base?.acceptedIssuers ?: emptyArray()
            }
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(null, arrayOf(wrapper), null)
            socket = ctx.socketFactory.createSocket() as SSLSocket
            socket.connect(InetSocketAddress(host, port), 7000)
            socket.soTimeout = 7000
            val params = socket.sslParameters
            if (verifyHost) params.endpointIdentificationAlgorithm = "HTTPS"
            try { params.serverNames = listOf(SNIHostName(host)) } catch (_: Throwable) {}
            socket.sslParameters = params
            socket.startHandshake()
            val s = socket.session
            val fromSession: List<X509Certificate>? = s?.peerCertificates?.mapNotNull { it as? X509Certificate }
            val chain: Array<X509Certificate>? = captured ?: fromSession?.toTypedArray()
            Hs(s, chain, null)
        } catch (t: Throwable) {
            Hs(null, captured, t)
        } finally {
            try { socket?.close() } catch (_: Throwable) {}
        }
    }

    private fun unknown(url: String, host: String, why: String) =
        SecResult(url, host, SecLevel.UNKNOWN, "无法验证", why)

    private fun reasonOf(t: Throwable?): Pair<String, Boolean> {
        var e: Throwable? = t
        var guard = 0
        while (e != null && guard < 12) {
            when (e) {
                is CertificateExpiredException -> return "证书已过期（手机时间不对也会这样，先核对系统时间）" to true
                is CertificateNotYetValidException -> return "证书还没生效（手机时间不对也会这样，先核对系统时间）" to true
                is SocketTimeoutException -> return "连接超时，没能完成证书验证" to false
                is UnknownHostException -> return "域名解析失败，没能连接" to false
                is java.net.ConnectException -> return "连不上这个网站，没能完成证书验证" to false
            }
            val m = e.message.orEmpty().lowercase()
            if (m.contains("trust anchor") || m.contains("untrusted") || m.contains("chain validation")) {
                return "证书不是受信任机构签发的（或服务器漏发中间证书），系统不认" to true
            }
            if (m.contains("hostname") || m.contains("no subject alternative") || m.contains("no name matching")) {
                return "证书和当前域名不匹配" to true
            }
            e = e.cause
            guard++
        }
        val msg = t?.message?.take(120)?.ifBlank { null }
        return (msg ?: "没能完成证书验证（连接被中断或对端不支持标准 TLS）") to false
    }

    private fun certInfo(x: X509Certificate): CertInfo {
        val now = System.currentTimeMillis()
        val sha = try {
            MessageDigest.getInstance("SHA-256").digest(x.encoded)
                .joinToString(":") { String.format("%02X", it) }
        } catch (_: Throwable) { "" }
        val sans = try {
            x.subjectAlternativeNames?.mapNotNull { entry ->
                when ((entry.getOrNull(0) as? Int) ?: return@mapNotNull null) {
                    2 -> "DNS:" + (entry.getOrNull(1) ?: "")
                    7 -> "IP:" + (entry.getOrNull(1) ?: "")
                    1 -> "邮箱:" + (entry.getOrNull(1) ?: "")
                    6 -> "URI:" + (entry.getOrNull(1) ?: "")
                    else -> null
                }
            } ?: emptyList()
        } catch (_: Throwable) { emptyList() }
        val pub = try {
            val alg = x.publicKey?.algorithm ?: "?"
            if (x.publicKey is java.security.interfaces.RSAPublicKey) {
                alg + " " + (x.publicKey as java.security.interfaces.RSAPublicKey).modulus.bitLength() + " 位"
            } else if (x.publicKey is java.security.interfaces.ECPublicKey) {
                alg + " " + (x.publicKey as java.security.interfaces.ECPublicKey).params.order.bitLength() + " 位"
            } else alg
        } catch (_: Throwable) { "?" }
        val serial = try { x.serialNumber.toString(16).uppercase() } catch (_: Throwable) { "?" }
        return CertInfo(
            subject = x.subjectX500Principal.name,
            issuer = x.issuerX500Principal.name,
            validFrom = x.notBefore?.time ?: 0L,
            validTo = x.notAfter?.time ?: 0L,
            serial = serial,
            sha256 = sha,
            sigAlg = x.sigAlgName ?: "?",
            pubKey = pub,
            sans = sans
        )
    }

    /** 证书是否已经过期（只用来在界面标红，不影响上面的验证结论） */
    fun expired(c: CertInfo): Boolean = System.currentTimeMillis() > c.validTo || System.currentTimeMillis() < c.validFrom
}
