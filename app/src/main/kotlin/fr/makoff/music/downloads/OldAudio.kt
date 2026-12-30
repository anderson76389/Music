package fr.makoff.music.downloads

import fr.makoff.music.innertube.models.SongItem

/** A song of the phone that this app did not download and that has no newer copy. */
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
            !old.copy.fromApp && old.copy.durationMs >= SHORTEST_SONG_MS && ordered.take(index).none { isSameRecording(it, old) }
        }
    }.map { it.copy }.sortedBy { it.title.lowercase() }
}

internal fun matchOldAudio(old: OldAudio, results: List<SongItem>, video: Boolean = false): OldAudioMatch? {
    val songs = results.filter { song -> !song.isEpisode && FolderAudioDownloads.videoId.matches(song.id) && song.artists.any { it.name.isNotBlank() } }
    val wanted = ComparableCopy(old.file)
    val matches = songs.filter { isMatch(wanted, it, it.title) }
    val song = matches.firstOrNull() ?: run {
        // "Song (Radio Edit)" can be the file named "Song": the same length makes it worth showing.
        val short = ComparableCopy(old.file.copy(title = withoutBrackets(old.file.title), name = withoutBrackets(old.file.name)))
        return songs.firstOrNull { isMatch(short, it, withoutBrackets(it.title)) }?.let { OldAudioMatch(old, it, MatchKind.CHECK) }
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

private fun withoutBrackets(text: String) = text.replace(Regex("[(\\[][^()\\[\\]]*[)\\]]"), " ").replace(Regex("\\s+"), " ").trim()

/** YouTube's M4A is usually 128 kbit/s: replacing these files would lose quality. */
internal fun isBetterThanYouTube(old: OldAudio): Boolean =
    old.bitrate > BEST_USUAL_BITRATE || old.file.name.substringAfterLast('.').lowercase() in LOSSLESS_EXTENSIONS

internal fun oldAudioQuery(copy: AudioCopy): String {
    val stem = copy.name.substringBeforeLast('.')
    val artist = copy.artist?.takeIf { it.isNotBlank() && it != "<unknown>" && it != SHARED_ALBUM_ARTIST }
    val title = copy.title.takeIf { it.isNotBlank() && (artist != null || it != stem) }
        ?: stem.replace(COPY_NUMBER, "").replace(TRACK_NUMBER, "").replace('_', ' ')
    return listOfNotNull(artist, title).joinToString(" ").replace(Regex("\\s+"), " ").trim().take(200)
}

/** Remembers which file a download replaces, until that file goes to the bin. */
internal data class PendingReplacement(val songId: String, val size: Long, val modified: Long, val uri: String) {
    fun encode() = "$songId|$size|$modified|$uri"

    /** An address in the audio index can be given to another file later. */
    fun isStill(copy: AudioCopy) = copy.uri == uri && copy.size == size && copy.modified == modified && !copy.fromApp

    companion object {
        fun parse(value: String): PendingReplacement? {
            val parts = value.split('|', limit = 4)
            if (parts.size != 4) return null
            return PendingReplacement(parts[0], parts[1].toLongOrNull() ?: return null, parts[2].toLongOrNull() ?: return null, parts[3])
        }
    }
}

private const val SHORTEST_SONG_MS = 30_000L
private const val BEST_USUAL_BITRATE = 160_000
private val LOSSLESS_EXTENSIONS = setOf("flac", "wav", "aif", "aiff", "ape", "wv", "alac", "dsf")
