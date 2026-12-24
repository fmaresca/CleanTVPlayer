package com.frank.cleantvplayer

import androidx.media3.common.PlaybackException
import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.playback.AbrQualityCap
import com.frank.cleantvplayer.playback.BackupFeedFailover
import com.frank.cleantvplayer.playback.CmcdHeaderHelper
import com.frank.cleantvplayer.playback.EpisodeIdentityHelper
import com.frank.cleantvplayer.playback.LiveChannelEntry
import com.frank.cleantvplayer.playback.LiveChannelRingBuffer
import com.frank.cleantvplayer.playback.PlaybackErrorClassifier
import com.frank.cleantvplayer.playback.TalkBackLabelHelper
import com.frank.cleantvplayer.playback.UpNextCountdownPolicy
import com.frank.cleantvplayer.playback.VodPlaybackSpeedPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V117FeatureTest {

    @Test
    fun buildConfig_versionIs1521Vc118() {
        assertEquals("1.52.3", BuildConfig.VERSION_NAME)
        assertEquals(120, BuildConfig.VERSION_CODE)
    }

    @Test
    fun liveChannelRingBuffer_flipsBetweenLastTwoChannels() {
        val ring = LiveChannelRingBuffer()
        val ch1 = LiveChannelEntry("https://p.example/1.m3u8", "News 1", 1)
        val ch2 = LiveChannelEntry("https://p.example/2.m3u8", "Sports 2", 2)
        ring.record(ch1)
        assertNull(ring.peekPrevious())
        ring.record(ch2)
        ring.record(ch2) // idempotent duplicate
        assertEquals(1, ring.peekPrevious()?.streamId)
        val flipped = ring.flip()
        assertEquals(1, flipped?.streamId)
        assertEquals(2, ring.peekPrevious()?.streamId)
    }

    @Test
    fun abrQualityCap_fromPrefKeyAndValues() {
        assertEquals(AbrQualityCap.AUTO, AbrQualityCap.fromPrefKey(null))
        assertEquals(AbrQualityCap.DATA_SAVER, AbrQualityCap.fromPrefKey("data_saver"))
        assertEquals(AbrQualityCap.HD_720P, AbrQualityCap.fromPrefKey("720p"))
        assertEquals(AbrQualityCap.FHD_1080P, AbrQualityCap.fromPrefKey("1080p"))
        assertEquals(AbrQualityCap.UHD_4K, AbrQualityCap.fromPrefKey("4k"))
        assertEquals(1280, AbrQualityCap.HD_720P.maxWidth)
        assertEquals(720, AbrQualityCap.HD_720P.maxHeight)
    }

    @Test
    fun backupFeedFailover_circuitBreakerRespectsCooldownAndProviderUrlsOnly() {
        val failover = BackupFeedFailover(cooldownMs = 10_000L, maxFailuresPerUrl = 1)
        assertNull(failover.selectNextUrl(listOf("https://a.example/s.m3u8"), "https://a.example/s.m3u8", 0L))
        val urls = listOf("https://a.example/s.m3u8", "https://b.example/s.m3u8")
        assertEquals("https://b.example/s.m3u8", failover.selectNextUrl(urls, urls[0], 100L))
        // Now b fails too within cooldown; both tripped -> returns null
        assertNull(failover.selectNextUrl(urls, urls[1], 200L))
        // After cooldown, a is eligible again
        assertEquals("https://a.example/s.m3u8", failover.selectNextUrl(urls, urls[1], 20_000L))
    }

    @Test
    fun playbackErrorClassifier_taxonomyAndRetryOnce() {
        val net = PlaybackErrorClassifier.classify(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        assertEquals(PlaybackErrorClassifier.Category.NETWORK, net)
        assertTrue(PlaybackErrorClassifier.shouldRetryOnce(net, 0))
        assertFalse(PlaybackErrorClassifier.shouldRetryOnce(net, 1))

        assertEquals(
            PlaybackErrorClassifier.Category.DECODER,
            PlaybackErrorClassifier.classify(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED)
        )
        assertEquals(
            PlaybackErrorClassifier.Category.DRM,
            PlaybackErrorClassifier.classify(PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED)
        )
        assertEquals(
            PlaybackErrorClassifier.Category.MANIFEST,
            PlaybackErrorClassifier.classify(PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED)
        )
    }

    @Test
    fun cmcdHeaderHelper_offEmitsNothingAndOnUsesAllowListedKeysOnly() {
        val off = CmcdHeaderHelper.buildHeaders(enabled = false, sessionId = "abc", bufferLengthMs = 5000L, bitrateKbps = 4000)
        assertTrue(off.isEmpty())

        val on = CmcdHeaderHelper.buildHeaders(
            enabled = true,
            sessionId = CmcdHeaderHelper.newSessionId(),
            bufferLengthMs = 5432L,
            bitrateKbps = 4200,
            streamingFormat = "h",
            isLive = true
        )
        assertTrue(on.containsKey("CMCD-Session"))
        assertTrue(on.containsKey("CMCD-Request"))
        assertTrue(on.containsKey("CMCD-Object"))
        assertFalse(on.values.joinToString().contains("cid="))
        assertTrue(on["CMCD-Session"]!!.contains("sf=h"))
        assertTrue(on["CMCD-Session"]!!.contains("st=l"))
    }

    @Test
    fun syntheticManifests_hlsSteeringAndDashMultiLocationShape() {
        val hlsSteering = """
            #EXTM3U
            #EXT-X-CONTENT-STEERING:SERVER-URI="https://steer.example/v1",PATHWAY-ID="CDN-A"
            #EXT-X-STREAM-INF:BANDWIDTH=4000000,PATHWAY-ID="CDN-A"
            https://cdn-a.example/prog.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=4000000,PATHWAY-ID="CDN-B"
            https://cdn-b.example/prog.m3u8
        """.trimIndent()
        assertTrue(hlsSteering.contains("EXT-X-CONTENT-STEERING"))
        assertTrue(hlsSteering.contains("PATHWAY-ID=\"CDN-B\""))

        val dashMultiLoc = """
            <MPD>
              <Location>https://primary.example/manifest.mpd</Location>
              <Location>https://secondary.example/manifest.mpd</Location>
            </MPD>
        """.trimIndent()
        val locations = Regex("<Location>(.*?)</Location>").findAll(dashMultiLoc).map { it.groupValues[1] }.toList()
        assertEquals(2, locations.size)
        val failover = BackupFeedFailover()
        assertEquals("https://secondary.example/manifest.mpd", failover.selectNextUrl(locations, locations[0]))
    }

    @Test
    fun episodeIdentityAndUpNextPolicy() {
        assertEquals("S02E07", EpisodeIdentityHelper.formatSxxExx(2, 7))
        val parsed = EpisodeIdentityHelper.parseSxxExx("Show.Name.s03e12.1080p")
        assertNotNull(parsed)
        assertEquals("S03E12", parsed!!.format())

        assertFalse(UpNextCountdownPolicy.shouldShowUpNext(true, true, false, 10_000L, 100_000L, false))
        assertTrue(UpNextCountdownPolicy.shouldShowUpNext(true, true, false, 85_000L, 100_000L, false))
        assertTrue(UpNextCountdownPolicy.shouldShowUpNext(true, true, true, 0L, 0L, false))
        assertFalse(UpNextCountdownPolicy.shouldShowUpNext(true, true, false, 95_000L, 100_000L, true))
    }

    @Test
    fun talkBackLabelsAndVodSpeedPolicy() {
        val lbl = TalkBackLabelHelper.channelLabel("Thai PBS", "Evening News", isStarred = true, isPlaying = true)
        assertTrue(lbl.contains("Favorited"))
        assertTrue(lbl.contains("Playing"))

        assertEquals(1.0f, VodPlaybackSpeedPolicy.resolveSpeed(isLive = true, requestedSpeed = 1.5f), 0.001f)
        assertEquals(1.5f, VodPlaybackSpeedPolicy.resolveSpeed(isLive = false, requestedSpeed = 1.5f), 0.001f)
        assertEquals(2.0f, VodPlaybackSpeedPolicy.resolveSpeed(isLive = false, requestedSpeed = 4.0f), 0.001f)
        assertEquals(0.75f, VodPlaybackSpeedPolicy.resolveSpeed(isLive = false, requestedSpeed = 0.25f), 0.001f)
    }

    @Test
    fun liveGuideNavigator_matchesTvGuideItemsAndTrendingPopularRows() {
        assertTrue(com.frank.cleantvplayer.ui.LiveGuideNavigator.isTvGuideOrPopularChannelRow("Live TV - Trending"))
        assertTrue(com.frank.cleantvplayer.ui.LiveGuideNavigator.isTvGuideOrPopularChannelRow("Live TV-Trending"))
        assertTrue(com.frank.cleantvplayer.ui.LiveGuideNavigator.isTvGuideOrPopularChannelRow("My Popular Channels"))
        assertTrue(com.frank.cleantvplayer.ui.LiveGuideNavigator.isTvGuideOrPopularChannelRow("Live Channels"))
        assertFalse(com.frank.cleantvplayer.ui.LiveGuideNavigator.isTvGuideOrPopularChannelRow("Movies"))

        assertTrue(com.frank.cleantvplayer.ui.LiveGuideNavigator.isTvGuideItem(MediaItem(title = "TV Guide")))
        assertTrue(com.frank.cleantvplayer.ui.LiveGuideNavigator.isTvGuideItem(MediaItem(title = "📺 TV Guide")))
        assertTrue(com.frank.cleantvplayer.ui.LiveGuideNavigator.isTvGuideItem(MediaItem(title = "Live TV EPG Guide", isLiveRaw = 1)))
        assertFalse(com.frank.cleantvplayer.ui.LiveGuideNavigator.isTvGuideItem(MediaItem(title = "Die Hard")))
    }

    @Test
    fun epgCategoryHelper_needsLaunchRefreshAndPropagatesFlatCache() {
        val ch = com.frank.cleantvplayer.data.Channel(
            streamId = 101,
            name = "Test Channel",
            streamUrl = "https://example.com/101.m3u8"
        )
        val group = com.frank.cleantvplayer.data.EpgGroup(title = "News", channels = listOf(ch))
        com.frank.cleantvplayer.data.EpgCategoryHelper.updateCachedGroups(listOf(group))
        assertEquals(1, com.frank.cleantvplayer.data.EpgCategoryHelper.getCachedFlatChannels().size)
        assertTrue(com.frank.cleantvplayer.data.EpgCategoryHelper.needsLaunchRefresh(nowMs = System.currentTimeMillis() + 60L * 60L * 1000L))
    }
}
