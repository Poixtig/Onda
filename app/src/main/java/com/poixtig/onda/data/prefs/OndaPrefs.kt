package com.poixtig.onda.data.prefs

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class CacheLimitTier(val label: String, val limitMb: Int) {
    MB_64("64 MB", 64),
    MB_128("128 MB（推荐）", 128),
    MB_256("256 MB", 256);

    fun effectiveCapBytes(cacheDir: java.io.File): Long {
        val avail = runCatching { android.os.StatFs(cacheDir.absolutePath).availableBytes }.getOrDefault(1024L * 1024L * 1024L)
        val safeFreeFloor = 500L * 1024L * 1024L
        val maxByDisk = (avail - safeFreeFloor).coerceAtLeast(64L * 1024L * 1024L)
        return minOf(limitMb.toLong() * 1024L * 1024L, maxByDisk)
    }

    companion object {
        fun fromName(raw: String?): CacheLimitTier = when (raw) {
            "MB_512", "UNLIMITED" -> MB_256
            else -> entries.firstOrNull { it.name == raw } ?: MB_128
        }
    }
}

enum class OndaUpdateChannel(val label: String) {
    STABLE("正式版 (Stable)"),
    BETA("测试版 (Beta)")
}

enum class UpBingeMode(val label: String, val shortLabel: String) {
    ASCENDING("正序连播 (旧→新)", "正序连播"),
    DESCENDING("倒序连播 (新→旧)", "倒序连播"),
    OFF("关闭连播", "关闭连播")
}

enum class ThemeMode(val label: String) {
    LIGHT("浅色模式"), DARK("深色模式"), SYSTEM("跟随系统")
}

enum class DnsMode(val label: String) {
    IPV4_FIRST("IPv4 优先"), SYSTEM("系统自动"), IPV4_ONLY("仅 IPv4"), IPV6_FIRST("IPv6 优先")
}

enum class QualityPref(val label: String, val qn: Int) {
    AUTO("自动 (按网速)", 127),
    Q_8K("8K 超高清", 127),
    Q_DOLBY("杜比视界", 126),
    Q_HDR("HDR 真彩", 125),
    Q_4K("4K 超清", 120),
    Q_1080P60("1080P 60帧", 116),
    Q_1080P_PLUS("1080P 高码率", 112),
    Q_1080P("1080P 高清", 80),
    Q_720P("720P 高清", 64),
    Q_480P("480P 清晰", 32),
    Q_360P("360P 流畅", 16)
}

enum class AspectMode(val label: String) {
    FIT("自适应 (推荐)"),
    R16_9("16:9 画面"),
    R4_3("4:3 画面"),
    FILL("铺满屏幕")
}

enum class CodecPref(val label: String, val codecid: Int) {
    AUTO("自动 (硬件自适应)", 0),
    HEVC("HEVC / H.265 优先", 12),
    AV1("AV1 优先", 13),
    AVC("H.264 / AVC 优先", 7)
}

enum class LiquidGlassMode(
    val label: String,
    val alphaTopDark: Float,
    val alphaBottomDark: Float,
    val alphaTopLight: Float,
    val alphaBottomLight: Float,
    val rimAlpha: Float
) {
    CLEAR("通透", 0.76f, 0.85f, 0.84f, 0.90f, 0.48f),
    BALANCED("均衡", 0.82f, 0.90f, 0.88f, 0.93f, 0.44f),
    DEEP("深邃", 0.90f, 0.96f, 0.94f, 0.98f, 0.34f),
    SOLID("降低透明度（纯色）", 1.0f, 1.0f, 1.0f, 1.0f, 0.22f)
}

