/**
 * Metrolist Project (C) 2026
 * OuterTune Project Copyright (C) 2025
 * Licensed under GPL-3.0 | See git history for contributors
 */

package fr.makoff.music.utils

import android.content.Context
import android.widget.Toast
import fr.makoff.music.R
import fr.makoff.music.innertube.YouTube
import fr.makoff.music.innertube.SignedOutException
import fr.makoff.music.innertubex.InnerTubeHttpException
import fr.makoff.music.constants.DataSyncIdKey
import fr.makoff.music.constants.InnerTubeAuthUserKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.net.ConnectException
import java.net.UnknownHostException
import fr.makoff.music.innertube.models.AlbumItem
import fr.makoff.music.innertube.models.ArtistItem
import fr.makoff.music.innertube.models.PlaylistItem
import fr.makoff.music.innertube.models.PodcastItem
import fr.makoff.music.innertube.models.SongItem
import fr.makoff.music.innertube.pages.PlaylistPage
import fr.makoff.music.innertube.utils.completed
import fr.makoff.music.innertube.utils.parseCookieString
import fr.makoff.music.constants.InnerTubeCookieKey
import fr.makoff.music.constants.SYNC_COOLDOWN
import fr.makoff.music.db.MusicDatabase
import fr.makoff.music.db.entities.ArtistEntity
import fr.makoff.music.db.entities.PlaylistEntity
import fr.makoff.music.db.entities.PlaylistSongMap
import fr.makoff.music.db.entities.PodcastEntity
import fr.makoff.music.db.entities.SetVideoIdEntity
import fr.makoff.music.db.entities.SongEntity
import fr.makoff.music.extensions.collectLatest
import fr.makoff.music.extensions.isInternetConnected
import fr.makoff.music.extensions.isSyncEnabled
import fr.makoff.music.models.toMediaMetadata
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** A remote deletion snapshot belongs to exactly one signed-in YouTube session.
 * Never reuse the old unscoped files: an account switch could otherwise
 * interpret the previous account's likes as removals from the current one.
 * The digest is only a filename namespace; no cookie is written to disk here.
 */
internal fun accountScopedSyncSnapshotFileName(
    snapshotName: String,
    authUser: String,
    cookie: String,
    dataSyncId: String = "",
): String? {
    if (cookie.isBlank()) return null
    // One Google session can hold several channels, each with its own library: only
    // dataSyncId tells them apart. It also stays the same after signing in again.
    val identity = dataSyncId.ifBlank { authUser + "\u0000" + cookie }
    val fingerprint = MessageDigest.getInstance("SHA-256")
        .digest(identity.toByteArray(Charsets.UTF_8))
        .take(12)
        .joinToString("") { "%02x".format(it) }
    return "$snapshotName-$fingerprint"
}

/** Apply a remote bookmark only after it matches the user's most recent local intent. */
internal fun remoteBookmarkMatchesIntent(pending: Boolean?, remoteLiked: Boolean): Boolean =
    pending == null || pending == remoteLiked

sealed class SyncOperation {
    data object FullSync : SyncOperation()
    data object LikedSongs : SyncOperation()
    data object LibrarySongs : SyncOperation()
    data object UploadedSongs : SyncOperation()
    data object LikedAlbums : SyncOperation()
    data object UploadedAlbums : SyncOperation()
    data object ArtistsSubscriptions : SyncOperation()
    data object PodcastSubscriptions : SyncOperation()
    data object EpisodesForLater : SyncOperation()
    data object SavedPlaylists : SyncOperation()
    data object AutoSyncPlaylists : SyncOperation()
    data class SinglePlaylist(val browseId: String, val playlistId: String) : SyncOperation()
    data object ClearPodcastData : SyncOperation()
}

/**
 * Local items to drop because they were removed on YouTube: present in the previous complete
 * remote snapshot but absent now. Items never seen remotely (local-only additions) are kept.
 */
internal fun idsRemovedRemotely(
    localIds: Collection<String>,
    previousRemoteIds: Set<String>?,
    remoteIds: Set<String>,
): Set<String> =
    if (previousRemoteIds == null) emptySet() else localIds.filterTo(mutableSetOf()) { it in previousRemoteIds && it !in remoteIds }

internal fun localSongIndexesAbsentFromRemote(
    localSongIds: List<String>,
    remoteSongIds: List<String>,
): List<Int> {
    // Consume occurrences individually because playlists can deliberately contain duplicates.
    val remainingRemote = remoteSongIds.groupingBy { it }.eachCount().toMutableMap()
    return localSongIds.indices.filter { index ->
        val songId = localSongIds[index]
        val remaining = remainingRemote[songId] ?: 0
        if (remaining == 0) {
            true
        } else {
            remainingRemote[songId] = remaining - 1
            false
        }
    }
}

internal fun isGenuineEmptyPlaylist(page: PlaylistPage): Boolean =
    page.songs.isEmpty() && PlaylistPage.songCount(page.playlist.songCountText) == 0

/**
 * Decides which local rows survive a playlist sync. Confirmed rows (non-null
 * setVideoId) claim the exact remote occurrence carrying their setVideoId, so a
 * deleted-and-readded song is never mistaken for its old copy. A confirmed row
 * with no matching remote occurrence was deleted on YouTube and is dropped so the
 * deletion propagates. Only pending rows (null setVideoId) can survive: they match
 * by songId against the leftover remote occurrences, and those without a match are
 * preserved as pending local additions.
 */
internal fun preservedLocalSongs(
    localSongs: List<PlaylistSongMap>,
    remoteIds: List<String>,
    remoteSetVideoIds: List<String?>,
): List<PlaylistSongMap> {
    require(remoteIds.size == remoteSetVideoIds.size)
    val consumedRemote = BooleanArray(remoteIds.size)
    val consumedLocal = BooleanArray(localSongs.size)

    // Confirmed rows claim the exact remote occurrence carrying their setVideoId.
    val remoteBySetVideoId = mutableMapOf<String, ArrayDeque<Int>>()
    remoteIds.indices.forEach { index ->
        remoteSetVideoIds[index]?.let { setVideoId ->
            remoteBySetVideoId.getOrPut(setVideoId) { ArrayDeque() }.add(index)
        }
    }
    localSongs.forEachIndexed { index, row ->
        val claimed = row.setVideoId?.let { remoteBySetVideoId[it]?.removeFirstOrNull() }
        if (claimed != null) {
            consumedLocal[index] = true
            consumedRemote[claimed] = true
        }
    }

    // Only pending rows can survive. They match by songId against the leftover remote occurrences.
    val pending = localSongs.indices.filter {
        !consumedLocal[it] && localSongs[it].setVideoId == null
    }
    val remaining = remoteIds.indices.filterNot { consumedRemote[it] }.map(remoteIds::get)
    return localSongIndexesAbsentFromRemote(pending.map { localSongs[it].songId }, remaining)
        .map { pending[it] }
        .map(localSongs::get)
}

/**
 * Positional backfill of YouTube setVideoIds for playlists whose local and remote
 * song order already matches. Returns copies of the local rows whose stored
 * setVideoId differs from the remote one. Only meaningful when both lists have
 * the same size and order (the sync early-return path).
 */
internal fun setVideoIdBackfills(
    localSongs: List<PlaylistSongMap>,
    remoteSetVideoIds: List<String?>,
): List<PlaylistSongMap> {
    if (localSongs.size != remoteSetVideoIds.size) return emptyList()
    return localSongs.indices.mapNotNull { index ->
        val remoteSetVideoId = remoteSetVideoIds[index]
        val local = localSongs[index]
        if (remoteSetVideoId != null && local.setVideoId != remoteSetVideoId) {
            local.copy(setVideoId = remoteSetVideoId)
        } else {
            null
        }
    }
}

/**
 * Maps freshly confirmed remote additions to the local rows that are still missing
 * their setVideoId. Remote setVideoIds already stored locally are discarded, so what
 * remains are the new occurrences no matter where YouTube placed them. Pending rows
 * of the same song are indistinguishable, so a song is only backfilled when the
 * number of confirmed adds, pending local rows and new remote occurrences all agree.
 * Otherwise the rows stay pending and the next sync resolves them. Matching is
 * newest-first (highest position first).
 */
internal fun setVideoIdUpdatesForAddedSongs(
    addedSongIds: Collection<String>,
    remoteSongs: List<SongItem>,
    localSongs: List<PlaylistSongMap>,
): List<PlaylistSongMap> {
    if (addedSongIds.isEmpty() || remoteSongs.isEmpty() || localSongs.isEmpty()) return emptyList()
    val knownSetVideoIds = localSongs.mapNotNull { it.setVideoId }.toSet()
    val remoteById = remoteSongs.groupBy { it.id }
    val updates = mutableListOf<PlaylistSongMap>()
    for ((songId, confirmedCount) in addedSongIds.groupingBy { it }.eachCount()) {
        val newRemoteSetVideoIds = remoteById[songId].orEmpty()
            .mapNotNull { it.setVideoId }
            .filter { it !in knownSetVideoIds }
        val pendingRows = localSongs
            .filter { it.songId == songId && it.setVideoId == null }
            .sortedByDescending { it.position }
        if (newRemoteSetVideoIds.size != confirmedCount || pendingRows.size != confirmedCount) continue
        newRemoteSetVideoIds.asReversed()
            .zip(pendingRows) { remoteSetVideoId, row -> row.copy(setVideoId = remoteSetVideoId) }
            .let(updates::addAll)
    }
    return updates
}

