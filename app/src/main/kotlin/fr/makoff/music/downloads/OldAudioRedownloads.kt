package fr.makoff.music.downloads

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.media3.exoplayer.offline.Download
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import fr.makoff.music.App
import fr.makoff.music.innertube.YouTube
import fr.makoff.music.innertube.models.SongItem
import fr.makoff.music.models.toMediaMetadata
import fr.makoff.music.recognition.SongListener
import fr.makoff.music.utils.dataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

internal data class OldAudioState(
    val listing: Boolean = false,
    val failed: Boolean = false,
    /** Null until the phone's music has been read. */
    val files: List<OldAudio>? = null,
    val count: OldAudioCount = OldAudioCount(),
    val searching: Boolean = false,
    /** The last search stopped because YouTube Music did not answer. */
    val offline: Boolean = false,
    val searched: Set<String> = emptySet(),
    val matches: List<OldAudioMatch> = emptyList(),
    /** Files whose song the app already has. */
    val known: Set<String> = emptySet(),
    val selected: Set<String> = emptySet(),
    val starting: Boolean = false,
) {
    val alreadyInApp: Int get() = known.size
    val missing: List<OldAudio> by lazy {
        val found = matches.map { it.old.file.uri }.toSet() + known
        files.orEmpty().filter { it.file.uri in searched && it.file.uri !in found }
    }
}

internal data class ReplacementCounts(val running: Int = 0, val ready: Int = 0, val failed: Int = 0)

/**
 * Downloads again, as M4A, songs that came to the phone from elsewhere. An old file is never written to:
 * it only goes to Android's bin, when the user asks for it and the new file is there.
 */
@RequiresApi(30)
internal object OldAudioRedownloads {
    private val PENDING = stringSetPreferencesKey("oldAudioReplacements")
    // Thousands of quick searches would make YouTube block the connection, playback included.
    private const val SEARCHES_AT_ONCE = 3
    private const val SEARCH_PAUSE_MS = 300L
    private const val SAVE_EVERY = 25
    private const val LENGTH_GAP_MS = CLOSE_GAP_MS + 1_000L
    private const val MOST_RESTS = 20
    private val unheard = java.util.concurrent.ConcurrentHashMap<String, OldAudio>()
    private const val SEARCH_WORK = "old-audio-search"
    private val RETRY_DELAYS_MS = listOf(3_000L, 10_000L, 30_000L)

    private val mutableState = MutableStateFlow(OldAudioState())
    val state = mutableState.asStateFlow()
    private var job: Job? = null

    private fun launch(context: Context, block: suspend (Context) -> Unit) {
        if (job?.isActive == true) return
        val app = context.applicationContext as App
        job = app.applicationScope.launch(Dispatchers.IO) { block(app) }
    }

    fun list(context: Context) {
        if (!mutableState.value.searching) launch(context, ::readList)
    }

    private suspend fun readList(app: Context) {
        mutableState.value = OldAudioState(listing = true)
        mutableState.value = try {
            val music = DuplicateAudioFiles.readIndex(app)
            val offered = findOldAudio(music)
            withSavedMatches(app, read(app, offered)).copy(count = countOldAudio(music, offered.size))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            OldAudioState(failed = true)
        }
    }

    private suspend fun read(context: Context, offered: List<AudioCopy>): List<OldAudio> {
        val pending = pending(context)
        val counted = statuses(context, pending)
        // Failed downloads are offered again.
        val waiting = pending.filter { counted[it.songId] != Status.FAILED }
        if (waiting.size != pending.size) save(context) { it - (pending - waiting.toSet()).toSet() }
        val bitrates = bitrates(context)
        return offered
            .filter { copy -> waiting.none { it.isStill(copy) } }
            .map { OldAudio(it, bitrates[it.uri.substringAfterLast('/')] ?: 0) }
    }

