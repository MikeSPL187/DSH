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
    private val allowLan: Boolean = false,
    private val requireLocalOrLan: Boolean = false,
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val clean = hostname.trim()
        if (clean.isEmpty() || '%' in clean) {
            throw UnknownHostException("Blocked non-public address for $hostname")
        }
        val explicitLoopback = PublicNetGuard.isExplicitLoopbackHost(clean)
        val explicitLan = PublicNetGuard.isExplicitLanIpv4Host(clean)
        if (PublicNetGuard.isBlockedLiteralHost(clean) &&
            !(allowLoopback && explicitLoopback) &&
            !(allowLan && explicitLan)
        ) {
            throw UnknownHostException("Blocked non-public address for $hostname")
        }
        val addresses = delegate.lookup(hostname)
        if (addresses.isEmpty()) {
            throw UnknownHostException("No addresses resolved for $hostname")
        }
        for (addr in addresses) {
            val permittedLoopback = allowLoopback && explicitLoopback && addr.isLoopbackAddress
            val permittedLan = allowLan && PublicNetGuard.isRfc1918Address(addr)
            if (requireLocalOrLan && !permittedLoopback && !permittedLan) {
                throw UnknownHostException("Cleartext HTTP requires loopback or RFC1918 LAN IPv4 for $hostname")
            }
            if (PublicNetGuard.isPrivateOrRestrictedAddress(addr) && !permittedLoopback && !permittedLan) {
                throw UnknownHostException("Blocked non-public address for $hostname")
            }
        }
        return addresses
    }
}
