package com.frank.cleantvplayer

import com.frank.cleantvplayer.subtitles.OpenSubtitlesHasher
import com.frank.cleantvplayer.subtitles.SrtParser
import com.frank.cleantvplayer.subtitles.SubtitleEncodingNormalizer
import com.frank.cleantvplayer.subtitles.SubtitlePipelineConfig
import com.frank.cleantvplayer.subtitles.SubtitleSearchQuery
import com.frank.cleantvplayer.subtitles.SubtitleSource
import com.frank.cleantvplayer.subtitles.SubtitleStatus
import com.frank.cleantvplayer.subtitles.ThaiSubtitleManager
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.Charset

class ThaiSubtitlePipelineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun testConfig(
        subdlKey: String = "test-subdl-key",
        openSubsKey: String = "test-os-key",
        geminiKey: String = "test-gemini-key"
    ) = SubtitlePipelineConfig(
        subdlApiKey = subdlKey,
        openSubtitlesApiKey = openSubsKey,
        geminiApiKey = geminiKey,
        userAgent = "CleanTVPlayerTest/1.0",
        translationBatchSize = 2
    )

    private fun mockClient(handler: (Request) -> Response): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()
    }

    private fun jsonResponse(request: Request, code: Int, json: String): Response {
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .body(json.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()
    }

    private fun bytesResponse(request: Request, code: Int, bytes: ByteArray): Response {
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("OK")
            .body(bytes.toResponseBody("application/octet-stream".toMediaType()))
            .build()
    }

    @Test
    fun testSubdlUnpackFilesParsingAndRanking() {
        val subdlJson = """
            {
              "status": true,
              "subtitles": [
                {
                  "sd_id": 1001,
                  "release_name": "Severance.S01.720p.HDTV",
                  "lang": "TH",
                  "download_count": 50,
                  "unpack_files": [
                    {
                      "file_name": "Severance.S01E01.th.srt",
                      "url": "/subtitle/1001/s01e01.srt",
                      "lang": "TH"
                    },
                    {
                      "file_name": "Severance.S01E02.th.srt",
                      "url": "/subtitle/1001/s01e02.srt",
                      "lang": "TH"
                    },
                    {
                      "file_name": "readme.txt",
                      "url": "/subtitle/1001/readme.txt",
                      "lang": "TH"
                    }
                  ]
                },
                {
                  "sd_id": 1002,
                  "release_name": "Severance.S01.1080p.WEB-DL",
                  "lang": "TH",
                  "download_count": 420,
                  "unpack_files": [
                    {
                      "file_name": "Severance.S01E02.1080p.WEB-DL.th.srt",
                      "url": "https://dl.subdl.com/subtitle/1002/s01e02_webdl.srt",
                      "lang": "TH"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val manager = ThaiSubtitleManager(config = testConfig())
        val query = SubtitleSearchQuery(
            title = "Severance",
            tmdbId = "95396",
            isSeries = true,
            season = 1,
            episode = 2,
            releaseHint = "1080p WEB-DL"
        )

        val candidates = manager.parseSubdlResponse(subdlJson, query, "TH")

        assertEquals(2, candidates.size)
        // WEB-DL release hint + higher download count should rank first
        assertEquals("Severance.S01E02.1080p.WEB-DL.th.srt", candidates[0].label)
        assertEquals("https://dl.subdl.com/subtitle/1002/s01e02_webdl.srt?api_key=test-subdl-key", candidates[0].downloadUrl)
        // Relative URL from first entry should be resolved against subdlDownloadBaseUrl
        assertEquals("Severance.S01E02.th.srt", candidates[1].label)
        assertEquals("https://dl.subdl.com/subtitle/1001/s01e02.srt?api_key=test-subdl-key", candidates[1].downloadUrl)
    }

    @Test
    fun testOpenSubtitlesTier2FallbackTriggeredWhenSubdlReturnsZero() = runBlocking {
        val requestedUrls = mutableListOf<String>()
        var openSubsApiKeyHeader: String? = null
        var openSubsUserAgentHeader: String? = null
        var downloadPostBodySeen = false

        val localMedia = tempFolder.newFile("sample_movie.mkv").apply {
            writeBytes(ByteArray(131072) { (it % 251).toByte() })
        }
        val expectedHash = OpenSubtitlesHasher.computeMovieHash(localMedia)
        assertNotNull(expectedHash)

        val sampleThaiSrt = """
            1
            00:00:01,000 --> 00:00:03,000
            สวัสดีครับ
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val client = mockClient { req ->
            val url = req.url.toString()
            requestedUrls.add(url)
            when {
                url.contains("api.subdl.com/api/v1/subtitles") -> {
                    jsonResponse(req, 200, """{"status": true, "subtitles": []}""")
                }
                url.contains("api.opensubtitles.com/api/v1/subtitles") -> {
                    openSubsApiKeyHeader = req.header("Api-Key")
                    openSubsUserAgentHeader = req.header("User-Agent")
                    jsonResponse(
                        req,
                        200,
                        """
                        {
                          "total_count": 1,
                          "data": [
                            {
                              "id": "99",
                              "type": "subtitle",
                              "attributes": {
                                "language": "th",
                                "download_count": 300,
                                "ratings": 9.5,
                                "release": "Movie.2025.1080p.WEB-DL",
                                "files": [{"file_id": 778899, "cd_number": 1, "file_name": "movie.th.srt"}]
                              }
                            }
                          ]
                        }
                        """.trimIndent()
                    )
                }
                url.contains("api.opensubtitles.com/api/v1/download") -> {
                    assertEquals("POST", req.method)
                    downloadPostBodySeen = true
                    jsonResponse(
                        req,
                        200,
                        """{"link": "https://cdn.opensubtitles.test/778899.srt", "file_name": "movie.th.srt"}"""
                    )
                }
                url == "https://cdn.opensubtitles.test/778899.srt" -> {
                    bytesResponse(req, 200, sampleThaiSrt)
                }
                else -> jsonResponse(req, 404, """{"error": "not found"}""")
            }
        }

        val manager = ThaiSubtitleManager(
            config = testConfig(),
            httpClient = client,
            cacheDir = tempFolder.newFolder("cache")
        )
        val outputDir = tempFolder.newFolder("subs")
        val statuses = mutableListOf<SubtitleStatus>()

        val result = manager.fetchThaiSubtitle(
            query = SubtitleSearchQuery(
                title = "Sample Movie",
                tmdbId = "550",
                localMediaPath = localMedia.absolutePath
            ),
            outputDir = outputDir
        ) { statuses.add(it) }

        assertNotNull(result)
        assertEquals(SubtitleSource.OPENSUBTITLES, result!!.source)
        assertEquals("test-os-key", openSubsApiKeyHeader)
        assertEquals("CleanTVPlayerTest/1.0", openSubsUserAgentHeader)
        assertTrue(downloadPostBodySeen)
        assertTrue(requestedUrls.any { it.contains("moviehash=$expectedHash") })
        assertTrue(statuses.first() is SubtitleStatus.Searching)
        assertTrue(statuses.last() is SubtitleStatus.Loaded)
    }

    @Test
    fun testOpenSubtitlesNotCalledWhenTier1Succeeds() = runBlocking {
        val requestedUrls = mutableListOf<String>()
        val thaiSrt = "1\n00:00:01,000 --> 00:00:02,000\nทดสอบ\n".toByteArray(Charsets.UTF_8)

        val client = mockClient { req ->
            val url = req.url.toString()
            requestedUrls.add(url)
            when {
                url.contains("api.subdl.com/api/v1/subtitles") -> {
                    assertTrue(url.contains("season_number=1"))
                    assertTrue(url.contains("episode_number=2"))
                    jsonResponse(
                        req,
                        200,
                        """
                        {
                          "status": true,
                          "subtitles": [{
                            "release_name": "Test.1080p",
                            "lang": "TH",
                            "download_count": 100,
                            "unpack_files": [{"file_name": "test.S01E02.th.srt", "url": "/sub/test.th.srt", "lang": "TH"}]
                          }]
                        }
                        """.trimIndent()
                    )
                }
                url.startsWith("https://dl.subdl.com/sub/test.th.srt") -> {
                    assertTrue(url.contains("api_key=test-subdl-key"))
                    bytesResponse(req, 200, thaiSrt)
                }
                else -> jsonResponse(req, 500, """{"error": "unexpected call"}""")
            }
        }

        val manager = ThaiSubtitleManager(config = testConfig(), httpClient = client)
        val result = manager.fetchThaiSubtitle(
            SubtitleSearchQuery(title = "Test", tmdbId = "123", isSeries = true, season = 1, episode = 2),
            tempFolder.newFolder("subs_t1")
        )

        assertNotNull(result)
        assertEquals(SubtitleSource.SUBDL, result!!.source)
        assertFalse(requestedUrls.any { it.contains("opensubtitles.com") })
    }

    @Test
    fun testTis620AndWindows874ConversionToUtf8() {
        val thaiText = "1\n00:00:01,000 --> 00:00:03,500\nสวัสดีครับ ภาษาไทยที่ถูกต้อง น้ำดื่ม\n"
        val tisCharset = Charset.forName("TIS-620")
        val tisBytes = tisCharset.encode(thaiText).let { buf ->
            ByteArray(buf.remaining()).also { buf.get(it) }
        }

        assertFalse("TIS-620 bytes should not validate as UTF-8", SubtitleEncodingNormalizer.isValidUtf8(tisBytes))
        assertTrue("TIS-620 bytes should be detected as legacy Thai", SubtitleEncodingNormalizer.isLikelyTis620OrWindows874(tisBytes))

        val rawFile = tempFolder.newFile("legacy_thai.srt").apply { writeBytes(tisBytes) }
        val normalizedFile = SubtitleEncodingNormalizer.ensureThaiUtf8File(rawFile)

        val decoded = normalizedFile.readText(Charsets.UTF_8)
        assertEquals(thaiText, decoded)
        assertTrue(SubtitleEncodingNormalizer.isValidUtf8(normalizedFile.readBytes()))

        // Valid UTF-8 with BOM should have BOM stripped and remain intact
        val bomUtf8Bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + thaiText.toByteArray(Charsets.UTF_8)
        assertEquals(thaiText, SubtitleEncodingNormalizer.normalizeToUtf8String(bomUtf8Bytes))
    }

    @Test
    fun testTier3AiTranslationPreservesSrtTimestampsAndUsesCache() = runBlocking {
        val englishSrt = """
            1
            00:00:01,500 --> 00:00:04,200
            Hello, how are you?
            I am fine.

            2
            00:00:05,000 --> 00:00:08,750
            <i>Let's go home now.</i>
        """.trimIndent() + "\n"

        var geminiCalls = 0

        val client = mockClient { req ->
            val url = req.url.toString()
            when {
                url.contains("api.subdl.com/api/v1/subtitles") && url.contains("languages=TH") -> {
                    jsonResponse(req, 402, """{"error": "paid_api_required"}""")
                }
                url.contains("api.opensubtitles.com/api/v1/subtitles") -> {
                    jsonResponse(req, 200, """{"total_count": 0, "data": []}""")
                }
                url.contains("api.subdl.com/api/v1/subtitles") && url.contains("languages=EN") -> {
                    jsonResponse(
                        req,
                        200,
                        """
                        {
                          "status": true,
                          "subtitles": [{
                            "release_name": "Movie.2025.WEB-DL",
                            "lang": "EN",
                            "download_count": 900,
                            "unpack_files": [{"file_name": "movie.en.srt", "url": "/sub/movie.en.srt", "lang": "EN"}]
                          }]
                        }
                        """.trimIndent()
                    )
                }
                url.startsWith("https://dl.subdl.com/sub/movie.en.srt") -> {
                    bytesResponse(req, 200, englishSrt.toByteArray(Charsets.UTF_8))
                }
                url.contains("generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent") -> {
                    assertFalse("API key must not be in query string", url.contains("key="))
                    assertEquals("test-gemini-key", req.header("x-goog-api-key"))
                    geminiCalls++
                    if (geminiCalls == 1) {
                        // First call simulates HTTP 429 rate limit to verify exponential backoff retry
                        return@mockClient jsonResponse(req, 429, """{"error": "rate_limited"}""")
                    }
                    val translatedJson = """[{"i":0,"text":"สวัสดี เป็นยังไงบ้าง?\nฉันสบายดี"},{"i":1,"text":"<i>กลับบ้านกันเถอะ</i>"}]"""
                    val escaped = com.google.gson.Gson().toJson(translatedJson)
                    jsonResponse(
                        req,
                        200,
                        """
                        {
                          "candidates": [{
                            "content": {
                              "parts": [{"text": $escaped}]
                            }
                          }]
                        }
                        """.trimIndent()
                    )
                }
                else -> jsonResponse(req, 404, "{}")
            }
        }

        val cacheDir = tempFolder.newFolder("ai_cache")
        val outputDir = tempFolder.newFolder("ai_out")
        val manager = ThaiSubtitleManager(
            config = testConfig(),
            httpClient = client,
            cacheDir = cacheDir,
            retryBaseDelayMs = 0L
        )
        val statuses = mutableListOf<SubtitleStatus>()

        val query = SubtitleSearchQuery(
            title = "Test Movie",
            tmdbId = "424242",
            isSeries = true,
            season = 2,
            episode = 5
        )

        val firstResult = manager.fetchThaiSubtitle(query, outputDir) { statuses.add(it) }
        assertNotNull(firstResult)
        assertEquals(SubtitleSource.AI_TRANSLATED, firstResult!!.source)
        assertEquals(2, geminiCalls) // 1 rate-limited + 1 succeeded

        // Temporary English .srt should be deleted after translation
        assertTrue(outputDir.listFiles()?.none { it.name.contains("movie.en.srt") } == true)

        val translatedCues = SrtParser.parse(firstResult.file.readText(Charsets.UTF_8))
        assertEquals(2, translatedCues.size)
        // Cue indices and timestamps must remain strictly untouched
        assertEquals("1", translatedCues[0].index)
        assertEquals("00:00:01,500 --> 00:00:04,200", translatedCues[0].timestampLine)
        assertEquals("สวัสดี เป็นยังไงบ้าง?\nฉันสบายดี", translatedCues[0].text)

        assertEquals("2", translatedCues[1].index)
        assertEquals("00:00:05,000 --> 00:00:08,750", translatedCues[1].timestampLine)
        assertEquals("<i>กลับบ้านกันเถอะ</i>", translatedCues[1].text)

        assertTrue(statuses.any { it is SubtitleStatus.Searching })
        assertTrue(statuses.any { it is SubtitleStatus.Translating && it.message.contains("Translating batch 1/1") })
        assertTrue(statuses.last() is SubtitleStatus.Loaded)

        // Second call should hit local cache without calling Gemini again
        val cachedResult = manager.fetchThaiSubtitle(query, outputDir)
        assertNotNull(cachedResult)
        assertEquals(SubtitleSource.AI_TRANSLATED_CACHED, cachedResult!!.source)
        assertEquals(2, geminiCalls)
    }

    @Test
    fun testSrtParserWhitespaceBlocksAndSingleDigitHours() {
        val raw = "1\n0:00:01,250 --> 0:00:03,500\nLine one\n   \t  \n2\n00:00:04,000 --> 00:00:06,000\nLine two\n"
        val cues = SrtParser.parse(raw)
        assertEquals(2, cues.size)
        assertEquals("00:00:01,250 --> 00:00:03,500", cues[0].timestampLine)
        assertEquals("Line one", cues[0].text)
        assertEquals("Line two", cues[1].text)
    }

    @Test
    fun testOpenSubtitlesHasherRejectsFilesUnder64KiB() {
        val smallFile = tempFolder.newFile("tiny_video.mp4").apply {
            writeBytes(ByteArray(65535))
        }
        assertNull(OpenSubtitlesHasher.computeMovieHash(smallFile))
    }

    @Test
    fun testSubtitlePipelineConfigToStringRedactsSecrets() {
        val cfg = testConfig(
            subdlKey = "super-secret-subdl",
            openSubsKey = "super-secret-os",
            geminiKey = "super-secret-gemini"
        )
        val rendered = cfg.toString()
        assertFalse(rendered.contains("super-secret-subdl"))
        assertFalse(rendered.contains("super-secret-os"))
        assertFalse(rendered.contains("super-secret-gemini"))
        assertTrue(rendered.contains("<redacted:"))
    }

    @Test
    fun testSubdlDownload402FailsFastToTier2() = runBlocking {
        var subdlDownloadCalls = 0
        val thaiSrt = "1\n00:00:01,000 --> 00:00:02,000\nจาก Tier 2\n".toByteArray(Charsets.UTF_8)

        val client = mockClient { req ->
            val url = req.url.toString()
            when {
                url.contains("api.subdl.com/api/v1/subtitles") -> {
                    jsonResponse(
                        req,
                        200,
                        """
                        {
                          "status": true,
                          "subtitles": [
                            {
                              "release_name": "Candidate1",
                              "lang": "TH",
                              "download_count": 100,
                              "unpack_files": [{"file_name": "c1.th.srt", "url": "/sub/c1.th.srt", "lang": "TH"}]
                            },
                            {
                              "release_name": "Candidate2",
                              "lang": "TH",
                              "download_count": 90,
                              "unpack_files": [{"file_name": "c2.th.srt", "url": "/sub/c2.th.srt", "lang": "TH"}]
                            }
                          ]
                        }
                        """.trimIndent()
                    )
                }
                url.startsWith("https://dl.subdl.com/sub/") -> {
                    subdlDownloadCalls++
                    jsonResponse(req, 402, """{"error": "paid_api_required"}""")
                }
                url.contains("api.opensubtitles.com/api/v1/subtitles") -> {
                    jsonResponse(
                        req,
                        200,
                        """
                        {
                          "total_count": 1,
                          "data": [{
                            "id": "10",
                            "type": "subtitle",
                            "attributes": {
                              "language": "th",
                              "download_count": 50,
                              "ratings": 8.0,
                              "release": "Movie.TH",
                              "files": [{"file_id": 555, "cd_number": 1, "file_name": "movie.th.srt"}]
                            }
                          }]
                        }
                        """.trimIndent()
                    )
                }
                url.contains("api.opensubtitles.com/api/v1/download") -> {
                    jsonResponse(req, 200, """{"link": "https://cdn.os.test/555.srt"}""")
                }
                url == "https://cdn.os.test/555.srt" -> bytesResponse(req, 200, thaiSrt)
                else -> jsonResponse(req, 404, "{}")
            }
        }

        val statuses = mutableListOf<SubtitleStatus>()
        val manager = ThaiSubtitleManager(config = testConfig(), httpClient = client)
        val result = manager.fetchThaiSubtitle(
            SubtitleSearchQuery(title = "Paid Gate Movie", tmdbId = "101"),
            tempFolder.newFolder("subs_402")
        ) { statuses.add(it) }

        assertNotNull(result)
        assertEquals(SubtitleSource.OPENSUBTITLES, result!!.source)
        // Must fail fast on first 402 without looping through remaining SubDL candidates
        assertEquals(1, subdlDownloadCalls)
        assertTrue(statuses.any { it.message.contains("paid_api_required") })
    }

    @Test
    fun testCascadingSearchFallbackFromTmdbToCleanedTitle() = runBlocking {
        val requestedUrls = mutableListOf<String>()
        val thaiSrt = "1\n00:00:01,000 --> 00:00:02,000\nสวัสดี\n".toByteArray(Charsets.UTF_8)

        val client = mockClient { req ->
            val url = req.url.toString()
            requestedUrls.add(url)
            when {
                url.contains("api.subdl.com/api/v1/subtitles") && url.contains("tmdb_id=") -> {
                    jsonResponse(req, 200, """{"status": true, "subtitles": []}""")
                }
                url.contains("api.subdl.com/api/v1/subtitles") && url.contains("film_name=") -> {
                    jsonResponse(
                        req,
                        200,
                        """
                        {
                          "status": true,
                          "subtitles": [{
                            "release_name": "Dune.Part.Two",
                            "lang": "TH",
                            "download_count": 200,
                            "unpack_files": [{"file_name": "dune.th.srt", "url": "/sub/dune.th.srt", "lang": "TH"}]
                          }]
                        }
                        """.trimIndent()
                    )
                }
                url.startsWith("https://dl.subdl.com/sub/dune.th.srt") -> bytesResponse(req, 200, thaiSrt)
                else -> jsonResponse(req, 404, "{}")
            }
        }

        val manager = ThaiSubtitleManager(config = testConfig(), httpClient = client)
        val result = manager.fetchThaiSubtitle(
            SubtitleSearchQuery(title = "Dune: Part Two (2024) [4K] 2160p WEB-DL", tmdbId = "693134"),
            tempFolder.newFolder("subs_cascade")
        )

        assertNotNull(result)
        assertEquals(SubtitleSource.SUBDL, result!!.source)
        val titleQueryUrl = requestedUrls.firstOrNull { it.contains("film_name=") }
        assertNotNull(titleQueryUrl)
        // Year and release tags should be stripped from film_name
        assertFalse(titleQueryUrl!!.contains("2024"))
        assertFalse(titleQueryUrl.contains("2160p"))
        assertFalse(titleQueryUrl.contains("WEB-DL"))
    }

    @Test
    fun testFlexibleThaiLanguageMatchingAndVttSupport() {
        val subdlJson = """
            {
              "status": true,
              "subtitles": [
                {
                  "release_name": "Show.Thai",
                  "lang": "tha",
                  "download_count": 15,
                  "unpack_files": [{"file_name": "show.th.vtt", "url": "/sub/show.th.vtt", "lang": "thai"}]
                }
              ]
            }
        """.trimIndent()

        val manager = ThaiSubtitleManager(config = testConfig())
        val candidates = manager.parseSubdlResponse(
            subdlJson,
            SubtitleSearchQuery(title = "Show"),
            targetLanguage = "TH"
        )

        assertEquals(1, candidates.size)
        assertEquals("show.th.vtt", candidates[0].label)
        assertTrue(manager.matchesLanguage("tha", "th"))
        assertTrue(manager.matchesLanguage("thai", "TH"))
        assertTrue(manager.matchesLanguage("en-US", "en"))
    }

    @Test
    fun testProviderEnglishSubtitleShortcutIntoTier3Gemini() = runBlocking {
        val requestedUrls = mutableListOf<String>()
        val englishSrt = "1\n00:00:01,000 --> 00:00:03,000\nWelcome home\n"

        val client = mockClient { req ->
            val url = req.url.toString()
            requestedUrls.add(url)
            when {
                url.contains("api.subdl.com") -> jsonResponse(req, 200, """{"status": true, "subtitles": []}""")
                url.contains("api.opensubtitles.com") -> jsonResponse(req, 200, """{"total_count": 0, "data": []}""")
                url == "https://provider.cdn.test/subtitles/movie_en.srt" -> {
                    bytesResponse(req, 200, englishSrt.toByteArray(Charsets.UTF_8))
                }
                url.contains("generativelanguage.googleapis.com") -> {
                    val translatedJson = """[{"i":0,"text":"ยินดีต้อนรับกลับบ้าน"}]"""
                    val escaped = com.google.gson.Gson().toJson(translatedJson)
                    jsonResponse(req, 200, """{"candidates":[{"content":{"parts":[{"text":$escaped}]}}]}""")
                }
                else -> jsonResponse(req, 404, "{}")
            }
        }

        val manager = ThaiSubtitleManager(
            config = testConfig(subdlKey = "", openSubsKey = "", geminiKey = "test-gemini-key"),
            httpClient = client,
            cacheDir = tempFolder.newFolder("provider_cache"),
            retryBaseDelayMs = 0L
        )
        val result = manager.fetchThaiSubtitle(
            SubtitleSearchQuery(
                title = "Provider Shortcut Movie",
                tmdbId = "777",
                fallbackEnglishSubtitleUrl = "https://provider.cdn.test/subtitles/movie_en.srt"
            ),
            tempFolder.newFolder("provider_out")
        )

        assertNotNull(result)
        assertEquals(SubtitleSource.AI_TRANSLATED, result!!.source)
        assertTrue(result.file.readText(Charsets.UTF_8).contains("ยินดีต้อนรับกลับบ้าน"))
        // Should not query SubDL/OpenSubtitles for EN when provider English URL succeeded
        assertFalse(requestedUrls.any { it.contains("languages=EN") || it.contains("languages=en") })
    }

    @Test
    fun testGemini401FailsFastWithoutRetries() = runBlocking {
        var geminiCalls = 0
        val englishSrt = "1\n00:00:01,000 --> 00:00:03,000\nHello\n"

        val client = mockClient { req ->
            val url = req.url.toString()
            when {
                url == "https://provider.cdn.test/en.srt" -> bytesResponse(req, 200, englishSrt.toByteArray(Charsets.UTF_8))
                url.contains("generativelanguage.googleapis.com") -> {
                    geminiCalls++
                    jsonResponse(req, 401, """{"error": "unauthorized"}""")
                }
                else -> jsonResponse(req, 404, "{}")
            }
        }

        val manager = ThaiSubtitleManager(
            config = testConfig(subdlKey = "", openSubsKey = "", geminiKey = "bad-key"),
            httpClient = client,
            cacheDir = tempFolder.newFolder("401_cache"),
            retryBaseDelayMs = 0L
        )
        val result = manager.fetchThaiSubtitle(
            SubtitleSearchQuery(
                title = "Bad Key Movie",
                fallbackEnglishSubtitleUrl = "https://provider.cdn.test/en.srt"
            ),
            tempFolder.newFolder("401_out")
        )

        assertNull(result)
        assertEquals(1, geminiCalls)
    }

    @Test
    fun testSrtParserWebVttNormalization() {
        val vtt = """
            WEBVTT - Sample Track

            NOTE This comment should be ignored

            STYLE
            ::cue { color: white; }

            REGION
            id:top

            intro
            01:02.345 --> 01:05.678 align:start position:10%
            First WebVTT line

            1:02:03.004 --> 1:02:05.009
            Second WebVTT line
        """.trimIndent()

        val cues = SrtParser.parse(vtt)
        assertEquals(2, cues.size)
        assertEquals("1", cues[0].index)
        assertEquals("00:01:02,345 --> 00:01:05,678", cues[0].timestampLine)
        assertEquals("First WebVTT line", cues[0].text)

        assertEquals("2", cues[1].index)
        assertEquals("01:02:03,004 --> 01:02:05,009", cues[1].timestampLine)
        assertEquals("Second WebVTT line", cues[1].text)
    }

    @Test
    fun testMissingKeyStatusMessagesDistinguishAllBlankVsGeminiBlank() = runBlocking {
        val tempDir = tempFolder.newFolder("thai_sub_missing_keys")
        val allBlankConfig = SubtitlePipelineConfig(
            subdlApiKey = "",
            openSubtitlesApiKey = "",
            geminiApiKey = ""
        )
        val allBlankStatuses = mutableListOf<SubtitleStatus>()
        val allBlankResult = ThaiSubtitleManager(config = allBlankConfig).fetchThaiSubtitle(
            query = SubtitleSearchQuery(title = "UniqueMissingKeyTestMovie_${System.nanoTime()}"),
            outputDir = tempDir,
            onStatus = { allBlankStatuses.add(it) }
        )
        assertNull(allBlankResult)
        val allBlankNotFound = allBlankStatuses.filterIsInstance<SubtitleStatus.NotFound>().lastOrNull()
        assertNotNull(allBlankNotFound)
        assertTrue(allBlankNotFound!!.message.contains("SubDL/OpenSubtitles not configured"))

        val emptySearchClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"status":true,"subtitles":[],"data":[]}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val geminiBlankConfig = SubtitlePipelineConfig(
            subdlApiKey = "subdl_test_only",
            openSubtitlesApiKey = "",
            geminiApiKey = ""
        )
        val geminiBlankStatuses = mutableListOf<SubtitleStatus>()
        val geminiBlankResult = ThaiSubtitleManager(
            config = geminiBlankConfig,
            httpClient = emptySearchClient
        ).fetchThaiSubtitle(
            query = SubtitleSearchQuery(title = "UniqueGeminiBlankMovie_${System.nanoTime()}"),
            outputDir = tempDir,
            onStatus = { geminiBlankStatuses.add(it) }
        )
        assertNull(geminiBlankResult)
        val geminiBlankNotFound = geminiBlankStatuses.filterIsInstance<SubtitleStatus.NotFound>().lastOrNull()
        assertNotNull(geminiBlankNotFound)
        assertTrue(geminiBlankNotFound!!.message.contains("No Thai subtitles found on SubDL/OpenSubtitles"))
        assertTrue(geminiBlankNotFound.message.contains("optional Gemini API key"))
    }
}
