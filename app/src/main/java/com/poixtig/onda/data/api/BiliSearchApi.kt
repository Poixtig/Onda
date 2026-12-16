package com.poixtig.onda.data.api

import java.net.URLEncoder
import com.poixtig.onda.diag.OndaDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject


suspend fun BiliApiClient.searchVideos(keyword: String, page: Int = 1, order: String = "totalrank"): Result<List<BiliVideoCard>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val encKw = URLEncoder.encode(keyword, "UTF-8")
        val searchRef = "https://search.bilibili.com/all?keyword=$encKw"
        val q = BiliWbiSigner.signQuery(mapOf("search_type" to "video", "keyword" to keyword, "order" to order, "page" to page.toString(), "page_size" to "24"))
        val url = "https://api.bilibili.com/x/web-interface/wbi/search/type?$q"
        val primary = runCatching {
            httpClient.newCall(
                baseReq(url)
                    .header("Referer", searchRef)
                    .header("Origin", "https://search.bilibili.com")
                    .get().build()
            ).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val root = runCatching { JSONObject(body) }.getOrNull() ?: JSONObject()
                val code = root.optInt("code", if (resp.isSuccessful) 0 else -1)
                if (BiliApiClient.isWbiRiskControl(resp.code, code)) {
                    refreshWbiOnRiskControl(resp.code, code)
                }
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                if (code != 0) error("code=$code")
                val arr = root.optJSONObject("data")?.optJSONArray("result") ?: return@use emptyList<BiliVideoCard>()
                parseSearchVideoArray(arr)
            }
        }.onFailure { OndaDiagnostics.log("Search", "wbi_type err=${it.message?.take(40)}") }.getOrNull()
        if (!primary.isNullOrEmpty()) {
            OndaDiagnostics.log("Search", "Video kw=${keyword.take(10)} p=$page count=${primary.size} via=wbi_type")
            return@runCatching primary
        }
        // Tier 2: Bilibili Android App v2 search (immune to Web 412 risk control)
        val appRes = runCatching {
            val appOrder = when (order) { "pubdate" -> "pubdate"; "click" -> "view"; "dm" -> "danmaku"; else -> "default" }
            val appUrl = "https://app.bilibili.com/x/v2/search?keyword=$encKw&order=$appOrder&pn=$page&ps=24&build=7800300&mobi_app=android&platform=android&highlight=0"
            val appReq = okhttp3.Request.Builder()
                .url(appUrl)
                .header("User-Agent", "Mozilla/5.0 BiliDroid/7.80.0 (bbcallen@gmail.com) os/android model/TV mobi_app/android build/7800300 channel/bili innerVer/7800310 osVer/11 network/2")
                .get().build()
            httpClient.newCall(appReq).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val root = JSONObject(resp.body?.string().orEmpty())
                val items = root.optJSONObject("data")?.optJSONArray("item") ?: return@use emptyList<BiliVideoCard>()
                val out = ArrayList<BiliVideoCard>(items.length())
                for (i in 0 until items.length()) {
                    val o = items.optJSONObject(i) ?: continue
                    if (o.optString("goto") != "av") continue
                    val aid = o.optString("param").toLongOrNull() ?: o.optLong("id", 0L)
                    val rawBv = o.optString("bvid").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
                    val bvid = rawBv.ifBlank { avToBv(aid) }
                    if (bvid.isBlank()) continue
                    out.add(BiliVideoCard(
                        bvid = bvid,
                        aid = aid,
                        title = o.optString("title").cleanHtml(),
                        coverUrl = o.optString("cover").fixHttps(),
                        authorName = o.optString("author").cleanHtml(),
                        authorMid = o.optLong("mid", 0L),
                        durationSec = parseDurationStr(o.optString("duration")),
                        viewCount = o.optLong("play", 0L),
                        danmakuCount = o.optLong("danmaku", 0L),
                        pubDate = o.optLong("ptime", 0L)
                    ))
                }
                out
            }
        }.onFailure { OndaDiagnostics.log("Search", "app_v2 err=${it.message?.take(40)}") }.getOrNull()
        if (!appRes.isNullOrEmpty()) {
            OndaDiagnostics.log("Search", "Video kw=${keyword.take(10)} p=$page count=${appRes.size} via=app_v2")
            return@runCatching appRes
        }
        // Tier 3: /x/web-interface/search/all/v2
        val fbUrl = "https://api.bilibili.com/x/web-interface/search/all/v2?keyword=$encKw&order=$order&page=$page"
        httpClient.newCall(
            baseReq(fbUrl)
                .header("Referer", searchRef)
                .header("Origin", "https://search.bilibili.com")
                .get().build()
        ).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val resArr = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")?.optJSONArray("result") ?: return@use emptyList()
            for (i in 0 until resArr.length()) {
                val block = resArr.optJSONObject(i) ?: continue
                if (block.optString("result_type") == "video") {
                    val list = parseSearchVideoArray(block.optJSONArray("data") ?: org.json.JSONArray())
                    OndaDiagnostics.log("Search", "Video kw=${keyword.take(10)} p=$page count=${list.size} via=all_v2")
                    return@use list
                }
            }
            emptyList()
        }
    }
}


