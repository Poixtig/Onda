package com.poixtig.onda.data.api

import com.poixtig.onda.diag.OndaDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import org.json.JSONObject
import java.net.URLEncoder

suspend fun BiliApiClient.likeVideo(bvid: String, like: Boolean): Result<Boolean> = withContext(Dispatchers.IO) {
    val st = prefs.settings.value
    if (!st.isLoggedIn || st.biliJct.isBlank()) return@withContext Result.failure(IllegalStateException("请先扫码登录后再点赞"))
    runCatching {
        val form = FormBody.Builder()
            .add("bvid", bvid)
            .add("like", if (like) "1" else "2")
            .add("csrf", st.biliJct)
            .build()
        val req = baseReq("https://api.bilibili.com/x/web-interface/archive/like").post(form).build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val obj = JSONObject(resp.body?.string().orEmpty())
            val code = obj.optInt("code", -1)
            if (code == 0 || code == 65006) true
            else error(obj.optString("message").ifBlank { "点赞失败 (code=$code)" })
        }
    }
}

suspend fun BiliApiClient.dislikeVideo(bvid: String, dislike: Boolean): Result<Boolean> = withContext(Dispatchers.IO) {
    val st = prefs.settings.value
    if (!st.isLoggedIn || st.biliJct.isBlank()) return@withContext Result.failure(IllegalStateException("请先扫码登录后再点踩"))
    runCatching {
        val form = FormBody.Builder()
            .add("bvid", bvid)
            .add("like", if (dislike) "3" else "4")
            .add("csrf", st.biliJct)
            .build()
        val req = baseReq("https://api.bilibili.com/x/web-interface/archive/like").post(form).build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val obj = JSONObject(resp.body?.string().orEmpty())
            val code = obj.optInt("code", -1)
            if (code == 0 || code == 65006) true
            else error(obj.optString("message").ifBlank { "点踩失败 (code=$code)" })
        }
    }
}

suspend fun BiliApiClient.generateQrLogin(): Result<BiliQrSession> = withContext(Dispatchers.IO) {
    runCatching {
        val req = baseReq("https://passport.bilibili.com/x/passport-login/web/qrcode/generate").get().build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val data = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data") ?: error("获取二维码失败")
            BiliQrSession(data.getString("qrcode_key"), data.getString("url"))
        }
    }
}

suspend fun BiliApiClient.pollQrLogin(qrcodeKey: String): BiliQrPollResult = withContext(Dispatchers.IO) {
    runCatching {
        val encKey = URLEncoder.encode(qrcodeKey, "UTF-8")
        val req = baseReq("https://passport.bilibili.com/x/passport-login/web/qrcode/poll?qrcode_key=$encKey").get().build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use BiliQrPollResult(QrPollStatus.ERROR, "HTTP ${resp.code}")
            val setCookies = resp.headers("Set-Cookie")
            val data = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")
            val code = data?.optInt("code", -1) ?: -1
            when (code) {
                86101 -> BiliQrPollResult(QrPollStatus.WAITING, "请使用手机哔哩哔哩 App 扫码")
                86090 -> BiliQrPollResult(QrPollStatus.SCANNED, "已扫码，请在手机上确认登录")
                86038 -> BiliQrPollResult(QrPollStatus.EXPIRED, "二维码已过期，请刷新")
                0 -> {
                    var sess = ""
                    var jct = ""
                    var uid = ""
                    for (c in setCookies) {
                        val kv = c.substringBefore(";").trim()
                        when {
                            kv.startsWith("SESSDATA=") -> sess = kv.substringAfter("SESSDATA=")
                            kv.startsWith("bili_jct=") -> jct = kv.substringAfter("bili_jct=")
                            kv.startsWith("DedeUserID=") -> uid = kv.substringAfter("DedeUserID=")
                        }
                    }
                    if (sess.isNotBlank()) {
                        prefs.update { it.copy(sessdata = sess, biliJct = jct, dedeUserId = uid) }
                        OndaDiagnostics.log("Auth", "QR login success uid=$uid")
                        ensureBootstrap(forceNavRefresh = true)
                        BiliQrPollResult(QrPollStatus.SUCCESS, "登录成功")
                    } else {
                        BiliQrPollResult(QrPollStatus.ERROR, "未获取到会话 Cookie")
                    }
                }
                else -> BiliQrPollResult(QrPollStatus.ERROR, data?.optString("message").orEmpty())
            }
        }
    }.getOrElse { BiliQrPollResult(QrPollStatus.ERROR, it.message ?: "轮询异常") }
}

suspend fun BiliApiClient.tripleVideo(bvid: String): Result<String> = withContext(Dispatchers.IO) {
    val jct = prefs.settings.value.biliJct
    if (!prefs.settings.value.isLoggedIn || jct.isBlank()) {
        return@withContext Result.failure(IllegalStateException("请先扫码登录以使用一键三连"))
    }
    runCatching {
        val body = FormBody.Builder()
            .add("bvid", bvid)
            .add("csrf", jct)
            .build()
        val req = baseReq("https://api.bilibili.com/x/web-interface/archive/like/triple").post(body).build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val json = JSONObject(resp.body?.string().orEmpty())
            val code = json.optInt("code", -1)
            if (code == 0) {
                val d = json.optJSONObject("data")
                val like = d?.optBoolean("like", true) ?: true
                val coin = d?.optBoolean("coin", true) ?: true
                val fav = d?.optBoolean("fav", true) ?: true
                OndaDiagnostics.log("Action", "Triple ok bvid=$bvid like=$like coin=$coin fav=$fav")
                "一键三连成功！感谢支持~"
            } else {
                error(json.optString("message").ifBlank { "三连失败 ($code)" })
            }
        }
    }
}

