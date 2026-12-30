package fr.makoff.music.ui.player

import fr.makoff.music.innertube.VideoCounterpart
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/** How the loudness of a few frequency bands changes over time, whatever the volume or the codec. */
internal class AudioProfile private constructor(val frames: Int, val values: FloatArray) {
    /** Reads the samples in order and keeps only the profile, never the sound. */
    class Builder(private val sampleRate: Int) {
        private val filters = BANDS_HZ.filter { it < sampleRate / 2.5 }.map { BandPass(it, sampleRate) }
        private val energy = DoubleArray(BANDS)
        private var levels = FloatArray(BANDS * 4_096)
        private var frame = 0
        private var samples = 0L

        fun add(sample: Float) {
            for (band in filters.indices) {
                val value = filters[band].next(sample.toDouble())
                energy[band] += value * value
            }
            samples++
            if (samples * FRAMES_PER_SECOND / sampleRate > frame) endFrame()
        }

        private fun endFrame() {
            if ((frame + 1) * BANDS > levels.size) levels = levels.copyOf(levels.size * 2)
            for (band in 0 until BANDS) {
                levels[frame * BANDS + band] = ln(energy[band] * FRAMES_PER_SECOND / sampleRate + SILENCE).toFloat()
                energy[band] = 0.0
            }
            frame++
        }

        fun build(): AudioProfile {
            val values = FloatArray(frame * BANDS)
            for (index in 1 until frame) for (band in 0 until BANDS) {
                val at = index * BANDS + band
                values[at] = (levels[at] - levels[at - BANDS]).coerceIn(-3f, 3f)
            }
            return AudioProfile(frame, values)
        }
    }

    private class BandPass(frequency: Double, sampleRate: Int) {
        private val w = 2 * PI * frequency / sampleRate
        private val alpha = sin(w) / (2 * QUALITY)
        private val b = alpha / (1 + alpha)
        private val a1 = -2 * cos(w) / (1 + alpha)
        private val a2 = (1 - alpha) / (1 + alpha)
        private var x1 = 0.0
        private var x2 = 0.0
        private var y1 = 0.0
        private var y2 = 0.0

        fun next(x: Double): Double {
            val y = b * (x - x2) - a1 * y1 - a2 * y2
            x2 = x1
            x1 = x
            y2 = y1
            y1 = y
            return y
        }
    }

    companion object {
        const val FRAMES_PER_SECOND = 50
        const val FRAME_MS = 1_000L / FRAMES_PER_SECOND
        const val BANDS = 6
        private val BANDS_HZ = listOf(120.0, 300.0, 700.0, 1_400.0, 2_600.0, 4_200.0)
        private const val QUALITY = 1.4
        private const val SILENCE = 1e-7
    }
}

/**
 * Finds where each part of a song plays in its clip by comparing their sound, for the
 * clips that YouTube Music gives without this information. An empty result means that
 * the two sounds do not match well enough to move the picture.
 */
internal object ClipAlignment {
    private const val WINDOW = 15 * AudioProfile.FRAMES_PER_SECOND
    private const val HOP = 8 * AudioProfile.FRAMES_PER_SECOND
    private const val MATCH = 0.7f
    private const val SWITCH_COST = 0.35f
    private const val PEAKS = 4
    private const val SHORTEST_PART = 4 * AudioProfile.FRAMES_PER_SECOND

    /** Two offsets this close are the same one. */
    private const val SAME_FRAMES = 3

