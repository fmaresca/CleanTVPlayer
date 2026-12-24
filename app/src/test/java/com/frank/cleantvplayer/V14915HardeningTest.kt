package com.frank.cleantvplayer

import com.frank.cleantvplayer.ui.PlaybackDeepLinkActivity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V14915HardeningTest {

    @Test
    fun deepLinkPostSyncSettleGateEnforcesTokenValidAndNotNeedsSyncOrNotApplicable() {
        assertTrue(PlaybackDeepLinkActivity.canConfirmAfterSync(tokenValid = true, needsSync = false, applicable = true))
        assertFalse(PlaybackDeepLinkActivity.canConfirmAfterSync(tokenValid = true, needsSync = true, applicable = true))
        assertFalse(PlaybackDeepLinkActivity.canConfirmAfterSync(tokenValid = false, needsSync = false, applicable = true))
        assertTrue(PlaybackDeepLinkActivity.canConfirmAfterSync(tokenValid = false, needsSync = true, applicable = false))
    }
}
