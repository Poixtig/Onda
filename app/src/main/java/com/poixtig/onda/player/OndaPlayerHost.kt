package com.poixtig.onda.player

import android.content.Context
import android.media.MediaCodecList
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.compose.runtime.Immutable
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import com.poixtig.onda.data.api.BiliApiClient
import com.poixtig.onda.data.api.BiliStreamOption
import com.poixtig.onda.data.prefs.QualityPref
import com.poixtig.onda.diag.OndaDiagnostics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

object OndaCdnHealthTracker {
    const val PENALTY_TTL_MS: Long = 10L * 60L * 1000L
    private data class Entry(val score: Int, val lastFailMs: Long)
    private val entries = java.util.concurrent.ConcurrentHashMap<String, Entry>()
    private val latencyEwmaMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    // Monotonic clock immune to NTP jumps and works on JVM unit tests without Android stubs.
    fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L

    fun extractHost(url: String): String {
        if (url.isBlank()) return ""
        return runCatching { java.net.URI(url).host?.lowercase(Locale.ROOT).orEmpty() }.getOrDefault("")
    }

    fun recordFailure(url: String, nowMs: Long = monotonicNowMs()) {
        val host = extractHost(url)
        if (host.isBlank()) return
        entries.compute(host) { _, old ->
            val base = if (old != null && nowMs - old.lastFailMs <= PENALTY_TTL_MS) old.score else 0
            Entry((base + 1).coerceAtMost(6), nowMs)
        }
    }

    fun recordStall(url: String, nowMs: Long = monotonicNowMs()) {
        val host = extractHost(url)
        if (host.isBlank()) return
        entries.compute(host) { _, old ->
            val base = if (old != null && nowMs - old.lastFailMs <= PENALTY_TTL_MS) old.score else 0
            Entry((base + 2).coerceAtMost(6), nowMs)
        }
        latencyEwmaMs[host] = 4_000L
    }

    fun recordStartupLatency(url: String, ttffMs: Long) {
        val host = extractHost(url)
        if (host.isBlank() || ttffMs <= 0L || ttffMs > 15_000L) return
        latencyEwmaMs.compute(host) { _, prev ->
            if (prev == null) ttffMs else ((prev * 6L + ttffMs * 4L) / 10L)
        }
    }

    fun recordSuccess(url: String) {
        val host = extractHost(url)
        if (host.isNotBlank()) entries.remove(host)
    }

    private fun penaltyForHost(host: String, nowMs: Long): Int {
        if (host.isBlank()) return 0
        val e = entries[host] ?: return 0
        if (nowMs - e.lastFailMs > PENALTY_TTL_MS) {
            entries.remove(host, e)
            return 0
        }
        return e.score
    }

    fun penaltyScore(url: String, nowMs: Long = monotonicNowMs()): Int =
        penaltyForHost(extractHost(url), nowMs)

    private fun latencyBucketForHost(host: String): Int {
        val ms = latencyEwmaMs[host] ?: return 2
        return (ms / 450L).toInt().coerceIn(0, 6)
    }

    internal fun isPcdnHost(host: String): Boolean {
        val h = host.lowercase(Locale.ROOT)
        return h.contains(".mcdn.bilivideo") || h.contains(".szbdyd.com") || h.contains("pcdn") || h.contains("mountaintoys.cn")
    }

    fun rankUrls(urls: List<String>, nowMs: Long = monotonicNowMs()): List<String> {
        val clean = urls.filter { it.isNotBlank() }.distinct()
        if (clean.size <= 1) return clean
        val keyed = clean.mapIndexed { idx, url ->
            val host = extractHost(url)
            RankedUrl(url, idx, penaltyForHost(host, nowMs), if (isPcdnHost(host)) 1 else 0, latencyBucketForHost(host))
        }
        return keyed.sortedWith(
            compareBy<RankedUrl> { it.penalty }
                .thenBy { it.pcdn }
                .thenBy { it.latency }
                .thenBy { it.index }
        ).map { it.url }
    }

    private data class RankedUrl(val url: String, val index: Int, val penalty: Int, val pcdn: Int, val latency: Int)

    fun distinctHostCount(urls: List<String>): Int {
        val clean = urls.filter { it.isNotBlank() }
        if (clean.isEmpty()) return 0
        val hosts = LinkedHashSet<String>()
        for (u in clean) {
            val h = extractHost(u)
            hosts.add(h.ifBlank { u })
        }
        return hosts.size
    }