private fun BiliApiClient.parseSearchVideoArray(arr: org.json.JSONArray): List<BiliVideoCard> {
    val out = ArrayList<BiliVideoCard>(arr.length())
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val bvid = o.optString("bvid")
        if (bvid.isBlank()) continue
        out.add(BiliVideoCard(
            bvid = bvid,
            aid = o.optLong("aid", o.optLong("id", 0L)),
            title = o.optString("title").cleanHtml(),
            coverUrl = o.optString("pic").fixHttps(),
            authorName = o.optString("author").cleanHtml(),
            authorMid = o.optLong("mid", 0L),
            durationSec = parseDurationStr(o.optString("duration")),
            viewCount = o.optLong("play", 0L),
            danmakuCount = o.optLong("video_review", 0L),
            pubDate = o.optLong("pubdate", 0L)
        ))
    }
    return out
}


suspend fun BiliApiClient.fetchHotSearch(): Result<List<String>> = withContext(Dispatchers.IO) {
    runCatching {
        val url = "https://s.search.bilibili.com/main/hotword"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("list") ?: return@use emptyList()
            val out = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val kw = o.optString("keyword").ifBlank { o.optString("show_name") }
                if (kw.isNotBlank()) out.add(kw)
            }
            out
        }
    }
}


suspend fun BiliApiClient.fetchSearchSuggest(term: String): Result<List<String>> = withContext(Dispatchers.IO) {
    val clean = term.trim()
    if (clean.isBlank()) return@withContext Result.success(emptyList())
    runCatching {
        val enc = URLEncoder.encode(clean, "UTF-8")
        val url = "https://s.search.bilibili.com/main/suggest?term=$enc&main_ver=v1"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val tags = JSONObject(resp.body?.string().orEmpty())
                .optJSONObject("result")?.optJSONArray("tag") ?: return@use emptyList()
            val out = ArrayList<String>(tags.length())
            for (i in 0 until tags.length()) {
                val v = tags.optJSONObject(i)?.optString("value").orEmpty()
                if (v.isNotBlank()) out.add(v)
            }
            out.take(8)
        }
    }
}


suspend fun BiliApiClient.searchUsers(keyword: String, page: Int = 1): Result<List<BiliUserSearchItem>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        suspend fun callUsers(): Pair<Int, JSONObject> {
            val signed = BiliWbiSigner.signQuery(mapOf("search_type" to "bili_user", "keyword" to keyword, "page" to page.toString(), "page_size" to "20"))
            val url = "https://api.bilibili.com/x/web-interface/wbi/search/type?$signed"
            return httpClient.newCall(baseReq(url).header("Referer", "https://search.bilibili.com/").get().build()).execute().use { resp ->
                val root = runCatching { JSONObject(resp.body?.string().orEmpty()) }.getOrNull() ?: JSONObject()
                resp.code to root
            }
        }
        var (httpCode, root) = callUsers()
        val apiCode = root.optInt("code", 0)
        if (BiliApiClient.isWbiRiskControl(httpCode, apiCode) && refreshWbiOnRiskControl(httpCode, apiCode)) {
            val retry = callUsers()
            httpCode = retry.first
            root = retry.second
        }
        if (httpCode !in 200..299) error("HTTP $httpCode")
        run {
            val arr = root.optJSONObject("data")?.optJSONArray("result") ?: return@run emptyList()
            val out = ArrayList<BiliUserSearchItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val mid = o.optLong("mid", 0L)
                if (mid <= 0L) continue
                out.add(BiliUserSearchItem(
                    mid = mid,
                    uname = o.optString("uname").cleanHtml(),
                    faceUrl = o.optString("upic").fixHttps(),
                    fans = o.optLong("fans", 0L),
                    videos = o.optInt("videos", 0),
                    usign = o.optString("usign").cleanHtml()
                ))
            }
            out
        }
    }
}

