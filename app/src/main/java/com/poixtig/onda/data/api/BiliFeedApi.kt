package com.poixtig.onda.data.api

import java.net.URLEncoder
import com.poixtig.onda.diag.OndaDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import org.json.JSONArray
import org.json.JSONObject

private data class PartitionRankEntry(
    val fetchedAtMs: Long,
    val items: List<BiliVideoCard>
)

private val partitionRankCache: MutableMap<Int, PartitionRankEntry> = java.util.Collections.synchronizedMap(
    object : LinkedHashMap<Int, PartitionRankEntry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, PartitionRankEntry>?): Boolean = size > 12
    }
)
private const val PARTITION_RANK_TTL_MS = 5L * 60L * 1000L

suspend fun BiliApiClient.fetchRecommend(freshIdx: Int = 1): Result<List<BiliVideoCard>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        suspend fun callRecommend(): Pair<Int, JSONObject> {
            val q = BiliWbiSigner.signQuery(mapOf("ps" to "16", "fresh_type" to "4", "fresh_idx" to freshIdx.toString(), "version" to "1"))
            val url = "https://api.bilibili.com/x/web-interface/wbi/index/top/feed/rcmd?$q"
            return httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
                val root = runCatching { JSONObject(resp.body?.string().orEmpty()) }.getOrNull() ?: JSONObject()
                resp.code to root
            }
        }
        var (httpCode, root) = callRecommend()
        if (BiliApiClient.isWbiRiskControl(httpCode, root.optInt("code", 0)) && refreshWbiOnRiskControl(httpCode, root.optInt("code", 0))) {
            val retry = callRecommend()
            httpCode = retry.first
            root = retry.second
        }
        if (httpCode !in 200..299) error("HTTP $httpCode")
        run {
            val items = root.optJSONObject("data")?.optJSONArray("item") ?: return@run emptyList()
            val out = ArrayList<BiliVideoCard>(items.length())
            for (i in 0 until items.length()) {
                val o = items.optJSONObject(i) ?: continue
                val bvid = o.optString("bvid")
                if (bvid.isBlank()) continue
                val owner = o.optJSONObject("owner")
                val stat = o.optJSONObject("stat")
                out.add(BiliVideoCard(
                    bvid = bvid,
                    aid = o.optLong("id", 0L),
                    cid = o.optLong("cid", 0L),
                    title = o.optString("title").cleanHtml(),
                    coverUrl = o.optString("pic").fixHttps(),
                    authorName = owner?.optString("name").orEmpty(),
                    authorMid = owner?.optLong("mid", 0L) ?: 0L,
                    durationSec = o.optLong("duration", 0L),
                    viewCount = BiliApiClient.parseCountText(stat?.opt("view")),
                    danmakuCount = BiliApiClient.parseCountText(stat?.opt("danmaku")),
                    pubDate = o.optLong("pubdate", 0L)
                ))
            }
            OndaDiagnostics.log("Feed", "Recommend idx=$freshIdx count=${out.size}")
            out
        }
    }
}


suspend fun BiliApiClient.fetchPopular(page: Int = 1): Result<List<BiliVideoCard>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val url = "https://api.bilibili.com/x/web-interface/popular?pn=$page&ps=30"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val list = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")?.optJSONArray("list") ?: return@use emptyList()
            parseStandardVideoArray(list)
        }
    }
}


