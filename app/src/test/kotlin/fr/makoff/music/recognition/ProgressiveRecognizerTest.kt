package fr.makoff.music.recognition

import fr.makoff.music.shazamkit.ShazamException
import fr.makoff.music.shazamkit.models.RecognitionResult
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class ProgressiveRecognizerTest {
    private val song =
        RecognitionResult("1", "Song", "Artist", null, null, null, null, null, null, null, null, null, null, null)
    private val durations = mutableListOf<Long>()
    private val attempts = mutableListOf<Int>()
    private var finished = false

    private fun recognize(
        sampleRate: Int = 16_000,
        sample: (Int) -> Short = { tone(1_000.0, it, sampleRate) },
        answer: (query: Int) -> Result<RecognitionResult>,
    ): RecognitionResult {
        val recognizer =
            ProgressiveRecognizer(microphoneGraceMs = 100) { signature, duration, maxAttempts ->
                assertTrue(signature.startsWith("data:audio/vnd.shazam.sig;base64,"))
                durations += duration
                attempts += maxAttempts
                answer(durations.size)
            }
        return runBlocking {
            recognizer.recognize(
                PcmBuffer(sampleRate, recognizer.durationMs),
                onRecordingFinished = { finished = true },
            ) { buffer ->
                val chunk = ShortArray(sampleRate)
                var position = 0
                while (!buffer.isFull) {
                    for (i in chunk.indices) chunk[i] = sample(position++)
                    buffer.append(chunk, chunk.size)
                    kotlinx.coroutines.yield()
                }
            }
        }
    }

    @Test
    fun `a clear song is identified before the recording ends`() {
        assertEquals(song, recognize { Result.success(song) })
        assertEquals(1, durations.size)
        assertTrue(durations.single() in 5_000L..6_000L)
        assertFalse(finished)
    }

    @Test
    fun `a difficult song gets another chance on fresh audio`() {
        val answers = listOf(ShazamException.NoMatch(), IOException("offline"))
        assertEquals(song, recognize { query -> answers.getOrNull(query - 1)?.let { Result.failure(it) } ?: Result.success(song) })
        assertEquals(3, durations.size)
        assertEquals(12_000L, durations.last())
        assertEquals(listOf(1, 1, 3), attempts)
        assertTrue(finished)
    }

    @Test
    fun `the last failure is reported`() {
        assertThrows(ShazamException.NoMatch::class.java) { recognize { Result.failure(ShazamException.NoMatch()) } }
    }

    @Test
    fun `a blocked microphone is not reported as an unknown song`() {
        assertThrows(MicrophoneUnavailableException::class.java) {
            recognize(sample = { 0 }) { Result.success(song) }
        }
        assertTrue(durations.isEmpty())
    }

    @Test
    fun `a microphone that never delivers does not hang`() {
        val recognizer = ProgressiveRecognizer(listOf(100L), microphoneGraceMs = 100) { _, _, _ -> Result.success(song) }
        assertThrows(MicrophoneUnavailableException::class.java) {
            runBlocking { recognizer.recognize(PcmBuffer(16_000, 100), {}) { awaitCancellation() } }
        }
    }

    @Test
    fun `resampling keeps the music band and rejects what would alias`() {
        fun level(frequency: Double): Int {
            val input = ShortArray(44_100) { tone(frequency, it, 44_100) }
            val output = AudioResampler.resample(input, 44_100, 16_000)
            assertEquals(16_000, output.size)
            return output.slice(1_000 until 15_000).maxOf { abs(it.toInt()) }
        }
        assertTrue(level(1_000.0) in 9_800..10_200)
        assertTrue(level(5_000.0) in 9_800..10_200)
        assertTrue(level(11_000.0) < 100)
    }

    private fun tone(
        frequency: Double,
        index: Int,
        sampleRate: Int,
    ): Short = (10_000 * sin(2 * PI * frequency * index / sampleRate)).toInt().toShort()
}
