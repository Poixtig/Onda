package com.poixtig.onda.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.RenderNode
import android.os.Build
import android.view.View
import android.view.Choreographer
import androidx.media3.exoplayer.ExoPlayer
import com.poixtig.onda.diag.OndaDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.LinkedHashMap

data class BiliDanmakuElem(
    val id: Long,
    val progressMs: Long,
    val mode: Int,
    val colorInt: Int,
    val content: String,
    val weight: Int = 5
)

object BiliDanmakuRepo {
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    suspend fun fetchSegment(client: OkHttpClient, cid: Long, segIdx: Int = 1, cookie: String = ""): List<BiliDanmakuElem> = withContext(Dispatchers.IO) {
        if (cid <= 0L) return@withContext emptyList()
        runCatching {
            val url = "https://api.bilibili.com/x/v2/dm/web/seg.so?type=1&oid=$cid&segment_index=$segIdx"
            val reqBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", UA)
                .header("Referer", "https://www.bilibili.com/")
            if (cookie.isNotBlank()) reqBuilder.header("Cookie", cookie)
            client.newCall(reqBuilder.get().build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList()
                val bytes = resp.body?.bytes() ?: return@use emptyList()
                val parsed = decodeDmSegReply(bytes)
                OndaDiagnostics.log("Danmaku", "Loaded cid=$cid seg=$segIdx count=${parsed.size}")
                parsed
            }
        }.getOrDefault(emptyList())
    }

    private fun decodeDmSegReply(data: ByteArray): List<BiliDanmakuElem> {
        val out = ArrayList<BiliDanmakuElem>(512)
        var pos = 0
        val n = data.size
        while (pos < n) {
            val tagRes = readVarint(data, pos)
            val tag = tagRes.first.toInt()
            pos = tagRes.second
            if (pos < 0) break
            val field = tag ushr 3
            val wire = tag and 7
            if (field == 1 && wire == 2) {
                val lenRes = readVarint(data, pos)
                val len = lenRes.first.toInt()
                pos = lenRes.second
                if (pos < 0 || pos + len > n) break
                decodeElem(data, pos, pos + len)?.let { out.add(it) }
                pos += len
            } else {
                pos = skipField(data, pos, wire)
                if (pos < 0) break
            }
        }
        return out.sortedBy { it.progressMs }
    }

    private fun decodeElem(data: ByteArray, start: Int, end: Int): BiliDanmakuElem? {
        var pos = start
        var id = 0L; var progress = 0L; var mode = 1; var color = 0xFFFFFF; var text = ""; var weight = 5
        while (pos < end) {
            val tagRes = readVarint(data, pos)
            val tag = tagRes.first.toInt()
            pos = tagRes.second
            if (pos < 0) break
            val field = tag ushr 3
            val wire = tag and 7
            when {
                field == 1 && wire == 0 -> { val r = readVarint(data, pos); id = r.first; pos = r.second }
                field == 2 && wire == 0 -> { val r = readVarint(data, pos); progress = r.first; pos = r.second }
                field == 3 && wire == 0 -> { val r = readVarint(data, pos); mode = r.first.toInt(); pos = r.second }
                field == 5 && wire == 0 -> { val r = readVarint(data, pos); color = r.first.toInt(); pos = r.second }
                field == 7 && wire == 2 -> {
                    val r = readVarint(data, pos)
                    val len = r.first.toInt()
                    pos = r.second
                    if (pos < 0 || pos + len > end) break
                    text = String(data, pos, len, Charsets.UTF_8).replace('\n', ' ').trim()
                    pos += len
                }
                field == 9 && wire == 0 -> { val r = readVarint(data, pos); weight = r.first.toInt(); pos = r.second }
                else -> { pos = skipField(data, pos, wire); if (pos < 0) break }
            }
        }
        if (text.isBlank()) return null
        return BiliDanmakuElem(id, progress, mode, color, text, weight)
    }

    private fun readVarint(data: ByteArray, start: Int): Pair<Long, Int> {
        var res = 0L; var shift = 0; var pos = start
        while (pos < data.size && shift < 64) {
            val b = data[pos++].toInt() and 0xFF
            res = res or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return res to pos
            shift += 7
        }
        return 0L to -1
    }