internal fun parseRegionRankArray(arr: JSONArray): List<BiliVideoCard> {
    val out = ArrayList<BiliVideoCard>(arr.length())
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val bvid = o.optString("bvid")
        if (bvid.isBlank()) continue
        val aid = o.optLong("aid", 0L).let { if (it > 0L) it else o.optString("aid").toLongOrNull() ?: 0L }
        val stat = o.optJSONObject("stat")
        val viewCnt = BiliApiClient.parseCountText(stat?.opt("view")).let {
            if (it > 0L) it else BiliApiClient.parseCountText(o.opt("play"))
        }
        val dmCnt = BiliApiClient.parseCountText(stat?.opt("danmaku")).let {
            if (it > 0L) it else BiliApiClient.parseCountText(o.opt("video_review"))
        }
        val durRaw = o.opt("duration")
        val durSec = when (durRaw) {
            is Number -> durRaw.toLong().coerceAtLeast(0L)
            else -> {
                val s = durRaw?.toString().orEmpty().trim()
                val parts = s.split(":")
                when (parts.size) {
                    2 -> (parts[0].toLongOrNull() ?: 0L) * 60L + (parts[1].toLongOrNull() ?: 0L)
                    3 -> (parts[0].toLongOrNull() ?: 0L) * 3600L + (parts[1].toLongOrNull() ?: 0L) * 60L + (parts[2].toLongOrNull() ?: 0L)
                    else -> s.toLongOrNull() ?: 0L
                }
            }
        }
        val rawPic = o.optString("pic")
        val cover = when {
            rawPic.startsWith("//") -> "https:$rawPic"
            rawPic.startsWith("http://") -> rawPic.replaceFirst("http://", "https://")
            else -> rawPic
        }
        val title = o.optString("title")
            .replace(Regex("<[^>]+>"), "")
            .replace("&amp;", "&")
            .replace("&quot;", "\u0022")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .trim()
        out.add(BiliVideoCard(
            bvid = bvid,
            aid = aid,
            cid = o.optLong("cid", 0L),
            title = title,
            coverUrl = cover,
            authorName = o.optString("author").ifBlank { o.optJSONObject("owner")?.optString("name").orEmpty() },
            authorMid = o.optLong("mid", 0L).let { if (it > 0L) it else o.optJSONObject("owner")?.optLong("mid", 0L) ?: 0L },
            durationSec = durSec,
            viewCount = viewCnt,
            danmakuCount = dmCnt,
            pubDate = o.optLong("pubdate", 0L)
        ))
    }
    return out
}


suspend fun BiliApiClient.fetchPartition(rid: Int, page: Int = 1): Result<List<BiliVideoCard>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val pageSize = 30
        // Tier 1: Curated WBI partition ranking/v2 (returns up to ~100 videos with full play & danmaku stats, sliced across pages 1..3)
        if (page in 1..3) {
            val now = System.currentTimeMillis()
            val cached = partitionRankCache[rid]?.takeIf { now - it.fetchedAtMs < PARTITION_RANK_TTL_MS }?.items
            val ranked = cached ?: runCatching {
                val signed = BiliWbiSigner.signQuery(mapOf("rid" to rid.toString(), "type" to "all"))
                val url = "https://api.bilibili.com/x/web-interface/ranking/v2?$signed"
                httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val root = JSONObject(resp.body?.string().orEmpty())
                    if (root.optInt("code", -1) != 0) return@use emptyList<BiliVideoCard>()
                    val list = root.optJSONObject("data")?.optJSONArray("list") ?: return@use emptyList<BiliVideoCard>()
                    parseStandardVideoArray(list)
                }
            }.getOrDefault(emptyList()).also {
                if (it.isNotEmpty()) partitionRankCache[rid] = PartitionRankEntry(now, it)
            }
            val start = (page - 1) * pageSize
            if (start < ranked.size) {
                val slice = ranked.subList(start, minOf(start + pageSize, ranked.size)).toList()
                if (slice.isNotEmpty()) {
                    OndaDiagnostics.log("Feed", "Partition rid=$rid pn=$page count=${slice.size} via=ranking_v2")
                    return@runCatching slice
                }
            }
        }

        // Tier 2: Region ranking fallback on page 1 (carries real play & video_review stats)
        if (page == 1) {
            val regionRank = runCatching {
                val url = "https://api.bilibili.com/x/web-interface/ranking/region?rid=$rid&day=7&original=0"
                httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val root = JSONObject(resp.body?.string().orEmpty())
                    if (root.optInt("code", -1) != 0) return@use emptyList<BiliVideoCard>()
                    val arr = root.optJSONArray("data") ?: return@use emptyList<BiliVideoCard>()
                    parseRegionRankArray(arr)
                }
            }.getOrDefault(emptyList())
            if (regionRank.isNotEmpty()) {
                OndaDiagnostics.log("Feed", "Partition rid=$rid pn=$page count=${regionRank.size} via=ranking_region")
                return@runCatching regionRank
            }
        }

        // Tier 3: Recent uploads newlist (for deep pagination or when ranking endpoints are unavailable)
        val newlistUrl = "https://api.bilibili.com/x/web-interface/newlist?rid=$rid&pn=$page&ps=$pageSize"
        val items = httpClient.newCall(baseReq(newlistUrl).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val list = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")?.optJSONArray("archives") ?: return@use emptyList()
            parseStandardVideoArray(list)
        }
        OndaDiagnostics.log("Feed", "Partition rid=$rid pn=$page count=${items.size} via=newlist")
        items
    }
}


