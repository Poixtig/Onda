package com.poixtig.onda.diag

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import java.io.InputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.URLDecoder
import java.util.UUID

internal object OndaNetworkUtil {
    fun findLanIpv4(): String? = runCatching {
        val all = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
        val preferred = all.sortedByDescending { iface ->
            val n = iface.name.lowercase(java.util.Locale.ROOT)
            when {
                n.startsWith("wlan") -> 3
                n.startsWith("eth") -> 2
                n.startsWith("en") -> 1
                else -> 0
            }
        }
        preferred
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
            ?.hostAddress
    }.getOrNull()

    fun isPrivateOrLoopbackPeer(addr: InetAddress?): Boolean {
        if (addr == null) return false
        if (addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress) return true
        if (addr is Inet6Address) {
            val first = addr.address.firstOrNull()?.toInt()?.and(0xFF) ?: return false
            // Unique Local Address fc00::/7
            if (first and 0xFE == 0xFC) return true
        }
        return false
    }

    fun readBoundedAsciiLine(input: InputStream, maxBytes: Int = 8192): String? {
        val buf = java.io.ByteArrayOutputStream(minOf(256, maxBytes))
        var count = 0
        while (count < maxBytes) {
            val b = input.read()
            if (b < 0) return if (count == 0) null else buf.toString(Charsets.ISO_8859_1.name())
            if (b == '\n'.code) break
            if (b != '\r'.code) {
                buf.write(b)
                count++
            }
        }
        if (count >= maxBytes) return null
        return buf.toString(Charsets.ISO_8859_1.name())
    }
}

class OndaLanLogServer {
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var job: Job? = null
    @Volatile private var sessionToken: String = ""
    @Volatile var onRemoteSearch: ((String) -> Unit)? = null

    @Synchronized
    fun start(scope: CoroutineScope, searchCallback: ((String) -> Unit)? = null): String? {
        stop()
        onRemoteSearch = searchCallback
        val ip = OndaNetworkUtil.findLanIpv4() ?: return null
        val ss = runCatching { ServerSocket(0) }.getOrNull() ?: return null
        val token = UUID.randomUUID().toString().replace("-", "").take(12)
        sessionToken = token
        serverSocket = ss
        val port = ss.localPort
        val connPermits = Semaphore(8)
        job = scope.launch(Dispatchers.IO) {
            while (isActive && !ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                if (!OndaNetworkUtil.isPrivateOrLoopbackPeer(client.inetAddress)) {
                    runCatching { client.close() }
                    continue
                }
                if (!connPermits.tryAcquire()) {
                    runCatching { client.close() }
                    continue
                }
                launch(Dispatchers.IO) {
                    try {
                        runCatching {
                            client.use { sock ->
                                sock.soTimeout = 5000
                                val input = sock.getInputStream()
                                val reqLine = OndaNetworkUtil.readBoundedAsciiLine(input, 4096) ?: return@use
                                // Drain request headers with a hard cap to avoid TCP RST and OOM.
                                var headerCount = 0
                                while (headerCount < 64) {
                                    val hLine = OndaNetworkUtil.readBoundedAsciiLine(input, 4096) ?: break
                                    if (hLine.isEmpty()) break
                                    headerCount++
                                }
                                val parts = reqLine.split(" ")
                                val method = parts.getOrNull(0).orEmpty().uppercase(java.util.Locale.ROOT)
                                val rawTarget = parts.getOrNull(1).orEmpty()
                                val route = rawTarget.substringBefore("?")
                                val queryStr = rawTarget.substringAfter("?", "")
                                val (status, contentType, extraHdr, bodyBytes) = handleRoute(
                                    method, route, queryStr, token, onRemoteSearch
                                )
                                val hdr = "HTTP/1.1 $status\r\nContent-Type: $contentType\r\n${extraHdr}Content-Length: ${bodyBytes.size}\r\nConnection: close\r\n\r\n"
                                val out = sock.getOutputStream()
                                out.write(hdr.toByteArray(Charsets.UTF_8))
                                if (method != "HEAD") out.write(bodyBytes)
                                out.flush()
                            }
                        }
                    } finally {
                        connPermits.release()
                    }
                }
            }
        }
        val url = "http://$ip:$port/"
        OndaDiagnostics.log("Diag", "LAN server started at $url")
        return url
    }

