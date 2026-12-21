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
    constructor(modeProvider: () -> DnsMode) : this(modeProvider, Dns.SYSTEM, { System.nanoTime() / 1_000_000L })
    companion object {
        const val FRESH_TTL_MS = 5L * 60_000L
        const val STALE_TTL_MS = 30L * 60_000L
        private const val MAX_CACHE_ENTRIES = 256
    }

    private class CacheEntry(
        val raw: List<InetAddress>,
        val v4First: List<InetAddress>,
        val v4Only: List<InetAddress>,
        val v6First: List<InetAddress>,
        val savedAtMs: Long
    )

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    private fun buildEntry(fresh: List<InetAddress>, now: Long): CacheEntry {
        val v4 = fresh.filterIsInstance<Inet4Address>()
        val v6 = fresh.filterIsInstance<Inet6Address>()
        return CacheEntry(
            raw = fresh,
            v4First = (v4 + v6).ifEmpty { fresh },
            v4Only = v4.ifEmpty { fresh },
            v6First = (v6 + v4).ifEmpty { fresh },
            savedAtMs = now
        )
    }

    private fun trimCache(now: Long) {
        if (cache.size <= MAX_CACHE_ENTRIES) return
        val it = cache.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (now - e.value.savedAtMs > STALE_TTL_MS) it.remove()
        }
        if (cache.size > MAX_CACHE_ENTRIES) {
            val toRemove = cache.entries.sortedBy { it.value.savedAtMs }.take(cache.size - MAX_CACHE_ENTRIES / 2)
            for (r in toRemove) cache.remove(r.key, r.value)
        }
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val now = clockMs()
        val cached = cache[hostname]
        val entry = if (cached != null && now - cached.savedAtMs <= FRESH_TTL_MS) {
            cached
        } else {
            runCatching {
                val fresh = delegate.lookup(hostname)
                if (fresh.isNotEmpty()) {
                    trimCache(now)
                    buildEntry(fresh, now).also { cache[hostname] = it }
                } else {
                    cached ?: buildEntry(fresh, now)
                }
            }.getOrElse { err ->
                if (cached != null && now - cached.savedAtMs <= STALE_TTL_MS) {
                    cached
                } else {
                    throw err
                }
            }
        }
        return when (modeProvider()) {
            DnsMode.IPV4_FIRST -> entry.v4First
            DnsMode.IPV4_ONLY -> entry.v4Only
            DnsMode.IPV6_FIRST -> entry.v6First
            DnsMode.SYSTEM -> entry.raw
        }
    }
}
