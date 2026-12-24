package com.frank.cleantvplayer

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.frank.cleantvplayer.data.ChannelSortMode
import com.frank.cleantvplayer.data.FavoriteRecord
import com.frank.cleantvplayer.data.FavoritesRepository
import com.frank.cleantvplayer.data.ImportedChannel
import com.frank.cleantvplayer.data.ImportedChannelRepository
import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.data.PlaybackPositionRepository
import com.frank.cleantvplayer.data.ReminderItem
import com.frank.cleantvplayer.data.ReminderRepository
import com.frank.cleantvplayer.data.SearchHistoryRepository
import com.frank.cleantvplayer.data.WatchLaterRepository
import com.frank.cleantvplayer.dvr.DvrRecorderService
import com.frank.cleantvplayer.util.AtomicFileHelper
import com.frank.cleantvplayer.util.FallbackPreferences
import com.frank.cleantvplayer.util.SettingsBackupHelper
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class V1495HardeningTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class InMemorySharedPreferences : SharedPreferences {
        private val map = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = synchronized(map) { map.toMutableMap() }
        override fun getString(key: String?, defValue: String?): String? = synchronized(map) { (map[key] as? String) ?: defValue }
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = synchronized(map) {
            @Suppress("UNCHECKED_CAST")
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        }
        override fun getInt(key: String?, defValue: Int): Int = synchronized(map) { (map[key] as? Int) ?: defValue }
        override fun getLong(key: String?, defValue: Long): Long = synchronized(map) { (map[key] as? Long) ?: defValue }
        override fun getFloat(key: String?, defValue: Float): Float = synchronized(map) { (map[key] as? Float) ?: defValue }
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = synchronized(map) { (map[key] as? Boolean) ?: defValue }
        override fun contains(key: String?): Boolean = synchronized(map) { map.containsKey(key) }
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
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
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
                synchronized(map) {
                    if (clearAll) map.clear()
                    for ((k, v) in pending) {
                        if (v == null) map.remove(k) else map[k] = v
                    }
                }
            }
        }
    }

    companion object {
        private val sharedTempDir: File by lazy {
            Files.createTempDirectory("daotv_v1495_test_").toFile().apply { deleteOnExit() }
        }
        private val sharedPrefsMap = linkedMapOf<String, SharedPreferences>()
        private val sharedFakeContext: Context by lazy {
            object : ContextWrapper(null) {
                override fun getApplicationContext(): Context = this
                override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                    val key = name ?: "default"
                    return synchronized(sharedPrefsMap) {
                        sharedPrefsMap.getOrPut(key) { InMemorySharedPreferences() }
                    }
                }
                override fun getFilesDir(): File = sharedTempDir
                override fun getCacheDir(): File = sharedTempDir
                override fun getPackageName(): String = "com.frank.cleantvplayer"
            }
        }
    }

    private fun freshContext(): Context {
        synchronized(sharedPrefsMap) {
            sharedPrefsMap.values.forEach { it.edit().clear().commit() }
        }
        sharedTempDir.listFiles()?.forEach { it.deleteRecursively() }
        listOf(
            "com.frank.cleantvplayer.data.PlaybackPositionRepository",
            "com.frank.cleantvplayer.data.ChannelPreferencesRepository",
            "com.frank.cleantvplayer.data.WatchLaterRepository",
            "com.frank.cleantvplayer.data.FavoritesRepository",
            "com.frank.cleantvplayer.data.ReminderRepository",
            "com.frank.cleantvplayer.data.SearchHistoryRepository",
            "com.frank.cleantvplayer.data.ImportedChannelRepository"
        ).forEach { clsName ->
            runCatching {
                val cls = Class.forName(clsName)
                val f = cls.getDeclaredField("instance")
                f.isAccessible = true
                f.set(null, null)
            }
        }
        return sharedFakeContext
    }

    // --- Step 1 (B2 + N3 residual): v40 Backup & Watchlist Preservation ---

    @Test
    fun testV40BackupRestoresFaithfullyAndUnrecognizedBackupFailsWithoutOverwriting() {
        val ctx = freshContext()
        val chanRepo = com.frank.cleantvplayer.data.ChannelPreferencesRepository.getInstance(ctx)
        val wlRepo = WatchLaterRepository.getInstance(ctx)

        // Pre-seed current prefs & dismissed watchlist
        chanRepo.setSortMode(ChannelSortMode.A_TO_Z)
        FallbackPreferences.setPlaybackBufferPreset(ctx, FallbackPreferences.BUFFER_PRESET_LARGE)
        wlRepo.dismissPortalWatchlistItems(listOf("existing_dismissed_1"))

        // Unrecognized/empty backup must fail cleanly and NOT overwrite current settings
        assertFalse(SettingsBackupHelper.importFromJson(ctx, """{"x":1,"y":"unknown"}"""))
        assertFalse(SettingsBackupHelper.importFromJson(ctx, """{"app":"DaoTV"}"""))
        assertEquals(ChannelSortMode.A_TO_Z, chanRepo.getSortMode())
        assertEquals(FallbackPreferences.BUFFER_PRESET_LARGE, FallbackPreferences.getPlaybackBufferPreset(ctx))
        assertTrue(wlRepo.getDismissedPortalWatchlistIds().contains("existing_dismissed_1"))

        // Pre-v1.49 (v39) backup without dismissedPortalWatchlist must preserve existing dismissedPortalWatchlist
        val v39Json = """
            {
              "a": 1,
              "b": "DaoTV",
              "c": 1700000000000,
              "f": "A_TO_Z",
              "j": "Large"
            }
        """.trimIndent()
        assertTrue(SettingsBackupHelper.importFromJson(ctx, v39Json))
        assertTrue(wlRepo.getDismissedPortalWatchlistIds().contains("existing_dismissed_1"))

        // Genuine v40-written obfuscated backup (c == "DaoTV") restores fields cleanly
        val v40Json = """
            {
              "a": 2,
              "b": 40,
              "c": "DaoTV",
              "d": 1700000000000,
              "g": "DEFAULT",
              "k": "Standard",
              "n": ["v40_dismissed"]
            }
        """.trimIndent()
        assertTrue(SettingsBackupHelper.importFromJson(ctx, v40Json))
        assertEquals(ChannelSortMode.DEFAULT, chanRepo.getSortMode())
        assertEquals(FallbackPreferences.BUFFER_PRESET_STANDARD, FallbackPreferences.getPlaybackBufferPreset(ctx))
        assertTrue(wlRepo.getDismissedPortalWatchlistIds().contains("v40_dismissed"))
    }

    // --- Step 2: DvrRecorderService JobRegistry Duplicate Guard & Identity Removal ---

    @Test
    fun testDvrJobRegistryDuplicateGuardAndIdentityRemoval() {
        val registry = DvrRecorderService.JobRegistry()
        val job1 = DvrRecorderService.JobControl(
            recordingKey = "rec|101|1000",
            title = "News",
            cancelToken = AtomicBoolean(false),
            keepPartialOnCancel = AtomicBoolean(true),
            hasAcquiredTuner = AtomicBoolean(false),
            notificationId = 2001
        )
        val duplicateJob = job1.copy(notificationId = 2010)

        assertTrue(registry.tryRegister("rec|101|1000", job1))
        assertEquals(1, registry.activeJobsCount.get())

        // Duplicate dispatch must be rejected without incrementing count or overwriting job1
        assertFalse(registry.tryRegister("rec|101|1000", duplicateJob))
        assertEquals(1, registry.activeJobsCount.get())
        assertTrue(registry.activeJobs["rec|101|1000"] === job1)

        // Removing with a different instance must be a no-op
        val (removedWrong, countAfterWrong) = registry.unregisterIfSame("rec|101|1000", duplicateJob)
        assertFalse(removedWrong)
        assertEquals(1, countAfterWrong)

        // Removing with the exact instance decrements to 0
        val (removedRight, countAfterRight) = registry.unregisterIfSame("rec|101|1000", job1)
        assertTrue(removedRight)
        assertEquals(0, countAfterRight)
        assertTrue(registry.activeJobs.isEmpty())
    }

    // --- Step 4: PlaybackPositionRepository Concurrency & Quarantine ---

    @Test
    fun testPlaybackPositionConcurrentSaveAndPruneIsolation() {
        val ctx = freshContext()
        val repo = PlaybackPositionRepository.getInstance(ctx)
        repo.clearAllPositions()

        val threads = 6
        val latch = CountDownLatch(threads)
        val pool = Executors.newFixedThreadPool(threads)
        for (i in 0 until threads) {
            pool.submit {
                try {
                    if (i % 2 == 0) {
                        repo.savePosition(
                            id = "vod_$i",
                            title = "Movie $i",
                            type = "MOVIE",
                            positionMs = 120_000L,
                            durationMs = 3_600_000L
                        )
                    } else {
                        repo.pruneOldEntries()
                    }
                } finally {
                    latch.countDown()
                }
            }
        }
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        pool.shutdown()

        // All 3 saved items (even indices 0, 2, 4) must be preserved without lost updates
        assertNotNull(repo.getPosition("vod_0"))
        assertNotNull(repo.getPosition("vod_2"))
        assertNotNull(repo.getPosition("vod_4"))
    }

    @Test
    fun testPlaybackPositionCorruptJsonQuarantinesAndSelfHeals() {
        val ctx = freshContext()
        val repo = PlaybackPositionRepository.getInstance(ctx)
        val prefs = ctx.getSharedPreferences("playback_positions_prefs", Context.MODE_PRIVATE)
        prefs.edit().putString("positions_map", "{corrupt_json").commit()

        assertTrue(repo.getAllContinueWatching().isEmpty())
        assertEquals("{corrupt_json", prefs.getString("positions_map_corrupt_backup", null))
        assertEquals(null, prefs.getString("positions_map", null))

        // Subsequent save must self-heal and persist across restarts
        repo.savePosition("vod_new", "New", "MOVIE", 10_000L, 100_000L)
        val newPos = repo.getPosition("vod_new")
        assertNotNull(newPos)
        assertEquals(10_000L, newPos!!.positionMs)
        assertTrue(prefs.getString("positions_map", "").orEmpty().contains("vod_new"))
    }

    // --- Step 6: AtomicFileHelper Write, Per-Item Recovery & Quarantine ---

    @Test
    fun testAtomicWritePerItemRecoveryAndQuarantine() {
        val dir = tempFolder.newFolder("atomic_test")
        val target = File(dir, "favorites.json")
        val gson = Gson()

        // 1. Atomic write leaves no .tmp file
        AtomicFileHelper.writeTextAtomic(target, """[{"id":"1","title":"Ch 1","type":"LIVE"}]""")
        assertTrue(target.exists())
        assertFalse(File(dir, "favorites.json.tmp").exists())

        // 2. Per-item recovery skips only malformed element
        AtomicFileHelper.writeTextAtomic(
            target,
            """[{"id":"1","title":"Ch 1","type":"LIVE"}, "not_an_object", {"id":"2","title":"Ch 2","type":"MOVIE"}]"""
        )
        val recovered = AtomicFileHelper.readJsonListWithRecovery(target, gson, FavoriteRecord::class.java)
        assertFalse(recovered.quarantined)
        assertEquals(2, recovered.items.size)
        assertEquals("1", recovered.items[0].id)
        assertEquals("2", recovered.items[1].id)

        // 3. Wholly unparseable JSON is quarantined to .bak-<timestamp>
        target.writeText("{{{broken_json")
        val quarantined = AtomicFileHelper.readJsonListWithRecovery(target, gson, FavoriteRecord::class.java)
        assertTrue(quarantined.quarantined)
        assertNotNull(quarantined.quarantinedFile)
        assertTrue(quarantined.quarantinedFile!!.name.startsWith("favorites.json.bak-"))
        assertTrue(quarantined.quarantinedFile!!.exists())

        // 4. API 24-25 renameTo fallback path works without java.nio.file
        val api24Target = File(dir, "api24_test.json")
        AtomicFileHelper.writeTextAtomic(api24Target, """[{"id":"9","title":"API24","type":"LIVE"}]""", sdkInt = 24)
        assertTrue(api24Target.exists())
        assertFalse(File(dir, "api24_test.json.tmp").exists())
        val api24Bak = AtomicFileHelper.quarantineFile(api24Target, sdkInt = 24)
        assertNotNull(api24Bak)
        assertTrue(api24Bak!!.exists())
        assertFalse(api24Target.exists())
    }

    @Test
    fun testQuarantineFlagLifecycleClearsAfterSalvageAcrossRepositories() {
        val ctx = freshContext()
        val filesDir = ctx.filesDir
        listOf(
            "favorites.json",
            "watch_later.json",
            "reminders.json",
            "search_history.json",
            "imported_channels.json"
        ).forEach { name ->
            File(filesDir, name).writeText("{{{corrupt")
        }

        val favRepo = FavoritesRepository.getInstance(ctx)
        val wlRepo = WatchLaterRepository.getInstance(ctx)
        val remRepo = ReminderRepository.getInstance(ctx)
        val searchRepo = SearchHistoryRepository.getInstance(ctx)
        val impRepo = ImportedChannelRepository.getInstance(ctx)

        // In-session additions must persist instead of being suppressed forever
        favRepo.addFavorite(MediaItem(code = 1, rawId = "fav1", title = "Fav 1", explicitType = "LIVE"))
        wlRepo.add(MediaItem(code = 2, rawId = "wl1", title = "WL 1", explicitType = "MOVIE"))
        remRepo.addReminder(ReminderItem(id = "rem1", channelId = "ch1", channelName = "Ch 1", programTitle = "Prog", startEpochMs = 9_999_999_999_999L))
        searchRepo.addSearch("thai news")
        impRepo.saveChannels(listOf(ImportedChannel(id = "imp1", name = "Imp 1", streamUrl = "https://example.com/1.m3u8")))

        // Simulate restart by resetting singletons
        val freshCtx = sharedFakeContext
        listOf(
            "com.frank.cleantvplayer.data.FavoritesRepository",
            "com.frank.cleantvplayer.data.WatchLaterRepository",
            "com.frank.cleantvplayer.data.ReminderRepository",
            "com.frank.cleantvplayer.data.SearchHistoryRepository",
            "com.frank.cleantvplayer.data.ImportedChannelRepository"
        ).forEach { clsName ->
            val f = Class.forName(clsName).getDeclaredField("instance")
            f.isAccessible = true
            f.set(null, null)
        }

        assertTrue(FavoritesRepository.getInstance(freshCtx).isFavorite("LIVE", "fav1"))
        assertTrue(WatchLaterRepository.getInstance(freshCtx).isWatchLater("wl1"))
        assertTrue(ReminderRepository.getInstance(freshCtx).getAllReminders().any { it.id == "rem1" })
        assertTrue(SearchHistoryRepository.getInstance(freshCtx).getRecentSearches().contains("thai news"))
        assertEquals(1, ImportedChannelRepository.getInstance(freshCtx).getChannels().size)
    }

    @Test
    fun testTransactionalBackupRollbackRestoresPositionsImportedAndSearchHistory() {
        val ctx = freshContext()
        val posRepo = PlaybackPositionRepository.getInstance(ctx)
        val impRepo = ImportedChannelRepository.getInstance(ctx)
        val searchRepo = SearchHistoryRepository.getInstance(ctx)

        posRepo.savePosition("orig_pos", "Orig Movie", "MOVIE", 45_000L, 600_000L)
        impRepo.saveChannels(listOf(ImportedChannel(id = "orig_ch", name = "Orig Ch", streamUrl = "https://example.com/orig.m3u8")), "https://example.com/list.m3u")
        searchRepo.addSearch("orig query")

        val incomingJson = """
            {
              "formatVersion": 2,
              "app": "DaoTV",
              "playbackPositions": [
                { "id": "new_pos", "title": "New Movie", "type": "MOVIE", "positionMs": 90000, "durationMs": 500000, "updatedAt": 1700000000000 }
              ],
              "importedChannels": [
                { "id": "new_ch", "name": "New Ch", "streamUrl": "https://example.com/new.m3u8" }
              ],
              "searchHistory": ["new query"]
            }
        """.trimIndent()

        val ok = SettingsBackupHelper.importFromJson(ctx, incomingJson) {
            throw RuntimeException("Simulated mid-restore failure")
        }
        assertFalse(ok)

        assertNotNull(posRepo.getPosition("orig_pos"))
        assertEquals(null, posRepo.getPosition("new_pos"))
        assertEquals(listOf("orig_ch"), impRepo.getChannels().map { it.id })
        assertEquals(listOf("orig query"), searchRepo.getRecentSearches())
    }
}