    fun align(song: AudioProfile, clip: AudioProfile, checkActive: () -> Unit = {}): List<VideoCounterpart.Segment> {
        if (song.frames < WINDOW || clip.frames < WINDOW) return emptyList()
        val starts = (0..song.frames - WINDOW step HOP).toList()
        val clipEnergy = DoubleArray(clip.frames + 1)
        for (frame in 0 until clip.frames) clipEnergy[frame + 1] = clipEnergy[frame] + dot(clip, frame, clip, frame, 1)

        // Every window proposes its best places in the clip.
        val curves = starts.map { start ->
            checkActive()
            val energy = dot(song, start, song, start, WINDOW)
            FloatArray(clip.frames - WINDOW + 1) { at ->
                val norm = sqrt(energy * (clipEnergy[at + WINDOW] - clipEnergy[at]))
                if (norm < 1e-3) 0f else (dot(song, start, clip, at, WINDOW) / norm).toFloat()
            }
        }
        val offsets = mutableListOf<Int>()
        curves.forEachIndexed { window, curve ->
            peaks(curve).filter { curve[it] >= MATCH }.forEach { at ->
                val offset = at - starts[window]
                if (offsets.none { abs(it - offset) <= SAME_FRAMES }) offsets += offset
            }
        }
        if (offsets.isEmpty()) return emptyList()
        fun score(window: Int, offset: Int): Float =
            (-SAME_FRAMES..SAME_FRAMES).maxOf { curves[window].getOrElse(starts[window] + offset + it) { 0f } }

        // A looping song matches in several places: keep one offset as long as the
        // sound agrees, and change only where another one is clearly better.
        var total = FloatArray(offsets.size) { score(0, offsets[it]) }
        val previous = Array(starts.size) { IntArray(offsets.size) }
        for (window in 1 until starts.size) {
            total = FloatArray(offsets.size) { to ->
                var best = to
                for (from in offsets.indices) {
                    // A clip adds scenes; it never plays the song backwards.
                    val allowed = starts[window] + offsets[to] > starts[window - 1] + offsets[from]
                    if (allowed && total[from] - SWITCH_COST > total[best] - (if (best == to) 0f else SWITCH_COST)) best = from
                }
                previous[window][to] = best
                total[best] - (if (best == to) 0f else SWITCH_COST) + score(window, offsets[to])
            }
        }
        val path = IntArray(starts.size)
        path[starts.lastIndex] = total.indices.maxBy { total[it] }
        for (window in starts.lastIndex downTo 1) path[window - 1] = previous[window][path[window]]

        val matched = starts.indices.filter { score(it, offsets[path[it]]) >= MATCH }
        if (matched.size * 2 < starts.size) return emptyList()

        data class Part(val offset: Int, var start: Int, val firstWindow: Int, var lastWindow: Int)
        val parts = mutableListOf<Part>()
        for (window in matched) {
            val offset = offsets[path[window]]
            val last = parts.lastOrNull()
            if (last?.offset == offset) last.lastWindow = window
            else parts += Part(offset, 0, window, window)
        }
        parts.zipWithNext { before, after ->
            val from = starts[before.lastWindow]
            val to = starts[after.firstWindow] + WINDOW
            after.start = split(song, clip, before.offset, after.offset, from, to)
        }
        fun end(index: Int) = parts.getOrNull(index + 1)?.start ?: song.frames
        val kept = parts.filterIndexed { index, part -> end(index) - part.start >= SHORTEST_PART }
        return kept.mapIndexed { index, part ->
            val end = kept.getOrNull(index + 1)?.start ?: song.frames
            VideoCounterpart.Segment(
                songStartMs = part.start * AudioProfile.FRAME_MS,
                clipStartMs = (part.start + part.offset) * AudioProfile.FRAME_MS,
                durationMs = (end - part.start) * AudioProfile.FRAME_MS,
            )
        }
    }

    /** The song frame where the clip leaves one offset for the next. */
    private fun split(song: AudioProfile, clip: AudioProfile, before: Int, after: Int, from: Int, to: Int): Int {
        var gain = 0.0
        var best = 0.0
        var at = from
        for (frame in from until to) {
            gain += similarity(song, frame, clip, frame + before) - similarity(song, frame, clip, frame + after)
            if (gain > best) {
                best = gain
                at = frame + 1
            }
        }
        return at
    }

    private fun similarity(song: AudioProfile, frame: Int, clip: AudioProfile, at: Int): Double =
        if (at !in 0 until clip.frames) -1.0 else {
            // The distance, not the product: a loud wrong frame must not count as a match.
            var distance = 0.0
            for (band in 0 until AudioProfile.BANDS) {
                distance += abs(song.values[frame * AudioProfile.BANDS + band] - clip.values[at * AudioProfile.BANDS + band])
            }
            -distance
        }

    private fun peaks(curve: FloatArray): List<Int> {
        val found = mutableListOf<Int>()
        repeat(PEAKS) {
            var best = -1
            for (at in curve.indices) {
                if ((best < 0 || curve[at] > curve[best]) && found.none { abs(it - at) <= 2 * SAME_FRAMES }) best = at
            }
            if (best >= 0) found += best
        }
        return found
    }

    private fun dot(a: AudioProfile, aFrame: Int, b: AudioProfile, bFrame: Int, frames: Int): Double {
        var sum = 0f
        val x = a.values
        val y = b.values
        val from = aFrame * AudioProfile.BANDS
        val shift = bFrame * AudioProfile.BANDS - from
        for (index in from until from + frames * AudioProfile.BANDS) sum += x[index] * y[index + shift]
        return sum.toDouble()
    }
}
