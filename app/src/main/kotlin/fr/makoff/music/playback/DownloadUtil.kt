/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package fr.makoff.music.playback

import android.content.Context
import android.net.ConnectivityManager
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import androidx.media3.database.DatabaseProvider
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import fr.makoff.music.innertube.YouTube
import fr.makoff.music.innertube.models.SongItem
import fr.makoff.music.innertubex.extraction.ContentHints
import fr.makoff.music.constants.AudioQuality
import fr.makoff.music.downloads.selectedDownloadFormat
import fr.makoff.music.downloads.DownloadAudioFormat
import fr.makoff.music.downloads.DownloadDiagnostics
import fr.makoff.music.downloads.downloadEngine
import fr.makoff.music.db.MusicDatabase
import fr.makoff.music.db.entities.AlbumEntity
import fr.makoff.music.db.entities.FormatEntity
import fr.makoff.music.db.entities.Song
import fr.makoff.music.db.entities.SongEntity
import fr.makoff.music.di.DownloadCache
import fr.makoff.music.di.PlayerCache
import fr.makoff.music.models.MediaMetadata
import fr.makoff.music.models.toMediaMetadata
import fr.makoff.music.utils.InnerTubeXPlayer
import fr.makoff.music.utils.dataStore
import fr.makoff.music.utils.get
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import timber.log.Timber
import java.io.IOException
import java.time.LocalDateTime
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DownloadUtil
@Inject
constructor(
    @ApplicationContext private val context: Context,
    val database: MusicDatabase,
    val databaseProvider: DatabaseProvider,
    @DownloadCache val downloadCache: Cache,
    @PlayerCache val playerCache: Cache,
) {
    private val TAG = "DownloadUtil"
    private val connectivityManager = context.getSystemService<ConnectivityManager>()!!
    private val songUrlCache = StreamUrlCache()
    private val streamHttpClient =
        OkHttpClient.Builder()
            .proxy(YouTube.proxy)
            .proxyAuthenticator { _, response ->
                YouTube.proxyAuth?.let { auth ->
                    response.request.newBuilder()
                        .header("Proxy-Authorization", auth)
                        .build()
                } ?: response.request
            }
            .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var clearingDownloads = false
    private val preparationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloadPreparations = Semaphore(3)

    val downloads = MutableStateFlow<Map<String, Download>>(emptyMap())
    private val unavailableSongs: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Songs asked for since the app started; one that is missing here was asked for before Android killed it. */
    private val requested: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val preparing: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    internal fun wasRequested(songId: String): Boolean = songId in requested

    internal fun isPreparing(songId: String): Boolean = songId in preparing

    internal fun isUnavailable(songId: String): Boolean = songId in unavailableSongs

    private val dataSourceFactory =
        ResolvingDataSource.Factory(
            androidx.media3.datasource.DefaultDataSource.Factory(context, OkHttpDataSource.Factory(streamHttpClient)),
        ) { dataSpec ->
            val mediaId = dataSpec.key ?: error("No media id")
            val formatChoice = DownloadAudioFormat.parse(
                downloadManager.downloadIndex.getDownload(mediaId)?.request?.uri?.getQueryParameter("downloadFormat"))
            dataSpec.withUri(android.net.Uri.fromFile(prepareFormattedAudio(mediaId, formatChoice)))
        }

    val downloadNotificationHelper =
        DownloadNotificationHelper(context, ExoDownloadService.CHANNEL_ID)

    @OptIn(DelicateCoroutinesApi::class)
    val downloadManager: DownloadManager =
        DownloadManager(
            context,
            databaseProvider,
            downloadCache,
            dataSourceFactory,
            Executor(Runnable::run)
        ).apply {
            maxParallelDownloads = 3
            // Each attempt already tries two engines with their own network retries.
            minRetryCount = 2
            addListener(
                object : DownloadManager.Listener {
                    override fun onDownloadChanged(
                        downloadManager: DownloadManager,
                        download: Download,
                        finalException: Exception?,
                    ) {
                        if (download.state == Download.STATE_FAILED && finalException.isExpiredStreamError()) {
                            songUrlCache.invalidate(download.request.id)
                        }

                        downloads.update { map ->
                            map.toMutableMap().apply {
                                set(download.request.id, download)
                            }
                        }

                        scope.launch {
                            when (download.state) {
                                Download.STATE_COMPLETED -> {
                                    java.io.File(context.cacheDir, "authenticated-download/${download.request.id}").deleteRecursively()
                                    removeFromPlayerCache(download.request.id)
                                    database.updateDownloadedInfo(download.request.id, true, LocalDateTime.now())
                                }
                                Download.STATE_FAILED,
                                Download.STATE_STOPPED,
                                Download.STATE_REMOVING -> {
                                    java.io.File(context.cacheDir, "authenticated-download/${download.request.id}").deleteRecursively()
                                    database.updateDownloadedInfo(download.request.id, false, null)
                                }
                                else -> {
                                }
                            }
                            DownloadDiagnostics.recordTransfer(context, download, finalException)
                        }
                    }

                    override fun onDownloadRemoved(
                        downloadManager: DownloadManager,
                        download: Download,
                    ) {
                        val downloadId = download.request.id
                        songUrlCache.invalidate(downloadId)

                        scope.launch {
                            runCatching {
                                database.updateDownloadedInfo(downloadId, false, null)
                            }.onSuccess {
                                downloads.update { map ->
                                    map.toMutableMap().apply {
                                        remove(downloadId)
                                    }
                                }
                                Timber.tag(TAG).d("Successfully removed download $downloadId from in-memory map")
                            }.onFailure { error ->
                                Timber.tag(TAG).e(error, "Failed to update database for removed download $downloadId, keeping in-memory entry")
                            }
                        }
                    }
                }
            )
        }

    init {
        val result = mutableMapOf<String, Download>()
        downloadManager.downloadIndex.getDownloads().use { cursor ->
            while (cursor.moveToNext()) {
                result[cursor.download.request.id] = cursor.download
            }
        }
        downloads.value = result
        scope.launch {
            result.values
                .filter { it.state == Download.STATE_COMPLETED }
                .forEach { removeFromPlayerCache(it.request.id) }
        }
    }

    /**
     * DownloadManager starts paused and only its service resumes it. After Android kills the app in the
     * middle of a download, nothing else would start that service, and the song would stay "in progress".
     */
    fun resumeInterruptedDownloads() {
        if (!needsDownloadResume(downloadManager.downloadsPaused, downloads.value.values.map { it.state })) return
        runCatching { DownloadService.start(context, ExoDownloadService::class.java) }
            .onFailure { Timber.tag(TAG).w(it, "Could not resume interrupted downloads yet") }
    }

    /** Returns only a still-readable completed document. Lost files can be downloaded again. */
    fun externalAudioUri(songId: String): android.net.Uri? {
        val download = downloads.value[songId] ?: return null
        if (download.state != Download.STATE_COMPLETED || download.request.uri.scheme != "content") return null
        val uri = download.request.uri
        val readable = runCatching { context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length != 0L } == true }.getOrDefault(false)
        if (readable) return uri
        (downloadManager.downloadIndex as androidx.media3.exoplayer.offline.WritableDownloadIndex).removeDownload(songId)
        downloads.update { it - songId }
        database.updateDownloadedInfo(songId, false, null)
        return null
    }

    internal fun forgetMissingDownload(download: Download): Boolean {
        val id = download.request.id
        if (downloads.value[id] !== download || downloadManager.downloadIndex.getDownload(id)?.request != download.request) return false
        (downloadManager.downloadIndex as androidx.media3.exoplayer.offline.WritableDownloadIndex).removeDownload(id)
        downloads.update { it - id }
        database.updateDownloadedInfo(id, false, null)
        downloadCache.removeResource(id)
        songUrlCache.invalidate(id)
        return true
    }

    /** Commit the document reference before removing private bytes; never delete the public document. */
    fun registerExternalAudio(media: MediaMetadata, uri: android.net.Uri, size: Long) {
        require(uri.scheme == "content" && size > 0)
        check(context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length != 0L } == true)
        val previous = downloadManager.downloadIndex.getDownload(media.id)
        check(previous == null || previous.isTerminalState) { "An internal download is still active" }
        if (database.getSongByIdBlocking(media.id) == null) database.insert(media)
        val extractor = android.media.MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val audio = (0 until extractor.trackCount).map(extractor::getTrackFormat)
                .first { it.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            val sourceMime = requireNotNull(context.contentResolver.openInputStream(uri)).use {
                fr.makoff.music.downloads.sourceAudioMime(it, audio.getString(android.media.MediaFormat.KEY_MIME)!!)
            }
            database.upsert(FormatEntity(media.id, -1, sourceMime,
                "", 0, if (audio.containsKey(android.media.MediaFormat.KEY_SAMPLE_RATE)) audio.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE) else null,
                size, null, playbackUrl = null))
        } finally { extractor.release() }
        val request = DownloadRequest.Builder(media.id, uri).setCustomCacheKey(media.id).setData(media.title.toByteArray()).build()
        val now = System.currentTimeMillis()
        val progress = androidx.media3.exoplayer.offline.DownloadProgress().apply { bytesDownloaded = size; percentDownloaded = 100f }
        val completed = Download(request, Download.STATE_COMPLETED, now, now, size, 0, 0, progress)
        (downloadManager.downloadIndex as androidx.media3.exoplayer.offline.WritableDownloadIndex).putDownload(completed)
        downloads.update { it + (media.id to completed) }
        database.updateDownloadedInfo(media.id, true, LocalDateTime.now())
        songUrlCache.invalidate(media.id)
        downloadCache.removeResource(media.id)
        removeFromPlayerCache(media.id)
    }

    /** The same document was rewritten with other tags: keep its download date, update only what changed. */
    internal fun updateExternalAudio(songId: String, uri: android.net.Uri, size: Long) {
        val current = downloads.value[songId] ?: return
        if (current.state != Download.STATE_COMPLETED || current.request.uri.scheme != "content") return
        val request = DownloadRequest.Builder(songId, uri).setCustomCacheKey(songId).setData(current.request.data).build()
        val progress = androidx.media3.exoplayer.offline.DownloadProgress().apply { bytesDownloaded = size; percentDownloaded = 100f }
        val updated = Download(request, Download.STATE_COMPLETED, current.startTimeMs, System.currentTimeMillis(), size, 0, 0, progress)
        (downloadManager.downloadIndex as androidx.media3.exoplayer.offline.WritableDownloadIndex).putDownload(updated)
        downloads.update { it + (songId to updated) }
        database.getSongByIdBlocking(songId)?.format?.let { database.upsert(it.copy(contentLength = size)) }
        songUrlCache.invalidate(songId)
    }

    /** Copy a completed local source to temporary staging without accessing YouTube. */
    fun stageExistingAudio(songId: String, directory: java.io.File): java.io.File? {
        val download = downloads.value[songId]?.takeIf { it.state == Download.STATE_COMPLETED }
            ?: downloadManager.downloadIndex.getDownload(songId)?.takeIf { it.state == Download.STATE_COMPLETED } ?: return null
        val uri = externalAudioUri(songId)
        val size = download.contentLength.takeIf { it > 0 }
            ?: androidx.media3.datasource.cache.ContentMetadata.getContentLength(downloadCache.getContentMetadata(songId))
        return stageAudio(songId, directory, downloadCache, size, uri)
    }

    internal fun cachedAudioLength(songId: String): Long {
        val size = androidx.media3.datasource.cache.ContentMetadata.getContentLength(playerCache.getContentMetadata(songId))
            .takeIf { it > 0 } ?: database.getSongByIdBlocking(songId)?.format?.contentLength ?: return 0L
        return if (size > 0 && playerCache.isCached(songId, 0, size)) size else 0L
    }

    internal fun stagePlayerAudio(songId: String, directory: java.io.File): java.io.File? =
        stageAudio(songId, directory, playerCache, cachedAudioLength(songId), null)

    private fun stageAudio(songId: String, directory: java.io.File, cache: Cache, size: Long, uri: android.net.Uri?): java.io.File? {
        if (uri == null && (size <= 0 || !cache.isCached(songId, 0, size))) return null
        directory.mkdirs()
        val staging = java.io.File(directory, "existing.audio")
        try {
            if (uri != null) {
                requireNotNull(context.contentResolver.openInputStream(uri)).use { input -> staging.outputStream().use { input.copyTo(it) } }
            } else {
                val source = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(null).createDataSource()
                val spec = androidx.media3.datasource.DataSpec.Builder().setUri(songId).setKey(songId).setLength(size).build()
                androidx.media3.datasource.DataSourceInputStream(source, spec).use { input -> staging.outputStream().use { input.copyTo(it) } }
            }
            check(staging.length() > 0 && (size <= 0 || staging.length() == size))
            val extractor = android.media.MediaExtractor()
            val extension = try {
                extractor.setDataSource(staging.absolutePath)
                val mime = (0 until extractor.trackCount).map(extractor::getTrackFormat)
                    .mapNotNull { it.getString(android.media.MediaFormat.KEY_MIME) }.first { it.startsWith("audio/") }
                val header = ByteArray(12).also { bytes -> staging.inputStream().use { it.read(bytes) } }
                when {
                    header.take(4) == listOf(0x1a.toByte(), 0x45.toByte(), 0xdf.toByte(), 0xa3.toByte()) -> "webm"
                    header.take(4).toByteArray().toString(Charsets.US_ASCII) == "OggS" -> if (mime == "audio/opus") "opus" else "ogg"
                    header.drop(4).take(4).toByteArray().toString(Charsets.US_ASCII) == "ftyp" -> "m4a"
                    mime == "audio/mpeg" -> "mp3"
                    header.take(4).toByteArray().toString(Charsets.US_ASCII) == "fLaC" || mime == "audio/flac" -> "flac"
                    else -> error("Unsupported cached audio container")
                }
            } finally { extractor.release() }
            return java.io.File(directory, "existing.$extension").also { check(staging.renameTo(it)) }
        } catch (error: Exception) { staging.delete(); throw error }
    }

    private fun prepareFormattedAudio(mediaId: String, format: DownloadAudioFormat): java.io.File {
        require(mediaId.matches(Regex("[A-Za-z0-9_-]{11}")))
        val directory = java.io.File(context.cacheDir, "authenticated-download/$mediaId/${format.name}")
        val marker = java.io.File(directory, "complete.txt")
        val file = runBlocking(Dispatchers.IO) {
            val saved = marker.takeIf { it.exists() }?.readText()?.takeIf { it.matches(Regex("(?:resolved/|converted/|remuxed/|opus-remux/)?audio\\.[a-z0-9]{1,8}")) }
                ?.let { java.io.File(directory, it) }?.takeIf { it.isFile && it.length() > 0 }
            saved ?: try {
                DownloadDiagnostics.beginTransfer(mediaId, format)
                directory.deleteRecursively()
                val song = database.songEntity(mediaId)
                val result = fr.makoff.music.downloads.PlaybackAudioEngine.download(context,
                    mediaId, directory, "internal-$mediaId",
                    context.dataStore.get(fr.makoff.music.constants.InnerTubeCookieKey, ""), format = format,
                    isExplicit = song?.explicit, isUploaded = song?.isUploaded,
                    audioQuality = AudioQuality.HIGH) { }
                marker.writeText(result.relativeTo(directory).invariantSeparatorsPath)
                DownloadDiagnostics.transferDone(mediaId, downloadEngine(result))
                result
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (unavailable: fr.makoff.music.downloads.AudioUnavailableException) {
                unavailableSongs += mediaId
                DownloadDiagnostics.transferFailed(mediaId, unavailable)
                throw unavailable
            } catch (restricted: fr.makoff.music.downloads.AgeRestrictedAudioException) {
                DownloadDiagnostics.transferFailed(mediaId, restricted)
                throw restricted
            } catch (failure: Exception) {
                DownloadDiagnostics.transferFailed(mediaId, failure)
                throw IOException("Requested audio format unavailable; check your YouTube session and retry")
            }
        }
        val extractor = android.media.MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val audio = (0 until extractor.trackCount).map(extractor::getTrackFormat)
                .first { it.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            val sourceMime = file.inputStream().use {
                fr.makoff.music.downloads.sourceAudioMime(it, audio.getString(android.media.MediaFormat.KEY_MIME)!!)
            }
            val durationUs = if (audio.containsKey(android.media.MediaFormat.KEY_DURATION))
                audio.getLong(android.media.MediaFormat.KEY_DURATION) else 0L
            val bitrate = if (sourceMime != "audio/flac" && audio.containsKey(android.media.MediaFormat.KEY_BIT_RATE))
                audio.getInteger(android.media.MediaFormat.KEY_BIT_RATE)
            else if (durationUs > 0) (file.length() * 8_000_000L / durationUs).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            else 0
            val sampleRate = if (audio.containsKey(android.media.MediaFormat.KEY_SAMPLE_RATE)) audio.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE) else null
            DownloadDiagnostics.audioDetails(mediaId, sourceMime, bitrate, sampleRate ?: 0)
            database.upsert(FormatEntity(mediaId, -1, sourceMime,
                "", bitrate, sampleRate,
                file.length(), null, playbackUrl = null))
        } finally { extractor.release() }
        return file
    }

    fun getDownload(songId: String): Flow<Download?> = downloads.map { it[songId] }

    fun download(song: Song) = download(song.toMediaMetadata())

    fun download(song: SongItem) = download(song.toMediaMetadata())

    fun download(mediaMetadata: MediaMetadata, requestedFormat: DownloadAudioFormat? = null) {
        if (clearingDownloads) return
        requested += mediaMetadata.id
        preparing += mediaMetadata.id
        preparationScope.launch {
            downloadPreparations.withPermit {
                if (clearingDownloads) return@withPermit
                // Revalidate document permission/existence before treating an external copy as complete.
                externalAudioUri(mediaMetadata.id)
                if (!shouldPrepareDownload(downloads.value[mediaMetadata.id]?.state)) {
                    resumeInterruptedDownloads()
                    return@withPermit
                }
                unavailableSongs -= mediaMetadata.id

                mediaMetadata.album?.let { album ->
                    if (database.albumEntity(album.id) == null) {
                        database.insert(
                            AlbumEntity(
                                id = album.id,
                                title = album.title,
                                thumbnailUrl = mediaMetadata.thumbnailUrl,
                                songCount = 0,
                                duration = 0,
                            ),
                        )
                    }
                }

                val existing = database.getSongByIdBlocking(mediaMetadata.id)
                if (existing == null) {
                    database.insert(mediaMetadata)
                } else {
                    database.update(
                        existing,
                        mediaMetadata,
                        overwriteTitle = false,
                        overwriteArtists = false,
                    )
                }

                if (!shouldPrepareDownload(downloadManager.downloadIndex.getDownload(mediaMetadata.id)?.state)) {
                    return@withPermit
                }

                // New/retried downloads must not mix bytes from a previous quality or container.
                downloadCache.removeResource(mediaMetadata.id)
                songUrlCache.invalidate(mediaMetadata.id)
                val selectedFormat = requestedFormat ?: context.selectedDownloadFormat()
                val request =
                    DownloadRequest
                        .Builder(mediaMetadata.id, mediaMetadata.id.toUri().buildUpon()
                            .appendQueryParameter("downloadFormat", selectedFormat.name).build())
                        .setCustomCacheKey(mediaMetadata.id)
                        .setData(mediaMetadata.title.toByteArray())
                        .build()
                try {
                    DownloadService.sendAddDownload(
                        context,
                        ExoDownloadService::class.java,
                        request,
                        false,
                    )
                } catch (_: IllegalStateException) {
                    // Android refuses to start the service in the background; the manager also works without it.
                    kotlinx.coroutines.withContext(Dispatchers.Main) {
                        downloadManager.addDownload(request)
                        downloadManager.resumeDownloads()
                    }
                }

                val albumArtwork = database.getSongByIdBlocking(mediaMetadata.id)?.album?.thumbnailUrl
                downloadArtworkUrls(mediaMetadata.thumbnailUrl, albumArtwork).forEach { artworkUrl ->
                    runCatching {
                        context.imageLoader.execute(
                            ImageRequest
                                .Builder(context)
                                .data(artworkUrl)
                                .memoryCachePolicy(CachePolicy.DISABLED)
                                .diskCachePolicy(CachePolicy.ENABLED)
                                .networkCachePolicy(CachePolicy.ENABLED)
                                .build(),
                        )
                    }
                }
            }
        }.invokeOnCompletion { preparing -= mediaMetadata.id }
    }

    fun download(songId: String) {
        preparationScope.launch {
            database.getSongByIdBlocking(songId)?.let { song ->
                download(song)
            }
        }
    }

    /** Clear the native queue/index as well as shared-document references; public deletion is opt-in. */
    suspend fun clearDownloads(deleteExportedFiles: Boolean): Int = withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
        clearingDownloads = true
        try {
            preparationScope.coroutineContext[kotlinx.coroutines.Job]?.children?.toList()?.forEach { it.cancelAndJoin() }
            androidx.work.WorkManager.getInstance(context)
                .cancelAllWorkByTag(fr.makoff.music.downloads.FolderAudioDownloads.TAG).result.get()
            val snapshot = mutableMapOf<String, Download>()
            downloadManager.downloadIndex.getDownloads().use { cursor ->
                while (cursor.moveToNext()) snapshot[cursor.download.request.id] = cursor.download
            }
            snapshot.putAll(downloads.value)
            // Explicit removal must survive restart with auto-download-on-like still enabled.
            val likedIds = database.likedSongsByRowIdAsc().first().map { it.id }.toSet()
            context.dataStore.edit { prefs ->
                prefs[fr.makoff.music.downloads.AutoLikedDownloads.SKIPPED] =
                    prefs[fr.makoff.music.downloads.AutoLikedDownloads.SKIPPED].orEmpty() + likedIds
            }
            var failedFiles = 0
            if (deleteExportedFiles) {
                snapshot.values.map { it.request.uri }.filter { it.scheme == "content" }.distinct().forEach { uri ->
                    val deleted = try {
                        android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri)
                    } catch (_: java.io.FileNotFoundException) { true }
                    catch (_: Exception) { false }
                    if (!deleted) failedFiles++
                }
            }
            DownloadService.sendRemoveAllDownloads(context, ExoDownloadService::class.java, false)
            val deadline = android.os.SystemClock.elapsedRealtime() + 15000
            while (downloadManager.downloadIndex.getDownloads().use { it.moveToNext() }) {
                check(android.os.SystemClock.elapsedRealtime() < deadline) { "Download removal timed out" }
                delay(50)
            }
            // The index is emptied before the last "removing" events reach the main thread:
            // handled after the reset below, they would bring removed songs back in the list.
            while (!withContext(Dispatchers.Main) { downloadManager.isIdle && downloadManager.currentDownloads.isEmpty() } &&
                android.os.SystemClock.elapsedRealtime() < deadline
            ) delay(50)
            val ids = snapshot.keys + downloadCache.keys
            ids.forEach { id ->
                downloadCache.removeResource(id)
                songUrlCache.invalidate(id)
                database.updateDownloadedInfo(id, false, null)
            }
            downloads.value = emptyMap()
            failedFiles
        } finally { clearingDownloads = false }
    }

    fun release() {
        preparationScope.cancel()
        scope.cancel()
    }

    private fun removeFromPlayerCache(songId: String) {
        runCatching { playerCache.removeResource(songId) }
            .onFailure { Timber.tag(TAG).w(it, "Failed to remove downloaded song $songId from player cache") }
    }

    private fun Throwable?.isExpiredStreamError(): Boolean {
        var current = this
        while (current != null) {
            if (current is HttpDataSource.InvalidResponseCodeException &&
                (current.responseCode == 403 || current.responseCode == 410 || current.responseCode == 416)
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }
}

internal fun shouldPrepareDownload(downloadState: Int?): Boolean = downloadState == null ||
    downloadState == Download.STATE_FAILED || downloadState == Download.STATE_STOPPED

internal fun needsDownloadResume(paused: Boolean, states: Collection<Int>): Boolean = paused && states.any {
    it == Download.STATE_QUEUED || it == Download.STATE_DOWNLOADING ||
        it == Download.STATE_RESTARTING || it == Download.STATE_REMOVING
}

internal fun downloadArtworkUrls(
    songArtwork: String?,
    albumArtwork: String?,
): List<String> = listOfNotNull(songArtwork, albumArtwork).filter(String::isNotBlank).distinct()

internal fun downloadContentLength(
    statusCode: Int,
    contentRange: String?,
    contentLength: String?,
): Long? {
    val rangePattern =
        when (statusCode) {
            206 -> PARTIAL_CONTENT_RANGE
            416 -> UNSATISFIED_CONTENT_RANGE
            else -> null
        }
    if (rangePattern != null) {
        return contentRange
            ?.trim()
            ?.let(rangePattern::matchEntire)
            ?.groupValues
            ?.get(1)
            ?.toLongOrNull()
            ?.takeIf { it > 0L }
    }
    return if (statusCode == 200) contentLength?.toLongOrNull()?.takeIf { it > 0L } else null
}

private val PARTIAL_CONTENT_RANGE = Regex("""bytes\s+0-0/(\d+)""", RegexOption.IGNORE_CASE)
private val UNSATISFIED_CONTENT_RANGE = Regex("""bytes\s+\*/(\d+)""", RegexOption.IGNORE_CASE)

internal fun canUseAuthenticatedDownloadFallback(error: Throwable, cookie: String): Boolean {
    val authenticated = cookie.split(';').any { it.trim().substringBefore('=') in setOf("SAPISID", "__Secure-3PAPISID", "__Secure-1PAPISID") && it.substringAfter('=', "").isNotBlank() }
    return authenticated && error is fr.makoff.music.innertubex.extraction.StreamResolveException &&
        error.reason in setOf(fr.makoff.music.innertubex.extraction.StreamResolveException.Reason.AGE_RESTRICTED,
            fr.makoff.music.innertubex.extraction.StreamResolveException.Reason.EXPLICIT_UNSUPPORTED)
}
