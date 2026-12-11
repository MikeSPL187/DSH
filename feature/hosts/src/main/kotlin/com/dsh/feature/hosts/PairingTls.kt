package com.dsh.feature.hosts

import com.dsh.core.protocol.PinnedTlsTrustManager
import com.dsh.core.protocol.TlsFingerprint
import com.dsh.core.protocol.TlsPinning
import okhttp3.OkHttpClient
import java.security.cert.X509Certificate
import javax.net.ssl.X509TrustManager

/**
 * Отпечаток TLS из QR-кода сопряжения (`fp`).
 * Делегирует разбор и проверку [TlsFingerprint] из `:core:protocol`.
 */
class PairingFingerprint private constructor(internal val delegate: TlsFingerprint) {

    fun matches(certificate: X509Certificate): Boolean = delegate.matches(certificate)

    fun canonicalHex(): String = delegate.canonicalHex()

    override fun equals(other: Any?): Boolean = other is PairingFingerprint && delegate == other.delegate

    override fun hashCode(): Int = delegate.hashCode()

    companion object {
        /** Разобрать; пусто — null (отпечатка нет), неверный формат — [IllegalArgumentException]. */
        fun parse(raw: String?): PairingFingerprint? = TlsFingerprint.parse(raw)?.let(::PairingFingerprint)
    }
}

/**
 * TrustManager, доверяющий только сертификату с отпечатком из сопряжения (как known_hosts в SSH).
 */
class PinnedTrustManager(pin: PairingFingerprint) : X509TrustManager {
    private val delegate = PinnedTlsTrustManager(pin.delegate)

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        delegate.checkClientTrusted(chain, authType)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        delegate.checkServerTrusted(chain, authType)

    override fun getAcceptedIssuers(): Array<X509Certificate> = delegate.getAcceptedIssuers()
}

object PairingTls {
    /** Клиент на основе [base], доверяющий только [pin] и с отключёнными HTTP-редиректами. */
    fun pinnedClient(base: OkHttpClient, pin: PairingFingerprint): OkHttpClient =
        TlsPinning.pinnedClient(base, pin.delegate)
}
