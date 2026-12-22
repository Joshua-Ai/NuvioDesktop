package com.nuvio.app.core.network

import okhttp3.Dns
import java.net.Inet4Address
import java.net.InetAddress

// Delegate is NuvioDns: system DNS by default, DNS-over-HTTPS when the user
// enables it in Advanced settings. IPv4-first ordering is applied on top.
internal class DesktopIPv4FirstDns(private val delegate: Dns = NuvioDns) : Dns {
    override fun lookup(hostname: String): List<InetAddress> =
        delegate.lookup(hostname).sortedBy { if (it is Inet4Address) 0 else 1 }
}
