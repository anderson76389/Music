package fr.makoff.music.downloads

import android.app.PendingIntent
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.media3.exoplayer.offline.Download
import fr.makoff.music.constants.FolderAudioTreeKey
import fr.makoff.music.utils.dataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** What was compared is shown too, so that an empty list can be understood. */
internal data class DuplicateSearch(val old: List<OldCopy>, val songs: Int, val fromApp: Int)

/** Finds old copies of the songs this app downloaded and moves them to Android's bin, where they stay 30 days. */
@RequiresApi(30)
internal object DuplicateAudioFiles {
    /** Android shows one confirmation per request and refuses very large ones. */
    const val BATCH = 500
    private const val OPENED_AT_ONCE = 8
    private const val BIN_DAYS = 29L
    private const val LIKED_PREFIX = "likedAudio:"
    private val BINNED = stringSetPreferencesKey("binnedDuplicates")

    suspend fun find(context: Context): DuplicateSearch = withContext(Dispatchers.IO) {
        val songs = readIndex(context)
        val found = findOldCopies(songs)
        // The index can list a file that is gone: removing the others would then lose the song.
        val readable = readable(context, found.map { it.kept.uri })
        DuplicateSearch(found.filter { it.kept.uri in readable }, songs.size, songs.count { it.fromApp })
    }

    /** Checks the kept files again, since time has passed on the screen, and leaves out copies without one. */
    suspend fun stillSafe(context: Context, selected: List<OldCopy>): List<OldCopy> = withContext(Dispatchers.IO) {
        val readable = readable(context, selected.flatMap { listOf(it.kept.uri, it.copy.uri) })
        selected.filter { it.kept.uri in readable && it.copy.uri in readable }
    }

    /** Opening a file takes Android several milliseconds, which adds up over thousands of songs. */
    private suspend fun readable(context: Context, uris: List<String>): Set<String> = coroutineScope {
        val distinct = uris.distinct()
        distinct.chunked(distinct.size / OPENED_AT_ONCE + 1).map { part ->
            async { part.filter { ensureActive(); isReadable(context, it) } }
        }.awaitAll().flatten().toSet()
    }

