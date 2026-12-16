package com.poixtig.onda.player

import com.poixtig.onda.data.api.BiliApiClient
import com.poixtig.onda.data.api.BiliWbiSigner
import com.poixtig.onda.diag.OndaDiagnostics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater

data class BiliLiveDanmakuMsg(
    val id: String,
    val user: String,
    val text: String,
    val colorRgb: Int = 0xFFFFFF,
    val timestampMs: Long = System.currentTimeMillis()
)

class BiliLiveDanmakuClient(
    private val httpClient: OkHttpClient,
    private val scope: CoroutineScope,
    private val cookieProvider: () -> String,
    private val uidProvider: () -> Long = { 0L },
    private val buvidProvider: () -> String = { "" },
    private val onMessage: (BiliLiveDanmakuMsg) -> Unit
) {
    private var ws: WebSocket? = null
    private var mainJob: Job? = null
    private var heartbeatJob: Job? = null
    private var pollJob: Job? = null
    private var reconnectJob: Job? = null
    @Volatile private var reconnectAttempt = 0
    @Volatile private var wsConnected = false
    @Volatile private var activeRoomId = 0L
    private val sessionGen = java.util.concurrent.atomic.AtomicInteger(0)
    private val seenKeys = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    private var lastEmitMs = 0L
    private var emitBucketCount = 0

    @Synchronized
    fun start(roomId: Long) {
        if (roomId <= 0L) { stop(); return }
        if (roomId == activeRoomId && (mainJob?.isActive == true || wsConnected || ws != null)) return
        stop()
        activeRoomId = roomId
        val gen = sessionGen.incrementAndGet()
        seenKeys.clear()
        mainJob = scope.launch(Dispatchers.IO) {
            if (sessionGen.get() != gen) return@launch
            // 1. Instant initial history fill so chat is never empty on room entry
            fetchHistoryOnce(roomId)

            // 2. Connect real-time WebSocket (protover=2 zlib)
            val info = fetchDanmuInfo(roomId)
            if (info != null && isActive) {
                connectWebSocket(roomId, info.first, info.second, gen)
            }

            // 3. Lightweight fallback poller (only polls HTTP history if WS is disconnected)
            pollJob = scope.launch(Dispatchers.IO) {
                delay(3_500L)
                while (isActive) {
                    if (!wsConnected) {
                        fetchHistoryOnce(roomId)
                    }
                    delay(3_000L)
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        sessionGen.incrementAndGet()
        activeRoomId = 0L
        wsConnected = false
        reconnectAttempt = 0
        reconnectJob?.cancel(); reconnectJob = null
        heartbeatJob?.cancel(); heartbeatJob = null
        pollJob?.cancel(); pollJob = null
        mainJob?.cancel(); mainJob = null
        val oldWs = ws
        ws = null
        runCatching { oldWs?.close(1000, "leave") }
        runCatching { oldWs?.cancel() }
    }

    private fun emitThrottled(msg: BiliLiveDanmakuMsg) {
        if (msg.text.isBlank()) return
        val dedup = "${msg.user}|${msg.text}|${msg.timestampMs / 2_000L}"
        if (!seenKeys.add(dedup)) return
        if (seenKeys.size > 300) {
            val keep = seenKeys.toList().takeLast(120)
            seenKeys.clear()
            seenKeys.addAll(keep)
        }
        val now = System.currentTimeMillis()
        if (now - lastEmitMs >= 1_000L) {
            lastEmitMs = now
            emitBucketCount = 0
        }
        if (emitBucketCount >= 4) return
        emitBucketCount++
        onMessage(msg)
    }

    private fun fetchHistoryOnce(roomId: Long) {
        runCatching {
            val req = Request.Builder()
                .url("https://api.live.bilibili.com/xlive/web-room/v1/dM/gethistory?roomid=$roomId")
                .header("User-Agent", BiliApiClient.USER_AGENT)
                .header("Referer", "https://live.bilibili.com/$roomId")
                .apply {
                    val ck = cookieProvider()
                    if (ck.isNotBlank()) header("Cookie", ck)
                }
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return
                val root = JSONObject(resp.body?.string().orEmpty())
                val arr = root.optJSONObject("data")?.optJSONArray("room")
                OndaDiagnostics.log("LiveDM", "History room=$roomId http=${resp.code} count=${arr?.length() ?: -1}")
                if (arr == null) return
                val startIdx = (arr.length() - 10).coerceAtLeast(0)
                for (i in startIdx until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val text = o.optString("text").trim()
                    val user = o.optString("nickname").trim()
                    val ts = o.optString("timeline")
                    if (text.isNotBlank()) {
                        emitThrottled(
                            BiliLiveDanmakuMsg(
                                id = "h_${roomId}_${i}_$ts",
                                user = user,
                                text = text,
                                colorRgb = 0xFFFFFF
                            )
                        )
                    }
                }
            }
        }
    }

    private fun fetchDanmuInfo(roomId: Long): Pair<String, String>? = runCatching {
        val q = if (BiliWbiSigner.hasValidKey()) {
            BiliWbiSigner.signQuery(mapOf("id" to roomId.toString(), "type" to "0"))
        } else {
            "id=$roomId&type=0"
        }
        val req = Request.Builder()
            .url("https://api.live.bilibili.com/xlive/web-room/v1/index/getDanmuInfo?$q")
            .header("User-Agent", BiliApiClient.USER_AGENT)
            .header("Referer", "https://live.bilibili.com/$roomId")
            .apply {
                val ck = cookieProvider()
                if (ck.isNotBlank()) header("Cookie", ck)
            }
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val root = JSONObject(raw)
            val code = root.optInt("code", -1)
            val data = root.optJSONObject("data")
            if (!resp.isSuccessful || data == null) {
                OndaDiagnostics.log("LiveDM", "getDanmuInfo fail room=$roomId http=${resp.code} code=$code")
                return@runCatching null
            }
            val token = data.optString("token")
            val hosts = data.optJSONArray("host_list")
            val hostObj = hosts?.optJSONObject(0)
            val host = hostObj?.optString("host").orEmpty().ifBlank { "broadcastlv.chat.bilibili.com" }
            val wssPort = hostObj?.optInt("wss_port", 443) ?: 443
            OndaDiagnostics.log("LiveDM", "getDanmuInfo ok room=$roomId host=$host:$wssPort hasToken=${token.isNotBlank()}")
            "wss://$host:$wssPort/sub" to token
        }
    }.getOrNull()

    private fun connectWebSocket(roomId: Long, wsUrl: String, token: String, gen: Int) {
        val req = Request.Builder()
            .url(wsUrl)
            .header("User-Agent", BiliApiClient.USER_AGENT)
            .header("Origin", "https://live.bilibili.com")
            .build()
        ws = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (sessionGen.get() != gen || activeRoomId != roomId) {
                    runCatching { webSocket.close(1000, "stale") }
                    return
                }
                reconnectAttempt = 0
                wsConnected = true
                OndaDiagnostics.log("LiveDM", "WS connected room=$roomId")
                val realUid = uidProvider().coerceAtLeast(0L)
                val realBuvid = buvidProvider()
                val authJson = JSONObject().apply {
                    put("uid", realUid)
                    put("roomid", roomId)
                    put("protover", 2)
                    put("platform", "web")
                    put("type", 2)
                    if (realBuvid.isNotBlank()) put("buvid", realBuvid)
                    if (token.isNotBlank()) put("key", token)
                }.toString()
                webSocket.send(buildPacket(7, authJson.toByteArray(Charsets.UTF_8)).toByteString())
                heartbeatJob?.cancel()
                heartbeatJob = scope.launch(Dispatchers.IO) {
                    while (isActive && wsConnected) {
                        delay(28_000L)
                        runCatching { webSocket.send(buildPacket(2, "[object Object]".toByteArray(Charsets.UTF_8)).toByteString()) }
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val msgs = parseLivePackets(bytes.toByteArray())
                for (m in msgs) emitThrottled(m)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                wsConnected = false
                OndaDiagnostics.log("LiveDM", "WS fail ${t.javaClass.simpleName}: ${t.message?.take(60)}")
                scheduleReconnect(roomId, gen)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                wsConnected = false
                if (code != 1000) scheduleReconnect(roomId, gen)
            }
        })
    }

    private fun scheduleReconnect(roomId: Long, gen: Int) {
        if (sessionGen.get() != gen || activeRoomId != roomId) return
        if (reconnectJob?.isActive == true) return
        val attempt = reconnectAttempt++
        val backoffMs = computeReconnectBackoffMs(attempt)
        reconnectJob = scope.launch(Dispatchers.IO) {
            delay(backoffMs)
            if (!isActive || sessionGen.get() != gen || activeRoomId != roomId || wsConnected) return@launch
            val info = fetchDanmuInfo(roomId) ?: return@launch
            if (!isActive || sessionGen.get() != gen || activeRoomId != roomId) return@launch
            OndaDiagnostics.log("LiveDM", "WS reconnecting room=$roomId attempt=${attempt + 1} delay=${backoffMs}ms")
            connectWebSocket(roomId, info.first, info.second, gen)
        }
    }

    companion object {
        fun computeReconnectBackoffMs(attempt: Int): Long {
            val shift = attempt.coerceIn(0, 4)
            return (2_000L shl shift).coerceAtMost(30_000L)
        }
        fun buildPacket(operation: Int, body: ByteArray, protoVer: Int = 1): ByteArray {
            val totalLen = 16 + body.size
            val buf = ByteBuffer.allocate(totalLen).order(ByteOrder.BIG_ENDIAN)
            buf.putInt(totalLen)
            buf.putShort(16)
            buf.putShort(protoVer.toShort())
            buf.putInt(operation)
            buf.putInt(1)
            buf.put(body)
            return buf.array()
        }

        fun extractJsonPayloads(data: ByteArray): List<String> {
            val out = ArrayList<String>()
            extractPayloadsInto(data, out, depth = 0)
            return out
        }

        private fun extractPayloadsInto(data: ByteArray, out: MutableList<String>, depth: Int) {
            if (depth > 3 || data.size < 16) return
            var offset = 0
            while (offset + 16 <= data.size) {
                val buf = ByteBuffer.wrap(data, offset, 16).order(ByteOrder.BIG_ENDIAN)
                val packetLen = buf.int
                val headerLen = buf.short.toInt() and 0xFFFF
                val protoVer = buf.short.toInt() and 0xFFFF
                val op = buf.int
                buf.int
                if (packetLen < headerLen || headerLen < 16 || offset + packetLen > data.size) break
                val bodyStart = offset + headerLen
                val bodyLen = packetLen - headerLen
                if (op == 5 && bodyLen > 0) {
                    val body = data.copyOfRange(bodyStart, bodyStart + bodyLen)
                    when (protoVer) {
                        2 -> inflateZlib(body)?.let { extractPayloadsInto(it, out, depth + 1) }
                        0, 1 -> out.add(String(body, Charsets.UTF_8))
                    }
                }
                offset += packetLen
            }
        }

        fun parseLivePackets(data: ByteArray): List<BiliLiveDanmakuMsg> =
            extractJsonPayloads(data).mapNotNull { parseDanmuJson(it) }

        private fun inflateZlib(input: ByteArray): ByteArray? = runCatching {
            val inflater = Inflater()
            inflater.setInput(input)
            val baos = ByteArrayOutputStream(input.size * 2)
            val tmp = ByteArray(4096)
            while (!inflater.finished()) {
                val n = inflater.inflate(tmp)
                if (n <= 0) break
                baos.write(tmp, 0, n)
            }
            inflater.end()
            baos.toByteArray()
        }.getOrNull()

        private fun parseDanmuJson(raw: String): BiliLiveDanmakuMsg? = runCatching {
            val obj = JSONObject(raw)
            val cmd = obj.optString("cmd")
            if (!cmd.startsWith("DANMU_MSG")) return@runCatching null
            val info = obj.optJSONArray("info") ?: return@runCatching null
            val text = info.optString(1).trim()
            if (text.isBlank()) return@runCatching null
            val userArr = info.optJSONArray(2)
            val user = userArr?.optString(1).orEmpty().trim()
            val metaArr = info.optJSONArray(0)
            val color = metaArr?.optInt(3, 0xFFFFFF) ?: 0xFFFFFF
            BiliLiveDanmakuMsg(
                id = "ws_${System.nanoTime()}",
                user = user,
                text = text,
                colorRgb = if (color > 0) color else 0xFFFFFF
            )
        }.getOrNull()
    }
}
