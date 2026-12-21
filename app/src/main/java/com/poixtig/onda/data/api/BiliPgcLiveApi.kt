package com.poixtig.onda.data.api

import com.poixtig.onda.data.prefs.CodecPref
import com.poixtig.onda.data.prefs.QualityPref
import java.net.URLEncoder
import com.poixtig.onda.diag.OndaDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject


suspend fun BiliApiClient.fetchUserFollowPgc(type: Int = 1, page: Int = 1): Result<List<BiliPgcSearchItem>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val mid = prefs.settings.value.dedeUserId.toLongOrNull() ?: 0L
        if (mid <= 0L) error("请先扫码登录查看追番/追剧")
        val url = "https://api.bilibili.com/x/space/bangumi/follow/list?type=$type&follow_status=0&pn=$page&ps=24&vmid=$mid"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val root = JSONObject(resp.body?.string().orEmpty())
            if (root.optInt("code", -1) != 0) error(root.optString("message").ifBlank { "获取追番列表失败" })
            val arr = root.optJSONObject("data")?.optJSONArray("list") ?: return@use emptyList()
            val out = ArrayList<BiliPgcSearchItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val sid = o.optLong("season_id", 0L)
                if (sid <= 0L) continue
                val prog = o.optString("progress").ifBlank { o.optJSONObject("new_ep")?.optString("index_show").orEmpty() }
                out.add(BiliPgcSearchItem(
                    seasonId = sid,
                    title = o.optString("title"),
                    coverUrl = o.optString("cover").fixHttps(),
                    badge = o.optString("badge").ifBlank { o.optString("season_type_name") },
                    score = "",
                    desc = prog,
                    seasonTypeName = o.optString("season_type_name")
                ))
            }
            out
        }
    }
}

/** 直播列表：0=推荐直播(getMoreRecList), -1=关注直播(GetWebList), >0=分区直播(/room/v1/Area/getRoomList，均无需 WBI!) */

private fun parseLiveWatchedCount(o: org.json.JSONObject): Long {
    val ws = o.optJSONObject("watched_show")
    if (ws != null) {
        val num = ws.optLong("num", 0L)
        if (num > 0L) return num
    }
    return o.optLong("watched_num", 0L)
}

private fun parseLiveLikeCount(o: org.json.JSONObject): Long {
    val praise = o.optJSONObject("praise_info")?.optLong("num", 0L) ?: 0L
    if (praise > 0L) return praise
    val likeInfo = o.optJSONObject("like_info")?.optLong("count", 0L) ?: 0L
    if (likeInfo > 0L) return likeInfo
    return o.optLong("like_count", 0L)
}

