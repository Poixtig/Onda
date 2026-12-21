package com.poixtig.onda.data.api

import androidx.compose.runtime.Immutable
import com.poixtig.onda.BuildConfig
import com.poixtig.onda.diag.OndaDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong

@Immutable
data class BiliChapter(val fromSec: Long, val toSec: Long, val title: String)
@Immutable
data class BiliSubtitleTrack(val lan: String, val lanDoc: String, val url: String)
@Immutable
data class BiliSubtitleCue(val fromMs: Long, val toMs: Long, val content: String)
@Immutable
data class BiliPlayerV2Meta(
    val chapters: List<BiliChapter> = emptyList(),
    val subtitles: List<BiliSubtitleTrack> = emptyList(),
    val graphVersion: Long = 0L
)
@Immutable
data class BiliSteinChoice(
    val id: Long,
    val cid: Long,
    val option: String,
    val isDefault: Boolean = false
)
@Immutable
data class BiliSteinEdgeInfo(
    val title: String = "",
    val edgeId: Long = 0L,
    val questionTitle: String = "",
    val showTimeSec: Long = -1L,
    val choices: List<BiliSteinChoice> = emptyList(),
    val isLeaf: Boolean = false
)
@Immutable
data class BiliAiPoint(val timestampSec: Long, val title: String, val content: String)
@Immutable
data class BiliAiSummary(val summary: String, val points: List<BiliAiPoint> = emptyList(), val errorHint: String? = null)
@Immutable
data class SponsorSegment(val startMs: Long, val endMs: Long, val category: String)
@Immutable
data class BiliVideoshotInfo(
    val images: List<String>,
    val imgXLen: Int,
    val imgYLen: Int,
    val imgXSize: Int,
    val imgYSize: Int,
    val indexSec: List<Int>
)

object BiliPlayerExtras {
    private const val UA = BiliApiClient.USER_AGENT

