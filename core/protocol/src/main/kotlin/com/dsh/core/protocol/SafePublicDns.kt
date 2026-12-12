package com.dsh.core.protocol

import com.dsh.core.model.PublicNetGuard
import okhttp3.Dns
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * DNS-резолвер для OkHttp, блокирующий приватные, loopback, link-local, CGNAT и служебные адреса
 * ДО установки TCP-соединения (защита от SSRF и DNS-rebinding).
 */
class SafePublicDns(
    private val allowLoopback: Boolean = false,
    private val delegate: Dns = Dns.SYSTEM,
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val clean = hostname.trim()
        if (clean.isEmpty()) {
            throw UnknownHostException("Blocked non-public address for $hostname")
        }
        val explicitLoopback = PublicNetGuard.isExplicitLoopbackHost(clean)
        if (PublicNetGuard.isBlockedLiteralHost(clean) && !(allowLoopback && explicitLoopback)) {
            throw UnknownHostException("Blocked non-public address for $hostname")
        }
        val addresses = delegate.lookup(hostname)
        if (addresses.isEmpty()) {
            throw UnknownHostException("No addresses resolved for $hostname")
        }
        for (addr in addresses) {
            if (PublicNetGuard.isPrivateOrRestrictedAddress(addr)) {
                val permittedLoopback = allowLoopback && explicitLoopback && addr.isLoopbackAddress
                if (!permittedLoopback) {
                    throw UnknownHostException("Blocked non-public address for $hostname")
                }
            }
        }
        return addresses
    }
}
