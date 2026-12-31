package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.CustomChannelGroup
import com.frank.cleantvplayer.data.CustomChannelGroupsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class V15713CustomGroupsTest {

    @Test
    fun reorderMovesGroupUpAndDownAndClampsBounds() {
        val groups = listOf(
            CustomChannelGroup(id = "g1", name = "News", sortOrder = 0),
            CustomChannelGroup(id = "g2", name = "Sports", sortOrder = 1),
            CustomChannelGroup(id = "g3", name = "Movies", sortOrder = 2)
        )
        // Cannot move first item up
        assertNull(CustomChannelGroupsStore.reorderGroups(groups, "g1", -1))
        // Cannot move last item down
        assertNull(CustomChannelGroupsStore.reorderGroups(groups, "g3", +1))

        val movedUp = CustomChannelGroupsStore.reorderGroups(groups, "g2", -1)
        assertNotNull(movedUp)
        assertEquals(listOf("g2", "g1", "g3"), movedUp!!.map { it.id })
        assertEquals(listOf(0, 1, 2), movedUp.map { it.sortOrder })

        val movedDown = CustomChannelGroupsStore.reorderGroups(movedUp, "g1", +1)
        assertNotNull(movedDown)
        assertEquals(listOf("g2", "g3", "g1"), movedDown!!.map { it.id })
    }
}
