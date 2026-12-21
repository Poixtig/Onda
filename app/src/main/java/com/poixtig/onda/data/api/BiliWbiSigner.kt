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

    private val FILTER_REGEX = Regex("[!'()*]")
    private val HEX_CHARS = "0123456789abcdef".toCharArray()
    private data class KeySnapshot(val mixinKey: String, val updatedAtMs: Long)
    private val EMPTY = KeySnapshot("", 0L)

    @Volatile private var snapshot: KeySnapshot = EMPTY

    fun hasValidKey(): Boolean {
        val s = snapshot
        return s.mixinKey.length == 32 && (System.currentTimeMillis() - s.updatedAtMs) < 6L * 3600_000L
    }

    fun invalidate() {
        snapshot = EMPTY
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
        snapshot = KeySnapshot(sb.toString(), System.currentTimeMillis())
    }

    fun signQuery(params: Map<String, String>, nowSec: Long = System.currentTimeMillis() / 1000L): String {
        val sorted = params.toSortedMap()
        sorted["wts"] = nowSec.toString()
        val encodedPairs = sorted.entries.joinToString("&") { (k, v) ->
            val cleanV = FILTER_REGEX.replace(v, "")
            "${encode(k)}=${encode(cleanV)}"
        }
        val key = snapshot.mixinKey
        if (key.length != 32) return encodedPairs
        val wRid = md5(encodedPairs + key)
        return "$encodedPairs&w_rid=$wRid"
    }

    private fun encode(s: String): String =
        URLEncoder.encode(s, "UTF-8").replace("+", "%20").replace("%7E", "~")

    private fun md5(input: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = HEX_CHARS[v ushr 4]
            out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(out)
    }
}
