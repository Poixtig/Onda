package com.poixtig.onda.ui.components

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale

object OndaPinyinEngine {
    @Volatile
    private var loaded = false
    @Volatile
    private var t9Loaded = false

    private val exactMap = HashMap<String, Array<String>>(20000)
    private val t9ExactMap = HashMap<String, Array<String>>(16000)
    private val sortedPinyins = ArrayList<String>(20000)

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val ok = runCatching {
                val tempExact = HashMap<String, Array<String>>(20000)
                context.assets.open("pinyin_dict.txt").use { stream ->
                    BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).useLines { lines ->
                        lines.forEach { line ->
                            val tab = line.indexOf('\t')
                            if (tab <= 0) return@forEach
                            val py = line.substring(0, tab).lowercase(Locale.ROOT)
                            val rawWords = line.substring(tab + 1).split(',')
                            val words = ArrayList<String>(rawWords.size)
                            for (w in rawWords) {
                                if (w.isNotBlank()) words.add(w)
                            }
                            if (words.isEmpty()) return@forEach
                            val prev = tempExact[py]
                            if (prev == null) {
                                tempExact[py] = words.toTypedArray()
                            } else {
                                val merged = LinkedHashSet<String>(prev.size + words.size)
                                merged.addAll(prev)
                                merged.addAll(words)
                                tempExact[py] = merged.toTypedArray()
                            }
                        }
                    }
                }
                exactMap.clear()
                exactMap.putAll(tempExact)
                sortedPinyins.clear()
                sortedPinyins.addAll(tempExact.keys)
                sortedPinyins.sort()
                t9Loaded = false
                t9ExactMap.clear()
                true
            }.getOrDefault(false)
            if (ok) loaded = true
        }
    }

    private fun ensureT9Loaded() {
        if (t9Loaded) return
        synchronized(this) {
            if (t9Loaded) return
            val tmp = HashMap<String, MutableList<String>>(16000)
            for (py in sortedPinyins) {
                val t9 = toT9Digits(py)
                if (t9.isEmpty()) continue
                val words = exactMap[py] ?: continue
                val bucket = tmp.getOrPut(t9) { ArrayList(6) }
                for (w in words) {
                    if (bucket.size >= 16) break
                    if (w !in bucket) bucket.add(w)
                }
            }
            t9ExactMap.clear()
            for ((k, v) in tmp) t9ExactMap[k] = v.toTypedArray()
            t9Loaded = true
        }
    }

    private fun toT9Digits(py: String): String {
        val sb = StringBuilder(py.length)
        for (c in py) {
            val d = when (c.lowercaseChar()) {
                'a', 'b', 'c' -> '2'
                'd', 'e', 'f' -> '3'
                'g', 'h', 'i' -> '4'
                'j', 'k', 'l' -> '5'
                'm', 'n', 'o' -> '6'
                'p', 'q', 'r', 's' -> '7'
                't', 'u', 'v' -> '8'
                'w', 'x', 'y', 'z' -> '9'
                else -> return ""
            }
            sb.append(d)
        }
        return sb.toString()
    }

    /**
     * Returns ordered Chinese candidate words & characters for either QWERTY pinyin (e.g. "fanren")
     * or T9 digits (e.g. "326736"), combining exact phrase matches, prefix completions, and
     * single-syllable fallback so users can compose any Chinese query word-by-word.
     */
    fun lookupCandidates(context: Context, input: String, isT9: Boolean, limit: Int = 24): List<String> {
        val clean = input.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return emptyList()
        ensureLoaded(context)
        if (!loaded) return emptyList()

        val out = LinkedHashSet<String>(limit)

        if (isT9) {
            ensureT9Loaded()
            // 1. Exact T9 phrase/char matches
            t9ExactMap[clean]?.forEach { if (out.size < limit) out.add(it) }

            // 2. Decoded pinyin syllables from T9 digits -> exact & prefix matches
            val decodedPys = decodeT9PinyinCandidates(clean, limit = 6)
            for (py in decodedPys) {
                exactMap[py]?.forEach { if (out.size < limit) out.add(it) }
            }
            // 3. Prefix T9 matches (so partial typing like "32673" already suggests "凡人")
            if (out.size < limit && clean.length >= 2) {
                for (py in sortedPinyins) {
                    if (out.size >= limit) break
                    if (py.length > clean.length && toT9Digits(py.substring(0, clean.length)) == clean) {
                        exactMap[py]?.take(2)?.forEach { if (out.size < limit) out.add(it) }
                    }
                }
            }
            // 4. Leading syllable fallback so user can pick the first character cleanly
            if (out.size < limit && clean.length >= 2) {
                for (len in minOf(5, clean.length - 1) downTo 1) {
                    t9ExactMap[clean.substring(0, len)]?.take(6)?.forEach {
                        if (out.size < limit) out.add(it)
                    }
                    if (out.size >= limit) break
                }
            }
            return out.toList()
        } else {
            // Full QWERTY Pinyin mode
            // 1. Exact matches (phrases & single chars)
            exactMap[clean]?.forEach { if (out.size < limit) out.add(it) }

            // 2. Binary-search prefix matches (e.g. "heishenhua" -> "黑神话悟空")
            if (out.size < limit) {
                var idx = sortedPinyins.binarySearch(clean)
                if (idx < 0) idx = -idx - 1
                var scanned = 0
                while (idx < sortedPinyins.size && scanned < 40 && out.size < limit) {
                    val py = sortedPinyins[idx]
                    if (!py.startsWith(clean)) break
                    if (py != clean) {
                        exactMap[py]?.take(3)?.forEach { if (out.size < limit) out.add(it) }
                    }
                    idx++
                    scanned++
                }
            }

            // 3. Longest leading-syllable fallback (e.g. "fanrenz" -> "凡" / "犯")
            if (out.size < limit && clean.length >= 2) {
                for (len in minOf(6, clean.length - 1) downTo 1) {
                    exactMap[clean.substring(0, len)]?.take(8)?.forEach {
                        if (out.size < limit) out.add(it)
                    }
                    if (out.size >= limit) break
                }
            }
            return out.toList()
        }
    }
}