    /** Files outside the bin. Android answers "accepted" even when it could not move some of them. */
    suspend fun outsideBin(context: Context, uris: List<String>): Set<String> = withContext(Dispatchers.IO) {
        val wanted = uris.toSet()
        val columns = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.VOLUME_NAME)
        val found = HashSet<String>()
        checkNotNull(context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, columns, null, null, null)).use { cursor ->
            while (cursor.moveToNext()) {
                val uri = audioUri(cursor.getString(1) ?: continue, cursor.getLong(0))
                if (uri in wanted) found += uri
            }
        }
        found
    }

    private fun audioUri(volume: String, id: Long) =
        ContentUris.withAppendedId(MediaStore.Audio.Media.getContentUri(volume), id).toString()

    fun binRequest(context: Context, uris: List<String>, restore: Boolean = false): PendingIntent =
        MediaStore.createTrashRequest(context.contentResolver, uris.map(Uri::parse), !restore)

    suspend fun binned(context: Context): List<String> {
        val oldest = System.currentTimeMillis() - BIN_DAYS * 86_400_000L
        return context.dataStore.data.first()[BINNED].orEmpty()
            .filter { (it.substringBefore('|').toLongOrNull() ?: 0L) > oldest }.map { it.substringAfter('|') }
    }

    suspend fun onRestored(context: Context, uris: List<String>) {
        context.dataStore.edit { prefs ->
            prefs[BINNED] = prefs[BINNED].orEmpty().filter { it.substringAfter('|') !in uris }.toSet()
        }
    }

    suspend fun onBinned(context: Context, removed: List<OldCopy>) {
        val now = System.currentTimeMillis()
        val replacements = removed.mapNotNull { old -> old.copy.document?.let { it to old.kept.document } }.toMap()
        context.dataStore.edit { prefs ->
            prefs[BINNED] = prefs[BINNED].orEmpty() + removed.map { "$now|${it.copy.uri}" }
            // Automatic downloads of liked songs would fetch a file they cannot find again.
            for ((songId, key, document) in likedDocuments(prefs)) if (document in replacements) {
                val replacement = replacements[document]
                if (replacement != null) prefs[key] = replacement
                else prefs[AutoLikedDownloads.SKIPPED] = prefs[AutoLikedDownloads.SKIPPED].orEmpty() + songId
            }
        }
    }

    private fun likedDocuments(prefs: Preferences): List<Triple<String, Preferences.Key<String>, String>> =
        prefs.asMap().mapNotNull { (key, value) ->
            if (key.name.startsWith(LIKED_PREFIX) && value is String)
                Triple(key.name.substringAfterLast(':'), stringPreferencesKey(key.name), value) else null
        }

    private fun isReadable(context: Context, uri: String): Boolean = runCatching {
        context.contentResolver.openAssetFileDescriptor(Uri.parse(uri), "r")?.use { it.length != 0L } == true
    }.getOrDefault(false)

    /** Every song of the phone, see [AudioCopy.fromApp]. */
    internal suspend fun readIndex(context: Context): List<AudioCopy> {
        val downloads = FolderAudioDownloads.downloadUtil(context)
        val played = downloads.downloads.value.values
            .filter { it.state == Download.STATE_COMPLETED && it.request.uri.scheme == "content" }
        val uses = HashMap<String, Pair<CopyUse, String>>()
        val songIds = HashMap<String, String>()
        fun remember(document: String, songId: String, use: CopyUse) = locations(Uri.parse(document)).forEach {
            uses[it] = use to document
            songIds[it] = songId
        }
        for ((songId, _, document) in likedDocuments(context.dataStore.data.first())) remember(document, songId, CopyUse.LIKED)
        for (download in played) remember(download.request.uri.toString(), download.request.id, CopyUse.PLAYED)

        val copies = mutableListOf<Pair<String, AudioCopy>>()
        @Suppress("DEPRECATION") // Only compared with document addresses, never opened.
        val path = MediaStore.Audio.Media.DATA
        val columns = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.VOLUME_NAME, MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.RELATIVE_PATH, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.DATE_MODIFIED, path)
        context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, columns,
            "${MediaStore.Audio.Media.IS_MUSIC} != 0", null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                currentCoroutineContext().ensureActive()
                val id = cursor.getLong(0)
                val volume = cursor.getString(1) ?: continue
                val name = cursor.getString(2) ?: continue
                val folder = cursor.getString(3).orEmpty()
                val location = listOf(pathLocation(if (volume == MediaStore.VOLUME_EXTERNAL_PRIMARY) "primary" else volume, folder + name),
                    fileLocation(cursor.getString(9).orEmpty()), idLocation(id.toString())).firstOrNull { it in uses }
                val use = location?.let(uses::get)
                // Raw .aac exports carry no tags, but the app knows the songs it downloaded.
                val song = location?.let(songIds::get)?.let(downloads.database::getSongByIdBlocking)
                copies += "$volume:/$folder" to AudioCopy(
                    uri = audioUri(volume, id),
                    name = name,
                    folder = folder.trim('/'),
                    title = song?.song?.title ?: cursor.getString(4).orEmpty(),
                    artist = song?.artists?.joinToString { it.name }?.takeIf { it.isNotBlank() } ?: cursor.getString(5),
                    durationMs = cursor.getLong(6),
                    size = cursor.getLong(7),
                    modified = cursor.getLong(8),
                    use = use?.first ?: CopyUse.NONE,
                    document = use?.second,
                )
            }
        }
        val tree = context.dataStore.data.first()[FolderAudioTreeKey]?.takeIf { it.isNotBlank() }?.let(Uri::parse)
        val chosen = tree?.let(::treeRoot)
        val roots = copies.filter { it.second.use != CopyUse.NONE }.mapNotNull { exportRoot(it.first) }.toSet() +
            copies.mapNotNull { ownRoot(it.first) } + listOfNotNull(chosen)
        return copies.map { (folder, copy) ->
            copy.copy(fromApp = copy.use != CopyUse.NONE || isAppExport(folder, copy.name, copy.title, roots))
        }
    }

    /** The download folder, written like the folders of the audio index. */
    internal fun treeRoot(tree: Uri): String? {
        val id = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return null
        val kind = id.substringBefore(':')
        val value = id.substringAfter(':', "")
        val primary = MediaStore.VOLUME_EXTERNAL_PRIMARY
        return when (tree.authority) {
            "com.android.externalstorage.documents" ->
                if (kind == "home") "$primary:/Documents/$value" else "${if (kind == "primary") primary else kind}:/$value"
            "com.android.providers.downloads.documents" -> when {
                id == "downloads" -> "$primary:/Download"
                kind == "raw" && value.startsWith("/storage/emulated/") -> "$primary:/" + value.split('/', limit = 5).getOrElse(4) { "" }
                else -> null
            }
            else -> null
        }?.trimEnd('/')?.lowercase()
    }

    /** The same file has one address for the folder picker and another in the audio index. */
    internal fun locations(document: Uri): List<String> {
        val id = runCatching { DocumentsContract.getDocumentId(document) }.getOrNull() ?: return emptyList()
        val kind = id.substringBefore(':')
        val value = id.substringAfter(':', "")
        return when (document.authority) {
            "com.android.externalstorage.documents" ->
                listOf(if (kind == "home") pathLocation("primary", "Documents/$value") else pathLocation(kind, value))
            "com.android.providers.downloads.documents", "com.android.providers.media.documents" -> when (kind) {
                "raw" -> listOf(fileLocation(value))
                "msf", "audio" -> listOf(idLocation(value))
                else -> emptyList()
            }
            else -> emptyList()
        }
    }

    // Shared storage ignores case.
    private fun pathLocation(volume: String, path: String) = "path:$volume:$path".lowercase()
    private fun fileLocation(path: String) = "file:$path".lowercase()
    private fun idLocation(id: String) = "id:$id"
}