suspend fun BiliApiClient.fetchLiveList(parentAreaId: Int = 0, page: Int = 1): Result<List<BiliVideoCard>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val liveHeaders = { u: String ->
            baseReq(u).header("Referer", "https://live.bilibili.com/").header("Origin", "https://live.bilibili.com").get().build()
        }
        when {
            parentAreaId == -1 -> {
                if (!prefs.settings.value.isLoggedIn) error("请先扫码登录查看关注直播")
                val url = "https://api.live.bilibili.com/xlive/web-ucenter/v1/xfetter/GetWebList?hit_ab=false&page=$page&page_size=20"
                httpClient.newCall(liveHeaders(url)).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val arr = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")?.optJSONArray("list") ?: return@use emptyList()
                    val out = ArrayList<BiliVideoCard>(arr.length())
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val rid = o.optLong("roomid", o.optLong("room_id", 0L))
                        if (rid <= 0L) continue
                        out.add(BiliVideoCard(
                            bvid = "live_$rid",
                            title = o.optString("title"),
                            coverUrl = o.optString("cover_from_user").ifBlank { o.optString("keyframe") }.ifBlank { o.optString("face") }.fixHttps(),
                            authorName = o.optString("uname"),
                            authorMid = o.optLong("uid", 0L),
                            viewCount = o.optLong("online", 0L),
                            isLive = true,
                            liveRoomId = rid,
                            liveAreaName = o.optString("area_name_v2").ifBlank { o.optString("area_name") },
                            watchedCount = parseLiveWatchedCount(o),
                            likeCount = parseLiveLikeCount(o)
                        ))
                    }
                    OndaDiagnostics.log("Live", "Follow p=$page count=${out.size}")
                    out
                }
            }
            parentAreaId == 0 -> {
                val out = ArrayList<BiliVideoCard>(28)
                val seen = HashSet<Long>()
                if (page == 1) {
                    runCatching {
                        val recUrl = "https://api.live.bilibili.com/xlive/web-interface/v1/webMain/getMoreRecList?platform=web"
                        httpClient.newCall(liveHeaders(recUrl)).execute().use { resp ->
                            if (resp.isSuccessful) {
                                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")?.optJSONArray("recommend_room_list")
                                if (arr != null) {
                                    for (i in 0 until arr.length()) {
                                        val o = arr.optJSONObject(i) ?: continue
                                        val rid = o.optLong("roomid", 0L)
                                        if (rid <= 0L || !seen.add(rid)) continue
                                        out.add(BiliVideoCard(
                                            bvid = "live_$rid",
                                            title = o.optString("title"),
                                            coverUrl = o.optString("cover").ifBlank { o.optString("keyframe") }.fixHttps(),
                                            authorName = o.optString("uname"),
                                            authorMid = o.optLong("uid", 0L),
                                            viewCount = o.optLong("online", 0L),
                                            isLive = true,
                                            liveRoomId = rid,
                                            liveAreaName = o.optString("area_v2_name").ifBlank { o.optString("area_v2_parent_name") },
                                            watchedCount = parseLiveWatchedCount(o),
                                            likeCount = parseLiveLikeCount(o)
                                        ))
                                    }
                                }
                            }
                        }
                    }
                }
                // Top up with global hot live rooms (parent_area_id=0) so 推荐直播 is always full & supports paging
                val hotUrl = "https://api.live.bilibili.com/room/v1/Area/getRoomList?parent_area_id=0&area_id=0&page=$page&page_size=24&sort_type=online"
                httpClient.newCall(liveHeaders(hotUrl)).execute().use { resp ->
                    if (!resp.isSuccessful && out.isEmpty()) error("HTTP ${resp.code}")
                    if (resp.isSuccessful) {
                        val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("data")
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val o = arr.optJSONObject(i) ?: continue
                                val rid = o.optLong("roomid", 0L)
                                if (rid <= 0L || !seen.add(rid)) continue
                                out.add(BiliVideoCard(
                                    bvid = "live_$rid",
                                    title = o.optString("title"),
                                    coverUrl = o.optString("user_cover").ifBlank { o.optString("system_cover") }.ifBlank { o.optString("cover") }.fixHttps(),
                                    authorName = o.optString("uname"),
                                    authorMid = o.optLong("uid", 0L),
                                    viewCount = o.optLong("online", 0L),
                                    isLive = true,
                                    liveRoomId = rid,
                                    liveAreaName = o.optString("area_name").ifBlank { o.optString("parent_name") },
                                    watchedCount = parseLiveWatchedCount(o),
                                    likeCount = parseLiveLikeCount(o)
                                ))
                            }
                        }
                    }
                }
                OndaDiagnostics.log("Live", "Recommend p=$page count=${out.size}")
                out
            }
            else -> {
                val url = "https://api.live.bilibili.com/room/v1/Area/getRoomList?parent_area_id=$parentAreaId&area_id=0&page=$page&page_size=24&sort_type=online"
                httpClient.newCall(liveHeaders(url)).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("data") ?: return@use emptyList()
                    val out = ArrayList<BiliVideoCard>(arr.length())
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val rid = o.optLong("roomid", 0L)
                        if (rid <= 0L) continue
                        out.add(BiliVideoCard(
                            bvid = "live_$rid",
                            title = o.optString("title"),
                            coverUrl = o.optString("user_cover").ifBlank { o.optString("system_cover") }.ifBlank { o.optString("cover") }.fixHttps(),
                            authorName = o.optString("uname"),
                            authorMid = o.optLong("uid", 0L),
                            viewCount = o.optLong("online", 0L),
                            isLive = true,
                            liveRoomId = rid,
                            liveAreaName = o.optString("area_name").ifBlank { o.optString("parent_name") },
                            watchedCount = parseLiveWatchedCount(o),
                            likeCount = parseLiveLikeCount(o)
                        ))
                    }
                    OndaDiagnostics.log("Live", "Area=$parentAreaId p=$page count=${out.size}")
                    out
                }
            }
        }
    }
}