internal fun parseDynamicFeedItems(items: JSONArray): List<BiliVideoCard> {
    val out = ArrayList<BiliVideoCard>(items.length())
    for (i in 0 until items.length()) {
        val mods = items.optJSONObject(i)?.optJSONObject("modules") ?: continue
        val author = mods.optJSONObject("module_author")
        val archive = mods.optJSONObject("module_dynamic")?.optJSONObject("major")?.optJSONObject("archive") ?: continue
        val bvid = archive.optString("bvid")
        if (bvid.isBlank()) continue
        val stat = archive.optJSONObject("stat")
        val rawCover = archive.optString("cover")
        val cover = when {
            rawCover.startsWith("//") -> "https:$rawCover"
            rawCover.startsWith("http://") -> rawCover.replaceFirst("http://", "https://")
            else -> rawCover
        }
        val title = archive.optString("title")
            .replace(Regex("<[^>]+>"), "")
            .replace("&amp;", "&")
            .replace("&quot;", "\u0022")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .trim()
        val durParts = archive.optString("duration_text").split(":").mapNotNull { it.toLongOrNull() }
        val durSec = when (durParts.size) {
            2 -> durParts[0] * 60L + durParts[1]
            3 -> durParts[0] * 3600L + durParts[1] * 60L + durParts[2]
            else -> 0L
        }
        out.add(BiliVideoCard(
            bvid = bvid,
            aid = archive.optString("aid").toLongOrNull() ?: archive.optLong("aid", 0L),
            title = title,
            coverUrl = cover,
            authorName = author?.optString("name").orEmpty(),
            authorMid = author?.optLong("mid", 0L) ?: 0L,
            durationSec = durSec,
            viewCount = BiliApiClient.parseCountText(stat?.opt("play")),
            danmakuCount = BiliApiClient.parseCountText(stat?.opt("danmaku")),
            pubDate = author?.optLong("pub_ts", 0L) ?: 0L
        ))
    }
    return out
}


suspend fun BiliApiClient.fetchDynamicPaged(offset: String = ""): Result<Triple<List<BiliVideoCard>, String, Boolean>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    if (!prefs.settings.value.isLoggedIn) return@withContext Result.failure(IllegalStateException("请先扫码登录查看关注动态"))
    runCatching {
        val offParam = if (offset.isNotBlank()) "&offset=${URLEncoder.encode(offset, "UTF-8")}" else ""
        val url = "https://api.bilibili.com/x/polymer/web-dynamic/v1/feed/all?type=video$offParam"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val data = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")
            val nextOff = data?.optString("offset").orEmpty()
            val hasMore = data?.optBoolean("has_more", false) ?: false
            val items = data?.optJSONArray("items") ?: return@use Triple(emptyList<BiliVideoCard>(), "", false)
            val out = parseDynamicFeedItems(items)
            Triple(out, nextOff, hasMore)
        }
    }
}


