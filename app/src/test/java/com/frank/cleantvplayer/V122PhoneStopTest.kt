package com.frank.cleantvplayer

import com.frank.cleantvplayer.util.FallbackPreferences
import com.frank.cleantvplayer.util.SettingsBackup
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class V122PhoneStopTest {

    @Test
    fun leavePlayerAction_normalizesAndDefaultsToPip() {
        assertEquals(FallbackPreferences.LEAVE_PLAYER_PIP, FallbackPreferences.normalizeLeavePlayerAction(null))
        assertEquals(FallbackPreferences.LEAVE_PLAYER_PIP, FallbackPreferences.normalizeLeavePlayerAction(""))
        assertEquals(FallbackPreferences.LEAVE_PLAYER_PIP, FallbackPreferences.normalizeLeavePlayerAction("unknown"))
        assertEquals(FallbackPreferences.LEAVE_PLAYER_PIP, FallbackPreferences.normalizeLeavePlayerAction("pip"))
        assertEquals(FallbackPreferences.LEAVE_PLAYER_STOP, FallbackPreferences.normalizeLeavePlayerAction("stop"))
        assertEquals(FallbackPreferences.LEAVE_PLAYER_STOP, FallbackPreferences.normalizeLeavePlayerAction("STOP"))
    }

    @Test
    fun settingsBackup_roundTripsLeavePlayerActionAndDefaultsLegacy() {
        val gson = Gson()
        val withStop = SettingsBackup(phoneLeavePlayerAction = FallbackPreferences.LEAVE_PLAYER_STOP)
        val json = gson.toJson(withStop)
        val restored = gson.fromJson(json, SettingsBackup::class.java)
        assertEquals(FallbackPreferences.LEAVE_PLAYER_STOP, restored.phoneLeavePlayerAction)

        // Legacy backup JSON omitting phoneLeavePlayerAction defaults safely to "pip"
        val legacyJson = """{"formatVersion":2,"app":"DaoTV"}"""
        val legacy = gson.fromJson(legacyJson, SettingsBackup::class.java)
        assertNull(legacy.phoneLeavePlayerAction)
        assertEquals(
            FallbackPreferences.LEAVE_PLAYER_PIP,
            FallbackPreferences.normalizeLeavePlayerAction(legacy.phoneLeavePlayerAction)
        )
    }
}
