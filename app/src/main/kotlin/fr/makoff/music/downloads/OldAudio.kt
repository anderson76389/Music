package fr.makoff.music.downloads

import fr.makoff.music.innertube.models.SongItem
import kotlin.math.abs

/** A song of the phone without a newer copy, that this app did not download or that it saved in a former format. */
internal data class OldAudio(val file: AudioCopy, /** Bits per second, 0 when unknown. */ val bitrate: Int)

/** [SURE] is ticked for the user; the others wait for their choice. */
internal enum class MatchKind { SURE, CHECK, BETTER }

internal data class OldAudioMatch(val old: OldAudio, val song: SongItem, val kind: MatchKind)

/**
 * Songs to offer: music from elsewhere, unless the app already has the same song. When two of these files
 * hold the same song, only the newest is offered.
 */
internal fun findOldAudio(copies: List<AudioCopy>): List<AudioCopy> {
    return copies.filter { it.durationMs > 0 && it.size > 0 }.map(::ComparableCopy).groupBy { it.title }.values.flatMap { sameTitle ->
        val ordered = sameTitle.sortedWith(compareByDescending<ComparableCopy> { it.copy.fromApp }.thenByDescending { it.copy.modified })
        ordered.filterIndexed { index, old ->
            isOffered(old.copy) && old.copy.durationMs >= SHORTEST_SONG_MS && ordered.take(index).none { isSameRecording(it, old) }
        }
    }.map { it.copy }.sortedBy { it.title.lowercase() }
}

/** Files the app saved as raw AAC or Opus and no longer knows can become M4A too. */
private fun isOffered(copy: AudioCopy) = !copy.fromApp ||
    copy.use == CopyUse.NONE && copy.name.substringAfterLast('.').lowercase() in FORMER_FORMATS

/** What the screen explains when the list is short: files seen, from the app, and with a copy. */
internal data class OldAudioCount(val seen: Int = 0, val fromApp: Int = 0, val copies: Int = 0)

internal fun countOldAudio(copies: List<AudioCopy>, offered: Int): OldAudioCount {
    val songs = copies.filter { it.durationMs >= SHORTEST_SONG_MS && it.size > 0 }
    val fromApp = songs.count { !isOffered(it) }
    return OldAudioCount(songs.size, fromApp, songs.size - fromApp - offered)
}

/** Official songs first, then videos, then the closest result, which the user checks. */
internal suspend fun findOldAudioMatch(old: OldAudio, search: suspend (video: Boolean) -> Result<List<SongItem>>): Result<OldAudioMatch?> {
    val songs = search(false).getOrElse { return Result.failure(it) }
    matchOldAudio(old, songs)?.let { return Result.success(it) }
    val videos = search(true).getOrElse { return Result.failure(it) }
    return Result.success(matchOldAudio(old, videos, video = true) ?: closestOldAudio(old, songs + videos))
}

/**
 * Leaks and fan uploads name the uploader as artist, or nobody, and other tools cut a few seconds.
 * Enough words in common and nearly the same length make a result worth showing, never worth ticking.
 */
internal fun closestOldAudio(old: OldAudio, results: List<SongItem>): OldAudioMatch? {
    val file = old.file
    val artist = file.artist?.takeIf { it.isNotBlank() && it != "<unknown>" && it != SHARED_ALBUM_ARTIST }
    val singers = words(artist.orEmpty())
    val wanted = words(oldAudioQuery(file)) - singers
    if (wanted.isEmpty()) return null
    return results.filter { !it.isEpisode && FolderAudioDownloads.videoId.matches(it.id) }.mapNotNull { song ->
        val gap = abs((song.duration ?: return@mapNotNull null) * 1000L - file.durationMs)
        val title = words(song.title.replace(TOOL_NOISE, " "))
        val names = song.artists.flatMap { words(it.name) }.toSet()
        val known = title + names
        val versions = (wanted + singers).filter { it in VERSION_WORDS }.toSet()
        if (gap > CLOSE_GAP_MS || versions != (title.filter { it in VERSION_WORDS }.toSet() - names)) return@mapNotNull null
        val own = title - singers - names
        val inFile = wanted.count { it in known } / wanted.size.toDouble()
        val inSong = if (own.isEmpty()) 1.0 else own.count { it in wanted } / own.size.toDouble()
        // A short title is shared by many songs: the singer must be named somewhere.
        val named = singers.isEmpty() || singers.any { it in known } || inFile == 1.0 && inSong == 1.0 && wanted.size >= 3
        if (!named || inFile < MOST_WORDS || inSong < HALF_WORDS) return@mapNotNull null
        song to inFile + inSong - gap / CLOSE_GAP_MS.toDouble()
    }.maxByOrNull { it.second }?.let { OldAudioMatch(old, it.first, MatchKind.CHECK) }
}

private fun words(text: String) = plain(text).split(' ').filter { it.isNotBlank() && it !in EMPTY_WORDS }.toSet()