data class OndaSettings(
    val themeMode: ThemeMode = ThemeMode.LIGHT,
    val dnsMode: DnsMode = DnsMode.IPV4_FIRST,
    val qualityPref: QualityPref = QualityPref.AUTO,
    val codecPref: CodecPref = CodecPref.AUTO,
    val aspectMode: AspectMode = AspectMode.FIT,
    val forceH264: Boolean = false,
    val playbackSpeed: Float = 1.0f,
    val autoPlayNext: Boolean = true,
    val skipOpEd: Boolean = true,
    val danmakuEnabled: Boolean = true,
    val danmakuOpacity: Float = 0.85f,
    val danmakuDedupMerge: Boolean = true,
    val danmakuBlockColor: Boolean = false,
    val danmakuAiLevel: Int = 3,
    val danmakuAreaRatio: Float = 0.50f,
    val danmakuAntiBlock: Boolean = true,
    val sessdata: String = "",
    val biliJct: String = "",
    val dedeUserId: String = "",
    val buvid3: String = "",
    val buvid4: String = "",
    val nickname: String = "",
    val searchHistory: List<String> = emptyList(),
    val dislikedBvids: List<String> = emptyList(),
    val dlnaCastEnabled: Boolean = true,
    val subtitleEnabled: Boolean = true,
    val sponsorBlockEnabled: Boolean = true,
    val liveDanmakuWaterfall: Boolean = true,
    val startupAutoPlayRecommend: Boolean = true,
    val showPlayerStats: Boolean = false,
    val subtitleSizeScale: Float = 1.0f,
    val sleepTimerMinutes: Int = 0,
    val liquidGlassMode: LiquidGlassMode = LiquidGlassMode.BALANCED,
    val homeGridColumns: Int = 4,
    val showClockCapsule: Boolean = true,
    val cacheLimitTier: CacheLimitTier = CacheLimitTier.MB_128,
    val upBingeMode: UpBingeMode = UpBingeMode.ASCENDING, val updateChannel: OndaUpdateChannel = OndaUpdateChannel.STABLE, val reduceMotion: Boolean = false
) {
    val isLoggedIn: Boolean get() = sessdata.isNotBlank() && dedeUserId.isNotBlank()
    val effectiveCodecPref: CodecPref get() = if (forceH264) CodecPref.AVC else codecPref

    fun buildCookieHeader(): String = buildList {
        if (buvid3.isNotBlank()) add("buvid3=$buvid3")
        if (buvid4.isNotBlank()) add("buvid4=$buvid4")
        if (sessdata.isNotBlank()) add("SESSDATA=$sessdata")
        if (biliJct.isNotBlank()) add("bili_jct=$biliJct")
        if (dedeUserId.isNotBlank()) add("DedeUserID=$dedeUserId")
    }.joinToString("; ")
}

data class PgcWatchProgress(val epId: Long, val epIdx: Int, val progressRatio: Float)

class OndaPreferences(context: Context) {
    private val sp = context.getSharedPreferences("onda_prefs_v1", Context.MODE_PRIVATE)
    private val updateLock = Any()
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<OndaSettings> = _settings.asStateFlow()

    private fun readStringList(key: String, maxItems: Int): List<String> {
        val raw = sp.getString(key, "").orEmpty().trim()
        if (raw.isEmpty()) return emptyList()
        if (raw.startsWith("[")) {
            val parsed = runCatching {
                val arr = org.json.JSONArray(raw)
                buildList {
                    for (i in 0 until arr.length()) {
                        val s = arr.optString(i)
                        if (s.isNotBlank()) add(s)
                    }
                }
            }.getOrNull()
            if (parsed != null) return parsed.distinct().take(maxItems)
        }
        return raw.split("|").filter { it.isNotBlank() }.distinct().take(maxItems)
    }

    private fun encodeStringList(items: List<String>, maxItems: Int): String {
        val arr = org.json.JSONArray()
        items.distinct().take(maxItems).forEach { if (it.isNotBlank()) arr.put(it) }
        return arr.toString()
    }

    private fun Float.safeClamp(min: Float, max: Float, fallback: Float): Float =
        if (isFinite()) coerceIn(min, max) else fallback

