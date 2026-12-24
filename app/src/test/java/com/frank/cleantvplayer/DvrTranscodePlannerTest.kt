package com.frank.cleantvplayer

import androidx.media3.common.MimeTypes
import com.frank.cleantvplayer.dvr.DvrScheduler
import com.frank.cleantvplayer.dvr.DvrTranscodePlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DvrTranscodePlannerTest {

    @Test
    fun testSkipsAlreadyHevcUnderBitrateAndResolutionCap() {
        val hevc1080LowBitrate = DvrTranscodePlanner.SourceVideoInfo(
            mimeType = MimeTypes.VIDEO_H265,
            width = 1920,
            height = 1080,
            bitrateBps = 2_800_000L,
            durationUs = 60_000_000L,
            fileSizeBytes = 21_000_000L
        )
        val plan = DvrTranscodePlanner.plan(
            profile = DvrScheduler.CompressionProfile.TV_1080P_HEVC,
            source = hevc1080LowBitrate,
            hasHardwareHevcEncoder = true
        )
        assertFalse(plan.shouldTranscode)

        // Same 1080p HEVC file under 720p compact profile MUST transcode (exceeds 720p cap)
        val compactPlan = DvrTranscodePlanner.plan(
            profile = DvrScheduler.CompressionProfile.COMPACT_720P_HEVC,
            source = hevc1080LowBitrate,
            hasHardwareHevcEncoder = true
        )
        assertTrue(compactPlan.shouldTranscode)
        assertEquals(720, compactPlan.targetHeight)
        assertEquals(1280, compactPlan.targetWidth)
    }

    @Test
    fun testTriggersTranscodeForHighBitrateH264AndH264Fallback() {
        val h264HighBitrate = DvrTranscodePlanner.SourceVideoInfo(
            mimeType = MimeTypes.VIDEO_H264,
            width = 1920,
            height = 1080,
            bitrateBps = 8_500_000L,
            durationUs = 60_000_000L,
            fileSizeBytes = 63_750_000L
        )

        val hevcPlan = DvrTranscodePlanner.plan(
            profile = DvrScheduler.CompressionProfile.TV_1080P_HEVC,
            source = h264HighBitrate,
            hasHardwareHevcEncoder = true
        )
        assertTrue(hevcPlan.shouldTranscode)
        assertEquals(MimeTypes.VIDEO_H265, hevcPlan.videoMimeType)
        assertEquals(3_000_000, hevcPlan.targetVideoBitrateBps)

        val avcFallbackPlan = DvrTranscodePlanner.plan(
            profile = DvrScheduler.CompressionProfile.TV_1080P_HEVC,
            source = h264HighBitrate,
            hasHardwareHevcEncoder = false
        )
        assertTrue(avcFallbackPlan.shouldTranscode)
        assertEquals(MimeTypes.VIDEO_H264, avcFallbackPlan.videoMimeType)
        assertEquals(4_500_000, avcFallbackPlan.targetVideoBitrateBps)
    }

    @Test
    fun testNeverUpscales720pUnder1080pProfile() {
        val h264_720p = DvrTranscodePlanner.SourceVideoInfo(
            mimeType = MimeTypes.VIDEO_H264,
            width = 1280,
            height = 720,
            bitrateBps = 6_000_000L,
            durationUs = 60_000_000L,
            fileSizeBytes = 45_000_000L
        )
        val plan = DvrTranscodePlanner.plan(
            profile = DvrScheduler.CompressionProfile.TV_1080P_HEVC,
            source = h264_720p,
            hasHardwareHevcEncoder = true
        )
        assertTrue(plan.shouldTranscode)
        assertEquals(1280, plan.targetWidth)
        assertEquals(720, plan.targetHeight)
    }

    @Test
    fun testPickBestVariantUrlPrefersHevcWithinResolutionCap() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=8000000,RESOLUTION=3840x2160,CODECS="hvc1.1.6.L150"
            4k_hevc.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080,CODECS="avc1.640028,mp4a.40.2"
            1080_h264.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=3500000,RESOLUTION=1920x1080,CODECS="hvc1.1.6.L120,mp4a.40.2"
            1080_hevc.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720,CODECS="avc1.4d401f"
            720_h264.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1800000,RESOLUTION=1280x720,CODECS="hev1.1.6.L93"
            720_hevc.m3u8
        """.trimIndent()

        val baseUrl = "https://cdn.example.com/live/master.m3u8"

        assertEquals(
            "https://cdn.example.com/live/1080_hevc.m3u8",
            DvrTranscodePlanner.pickBestVariantUrl(baseUrl, master, DvrScheduler.CompressionProfile.TV_1080P_HEVC)
        )
        assertEquals(
            "https://cdn.example.com/live/720_hevc.m3u8",
            DvrTranscodePlanner.pickBestVariantUrl(baseUrl, master, DvrScheduler.CompressionProfile.COMPACT_720P_HEVC)
        )
        assertEquals(
            "https://cdn.example.com/live/4k_hevc.m3u8",
            DvrTranscodePlanner.pickBestVariantUrl(baseUrl, master, DvrScheduler.CompressionProfile.OFF)
        )
    }
}