    @Synchronized
    fun stop() {
        onRemoteSearch = null
        sessionToken = ""
        job?.cancel(); job = null
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    internal data class LanResponse(
        val status: String,
        val contentType: String,
        val extraHdr: String,
        val bodyBytes: ByteArray
    )

    internal companion object {
        fun parseQueryParams(queryStr: String): Map<String, String> {
            if (queryStr.isBlank()) return emptyMap()
            val out = LinkedHashMap<String, String>()
            for (pair in queryStr.split("&")) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val k = pair.substring(0, eq)
                val v = runCatching { URLDecoder.decode(pair.substring(eq + 1), "UTF-8") }.getOrDefault("")
                out[k] = v
            }
            return out
        }

        fun handleRoute(
            method: String,
            route: String,
            queryStr: String,
            expectedToken: String,
            searchCallback: ((String) -> Unit)?,
            reportProvider: () -> String = { OndaDiagnostics.buildReport() }
        ): LanResponse {
            if (method != "GET" && method != "HEAD") {
                return LanResponse("405 Method Not Allowed", "text/plain; charset=utf-8", "", "Method Not Allowed".toByteArray(Charsets.UTF_8))
            }
            return when (route) {
                "/api/search" -> {
                    val params = parseQueryParams(queryStr)
                    val token = params["t"].orEmpty()
                    if (expectedToken.isNotEmpty() && token != expectedToken) {
                        return LanResponse("403 Forbidden", "application/json; charset=utf-8", "", "{\"ok\":false,\"error\":\"forbidden\"}".toByteArray(Charsets.UTF_8))
                    }
                    val kw = params["q"].orEmpty().trim().take(80)
                    if (kw.isNotBlank()) searchCallback?.invoke(kw)
                    LanResponse("200 OK", "application/json; charset=utf-8", "", "{\"ok\":true}".toByteArray(Charsets.UTF_8))
                }
                "/search" -> {
                    val html = "<!DOCTYPE html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1'><title>Onda 手机扫码输入</title><style>body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#0d0f15;color:#f5f6fa;font-family:-apple-system,BlinkMacSystemFont,sans-serif;padding:20px;box-sizing:border-box}.card{width:100%;max-width:420px;background:#191d28;border:1px solid rgba(255,255,255,.12);border-radius:20px;padding:24px;box-shadow:0 16px 40px rgba(0,0,0,.45)}h2{margin:0 0 6px;font-size:20px}p{margin:0 0 18px;font-size:13px;color:#9aa3b5}input{width:100%;box-sizing:border-box;padding:14px 16px;border-radius:14px;border:1.5px solid rgba(255,255,255,.18);background:#10131b;color:#fff;font-size:16px;outline:none}input:focus{border-color:#fb7299}button{width:100%;margin-top:14px;padding:14px;border:0;border-radius:14px;background:#fb7299;color:#fff;font-size:16px;font-weight:700}button:active{opacity:.85}#st{margin-top:12px;font-size:13px;color:#4be8b0;min-height:18px;text-align:center}</style></head><body><div class='card'><h2>Onda 电视搜索</h2><p>直接用手机键盘或语音输入，发送后电视立即搜索</p><form onsubmit='send(event)'><input id='q' placeholder='输入想搜的番剧、UP 主或关键词...' autofocus autocomplete='off'><button type='submit'>发送到电视搜索</button></form><div id='st'></div></div><script>var tok='$expectedToken';function send(e){e.preventDefault();var v=document.getElementById('q').value.trim();if(!v)return;fetch('/api/search?t='+encodeURIComponent(tok)+'&q='+encodeURIComponent(v)).then(function(r){document.getElementById('st').textContent=r.ok?('已发送到电视：'+v):'发送失败：令牌无效';}).catch(function(){document.getElementById('st').textContent='发送失败，请确认与电视在同一 Wi-Fi';});}</script></body></html>"
                    LanResponse("200 OK", "text/html; charset=utf-8", "", html.toByteArray(Charsets.UTF_8))
                }
                "/download" -> {
                    val report = reportProvider()
                    LanResponse("200 OK", "text/plain; charset=utf-8", "Content-Disposition: attachment; filename=\"onda-tv-report.txt\"\r\n", report.toByteArray(Charsets.UTF_8))
                }
                else -> {
                    val report = reportProvider()
                    val escaped = report.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
                    val html = "<!DOCTYPE html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'><title>Onda 诊断报告</title><style>body{font-family:monospace;background:#121418;color:#e6edf3;padding:16px}a{display:inline-block;padding:8px 14px;background:#fb7299;color:#fff;text-decoration:none;border-radius:8px;margin-bottom:12px}pre{white-space:pre-wrap;word-break:break-all;font-size:12px;line-height:1.5}</style></head><body><a href='/download'>下载 .txt 诊断报告</a><pre>$escaped</pre></body></html>"
                    LanResponse("200 OK", "text/html; charset=utf-8", "", html.toByteArray(Charsets.UTF_8))
                }
            }
        }
    }
}