    /** Fetch official chapters (view_points) and CC/AI subtitle tracks via WBI /x/player/wbi/v2. */
    suspend fun fetchPlayerV2Meta(
        client: OkHttpClient,
        bvid: String,
        aid: Long,
        cid: Long,
        cookieHeader: String
    ): BiliPlayerV2Meta = withContext(Dispatchers.IO) {
        if ((bvid.isBlank() && aid <= 0L) || cid <= 0L) return@withContext BiliPlayerV2Meta()
        val params = LinkedHashMap<String, String>()
        if (bvid.isNotBlank()) params["bvid"] = bvid
        if (aid > 0L) params["aid"] = aid.toString()
        params["cid"] = cid.toString()

        val urls = buildList {
            if (BiliWbiSigner.hasValidKey()) {
                add("https://api.bilibili.com/x/player/wbi/v2?${BiliWbiSigner.signQuery(params)}")
            }
            val plain = params.entries.joinToString("&") { "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}" }
            add("https://api.bilibili.com/x/player/v2?$plain")
        }

        for (url in urls) {
            val res = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", UA)
                    .header("Referer", BiliApiClient.REFERER)
                    .apply { if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader) }
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val root = JSONObject(resp.body?.string().orEmpty())
                    if (root.optInt("code", -1) != 0) return@use null
                    val data = root.optJSONObject("data") ?: return@use null

                    val chapters = ArrayList<BiliChapter>()
                    val vps = data.optJSONArray("view_points")
                    if (vps != null) {
                        for (i in 0 until vps.length()) {
                            val o = vps.optJSONObject(i) ?: continue
                            val title = o.optString("content").trim()
                            val from = o.optLong("from", -1L)
                            val to = o.optLong("to", 0L)
                            if (title.isNotBlank() && from >= 0L) {
                                chapters.add(BiliChapter(from, to, title))
                            }
                        }
                    }

                    val subs = ArrayList<BiliSubtitleTrack>()
                    val subArr = data.optJSONObject("subtitle")?.optJSONArray("subtitles")
                    if (subArr != null) {
                        for (i in 0 until subArr.length()) {
                            val o = subArr.optJSONObject(i) ?: continue
                            val rawUrl = o.optString("subtitle_url").trim()
                            if (rawUrl.isBlank()) continue
                            val fullUrl = when {
                                rawUrl.startsWith("//") -> "https:$rawUrl"
                                rawUrl.startsWith("http://") -> rawUrl.replaceFirst("http://", "https://")
                                else -> rawUrl
                            }
                            if (!fullUrl.startsWith("https://")) continue
                            subs.add(
                                BiliSubtitleTrack(
                                    lan = o.optString("lan").trim(),
                                    lanDoc = o.optString("lan_doc").trim().ifBlank { o.optString("lan") },
                                    url = fullUrl
                                )
                            )
                        }
                    }
                    // Prioritize Chinese subtitles first
                    val sortedSubs = subs.sortedBy {
                        when {
                            it.lan.equals("zh-CN", true) -> 0
                            it.lan.equals("ai-zh", true) -> 1
                            it.lan.startsWith("zh", true) -> 2
                            else -> 3
                        }
                    }
                    val graphVersion = data.optJSONObject("interaction")?.optLong("graph_version", 0L) ?: 0L
                    if (chapters.isNotEmpty() || sortedSubs.isNotEmpty() || graphVersion > 0L) {
                        OndaDiagnostics.log("Extras", "v2meta cid=$cid chapters=${chapters.size} subs=${sortedSubs.size} steinGv=$graphVersion")
                    }
                    BiliPlayerV2Meta(chapters = chapters, subtitles = sortedSubs, graphVersion = graphVersion)
                }
            }.getOrNull()
            // Return immediately once an endpoint succeeds with code == 0 (avoid redundant second request).
            if (res != null) return@withContext res
        }
        BiliPlayerV2Meta()
    }

    /** Download & parse Bilibili JSON subtitle cues. */
    suspend fun fetchSubtitleCues(client: OkHttpClient, subtitleUrl: String): List<BiliSubtitleCue> = withContext(Dispatchers.IO) {
        val safeUrl = when {
            subtitleUrl.startsWith("//") -> "https:$subtitleUrl"
            subtitleUrl.startsWith("http://") -> subtitleUrl.replaceFirst("http://", "https://")
            else -> subtitleUrl
        }
        if (!safeUrl.startsWith("https://")) return@withContext emptyList()
        runCatching {
            val req = Request.Builder()
                .url(safeUrl)
                .header("User-Agent", UA)
                .header("Referer", BiliApiClient.REFERER)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList()
                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("body") ?: return@use emptyList()
                val out = ArrayList<BiliSubtitleCue>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val fromMs = (o.optDouble("from", -1.0) * 1000.0).roundToLong()
                    val toMs = (o.optDouble("to", -1.0) * 1000.0).roundToLong()
                    val txt = o.optString("content").trim()
                    if (fromMs >= 0L && toMs > fromMs && txt.isNotBlank()) {
                        out.add(BiliSubtitleCue(fromMs, toMs, txt))
                    }
                }
                out.sortBy { it.fromMs }
                out
            }
        }.getOrDefault(emptyList())
    }

    fun findActiveCue(cues: List<BiliSubtitleCue>, posMs: Long): String? {
        if (cues.isEmpty()) return null
        var lo = 0
        var hi = cues.size - 1
        var best = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].fromMs <= posMs) {
                best = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        // Scan backwards slightly to catch longer overlapping cues starting earlier.
        var i = best
        var checked = 0
        while (i >= 0 && checked < 8) {
            val cue = cues[i]
            if (posMs <= cue.toMs) return cue.content
            i--
            checked++
        }
        return null
    }

    /** Fetch concurrent viewers count ("同时在看人数"). */
    suspend fun fetchOnlineTotal(client: OkHttpClient, bvid: String, cid: Long, cookieHeader: String): String = withContext(Dispatchers.IO) {
        if (bvid.isBlank() || cid <= 0L) return@withContext ""
        runCatching {
            val encBv = URLEncoder.encode(bvid, "UTF-8")
            val req = Request.Builder()
                .url("https://api.bilibili.com/x/player/online/total?bvid=$encBv&cid=$cid")
                .header("User-Agent", UA)
                .header("Referer", BiliApiClient.REFERER)
                .apply { if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader) }
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use ""
                JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")?.optString("total").orEmpty().trim()
            }
        }.getOrDefault("")
    }

    /** On-demand official Bilibili AI video summary (called ONLY on explicit user click). */
    suspend fun fetchAiSummary(
        client: OkHttpClient,
        bvid: String,
        cid: Long,
        upMid: Long,
        cookieHeader: String
    ): BiliAiSummary = withContext(Dispatchers.IO) {
        if (bvid.isBlank() || cid <= 0L) return@withContext BiliAiSummary("", emptyList(), "当前视频不支持 AI 总结")
        if (cookieHeader.isBlank() || !cookieHeader.contains("SESSDATA=")) {
            return@withContext BiliAiSummary("", emptyList(), "请先登录 B 站账号后再查看官方 AI 总结")
        }
        runCatching {
            val params = LinkedHashMap<String, String>().apply {
                put("bvid", bvid)
                put("cid", cid.toString())
                if (upMid > 0L) put("up_mid", upMid.toString())
            }
            val query = if (BiliWbiSigner.hasValidKey()) BiliWbiSigner.signQuery(params)
            else params.entries.joinToString("&") { "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}" }
            val req = Request.Builder()
                .url("https://api.bilibili.com/x/web-interface/view/conclusion/get?$query")
                .header("User-Agent", UA)
                .header("Referer", BiliApiClient.REFERER)
                .header("Cookie", cookieHeader)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use BiliAiSummary("", emptyList(), "官方 AI 接口暂不可用 (HTTP ${resp.code})")
                val root = JSONObject(resp.body?.string().orEmpty())
                val code = root.optInt("code", -1)
                if (code != 0) return@use BiliAiSummary("", emptyList(), "暂无官方 AI 总结（code=$code）")
                val data = root.optJSONObject("data") ?: return@withContext BiliAiSummary("", emptyList(), "该视频暂无官方 AI 总结")
                val modelRes = data.optJSONObject("model_result")
                val summary = modelRes?.optString("summary").orEmpty().trim()
                val points = ArrayList<BiliAiPoint>()
                val outline = modelRes?.optJSONArray("outline")
                if (outline != null) {
                    for (i in 0 until outline.length()) {
                        val sec = outline.optJSONObject(i) ?: continue
                        val secTitle = sec.optString("title").trim()
                        val secTs = sec.optLong("timestamp", 0L)
                        val parts = sec.optJSONArray("part_outline")
                        if (parts != null && parts.length() > 0) {
                            for (j in 0 until parts.length()) {
                                val pt = parts.optJSONObject(j) ?: continue
                                val c = pt.optString("content").trim()
                                val ts = pt.optLong("timestamp", secTs)
                                if (c.isNotBlank()) points.add(BiliAiPoint(ts, secTitle, c))
                            }
                        } else if (secTitle.isNotBlank()) {
                            points.add(BiliAiPoint(secTs, "", secTitle))
                        }
                    }
                }
                if (summary.isBlank() && points.isEmpty()) {
                    BiliAiSummary("", emptyList(), "该视频暂无官方 AI 总结（或今日配额已达上限）")
                } else {
                    BiliAiSummary(summary, points, null)
                }
            }
        }.getOrElse {
            BiliAiSummary("", emptyList(), "拉取 AI 总结失败：${it.message?.take(40) ?: "网络异常"}")
        }
    }

    /** Fetch official Bilibili videoshot sprite index for seek preview thumbnails (strict 4s timeout). */
    suspend fun fetchVideoshot(
        client: OkHttpClient,
        bvid: String,
        cid: Long,
        cookieHeader: String
    ): BiliVideoshotInfo? = withContext(Dispatchers.IO) {
        if (bvid.isBlank() || cid <= 0L) return@withContext null
        runCatching {
            val fastClient = client.newBuilder()
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
                .build()
            val encBv = URLEncoder.encode(bvid, "UTF-8")
            val req = Request.Builder()
                .url("https://api.bilibili.com/x/player/videoshot?bvid=$encBv&cid=$cid&index=1")
                .header("User-Agent", UA)
                .header("Referer", BiliApiClient.REFERER)
                .apply { if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader) }
                .get()
                .build()
            fastClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val data = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data") ?: return@use null
                val imgArr = data.optJSONArray("image") ?: return@use null
                val imgs = ArrayList<String>(imgArr.length())
                for (i in 0 until imgArr.length()) {
                    val raw = imgArr.optString(i).trim()
                    if (raw.isNotBlank()) imgs.add(if (raw.startsWith("//")) "https:$raw" else raw)
                }
                if (imgs.isEmpty()) return@use null
                val xLen = data.optInt("img_x_len", 10).coerceAtLeast(1)
                val yLen = data.optInt("img_y_len", 10).coerceAtLeast(1)
                val xSize = data.optInt("img_x_size", 160).coerceAtLeast(16)
                val ySize = data.optInt("img_y_size", 90).coerceAtLeast(16)
                val idxArr = data.optJSONArray("index")
                val idxs = ArrayList<Int>(idxArr?.length() ?: 0)
                if (idxArr != null) {
                    for (i in 0 until idxArr.length()) idxs.add(idxArr.optInt(i, 0))
                }
                BiliVideoshotInfo(imgs, xLen, yLen, xSize, ySize, idxs)
            }
        }.getOrNull()
    }

    /** Fetch community sponsor/ad skip segments from BilibiliSponsorBlock (bsbsb.top) with strict 4s timeout. */
    suspend fun fetchSponsorSegments(client: OkHttpClient, bvid: String): List<SponsorSegment> = withContext(Dispatchers.IO) {
        if (bvid.isBlank()) return@withContext emptyList()
        runCatching {
            val fastClient = client.newBuilder()
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
                .build()
            val encBv = URLEncoder.encode(bvid, "UTF-8")
            val url = "https://bsbsb.top/api/skipSegments?videoID=$encBv&categories=%5B%22sponsor%22%5D"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "OndaTV/${BuildConfig.VERSION_NAME}")
                .get()
                .build()
            fastClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList()
                val arr = JSONArray(resp.body?.string().orEmpty())
                val out = ArrayList<SponsorSegment>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val seg = o.optJSONArray("segment") ?: continue
                    if (seg.length() < 2) continue
                    val startMs = (seg.optDouble(0, -1.0) * 1000.0).roundToLong()
                    val endMs = (seg.optDouble(1, -1.0) * 1000.0).roundToLong()
                    if (startMs >= 0L && endMs > startMs + 1_500L) {
                        out.add(SponsorSegment(startMs, endMs, o.optString("category", "sponsor")))
                    }
                }
                if (out.isNotEmpty()) OndaDiagnostics.log("SponsorBlock", "Found ${out.size} sponsor segs for $bvid")
                out.sortedBy { it.startMs }
            }
        }.getOrDefault(emptyList())
    }

    /** Fetch official interactive video node & branch choices via /x/stein/edgeinfo_v2. */
    suspend fun fetchSteinEdgeInfo(
        client: OkHttpClient,
        bvid: String,
        graphVersion: Long,
        edgeId: Long = 0L,
        cookieHeader: String = ""
    ): BiliSteinEdgeInfo? = withContext(Dispatchers.IO) {
        if (bvid.isBlank() || graphVersion <= 0L) return@withContext null
        runCatching {
            val encBv = URLEncoder.encode(bvid, "UTF-8")
            val edgeParam = if (edgeId > 0L) "&edge_id=$edgeId" else ""
            val url = "https://api.bilibili.com/x/stein/edgeinfo_v2?bvid=$encBv&graph_version=$graphVersion$edgeParam"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", UA)
                .header("Referer", BiliApiClient.REFERER)
                .apply { if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader) }
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val root = JSONObject(resp.body?.string().orEmpty())
                if (root.optInt("code", -1) != 0) return@use null
                val data = root.optJSONObject("data") ?: return@use null
                val title = data.optString("title").trim()
                val curEdgeId = data.optLong("edge_id", edgeId)
                val edgesObj = data.optJSONObject("edges")
                val qArr = edgesObj?.optJSONArray("questions")
                val q0 = qArr?.optJSONObject(0)
                val qTitle = q0?.optString("title").orEmpty().trim()
                val showTime = q0?.optLong("pause_video", -1L) ?: -1L
                val choicesArr = q0?.optJSONArray("choices")
                val choices = ArrayList<BiliSteinChoice>()
                if (choicesArr != null) {
                    for (i in 0 until choicesArr.length()) {
                        val c = choicesArr.optJSONObject(i) ?: continue
                        val cid = c.optLong("cid", 0L)
                        val id = c.optLong("id", 0L)
                        val opt = c.optString("option").trim()
                        if (cid > 0L && id > 0L && opt.isNotBlank()) {
                            choices.add(
                                BiliSteinChoice(
                                    id = id,
                                    cid = cid,
                                    option = opt,
                                    isDefault = c.optInt("is_default", 0) == 1
                                )
                            )
                        }
                    }
                }
                val isLeaf = choices.isEmpty() || (data.optInt("is_leaf", 0) == 1)
                OndaDiagnostics.log("Stein", "edge=$curEdgeId gv=$graphVersion choices=${choices.size} leaf=$isLeaf")
                BiliSteinEdgeInfo(
                    title = title,
                    edgeId = curEdgeId,
                    questionTitle = qTitle,
                    showTimeSec = showTime,
                    choices = choices,
                    isLeaf = isLeaf
                )
            }
        }.getOrNull()
    }
}
