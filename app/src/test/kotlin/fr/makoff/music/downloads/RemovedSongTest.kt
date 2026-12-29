package fr.makoff.music.downloads

import androidx.media3.exoplayer.offline.Download
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemovedSongTest {
    @Test
    fun `songs removed from YouTube are recognised`() {
        assertTrue(isRemovedFromYouTube("WARNING: slow\nERROR: [youtube] kesrvOtQFeo: Video unavailable. This video is not available"))
        assertTrue(isRemovedFromYouTube("ERROR: [youtube] DOln3viPHAc: This video is not available"))
        assertTrue(isRemovedFromYouTube("ERROR: [youtube] abc: Private video. Sign in if you've been granted access"))
    }

    @Test
    fun `temporary failures can still be retried`() {
        assertFalse(isRemovedFromYouTube(null))
        assertFalse(isRemovedFromYouTube("ERROR: unable to download video data: HTTP Error 403: Forbidden"))
        assertFalse(isRemovedFromYouTube("ERROR: [youtube] abc: Sign in to confirm you're not a bot"))
        assertFalse(isRemovedFromYouTube("ERROR: [youtube] abc: Sign in to confirm your age. This video may be inappropriate for some users."))
        assertFalse(isRemovedFromYouTube("ERROR: [youtube] abc: Requested format is not available"))
        assertFalse(isRemovedFromYouTube(
            "ERROR: [youtube] abc: Video unavailable. This content isn't available, try again later. The current session has been rate-limited"))
        assertFalse(isRemovedFromYouTube("WARNING: Video unavailable on one client"))
    }

    @Test
    fun `only a failure older than the request is ignored`() {
        assertTrue(isStaleFailure(Download.STATE_FAILED, updatedAt = 10, requestedAt = 20))
        assertFalse(isStaleFailure(Download.STATE_FAILED, updatedAt = 30, requestedAt = 20))
        assertFalse(isStaleFailure(Download.STATE_COMPLETED, updatedAt = 10, requestedAt = 20))
    }
}
