package com.frank.cleantvplayer

import com.frank.cleantvplayer.cloud.CloudflareR2DvrProvider
import com.frank.cleantvplayer.cloud.CloudflareR2RelayConfig
import com.frank.cleantvplayer.cloud.CompressionQuality
import com.frank.cleantvplayer.cloud.DvrHardwareCompressor
import com.frank.cleantvplayer.cloud.R2MultipartState
import com.frank.cleantvplayer.cloud.R2RelayHealth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudflareR2RelayTest {

    @Test
    fun compressionQualityPresetsAndEstimates() {
        assertEquals(CompressionQuality.BALANCED, CompressionQuality.fromId(null))
        assertEquals(CompressionQuality.HIGH, CompressionQuality.fromId("high"))
        assertEquals(CompressionQuality.SMALL, CompressionQuality.fromId("SMALL"))

        // 1 hour at Balanced (2.5 Mbps video + 128 kbps audio ~= 1.22 GB)
        val oneHourBalanced = CompressionQuality.BALANCED.estimateBytes(3_600_000L)
        assertTrue("Expected ~1.1-1.3 GB, got $oneHourBalanced", oneHourBalanced in 1_050_000_000L..1_350_000_000L)
        assertTrue(CompressionQuality.SMALL.estimateBytes(3_600_000L) < oneHourBalanced)
        assertTrue(CompressionQuality.HIGH.estimateBytes(3_600_000L) > oneHourBalanced)
    }

    @Test
    fun targetSizeNeverUpscalesAndAlignsTo16() {
        // 1080p -> Balanced 720p (1280x720)
        assertEquals(1280 to 720, DvrHardwareCompressor.computeTargetSize(1920, 1080, CompressionQuality.BALANCED))
        // 480p -> Balanced must NOT upscale
        assertEquals(640 to 480, DvrHardwareCompressor.computeTargetSize(640, 480, CompressionQuality.BALANCED))
        // 1080p -> Small 540p (960x528 aligned to 16px)
        val (w, h) = DvrHardwareCompressor.computeTargetSize(1920, 1080, CompressionQuality.SMALL)
        assertEquals(0, w % 16)
        assertEquals(0, h % 16)
        assertTrue(w <= 960 && h <= 540)
    }

    @Test
    fun urlParamEncodingAndSafety() {
        assertEquals("my%20show%202026.mp4", CloudflareR2DvrProvider.encodeParam("my show 2026.mp4"))
        assertEquals("folder%2Fclip.mp4", CloudflareR2DvrProvider.encodeParam("folder/clip.mp4"))
        assertEquals(0, CloudflareR2DvrProvider.parseListJson("not-json").size)
    }

    @Test
    fun multipartConstantsAndThresholds() {
        assertEquals(90L * 1024L * 1024L, CloudflareR2DvrProvider.SINGLE_PUT_MAX_BYTES)
        assertEquals(16 * 1024 * 1024, CloudflareR2DvrProvider.MULTIPART_PART_SIZE_BYTES)
        assertEquals(4, CloudflareR2DvrProvider.MAX_CONCURRENT_PARTS)
        val state = R2MultipartState(
            recordingId = "rec-42",
            key = "news_20261229.mp4",
            uploadId = "up-abc-123",
            filePath = "/data/user/0/app/files/dvr/news.ts",
            fileSize = 250_000_000L,
            fileMtime = 1798560000000L,
            partSizeBytes = CloudflareR2DvrProvider.MULTIPART_PART_SIZE_BYTES,
            completedParts = mapOf(1 to "etag1", 2 to "etag2")
        )
        assertEquals(2, state.completedParts.size)
        assertEquals("etag1", state.completedParts[1])
    }

    @Test
    fun healthSummaryPlainLanguage() {
        val h = R2RelayHealth(
            ok = true,
            service = "daotv-dvr-relay",
            bucketBound = true,
            authConfigured = true,
            oauthConfigured = false,
            multipart = true
        )
        val text = h.toPlainLanguageSummary()
        assertTrue(text.contains("Online"))
        assertTrue(text.contains("R2 bucket bound: Yes"))
        assertTrue(text.contains("DVR auth token configured: Yes"))
        assertTrue(text.contains("Multipart uploads (>90 MiB): Enabled"))
    }

    @Test
    fun v1571SecurityAndToleranceRules() {
        assertEquals("frank-primary", CloudflareR2RelayConfig.DEFAULT_USER_ID)
        assertEquals(2_000L, DvrHardwareCompressor.durationToleranceMs(30_000L))
        assertEquals(2_000L, DvrHardwareCompressor.durationToleranceMs(100_000L))
        // 1 hour = 3,600,000 ms -> 2% = 72,000 ms
        assertEquals(72_000L, DvrHardwareCompressor.durationToleranceMs(3_600_000L))
        // 9.5 GiB auto-pause gate
        assertEquals((CloudflareR2RelayConfig.FREE_TIER_LIMIT_BYTES * 95L) / 100L, CloudflareR2RelayConfig.QUOTA_AUTO_PAUSE_BYTES)
    }
}