/** 搜索直播间 */

suspend fun BiliApiClient.searchLiveRooms(keyword: String, page: Int = 1): Result<List<BiliVideoCard>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        suspend fun callLive(): Pair<Int, JSONObject> {
            val signed = BiliWbiSigner.signQuery(mapOf("search_type" to "live_room", "keyword" to keyword, "page" to page.toString(), "page_size" to "20"))
            val url = "https://api.bilibili.com/x/web-interface/wbi/search/type?$signed"
            return httpClient.newCall(baseReq(url).header("Referer", "https://search.bilibili.com/").get().build()).execute().use { resp ->
                val root = runCatching { JSONObject(resp.body?.string().orEmpty()) }.getOrNull() ?: JSONObject()
                resp.code to root
            }
        }
        var (httpCode, root) = callLive()
        val apiCode = root.optInt("code", 0)
        if (BiliApiClient.isWbiRiskControl(httpCode, apiCode) && refreshWbiOnRiskControl(httpCode, apiCode)) {
            val retry = callLive()
            httpCode = retry.first
            root = retry.second
        }
        if (httpCode !in 200..299) error("HTTP $httpCode")
        run {
            val arr = root.optJSONObject("data")?.optJSONArray("result") ?: return@run emptyList()
            val out = ArrayList<BiliVideoCard>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val rid = o.optLong("roomid", 0L)
                if (rid <= 0L) continue
                out.add(BiliVideoCard(
                    bvid = "live_$rid",
                    title = o.optString("title").cleanHtml(),
                    coverUrl = o.optString("user_cover").ifBlank { o.optString("cover") }.fixHttps(),
                    authorName = o.optString("uname").cleanHtml(),
                    authorMid = o.optLong("uid", 0L),
                    viewCount = o.optLong("online", 0L),
                    isLive = true,
                    liveRoomId = rid,
                    liveAreaName = o.optString("cate_name").cleanHtml(),
                    watchedCount = o.optJSONObject("watched_show")?.optLong("num", 0L) ?: o.optLong("watched_num", 0L),
                    likeCount = o.optJSONObject("praise_info")?.optLong("num", 0L) ?: o.optLong("like_count", 0L)
                ))
            }
            out
        }
    }
}


suspend fun BiliApiClient.searchPgc(keyword: String, searchType: String): Result<List<BiliPgcSearchItem>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val q = BiliWbiSigner.signQuery(mapOf("search_type" to searchType, "keyword" to keyword, "page" to "1"))
        val url = "https://api.bilibili.com/x/web-interface/wbi/search/type?$q"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val arr = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")?.optJSONArray("result") ?: return@use emptyList()
            val out = ArrayList<BiliPgcSearchItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val sid = o.optLong("season_id", 0L)
                if (sid <= 0L) continue
                val mediaScore = o.optJSONObject("media_score")
                val scoreNum = mediaScore?.optDouble("score", 0.0) ?: 0.0
                val badges = o.optJSONArray("badges")
                val badgeTxt = badges?.optJSONObject(0)?.optString("text").orEmpty()
                out.add(BiliPgcSearchItem(
                    seasonId = sid,
                    title = o.optString("title").cleanHtml(),
                    coverUrl = o.optString("cover").fixHttps(),
                    badge = badgeTxt,
                    score = if (scoreNum > 0.1) "%.1f分".format(scoreNum) else "",
                    desc = o.optString("desc").cleanHtml(),
                    seasonTypeName = o.optString("season_type_name")
                ))
            }
            OndaDiagnostics.log("Search", "type=$searchType q=$keyword count=${out.size}")
            out
        }
    }
}

