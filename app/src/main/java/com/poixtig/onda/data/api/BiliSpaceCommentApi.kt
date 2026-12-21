package com.poixtig.onda.data.api

import com.poixtig.onda.diag.OndaDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject


@androidx.compose.runtime.Immutable
data class BiliCommentPage(
    val items: List<BiliCommentItem>,
    val totalCount: Int,
    val nextOffset: String,
    val isEnd: Boolean
)


suspend fun BiliApiClient.fetchUpProfile(mid: Long): Result<BiliUpProfile> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val url = "https://api.bilibili.com/x/web-interface/card?mid=$mid"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val data = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data") ?: error("UP 主信息为空")
            val card = data.optJSONObject("card") ?: error("UP 主资料为空")
            BiliUpProfile(
                mid = mid,
                name = card.optString("name").ifBlank { "UP主" },
                faceUrl = card.optString("face").fixHttps(),
                sign = card.optString("sign"),
                fansCount = card.optLong("fans", 0L),
                archiveCount = data.optLong("archive_count", 0L),
                followingCount = card.optLong("friend", 0L),
                level = card.optJSONObject("level_info")?.optInt("current_level", 0) ?: 0,
                officialTitle = card.optJSONObject("Official")?.optString("title").orEmpty()
            )
        }
    }
}


suspend fun BiliApiClient.fetchUpVideos(mid: Long, page: Int = 1, order: String = "pubdate", totalHint: Int = 0): Result<Pair<List<BiliVideoCard>, Int>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val isOldest = (order == "oldest")
        val apiOrder = if (isOldest) "pubdate" else order
        var knownTotal = totalHint
        if (isOldest && knownTotal <= 0) {
            val probeQ = BiliWbiSigner.signQuery(mapOf("mid" to mid.toString(), "pn" to "1", "ps" to "1", "order" to "pubdate"))
            httpClient.newCall(baseReq("https://api.bilibili.com/x/space/wbi/arc/search?$probeQ").get().build()).execute().use { r ->
                if (r.isSuccessful) {
                    knownTotal = JSONObject(r.body?.string().orEmpty()).optJSONObject("data")?.optJSONObject("page")?.optInt("count", 0) ?: 0
                }
            }
        }
        val totalPages = if (knownTotal > 0) ((knownTotal + 19) / 20).coerceAtLeast(1) else 1
        val targetPn = if (isOldest) (totalPages - page + 1) else page
        if (targetPn < 1) return@runCatching (emptyList<BiliVideoCard>() to knownTotal)

        suspend fun callArc(): Pair<Int, JSONObject> {
            val q = BiliWbiSigner.signQuery(mapOf("mid" to mid.toString(), "pn" to targetPn.toString(), "ps" to "20", "order" to apiOrder))
            val url = "https://api.bilibili.com/x/space/wbi/arc/search?$q"
            return httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
                val root = runCatching { JSONObject(resp.body?.string().orEmpty()) }.getOrNull() ?: JSONObject()
                resp.code to root
            }
        }
        var (httpCode, root) = callArc()
        val apiCode = root.optInt("code", 0)
        if (BiliApiClient.isWbiRiskControl(httpCode, apiCode) && refreshWbiOnRiskControl(httpCode, apiCode)) {
            val retry = callArc()
            httpCode = retry.first
            root = retry.second
        }
        if (httpCode !in 200..299) error("HTTP $httpCode")
        val data = root.optJSONObject("data")
        val totalCnt = data?.optJSONObject("page")?.optInt("count", knownTotal) ?: knownTotal
        val vlist = data?.optJSONObject("list")?.optJSONArray("vlist") ?: return@runCatching (emptyList<BiliVideoCard>() to totalCnt)
        val out = ArrayList<BiliVideoCard>(vlist.length())
        for (i in 0 until vlist.length()) {
            val o = vlist.optJSONObject(i) ?: continue
            val bvid = o.optString("bvid")
            if (bvid.isBlank()) continue
            out.add(BiliVideoCard(
                bvid = bvid,
                aid = o.optLong("aid", 0L),
                title = o.optString("title").cleanHtml(),
                coverUrl = o.optString("pic").fixHttps(),
                authorName = o.optString("author").orEmpty(),
                authorMid = mid,
                durationSec = parseDurationText(o.optString("length")),
                viewCount = BiliApiClient.parseCountText(o.opt("play")),
                danmakuCount = BiliApiClient.parseCountText(o.opt("video_review")),
                pubDate = o.optLong("created", 0L)
            ))
        }
        if (isOldest) out.reverse()
        OndaDiagnostics.log("UpSpace", "mid=$mid order=$order pn=$page/$totalPages count=${out.size} total=$totalCnt")
        out to totalCnt
    }
}


