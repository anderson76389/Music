package fr.makoff.music.downloads

import fr.makoff.music.innertube.models.Artist
import fr.makoff.music.innertube.models.SongItem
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
    /** False for music that came from elsewhere. */
    val fromApp: Boolean = true,
)

/** [PLAYED] is the app's latest download of a song; [LIKED] is only remembered as a former automatic download. */
internal enum class CopyUse { NONE, LIKED, PLAYED }

/** [certain] is true only for the same song saved again in the same folder; anything else is left for the user to decide. */
internal data class OldCopy(val copy: AudioCopy, val kept: AudioCopy, val certain: Boolean) {
    /** The app downloaded this song again; lossless files are set apart since the new copy sounds less good. */
    val replaced get() = !copy.fromApp && copy.name.substringAfterLast('.').lowercase() !in LOSSLESS
}

/**
 * Files to remove so that one copy of each recording is left. Files the app plays are never returned, and a
 * song that is in two playlists is only a suggestion, since removing one leaves a hole in the other folder.
 * Music from elsewhere is only returned when the app downloaded the same song, and the app's copy is the one kept.
 */
internal fun findOldCopies(copies: List<AudioCopy>): List<OldCopy> {
    val songs = copies.filter { it.durationMs > 0 && it.size > 0 }.map(::ComparableCopy)
    val (fromApp, elsewhere) = songs.partition { it.copy.fromApp }
    val saved = findSavedCopies(fromApp)
    val gone = saved.map { it.copy }.toSet()
    // Only files that stay can justify removing others.
    val staying = fromApp.filter { it.copy !in gone }
    val lengths = staying.groupBy { it.copy.durationMs / 1000 }
    fun keptFor(old: ComparableCopy, others: Boolean): ComparableCopy? {
        val second = old.copy.durationMs / 1000
        val near = UNKNOWN_ARTIST_GAP_MS / 1000 + 1
        val candidates = (second - near..second + near).flatMap { lengths[it].orEmpty() }
        return candidates
            .filter { it !== old && if (others) isNewer(it, old) && isSameName(it, old) else it.title == old.title && isSameRecording(it, old) || isSameName(it, old) }
            .maxWithOrNull(KEPT_FIRST) ?: if (others) null else candidates.filter { isSameSong(it, old) }.maxWithOrNull(KEPT_FIRST)
    }
    // The same song under another file name, among the app's own files.
    val renamed = staying.filter { it.copy.use != CopyUse.PLAYED }.mapNotNull { old -> keptFor(old, true)?.let { OldCopy(old.copy, it.copy, false) } }
    val foreign = elsewhere.mapNotNull { old -> keptFor(old, false)?.let { OldCopy(old.copy, it.copy, false) } }
    // A kept file can itself be suggested: point at the one that stays in the end.
    val next = renamed.associate { it.copy to it.kept }
    fun last(copy: AudioCopy): AudioCopy = generateSequence(copy) { next[it] }.last()
    return (saved + renamed + foreign).map { if (it.certain) it else it.copy(kept = last(it.kept)) }
        .sortedBy { it.copy.title.lowercase() }
}

private val KEPT_FIRST = compareBy<ComparableCopy>({ it.copy.use }, { it.copy.modified }, { it.copy.uri.length }, { it.copy.uri })

private fun isNewer(kept: ComparableCopy, old: ComparableCopy) = KEPT_FIRST.compare(kept, old) > 0

