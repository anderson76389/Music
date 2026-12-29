package fr.makoff.music.downloads

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DownloadDiagnosticsTest {
    private fun attempt(id: String, outcome: DownloadOutcome, started: Long, finished: Long, exported: Boolean = true,
        cause: DownloadFailureCause? = null, bytes: Long = 0) =
        DownloadAttempt(id, "Title $id", outcome, started, finished, exported, cause, bytes = bytes)

    @Test
    fun `one request makes one entry whichever part is written first`() {
        val inApp = attempt("a", DownloadOutcome.FAILED, 10, 20, exported = false, cause = DownloadFailureCause.NETWORK)
        val export = attempt("a", DownloadOutcome.FAILED, 5, 21, cause = DownloadFailureCause.NETWORK)
        assertEquals(listOf(export), mergeAttempt(listOf(inApp), export))
        assertEquals(listOf(export), mergeAttempt(listOf(export), inApp))
    }

    @Test
    fun `a later attempt or another song keeps its own entry`() {
        val first = attempt("a", DownloadOutcome.FAILED, 5, 20)
        val again = attempt("a", DownloadOutcome.SUCCESS, 30, 40, exported = false)
        val other = attempt("b", DownloadOutcome.SUCCESS, 5, 25, exported = false)
        assertEquals(listOf(again, other, first), mergeAttempt(mergeAttempt(listOf(first), other), again))
    }

    @Test
    fun `engine messages become a fixed cause`() {
        fun cause(message: String) = failureCause(IOException("wrapped", IllegalStateException(message)))
        assertEquals(DownloadFailureCause.AGE_RESTRICTED, cause("ERROR: Sign in to confirm your age. This video may be inappropriate for some users."))
        assertEquals(DownloadFailureCause.SIGN_IN, cause("ERROR: Sign in to confirm you’re not a bot"))
        assertEquals(DownloadFailureCause.RATE_LIMITED, cause("ERROR: Video unavailable. Try again later"))
        assertEquals(DownloadFailureCause.REFUSED, cause("Audio HTTP status 403"))
        assertEquals(DownloadFailureCause.FORMAT, cause("ERROR: Requested format is not available. Use --list-formats"))
        assertEquals(DownloadFailureCause.SPACE, cause("write failed: ENOSPC (No space left on device)"))
        assertEquals(DownloadFailureCause.NETWORK, failureCause(IOException(java.net.UnknownHostException("youtube"))))
        assertEquals(DownloadFailureCause.REMOVED, failureCause(AudioUnavailableException()))
        assertEquals(DownloadFailureCause.AGE_RESTRICTED, failureCause(AgeRestrictedAudioException()))
        assertEquals(DownloadFailureCause.UNKNOWN, cause("something else"))
    }

    @Test
    fun `statistics ignore cancellations and only offer failures that can still work`() {
        val stats = downloadStats(listOf(
            attempt("fixed", DownloadOutcome.FAILED, 1, 2, cause = DownloadFailureCause.NETWORK),
            attempt("fixed", DownloadOutcome.SUCCESS, 3, 4, bytes = 4_000),
            attempt("ok", DownloadOutcome.SUCCESS, 3, 5, bytes = 2_000),
            attempt("gone", DownloadOutcome.FAILED, 3, 6, cause = DownloadFailureCause.REMOVED),
            attempt("retry", DownloadOutcome.FAILED, 3, 7, cause = DownloadFailureCause.NETWORK),
            attempt("stop", DownloadOutcome.CANCELLED, 3, 8),
        ))
        assertEquals(Triple(2, 3, 1), Triple(stats.succeeded, stats.failed, stats.cancelled))
        assertEquals(40, stats.successPercent)
        assertEquals(3_000, stats.averageBytes)
        assertEquals(listOf(DownloadFailureCause.NETWORK to 2, DownloadFailureCause.REMOVED to 1), stats.causes)
        assertEquals(listOf("retry"), stats.retryable.map { it.songId })
        assertNull(downloadStats(emptyList()).successPercent)
    }

    @Test
    fun `retries of one transfer are counted together`() {
        DownloadDiagnostics.beginTransfer("song", DownloadAudioFormat.M4A, now = 100)
        DownloadDiagnostics.transferFailed("song", java.net.SocketTimeoutException(), now = 200)
        DownloadDiagnostics.beginTransfer("song", DownloadAudioFormat.M4A, now = 300)
        DownloadDiagnostics.transferDone("song", DownloadEngine.YT_DLP, now = 1_300)
        val trace = DownloadDiagnostics.traceSince("song", 50)!!
        assertEquals(listOf(2L, 1_000L, 100L), listOf(trace.tries.toLong(), trace.transferMs, trace.startedAt))
        assertNull(trace.cause)
        assertNull("An earlier transfer must not describe a new request", DownloadDiagnostics.traceSince("song", 2_000))
    }

    @Test
    fun `history is written to disk and can be cleared`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val failure = attempt("a", DownloadOutcome.FAILED, 1, 2, cause = DownloadFailureCause.AGE_RESTRICTED)
        DownloadDiagnostics.record(context, failure)
        assertEquals(listOf(failure), DownloadDiagnostics.attempts.value)
        assertTrue(File(context.filesDir, "download-diagnostics.json").readText().contains("AGE_RESTRICTED"))
        DownloadDiagnostics.clear(context)
        assertEquals(emptyList<DownloadAttempt>(), DownloadDiagnostics.attempts.value)
    }
}
