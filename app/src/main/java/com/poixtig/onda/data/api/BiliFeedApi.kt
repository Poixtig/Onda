package com.poixtig.onda.data.api

import java.net.URLEncoder
import com.poixtig.onda.diag.OndaDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import org.json.JSONObject


suspend fun BiliApiClient.fetchRecommend(freshIdx: Int = 1): Result<List<BiliVideoCard>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val q = BiliWbiSigner.signQuery(mapOf("ps" to "16", "fresh_type" to "4", "fresh_idx" to freshIdx.toString(), "version" to "1"))
        val url = "https://api.bilibili.com/x/web-interface/wbi/index/top/feed/rcmd?$q"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val items = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")?.optJSONArray("item") ?: return@use emptyList()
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
                    viewCount = stat?.optLong("view", 0L) ?: 0L,
                    danmakuCount = stat?.optLong("danmaku", 0L) ?: 0L,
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


suspend fun BiliApiClient.fetchPartition(rid: Int, page: Int = 1): Result<List<BiliVideoCard>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val url = "https://api.bilibili.com/x/web-interface/newlist?rid=$rid&pn=$page&ps=30"
        val primary = runCatching {
            httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val list = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")?.optJSONArray("archives") ?: return@use emptyList()
                parseStandardVideoArray(list)
            }
        }.getOrDefault(emptyList())
        if (primary.size >= 10) {
            OndaDiagnostics.log("Feed", "Partition rid=$rid pn=$page count=${primary.size} via=newlist")
            return@runCatching primary
        }
        val fbUrl = "https://api.bilibili.com/x/web-interface/dynamic/region?rid=$rid&pn=$page&ps=30"
        val fb = httpClient.newCall(baseReq(fbUrl).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val list = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")?.optJSONArray("archives") ?: return@use emptyList()
            parseStandardVideoArray(list)
        }
        OndaDiagnostics.log("Feed", "Partition rid=$rid pn=$page count=${fb.size} via=dynamic_region")
        if (fb.isNotEmpty()) fb else primary
    }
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
            val out = ArrayList<BiliVideoCard>(items.length())
            for (i in 0 until items.length()) {
                val mods = items.optJSONObject(i)?.optJSONObject("modules") ?: continue
                val author = mods.optJSONObject("module_author")
                val archive = mods.optJSONObject("module_dynamic")?.optJSONObject("major")?.optJSONObject("archive") ?: continue
                val bvid = archive.optString("bvid")
                if (bvid.isBlank()) continue
                out.add(BiliVideoCard(
                    bvid = bvid,
                    aid = archive.optString("aid").toLongOrNull() ?: 0L,
                    title = archive.optString("title").cleanHtml(),
                    coverUrl = archive.optString("cover").fixHttps(),
                    authorName = author?.optString("name").orEmpty(),
                    authorMid = author?.optLong("mid", 0L) ?: 0L,
                    durationSec = parseDurationText(archive.optString("duration_text")),
                    pubDate = author?.optLong("pub_ts", 0L) ?: 0L
                ))
            }
            Triple(out, nextOff, hasMore)
        }
    }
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
                out.add(BiliVideoCard(
                    bvid = bvid,
                    aid = h?.optLong("oid", 0L) ?: 0L,
                    cid = h?.optLong("cid", 0L) ?: 0L,
                    title = o.optString("title").cleanHtml(),
                    coverUrl = o.optString("cover").fixHttps(),
                    authorName = o.optString("author_name").orEmpty(),
                    authorMid = o.optLong("author_mid", 0L),
                    durationSec = o.optLong("duration", 0L),
                    pubDate = o.optLong("pubdate", 0L).let { if (it > 0L) it else o.optLong("view_at", 0L) },
                    progressSec = o.optLong("progress", 0L).let { if (it < 0L) o.optLong("duration", 0L) else it }
                ))
            }
            Triple(out, nextMax, nextViewAt)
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
                    viewCount = cnt?.optLong("play", 0L) ?: 0L,
                    danmakuCount = cnt?.optLong("danmaku", 0L) ?: 0L,
                    pubDate = o.optLong("pubtime", 0L)
                ))
            }
            out
        }
    }
}

