package com.poixtig.onda.diag

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.URLDecoder

class OndaLanLogServer {
    private var serverSocket: ServerSocket? = null
    private var job: Job? = null
    @Volatile
    var onRemoteSearch: ((String) -> Unit)? = null

    fun start(scope: CoroutineScope, searchCallback: ((String) -> Unit)? = null): String? {
        stop()
        onRemoteSearch = searchCallback
        val ip = findLanIpv4() ?: return null
        val ss = runCatching { ServerSocket(0) }.getOrNull() ?: return null
        serverSocket = ss
        val port = ss.localPort
        val connPermits = Semaphore(8)
        job = scope.launch(Dispatchers.IO) {
            while (isActive && !ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                val peer = client.inetAddress
                if (peer == null || (!peer.isLoopbackAddress && !peer.isSiteLocalAddress)) {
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
                            val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                            val reqLine = reader.readLine().orEmpty()
                            val path = reqLine.split(" ").getOrNull(1).orEmpty()
                            val (contentType, extraHdr, bodyBytes) = when {
                                path.startsWith("/api/search") -> {
                                    val rawQ = path.substringAfter("q=", "").substringBefore("&")
                                    val kw = runCatching { URLDecoder.decode(rawQ, "UTF-8").trim().take(80) }.getOrDefault("")
                                    if (kw.isNotBlank()) onRemoteSearch?.invoke(kw)
                                    Triple("application/json; charset=utf-8", "", "{\"ok\":true}".toByteArray(Charsets.UTF_8))
                                }
                                path.startsWith("/search") -> {
                                    val html = "<!DOCTYPE html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1'><title>Onda 手机扫码输入</title><style>body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#0d0f15;color:#f5f6fa;font-family:-apple-system,BlinkMacSystemFont,sans-serif;padding:20px;box-sizing:border-box}.card{width:100%;max-width:420px;background:#191d28;border:1px solid rgba(255,255,255,.12);border-radius:20px;padding:24px;box-shadow:0 16px 40px rgba(0,0,0,.45)}h2{margin:0 0 6px;font-size:20px}p{margin:0 0 18px;font-size:13px;color:#9aa3b5}input{width:100%;box-sizing:border-box;padding:14px 16px;border-radius:14px;border:1.5px solid rgba(255,255,255,.18);background:#10131b;color:#fff;font-size:16px;outline:none}input:focus{border-color:#fb7299}button{width:100%;margin-top:14px;padding:14px;border:0;border-radius:14px;background:#fb7299;color:#fff;font-size:16px;font-weight:700}button:active{opacity:.85}#st{margin-top:12px;font-size:13px;color:#4be8b0;min-height:18px;text-align:center}</style></head><body><div class='card'><h2>Onda 电视搜索</h2><p>直接用手机键盘或语音输入，发送后电视立即搜索</p><form onsubmit='send(event)'><input id='q' placeholder='输入想搜的番剧、UP 主或关键词...' autofocus autocomplete='off'><button type='submit'>发送到电视搜索</button></form><div id='st'></div></div><script>function send(e){e.preventDefault();var v=document.getElementById('q').value.trim();if(!v)return;fetch('/api/search?q='+encodeURIComponent(v)).then(function(){document.getElementById('st').textContent='已发送到电视：'+v;}).catch(function(){document.getElementById('st').textContent='发送失败，请确认与电视在同一 Wi-Fi';});}</script></body></html>"
                                    Triple("text/html; charset=utf-8", "", html.toByteArray(Charsets.UTF_8))
                                }
                                path.contains("/download") -> {
                                    val report = OndaDiagnostics.buildReport()
                                    Triple("text/plain; charset=utf-8", "Content-Disposition: attachment; filename=\"onda-tv-report.txt\"\r\n", report.toByteArray(Charsets.UTF_8))
                                }
                                else -> {
                                    val report = OndaDiagnostics.buildReport()
                                    val escaped = report.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
                                    val html = "<!DOCTYPE html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'><title>Onda 诊断报告</title><style>body{font-family:monospace;background:#121418;color:#e6edf3;padding:16px}a{display:inline-block;padding:8px 14px;background:#fb7299;color:#fff;text-decoration:none;border-radius:8px;margin-bottom:12px}pre{white-space:pre-wrap;word-break:break-all;font-size:12px;line-height:1.5}</style></head><body><a href='/download'>下载 .txt 诊断报告</a><pre>$escaped</pre></body></html>"
                                    Triple("text/html; charset=utf-8", "", html.toByteArray(Charsets.UTF_8))
                                }
                            }
                            val hdr = "HTTP/1.1 200 OK\r\nContent-Type: $contentType\r\n${extraHdr}Content-Length: ${bodyBytes.size}\r\nConnection: close\r\n\r\n"
                            val out = sock.getOutputStream()
                            out.write(hdr.toByteArray(Charsets.UTF_8))
                            out.write(bodyBytes)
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

    fun stop() {
        onRemoteSearch = null
        job?.cancel(); job = null
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun findLanIpv4(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
            ?.hostAddress
    }.getOrNull()
}