/** 解析 B 站直播间实时播放流（FLV http_stream 首选低延迟，HLS http_hls 兜底） */

suspend fun BiliApiClient.fetchLivePlayBundle(roomId: Long, pref: QualityPref = QualityPref.AUTO): Result<List<BiliStreamOption>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val qn = when (pref) {
            QualityPref.Q_8K, QualityPref.Q_DOLBY, QualityPref.Q_HDR, QualityPref.Q_4K, QualityPref.Q_1080P60, QualityPref.Q_1080P_PLUS -> 10000
            QualityPref.Q_1080P -> 400
            QualityPref.Q_720P -> 250
            QualityPref.Q_480P, QualityPref.Q_360P -> 150
            else -> 10000
        }
        val url = "https://api.live.bilibili.com/xlive/web-room/v2/index/getRoomPlayInfo?room_id=$roomId&protocol=0,1&format=0,1,2&codec=0,1&qn=$qn&platform=web&ptype=8"
        val req = baseReq(url).header("Referer", "https://live.bilibili.com/$roomId").get().build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val root = JSONObject(resp.body?.string().orEmpty())
            if (root.optInt("code", -1) != 0) error(root.optString("message").ifBlank { "获取直播流失败" })
            val data = root.optJSONObject("data") ?: error("直播间数据为空")
            if (data.optInt("live_status", 1) != 1) error("当前主播未开播")
            val streams = data.optJSONObject("playurl_info")?.optJSONObject("playurl")?.optJSONArray("stream")
                ?: error("暂无可用直播流")
            val out = ArrayList<BiliStreamOption>()
            val protoOrder = listOf("http_stream", "http_hls")
            for (targetProto in protoOrder) {
                for (si in 0 until streams.length()) {
                    val sObj = streams.optJSONObject(si) ?: continue
                    if (sObj.optString("protocol_name") != targetProto) continue
                    val formats = sObj.optJSONArray("format") ?: continue
                    for (fi in 0 until formats.length()) {
                        val fObj = formats.optJSONObject(fi) ?: continue
                        val fmtName = fObj.optString("format_name")
                        val codecs = fObj.optJSONArray("codec") ?: continue
                        for (ci in 0 until codecs.length()) {
                            val cObj = codecs.optJSONObject(ci) ?: continue
                            val baseUrl = cObj.optString("base_url")
                            val urlInfos = cObj.optJSONArray("url_info") ?: continue
                            val urls = ArrayList<String>(urlInfos.length())
                            for (ui in 0 until urlInfos.length()) {
                                val uo = urlInfos.optJSONObject(ui) ?: continue
                                val host = uo.optString("host")
                                val extra = uo.optString("extra")
                                val combined = host + baseUrl + extra
                                if (host.isNotBlank() && baseUrl.isNotBlank() && combined.startsWith("http")) urls.add(combined)
                            }
                            if (urls.isNotEmpty()) {
                                val ranked = rankCdnUrls(urls.first(), urls.drop(1))
                                val curQn = cObj.optInt("current_qn", 10000)
                                val fmtUpper = fmtName.uppercase(java.util.Locale.ROOT)
                                val lbl = when {
                                    curQn >= 10000 -> "原画 ($fmtUpper)"
                                    curQn >= 400 -> "蓝光 ($fmtUpper)"
                                    curQn >= 250 -> "超清 ($fmtUpper)"
                                    else -> "高清 ($fmtUpper)"
                                }
                                out.add(BiliStreamOption(
                                    qn = curQn,
                                    label = lbl,
                                    videoUrl = ranked.first(),
                                    backupVideoUrls = ranked.drop(1),
                                    audioUrl = "",
                                    backupAudioUrls = emptyList(),
                                    codecId = if (cObj.optString("codec_name").contains("hevc", true)) 12 else 7,
                                    isDurlFallback = true
                                ))
                            }
                        }
                    }
                }
            }
            if (out.isEmpty()) error("未解析到可用直播播放地址")
            OndaDiagnostics.log("Live", "PlayUrl ok room=$roomId streams=${out.size}")
            out
        }
    }
}

