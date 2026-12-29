package fr.makoff.music.innertube

/**
 * The official clip of a song. Clips often add an intro or a scene in the middle:
 * [segments] tells where each part of the song plays in the clip.
 */
data class VideoCounterpart(
    val videoId: String,
    val segments: List<Segment> = emptyList(),
) {
    data class Segment(val songStartMs: Long, val clipStartMs: Long, val durationMs: Long)

    companion object {
        /** Where the clip must be when the song is at [songMs]. Without segments, both share one clock. */
        fun clipPositionMs(segments: List<Segment>, songMs: Long): Long {
            val current = segments.lastOrNull { it.songStartMs <= songMs } ?: segments.firstOrNull() ?: return songMs
            return (songMs + current.clipStartMs - current.songStartMs).coerceAtLeast(0L)
        }
    }
}
