package fr.makoff.music.playback.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

class SoundEnhancerTest {
    @Test
    fun `sound is untouched when every effect is off`() {
        val input = ShortArray(20_000) { Random(it).nextInt(-32768, 32768).toShort() }
        assertArrayEquals(input, enhance(input, emptySet()))
    }

    @Test
    fun `sound is untouched again after effects are switched off`() {
        val enhancer = SoundEnhancer(RATE, 2)
        val input = stereo { sine(440.0, 0.3, it) }
        enhance(input, setOf(SoundEffect.BASS, SoundEffect.NIGHT), enhancer)
        enhance(input, emptySet(), enhancer)
        assertArrayEquals(input, enhance(input, emptySet(), enhancer))
    }

    @Test
    fun `bass effect raises lows relative to mids`() {
        val effects = setOf(SoundEffect.BASS)
        assertEquals(5.0, gainDb(40.0, effects) - gainDb(1000.0, effects), 0.5)
    }

    @Test
    fun `clarity effect raises treble and adds the missing harmonic`() {
        val effects = setOf(SoundEffect.CLARITY)
        assertEquals(3.0, gainDb(15_000.0, effects) - gainDb(1000.0, effects), 0.5)
        val source = stereo { sine(5000.0, 0.2, it) }
        assertTrue(levelDb(source, 10_000.0) < -80)
        assertTrue(levelDb(enhance(source, effects), 10_000.0) in -45.0..-25.0)
    }

    @Test
    fun `vocal effect raises the centre and leaves the sides alone`() {
        val effects = setOf(SoundEffect.VOCALS)
        assertEquals(3.0, gainDb(3000.0, effects) - gainDb(100.0, effects), 0.5)
        val side = { frequency: Double -> gainDb(frequency, effects, rightSign = -1) }
        assertEquals(0.0, side(3000.0) - side(100.0), 0.1)
    }

    @Test
    fun `spatial effect widens the sides above the bass`() {
        val effects = setOf(SoundEffect.SPATIAL)
        assertEquals(4.6, gainDb(2000.0, effects, rightSign = -1) - gainDb(2000.0, effects), 0.3)
        assertEquals(0.0, gainDb(40.0, effects, rightSign = -1) - gainDb(40.0, effects), 0.3)
    }

    @Test
    fun `headphone effect softens low frequency separation and keeps the centre`() {
        val effects = setOf(SoundEffect.HEADPHONES)
        assertEquals(0.0, gainDb(100.0, effects), 0.05)
        assertEquals(-7.8, gainDb(100.0, effects, rightSign = -1), 0.5)
        assertTrue(gainDb(8000.0, effects, rightSign = -1) > -1)
    }

    @Test
    fun `night effect brings quiet and loud parts closer`() {
        val effects = setOf(SoundEffect.NIGHT)
        val quiet = gainDb(1000.0, effects, amplitude = 0.01)
        val loud = gainDb(1000.0, effects, amplitude = 0.8)
        assertEquals(10.0, quiet, 0.5)
        assertTrue("loud parts must drop, measured $loud dB", loud < -4)
    }

    @Test
    fun `mono effect sends the same sound to both ears`() {
        val input = stereo { frame -> sine(440.0, 0.4, frame).first to 0.0 }
        val output = enhance(input, setOf(SoundEffect.MONO))
        assertTrue((output.indices step 2).all { output[it] == output[it + 1] })
        assertEquals(-6.0, levelDb(output, 440.0) - levelDb(input, 440.0), 0.1)
    }

    @Test
    fun `loud music never wraps or jumps with every effect on`() {
        val input = stereo { frame ->
            val sample = sine(50.0, 0.6, frame).first + sine(3000.0, 0.4, frame).first
            sample to sample * 0.9
        }
        val output = enhance(input, SoundEffect.entries.toSet() - SoundEffect.MONO)
        val largestInputStep = (2 until input.size).maxOf { abs(input[it] - input[it - 2]) }
        val largestOutputStep = (2 until output.size).maxOf { abs(output[it] - output[it - 2]) }
        assertTrue("$largestOutputStep vs $largestInputStep", largestOutputStep < largestInputStep * 3)
    }

    @Test
    fun `switching an effect fades without a click`() {
        val enhancer = SoundEnhancer(RATE, 2)
        val input = stereo { sine(100.0, 0.5, it) }
        val before = enhance(input, emptySet(), enhancer)
        val after = enhance(input, setOf(SoundEffect.BASS), enhancer)
        val joined = before + after
        val normalStep = (2 until before.size).maxOf { abs(before[it] - before[it - 2]) }
        val step = (before.size - 200 until before.size + 9600).maxOf { abs(joined[it] - joined[it - 2]) }
        assertTrue("$step vs $normalStep", step < normalStep * 2)
    }

    @Test
    fun `mono files and unusual sample rates are supported`() {
        for (rate in listOf(8000, 22_050, 44_100, 48_000, 96_000)) {
            val input = ShortArray(rate) { (8000 * sin(2 * PI * 440 * it / rate)).roundToInt().toShort() }
            val output = enhance(input, SoundEffect.entries.toSet(), SoundEnhancer(rate, 1))
            assertEquals(input.size, output.size)
            val peak = output.drop(rate / 2).maxOf { abs(it.toInt()) }
            assertTrue("peak $peak at $rate Hz", peak in 2000..32767)
        }
    }

    private fun gainDb(
        frequency: Double, effects: Set<SoundEffect>, amplitude: Double = 0.1, rightSign: Int = 1,
    ): Double {
        val input = stereo { frame -> sine(frequency, amplitude, frame).first.let { it to it * rightSign } }
        return levelDb(enhance(input, effects), frequency) - levelDb(input, frequency)
    }

    private fun sine(frequency: Double, amplitude: Double, frame: Int): Pair<Double, Double> =
        (amplitude * sin(2 * PI * frequency * frame / RATE)).let { it to it }

    private fun stereo(sample: (Int) -> Pair<Double, Double>) = ShortArray(RATE * 2 * 2).also { pcm ->
        for (frame in 0 until RATE * 2) {
            val (left, right) = sample(frame)
            pcm[frame * 2] = (left * 32767).roundToInt().toShort()
            pcm[frame * 2 + 1] = (right * 32767).roundToInt().toShort()
        }
    }

    /** Level of one frequency in the left channel, over the last second, once effects are settled. */
    private fun levelDb(pcm: ShortArray, frequency: Double): Double {
        var real = 0.0
        var imaginary = 0.0
        for (frame in 0 until RATE) {
            val sample = pcm[pcm.size - 2 * (RATE - frame)] / 32768.0
            real += sample * cos(2 * PI * frequency * frame / RATE)
            imaginary += sample * sin(2 * PI * frequency * frame / RATE)
        }
        return 20 * log10(2 * hypot(real, imaginary) / RATE + 1e-9)
    }

    private fun enhance(
        input: ShortArray, effects: Set<SoundEffect>, enhancer: SoundEnhancer = SoundEnhancer(RATE, 2),
    ): ShortArray {
        fun buffer() = ByteBuffer.allocateDirect(input.size * 2).order(ByteOrder.nativeOrder())
        val source = buffer().apply { asShortBuffer().put(input) }
        val target = buffer()
        while (source.hasRemaining()) {
            source.limit(minOf(source.capacity(), source.position() + 4096))
            enhancer.process(source, target, effects)
            source.limit(source.capacity())
        }
        target.flip()
        return ShortArray(input.size).also { target.asShortBuffer().get(it) }
    }

    private companion object {
        const val RATE = 48_000
    }
}
