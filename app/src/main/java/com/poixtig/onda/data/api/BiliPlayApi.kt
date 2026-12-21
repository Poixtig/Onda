package com.poixtig.onda.data.api

import com.poixtig.onda.data.prefs.CodecPref
import com.poixtig.onda.data.prefs.QualityPref
import com.poixtig.onda.diag.OndaDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import org.json.JSONObject


suspend fun BiliApiClient.fetchVideoDetail(bvid: String): Result<BiliVideoDetail> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val q = BiliWbiSigner.signQuery(mapOf("bvid" to bvid))
        val url = "https://api.bilibili.com/x/web-interface/wbi/view?$q"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val data = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data") ?: error("视频详情为空")
            val owner = data.optJSONObject("owner")
            val stat = data.optJSONObject("stat")
            val pagesArr = data.optJSONArray("pages")
            val eps = ArrayList<BiliPageEpisode>()
            if (pagesArr != null) {
                for (i in 0 until pagesArr.length()) {
                    val p = pagesArr.optJSONObject(i) ?: continue
                    eps.add(BiliPageEpisode(
                        cid = p.optLong("cid", 0L),
                        page = p.optInt("page", i + 1),
                        partTitle = p.optString("part").ifBlank { "P${i + 1}" },
                        durationSec = p.optLong("duration", 0L)
                    ))
                }
            }
            BiliVideoDetail(
                bvid = data.optString("bvid", bvid),
                aid = data.optLong("aid", 0L),
                cid = data.optLong("cid", eps.firstOrNull()?.cid ?: 0L),
                title = data.optString("title").cleanHtml(),
                desc = data.optString("desc"),
                authorName = owner?.optString("name").orEmpty(),
                authorMid = owner?.optLong("mid", 0L) ?: 0L,
                likeCount = stat?.optLong("like", 0L) ?: 0L,
                pages = eps,
                pubDate = data.optLong("pubdate", 0L),
                viewCount = stat?.optLong("view", 0L) ?: 0L,
                danmakuCount = stat?.optLong("danmaku", 0L) ?: 0L,
                coinCount = stat?.optLong("coin", 0L) ?: 0L,
                favCount = stat?.optLong("favorite", 0L) ?: 0L,
                shareCount = stat?.optLong("share", 0L) ?: 0L,
                replyCount = stat?.optLong("reply", 0L) ?: 0L,
                tname = data.optString("tname"),
                dimWidth = data.optJSONObject("dimension")?.optInt("width", 0) ?: 0,
                dimHeight = data.optJSONObject("dimension")?.optInt("height", 0) ?: 0,
                dimRotate = data.optJSONObject("dimension")?.optInt("rotate", 0) ?: 0,
                isInteractive = (data.optJSONObject("rights")?.optInt("is_stein_gate", 0) ?: 0) == 1,
                ugcSeasonTitle = data.optJSONObject("ugc_season")?.optString("title").orEmpty(),
                ugcSeasonEpisodes = run {
                    val ugc = data.optJSONObject("ugc_season") ?: return@run emptyList<BiliVideoCard>()
                    val secs = ugc.optJSONArray("sections") ?: return@run emptyList<BiliVideoCard>()
                    val list = ArrayList<BiliVideoCard>()
                    val ownerName = owner?.optString("name").orEmpty()
                    val ownerMid = owner?.optLong("mid", 0L) ?: 0L
                    for (si in 0 until secs.length()) {
                        val eps = secs.optJSONObject(si)?.optJSONArray("episodes") ?: continue
                        for (ei in 0 until eps.length()) {
                            val ep = eps.optJSONObject(ei) ?: continue
                            val ebvid = ep.optString("bvid")
                            if (ebvid.isBlank()) continue
                            val arc = ep.optJSONObject("arc")
                            list.add(BiliVideoCard(
                                bvid = ebvid,
                                aid = ep.optLong("aid", 0L),
                                cid = ep.optLong("cid", 0L),
                                title = ep.optString("title").ifBlank { arc?.optString("title").orEmpty() },
                                coverUrl = (arc?.optString("pic").orEmpty()).fixHttps(),
                                authorName = ownerName,
                                authorMid = ownerMid,
                                durationSec = arc?.optLong("duration", 0L) ?: 0L,
                                viewCount = arc?.optJSONObject("stat")?.optLong("view", 0L) ?: 0L,
                                danmakuCount = arc?.optJSONObject("stat")?.optLong("danmaku", 0L) ?: 0L,
                                pubDate = arc?.optLong("pubdate", 0L) ?: 0L
                            ))
                        }
                    }
                    list
                }
            )
        }
    }
}


suspend fun BiliApiClient.fetchRelatedVideos(bvid: String): Result<List<BiliVideoCard>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val url = "https://api.bilibili.com/x/web-interface/archive/related?bvid=$bvid"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("data") ?: return@use emptyList()
            parseStandardVideoArray(arr).take(16)
        }
    }
}