private fun BiliApiClient.parsePgcEpArray(arr: org.json.JSONArray?, excludeTrailers: Boolean = false): List<BiliPgcEpisode> {
    if (arr == null) return emptyList()
    val out = ArrayList<BiliPgcEpisode>(arr.length())
    for (i in 0 until arr.length()) {
        val e = arr.optJSONObject(i) ?: continue
        val epId = e.optLong("id", 0L)
        if (epId <= 0L) continue
        val badge = e.optString("badge").trim()
        val title = e.optString("title").trim().ifBlank { "${i + 1}" }
        val secType = e.optInt("section_type", 0)
        if (excludeTrailers) {
            val isTrailerOrExtra = secType != 0 ||
                badge.contains("预告") ||
                badge.contains("花絮") ||
                badge.contains("彩蛋") ||
                badge.contains("PV", ignoreCase = true) ||
                badge.contains("SP", ignoreCase = true) ||
                title.contains("预告") ||
                title.contains("番外") ||
                title.contains("总集篇") ||
                title.startsWith("PV", ignoreCase = true) ||
                title.startsWith("SP", ignoreCase = true)
            if (isTrailerOrExtra) continue
        }
        out.add(BiliPgcEpisode(
            epId = epId,
            aid = e.optLong("aid", 0L),
            cid = e.optLong("cid", 0L),
            bvid = e.optString("bvid"),
            title = title,
            longTitle = e.optString("long_title"),
            badge = badge,
            coverUrl = e.optString("cover").fixHttps(),
            // Bilibili PGC episode duration is reported in ms; convert values above 5h (18,000s) to seconds.
            durationSec = e.optLong("duration", 0L).let { if (it > 18_000L) it / 1000L else it }
        ))
    }
    return out
}

