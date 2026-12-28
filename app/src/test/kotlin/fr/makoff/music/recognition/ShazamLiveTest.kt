package fr.makoff.music.recognition

import fr.makoff.music.shazamkit.Shazam
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Asks the real Shazam about the recordings prepared by scripts/check_online_services.sh; skipped otherwise. */
class ShazamLiveTest {
    @Test
    fun `real songs heard through a microphone are identified`() {
        val directory = System.getenv("SHAZAM_LIVE_DIR")
        assumeTrue(directory != null)
        val recordings = File(directory!!).listFiles { file -> file.extension == "pcm" }!!.sorted()
        assertTrue("No recording prepared", recordings.isNotEmpty())

        val missed = recordings.filterNot(::isIdentified)
        assertTrue("Not identified: ${missed.map { it.name }}", missed.isEmpty())
    }

    /** File name: "<sample rate>_<variant>_<expected words of the title>.pcm" */
    private fun isIdentified(file: File): Boolean {
        val (rate, _, title) = file.nameWithoutExtension.split("_", limit = 3)
        val samples = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val sampleRate = rate.toInt()
        var requests = 0
        val recognizer =
            ProgressiveRecognizer { signature, duration, attempts ->
                requests++
                Shazam.recognize(signature, duration, attempts)
            }
        val result =
            runCatching {
                runBlocking {
                    recognizer.recognize(PcmBuffer(sampleRate, recognizer.durationMs), {}) { buffer ->
                        // Ten times faster than a real microphone.
                        val chunk = ShortArray(sampleRate / 10)
                        while (!buffer.isFull) {
                            samples.get(chunk)
                            buffer.append(chunk, chunk.size)
                            kotlinx.coroutines.delay(10)
                        }
                    }
                }
            }
        println("SHAZAM_LIVE ${file.name}: ${result.map { "${it.title} - ${it.artist}" }} after $requests request(s)")
        return result.getOrNull()?.title?.contains(title, ignoreCase = true) == true
    }
}
