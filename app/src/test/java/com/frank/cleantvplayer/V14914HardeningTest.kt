package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.FavoriteRecord
import com.frank.cleantvplayer.ui.search.ScopedSearchActivity
import com.frank.cleantvplayer.util.AtomicFileHelper
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class V14914HardeningTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun atomicFileHelperSkipsNonObjectElementsAndQuarantinesIllegalArgument() {
        val file = tempFolder.newFile("favorites.json")
        file.writeText("""[123, "bad", true, {"id":"800","title":"CW","type":"LIVE"}]""")
        val res = AtomicFileHelper.readJsonListWithRecovery(file, Gson(), FavoriteRecord::class.java)
        assertFalse(res.quarantined)
        assertEquals(1, res.items.size)
        assertEquals("800", res.items[0].id)

        // IllegalArgumentException in custom reader or malformed root object -> quarantine
        val badRoot = tempFolder.newFile("bad_root.json")
        badRoot.writeText("""{"channels":[]}""")
        val badRes = AtomicFileHelper.readJsonListWithRecovery(badRoot, Gson(), FavoriteRecord::class.java)
        assertTrue(badRes.quarantined)
        assertNotNull(badRes.quarantinedFile)

        // IOException suppresses persistence without quarantining file
        val ioFile = tempFolder.newFile("io.json")
        ioFile.writeText("[]")
        val ioRes = AtomicFileHelper.readJsonListWithRecoveryInternal(
            file = ioFile,
            gson = Gson(),
            clazz = FavoriteRecord::class.java,
            readTextFn = { throw IOException("Read denied") }
        )
        assertTrue(ioRes.quarantined)
        assertNull(ioRes.quarantinedFile)
        assertTrue(ioFile.exists())
    }

    @Test
    fun sanitizeQueryNeverSplitsSurrogatePairs() {
        val emoji = "\uD83D\uDE00" // 😀 (2 UTF-16 chars)
        val input = "a".repeat(119) + emoji + "tail"
        val sanitized = ScopedSearchActivity.sanitizeQuery(input)
        assertNotNull(sanitized)
        assertEquals(119, sanitized!!.length)
        assertFalse(Character.isHighSurrogate(sanitized.last()))
    }
}
