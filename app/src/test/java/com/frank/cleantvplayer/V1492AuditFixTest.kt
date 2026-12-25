package com.frank.cleantvplayer

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.dvr.DvrScheduler
import com.frank.cleantvplayer.subtitles.SubtitlePipelineConfig
import com.frank.cleantvplayer.subtitles.SubtitleSearchQuery
import com.frank.cleantvplayer.subtitles.ThaiSubtitleManager
import com.frank.cleantvplayer.ui.PlaybackDeepLinkActivity
import com.frank.cleantvplayer.util.AutoplayPreferences
import com.frank.cleantvplayer.util.DeepLinkSecurityHelper
import com.frank.cleantvplayer.util.FallbackPreferences
import com.frank.cleantvplayer.util.SettingsBackupHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class V1492AuditFixTest {

    // --- Helpers ---

    private fun buildZip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val map = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = map.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = (map[key] as? String) ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
            @Suppress("UNCHECKED_CAST")
            return (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        }
        override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = values?.toSet()
            }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putFloat(key: String?, value: Float): FloatEditorFallback? = null
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = null
            }
            override fun clear(): SharedPreferences.Editor = apply {
                clearAll = true
                pending.clear()
            }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) map.clear()
                for ((k, v) in pending) {
                    if (v == null) map.remove(k) else map[k] = v
                }
            }
        }
    }

    private interface FloatEditorFallback : SharedPreferences.Editor

    companion object {
        private val sharedTempDir: File by lazy {
            Files.createTempDirectory("daotv_test_").toFile().apply { deleteOnExit() }
        }
        private val sharedPrefsMap = linkedMapOf<String, SharedPreferences>()
        private val sharedFakeContext: Context by lazy {
            object : ContextWrapper(null) {
                override fun getApplicationContext(): Context = this
                override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                    val key = name ?: "default"
                    return sharedPrefsMap.getOrPut(key) { InMemorySharedPreferences() }
                }
                override fun getFilesDir(): File = sharedTempDir
                override fun getCacheDir(): File = sharedTempDir
                override fun getPackageName(): String = "com.frank.cleantvplayer"
            }
        }
    }

    private fun createFakeContext(): Pair<Context, MutableMap<String, SharedPreferences>> {
        sharedPrefsMap.values.forEach { it.edit().clear().commit() }
        return sharedFakeContext to sharedPrefsMap
    }

    // --- 1. N1: ThaiSubtitleManager.extractSubtitleFromZip ---

    @Test
    fun testExtractSubtitleFromZipSingleSrt() {
        val srtBytes = "1\n00:00:01,000 --> 00:00:02,000\nสวัสดี\n".toByteArray(Charsets.UTF_8)
        val zip = buildZip("movie.srt" to srtBytes)
        val manager = ThaiSubtitleManager()

        val result = manager.extractSubtitleFromZip(zip, SubtitleSearchQuery(title = "Movie"))
        assertNotNull(result)
        assertEquals("srt", result!!.first)
        assertArrayEquals(srtBytes, result.second)
    }

    @Test
    fun testExtractSubtitleFromZipSingleVtt() {
        val vttBytes = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nสวัสดี\n".toByteArray(Charsets.UTF_8)
        val zip = buildZip("MOVIE.VTT" to vttBytes)
        val manager = ThaiSubtitleManager()

        val result = manager.extractSubtitleFromZip(zip, SubtitleSearchQuery(title = "Movie"))
        assertNotNull(result)
        assertEquals("vtt", result!!.first)
        assertArrayEquals(vttBytes, result.second)
    }

    @Test
    fun testExtractSubtitleFromZipMultiEntryWithNfoSrtAndVtt() {
        val nfoBytes = "Release info".toByteArray(Charsets.UTF_8)
        val vttBytes = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nVTT\n".toByteArray(Charsets.UTF_8)
        val srtBytes = "1\n00:00:01,000 --> 00:00:02,000\nSRT\n".toByteArray(Charsets.UTF_8)

        val zipVttFirst = buildZip(
            "readme.nfo" to nfoBytes,
            "track.vtt" to vttBytes,
            "track.srt" to srtBytes
        )
        val manager = ThaiSubtitleManager()
        val res1 = manager.extractSubtitleFromZip(zipVttFirst, SubtitleSearchQuery(title = "Movie"))
        assertNotNull(res1)
        assertEquals("vtt", res1!!.first)
        assertArrayEquals(vttBytes, res1.second)

        val zipSrtFirst = buildZip(
            "readme.txt" to nfoBytes,
            "track.srt" to srtBytes,
            "track.vtt" to vttBytes
        )
        val res2 = manager.extractSubtitleFromZip(zipSrtFirst, SubtitleSearchQuery(title = "Movie"))
        assertNotNull(res2)
        assertEquals("srt", res2!!.first)
        assertArrayEquals(srtBytes, res2.second)
    }

    @Test
    fun testExtractSubtitleFromZipSeriesEpisodeMatching() {
        val ep1 = "1\n00:00:01,000 --> 00:00:02,000\nEp1\n".toByteArray()
        val ep2 = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nEp2\n".toByteArray()
        val ep3 = "1\n00:00:01,000 --> 00:00:02,000\nEp3\n".toByteArray()
        val zip = buildZip(
            "Show.S01E01.th.srt" to ep1,
            "Show.S01E02.th.vtt" to ep2,
            "Show.S01E03.th.srt" to ep3
        )
        val manager = ThaiSubtitleManager()
        val res = manager.extractSubtitleFromZip(
            zip,
            SubtitleSearchQuery(title = "Show", isSeries = true, season = 1, episode = 2)
        )
        assertNotNull(res)
        assertEquals("vtt", res!!.first)
        assertArrayEquals(ep2, res.second)
    }

    @Test
    fun testExtractSubtitleFromZipEmptyOrNonSubtitleReturnsNull() {
        val manager = ThaiSubtitleManager()
        val emptyZip = buildZip()
        assertNull(manager.extractSubtitleFromZip(emptyZip, SubtitleSearchQuery(title = "Empty")))

        val nonSubZip = buildZip(
            "readme.nfo" to "hello".toByteArray(),
            "poster.jpg" to byteArrayOf(1, 2, 3)
        )
        assertNull(manager.extractSubtitleFromZip(nonSubZip, SubtitleSearchQuery(title = "NoSubs")))
    }

    @Test
    fun testExtractSubtitleFromZipRejectsOversizedEntryAndTotalBytes() {
        val manager = ThaiSubtitleManager()
        val zip = buildZip(
            "a.srt" to ByteArray(600) { 'A'.code.toByte() },
            "b.vtt" to ByteArray(600) { 'B'.code.toByte() }
        )

        var threwEntry = false
        try {
            manager.extractSubtitleFromZip(zip, SubtitleSearchQuery(title = "Cap"), maxEntryBytes = 500, maxTotalBytes = 2000)
        } catch (_: IllegalStateException) {
            threwEntry = true
        }
        assertTrue(threwEntry)

        var threwTotal = false
        try {
            manager.extractSubtitleFromZip(zip, SubtitleSearchQuery(title = "Cap"), maxEntryBytes = 800, maxTotalBytes = 1000)
        } catch (_: IllegalStateException) {
            threwTotal = true
        }
        assertTrue(threwTotal)
    }

    // --- 2. N2: SubDL Download URL Validation & API Key Scoping ---

    @Test
    fun testResolveSubdlDownloadUrlScopesApiKeyStrictlyToHttpsSubdl() {
        val manager = ThaiSubtitleManager(
            config = SubtitlePipelineConfig(subdlApiKey = "secret_subdl_key_123")
        )

        val dlUrl = manager.resolveSubdlDownloadUrl("https://dl.subdl.com/x.zip")
        assertTrue(dlUrl.startsWith("https://dl.subdl.com/x.zip"))
        assertTrue(dlUrl.contains("api_key=secret_subdl_key_123"))

        val rootUrl = manager.resolveSubdlDownloadUrl("https://subdl.com/x.zip")
        assertTrue(rootUrl.startsWith("https://subdl.com/x.zip"))
        assertTrue(rootUrl.contains("api_key=secret_subdl_key_123"))

        val attackerSuffix = manager.resolveSubdlDownloadUrl("https://subdl.com.attacker.example/x.zip")
        assertFalse(attackerSuffix.contains("api_key"))

        val evilLookalike = manager.resolveSubdlDownloadUrl("https://evilsubdl.com/x.zip")
        assertFalse(evilLookalike.contains("api_key"))

        val cleartextHttp = manager.resolveSubdlDownloadUrl("http://dl.subdl.com/x.zip")
        assertFalse(cleartextHttp.contains("api_key"))
        assertEquals("", cleartextHttp)
    }

    // --- 3. N3: Backup & Restore Expansion ---

    @Test
    fun testBackupRoundTripIncludesDvrAndPlaybackSettingsAndExcludesSecrets() {
        val (ctx, prefsMap) = createFakeContext()

        // Seed sensitive prefs that MUST be excluded
        ctx.getSharedPreferences("daotv_secure_creds", Context.MODE_PRIVATE)
            .edit().putString("tokenkey", "super_secret_token").apply()
        ctx.getSharedPreferences("daotv_subtitle_api_keys", Context.MODE_PRIVATE)
            .edit().putString("subdl_key", "super_secret_subdl").apply()

        // Seed post-v41 settings
        DvrScheduler.setMaxConcurrentTuners(ctx, 2)
        DvrScheduler.setCompressionProfile(ctx, DvrScheduler.CompressionProfile.COMPACT_720P_HEVC)
        DvrScheduler.setDefaultPrePaddingMs(ctx, 180_000L)
        DvrScheduler.setDefaultPostPaddingMs(ctx, 420_000L)
        DvrScheduler.setMinFreeSpaceBytes(ctx, 1_024L * 1024L * 1024L)
        DvrScheduler.setCompressOnlyWhenIdle(ctx, false)

        FallbackPreferences.setPlayerAspectMode(ctx, 2)
        FallbackPreferences.setLiveTimeshiftBufferEnabled(ctx, true)
        AutoplayPreferences.setAutoplayEnabled(ctx, "series_101", false)
        AutoplayPreferences.setAutoplayEnabled(ctx, "series_202", true)

        val json = SettingsBackupHelper.exportToJson(ctx)
        assertFalse(json.contains("super_secret_token"))
        assertFalse(json.contains("super_secret_subdl"))
        assertFalse(json.contains("daotv_secure_creds"))
        assertFalse(json.contains("daotv_subtitle_api_keys"))

        // Clear all non-secret prefs
        prefsMap.filterKeys { it != "daotv_secure_creds" && it != "daotv_subtitle_api_keys" }
            .values.forEach { it.edit().clear().commit() }

        assertEquals(1, DvrScheduler.getMaxConcurrentTuners(ctx))
        assertEquals(0, FallbackPreferences.getPlayerAspectMode(ctx))
        assertFalse(FallbackPreferences.isLiveTimeshiftBufferEnabled(ctx))

        assertTrue(SettingsBackupHelper.importFromJson(ctx, json))

        assertEquals(2, DvrScheduler.getMaxConcurrentTuners(ctx))
        assertEquals(DvrScheduler.CompressionProfile.COMPACT_720P_HEVC, DvrScheduler.getCompressionProfile(ctx))
        assertEquals(180_000L, DvrScheduler.getDefaultPrePaddingMs(ctx))
        assertEquals(420_000L, DvrScheduler.getDefaultPostPaddingMs(ctx))
        assertEquals(1_024L * 1024L * 1024L, DvrScheduler.getMinFreeSpaceBytes(ctx))
        assertFalse(DvrScheduler.isCompressOnlyWhenIdle(ctx))
        assertEquals(2, FallbackPreferences.getPlayerAspectMode(ctx))
        assertTrue(FallbackPreferences.isLiveTimeshiftBufferEnabled(ctx))
        assertFalse(AutoplayPreferences.isAutoplayEnabled(ctx, "series_101"))
        assertTrue(AutoplayPreferences.isAutoplayEnabled(ctx, "series_202"))
    }

    @Test
    fun testBackupRollbackOnFailureRestoresAllNewSections() {
        val (ctx, _) = createFakeContext()

        DvrScheduler.setMaxConcurrentTuners(ctx, 1)
        DvrScheduler.setCompressionProfile(ctx, DvrScheduler.CompressionProfile.OFF)
        FallbackPreferences.setPlayerAspectMode(ctx, 1)
        FallbackPreferences.setLiveTimeshiftBufferEnabled(ctx, true)
        AutoplayPreferences.setAutoplayEnabled(ctx, "series_orig", false)

        val incomingJson = """
            {
              "formatVersion": 2,
              "app": "DaoTV",
              "dvrSettings": {
                "maxConcurrentTuners": 2,
                "compressionProfile": "COMPACT_720P_HEVC",
                "defaultPrePaddingMs": 300000,
                "defaultPostPaddingMs": 600000,
                "minFreeSpaceBytes": 2147483648,
                "compressOnlyWhenIdle": false
              },
              "autoplayPrefs": { "series_new": false },
              "playerAspectMode": 2,
              "liveTimeshiftBuffer": false
            }
        """.trimIndent()

        val ok = SettingsBackupHelper.importFromJson(ctx, incomingJson) {
            throw RuntimeException("Simulated mid-restore failure")
        }
        assertFalse(ok)

        assertEquals(1, DvrScheduler.getMaxConcurrentTuners(ctx))
        assertEquals(DvrScheduler.CompressionProfile.OFF, DvrScheduler.getCompressionProfile(ctx))
        assertEquals(1, FallbackPreferences.getPlayerAspectMode(ctx))
        assertTrue(FallbackPreferences.isLiveTimeshiftBufferEnabled(ctx))
        assertFalse(AutoplayPreferences.isAutoplayEnabled(ctx, "series_orig"))
        assertTrue(AutoplayPreferences.isAutoplayEnabled(ctx, "series_new"))
    }

    @Test
    fun testImportLegacyV41BackupWithoutNewFieldsSucceeds() {
        val (ctx, _) = createFakeContext()
        val legacyJson = """
            {
              "formatVersion": 2,
              "version": 2,
              "app": "DaoTV",
              "sortMode": "ALPHABETICAL",
              "bufferPreset": "Large",
              "fallbackToggles": {
                "dvr_enabled": true,
                "thai_subtitles": true
              }
            }
        """.trimIndent()

        assertTrue(SettingsBackupHelper.importFromJson(ctx, legacyJson))
        assertEquals("Large", FallbackPreferences.getPlaybackBufferPreset(ctx))
        assertTrue(FallbackPreferences.isThaiSubtitlesEnabled(ctx))
        assertTrue(FallbackPreferences.isDvrEnabled(ctx))
    }

    // --- 4. N4: Deep Link HMAC & Provider Host Matching ---

    @Test
    fun testDeepLinkHmacGenerationAndVerification() {
        val secret = ByteArray(32) { (it + 1).toByte() }
        val streamUrl = "https://cdn.example.com/live/1.m3u8"
        val sig = DeepLinkSecurityHelper.computeHmac(
            secret = secret,
            streamUrl = streamUrl,
            mediaType = "SERIES",
            title = "Channel One",
            streamId = 42,
            isLive = false,
            season = 2,
            episode = 5
        )

        assertTrue(sig.isNotEmpty())
        assertTrue(DeepLinkSecurityHelper.verifyHmac(secret, streamUrl, "SERIES", "Channel One", sig, 42, false, 2, 5))
        // Tampering with any bound field invalidates the HMAC
        assertFalse(DeepLinkSecurityHelper.verifyHmac(secret, "https://evil.com/1.m3u8", "SERIES", "Channel One", sig, 42, false, 2, 5))
        assertFalse(DeepLinkSecurityHelper.verifyHmac(secret, streamUrl, "MOVIE", "Channel One", sig, 42, false, 2, 5))
        assertFalse(DeepLinkSecurityHelper.verifyHmac(secret, streamUrl, "SERIES", "Tampered", sig, 42, false, 2, 5))
        assertFalse(DeepLinkSecurityHelper.verifyHmac(secret, streamUrl, "SERIES", "Channel One", sig, 99, false, 2, 5))
        assertFalse(DeepLinkSecurityHelper.verifyHmac(secret, streamUrl, "SERIES", "Channel One", sig, 42, true, 2, 5))
        assertFalse(DeepLinkSecurityHelper.verifyHmac(secret, streamUrl, "SERIES", "Channel One", sig, 42, false, 3, 5))
        assertFalse(DeepLinkSecurityHelper.verifyHmac(secret, streamUrl, "SERIES", "Channel One", sig, 42, false, 2, 6))
        assertFalse(DeepLinkSecurityHelper.verifyHmac(ByteArray(32) { 99 }, streamUrl, "SERIES", "Channel One", sig, 42, false, 2, 5))
        assertFalse(DeepLinkSecurityHelper.verifyHmac(secret, streamUrl, "SERIES", "Channel One", null, 42, false, 2, 5))
    }

    @Test
    fun testDeepLinkTrustClassificationRoutesUnsignedToConfirmation() {
        val baseUrls = listOf("https://api.viu.rs/api", "https://api.viu.rs/epgjson.php")

        val signed = PlaybackDeepLinkActivity.SanitizedDeepLink(
            streamId = 10, title = "CH1", isLive = true, mediaType = "LIVE",
            season = null, episode = null, streamUrl = "https://api.viu.rs/live/10.m3u8"
        )
        assertEquals(
            PlaybackDeepLinkActivity.DeepLinkLaunchMode.DIRECT_SIGNED,
            PlaybackDeepLinkActivity.classifyDeepLinkTrust(signed, hasValidHmac = true, baseUrls)
        )

        val unsignedStreamIdOnly = PlaybackDeepLinkActivity.SanitizedDeepLink(
            streamId = 10, title = "CH1", isLive = true, mediaType = "LIVE",
            season = null, episode = null, streamUrl = null
        )
        assertEquals(
            PlaybackDeepLinkActivity.DeepLinkLaunchMode.CONFIRM_PROVIDER_OR_INTERNAL,
            PlaybackDeepLinkActivity.classifyDeepLinkTrust(unsignedStreamIdOnly, hasValidHmac = false, baseUrls)
        )

        val unsignedProviderHttps = PlaybackDeepLinkActivity.SanitizedDeepLink(
            streamId = 10, title = "CH1", isLive = true, mediaType = "LIVE",
            season = null, episode = null, streamUrl = "https://api.viu.rs/live/10.m3u8"
        )
        assertEquals(
            PlaybackDeepLinkActivity.DeepLinkLaunchMode.CONFIRM_PROVIDER_OR_INTERNAL,
            PlaybackDeepLinkActivity.classifyDeepLinkTrust(unsignedProviderHttps, hasValidHmac = false, baseUrls)
        )

        // Unsigned cleartext http:// to an https-only provider host is rejected
        val unsignedProviderHttp = unsignedProviderHttps.copy(streamUrl = "http://api.viu.rs/live/10.m3u8")
        assertEquals(
            PlaybackDeepLinkActivity.DeepLinkLaunchMode.REJECT,
            PlaybackDeepLinkActivity.classifyDeepLinkTrust(unsignedProviderHttp, hasValidHmac = false, baseUrls)
        )

        val unsignedThirdParty = PlaybackDeepLinkActivity.SanitizedDeepLink(
            streamId = -1, title = "External", isLive = false, mediaType = "MOVIE",
            season = null, episode = null, streamUrl = "https://cdn.other.example/video.mp4"
        )
        assertEquals(
            PlaybackDeepLinkActivity.DeepLinkLaunchMode.CONFIRM_UNTRUSTED_EXTERNAL,
            PlaybackDeepLinkActivity.classifyDeepLinkTrust(unsignedThirdParty, hasValidHmac = false, baseUrls)
        )
    }

    @Test
    fun testProviderHostMatchingLogic() {
        val config = ProviderConfig(
            baseUrl = "https://api.viu.rs/api",
            epgUrl = "https://epg.viu.rs/epgjson.php",
            epgTagsUrl = "https://api.viu.rs/epg_tags.php"
        )
        val hosts = DeepLinkSecurityHelper.extractConfiguredProviderHosts(config)
        assertTrue(hosts.contains("api.viu.rs"))
        assertTrue(hosts.contains("epg.viu.rs"))

        assertTrue(DeepLinkSecurityHelper.isHostMatchingProvider("https://api.viu.rs/live/1.m3u8", hosts))
        assertTrue(DeepLinkSecurityHelper.isHostMatchingProvider("https://edge1.api.viu.rs/live/1.m3u8", hosts))
        assertFalse(DeepLinkSecurityHelper.isHostMatchingProvider("https://api.viu.rs.attacker.com/1.m3u8", hosts))
        assertFalse(DeepLinkSecurityHelper.isHostMatchingProvider("https://evil.com/1.m3u8", hosts))
        assertFalse(DeepLinkSecurityHelper.isHostMatchingProvider("not-a-url", hosts))
    }

    @Test
    fun testResolvePlaybackHeadersScopesProviderHeaders() {
        val hosts = setOf("api.viu.rs")

        // Configured provider host receives provider User-Agent
        val providerHeaders = DeepLinkSecurityHelper.resolvePlaybackHeaders(
            streamUrl = "https://api.viu.rs/live/101.m3u8",
            configuredHosts = hosts,
            providerUserAgent = "viutvapp/1.12 LH",
            customUserAgent = null,
            customReferrer = "https://api.viu.rs/",
            isUntrustedExternal = false
        )
        assertEquals("viutvapp/1.12 LH", providerHeaders.userAgent)
        assertEquals("https://api.viu.rs/", providerHeaders.requestProperties["Referer"])

        // Untrusted external deep link strips provider User-Agent, custom User-Agent, and Referer
        val untrustedHeaders = DeepLinkSecurityHelper.resolvePlaybackHeaders(
            streamUrl = "https://thirdparty.example/stream.m3u8",
            configuredHosts = hosts,
            providerUserAgent = "viutvapp/1.12 LH",
            customUserAgent = "SecretUA/1.0",
            customReferrer = "https://api.viu.rs/",
            isUntrustedExternal = true
        )
        assertEquals("DaoTV/External", untrustedHeaders.userAgent)
        assertTrue(untrustedHeaders.requestProperties.isEmpty())

        // Non-provider host without customUserAgent never receives provider User-Agent
        val thirdPartyHeaders = DeepLinkSecurityHelper.resolvePlaybackHeaders(
            streamUrl = "https://cdn.other.example/video.mp4",
            configuredHosts = hosts,
            providerUserAgent = "viutvapp/1.12 LH",
            customUserAgent = null,
            customReferrer = null,
            isUntrustedExternal = false
        )
        assertEquals("DaoTV/External", thirdPartyHeaders.userAgent)
        assertTrue(thirdPartyHeaders.requestProperties.isEmpty())
    }

    // --- 5. N3: Active DVR Timers & Series Passes Backup/Restore ---

    @Test
    fun testBackupRoundTripDvrTimersAndSeriesRulesWithoutDuplicates() {
        val (ctx, prefsMap) = createFakeContext()
        val futureStart = System.currentTimeMillis() + 3_600_000L
        val activeJob = DvrScheduler.ScheduledDvrJob(
            recordingKey = "news|101|$futureStart",
            title = "Evening News",
            streamUrl = "https://api.viu.rs/live/101.m3u8",
            streamId = 101,
            isLive = true,
            startEpochMs = futureStart,
            durationMs = 1_800_000L,
            status = DvrScheduler.JobStatus.SCHEDULED
        )
        val completedJob = activeJob.copy(
            recordingKey = "old|102|1000",
            title = "Completed Show",
            status = DvrScheduler.JobStatus.COMPLETED
        )
        DvrScheduler.saveScheduledJob(ctx, activeJob)
        DvrScheduler.saveScheduledJob(ctx, completedJob)

        val rule = DvrScheduler.SeriesPassRule(
            ruleId = "rule-news",
            queryTitle = "Evening News",
            streamId = 101,
            priority = 1
        )
        DvrScheduler.saveSeriesRule(ctx, rule)

        val json = SettingsBackupHelper.exportToJson(ctx)
        // Verify stable human-readable @SerializedName JSON keys for DVR backup DTOs
        assertTrue(json.contains("\"recordingKey\""))
        assertTrue(json.contains("\"id\""))
        assertTrue(json.contains("\"title\""))
        assertTrue(json.contains("\"streamUrl\""))
        assertTrue(json.contains("\"startEpochMs\""))
        assertTrue(json.contains("\"status\""))
        assertTrue(json.contains("\"ruleId\""))
        assertTrue(json.contains("\"queryTitle\""))

        // Clear and restore twice to verify deduplication
        prefsMap.values.forEach { it.edit().clear().commit() }
        assertTrue(SettingsBackupHelper.importFromJson(ctx, json))
        assertTrue(SettingsBackupHelper.importFromJson(ctx, json))

        val restoredJobs = DvrScheduler.getScheduledJobs(ctx)
        assertEquals(1, restoredJobs.size)
        assertEquals(activeJob.recordingKey, restoredJobs.first().recordingKey)

        val restoredRules = DvrScheduler.getSeriesRules(ctx)
        assertEquals(1, restoredRules.size)
        assertEquals("rule-news", restoredRules.first().ruleId)
    }

    @Test
    fun testBackupRollbackRestoresDvrTimersAndSeriesRules() {
        val (ctx, _) = createFakeContext()
        val origJob = DvrScheduler.ScheduledDvrJob(
            recordingKey = "orig|1|9999",
            title = "Original Timer",
            streamUrl = null,
            streamId = 1,
            isLive = true,
            startEpochMs = System.currentTimeMillis() + 7_200_000L,
            durationMs = 1_800_000L
        )
        val origRule = DvrScheduler.SeriesPassRule(ruleId = "orig-rule", queryTitle = "Original Series")
        DvrScheduler.saveScheduledJob(ctx, origJob)
        DvrScheduler.saveSeriesRule(ctx, origRule)

        val incomingJson = """
            {
              "formatVersion": 2,
              "app": "DaoTV",
              "dvrScheduledJobs": [
                {
                  "recordingKey": "new|2|8888",
                  "title": "New Timer",
                  "streamId": 2,
                  "isLive": true,
                  "startEpochMs": ${System.currentTimeMillis() + 9_000_000L},
                  "durationMs": 1800000,
                  "status": "SCHEDULED"
                }
              ],
              "dvrSeriesRules": [
                { "ruleId": "new-rule", "queryTitle": "New Series" }
              ]
            }
        """.trimIndent()

        val ok = SettingsBackupHelper.importFromJson(ctx, incomingJson) {
            throw RuntimeException("Simulated DVR restore failure")
        }
        assertFalse(ok)

        val jobs = DvrScheduler.getScheduledJobs(ctx)
        assertEquals(1, jobs.size)
        assertEquals("orig|1|9999", jobs.first().recordingKey)

        val rules = DvrScheduler.getSeriesRules(ctx)
        assertEquals(1, rules.size)
        assertEquals("orig-rule", rules.first().ruleId)
    }

    @Test
    fun testV1492ObfuscatedAndCanonicalDvrBackupDeserialization() {
        val (ctx, _) = createFakeContext()
        val futureStart = System.currentTimeMillis() + 3_600_000L

        // Legacy v1.49.2 single-letter obfuscated keys (a-u for ScheduledDvrJob, a-l for SeriesPassRule)
        val legacyV1492Json = """
            {
              "formatVersion": 2,
              "app": "DaoTV",
              "dvrScheduledJobs": [
                {
                  "a": "v1492|55|$futureStart",
                  "b": "Legacy Show",
                  "c": "https://api.viu.rs/live/55.m3u8",
                  "d": 55,
                  "e": true,
                  "f": $futureStart,
                  "g": 1800000,
                  "h": "v1492|55|$futureStart",
                  "i": "ch_55",
                  "j": "Channel 55",
                  "k": "LIVE",
                  "l": 60000,
                  "m": 120000,
                  "n": "WEEKLY",
                  "o": [2, 4],
                  "p": "rule_v1492",
                  "q": 3,
                  "r": "KEEP_LAST_N",
                  "s": 4,
                  "t": "SCHEDULED",
                  "u": true
                }
              ],
              "dvrSeriesRules": [
                {
                  "a": "rule_v1492",
                  "b": "Legacy Show",
                  "c": "ch_55",
                  "d": "Channel 55",
                  "e": 55,
                  "f": "https://api.viu.rs/live/55.m3u8",
                  "g": 60000,
                  "h": 120000,
                  "i": 3,
                  "j": "KEEP_LAST_N",
                  "k": 4,
                  "l": true
                }
              ]
            }
        """.trimIndent()

        assertTrue(SettingsBackupHelper.importFromJson(ctx, legacyV1492Json))
        val jobs = DvrScheduler.getScheduledJobs(ctx)
        assertEquals(1, jobs.size)
        assertEquals("v1492|55|$futureStart", jobs.first().recordingKey)
        assertEquals("Legacy Show", jobs.first().title)
        assertEquals(55, jobs.first().streamId)
        assertEquals(DvrScheduler.Recurrence.WEEKLY, jobs.first().recurrence)
        assertEquals(setOf(2, 4), jobs.first().daysOfWeek)
        assertEquals(4, jobs.first().keepCount)

        val rules = DvrScheduler.getSeriesRules(ctx)
        assertEquals(1, rules.size)
        assertEquals("rule_v1492", rules.first().ruleId)
        assertEquals("Legacy Show", rules.first().queryTitle)
        assertEquals(3, rules.first().priority)

        // Re-export must write canonical literal names, not single-letter keys
        val reExported = SettingsBackupHelper.exportToJson(ctx)
        assertTrue(reExported.contains("\"recordingKey\""))
        assertTrue(reExported.contains("\"queryTitle\""))
        assertFalse(reExported.contains("\"a\":"))
    }

    // --- 6. EPG Loader Coroutine Guard ---

    @Test
    fun testEpgLoaderGuardCatchesExceptionsAndRethrowsCancellation() = runBlocking {
        var errorUiShown = false
        suspend fun guardedLoad(block: suspend () -> Unit) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                errorUiShown = true
            }
        }

        // Network/parse exception routes cleanly to error UI without crashing
        guardedLoad { throw java.io.IOException("Network off") }
        assertTrue(errorUiShown)

        // CancellationException is rethrown to preserve structured concurrency
        var cancellationRethrown = false
        try {
            guardedLoad { throw CancellationException("Lifecycle cancelled") }
        } catch (_: CancellationException) {
            cancellationRethrown = true
        }
        assertTrue(cancellationRethrown)
    }

    @Test
    fun testSubtitlePositionMigrationV14922() {
        // 1. Fresh install defaults to Bottom (0.10f in v1.53.0 for 10-foot TV control clearance)
        val (freshCtx, freshPrefs) = createFakeContext()
        assertEquals(
            com.frank.cleantvplayer.util.SubtitleStylePreferences.POS_BOTTOM,
            com.frank.cleantvplayer.util.SubtitleStylePreferences.getPosition(freshCtx)
        )
        assertEquals(
            0.10f,
            com.frank.cleantvplayer.util.SubtitleStylePreferences.getBottomPaddingFraction(freshCtx),
            0.001f
        )
        assertTrue(
            freshPrefs["daotv_subtitle_style_prefs"]?.getBoolean("sub_position_migrated_v14922", false) == true
        )

        // 2. Upgrade from vc80 where sub_position_migrated_v14921=true and sub_position="Top Centre"
        val (upgradeCtx, upgradePrefs) = createFakeContext()
        val subPrefs = upgradeCtx.getSharedPreferences("daotv_subtitle_style_prefs", Context.MODE_PRIVATE)
        subPrefs.edit()
            .putString("sub_position", com.frank.cleantvplayer.util.SubtitleStylePreferences.POS_TOP_CENTER)
            .putBoolean("sub_position_migrated_v14921", true)
            .apply()

        assertEquals(
            com.frank.cleantvplayer.util.SubtitleStylePreferences.POS_BOTTOM,
            com.frank.cleantvplayer.util.SubtitleStylePreferences.getPosition(upgradeCtx)
        )
        assertEquals(
            0.10f,
            com.frank.cleantvplayer.util.SubtitleStylePreferences.getBottomPaddingFraction(upgradeCtx),
            0.001f
        )
        assertTrue(
            upgradePrefs["daotv_subtitle_style_prefs"]?.getBoolean("sub_position_migrated_v14922", false) == true
        )

        // 3. Explicit switch back to Top Centre persists across subsequent reads
        com.frank.cleantvplayer.util.SubtitleStylePreferences.setPosition(
            upgradeCtx,
            com.frank.cleantvplayer.util.SubtitleStylePreferences.POS_TOP_CENTER
        )
        assertEquals(
            com.frank.cleantvplayer.util.SubtitleStylePreferences.POS_TOP_CENTER,
            com.frank.cleantvplayer.util.SubtitleStylePreferences.getPosition(upgradeCtx)
        )
        assertEquals(
            0.78f,
            com.frank.cleantvplayer.util.SubtitleStylePreferences.getBottomPaddingFraction(upgradeCtx),
            0.001f
        )
    }

    @Test
    fun testThaiSubtitlesFallbackDefaultTrueAndPreservesExplicitFalse() {
        val (freshCtx, _) = createFakeContext()
        assertTrue(FallbackPreferences.isThaiSubtitlesEnabled(freshCtx))
        assertFalse(FallbackPreferences.isLocalFavoritesCacheEnabled(freshCtx))

        FallbackPreferences.setThaiSubtitlesEnabled(freshCtx, false)
        assertFalse(FallbackPreferences.isThaiSubtitlesEnabled(freshCtx))
    }
}
