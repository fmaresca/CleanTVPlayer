package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.*
import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class ModelsAndApiTest {
    private val gson = Gson()

    @Test
    fun testAccountInfoParsing() {
        val json = """
            {
                "Username": "frank_vip",
                "First_Name": "Frank",
                "Last_Name": "M",
                "Your_Premium_Status": "Active",
                "Premium_Expires_on": "2027-12-31",
                "Account_Created_on": "2024-01-01"
            }
        """.trimIndent()
        val account = gson.fromJson(json, AccountInfo::class.java)
        assertEquals("frank_vip", account.username)
        assertEquals("Frank", account.firstName)
        assertEquals("M", account.lastName)
        assertEquals("Active", account.status)
        assertEquals("2027-12-31", account.expireDate)
        assertEquals("2024-01-01", account.createdDate)
    }

    @Test
    fun testTagParsing() {
        val json = """
            [
                {"parameter_name": "action_tag", "displayname": "Action & Adventure"},
                {"parameter_name": "drama_tag", "displayname": "Drama"},
                {"parameter_name": "comedy_tag", "displayname": "Comedy"}
            ]
        """.trimIndent()
        val tags = gson.fromJson(json, Array<Tag>::class.java).toList()
        assertEquals(3, tags.size)
        assertEquals("action_tag", tags[0].id)
        assertEquals("Action & Adventure", tags[0].name)
        assertEquals("Comedy", tags[2].name)
    }

    @Test
    fun testSupportInfoParsing() {
        val json = """
            {
                "message": "Contact support via portal",
                "qrcodeurl": "https://img.viu.rs/qr.png"
            }
        """.trimIndent()
        val support = gson.fromJson(json, SupportInfo::class.java)
        assertEquals("Contact support via portal", support.message)
        assertEquals("https://img.viu.rs/qr.png", support.qrCodeUrl)
    }

    @Test
    fun testStatusServicesParsing() {
        val json = """
            {
                "message1": "Service Normal",
                "message2": "Maintenance at 02:00",
                "message3": "All OK"
            }
        """.trimIndent()
        val status = gson.fromJson(json, StatusServices::class.java)
        assertEquals("Service Normal", status.message1)
        assertEquals("Maintenance at 02:00", status.message2)
        assertEquals("All OK", status.message3)
    }

    @Test
    fun testSeriesSeasonsAndEpisodesParsing() {
        val json = """
            {
                "serie_name": "Breaking News",
                "serie_overview": "A drama series",
                "serie_backdrop": "http://img.viu.rs/bn_backdrop.jpg",
                "seasons": [
                    {
                        "season_number": 1,
                        "episodes": [
                            {
                                "name": "Pilot",
                                "season": 1,
                                "episode_number": 1,
                                "episode_id": 101,
                                "cover": "http://img.viu.rs/ep1.jpg",
                                "description": "The first episode"
                            },
                            {
                                "name": "The Followup",
                                "season": 1,
                                "episode_number": 2,
                                "episode_id": 102,
                                "cover": "http://img.viu.rs/ep2.jpg",
                                "description": "The second episode"
                            }
                        ]
                    }
                ]
            }
        """.trimIndent()
        val listSeason = gson.fromJson(json, ListSeason::class.java)
        assertEquals("Breaking News", listSeason.name)
        assertEquals("A drama series", listSeason.overview)
        assertEquals("http://img.viu.rs/bn_backdrop.jpg", listSeason.backdrop)
        assertNotNull(listSeason.seasons)
        assertEquals(1, listSeason.seasons.size)

        val season1 = listSeason.seasons[0]
        assertEquals(1, season1.seasonNumber)
        assertNotNull(season1.episodes)
        assertEquals(2, season1.episodes.size)

        val ep1 = season1.episodes[0]
        assertEquals(101, ep1.episodeId)
        assertEquals(1, ep1.episodeNumber)
        assertEquals(1, ep1.season)
        assertEquals("Pilot", ep1.name)
        assertEquals("E1: Pilot", ep1.displayTitle)
        assertEquals("http://img.viu.rs/ep1.jpg", ep1.cover)

        val ep2 = season1.episodes[1]
        assertEquals(102, ep2.episodeId)
        assertEquals(2, ep2.episodeNumber)
        assertEquals("The Followup", ep2.name)
        assertEquals("E2: The Followup", ep2.displayTitle)
    }

    @Test
    fun testStreamLinksResponseParsing() {
        val json = """
            {
                "url": "https://stream.daotv.com/live/ch1/index.m3u8",
                "uhd_link": "https://stream.daotv.com/uhd.m3u8",
                "hd_link": "https://stream.daotv.com/hd.m3u8",
                "sd_link": "https://stream.daotv.com/sd.m3u8",
                "error": 0,
                "message": "Success"
            }
        """.trimIndent()
        val links = gson.fromJson(json, StreamLinksResponse::class.java)
        assertEquals("https://stream.daotv.com/live/ch1/index.m3u8", links.url)
        assertEquals("https://stream.daotv.com/uhd.m3u8", links.uhdLink)
        assertEquals("https://stream.daotv.com/hd.m3u8", links.hdLink)
        assertEquals("https://stream.daotv.com/sd.m3u8", links.sdLink)
        assertEquals(0, links.error)
        assertEquals("Success", links.message)
    }

    @Test
    fun testMediaItemFallbacks() {
        val seriesItem = MediaItem(
            code = 999,
            title = "Test Series",
            cover = "https://img.test/cover.jpg",
            isSeriesRaw = 1
        )
        assertEquals(999, seriesItem.streamId)
        assertEquals("https://img.test/cover.jpg", seriesItem.posterUrl)
        assertEquals("SERIES", seriesItem.type)
        assertTrue(seriesItem.isSeries)
        assertFalse(seriesItem.isLive)

        val liveItem = MediaItem(
            code = 101,
            title = "News 24",
            isLiveRaw = 1
        )
        assertEquals(101, liveItem.streamId)
        assertEquals("LIVE", liveItem.type)
        assertTrue(liveItem.isLive)
        assertFalse(liveItem.isSeries)

        val movieItem = MediaItem(
            code = 202,
            title = "Inception",
            background = "https://img.test/bg.jpg"
        )
        assertEquals(202, movieItem.streamId)
        assertEquals("https://img.test/bg.jpg", movieItem.posterUrl)
        assertEquals("MOVIE", movieItem.type)
    }

    @Test
    fun testRetryActionItem() {
        val item = RetryActionItem("featured", "Failed to load featured")
        assertEquals("featured", item.tag)
        assertEquals("Failed to load featured", item.message)
    }

    @Test
    fun testDeviceModeConstants() {
        assertEquals("auto", com.frank.cleantvplayer.util.DeviceModeManager.MODE_AUTO)
        assertEquals("tv", com.frank.cleantvplayer.util.DeviceModeManager.MODE_TV)
        assertEquals("phone", com.frank.cleantvplayer.util.DeviceModeManager.MODE_PHONE)
    }

    @Test
    fun testFavoriteModels() {
        val req = FavoriteRequest(stream_id = 123, title_id = 456, title_type = 1)
        assertEquals(123, req.stream_id)
        assertEquals(456, req.title_id)
        assertEquals(1, req.title_type)

        val json = """{"result": 1, "message": "Success"}"""
        val resp = gson.fromJson(json, FavoritesResponse::class.java)
        assertEquals(1, resp.result)
        assertEquals("Success", resp.message)
    }

    @Test
    fun testLiveStreamErrorModel() {
        val err = LiveStreamError(stream_id = 789, stream_name = "Sports 1", device = "Pixel 8")
        assertEquals(789, err.stream_id)
        assertEquals("Sports 1", err.stream_name)
        assertEquals("Pixel 8", err.device)
    }

    @Test
    fun testProviderSubtitlesAndStreamLinks() {
        val json = """
            {
                "live_link": "https://stream.viu.rs/live/101.m3u8",
                "bufferTime": 3,
                "maxbufferTime": 15,
                "rebufferTime": 5,
                "reconnectbufferTime": 4,
                "is_favorite": true,
                "subtitles": [
                    {
                        "URL": "https://sub.viu.rs/en.srt",
                        "display_language": "English",
                        "file_name": "en.srt",
                        "iso_lang": "en"
                    },
                    {
                        "URL": "https://sub.viu.rs/th.srt",
                        "display_language": "Thai",
                        "file_name": "th.srt",
                        "iso_lang": "th"
                    }
                ]
            }
        """.trimIndent()
        val streamLinks = gson.fromJson(json, StreamLinksResponse::class.java)
        assertEquals("https://stream.viu.rs/live/101.m3u8", streamLinks.url)
        assertEquals(3, streamLinks.bufferTime)
        assertEquals(15, streamLinks.maxbufferTime)
        assertEquals(5, streamLinks.rebufferTime)
        assertEquals(4, streamLinks.reconnectbufferTime)
        assertTrue(streamLinks.isFavorite)
        assertEquals(2, streamLinks.subtitles.size)
        assertEquals("English", streamLinks.subtitles[0].display_language)
        assertEquals("th", streamLinks.subtitles[1].iso_lang)
    }

    @Test
    fun testScheduleAndChannelArchive() {
        val json = """
            {
                "stream_id": 501,
                "name": "HBO HD",
                "tv_archive": 1,
                "tv_archive_duration": 7,
                "schedules": [
                    {
                        "name": "Movie Premiere",
                        "description": "Blockbuster movie",
                        "timestart": "2026-11-29 20:00:00",
                        "timeend": "2026-11-29 22:00:00",
                        "timezone": "UTC+7"
                    }
                ]
            }
        """.trimIndent()
        val ch = gson.fromJson(json, Channel::class.java)
        assertEquals(501, ch.streamId)
        assertEquals(1, ch.tv_archive)
        assertEquals(7, ch.tv_archive_duration)
        assertEquals(1, ch.schedules.size)
        assertEquals("Movie Premiere", ch.schedules[0].name)
        assertEquals("UTC+7", ch.schedules[0].timezone)
    }
}