private fun BiliApiClient.parseCommentEmotes(contentObj: JSONObject?): Map<String, BiliCommentEmote> {
    val emoteObj = contentObj?.optJSONObject("emote") ?: return emptyMap()
    val out = LinkedHashMap<String, BiliCommentEmote>()
    val keys = emoteObj.keys()
    while (keys.hasNext()) {
        val k = keys.next()
        val item = emoteObj.optJSONObject(k) ?: continue
        val u = item.optString("url").trim().fixHttps()
        if (u.isNotBlank()) {
            val sz = item.optJSONObject("meta")?.optInt("size", 1) ?: 1
            out[k] = BiliCommentEmote(url = u, size = sz)
        }
    }
    return out
}


private fun BiliApiClient.parseCommentArray(arr: JSONArray?): List<BiliCommentItem> {
    if (arr == null || arr.length() == 0) return emptyList()
    val out = ArrayList<BiliCommentItem>(arr.length())
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val mem = o.optJSONObject("member")
        val c = o.optJSONObject("content")
        val loc = o.optJSONObject("reply_control")?.optString("location").orEmpty().removePrefix("IP属地：")
        out.add(BiliCommentItem(
            rpid = o.optLong("rpid", 0L),
            uname = mem?.optString("uname").orEmpty(),
            avatarUrl = mem?.optString("avatar").orEmpty().fixHttps(),
            content = c?.optString("message").orEmpty(),
            likeCount = o.optLong("like", 0L),
            replyCount = o.optInt("rcount", 0),
            ctimeSec = o.optLong("ctime", 0L),
            location = loc,
            isUpLiked = o.optJSONObject("up_action")?.optBoolean("like", false) ?: false,
            emotes = parseCommentEmotes(c)
        ))
    }
    return out
}


/**
 * Bilibili WBI-signed cursor comment feed (/x/v2/reply/wbi/main) with single retry on WBI risk control
 * and single fallback to /x/v2/reply for the first page.
 * mode: 3 = 最热 (default), 2 = 最新
 */
suspend fun BiliApiClient.fetchVideoCommentsCursor(
    aid: Long,
    offset: String = "",
    mode: Int = 3
): Result<BiliCommentPage> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val paginationStr = JSONObject().put("offset", offset).toString()
        val params = LinkedHashMap<String, String>().apply {
            put("oid", aid.toString())
            put("type", "1")
            put("mode", mode.toString())
            put("pagination_str", paginationStr)
            put("plat", "1")
            if (offset.isEmpty()) put("seek_rpid", "")
            put("web_location", "1315875")
        }
        suspend fun callMain(): Pair<Int, JSONObject> {
            val signedQ = BiliWbiSigner.signQuery(params)
            val url = "https://api.bilibili.com/x/v2/reply/wbi/main?$signedQ"
            return httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
                val root = runCatching { JSONObject(resp.body?.string().orEmpty()) }.getOrNull() ?: JSONObject()
                resp.code to root
            }
        }
        var (httpCode, root) = callMain()
        var code = root.optInt("code", if (httpCode in 200..299) -1 else httpCode)
        if (BiliApiClient.isWbiRiskControl(httpCode, code) && refreshWbiOnRiskControl(httpCode, code)) {
            val retry = callMain()
            httpCode = retry.first
            root = retry.second
            code = root.optInt("code", if (httpCode in 200..299) -1 else httpCode)
        }
        if (httpCode !in 200..299) {
            OndaDiagnostics.log("Comment", "wbi/main HTTP $httpCode aid=$aid")
            if (offset.isEmpty()) return@runCatching fetchVideoCommentsLegacy(aid, 1, mode)
            error("评论接口 HTTP $httpCode")
        }
        if (code != 0) {
            val msg = root.optString("message").ifBlank { "code=$code" }
            OndaDiagnostics.log("Comment", "wbi/main err aid=$aid code=$code msg=$msg")
            if (code == 12002 || code == 12061) {
                return@runCatching BiliCommentPage(emptyList(), 0, "", isEnd = true)
            }
            if (offset.isEmpty()) return@runCatching fetchVideoCommentsLegacy(aid, 1, mode)
            error("评论加载失败 ($code: $msg)")
        }
        val dataObj = root.optJSONObject("data")
        val cursor = dataObj?.optJSONObject("cursor")
        val totalCnt = cursor?.optInt("all_count", 0) ?: 0
        val isEnd = cursor?.optBoolean("is_end", false) ?: false
        val nextOffset = cursor?.optJSONObject("pagination_reply")?.optString("next_offset").orEmpty()
        val out = ArrayList<BiliCommentItem>()
        if (offset.isEmpty()) {
            val topReplies = parseCommentArray(dataObj?.optJSONArray("top_replies"))
            val upperTop = dataObj?.optJSONObject("top")?.optJSONObject("upper")?.let {
                parseCommentArray(JSONArray().put(it))
            }.orEmpty()
            val seen = HashSet<Long>()
            for (item in upperTop + topReplies) {
                if (item.rpid > 0L && seen.add(item.rpid)) out.add(item)
            }
            for (item in parseCommentArray(dataObj?.optJSONArray("replies"))) {
                if (item.rpid == 0L || seen.add(item.rpid)) out.add(item)
            }
        } else {
            out.addAll(parseCommentArray(dataObj?.optJSONArray("replies")))
        }
        OndaDiagnostics.log("Comment", "wbi/main ok aid=$aid mode=$mode count=${out.size} total=$totalCnt end=$isEnd")
        BiliCommentPage(
            items = out,
            totalCount = maxOf(totalCnt, out.size),
            nextOffset = nextOffset,
            isEnd = isEnd || nextOffset.isBlank() || out.isEmpty()
        )
    }.onFailure { e ->
        OndaDiagnostics.logError("Comment", "wbi/main exc aid=$aid", e)
    }
}


