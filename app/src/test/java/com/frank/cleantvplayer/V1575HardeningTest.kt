package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.EpgCategoryHelper
import com.frank.cleantvplayer.playback.AbrQualityCap
import com.frank.cleantvplayer.util.DeviceTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class V1575HardeningTest {

    @Test
    fun secondaryAbrCapClampsAcrossAllTiersAndPresets() {
        // T0 & T1 ceiling: 960x540 / 1,800,000 bps
        for (tier in listOf(DeviceTier.T0, DeviceTier.T1)) {
            assertEquals(Triple(960, 540, 1_800_000), AbrQualityCap.AUTO.resolveSecondaryLimits(tier))
            assertEquals(Triple(854, 480, 1_500_000), AbrQualityCap.DATA_SAVER.resolveSecondaryLimits(tier))
            assertEquals(Triple(960, 540, 1_800_000), AbrQualityCap.HD_720P.resolveSecondaryLimits(tier))
            assertEquals(Triple(960, 540, 1_800_000), AbrQualityCap.FHD_1080P.resolveSecondaryLimits(tier))
            assertEquals(Triple(960, 540, 1_800_000), AbrQualityCap.UHD_4K.resolveSecondaryLimits(tier))
        }

        // T2 & T3 ceiling: 1280x720 / 3,000,000 bps
        for (tier in listOf(DeviceTier.T2, DeviceTier.T3)) {
            assertEquals(Triple(1280, 720, 3_000_000), AbrQualityCap.AUTO.resolveSecondaryLimits(tier))
            assertEquals(Triple(854, 480, 1_500_000), AbrQualityCap.DATA_SAVER.resolveSecondaryLimits(tier))
            assertEquals(Triple(1280, 720, 3_000_000), AbrQualityCap.HD_720P.resolveSecondaryLimits(tier))
            assertEquals(Triple(1280, 720, 3_000_000), AbrQualityCap.FHD_1080P.resolveSecondaryLimits(tier))
            assertEquals(Triple(1280, 720, 3_000_000), AbrQualityCap.UHD_4K.resolveSecondaryLimits(tier))
        }
    }

    @Test
    fun trimInMemoryCachesClearsFlatChannels() {
        EpgCategoryHelper.trimInMemoryCaches()
        assertTrue(EpgCategoryHelper.getCachedFlatChannels().isEmpty())
    }
}
