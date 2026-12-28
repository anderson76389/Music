package fr.makoff.music.recognition

import fr.makoff.music.shazamkit.ShazamException
import fr.makoff.music.shazamkit.models.RecognitionResult
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal class MicrophoneUnavailableException(message: String) : Exception(message)

/** Mono PCM filled by the recorder while the recognizer reads what is already there. */
internal class PcmBuffer(
    val sampleRate: Int,
    durationMs: Long,
) {
    private val samples = ShortArray((sampleRate * durationMs / 1000).toInt())
    private val count = MutableStateFlow(0)

    val isFull: Boolean get() = count.value == samples.size

    fun append(
        chunk: ShortArray,
        length: Int,
    ) {
        val position = count.value
        val accepted = minOf(length, samples.size - position)
        chunk.copyInto(samples, position, 0, accepted)
        count.value = position + accepted
    }

    suspend fun awaitDuration(durationMs: Long) {
        count.first { it >= sampleRate * durationMs / 1000 }
    }

    fun latest(durationMs: Long): ShortArray {
        val end = count.value
        return samples.copyOfRange(maxOf(0, end - (sampleRate * durationMs / 1000).toInt()), end)
    }
}

/**
 * Queries Shazam while the microphone is still recording: a clear song is found after a few seconds, and a
 * noisy one gets further chances on fresh audio instead of depending on a single request.
 */
internal class ProgressiveRecognizer(
    private val checkpointsMs: List<Long> = listOf(5_000L, 10_000L, 16_000L),
    private val microphoneGraceMs: Long = 5_000L,
    private val identify: suspend (signature: String, durationMs: Long, maxAttempts: Int) -> Result<RecognitionResult>,
) {
    val durationMs: Long get() = checkpointsMs.last()

    /**
     * @param record fills the buffer in real time; it is cancelled as soon as a song is identified
     * @throws ShazamException.NoMatch when no checkpoint identified a song
     */
    suspend fun recognize(
        buffer: PcmBuffer,
        onRecordingFinished: suspend () -> Unit,
        record: suspend (PcmBuffer) -> Unit,
    ): RecognitionResult =
        coroutineScope {
            val recording = launch { record(buffer) }
            var previousCheckpoint = 0L
            for (checkpoint in checkpointsMs) {
                val isLast = checkpoint == checkpointsMs.last()
                withTimeoutOrNull(checkpoint - previousCheckpoint + microphoneGraceMs) {
                    buffer.awaitDuration(checkpoint)
                } ?: throw MicrophoneUnavailableException("The microphone delivers no audio")
                previousCheckpoint = checkpoint
                if (isLast) onRecordingFinished()

                val window = buffer.latest(MAX_WINDOW_MS)
                if (window.all { it == SILENCE }) {
                    // Android feeds pure zeros when the microphone is blocked in the privacy settings.
                    // The first checkpoint is skipped to leave time to answer the system unblock prompt.
                    if (checkpoint == checkpointsMs.first() && !isLast) continue
                    throw MicrophoneUnavailableException("The microphone only delivers silence")
                }

                val pcm = AudioResampler.resample(window, buffer.sampleRate, ShazamSignatureGenerator.SAMPLE_RATE)
                val result =
                    identify(
                        ShazamSignatureGenerator.generate(pcm),
                        pcm.size * 1000L / ShazamSignatureGenerator.SAMPLE_RATE,
                        if (isLast) FINAL_ATTEMPTS else 1,
                    )
                result.onSuccess {
                    recording.cancel()
                    return@coroutineScope it
                }
                if (isLast) result.getOrThrow()
            }
            throw ShazamException.NoMatch()
        }

    private companion object {
        const val MAX_WINDOW_MS = 12_000L
        const val FINAL_ATTEMPTS = 3
        const val SILENCE: Short = 0
    }
}
