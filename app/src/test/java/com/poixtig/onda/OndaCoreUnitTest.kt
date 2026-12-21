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

    @Test
    fun parseCountTextHandlesNumbersChineseUnitsAndEdgeCases() {
        assertEquals(0L, com.poixtig.onda.data.api.BiliApiClient.parseCountText(null))
        assertEquals(0L, com.poixtig.onda.data.api.BiliApiClient.parseCountText("-"))
        assertEquals(0L, com.poixtig.onda.data.api.BiliApiClient.parseCountText("--"))
        assertEquals(0L, com.poixtig.onda.data.api.BiliApiClient.parseCountText("invalid"))
        assertEquals(0L, com.poixtig.onda.data.api.BiliApiClient.parseCountText(-50))
        assertEquals(217L, com.poixtig.onda.data.api.BiliApiClient.parseCountText("217"))
        assertEquals(1234L, com.poixtig.onda.data.api.BiliApiClient.parseCountText("1,234"))
        assertEquals(14_000L, com.poixtig.onda.data.api.BiliApiClient.parseCountText("1.4万"))
        assertEquals(120_000_000L, com.poixtig.onda.data.api.BiliApiClient.parseCountText(" 1.2亿 "))
        assertEquals(2_500L, com.poixtig.onda.data.api.BiliApiClient.parseCountText("2.5千"))
        assertEquals(98765L, com.poixtig.onda.data.api.BiliApiClient.parseCountText(98765))
    }

    @Test
    fun applyVideoStatsEnrichesMissingStatsWithoutOverwritingExisting() {
        val c1 = com.poixtig.onda.data.api.BiliVideoCard(bvid = "BV1", aid = 101L, title = "History1", coverUrl = "", authorName = "UP1")
        val c2 = com.poixtig.onda.data.api.BiliVideoCard(bvid = "BV2", aid = 102L, title = "History2", coverUrl = "", authorName = "UP2", viewCount = 500L, danmakuCount = 12L)
        val c3 = com.poixtig.onda.data.api.BiliVideoCard(bvid = "BV3", aid = 103L, title = "History3", coverUrl = "", authorName = "UP3")
        val merged = com.poixtig.onda.data.api.applyVideoStats(
            listOf(c1, c2, c3),
            mapOf(101L to (12345L to 67L), 102L to (99999L to 888L))
        )
        assertEquals(12345L, merged[0].viewCount)
        assertEquals(67L, merged[0].danmakuCount)
        assertEquals(500L, merged[1].viewCount)
        assertEquals(12L, merged[1].danmakuCount)
        assertEquals(0L, merged[2].viewCount)
    }

    @Test
    fun multiPartAndCollectionVideosAdvanceInOrderOnVideoEndedAndSwitch() {
        val cards = listOf(
            com.poixtig.onda.data.api.BiliVideoCard(bvid = "BV_MULTI", aid = 1L, title = "MultiPart", coverUrl = "", authorName = "UP_A"),
            com.poixtig.onda.data.api.BiliVideoCard(bvid = "BV_OTHER", aid = 2L, title = "OtherVideo", coverUrl = "", authorName = "UP_B")
        )
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val ui = com.poixtig.onda.ui.player.OndaPlayerUiState(cards, 0, scope)
        val pages = listOf(
            com.poixtig.onda.data.api.BiliPageEpisode(cid = 11L, page = 1, partTitle = "Part 1", durationSec = 120L),
            com.poixtig.onda.data.api.BiliPageEpisode(cid = 12L, page = 2, partTitle = "Part 2", durationSec = 150L),
            com.poixtig.onda.data.api.BiliPageEpisode(cid = 13L, page = 3, partTitle = "Part 3", durationSec = 180L)
        )
        ui.detail = com.poixtig.onda.data.api.BiliVideoDetail(
            bvid = "BV_MULTI", aid = 1L, cid = 11L, title = "MultiPart", desc = "",
            authorName = "UP_A", authorMid = 10L, likeCount = 0L, pages = pages
        )
        val autoSettings = com.poixtig.onda.data.prefs.OndaSettings(autoPlayNext = true)

        // Verify current part label & display title for P1 and P2
        assertEquals("P1/3 · Part 1", ui.currentPartLabel)
        assertEquals("P1/3 · Part 1  |  MultiPart", ui.displayTitleWithPart)

        // P1 -> P2 -> P3 sequentially (stay on currentIdx = 0)
        com.poixtig.onda.ui.player.advanceOnVideoEnded(ui, autoSettings, fromUpSpace = false)
        assertEquals(0, ui.currentIdx)
        assertEquals(1, ui.activeEpIdx)

        com.poixtig.onda.ui.player.advanceOnVideoEnded(ui, autoSettings, fromUpSpace = false)
        assertEquals(0, ui.currentIdx)
        assertEquals(2, ui.activeEpIdx)

        // Manual switch back P3 -> P2
        com.poixtig.onda.ui.player.switchVideoByDirection(next = false, ui = ui, settings = autoSettings, fromUpSpace = false)
        assertEquals(0, ui.currentIdx)
        assertEquals(1, ui.activeEpIdx)

        // Manual switch forward P2 -> P3
        com.poixtig.onda.ui.player.switchVideoByDirection(next = true, ui = ui, settings = autoSettings, fromUpSpace = false)
        assertEquals(0, ui.currentIdx)
        assertEquals(2, ui.activeEpIdx)

        // Auto-advance disabled -> stays on P3
        com.poixtig.onda.ui.player.advanceOnVideoEnded(ui, com.poixtig.onda.data.prefs.OndaSettings(autoPlayNext = false), fromUpSpace = false)
        assertEquals(0, ui.currentIdx)
        assertEquals(2, ui.activeEpIdx)

        // Finishing last P (P3) -> moves to next video in queue AND resets activeEpIdx to 0
        com.poixtig.onda.ui.player.advanceOnVideoEnded(ui, autoSettings, fromUpSpace = false)
        assertEquals(1, ui.currentIdx)
        assertEquals(0, ui.activeEpIdx)

        // UGC collection auto-advance: finishing ep1 switches queue to collection ep2
        val colEp1 = com.poixtig.onda.data.api.BiliVideoCard(bvid = "BV_COL1", aid = 21L, title = "Col1", coverUrl = "", authorName = "UP_C")
        val colEp2 = com.poixtig.onda.data.api.BiliVideoCard(bvid = "BV_COL2", aid = 22L, title = "Col2", coverUrl = "", authorName = "UP_C")
        val uiCol = com.poixtig.onda.ui.player.OndaPlayerUiState(listOf(colEp1, cards[1]), 0, scope)
        uiCol.detail = com.poixtig.onda.data.api.BiliVideoDetail(
            bvid = "BV_COL1", aid = 21L, cid = 211L, title = "Col1", desc = "",
            authorName = "UP_C", authorMid = 20L, likeCount = 0L,
            pages = listOf(com.poixtig.onda.data.api.BiliPageEpisode(211L, 1, "P1", 100L)),
            ugcSeasonTitle = "Series",
            ugcSeasonEpisodes = listOf(colEp1, colEp2)
        )
        com.poixtig.onda.ui.player.advanceOnVideoEnded(uiCol, autoSettings, fromUpSpace = false)
        assertEquals(1, uiCol.currentIdx)
        assertEquals(0, uiCol.activeEpIdx)
        assertEquals("BV_COL2", uiCol.curCard?.bvid)
    }

    @Test
    fun selectStreamUrlDeduplicatesHostsAndNeverRetriesPenalizedHost() {
        OndaCdnHealthTracker.reset()
        val uA1 = "https://upos-sz-mirrorcosb.bilivideo.com/a1.m4s"
        val uA2 = "https://upos-sz-mirrorcosb.bilivideo.com/a2.m4s"
        val uB = "https://upos-sz-mirrorcos.bilivideo.com/b.m4s"
        val uC = "https://upos-sz-mirrorali.bilivideo.com/c.m4s"
        val all = listOf(uA1, uA2, uB, uC)
        val t0 = 5_000_000L

        assertEquals(3, OndaCdnHealthTracker.distinctHostCount(all))

        // Attempt 0 -> picks A
        val pick0 = OndaCdnHealthTracker.selectStreamUrl(all, backupIdx = 0, nowMs = t0)
        assertEquals(uA1, pick0)

        // A stalls -> Attempt 1 must pick B (not A2!)
        OndaCdnHealthTracker.recordStall(pick0, t0 + 100L)
        val pick1 = OndaCdnHealthTracker.selectStreamUrl(all, backupIdx = 1, excludeHost = OndaCdnHealthTracker.extractHost(pick0), nowMs = t0 + 200L)
        assertEquals(uB, pick1)

        // B stalls -> Attempt 2 must pick C (never back to penalized A!)
        OndaCdnHealthTracker.recordStall(pick1, t0 + 300L)
        val pick2 = OndaCdnHealthTracker.selectStreamUrl(all, backupIdx = 2, excludeHost = OndaCdnHealthTracker.extractHost(pick1), nowMs = t0 + 400L)
        assertEquals(uC, pick2)
        OndaCdnHealthTracker.reset()
    }

    @Test
    fun resolveCloudResumeMsRequiresMatchingCidForMultiPartVideos() {
        // Matching cid -> resume allowed
        assertEquals(201_000L, com.poixtig.onda.data.api.resolveCloudResumeMs(30107015L, 201_000L, 30107015L))
        // Different cid (e.g. P1 -> P2) -> must NOT carry over P1's timestamp
        assertEquals(0L, com.poixtig.onda.data.api.resolveCloudResumeMs(30107015L, 201_000L, 30107016L))
        // Missing/0 last_play_cid -> fallback allowed if positive time
        assertEquals(45_000L, com.poixtig.onda.data.api.resolveCloudResumeMs(0L, 45_000L, 30107016L))
        // Zero or negative time -> 0
        assertEquals(0L, com.poixtig.onda.data.api.resolveCloudResumeMs(30107015L, 0L, 30107015L))
        assertEquals(0L, com.poixtig.onda.data.api.resolveCloudResumeMs(30107015L, -1L, 30107015L))
    }

    @Test
    fun danmakuTimelineMergePrunesExpiredAndCapsMemory() {
        val old = listOf(
            com.poixtig.onda.player.BiliDanmakuElem(1L, 10_000L, 1, 0xFFFFFF, "expired", 5),
            com.poixtig.onda.player.BiliDanmakuElem(2L, 180_000L, 1, 0xFFFFFF, "keep", 5)
        )
        val fresh = (3L..50L).map { id ->
            com.poixtig.onda.player.BiliDanmakuElem(id, 180_000L + id * 100L, 1, 0xFFFFFF, "dm$id", 5)
        }
        val merged = com.poixtig.onda.player.BiliDanmakuRepo.mergeAndPruneTimeline(old, fresh, nowMs = 200_000L, maxItems = 20)
        assertEquals(20, merged.size)
        assertFalse(merged.any { it.id == 1L })
        assertTrue(merged.zipWithNext().all { (a, b) -> a.progressMs <= b.progressMs })
    }

    @Test
    fun ondaDnsCachesFreshEntriesAndFallsBackToStaleOnTransientFailure() {
        var nowMs = 1_000_000L
        var calls = 0
        var shouldFail = false
        val fakeV4 = java.net.InetAddress.getByAddress("api.bilibili.com", byteArrayOf(110, 43, 34, 66))
        val fakeDelegate = object : okhttp3.Dns {
            override fun lookup(hostname: String): List<java.net.InetAddress> {
                calls++
                if (shouldFail) throw java.net.UnknownHostException("router dns hiccup")
                return listOf(fakeV4)
            }
        }
        val dns = com.poixtig.onda.data.api.OndaDns(
            modeProvider = { com.poixtig.onda.data.prefs.DnsMode.IPV4_FIRST },
            delegate = fakeDelegate,
            clockMs = { nowMs }
        )

        // First lookup hits delegate
        assertEquals(listOf(fakeV4), dns.lookup("api.bilibili.com"))
        assertEquals(1, calls)

        // Within 5-min fresh TTL -> served from cache (0 delegate calls)
        nowMs += 60_000L
        assertEquals(listOf(fakeV4), dns.lookup("api.bilibili.com"))
        assertEquals(1, calls)

        // After 5-min TTL when router DNS fails -> serves stale cache within 30-min window
        nowMs += com.poixtig.onda.data.api.OndaDns.FRESH_TTL_MS + 1_000L
        shouldFail = true
        assertEquals(listOf(fakeV4), dns.lookup("api.bilibili.com"))
        assertEquals(2, calls)
    }

    @Test
    fun wbiRiskControlDetects412AndNegativeCodes() {
        assertTrue(com.poixtig.onda.data.api.BiliApiClient.isWbiRiskControl(httpCode = 412))
        assertTrue(com.poixtig.onda.data.api.BiliApiClient.isWbiRiskControl(apiCode = -352))
        assertTrue(com.poixtig.onda.data.api.BiliApiClient.isWbiRiskControl(apiCode = -403))
        assertTrue(com.poixtig.onda.data.api.BiliApiClient.isWbiRiskControl(apiCode = -412))
        assertFalse(com.poixtig.onda.data.api.BiliApiClient.isWbiRiskControl(httpCode = 200, apiCode = 0))
    }

    @Test
    fun cdnHealthTrackerDistinguishesDecodeCapabilityErrorsFromNetworkErrors() {
        assertTrue(com.poixtig.onda.player.OndaCdnHealthTracker.isDecodeError("ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES | Dolby Vision"))
        assertTrue(com.poixtig.onda.player.OndaCdnHealthTracker.isDecodeError("ERROR_CODE_DECODER_INIT_FAILED | MediaCodecVideoRenderer"))
        assertFalse(com.poixtig.onda.player.OndaCdnHealthTracker.isDecodeError("ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT | SocketTimeoutException"))
    }

    @Test
    fun cdnHealthTrackerDetectsExpiredHttpErrors() {
        assertTrue(com.poixtig.onda.player.OndaCdnHealthTracker.isExpiredHttpError("ERROR_CODE_IO_BAD_HTTP_STATUS | Response code: 403"))
        assertTrue(com.poixtig.onda.player.OndaCdnHealthTracker.isExpiredHttpError("HttpDataSourceException | HTTP 410 Gone"))
        assertFalse(com.poixtig.onda.player.OndaCdnHealthTracker.isExpiredHttpError("ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT"))
    }

    @Test
    fun liveDanmakuReconnectBackoffCapsAt30Seconds() {
        assertEquals(2_000L, com.poixtig.onda.player.BiliLiveDanmakuClient.computeReconnectBackoffMs(0))
        assertEquals(4_000L, com.poixtig.onda.player.BiliLiveDanmakuClient.computeReconnectBackoffMs(1))
        assertEquals(8_000L, com.poixtig.onda.player.BiliLiveDanmakuClient.computeReconnectBackoffMs(2))
        assertEquals(16_000L, com.poixtig.onda.player.BiliLiveDanmakuClient.computeReconnectBackoffMs(3))
        assertEquals(30_000L, com.poixtig.onda.player.BiliLiveDanmakuClient.computeReconnectBackoffMs(4))
        assertEquals(30_000L, com.poixtig.onda.player.BiliLiveDanmakuClient.computeReconnectBackoffMs(9))
    }

    @Test
    fun diagnosticsQoeSummaryComputesAverageFirstFrameLatency() {
        val lines = listOf(
            "12:00:00.000 [Player][main] Start qn=116 codec=12",
            "12:00:00.450 [Player][main] FirstFrame 450ms host=upos.bilivideo.com",
            "12:00:05.000 [Player][main] Start qn=116 codec=12",
            "12:00:05.250 [Player][main] FirstFrame 250ms host=upos.bilivideo.com"
        )
        val qoe = com.poixtig.onda.diag.OndaDiagnostics.computeQoeSummary(lines)
        assertTrue(qoe.contains("starts=2"))
        assertTrue(qoe.contains("avgTtff=350ms"))
    }

    @Test
    fun expiredHttpErrorMatcherRejectsCoincidentalNumbers() {
        assertTrue(OndaCdnHealthTracker.isExpiredHttpError("ERROR_CODE_IO_BAD_HTTP_STATUS | InvalidResponseCodeException: Response code: 403"))
        assertTrue(OndaCdnHealthTracker.isExpiredHttpError("HTTP 410 Gone"))
        assertTrue(OndaCdnHealthTracker.isExpiredHttpError("Response code: 416"))
        assertFalse(OndaCdnHealthTracker.isExpiredHttpError("bitrate=1403kbps timeout"))
        assertFalse(OndaCdnHealthTracker.isExpiredHttpError("ERROR_CODE_IO_NETWORK_CONNECTION_FAILED offset=2410"))
        assertFalse(OndaCdnHealthTracker.isExpiredHttpError("status 4030 custom error"))
    }

    @org.junit.After
    fun tearDown() {
        OndaCdnHealthTracker.reset()
        BiliWbiSigner.invalidate()
    }

    @Test
    fun shortSeekStepScalesWithVideoDuration() {
        assertEquals(2_000L, com.poixtig.onda.ui.player.OndaPlayerUiState.shortSeekStepMs(3L * 60_000L))
        assertEquals(5_000L, com.poixtig.onda.ui.player.OndaPlayerUiState.shortSeekStepMs(12L * 60_000L))
        assertEquals(10_000L, com.poixtig.onda.ui.player.OndaPlayerUiState.shortSeekStepMs(60L * 60_000L))
        assertEquals(15_000L, com.poixtig.onda.ui.player.OndaPlayerUiState.shortSeekStepMs(150L * 60_000L))
    }

    @Test
    fun danmakuProtobufDecoderHandlesHappyPathTruncatedAndOverflowLengths() {
        fun varintBytes(v: Long): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            var x = v
            while (true) {
                if ((x and 0x7FL.inv()) == 0L) {
                    out.write(x.toInt())
                    break
                } else {
                    out.write(((x and 0x7FL) or 0x80L).toInt())
                    x = x ushr 7
                }
            }
            return out.toByteArray()
        }
        val textBytes = "你好弹幕".toByteArray(Charsets.UTF_8)
        val elem = java.io.ByteArrayOutputStream().apply {
            write(0x08); write(varintBytes(42L)) // field 1: id
            write(0x10); write(varintBytes(15_000L)) // field 2: progressMs
            write(0x18); write(varintBytes(1L)) // field 3: mode
            write(0x28); write(varintBytes(0xFF00AA)) // field 5: color
            write(0x3A); write(varintBytes(textBytes.size.toLong())); write(textBytes) // field 7: content
            write(0x48); write(varintBytes(8L)) // field 9: weight
        }.toByteArray()
        val msg = java.io.ByteArrayOutputStream().apply {
            write(0x0A); write(varintBytes(elem.size.toLong())); write(elem)
        }.toByteArray()
        val decoded = com.poixtig.onda.player.BiliDanmakuRepo.decodeDmSegReply(msg)
        assertEquals(1, decoded.size)
        assertEquals(42L, decoded[0].id)
        assertEquals(15_000L, decoded[0].progressMs)
        assertEquals("你好弹幕", decoded[0].content)
        assertEquals(8, decoded[0].weight)

        // Truncated varint & huge overflow length must safely stop without crashing
        assertTrue(com.poixtig.onda.player.BiliDanmakuRepo.decodeDmSegReply(byteArrayOf(0x0A, 0x80.toByte())).isEmpty())
        val overflowMsg = byteArrayOf(0x0A, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x07)
        assertTrue(com.poixtig.onda.player.BiliDanmakuRepo.decodeDmSegReply(overflowMsg).isEmpty())
        val negLenMsg = byteArrayOf(0x0A, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x01)
        assertTrue(com.poixtig.onda.player.BiliDanmakuRepo.decodeDmSegReply(negLenMsg).isEmpty())
    }

    @Test
    fun danmakuTimelineMergeKeepsImminentItemsOverTail() {
        val fresh = (0L..29L).map { i ->
            com.poixtig.onda.player.BiliDanmakuElem(i + 1L, 100_000L + i * 1_000L, 1, 0xFFFFFF, "dm$i", 5)
        }
        val merged = com.poixtig.onda.player.BiliDanmakuRepo.mergeAndPruneTimeline(emptyList(), fresh, nowMs = 100_000L, maxItems = 10)
        assertEquals(10, merged.size)
        assertEquals(1L, merged.first().id)
        assertEquals(10L, merged.last().id)
    }

    @Test
    fun liveDanmakuInflateAndOverflowPacketGuardsWorkSafely() {
        // Overflow packetLen (0x7FFFFFFF) must not throw or hang
        val badHeader = java.nio.ByteBuffer.allocate(16).apply {
            putInt(Int.MAX_VALUE)
            putShort(16)
            putShort(0)
            putInt(5)
            putInt(1)
        }.array()
        assertTrue(BiliLiveDanmakuClient.extractJsonPayloads(badHeader).isEmpty())

        // Corrupt zlib returns null
        assertNull(BiliLiveDanmakuClient.inflateZlib(byteArrayOf(0x78, 0x9C.toByte(), 0x01, 0x02, 0x03)))

        // Oversized (>4 MB) compressed payload is rejected
        val bigZeros = ByteArray(4 * 1024 * 1024 + 1024)
        val deflater = java.util.zip.Deflater()
        deflater.setInput(bigZeros)
        deflater.finish()
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            if (n > 0) out.write(buf, 0, n)
        }
        deflater.end()
        assertNull(BiliLiveDanmakuClient.inflateZlib(out.toByteArray()))
    }

    @Test
    fun webMaskColorHelpersRecognizeHexNamedAndRgbFormats() {
        assertTrue(com.poixtig.onda.player.BiliWebMaskSession.isWhiteFill("#fff"))
        assertTrue(com.poixtig.onda.player.BiliWebMaskSession.isWhiteFill(" #FFFFFF "))
        assertTrue(com.poixtig.onda.player.BiliWebMaskSession.isWhiteFill("white"))
        assertTrue(com.poixtig.onda.player.BiliWebMaskSession.isWhiteFill("rgb( 255 , 255 , 255 )"))
        assertFalse(com.poixtig.onda.player.BiliWebMaskSession.isWhiteFill("rgb(254, 255, 255)"))

        assertTrue(com.poixtig.onda.player.BiliWebMaskSession.isBlackFill("#000"))
        assertTrue(com.poixtig.onda.player.BiliWebMaskSession.isBlackFill("#000000"))
        assertTrue(com.poixtig.onda.player.BiliWebMaskSession.isBlackFill("black"))
        assertTrue(com.poixtig.onda.player.BiliWebMaskSession.isBlackFill("rgb(0,0,0)"))
        assertFalse(com.poixtig.onda.player.BiliWebMaskSession.isBlackFill("#111"))
    }

    @Test
    fun wbiSignerMatchesKnownMd5AndStripsForbiddenChars() {
        BiliWbiSigner.updateKeys(
            "https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png",
            "https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"
        )
        // Official Bilibili WBI keys yield mixinKey=ea1db124af3c7062474693fa704f4ff8 -> w_rid=6149fdadf571698ca7e6a567265cd0ee
        val q = BiliWbiSigner.signQuery(mapOf("foo" to "114", "bar" to "514", "baz" to "1919810"), nowSec = 1702204169L)
        assertEquals("bar=514&baz=1919810&foo=114&wts=1702204169&w_rid=6149fdadf571698ca7e6a567265cd0ee", q)

        val stripped = BiliWbiSigner.signQuery(mapOf("q" to "a b~c!'()*"), nowSec = 1702204169L)
        assertTrue(stripped.contains("q=a%20b~c&"))
    }

    @Test
    fun cleanHtmlTextAndParseCountTextHandleEntitiesAndTraditionalUnits() {
        assertEquals("A <B> & \"C\" 'D'", com.poixtig.onda.data.api.BiliApiClient.cleanHtmlText("<em>A</em> &lt;B&gt; &amp; &quot;C&quot; &#39;D&#39;"))
        assertEquals(11_500L, com.poixtig.onda.data.api.BiliApiClient.parseCountText("1.15万"))
        assertEquals(25_000L, com.poixtig.onda.data.api.BiliApiClient.parseCountText("2.5萬"))
        assertEquals(300_000_000L, com.poixtig.onda.data.api.BiliApiClient.parseCountText("3億"))
    }

    @Test
    fun subtitleBinarySearchHandlesOverlappingCues() {
        val cues = listOf(
            BiliSubtitleCue(1_000L, 5_000L, "长句"),
            BiliSubtitleCue(2_000L, 3_000L, "短叠加句"),
            BiliSubtitleCue(6_000L, 8_000L, "后续句")
        )
        assertEquals("长句", BiliPlayerExtras.findActiveCue(cues, 1_500L))
        assertTrue(BiliPlayerExtras.findActiveCue(cues, 2_500L) != null)
        assertEquals("后续句", BiliPlayerExtras.findActiveCue(cues, 7_000L))
    }

    @Test
    fun dlnaCastHelpersValidateUrisTagsXmlAndTimestamps() {
        assertTrue(com.poixtig.onda.cast.OndaDlnaCastReceiver.isAllowedMediaUri("https://example.com/video.mp4"))
        assertTrue(com.poixtig.onda.cast.OndaDlnaCastReceiver.isAllowedMediaUri("http://192.168.1.5:8080/a.m3u8"))
        assertFalse(com.poixtig.onda.cast.OndaDlnaCastReceiver.isAllowedMediaUri("file:///etc/passwd"))
        assertFalse(com.poixtig.onda.cast.OndaDlnaCastReceiver.isAllowedMediaUri("javascript:alert(1)"))

        assertEquals("SetAVTransportURIResponse", com.poixtig.onda.cast.OndaDlnaCastReceiver.sanitizeSoapTagName("SetAVTransportURI"))
        assertEquals("ActionResponse", com.poixtig.onda.cast.OndaDlnaCastReceiver.sanitizeSoapTagName("GetPositionInfo<script>"))
        assertEquals("http://a?x=1&y=2", com.poixtig.onda.cast.OndaDlnaCastReceiver.unescapeXml("http://a?x=1&amp;y=2"))
        assertEquals("a&lt;b&gt;&amp;c", com.poixtig.onda.cast.OndaDlnaCastReceiver.escapeXml("a<b>&c"))
        assertEquals(3_723_000L, com.poixtig.onda.cast.OndaDlnaCastReceiver.parseHmsToMs("01:02:03"))
        assertEquals(0L, com.poixtig.onda.cast.OndaDlnaCastReceiver.parseHmsToMs("00:00:00"))
        assertEquals(-1L, com.poixtig.onda.cast.OndaDlnaCastReceiver.parseHmsToMs("invalid"))
    }

    @Test
    fun lanLogServerParsesQueriesEnforcesTokenAndRejectsUnsupportedMethods() {
        val params = com.poixtig.onda.diag.OndaLanLogServer.parseQueryParams("t=abc&q=%E7%95%AA%E5%89%A7+%E6%B5%8B%E8%AF%95")
        assertEquals("abc", params["t"])
        assertEquals("番剧 测试", params["q"])

        var receivedKw = ""
        val forbidden = com.poixtig.onda.diag.OndaLanLogServer.handleRoute("GET", "/api/search", "t=wrong&q=hi", "secret", { receivedKw = it })
        assertTrue(forbidden.status.startsWith("403"))
        assertEquals("", receivedKw)

        val ok = com.poixtig.onda.diag.OndaLanLogServer.handleRoute("GET", "/api/search", "t=secret&q=hello", "secret", { receivedKw = it })
        assertTrue(ok.status.startsWith("200"))
        assertEquals("hello", receivedKw)

        val head = com.poixtig.onda.diag.OndaLanLogServer.handleRoute("HEAD", "/download", "", "secret", null) { "report-body" }
        assertTrue(head.status.startsWith("200"))
        assertEquals("report-body", head.bodyBytes.toString(Charsets.UTF_8))

        val post = com.poixtig.onda.diag.OndaLanLogServer.handleRoute("POST", "/api/search", "t=secret&q=hi", "secret", null)
        assertTrue(post.status.startsWith("405"))
    }

    @Test
    fun updaterOnlyTrustsOfficialReleaseApkUrls() {
        assertTrue(com.poixtig.onda.update.OndaUpdater.isTrustedApkUrl("https://github.com/Poixtig/Onda/releases/download/v1.0.32/Onda-v1.0.32.apk"))
        assertTrue(com.poixtig.onda.update.OndaUpdater.isTrustedApkUrl("https://objects.githubusercontent.com/github-production-release-asset/123/Onda.apk"))
        assertFalse(com.poixtig.onda.update.OndaUpdater.isTrustedApkUrl("http://github.com/Poixtig/Onda/releases/download/v1.0.32/Onda.apk"))
        assertFalse(com.poixtig.onda.update.OndaUpdater.isTrustedApkUrl("https://evil.example/Onda.apk"))
        assertFalse(com.poixtig.onda.update.OndaUpdater.isTrustedApkUrl("https://github.com/Poixtig/Onda/releases/download/v1.0.32/readme.txt"))
    }
}
