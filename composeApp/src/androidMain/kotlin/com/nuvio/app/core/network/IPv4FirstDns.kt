package com.nuvio.app.core.network

import okhttp3.Dns
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Reorders DNS results to prefer IPv4 first. This helps avoid broken IPv6 routes
 * on some emulator and network setups.
 */
// Delegate is NuvioDns: system DNS by default, DNS-over-HTTPS when enabled
// in Advanced settings. IPv4-first ordering is applied on top.
class IPv4FirstDns(private val delegate: Dns = NuvioDns) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = delegate.lookup(hostname)
        return addresses.sortedBy { if (it is Inet4Address) 0 else 1 }
    }
}