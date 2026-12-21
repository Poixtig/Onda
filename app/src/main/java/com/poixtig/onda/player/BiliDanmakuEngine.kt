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
import android.view.Choreographer
import android.view.View
import androidx.media3.exoplayer.ExoPlayer
import com.poixtig.onda.data.api.BiliApiClient
import com.poixtig.onda.diag.OndaDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.LinkedHashMap
import java.util.Locale

data class BiliDanmakuElem(
    val id: Long,
    val progressMs: Long,
    val mode: Int,
    val colorInt: Int,
    val content: String,
    val weight: Int = 5
)

object BiliDanmakuRepo {
    private class ProtoCursor(val data: ByteArray, var pos: Int = 0) {
        fun readVarint(): Long {
            var res = 0L
            var shift = 0
            val n = data.size
            while (pos < n && shift < 64) {
                val b = data[pos++].toInt() and 0xFF
                res = res or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return res
                shift += 7
            }
            pos = -1
            return 0L
        }

        fun readLengthBounded(limit: Int): Int {
            val rawLen = readVarint()
            if (pos < 0 || rawLen < 0L || rawLen > (limit - pos).toLong()) {
                pos = -1
                return -1
            }
            return rawLen.toInt()
        }

        fun skipField(wire: Int, limit: Int): Boolean = when (wire) {
            0 -> { readVarint(); pos >= 0 && pos <= limit }
            1 -> if (limit - pos >= 8) { pos += 8; true } else { pos = -1; false }
            2 -> {
                val len = readLengthBounded(limit)
                if (len < 0) false else { pos += len; true }
            }
            5 -> if (limit - pos >= 4) { pos += 4; true } else { pos = -1; false }
            else -> { pos = -1; false }
        }
    }

    suspend fun fetchSegment(client: OkHttpClient, cid: Long, segIdx: Int = 1, cookie: String = ""): List<BiliDanmakuElem> = withContext(Dispatchers.IO) {
        if (cid <= 0L) return@withContext emptyList()
        runCatching {
            val url = "https://api.bilibili.com/x/v2/dm/web/seg.so?type=1&oid=$cid&segment_index=$segIdx"
            val reqBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", BiliApiClient.USER_AGENT)
                .header("Referer", BiliApiClient.REFERER)
            if (cookie.isNotBlank()) reqBuilder.header("Cookie", cookie)
            client.newCall(reqBuilder.get().build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList()
                val bytes = resp.body?.bytes() ?: return@use emptyList()
                val parsed = decodeDmSegReply(bytes)
                OndaDiagnostics.log("Danmaku", "Loaded cid=$cid seg=$segIdx count=${parsed.size}")
                parsed
            }
        }.onFailure {
            OndaDiagnostics.log("Danmaku", "Load fail cid=$cid seg=$segIdx: ${it.message?.take(60)}")
        }.getOrDefault(emptyList())
    }

    internal fun decodeDmSegReply(data: ByteArray): List<BiliDanmakuElem> {
        val out = ArrayList<BiliDanmakuElem>(512)
        val c = ProtoCursor(data, 0)
        val n = data.size
        while (c.pos in 0 until n) {
            val tag = c.readVarint().toInt()
            if (c.pos < 0) break
            val field = tag ushr 3
            val wire = tag and 7
            if (field == 1 && wire == 2) {
                val len = c.readLengthBounded(n)
                if (len < 0) break
                val end = c.pos + len
                decodeElem(data, c.pos, end)?.let { out.add(it) }
                c.pos = end
            } else {
                if (!c.skipField(wire, n)) break
            }
        }
        out.sortBy { it.progressMs }
        return out
    }