suspend fun BiliApiClient.fetchPgcSeason(seasonId: Long): Result<BiliPgcSeasonDetail> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val url = "https://api.bilibili.com/pgc/view/web/season?season_id=$seasonId"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val res = JSONObject(resp.body?.string().orEmpty()).optJSONObject("result") ?: error("未获取到番剧/影视详情")
            val epArr = res.optJSONArray("episodes")
            val allInMainArr = parsePgcEpArray(epArr, excludeTrailers = false)
            val pureMain = parsePgcEpArray(epArr, excludeTrailers = true)
            val mainEps = if (pureMain.isNotEmpty()) pureMain else allInMainArr
            val mainIds = mainEps.map { it.epId }.toHashSet()
            val trailersFromMain = allInMainArr.filter { it.epId !in mainIds && (it.badge.contains("预告") || it.title.contains("预告")) }

            val isFinish = res.optJSONObject("publish")?.optInt("is_finish", 1) ?: 1
            val newEpDesc = res.optJSONObject("new_ep")?.optString("desc").orEmpty()
            val isOngoing = (isFinish == 0) && !newEpDesc.contains("全")

            val sections = ArrayList<BiliPgcSection>()
            if (mainEps.isNotEmpty()) {
                sections.add(BiliPgcSection(0L, "正片", mainEps))
            }
            val secArr = res.optJSONArray("section")
            var mergedTrailersInSec = false
            if (secArr != null) {
                for (i in 0 until secArr.length()) {
                    val sObj = secArr.optJSONObject(i) ?: continue
                    val sTitle = sObj.optString("title").trim()
                    val sEps = parsePgcEpArray(sObj.optJSONArray("episodes"))
                    val finalEps = if ((sTitle == "预告" || sObj.optInt("type", 0) == 1) && trailersFromMain.isNotEmpty()) {
                        mergedTrailersInSec = true
                        val seen = HashSet<Long>()
                        (trailersFromMain.reversed() + sEps).filter { seen.add(it.epId) }
                    } else sEps
                    if (sTitle.isNotBlank() && finalEps.isNotEmpty()) {
                        sections.add(BiliPgcSection(sObj.optLong("id", (i + 1).toLong()), sTitle, finalEps))
                    }
                }
            }
            if (!mergedTrailersInSec && trailersFromMain.isNotEmpty()) {
                sections.add(BiliPgcSection(-101L, "预告", trailersFromMain.reversed()))
            }
            val nextTrailer = if (isOngoing) {
                trailersFromMain.lastOrNull()
                    ?: sections.firstOrNull { it.title == "预告" }?.episodes?.firstOrNull()
            } else null

            val relatedSeasons = ArrayList<BiliPgcRelatedSeason>()
            val seasonsArr = res.optJSONArray("seasons")
            if (seasonsArr != null) {
                for (i in 0 until seasonsArr.length()) {
                    val so = seasonsArr.optJSONObject(i) ?: continue
                    val sid = so.optLong("season_id", 0L)
                    val st = so.optString("season_title").ifBlank { so.optString("title") }.trim()
                    if (sid > 0L && st.isNotBlank()) {
                        relatedSeasons.add(BiliPgcRelatedSeason(sid, st, so.optString("badge")))
                    }
                }
            }
            val rating = res.optJSONObject("rating")?.optDouble("score", 0.0) ?: 0.0
            val progObj = res.optJSONObject("user_status")?.optJSONObject("progress")
            val cloudLastEpId = progObj?.optLong("last_ep_id", 0L) ?: 0L
            val cloudLastTimeSec = progObj?.optLong("last_time", 0L) ?: 0L
            BiliPgcSeasonDetail(
                seasonId = seasonId,
                title = res.optString("title"),
                coverUrl = res.optString("cover").fixHttps(),
                evaluate = res.optString("evaluate"),
                score = if (rating > 0.1) "%.1f分".format(java.util.Locale.US, rating) else "",
                statusText = newEpDesc,
                episodes = mainEps.ifEmpty { sections.firstOrNull()?.episodes.orEmpty() },
                sections = sections,
                seasons = relatedSeasons,
                isOngoing = isOngoing,
                nextTrailer = nextTrailer,
                cloudLastEpId = cloudLastEpId,
                cloudLastTimeSec = cloudLastTimeSec
            )
        }
    }
}

