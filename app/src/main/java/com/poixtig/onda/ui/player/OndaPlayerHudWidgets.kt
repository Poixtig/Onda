package com.poixtig.onda.ui.player

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.request.ImageRequest
import com.poixtig.onda.data.api.BiliVideoshotInfo
import kotlinx.coroutines.delay
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val ClockTimeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)

@Composable
internal fun OndaPlayerClockCapsule(modifier: Modifier = Modifier) {
    var timeText by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        while (true) {
            timeText = LocalTime.now().format(ClockTimeFormatter)
            val nowMs = System.currentTimeMillis()
            val delayMs = (60_000L - (nowMs % 60_000L) + 100L).coerceIn(1_000L, 60_100L)
            delay(delayMs)
        }
    }
    if (timeText.isNotBlank()) {
        Box(
            modifier
                .background(Color(0x660B0E14), RoundedCornerShape(999.dp))
                .border(0.75.dp, Color(0x28FFFFFF), RoundedCornerShape(999.dp))
                .padding(horizontal = 12.dp, vertical = 4.dp)
        ) {
            Text(timeText, color = Color(0xCCFFFFFF), fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
internal fun OndaVideoshotPreviewBox(
    info: BiliVideoshotInfo,
    posMs: Long,
    durationMs: Long
) {
    if (info.images.isEmpty() || info.imgXLen <= 0 || info.imgYLen <= 0) return
    val ctx = LocalContext.current
    val perSheet = (info.imgXLen * info.imgYLen).coerceAtLeast(1)
    val sec = (posMs / 1000L).toInt().coerceAtLeast(0)
    val frameIdx = if (info.indexSec.isNotEmpty()) {
        var lo = 0
        var hi = info.indexSec.lastIndex
        var best = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (info.indexSec[mid] <= sec) {
                best = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        best
    } else {
        val totalFrames = (info.images.size * perSheet).coerceAtLeast(1)
        val ratio = (posMs.toFloat() / durationMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 0.999f)
        (ratio * totalFrames).toInt().coerceIn(0, totalFrames - 1)
    }
    val sheetIdx = (frameIdx / perSheet).coerceIn(0, info.images.lastIndex)
    val inSheet = frameIdx % perSheet
    val row = inSheet / info.imgXLen
    val col = inSheet % info.imgXLen
    val sheetUrl = info.images[sheetIdx]

    var sheetBitmap by remember(sheetUrl) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    LaunchedEffect(sheetUrl) {
        val loader = coil.Coil.imageLoader(ctx)
        val req = coil.request.ImageRequest.Builder(ctx)
            .data(sheetUrl)
            .size(coil.size.Size.ORIGINAL)
            .addHeader("Referer", "https://www.bilibili.com/")
            .bitmapConfig(android.graphics.Bitmap.Config.RGB_565)
            .allowHardware(false)
            .build()
        val res = loader.execute(req)
        val bmp = (res.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
        if (bmp != null) sheetBitmap = bmp.asImageBitmap()
    }
    val bmp = sheetBitmap ?: return
    val cellW = (bmp.width / info.imgXLen.coerceAtLeast(1)).coerceAtLeast(1)
    val cellH = (bmp.height / info.imgYLen.coerceAtLeast(1)).coerceAtLeast(1)
    val srcX = (col * cellW).coerceIn(0, (bmp.width - cellW).coerceAtLeast(0))
    val srcY = (row * cellH).coerceIn(0, (bmp.height - cellH).coerceAtLeast(0))

    Box(
        Modifier
            .width(192.dp)
            .height(108.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xCC0B0E14))
            .border(1.2.dp, Color(0x55FFFFFF), RoundedCornerShape(12.dp))
    ) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            drawImage(
                image = bmp,
                srcOffset = androidx.compose.ui.unit.IntOffset(srcX, srcY),
                srcSize = androidx.compose.ui.unit.IntSize(cellW, cellH),
                dstOffset = androidx.compose.ui.unit.IntOffset.Zero,
                dstSize = androidx.compose.ui.unit.IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1))
            )
        }
    }
}
