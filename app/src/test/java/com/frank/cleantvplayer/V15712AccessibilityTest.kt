package com.frank.cleantvplayer

import com.frank.cleantvplayer.util.AccessibilityShortcutsHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class V15712AccessibilityTest {

    @Test
    fun lowVisionScaleAndShortcutsList() {
        assertEquals(1.0f, AccessibilityShortcutsHelper.textScaleFor(false), 0.001f)
        assertEquals(1.25f, AccessibilityShortcutsHelper.textScaleFor(true), 0.001f)
        val lines = AccessibilityShortcutsHelper.shortcutLines()
        assertTrue(lines.size >= 5)
        assertTrue(lines.any { it.contains("Audio-Only") })
        assertTrue(lines.any { it.contains("Hold Left") })
    }
}
