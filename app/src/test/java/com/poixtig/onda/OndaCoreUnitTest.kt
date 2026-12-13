package com.poixtig.onda

import com.poixtig.onda.data.api.BiliPlayerExtras
import com.poixtig.onda.data.api.BiliSubtitleCue
import com.poixtig.onda.data.api.BiliWbiSigner
import com.poixtig.onda.diag.OndaDiagnostics
import com.poixtig.onda.player.BiliLiveDanmakuClient
import com.poixtig.onda.player.OndaCdnHealthTracker
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OndaCoreUnitTest {
    @Test
    fun subtitleBinarySearchFindsExactCueAndGaps() {
        val cues = listOf(
            BiliSubtitleCue(1_000L, 3_000L, "第一句字幕"),
            BiliSubtitleCue(4_000L, 6_500L, "第二句字幕"),
            BiliSubtitleCue(10_000L, 12_000L, "第三句字幕")
        )
        assertNull(BiliPlayerExtras.findActiveCue(cues, 500L))
        assertEquals("第一句字幕", BiliPlayerExtras.findActiveCue(cues, 1_000L))
        assertEquals("第一句字幕", BiliPlayerExtras.findActiveCue(cues, 2_500L))
        assertNull(BiliPlayerExtras.findActiveCue(cues, 3_500L))
        assertEquals("第二句字幕", BiliPlayerExtras.findActiveCue(cues, 6_500L))
        assertEquals("第三句字幕", BiliPlayerExtras.findActiveCue(cues, 11_000L))
        assertNull(BiliPlayerExtras.findActiveCue(cues, 15_000L))
    }

    @Test
    fun wbiSignerProducesValidSignedQuery() {
        BiliWbiSigner.updateKeys(
            "https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png",
            "https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"
        )
        assertTrue(BiliWbiSigner.hasValidKey())
        val q = BiliWbiSigner.signQuery(mapOf("bvid" to "BV1xx411c7mD", "cid" to "12345"))
        assertTrue(q.contains("bvid=BV1xx411c7mD"))
        assertTrue(q.contains("cid=12345"))
        assertTrue(q.contains("wts="))
        assertTrue(q.contains("w_rid="))
    }

    @Test
    fun qoeSummaryAggregatesPlaybackAndMaskMetrics() {
        val logs = listOf(
            "12:00:01.000 [Player][main] Start qn=120 codec=12 durl=false",
            "12:00:02.000 [WebMask][io] Found mask cid=123 fps=15 wbi=true",
            "12:00:05.000 [SponsorBlock][io] Found 2 sponsor segs for BV123",
            "12:00:08.000 [Player][main] Error ERROR_CODE_IO_NETWORK_CONNECTION_FAILED"
        )
        val summary = OndaDiagnostics.computeQoeSummary(logs)
        assertTrue(summary.contains("starts=1"))
        assertTrue(summary.contains("errors=1"))
        assertTrue(summary.contains("webMasks=1"))
        assertTrue(summary.contains("sponsorHits=1"))
    }

    @Test
    fun cdnHealthTrackerDemotesFailedHostAndClassifiesDecodeVsNetworkErrors() {
        OndaCdnHealthTracker.reset()
        val u1 = "https://upos-sz-bad.bilivideo.com/stream.m4s"
        val u2 = "https://upos-sz-good.bilivideo.com/stream.m4s"
        val t0 = 2_000_000L

        assertEquals(listOf(u1, u2), OndaCdnHealthTracker.rankUrls(listOf(u1, u2), t0))
        OndaCdnHealthTracker.recordFailure(u1, t0)
        assertEquals(listOf(u2, u1), OndaCdnHealthTracker.rankUrls(listOf(u1, u2), t0 + 1_000L))
        assertEquals(listOf(u1, u2), OndaCdnHealthTracker.rankUrls(listOf(u1, u2), t0 + OndaCdnHealthTracker.PENALTY_TTL_MS + 1L))

        OndaCdnHealthTracker.recordFailure(u1, t0)
        OndaCdnHealthTracker.recordSuccess(u1)
        assertEquals(0, OndaCdnHealthTracker.penaltyScore(u1, t0 + 500L))

        assertTrue(OndaCdnHealthTracker.isDecodeError("ERROR_CODE_DECODING_FAILED | MediaCodecVideoRenderer"))
        assertTrue(OndaCdnHealthTracker.isDecodeError("ERROR_CODE_AUDIO_TRACK_INIT_FAILED"))
        assertFalse(OndaCdnHealthTracker.isDecodeError("ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT"))
        assertFalse(OndaCdnHealthTracker.isDecodeError("ERROR_CODE_IO_BAD_HTTP_STATUS"))
        OndaCdnHealthTracker.reset()
    }

    @Test
    fun liveDanmakuParserDecodesRawAndZlibCompressedDanmuPackets() {
        val json = """{"cmd":"DANMU_MSG","info":[[0,1,25,16777215],"666666",[123,"测试观众"]]}"""
        val rawPkt = BiliLiveDanmakuClient.buildPacket(5, json.toByteArray(Charsets.UTF_8), protoVer = 0)
        val parsedRaw = BiliLiveDanmakuClient.extractJsonPayloads(rawPkt)
        assertEquals(1, parsedRaw.size)
        assertTrue(parsedRaw[0].contains("666666"))
        assertTrue(parsedRaw[0].contains("测试观众"))

        val deflater = java.util.zip.Deflater()
        deflater.setInput(rawPkt)
        deflater.finish()
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            if (n > 0) out.write(buf, 0, n)
        }
        deflater.end()
        val zlibPkt = BiliLiveDanmakuClient.buildPacket(5, out.toByteArray(), protoVer = 2)
        val parsedZlib = BiliLiveDanmakuClient.extractJsonPayloads(zlibPkt)
        assertEquals(1, parsedZlib.size)
        assertTrue(parsedZlib[0].contains("666666"))
    }

    @Test
    fun switchVideoByDirectionHonorsNormalAndUpBingeOrder() {
        val cards = listOf(
            com.poixtig.onda.data.api.BiliVideoCard(bvid = "BV1", title = "V1", coverUrl = "", authorName = "UP"),
            com.poixtig.onda.data.api.BiliVideoCard(bvid = "BV2", title = "V2", coverUrl = "", authorName = "UP"),
            com.poixtig.onda.data.api.BiliVideoCard(bvid = "BV3", title = "V3", coverUrl = "", authorName = "UP")
        )
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val ui = com.poixtig.onda.ui.player.OndaPlayerUiState(cards, 1, scope)
        val normalSettings = com.poixtig.onda.data.prefs.OndaSettings(
            upBingeMode = com.poixtig.onda.data.prefs.UpBingeMode.ASCENDING
        )

        com.poixtig.onda.ui.player.switchVideoByDirection(next = true, ui = ui, settings = normalSettings, fromUpSpace = false)
        assertEquals(2, ui.currentIdx)
        com.poixtig.onda.ui.player.switchVideoByDirection(next = false, ui = ui, settings = normalSettings, fromUpSpace = false)
        assertEquals(1, ui.currentIdx)

        com.poixtig.onda.ui.player.switchVideoByDirection(next = true, ui = ui, settings = normalSettings, fromUpSpace = true)
        assertEquals(0, ui.currentIdx)
    }
}