    private fun load(): OndaSettings = OndaSettings(
        themeMode = runCatching { ThemeMode.valueOf(sp.getString("themeMode", ThemeMode.LIGHT.name) ?: ThemeMode.LIGHT.name) }.getOrDefault(ThemeMode.LIGHT),
        liquidGlassMode = runCatching { LiquidGlassMode.valueOf(sp.getString("liquidGlassMode", LiquidGlassMode.BALANCED.name) ?: LiquidGlassMode.BALANCED.name) }.getOrDefault(LiquidGlassMode.BALANCED),
        dnsMode = runCatching { DnsMode.valueOf(sp.getString("dnsMode", DnsMode.IPV4_FIRST.name) ?: DnsMode.IPV4_FIRST.name) }.getOrDefault(DnsMode.IPV4_FIRST),
        qualityPref = runCatching { QualityPref.valueOf(sp.getString("qualityPref", QualityPref.AUTO.name) ?: QualityPref.AUTO.name) }.getOrDefault(QualityPref.AUTO),
        codecPref = runCatching { CodecPref.valueOf(sp.getString("codecPref", CodecPref.AUTO.name) ?: CodecPref.AUTO.name) }.getOrDefault(CodecPref.AUTO),
        aspectMode = runCatching { AspectMode.valueOf(sp.getString("aspectMode", AspectMode.FIT.name) ?: AspectMode.FIT.name) }.getOrDefault(AspectMode.FIT),
        forceH264 = sp.getBoolean("forceH264", false),
        playbackSpeed = sp.getFloat("playbackSpeed", 1.0f).safeClamp(0.5f, 3.0f, 1.0f),
        autoPlayNext = sp.getBoolean("autoPlayNext", true),
        skipOpEd = sp.getBoolean("skipOpEd", true),
        danmakuEnabled = sp.getBoolean("danmakuEnabled", true),
        danmakuOpacity = sp.getFloat("danmakuOpacity", 0.85f).safeClamp(0.2f, 1.0f, 0.85f),
        danmakuDedupMerge = sp.getBoolean("danmakuDedupMerge", true),
        danmakuBlockColor = sp.getBoolean("danmakuBlockColor", false),
        danmakuAiLevel = sp.getInt("danmakuAiLevel", 3).coerceIn(0, 10),
        danmakuAreaRatio = sp.getFloat("danmakuAreaRatio", 0.50f).safeClamp(0.25f, 1.0f, 0.50f),
        danmakuAntiBlock = sp.getBoolean("danmakuAntiBlock", true),
        sessdata = sp.getString("sessdata", "").orEmpty(),
        biliJct = sp.getString("biliJct", "").orEmpty(),
        dedeUserId = sp.getString("dedeUserId", "").orEmpty(),
        buvid3 = sp.getString("buvid3", "").orEmpty(),
        buvid4 = sp.getString("buvid4", "").orEmpty(),
        nickname = sp.getString("nickname", "").orEmpty(),
        searchHistory = readStringList("searchHistory", 10),
        dislikedBvids = readStringList("dislikedBvids", 120),
        dlnaCastEnabled = sp.getBoolean("dlnaCastEnabled", true),
        subtitleEnabled = sp.getBoolean("subtitleEnabled", true),
        sponsorBlockEnabled = sp.getBoolean("sponsorBlockEnabled", true),
        liveDanmakuWaterfall = sp.getBoolean("liveDanmakuWaterfall", true),
        startupAutoPlayRecommend = sp.getBoolean("startupAutoPlayRecommend", true),
        showPlayerStats = sp.getBoolean("showPlayerStats", false),
        reduceMotion = sp.getBoolean("reduceMotion", false),
        subtitleSizeScale = sp.getFloat("subtitleSizeScale", 1.0f).safeClamp(0.9f, 1.6f, 1.0f),
        sleepTimerMinutes = sp.getInt("sleepTimerMinutes", 0).coerceIn(-1, 240),
        homeGridColumns = sp.getInt("homeGridColumns", 4).coerceIn(3, 4),
        showClockCapsule = sp.getBoolean("showClockCapsule", true),
        cacheLimitTier = CacheLimitTier.fromName(sp.getString("cacheLimitTier", CacheLimitTier.MB_128.name)),
        upBingeMode = runCatching { UpBingeMode.valueOf(sp.getString("upBingeMode", UpBingeMode.ASCENDING.name) ?: UpBingeMode.ASCENDING.name) }.getOrDefault(UpBingeMode.ASCENDING),
        updateChannel = runCatching { OndaUpdateChannel.valueOf(sp.getString("updateChannel", "STABLE") ?: "STABLE") }.getOrDefault(OndaUpdateChannel.STABLE)
    )

