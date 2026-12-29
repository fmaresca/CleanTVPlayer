package com.frank.cleantvplayer

import com.frank.cleantvplayer.cloud.CloudUploadJob
import com.frank.cleantvplayer.cloud.DeviceAuthSession
import com.frank.cleantvplayer.cloud.TokenPair
import com.frank.cleantvplayer.cloud.UploadStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V129CloudHardeningTest {

    @Test
    fun tokenPairToString_redactsSecrets() {
        val t = TokenPair(
            accessToken = "ya29.super-secret-access",
            refreshToken = "1//super-secret-refresh",
            expiresAtMs = 123456L,
            scope = "drive.file"
        )
        val s = t.toString()
        assertFalse(s.contains("super-secret-access"))
        assertFalse(s.contains("super-secret-refresh"))
        assertTrue(s.contains("[REDACTED]"))
    }

    @Test
    fun deviceAuthSessionToString_redactsDeviceCode() {
        val d = DeviceAuthSession(
            deviceCode = "SECRET_DEVICE_CODE_XYZ",
            userCode = "ABCD-EFGH",
            verificationUrl = "https://www.google.com/device",
            expiresInSec = 1800,
            intervalSec = 5
        )
        val s = d.toString()
        assertFalse(s.contains("SECRET_DEVICE_CODE_XYZ"))
        assertTrue(s.contains("[REDACTED]"))
        assertTrue(s.contains("ABCD-EFGH"))
    }

    @Test
    fun cloudUploadJobToString_redactsSessionUri() {
        val job = CloudUploadJob(
            id = 1L,
            providerId = "gdrive",
            recordingId = "rec-1",
            title = "Test",
            localPath = "/tmp/a.mp4",
            sidecarPath = null,
            totalBytes = 100L,
            uploadedBytes = 50L,
            sha256 = "abc",
            sessionUri = "https://www.googleapis.com/upload/drive/v3/files?upload_id=SECRET_SESSION_TOKEN",
            remoteFileId = null,
            remoteSidecarId = null,
            status = UploadStatus.QUEUED,
            retryCount = 0,
            nextRetryMs = 0L,
            failureReason = null,
            createdAtMs = 1L,
            updatedAtMs = 2L
        )
        val s = job.toString()
        assertFalse(s.contains("SECRET_SESSION_TOKEN"))
        assertTrue(s.contains("[REDACTED]"))
    }

    @Test
    fun parseRangeHeaderNextOffset_requiresZeroStart() {
        val provider = com.frank.cleantvplayer.cloud.GoogleDriveProvider
        org.junit.Assert.assertEquals(1024L, provider.parseRangeHeaderNextOffset("bytes=0-1023"))
        org.junit.Assert.assertNull(provider.parseRangeHeaderNextOffset("bytes=100-1023"))
        org.junit.Assert.assertNull(provider.parseRangeHeaderNextOffset(""))
        org.junit.Assert.assertNull(provider.parseRangeHeaderNextOffset(null))
    }

    @Test
    fun parseStartFromContentRange_parsesExactOffset() {
        val provider = com.frank.cleantvplayer.cloud.GoogleDriveProvider
        org.junit.Assert.assertEquals(0L, provider.parseStartFromContentRange("bytes 0-1023/4096"))
        org.junit.Assert.assertEquals(2048L, provider.parseStartFromContentRange("bytes 2048-4095/4096"))
        org.junit.Assert.assertEquals(512L, provider.parseStartFromContentRange("bytes 512-1023/*"))
        org.junit.Assert.assertNull(provider.parseStartFromContentRange("invalid"))
        org.junit.Assert.assertNull(provider.parseStartFromContentRange(null))
    }
}
