package fr.makoff.music.downloads

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.core.app.NotificationCompat
import androidx.datastore.preferences.core.edit
import androidx.documentfile.provider.DocumentFile
import androidx.media3.exoplayer.offline.Download
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import fr.makoff.music.R
import fr.makoff.music.models.MediaMetadata
import fr.makoff.music.models.toMediaMetadata
import fr.makoff.music.playback.DownloadUtil
import fr.makoff.music.utils.dataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.abs

/** Gives files exported by earlier versions the shared album that new solo downloads receive. */
class AlbumRetagWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val tree = inputData.getString("tree")?.let(Uri::parse) ?: return@withContext Result.failure()
        try {
            setForeground(notification())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { /* A background restart may refuse the notification; the work can still run. */ }
        try {
            val summary = retagExportedAlbums(applicationContext, tree, File(applicationContext.cacheDir, "album-retag/$id")) { done, total ->
                setProgress(workDataOf("done" to done, "total" to total))
            }
            Result.success(workDataOf("changed" to summary.changed, "ready" to summary.ready, "untouched" to summary.untouched))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.failure()
        }
    }

    private fun notification(): ForegroundInfo {
        val manager = requireNotNull(applicationContext.getSystemService(NotificationManager::class.java))
        val title = applicationContext.getString(R.string.album_retag_title)
        manager.createNotificationChannel(NotificationChannel(NAME, title, NotificationManager.IMPORTANCE_LOW))
        val notification = NotificationCompat.Builder(applicationContext, NAME)
            .setSmallIcon(R.drawable.download)
            .setContentTitle(title)
            .setProgress(0, 0, true)
            .setOngoing(true)
            .addAction(0, applicationContext.getString(R.string.folder_audio_cancel),
                WorkManager.getInstance(applicationContext).createCancelPendingIntent(id))
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(id.hashCode(), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(id.hashCode(), notification)
    }

    companion object {
        const val NAME = "album-retag"

        fun start(context: Context, tree: Uri) {
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<AlbumRetagWorker>().setInputData(workDataOf("tree" to tree.toString())).build())
        }
    }
}

internal data class RetagSummary(val changed: Int, val ready: Int, val untouched: Int)

private enum class Outcome { CHANGED, READY, UNTOUCHED }
private class Candidate(val parent: DocumentFile, val document: DocumentFile, val name: String, val folders: List<String>)

private const val OLD = ".makoff-old"
private const val NEW = ".makoff-new"

/** Only the folders used for solo and liked songs are visited: "Albums" and "Playlists" keep their tags. */
internal suspend fun retagExportedAlbums(context: Context, tree: Uri, directory: File,
    progress: suspend (Int, Int) -> Unit = { _, _ -> }): RetagSummary {
    val root = DocumentFile.fromTreeUri(context, tree)?.takeIf { it.canWrite() } ?: throw IOException("Document tree is not writable")
    val top = root.listFiles().filter { it.isDirectory }.associateBy { it.name }
    val folders = listOf(AutoLikedDownloads.FOLDER, "Audio").mapNotNull { name -> top[name]?.let { it to listOf(name) } } +
        top["Sélections"]?.listFiles().orEmpty().filter { it.isDirectory }.map { it to listOf("Sélections", it.name.orEmpty()) }
    val candidates = folders.flatMap { (folder, path) ->
        recoverInterruptedReplacements(folder).filter { (name, _) -> name.substringAfterLast('.').lowercase() in setOf("m4a", "opus") }
            .map { (name, document) -> Candidate(folder, document, name, path) }
    }
    val downloads = FolderAudioDownloads.downloadUtil(context)
    val songs = downloads.downloads.value.values
        .filter { it.state == Download.STATE_COMPLETED && it.request.uri.scheme == "content" }
        .mapNotNull { download -> documentIdOrNull(download.request.uri)?.let { it to download.request.id } }.toMap()
    val outcomes = mutableListOf<Outcome>()
    progress(0, candidates.size)
    for (candidate in candidates) {
        currentCoroutineContext().ensureActive()
        outcomes += try {
            retag(context, downloads, tree, candidate, documentIdOrNull(candidate.document.uri)?.let(songs::get), directory)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Outcome.UNTOUCHED
        } finally {
            directory.deleteRecursively()
        }
        progress(outcomes.size, candidates.size)
    }
    return RetagSummary(outcomes.count { it == Outcome.CHANGED }, outcomes.count { it == Outcome.READY },
        outcomes.count { it == Outcome.UNTOUCHED })
}