/**
 * Resolves cloud resume position (ms) from Bilibili `/x/player/wbi/v2` response.
 * `last_play_time` is returned at the bvid level and bound to `last_play_cid`;
 * only apply it when `last_play_cid` matches `targetCid` (or is absent/0).
 */
fun resolveCloudResumeMs(lastPlayCid: Long, lastPlayTimeMs: Long, targetCid: Long): Long {
    if (lastPlayTimeMs <= 0L) return 0L
    if (lastPlayCid > 0L && targetCid > 0L && lastPlayCid != targetCid) return 0L
    return lastPlayTimeMs
}

suspend fun BiliApiClient.fetchPlayBundle(
    bvid: String,
    cid: Long,
    pref: QualityPref,
    codecPref: CodecPref,
    fetchResume: Boolean = true
): Result<BiliPlayBundle> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val (resumeMs, data) = coroutineScope {
            val resumeDef = async(Dispatchers.IO) {
                if (!fetchResume) return@async 0L
                runCatching {
                    val q2 = BiliWbiSigner.signQuery(mapOf("bvid" to bvid, "cid" to cid.toString()))
                    httpClient.newCall(baseReq("https://api.bilibili.com/x/player/wbi/v2?$q2").get().build()).execute().use { r2 ->
                        val d2 = JSONObject(r2.body?.string().orEmpty()).optJSONObject("data")
                        val lastCid = d2?.optLong("last_play_cid", 0L) ?: 0L
                        val lastTime = d2?.optLong("last_play_time", 0L) ?: 0L
                        resolveCloudResumeMs(lastCid, lastTime, cid)
                    }
                }.getOrDefault(0L)
            }
            val playDef = async(Dispatchers.IO) {
                suspend fun callPlayUrl(): Pair<Int, JSONObject> {
                    val q = BiliWbiSigner.signQuery(mapOf(
                        "bvid" to bvid,
                        "cid" to cid.toString(),
                        "qn" to pref.qn.toString(),
                        "fnval" to "4048",
                        "fourk" to "1"
                    ))
                    val url = "https://api.bilibili.com/x/player/wbi/playurl?$q"
                    return httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
                        val body = resp.body?.string().orEmpty()
                        val root = runCatching { JSONObject(body) }.getOrNull() ?: JSONObject()
                        resp.code to root
                    }
                }
                var (httpCode, root) = callPlayUrl()
                var apiCode = root.optInt("code", 0)
                if (BiliApiClient.isWbiRiskControl(httpCode, apiCode) && refreshWbiOnRiskControl(httpCode, apiCode)) {
                    val retry = callPlayUrl()
                    httpCode = retry.first
                    root = retry.second
                    apiCode = root.optInt("code", 0)
                }
                if (httpCode !in 200..299) error("HTTP $httpCode")
                root.optJSONObject("data") ?: error("无法获取播放地址 ($apiCode)")
            }
            val dObj = playDef.await()
            val rMs = resumeDef.await()
            rMs to dObj
        }
        run {
            val dash = data.optJSONObject("dash")
            val out = ArrayList<BiliStreamOption>()
            if (dash != null) {
                val audios = dash.optJSONArray("audio")
                var bestAudioUrl = ""
                var bestAudioBackups = emptyList<String>()
                var bestAudioBw = -1L
                if (audios != null) {
                    for (i in 0 until audios.length()) {
                        val a = audios.optJSONObject(i) ?: continue
                        val bw = a.optLong("bandwidth", 0L)
                        val u = a.optString("baseUrl").ifBlank { a.optString("base_url") }
                        if (u.isNotBlank() && bw > bestAudioBw) {
                            val ranked = rankCdnUrls(u, jsonStrList(a.optJSONArray("backupUrl") ?: a.optJSONArray("backup_url")))
                            val first = ranked.firstOrNull() ?: continue
                            bestAudioBw = bw
                            bestAudioUrl = first
                            bestAudioBackups = ranked.drop(1)
                        }
                    }
                }
                // Prefer Dolby Atmos / Hi-Res FLAC audio tracks when available (with standard AAC as backup!)
                val dolbyArr = dash.optJSONObject("dolby")?.optJSONArray("audio")
                val flacObj = dash.optJSONObject("flac")?.optJSONObject("audio")
                val hiAudioObj = dolbyArr?.optJSONObject(0) ?: flacObj
                if (hiAudioObj != null) {
                    val hiUrl = hiAudioObj.optString("baseUrl").ifBlank { hiAudioObj.optString("base_url") }
                    if (hiUrl.isNotBlank()) {
                        val rankedHi = rankCdnUrls(hiUrl, jsonStrList(hiAudioObj.optJSONArray("backupUrl") ?: hiAudioObj.optJSONArray("backup_url")))
                        val firstHi = rankedHi.firstOrNull()
                        if (firstHi != null) {
                            val prevBest = bestAudioUrl
                            bestAudioUrl = firstHi
                            bestAudioBackups = rankedHi.drop(1) + listOfNotNull(prevBest.takeIf { it.isNotBlank() }) + bestAudioBackups
                        }
                    }
                }
                val videos = dash.optJSONArray("video")
                val grouped = LinkedHashMap<Int, MutableList<JSONObject>>()
                if (videos != null) {
                    for (i in 0 until videos.length()) {
                        val v = videos.optJSONObject(i) ?: continue
                        val id = v.optInt("id", 0)
                        grouped.getOrPut(id) { mutableListOf() }.add(v)
                    }
                }
                for ((qn, list) in grouped.entries.sortedByDescending { it.key }) {
                    val avc = list.firstOrNull { it.optInt("codecid") == 7 }
                    val hevc = list.firstOrNull { it.optInt("codecid") == 12 }
                    val av1 = list.firstOrNull { it.optInt("codecid") == 13 }
                    val chosen = when (codecPref) {
                        CodecPref.AVC -> avc ?: hevc ?: av1 ?: list.first()
                        CodecPref.HEVC -> hevc ?: avc ?: av1 ?: list.first()
                        CodecPref.AV1 -> av1 ?: hevc ?: avc ?: list.first()
                        CodecPref.AUTO -> hevc ?: avc ?: av1 ?: list.first()
                    }
                    val alt = when (chosen.optInt("codecid")) {
                        12 -> avc ?: av1
                        13 -> hevc ?: avc
                        else -> hevc ?: av1
                    }
                    val rawV = chosen.optString("baseUrl").ifBlank { chosen.optString("base_url") }
                    if (rawV.isBlank()) continue
                    val rankedV = rankCdnUrls(rawV, jsonStrList(chosen.optJSONArray("backupUrl") ?: chosen.optJSONArray("backup_url")))
                    val firstV = rankedV.firstOrNull() ?: continue
                    val altRaw = alt?.let { it.optString("baseUrl").ifBlank { it.optString("base_url") } }.orEmpty()
                    val altBest = if (altRaw.isNotBlank()) {
                        rankCdnUrls(altRaw, jsonStrList(alt?.optJSONArray("backupUrl") ?: alt?.optJSONArray("backup_url"))).firstOrNull().orEmpty()
                    } else ""
                    out.add(BiliStreamOption(
                        qn = qn,
                        label = qnLabel(qn),
                        videoUrl = firstV,
                        backupVideoUrls = rankedV.drop(1),
                        audioUrl = bestAudioUrl,
                        backupAudioUrls = bestAudioBackups,
                        codecId = chosen.optInt("codecid", 7),
                        bandwidth = chosen.optLong("bandwidth", 0L),
                        width = chosen.optInt("width", 0),
                        height = chosen.optInt("height", 0),
                        frameRate = chosen.optString("frameRate").ifBlank { chosen.optString("frame_rate") },
                        altVideoUrl = altBest,
                        altCodecId = alt?.optInt("codecid", 0) ?: 0
                    ))
                }
            }
            if (out.isEmpty()) {
                val durl = data.optJSONArray("durl")?.optJSONObject(0)
                val u = durl?.optString("url").orEmpty()
                if (u.startsWith("http")) {
                    out.add(BiliStreamOption(80, "标清 MP4", u, emptyList(), "", emptyList(), 7, isDurlFallback = true))
                }
            }
            if (out.isEmpty()) error("未解析到可用音视频流")
            OndaDiagnostics.log("Player", "PlayUrl ok bvid=$bvid cid=$cid streams=${out.size} resumeMs=$resumeMs")
            appendLockedQualities(data, out)
            BiliPlayBundle(out, resumeMs)
        }
    }
}