internal fun parseFavResourceStats(dataArr: JSONArray?): Map<Long, Pair<Long, Long>> {
    if (dataArr == null || dataArr.length() == 0) return emptyMap()
    val stats = HashMap<Long, Pair<Long, Long>>(dataArr.length())
    for (i in 0 until dataArr.length()) {
        val o = dataArr.optJSONObject(i) ?: continue
        val aid = o.optLong("id", 0L)
        if (aid <= 0L) continue
        val cnt = o.optJSONObject("cnt_info") ?: continue
        val play = BiliApiClient.parseCountText(cnt.opt("play"))
        val dm = BiliApiClient.parseCountText(cnt.opt("danmaku"))
        if (play > 0L || dm > 0L) stats[aid] = play to dm
    }
    return stats
}

internal fun applyVideoStats(cards: List<BiliVideoCard>, statsByAid: Map<Long, Pair<Long, Long>>): List<BiliVideoCard> {
    if (cards.isEmpty() || statsByAid.isEmpty()) return cards
    return cards.map { card ->
        if (card.viewCount > 0L || card.danmakuCount > 0L || card.aid <= 0L) return@map card
        val pair = statsByAid[card.aid] ?: return@map card
        card.copy(viewCount = pair.first, danmakuCount = pair.second)
    }
}

private fun BiliApiClient.enrichVideoStats(cards: List<BiliVideoCard>): List<BiliVideoCard> {
    val missingAids = cards.asSequence()
        .filter { it.viewCount <= 0L && it.danmakuCount <= 0L && it.aid > 0L }
        .map { it.aid }
        .distinct()
        .toList()
    if (missingAids.isEmpty()) return cards
    val mergedStats = HashMap<Long, Pair<Long, Long>>(missingAids.size)
    for (chunk in missingAids.chunked(20)) {
        runCatching {
            val resParam = chunk.joinToString(",") { "$it:2" }
            val url = "https://api.bilibili.com/x/v3/fav/resource/infos?resources=${URLEncoder.encode(resParam, "UTF-8")}"
            httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use
                val root = JSONObject(resp.body?.string().orEmpty())
                if (root.optInt("code", -1) != 0) return@use
                mergedStats.putAll(parseFavResourceStats(root.optJSONArray("data")))
            }
        }
    }
    return applyVideoStats(cards, mergedStats)
}


suspend fun BiliApiClient.removeFromWatchLater(aid: Long): Result<String> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    val csrf = prefs.settings.value.biliJct
    if (!prefs.settings.value.isLoggedIn || csrf.isBlank()) {
        return@withContext Result.failure(IllegalStateException("请先扫码登录"))
    }
    runCatching {
        val body = FormBody.Builder()
            .add("aid", aid.toString())
            .add("csrf", csrf)
            .build()
        val req = baseReq("https://api.bilibili.com/x/v2/history/toview/del").post(body).build()
        httpClient.newCall(req).execute().use { resp ->
            val code = JSONObject(resp.body?.string().orEmpty()).optInt("code", -1)
            if (code == 0) "已移出「稍后再看」" else error("移出失败 ($code)")
        }
    }
}