suspend fun BiliApiClient.fetchVideoRelation(bvid: String, aid: Long): BiliVideoRelation = withContext(Dispatchers.IO) {
    if (!prefs.settings.value.isLoggedIn || bvid.isBlank()) return@withContext BiliVideoRelation()
    ensureBootstrap()
    val encBv = URLEncoder.encode(bvid, "UTF-8")
    coroutineScope {
        val likedDef = async(Dispatchers.IO) {
            runCatching {
                val u = "https://api.bilibili.com/x/web-interface/archive/has/like?bvid=$encBv"
                httpClient.newCall(baseReq(u).get().build()).execute().use { r ->
                    if (!r.isSuccessful) return@use false
                    JSONObject(r.body?.string().orEmpty()).optInt("data", 0) == 1
                }
            }.getOrDefault(false)
        }
        val coinsDef = async(Dispatchers.IO) {
            runCatching {
                val u = "https://api.bilibili.com/x/web-interface/archive/coins?bvid=$encBv"
                httpClient.newCall(baseReq(u).get().build()).execute().use { r ->
                    if (!r.isSuccessful) return@use 0
                    JSONObject(r.body?.string().orEmpty()).optJSONObject("data")?.optInt("multiply", 0) ?: 0
                }
            }.getOrDefault(0)
        }
        val favDef = async(Dispatchers.IO) {
            if (aid <= 0L) return@async false
            runCatching {
                val u = "https://api.bilibili.com/x/v2/fav/video/favoured?aid=$aid"
                httpClient.newCall(baseReq(u).get().build()).execute().use { r ->
                    if (!r.isSuccessful) return@use false
                    JSONObject(r.body?.string().orEmpty()).optJSONObject("data")?.optBoolean("favoured", false) ?: false
                }
            }.getOrDefault(false)
        }
        BiliVideoRelation(liked = likedDef.await(), coinCount = coinsDef.await(), favoured = favDef.await())
    }
}

suspend fun BiliApiClient.coinVideo(aid: Long, multiply: Int, selectLike: Boolean): Result<String> = withContext(Dispatchers.IO) {
    val st = prefs.settings.value
    if (!st.isLoggedIn || st.biliJct.isBlank()) return@withContext Result.failure(IllegalStateException("请先扫码登录再投币"))
    ensureBootstrap()
    val clamped = multiply.coerceIn(1, 2)
    runCatching {
        val body = FormBody.Builder()
            .add("aid", aid.toString())
            .add("multiply", clamped.toString())
            .add("select_like", if (selectLike) "1" else "0")
            .add("csrf", st.biliJct)
            .build()
        httpClient.newCall(baseReq("https://api.bilibili.com/x/web-interface/coin/add").post(body).build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val obj = JSONObject(resp.body?.string().orEmpty())
            val code = obj.optInt("code", -1)
            when (code) {
                0 -> if (selectLike) "已投 $clamped 枚硬币并点赞" else "已投 $clamped 枚硬币"
                -104 -> error("硬币余额不足")
                34005 -> error("该视频投币已达上限（最多 2 枚）")
                -101 -> error("请先扫码登录")
                else -> error(obj.optString("message").ifBlank { "投币失败 ($code)" })
            }
        }
    }
}

suspend fun BiliApiClient.fetchFavFoldersForVideo(aid: Long): Result<List<BiliFavFolderWithState>> = withContext(Dispatchers.IO) {
    val st = prefs.settings.value
    if (!st.isLoggedIn || st.dedeUserId.isBlank()) return@withContext Result.failure(IllegalStateException("请先扫码登录查看收藏夹"))
    ensureBootstrap()
    runCatching {
        val url = "https://api.bilibili.com/x/v3/fav/folder/created/list-all?up_mid=${st.dedeUserId}&type=2&rid=$aid"
        httpClient.newCall(baseReq(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val root = JSONObject(resp.body?.string().orEmpty())
            if (root.optInt("code", -1) != 0) error(root.optString("message").ifBlank { "获取收藏夹失败" })
            val arr = root.optJSONObject("data")?.optJSONArray("list") ?: return@use emptyList()
            val out = ArrayList<BiliFavFolderWithState>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optLong("id", 0L)
                if (id > 0L) {
                    out.add(BiliFavFolderWithState(
                        id = id,
                        title = o.optString("title").ifBlank { "收藏夹" },
                        mediaCount = o.optInt("media_count", 0),
                        isFavoured = o.optInt("fav_state", 0) == 1
                    ))
                }
            }
            out
        }
    }
}

suspend fun BiliApiClient.updateVideoFavorites(aid: Long, addIds: List<Long>, delIds: List<Long>): Result<Boolean> = withContext(Dispatchers.IO) {
    val st = prefs.settings.value
    if (!st.isLoggedIn || st.biliJct.isBlank()) return@withContext Result.failure(IllegalStateException("请先扫码登录"))
    ensureBootstrap()
    runCatching {
        val fb = FormBody.Builder()
            .add("rid", aid.toString())
            .add("type", "2")
            .add("csrf", st.biliJct)
        if (addIds.isNotEmpty()) fb.add("add_media_ids", addIds.joinToString(","))
        if (delIds.isNotEmpty()) fb.add("del_media_ids", delIds.joinToString(","))
        httpClient.newCall(baseReq("https://api.bilibili.com/x/v3/fav/resource/deal").post(fb.build()).build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val obj = JSONObject(resp.body?.string().orEmpty())
            val code = obj.optInt("code", -1)
            if (code != 0) error(obj.optString("message").ifBlank { "收藏操作失败 ($code)" })
            true
        }
    }
}