suspend fun BiliApiClient.reportHeartbeat(aid: Long, cid: Long, playedSec: Long) = withContext(Dispatchers.IO) {
    val st = prefs.settings.value
    if (!st.isLoggedIn || st.biliJct.isBlank() || aid <= 0L || cid <= 0L) return@withContext
    runCatching {
        val form = FormBody.Builder()
            .add("aid", aid.toString())
            .add("cid", cid.toString())
            .add("played_time", playedSec.toString())
            .add("csrf", st.biliJct)
            .build()
        val req = baseReq("https://api.bilibili.com/x/click-interface/web/heartbeat").post(form).build()
        httpClient.newCall(req).execute().close()
    }
}


suspend fun BiliApiClient.fetchPlayDurlFallback(bvid: String, cid: Long): BiliStreamOption? = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val q = BiliWbiSigner.signQuery(mapOf("bvid" to bvid, "cid" to cid.toString(), "qn" to "64", "fnval" to "1", "platform" to "html5"))
        val url = "https://api.bilibili.com/x/player/wbi/playurl?$q"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val durl = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")?.optJSONArray("durl")?.optJSONObject(0)
            val u = durl?.optString("url").orEmpty()
            if (u.startsWith("http")) {
                OndaDiagnostics.log("Player", "Durl MP4 fallback ready bvid=$bvid")
                BiliStreamOption(64, "兼容 MP4", u, emptyList(), "", emptyList(), 7, isDurlFallback = true)
            } else null
        }
    }.getOrNull()
}