suspend fun BiliApiClient.fetchPgcPlayBundle(epId: Long, cid: Long, pref: QualityPref, codecPref: CodecPref): Result<BiliPlayBundle> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val qn = if (pref == QualityPref.AUTO) 127 else pref.qn
        val url = "https://api.bilibili.com/pgc/player/web/playurl?ep_id=$epId&cid=$cid&qn=$qn&fnval=4048&fourk=1"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val root = JSONObject(resp.body?.string().orEmpty())
            val code = root.optInt("code", -1)
            if (code != 0) {
                val msg = root.optString("message")
                error(if (code == -10403) "该番剧/影视需要大会员或受地区版权限制" else msg.ifBlank { "PGC 取流失败 ($code)" })
            }
            val data = root.optJSONObject("result") ?: error("PGC 播放数据为空")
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
                val videos = dash.optJSONArray("video")
                val grouped = LinkedHashMap<Int, MutableList<JSONObject>>()
                if (videos != null) {
                    for (i in 0 until videos.length()) {
                        val v = videos.optJSONObject(i) ?: continue
                        grouped.getOrPut(v.optInt("id", 0)) { mutableListOf() }.add(v)
                    }
                }
                for ((qId, list) in grouped.entries.sortedByDescending { it.key }) {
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
                        qn = qId,
                        label = qnLabel(qId),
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
                    out.add(BiliStreamOption(80, "PGC MP4", u, emptyList(), "", emptyList(), 7, isDurlFallback = true))
                }
            }
            if (out.isEmpty()) error("未解析到可用 PGC 播放流")
            var opS = 0L; var opE = 0L; var edS = 0L; var edE = 0L
            val clips = data.optJSONArray("clip_info_list")
            if (clips != null) {
                for (ci in 0 until clips.length()) {
                    val c = clips.optJSONObject(ci) ?: continue
                    val ct = c.optString("clipType").uppercase(java.util.Locale.ROOT)
                    val stMs = c.optLong("start", 0L) * 1000L
                    val enMs = c.optLong("end", 0L) * 1000L
                    if (enMs > stMs) {
                        if (ct.contains("OP")) { opS = stMs; opE = enMs }
                        else if (ct.contains("ED")) { edS = stMs; edE = enMs }
                    }
                }
            }
            OndaDiagnostics.log("Player", "PGC PlayUrl ok epId=$epId streams=${out.size} op=${opS/1000}-${opE/1000}s ed=${edS/1000}-${edE/1000}s")
            appendLockedQualities(data, out)
            BiliPlayBundle(out, 0L, opS, opE, edS, edE)
        }
    }
}

private val pgcConditionsCache = java.util.concurrent.ConcurrentHashMap<Int, List<BiliPgcFilterGroup>>()

fun BiliApiClient.getCachedPgcConditions(seasonType: Int): List<BiliPgcFilterGroup>? = pgcConditionsCache[seasonType]

suspend fun BiliApiClient.fetchPgcConditions(seasonType: Int): Result<List<BiliPgcFilterGroup>> = withContext(Dispatchers.IO) {
    pgcConditionsCache[seasonType]?.let { if (it.isNotEmpty()) return@withContext Result.success(it) }
    ensureBootstrap()
    runCatching {
        val url = "https://api.bilibili.com/pgc/season/index/condition?season_type=$seasonType&type=1"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val arr = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")?.optJSONArray("filter") ?: return@use emptyList()
            val preferred = setOf("style_id", "area", "year", "release_date", "season_status", "is_finish", "producer_id")
            val out = ArrayList<BiliPgcFilterGroup>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val field = o.optString("field")
                if (field !in preferred) continue
                val vals = o.optJSONArray("values") ?: continue
                val opts = ArrayList<BiliPgcFilterOption>()
                for (j in 0 until vals.length().coerceAtMost(18)) {
                    val v = vals.optJSONObject(j) ?: continue
                    val nm = v.optString("name")
                    val kw = v.optString("keyword")
                    if (nm.isNotBlank() && kw.isNotBlank()) opts.add(BiliPgcFilterOption(nm, kw))
                }
                if (opts.size > 1) out.add(BiliPgcFilterGroup(field, o.optString("name"), opts))
            }
            val result = out.take(4)
            if (result.isNotEmpty()) pgcConditionsCache[seasonType] = result
            result
        }
    }
}