    private fun decodeElem(data: ByteArray, start: Int, end: Int): BiliDanmakuElem? {
        val c = ProtoCursor(data, start)
        var id = 0L; var progress = 0L; var mode = 1; var color = 0xFFFFFF; var text = ""; var weight = 5
        while (c.pos in start until end) {
            val tag = c.readVarint().toInt()
            if (c.pos < 0) break
            val field = tag ushr 3
            val wire = tag and 7
            when {
                field == 1 && wire == 0 -> { id = c.readVarint(); if (c.pos < 0) break }
                field == 2 && wire == 0 -> { progress = c.readVarint(); if (c.pos < 0) break }
                field == 3 && wire == 0 -> { mode = c.readVarint().toInt(); if (c.pos < 0) break }
                field == 5 && wire == 0 -> { color = c.readVarint().toInt(); if (c.pos < 0) break }
                field == 7 && wire == 2 -> {
                    val len = c.readLengthBounded(end)
                    if (len < 0) break
                    text = String(data, c.pos, len, Charsets.UTF_8).replace('\n', ' ').trim()
                    c.pos += len
                }
                field == 9 && wire == 0 -> { weight = c.readVarint().toInt(); if (c.pos < 0) break }
                else -> if (!c.skipField(wire, end)) break
            }
        }
        if (text.isBlank()) return null
        return BiliDanmakuElem(id, progress, mode, color, text, weight)
    }

    fun applyFilters(raw: List<BiliDanmakuElem>, dedupMerge: Boolean, blockColor: Boolean, aiLevel: Int = 3): List<BiliDanmakuElem> {
        val aiFiltered = if (aiLevel > 0) raw.filter { it.weight >= aiLevel } else raw
        val filtered = if (blockColor) aiFiltered.filter { (it.colorInt and 0xFFFFFF) == 0xFFFFFF } else aiFiltered
        if (!dedupMerge) return filtered
        val buckets = LinkedHashMap<String, BiliDanmakuElem>(filtered.size)
        val counts = HashMap<String, Int>(filtered.size)
        for (e in filtered) {
            val key = "${e.progressMs / 5_000L}_${e.content.lowercase(Locale.ROOT)}"
            if (!buckets.containsKey(key)) {
                buckets[key] = e
                counts[key] = 1
            } else {
                counts[key] = (counts[key] ?: 1) + 1
            }
        }
        val out = ArrayList<BiliDanmakuElem>(buckets.size)
        var prevMs = Long.MIN_VALUE
        var sorted = true
        for ((k, e) in buckets) {
            val c = counts[k] ?: 1
            val item = if (c >= 2) e.copy(content = "${e.content} ×$c") else e
            if (item.progressMs < prevMs) sorted = false
            prevMs = item.progressMs
            out.add(item)
        }
        if (!sorted) out.sortBy { it.progressMs }
        return out
    }

