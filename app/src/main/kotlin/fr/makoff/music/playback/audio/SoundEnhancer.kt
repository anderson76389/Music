package fr.makoff.music.playback.audio

import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** [headroom] leaves room for the energy an effect adds, so the limiter only catches rare peaks. */
enum class SoundEffect(internal val headroom: Double = 1.0) {
    BASS(0.71),
    CLARITY(0.89),
    VOCALS(0.84),
    SPATIAL(0.89),
    HEADPHONES,
    NIGHT,
    MONO,
}

/**
 * Optional sound add-ons, for interleaved 16-bit PCM in mono or stereo.
 *
 * With every effect off, samples are copied bit for bit. Effects fade in and out over [FADE_SECONDS]
 * to avoid clicks. The processing loop does not allocate and adds no latency.
 */
internal class SoundEnhancer(private val sampleRate: Int, private val channelCount: Int) {
    private val effects = SoundEffect.entries
    private val amounts = DoubleArray(effects.size)
    private var started = false
    private val fadeStep = 1.0 / (FADE_SECONDS * sampleRate)

    private val bassLeft = lowShelf(90.0, 5.0)
    private val bassRight = lowShelf(90.0, 5.0)

    private val clarityLeft = HarmonicRestorer()
    private val clarityRight = HarmonicRestorer()

    private val vocalPresence = peak(3000.0, 0.8, 3.0)
    private val vocalMud = peak(300.0, 1.0, -2.0)

    private val spatialSide = highPass(200.0)

    private val crossfeedSide = OnePole(700.0)

    private val nightAttack = smoothing(0.005)
    private val nightRelease = smoothing(0.25)
    private val nightSmoothing = smoothing(0.01)
    private var nightEnvelope = 0.0
    private var nightTarget = 1.0
    private var nightGain = 1.0
    private var nightCounter = 0

    private val limiterRelease = smoothing(0.1)
    private var limiterGain = 1.0

    private fun reset(effect: SoundEffect) {
        when (effect) {
            SoundEffect.BASS -> { bassLeft.reset(); bassRight.reset() }
            SoundEffect.CLARITY -> { clarityLeft.reset(); clarityRight.reset() }
            SoundEffect.VOCALS -> { vocalPresence.reset(); vocalMud.reset() }
            SoundEffect.SPATIAL -> spatialSide.reset()
            SoundEffect.HEADPHONES -> crossfeedSide.reset()
            SoundEffect.NIGHT -> {
                nightEnvelope = 0.0
                nightTarget = 1.0
                nightGain = 1.0
                nightCounter = 0
            }
            SoundEffect.MONO -> Unit
        }
    }

    fun process(input: ByteBuffer, output: ByteBuffer, enabled: Set<SoundEffect>) {
        if (!started) {
            // Fade only when the listener flips a switch, not after each seek.
            effects.forEach { amounts[it.ordinal] = if (it in enabled) 1.0 else 0.0 }
            started = true
        }
        if (enabled.isEmpty() && amounts.all { it == 0.0 }) {
            output.put(input)
            return
        }
        for (index in amounts.indices) {
            if (amounts[index] == 0.0 && effects[index] in enabled) reset(effects[index])
        }
        val targets = BooleanArray(effects.size) { effects[it] in enabled }
        val stereo = channelCount == 2
        repeat(input.remaining() / (2 * channelCount)) {
            var headroom = 1.0
            for (index in amounts.indices) {
                val amount = if (targets[index]) {
                    minOf(1.0, amounts[index] + fadeStep)
                } else {
                    max(0.0, amounts[index] - fadeStep)
                }
                amounts[index] = amount
                headroom *= 1.0 - amount * (1.0 - effects[index].headroom)
            }

            var left = input.getShort() / FULL_SCALE * headroom
            var right = if (stereo) input.getShort() / FULL_SCALE * headroom else left

            val bass = amounts[SoundEffect.BASS.ordinal]
            if (bass > 0) {
                left += bass * (bassLeft.process(left) - left)
                if (stereo) right += bass * (bassRight.process(right) - right)
            }
            val clarity = amounts[SoundEffect.CLARITY.ordinal]
            if (clarity > 0) {
                left += clarity * (clarityLeft.process(left) - left)
                if (stereo) right += clarity * (clarityRight.process(right) - right)
            }
            if (!stereo) right = left

            var mid = (left + right) / 2
            var side = (left - right) / 2
            val vocals = amounts[SoundEffect.VOCALS.ordinal]
            if (vocals > 0) {
                // Lead vocals are almost always centred, so only the mid channel is shaped.
                mid += vocals * (vocalMud.process(vocalPresence.process(mid)) - mid)
            }
            val spatial = amounts[SoundEffect.SPATIAL.ordinal]
            if (spatial > 0) side += spatial * 0.7 * spatialSide.process(side)
            val headphones = amounts[SoundEffect.HEADPHONES.ordinal]
            // Feeding 30% of each ear's lows to the other one, as loudspeakers do, only changes the side.
            if (headphones > 0) side -= headphones * 0.6 * crossfeedSide.process(side)
            side *= 1.0 - amounts[SoundEffect.MONO.ordinal]
            left = mid + side
            right = mid - side

            val night = amounts[SoundEffect.NIGHT.ordinal]
            if (night > 0) {
                val gain = 1.0 + night * (nightGain(max(abs(left), abs(right))) - 1.0)
                left *= gain
                right *= gain
            }

            val peak = max(abs(left), abs(right))
            limiterGain += (1.0 - limiterGain) * limiterRelease
            if (peak * limiterGain > CEILING) limiterGain = CEILING / peak
            output.putShort(toPcm(left * limiterGain))
            if (stereo) output.putShort(toPcm(right * limiterGain))
        }
    }