internal fun matchOldAudio(old: OldAudio, results: List<SongItem>, video: Boolean = false): OldAudioMatch? {
    val songs = results.filter { song -> !song.isEpisode && FolderAudioDownloads.videoId.matches(song.id) && song.artists.any { it.name.isNotBlank() } }
    val wanted = ComparableCopy(old.file)
    val matches = songs.filter { isMatch(wanted, it, it.title) }
    val song = matches.firstOrNull() ?: run {
        // "Song (Radio Edit)" can be the file named "Song": the same length makes it worth showing.
        val short = ComparableCopy(old.file.copy(title = withoutBrackets(old.file.title), name = withoutBrackets(old.file.name)))
        songs.firstOrNull { isMatch(short, it, withoutBrackets(it.title)) }?.let { return OldAudioMatch(old, it, MatchKind.CHECK) }
        val named = songs.firstOrNull { isNamedIn(old.file, it) } ?: return null
        return OldAudioMatch(old, named, if (video) MatchKind.CHECK else if (isBetterThanYouTube(old)) MatchKind.BETTER else MatchKind.SURE)
    }
    // Clean and explicit versions share title, artist and length: only the user knows which one the file holds.
    val twoVersions = matches.any { it.explicit != song.explicit }
    return OldAudioMatch(old, song, when {
        wanted.artists.isEmpty() || twoVersions || video -> MatchKind.CHECK
        isBetterThanYouTube(old) -> MatchKind.BETTER
        else -> MatchKind.SURE
    })
}

private fun isMatch(wanted: ComparableCopy, song: SongItem, title: String): Boolean {
    val found = ComparableCopy(AudioCopy("", title, "", title, song.artists.joinToString { it.name },
        (song.duration ?: return false) * 1000L, 0, 0))
    return found.title == wanted.title && isSameRecording(wanted, found)
}

/** Files saved by other tools have names like "Artist Title (Official Video) [320kbps]": both names inside, same length. */
private fun isNamedIn(file: AudioCopy, song: SongItem): Boolean {
    if (abs((song.duration ?: return false) * 1000L - file.durationMs) > NAMED_GAP_MS) return false
    val title = plain(withoutBrackets(song.title)).ifBlank { return false }
    val artists = song.artists.map { plain(it.name) }.filter { it.isNotBlank() }
    fun versions(text: String) = text.split(' ').filter { it in VERSION_WORDS }.toSet()
    val version = versions(plain(song.title) + " " + artists.joinToString(" "))
    return listOf("${file.artist.orEmpty()} ${file.title}", file.name.substringBeforeLast('.')).any { name ->
        val text = " ${plain(name)} "
        // The title must be there besides the artist's own name.
        artists.any { " $it " in text && " $title " in text.replaceFirst(" $it ", "  ") } && versions(text) == version
    }
}

private fun withoutBrackets(text: String) = text.replace(Regex("[(\\[][^()\\[\\]]*[)\\]]"), " ").replace(Regex("\\s+"), " ").trim()

/** YouTube's M4A is usually 128 kbit/s: replacing these files would lose quality. */
internal fun isBetterThanYouTube(old: OldAudio): Boolean =
    old.bitrate > BEST_USUAL_BITRATE || old.file.name.substringAfterLast('.').lowercase() in LOSSLESS_EXTENSIONS

internal fun oldAudioQuery(copy: AudioCopy): String {
    val stem = copy.name.substringBeforeLast('.')
    val artist = copy.artist?.takeIf { it.isNotBlank() && it != "<unknown>" && it != SHARED_ALBUM_ARTIST }
    val title = copy.title.takeIf { it.isNotBlank() && (artist != null || it != stem) }
        ?: stem.replace(COPY_NUMBER, "").replace(TRACK_NUMBER, "").replace('_', ' ')
    return listOfNotNull(artist, title.replace(TOOL_NOISE, " ").ifBlank { title }).joinToString(" ").replace(Regex("\\s+"), " ").trim().take(200)
}

/** Remembers which file a download replaces, until that file goes to the bin. */
internal data class PendingReplacement(val songId: String, val size: Long, val modified: Long, val uri: String) {
    fun encode() = "$songId|$size|$modified|$uri"

    /** An address in the audio index can be given to another file later. */
    fun isStill(copy: AudioCopy) = copy.uri == uri && copy.size == size && copy.modified == modified && copy.use == CopyUse.NONE

    companion object {
        fun parse(value: String): PendingReplacement? {
            val parts = value.split('|', limit = 4)
            if (parts.size != 4) return null
            return PendingReplacement(parts[0], parts[1].toLongOrNull() ?: return null, parts[2].toLongOrNull() ?: return null, parts[3])
        }
    }
}

private const val SHORTEST_SONG_MS = 30_000L
private const val NAMED_GAP_MS = 2_000L
private const val CLOSE_GAP_MS = 10_000L
private const val MOST_WORDS = 0.7
private const val HALF_WORDS = 0.5
private val FORMER_FORMATS = setOf("aac", "opus", "ogg", "webm")
private val EMPTY_WORDS = setOf("feat", "ft", "featuring", "prod", "by", "official", "officiel", "audio", "video", "music", "lyrics", "lyric", "hd", "hq")
private const val BEST_USUAL_BITRATE = 160_000
private val VERSION_WORDS = setOf("live", "remix", "remixed", "acoustic", "instrumental", "karaoke", "cover", "slowed", "sped", "nightcore",
    "reverb", "edit", "mix", "demo", "extended", "acapella", "8d", "bass", "freestyle", "snippet", "reprise", "mashup")
private val TOOL_NOISE = Regex("\\b[\\w-]+\\.(?:com|net|org|cc|io|is|me|info)\\b|[(\\[]?\\b(?:mp3|m4a|aac)?_?\\d{2,3}\\s?k(?:bps|bit/s)?\\b[)\\]]?|" +
    "[(\\[][^()\\[\\]]*\\b(?:official|officiel|audio|video|vidéo|lyrics?|paroles|clip|visuali[sz]er)\\b[^()\\[\\]]*[)\\]]", RegexOption.IGNORE_CASE)
private val LOSSLESS_EXTENSIONS = setOf("flac", "wav", "aif", "aiff", "ape", "wv", "alac", "dsf")