    /**
     * Merges and prunes VOD danmaku timeline to prevent unbounded memory growth during multi-hour viewing.
     * Keeps the nearest [maxItems] items from [minKeepMs] forward so imminent danmaku are never dropped.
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
        return if (out.size > maxItems) out.subList(0, maxItems).toList() else out
    }
}

/**
 * Main-Window VSync Hardware RenderNode Danmaku View (Zero TextureView lag/ghosting!).
 * - Locked 1:1 to main display VSync & ExoPlayer clock (eliminates frame-rate mismatch & trailing shadows)
 * - Uses API 29+ hardware GPU RenderNode vector text (100% native display DPI crispness, zero bilinear blur)
 * - Crisp 2-pass vector outline stroke (zero heavy Gaussian shadow shader)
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
        var renderNode: Any? = null // RenderNode on API 29+ (avoids ART verifier warning on API 26-28)
    }

    private val density = resources.displayMetrics.density
    private val spScale = android.util.TypedValue.applyDimension(
        android.util.TypedValue.COMPLEX_UNIT_SP, 21f, resources.displayMetrics
    )
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.WHITE
        textSize = spScale
        isFakeBoldText = true
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.6f * density
        strokeJoin = Paint.Join.ROUND
        color = Color.argb(205, 0, 0, 0)
        textSize = spScale
        isFakeBoldText = true
    }
    private val fontMetrics = Paint.FontMetrics()
    private val topPadPx = 18f * density
    private val padXPx = (6f * density).toInt()
    private val padYPx = (4f * density).toInt()
    private val trackGapPx = 28f * density
    private val spawnOffsetPx = 6f * density
    private val cullLeftPx = -12f * density

    private val maskVideoRect = RectF()
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }

    private val itemPool = ArrayDeque<ActiveItem>(48)
    private val active = ArrayList<ActiveItem>(48)
    private val trackFreeAt = LongArray(24)
    private val trackTailItem = arrayOfNulls<ActiveItem>(24)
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

    private fun findCursorFor(items: List<BiliDanmakuElem>, posMs: Long): Int {
        var lo = 0
        var hi = items.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (items[mid].progressMs < posMs) lo = mid + 1 else hi = mid
        }
        return lo
    }

    fun bindPlayer(player: ExoPlayer) { exoPlayer = player }

    fun setMaskSession(session: BiliWebMaskSession?) { maskSession = session }

    fun setTimeline(items: List<BiliDanmakuElem>, currentPosMs: Long) {
        timeline = items
        clearActiveItems()
        trackFreeAt.fill(0L)
        trackTailItem.fill(null)
        cursorIdx = findCursorFor(items, currentPosMs)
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
        cursorIdx = findCursorFor(merged, nowMs)
    }

    fun updateConfig(enabled: Boolean, isPlaying: Boolean, alpha: Float, playbackSpeed: Float, area: Float = 0.50f, antiBlock: Boolean = true) {
        val clampedAlpha = alpha.coerceIn(0.2f, 1.0f)
        val alphaChanged = kotlin.math.abs(opacity - clampedAlpha) > 0.02f
        val safeSpeed = playbackSpeed.coerceIn(0.25f, 4.0f)
        val speedChanged = kotlin.math.abs(speed - safeSpeed) > 0.01f
        val speedRatio = if (speed > 0f) safeSpeed / speed else 1f
        enabledFlag = enabled
        opacity = clampedAlpha
        areaRatio = area.coerceIn(0.25f, 1.0f)
        antiBlockEnabled = antiBlock
        playing = isPlaying
        speed = safeSpeed
        if (speedChanged && active.isNotEmpty()) {
            for (i in 0 until active.size) active[i].speedPxPerMs *= speedRatio
        }
        val pos = exoPlayer?.currentPosition ?: -1L
        if (pos >= 0L) {
            virtualPosMs = pos.toDouble()
            anchorPlayerPosMs = pos
            anchorNanos = System.nanoTime()
        }
        lastFrameNanos = 0L
        if (alphaChanged && active.isNotEmpty()) {
            for (i in 0 until active.size) recordSprite(active[i], knownRawWidth = -1f)
        }
        if (!enabled) {
            clearActiveItems()
            liveQueue.clear()
            stopLoop()
            visibility = GONE
        } else {
            visibility = VISIBLE
            if (isPlaying) startLoop() else { stopLoop(); invalidate() }
        }
    }

    fun syncClock(posMs: Long, isPlaying: Boolean, playbackSpeed: Float) {
        val curVirtual = virtualPosMs.toLong()
        val jumped = kotlin.math.abs(posMs - curVirtual) > 1_800L || posMs < curVirtual - 250L
        val safeSpeed = playbackSpeed.coerceIn(0.25f, 4.0f)
        val speedRatio = if (speed > 0f) safeSpeed / speed else 1f
        virtualPosMs = posMs.toDouble()
        anchorPlayerPosMs = posMs
        anchorNanos = System.nanoTime()
        lastRawPlayerPosMs = posMs
        lastFrameNanos = 0L
        playing = isPlaying
        speed = safeSpeed
        if (jumped) {
            clearActiveItems()
            trackFreeAt.fill(0L)
            trackTailItem.fill(null)
            cursorIdx = findCursorFor(timeline, posMs)
        } else if (kotlin.math.abs(speedRatio - 1f) > 0.01f && active.isNotEmpty()) {
            for (i in 0 until active.size) active[i].speedPxPerMs *= speedRatio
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
        itemPool.clear()
        liveQueue.clear()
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
        trackTailItem.fill(null)
        for (i in active.lastIndex downTo 0) {
            val a = active.removeAt(i)
            if (Build.VERSION.SDK_INT >= 29) (a.renderNode as? RenderNode)?.discardDisplayList()
            if (itemPool.size < 48) itemPool.addLast(a)
        }
    }

    private fun recordSprite(item: ActiveItem, knownRawWidth: Float) {
        val aInt = (opacity * 255).toInt().coerceIn(50, 255)
        textPaint.color = (item.colorInt and 0x00FFFFFF) or (aInt shl 24)
        strokePaint.color = Color.argb((aInt * 0.80f).toInt().coerceIn(40, 215), 0, 0, 0)
        val measured = if (knownRawWidth >= 0f) knownRawWidth else textPaint.measureText(item.text)
        val rawW = kotlin.math.ceil(measured.toDouble()).toInt().coerceAtLeast(16)
        textPaint.getFontMetrics(fontMetrics)
        val w = rawW + padXPx * 2
        val h = (kotlin.math.ceil((fontMetrics.descent - fontMetrics.ascent).toDouble()).toInt() + padYPx * 2).coerceAtLeast(24)
        val baseline = padYPx - fontMetrics.ascent
        item.widthPx = w.toFloat()
        item.heightPx = h.toFloat()
        if (Build.VERSION.SDK_INT >= 29) {
            val node = (item.renderNode as? RenderNode) ?: RenderNode("onda_dm").also { item.renderNode = it }
            node.setPosition(0, 0, w, h)
            val rec = node.beginRecording(w, h)
            rec.drawText(item.text, padXPx.toFloat(), baseline, strokePaint)
            rec.drawText(item.text, padXPx.toFloat(), baseline, textPaint)
            node.endRecording()
        }
    }

    private fun canFitOnTrack(track: Int, nowMs: Long, canvasW: Float, newSpeedWall: Float): Boolean {
        if (trackFreeAt[track] > nowMs) return false
        val tail = trackTailItem[track] ?: return true
        val tailRight = tail.x + tail.widthPx
        if (tailRight + trackGapPx > canvasW + spawnOffsetPx) return false
        // Prevent a faster (longer) incoming item from overtaking the previous item mid-screen.
        if (newSpeedWall > tail.speedPxPerMs && tail.speedPxPerMs > 0f) {
            val gap = (canvasW + spawnOffsetPx) - tailRight - trackGapPx
            val tailTimeLeft = (tailRight + cullLeftPx.let { -it }) / tail.speedPxPerMs
            val catchUpTime = gap / (newSpeedWall - tail.speedPxPerMs)
            if (catchUpTime < tailTimeLeft) return false
        }
        return true
    }

    private fun spawnOnTrack(e: BiliDanmakuElem, picked: Int, tw: Float, w: Float, spdWall: Float, nowMs: Long) {
        val totalW = tw + padXPx * 2
        // Convert wall-clock transit duration into video-ms by multiplying by playback speed.
        val videoTransitMs = ((totalW + trackGapPx) / spdWall * speed).toLong()
        trackFreeAt[picked] = nowMs + videoTransitMs
        val item = if (itemPool.isNotEmpty()) itemPool.removeFirst() else ActiveItem()
        item.text = e.content
        item.colorInt = e.colorInt
        item.track = picked
        item.speedPxPerMs = spdWall
        item.x = w + spawnOffsetPx
        recordSprite(item, knownRawWidth = tw)
        trackTailItem[picked] = item
        active.add(item)
    }

    private fun stepFrame(frameTimeNanos: Long) {
        val dtMs = if (lastFrameNanos == 0L) 16.67f else ((frameTimeNanos - lastFrameNanos) / 1_000_000f).coerceIn(0f, 45f)
        lastFrameNanos = frameTimeNanos

        // Lock tightly to ExoPlayer clock with smooth monotonic interpolation between player ticks
        val p = exoPlayer
        if (p != null) {
            if (!p.isPlaying) return
            val rawPos = p.currentPosition.coerceAtLeast(0L)
            if (lastRawPlayerPosMs >= 0L && (kotlin.math.abs(rawPos - lastRawPlayerPosMs) > 1_800L || rawPos < lastRawPlayerPosMs - 250L)) {
                clearActiveItems()
                trackFreeAt.fill(0L)
                anchorPlayerPosMs = rawPos
                anchorNanos = frameTimeNanos
                cursorIdx = findCursorFor(timeline, rawPos)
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
            val availTracks = ((hPx - topPadPx - spawnOffsetPx) / lineH).toInt().coerceIn(4, trackFreeAt.size)
            val maxTracks = kotlin.math.ceil((availTracks * areaRatio).toDouble()).toInt().coerceIn(2, availTracks)
            var spawned = 0
            while (liveQueue.isNotEmpty() && spawned < 3) {
                val e = liveQueue.first()
                val tw = textPaint.measureText(e.content)
                val spd = ((w + tw) / 7_200f) * speed
                var picked = -1
                for (t in 0 until maxTracks) {
                    if (canFitOnTrack(t, nowMs, w, spd)) { picked = t; break }
                }
                if (picked < 0) break
                liveQueue.removeFirst()
                spawnOnTrack(e, picked, tw, w, spd, nowMs)
                spawned++
            }
            while (cursorIdx < timeline.size && spawned < 3 && timeline[cursorIdx].progressMs <= nowMs) {
                val e = timeline[cursorIdx++]
                if (nowMs - e.progressMs > 1_500L) continue
                val tw = textPaint.measureText(e.content)
                val spd = ((w + tw) / 7_200f) * speed
                var picked = -1
                for (t in 0 until maxTracks) {
                    if (canFitOnTrack(t, nowMs, w, spd)) { picked = t; break }
                }
                if (picked < 0) continue
                spawnOnTrack(e, picked, tw, w, spd, nowMs)
                spawned++
            }
        }

        for (i in active.lastIndex downTo 0) {
            val a = active[i]
            a.x -= a.speedPxPerMs * dtMs
            if (a.x + a.widthPx < cullLeftPx) {
                if (trackTailItem[a.track] === a) trackTailItem[a.track] = null
                active.removeAt(i)
                if (Build.VERSION.SDK_INT >= 29) (a.renderNode as? RenderNode)?.discardDisplayList()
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

        val aInt = (opacity * 255).toInt().coerceIn(50, 255)
        var ascentCached = 0f
        if (Build.VERSION.SDK_INT < 29) {
            textPaint.getFontMetrics(fontMetrics)
            ascentCached = fontMetrics.ascent
            strokePaint.color = Color.argb((aInt * 0.80f).toInt().coerceIn(40, 215), 0, 0, 0)
        }

        for (i in 0 until active.size) {
            val a = active[i]
            val drawX = a.x
            val drawY = kotlin.math.round(topPadPx + a.track * lineH)
            if (drawY + a.heightPx > h - 8f) continue
            val node = if (Build.VERSION.SDK_INT >= 29) a.renderNode as? RenderNode else null
            if (Build.VERSION.SDK_INT >= 29 && node != null && node.hasDisplayList()) {
                canvas.save()
                canvas.translate(drawX, drawY)
                canvas.drawRenderNode(node)
                canvas.restore()
            } else {
                textPaint.color = (a.colorInt and 0x00FFFFFF) or (aInt shl 24)
                val baseY = drawY + padYPx - ascentCached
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