private fun BiliApiClient.fetchVideoCommentsLegacy(aid: Long, page: Int, mode: Int): BiliCommentPage {
    val sort = if (mode == 2) 0 else 2
    val url = "https://api.bilibili.com/x/v2/reply?type=1&oid=$aid&sort=$sort&pn=$page&ps=20"
    httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
        if (!resp.isSuccessful) error("评论接口 HTTP ${resp.code}")
        val root = JSONObject(resp.body?.string().orEmpty())
        val code = root.optInt("code", -1)
        if (code != 0) {
            val msg = root.optString("message").ifBlank { "code=$code" }
            OndaDiagnostics.log("Comment", "legacy err aid=$aid code=$code msg=$msg")
            if (code == 12002 || code == 12061) return BiliCommentPage(emptyList(), 0, "", isEnd = true)
            error("评论加载失败 ($code: $msg)")
        }
        val dataObj = root.optJSONObject("data")
        val pageObj = dataObj?.optJSONObject("page")
        val totalCnt = pageObj?.optInt("acount", 0)?.takeIf { it > 0 } ?: pageObj?.optInt("count", 0) ?: 0
        val out = parseCommentArray(dataObj?.optJSONArray("replies"))
        OndaDiagnostics.log("Comment", "legacy ok aid=$aid pn=$page count=${out.size} total=$totalCnt")
        return BiliCommentPage(
            items = out,
            totalCount = maxOf(totalCnt, out.size),
            nextOffset = "",
            isEnd = out.size < 15
        )
    }
}


suspend fun BiliApiClient.fetchCommentRepliesPaged(aid: Long, rootRpid: Long, page: Int = 1): Result<Pair<List<BiliCommentItem>, Int>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val url = "https://api.bilibili.com/x/v2/reply/reply?type=1&oid=$aid&root=$rootRpid&pn=$page&ps=10"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val root = JSONObject(resp.body?.string().orEmpty())
            val code = root.optInt("code", -1)
            if (code != 0) {
                OndaDiagnostics.log("Comment", "subreply err aid=$aid root=$rootRpid code=$code")
                error("回复加载失败 ($code)")
            }
            val dataObj = root.optJSONObject("data")
            val totalCnt = dataObj?.optJSONObject("page")?.optInt("count", 0) ?: 0
            val arr = dataObj?.optJSONArray("replies") ?: return@use (emptyList<BiliCommentItem>() to totalCnt)
            val out = ArrayList<BiliCommentItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val mem = o.optJSONObject("member")
                val contentObj = o.optJSONObject("content")
                val msg = contentObj?.optString("message").orEmpty().trim()
                if (msg.isBlank()) continue
                out.add(BiliCommentItem(
                    rpid = o.optLong("rpid", 0L),
                    uname = mem?.optString("uname").orEmpty(),
                    avatarUrl = mem?.optString("avatar").orEmpty().fixHttps(),
                    content = msg,
                    likeCount = o.optLong("like", 0L),
                    replyCount = 0,
                    ctimeSec = o.optLong("ctime", 0L),
                    location = o.optJSONObject("reply_control")?.optString("location").orEmpty().removePrefix("IP属地："),
                    isUpLiked = o.optJSONObject("up_action")?.optBoolean("like", false) ?: false,
                    emotes = parseCommentEmotes(contentObj)
                ))
            }
            out to maxOf(totalCnt, out.size)
        }
    }
}

