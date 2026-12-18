package com.poixtig.onda.player

import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF
import android.util.Base64
import androidx.core.graphics.PathParser
import com.poixtig.onda.data.api.BiliWbiSigner
import com.poixtig.onda.diag.OndaDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream

object BiliWebMaskRepo {
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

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
                    .header("User-Agent", UA)
                    .header("Referer", "https://www.bilibili.com/")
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
    private data class MaskFrame(val ptsMs: Long, val svgBase64: String)

    private val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private val loadMutex = Mutex()
    private var entries: List<SegIndex> = emptyList()
    private var totalBytes: Long = -1L

    // Bounded to 2 segments (~500 KB max RAM) for 32-bit TV heap safety
    private val segCache = LinkedHashMap<Int, List<MaskFrame>>(4, 0.75f, true)
    @Volatile private var activeSegIdx = -1

    // Render-thread cache (throttles SVG parsing to ~16fps max)
    private var lastFramePts = -1L
    private var lastW = 0f
    private var lastH = 0f
    private var lastPath: Path? = null
    private val lastVideoRect = RectF()

    private val viewBoxRegex = Regex("""viewBox="0\s+0\s+([0-9.]+)\s+([0-9.]+)"""")
    private val widthRegex = Regex("""<svg[^>]*\bwidth="([0-9.]+)"""")
    private val heightRegex = Regex("""<svg[^>]*\bheight="([0-9.]+)"""")
    private val translateRegex = Regex("""translate\(\s*([-0-9.]+)\s*,\s*([-0-9.]+)\s*\)""")
    private val scaleRegex = Regex("""scale\(\s*([-0-9.]+)\s*,\s*([-0-9.]+)\s*\)""")
    private val pathTagRegex = Regex("""<path\s+([^>]+)/?>""")
    private val dAttrRegex = Regex("""\bd="([^"]+)"""")
    private val fillAttrRegex = Regex("""\bfill="([^"]+)"""")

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
            if (tag == 2) {
                OndaDiagnostics.log("WebMask", "Skip binary mobile mask tag=2 ver=$version")
                return@runCatching false
            }
            if (total > 1_572_864L) {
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
            entries = list
            totalBytes = total
            OndaDiagnostics.log("WebMask", "Index ready ver=$version tag=$tag entries=$count totalBytes=$total")
            true
        }.getOrDefault(false)
    }

    suspend fun ensureSegmentFor(posMs: Long) {
        val list = entries
        if (list.isEmpty()) return
        val idx = findSegIndex(list, posMs)
        if (idx < 0) return
        loadSegmentIfNeeded(idx)
        if (idx + 1 < list.size && list[idx + 1].timeMs - posMs <= 2_500L) {
            loadSegmentIfNeeded(idx + 1)
        }
    }

    private suspend fun loadSegmentIfNeeded(idx: Int) = loadMutex.withLock {
        val already = synchronized(segCache) { segCache.containsKey(idx) }
        if (already) return@withLock
        val list = entries
        if (idx !in list.indices) return@withLock
        val start = list[idx].offset
        val end = if (idx + 1 < list.size) list[idx + 1].offset - 1L else (totalBytes - 1L).coerceAtLeast(start)
        if (end < start) return@withLock

        withContext(Dispatchers.IO) {
            runCatching {
                val (gzBytes, _) = fetchRange(start, end) ?: return@runCatching
                val raw = GZIPInputStream(ByteArrayInputStream(gzBytes)).use { it.readBytes() }
                val frames = parseSegmentFrames(raw)
                if (frames.isNotEmpty()) {
                    synchronized(segCache) {
                        segCache[idx] = frames
                        while (segCache.size > 2) {
                            val eldest = segCache.keys.firstOrNull { it != idx } ?: break
                            segCache.remove(eldest)
                        }
                        activeSegIdx = idx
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
                out.add(MaskFrame(pts, txt.substring(b64Idx + 7)))
            }
        }
        return out
    }

    fun getMaskForTime(posMs: Long, canvasW: Float, canvasH: Float, outVideoRect: RectF): Path? {
        if (canvasW <= 1f || canvasH <= 1f) return null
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
        if (lastPath != null && lastW == canvasW && lastH == canvasH &&
            (frame.ptsMs == lastFramePts || kotlin.math.abs(frame.ptsMs - lastFramePts) < 100L)
        ) {
            outVideoRect.set(lastVideoRect)
            return lastPath
        }

        val parsed = decodeSvgToPath(frame.svgBase64, canvasW, canvasH, lastVideoRect)
        lastFramePts = frame.ptsMs
        lastW = canvasW
        lastH = canvasH
        lastPath = parsed
        outVideoRect.set(lastVideoRect)
        return parsed
    }

    private fun isWhiteFill(fill: String): Boolean {
        val f = fill.trim().lowercase()
        return f == "#fff" || f == "#ffffff" || f == "white" || f.startsWith("rgb(255")
    }

    private fun isBlackFill(fill: String): Boolean {
        val f = fill.trim().lowercase()
        return f == "#000" || f == "#000000" || f == "black" || f.startsWith("rgb(0")
    }

    /**
     * Decodes a Bilibili Web SVG mask frame into a DST_IN visibility Path:
     * - White area = danmaku visible; Black area = person silhouette (danmaku hidden).
     * - Properly handles SVGs using <rect fill="#fff"/> + black <path>s, white+black <path>s,
     *   or single-color black silhouette <path>s.
     */
    private fun decodeSvgToPath(svgBase64: String, canvasW: Float, canvasH: Float, outRect: RectF): Path? {
        return runCatching {
            val svg = String(Base64.decode(svgBase64, Base64.DEFAULT), Charsets.UTF_8)
            val vb = viewBoxRegex.find(svg)
            val vbW = vb?.groupValues?.get(1)?.toFloatOrNull()
                ?: widthRegex.find(svg)?.groupValues?.get(1)?.toFloatOrNull()
                ?: return@runCatching null
            val vbH = vb?.groupValues?.get(2)?.toFloatOrNull()
                ?: heightRegex.find(svg)?.groupValues?.get(1)?.toFloatOrNull()
                ?: return@runCatching null
            if (vbW <= 0f || vbH <= 0f) return@runCatching null

            val whitePath = Path()
            val blackPath = Path()
            var whiteCount = 0
            var blackCount = 0

            for (m in pathTagRegex.findAll(svg)) {
                val attrs = m.groupValues[1]
                val d = dAttrRegex.find(attrs)?.groupValues?.get(1) ?: continue
                val fill = fillAttrRegex.find(attrs)?.groupValues?.get(1).orEmpty()
                val sub = runCatching { PathParser.createPathFromPathData(d) }.getOrNull() ?: continue
                when {
                    isWhiteFill(fill) -> { whitePath.addPath(sub); whiteCount++ }
                    isBlackFill(fill) -> { blackPath.addPath(sub); blackCount++ }
                    else -> { blackPath.addPath(sub); blackCount++ }
                }
            }
            if (whiteCount == 0 && blackCount == 0) return@runCatching null

            val mat = Matrix()
            val tr = translateRegex.find(svg)
            val sc = scaleRegex.find(svg)
            val sx = sc?.groupValues?.get(1)?.toFloatOrNull() ?: 1f
            val sy = sc?.groupValues?.get(2)?.toFloatOrNull() ?: 1f
            val tx = tr?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
            val ty = tr?.groupValues?.get(2)?.toFloatOrNull() ?: 0f
            mat.postScale(sx, sy)
            mat.postTranslate(tx, ty)

            val srcRect = RectF(0f, 0f, vbW, vbH)
            val dstRect = RectF(0f, 0f, canvasW, canvasH)
            val fitMat = Matrix()
            fitMat.setRectToRect(srcRect, dstRect, Matrix.ScaleToFit.CENTER)
            fitMat.mapRect(outRect, srcRect)
            mat.postConcat(fitMat)

            val fullCanvasPath = Path().apply { addRect(0f, 0f, canvasW, canvasH, Path.Direction.CW) }
            when {
                whiteCount > 0 && blackCount == 0 -> {
                    // Explicit white visible-danmaku polygon(s) (common in Bilibili Web SVG masks!)
                    whitePath.fillType = Path.FillType.EVEN_ODD
                    whitePath.transform(mat)
                    whitePath
                }
                whiteCount > 0 && blackCount > 0 -> {
                    // White visible area minus black person silhouette
                    whitePath.transform(mat)
                    blackPath.transform(mat)
                    Path().apply { op(whitePath, blackPath, Path.Op.DIFFERENCE) }
                }
                else -> {
                    // Black person silhouette only -> visible danmaku = full screen minus person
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
            .header("User-Agent", ua)
            .header("Referer", "https://www.bilibili.com/")
            .header("Range", "bytes=$start-$end")
            .get()
            .build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 206) return@use null
            val bytes = resp.body?.bytes() ?: return@use null
            val cr = resp.header("Content-Range").orEmpty()
            val total = cr.substringAfter('/', "").toLongOrNull() ?: bytes.size.toLong()
            bytes to total
        }
    }

    fun clear() {
        synchronized(segCache) { segCache.clear() }
        lastPath = null
        lastFramePts = -1L
    }
}
