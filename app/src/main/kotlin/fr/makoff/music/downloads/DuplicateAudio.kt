package fr.makoff.music.downloads

import java.text.Normalizer
import kotlin.math.abs

/** One audio file of the phone. */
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
    /** False for music that came from elsewhere, which must be left alone. */
    val fromApp: Boolean = true,
)

/** [PLAYED] is the app's latest download of a song; [LIKED] is only remembered as a former automatic download. */
internal enum class CopyUse { NONE, LIKED, PLAYED }

/** [certain] is true only for the same song saved again in the same folder; anything else is left for the user to decide. */
internal data class OldCopy(val copy: AudioCopy, val kept: AudioCopy, val certain: Boolean)

/**
 * Files to remove so that one copy of each recording is left. Files the app plays are never returned, and a
 * song that is in two playlists is only a suggestion, since removing one leaves a hole in the other folder.
 */
internal fun findOldCopies(copies: List<AudioCopy>): List<OldCopy> {
    val songs = copies.filter { it.fromApp && it.durationMs > 0 && it.size > 0 }.map(::ComparableCopy).groupBy { it.title }
    return songs.values.flatMap { sameTitle ->
        val savedAgain = sameTitle.groupBy { it.savedAs }.values.flatMap { findOldCopies(it, ::isSavedAgain) }
        val removed = savedAgain.map { it.copy }.toSet()
        savedAgain + findOldCopies(sameTitle.filter { it.copy !in removed }, ::isSameRecording).map { it.copy(certain = false) }
    }.sortedBy { it.copy.title.lowercase() }
}

private fun findOldCopies(copies: List<ComparableCopy>, same: (ComparableCopy, ComparableCopy) -> Boolean): List<OldCopy> {
    val found = mutableListOf<OldCopy>()
    var remaining = copies.sortedWith(compareByDescending<ComparableCopy> { it.copy.use }
        .thenByDescending { it.copy.modified }.thenByDescending { it.copy.uri.length }.thenByDescending { it.copy.uri })
    while (remaining.size > 1) {
        val kept = remaining.first()
        val (old, others) = remaining.drop(1).partition { it.copy.use != CopyUse.PLAYED && same(kept, it) }
        found += old.map { OldCopy(it.copy, kept.copy, certain = true) }
        remaining = others
    }
    return found
}

/** The same download gives the same length; a newer or much larger file is not an obvious leftover. */
private fun isSavedAgain(kept: ComparableCopy, other: ComparableCopy): Boolean =
    abs(kept.copy.durationMs - other.copy.durationMs) <= SAVED_AGAIN_GAP_MS && other.copy.modified <= kept.copy.modified &&
        (kept.artists.isEmpty() || other.artists.isEmpty() || kept.artists.any { it in other.artists }) &&
        kept.copy.size >= other.copy.size * SMALLEST_SIZE

private val LAYOUT = Regex("(?:(.*)/)?(?:audio|j'aime|(?:albums|playlists|sélections)/[^/]+)")
private val EXPORTED = setOf("m4a", "aac", "opus", "ogg", "webm")

/** Folder chosen for downloads, deduced from where the app put a file; null outside the app's own subfolders. */
internal fun exportRoot(folder: String): String? = LAYOUT.matchEntire(folder.trim('/').lowercase())?.groupValues?.get(1)

/** Music from elsewhere is left alone, even beside the app's downloads. */
internal fun isAppExport(folder: String, name: String, title: String, roots: Set<String>): Boolean =
    exportRoot(folder) in roots && name.substringAfterLast('.').lowercase() in EXPORTED &&
        (isExportedName(name, title) || title == name.substringBeforeLast('.'))

internal class ComparableCopy(val copy: AudioCopy) {
    val title: String
    val artists: Set<String>
    val savedAs = "${copy.folder}/${copy.name.substringBeforeLast('.').replace(COPY_NUMBER, "")}".lowercase()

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

internal fun isSameRecording(kept: ComparableCopy, other: ComparableCopy): Boolean {
    val gap = abs(kept.copy.durationMs - other.copy.durationMs)
    return if (kept.artists.isEmpty() || other.artists.isEmpty()) gap <= UNKNOWN_ARTIST_GAP_MS
    else gap <= SAME_RECORDING_GAP_MS && kept.artists.any { it in other.artists }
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

internal fun plain(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKD).replace(MARKS, "").lowercase()
    .replace(APOSTROPHES, "").replace(PUNCTUATION, " ").trim()

private const val SAVED_AGAIN_GAP_MS = 250L
private const val SMALLEST_SIZE = 0.8
private const val SAME_RECORDING_GAP_MS = 2_000L
private const val UNKNOWN_ARTIST_GAP_MS = 5_000L
internal val COPY_NUMBER = Regex("(?:\\s*\\(\\d{1,2}\\))+$")
internal val TRACK_NUMBER = Regex("^\\d{1,3}(?:\\s*[.)]\\s+|\\s+-\\s+)")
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