    /** 3:1 compression above -30 dBFS with 10 dB of make-up: quiet parts rise, loud parts drop. */
    private fun nightGain(level: Double): Double {
        nightEnvelope += (level - nightEnvelope) * if (level > nightEnvelope) nightAttack else nightRelease
        if (nightCounter == 0) {
            val excess = 20 * log10(nightEnvelope + 1e-9) + 30
            nightTarget = 10.0.pow((10 - max(0.0, excess) * 2 / 3) / 20)
        }
        nightCounter = (nightCounter + 1) % 16
        nightGain += (nightTarget - nightGain) * nightSmoothing
        return nightGain
    }

    private fun toPcm(value: Double): Short =
        (value * FULL_SCALE).roundToInt().coerceIn(-32768, 32767).toShort()

    private fun smoothing(seconds: Double) = 1.0 - exp(-1.0 / (seconds * sampleRate))

    /**
     * Rebuilds treble that lossy streams weaken: second harmonics of the 3.5-7.5 kHz band, at a level
     * that follows this band, plus a gentle high shelf. The band limit keeps harmonics below 15 kHz,
     * so they do not alias at 44.1 kHz.
     */
    private inner class HarmonicRestorer {
        private val bandLow = highPass(3500.0)
        private val bandHigh = lowPass(7500.0)
        private val harmonics = highPass(7500.0)
        private val shelf = highShelf(9000.0, 3.0)
        private val attack = smoothing(0.001)
        private val release = smoothing(0.05)
        private var envelope = 0.0

        fun process(sample: Double): Double {
            val band = bandHigh.process(bandLow.process(sample))
            val level = abs(band)
            envelope += (level - envelope) * if (level > envelope) attack else release
            return shelf.process(sample) + 0.35 * harmonics.process(band * band / (envelope + 1e-4))
        }

        fun reset() {
            bandLow.reset()
            bandHigh.reset()
            harmonics.reset()
            shelf.reset()
            envelope = 0.0
        }
    }

    private inner class OnePole(frequency: Double) {
        private val coefficient = 1.0 - exp(-2 * PI * frequency / sampleRate)
        private var state = 0.0

        fun process(sample: Double): Double {
            state += (sample - state) * coefficient
            return state
        }

        fun reset() {
            state = 0.0
        }
    }

    private class Biquad(
        b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double,
    ) {
        private val b0 = b0 / a0
        private val b1 = b1 / a0
        private val b2 = b2 / a0
        private val a1 = a1 / a0
        private val a2 = a2 / a0
        private var z1 = 0.0
        private var z2 = 0.0

        fun process(sample: Double): Double {
            val result = b0 * sample + z1
            z1 = b1 * sample - a1 * result + z2
            z2 = b2 * sample - a2 * result
            return result
        }

        fun reset() {
            z1 = 0.0
            z2 = 0.0
        }
    }

    // Filter formulas: Robert Bristow-Johnson, Audio EQ Cookbook.
    private fun omega(frequency: Double) = 2 * PI * minOf(frequency, sampleRate * 0.45) / sampleRate

    private fun lowPass(frequency: Double): Biquad {
        val c = cos(omega(frequency))
        val alpha = sin(omega(frequency)) / (2 * BUTTERWORTH_Q)
        return Biquad((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + alpha, -2 * c, 1 - alpha)
    }

    private fun highPass(frequency: Double): Biquad {
        val c = cos(omega(frequency))
        val alpha = sin(omega(frequency)) / (2 * BUTTERWORTH_Q)
        return Biquad((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + alpha, -2 * c, 1 - alpha)
    }

    private fun peak(frequency: Double, q: Double, gainDb: Double): Biquad {
        val a = 10.0.pow(gainDb / 40)
        val c = cos(omega(frequency))
        val alpha = sin(omega(frequency)) / (2 * q)
        return Biquad(1 + alpha * a, -2 * c, 1 - alpha * a, 1 + alpha / a, -2 * c, 1 - alpha / a)
    }

    private fun lowShelf(frequency: Double, gainDb: Double) = shelf(frequency, gainDb, low = true)

    private fun highShelf(frequency: Double, gainDb: Double) = shelf(frequency, gainDb, low = false)

    private fun shelf(frequency: Double, gainDb: Double, low: Boolean): Biquad {
        val a = 10.0.pow(gainDb / 40)
        // Swapping the sign of the cosine and of the odd coefficients mirrors a low shelf into a high one.
        val sign = if (low) 1.0 else -1.0
        val c = sign * cos(omega(frequency))
        val slope = 2 * sqrt(a) * sin(omega(frequency)) / (2 * BUTTERWORTH_Q)
        return Biquad(
            b0 = a * ((a + 1) - (a - 1) * c + slope),
            b1 = sign * 2 * a * ((a - 1) - (a + 1) * c),
            b2 = a * ((a + 1) - (a - 1) * c - slope),
            a0 = (a + 1) + (a - 1) * c + slope,
            a1 = sign * -2 * ((a - 1) + (a + 1) * c),
            a2 = (a + 1) + (a - 1) * c - slope,
        )
    }

    private companion object {
        const val FULL_SCALE = 32768.0
        const val CEILING = 32767.0 / 32768.0
        const val FADE_SECONDS = 0.05
        const val BUTTERWORTH_Q = 0.7071067811865476
    }
}