suspend fun BiliApiClient.fetchHistoryPaged(maxOid: Long = 0L, viewAt: Long = 0L): Result<Triple<List<BiliVideoCard>, Long, Long>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    if (!prefs.settings.value.isLoggedIn) return@withContext Result.failure(IllegalStateException("请先扫码登录查看观看历史"))
    runCatching {
        val cursorParams = if (maxOid > 0L && viewAt > 0L) "&max=$maxOid&view_at=$viewAt" else ""
        val url = "https://api.bilibili.com/x/web-interface/history/cursor?ps=24&type=archive$cursorParams"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val data = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")
            val cursor = data?.optJSONObject("cursor")
            val nextMax = cursor?.optLong("max", 0L) ?: 0L
            val nextViewAt = cursor?.optLong("view_at", 0L) ?: 0L
            val list = data?.optJSONArray("list") ?: return@use Triple(emptyList<BiliVideoCard>(), 0L, 0L)
            val out = ArrayList<BiliVideoCard>(list.length())
            for (i in 0 until list.length()) {
                val o = list.optJSONObject(i) ?: continue
                val h = o.optJSONObject("history")
                val bvid = h?.optString("bvid").orEmpty()
                if (bvid.isBlank()) continue
                val stat = o.optJSONObject("stat")
                out.add(BiliVideoCard(
                    bvid = bvid,
                    aid = h?.optLong("oid", 0L) ?: 0L,
                    cid = h?.optLong("cid", 0L) ?: 0L,
                    title = o.optString("title").cleanHtml(),
                    coverUrl = o.optString("cover").fixHttps(),
                    authorName = o.optString("author_name").orEmpty(),
                    authorMid = o.optLong("author_mid", 0L),
                    durationSec = o.optLong("duration", 0L),
                    viewCount = BiliApiClient.parseCountText(stat?.opt("view")),
                    danmakuCount = BiliApiClient.parseCountText(stat?.opt("danmaku")),
                    pubDate = o.optLong("pubdate", 0L).let { if (it > 0L) it else o.optLong("view_at", 0L) },
                    progressSec = o.optLong("progress", 0L).let { if (it < 0L) o.optLong("duration", 0L) else it }
                ))
            }
            val enriched = enrichVideoStats(out)
            Triple(enriched, nextMax, nextViewAt)
        }
    }
}


suspend fun BiliApiClient.fetchWatchLater(): Result<List<BiliVideoCard>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    if (!prefs.settings.value.isLoggedIn) return@withContext Result.failure(IllegalStateException("请先扫码登录查看稍后再看"))
    runCatching {
        val url = "https://api.bilibili.com/x/v2/history/toview/web"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val list = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")?.optJSONArray("list") ?: return@use emptyList()
            parseStandardVideoArray(list)
        }
    }
}


suspend fun BiliApiClient.fetchUserFavFolders(): Result<List<BiliFavFolder>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    val mid = prefs.settings.value.dedeUserId
    if (!prefs.settings.value.isLoggedIn || mid.isBlank()) {
        return@withContext Result.failure(IllegalStateException("请先扫码登录查看收藏夹"))
    }
    runCatching {
        val url = "https://api.bilibili.com/x/v3/fav/folder/created/list-all?up_mid=$mid"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val arr = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")?.optJSONArray("list") ?: return@use emptyList()
            val out = ArrayList<BiliFavFolder>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optLong("id", 0L)
                if (id > 0L) {
                    out.add(BiliFavFolder(id, o.optString("title").ifBlank { "收藏夹" }, o.optInt("media_count", 0)))
                }
            }
            out
        }
    }
}


suspend fun BiliApiClient.fetchFavFolderResources(mediaId: Long, page: Int = 1): Result<List<BiliVideoCard>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val url = "https://api.bilibili.com/x/v3/fav/resource/list?media_id=$mediaId&pn=$page&ps=20&platform=web"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val arr = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")?.optJSONArray("medias") ?: return@use emptyList()
            val out = ArrayList<BiliVideoCard>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val bvid = o.optString("bvid")
                if (bvid.isBlank()) continue
                val upper = o.optJSONObject("upper")
                val cnt = o.optJSONObject("cnt_info")
                out.add(BiliVideoCard(
                    bvid = bvid,
                    aid = o.optLong("id", 0L),
                    title = o.optString("title").cleanHtml(),
                    coverUrl = o.optString("cover").fixHttps(),
                    authorName = upper?.optString("name").orEmpty(),
                    authorMid = upper?.optLong("mid", 0L) ?: 0L,
                    durationSec = o.optLong("duration", 0L),
                    viewCount = BiliApiClient.parseCountText(cnt?.opt("play")),
                    danmakuCount = BiliApiClient.parseCountText(cnt?.opt("danmaku")),
                    pubDate = o.optLong("pubtime", 0L)
                ))
            }
            out
        }
    }
}