    fun update(transform: (OndaSettings) -> OndaSettings) {
        synchronized(updateLock) {
            val prev = _settings.value
            val rawNext = transform(prev)
            val next = rawNext.copy(
                playbackSpeed = rawNext.playbackSpeed.safeClamp(0.5f, 3.0f, 1.0f),
                danmakuOpacity = rawNext.danmakuOpacity.safeClamp(0.2f, 1.0f, 0.85f),
                danmakuAreaRatio = rawNext.danmakuAreaRatio.safeClamp(0.25f, 1.0f, 0.50f),
                subtitleSizeScale = rawNext.subtitleSizeScale.safeClamp(0.9f, 1.6f, 1.0f),
                sleepTimerMinutes = rawNext.sleepTimerMinutes.coerceIn(-1, 240),
                searchHistory = rawNext.searchHistory.distinct().take(10),
                dislikedBvids = rawNext.dislikedBvids.distinct().take(120)
            )
            if (next == prev) return
            _settings.value = next
            val ed = sp.edit()
            if (next.themeMode != prev.themeMode) ed.putString("themeMode", next.themeMode.name)
            if (next.dnsMode != prev.dnsMode) ed.putString("dnsMode", next.dnsMode.name)
            if (next.qualityPref != prev.qualityPref) ed.putString("qualityPref", next.qualityPref.name)
            if (next.codecPref != prev.codecPref) ed.putString("codecPref", next.codecPref.name)
            if (next.aspectMode != prev.aspectMode) ed.putString("aspectMode", next.aspectMode.name)
            if (next.forceH264 != prev.forceH264) ed.putBoolean("forceH264", next.forceH264)
            if (next.playbackSpeed != prev.playbackSpeed) ed.putFloat("playbackSpeed", next.playbackSpeed)
            if (next.autoPlayNext != prev.autoPlayNext) ed.putBoolean("autoPlayNext", next.autoPlayNext)
            if (next.skipOpEd != prev.skipOpEd) ed.putBoolean("skipOpEd", next.skipOpEd)
            if (next.danmakuEnabled != prev.danmakuEnabled) ed.putBoolean("danmakuEnabled", next.danmakuEnabled)
            if (next.danmakuOpacity != prev.danmakuOpacity) ed.putFloat("danmakuOpacity", next.danmakuOpacity)
            if (next.danmakuDedupMerge != prev.danmakuDedupMerge) ed.putBoolean("danmakuDedupMerge", next.danmakuDedupMerge)
            if (next.danmakuBlockColor != prev.danmakuBlockColor) ed.putBoolean("danmakuBlockColor", next.danmakuBlockColor)
            if (next.danmakuAiLevel != prev.danmakuAiLevel) ed.putInt("danmakuAiLevel", next.danmakuAiLevel)
            if (next.danmakuAreaRatio != prev.danmakuAreaRatio) ed.putFloat("danmakuAreaRatio", next.danmakuAreaRatio)
            if (next.danmakuAntiBlock != prev.danmakuAntiBlock) ed.putBoolean("danmakuAntiBlock", next.danmakuAntiBlock)
            if (next.sessdata != prev.sessdata) ed.putString("sessdata", next.sessdata)
            if (next.biliJct != prev.biliJct) ed.putString("biliJct", next.biliJct)
            if (next.dedeUserId != prev.dedeUserId) ed.putString("dedeUserId", next.dedeUserId)
            if (next.buvid3 != prev.buvid3) ed.putString("buvid3", next.buvid3)
            if (next.buvid4 != prev.buvid4) ed.putString("buvid4", next.buvid4)
            if (next.nickname != prev.nickname) ed.putString("nickname", next.nickname)
            if (next.searchHistory != prev.searchHistory) ed.putString("searchHistory", encodeStringList(next.searchHistory, 10))
            if (next.dislikedBvids != prev.dislikedBvids) ed.putString("dislikedBvids", encodeStringList(next.dislikedBvids, 120))
            if (next.dlnaCastEnabled != prev.dlnaCastEnabled) ed.putBoolean("dlnaCastEnabled", next.dlnaCastEnabled)
            if (next.subtitleEnabled != prev.subtitleEnabled) ed.putBoolean("subtitleEnabled", next.subtitleEnabled)
            if (next.sponsorBlockEnabled != prev.sponsorBlockEnabled) ed.putBoolean("sponsorBlockEnabled", next.sponsorBlockEnabled)
            if (next.liveDanmakuWaterfall != prev.liveDanmakuWaterfall) ed.putBoolean("liveDanmakuWaterfall", next.liveDanmakuWaterfall)
            if (next.startupAutoPlayRecommend != prev.startupAutoPlayRecommend) ed.putBoolean("startupAutoPlayRecommend", next.startupAutoPlayRecommend)
            if (next.showPlayerStats != prev.showPlayerStats) ed.putBoolean("showPlayerStats", next.showPlayerStats)
            if (next.reduceMotion != prev.reduceMotion) ed.putBoolean("reduceMotion", next.reduceMotion)
            if (next.subtitleSizeScale != prev.subtitleSizeScale) ed.putFloat("subtitleSizeScale", next.subtitleSizeScale)
            if (next.sleepTimerMinutes != prev.sleepTimerMinutes) ed.putInt("sleepTimerMinutes", next.sleepTimerMinutes)
            if (next.liquidGlassMode != prev.liquidGlassMode) ed.putString("liquidGlassMode", next.liquidGlassMode.name)
            if (next.homeGridColumns != prev.homeGridColumns) ed.putInt("homeGridColumns", next.homeGridColumns)
            if (next.showClockCapsule != prev.showClockCapsule) ed.putBoolean("showClockCapsule", next.showClockCapsule)
            if (next.cacheLimitTier != prev.cacheLimitTier) ed.putString("cacheLimitTier", next.cacheLimitTier.name)
            if (next.upBingeMode != prev.upBingeMode) ed.putString("upBingeMode", next.upBingeMode.name)
            if (next.updateChannel != prev.updateChannel) ed.putString("updateChannel", next.updateChannel.name)
            ed.apply()
        }
    }

