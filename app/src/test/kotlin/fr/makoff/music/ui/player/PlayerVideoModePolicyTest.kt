package fr.makoff.music.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerVideoModePolicyTest {
    @Test fun thumbnailNeverShowsOldHeaderDuringVideoModeTransition() {
        assertTrue(PlayerVideoModePolicy.suppressLegacyThumbnailHeader(true, false))
        assertTrue(PlayerVideoModePolicy.suppressLegacyThumbnailHeader(true, true))
        assertTrue(PlayerVideoModePolicy.suppressLegacyThumbnailHeader(false, true))
        assertFalse(PlayerVideoModePolicy.suppressLegacyThumbnailHeader(false, false))
    }

    @Test fun noClassicHeaderWhenVideoModeIsEnabledEvenForUnplayableClips() {
        assertTrue(
            PlayerVideoModePolicy.headerMode(false, false, modeEnabled = true) ==
                PlayerVideoModePolicy.HeaderMode.LOADING,
        )
        assertTrue(
            PlayerVideoModePolicy.headerMode(false, true, modeEnabled = true) ==
                PlayerVideoModePolicy.HeaderMode.LOADING,
        )
        assertTrue(
            PlayerVideoModePolicy.headerMode(true, false, modeEnabled = true) ==
                PlayerVideoModePolicy.HeaderMode.SELECTOR,
        )
    }

    @Test fun noClipKeepsHeaderEmptyWithoutClaimingVideoIsAvailable() {
        assertTrue(PlayerVideoModePolicy.headerMode(false, false, modeEnabled = true) ==
            PlayerVideoModePolicy.HeaderMode.LOADING)
        assertTrue(PlayerVideoModePolicy.showSelector(enabled = true, expanded = true, hasPlayableClip = false))
    }

    @Test fun videoSelectorNeverOverlaysOldNowPlayingHeader() {
        assertTrue(
            PlayerVideoModePolicy.headerMode(true, false) ==
                PlayerVideoModePolicy.HeaderMode.SELECTOR,
        )
        assertTrue(
            PlayerVideoModePolicy.headerMode(true, true) ==
                PlayerVideoModePolicy.HeaderMode.SELECTOR,
        )
        assertTrue(
            PlayerVideoModePolicy.headerMode(false, true) ==
                PlayerVideoModePolicy.HeaderMode.CLASSIC,
        )
        assertTrue(
            PlayerVideoModePolicy.headerMode(false, false) ==
                PlayerVideoModePolicy.HeaderMode.CLASSIC,
        )
    }

    @Test fun enabledModeShowsBothTabsImmediatelyEvenWithoutVideoStream() {
        assertTrue(PlayerVideoModePolicy.showSelector(true, true, false))
        assertTrue(PlayerVideoModePolicy.showSelector(true, true, true))
        assertFalse(PlayerVideoModePolicy.showSelector(true, false, true))
        assertFalse(PlayerVideoModePolicy.lockedVideoForTrack(true, true, false, false))
    }

    @Test fun modeIsEnabledByDefaultOnlyForPlayableVideos() {
        assertTrue(PlayerVideoModePolicy.showSelector(true, true, true))
        assertTrue(PlayerVideoModePolicy.showSelector(true, true, false))
    }

    @Test fun disablingModeAlwaysRestoresTheClassicHeader() {
        assertTrue(PlayerVideoModePolicy.headerMode(false, true, modeEnabled = false) == PlayerVideoModePolicy.HeaderMode.CLASSIC)
        assertTrue(PlayerVideoModePolicy.headerMode(false, false, modeEnabled = false) == PlayerVideoModePolicy.HeaderMode.CLASSIC)
        assertFalse(PlayerVideoModePolicy.showSelector(false, true, true))
        assertFalse(PlayerVideoModePolicy.showSelector(false, true, false))
    }

    @Test fun missingPairFallsBackToTheSameYouTubeItemOnlyAfterLookup() {
        val id = "abcdefghijk"
        assertTrue(PlayerVideoModePolicy.candidateVideoId(id, true, false, false, null, true) == id)
        assertFalse(PlayerVideoModePolicy.candidateVideoId(id, true, false, false, null, false) != null)
        assertTrue(PlayerVideoModePolicy.candidateVideoId(id, true, false, true, null, false) == id)
        assertTrue(PlayerVideoModePolicy.candidateVideoId(id, true, false, false, "lmnopqrstuv", true) == "lmnopqrstuv")
        assertTrue(PlayerVideoModePolicy.candidateVideoId(id, true, true, true, null, true) == null)
        assertTrue(PlayerVideoModePolicy.candidateVideoId(null, false, false, false, null, true) == null)
    }

    @Test fun selectorNoLongerRequiresPrebufferingOnceStreamIsAvailable() {
        assertTrue(PlayerVideoModePolicy.showSelector(enabled = true, expanded = true, hasPlayableClip = true))
    }

    @Test fun videoIsVisibleOnlyAfterARealStreamIsResolved() {
        assertFalse(PlayerVideoModePolicy.clipSelectable(true, "abcdefghijk", null, false))
        assertTrue(PlayerVideoModePolicy.clipSelectable(true, "abcdefghijk", null, true))
        assertFalse(PlayerVideoModePolicy.clipSelectable(true, "abcdefghijk", "abcdefghijk", true))
        assertFalse(PlayerVideoModePolicy.clipSelectable(true, null, null, true))
        assertFalse(PlayerVideoModePolicy.clipSelectable(false, "abcdefghijk", null, true))
    }

    @Test fun stillPictureOfAnAudioTrackIsNotAVideo() {
        assertFalse(PlayerVideoModePolicy.mayBeItsOwnClip("MUSIC_VIDEO_TYPE_ATV"))
        assertTrue(PlayerVideoModePolicy.mayBeItsOwnClip("MUSIC_VIDEO_TYPE_OMV"))
        assertTrue(PlayerVideoModePolicy.mayBeItsOwnClip(null))
    }

    @Test fun persistentVideoPreferenceOnlyRendersVerifiedClips() {
        assertTrue(PlayerVideoModePolicy.lockedVideoForTrack(true, true, true, false))
        // Retain the preference while a clip is loading / absent; never claim
        // there is video for this particular song.
        assertFalse(PlayerVideoModePolicy.lockedVideoForTrack(true, true, false, false))
        assertFalse(PlayerVideoModePolicy.lockedVideoForTrack(true, true, true, true))
        assertFalse(PlayerVideoModePolicy.lockedVideoForTrack(false, true, true, false))
        assertFalse(PlayerVideoModePolicy.lockedVideoForTrack(true, false, true, false))
        assertTrue(PlayerVideoModePolicy.lockedVideoForTrack(true, true, true, false))
    }

    @Test fun videoProbeNeverRunsForNonYoutubeTracksOrCast() {
        assertTrue(PlayerVideoModePolicy.canProbeVideo("abcdefghijk", true, false, false))
        assertFalse(PlayerVideoModePolicy.canProbeVideo("abcdefghijk", false, false, false))
        assertFalse(PlayerVideoModePolicy.canProbeVideo("abcdefghijk", true, true, false))
        assertFalse(PlayerVideoModePolicy.canProbeVideo("abcdefghijk", true, false, true))
        assertFalse(PlayerVideoModePolicy.canProbeVideo(null, true, false, false))
        assertFalse(PlayerVideoModePolicy.canProbeVideo("123456789", true, false, false))
    }

    @Test fun pairedClipFailureAttemptsOriginalVideoWithoutInfiniteRetry() {
        val original = "abcdefghijk"
        val paired = "lmnopqrstuv"
        assertTrue(PlayerVideoModePolicy.bestClipId(original, paired, true, false, true, emptySet()) == paired)
        assertTrue(PlayerVideoModePolicy.bestClipId(original, paired, true, false, true, setOf(paired)) == original)
        assertTrue(PlayerVideoModePolicy.bestClipId(original, paired, true, false, true, setOf(original, paired)) == null)
        assertTrue(PlayerVideoModePolicy.bestClipId(original, paired, true, true, true, emptySet()) == null)
        assertTrue(PlayerVideoModePolicy.bestClipId(original, paired, false, false, true, emptySet()) == null)
        assertTrue(PlayerVideoModePolicy.bestClipId(original, paired, true, false, false, setOf(paired)) == null)
    }

    @Test fun screenStaysAwakeOnlyForExpandedVideoNotAudioOrCast() {
        assertTrue(PlayerVideoModePolicy.videoModeActive(true, true, true, false))
        assertFalse(PlayerVideoModePolicy.videoModeActive(false, true, true, false))
        assertFalse(PlayerVideoModePolicy.videoModeActive(true, false, true, false))
        assertFalse(PlayerVideoModePolicy.videoModeActive(true, true, false, false))
        assertFalse(PlayerVideoModePolicy.videoModeActive(true, true, true, true))
    }

    @Test fun switchingDoesNotSeekForDecoderJitterOrDuringVideoBuffering() {
        assertFalse(PlayerVideoModePolicy.shouldSeekOnVideoSelection(30_000L, 29_950L))
        assertTrue(PlayerVideoModePolicy.shouldSeekOnVideoSelection(30_000L, 26_000L))
        assertFalse(PlayerVideoModePolicy.shouldSeekOnVideoSelection(-1L, 0L))
        assertFalse(PlayerVideoModePolicy.shouldSeekOnVideoSelection(1_000L, -1L))
        assertFalse(PlayerVideoModePolicy.shouldCorrectVideoDrift(30_000L, 23_000L, false, 10_000L))
        assertFalse(PlayerVideoModePolicy.shouldCorrectVideoDrift(30_000L, 23_000L, true, 300L))
        assertFalse(PlayerVideoModePolicy.shouldCorrectVideoDrift(30_000L, 23_000L, true, 2_000L, corrections = 3))
        assertFalse("An early picture waits", PlayerVideoModePolicy.shouldCorrectVideoDrift(30_000L, 32_000L, true, 10_000L))
        assertTrue(PlayerVideoModePolicy.shouldCorrectVideoDrift(30_000L, 28_000L, true, 10_000L))
        assertTrue(PlayerVideoModePolicy.shouldCorrectVideoDrift(30_000L, 23_000L, true, 10_000L))
        // A seek on the main audio timeline follows even small explicit jumps.
        assertTrue(PlayerVideoModePolicy.shouldSeekOnVideoSelection(30_000L, 29_000L, toleranceMs = 500L))
    }

    @Test fun videoModeNeverPaintsVideoOverAlbumArtwork() {
        assertTrue(PlayerVideoModePolicy.showSongArtwork(videoSelected = false))
        assertFalse(PlayerVideoModePolicy.showSongArtwork(videoSelected = true))
        assertTrue("No black frame while the clip loads", PlayerVideoModePolicy.showSongArtwork(true, clipDrawn = false))
    }

    @Test fun collapseOrRotationDoesNotCancelSelectedVideoWhenClipRemainsPlayable() {
        assertFalse(PlayerVideoModePolicy.showSelector(true, false, true))
        assertFalse(PlayerVideoModePolicy.shouldResetVideoSelection(
            modeEnabled = true, casting = false, lookupFinished = true, hasPlayableClip = true))
        assertFalse(PlayerVideoModePolicy.shouldResetVideoSelection(
            modeEnabled = true, casting = false, lookupFinished = false, hasPlayableClip = false))
        assertTrue(PlayerVideoModePolicy.shouldResetVideoSelection(
            modeEnabled = true, casting = false, lookupFinished = true, hasPlayableClip = false))
        assertTrue(PlayerVideoModePolicy.shouldResetVideoSelection(
            modeEnabled = false, casting = false, lookupFinished = false, hasPlayableClip = true))
        assertTrue(PlayerVideoModePolicy.shouldResetVideoSelection(
            modeEnabled = true, casting = true, lookupFinished = false, hasPlayableClip = true))
    }

    @Test fun landscapeVideoUsesFullScreenRatherThanTheMusicTwoPaneLayout() {
        assertTrue(PlayerVideoModePolicy.fullscreenLandscapeVideo(true, true))
        assertFalse(PlayerVideoModePolicy.fullscreenLandscapeVideo(false, true))
        assertFalse(PlayerVideoModePolicy.fullscreenLandscapeVideo(true, false))
    }

    @Test fun collapsedPlayerNeverShowsVideoModeControls() {
        assertFalse(PlayerVideoModePolicy.showSelector(true, false, true))
    }
}