suspend fun BiliApiClient.fetchPgcIndex(seasonType: Int, page: Int = 1, filters: Map<String, String> = emptyMap(), order: String = "2"): Result<List<BiliPgcSearchItem>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val extra = filters.entries
            .filter { it.value.isNotBlank() && it.value != "-1" }
            .joinToString("&") { "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}" }
        val extraPart = if (extra.isNotBlank()) "&$extra" else ""
        val url = "https://api.bilibili.com/pgc/season/index/result?st=$seasonType&season_type=$seasonType&type=1&order=${URLEncoder.encode(order, "UTF-8")}&page=$page&pagesize=20$extraPart"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val arr = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")?.optJSONArray("list") ?: return@use emptyList()
            val out = ArrayList<BiliPgcSearchItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val sid = o.optLong("season_id", 0L)
                if (sid <= 0L) continue
                val sc = o.optString("score")
                out.add(BiliPgcSearchItem(
                    seasonId = sid,
                    title = o.optString("title"),
                    coverUrl = o.optString("cover").fixHttps(),
                    badge = o.optString("badge"),
                    score = if (sc.isNotBlank() && sc != "0") "${sc}分" else "",
                    desc = o.optString("index_show").ifBlank { o.optString("subTitle") },
                    seasonTypeName = ""
                ))
            }
            OndaDiagnostics.log("PGC", "Index st=$seasonType p=$page count=${out.size}")
            out
        }
    }
}

suspend fun BiliApiClient.fetchPgcRank(seasonType: Int): Result<List<BiliPgcSearchItem>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val url = "https://api.bilibili.com/pgc/web/rank/list?day=3&season_type=$seasonType"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val arr = JSONObject(resp.body?.string().orEmpty()).optJSONObject("result")?.optJSONArray("list") ?: return@use emptyList()
            val out = ArrayList<BiliPgcSearchItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val sid = o.optLong("season_id", 0L)
                if (sid <= 0L) continue
                val idxShow = o.optJSONObject("new_ep")?.optString("index_show").orEmpty()
                out.add(BiliPgcSearchItem(
                    seasonId = sid,
                    title = o.optString("title"),
                    coverUrl = o.optString("cover").fixHttps(),
                    badge = o.optString("badge").ifBlank { "TOP ${i + 1}" },
                    score = o.optString("rating"),
                    desc = idxShow,
                    seasonTypeName = ""
                ))
            }
            OndaDiagnostics.log("PGC", "Rank st=$seasonType count=${out.size}")
            out
        }
    }
}

suspend fun BiliApiClient.fetchPgcTimeline(): Result<List<BiliPgcSearchItem>> = withContext(Dispatchers.IO) {
    ensureBootstrap()
    runCatching {
        val url = "https://api.bilibili.com/pgc/web/timeline?types=1&before=3&after=3"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val days = JSONObject(resp.body?.string().orEmpty()).optJSONArray("result") ?: return@use emptyList()
            val out = ArrayList<BiliPgcSearchItem>()
            for (d in 0 until days.length()) {
                val dayObj = days.optJSONObject(d) ?: continue
                val dateLabel = if (dayObj.optInt("is_today") == 1) "今天" else dayObj.optString("date")
                val eps = dayObj.optJSONArray("episodes") ?: continue
                for (i in 0 until eps.length()) {
                    val e = eps.optJSONObject(i) ?: continue
                    val sid = e.optLong("season_id", 0L)
                    if (sid <= 0L) continue
                    val pubTime = e.optString("pub_time")
                    val pubIdx = e.optString("pub_index")
                    out.add(BiliPgcSearchItem(
                        seasonId = sid,
                        title = e.optString("title"),
                        coverUrl = e.optString("square_cover").ifBlank { e.optString("cover") }.fixHttps(),
                        badge = "$dateLabel $pubTime".trim(),
                        score = "",
                        desc = pubIdx,
                        seasonTypeName = ""
                    ))
                }
            }
            OndaDiagnostics.log("PGC", "Timeline count=${out.size}")
            out
        }
    }
}