    /**
     * Picks the healthiest URL deduplicated by host.
     * On failover (backupIdx > 0), always picks the highest-ranked URL whose host differs from
     * excludeHost rather than indexing into a re-sorted list (which would re-select penalized hosts).
     */
    fun selectStreamUrl(
        urls: List<String>,
        backupIdx: Int,
        excludeHost: String = "",
        nowMs: Long = monotonicNowMs()
    ): String {
        val ranked = rankUrls(urls, nowMs)
        if (ranked.isEmpty()) return ""
        val seenHosts = HashSet<String>()
        val byHost = ArrayList<String>(ranked.size)
        for (u in ranked) {
            val h = extractHost(u)
            if (h.isBlank() || seenHosts.add(h)) byHost.add(u)
        }
        if (backupIdx <= 0) return byHost.first()
        val ex = excludeHost.lowercase(Locale.ROOT)
        if (ex.isNotBlank()) {
            val alt = byHost.firstOrNull { extractHost(it) != ex }
            if (alt != null) return alt
        }
        return byHost.first()
    }

    fun isDecodeError(detail: String): Boolean {
        val u = detail.uppercase(Locale.ROOT)
        return u.contains("DECOD") || u.contains("MEDIACODEC") || u.contains("AUDIO_TRACK") ||
            u.contains("PARSING_CONTAINER") || u.contains("EXCEEDS_CAPABILITIES") ||
            u.contains("DOLBY") || u.contains("NO_EXCEEDS") || u.contains("RENDERER")
    }

    private val expiredHttpRegex = Regex("\\b(?:RESPONSE CODE:|HTTP|STATUS)\\s*(?:403|410|416)\\b")

    fun isExpiredHttpError(detail: String): Boolean = expiredHttpRegex.containsMatchIn(detail.uppercase(Locale.ROOT))

    fun reset() { entries.clear(); latencyEwmaMs.clear() }
}

@Immutable
data class OndaPlayerState(
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = true,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val errorMsg: String? = null,
    val videoAspectRatio: Float = 16f / 9f,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val realtimeBytesPerSec: Long = 0L,
    val firstFrameRendered: Boolean = false
)

