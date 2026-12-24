package com.frank.cleantvplayer.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AppUpdateCheckerTest {

    private val validSha = "a".repeat(64)

    private fun sampleJson(
        schema: Int = 1,
        versionCode: Int = 96,
        versionName: String = "1.49.37",
        apkUrl: String = "https://github.com/example/daotv-releases/releases/download/v1.49.37-vc96/DaoTV-v1.49.37-vc96.apk",
        sha256: String = validSha,
        sizeBytes: Long = 4965110L,
        minSupported: Int = 0,
        mandatory: Boolean = false
    ): String = """
        {
          "schema": $schema,
          "versionCode": $versionCode,
          "versionName": "$versionName",
          "apkUrl": "$apkUrl",
          "sha256": "$sha256",
          "sizeBytes": $sizeBytes,
          "minSupportedVersionCode": $minSupported,
          "mandatory": $mandatory,
          "publishedAt": "2026-12-21",
          "downloaderCode": "123456",
          "whatsNew": ["Fix 1", "Feature 2"],
          "unknownFutureField": "should-be-ignored"
        }
    """.trimIndent()

    @Test
    fun parseManifest_validWithUnknownFields_succeeds() {
        val m = AppUpdateChecker.parseManifestJson(sampleJson())
        assertNotNull(m)
        assertEquals(1, m!!.schema)
        assertEquals(96, m.versionCode)
        assertEquals("1.49.37", m.versionName)
        assertEquals(validSha, m.sha256)
        assertEquals(4965110L, m.sizeBytes)
        assertEquals("123456", m.downloaderCode)
        assertEquals(listOf("Fix 1", "Feature 2"), m.whatsNew)
    }

    @Test
    fun parseManifest_badSchemaOrSha_returnsNull() {
        assertNull(AppUpdateChecker.parseManifestJson(sampleJson(schema = 2)))
        assertNull(AppUpdateChecker.parseManifestJson(sampleJson(sha256 = "not-a-sha")))
        assertNull(AppUpdateChecker.parseManifestJson("not json at all"))
        assertNull(AppUpdateChecker.parseManifestJson(""))
    }

    @Test
    fun hostAllowlist_acceptsOnlyHttpsGitHubReleaseHosts() {
        assertTrue(AppUpdateChecker.isAllowedApkUrl("https://github.com/o/r/releases/download/v1/app.apk"))
        assertTrue(AppUpdateChecker.isAllowedApkUrl("https://raw.githubusercontent.com/o/r/main/update.json"))
        assertTrue(AppUpdateChecker.isAllowedApkUrl("https://objects.githubusercontent.com/some/path"))
        assertTrue(AppUpdateChecker.isAllowedApkUrl("https://release-assets.githubusercontent.com/some/path"))
        assertFalse(AppUpdateChecker.isAllowedApkUrl("http://github.com/o/r/releases/download/v1/app.apk"))
        assertFalse(AppUpdateChecker.isAllowedApkUrl("https://evil.example.com/app.apk"))
    }

    @Test
    fun evaluateManifest_versionAndSkipAndMandatoryRules() {
        val normal = AppUpdateChecker.parseManifestJson(sampleJson(versionCode = 96))!!
        // Same or older version -> UpToDate
        assertTrue(
            AppUpdateChecker.evaluateManifest(normal, 96, "1.49.37", 0, manual = false) is UpdateCheckResult.UpToDate
        )
        // Newer version, not skipped -> Available
        assertTrue(
            AppUpdateChecker.evaluateManifest(normal, 95, "1.49.36", 0, manual = false) is UpdateCheckResult.Available
        )
        // Skipped on auto -> Skipped
        assertTrue(
            AppUpdateChecker.evaluateManifest(normal, 95, "1.49.36", 96, manual = false) is UpdateCheckResult.Skipped
        )
        // Skipped on manual -> still Available
        assertTrue(
            AppUpdateChecker.evaluateManifest(normal, 95, "1.49.36", 96, manual = true) is UpdateCheckResult.Available
        )
        // Mandatory overrides skip even on auto
        val mandatory = AppUpdateChecker.parseManifestJson(sampleJson(versionCode = 96, mandatory = true))!!
        assertTrue(
            AppUpdateChecker.evaluateManifest(mandatory, 95, "1.49.36", 96, manual = false) is UpdateCheckResult.Available
        )
        // minSupportedVersionCode overrides skip
        val minSup = AppUpdateChecker.parseManifestJson(sampleJson(versionCode = 96, minSupported = 96))!!
        assertTrue(AppUpdateChecker.isMandatoryUpdate(minSup, 95))
        assertTrue(
            AppUpdateChecker.evaluateManifest(minSup, 95, "1.49.36", 96, manual = false) is UpdateCheckResult.Available
        )
    }

    @Test
    fun evaluateManifest_rejectsBadApkHost() {
        val bad = AppUpdateChecker.parseManifestJson(
            sampleJson(apkUrl = "https://evil.example.com/app.apk")
        )!!
        assertTrue(
            AppUpdateChecker.evaluateManifest(bad, 95, "1.49.36", 0, manual = true) is UpdateCheckResult.Failed
        )
    }

    @Test
    fun autoCheckGate_placeholderAndThrottleAndToggle() {
        val now = 10_000_000L
        assertEquals(
            UpdateCheckResult.DisabledPlaceholder,
            AppUpdateChecker.shouldRunAutoCheck(now, 0L, autoCheckEnabled = true, isPlaceholder = true)
        )
        assertEquals(
            UpdateCheckResult.AutoCheckOff,
            AppUpdateChecker.shouldRunAutoCheck(now, 0L, autoCheckEnabled = false, isPlaceholder = false)
        )
        assertEquals(
            UpdateCheckResult.Throttled,
            AppUpdateChecker.shouldRunAutoCheck(now, now - 1000L, autoCheckEnabled = true, isPlaceholder = false)
        )
        assertNull(
            AppUpdateChecker.shouldRunAutoCheck(
                now,
                now - UpdateConfig.AUTO_CHECK_INTERVAL_MS - 1L,
                autoCheckEnabled = true,
                isPlaceholder = false
            )
        )
    }

    @Test
    fun placeholderDetection_matchesTodoPrefixAndBlank() {
        assertTrue(UpdateConfig.isPlaceholder("TODO_FRANK_OWNER", "daotv-releases"))
        assertTrue(UpdateConfig.isPlaceholder("frank", "TODO_REPO"))
        assertTrue(UpdateConfig.isPlaceholder("", "daotv-releases"))
        assertFalse(UpdateConfig.isPlaceholder("fmaresca", "daotv-releases"))
        assertFalse(UpdateConfig.isPlaceholder())
        assertEquals(
            "https://raw.githubusercontent.com/fmaresca/daotv-releases/main/update.json",
            UpdateConfig.MANIFEST_URL
        )
    }

    @Test
    fun sanitizeVersionNameForFilename_rejectsTraversalAndSpecialChars() {
        assertEquals("1.49.37", AppUpdateChecker.sanitizeVersionNameForFilename("1.49.37"))
        assertEquals("1.49.37-rc1_test", AppUpdateChecker.sanitizeVersionNameForFilename("1.49.37-rc1_test"))
        assertEquals("unknown", AppUpdateChecker.sanitizeVersionNameForFilename("../1.49.37"))
        assertEquals("unknown", AppUpdateChecker.sanitizeVersionNameForFilename("1.49/37"))
        assertEquals("unknown", AppUpdateChecker.sanitizeVersionNameForFilename("1.49\\37"))
        assertEquals("unknown", AppUpdateChecker.sanitizeVersionNameForFilename("   "))
        assertEquals("1.49.37_beta", AppUpdateChecker.sanitizeVersionNameForFilename("1.49.37 beta"))
    }

    @Test
    fun retryAfterFailureBackoff_isShorterThanFullInterval() {
        assertTrue(UpdateConfig.RETRY_AFTER_FAILURE_MS < UpdateConfig.AUTO_CHECK_INTERVAL_MS)
        assertEquals(2L * 60L * 1000L, UpdateConfig.RETRY_AFTER_FAILURE_MS)
    }

    @Test
    fun verifySizeAndSha256_detectsMismatchAndPassesValid() {
        val tmp = File.createTempFile("daotv_upd_test", ".apk")
        try {
            tmp.writeBytes("hello-daotv".toByteArray(Charsets.UTF_8))
            val realSha = AppUpdateChecker.computeFileSha256(tmp)
            val len = tmp.length()

            assertTrue(AppUpdateChecker.verifySizeAndSha256(tmp, len, realSha).first)
            assertFalse(AppUpdateChecker.verifySizeAndSha256(tmp, len + 1, realSha).first)
            assertFalse(AppUpdateChecker.verifySizeAndSha256(tmp, len, "0".repeat(64)).first)
        } finally {
            tmp.delete()
        }
    }
}
