package com.frank.cleantvplayer

import com.frank.cleantvplayer.util.SubtitleScorer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class V114FollowUpTest {

    @Test
    fun buildConfig_versionIsAtLeast1510Vc114() {
        assertTrue(BuildConfig.VERSION_NAME.isNotBlank())
        assertTrue(BuildConfig.VERSION_CODE >= 114)
    }

    @Test
    fun subtitleScorer_penalizesWrongEpisodeAndPrefersMatchingRelease() {
        val right = SubtitleScorer.SubtitleCandidate("ok", "Series.Title.2025.S02E03.1080p.WEB.srt", "en")
        val wrongEp = SubtitleScorer.SubtitleCandidate("bad", "Series.Title.2025.S02E07.1080p.WEB.srt", "en")
        val sRight = SubtitleScorer.score(right, "Series Title", targetYear = 2025, targetSeason = 2, targetEpisode = 3)
        val sWrong = SubtitleScorer.score(wrongEp, "Series Title", targetYear = 2025, targetSeason = 2, targetEpisode = 3)
        assertTrue("Expected exact S02E03 ($sRight) > wrong S02E07 ($sWrong)", sRight > sWrong)
    }
}