@OptIn(UnstableApi::class)
class OndaPlayerHost(
    context: Context,
    httpClient: OkHttpClient,
    private val onVideoEnded: () -> Unit,
    private val onErrorFallback: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val bandwidthMeter = DefaultBandwidthMeter.Builder(appContext).build()
    private val transferredBytes = AtomicLong(0L)
    private val released = AtomicBoolean(false)
    private var lastSampleBytes = 0L
    private var lastSampleTimeMs = SystemClock.elapsedRealtime()

    private val realtimeTransferListener = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            bandwidthMeter.onTransferInitializing(source, dataSpec, isNetwork)
        }
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            bandwidthMeter.onTransferStart(source, dataSpec, isNetwork)
        }
        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            if (isNetwork && bytesTransferred > 0) {
                transferredBytes.addAndGet(bytesTransferred.toLong())
            }
            bandwidthMeter.onBytesTransferred(source, dataSpec, isNetwork, bytesTransferred)
        }
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            bandwidthMeter.onTransferEnd(source, dataSpec, isNetwork)
        }
    }

    private val dataSourceFactory = OkHttpDataSource.Factory(httpClient)
        .setUserAgent(BiliApiClient.USER_AGENT)
        .setDefaultRequestProperties(mapOf("Referer" to BiliApiClient.REFERER))
        .setTransferListener(realtimeTransferListener)

    private val liveDataSourceFactory = OkHttpDataSource.Factory(httpClient)
        .setUserAgent(BiliApiClient.USER_AGENT)
        .setDefaultRequestProperties(mapOf("Referer" to "https://live.bilibili.com/"))
        .setTransferListener(realtimeTransferListener)

    // External/DLNA sources must not leak Bilibili Referer or browser headers to third-party/LAN servers.
    private val externalDataSourceFactory = OkHttpDataSource.Factory(httpClient)
        .setTransferListener(realtimeTransferListener)

    private val isLowMemoryTier: Boolean = run {
        val maxHeapMb = Runtime.getRuntime().maxMemory() / (1024L * 1024L)
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        maxHeapMb <= 256L || (am?.isLowRamDevice == true)
    }

    private val loadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            if (isLowMemoryTier) 6_000 else 8_000,
            if (isLowMemoryTier) 16_000 else 22_000,
            if (isLowMemoryTier) 500 else 400,
            if (isLowMemoryTier) 1_200 else 1_100
        )
        .setTargetBufferBytes((if (isLowMemoryTier) 12 else 16) * 1024 * 1024)
        .setPrioritizeTimeOverSizeThresholds(!isLowMemoryTier)
        .build()

    private val renderersFactory = DefaultRenderersFactory(appContext)
        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
        .setEnableDecoderFallback(true)

    @Volatile var isAppForeground: Boolean = true
    fun pauseForBackground() {
        isAppForeground = false
        exoPlayer.volume = 0f
        exoPlayer.playWhenReady = false
        exoPlayer.pause()
    }
    fun resumeForeground() {
        isAppForeground = true
        exoPlayer.volume = 1f
    }

    val exoPlayer: ExoPlayer = ExoPlayer.Builder(appContext, renderersFactory)
        .setLoadControl(loadControl)
        .setBandwidthMeter(bandwidthMeter)
        .experimentalSetDynamicSchedulingEnabled(true)
        .setStuckBufferingDetectionTimeoutMs(12_000)
        .setStuckPlayingDetectionTimeoutMs(8_000)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            true
        )
        .build()

    private val _state = MutableStateFlow(OndaPlayerState())
    val state: StateFlow<OndaPlayerState> = _state.asStateFlow()

    private var surfaceView: SurfaceView? = null
    @Volatile private var lastVideoUrl: String = ""
    @Volatile private var lastAudioUrl: String = ""
    @Volatile private var playStartElapsedMs: Long = 0L

    private val playerListener = object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) {
            val w = videoSize.width
            val h = videoSize.height
            if (w > 0 && h > 0) {
                val sar = if (videoSize.pixelWidthHeightRatio > 0f) videoSize.pixelWidthHeightRatio else 1f
                val raw = (w * sar) / h.toFloat()
                val rot = videoSize.unappliedRotationDegrees
                val eff = if (rot == 90 || rot == 270) (1f / raw) else raw
                _state.update { it.copy(
                    videoAspectRatio = eff.coerceIn(0.35f, 3.2f),
                    videoWidth = if (rot == 90 || rot == 270) h else w,
                    videoHeight = if (rot == 90 || rot == 270) w else h
                ) }
                OndaDiagnostics.log("Player", "VideoSize ${w}x${h} sar=$sar rot=$rot ratio=%.3f".format(Locale.US, eff))
            }
        }
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                OndaCdnHealthTracker.recordSuccess(lastVideoUrl)
                OndaCdnHealthTracker.recordSuccess(lastAudioUrl)
            }
            _state.update { it.copy(isPlaying = isPlaying) }
        }
        override fun onPlaybackStateChanged(playbackState: Int) {
            val dur = exoPlayer.duration.coerceAtLeast(0L)
            _state.update { it.copy(
                isBuffering = playbackState == Player.STATE_BUFFERING,
                durationMs = if (dur > 0L) dur else it.durationMs
            ) }
            if (playbackState == Player.STATE_ENDED) onVideoEnded()
        }
        override fun onRenderedFirstFrame() {
            val started = playStartElapsedMs
            if (started > 0L) {
                val ttff = (SystemClock.elapsedRealtime() - started).coerceAtLeast(1L)
                playStartElapsedMs = 0L
                OndaCdnHealthTracker.recordStartupLatency(lastVideoUrl, ttff)
                OndaDiagnostics.log("Player", "FirstFrame ${ttff}ms host=${OndaCdnHealthTracker.extractHost(lastVideoUrl)}")
            }
            _state.update { it.copy(firstFrameRendered = true) }
        }
        override fun onPlayerError(error: PlaybackException) {
            val c1 = error.cause
            val c2 = c1?.cause
            val detail = buildString {
                append(error.errorCodeName)
                if (c1 != null) append(" | ${c1.javaClass.simpleName}: ${c1.message?.take(80)}")
                if (c2 != null) append(" -> ${c2.javaClass.simpleName}: ${c2.message?.take(60)}")
            }
            if (!OndaCdnHealthTracker.isDecodeError(detail)) {
                OndaCdnHealthTracker.recordFailure(lastVideoUrl)
                val audioHost = OndaCdnHealthTracker.extractHost(lastAudioUrl)
                if (audioHost.isNotBlank() && detail.contains(audioHost, ignoreCase = true)) {
                    OndaCdnHealthTracker.recordFailure(lastAudioUrl)
                }
            }
            OndaDiagnostics.log("Player", "Error $detail host=${OndaCdnHealthTracker.extractHost(lastVideoUrl)}")
            _state.update { it.copy(errorMsg = detail, isBuffering = false) }
            onErrorFallback(detail)
        }
    }

    init {
        runCatching { exoPlayer.setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC) }
        exoPlayer.addListener(playerListener)
    }

    /** Sample true live network transfer speed (bytes/sec) — never returns ExoPlayer's fake 307KB/s default! */
    fun currentHost(): String = OndaCdnHealthTracker.extractHost(lastVideoUrl)
    fun markCurrentHostStalled() {
        OndaCdnHealthTracker.recordStall(lastVideoUrl)
        OndaCdnHealthTracker.recordStall(lastAudioUrl)
        OndaDiagnostics.log("Player", "Stall penalized host=${OndaCdnHealthTracker.extractHost(lastVideoUrl)}")
    }
    fun bufferedAheadSec(): Float = ((exoPlayer.bufferedPosition - exoPlayer.currentPosition).coerceAtLeast(0L) / 1000f)

    fun sampleRealtimeSpeed(): Long {
        val now = SystemClock.elapsedRealtime()
        val dt = (now - lastSampleTimeMs).coerceAtLeast(1L)
        if (dt < 350L) return _state.value.realtimeBytesPerSec
        val cur = transferredBytes.get()
        val delta = (cur - lastSampleBytes).coerceAtLeast(0L)
        val bps = (delta * 1000L) / dt
        lastSampleBytes = cur
        lastSampleTimeMs = now
        _state.update { it.copy(realtimeBytesPerSec = bps) }
        return bps
    }

    fun estimatedBandwidthBps(): Long {
        val live = _state.value.realtimeBytesPerSec * 8L
        return if (live > 0L) live else bandwidthMeter.bitrateEstimate
    }

    fun pickBestStreamIndex(streams: List<BiliStreamOption>, pref: QualityPref): Int {
        if (streams.isEmpty()) return 0
        val firstPlayable = streams.indexOfFirst { !it.isLocked }.coerceAtLeast(0)
        if (pref != QualityPref.AUTO) {
            val exact = streams.indexOfFirst { !it.isLocked && it.qn == pref.qn }
            if (exact >= 0) return exact
            val below = streams.withIndex()
                .filter { !it.value.isLocked && it.value.qn <= pref.qn }
                .maxByOrNull { it.value.qn }
                ?.index
            return below ?: firstPlayable
        }
        val dvOk = supportsDolbyVisionHardware()
        val hdrOk = supportsHdrHardware(appContext)
        val estBps = estimatedBandwidthBps().coerceAtLeast(8_000_000L)
        val safeBudget = (estBps * 0.72).toLong()
        val fit = streams.withIndex()
            .filter { (_, opt) ->
                if (opt.isLocked) return@filter false
                val hwOk = when (opt.qn) {
                    126 -> dvOk
                    125 -> hdrOk
                    else -> true
                }
                hwOk && (opt.bandwidth <= 0L || opt.bandwidth <= safeBudget)
            }
            .maxByOrNull { it.value.qn }
            ?.index
        if (fit != null) return fit
        val lowestPlayable = streams.withIndex()
            .filter { !it.value.isLocked }
            .minByOrNull { it.value.qn }
            ?.index
        return lowestPlayable ?: firstPlayable
    }

    fun setInitialHintRatio(w: Int, h: Int, rotate: Int) {
        if (w > 0 && h > 0) {
            val raw = w.toFloat() / h.toFloat()
            val eff = if (rotate == 1) (1f / raw) else raw
            _state.update { it.copy(videoAspectRatio = eff.coerceIn(0.35f, 3.2f)) }
        }
    }

    fun attachSurface(sv: SurfaceView) {
        surfaceView = sv
        exoPlayer.setVideoSurfaceView(sv)
    }

    fun playStream(option: BiliStreamOption, startPosMs: Long, speed: Float, backupIdx: Int = 0, useAltCodec: Boolean = false, forceStandardAudio: Boolean = false, autoPlay: Boolean = true) {
        _state.update { it.copy(isBuffering = true, errorMsg = null, playbackSpeed = speed, realtimeBytesPerSec = 0L, durationMs = 0L, firstFrameRendered = false) }
        lastSampleBytes = transferredBytes.get()
        lastSampleTimeMs = SystemClock.elapsedRealtime()
        val prevVHost = if (backupIdx > 0) OndaCdnHealthTracker.extractHost(lastVideoUrl) else ""
        val selectedV = OndaCdnHealthTracker.selectStreamUrl(listOf(option.videoUrl) + option.backupVideoUrls, backupIdx, excludeHost = prevVHost)
        val vUrl = when {
            useAltCodec && option.altVideoUrl.isNotBlank() -> option.altVideoUrl
            selectedV.isNotBlank() -> selectedV
            else -> option.videoUrl
        }
        val prevAHost = if (backupIdx > 0) OndaCdnHealthTracker.extractHost(lastAudioUrl) else ""
        val selectedA = OndaCdnHealthTracker.selectStreamUrl(listOf(option.audioUrl) + option.backupAudioUrls, backupIdx, excludeHost = prevAHost)
        val aUrl = when {
            forceStandardAudio && option.backupAudioUrls.isNotEmpty() -> option.backupAudioUrls.last()
            selectedA.isNotBlank() -> selectedA
            else -> option.audioUrl
        }
        lastVideoUrl = vUrl
        lastAudioUrl = aUrl
        playStartElapsedMs = SystemClock.elapsedRealtime()
        val vUri = Uri.parse(vUrl)
        val vHost = vUri.host.orEmpty()
        val cid = if (useAltCodec && option.altCodecId > 0) option.altCodecId else option.codecId
        OndaDiagnostics.log("Player", "Start qn=${option.qn} codec=$cid durl=${option.isDurlFallback} host=$vHost bIdx=$backupIdx alt=$useAltCodec")
        val vSrc = ProgressiveMediaSource.Factory(dataSourceFactory)
            .createMediaSource(MediaItem.fromUri(vUri))
        val source = if (!option.isDurlFallback && aUrl.isNotBlank()) {
            val aSrc = ProgressiveMediaSource.Factory(dataSourceFactory)
                .createMediaSource(MediaItem.fromUri(Uri.parse(aUrl)))
            MergingMediaSource(vSrc, aSrc)
        } else vSrc
        exoPlayer.setMediaSource(source, startPosMs.coerceAtLeast(0L))
        exoPlayer.playbackParameters = PlaybackParameters(speed)
        exoPlayer.prepare()
        val shouldPlay = isAppForeground && autoPlay
        exoPlayer.volume = if (isAppForeground) 1f else 0f; exoPlayer.playWhenReady = shouldPlay
    }

    fun playLiveStream(option: BiliStreamOption, backupIdx: Int = 0) {
        _state.update { it.copy(isBuffering = true, errorMsg = null, playbackSpeed = 1.0f, realtimeBytesPerSec = 0L, durationMs = 0L, firstFrameRendered = false) }
        lastSampleBytes = transferredBytes.get()
        lastSampleTimeMs = SystemClock.elapsedRealtime()
        val prevHost = if (backupIdx > 0) OndaCdnHealthTracker.extractHost(lastVideoUrl) else ""
        val url = OndaCdnHealthTracker.selectStreamUrl(listOf(option.videoUrl) + option.backupVideoUrls, backupIdx, excludeHost = prevHost).ifBlank { option.videoUrl }
        lastVideoUrl = url
        lastAudioUrl = ""
        playStartElapsedMs = SystemClock.elapsedRealtime()
        val isHls = url.contains(".m3u8", ignoreCase = true)
        val uri = Uri.parse(url)
        val hostName = uri.host.orEmpty()
        OndaDiagnostics.log("Live", "Start hls=$isHls qn=${option.qn} host=$hostName bIdx=$backupIdx")
        val mediaItem = MediaItem.Builder()
            .setUri(uri)
            .setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(2_500L)
                    .setMinOffsetMs(1_500L)
                    .setMaxOffsetMs(5_000L)
                    .setMinPlaybackSpeed(0.97f)
                    .setMaxPlaybackSpeed(1.06f)
                    .build()
            )
            .build()
        val source = if (isHls) {
            HlsMediaSource.Factory(liveDataSourceFactory).createMediaSource(mediaItem)
        } else {
            ProgressiveMediaSource.Factory(liveDataSourceFactory).createMediaSource(mediaItem)
        }
        exoPlayer.setMediaSource(source)
        exoPlayer.playbackParameters = PlaybackParameters(1.0f)
        exoPlayer.prepare()
        exoPlayer.volume = if (isAppForeground) 1f else 0f; exoPlayer.playWhenReady = isAppForeground
    }

    fun playExternalUrl(url: String, startPosMs: Long = 0L) {
        _state.update { it.copy(isBuffering = true, errorMsg = null, playbackSpeed = 1.0f, realtimeBytesPerSec = 0L, durationMs = 0L, firstFrameRendered = false) }
        lastSampleBytes = transferredBytes.get()
        lastSampleTimeMs = SystemClock.elapsedRealtime()
        lastVideoUrl = url
        lastAudioUrl = ""
        playStartElapsedMs = SystemClock.elapsedRealtime()
        val isHls = url.contains(".m3u8", ignoreCase = true)
        OndaDiagnostics.log("DLNA", "PlayExternal hls=$isHls uri=${url.take(80)}")
        val mediaItem = MediaItem.fromUri(Uri.parse(url))
        val source = if (isHls) {
            HlsMediaSource.Factory(externalDataSourceFactory).createMediaSource(mediaItem)
        } else {
            ProgressiveMediaSource.Factory(externalDataSourceFactory).createMediaSource(mediaItem)
        }
        exoPlayer.setMediaSource(source, startPosMs.coerceAtLeast(0L))
        exoPlayer.playbackParameters = PlaybackParameters(1.0f)
        exoPlayer.prepare()
        exoPlayer.volume = if (isAppForeground) 1f else 0f; exoPlayer.playWhenReady = isAppForeground
    }

    fun setScrubbingMode(enabled: Boolean) {
        runCatching { exoPlayer.isScrubbingModeEnabled = enabled }
    }

    fun setPlaying(play: Boolean) {
        if (play && !isAppForeground) {
            exoPlayer.volume = 0f
            exoPlayer.playWhenReady = false
            exoPlayer.pause()
            return
        }
        if (play) exoPlayer.volume = 1f
        exoPlayer.playWhenReady = play
        if (!play) exoPlayer.pause()
    }

    fun togglePlayPause(): Boolean {
        if (!isAppForeground) {
            exoPlayer.volume = 0f
            exoPlayer.playWhenReady = false
            exoPlayer.pause()
            return false
        }
        if (exoPlayer.playbackState == Player.STATE_IDLE && exoPlayer.mediaItemCount > 0) {
            exoPlayer.volume = 1f
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true
            return true
        }
        val next = !exoPlayer.playWhenReady
        if (next) exoPlayer.volume = 1f
        exoPlayer.playWhenReady = next
        return next
    }

    fun setSpeed(speed: Float) {
        exoPlayer.playbackParameters = PlaybackParameters(speed)
        _state.update { it.copy(playbackSpeed = speed) }
    }

    fun seekTo(posMs: Long) {
        exoPlayer.seekTo(posMs.coerceAtLeast(0L))
    }

    fun releaseSafely() {
        if (!released.compareAndSet(false, true)) return
        runCatching { exoPlayer.removeListener(playerListener) }
        runCatching { exoPlayer.pause() }
        runCatching { surfaceView?.let { exoPlayer.clearVideoSurfaceView(it) } }
        runCatching { exoPlayer.clearVideoSurface() }
        runCatching { exoPlayer.stop() }
        runCatching { exoPlayer.clearMediaItems() }
        runCatching { exoPlayer.release() }
        surfaceView = null
    }

    companion object {
        private fun hasHardwareDecoder(mimeType: String): Boolean = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                if (info.isEncoder) return@any false
                if (!info.supportedTypes.any { t -> t.equals(mimeType, ignoreCase = true) }) return@any false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    !info.isSoftwareOnly && info.isHardwareAccelerated
                } else {
                    val name = info.name.lowercase(Locale.ROOT)
                    !name.startsWith("omx.google.") && !name.startsWith("c2.android.") && !name.contains(".sw.")
                }
            }
        }.getOrDefault(false)

        private val hevcHwCached: Boolean by lazy { hasHardwareDecoder("video/hevc") }
        private val dvHwCached: Boolean by lazy { hasHardwareDecoder("video/dolby-vision") }

        fun supportsHevcHardware(): Boolean = hevcHwCached

        fun supportsDolbyVisionHardware(): Boolean = dvHwCached

        fun supportsHdrHardware(context: Context): Boolean = runCatching {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? android.hardware.display.DisplayManager
            val hdrTypes = dm?.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.hdrCapabilities?.supportedHdrTypes
            val displayHdr = hdrTypes != null && hdrTypes.isNotEmpty()
            displayHdr && supportsHevcHardware()
        }.getOrDefault(false)
    }
}
