/**
 * Music Recognition Feature
 * 
 * This feature is based on the original MusicRecognizer project by Aleksey Saenko.
 * Original project: https://github.com/aleksey-saenko/MusicRecognizer
 * 
 * Special thanks to Aleksey Saenko for the music recognition implementation.
 */

package fr.makoff.music.recognition

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import dagger.hilt.android.EntryPointAccessors
import fr.makoff.music.R
import fr.makoff.music.db.entities.RecognitionHistory
import fr.makoff.music.shazamkit.Shazam
import fr.makoff.music.shazamkit.ShazamException
import fr.makoff.music.shazamkit.models.RecognitionResult
import fr.makoff.music.shazamkit.models.RecognitionStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import java.io.IOException
import java.time.LocalDateTime

/**
 * Records the microphone, fingerprints it and identifies the song with Shazam.
 *
 * There is one microphone, so there is at most one recognition: the screen, the widget and the quick settings
 * tile all join the one in progress. It runs in its own scope to survive an activity recreation (unfolding).
 */
object MusicRecognitionService {
    private const val TAG = "MusicRecognitionService"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    // Guarded by lock, together with every write to _recognitionStatus.
    private var activeJob: Deferred<RecognitionStatus>? = null

    private val _recognitionStatus = MutableStateFlow<RecognitionStatus>(RecognitionStatus.Ready)
    val recognitionStatus: StateFlow<RecognitionStatus> = _recognitionStatus.asStateFlow()

    val isActive: Boolean get() = synchronized(lock) { activeJob != null }

    fun hasRecordPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    /** Starts a recognition, or returns the one already running. */
    fun start(context: Context): Deferred<RecognitionStatus> {
        val appContext = context.applicationContext
        val job =
            synchronized(lock) {
                activeJob?.let { return it }
                scope.async(start = CoroutineStart.LAZY) { run(appContext) }.also {
                    activeJob = it
                    _recognitionStatus.value = RecognitionStatus.Listening
                }
            }
        job.start()
        return job
    }

    /** Same as [start], but waits for the outcome. Returns [RecognitionStatus.Ready] if it was cancelled. */
    suspend fun recognize(context: Context): RecognitionStatus =
        try {
            start(context).await()
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            RecognitionStatus.Ready
        }

    fun cancel() {
        synchronized(lock) {
            activeJob?.cancel()
            activeJob = null
            _recognitionStatus.value = RecognitionStatus.Ready
        }
    }

    /** Clears a displayed result. Does not interrupt a recognition in progress, see [cancel]. */
    fun reset() {
        synchronized(lock) {
            if (activeJob == null) _recognitionStatus.value = RecognitionStatus.Ready
        }
    }

    private suspend fun run(context: Context): RecognitionStatus {
        val status =
            try {
                if (!hasRecordPermission(context)) throw MicrophoneUnavailableException("Permission not granted")
                val result = listenAndIdentify()
                saveToHistory(context, result)
                RecognitionStatus.Success(result)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                Timber.tag(TAG).w(exception, "Recognition failed")
                exception.toStatus(context)
            }
        publish(status, finished = true)
        return status
    }

    private suspend fun listenAndIdentify(): RecognitionResult {
        val recognizer = ProgressiveRecognizer(identify = Shazam::recognize)
        val microphone = MicrophoneRecorder.open()
        return recognizer.recognize(
            buffer = PcmBuffer(microphone.sampleRate, recognizer.durationMs),
            onRecordingFinished = { publish(RecognitionStatus.Processing, finished = false) },
            record = microphone::recordInto,
        )
    }

    /** A cancelled job must not overwrite the state of the recognition that replaced it. */
    private suspend fun publish(
        status: RecognitionStatus,
        finished: Boolean,
    ) {
        val job = currentCoroutineContext()
        synchronized(lock) {
            job.ensureActive()
            if (finished) activeJob = null
            _recognitionStatus.value = status
        }
    }

    private fun Exception.toStatus(context: Context): RecognitionStatus =
        when (this) {
            is ShazamException.NoMatch ->
                RecognitionStatus.NoMatch(context.getString(R.string.recognition_no_match_hint))
            is MicrophoneUnavailableException, is SecurityException ->
                RecognitionStatus.Error(context.getString(R.string.recognition_microphone_unavailable))
            is IOException -> RecognitionStatus.Error(context.getString(R.string.error_no_internet))
            else -> RecognitionStatus.Error(context.getString(R.string.widget_recognizer_error_generic))
        }

    /** Saved here, once, whatever started the recognition. */
    private fun saveToHistory(
        context: Context,
        result: RecognitionResult,
    ) {
        runCatching {
            EntryPointAccessors
                .fromApplication(context, RecognitionEntryPoint::class.java)
                .databaseDao()
                .insert(
                    RecognitionHistory(
                        trackId = result.trackId,
                        title = result.title,
                        artist = result.artist,
                        album = result.album,
                        coverArtUrl = result.coverArtUrl,
                        coverArtHqUrl = result.coverArtHqUrl,
                        genre = result.genre,
                        releaseDate = result.releaseDate,
                        label = result.label,
                        shazamUrl = result.shazamUrl,
                        appleMusicUrl = result.appleMusicUrl,
                        spotifyUrl = result.spotifyUrl,
                        isrc = result.isrc,
                        youtubeVideoId = result.youtubeVideoId,
                        recognizedAt = LocalDateTime.now(),
                    ),
                )
        }.onFailure { Timber.tag(TAG).e(it, "Failed to save recognition result") }
    }
}
