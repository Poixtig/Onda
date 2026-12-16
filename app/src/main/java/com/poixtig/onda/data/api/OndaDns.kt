package com.poixtig.onda.data.api

import com.poixtig.onda.data.prefs.DnsMode
import okhttp3.Dns
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

class OndaDns(
    private val modeProvider: () -> DnsMode,
    private val delegate: Dns,
    private val clockMs: () -> Long
) : Dns {
    constructor(modeProvider: () -> DnsMode) : this(modeProvider, Dns.SYSTEM, { System.currentTimeMillis() })
    companion object {
        const val FRESH_TTL_MS = 5L * 60_000L
        const val STALE_TTL_MS = 30L * 60_000L
    }

    private data class CacheEntry(val addrs: List<InetAddress>, val savedAtMs: Long)
    private val cache = ConcurrentHashMap<String, CacheEntry>()

    override fun lookup(hostname: String): List<InetAddress> {
        val now = clockMs()
        val cached = cache[hostname]
        val raw = if (cached != null && now - cached.savedAtMs <= FRESH_TTL_MS) {
            cached.addrs
        } else {
            runCatching {
                val fresh = delegate.lookup(hostname)
                if (fresh.isNotEmpty()) {
                    if (cache.size > 256) cache.clear()
                    cache[hostname] = CacheEntry(fresh, now)
                }
                fresh
            }.getOrElse { err ->
                if (cached != null && now - cached.savedAtMs <= STALE_TTL_MS) {
                    cached.addrs
                } else {
                    throw err
                }
            }
        }
        val v4 = raw.filterIsInstance<Inet4Address>()
        val v6 = raw.filterIsInstance<Inet6Address>()
        return when (modeProvider()) {
            DnsMode.IPV4_FIRST -> (v4 + v6).ifEmpty { raw }
            DnsMode.IPV4_ONLY -> v4.ifEmpty { raw }
            DnsMode.IPV6_FIRST -> (v6 + v4).ifEmpty { raw }
            DnsMode.SYSTEM -> raw
        }
    }
}
