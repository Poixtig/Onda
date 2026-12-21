package com.poixtig.onda.player

import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF
import android.util.Base64
import androidx.core.graphics.PathParser
import com.poixtig.onda.data.api.BiliApiClient
import com.poixtig.onda.data.api.BiliWbiSigner
import com.poixtig.onda.diag.OndaDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream

object BiliWebMaskRepo {
    suspend fun fetchMaskUrl(
        client: OkHttpClient,
        aid: Long,
        cid: Long,
        cookieHeader: String = "",
        bvid: String = ""
    ): String? = withContext(Dispatchers.IO) {
        if ((aid <= 0L && bvid.isBlank()) || cid <= 0L) return@withContext null
        val params = LinkedHashMap<String, String>()
        if (bvid.isNotBlank()) params["bvid"] = bvid
        if (aid > 0L) params["aid"] = aid.toString()
        params["cid"] = cid.toString()

        val urls = buildList {
            if (BiliWbiSigner.hasValidKey()) {
                add("https://api.bilibili.com/x/player/wbi/v2?${BiliWbiSigner.signQuery(params)}")
            }
            val plain = params.entries.joinToString("&") { "${it.key}=${it.value}" }
            add("https://api.bilibili.com/x/player/v2?$plain")
        }

        for (url in urls) {
            val found = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", BiliApiClient.USER_AGENT)
                    .header("Referer", BiliApiClient.REFERER)
                    .apply { if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader) }
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val root = JSONObject(resp.body?.string().orEmpty())
                    val dmMask = root.optJSONObject("data")?.optJSONObject("dm_mask") ?: return@use null
                    val raw = dmMask.optString("mask_url").trim()
                    if (raw.isBlank()) return@use null
                    val full = if (raw.startsWith("//")) "https:$raw" else raw
                    OndaDiagnostics.log("WebMask", "Found mask cid=$cid fps=${dmMask.optInt("fps", 0)} wbi=${url.contains("/wbi/")}")
                    full
                }
            }.getOrNull()
            if (!found.isNullOrBlank()) return@withContext found
        }
        OndaDiagnostics.log("WebMask", "No mask_url for cid=$cid bvid=$bvid")
        null
    }
}

