package fr.makoff.music.downloads

import java.text.Normalizer
import kotlin.math.abs

/** One audio file of the phone, whatever app put it there. */
internal data class AudioCopy(
    val uri: String,
    val name: String,
    val folder: String,
    val title: String,
    val artist: String?,
    val durationMs: Long,
    val size: Long,
    /** Seconds, as in Android's audio index. */
    val modified: Long,
    val use: CopyUse = CopyUse.NONE,
    /** Document the app plays for this song, when [use] is not [CopyUse.NONE]. */
    val document: String? = null,
)

/** [PLAYED] is the app's latest download of a song; [LIKED] is only remembered as a former automatic download. */
internal enum class CopyUse { NONE, LIKED, PLAYED }

/** [certain] is false when a missing artist leaves room for another song with the same name. */
internal data class OldCopy(val copy: AudioCopy, val kept: AudioCopy, val certain: Boolean)

/**
 * Files to remove so that one copy of each recording is left. Files the app plays are never returned:
 * rewriting tags gives an old file a new date, so the app's own record of its last download wins over dates.
 */
internal fun findOldCopies(copies: List<AudioCopy>): List<OldCopy> {
    val songs = copies.filter { it.durationMs > 0 && it.size > 0 }.map(::ComparableCopy).groupBy { it.title }
    return songs.values.flatMap { sameTitle ->
        val found = mutableListOf<OldCopy>()
        var remaining = sameTitle.sortedWith(compareByDescending<ComparableCopy> { it.copy.use }
            .thenByDescending { it.copy.modified }.thenByDescending { it.copy.uri.length }.thenByDescending { it.copy.uri })
        while (remaining.size > 1) {
            val kept = remaining.first()
            val old = remaining.drop(1).filter { it.copy.use != CopyUse.PLAYED }
                .mapNotNull { other -> sameRecording(kept, other)?.let { OldCopy(other.copy, kept.copy, it) } }
            found += old
            val handled = old.map { it.copy }.toSet()
            remaining = remaining.drop(1).filter { it.copy !in handled }
        }
        found
    }.sortedBy { it.copy.title.lowercase() }
}

private class ComparableCopy(val copy: AudioCopy) {
    val title: String
    val artists: Set<String>

    init {
        val stem = copy.name.substringBeforeLast('.')
        // Without a title tag, Android's index falls back to the file name.
        var names = artistNames(copy.artist)
        val untagged = copy.title.isBlank() || names.isEmpty() && copy.title == stem
        var text = if (untagged) stem.replace(COPY_NUMBER, "").replace(TRACK_NUMBER, "") else copy.title
        val parts = text.split(" - ", limit = 2)
        if (parts.size == 2) {
            val prefix = artistNames(parts[0])
            if (names.isEmpty() || prefix.any { it in names }) {
                names = names + prefix
                text = parts[1]
            }
        }
        title = titleKey(text)
        artists = names
    }
}

/** Null for different recordings, true for the same one, false when only the artist is unknown. */
private fun sameRecording(kept: ComparableCopy, other: ComparableCopy): Boolean? {
    val gap = abs(kept.copy.durationMs - other.copy.durationMs)
    if (kept.artists.isEmpty() || other.artists.isEmpty()) return when {
        gap == 0L && kept.copy.size == other.copy.size -> true
        gap <= UNKNOWN_ARTIST_GAP_MS -> false
        else -> null
    }
    return if (gap <= SAME_RECORDING_GAP_MS && kept.artists.any { it in other.artists }) true else null
}

private fun titleKey(title: String): String {
    val text = title.replace(FEATURED_IN_BRACKETS, " ").replace(FEATURED, " ").replace(BRACKETS) { match ->
        // "(Official Video)" is packaging; "(Live)", "(Remix)" or "(Sped up)" is another recording.
        if (plain(match.groupValues[1]).split(' ').all { it in PACKAGING_WORDS }) " " else match.value
    }
    return plain(text).ifBlank { plain(title) }.ifBlank { title.trim().lowercase() }
}

private fun artistNames(artist: String?): Set<String> {
    if (artist.isNullOrBlank() || artist == "<unknown>" || artist == SHARED_ALBUM_ARTIST) return emptySet()
    return artist.replace(TOPIC, "").split(ARTIST_SEPARATOR)
        .map { name -> plain(name).let { if (it.length > 4) it.removeSuffix("vevo") else it } }.filter { it.isNotBlank() }.toSet()
}

private fun plain(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKD).replace(MARKS, "").lowercase()
    .replace(APOSTROPHES, "").replace(PUNCTUATION, " ").trim()

private const val SAME_RECORDING_GAP_MS = 2_000L
private const val UNKNOWN_ARTIST_GAP_MS = 5_000L
private val COPY_NUMBER = Regex("(?:\\s*\\(\\d{1,2}\\))+$")
private val TRACK_NUMBER = Regex("^\\d{1,3}(?:\\s*[.)]\\s+|\\s+-\\s+)")
private val FEATURED_IN_BRACKETS = Regex("[(\\[]\\s*(?:feat|ft|featuring|avec)\\b[^)\\]]*[)\\]]", RegexOption.IGNORE_CASE)
private val FEATURED = Regex("\\s(?:feat|ft|featuring)\\b\\.?\\s.*?(?=\\s-\\s|[(\\[]|$)", RegexOption.IGNORE_CASE)
private val BRACKETS = Regex("[(\\[]([^()\\[\\]]*)[)\\]]")
private val PACKAGING_WORDS = setOf("official", "officiel", "officielle", "music", "video", "audio", "clip", "lyrics", "lyric",
    "paroles", "visualizer", "visualiser", "hd", "hq", "4k")
private val ARTIST_SEPARATOR = Regex("[,;&/]|\\s(?:feat|ft|featuring)\\b\\.?|\\s(?:x|et|and)\\s", RegexOption.IGNORE_CASE)
private val TOPIC = Regex("\\s+-\\s+Topic$", RegexOption.IGNORE_CASE)
private val MARKS = Regex("\\p{M}+")
private val APOSTROPHES = Regex("['’‘`´]")
private val PUNCTUATION = Regex("[^\\p{L}\\p{N}]+")
