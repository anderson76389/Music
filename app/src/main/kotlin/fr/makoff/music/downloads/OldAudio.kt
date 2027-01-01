package fr.makoff.music.downloads

import fr.makoff.music.innertube.models.SongItem

/** A song of the phone without a newer copy, that this app did not download or that it saved in a former format. */
internal data class OldAudio(val file: AudioCopy, /** Bits per second, 0 when unknown. */ val bitrate: Int)

/** [SURE] is ticked for the user; the others wait for their choice. */
internal enum class MatchKind { SURE, CHECK, BETTER }

internal data class OldAudioMatch(val old: OldAudio, val song: SongItem, val kind: MatchKind, /** Recognised by its sound. */ val heard: Boolean = false)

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

/** The song that the recording itself reveals, whatever the file is called. */
internal data class HeardSong(val title: String, val artist: String)

/**
 * Looks for the song of a file with several searches, then listens to the file when its name is not enough.
 * A failure of the first search means that YouTube Music does not answer.
 */
internal suspend fun findOldAudioMatch(old: OldAudio, listen: suspend () -> HeardSong? = { null },
    search: suspend (query: String, video: Boolean) -> Result<List<SongItem>>): Result<OldAudioMatch?> {
    val found = bestMatch(old, search).getOrElse { return Result.failure(it) }
    if (found != null && found.kind != MatchKind.CHECK) return Result.success(found)
    val heard = listen() ?: return Result.success(found)
    val named = old.copy(file = old.file.copy(title = heard.title, artist = heard.artist, name = "", folder = ""))
    val match = bestMatch(named, search).getOrElse { return Result.success(found) } ?: return Result.success(found)
    // A slowed or live file can sound like the original: its own name has the last word.
    if (fileVersions(old.file) != songVersions(match.song)) return Result.success(found)
    return Result.success(match.copy(old = old, heard = true))
}

private suspend fun bestMatch(old: OldAudio, search: suspend (String, Boolean) -> Result<List<SongItem>>): Result<OldAudioMatch?> {
    val clues = SongClues(old.file)
    val songs = mutableListOf<SongItem>()
    val videos = mutableListOf<SongItem>()
    var answered = false
    suspend fun ask(query: String, video: Boolean): Result<OldAudioMatch?> {
        val items = search(query, video).getOrElse { return if (answered) Result.success(null) else Result.failure(it) }
        answered = true
        (if (video) videos else songs) += items
        return Result.success(if (video) null else matchOldAudio(old, songs)?.takeIf { it.kind != MatchKind.CHECK })
    }
    clues.videoId?.let { ask(it, true).getOrElse { failure -> return Result.failure(failure) } }
    for ((index, query) in clues.queries().withIndex()) {
        ask(query, false).getOrElse { return Result.failure(it) }?.let { return Result.success(it) }
        ask(query, true).getOrElse { return Result.failure(it) }
        // Other spellings are only worth a search when nothing is clearly the same song.
        if (index == 0 && (songs + videos).any { item -> clues.score(item)?.let { it.exact && it.artistNamed } == true }) break
    }
    return Result.success(matchOldAudio(old, songs, videos))
}

/** The best result; only an official song with the same title, artist, version and length is sure. */
internal fun matchOldAudio(old: OldAudio, songs: List<SongItem>, videos: List<SongItem> = emptyList()): OldAudioMatch? {
    val clues = SongClues(old.file)
    // YouTube Music puts the best known recording first, which tells it from its covers.
    fun scores(results: List<SongItem>) = results.distinctBy { it.id }.mapIndexedNotNull { rank, song ->
        clues.score(song)?.let { it.copy(score = it.score - (rank * RANK_HANDICAP).coerceAtMost(VIDEO_HANDICAP)) }
    }
    val official = scores(songs).map { if (it.exact) it.copy(score = it.score + 1) else it }
    val best = (official + scores(videos).map { it.copy(score = it.score - VIDEO_HANDICAP) }).maxByOrNull { it.score } ?: return null
    // Clean and explicit versions share title, artist and length: only the user knows which one the file holds.
    val twoVersions = official.any { it.exact && it.artistNamed && it.song.explicit != best.song.explicit }
    val sure = best.song.id == clues.videoId || best in official && best.exact && best.artistNamed && !twoVersions
    return OldAudioMatch(old, best.song, when {
        !sure -> MatchKind.CHECK
        isBetterThanYouTube(old) -> MatchKind.BETTER
        else -> MatchKind.SURE
    })
}

/** YouTube's M4A is usually 128 kbit/s: replacing these files would lose quality. */
internal fun isBetterThanYouTube(old: OldAudio): Boolean =
    old.bitrate > BEST_USUAL_BITRATE || old.file.name.substringAfterLast('.').lowercase() in LOSSLESS_EXTENSIONS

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
private const val VIDEO_HANDICAP = 0.1
private const val RANK_HANDICAP = 0.02
private val FORMER_FORMATS = setOf("aac", "opus", "ogg", "webm")
private const val BEST_USUAL_BITRATE = 160_000
private val LOSSLESS_EXTENSIONS = setOf("flac", "wav", "aif", "aiff", "ape", "wv", "alac", "dsf")
