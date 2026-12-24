package com.frank.cleantvplayer

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.frank.cleantvplayer.data.FavoriteRecord
import com.frank.cleantvplayer.data.ImportedChannel
import com.frank.cleantvplayer.data.ImportedChannelRepository
import com.frank.cleantvplayer.data.ReminderItem
import com.frank.cleantvplayer.data.ReminderRepository
import com.frank.cleantvplayer.tv.HomeScreenSyncManager
import com.frank.cleantvplayer.ui.PlaybackDeepLinkActivity
import com.frank.cleantvplayer.util.AtomicFileHelper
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
import java.io.IOException
import java.nio.file.Files

class V1497AuditFixTest {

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
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) pending[key] = null }
            override fun clear() = apply { clearAll = true; pending.clear() }
            override fun commit(): Boolean { apply(); return true }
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
            Files.createTempDirectory("daotv_v1497_test_").toFile().apply { deleteOnExit() }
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

    private fun resetSingletonsAndState(): Context {
        synchronized(sharedPrefsMap) {
            sharedPrefsMap.values.forEach { it.edit().clear().commit() }
        }
        sharedTempDir.listFiles()?.forEach { it.deleteRecursively() }
        listOf(
            "com.frank.cleantvplayer.data.ImportedChannelRepository",
            "com.frank.cleantvplayer.data.ReminderRepository",
            "com.frank.cleantvplayer.data.FavoritesRepository",
            "com.frank.cleantvplayer.data.WatchLaterRepository",
            "com.frank.cleantvplayer.data.SearchHistoryRepository",
            "com.frank.cleantvplayer.data.PlaybackPositionRepository",
            "com.frank.cleantvplayer.data.ChannelPreferencesRepository"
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

    // --- Step 1 (V1): API >= 26 atomic-move IOException falls back cleanly ---

    @Test
    fun testApi26AtomicMoveFailureFallsBackAndWritesIntact() {
        val dir = tempFolder.newFolder("v1_fallback")
        val target = File(dir, "data.json")
        target.writeText("old_data")

        AtomicFileHelper.writeTextAtomicInternal(
            file = target,
            content = "new_data_ok",
            sdkInt = 26,
            api26MoveFn = { _, _ ->
                // Simulate Files.move throwing IOException handled inside Api26NioHelper -> returns false
                try {
                    throw IOException("Simulated FileSystemException on TV volume")
                } catch (_: Exception) {
                    false
                }
            },
            renameFn = { src, dst -> src.renameTo(dst) }
        )

        assertEquals("new_data_ok", target.readText(Charsets.UTF_8))
        assertFalse(File(dir, "data.json.tmp").exists())
        assertFalse(File(dir, "data.json.stage").exists())
    }

    // --- Step 3 (V3): API 24/25 rename failure + mid-copy error never truncates dst ---

    @Test
    fun testApi24RenameFailureAndMidCopyErrorPreservesDestination() {
        val dir = tempFolder.newFolder("v3_stage")
        val target = File(dir, "live.json")
        target.writeText("existing_valid_content")

        var threw = false
        try {
            AtomicFileHelper.writeTextAtomicInternal(
                file = target,
                content = "replacement_payload",
                sdkInt = 24,
                renameFn = { _, _ -> false },
                copyFn = { _, stage ->
                    stage.writeText("partial_")
                    throw IOException("Simulated mid-copy ENOSPC")
                }
            )
        } catch (_: IOException) {
            threw = true
        }

        assertTrue(threw)
        assertEquals("existing_valid_content", target.readText(Charsets.UTF_8))
        assertFalse(File(dir, "live.json.stage").exists())
    }

    // --- Step 4 (V4): Loader narrows catches from Throwable ---

    @Test
    fun testLoaderDoesNotQuarantineOnOomOrIoExceptionButQuarantinesOnJsonSyntaxException() {
        val dir = tempFolder.newFolder("v4_loader")
        val file = File(dir, "favorites.json")
        val validJson = """[{"id":"1","title":"Ch1","type":"LIVE"}]"""
        file.writeText(validJson)
        val gson = Gson()

        // 1. OutOfMemoryError must propagate and NOT quarantine
        var oomPropagated = false
        try {
            AtomicFileHelper.readJsonListWithRecoveryInternal(
                file = file,
                gson = gson,
                clazz = FavoriteRecord::class.java,
                readTextFn = { throw OutOfMemoryError("Simulated OOM") }
            )
        } catch (_: OutOfMemoryError) {
            oomPropagated = true
        }
        assertTrue(oomPropagated)
        assertTrue(file.exists())
        assertEquals(0, dir.listFiles { _, name -> name.contains(".bak-") }?.size ?: 0)

        // 2. Transient IOException must NOT quarantine
        val ioResult = AtomicFileHelper.readJsonListWithRecoveryInternal(
            file = file,
            gson = gson,
            clazz = FavoriteRecord::class.java,
            readTextFn = { throw IOException("Simulated transient read error") }
        )
        assertTrue(ioResult.quarantined) // suppresses overwrite
        assertEquals(null, ioResult.quarantinedFile) // no .bak rename!
        assertTrue(file.exists())
        assertEquals(0, dir.listFiles { _, name -> name.contains(".bak-") }?.size ?: 0)

        // 3. JsonSyntaxException MUST quarantine to .bak-<ts>
        file.writeText("{not_valid_json")
        val syntaxResult = AtomicFileHelper.readJsonListWithRecovery(file, gson, FavoriteRecord::class.java)
        assertTrue(syntaxResult.quarantined)
        assertNotNull(syntaxResult.quarantinedFile)
        assertTrue(syntaxResult.quarantinedFile!!.name.startsWith("favorites.json.bak-"))
        assertTrue(syntaxResult.quarantinedFile!!.exists())
        assertFalse(file.exists())
    }

    // --- Step 2 (V2): Pre-sync deep-link confirm gate ---

    @Test
    fun testDeepLinkConfirmGateBlocksOldHmacPreSyncAndAllowsPostSync() {
        assertTrue(
            PlaybackDeepLinkActivity.shouldBlockPreSyncConfirm(
                hasValidHmac = false,
                needsHmacUpgrade = true
            )
        )
        assertFalse(
            PlaybackDeepLinkActivity.shouldBlockPreSyncConfirm(
                hasValidHmac = false,
                needsHmacUpgrade = false
            )
        )
        assertFalse(
            PlaybackDeepLinkActivity.shouldBlockPreSyncConfirm(
                hasValidHmac = true,
                needsHmacUpgrade = true
            )
        )
    }

    // --- Step 5 (M1): ImportedChannelRepository metadata key preservation ---

    @Test
    fun testImportedChannelRepositoryPreservesSourceUrlAndLastUpdatedAcrossRestart() {
        val ctx = resetSingletonsAndState()
        val repo1 = ImportedChannelRepository.getInstance(ctx)
        val channels = listOf(
            ImportedChannel(id = "c1", name = "Channel 1", streamUrl = "https://example.com/1.m3u8")
        )
        repo1.saveChannels(channels, "https://example.com/list.m3u")

        // Reset singleton to force a fresh disk load
        val field = ImportedChannelRepository::class.java.getDeclaredField("instance")
        field.isAccessible = true
        field.set(null, null)

        val repo2 = ImportedChannelRepository.getInstance(ctx)
        assertEquals("https://example.com/list.m3u", repo2.getSourceUrl())
        assertTrue(repo2.getLastUpdated() > 0L)
        assertEquals(1, repo2.getChannels().size)
        assertEquals("c1", repo2.getChannels().first().id)
    }

    // --- Step 6: B1 transactional restore rollback for reminders ---

    @Test
    fun testBackupRollbackRestoresPreExistingRemindersAndDiscardsNewReminders() {
        val ctx = resetSingletonsAndState()
        val remRepo = ReminderRepository.getInstance(ctx)
        val future1 = System.currentTimeMillis() + 3_600_000L
        val future2 = System.currentTimeMillis() + 7_200_000L

        val origRem = ReminderItem(
            id = "orig_rem",
            channelId = "ch_1",
            channelName = "Channel 1",
            programTitle = "Orig Show",
            startEpochMs = future1,
            notified = false
        )
        remRepo.addReminder(origRem)

        val incomingJson = """
            {
              "formatVersion": 2,
              "app": "DaoTV",
              "reminders": [
                {
                  "id": "new_rem",
                  "channelId": "ch_2",
                  "channelName": "Channel 2",
                  "programTitle": "New Show",
                  "startEpochMs": $future2,
                  "notified": false
                }
              ]
            }
        """.trimIndent()

        val ok = SettingsBackupHelper.importFromJson(ctx, incomingJson) {
            throw RuntimeException("Simulated failure after reminder restore")
        }
        assertFalse(ok)

        val afterRollback = remRepo.getAllReminders()
        assertEquals(1, afterRollback.size)
        assertEquals("orig_rem", afterRollback.first().id)
        assertFalse(afterRollback.any { it.id == "new_rem" })
    }

    // --- W1: Sync applicability gates pre-sync deep-link confirm ---

    @Test
    fun testDeepLinkConfirmDoesNotBlockWhenSyncIsInapplicable() {
        // Non-TV (Phone), SDK 24/25, publishing OFF, or logged out -> sync inapplicable -> allow confirm
        assertFalse(HomeScreenSyncManager.isHomeScreenSyncApplicable(isTv = false, sdkInt = 34, publishingEnabled = true, isLoggedIn = true))
        assertFalse(HomeScreenSyncManager.isHomeScreenSyncApplicable(isTv = true, sdkInt = 25, publishingEnabled = true, isLoggedIn = true))
        assertFalse(HomeScreenSyncManager.isHomeScreenSyncApplicable(isTv = true, sdkInt = 34, publishingEnabled = false, isLoggedIn = true))
        assertFalse(HomeScreenSyncManager.isHomeScreenSyncApplicable(isTv = true, sdkInt = 34, publishingEnabled = true, isLoggedIn = false))
        assertTrue(HomeScreenSyncManager.isHomeScreenSyncApplicable(isTv = true, sdkInt = 26, publishingEnabled = true, isLoggedIn = true))

        assertFalse(
            PlaybackDeepLinkActivity.shouldBlockPreSyncConfirm(
                hasValidHmac = false,
                needsHmacUpgrade = true,
                syncApplicable = false
            )
        )
        assertTrue(
            PlaybackDeepLinkActivity.shouldBlockPreSyncConfirm(
                hasValidHmac = false,
                needsHmacUpgrade = true,
                syncApplicable = true
            )
        )
    }

    // --- W2: Deterministic structural loader failure quarantines & self-heals ---

    @Test
    fun testImportedChannelDeterministicStructuralFailureQuarantinesAndSelfHeals() {
        val ctx = resetSingletonsAndState()
        val storageFile = File(ctx.filesDir, "imported_channels.json")
        // Valid JSON syntax, but deterministic structural mismatch ("channels" is an object, not an array)
        storageFile.writeText("""{"source_url":"https://example.com/a.m3u","last_updated":"not_a_long","channels":{"bad":1}}""")

        val repo = ImportedChannelRepository.getInstance(ctx)
        assertTrue(repo.getChannels().isEmpty())

        // File must be quarantined to .bak-<ts> so subsequent saves persist normally
        assertFalse(storageFile.exists())
        val baks = ctx.filesDir.listFiles { _, name -> name.startsWith("imported_channels.json.bak-") }
        assertEquals(1, baks?.size ?: 0)

        repo.saveChannels(
            listOf(ImportedChannel(id = "ch_ok", name = "Recovered", streamUrl = "https://example.com/ok.m3u8")),
            "https://example.com/ok.m3u"
        )
        assertTrue(storageFile.exists())
        assertEquals(1, repo.getChannels().size)
    }
}
