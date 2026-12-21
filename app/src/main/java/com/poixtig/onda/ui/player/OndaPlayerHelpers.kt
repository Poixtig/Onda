package com.poixtig.onda.ui.player

import com.poixtig.onda.data.api.BiliVideoCard

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val PlayerDateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)

internal fun formatTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%02d:%02d", m, s)
}

internal fun formatDate(sec: Long): String = runCatching {
    Instant.ofEpochSecond(sec).atZone(ZoneId.systemDefault()).format(PlayerDateFormatter)
}.getOrDefault("")

internal fun formatStat(v: Long): String = when {
    v >= 100_000_000L -> String.format(Locale.US, "%.1f亿", v / 100_000_000.0)
    v >= 10_000L -> String.format(Locale.US, "%.1f万", v / 10_000.0)
    else -> v.toString()
}

internal fun findNextNonDislikedIndex(
    queue: List<BiliVideoCard>,
    fromIdx: Int,
    disliked: Set<String>
): Int {
    for (i in (fromIdx + 1) until queue.size) {
        val bv = queue[i].bvid
        if (bv.isBlank() || bv !in disliked) return i
    }
    return -1
}

data class OndaExitTarget(
    val bvid: String = "",
    val liveRoomId: Long = 0L,
    val epId: Long = 0L
)
