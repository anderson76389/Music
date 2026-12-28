package fr.makoff.music.recognition

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import timber.log.Timber

/** Thin wrapper over [AudioRecord] that falls back when a device refuses a source or sample rate. */
internal class MicrophoneRecorder private constructor(
    private val record: AudioRecord,
    val sampleRate: Int,
) {
    /** Fills [buffer] until it is full, then releases the microphone. */
    suspend fun recordInto(buffer: PcmBuffer) {
        val chunk = ShortArray(sampleRate / 10)
        try {
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw MicrophoneUnavailableException("Another app is holding the microphone")
            }
            while (!buffer.isFull) {
                currentCoroutineContext().ensureActive()
                val read = record.read(chunk, 0, chunk.size)
                if (read < 0) throw MicrophoneUnavailableException("AudioRecord.read returned $read")
                buffer.append(chunk, read)
            }
        } finally {
            // stop() throws when startRecording() itself failed and would hide the real error.
            runCatching { record.stop() }
            record.release()
        }
    }

    companion object {
        private const val TAG = "MicrophoneRecorder"

        // VOICE_RECOGNITION comes first: Android requires it to be captured without noise suppression or
        // automatic gain, both of which treat music as noise. 16 kHz is what the fingerprint needs.
        private val SOURCES =
            listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        private val SAMPLE_RATES = listOf(ShazamSignatureGenerator.SAMPLE_RATE, 44_100)

        @SuppressLint("MissingPermission")
        fun open(): MicrophoneRecorder {
            for (source in SOURCES) {
                for (sampleRate in SAMPLE_RATES) {
                    val minBuffer =
                        AudioRecord.getMinBufferSize(
                            sampleRate,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                        )
                    if (minBuffer <= 0) continue
                    val record =
                        try {
                            AudioRecord(
                                source,
                                sampleRate,
                                AudioFormat.CHANNEL_IN_MONO,
                                AudioFormat.ENCODING_PCM_16BIT,
                                // One second of slack so a busy phone does not drop samples mid-song.
                                maxOf(minBuffer, sampleRate * Short.SIZE_BYTES),
                            )
                        } catch (exception: IllegalArgumentException) {
                            Timber.tag(TAG).w(exception, "Source %d at %d Hz refused", source, sampleRate)
                            continue
                        }
                    if (record.state == AudioRecord.STATE_INITIALIZED) return MicrophoneRecorder(record, sampleRate)
                    record.release()
                }
            }
            throw MicrophoneUnavailableException("No usable microphone configuration")
        }
    }
}