    private fun skipField(data: ByteArray, start: Int, wire: Int): Int = when (wire) {
        0 -> readVarint(data, start).second
        1 -> if (start + 8 <= data.size) start + 8 else -1
        2 -> { val r = readVarint(data, start); if (r.second < 0) -1 else r.second + r.first.toInt() }
        5 -> if (start + 4 <= data.size) start + 4 else -1
        else -> -1
    }

    fun applyFilters(raw: List<BiliDanmakuElem>, dedupMerge: Boolean, blockColor: Boolean, aiLevel: Int = 3): List<BiliDanmakuElem> {
        val aiFiltered = if (aiLevel > 0) raw.filter { it.weight >= aiLevel } else raw
        val filtered = if (blockColor) aiFiltered.filter { (it.colorInt and 0xFFFFFF) == 0xFFFFFF } else aiFiltered
        if (!dedupMerge) return filtered
        val buckets = LinkedHashMap<String, Pair<BiliDanmakuElem, Int>>(filtered.size)
        for (e in filtered) {
            val key = "${e.progressMs / 5_000L}_${e.content.lowercase()}"
            val prev = buckets[key]
            if (prev == null) buckets[key] = e to 1 else buckets[key] = prev.first to (prev.second + 1)
        }
        return buckets.values.map { (e, c) -> if (c >= 2) e.copy(content = "${e.content} ×$c") else e }.sortedBy { it.progressMs }
    }

    /**
     * Merges and prunes VOD danmaku timeline to prevent unbounded memory growth during multi-hour viewing.
     */
    fun mergeAndPruneTimeline(
        existing: List<BiliDanmakuElem>,
        incoming: List<BiliDanmakuElem>,
        nowMs: Long,
        maxItems: Int = 3_000
    ): List<BiliDanmakuElem> {
        if (incoming.isEmpty()) return existing
        val minKeepMs = (nowMs - 60_000L).coerceAtLeast(0L)
        val seen = HashSet<Long>(existing.size + incoming.size)
        val out = ArrayList<BiliDanmakuElem>((existing.size + incoming.size).coerceAtMost(maxItems + 256))
        for (e in existing) {
            if (e.progressMs >= minKeepMs && (e.id == 0L || seen.add(e.id))) out.add(e)
        }
        for (e in incoming) {
            if (e.progressMs >= minKeepMs && (e.id == 0L || seen.add(e.id))) out.add(e)
        }
        out.sortBy { it.progressMs }
        return if (out.size > maxItems) out.subList(out.size - maxItems, out.size).toList() else out
    }
}

/**
 * Main-Window VSync Hardware RenderNode Danmaku View (Zero TextureView lag/ghosting!).
 * - Locked 1:1 to main display VSync & ExoPlayer clock (eliminates frame-rate mismatch & trailing shadows)
 * - Uses API 29+ hardware GPU RenderNode vector text (100% native display DPI crispness, zero bilinear blur)
 * - Crisp 2-pass vector outline stroke (zero heavy Gaussian shadow shader) + whole-pixel snapped translation
 * - Full Bilibili .webmask anti-blocking support via hardware saveLayer DST_IN when mask frame is active
 */