@Singleton
class SyncUtils @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: MusicDatabase,
) {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable !is CancellationException) {
            Timber.e(throwable, "Sync coroutine exception")
        }
    }

    private val syncJob = SupervisorJob()
    private val syncScope = CoroutineScope(Dispatchers.IO + syncJob + exceptionHandler)

    private val syncChannel = Channel<SyncOperation>(Channel.BUFFERED)
    private val syncExecutionMutex = Mutex()
    private val queuedOperationKeys = ConcurrentHashMap.newKeySet<String>()

    // Each signed-in account has its own successful-sync cooldown; a
    // global epoch would incorrectly skip the first sync after switching
    // YouTube Music accounts.
    private val scopedSyncEpochs = context.getSharedPreferences("ytm_account_sync_epochs", Context.MODE_PRIVATE)
    private val playlistSyncTimes = context.getSharedPreferences("ytm_playlist_sync_times", Context.MODE_PRIVATE)
    private fun currentSyncAccountKey(): String? = accountScopedSyncSnapshotFileName(
        "last_full_sync", YouTube.authUser.toString(), YouTube.cookie.orEmpty(), YouTube.dataSyncId.orEmpty(),
    )
    @Volatile private var fullSyncInProgress = false
    @Volatile private var fullSyncHadFailure = false
    @Volatile private var leavingChannel = false
    private val playlistsBeingModified = ConcurrentHashMap<String, AtomicInteger>()
    private val playlistEditMutex = Mutex()
    /** Finished edits per playlist: a list fetched before an edit must not overwrite its result. */
    private val playlistEdits = ConcurrentHashMap<String, Int>()
    /** Entries YouTube just accepted, which its lists may take a while to show. */
    private val recentlyAdded = ConcurrentHashMap<String, Long>()
    private val outbox = SyncOutbox(
        PreferencesOutboxStorage(context.getSharedPreferences("ytm_sync_outbox", Context.MODE_PRIVATE)),
    )
    private val outboxMutex = Mutex()
    private val remoteListStates = context.getSharedPreferences("ytm_remote_list_states", Context.MODE_PRIVATE)

    private val _sessionExpired = MutableStateFlow(false)

    /** YouTube no longer accepts the saved session: nothing can sync until the user signs in again. */
    val sessionExpired = _sessionExpired.asStateFlow()

    private fun currentAccount(): String? = accountScopedSyncSnapshotFileName(
        "account", YouTube.authUser.toString(), YouTube.cookie.orEmpty(), YouTube.dataSyncId.orEmpty(),
    )

    /** Keeps a choice made in the app until YouTube has it, then sends it right away if possible. */
    private fun recordChange(type: RemoteChange, id: String, value: String) {
        val account = currentAccount() ?: return
        outbox.record(account, type, id, value)
        sendPendingChanges()
    }

    private fun acceptRemoteBookmark(type: RemoteChange, id: String, remoteLiked: Boolean): Boolean {
        val account = currentAccount() ?: return false
        return outbox.acceptsRemote(account, type, id, remoteLiked)
    }

    private fun confirmAbsentBookmarkIntents(type: RemoteChange, remoteIds: Set<String>) {
        val account = currentAccount() ?: return
        outbox.changes(account)
            .filter { it.type == type && it.id !in remoteIds }
            .forEach { outbox.acceptsRemote(account, type, it.id, remoteEnabled = false) }
    }

    private fun protectedChanges(type: RemoteChange): List<PendingChange> =
        currentAccount()?.let(outbox::changes).orEmpty()
            .filter { it.type == type && outbox.isProtected(it) }

    private fun readListState(name: String) =
        RemoteListState.decode(remoteListStates.getString("${currentAccount()}/$name", null))

    private fun writeListState(name: String, state: RemoteListState) {
        val account = currentAccount() ?: return
        remoteListStates.edit().putString("$account/$name", state.encode()).apply()
    }

    private var lastPlaylistEditAtMs = 0L

    companion object {
        private const val MAX_RETRIES = 3
        private const val INITIAL_RETRY_DELAY_MS = 1000L
        private const val DB_OPERATION_DELAY_MS = 50L
        private const val DB_QUERY_BATCH_SIZE = 500
        private const val SESSION_TIMEOUT_MS = 10_000L
        private const val PLAYLIST_EDIT_THROTTLE_MS = 500L
        private const val SNAPSHOT_LIKED_SONGS = "sync_snapshot_liked_songs"
        private const val SNAPSHOT_LIBRARY_SONGS = "sync_snapshot_library_songs"
        private const val SNAPSHOT_LIKED_ALBUMS = "sync_snapshot_liked_albums"
        private const val SNAPSHOT_SAVED_PLAYLISTS = "sync_snapshot_saved_playlists"
        private const val SNAPSHOT_ARTISTS = "sync_snapshot_artists"
        private const val SNAPSHOT_PODCASTS = "sync_snapshot_podcasts"
        private const val SNAPSHOT_EPISODES = "sync_snapshot_episodes"
        private const val MAX_HIDDEN_ENTRIES = 100
        private val SYNC_SNAPSHOTS = listOf(
            SNAPSHOT_LIKED_SONGS, SNAPSHOT_LIBRARY_SONGS,
            SNAPSHOT_LIKED_ALBUMS, SNAPSHOT_SAVED_PLAYLISTS,
            SNAPSHOT_ARTISTS, SNAPSHOT_PODCASTS, SNAPSHOT_EPISODES,
        )
    }

    // Remote IDs seen by the last complete sync, used to tell remote removals from local-only additions.
    private fun scopedSnapshot(name: String): File? {
        require(name in SYNC_SNAPSHOTS)
        val filename = accountScopedSyncSnapshotFileName(
            name, YouTube.authUser.toString(), YouTube.cookie.orEmpty(), YouTube.dataSyncId.orEmpty(),
        ) ?: return null
        return context.filesDir.resolve(filename)
    }

    private fun readSyncSnapshot(name: String): Set<String>? =
        runCatching {
            scopedSnapshot(name)?.takeIf(File::exists)?.readLines()
                ?.filterTo(mutableSetOf()) { it.isNotBlank() }
        }.getOrNull()

    private fun writeSyncSnapshot(name: String, ids: Set<String>) {
        val target = scopedSnapshot(name) ?: return
        runCatching {
            // A crash mid-write must never leave a truncated remote snapshot:
            // that could produce incorrect removals during the next sync.
            val temporary = File.createTempFile("sync-snapshot-", ".tmp", context.filesDir)
            try {
                temporary.writeText(ids.joinToString("\n"))
                Files.move(
                    temporary.toPath(), target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } finally {
                temporary.delete()
            }
        }.onFailure { Timber.w(it, "Failed to write sync snapshot $name") }
    }
    private fun markPlaylistModifying(playlistId: String) {
        playlistsBeingModified.getOrPut(playlistId) { AtomicInteger(0) }.incrementAndGet()
    }

    private fun unmarkPlaylistModifying(playlistId: String) {
        playlistsBeingModified[playlistId]?.let { counter ->
            if (counter.decrementAndGet() <= 0) playlistsBeingModified.remove(playlistId)
            playlistEdits.merge(playlistId, 1, Int::plus)
        }
    }

    private fun isPlaylistBeingModified(playlistId: String): Boolean =
        (playlistsBeingModified[playlistId]?.get() ?: 0) > 0

    private fun findSongIdsWithoutArtists(songIds: Collection<String>): Set<String> =
        songIds
            .chunked(DB_QUERY_BATCH_SIZE)
            .flatMap(database::songIdsWithoutArtists)
            .toSet()

    private suspend fun runQueuedPlaylistEdit(block: suspend () -> Unit) {
        playlistEditMutex.withLock {
            val remainingDelay = PLAYLIST_EDIT_THROTTLE_MS -
                (System.currentTimeMillis() - lastPlaylistEditAtMs)
            if (remainingDelay > 0) delay(remainingDelay)
            try {
                block()
            } finally {
                lastPlaylistEditAtMs = System.currentTimeMillis()
            }
        }
    }

    init {
        startProcessingQueue()
    }

    private fun startProcessingQueue() {
        syncScope.launch {
            for (operation in syncChannel) {
                try {
                    if (operation.isCoveredByFullSync() && "full" in queuedOperationKeys) {
                        Timber.d("Skipping $operation because a full sync is queued or running")
                    } else {
                        syncExecutionMutex.withLock {
                            processOperation(operation)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.e(e, "Error processing sync operation: $operation")
                } finally {
                    queuedOperationKeys.remove(operation.coalescingKey())
                }
            }
        }
    }

    private fun enqueue(operation: SyncOperation) {
        val key = operation.coalescingKey()
        if (!queuedOperationKeys.add(key)) {
            Timber.d("Skipping duplicate sync operation: $operation")
            return
        }
        syncScope.launch {
            try {
                syncChannel.send(operation)
            } catch (e: Exception) {
                queuedOperationKeys.remove(key)
                throw e
            }
        }
    }

    private fun SyncOperation.coalescingKey(): String = when (this) {
        SyncOperation.FullSync -> "full"
        SyncOperation.LikedSongs -> "likedSongs"
        SyncOperation.LibrarySongs -> "librarySongs"
        SyncOperation.UploadedSongs -> "uploadedSongs"
        SyncOperation.LikedAlbums -> "likedAlbums"
        SyncOperation.UploadedAlbums -> "uploadedAlbums"
        SyncOperation.ArtistsSubscriptions -> "artistsSubscriptions"
        SyncOperation.PodcastSubscriptions -> "podcastSubscriptions"
        SyncOperation.EpisodesForLater -> "episodesForLater"
        SyncOperation.SavedPlaylists -> "savedPlaylists"
        SyncOperation.AutoSyncPlaylists -> "autoSyncPlaylists"
        is SyncOperation.SinglePlaylist -> "playlist:$browseId"
        SyncOperation.ClearPodcastData -> "clearPodcastData"
    }

    private fun SyncOperation.isCoveredByFullSync(): Boolean = when (this) {
        SyncOperation.LikedSongs,
        SyncOperation.LibrarySongs,
        SyncOperation.UploadedSongs,
        SyncOperation.LikedAlbums,
        SyncOperation.UploadedAlbums,
        SyncOperation.ArtistsSubscriptions,
        SyncOperation.PodcastSubscriptions,
        SyncOperation.EpisodesForLater,
        SyncOperation.SavedPlaylists,
        -> true
        // Keep explicit playlist syncs queued: re-fetching auto-sync
        // playlists during every full sync duplicates all saved-playlist
        // requests, while skipping them loses explicit user operations.
        SyncOperation.AutoSyncPlaylists,
        is SyncOperation.SinglePlaylist -> false
        else -> false
    }

    private suspend fun processOperation(operation: SyncOperation) {
        when (operation) {
            is SyncOperation.FullSync -> executeFullSync()
            is SyncOperation.LikedSongs -> executeSyncLikedSongs()
            is SyncOperation.LibrarySongs -> executeSyncLibrarySongs()
            is SyncOperation.UploadedSongs -> executeSyncUploadedSongs()
            is SyncOperation.LikedAlbums -> executeSyncLikedAlbums()
            is SyncOperation.UploadedAlbums -> executeSyncUploadedAlbums()
            is SyncOperation.ArtistsSubscriptions -> executeSyncArtistsSubscriptions()
            is SyncOperation.PodcastSubscriptions -> executeSyncPodcastSubscriptions()
            is SyncOperation.EpisodesForLater -> executeSyncEpisodesForLater()
            is SyncOperation.SavedPlaylists -> executeSyncSavedPlaylists()
            is SyncOperation.AutoSyncPlaylists -> executeSyncAutoSyncPlaylists()
            is SyncOperation.SinglePlaylist -> executeSyncPlaylist(operation.browseId, operation.playlistId)
            is SyncOperation.ClearPodcastData -> executeClearPodcastData()
        }
    }

    private suspend fun isLoggedIn(): Boolean {
        return try {
            val cookie = context.dataStore.data
                .map { it[InnerTubeCookieKey] }
                .first()
            cookie?.let { "SAPISID" in parseCookieString(it) } ?: false
        } catch (e: Exception) {
            Timber.e(e, "Error checking login status")
            false
        }
    }

    /**
     * At startup the session is restored in several steps. A request sent in between would reach
     * the main channel of the Google account instead of the one the user chose.
     */
    private suspend fun awaitSession(): Boolean {
        val restored = withTimeoutOrNull(SESSION_TIMEOUT_MS) {
            while (true) {
                val saved = context.dataStore.data.first()
                val restored = !YouTube.cookie.isNullOrBlank() &&
                    YouTube.dataSyncId.orEmpty() == normalizeDataSyncId(saved[DataSyncIdKey]).orEmpty() &&
                    YouTube.authUser == (saved[InnerTubeAuthUserKey] ?: "0")
                if (restored) break
                delay(100)
            }
        } != null
        if (!restored) Timber.w("Not on the channel the user chose, leaving the sync to the next time")
        return restored
    }

    private fun noteSessionState(error: Throwable?) {
        if (error == null) {
            _sessionExpired.value = false
        } else if (error is SignedOutException || (error as? InnerTubeHttpException)?.status?.value == 401) {
            // Otherwise nothing tells the user why their other clients no longer follow.
            if (_sessionExpired.compareAndSet(expect = false, update = true)) {
                syncScope.launch(Dispatchers.Main) {
                    Toast.makeText(context, R.string.sync_session_expired, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /**
     * Only a failure that a new attempt could solve leaves the sync unfinished. A playlist YouTube
     * always refuses would otherwise keep the sync from ever finishing, on every launch.
     */
    private fun noteSyncFailure(error: Throwable) {
        if (fullSyncInProgress && (error is CancellationException || isTemporaryFailure(error))) {
            fullSyncHadFailure = true
        }
    }

    private class ChannelChangedException : IOException("The YouTube channel changed during the request")

    private suspend fun <T> withRetry(
        maxRetries: Int = MAX_RETRIES,
        initialDelay: Long = INITIAL_RETRY_DELAY_MS,
        block: suspend () -> Result<T>
    ): Result<Result<T>> {
        var currentDelay = initialDelay
        repeat(maxRetries) { attempt ->
            try {
                // The answer of one channel must never be compared with the library of another.
                if (leavingChannel || !awaitSession()) throw ChannelChangedException()
                val account = currentAccount()
                val result = block()
                result.getOrThrow()
                if (leavingChannel || currentAccount() != account) throw ChannelChangedException()
                return Result.success(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Attempt ${attempt + 1}/$maxRetries failed")
                noteSessionState(e)
                if (attempt == maxRetries - 1 || e is SignedOutException || e is ChannelChangedException) {
                    noteSyncFailure(e)
                    return Result.failure(e)
                }
                delay(currentDelay)
                currentDelay *= 2
            }
        }
        return Result.failure(Exception("Max retries exceeded"))
    }

    // Public API methods - Queue operations

    fun performFullSync() {
        enqueue(SyncOperation.FullSync)
    }

    suspend fun performFullSyncSuspend() {
        if (!isLoggedIn()) {
            Timber.w("Skipping full sync - user not logged in")
            return
        }
        syncExecutionMutex.withLock { executeFullSync() }
    }

    fun tryAutoSync() {
        syncScope.launch {
            if (!isLoggedIn()) {
                Timber.d("Skipping auto sync - user not logged in")
                return@launch
            }

            if (!context.isSyncEnabled() || !context.isInternetConnected()) {
                return@launch
            }

            if (!awaitSession()) return@launch
            sendPendingChanges()

            val accountKey = currentSyncAccountKey() ?: return@launch
            val lastSync = scopedSyncEpochs.getLong(accountKey, 0L)
            val currentTime = LocalDateTime.now().toEpochSecond(ZoneOffset.UTC)
            if (lastSync > 0 && (currentTime - lastSync) < SYNC_COOLDOWN) {
                return@launch
            }

            // The cooldown begins only after the sync actually finishes,
            // never when a job is merely queued. An offline or failed sync
            // must be retryable on the next app open.
            enqueue(SyncOperation.FullSync)
        }
    }

    /** The app came back to the screen: send what is waiting and fetch what changed elsewhere. */
    fun onAppForeground() = tryAutoSync()

    fun likeSong(s: SongEntity) = recordChange(RemoteChange.SONG_LIKE, s.id, s.liked.toString())

    fun setLibraryMembership(songId: String, inLibrary: Boolean) =
        recordChange(RemoteChange.LIBRARY, songId, inLibrary.toString())

    fun bookmarkAlbum(albumId: String, liked: Boolean) =
        recordChange(RemoteChange.ALBUM, albumId, liked.toString())

    fun bookmarkPlaylist(browseId: String, liked: Boolean) {
        val account = currentAccount() ?: return
        // Saving a playlist again ends its earlier deletion.
        if (liked) {
            outbox.find(account, RemoteChange.PLAYLIST_DELETE, browseId)?.let { outbox.forget(account, it) }
        }
        recordChange(RemoteChange.PLAYLIST, browseId, liked.toString())
    }

    fun subscribeArtist(artistId: String, subscribe: Boolean) =
        recordChange(RemoteChange.ARTIST, artistId, subscribe.toString())

    fun savePodcast(podcastId: String, save: Boolean) =
        recordChange(RemoteChange.PODCAST, podcastId, save.toString())

    fun saveEpisode(episodeId: String, save: Boolean) =
        recordChange(RemoteChange.EPISODE, episodeId, save.toString())

    fun renamePlaylist(browseId: String, name: String) =
        recordChange(RemoteChange.PLAYLIST_NAME, browseId, name)

    /** Deletes the user's own playlist, or takes somebody else's out of the library. */
    fun deletePlaylist(browseId: String) =
        recordChange(RemoteChange.PLAYLIST_DELETE, browseId, "false")

    /** Playlists the user removed here although YouTube may still list them. */
    fun removedPlaylistIds(): Set<String> =
        (protectedChanges(RemoteChange.PLAYLIST_DELETE) + protectedChanges(RemoteChange.PLAYLIST))
            .filterNot { it.enabled }
            .mapTo(mutableSetOf()) { it.id }

    fun syncLikedSongs() {
        enqueue(SyncOperation.LikedSongs)
    }

    fun syncLibrarySongs() {
        enqueue(SyncOperation.LibrarySongs)
    }

    fun syncUploadedSongs() {
        enqueue(SyncOperation.UploadedSongs)
    }

    fun syncLikedAlbums() {
        enqueue(SyncOperation.LikedAlbums)
    }

    fun syncUploadedAlbums() {
        enqueue(SyncOperation.UploadedAlbums)
    }

    fun syncArtistsSubscriptions() {
        enqueue(SyncOperation.ArtistsSubscriptions)
    }

    fun syncSavedPlaylists() {
        enqueue(SyncOperation.SavedPlaylists)
    }

    fun syncAutoSyncPlaylists() {
        enqueue(SyncOperation.AutoSyncPlaylists)
    }

    fun syncPodcastSubscriptions() {
        enqueue(SyncOperation.PodcastSubscriptions)
    }

    fun syncEpisodesForLater() {
        enqueue(SyncOperation.EpisodesForLater)
    }

    fun clearPodcastData() {
        enqueue(SyncOperation.ClearPodcastData)
    }

    // Suspend versions for direct calls

    suspend fun syncLikedSongsSuspend() = syncExecutionMutex.withLock { executeSyncLikedSongs() }
    suspend fun syncUploadedSongsSuspend() = syncExecutionMutex.withLock { executeSyncUploadedSongs() }
    suspend fun syncPodcastSubscriptionsSuspend() = syncExecutionMutex.withLock { executeSyncPodcastSubscriptions() }
    suspend fun syncEpisodesForLaterSuspend() = syncExecutionMutex.withLock { executeSyncEpisodesForLater() }
    suspend fun syncPlaylistSuspend(browseId: String, playlistId: String) =
        syncExecutionMutex.withLock {
            executeSyncPlaylist(browseId, playlistId)
        }

    /**
     * Each channel has its own library. Takes out what the channel being left holds on YouTube,
     * so that it does not mix with the next one. Nothing is removed on YouTube: it all comes back
     * with that channel. What exists only on this device stays.
     */
    suspend fun leaveChannel(authUser: String, cookie: String, dataSyncId: String) {
        leavingChannel = true
        try {
            syncExecutionMutex.withLock {
                withContext(Dispatchers.IO) { takeOutChannelLibrary(authUser, cookie, dataSyncId) }
            }
        } finally {
            leavingChannel = false
        }
    }

    private suspend fun takeOutChannelLibrary(authUser: String, cookie: String, dataSyncId: String) {
        fun scoped(name: String) = accountScopedSyncSnapshotFileName(name, authUser, cookie, dataSyncId)
        val account = scoped("account") ?: return
        val waiting = outbox.changes(account).filter { it.enabled }.groupBy({ it.type }, { it.id })
        fun held(snapshot: String, type: RemoteChange): Set<String> {
            val listed = scoped(snapshot)?.let(context.filesDir::resolve)?.takeIf(File::exists)?.readLines().orEmpty()
            return (listed + waiting[type].orEmpty()).toSet()
        }

        val hiddenLikes = RemoteListState.decode(remoteListStates.getString("$account/$SNAPSHOT_LIKED_SONGS", null)).hidden
        val likes = held(SNAPSHOT_LIKED_SONGS, RemoteChange.SONG_LIKE) + hiddenLikes
        val library = held(SNAPSHOT_LIBRARY_SONGS, RemoteChange.LIBRARY) + held(SNAPSHOT_EPISODES, RemoteChange.EPISODE)
        val albums = held(SNAPSHOT_LIKED_ALBUMS, RemoteChange.ALBUM)
        val artists = held(SNAPSHOT_ARTISTS, RemoteChange.ARTIST)
        val podcasts = held(SNAPSHOT_PODCASTS, RemoteChange.PODCAST)
        val playlists = held(SNAPSHOT_SAVED_PLAYLISTS, RemoteChange.PLAYLIST)

        database.withTransaction {
            for (id in likes + library) {
                val song = songEntity(id) ?: continue
                update(
                    // Liking also put the song in the library here.
                    if (id in likes) song.copy(liked = false, likedDate = null, inLibrary = null) else song.copy(inLibrary = null),
                )
            }
            uploadedSongEntitiesByNameAsc().forEach { update(it.copy(isUploaded = false)) }
            uploadedAlbumEntitiesByNameAsc().forEach { update(it.copy(isUploaded = false)) }
            likedAlbumEntitiesByNameAsc().filter { it.id in albums }.forEach { update(it.localToggleLike()) }
            bookmarkedArtistEntitiesByNameAsc().filter { it.id in artists }.forEach { update(it.localToggleLike()) }
            playlistEntitiesByNameAsc().filter { it.bookmarkedAt != null && it.browseId in playlists }
                .forEach { update(it.localToggleLike()) }
        }
        database.subscribedPodcasts().first().filter { it.id in podcasts }
            .forEach { podcast -> database.withTransaction { update(podcast.copy(bookmarkedAt = null)) } }
        // Coming back within the cooldown must fill the library again at once.
        scopedSyncEpochs.edit().clear().commit()
    }

    suspend fun clearAllLibraryData() = syncExecutionMutex.withLock {
        executeClearAllLibraryData()
    }

    private suspend fun executeClearAllLibraryData() = withContext(Dispatchers.IO) {
        Timber.d("[LOGOUT_CLEAR] Starting complete library data cleanup")
        try {
            SYNC_SNAPSHOTS.forEach { context.filesDir.resolve(it).delete() }
            context.filesDir.listFiles { file -> SYNC_SNAPSHOTS.any { file.name.startsWith("$it-") } }
                ?.forEach { it.delete() }
            outbox.clear()
            remoteListStates.edit().clear().apply()
            // The emptied library must fill again as soon as the user signs in.
            scopedSyncEpochs.edit().clear().apply()
            playlistSyncTimes.edit().clear().apply()

            // Clear podcast data first (subscribed podcasts + saved episodes)
            Timber.d("[LOGOUT_CLEAR] Clearing podcast data")
            executeClearPodcastData()

            // Clear history
            Timber.d("[LOGOUT_CLEAR] Clearing listen history and search history")
            database.clearListenHistory()
            database.clearSearchHistory()

            // Clear all tables using Room's transaction layer to ensure proper
            // InvalidationTracker notifications and avoid direct SQLite access
            // that could bypass Room's connection management.
            database.withTransaction {
                // Get all user tables from the database (auto-detect)
                val allTables = getAllUserTables()
                Timber.d("[LOGOUT_CLEAR] Found ${allTables.size} tables: $allTables")

                // Tables to skip (system tables and tables we handle specially)
                val skipTables = setOf(
                    "android_metadata",
                    "room_master_table",
                    "sqlite_sequence",
                    "search_history",  // Already cleared above
                    "listen_history"   // Already cleared above
                )

                // Tables with foreign key references - delete these first (mapping tables)
                val mappingTables = listOf(
                    "playlist_song_map",
                    "song_album_map",
                    "album_artist_map",
                    "related_song_map"
                )

                // Downloaded songs need their normalized artist rows to remain usable offline.
                val retainedDownloadTables = setOf("song", "artist", "song_artist_map")

                // Delete mapping tables first
                Timber.d("[LOGOUT_CLEAR] Deleting mapping tables")
                for (table in mappingTables) {
                    if (table in allTables) {
                        safeDeleteTable(table)
                    }
                }

                // Delete all other tables except song (handled specially to keep downloads)
                Timber.d("[LOGOUT_CLEAR] Deleting remaining tables")
                for (table in allTables) {
                    if (table in skipTables || table in mappingTables || table in retainedDownloadTables) {
                        continue
                    }
                    safeDeleteTable(table)
                }

                // Finally, delete songs but keep downloaded ones
                if ("song" in allTables) {
                    Timber.d("[LOGOUT_CLEAR] Deleting songs (keeping downloaded)")
                    database.deleteSongsNotDownloaded()
                }
                if ("artist" in allTables) {
                    database.clearArtistBookmarks()
                    database.deleteOrphanArtists()
                }
            }


            Timber.d("[LOGOUT_CLEAR] All library data cleared successfully")
        } catch (e: Exception) {
            Timber.e(e, "[LOGOUT_CLEAR] Error clearing library data")
            throw e
        }
    }

    private fun getAllUserTables(): List<String> {
        val tables = mutableListOf<String>()
        try {
            database.openHelper.writableDatabase.query(
                "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'"
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    tables.add(cursor.getString(0))
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "[LOGOUT_CLEAR] Error getting table list")
        }
        return tables
    }

    private fun safeDeleteTable(tableName: String) {
        try {
            database.raw(androidx.sqlite.db.SimpleSQLiteQuery("DELETE FROM $tableName"))
            Timber.d("[LOGOUT_CLEAR] Cleared table: $tableName")
        } catch (e: Exception) {
            Timber.w("[LOGOUT_CLEAR] Table $tableName error: ${e.message}")
        }
    }

    // Private execution methods

    private suspend fun executeFullSync() = withContext(Dispatchers.IO) {
        if (!isLoggedIn()) {
            Timber.w("Skipping full sync - user not logged in")
            return@withContext
        }


        if (!awaitSession()) return@withContext
        fullSyncInProgress = true
        fullSyncHadFailure = false
        val requestedAccount = currentSyncAccountKey()
        try {
            deliverPendingChanges()

            // Sync in sequence to avoid overwhelming the API and database
            executeSyncLikedSongs()
            delay(DB_OPERATION_DELAY_MS)

            executeSyncLibrarySongs()
            delay(DB_OPERATION_DELAY_MS)

            executeSyncUploadedSongs()
            delay(DB_OPERATION_DELAY_MS)

            executeSyncLikedAlbums()
            delay(DB_OPERATION_DELAY_MS)

            executeSyncUploadedAlbums()
            delay(DB_OPERATION_DELAY_MS)

            executeSyncArtistsSubscriptions()
            delay(DB_OPERATION_DELAY_MS)

            executeSyncPodcastSubscriptions()
            delay(DB_OPERATION_DELAY_MS)

            executeSyncEpisodesForLater()
            delay(DB_OPERATION_DELAY_MS)

            executeSyncSavedPlaylists()
            delay(DB_OPERATION_DELAY_MS)

            if (fullSyncHadFailure || requestedAccount == null || currentSyncAccountKey() != requestedAccount) {
                Timber.w("Full sync incomplete or account changed; keep the previous completion time")
            } else {
                val completedAt = LocalDateTime.now().toEpochSecond(ZoneOffset.UTC)
                check(scopedSyncEpochs.edit().putLong(requestedAccount, completedAt).commit()) {
                    "Could not persist per-account sync status"
                }
                Timber.d("Full sync completed successfully")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Error during full sync")
        } finally {
            fullSyncInProgress = false
        }
    }

    /** Sends the waiting changes without holding up, or waiting for, a library sync. */
    private fun sendPendingChanges() {
        syncScope.launch { deliverPendingChanges() }
    }

    private suspend fun deliverPendingChanges() = withContext(Dispatchers.IO) {
        if (!isLoggedIn()) return@withContext
        if (!awaitSession()) return@withContext
        val account = currentAccount() ?: return@withContext
        outboxMutex.withLock {
            importUnsentLikes(account)
            for (change in outbox.unsent(account)) {
                if (change.type == RemoteChange.PLAYLIST_SONG_ADD) continue
                // The user switched account, or changed their mind while this list was being sent.
                if (currentAccount() != account) return@withLock
                if (outbox.find(account, change.type, change.id)?.recordedAt != change.recordedAt) continue
                try {
                    send(change)
                    outbox.markSent(account, change)
                    _sessionExpired.value = false
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.w(e, "Could not send ${change.type} yet")
                    noteSessionState(e)
                    if (isTemporaryFailure(e)) break
                    if (!outbox.markFailed(account, change, e)) Timber.e(e, "YouTube keeps refusing ${change.type}")
                }
                delay(DB_OPERATION_DELAY_MS)
            }
        }
        outbox.unsent(account)
            .filter { it.type == RemoteChange.PLAYLIST_SONG_ADD }
            .map { it.id.substringBefore('/') }
            .distinct()
            .forEach { browseId ->
                database.playlistByBrowseId(browseId).first()?.let { enqueue(SyncOperation.SinglePlaylist(browseId, it.id)) }
            }
    }

    /**
     * Earlier versions kept likes that may never have reached YouTube. Only additions are taken
     * over: sending an old removal could undo a like made since in another client.
     */
    private fun importUnsentLikes(account: String) {
        val old = context.getSharedPreferences("pending_collection_bookmarks", Context.MODE_PRIVATE)
        if (old.all.isEmpty()) return
        val session = "${YouTube.authUser}:${YouTube.cookie.orEmpty().hashCode()}:"
        for (type in listOf(RemoteChange.SONG_LIKE, RemoteChange.ALBUM, RemoteChange.PLAYLIST)) {
            val prefix = "${type.key}:$session"
            old.all
                .filter { (key, liked) -> key.startsWith(prefix) && liked == true }
                .map { it.key.removePrefix(prefix) }
                .filter { outbox.find(account, type, it) == null }
                .forEach { outbox.record(account, type, it, "true") }
        }
        old.edit().clear().apply()
    }

    private suspend fun send(change: PendingChange) {
        when (change.type) {
            RemoteChange.SONG_LIKE -> YouTube.likeVideo(change.id, change.enabled).getOrThrow()

            RemoteChange.LIBRARY ->
                check(YouTube.toggleSongLibrary(change.id, change.enabled).getOrThrow()) {
                    "YouTube did not change the library"
                }

            RemoteChange.ALBUM -> {
                val playlistId = database.albumEntity(change.id)?.playlistId?.takeIf { it.isNotBlank() }
                    ?: YouTube.album(change.id, withSongs = false).getOrThrow().album.playlistId
                YouTube.likePlaylist(playlistId, change.enabled).getOrThrow()
            }

            RemoteChange.PLAYLIST -> YouTube.likePlaylist(change.id, change.enabled).getOrThrow()

            RemoteChange.ARTIST -> {
                val channelId = database.artistEntity(change.id)?.channelId?.takeIf { it.isNotBlank() }
                    ?: change.id.takeIf { it.startsWith("UC") }
                    ?: YouTube.artist(change.id).getOrThrow().artist.channelId
                check(!channelId.isNullOrBlank()) { "No channel to subscribe to" }
                YouTube.subscribeChannel(channelId, change.enabled).getOrThrow()
                PodcastRefreshTrigger.triggerRefresh()
            }

            RemoteChange.PODCAST -> YouTube.savePodcast(change.id, change.enabled).getOrThrow()

            RemoteChange.EPISODE ->
                if (change.enabled) {
                    YouTube.addEpisodeToSavedEpisodes(change.id).getOrThrow()
                } else {
                    val setVideoId = database.getSetVideoId(change.id)?.setVideoId
                        ?: YouTube.episodesForLater().getOrThrow().find { it.id == change.id }?.setVideoId
                    setVideoId?.let { YouTube.removeEpisodeFromSavedEpisodes(change.id, it).getOrThrow() }
                }

            RemoteChange.PLAYLIST_CREATE -> {
                val playlist = database.playlistBlocking(change.id)?.playlist
                if (playlist != null && playlist.browseId == null) {
                    linkCreatedPlaylist(playlist, YouTube.createPlaylist(playlist.name))
                }
            }

            RemoteChange.PLAYLIST_NAME -> YouTube.renamePlaylist(change.id, change.value).getOrThrow()

            RemoteChange.PLAYLIST_DELETE ->
                YouTube.deletePlaylist(change.id).recoverCatching { error ->
                    if (isTemporaryFailure(error)) throw error
                    // Somebody else's playlist cannot be deleted, only taken out of the library.
                    YouTube.likePlaylist(change.id, false).getOrThrow()
                }.getOrThrow()

            RemoteChange.PLAYLIST_SONG_REMOVE -> removePlaylistSong(change)

            // Added while syncing the playlist, which first checks what YouTube already has.
            RemoteChange.PLAYLIST_SONG_ADD -> Unit
        }
    }

    private suspend fun removePlaylistSong(change: PendingChange) {
        val browseId = change.id.substringBefore('/')
        val songId = change.value.substringBefore('|')
        runQueuedPlaylistEdit {
            val setVideoId = change.value.substringAfter('|').ifBlank {
                YouTube.playlist(browseId).completed().getOrThrow().songs.lastOrNull { it.id == songId }?.setVideoId
            }
            if (setVideoId == null) {
                Timber.w("Song $songId is not in the playlist on YouTube, nothing to remove")
            } else {
                YouTube.removeFromPlaylist(browseId, songId, setVideoId).getOrThrow()
            }
        }
    }

    private suspend fun linkCreatedPlaylist(playlist: PlaylistEntity, browseId: String) {
        val songIds = database.withTransaction {
            update(playlist.copy(browseId = browseId, isAutoSync = true))
            playlistSongMaps(playlist.id, from = 0).filter { it.setVideoId == null }.map { it.songId }
        }
        scheduleAddToPlaylist(browseId, playlist.id, songIds)
    }

    private suspend fun executeSyncLikedSongs() = withContext(Dispatchers.IO) {
        if (!isLoggedIn()) {
            Timber.w("Skipping syncLikedSongs - user not logged in")
            return@withContext
        }


        withRetry {
            YouTube.playlist("LM").completed()
        }.onSuccess { result ->
            result.onSuccess { page ->
                try {
                    val remoteSongs = page.songs
                    val remoteIds = remoteSongs.map { it.id }.toSet()
                    if (page.rowCount == 0 && !isGenuineEmptyPlaylist(page)) {
                        Timber.w("Liked songs came back empty; keeping the local ones")
                        return@onSuccess
                    }
                    val listState = readListState(SNAPSHOT_LIKED_SONGS)
                    val seenRemotely = readSyncSnapshot(SNAPSHOT_LIKED_SONGS)?.plus(listState.hidden)
                    val decision = listState.resolve(
                        absent = idsRemovedRemotely(database.likedSongIds(), seenRemotely, remoteIds),
                        returned = page.rowCount,
                        advertised = PlaylistPage.songCount(page.playlist.songCountText),
                    )
                    val removed = decision.removed.filterTo(mutableSetOf()) { id ->
                        acceptRemoteBookmark(RemoteChange.SONG_LIKE, id, remoteLiked = false)
                    }
                    val songIdsWithoutArtists = findSongIdsWithoutArtists(remoteIds)
                    val now = LocalDateTime.now()
                    storeExplicitBadges(remoteSongs.filter { it.explicit }.map { it.id })

                    database.withTransaction {
                        removed.forEach { id -> songEntity(id)?.let { update(it.copy(liked = false, likedDate = null)) } }
                        remoteSongs.forEachIndexed { index, song ->
                            if (!acceptRemoteBookmark(RemoteChange.SONG_LIKE, song.id, remoteLiked = true)) {
                                return@forEachIndexed
                            }
                            val dbSong = songEntity(song.id)
                            val timestamp = dbSong?.likedDate ?: now.minusSeconds(index.toLong())
                            val isVideoSong = song.isVideoSong
                            if (dbSong == null) {
                                insert(song.toMediaMetadata()) {
                                    it.copy(liked = true, likedDate = timestamp, isVideo = isVideoSong)
                                }
                            } else {
                                if (song.id in songIdsWithoutArtists) {
                                    insert(song.toMediaMetadata())
                                }
                                if (!dbSong.liked || dbSong.likedDate == null || dbSong.isVideo != isVideoSong) {
                                    update(dbSong.copy(liked = true, likedDate = timestamp, isVideo = isVideoSong))
                                }
                            }
                        }
                    }

                    if (decision.next.hidden.isEmpty()) confirmAbsentBookmarkIntents(RemoteChange.SONG_LIKE, remoteIds)
                    writeSyncSnapshot(SNAPSHOT_LIKED_SONGS, remoteIds)
                    writeListState(SNAPSHOT_LIKED_SONGS, decision.next)
                    Timber.d("Synced ${remoteSongs.size} liked songs, removed ${removed.size}")
                } catch (e: Exception) {
                    noteSyncFailure(e)
                    Timber.e(e, "Error processing liked songs")
                }
            }.onFailure { e ->
                Timber.e(e, "Failed to fetch liked songs from YouTube")
            }
        }.onFailure { e ->
            Timber.e(e, "Failed to sync liked songs after retries")
        }
    }

    private suspend fun storeExplicitBadges(songIds: List<String>) {
        if (songIds.isEmpty()) return
        database.withTransaction { songIds.chunked(500).forEach(::markSongsExplicit) }
    }

    private suspend fun executeSyncLibrarySongs() = withContext(Dispatchers.IO) {
        if (!isLoggedIn()) {
            Timber.w("Skipping syncLibrarySongs - user not logged in")
            return@withContext
        }


        withRetry {
            YouTube.library("FEmusic_liked_videos").completed()
        }.onSuccess { result ->
            result.onSuccess { page ->
                try {
                    val remoteSongs = page.items.filterIsInstance<SongItem>().reversed()
                    val remoteIds = remoteSongs.map { it.id }.toSet()
                    val incomplete = remoteIds.isEmpty() || page.isPartial
                    // An empty page is more likely a failed fetch than an emptied library.
                    val removed =
                        if (incomplete) {
                            emptySet()
                        } else {
                            idsRemovedRemotely(database.librarySongEntitiesByNameAsc().map { it.id }, readSyncSnapshot(SNAPSHOT_LIBRARY_SONGS), remoteIds)
                                .filterTo(mutableSetOf()) { acceptRemoteBookmark(RemoteChange.LIBRARY, it, remoteLiked = false) }
                        }
                    val songIdsWithoutArtists = findSongIdsWithoutArtists(remoteIds)
                    val now = LocalDateTime.now()
                    storeExplicitBadges(remoteSongs.filter { it.explicit }.map { it.id })

                    database.withTransaction {
                        removed.forEach { id -> songEntity(id)?.let { update(it.withLibraryMembership(isInLibrary = false)) } }
                        remoteSongs.forEachIndexed { index, song ->
                            if (!acceptRemoteBookmark(RemoteChange.LIBRARY, song.id, remoteLiked = true)) {
                                return@forEachIndexed
                            }
                            val dbSong = songEntity(song.id)
                            val timestamp = now.minusSeconds((remoteSongs.lastIndex - index).toLong())
                            if (dbSong == null) {
                                insert(song.toMediaMetadata()) {
                                    it.withLibraryMembership(isInLibrary = true, addedAt = timestamp)
                                }
                            } else {
                                if (song.id in songIdsWithoutArtists) {
                                    insert(song.toMediaMetadata())
                                }
                                if (dbSong.inLibrary == null) {
                                    update(dbSong.withLibraryMembership(isInLibrary = true, addedAt = timestamp))
                                }
                            }
                        }
                    }

                    if (!incomplete) {
                        confirmAbsentBookmarkIntents(RemoteChange.LIBRARY, remoteIds)
                        writeSyncSnapshot(SNAPSHOT_LIBRARY_SONGS, remoteIds)
                    }
                    Timber.d("Synced ${remoteSongs.size} library songs, removed ${removed.size}")
                } catch (e: Exception) {
                    noteSyncFailure(e)
                    Timber.e(e, "Error processing library songs")
                }
            }.onFailure { e ->
                Timber.e(e, "Failed to fetch library songs from YouTube")
            }
        }.onFailure { e ->
            Timber.e(e, "Failed to sync library songs after retries")
        }
    }

    private suspend fun executeSyncUploadedSongs() = withContext(Dispatchers.IO) {
        if (!isLoggedIn()) {
            Timber.w("Skipping syncUploadedSongs - user not logged in")
            return@withContext
        }


        withRetry {
            // Uploaded songs are in Tab 1 ("Uploads"), not Tab 0 ("Library")
            YouTube.library("FEmusic_library_privately_owned_tracks", tabIndex = 1).completed()
        }.onSuccess { result ->
            result.onSuccess { page ->
                try {
                    val remoteSongs = page.items.filterIsInstance<SongItem>().reversed()
                    val remoteIds = remoteSongs.map { it.id }.toSet()
                    val incomplete = remoteIds.isEmpty() || page.isPartial
                    val localSongs = database.uploadedSongEntitiesByNameAsc()
                    val songIdsWithoutArtists = findSongIdsWithoutArtists(remoteIds)

                    // Remove uploaded flag from songs no longer in remote
                    localSongs.filterNot { incomplete || it.id in remoteIds }.forEach { song ->
                        try {
                            database.update(song.toggleUploaded())
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Timber.e(e, "Failed to update song: ${song.id}")
                        }
                    }

                    // Sync remote songs to local database
                    remoteSongs.forEach { song ->
                        try {
                            val dbSong = database.songEntity(song.id)
                            database.withTransaction {
                                if (dbSong == null) {
                                    insert(song.toMediaMetadata()) { it.toggleUploaded() }
                                } else {
                                    if (song.id in songIdsWithoutArtists) {
                                        insert(song.toMediaMetadata())
                                    }
                                    if (!dbSong.isUploaded) {
                                        update(dbSong.copy(isUploaded = true, uploadEntityId = song.uploadEntityId))
                                    } else if (dbSong.uploadEntityId != song.uploadEntityId && song.uploadEntityId != null) {
                                        // Update uploadEntityId if it differs from remote
                                        update(dbSong.copy(uploadEntityId = song.uploadEntityId))
                                    }
                                }
                            }
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Timber.e(e, "Failed to process song: ${song.id}")
                        }
                    }

                    Timber.d("Synced ${remoteSongs.size} uploaded songs")
                } catch (e: Exception) {
                    noteSyncFailure(e)
                    Timber.e(e, "Error processing uploaded songs")
                }
            }.onFailure { e ->
                Timber.e(e, "Failed to fetch uploaded songs from YouTube")
            }
        }.onFailure { e ->
            Timber.e(e, "Failed to sync uploaded songs after retries")
        }
    }

    private suspend fun executeSyncLikedAlbums() = withContext(Dispatchers.IO) {
        if (!isLoggedIn()) {
            Timber.w("Skipping syncLikedAlbums - user not logged in")
            return@withContext
        }


        withRetry {
            YouTube.library("FEmusic_liked_albums").completed()
        }.onSuccess { result ->
            result.onSuccess { page ->
                try {
                    val remoteAlbums = page.items.filterIsInstance<AlbumItem>().reversed()
                    val remoteIds = remoteAlbums.map { it.id }.toSet()
                    val incomplete = remoteIds.isEmpty() || page.isPartial
                    if (!incomplete) {
                        val localAlbums = database.likedAlbumEntitiesByNameAsc()
                        val removed = idsRemovedRemotely(localAlbums.map { it.id }, readSyncSnapshot(SNAPSHOT_LIKED_ALBUMS), remoteIds)
                        localAlbums.filter {
                            it.id in removed && acceptRemoteBookmark(RemoteChange.ALBUM, it.id, remoteLiked = false)
                        }.forEach { album ->
                            try {
                                database.update(album.localToggleLike())
                                delay(DB_OPERATION_DELAY_MS)
                            } catch (e: Exception) {
                                Timber.e(e, "Failed to update album: ${album.id}")
                            }
                        }
                        writeSyncSnapshot(SNAPSHOT_LIKED_ALBUMS, remoteIds)
                    }
                    if (!page.isPartial) confirmAbsentBookmarkIntents(RemoteChange.ALBUM, remoteIds)

                    remoteAlbums.forEach { album ->
                        try {
                            val dbAlbum = database.albumEntity(album.id)
                            if (dbAlbum == null) {
                                val shouldBookmark = acceptRemoteBookmark(RemoteChange.ALBUM, album.id, remoteLiked = true)
                                YouTube.album(album.browseId).onSuccess { albumPage ->
                                    database.insert(albumPage)
                                    if (shouldBookmark) {
                                        database.albumEntity(album.id)?.let { newDbAlbum ->
                                            if (newDbAlbum.bookmarkedAt == null) {
                                                database.update(newDbAlbum.localToggleLike())
                                            }
                                        }
                                    }
                                }
                            } else if (dbAlbum.bookmarkedAt == null &&
                                acceptRemoteBookmark(RemoteChange.ALBUM, album.id, remoteLiked = true)) {
                                database.update(dbAlbum.localToggleLike())
                            } else if (dbAlbum.bookmarkedAt != null) {
                                acceptRemoteBookmark(RemoteChange.ALBUM, album.id, remoteLiked = true)
                            }
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Timber.e(e, "Failed to process album: ${album.id}")
                        }
                    }

                    Timber.d("Synced ${remoteAlbums.size} liked albums")
                } catch (e: Exception) {
                    noteSyncFailure(e)
                    Timber.e(e, "Error processing liked albums")
                }
            }.onFailure { e ->
                Timber.e(e, "Failed to fetch liked albums from YouTube")
            }
        }.onFailure { e ->
            Timber.e(e, "Failed to sync liked albums after retries")
        }
    }

    private suspend fun executeSyncUploadedAlbums() = withContext(Dispatchers.IO) {
        if (!isLoggedIn()) {
            Timber.w("Skipping syncUploadedAlbums - user not logged in")
            return@withContext
        }


        withRetry {
            YouTube.library("FEmusic_library_privately_owned_releases").completed()
        }.onSuccess { result ->
            result.onSuccess { page ->
                try {
                    val remoteAlbums = page.items.filterIsInstance<AlbumItem>().reversed()
                    val remoteIds = remoteAlbums.map { it.id }.toSet()
                    val incomplete = remoteIds.isEmpty() || page.isPartial
                    val localAlbums = database.uploadedAlbumEntitiesByNameAsc()

                    localAlbums.filterNot { incomplete || it.id in remoteIds }.forEach { album ->
                        try {
                            database.update(album.toggleUploaded())
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Timber.e(e, "Failed to update album: ${album.id}")
                        }
                    }

                    remoteAlbums.forEach { album ->
                        try {
                            val dbAlbum = database.albumEntity(album.id)
                            if (dbAlbum == null) {
                                YouTube.album(album.browseId).onSuccess { albumPage ->
                                    database.insert(albumPage)
                                    database.albumEntity(album.id)?.let { newDbAlbum ->
                                        database.update(newDbAlbum.toggleUploaded())
                                    }
                                }.onFailure { reportException(it) }
                            } else if (!dbAlbum.isUploaded) {
                                database.update(dbAlbum.toggleUploaded())
                            }
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Timber.e(e, "Failed to process album: ${album.id}")
                        }
                    }

                    Timber.d("Synced ${remoteAlbums.size} uploaded albums")
                } catch (e: Exception) {
                    noteSyncFailure(e)
                    Timber.e(e, "Error processing uploaded albums")
                }
            }.onFailure { e ->
                Timber.e(e, "Failed to fetch uploaded albums from YouTube")
            }
        }.onFailure { e ->
            Timber.e(e, "Failed to sync uploaded albums after retries")
        }
    }

    private suspend fun executeSyncArtistsSubscriptions() = withContext(Dispatchers.IO) {
        if (!isLoggedIn()) {
            Timber.w("Skipping syncArtistsSubscriptions - user not logged in")
            return@withContext
        }


        withRetry {
            YouTube.library("FEmusic_library_corpus_artists").completed()
        }.onSuccess { result ->
            result.onSuccess { page ->
                try {
                    val remoteArtists = page.items.filterIsInstance<ArtistItem>()
                    val remoteIds = remoteArtists.map { it.id }.toSet()
                    val incomplete = remoteIds.isEmpty() || page.isPartial
                    val localArtists = database.bookmarkedArtistEntitiesByNameAsc()

                    val removed = if (incomplete) {
                        emptySet()
                    } else {
                        idsRemovedRemotely(localArtists.map { it.id }, readSyncSnapshot(SNAPSHOT_ARTISTS), remoteIds)
                            .filterTo(mutableSetOf()) { acceptRemoteBookmark(RemoteChange.ARTIST, it, remoteLiked = false) }
                    }
                    localArtists.filter { it.id in removed }.forEach { artist ->
                        try {
                            database.update(artist.localToggleLike())
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Timber.e(e, "Failed to update artist: ${artist.id}")
                        }
                    }

                    remoteArtists.forEach { artist ->
                        try {
                            if (!acceptRemoteBookmark(RemoteChange.ARTIST, artist.id, remoteLiked = true)) return@forEach
                            val dbArtist = database.artistEntity(artist.id)
                            val channelId = artist.channelId ?: artist.id.takeIf { it.startsWith("UC") }

                            database.withTransaction {
                                if (dbArtist == null) {
                                    insert(
                                        ArtistEntity(
                                            id = artist.id,
                                            name = ArtistNameAliases.resolve(artist.id, artist.title),
                                            thumbnailUrl = artist.thumbnail,
                                            channelId = channelId,
                                            bookmarkedAt = LocalDateTime.now()
                                        )
                                    )
                                } else {
                                    val existing = dbArtist
                                    val needsChannelIdUpdate = existing.channelId == null && channelId != null
                                    val resolvedName = ArtistNameAliases.resolve(existing.id, artist.title)
                                    if (existing.bookmarkedAt == null || needsChannelIdUpdate ||
                                        existing.name != resolvedName || existing.thumbnailUrl != artist.thumbnail) {
                                        update(
                                            existing.copy(
                                                name = resolvedName,
                                                thumbnailUrl = artist.thumbnail,
                                                channelId = channelId ?: existing.channelId,
                                                bookmarkedAt = existing.bookmarkedAt ?: LocalDateTime.now(),
                                                lastUpdateTime = LocalDateTime.now()
                                            )
                                        )
                                    }
                                }
                            }
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Timber.e(e, "Failed to process artist: ${artist.id}")
                        }
                    }

                    if (!incomplete) {
                        confirmAbsentBookmarkIntents(RemoteChange.ARTIST, remoteIds)
                        writeSyncSnapshot(SNAPSHOT_ARTISTS, remoteIds)
                    }
                    Timber.d("Synced ${remoteArtists.size} artist subscriptions")
                } catch (e: Exception) {
                    noteSyncFailure(e)
                    Timber.e(e, "Error processing artist subscriptions")
                }
            }.onFailure { e ->
                Timber.e(e, "Failed to fetch artist subscriptions from YouTube")
            }
        }.onFailure { e ->
            Timber.e(e, "Failed to sync artist subscriptions after retries")
        }
    }

    private suspend fun executeSyncPodcastSubscriptions() = withContext(Dispatchers.IO) {
        Timber.d("[PODCAST_SYNC] executeSyncPodcastSubscriptions() started")
        if (!isLoggedIn()) {
            Timber.w("[PODCAST_SYNC] Skipping syncPodcastSubscriptions - user not logged in")
            return@withContext
        }
        Timber.d("[PODCAST_SYNC] User is logged in, proceeding with sync")

        val allRemoteIds = mutableSetOf<String>()
        var fetchedSavedShows = false
        var fetchedSubscribedChannels = false

        // Sync saved podcast shows (most common - saved via likePlaylist)
        withRetry {
            Timber.d("[PODCAST_SYNC] Calling YouTube.savedPodcastShows()")
            YouTube.savedPodcastShows()
        }.onSuccess { result ->
            Timber.d("[PODCAST_SYNC] savedPodcastShows succeeded, result isSuccess=${result.isSuccess}")
            result.onSuccess { remotePodcasts ->
                fetchedSavedShows = true
                allRemoteIds.addAll(remotePodcasts.map { it.id })
                try {
                    Timber.d("[PODCAST_SYNC] Fetched ${remotePodcasts.size} saved podcast shows")

                    remotePodcasts.forEachIndexed { index, podcast ->
                        Timber.d("[PODCAST_SYNC] Remote podcast $index: id=${podcast.id}, title=${podcast.title}, author=${podcast.author?.name}")
                    }

                    // Server-first: YouTube Music is the source of truth
                    // Add/update podcasts from remote
                    remotePodcasts.forEach { podcast ->
                        try {
                            val dbPodcast = database.podcast(podcast.id).firstOrNull()
                            Timber.d("[PODCAST_SYNC] Processing remote podcast ${podcast.id}: exists in db=${dbPodcast != null}, isSubscribed=${dbPodcast?.bookmarkedAt != null}")

                            database.withTransaction {
                                if (dbPodcast == null) {
                                    // Only add truly new podcasts from server
                                    Timber.d("[PODCAST_SYNC] Inserting new podcast: ${podcast.id}")
                                    insert(
                                        PodcastEntity(
                                            id = podcast.id,
                                            title = podcast.title,
                                            author = podcast.author?.name,
                                            thumbnailUrl = podcast.thumbnail,
                                            channelId = podcast.channelId ?: podcast.author?.id,
                                            bookmarkedAt = LocalDateTime.now(),
                                        )
                                    )
                                } else if (dbPodcast.bookmarkedAt != null ||
                                    acceptRemoteBookmark(RemoteChange.PODCAST, podcast.id, remoteLiked = true)
                                ) {
                                    // Update metadata for already-saved podcasts, but don't re-bookmark
                                    // ones that user has removed locally (respect local state)
                                    Timber.d("[PODCAST_SYNC] Updating metadata for saved podcast: ${podcast.id}")
                                    update(
                                        dbPodcast.copy(
                                            title = podcast.title,
                                            author = podcast.author?.name,
                                            thumbnailUrl = podcast.thumbnail,
                                            channelId = podcast.channelId ?: podcast.author?.id ?: dbPodcast.channelId,
                                            bookmarkedAt = dbPodcast.bookmarkedAt ?: LocalDateTime.now(),
                                            lastUpdateTime = LocalDateTime.now(),
                                        )
                                    )
                                } else {
                                    // Podcast exists locally but is unbookmarked - user removed it
                                    // Don't re-add; the server removal is likely still pending
                                    Timber.d("[PODCAST_SYNC] Skipping unbookmarked podcast: ${podcast.id}")
                                }
                            }
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Timber.e(e, "[PODCAST_SYNC] Failed to process podcast: ${podcast.id}")
                        }
                    }

                    Timber.d("[PODCAST_SYNC] Synced ${remotePodcasts.size} saved podcast shows successfully")
                } catch (e: Exception) {
                    noteSyncFailure(e)
                    Timber.e(e, "[PODCAST_SYNC] Error processing saved podcast shows")
                }
            }.onFailure { e ->
                Timber.e(e, "[PODCAST_SYNC] Failed to fetch saved podcast shows from YouTube")
            }
        }.onFailure { e ->
            Timber.e(e, "[PODCAST_SYNC] Failed to sync saved podcast shows after retries")
        }

        // Also sync subscribed podcast channels (subscribed via subscribeChannel API)
        withRetry {
            Timber.d("[PODCAST_SYNC] Calling YouTube.libraryPodcastChannels()")
            YouTube.libraryPodcastChannels()
        }.onSuccess { result ->
            Timber.d("[PODCAST_SYNC] libraryPodcastChannels succeeded, result isSuccess=${result.isSuccess}")
            result.onSuccess { page ->
                try {
                    val remotePodcasts = page.items.filterIsInstance<PodcastItem>()
                    fetchedSubscribedChannels = true
                    allRemoteIds.addAll(remotePodcasts.map { it.id })
                    Timber.d("[PODCAST_SYNC] Fetched ${remotePodcasts.size} subscribed podcast channels")

                    // Add/update podcasts from remote channels
                    remotePodcasts.forEach { podcast ->
                        try {
                            val dbPodcast = database.podcast(podcast.id).firstOrNull()
                            Timber.d("[PODCAST_SYNC] Processing subscribed channel ${podcast.id}: exists in db=${dbPodcast != null}")

                            database.withTransaction {
                                if (dbPodcast == null) {
                                    // Only add truly new podcasts from server
                                    Timber.d("[PODCAST_SYNC] Inserting new subscribed channel: ${podcast.id}")
                                    insert(
                                        PodcastEntity(
                                            id = podcast.id,
                                            title = podcast.title,
                                            author = podcast.author?.name,
                                            thumbnailUrl = podcast.thumbnail,
                                            channelId = podcast.channelId ?: podcast.author?.id,
                                            bookmarkedAt = LocalDateTime.now(),
                                        )
                                    )
                                } else if (dbPodcast.bookmarkedAt != null ||
                                    acceptRemoteBookmark(RemoteChange.PODCAST, podcast.id, remoteLiked = true)
                                ) {
                                    // Update metadata for already-saved podcasts
                                    Timber.d("[PODCAST_SYNC] Updating metadata for subscribed channel: ${podcast.id}")
                                    update(
                                        dbPodcast.copy(
                                            title = podcast.title,
                                            author = podcast.author?.name,
                                            thumbnailUrl = podcast.thumbnail,
                                            channelId = podcast.channelId ?: podcast.author?.id ?: dbPodcast.channelId,
                                            bookmarkedAt = dbPodcast.bookmarkedAt ?: LocalDateTime.now(),
                                            lastUpdateTime = LocalDateTime.now(),
                                        )
                                    )
                                } else {
                                    // Podcast exists locally but is unbookmarked - don't re-add
                                    Timber.d("[PODCAST_SYNC] Skipping unbookmarked channel: ${podcast.id}")
                                }
                            }
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Timber.e(e, "[PODCAST_SYNC] Failed to process subscribed channel: ${podcast.id}")
                        }
                    }

                    Timber.d("[PODCAST_SYNC] Synced ${remotePodcasts.size} subscribed podcast channels successfully")
                } catch (e: Exception) {
                    noteSyncFailure(e)
                    Timber.e(e, "[PODCAST_SYNC] Error processing subscribed podcast channels")
                }
            }.onFailure { e ->
                Timber.e(e, "[PODCAST_SYNC] Failed to fetch subscribed podcast channels from YouTube")
            }
        }.onFailure { e ->
            Timber.e(e, "[PODCAST_SYNC] Failed to sync subscribed podcast channels after retries")
        }

        // Cleanup: Remove local podcasts that are no longer subscribed on YouTube Music
        try {
            if (fetchedSavedShows && fetchedSubscribedChannels && allRemoteIds.isNotEmpty()) {
                val localPodcasts = database.subscribedPodcasts().first()
                val removed = idsRemovedRemotely(localPodcasts.map { it.id }, readSyncSnapshot(SNAPSHOT_PODCASTS), allRemoteIds)
                val localOnlyPodcasts = localPodcasts.filter {
                    it.id in removed && acceptRemoteBookmark(RemoteChange.PODCAST, it.id, remoteLiked = false)
                }
                confirmAbsentBookmarkIntents(RemoteChange.PODCAST, allRemoteIds)
                writeSyncSnapshot(SNAPSHOT_PODCASTS, allRemoteIds)
                Timber.d("[PODCAST_SYNC] Cleanup: removing ${localOnlyPodcasts.size} podcasts not on YTM")

                localOnlyPodcasts.forEach { podcast ->
                    try {
                        // Remove subscription (set bookmarkedAt to null)
                        database.withTransaction {
                            update(podcast.copy(bookmarkedAt = null))
                        }
                        Timber.d("[PODCAST_SYNC] Unsubscribed from local podcast: ${podcast.id}")
                    } catch (e: Exception) {
                        Timber.e(e, "[PODCAST_SYNC] Failed to cleanup podcast: ${podcast.id}")
                    }
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "[PODCAST_SYNC] Error during cleanup")
        }
    }

    private suspend fun executeSyncEpisodesForLater() = withContext(Dispatchers.IO) {
        Timber.d("[EPISODES_SYNC] executeSyncEpisodesForLater() started")
        if (!isLoggedIn()) {
            Timber.w("[EPISODES_SYNC] Skipping syncEpisodesForLater - user not logged in")
            return@withContext
        }
        Timber.d("[EPISODES_SYNC] User is logged in, proceeding with sync")


        withRetry {
            Timber.d("[EPISODES_SYNC] Calling YouTube.episodesForLater() (VLSE playlist)")
            YouTube.episodesForLater()
        }.onSuccess { result ->
            result.onSuccess { remoteEpisodes ->
                try {
                    Timber.d("[EPISODES_SYNC] Fetched ${remoteEpisodes.size} episodes from VLSE playlist")
                    val remoteIds = remoteEpisodes.map { it.id }.toSet()

                    // Get local episodes that are saved (for cleanup later)
                    val localSavedEpisodes = database.savedEpisodeEntitiesByCreateDateAsc()
                    Timber.d("[EPISODES_SYNC] Local saved episodes: ${localSavedEpisodes.size}")

                    // Server-first: YouTube Music is the source of truth
                    // Sync remote episodes to local database
                    remoteEpisodes.forEach { episode ->
                        try {
                            if (!acceptRemoteBookmark(RemoteChange.EPISODE, episode.id, remoteLiked = true)) return@forEach
                            val dbSong = database.songEntity(episode.id)
                            Timber.d("[EPISODES_SYNC] Processing remote episode ${episode.id}: exists in db=${dbSong != null}")

                            database.withTransaction {
                                if (dbSong == null) {
                                    Timber.d("[EPISODES_SYNC] Inserting new episode: ${episode.id}")
                                    val mediaMetadata = episode.toMediaMetadata()
                                    insert(mediaMetadata.toSongEntity().copy(
                                        inLibrary = LocalDateTime.now(),
                                        isEpisode = true
                                    ))
                                    // Insert artists
                                    mediaMetadata.artists.forEach { artist ->
                                        artist.id?.let { artistId ->
                                            insert(
                                                ArtistEntity(
                                                    id = artistId,
                                                    name = artist.name,
                                                )
                                            )
                                        }
                                    }
                                } else if (!dbSong.isEpisode || dbSong.inLibrary == null) {
                                    Timber.d("[EPISODES_SYNC] Updating existing song to episode in library: ${episode.id}")
                                    update(
                                        dbSong.copy(
                                            isEpisode = true,
                                            inLibrary = dbSong.inLibrary ?: LocalDateTime.now(),
                                            libraryAddToken = episode.libraryAddToken ?: dbSong.libraryAddToken,
                                            libraryRemoveToken = episode.libraryRemoveToken ?: dbSong.libraryRemoveToken,
                                        )
                                    )
                                } else {
                                    // Update tokens if we got new ones
                                    if (episode.libraryAddToken != null || episode.libraryRemoveToken != null) {
                                        update(
                                            dbSong.copy(
                                                libraryAddToken = episode.libraryAddToken ?: dbSong.libraryAddToken,
                                                libraryRemoveToken = episode.libraryRemoveToken ?: dbSong.libraryRemoveToken,
                                            )
                                        )
                                    }
                                    Timber.d("[EPISODES_SYNC] Episode already in library: ${episode.id}")
                                }
                                // Store setVideoId for removal capability
                                episode.setVideoId?.let { svid ->
                                    Timber.d("[EPISODES_SYNC] Storing setVideoId for ${episode.id}: $svid")
                                    insert(SetVideoIdEntity(videoId = episode.id, setVideoId = svid))
                                }
                            }
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Timber.e(e, "[EPISODES_SYNC] Failed to process episode: ${episode.id}")
                        }
                    }

                    // Cleanup: Remove local episodes that are no longer in Episodes for Later
                    val removed = if (remoteIds.isEmpty()) {
                        emptySet()
                    } else {
                        idsRemovedRemotely(localSavedEpisodes.map { it.id }, readSyncSnapshot(SNAPSHOT_EPISODES), remoteIds)
                    }
                    val localToRemove = localSavedEpisodes.filter {
                        it.id in removed && acceptRemoteBookmark(RemoteChange.EPISODE, it.id, remoteLiked = false)
                    }
                    if (remoteIds.isNotEmpty()) {
                        confirmAbsentBookmarkIntents(RemoteChange.EPISODE, remoteIds)
                        writeSyncSnapshot(SNAPSHOT_EPISODES, remoteIds)
                    }
                    Timber.d("[EPISODES_SYNC] Cleanup: removing ${localToRemove.size} episodes not in VLSE")
                    localToRemove.forEach { song ->
                        try {
                            database.withTransaction {
                                update(song.copy(inLibrary = null))
                            }
                            Timber.d("[EPISODES_SYNC] Removed episode from library: ${song.id}")
                        } catch (e: Exception) {
                            Timber.e(e, "[EPISODES_SYNC] Failed to cleanup episode: ${song.id}")
                        }
                    }

                    Timber.d("[EPISODES_SYNC] Synced ${remoteEpisodes.size} episodes successfully")
                } catch (e: Exception) {
                    noteSyncFailure(e)
                    Timber.e(e, "[EPISODES_SYNC] Error processing episodes")
                }
            }.onFailure { e ->
                Timber.e(e, "[EPISODES_SYNC] Failed to fetch episodes from YouTube")
            }
        }.onFailure { e ->
            Timber.e(e, "[EPISODES_SYNC] Failed to sync episodes after retries")
        }
    }

    private suspend fun executeSyncSavedPlaylists() = withContext(Dispatchers.IO) {
        if (!isLoggedIn()) {
            Timber.w("Skipping syncSavedPlaylists - user not logged in")
            return@withContext
        }


        withRetry {
            YouTube.library("FEmusic_liked_playlists").completed()
        }.onSuccess { result ->
            result.onSuccess { page ->
                try {
                    val remotePlaylists = page.items.filterIsInstance<PlaylistItem>()
                        .filterNot { it.id == "LM" || it.id == "SE" }
                        .reversed()
                        .distinctBy { it.id }
                    val remoteIds = remotePlaylists.map { it.id }.toSet()
                    val incomplete = remoteIds.isEmpty() || page.isPartial

                    executeCleanupDuplicatePlaylists()

                    val localPlaylists = database.playlistEntitiesByNameAsc().toMutableList()
                    // Do not interpret a stale/partial server listing as an
                    // unlike. Only remove a playlist previously confirmed in a
                    // completed remote snapshot, never one just liked locally.
                    val previouslySynced = readSyncSnapshot(SNAPSHOT_SAVED_PLAYLISTS)
                    val removedIds = if (!incomplete) {
                        idsRemovedRemotely(
                            localPlaylists.filter { it.bookmarkedAt != null }.mapNotNull { it.browseId },
                            previouslySynced,
                            remoteIds,
                        )
                    } else emptySet()
                    localPlaylists.filter {
                        it.browseId in removedIds && it.bookmarkedAt != null &&
                            acceptRemoteBookmark(RemoteChange.PLAYLIST, it.browseId!!, remoteLiked = false)
                    }.forEach { playlist ->
                            try {
                                database.update(playlist.localToggleLike())
                                delay(DB_OPERATION_DELAY_MS)
                            } catch (e: Exception) {
                                Timber.e(e, "Failed to update playlist: ${playlist.id}")
                            }
                        }

                    val deletedHere = protectedChanges(RemoteChange.PLAYLIST_DELETE).map { it.id }.toSet()
                    val renamedHere = protectedChanges(RemoteChange.PLAYLIST_NAME).associate { it.id to it.value }

                    // A sync cut short, by closing the app for instance, resumes with the playlists it missed.
                    for (listed in remotePlaylists.sortedBy { playlistSyncTimes.getLong(it.id, 0L) }) {
                        if (listed.id in deletedHere) continue
                        val playlist = renamedHere[listed.id]?.let { listed.copy(title = it) } ?: listed
                        try {
                            var playlistEntity = localPlaylists.find { it.browseId == playlist.id }

                            if (playlistEntity == null) {
                                val shouldBookmark = acceptRemoteBookmark(
                                    RemoteChange.PLAYLIST, playlist.id, remoteLiked = true,
                                )
                                playlistEntity = PlaylistEntity(
                                    name = playlist.title,
                                    browseId = playlist.id,
                                    thumbnailUrl = playlist.thumbnail,
                                    isEditable = playlist.isEditable,
                                    bookmarkedAt = if (shouldBookmark) LocalDateTime.now() else null,
                                    remoteSongCount = PlaylistPage.songCount(playlist.songCountText),
                                    playEndpointParams = playlist.playEndpoint?.params,
                                    shuffleEndpointParams = playlist.shuffleEndpoint?.params,
                                    radioEndpointParams = playlist.radioEndpoint?.params
                                )
                                database.insert(playlistEntity)
                                localPlaylists.add(playlistEntity)
                                Timber.d("syncSavedPlaylists: Created new playlist ${playlist.title} (${playlist.id})")
                            } else {
                                val playlistRowId = playlistEntity.id
                                val shouldBookmark = acceptRemoteBookmark(RemoteChange.PLAYLIST, playlist.id, remoteLiked = true)
                                // The list loaded before the network request is stale
                                // if a user tapped the heart while sync was in flight.
                                // Always refresh the row inside a transaction before
                                // updating metadata or changing its bookmark.
                                database.withTransaction {
                                    val current = database.playlistBlocking(playlistRowId)?.playlist
                                    if (current != null) {
                                        update(current, playlist)
                                        if (current.bookmarkedAt == null && shouldBookmark) {
                                            database.playlistBlocking(current.id)?.playlist?.let { refreshed ->
                                                update(refreshed.localToggleLike())
                                            }
                                        }
                                    }
                                }
                                Timber.d("syncSavedPlaylists: Updated existing playlist ${playlist.title} (${playlist.id})")
                            }

                            if (!isPlaylistBeingModified(playlistEntity.id)) {
                                executeSyncPlaylist(playlist.id, playlistEntity.id)
                                playlistSyncTimes.edit().putLong(playlist.id, System.currentTimeMillis()).apply()
                                delay(DB_OPERATION_DELAY_MS)
                            } else {
                                Timber.d("Skipping playlist ${playlist.title} — remove in progress")
                            }
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Timber.e(e, "Failed to sync playlist ${playlist.title}")
                        }
                    }

                    if (!page.isPartial) confirmAbsentBookmarkIntents(RemoteChange.PLAYLIST, remoteIds)
                    if (!page.isPartial) confirmAbsentBookmarkIntents(RemoteChange.PLAYLIST_DELETE, remoteIds)
                    if (!incomplete) writeSyncSnapshot(SNAPSHOT_SAVED_PLAYLISTS, remoteIds)
                    Timber.d("Synced ${remotePlaylists.size} saved playlists")
                } catch (e: Exception) {
                    noteSyncFailure(e)
                    Timber.e(e, "Error processing saved playlists")
                }
            }.onFailure { e ->
                Timber.e(e, "syncSavedPlaylists: Failed to fetch playlists from YouTube")
            }
        }.onFailure { e ->
            Timber.e(e, "Failed to sync saved playlists after retries")
        }
    }

    private suspend fun executeSyncAutoSyncPlaylists() = withContext(Dispatchers.IO) {
        if (!isLoggedIn()) {
            Timber.w("Skipping syncAutoSyncPlaylists - user not logged in")
            return@withContext
        }

        try {
            val autoSyncPlaylists = database.playlistEntitiesByNameAsc()
                .filter { it.isAutoSync && it.browseId != null }

            Timber.d("syncAutoSyncPlaylists: Found ${autoSyncPlaylists.size} playlists to sync")

            autoSyncPlaylists.forEach { playlist ->
                // Skip playlists with a pending remove operation
                if (isPlaylistBeingModified(playlist.id)) {
                    Timber.d("Skipping playlist ${playlist.name} — remove in progress")
                    return@forEach
                }
                try {
                    executeSyncPlaylist(playlist.browseId!!, playlist.id)
                    delay(DB_OPERATION_DELAY_MS)
                } catch (e: Exception) {
                    Timber.e(e, "Failed to sync playlist ${playlist.name}")
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "Error syncing auto-sync playlists")
        }
    }

    private suspend fun executeSyncPlaylist(browseId: String, playlistId: String) = withContext(Dispatchers.IO) {
        Timber.d("syncPlaylist: Starting sync for browseId=$browseId, playlistId=$playlistId")
        val editsBeforeFetch = playlistEdits[playlistId]

        withRetry {
            YouTube.playlist(browseId).completed()
        }.onSuccess { result ->
            result.onSuccess { page ->
                try {
                    val removedHere = protectedChanges(RemoteChange.PLAYLIST_SONG_REMOVE)
                        .filter { it.id.startsWith("$browseId/") }
                        .mapTo(mutableSetOf()) { it.value.substringAfter('|') }
                    val songs = page.songs.filterNot { it.setVideoId in removedHere }.map(SongItem::toMediaMetadata)
                    Timber.d("syncPlaylist: Fetched ${songs.size} songs from remote")

                    val localSongs = database.playlistSongMaps(playlistId, from = 0)
                    if (isPlaylistBeingModified(playlistId) || playlistEdits[playlistId] != editsBeforeFetch) {
                        Timber.d("syncPlaylist: Edited in the app during the fetch, leaving it to the next sync")
                        return@onSuccess
                    }
                    if (page.rowCount == 0 && !isGenuineEmptyPlaylist(page) && localSongs.any { it.setVideoId != null }) {
                        Timber.w("syncPlaylist: Empty fetch but the playlist had songs, skipping sync")
                        return@onSuccess
                    }

                    storeExplicitBadges(songs.filter { it.explicit }.map { it.id })

                    val remoteIds = songs.map { it.id }
                    val remoteSetVideoIds = songs.map { it.setVideoId }
                    val songIdsWithoutArtists = database.playlistSongIdsWithoutArtists(playlistId).toSet()

                    val absent = localSongs.mapNotNullTo(mutableSetOf()) { it.setVideoId } - remoteSetVideoIds.filterNotNull().toSet()
                    recentlyAdded.values.removeIf { System.currentTimeMillis() - it > SyncOutbox.REMOTE_CATCH_UP_MS }
                    val notListedYet = absent.filterTo(mutableSetOf()) { recentlyAdded.containsKey(it) }
                    val listState = readListState(browseId).resolve(
                        absent = absent - notListedYet,
                        returned = page.rowCount,
                        advertised = PlaylistPage.songCount(page.playlist.songCountText),
                    ).next
                    // Songs YouTube counts without showing them, often because they became unavailable.
                    val (hiddenSongs, comparableSongs) =
                        localSongs.partition { it.setVideoId in listState.hidden || it.setVideoId in notListedYet }
                    val pendingSongs = preservedLocalSongs(comparableSongs, remoteIds, remoteSetVideoIds)
                    val keptSongs = (hiddenSongs + pendingSongs).sortedBy { it.position }

                    if (localSongs.map { it.songId } == remoteIds + keptSongs.map { it.songId }) {
                        val metadataRepairs = songs.filter {
                            it.id in songIdsWithoutArtists && it.artists.isNotEmpty()
                        }
                        // A locally added song keeps a null setVideoId until a full rewrite
                        // persists the remote one. Backfill it here so a later remote deletion
                        // is not mistaken for a pending local addition.
                        val setVideoIdRepairs = setVideoIdBackfills(localSongs.take(songs.size), remoteSetVideoIds)
                        if (metadataRepairs.isNotEmpty() || setVideoIdRepairs.isNotEmpty()) {
                            database.withTransaction {
                                metadataRepairs.forEach(::insert)
                                setVideoIdRepairs.forEach { database.update(it) }
                            }
                        }
                        Timber.d("syncPlaylist: Local and remote are in sync, backfilled ${setVideoIdRepairs.size} setVideoIds")
                    } else {
                        Timber.d("syncPlaylist: Updating local playlist (remote: ${remoteIds.size}, local: ${localSongs.size})")

                        val localIdSet = localSongs.mapTo(mutableSetOf()) { it.songId }
                        val metadataInserts = songs.filter {
                            it.id !in localIdSet || it.id in songIdsWithoutArtists
                        }

                        val written = database.withTransaction {
                            if (playlistSongMaps(playlistId, from = 0) != localSongs) return@withTransaction false
                            database.clearPlaylist(playlistId)
                            metadataInserts.forEach(database::insert)

                            val playlistEntity = database.playlistBlocking(playlistId)
                            if (playlistEntity != null) {
                                database.addSongsToPlaylist(
                                    playlistEntity,
                                    songs.map { it.id to it.setVideoId }
                                )
                            }
                            keptSongs.forEachIndexed { index, song ->
                                database.insert(
                                    song.copy(
                                        id = 0,
                                        position = songs.size + index,
                                    )
                                )
                            }
                            true
                        }
                        if (!written) {
                            Timber.d("syncPlaylist: Changed in the app meanwhile, leaving it to the next sync")
                            return@onSuccess
                        }
                        Timber.d("syncPlaylist: Successfully synced playlist")
                    }
                    writeListState(browseId, listState)

                    // A page may be missing from a list that is this short of songs, and with it
                    // the ones that seem to be waiting.
                    val seenAlmostWhole = (listState.missing ?: 0) < MAX_HIDDEN_ENTRIES
                    if (page.playlist.isEditable && seenAlmostWhole && !isPlaylistBeingModified(playlistId)) {
                        uploadPlaylistSongs(browseId, playlistId, pendingSongs.map { it.songId })
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    noteSyncFailure(e)
                    Timber.e(e, "Error processing playlist sync")
                }
            }.onFailure { e ->
                Timber.e(e, "syncPlaylist: Failed to fetch playlist from YouTube")
            }
        }.onFailure { e ->
            Timber.e(e, "syncPlaylist: Failed after retries")
        }
    }

    private suspend fun executeCleanupDuplicatePlaylists() = withContext(Dispatchers.IO) {
        try {
            val allPlaylists = database.playlistEntitiesByNameAsc()
            val browseIdGroups = allPlaylists
                .filter { it.browseId != null }
                .groupBy { it.browseId }

            for ((browseId, playlists) in browseIdGroups) {
                if (playlists.size > 1) {
                    Timber.w("Found ${playlists.size} duplicate playlists for browseId: $browseId")
                    val toKeep = playlists.maxByOrNull { it.remoteSongCount ?: 0 } ?: playlists.first()

                    playlists.filter { it.id != toKeep.id }.forEach { duplicate ->
                        try {
                            Timber.d("Removing duplicate playlist: ${duplicate.name} (${duplicate.id})")
                            database.clearPlaylist(duplicate.id)
                            database.delete(duplicate)
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Timber.e(e, "Failed to remove duplicate playlist: ${duplicate.id}")
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "Error cleaning up duplicate playlists")
        }
    }

    private suspend fun executeClearPodcastData() = withContext(Dispatchers.IO) {
        Timber.d("[PODCAST_CLEAR] Starting podcast data cleanup")

        try {
            // Read data FIRST, outside any transaction. Room Flows must be collected outside
            // withTransaction to avoid deadlocks (Room's InvalidationTracker may block on
            // the transaction executor when collecting a DAO Flow inside a transaction).
            val subscribedPodcasts = database.subscribedPodcasts().first()
            val allEpisodes = database.podcastEpisodesByCreateDateAsc().first()
            val savedEpisodes = allEpisodes.filter { it.song.inLibrary != null }

            Timber.d("[PODCAST_CLEAR] Clearing ${subscribedPodcasts.size} subscribed podcasts " +
                    "and ${savedEpisodes.size} saved episodes")

            // Now perform the writes in a transaction for atomicity
            database.withTransaction {
                subscribedPodcasts.forEach { podcast ->
                    database.update(podcast.copy(bookmarkedAt = null))
                }
                savedEpisodes.forEach { song ->
                    database.update(song.song.copy(inLibrary = null))
                }
            }

            Timber.d("[PODCAST_CLEAR] Podcast data cleared successfully")
        } catch (e: Exception) {
            Timber.e(e, "[PODCAST_CLEAR] Error during cleanup")
        }
    }

    fun createPlaylist(
        playlist: PlaylistEntity,
        syncWithYouTube: Boolean,
        onCreated: ((String, Boolean) -> Unit)? = null,
    ) {
        syncScope.launch {
            var createLater = false
            val browseId = if (syncWithYouTube) {
                runCatching { YouTube.createPlaylist(playlist.name) }
                    .onFailure {
                        Timber.e(it, "Failed to create playlist ${playlist.name} on YouTube")
                        // Only when the request never left: after a timeout, YouTube may have created it.
                        createLater = !context.isInternetConnected() || it is UnknownHostException || it is ConnectException
                    }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
            } else {
                null
            }
            val createdPlaylist = playlist.copy(
                browseId = browseId,
                isAutoSync = syncWithYouTube && browseId != null,
            )
            // The insert must be done before another request can look the playlist up.
            database.withTransaction { insert(createdPlaylist) }
            if (createLater) {
                currentAccount()?.let { outbox.record(it, RemoteChange.PLAYLIST_CREATE, createdPlaylist.id, "true") }
            }
            withContext(Dispatchers.Main) {
                onCreated?.invoke(createdPlaylist.id, browseId != null)
            }
        }
    }

    /** The songs must already be in the local playlist. */
    fun scheduleAddToPlaylist(
        browseId: String,
        playlistId: String,
        songIds: List<String>,
    ) {
        if (songIds.isEmpty()) return
        markPlaylistModifying(playlistId)
        currentAccount()?.let { account ->
            songIds.forEach { outbox.record(account, RemoteChange.PLAYLIST_SONG_ADD, "$browseId/$it", "true") }
        }
        syncScope.launch {
            try {
                if (isLoggedIn()) {
                    awaitSession()
                    uploadPlaylistSongs(browseId, playlistId, songIds)
                }
            } finally {
                unmarkPlaylistModifying(playlistId)
            }
        }
    }

    /**
     * Adds to the YouTube playlist the songs that only the app has. A row without a setVideoId is
     * what makes a song wait, so a failed or offline addition is taken up by the next sync.
     */
    private suspend fun uploadPlaylistSongs(browseId: String, playlistId: String, songIds: List<String>) {
        val account = currentAccount() ?: return
        val unidentified = mutableListOf<String>()
        for (songId in songIds) {
            if (!YOUTUBE_VIDEO_ID.matches(songId)) continue
            val change = outbox.find(account, RemoteChange.PLAYLIST_SONG_ADD, "$browseId/$songId")
                ?: outbox.record(account, RemoteChange.PLAYLIST_SONG_ADD, "$browseId/$songId", "true")
            // Accepted earlier but not listed since: adding it again would create a duplicate.
            if (change.isSent && songIds.count { it == songId } == 1) continue
            try {
                runQueuedPlaylistEdit {
                    if (waitingRow(playlistId, songId) == null || currentAccount() != account) return@runQueuedPlaylistEdit
                    val setVideoId = YouTube.addToPlaylist(browseId, songId).getOrThrow()
                    if (setVideoId == null) {
                        outbox.markSent(account, change)
                        unidentified += songId
                    } else {
                        recentlyAdded[setVideoId] = System.currentTimeMillis()
                        database.withTransaction {
                            waitingRow(playlistId, songId)?.let { update(it.copy(setVideoId = setVideoId)) }
                        }
                        outbox.forget(account, change)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Failed to add song $songId to playlist $browseId")
                noteSessionState(e)
                if (isTemporaryFailure(e)) break
                if (!outbox.markFailed(account, change, e)) {
                    // Stop asking for a song YouTube does not want in this playlist.
                    outbox.markSent(account, outbox.record(account, change.type, change.id, change.value))
                }
            }
        }
        backfillAddedSetVideoIds(browseId, playlistId, unidentified)
    }

    private fun waitingRow(playlistId: String, songId: String): PlaylistSongMap? =
        database.playlistSongMaps(playlistId, from = 0).firstOrNull { it.songId == songId && it.setVideoId == null }

    private suspend fun backfillAddedSetVideoIds(
        browseId: String,
        playlistId: String,
        confirmedSongIds: List<String>,
    ) {
        if (confirmedSongIds.isEmpty()) return
        // YouTube did not name the new entries, so read the playlist back. A row left with a
        // null setVideoId would otherwise be mistaken for a pending local addition and
        // survive a later remote deletion.
        runCatching {
            YouTube.playlist(browseId).completed().getOrThrow()
        }.onSuccess { page ->
            try {
                val localSongs = database.playlistSongMaps(playlistId, from = 0)
                val updates = setVideoIdUpdatesForAddedSongs(confirmedSongIds, page.songs, localSongs)
                if (updates.isNotEmpty()) {
                    database.withTransaction {
                        updates.forEach { database.update(it) }
                    }
                    Timber.d("backfillAddedSetVideoIds: Stored ${updates.size} setVideoIds for playlist $playlistId")
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Timber.e(e, "backfillAddedSetVideoIds: Failed to store setVideoIds for playlist $playlistId")
            }
        }.onFailure { e ->
            if (e is CancellationException) throw e
            Timber.w("backfillAddedSetVideoIds: Could not fetch playlist $browseId to store setVideoIds: ${e.message}")
        }
    }

    fun removeFromPlaylist(browseId: String, songId: String, setVideoId: String?) {
        val account = currentAccount() ?: return
        // A song still waiting to be added has nothing to remove on YouTube.
        outbox.find(account, RemoteChange.PLAYLIST_SONG_ADD, "$browseId/$songId")?.let { outbox.forget(account, it) }
        recordChange(
            RemoteChange.PLAYLIST_SONG_REMOVE,
            "$browseId/${setVideoId ?: songId}",
            "$songId|${setVideoId.orEmpty()}",
        )
    }
}

private val YOUTUBE_VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

/**
 * YouTube gives "user||" for the main channel and "channel||user" for the others. Requests take
 * the first part: the second would always lead to the main channel.
 */
internal fun normalizeDataSyncId(dataSyncId: String?): String? = dataSyncId?.substringBefore("||")