    fun savePgcProgress(seasonId: Long, epId: Long, epIdx: Int, ratio: Float) {
        if (seasonId <= 0L) return
        val r = ratio.safeClamp(0f, 1f, 0f)
        synchronized(updateLock) {
            val ed = sp.edit().putString("pgc_prog_$seasonId", "$epId|$epIdx|$r")
            val index = readStringList("pgc_prog_lru", 200).toMutableList()
            val sidStr = seasonId.toString()
            index.remove(sidStr)
            index.add(0, sidStr)
            while (index.size > 200) {
                val dropped = index.removeAt(index.lastIndex)
                ed.remove("pgc_prog_$dropped")
            }
            ed.putString("pgc_prog_lru", encodeStringList(index, 200)).apply()
        }
    }

    fun getPgcProgress(seasonId: Long): PgcWatchProgress? {
        if (seasonId <= 0L) return null
        val raw = sp.getString("pgc_prog_$seasonId", null) ?: return null
        val parts = raw.split("|")
        if (parts.size < 3) return null
        val eid = parts[0].toLongOrNull() ?: return null
        val idx = parts[1].toIntOrNull() ?: return null
        val ratio = parts[2].toFloatOrNull()?.safeClamp(0f, 1f, 0f) ?: 0f
        return PgcWatchProgress(eid, idx, ratio)
    }
}
