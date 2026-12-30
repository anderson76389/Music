package fr.makoff.music.ui.player

import fr.makoff.music.innertube.VideoCounterpart.Segment
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class ClipAlignmentTest {
    /** Notes of random height and length: no two moments sound the same. */
    private fun music(seconds: Int, seed: Int): FloatArray {
        val random = Random(seed)
        val sound = FloatArray(seconds * RATE)
        var at = 0
        while (at < sound.size) {
            val length = (RATE * (0.1 + random.nextDouble() * 0.5)).toInt()
            val pitch = 110.0 * (1 + random.nextInt(24))
            val volume = 0.1 + random.nextDouble() * 0.5
            for (index in 0 until minOf(length, sound.size - at)) {
                sound[at + index] = (volume * sin(2 * PI * pitch * index / RATE) * (1.0 - index.toDouble() / length)).toFloat()
            }
            at += length
        }
        return sound
    }

    private fun profile(vararg parts: FloatArray, volume: Float = 1f): AudioProfile {
        val noise = Random(1)
        return AudioProfile.Builder(RATE).apply {
            parts.forEach { part -> part.forEach { add(it * volume + (noise.nextFloat() - 0.5f) * 0.004f) } }
        }.build()
    }

    private val song = music(90, 5)

    private fun assertSegment(expectedSong: Long, expectedClip: Long, actual: Segment) {
        assertEquals(expectedSong.toFloat(), actual.songStartMs.toFloat(), 200f)
        assertEquals((expectedClip - expectedSong).toFloat(), (actual.clipStartMs - actual.songStartMs).toFloat(), 40f)
    }

    @Test fun anIntroMovesTheWholeClip() {
        val segments = ClipAlignment.align(profile(song), profile(music(43, 9), song, volume = 0.4f))
        assertEquals(1, segments.size)
        assertSegment(0L, 43_000L, segments[0])
    }

    @Test fun aSceneInTheMiddleMovesOnlyTheEnd() {
        val cut = 50 * RATE
        val clip = profile(music(7, 9), song.copyOfRange(0, cut), music(20, 11), song.copyOfRange(cut, song.size))
        val segments = ClipAlignment.align(profile(song), clip)
        assertEquals(2, segments.size)
        assertSegment(0L, 7_000L, segments[0])
        assertSegment(50_000L, 77_000L, segments[1])
    }

    @Test fun aClipThatStartsInsideTheSongIsFoundToo() {
        val segments = ClipAlignment.align(profile(song), profile(song.copyOfRange(9 * RATE, song.size)))
        assertEquals(1, segments.size)
        assertSegment(0L, -9_000L, segments[0])
    }

    @Test fun theSameSoundKeepsTheSameClock() {
        val segments = ClipAlignment.align(profile(song), profile(song))
        assertEquals(1, segments.size)
        assertSegment(0L, 0L, segments[0])
    }

    @Test fun anotherSoundOrSilenceNeverMovesTheClip() {
        assertTrue(ClipAlignment.align(profile(song), profile(music(95, 42))).isEmpty())
        assertTrue(ClipAlignment.align(profile(song), profile(FloatArray(95 * RATE))).isEmpty())
        assertTrue(ClipAlignment.align(profile(song), profile(music(5, 5))).isEmpty())
    }

    private companion object {
        const val RATE = 11_025
    }
}
