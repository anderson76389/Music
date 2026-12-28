package fr.makoff.music.recognition

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Windowed-sinc resampler for mono 16-bit PCM.
 *
 * The low-pass is what matters here: without it everything above 8 kHz folds back into the
 * 250-5500 Hz bands that Shazam fingerprints and creates peaks that do not exist in the song.
 */
internal object AudioResampler {
    private const val ZERO_CROSSINGS = 16

    fun resample(
        input: ShortArray,
        inputRate: Int,
        outputRate: Int,
    ): ShortArray {
        if (inputRate == outputRate) return input

        val step = inputRate.toDouble() / outputRate
        val cutoff = min(1.0, 1.0 / step) * 0.95
        val halfWidth = ZERO_CROSSINGS / cutoff

        return ShortArray((input.size / step).toInt()) { index ->
            val center = index * step
            val first = (center - halfWidth).toInt().coerceAtLeast(0)
            val last = (center + halfWidth).toInt().coerceAtMost(input.lastIndex)
            var sum = 0.0
            var weights = 0.0
            for (position in first..last) {
                val distance = position - center
                val x = PI * distance * cutoff
                val sinc = if (x == 0.0) 1.0 else sin(x) / x
                val weight = sinc * (0.5 + 0.5 * cos(PI * distance / halfWidth))
                sum += input[position] * weight
                weights += weight
            }
            (sum / weights).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }
}