private fun findSavedCopies(songs: List<ComparableCopy>): List<OldCopy> =
    songs.groupBy { it.title }.values.flatMap { sameTitle ->
        val savedAgain = sameTitle.groupBy { it.savedAs }.values.flatMap { findOldCopies(it, ::isSavedAgain) }
        val removed = savedAgain.map { it.copy }.toSet()
        savedAgain + findOldCopies(sameTitle.filter { it.copy !in removed }, ::isSameRecording).map { it.copy(certain = false) }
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
private val OWN_LAYOUT = Regex("(?:(.*)/)?(?:j'aime|sélections/[^/]+)")
private val EXPORTED = setOf("m4a", "aac", "opus", "ogg", "webm")

/** Folder chosen for downloads, deduced from where the app put a file; null outside the app's own subfolders. */
internal fun exportRoot(folder: String): String? = LAYOUT.matchEntire(folder.trim('/').lowercase())?.groupValues?.get(1)

/** Subfolders that only this app creates: they also tell a download folder that was chosen before the current one. */
internal fun ownRoot(folder: String): String? = OWN_LAYOUT.matchEntire(folder.trim('/').lowercase())?.groupValues?.get(1)

/** Music from elsewhere is left alone, even beside the app's downloads. */
internal fun isAppExport(folder: String, name: String, title: String, roots: Set<String>): Boolean =
    exportRoot(folder) in roots && name.substringAfterLast('.').lowercase() in EXPORTED &&
        (isExportedName(name, title) || title == name.substringBeforeLast('.'))

internal class ComparableCopy(val copy: AudioCopy) {
    val title: String
    val artists: Set<String>
    val savedAs = "${copy.folder}/${copy.name.substringBeforeLast('.').replace(COPY_NUMBER, "")}".lowercase()

    /** Every name this file goes by, as words: its title tag and its file name. */
    val names: Set<String> by lazy { listOf(copy.title, copy.name.substringBeforeLast('.')).map(::nameWords).filter { it.isNotBlank() }.toSet() }
    /** How many times each letter is in the title kept by the app, or in the names of another file. */
    val letters: IntArray by lazy {
        IntArray(26).also { counts -> (if (copy.fromApp) title else "${copy.title} ${copy.name}").let(::words).forEach { word -> word.forEach { if (it in 'a'..'z') counts[it - 'a']++ } } }
    }
    val clues by lazy { SongClues(copy) }
    val asSong by lazy {
        KnownSong(SongItem(id = "-----------", title = copy.title, artists = copy.artist.orEmpty().split(", ").map { Artist(it, null) },
            duration = (copy.durationMs / 1000).toInt(), thumbnail = ""))
    }
    val versions: Set<String> by lazy { listOf(copy.title, copy.name.substringBeforeLast('.').replace(COPY_NUMBER, "")).flatMap(::versionWords).toSet() }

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

/**
 * Files saved by other tools have names like "Artist - Title (Official Video) [320kbps]", with or without tags.
 * Once the artists and the packaging are taken out, both must leave the same title, and an artist must be known on both sides.
 */
internal fun isSameName(kept: ComparableCopy, other: ComparableCopy): Boolean {
    if (abs(kept.copy.durationMs - other.copy.durationMs) > SAME_RECORDING_GAP_MS || kept.versions != other.versions) return false
    val artists = (kept.artists + other.artists).sortedByDescending { it.length }
    fun named(one: ComparableCopy, by: ComparableCopy) = by.artists.any { artist -> artist in one.artists || one.names.any { " $artist " in " $it " } }
    if (!named(other, kept) && !named(kept, other)) return false
    fun titles(copy: ComparableCopy) = copy.names.map { name ->
        val left = artists.fold(" $name ") { text, artist -> text.replace(" $artist ", " ") }.trim().replace(SPACES, " ")
        // A song can be called like its artist.
        left.split(' ').filter { it !in JOINING_WORDS }.joinToString(" ").ifBlank { artists.firstOrNull { " $it " in " $name " } ?: name }
    }
    return titles(kept).any { it in titles(other) }
}

/** Typing mistakes, stylised letters and reversed names, see [SongClues]. */
private fun isSameSong(kept: ComparableCopy, other: ComparableCopy): Boolean =
    abs(kept.copy.durationMs - other.copy.durationMs) <= SAME_RECORDING_GAP_MS && kept.artists.isNotEmpty() &&
        // Comparing every pair word by word would take minutes with thousands of songs.
        missingLetters(kept.letters, other.letters) <= 1 + kept.title.length / 5 &&
        other.clues.score(kept.asSong)?.let { it.exact && it.artistNamed } == true

private fun missingLetters(wanted: IntArray, text: IntArray): Int {
    var missing = 0
    for (index in wanted.indices) if (wanted[index] > text[index]) missing += wanted[index] - text[index]
    return missing
}

private fun nameWords(text: String): String {
    val clean = text.replace(COPY_NUMBER, "").replace('_', ' ').replace(VIDEO_ID, "").replace(TRACK_NUMBER, "")
    val short = clean.replace(FEATURED_IN_BRACKETS, " ").replace(FEATURED, " ").replace(BRACKETS, " ").replace(TOOL_WORDS, " ")
    return plain(short).ifBlank { plain(clean) }.replace(SPACES, " ")
}

/** Words and part numbers that make another recording, even inside brackets. */
private fun versionWords(text: String): List<String> {
    val inBrackets = BRACKETS.findAll(text.replace(VIDEO_ID, "")).flatMap { plain(it.groupValues[1]).split(' ') }
        .filter { word -> word.length < 3 && word.isNotEmpty() && word.all { it.isDigit() } }
    return plain(text.replace('_', ' ')).split(' ').filter { it in VERSION_WORDS } + inBrackets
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
private val LOSSLESS = setOf("flac", "wav", "aif", "aiff", "ape", "wv", "alac", "dsf")
private val SPACES = Regex("\\s+")
private val VIDEO_ID = Regex("\\s*\\[[A-Za-z0-9_-]{11}]$|-(?=[A-Za-z0-9_-]*[a-z])(?=[A-Za-z0-9_-]*[A-Z])(?=[A-Za-z0-9_-]*\\d)[A-Za-z0-9_-]{11}$")
private val TOOL_WORDS = Regex("\\b[\\w-]+\\.(?:com|net|org|cc|io|is|me|info)\\b|\\bspotdown\\b|" +
    "\\b(?:mp3|m4a|aac)?\\s?\\d{2,3}\\s?k(?:bps|bit/s)?\\b|\\bmp3$|" +
    "\\b(?:official|officiel|officielle)(?:\\s+(?:music|lyrics?))?(?:\\s+(?:video|vidéo|audio|clip|visuali[sz]er))?\\b|" +
    "\\b(?:music|lyrics?)\\s+(?:video|vidéo)\\b|\\bclip\\s+officiel\\b", RegexOption.IGNORE_CASE)
private val JOINING_WORDS = setOf("by", "x", "and", "et", "topic")
private val VERSION_WORDS = setOf("live", "remix", "remixed", "acoustic", "acoustique", "instrumental", "karaoke", "cover", "slowed", "sped",
    "nightcore", "reverb", "edit", "mix", "demo", "extended", "acapella", "8d", "bass", "freestyle", "snippet", "reprise", "mashup",
    "interlude", "intro", "outro", "skit", "part", "pt", "remaster", "remastered", "version", "clean")
private val TOPIC = Regex("\\s+-\\s+Topic$", RegexOption.IGNORE_CASE)
private val MARKS = Regex("\\p{M}+")
private val APOSTROPHES = Regex("['’‘`´]")
private val PUNCTUATION = Regex("[^\\p{L}\\p{N}]+")
