package com.dsh.core.protocol

import com.dsh.core.model.Tr
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * SHA-256 отпечаток сертификата (DER) или открытого ключа (SPKI) удалённого Host.
 * Принимаются форматы: `SHA256:<hex|base64>`, `sha256/<base64>`, hex с двоеточиями/пробелами.
 */
class TlsFingerprint private constructor(private val digest: ByteArray) {

    fun matches(certificate: X509Certificate): Boolean {
        val sha = MessageDigest.getInstance("SHA-256")
        val certDigest = sha.digest(certificate.encoded)
        val spkiDigest = sha.digest(certificate.publicKey.encoded)
        return MessageDigest.isEqual(certDigest, digest) || MessageDigest.isEqual(spkiDigest, digest)
    }

    fun canonicalHex(): String = "SHA256:" + digest.joinToString("") { "%02x".format(it) }

    override fun equals(other: Any?): Boolean =
        other is TlsFingerprint && MessageDigest.isEqual(digest, other.digest)

    override fun hashCode(): Int = digest.contentHashCode()

    companion object {
        private val HEX = Regex("^[0-9a-fA-F]{64}$")

        /** Разобрать отпечаток; пустая строка -> `null`, некорректный формат -> [IllegalArgumentException]. */
        fun parse(raw: String?): TlsFingerprint? {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return null
            val body = text
                .removePrefix("SHA256:").removePrefix("sha256:")
                .removePrefix("SHA256/").removePrefix("sha256/")
                .trim()
            val hex = body.replace(":", "").replace(" ", "")
            if (HEX.matches(hex)) {
                return TlsFingerprint(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
            }
            val decoded = runCatching { java.util.Base64.getDecoder().decode(body) }.getOrNull()
                ?: runCatching { java.util.Base64.getUrlDecoder().decode(body) }.getOrNull()
            require(decoded != null && decoded.size == 32) {
                Tr.t("Unrecognised TLS fingerprint format", "Нераспознанный формат отпечатка TLS")
            }
            return TlsFingerprint(decoded)
        }
    }
}

/** TrustManager, проверяющий срок действия сертификата и строгое совпадение SHA-256 отпечатка. */
class PinnedTlsTrustManager(private val pin: TlsFingerprint) : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException("client certificates are not accepted")
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("empty certificate chain")
        leaf.checkValidity()
        if (!pin.matches(leaf)) {
            throw CertificateException("TLS certificate does not match the pinned SHA-256 fingerprint")
        }
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/** Построение HTTP/WS-клиента с обязательным TLS-пиннингом и отключёнными HTTP-редиректами. */
object TlsPinning {
    fun pinnedClient(base: OkHttpClient, pin: TlsFingerprint): OkHttpClient {
        val trustManager = PinnedTlsTrustManager(pin)
        val context = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), SecureRandom())
        }
        return base.newBuilder()
            .sslSocketFactory(context.socketFactory, trustManager)
            .hostnameVerifier { _, _ -> true }
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}

/**
 * Фабрика рабочих HTTP/WS/Bridge-клиентов для локального и удалённого Host.
 * Fail-closed: любой не-loopback удалённый Host ОБЯЗАН использовать HTTPS и валидный SHA-256 [tlsFingerprint].
 */
object HostTransportFactory {
    fun isLoopbackHost(host: String): Boolean =
        host == "127.0.0.1" || host.equals("localhost", ignoreCase = true) || host == "::1"

    fun isValidGatewayUrl(raw: String): Boolean {
        val parsed = raw.trim().toHttpUrlOrNull() ?: return false
        return parsed.isHttps || isLoopbackHost(parsed.host)
    }

    fun clientFor(
        base: OkHttpClient,
        baseUrl: String,
        tlsFingerprint: String?,
    ): Result<OkHttpClient> {
        val parsed = baseUrl.trim().toHttpUrlOrNull()
            ?: return Result.failure(IllegalArgumentException("Invalid host URL"))
        if (isLoopbackHost(parsed.host)) {
            if (!parsed.isHttps) return Result.success(base)
            val pin = runCatching { TlsFingerprint.parse(tlsFingerprint) }.getOrElse { return Result.failure(it) }
            return Result.success(if (pin != null) TlsPinning.pinnedClient(base, pin) else base)
        }
        if (!parsed.isHttps) {
            return Result.failure(IllegalArgumentException("Remote hosts require HTTPS"))
        }
        val pin = runCatching { TlsFingerprint.parse(tlsFingerprint) }.getOrElse { return Result.failure(it) }
            ?: return Result.failure(IllegalArgumentException("Remote HTTPS hosts require a pinned SHA-256 tlsFingerprint"))
        return Result.success(TlsPinning.pinnedClient(base, pin))
    }
}
