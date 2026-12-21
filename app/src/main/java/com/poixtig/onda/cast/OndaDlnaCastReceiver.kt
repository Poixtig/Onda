package com.poixtig.onda.cast

import android.content.Context
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Xml
import com.poixtig.onda.BuildConfig
import com.poixtig.onda.diag.OndaDiagnostics
import com.poixtig.onda.diag.OndaNetworkUtil
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class OndaDlnaSnapshot(
    val isActive: Boolean = false,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val currentUri: String = ""
)

interface OndaDlnaCallbacks {
    fun onSetMediaUri(url: String, title: String)
    fun onPlay()
    fun onPause()
    fun onStop()
    fun onSeek(positionMs: Long)
    fun getSnapshot(): OndaDlnaSnapshot
}

/**
 * Lightweight pure-Kotlin UPnP/DLNA MediaRenderer receiver for Onda.
 * Advertises "Onda" via SSDP (239.255.255.250:1900) and serves HTTP/SOAP
 * AVTransport, RenderingControl, and ConnectionManager commands on LAN.
 */
class OndaDlnaCastReceiver(
    private val context: Context,
    private val callbacks: OndaDlnaCallbacks,
    private val friendlyName: String = "Onda"
) {
    internal companion object {
        private const val SSDP_ADDR = "239.255.255.250"
        private const val SSDP_PORT = 1900
        private const val MAX_HTTP_BODY_BYTES = 262_144
        private val SERVER_HEADER = "Linux/4.19 UPnP/1.0 OndaTV/${BuildConfig.VERSION_NAME}"
        private val SAFE_ACTION_REGEX = Regex("^[A-Za-z0-9_]{1,64}$")
        private val NUM_ENTITY_REGEX = Regex("&#(x?[0-9a-fA-F]+);")

        private fun getOrCreateDeviceUuid(context: Context): String {
            val sp = context.applicationContext.getSharedPreferences("onda_dlna_meta", Context.MODE_PRIVATE)
            val saved = sp.getString("device_uuid", "").orEmpty()
            if (saved.isNotBlank()) return saved
            val generated = UUID.randomUUID().toString()
            sp.edit().putString("device_uuid", generated).apply()
            return generated
        }

        fun isAllowedMediaUri(uriStr: String): Boolean {
            val trimmed = uriStr.trim()
            if (trimmed.isEmpty()) return false
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
            if (scheme != "http" && scheme != "https") return false
            val host = uri.host?.lowercase(Locale.ROOT) ?: return false
            if (host.isBlank() || host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "0.0.0.0") return false
            // Block cloud metadata link-local endpoint
            if (host == "169.254.169.254") return false
            return true
        }

        fun sanitizeSoapTagName(action: String): String {
            val trimmed = action.trim()
            return if (SAFE_ACTION_REGEX.matches(trimmed)) "${trimmed}Response" else "ActionResponse"
        }

        fun unescapeXml(s: String): String {
            if (!s.contains('&')) return s
            var out = NUM_ENTITY_REGEX.replace(s) { m ->
                val token = m.groupValues[1]
                val code = if (token.startsWith("x", ignoreCase = true)) {
                    token.substring(1).toIntOrNull(16)
                } else {
                    token.toIntOrNull(10)
                }
                if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else m.value
            }
            out = out.replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&amp;", "&")
            return out
        }

        fun escapeXml(s: String): String = s
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")

        fun extractXmlTagPull(xml: String, targetLocalName: String): String? {
            if (xml.isBlank()) return null
            return runCatching {
                val parser = Xml.newPullParser()
                runCatching { parser.setFeature("http://xmlpull.org/v1/doc/features.html#process-docdecl", false) }
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
                parser.setInput(StringReader(xml))
                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG) {
                        val name = parser.name.orEmpty()
                        if (name.equals(targetLocalName, ignoreCase = true)) {
                            return@runCatching parser.nextText()
                        }
                    }
                    event = parser.next()
                }
                null
            }.getOrNull()
        }

        fun formatMsToHms(ms: Long): String {
            val totalSec = (ms.coerceAtLeast(0L) / 1000L)
            return String.format(Locale.US, "%02d:%02d:%02d", totalSec / 3600L, (totalSec % 3600L) / 60L, totalSec % 60L)
        }

        fun parseHmsToMs(hms: String): Long {
            val trimmed = hms.trim()
            val dotIdx = trimmed.indexOf('.')
            val base = if (dotIdx >= 0) trimmed.substring(0, dotIdx) else trimmed
            val fracMs = if (dotIdx >= 0) {
                val frac = trimmed.substring(dotIdx + 1).takeWhile { it.isDigit() }.padEnd(3, '0').take(3)
                frac.toLongOrNull() ?: 0L
            } else 0L
            val parts = base.split(":")
            if (parts.size != 3) return -1L
            val h = parts[0].toLongOrNull() ?: return -1L
            val m = parts[1].toLongOrNull() ?: return -1L
            val s = parts[2].toLongOrNull() ?: return -1L
            if (h < 0L || m !in 0L..59L || s !in 0L..59L) return -1L
            return (h * 3600L + m * 60L + s) * 1000L + fracMs
        }
    }

    private val udn = "uuid:${getOrCreateDeviceUuid(context)}"
    private val supportedTargets = listOf(
        "upnp:rootdevice",
        udn,
        "urn:schemas-upnp-org:device:MediaRenderer:1",
        "urn:schemas-upnp-org:service:AVTransport:1",
        "urn:schemas-upnp-org:service:RenderingControl:1",
        "urn:schemas-upnp-org:service:ConnectionManager:1"
    )

    private val running = AtomicBoolean(false)
    private val startGen = AtomicInteger(0)
    @Volatile private var ssdpReady = false
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var multicastSocket: MulticastSocket? = null
    @Volatile private var multicastLock: WifiManager.MulticastLock? = null
    private val lifecycleLock = Any()
    @Volatile private var announcerThread: Thread? = null
    // Dedicated executors isolate blocking SSDP/accept/announcer loops from client HTTP requests.
    private val loopPool = Executors.newFixedThreadPool(4) { r ->
        Thread(r, "onda-dlna-loop").apply { isDaemon = true }
    }
    private val httpWorkerPool = Executors.newFixedThreadPool(6) { r ->
        Thread(r, "onda-dlna-http").apply { isDaemon = true }
    }

    @Volatile var boundPort: Int = 0
        private set
    @Volatile var boundIp: String = ""
        private set
    @Volatile private var lastSetUri: String = ""

    fun isRunning(): Boolean = running.get()

    fun statusSummary(): String {
        if (!running.get()) return "已关闭"
        val ip = boundIp
        return when {
            ip.isNotBlank() && boundPort > 0 && ssdpReady -> "待机中 ($ip)"
            ip.isNotBlank() && boundPort > 0 -> "发现受限 ($ip)"
            else -> "等待局域网"
        }
    }

    fun start() {
        val gen: Int
        synchronized(lifecycleLock) {
            if (!running.compareAndSet(false, true)) return
            gen = startGen.incrementAndGet()
        }
        loopPool.execute {
            val ss: ServerSocket
            try {
                ss = bindServerSocket()
            } catch (e: Exception) {
                OndaDiagnostics.log("DLNA", "Start failed: ${e.javaClass.simpleName}: ${e.message}")
                stop()
                return@execute
            }
            val stillCurrent = synchronized(lifecycleLock) {
                if (!running.get() || startGen.get() != gen) {
                    false
                } else {
                    serverSocket = ss
                    boundPort = ss.localPort
                    boundIp = OndaNetworkUtil.findLanIpv4().orEmpty()
                    runCatching {
                        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                        multicastLock = wm?.createMulticastLock("onda_dlna_ssdp")?.apply {
                            setReferenceCounted(false)
                            acquire()
                        }
                    }
                    true
                }
            }
            if (!stillCurrent) {
                runCatching { ss.close() }
                return@execute
            }
            OndaDiagnostics.log("DLNA", "Started friendly='$friendlyName' ip=$boundIp port=$boundPort")
            loopPool.execute { runHttpLoop(ss, gen) }
            loopPool.execute { runSsdpLoop(gen) }
            loopPool.execute { runAliveAnnouncer(gen) }
        }
    }

    private fun bindServerSocket(): ServerSocket {
        return runCatching {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(49153))
            }
        }.getOrElse {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(0))
            }
        }
    }

    fun stop() {
        val prevPort: Int
        synchronized(lifecycleLock) {
            if (!running.compareAndSet(true, false)) return
            startGen.incrementAndGet()
            ssdpReady = false
            announcerThread?.interrupt()
            announcerThread = null
            val ms = multicastSocket; multicastSocket = null
            val ss = serverSocket; serverSocket = null
            val ml = multicastLock; multicastLock = null
            prevPort = boundPort
            boundPort = 0
            runCatching { ms?.close() }
            runCatching { ss?.close() }
            runCatching { if (ml?.isHeld == true) ml.release() }
        }
        runCatching {
            if (!httpWorkerPool.isShutdown && prevPort > 0) {
                httpWorkerPool.execute {
                    runCatching { sendSsdpNotify("ssdp:byebye", prevPort) }
                }
            }
        }
        OndaDiagnostics.log("DLNA", "Stopped")
    }

    fun shutdown() {
        stop()
        runCatching { loopPool.shutdownNow() }
        runCatching { httpWorkerPool.shutdown() }
    }

    private fun runAliveAnnouncer(gen: Int) {
        announcerThread = Thread.currentThread()
        while (running.get() && startGen.get() == gen) {
            val ip = OndaNetworkUtil.findLanIpv4().orEmpty()
            if (ip.isNotBlank()) boundIp = ip
            runCatching { sendSsdpNotify("ssdp:alive") }
            try {
                Thread.sleep(45_000L)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    private fun sendSsdpNotify(nts: String, portOverride: Int = boundPort) {
        val ip = boundIp.ifBlank { OndaNetworkUtil.findLanIpv4().orEmpty() }
        val port = portOverride
        if (ip.isBlank() || port <= 0) return
        val location = "http://$ip:$port/description.xml"
        val group = InetAddress.getByName(SSDP_ADDR)
        DatagramSocket().use { sock ->
            for (nt in supportedTargets) {
                val usn = if (nt == udn) udn else "$udn::$nt"
                val msg = buildString {
                    append("NOTIFY * HTTP/1.1\r\n")
                    append("HOST: $SSDP_ADDR:$SSDP_PORT\r\n")
                    append("CACHE-CONTROL: max-age=1800\r\n")
                    append("LOCATION: $location\r\n")
                    append("NT: $nt\r\n")
                    append("NTS: $nts\r\n")
                    append("SERVER: $SERVER_HEADER\r\n")
                    append("USN: $usn\r\n\r\n")
                }
                val bytes = msg.toByteArray(StandardCharsets.UTF_8)
                sock.send(DatagramPacket(bytes, bytes.size, group, SSDP_PORT))
            }
        }
    }

    private fun findPreferredMulticastInterface(): NetworkInterface? = runCatching {
        val all = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback && it.supportsMulticast() }
        all.sortedByDescending { iface ->
            val n = iface.name.lowercase(Locale.ROOT)
            when {
                n.startsWith("wlan") -> 3
                n.startsWith("eth") -> 2
                n.startsWith("en") -> 1
                else -> 0
            }
        }.firstOrNull()
    }.getOrNull()

    private fun runSsdpLoop(gen: Int) {
        var ms: MulticastSocket? = null
        try {
            val groupAddr = InetAddress.getByName(SSDP_ADDR)
            ms = MulticastSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(SSDP_PORT))
                val netIf = findPreferredMulticastInterface()
                if (netIf != null) {
                    joinGroup(InetSocketAddress(groupAddr, SSDP_PORT), netIf)
                } else {
                    @Suppress("DEPRECATION")
                    joinGroup(groupAddr)
                }
            }
            synchronized(lifecycleLock) {
                if (!running.get() || startGen.get() != gen) {
                    runCatching { ms.close() }
                    return
                }
                multicastSocket = ms
                ssdpReady = true
            }
            val buf = ByteArray(4096)
            while (running.get() && startGen.get() == gen) {
                val pkt = DatagramPacket(buf, buf.size)
                ms.receive(pkt)
                val text = String(pkt.data, pkt.offset, pkt.length, StandardCharsets.UTF_8)
                if (!text.startsWith("M-SEARCH", ignoreCase = true)) continue
                val st = extractHeader(text, "ST") ?: continue
                if (st.equals("ssdp:all", ignoreCase = true) ||
                    supportedTargets.any { it.equals(st, ignoreCase = true) }
                ) {
                    val replyTarget = if (st.equals("ssdp:all", ignoreCase = true)) {
                        "urn:schemas-upnp-org:device:MediaRenderer:1"
                    } else st
                    replyToSearch(pkt.address, pkt.port, replyTarget)
                }
            }
        } catch (e: Exception) {
            ssdpReady = false
            if (running.get() && startGen.get() == gen) {
                OndaDiagnostics.log("DLNA", "SSDP loop err: ${e.javaClass.simpleName}: ${e.message}")
            }
        } finally {
            runCatching { ms?.close() }
        }
    }

    private fun replyToSearch(destAddr: InetAddress, destPort: Int, st: String) {
        val ip = boundIp.ifBlank { OndaNetworkUtil.findLanIpv4().orEmpty() }
        val port = boundPort
        if (ip.isBlank() || port <= 0) return
        val location = "http://$ip:$port/description.xml"
        val usn = if (st == udn) udn else "$udn::$st"
        val resp = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("CACHE-CONTROL: max-age=1800\r\n")
            append("EXT:\r\n")
            append("LOCATION: $location\r\n")
            append("SERVER: $SERVER_HEADER\r\n")
            append("ST: $st\r\n")
            append("USN: $usn\r\n\r\n")
        }
        val bytes = resp.toByteArray(StandardCharsets.UTF_8)
        runCatching {
            DatagramSocket().use { sock ->
                sock.send(DatagramPacket(bytes, bytes.size, destAddr, destPort))
            }
        }
    }

    private fun runHttpLoop(ss: ServerSocket, gen: Int) {
        while (running.get() && startGen.get() == gen && !ss.isClosed) {
            try {
                val client = ss.accept()
                if (!OndaNetworkUtil.isPrivateOrLoopbackPeer(client.inetAddress)) {
                    runCatching { client.close() }
                    continue
                }
                httpWorkerPool.execute { handleHttpClient(client) }
            } catch (e: Exception) {
                if (running.get() && startGen.get() == gen) {
                    OndaDiagnostics.log("DLNA", "HTTP accept err: ${e.message}")
                }
            }
        }
    }

    private fun readChunkedBody(input: BufferedInputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = OndaNetworkUtil.readBoundedAsciiLine(input, 128) ?: return null
            val chunkSize = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: return null
            if (chunkSize < 0) return null
            if (chunkSize == 0) {
                // Consume trailing empty line / trailers
                repeat(16) {
                    val tail = OndaNetworkUtil.readBoundedAsciiLine(input, 1024) ?: return out.toByteArray()
                    if (tail.isEmpty()) return out.toByteArray()
                }
                return out.toByteArray()
            }
            if (out.size() + chunkSize > maxBytes) return null
            val buf = ByteArray(chunkSize)
            var got = 0
            while (got < chunkSize) {
                val n = input.read(buf, got, chunkSize - got)
                if (n < 0) return null
                got += n
            }
            out.write(buf)
            // Consume CRLF after chunk
            OndaNetworkUtil.readBoundedAsciiLine(input, 16)
        }
    }

    private fun handleHttpClient(socket: Socket) {
        socket.use { s ->
            runCatching {
                s.soTimeout = 5_000
                val input = BufferedInputStream(s.getInputStream())
                val reqLine = OndaNetworkUtil.readBoundedAsciiLine(input, 4096) ?: return
                val parts = reqLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase(Locale.US)
                val path = parts[1].substringBefore('?')

                val headers = HashMap<String, String>()
                var headerCount = 0
                while (headerCount < 64) {
                    val line = OndaNetworkUtil.readBoundedAsciiLine(input, 4096) ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        headers[line.substring(0, idx).trim().lowercase(Locale.US)] =
                            line.substring(idx + 1).trim()
                    }
                    headerCount++
                }

                val out = s.getOutputStream()
                val te = headers["transfer-encoding"].orEmpty().lowercase(Locale.ROOT)
                val body = if (te.contains("chunked")) {
                    val bytes = readChunkedBody(input, MAX_HTTP_BODY_BYTES)
                    if (bytes == null) {
                        out.write("HTTP/1.1 413 Payload Too Large\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                        return
                    }
                    String(bytes, StandardCharsets.UTF_8)
                } else {
                    val rawLen = headers["content-length"]?.toIntOrNull() ?: 0
                    if (rawLen < 0 || rawLen > MAX_HTTP_BODY_BYTES) {
                        out.write("HTTP/1.1 413 Payload Too Large\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                        return
                    }
                    val bodyBytes = ByteArray(rawLen)
                    var readTotal = 0
                    while (readTotal < rawLen) {
                        val n = input.read(bodyBytes, readTotal, rawLen - readTotal)
                        if (n < 0) break
                        if (n == 0) continue
                        readTotal += n
                    }
                    String(bodyBytes, 0, readTotal, StandardCharsets.UTF_8)
                }

                when {
                    method == "SUBSCRIBE" -> {
                        val resp = "HTTP/1.1 200 OK\r\nSID: uuid:onda-sub-1\r\nTIMEOUT: Second-1800\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        out.write(resp.toByteArray(StandardCharsets.UTF_8))
                    }
                    method == "UNSUBSCRIBE" -> {
                        val resp = "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        out.write(resp.toByteArray(StandardCharsets.UTF_8))
                    }
                    method == "GET" && path == "/description.xml" -> writeXmlResponse(out, buildDeviceDescriptionXml())
                    method == "GET" && path == "/AVTransport.xml" -> writeXmlResponse(out, ONDA_AV_TRANSPORT_SCPD)
                    method == "GET" && path == "/RenderingControl.xml" -> writeXmlResponse(out, ONDA_RENDERING_CONTROL_SCPD)
                    method == "GET" && path == "/ConnectionManager.xml" -> writeXmlResponse(out, ONDA_CONNECTION_MANAGER_SCPD)
                    method == "POST" && path.contains("AVTransport", ignoreCase = true) -> {
                        val action = headers["soapaction"].orEmpty().trim('"').substringAfterLast('#', "")
                        writeXmlResponse(out, handleAvTransportAction(action, body))
                    }
                    method == "POST" && path.contains("RenderingControl", ignoreCase = true) -> {
                        val action = headers["soapaction"].orEmpty().trim('"').substringAfterLast('#', "")
                        writeXmlResponse(out, handleRenderingControlAction(action, body))
                    }
                    method == "POST" && path.contains("ConnectionManager", ignoreCase = true) -> {
                        val action = headers["soapaction"].orEmpty().trim('"').substringAfterLast('#', "")
                        writeXmlResponse(out, handleConnectionManagerAction(action))
                    }
                    else -> {
                        out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
                    }
                }
                out.flush()
            }
        }
    }

    private fun handleAvTransportAction(action: String, body: String): String {
        val svc = "urn:schemas-upnp-org:service:AVTransport:1"
        return when (action) {
            "SetAVTransportURI" -> {
                // XmlPullParser already unescapes XML entities once; do not double-unescape dc:title.
                val uri = (extractXmlTagPull(body, "CurrentURI") ?: "").trim()
                val rawMeta = extractXmlTagPull(body, "CurrentURIMetaData").orEmpty()
                val title = (extractXmlTagPull(rawMeta, "title") ?: "").trim()
                if (isAllowedMediaUri(uri)) {
                    lastSetUri = uri
                    OndaDiagnostics.log("DLNA", "SetAVTransportURI title='${title.take(30)}' uri=${uri.take(80)}")
                    callbacks.onSetMediaUri(uri, title)
                } else if (uri.isNotBlank()) {
                    OndaDiagnostics.log("DLNA", "Rejected disallowed URI scheme/host: ${uri.take(60)}")
                }
                soapEnvelope(svc, "SetAVTransportURIResponse", "")
            }
            "Play" -> {
                OndaDiagnostics.log("DLNA", "Play")
                callbacks.onPlay()
                soapEnvelope(svc, "PlayResponse", "")
            }
            "Pause" -> {
                OndaDiagnostics.log("DLNA", "Pause")
                callbacks.onPause()
                soapEnvelope(svc, "PauseResponse", "")
            }
            "Stop" -> {
                OndaDiagnostics.log("DLNA", "Stop")
                callbacks.onStop()
                soapEnvelope(svc, "StopResponse", "")
            }
            "Seek" -> {
                val target = extractXmlTagPull(body, "Target").orEmpty().trim()
                val ms = parseHmsToMs(target)
                if (ms >= 0L) {
                    OndaDiagnostics.log("DLNA", "Seek target=$target (${ms}ms)")
                    callbacks.onSeek(ms)
                }
                soapEnvelope(svc, "SeekResponse", "")
            }
            "GetTransportInfo" -> {
                val snap = callbacks.getSnapshot()
                val state = when {
                    !snap.isActive -> "STOPPED"
                    snap.isBuffering -> "TRANSITIONING"
                    snap.isPlaying -> "PLAYING"
                    else -> "PAUSED_PLAYBACK"
                }
                soapEnvelope(
                    svc, "GetTransportInfoResponse",
                    "<CurrentTransportState>$state</CurrentTransportState>" +
                        "<CurrentTransportStatus>OK</CurrentTransportStatus>" +
                        "<CurrentSpeed>1</CurrentSpeed>"
                )
            }
            "GetPositionInfo" -> {
                val snap = callbacks.getSnapshot()
                val durStr = formatMsToHms(snap.durationMs)
                val posStr = formatMsToHms(snap.positionMs)
                val uriEsc = escapeXml(snap.currentUri.ifBlank { lastSetUri })
                soapEnvelope(
                    svc, "GetPositionInfoResponse",
                    "<Track>1</Track>" +
                        "<TrackDuration>$durStr</TrackDuration>" +
                        "<TrackMetaData></TrackMetaData>" +
                        "<TrackURI>$uriEsc</TrackURI>" +
                        "<RelTime>$posStr</RelTime>" +
                        "<AbsTime>$posStr</AbsTime>" +
                        "<RelCount>2147483647</RelCount>" +
                        "<AbsCount>2147483647</AbsCount>"
                )
            }
            "GetMediaInfo" -> {
                val snap = callbacks.getSnapshot()
                val durStr = formatMsToHms(snap.durationMs)
                val uriEsc = escapeXml(snap.currentUri.ifBlank { lastSetUri })
                soapEnvelope(
                    svc, "GetMediaInfoResponse",
                    "<NrTracks>1</NrTracks>" +
                        "<MediaDuration>$durStr</MediaDuration>" +
                        "<CurrentURI>$uriEsc</CurrentURI>" +
                        "<CurrentURIMetaData></CurrentURIMetaData>" +
                        "<NextURI></NextURI><NextURIMetaData></NextURIMetaData>" +
                        "<PlayMedium>NETWORK</PlayMedium><RecordMedium>NOT_IMPLEMENTED</RecordMedium>" +
                        "<WriteStatus>NOT_IMPLEMENTED</WriteStatus>"
                )
            }
            "GetDeviceCapabilities" -> soapEnvelope(
                svc, "GetDeviceCapabilitiesResponse",
                "<PlayMedia>NETWORK</PlayMedia><RecMedia>NOT_IMPLEMENTED</RecMedia><RecQualityModes>NOT_IMPLEMENTED</RecQualityModes>"
            )
            "GetTransportSettings" -> soapEnvelope(
                svc, "GetTransportSettingsResponse",
                "<PlayMode>NORMAL</PlayMode><RecQualityMode>NOT_IMPLEMENTED</RecQualityMode>"
            )
            else -> soapEnvelope(svc, sanitizeSoapTagName(action), "")
        }
    }

    private fun handleRenderingControlAction(action: String, body: String): String {
        val svc = "urn:schemas-upnp-org:service:RenderingControl:1"
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val maxVol = (am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15).coerceAtLeast(1)
        val curVol = am?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 8
        return when (action) {
            "GetVolume" -> {
                val pct = ((curVol * 100f) / maxVol).toInt().coerceIn(0, 100)
                soapEnvelope(svc, "GetVolumeResponse", "<CurrentVolume>$pct</CurrentVolume>")
            }
            "SetVolume" -> {
                val desired = extractXmlTagPull(body, "DesiredVolume")?.trim()?.toIntOrNull()?.coerceIn(0, 100)
                if (desired != null && am != null) {
                    val target = ((desired * maxVol) / 100f).toInt().coerceIn(0, maxVol)
                    runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0) }
                }
                soapEnvelope(svc, "SetVolumeResponse", "")
            }
            "GetMute" -> {
                val muted = am?.isStreamMute(AudioManager.STREAM_MUSIC) == true || curVol == 0
                soapEnvelope(svc, "GetMuteResponse", "<CurrentMute>${if (muted) "1" else "0"}</CurrentMute>")
            }
            "SetMute" -> {
                val desired = extractXmlTagPull(body, "DesiredMute")?.trim()
                if (desired != null && am != null) {
                    val mute = desired == "1" || desired.equals("true", ignoreCase = true)
                    runCatching {
                        am.adjustStreamVolume(
                            AudioManager.STREAM_MUSIC,
                            if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE,
                            0
                        )
                    }
                }
                soapEnvelope(svc, "SetMuteResponse", "")
            }
            else -> soapEnvelope(svc, sanitizeSoapTagName(action), "")
        }
    }

    private fun handleConnectionManagerAction(action: String): String {
        val svc = "urn:schemas-upnp-org:service:ConnectionManager:1"
        return when (action) {
            "GetProtocolInfo" -> soapEnvelope(
                svc, "GetProtocolInfoResponse",
                "<Source></Source><Sink>http-get:*:video/mp4:*,http-get:*:application/vnd.apple.mpegurl:*,http-get:*:video/*:*,http-get:*:audio/*:*,http-get:*:*:*</Sink>"
            )
            "GetCurrentConnectionIDs" -> soapEnvelope(svc, "GetCurrentConnectionIDsResponse", "<ConnectionIDs>0</ConnectionIDs>")
            else -> soapEnvelope(svc, sanitizeSoapTagName(action), "")
        }
    }

    private fun soapEnvelope(serviceType: String, responseTag: String, innerXml: String): String =
        """<?xml version="1.0" encoding="utf-8"?>""" +
            """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">""" +
            """<s:Body><u:$responseTag xmlns:u="$serviceType">$innerXml</u:$responseTag></s:Body></s:Envelope>"""

    private fun writeXmlResponse(out: java.io.OutputStream, xml: String) {
        val bytes = xml.toByteArray(StandardCharsets.UTF_8)
        val header = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: text/xml; charset=\"utf-8\"\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "EXT:\r\n" +
            "Server: $SERVER_HEADER\r\n" +
            "Connection: close\r\n\r\n"
        out.write(header.toByteArray(StandardCharsets.UTF_8))
        out.write(bytes)
    }

    private fun buildDeviceDescriptionXml(): String = """<?xml version="1.0" encoding="utf-8"?>
<root xmlns="urn:schemas-upnp-org:device-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <device>
    <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
    <friendlyName>${escapeXml(friendlyName)}</friendlyName>
    <manufacturer>Onda</manufacturer>
    <modelName>Onda</modelName>
    <modelNumber>${escapeXml(BuildConfig.VERSION_NAME)}</modelNumber>
    <UDN>$udn</UDN>
    <serviceList>
      <service>
        <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
        <serviceId>urn:upnp-org:serviceId:AVTransport</serviceId>
        <SCPDURL>/AVTransport.xml</SCPDURL>
        <controlURL>/upnp/control/AVTransport1</controlURL>
        <eventSubURL>/upnp/event/AVTransport1</eventSubURL>
      </service>
      <service>
        <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
        <serviceId>urn:upnp-org:serviceId:RenderingControl</serviceId>
        <SCPDURL>/RenderingControl.xml</SCPDURL>
        <controlURL>/upnp/control/RenderingControl1</controlURL>
        <eventSubURL>/upnp/event/RenderingControl1</eventSubURL>
      </service>
      <service>
        <serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType>
        <serviceId>urn:upnp-org:serviceId:ConnectionManager</serviceId>
        <SCPDURL>/ConnectionManager.xml</SCPDURL>
        <controlURL>/upnp/control/ConnectionManager1</controlURL>
        <eventSubURL>/upnp/event/ConnectionManager1</eventSubURL>
      </service>
    </serviceList>
  </device>
</root>"""

    private fun extractHeader(packet: String, name: String): String? {
        for (line in packet.split("\r\n", "\n")) {
            val idx = line.indexOf(':')
            if (idx > 0 && line.substring(0, idx).trim().equals(name, ignoreCase = true)) {
                return line.substring(idx + 1).trim()
            }
        }
        return null
    }
}

private const val ONDA_AV_TRANSPORT_SCPD = """<?xml version="1.0" encoding="utf-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList>
    <action><name>SetAVTransportURI</name></action>
    <action><name>Play</name></action>
    <action><name>Pause</name></action>
    <action><name>Stop</name></action>
    <action><name>Seek</name></action>
    <action><name>GetTransportInfo</name></action>
    <action><name>GetPositionInfo</name></action>
    <action><name>GetMediaInfo</name></action>
    <action><name>GetDeviceCapabilities</name></action>
    <action><name>GetTransportSettings</name></action>
  </actionList>
</scpd>"""

private const val ONDA_RENDERING_CONTROL_SCPD = """<?xml version="1.0" encoding="utf-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList>
    <action><name>GetVolume</name></action>
    <action><name>SetVolume</name></action>
    <action><name>GetMute</name></action>
    <action><name>SetMute</name></action>
  </actionList>
</scpd>"""

private const val ONDA_CONNECTION_MANAGER_SCPD = """<?xml version="1.0" encoding="utf-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList>
    <action><name>GetProtocolInfo</name></action>
    <action><name>GetCurrentConnectionIDs</name></action>
  </actionList>
</scpd>"""