    private fun bitrates(context: Context): Map<String, Int> = buildMap {
        context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.BITRATE), null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) put(cursor.getString(0), cursor.getInt(1))
        }
    }

    private suspend fun withSavedMatches(context: Context, files: List<OldAudio>): OldAudioState {
        val saved = OldAudioMatches.load(context)
        val downloads = FolderAudioDownloads.downloadUtil(context).downloads.value
        val matches = files.mapNotNull { saved[OldAudioMatches.key(it.file)]?.toMatch(it) }
            .filter { downloads[it.song.id]?.isExported() != true }
        return OldAudioState(files = files, searched = matches.map { it.old.file.uri }.toSet(), matches = matches,
            selected = matches.filter { it.kind == MatchKind.SURE }.map { it.old.file.uri }.toSet())
    }

    /** The search can last many minutes: as a visible task, it goes on when the screen is off. */
    fun search(context: Context) {
        if (job?.isActive == true || mutableState.value.searching) return
        mutableState.update { it.copy(searching = true, offline = false) }
        WorkManager.getInstance(context).enqueueUniqueWork(SEARCH_WORK, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<OldAudioSearchWorker>().build())
    }

    internal suspend fun runSearch(app: Context) {
        // Android restarted the app to go on with the search.
        if (mutableState.value.files == null) readList(app)
        val files = mutableState.value.files ?: return
        unheard.clear()
        mutableState.update { it.copy(searching = true, offline = false) }
        try {
            val downloads = FolderAudioDownloads.downloadUtil(app)
            val left = files.filter { it.file.uri !in mutableState.value.searched }
            var groups = 0
            for (group in left.chunked(SEARCHES_AT_ONCE)) {
                var answers = answers(app, group)
                for (pause in RETRY_DELAYS_MS) {
                    if (answers.any { it.second.isSuccess }) break
                    delay(pause)
                    answers = answers(app, group)
                }
                val answered = answers.filter { it.second.isSuccess }
                val found = answered.mapNotNull { it.second.getOrNull() }
                val (known, new) = found.partition { downloads.downloads.value[it.song.id]?.isExported() == true }
                mutableState.update { state ->
                    state.copy(
                        searched = state.searched + answered.map { it.first.file.uri },
                        matches = state.matches + new,
                        known = state.known + known.map { it.old.file.uri },
                        selected = state.selected + new.filter { it.kind == MatchKind.SURE }.map { it.old.file.uri },
                        offline = answered.isEmpty(),
                    )
                }
                if (answered.isEmpty()) break
                if (++groups % SAVE_EVERY == 0) OldAudioMatches.save(app, mutableState.value.matches)
                delay(SEARCH_PAUSE_MS)
            }
            if (!mutableState.value.offline) listenAgain(app)
        } finally {
            withContext(NonCancellable) { OldAudioMatches.save(app, mutableState.value.matches) }
            mutableState.update { it.copy(searching = false) }
        }
    }

    /** Shazam refuses too many questions in a row: the files it did not hear get another chance at the end. */
    private suspend fun listenAgain(app: Context) {
        var rests = 0
        while (unheard.isNotEmpty() && rests < MOST_RESTS) {
            if (SongListener.restMs() > 0) {
                rests++
                delay(SongListener.restMs())
            }
            val old = unheard.values.first()
            unheard.remove(old.file.uri)
            val match = find(app, old).getOrNull()?.takeIf { it.heard } ?: continue
            val known = FolderAudioDownloads.downloadUtil(app).downloads.value[match.song.id]?.isExported() == true
            mutableState.update { state ->
                val uri = old.file.uri
                // Downloaded in the meantime, or chosen by the user as it is.
                if (state.files.orEmpty().none { it.file.uri == uri } || uri in state.selected) return@update state
                val others = state.matches.filter { it.old.file.uri != uri }
                if (known) state.copy(matches = others, known = state.known + uri)
                else state.copy(matches = others + match, selected = if (match.kind == MatchKind.SURE) state.selected + uri else state.selected)
            }
        }
    }

    private suspend fun answers(context: Context, group: List<OldAudio>) = coroutineScope { group.map { old -> async { old to find(context, old) } }.awaitAll() }

    fun stop(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(SEARCH_WORK)
        mutableState.update { it.copy(searching = false) }
    }

    private suspend fun find(context: Context, old: OldAudio): Result<OldAudioMatch?> = findOldAudioMatch(old, listen = {
        val heard = SongListener.identify(context, Uri.parse(old.file.uri), old.file.durationMs)
        if (heard == null && SongListener.restMs() > 0) unheard[old.file.uri] = old else unheard.remove(old.file.uri)
        heard?.let { HeardSong(it.title, it.artist) }
    }) { query, video ->
        YouTube.search(query, if (video) YouTube.SearchFilter.FILTER_VIDEO else YouTube.SearchFilter.FILTER_SONG)
            .map { page -> page.items.filterIsInstance<SongItem>() }.onFailure { if (it is CancellationException) throw it }
    }

    fun select(uris: List<String>, selected: Boolean) = mutableState.update {
        it.copy(selected = if (selected) it.selected + uris else it.selected - uris.toSet())
    }

    /** Queues the ticked songs in [tree], in the folder used for songs downloaded one by one. */
    fun download(context: Context, tree: Uri) = launch(context) { app ->
        val chosen = mutableState.value.let { state -> state.matches.filter { it.old.file.uri in state.selected } }
        if (chosen.isEmpty()) return@launch
        mutableState.update { it.copy(starting = true) }
        try {
            fun replacement(match: OldAudioMatch) =
                PendingReplacement(match.song.id, match.old.file.size, match.old.file.modified, match.old.file.uri)
            // Remembered first: a file whose download never starts is simply offered again.
            save(app) { it + chosen.map(::replacement) }
            val refused = mutableSetOf<String>()
            for (song in chosen.map { it.song }.distinctBy { it.id }) try {
                FolderAudioDownloads.enqueue(app, song.toMediaMetadata(), tree, requestedFormat = DownloadAudioFormat.M4A)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                refused += song.id
            }
            if (refused.isNotEmpty()) save(app) { all -> all.filter { it.songId !in refused }.toSet() }
            val queued = chosen.filter { it.song.id !in refused }.map { it.old.file.uri }.toSet()
            mutableState.update { state ->
                state.copy(files = state.files?.filter { it.file.uri !in queued }, searched = state.searched - queued,
                    matches = state.matches.filter { it.old.file.uri !in queued }, selected = state.selected - queued)
            }
        } finally {
            mutableState.update { it.copy(starting = false) }
        }
    }

    /** Finished downloads can be thousands: reading them again at each progress step would slow the phone down. */
    private val ACTIVE_DOWNLOADS = WorkQuery.Builder.fromTags(listOf(FolderAudioDownloads.TAG))
        .addStates(listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED)).build()

    private enum class Status { RUNNING, READY, FAILED }

    private fun Download.isExported() = state == Download.STATE_COMPLETED && request.uri.scheme == "content"

    private fun statuses(context: Context, pending: Collection<PendingReplacement>,
        active: Set<String> = activeSongs(WorkManager.getInstance(context).getWorkInfos(ACTIVE_DOWNLOADS).get())): Map<String, Status> {
        val downloads = FolderAudioDownloads.downloadUtil(context).downloads.value
        return pending.map { it.songId }.distinct().associateWith { id ->
            when {
                id in active -> Status.RUNNING
                downloads[id]?.isExported() == true -> Status.READY
                else -> Status.FAILED
            }
        }
    }

    private fun activeSongs(jobs: List<WorkInfo>) = jobs.filter { !it.state.isFinished }.flatMap { it.tags }
        .filter { it.startsWith(FolderAudioDownloads.SONG_TAG) }.map { it.removePrefix(FolderAudioDownloads.SONG_TAG) }.toSet()

    /** Counts old files, not downloads: two of them can be the same song. */
    fun counts(context: Context): Flow<ReplacementCounts> = combine(
        context.dataStore.data, WorkManager.getInstance(context).getWorkInfosFlow(ACTIVE_DOWNLOADS),
        FolderAudioDownloads.downloadUtil(context).downloads,
    ) { preferences, jobs, _ -> preferences[PENDING].orEmpty() to jobs }
        .conflate()
        .transform { (saved, jobs) ->
            val pending = saved.mapNotNull(PendingReplacement::parse)
            val statuses = statuses(context, pending, activeSongs(jobs))
            val totals = pending.groupingBy { statuses[it.songId] }.eachCount()
            emit(ReplacementCounts(totals[Status.RUNNING] ?: 0, totals[Status.READY] ?: 0, totals[Status.FAILED] ?: 0))
            // A running download reports its progress many times a second.
            delay(500)
        }
        .distinctUntilChanged().flowOn(Dispatchers.IO)

    /** Old files whose new download is readable and as long as they are; the others stay where they are. */
    suspend fun replaced(context: Context, limit: Int = DuplicateAudioFiles.BATCH): List<OldCopy> = withContext(Dispatchers.IO) {
        val pending = pending(context)
        val statuses = statuses(context, pending)
        val index = DuplicateAudioFiles.readIndex(context).associateBy { it.uri }
        val downloads = FolderAudioDownloads.downloadUtil(context)
        val gone = mutableSetOf<PendingReplacement>()
        val found = mutableListOf<OldCopy>()
        for (item in pending) {
            if (found.size == limit) break
            if (statuses[item.songId] != Status.READY) continue
            val old = index[item.uri]?.takeIf(item::isStill)
            val new = downloads.externalAudioUri(item.songId)
            if (old == null || new == null || abs(length(context, new) - old.durationMs) > LENGTH_GAP_MS) {
                gone += item
                continue
            }
            val document = new.toString()
            found += OldCopy(old, old.copy(uri = document, use = CopyUse.PLAYED, document = document, fromApp = true), true)
        }
        if (gone.isNotEmpty()) save(context) { it - gone }
        found
    }

    suspend fun onBinned(context: Context, removed: List<OldCopy>) {
        DuplicateAudioFiles.onBinned(context, removed)
        val uris = removed.map { it.copy.uri }.toSet()
        save(context) { all -> all.filter { it.uri !in uris }.toSet() }
    }

    private fun length(context: Context, uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally { retriever.release() }
    }

    private suspend fun pending(context: Context): Set<PendingReplacement> =
        context.dataStore.data.first()[PENDING].orEmpty().mapNotNull(PendingReplacement::parse).toSet()

    private suspend fun save(context: Context, change: (Set<PendingReplacement>) -> Set<PendingReplacement>) {
        context.dataStore.edit { prefs ->
            prefs[PENDING] = change(prefs[PENDING].orEmpty().mapNotNull(PendingReplacement::parse).toSet()).map { it.encode() }.toSet()
        }
    }
}