class OndaDanmakuView(context: Context) : View(context) {
    private class ActiveItem {
        var text: String = ""
        var colorInt: Int = Color.WHITE
        var track: Int = 0
        var widthPx: Float = 0f
        var heightPx: Float = 0f
        var speedPxPerMs: Float = 0.24f
        var x: Float = 0f
        var renderNode: RenderNode? = null
    }

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.WHITE
        textSize = 21f * scaledDensity
        isFakeBoldText = true
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.6f * density
        strokeJoin = Paint.Join.ROUND
        color = Color.argb(205, 0, 0, 0)
        textSize = 21f * scaledDensity
        isFakeBoldText = true
    }
    private val topPadPx = 18f * density
    private val padXPx = (6f * density).toInt()
    private val padYPx = (4f * density).toInt()

    private val maskVideoRect = RectF()
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }

    private val itemPool = ArrayDeque<ActiveItem>(48)
    private val active = ArrayList<ActiveItem>(48)
    private val trackFreeAt = LongArray(24)
    private var timeline: List<BiliDanmakuElem> = emptyList()
    private var cursorIdx = 0
    private var playing = false
    private var enabledFlag = true
    private var opacity = 0.85f
    private var areaRatio = 0.50f
    private var antiBlockEnabled = true
    private var maskSession: BiliWebMaskSession? = null

    private var anchorPlayerPosMs = -1L
    private var anchorNanos = 0L
    private var lastRawPlayerPosMs = -1L
    private var virtualPosMs = 0.0
    private var lastFrameNanos = 0L
    private var speed = 1.0f
    private var loopRunning = false
    private var exoPlayer: ExoPlayer? = null

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!loopRunning) return
            stepFrame(frameTimeNanos)
            if (loopRunning) Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun bindPlayer(player: ExoPlayer) { exoPlayer = player }

    fun setMaskSession(session: BiliWebMaskSession?) { maskSession = session }

    fun setTimeline(items: List<BiliDanmakuElem>, currentPosMs: Long) {
        timeline = items
        clearActiveItems()
        trackFreeAt.fill(0L)
        cursorIdx = items.indexOfFirst { it.progressMs >= currentPosMs }.let { if (it < 0) items.size else it }
        virtualPosMs = currentPosMs.toDouble()
        anchorPlayerPosMs = currentPosMs
        anchorNanos = System.nanoTime()
        lastRawPlayerPosMs = currentPosMs
        lastFrameNanos = 0L
        invalidate()
    }

    private val liveQueue = ArrayDeque<BiliDanmakuElem>(64)

    fun enqueueLiveText(text: String, colorRgb: Int = 0xFFFFFF) {
        if (!enabledFlag || text.isBlank()) return
        val nowMs = (exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: virtualPosMs.toLong().coerceAtLeast(0L)) + 60L
        while (liveQueue.size >= 300) liveQueue.removeFirst()
        liveQueue.addLast(
            BiliDanmakuElem(
                id = System.nanoTime(),
                progressMs = nowMs,
                mode = 1,
                colorInt = (0xFF000000.toInt() or (colorRgb and 0x00FFFFFF)),
                content = text,
                weight = 10
            )
        )
    }

    fun appendTimeline(more: List<BiliDanmakuElem>) {
        if (more.isEmpty()) return
        val nowMs = virtualPosMs.toLong()
        val merged = BiliDanmakuRepo.mergeAndPruneTimeline(timeline, more, nowMs, maxItems = 3_000)
        timeline = merged
        cursorIdx = merged.indexOfFirst { it.progressMs >= nowMs }.let { if (it < 0) merged.size else it }
    }

    fun updateConfig(enabled: Boolean, isPlaying: Boolean, alpha: Float, playbackSpeed: Float, area: Float = 0.50f, antiBlock: Boolean = true) {
        val alphaChanged = kotlin.math.abs(opacity - alpha.coerceIn(0.2f, 1.0f)) > 0.02f
        enabledFlag = enabled
        opacity = alpha.coerceIn(0.2f, 1.0f)
        areaRatio = area.coerceIn(0.25f, 1.0f)
        antiBlockEnabled = antiBlock
        playing = isPlaying
        speed = playbackSpeed
        val pos = exoPlayer?.currentPosition ?: -1L
        if (pos >= 0L) {
            virtualPosMs = pos.toDouble()
            anchorPlayerPosMs = pos
            anchorNanos = System.nanoTime()
        }
        lastFrameNanos = 0L
        if (alphaChanged && active.isNotEmpty()) {
            for (i in 0 until active.size) recordSprite(active[i])
        }
        if (!enabled) {
            clearActiveItems()
            stopLoop()
            visibility = GONE
        } else {
            visibility = VISIBLE
            if (isPlaying) startLoop() else { stopLoop(); invalidate() }
        }
    }

    fun syncClock(posMs: Long, isPlaying: Boolean, playbackSpeed: Float) {
        val jumped = kotlin.math.abs(posMs - virtualPosMs.toLong()) > 1_800L
        virtualPosMs = posMs.toDouble()
        anchorPlayerPosMs = posMs
        anchorNanos = System.nanoTime()
        lastRawPlayerPosMs = posMs
        lastFrameNanos = 0L
        playing = isPlaying
        speed = playbackSpeed
        if (jumped) {
            clearActiveItems()
            trackFreeAt.fill(0L)
            cursorIdx = timeline.indexOfFirst { it.progressMs >= posMs }.let { if (it < 0) timeline.size else it }
        }
        if (enabledFlag && isPlaying) startLoop() else { stopLoop(); invalidate() }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (enabledFlag && playing) startLoop()
    }

    override fun onDetachedFromWindow() {
        stopLoop()
        clearActiveItems()
        super.onDetachedFromWindow()
    }

    private fun startLoop() {
        if (!loopRunning && isAttachedToWindow) {
            loopRunning = true
            lastFrameNanos = 0L
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }
    }

    private fun stopLoop() {
        if (loopRunning) {
            loopRunning = false
            lastFrameNanos = 0L
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }
    }

    private fun clearActiveItems() {
        for (i in active.lastIndex downTo 0) {
            val a = active.removeAt(i)
            a.renderNode?.discardDisplayList()
            if (itemPool.size < 48) itemPool.addLast(a)
        }
    }

    private fun recordSprite(item: ActiveItem) {
        val aInt = (opacity * 255).toInt().coerceIn(50, 255)
        textPaint.color = (item.colorInt and 0x00FFFFFF) or (aInt shl 24)
        strokePaint.color = Color.argb((aInt * 0.80f).toInt().coerceIn(40, 215), 0, 0, 0)
        val rawW = kotlin.math.ceil(textPaint.measureText(item.text).toDouble()).toInt().coerceAtLeast(16)
        val fm = textPaint.fontMetrics
        val w = rawW + padXPx * 2
        val h = (kotlin.math.ceil((fm.descent - fm.ascent).toDouble()).toInt() + padYPx * 2).coerceAtLeast(24)
        val baseline = padYPx - fm.ascent
        item.widthPx = w.toFloat()
        item.heightPx = h.toFloat()
        if (Build.VERSION.SDK_INT >= 29) {
            val node = item.renderNode ?: RenderNode("onda_dm").also { item.renderNode = it }
            node.setPosition(0, 0, w, h)
            val rec = node.beginRecording(w, h)
            rec.drawText(item.text, padXPx.toFloat(), baseline, strokePaint)
            rec.drawText(item.text, padXPx.toFloat(), baseline, textPaint)
            node.endRecording()
        }
    }

    private fun stepFrame(frameTimeNanos: Long) {
        val dtMs = if (lastFrameNanos == 0L) 16.67f else ((frameTimeNanos - lastFrameNanos) / 1_000_000f).coerceIn(0f, 45f)
        lastFrameNanos = frameTimeNanos

        // Lock tightly to ExoPlayer clock with smooth monotonic interpolation between player ticks
        val p = exoPlayer
        if (p != null && p.isPlaying) {
            val rawPos = p.currentPosition.coerceAtLeast(0L)
            if (lastRawPlayerPosMs >= 0L && kotlin.math.abs(rawPos - lastRawPlayerPosMs) > 1_800L) {
                clearActiveItems()
                trackFreeAt.fill(0L)
                anchorPlayerPosMs = rawPos
                anchorNanos = frameTimeNanos
                cursorIdx = timeline.indexOfFirst { it.progressMs >= rawPos }.let { if (it < 0) timeline.size else it }
            } else if (anchorPlayerPosMs < 0L || rawPos != lastRawPlayerPosMs) {
                anchorPlayerPosMs = rawPos
                anchorNanos = frameTimeNanos
            }
            lastRawPlayerPosMs = rawPos
            val interpMs = (((frameTimeNanos - anchorNanos) / 1_000_000.0) * speed).coerceIn(0.0, 500.0)
            virtualPosMs = anchorPlayerPosMs + interpMs
        } else {
            virtualPosMs += dtMs * speed.toDouble()
        }

        val nowMs = virtualPosMs.toLong()
        val w = width.toFloat().coerceAtLeast(1f)
        val hPx = height.toFloat().coerceAtLeast(1f)
        if (enabledFlag && active.size < 64 && (timeline.isNotEmpty() || liveQueue.isNotEmpty()) && w > 10f) {
            val lineH = (textPaint.textSize * 1.48f).coerceAtLeast(32f)
            val availTracks = ((hPx - topPadPx - 12f) / lineH).toInt().coerceIn(4, trackFreeAt.size)
            val maxTracks = kotlin.math.ceil((availTracks * areaRatio).toDouble()).toInt().coerceIn(2, availTracks)
            var spawned = 0
            while (liveQueue.isNotEmpty() && spawned < 3) {
                val e = liveQueue.removeFirst()
                val tw = textPaint.measureText(e.content)
                val spd = ((w + tw) / 7_200f) * speed
                var picked = -1
                for (t in 0 until maxTracks) {
                    if (trackFreeAt[t] <= nowMs) { picked = t; break }
                }
                if (picked < 0) break
                trackFreeAt[picked] = nowMs + ((tw + 56f) / spd).toLong()
                val item = if (itemPool.isNotEmpty()) itemPool.removeFirst() else ActiveItem()
                item.text = e.content
                item.colorInt = e.colorInt
                item.track = picked
                item.speedPxPerMs = spd
                item.x = w + 12f
                recordSprite(item)
                active.add(item)
                spawned++
            }
            while (cursorIdx < timeline.size && spawned < 3 && timeline[cursorIdx].progressMs <= nowMs) {
                val e = timeline[cursorIdx++]
                if (nowMs - e.progressMs > 1_500L) continue
                val tw = textPaint.measureText(e.content)
                val spd = ((w + tw) / 7_200f) * speed
                var picked = -1
                for (t in 0 until maxTracks) {
                    if (trackFreeAt[t] <= nowMs) { picked = t; break }
                }
                if (picked < 0) continue
                trackFreeAt[picked] = nowMs + ((tw + 56f) / spd).toLong()
                val item = if (itemPool.isNotEmpty()) itemPool.removeFirst() else ActiveItem()
                item.text = e.content
                item.colorInt = e.colorInt
                item.track = picked
                item.speedPxPerMs = spd
                item.x = w + 12f
                recordSprite(item)
                active.add(item)
                spawned++
            }
        }

        for (i in active.lastIndex downTo 0) {
            val a = active[i]
            a.x -= a.speedPxPerMs * dtMs
            if (a.x + a.widthPx < -24f) {
                active.removeAt(i)
                a.renderNode?.discardDisplayList()
                if (itemPool.size < 48) itemPool.addLast(a)
            }
        }

        if (active.isNotEmpty()) invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (!enabledFlag || active.isEmpty()) return
        val w = width.toFloat()
        val h = height.toFloat()
        val lineH = (textPaint.textSize * 1.48f).coerceAtLeast(32f)
        maskVideoRect.set(0f, 0f, w, h)
        val maskPath = if (antiBlockEnabled) maskSession?.getMaskForTime(virtualPosMs.toLong(), w, h, maskVideoRect) else null

        val saveCount = if (maskPath != null) {
            var minY = h
            var maxY = 0f
            for (i in 0 until active.size) {
                val a = active[i]
                val dy = kotlin.math.round(topPadPx + a.track * lineH)
                if (dy + a.heightPx > h - 8f) continue
                if (dy < minY) minY = dy
                if (dy + a.heightPx > maxY) maxY = dy + a.heightPx
            }
            if (maxY > minY) {
                canvas.saveLayer(0f, (minY - 2f).coerceAtLeast(0f), w, (maxY + 2f).coerceAtMost(h), null)
            } else -1
        } else -1

        for (i in 0 until active.size) {
            val a = active[i]
            val drawX = a.x
            val drawY = kotlin.math.round(topPadPx + a.track * lineH)
            if (drawY + a.heightPx > h - 8f) continue
            val node = a.renderNode
            if (Build.VERSION.SDK_INT >= 29 && node != null && node.hasDisplayList()) {
                canvas.save()
                canvas.translate(drawX, drawY)
                canvas.drawRenderNode(node)
                canvas.restore()
            } else {
                val aInt = (opacity * 255).toInt().coerceIn(50, 255)
                textPaint.color = (a.colorInt and 0x00FFFFFF) or (aInt shl 24)
                strokePaint.color = Color.argb((aInt * 0.80f).toInt().coerceIn(40, 215), 0, 0, 0)
                val baseY = drawY + padYPx - textPaint.fontMetrics.ascent
                canvas.drawText(a.text, drawX + padXPx, baseY, strokePaint)
                canvas.drawText(a.text, drawX + padXPx, baseY, textPaint)
            }
        }

        if (maskPath != null && saveCount >= 0) {
            canvas.drawPath(maskPath, maskPaint)
            canvas.restoreToCount(saveCount)
        }
    }
}
