package com.poixtig.onda.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.poixtig.onda.ui.theme.LocalOndaPalette
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val PUB_DATE_MD_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd", Locale.US)
private val PUB_DATE_YMD_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)

fun formatPubDate(sec: Long): String {
    if (sec <= 0L) return ""
    val nowSec = System.currentTimeMillis() / 1000L
    val diff = (nowSec - sec).coerceAtLeast(0L)
    return when {
        diff < 60L -> "刚刚"
        diff < 3600L -> "${diff / 60L}分钟前"
        diff < 86400L -> "${diff / 3600L}小时前"
        diff < 172800L -> "昨天"
        diff < 604800L -> "${diff / 86400L}天前"
        else -> runCatching {
            val zone = ZoneId.systemDefault()
            val nowYear = ZonedDateTime.ofInstant(Instant.ofEpochSecond(nowSec), zone).year
            val dt = ZonedDateTime.ofInstant(Instant.ofEpochSecond(sec), zone)
            val fmt = if (dt.year == nowYear) PUB_DATE_MD_FMT else PUB_DATE_YMD_FMT
            dt.format(fmt)
        }.getOrDefault("")
    }
}


fun formatOndaStatCount(count: Long): String = when {
    count <= 0L -> ""
    count >= 100_000_000L -> String.format(Locale.US, "%.1f亿", count / 100_000_000.0)
    count >= 10_000L -> String.format(Locale.US, "%.1f万", count / 10_000.0)
    else -> count.toString()
}

fun formatOndaDuration(sec: Long): String {
    if (sec <= 0L) return ""
    val h = sec / 3600L
    val m = (sec % 3600L) / 60L
    val s = sec % 60L
    return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%02d:%02d", m, s)
}

/** Bilibili-style bottom stat bar for video cards: [PlayIcon count] [DanmakuIcon count] ... [Duration] */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaVideoStatBar(
    viewCount: Long,
    danmakuCount: Long,
    durationSec: Long,
    progressSec: Long = 0L,
    modifier: Modifier = Modifier
) {
    val p = LocalOndaPalette.current
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (viewCount > 0L) {
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Canvas(Modifier.size(12.dp)) {
                        val s = size.minDimension / 24f
                        drawRoundRect(
                            color = Color(0xEEFFFFFF),
                            topLeft = Offset(2f * s, 4.5f * s),
                            size = Size(20f * s, 15f * s),
                            cornerRadius = CornerRadius(4f * s, 4f * s),
                            style = Stroke(width = 2.0f * s)
                        )
                        val tri = Path().apply {
                            moveTo(9.8f * s, 8.6f * s)
                            lineTo(16.2f * s, 12f * s)
                            lineTo(9.8f * s, 15.4f * s)
                            close()
                        }
                        drawPath(tri, color = Color(0xEEFFFFFF))
                    }
                    Text(formatOndaStatCount(viewCount), color = Color(0xF2FFFFFF), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
            if (viewCount > 0L || danmakuCount > 0L) {
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Canvas(Modifier.size(12.dp)) {
                        val s = size.minDimension / 24f
                        drawRoundRect(
                            color = Color(0xEEFFFFFF),
                            topLeft = Offset(2f * s, 4.5f * s),
                            size = Size(20f * s, 15f * s),
                            cornerRadius = CornerRadius(4f * s, 4f * s),
                            style = Stroke(width = 2.0f * s)
                        )
                        drawLine(Color(0xEEFFFFFF), Offset(6f * s, 9.5f * s), Offset(13.5f * s, 9.5f * s), strokeWidth = 2.0f * s, cap = StrokeCap.Round)
                        drawLine(Color(0xEEFFFFFF), Offset(16f * s, 9.5f * s), Offset(18f * s, 9.5f * s), strokeWidth = 2.0f * s, cap = StrokeCap.Round)
                        drawLine(Color(0xEEFFFFFF), Offset(6f * s, 14.5f * s), Offset(9.5f * s, 14.5f * s), strokeWidth = 2.0f * s, cap = StrokeCap.Round)
                        drawLine(Color(0xEEFFFFFF), Offset(12f * s, 14.5f * s), Offset(18f * s, 14.5f * s), strokeWidth = 2.0f * s, cap = StrokeCap.Round)
                    }
                    Text(
                        if (danmakuCount > 0L) formatOndaStatCount(danmakuCount) else "0",
                        color = Color(0xF2FFFFFF),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
        if (durationSec > 0L) {
            val isDone = progressSec > 0L && progressSec >= (durationSec * 0.95).toLong()
            Text(
                if (isDone) "已看完" else formatOndaDuration(durationSec),
                color = if (isDone) p.pink else Color(0xFFE4E7ED),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

/** Bilibili-style bottom stat bar for live cards: [EyeIcon watchedCount] [ThumbIcon likeCount] */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaLiveStatBar(
    watchedCount: Long,
    viewCount: Long,
    likeCount: Long,
    modifier: Modifier = Modifier
) {
    val shownWatched = if (watchedCount > 0L) watchedCount else viewCount
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (shownWatched > 0L) {
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(12.5.dp)) {
                    val s = size.minDimension / 24f
                    val eye = Path().apply {
                        moveTo(2f * s, 12f * s)
                        quadraticTo(12f * s, 4f * s, 22f * s, 12f * s)
                        quadraticTo(12f * s, 20f * s, 2f * s, 12f * s)
                        close()
                    }
                    drawPath(eye, color = Color(0xF2FFFFFF), style = Stroke(width = 2.0f * s, join = StrokeJoin.Round))
                    drawCircle(Color(0xF2FFFFFF), radius = 2.8f * s, center = Offset(12f * s, 12f * s))
                }
                Text(formatOndaStatCount(shownWatched), color = Color(0xF2FFFFFF), fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }
        if (likeCount > 0L) {
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(12.dp)) {
                    val s = size.minDimension / 24f
                    val thumb = Path().apply {
                        moveTo(8.5f * s, 10.5f * s)
                        lineTo(12.2f * s, 4.5f * s)
                        quadraticTo(13.2f * s, 3f * s, 14.8f * s, 3.8f * s)
                        quadraticTo(16f * s, 4.5f * s, 15.2f * s, 9.2f * s)
                        lineTo(19.2f * s, 9.2f * s)
                        quadraticTo(21.4f * s, 9.2f * s, 20.8f * s, 12f * s)
                        lineTo(19.4f * s, 18.2f * s)
                        quadraticTo(18.8f * s, 20.2f * s, 16.6f * s, 20.2f * s)
                        lineTo(8.5f * s, 20.2f * s)
                        close()
                    }
                    drawPath(thumb, color = Color(0xF2FFFFFF), style = Stroke(width = 1.9f * s, join = StrokeJoin.Round))
                    drawRoundRect(
                        color = Color(0xF2FFFFFF),
                        topLeft = Offset(3.2f * s, 10.5f * s),
                        size = Size(3.4f * s, 9.7f * s),
                        cornerRadius = CornerRadius(1.2f * s, 1.2f * s),
                        style = Stroke(width = 1.9f * s)
                    )
                }
                Text(formatOndaStatCount(likeCount), color = Color(0xF2FFFFFF), fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}
