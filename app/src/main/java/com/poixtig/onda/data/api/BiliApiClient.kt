package com.poixtig.onda.data.api

import com.poixtig.onda.diag.OndaDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

import com.poixtig.onda.data.prefs.OndaPreferences
import okhttp3.OkHttpClient
import okhttp3.Request

class BiliApiClient(
    val httpClient: OkHttpClient,
    internal val prefs: OndaPreferences
) {
    companion object {
        fun isWbiRiskControl(httpCode: Int = 0, apiCode: Int = 0): Boolean =
            httpCode == 412 || apiCode == -352 || apiCode == -403 || apiCode == -412
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
        const val REFERER = "https://www.bilibili.com/"

        internal fun parseCountText(raw: Any?): Long {
            if (raw == null || raw === JSONObject.NULL) return 0L
            if (raw is Number) return raw.toLong().coerceAtLeast(0L)
            val s = raw.toString().trim().replace(",", "")
            if (s.isEmpty() || s == "-" || s == "--" || s.equals("null", ignoreCase = true)) return 0L
            return when {
                s.endsWith("亿") || s.endsWith("億") ->
                    (s.dropLast(1).trim().toDoubleOrNull()?.times(100_000_000.0)?.toLong() ?: 0L).coerceAtLeast(0L)
                s.endsWith("万") || s.endsWith("萬") ->
                    (s.dropLast(1).trim().toDoubleOrNull()?.times(10_000.0)?.toLong() ?: 0L).coerceAtLeast(0L)
                s.endsWith("千") ->
                    (s.dropLast(1).trim().toDoubleOrNull()?.times(1_000.0)?.toLong() ?: 0L).coerceAtLeast(0L)
                else -> (s.toLongOrNull() ?: s.toDoubleOrNull()?.toLong() ?: 0L).coerceAtLeast(0L)
            }
        }
    }

    internal fun baseReq(url: String): Request.Builder {
        val ck = prefs.settings.value.buildCookieHeader()
        val b = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Referer", REFERER)
            .header("Origin", "https://www.bilibili.com")
            .header("Accept", "application/json, text/plain, */*")
        if (ck.isNotBlank()) b.header("Cookie", ck)
        return b
    }

    suspend fun ensureBootstrap() = withContext(Dispatchers.IO) {
        val st = prefs.settings.value
        if (st.buvid3.isBlank() || st.buvid4.isBlank()) {
            runCatching {
                val req = baseReq("https://api.bilibili.com/x/frontend/finger/spi").get().build()
                httpClient.newCall(req).execute().use { resp ->
                    val data = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")
                    val b3 = data?.optString("b_3").orEmpty()
                    val b4 = data?.optString("b_4").orEmpty()
                    if (b3.isNotBlank()) {
                        prefs.update { it.copy(buvid3 = b3, buvid4 = b4) }
                        OndaDiagnostics.log("BiliApi", "SPI buvid initialized")
                    }
                }
            }
        }
        if (!BiliWbiSigner.hasValidKey()) {
            fetchNavWbiKeys()
        }
    }

    @Volatile private var lastWbiRiskRefreshMs: Long = 0L

    private fun fetchNavWbiKeys(): Boolean = runCatching {
        val req = baseReq("https://api.bilibili.com/x/web-interface/nav").get().build()
        httpClient.newCall(req).execute().use { resp ->
            val data = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")
            val wbi = data?.optJSONObject("wbi_img")
            if (wbi != null) {
                BiliWbiSigner.updateKeys(wbi.optString("img_url"), wbi.optString("sub_url"))
                OndaDiagnostics.log("BiliApi", "WBI keys refreshed")
            }
            val uname = data?.optString("uname").orEmpty()
            if (uname.isNotBlank()) prefs.update { it.copy(nickname = uname) }
            BiliWbiSigner.hasValidKey()
        }
    }.getOrDefault(false)

    suspend fun refreshWbiOnRiskControl(httpCode: Int = 0, apiCode: Int = 0): Boolean = withContext(Dispatchers.IO) {
        if (!isWbiRiskControl(httpCode, apiCode)) return@withContext false
        val now = System.currentTimeMillis()
        if (now - lastWbiRiskRefreshMs < 15_000L && BiliWbiSigner.hasValidKey()) return@withContext true
        lastWbiRiskRefreshMs = now
        BiliWbiSigner.invalidate()
        val ok = fetchNavWbiKeys()
        OndaDiagnostics.log("BiliApi", "WBI risk-control recovery http=$httpCode api=$apiCode ok=$ok")
        ok
    }

    internal fun avToBv(aid: Long): String {
        if (aid <= 0L) return ""
        val table = "FcwAPNKTMug3GV5Lj7EJnHpWsx4tb8haYeviqBz6rkCy12mUSDQX9RdoZf"
        val xorCode = 23442827791579L
        val maxAid = 1L shl 51
        val chars = charArrayOf('B', 'V', '1', '0', '0', '0', '0', '0', '0', '0', '0', '0')
        var tmp = (maxAid or aid) xor xorCode
        var idx = 11
        while (tmp > 0L && idx >= 3) {
            chars[idx] = table[(tmp % 58L).toInt()]
            tmp /= 58L
            idx--
        }
        val t1 = chars[3]; chars[3] = chars[9]; chars[9] = t1
        val t2 = chars[4]; chars[4] = chars[7]; chars[7] = t2
        return String(chars)
    }

    internal fun parseDurationStr(s: String): Long {
        val parts = s.trim().split(":")
        return when (parts.size) {
            2 -> (parts[0].toLongOrNull() ?: 0L) * 60L + (parts[1].toLongOrNull() ?: 0L)
            3 -> (parts[0].toLongOrNull() ?: 0L) * 3600L + (parts[1].toLongOrNull() ?: 0L) * 60L + (parts[2].toLongOrNull() ?: 0L)
            else -> s.toLongOrNull() ?: 0L
        }
    }

    internal fun parseStandardVideoArray(arr: org.json.JSONArray): List<BiliVideoCard> {
        val out = ArrayList<BiliVideoCard>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val bvid = o.optString("bvid")
            if (bvid.isBlank()) continue
            val owner = o.optJSONObject("owner")
            val stat = o.optJSONObject("stat")
            val viewCnt = parseCountText(stat?.opt("view")).let { if (it > 0L) it else parseCountText(o.opt("play")) }
            val dmCnt = parseCountText(stat?.opt("danmaku")).let { if (it > 0L) it else parseCountText(o.opt("video_review")) }
            out.add(BiliVideoCard(
                bvid = bvid,
                aid = o.optLong("aid", 0L),
                cid = o.optLong("cid", 0L),
                title = o.optString("title").cleanHtml(),
                coverUrl = o.optString("pic").fixHttps(),
                authorName = owner?.optString("name").orEmpty().ifBlank { o.optString("author") },
                authorMid = owner?.optLong("mid", 0L) ?: o.optLong("mid", 0L),
                durationSec = o.optLong("duration", 0L).let { if (it > 0L) it else parseDurationStr(o.optString("duration")) },
                viewCount = viewCnt,
                danmakuCount = dmCnt,
                pubDate = o.optLong("pubdate", 0L)
            ))
        }
        return out
    }

    internal fun jsonStrList(arr: org.json.JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optString(i)
            if (s.startsWith("http")) out.add(s)
        }
        return out
    }


    internal fun appendLockedQualities(data: JSONObject, out: MutableList<BiliStreamOption>) {
        val existingQns = out.map { it.qn }.toHashSet()
        val labelMap = HashMap<Int, String>()
        val sf = data.optJSONArray("support_formats")
        if (sf != null) {
            for (i in 0 until sf.length()) {
                val obj = sf.optJSONObject(i) ?: continue
                val q = obj.optInt("quality", 0)
                val desc = obj.optString("new_description").ifBlank { obj.optString("display_desc") }
                if (q > 0 && desc.isNotBlank()) labelMap[q] = desc
            }
        }
        val aq = data.optJSONArray("accept_quality")
        val ad = data.optJSONArray("accept_description")
        if (aq != null) {
            for (i in 0 until aq.length()) {
                val q = aq.optInt(i, 0)
                if (q <= 0 || q in existingQns) continue
                val desc = labelMap[q] ?: ad?.optString(i)?.takeIf { it.isNotBlank() } ?: qnLabel(q)
                val tag = if (q >= 112) "大会员" else if (q == 80) "需登录" else ""
                if (tag.isNotBlank()) {
                    existingQns.add(q)
                    out.add(BiliStreamOption(
                        qn = q,
                        label = desc,
                        videoUrl = "",
                        backupVideoUrls = emptyList(),
                        audioUrl = "",
                        backupAudioUrls = emptyList(),
                        codecId = 0,
                        isLocked = true,
                        lockTag = tag
                    ))
                }
            }
        }
        out.sortByDescending { it.qn }
    }

    internal fun qnLabel(qn: Int): String = when (qn) {
        127 -> "8K 超高清"
        126 -> "杜比视界"
        125 -> "HDR 真彩"
        120 -> "4K 超清"
        116 -> "1080P 60帧"
        112 -> "1080P 高码率"
        80 -> "1080P 高清"
        64 -> "720P 高清"
        32 -> "480P 清晰"
        16 -> "360P 流畅"
        else -> "${qn}P"
    }

    internal fun parseDurationText(txt: String): Long {
        val parts = txt.split(":").mapNotNull { it.toLongOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> 0L
        }
    }

    internal fun String.cleanHtml(): String = this.replace(Regex("<[^>]+>"), "").replace("&amp;", "&").replace("&quot;", "\u0022").replace("&lt;", "<").replace("&gt;", ">").trim()

    /** 个人追番 (type=1) / 追剧 (type=2) 列表 */
    internal fun String.fixHttps(): String = when {
        startsWith("//") -> "https:$this"
        startsWith("http://") -> replaceFirst("http://", "https://")
        else -> this
    }

    internal fun rankCdnUrls(primary: String, backups: List<String>): List<String> {
        val all = (listOf(primary) + backups).filter { it.startsWith("http") }.distinct()
        if (all.size <= 1) return all
        fun score(u: String): Int {
            val h = u.lowercase()
            return when {
                h.contains("mcdn.bilivideo") || h.contains("szbdyd.com") || h.contains("pcdn") -> 3
                h.contains("upos-sz-mirror") || h.contains("upos-hz-mirror") -> 0
                h.contains("bilivideo.com") -> 1
                else -> 2
            }
        }
        return all.sortedBy { score(it) }
    }

}
