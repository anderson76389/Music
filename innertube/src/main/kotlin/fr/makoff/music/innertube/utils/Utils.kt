package fr.makoff.music.innertube.utils

import fr.makoff.music.innertube.YouTube
import fr.makoff.music.innertube.pages.LibraryPage
import fr.makoff.music.innertube.pages.PlaylistPage
import java.security.MessageDigest

/** Pages hold 25 to 100 entries: libraries over 5000 songs never synced with a limit of 50. */
private const val MAX_PAGES = 200

@JvmName("completedLibrary")
suspend fun Result<PlaylistPage>.completed(): Result<PlaylistPage> = runCatching {
    val page = getOrThrow()
    val songs = page.songs.toMutableList()
    var rowCount = page.rowCount
    var continuation = page.songsContinuation
    val seenContinuations = mutableSetOf<String>()
    var requestCount = 0

    while (continuation != null) {
        check(requestCount++ < MAX_PAGES) { "Playlist pagination exceeded $MAX_PAGES requests" }
        check(seenContinuations.add(continuation)) { "Playlist pagination repeated a continuation" }

        val continuationPage = YouTube.playlistContinuation(continuation).getOrThrow()
        songs += continuationPage.songs
        rowCount += continuationPage.rowCount
        continuation = continuationPage.continuation
    }
    PlaylistPage(
        playlist = page.playlist,
        songs = songs,
        songsContinuation = null,
        continuation = page.continuation,
        rowCount = rowCount,
    )
}

@JvmName("completedPlaylist")
suspend fun Result<LibraryPage>.completed(): Result<LibraryPage> = runCatching {
    val page = getOrThrow()
    val items = page.items.toMutableList()
    var isPartial = page.isPartial
    var continuation = page.continuation
    val seenContinuations = mutableSetOf<String>()
    var requestCount = 0

    while (continuation != null) {
        check(requestCount++ < MAX_PAGES) { "Library pagination exceeded $MAX_PAGES requests" }
        check(seenContinuations.add(continuation)) { "Library pagination repeated a continuation" }

        val continuationPage = YouTube.libraryContinuation(continuation, isUploaded = page.isUploaded).getOrThrow()
        items += continuationPage.items
        isPartial = isPartial || continuationPage.items.isEmpty()
        continuation = continuationPage.continuation
    }
    page.copy(items = items, continuation = null, isPartial = isPartial)
}

fun ByteArray.toHex(): String = joinToString(separator = "") { eachByte -> "%02x".format(eachByte) }

fun sha1(str: String): String = MessageDigest.getInstance("SHA-1").digest(str.toByteArray()).toHex()

fun parseCookieString(cookie: String): Map<String, String> =
    cookie.split("; ")
        .filter { it.isNotEmpty() }
        .mapNotNull { part ->
            val splitIndex = part.indexOf('=')
            if (splitIndex == -1) null
            else part.substring(0, splitIndex) to part.substring(splitIndex + 1)
        }
        .toMap()

fun String.parseTime(): Int? {
    try {
        // YouTube Music returns duration with locale-dependent separators
        // (":" en-US, "." some locales, "," EU). Accept all.
        val parts = split(Regex("[:.,]")).map { it.toInt() }
        if (parts.size == 2) {
            return parts[0] * 60 + parts[1]
        }
        if (parts.size == 3) {
            return parts[0] * 3600 + parts[1] * 60 + parts[2]
        }
    } catch (e: Exception) {
        return null
    }
    return null
}
