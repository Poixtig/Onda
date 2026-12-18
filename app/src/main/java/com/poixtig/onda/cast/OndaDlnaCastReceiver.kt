package com.poixtig.onda.cast

import android.content.Context
import android.media.AudioManager
import android.net.wifi.WifiManager
import com.poixtig.onda.diag.OndaDiagnostics
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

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
    companion object {
        private const val SSDP_ADDR = "239.255.255.250"
        private const val SSDP_PORT = 1900
        private const val DEVICE_UUID = "6272696f-7476-4d65-6469-6152656e6465"
        private const val UDN = "uuid:$DEVICE_UUID"
        private const val SERVER_HEADER = "Linux/4.19 UPnP/1.0 OndaTV/1.3"
        private val SUPPORTED_TARGETS = listOf(
            "upnp:rootdevice",
            UDN,
            "urn:schemas-upnp-org:device:MediaRenderer:1",
            "urn:schemas-upnp-org:service:AVTransport:1",
            "urn:schemas-upnp-org:service:RenderingControl:1",
            "urn:schemas-upnp-org:service:ConnectionManager:1"
        )
    }

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var multicastSocket: MulticastSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private val lifecycleLock = Any()
    @Volatile private var announcerThread: Thread? = null
    private val ioPool = Executors.newFixedThreadPool(6) { r ->
        Thread(r, "onda-dlna").apply { isDaemon = true }
    }

    @Volatile var boundPort: Int = 0
        private set
    @Volatile var boundIp: String = ""
        private set
    @Volatile private var lastSetUri: String = ""

    fun isRunning(): Boolean = running.get()

    fun statusSummary(): String {
        if (!running.get()) return "已关闭"
        val ip = boundIp.ifBlank { findLanIpv4() }
        return if (ip.isNotBlank() && boundPort > 0) "待机中 ($ip)" else "等待局域网"
    }

    fun start() {
        synchronized(lifecycleLock) {
            if (!running.compareAndSet(false, true)) return
        }
        ioPool.execute {
            synchronized(lifecycleLock) {
                if (!running.get()) return@execute
            }
            try {
                val ss = runCatching { ServerSocket(49153) }.getOrElse { ServerSocket(0) }
                ss.reuseAddress = true
                serverSocket = ss
                boundPort = ss.localPort
                boundIp = findLanIpv4()

                runCatching {
                    val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    multicastLock = wm?.createMulticastLock("onda_dlna_ssdp")?.apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                }

                OndaDiagnostics.log("DLNA", "Started friendly='$friendlyName' ip=$boundIp port=$boundPort")
                ioPool.execute { runHttpLoop(ss) }
                ioPool.execute { runSsdpLoop() }
                ioPool.execute { runAliveAnnouncer() }
            } catch (e: Exception) {
                OndaDiagnostics.log("DLNA", "Start failed: ${e.javaClass.simpleName}: ${e.message}")
                stop()
            }
        }
    }

    fun stop() {
        synchronized(lifecycleLock) {
            if (!running.compareAndSet(true, false)) return
            announcerThread?.interrupt()
            announcerThread = null
            val ms = multicastSocket; multicastSocket = null
            val ss = serverSocket; serverSocket = null
            val ml = multicastLock; multicastLock = null
            val prevPort = boundPort
            boundPort = 0
            runCatching { ms?.close() }
            runCatching { ss?.close() }
            runCatching { if (ml?.isHeld == true) ml.release() }
            runCatching {
                if (!ioPool.isShutdown) {
                    ioPool.execute {
                        runCatching { sendSsdpNotify("ssdp:byebye", prevPort) }
                    }
                }
            }
            OndaDiagnostics.log("DLNA", "Stopped")
        }
    }

    fun shutdown() {
        stop()
        runCatching { ioPool.shutdown() }
    }

    private fun runAliveAnnouncer() {
        announcerThread = Thread.currentThread()
        while (running.get()) {
            val ip = findLanIpv4()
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
        val ip = boundIp.ifBlank { findLanIpv4() }
        val port = portOverride
        if (ip.isBlank() || port <= 0) return
        val location = "http://$ip:$port/description.xml"
        val group = InetAddress.getByName(SSDP_ADDR)
        DatagramSocket().use { sock ->
            for (nt in SUPPORTED_TARGETS) {
                val usn = if (nt == UDN) UDN else "$UDN::$nt"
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

    private fun runSsdpLoop() {
        var ms: MulticastSocket? = null
        try {
            ms = MulticastSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(SSDP_PORT))
                joinGroup(InetAddress.getByName(SSDP_ADDR))
            }
            multicastSocket = ms
            val buf = ByteArray(4096)
            while (running.get()) {
                val pkt = DatagramPacket(buf, buf.size)
                ms.receive(pkt)
                val text = String(pkt.data, pkt.offset, pkt.length, StandardCharsets.UTF_8)
                if (!text.startsWith("M-SEARCH", ignoreCase = true)) continue
                val st = extractHeader(text, "ST") ?: continue
                if (st.equals("ssdp:all", ignoreCase = true) ||
                    SUPPORTED_TARGETS.any { it.equals(st, ignoreCase = true) }
                ) {
                    val replyTarget = if (st.equals("ssdp:all", ignoreCase = true)) {
                        "urn:schemas-upnp-org:device:MediaRenderer:1"
                    } else st
                    replyToSearch(pkt.address, pkt.port, replyTarget)
                }
            }
        } catch (e: Exception) {
            if (running.get()) {
                OndaDiagnostics.log("DLNA", "SSDP loop err: ${e.javaClass.simpleName}: ${e.message}")
            }
        } finally {
            runCatching { ms?.close() }
        }
    }

    private fun replyToSearch(destAddr: InetAddress, destPort: Int, st: String) {
        val ip = findLanIpv4().ifBlank { boundIp }
        val port = boundPort
        if (ip.isBlank() || port <= 0) return
        boundIp = ip
        val location = "http://$ip:$port/description.xml"
        val usn = if (st == UDN) UDN else "$UDN::$st"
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

    private fun runHttpLoop(ss: ServerSocket) {
        while (running.get() && !ss.isClosed) {
            try {
                val client = ss.accept()
                ioPool.execute { handleHttpClient(client) }
            } catch (e: Exception) {
                if (running.get()) {
                    OndaDiagnostics.log("DLNA", "HTTP accept err: ${e.message}")
                }
            }
        }
    }

    private fun handleHttpClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 5_000
            val input = BufferedInputStream(s.getInputStream())
            val headerBytes = ByteArrayOutputStream()
            var prev3 = 0; var prev2 = 0; var prev1 = 0
            while (headerBytes.size() < 16_384) {
                val b = input.read()
                if (b == -1) break
                headerBytes.write(b)
                if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) break
                prev3 = prev2; prev2 = prev1; prev1 = b
            }
            val headerStr = headerBytes.toString("UTF-8")
            val lines = headerStr.split("\r\n")
            val reqLine = lines.firstOrNull().orEmpty()
            val parts = reqLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase(Locale.US)
            val path = parts[1].substringBefore('?')

            val headers = HashMap<String, String>()
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0) {
                    headers[lines[i].substring(0, idx).trim().lowercase(Locale.US)] =
                        lines[i].substring(idx + 1).trim()
                }
            }
            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 262_144) ?: 0
            val bodyBytes = ByteArray(contentLength)
            var readTotal = 0
            while (readTotal < contentLength) {
                val n = input.read(bodyBytes, readTotal, contentLength - readTotal)
                if (n <= 0) break
                readTotal += n
            }
            val body = String(bodyBytes, 0, readTotal, StandardCharsets.UTF_8)

            val out = s.getOutputStream()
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

    private fun handleAvTransportAction(action: String, body: String): String {
        val svc = "urn:schemas-upnp-org:service:AVTransport:1"
        val snap = callbacks.getSnapshot()
        return when (action) {
            "SetAVTransportURI" -> {
                val uri = unescapeXml(extractXmlTag(body, "CurrentURI").orEmpty()).trim()
                val rawMeta = unescapeXml(extractXmlTag(body, "CurrentURIMetaData").orEmpty())
                val title = unescapeXml(extractXmlTag(rawMeta, "dc:title") ?: extractXmlTag(rawMeta, "title") ?: "").trim()
                if (uri.isNotBlank()) {
                    lastSetUri = uri
                    OndaDiagnostics.log("DLNA", "SetAVTransportURI title='${title.take(30)}' uri=${uri.take(80)}")
                    callbacks.onSetMediaUri(uri, title)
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
                val target = extractXmlTag(body, "Target").orEmpty().trim()
                val ms = parseHmsToMs(target)
                if (ms >= 0L) {
                    OndaDiagnostics.log("DLNA", "Seek target=$target (${ms}ms)")
                    callbacks.onSeek(ms)
                }
                soapEnvelope(svc, "SeekResponse", "")
            }
            "GetTransportInfo" -> {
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
            else -> soapEnvelope(svc, "${action.ifBlank { "Action" }}Response", "")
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
                val desired = extractXmlTag(body, "DesiredVolume")?.toIntOrNull()?.coerceIn(0, 100)
                if (desired != null && am != null) {
                    val target = ((desired * maxVol) / 100f).toInt().coerceIn(0, maxVol)
                    runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0) }
                }
                soapEnvelope(svc, "SetVolumeResponse", "")
            }
            "GetMute" -> soapEnvelope(svc, "GetMuteResponse", "<CurrentMute>${if (curVol == 0) "1" else "0"}</CurrentMute>")
            "SetMute" -> {
                val desired = extractXmlTag(body, "DesiredMute")?.trim()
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
            else -> soapEnvelope(svc, "${action.ifBlank { "Action" }}Response", "")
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
            else -> soapEnvelope(svc, "${action.ifBlank { "Action" }}Response", "")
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
    <modelNumber>1.3</modelNumber>
    <UDN>$UDN</UDN>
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

    private fun findLanIpv4(): String = runCatching {
        val candidates = mutableListOf<Pair<String, String>>()
        val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching ""
        while (ifaces.hasMoreElements()) {
            val ni = ifaces.nextElement()
            if (!ni.isUp || ni.isLoopback) continue
            val addrs = ni.inetAddresses
            while (addrs.hasMoreElements()) {
                val a = addrs.nextElement()
                if (a is Inet4Address && !a.isLoopbackAddress && a.isSiteLocalAddress) {
                    candidates.add(ni.name to a.hostAddress.orEmpty())
                }
            }
        }
        candidates.firstOrNull { it.first.startsWith("wlan") || it.first.startsWith("eth") }?.second
            ?: candidates.firstOrNull()?.second.orEmpty()
    }.getOrDefault("")

    private fun extractHeader(packet: String, name: String): String? {
        for (line in packet.split("\r\n", "\n")) {
            val idx = line.indexOf(':')
            if (idx > 0 && line.substring(0, idx).trim().equals(name, ignoreCase = true)) {
                return line.substring(idx + 1).trim()
            }
        }
        return null
    }

    private fun extractXmlTag(xml: String, tag: String): String? {
        val pattern = Regex("<(?:[\\w-]+:)?${Regex.escape(tag)}(?:\\s[^>]*)?>(.*?)</(?:[\\w-]+:)?${Regex.escape(tag)}>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        return pattern.find(xml)?.groupValues?.getOrNull(1)
    }

    private fun unescapeXml(s: String): String = s
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&apos;", "'")

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    private fun formatMsToHms(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L) / 1000L)
        return String.format(Locale.US, "%02d:%02d:%02d", totalSec / 3600L, (totalSec % 3600L) / 60L, totalSec % 60L)
    }

    private fun parseHmsToMs(hms: String): Long {
        val parts = hms.substringBefore('.').split(":")
        if (parts.size != 3) return -1L
        val h = parts[0].toLongOrNull() ?: return -1L
        val m = parts[1].toLongOrNull() ?: return -1L
        val s = parts[2].toLongOrNull() ?: return -1L
        return (h * 3600L + m * 60L + s) * 1000L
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