private suspend fun retag(context: Context, downloads: DownloadUtil, tree: Uri, candidate: Candidate, songId: String?, directory: File): Outcome {
    check(directory.isDirectory || directory.mkdirs())
    val extension = candidate.name.substringAfterLast('.').lowercase()
    val source = File(directory, "source.$extension")
    context.contentResolver.openInputStream(candidate.document.uri)?.use { input -> source.outputStream().use { input.copyTo(it) } }
        ?: throw IOException("Cannot read document")
    val tags = readTags(source)
    val song = songId?.let(downloads.database::getSongByIdBlocking)
    val album = if (song?.song?.liked == true) AutoLikedDownloads.FOLDER
        else sharedAlbumTitle(candidate.folders) ?: return Outcome.UNTOUCHED
    if (tags.album == album && tags.albumArtist == SHARED_ALBUM_ARTIST) return Outcome.READY
    // The chosen folder may also hold personal music: leave anything this app did not export.
    if (songId == null && !isExportedName(candidate.name, tags.title)) return Outcome.UNTOUCHED
    if (tags.picture != null && !isJpeg(tags.picture)) return Outcome.UNTOUCHED

    val known = song?.toMediaMetadata()
    val title = tags.title ?: known?.title ?: return Outcome.UNTOUCHED
    val artists = tags.artist?.let { listOf(MediaMetadata.Artist(null, it)) } ?: known?.artists.orEmpty()
    val cover = tags.picture?.let { bytes ->
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        Cover(bytes, bounds.outWidth, bounds.outHeight)
    }
    val tagged = writeAudioTags(context, source, MediaMetadata(songId.orEmpty(), title, artists, 0), 0, directory,
        tags.year ?: known?.album?.year, album, cover)
    val written = readTags(tagged)
    check(written.album == album && written.title == title && (written.picture != null) == (tags.picture != null) &&
        abs(written.duration - tags.duration) <= 1000) { "Retagged file does not match its source" }

    currentCoroutineContext().ensureActive()
    // Renaming moves the document's own address, so keep the one that was registered.
    val originalUri = candidate.document.uri
    withContext(NonCancellable) {
        val uri = replaceDocument(context, candidate, tagged)
        if (songId != null) downloads.updateExternalAudio(songId, uri, tagged.length())
        if (uri != originalUri) context.dataStore.edit { prefs ->
            val key = songId?.let { AutoLikedDownloads.documentKey(tree.toString(), it) }
            if (key != null && prefs[key] != null) prefs[key] = uri.toString()
        }
        scanExportedAudio(context, uri, extension)
    }
    return Outcome.CHANGED
}

/** The original stays on disk until the complete new file carries its name. */
private fun replaceDocument(context: Context, candidate: Candidate, tagged: File): Uri {
    val original = candidate.document
    // A generic type keeps the provider from appending an audio extension to the temporary name.
    val replacement = candidate.parent.createFile("application/octet-stream", candidate.name + NEW)
        ?: throw IOException("Cannot create document")
    var moved = false
    try {
        val copied = context.contentResolver.openOutputStream(replacement.uri, "w")?.use { output ->
            tagged.inputStream().use { it.copyTo(output) }
        }
        if (copied != tagged.length() || replacement.length() != copied) throw IOException("Incomplete document")
        moved = original.renameTo(candidate.name + OLD)
        if (!moved || !replacement.renameTo(candidate.name)) throw IOException("Cannot finalize document")
    } catch (error: Exception) {
        runCatching { replacement.delete() }
        if (moved) runCatching { original.renameTo(candidate.name) }
        throw error
    }
    runCatching { original.delete() }
    return replacement.uri
}

/** If the process died during a replacement, put the original back or finish the cleanup. */
private fun recoverInterruptedReplacements(folder: DocumentFile): Map<String, DocumentFile> {
    val files = folder.listFiles().filter { it.isFile }.mapNotNull { file -> file.name?.let { it to file } }.toMap().toMutableMap()
    for ((name, file) in files.toMap()) if (name.endsWith(OLD)) {
        val original = name.removeSuffix(OLD)
        if (original in files) file.delete()
        else if (file.renameTo(original)) files[original] = file
        files -= name
    }
    for ((name, file) in files.toMap()) if (name.endsWith(NEW)) {
        file.delete()
        files -= name
    }
    return files
}

private class AudioTags(val title: String?, val artist: String?, val album: String?, val albumArtist: String?,
    val year: Int?, val duration: Long, val picture: ByteArray?)

private fun readTags(file: File): AudioTags {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(file.absolutePath)
        fun tag(key: Int) = retriever.extractMetadata(key)?.takeIf { it.isNotBlank() }
        return AudioTags(tag(MediaMetadataRetriever.METADATA_KEY_TITLE), tag(MediaMetadataRetriever.METADATA_KEY_ARTIST),
            tag(MediaMetadataRetriever.METADATA_KEY_ALBUM), tag(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
            tag(MediaMetadataRetriever.METADATA_KEY_YEAR)?.take(4)?.toIntOrNull(),
            tag(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L, retriever.embeddedPicture)
    } finally { retriever.release() }
}

private fun isJpeg(bytes: ByteArray) = bytes.size > 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()

private fun documentIdOrNull(uri: Uri): String? =
    runCatching { uri.authority + "/" + DocumentsContract.getDocumentId(uri) }.getOrNull()

/** Exports are named after their title tag, with " (2)" and so on for duplicates. */
internal fun isExportedName(name: String, title: String?): Boolean {
    if (title.isNullOrBlank()) return false
    val stem = name.substringBeforeLast('.')
    val expected = audioFileName(title.take(200), "m4a").substringBeforeLast('.')
    return stem == expected || stem.replace(Regex(" \\(\\d+\\)$"), "") == expected
}