class BiliWebMaskSession(
    private val client: OkHttpClient,
    private val maskUrl: String
) {
    private data class SegIndex(val timeMs: Long, val offset: Long)
    private class MaskFrame(val ptsMs: Long, val svgBytes: ByteArray)

    private val loadMutex = Mutex()
    @Volatile private var entries: List<SegIndex> = emptyList()
    @Volatile private var totalBytes: Long = -1L
    @Volatile private var cleared = false

    // Bounded to 2 segments for 32-bit TV heap safety; stores decoded UTF-8 SVG bytes instead of Base64 strings.
    private val segCache = LinkedHashMap<Int, List<MaskFrame>>(4, 0.75f, true)

    // Background SVG decode cache so onDraw() never runs Regex / PathParser / Path.op on the UI thread.
    @Volatile private var lastDecodedPts = -1L
    @Volatile private var lastDecodedW = 0f
    @Volatile private var lastDecodedH = 0f
    @Volatile private var lastPath: Path? = null
    @Volatile private var pendingDecodePts = -1L
    @Volatile private var sessionGen = 0
    private val lastVideoRect = RectF()
    private val decodeExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "onda-webmask-dec").apply { isDaemon = true }
    }

    suspend fun initIndex(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val (firstChunk, total) = fetchRange(0L, 4095L) ?: return@runCatching false
            if (firstChunk.size < 16) return@runCatching false
            if (firstChunk[0].toInt() != 'M'.code || firstChunk[1].toInt() != 'A'.code ||
                firstChunk[2].toInt() != 'S'.code || firstChunk[3].toInt() != 'K'.code
            ) return@runCatching false

            val bb = ByteBuffer.wrap(firstChunk).order(ByteOrder.BIG_ENDIAN)
            bb.position(4)
            val version = bb.int
            val tag = bb.int
            val count = bb.int
            if (count <= 0 || count > 2000) return@runCatching false
            if (tag != 1) {
                OndaDiagnostics.log("WebMask", "Skip unsupported mask tag=$tag ver=$version")
                return@runCatching false
            }
            if (total > MAX_MASK_FILE_BYTES) {
                OndaDiagnostics.log("WebMask", "Skip large mask totalBytes=$total")
                return@runCatching false
            }

            val needed = 16 + count * 16
            val hdrBytes = if (firstChunk.size >= needed) {
                firstChunk
            } else {
                fetchRange(0L, needed.toLong() - 1L)?.first ?: return@runCatching false
            }
            if (hdrBytes.size < needed) return@runCatching false

            val hb = ByteBuffer.wrap(hdrBytes).order(ByteOrder.BIG_ENDIAN)
            hb.position(16)
            val list = ArrayList<SegIndex>(count)
            for (i in 0 until count) {
                val tMs = hb.long
                val off = hb.long
                list.add(SegIndex(tMs, off))
            }
            if (cleared) return@runCatching false
            entries = list
            totalBytes = total
            OndaDiagnostics.log("WebMask", "Index ready ver=$version tag=$tag entries=$count totalBytes=$total")
            true
        }.getOrDefault(false)
    }

    suspend fun ensureSegmentFor(posMs: Long) {
        val list = entries
        if (cleared || list.isEmpty()) return
        val idx = findSegIndex(list, posMs)
        if (idx < 0) return
        loadSegmentIfNeeded(idx)
        if (idx + 1 < list.size && list[idx + 1].timeMs - posMs <= 2_500L) {
            loadSegmentIfNeeded(idx + 1)
        }
    }

    private suspend fun loadSegmentIfNeeded(idx: Int) = loadMutex.withLock {
        if (cleared) return@withLock
        val already = synchronized(segCache) { segCache.containsKey(idx) }
        if (already) return@withLock
        val list = entries
        if (idx !in list.indices) return@withLock
        val start = list[idx].offset
        val end = if (idx + 1 < list.size) list[idx + 1].offset - 1L else (totalBytes - 1L).coerceAtLeast(start)
        if (end < start) return@withLock

        withContext(Dispatchers.IO) {
            runCatching {
                val raw = fetchRangeGunzipCapped(start, end, MAX_SEG_RAW_BYTES) ?: return@runCatching
                val frames = parseSegmentFrames(raw)
                if (frames.isNotEmpty() && !cleared) {
                    synchronized(segCache) {
                        segCache[idx] = frames
                        while (segCache.size > 2) {
                            val eldest = segCache.keys.firstOrNull { it != idx } ?: break
                            segCache.remove(eldest)
                        }
                    }
                }
            }
        }
    }

    private fun parseSegmentFrames(raw: ByteArray): List<MaskFrame> {
        val out = ArrayList<MaskFrame>(160)
        val bb = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
        while (bb.remaining() >= 12) {
            val fLen = bb.int
            val pts = bb.long
            if (fLen <= 0 || fLen > bb.remaining()) break
            val buf = ByteArray(fLen)
            bb.get(buf)
            val txt = String(buf, Charsets.UTF_8)
            val b64Idx = txt.indexOf("base64,")
            if (b64Idx >= 0) {
                val decoded = runCatching { Base64.decode(txt.substring(b64Idx + 7), Base64.DEFAULT) }.getOrNull()
                if (decoded != null && decoded.isNotEmpty()) {
                    out.add(MaskFrame(pts, decoded))
                }
            }
        }
        return out
    }

    fun getMaskForTime(posMs: Long, canvasW: Float, canvasH: Float, outVideoRect: RectF): Path? {
        if (cleared || canvasW <= 1f || canvasH <= 1f) return null
        val list = entries
        if (list.isEmpty()) return null
        val segIdx = findSegIndex(list, posMs)
        val frames = synchronized(segCache) { segCache[segIdx] } ?: return null
        if (frames.isEmpty()) return null

        var lo = 0
        var hi = frames.size - 1
        var best = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (frames[mid].ptsMs <= posMs) {
                best = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        val frame = frames[best]
        val needsDecode = (lastDecodedW != canvasW || lastDecodedH != canvasH) ||
            (frame.ptsMs != lastDecodedPts && kotlin.math.abs(frame.ptsMs - lastDecodedPts) >= 100L)
        if (needsDecode && pendingDecodePts != frame.ptsMs) {
            pendingDecodePts = frame.ptsMs
            val gen = sessionGen
            val svgBytes = frame.svgBytes
            val targetPts = frame.ptsMs
            runCatching {
                decodeExecutor.execute {
                    if (cleared || gen != sessionGen) return@execute
                    val rectTmp = RectF()
                    val parsed = decodeSvgToPath(String(svgBytes, Charsets.UTF_8), canvasW, canvasH, rectTmp)
                    if (cleared || gen != sessionGen) return@execute
                    lastDecodedPts = targetPts
                    lastDecodedW = canvasW
                    lastDecodedH = canvasH
                    lastPath = parsed
                    if (parsed != null) {
                        synchronized(lastVideoRect) { lastVideoRect.set(rectTmp) }
                    }
                    pendingDecodePts = -1L
                }
            }.onFailure { pendingDecodePts = -1L }
        }
        val p = lastPath
        if (p != null) {
            synchronized(lastVideoRect) { outVideoRect.set(lastVideoRect) }
        }
        return p
    }

    /**
     * Decodes a Bilibili Web SVG mask frame into a DST_IN visibility Path:
     * - White area = danmaku visible; Black area = person silhouette (danmaku hidden).
     * - Handles <rect>, white+black <path>s, and single-color black silhouette <path>s.
     */
    private fun decodeSvgToPath(svg: String, canvasW: Float, canvasH: Float, outRect: RectF): Path? {
        return runCatching {
            val vb = VIEW_BOX_REGEX.find(svg)
            val vbW = vb?.groupValues?.get(1)?.toFloatOrNull()
                ?: WIDTH_REGEX.find(svg)?.groupValues?.get(1)?.toFloatOrNull()
                ?: return@runCatching null
            val vbH = vb?.groupValues?.get(2)?.toFloatOrNull()
                ?: HEIGHT_REGEX.find(svg)?.groupValues?.get(1)?.toFloatOrNull()
                ?: return@runCatching null
            if (vbW <= 0f || vbH <= 0f) return@runCatching null

            val whitePath = Path()
            val blackPath = Path()
            var whiteCount = 0
            var blackCount = 0

            for (m in RECT_TAG_REGEX.findAll(svg)) {
                val attrs = m.groupValues[1]
                val rx = X_ATTR_REGEX.find(attrs)?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
                val ry = Y_ATTR_REGEX.find(attrs)?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
                val rw = W_ATTR_REGEX.find(attrs)?.groupValues?.get(1)?.toFloatOrNull() ?: vbW
                val rh = H_ATTR_REGEX.find(attrs)?.groupValues?.get(1)?.toFloatOrNull() ?: vbH
                val fill = FILL_ATTR_REGEX.find(attrs)?.groupValues?.get(1).orEmpty()
                if (isWhiteFill(fill)) {
                    whitePath.addRect(rx, ry, rx + rw, ry + rh, Path.Direction.CW)
                    whiteCount++
                } else if (isBlackFill(fill)) {
                    blackPath.addRect(rx, ry, rx + rw, ry + rh, Path.Direction.CW)
                    blackCount++
                }
            }

            for (m in PATH_TAG_REGEX.findAll(svg)) {
                val attrs = m.groupValues[1]
                val d = D_ATTR_REGEX.find(attrs)?.groupValues?.get(1) ?: continue
                val fill = FILL_ATTR_REGEX.find(attrs)?.groupValues?.get(1).orEmpty()
                val sub = runCatching { PathParser.createPathFromPathData(d) }.getOrNull() ?: continue
                if (isWhiteFill(fill)) {
                    whitePath.addPath(sub); whiteCount++
                } else {
                    blackPath.addPath(sub); blackCount++
                }
            }
            if (whiteCount == 0 && blackCount == 0) return@runCatching null

            val mat = buildSvgTransformMatrix(svg)
            val srcRect = RectF(0f, 0f, vbW, vbH)
            val dstRect = RectF(0f, 0f, canvasW, canvasH)
            val fitMat = Matrix()
            fitMat.setRectToRect(srcRect, dstRect, Matrix.ScaleToFit.CENTER)
            fitMat.mapRect(outRect, srcRect)
            mat.postConcat(fitMat)

            when {
                whiteCount > 0 && blackCount == 0 -> {
                    whitePath.fillType = Path.FillType.EVEN_ODD
                    whitePath.transform(mat)
                    whitePath
                }
                whiteCount > 0 && blackCount > 0 -> {
                    whitePath.fillType = Path.FillType.EVEN_ODD
                    blackPath.fillType = Path.FillType.EVEN_ODD
                    whitePath.transform(mat)
                    blackPath.transform(mat)
                    Path().apply { op(whitePath, blackPath, Path.Op.DIFFERENCE) }
                }
                else -> {
                    val fullCanvasPath = Path().apply { addRect(0f, 0f, canvasW, canvasH, Path.Direction.CW) }
                    blackPath.fillType = Path.FillType.EVEN_ODD
                    blackPath.transform(mat)
                    Path().apply { op(fullCanvasPath, blackPath, Path.Op.DIFFERENCE) }
                }
            }
        }.getOrNull()
    }

    private fun findSegIndex(list: List<SegIndex>, posMs: Long): Int {
        var lo = 0
        var hi = list.size - 1
        var best = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (list[mid].timeMs <= posMs) {
                best = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return best
    }

    private fun fetchRange(start: Long, end: Long): Pair<ByteArray, Long>? {
        val req = Request.Builder()
            .url(maskUrl)
            .header("User-Agent", BiliApiClient.USER_AGENT)
            .header("Referer", BiliApiClient.REFERER)
            .header("Range", "bytes=$start-$end")
            .get()
            .build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 206) return@use null
            if (start > 0L && resp.code != 206) return@use null
            val bytes = resp.body?.bytes() ?: return@use null
            val cr = resp.header("Content-Range").orEmpty()
            val total = cr.substringAfter('/', "").toLongOrNull() ?: bytes.size.toLong()
            bytes to total
        }
    }

    private fun fetchRangeGunzipCapped(start: Long, end: Long, maxRawBytes: Int): ByteArray? {
        val req = Request.Builder()
            .url(maskUrl)
            .header("User-Agent", BiliApiClient.USER_AGENT)
            .header("Referer", BiliApiClient.REFERER)
            .header("Range", "bytes=$start-$end")
            .get()
            .build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 206) return@use null
            if (start > 0L && resp.code != 206) return@use null
            val stream = resp.body?.byteStream() ?: return@use null
            GZIPInputStream(stream).use { gz ->
                val out = ByteArrayOutputStream(32 * 1024)
                val buf = ByteArray(8192)
                while (true) {
                    val n = gz.read(buf)
                    if (n < 0) break
                    if (out.size() + n > maxRawBytes) return@use null
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        }
    }

    fun clear() {
        cleared = true
        sessionGen++
        synchronized(segCache) { segCache.clear() }
        lastPath = null
        lastDecodedPts = -1L
        pendingDecodePts = -1L
        decodeExecutor.shutdownNow()
    }

    internal companion object {
        private const val MAX_MASK_FILE_BYTES = 1_572_864L
        private const val MAX_SEG_RAW_BYTES = 4 * 1024 * 1024
        private val VIEW_BOX_REGEX = Regex("""viewBox=["']0\s+0\s+([0-9.]+)\s+([0-9.]+)["']""")
        private val WIDTH_REGEX = Regex("""<svg[^>]*\bwidth=["']([0-9.]+)["']""")
        private val HEIGHT_REGEX = Regex("""<svg[^>]*\bheight=["']([0-9.]+)["']""")
        private val TRANSFORM_OP_REGEX = Regex("""(translate|scale)\(\s*([-0-9.]+)(?:\s*[,\s]\s*([-0-9.]+))?\s*\)""")
        private val TRANSFORM_ATTR_REGEX = Regex("""\btransform=["']([^"']+)["']""")
        private val RECT_TAG_REGEX = Regex("""<rect\s+([^>]+)/?>""")
        private val PATH_TAG_REGEX = Regex("""<path\s+([^>]+)/?>""")
        private val D_ATTR_REGEX = Regex("""\bd=["']([^"']+)["']""")
        private val FILL_ATTR_REGEX = Regex("""\bfill=["']([^"']+)["']""")
        private val X_ATTR_REGEX = Regex("""\bx=["']([-0-9.]+)["']""")
        private val Y_ATTR_REGEX = Regex("""\by=["']([-0-9.]+)["']""")
        private val W_ATTR_REGEX = Regex("""\bwidth=["']([0-9.]+)["']""")
        private val H_ATTR_REGEX = Regex("""\bheight=["']([0-9.]+)["']""")
        private val RGB_REGEX = Regex("""rgb\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)\s*\)""")

        fun isWhiteFill(fill: String): Boolean {
            val f = fill.trim().lowercase(Locale.ROOT)
            if (f == "#fff" || f == "#ffffff" || f == "white") return true
            val m = RGB_REGEX.matchEntire(f) ?: return false
            return m.groupValues[1].toIntOrNull() == 255 &&
                m.groupValues[2].toIntOrNull() == 255 &&
                m.groupValues[3].toIntOrNull() == 255
        }

        fun isBlackFill(fill: String): Boolean {
            val f = fill.trim().lowercase(Locale.ROOT)
            if (f == "#000" || f == "#000000" || f == "black") return true
            val m = RGB_REGEX.matchEntire(f) ?: return false
            return m.groupValues[1].toIntOrNull() == 0 &&
                m.groupValues[2].toIntOrNull() == 0 &&
                m.groupValues[3].toIntOrNull() == 0
        }

        fun buildSvgTransformMatrix(svg: String): Matrix {
            val mat = Matrix()
            val transformVal = TRANSFORM_ATTR_REGEX.find(svg)?.groupValues?.get(1) ?: return mat
            for (m in TRANSFORM_OP_REGEX.findAll(transformVal)) {
                val op = m.groupValues[1]
                val a = m.groupValues[2].toFloatOrNull() ?: continue
                val b = m.groupValues[3].toFloatOrNull()
                if (op == "translate") {
                    mat.preTranslate(a, b ?: 0f)
                } else if (op == "scale") {
                    mat.preScale(a, b ?: a)
                }
            }
            return mat
        }
    }
}
