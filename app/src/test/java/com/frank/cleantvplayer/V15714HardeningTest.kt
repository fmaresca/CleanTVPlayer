package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.CustomChannelGroup
import com.frank.cleantvplayer.data.CustomChannelGroupsStore
import com.frank.cleantvplayer.data.ImportedChannel
import com.frank.cleantvplayer.data.JumpBackInStore
import com.frank.cleantvplayer.playback.PlayerExtrasHelper
import com.frank.cleantvplayer.util.AccessibilityShortcutsHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class V15714HardeningTest {

    @Test
    fun customGroups_atomicSaveLoadAndVc150Compat() {
        val dir = Files.createTempDirectory("daotv_cg_test").toFile()
        try {
            val file = dir.resolve("custom_channel_groups.json")
            // Legacy vc150 JSON schema compatibility
            file.writeText(
                """[{"id":"g1","name":"News","channelKeys":["101","102"],"sortOrder":0}]""",
                Charsets.UTF_8
            )
            val loaded = CustomChannelGroupsStore.loadGroupsFromFile(file)
            assertEquals(1, loaded.size)
            assertEquals("News", loaded[0].name)
            assertEquals(listOf("101", "102"), loaded[0].channelKeys)

            // Save via AtomicFileHelper and reload
            val updated = loaded + CustomChannelGroup("g2", "Local", listOf("201"), sortOrder = 5)
            CustomChannelGroupsStore.saveGroupsToFile(file, updated)
            val reloaded = CustomChannelGroupsStore.loadGroupsFromFile(file)
            assertEquals(2, reloaded.size)
            assertEquals(0, reloaded[0].sortOrder)
            assertEquals(1, reloaded[1].sortOrder)

            // Case-insensitive duplicate name detection
            assertTrue(CustomChannelGroupsStore.hasDuplicateName(reloaded, "news"))
            assertTrue(CustomChannelGroupsStore.hasDuplicateName(reloaded, " LOCAL "))
            assertFalse(CustomChannelGroupsStore.hasDuplicateName(reloaded, "News", excludeId = "g1"))
            assertFalse(CustomChannelGroupsStore.hasDuplicateName(reloaded, "Movies"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun customGroups_corruptFileIsQuarantined() {
        val dir = Files.createTempDirectory("daotv_cg_corrupt").toFile()
        try {
            val file = dir.resolve("custom_channel_groups.json")
            file.writeText("{not valid json!!!", Charsets.UTF_8)
            val loaded = CustomChannelGroupsStore.loadGroupsFromFile(file)
            assertTrue(loaded.isEmpty())
            assertFalse("Corrupt file should be moved out of the way", file.exists())
            val backups = dir.listFiles()?.filter { it.name.contains(".bak-") }.orEmpty()
            assertEquals(1, backups.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun customGroups_channelKeyMatchesLiveAndImported() {
        assertEquals("42", CustomChannelGroupsStore.channelKeyFor(42, "http://example.com/live.ts"))
        val url = "http://example.com/imported.m3u8"
        assertEquals(ImportedChannel.generateId(url), CustomChannelGroupsStore.channelKeyFor(0, url))
    }

    @Test
    fun customGroups_vc151AsyncCacheAndFlushSafety() {
        val dir = Files.createTempDirectory("daotv_cg_async").toFile()
        try {
            val file = dir.resolve("custom_channel_groups.json")
            val g1 = CustomChannelGroup("g1", "News", listOf("1", "2"), sortOrder = 0)
            val g2 = CustomChannelGroup("g2", "Kids", listOf("3"), sortOrder = 1)
            CustomChannelGroupsStore.saveGroupsToFile(file, listOf(g1, g2))
            CustomChannelGroupsStore.flushAsyncWritesForTests()
            val reloaded = CustomChannelGroupsStore.loadGroupsFromFile(file)
            assertEquals(2, reloaded.size)
            assertEquals(listOf("1", "2"), reloaded[0].channelKeys)
            assertEquals(listOf("3"), reloaded[1].channelKeys)
            CustomChannelGroupsStore.resetCacheForTests()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun jumpBackInAndReconnectAndLowVisionContracts() {
        assertEquals(50, JumpBackInStore.computeProgressPercent(1000L, 3000L, 2000L))
        assertEquals("5m left", JumpBackInStore.formatRemaining(300_000L, 0L))
        assertEquals(3, PlayerExtrasHelper.MAX_RECONNECT_ATTEMPTS)
        assertTrue(PlayerExtrasHelper.shouldRetryReconnect(0))
        assertTrue(PlayerExtrasHelper.shouldRetryReconnect(2))
        assertFalse(PlayerExtrasHelper.shouldRetryReconnect(3))
        assertEquals(1.25f, AccessibilityShortcutsHelper.textScaleFor(true), 0.001f)
        assertEquals(1.0f, AccessibilityShortcutsHelper.textScaleFor(false), 0.001f)
    }
}
