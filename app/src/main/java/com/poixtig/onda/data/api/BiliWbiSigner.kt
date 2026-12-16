package com.poixtig.onda.data.api

import java.net.URLEncoder
import java.security.MessageDigest

object BiliWbiSigner {
    private val MIXIN_KEY_ENC_TAB = intArrayOf(
        46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35,
        27, 43, 5, 49, 33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13,
        37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
        22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36, 20, 34, 44, 52
    )

    @Volatile private var mixinKey: String = ""
    @Volatile private var updatedAtMs: Long = 0L

    fun hasValidKey(): Boolean = mixinKey.length == 32 && (System.currentTimeMillis() - updatedAtMs) < 6L * 3600_000L

    fun invalidate() {
        mixinKey = ""
        updatedAtMs = 0L
    }

    fun updateKeys(imgUrl: String, subUrl: String) {
        val imgKey = imgUrl.substringAfterLast("/").substringBefore(".")
        val subKey = subUrl.substringAfterLast("/").substringBefore(".")
        val raw = imgKey + subKey
        if (raw.length < 64) return
        val sb = StringBuilder(32)
        for (i in 0 until 32) {
            sb.append(raw[MIXIN_KEY_ENC_TAB[i]])
        }
        mixinKey = sb.toString()
        updatedAtMs = System.currentTimeMillis()
    }

    fun signQuery(params: Map<String, String>): String {
        val sorted = params.toMutableMap()
        sorted["wts"] = (System.currentTimeMillis() / 1000L).toString()
        val encodedPairs = sorted.toSortedMap().entries.joinToString("&") { (k, v) ->
            val cleanV = v.replace(Regex("[!'()*]"), "")
            "${encode(k)}=${encode(cleanV)}"
        }
        val key = mixinKey
        if (key.length != 32) return encodedPairs
        val wRid = md5(encodedPairs + key)
        return "$encodedPairs&w_rid=$wRid"
    }

    private fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun md5(input: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
