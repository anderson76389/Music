package fr.makoff.music.downloads

import android.content.Context
import android.system.ErrnoException
import android.system.OsConstants
import androidx.annotation.StringRes
import androidx.core.util.AtomicFile
import androidx.media3.exoplayer.offline.Download
import androidx.work.WorkInfo
import androidx.work.WorkManager
import fr.makoff.music.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.File
import java.util.concurrent.ConcurrentHashMap

internal enum class DownloadOutcome { SUCCESS, FAILED, CANCELLED }

internal enum class DownloadStage(@param:StringRes val label: Int) {
    TRANSFER(R.string.download_diag_stage_transfer),
    TAGGING(R.string.download_diag_stage_tagging),
    SAVING(R.string.download_diag_stage_saving),
}

internal enum class DownloadEngine(@param:StringRes val label: Int) {
    PLAYER(R.string.download_diag_engine_player),
    YT_DLP(R.string.download_diag_engine_ytdlp),
    LOCAL_COPY(R.string.download_diag_engine_local),
}

/** Only these fixed causes are kept: raw engine messages may hold signed links or account data. */
internal enum class DownloadFailureCause(@param:StringRes val label: Int, @param:StringRes val advice: Int, val worthRetrying: Boolean = true) {
    REMOVED(R.string.download_diag_cause_removed, R.string.download_diag_advice_removed, worthRetrying = false),
    AGE_RESTRICTED(R.string.download_diag_cause_age, R.string.download_diag_advice_age),
    SIGN_IN(R.string.download_diag_cause_sign_in, R.string.download_diag_advice_sign_in),
    RATE_LIMITED(R.string.download_diag_cause_rate, R.string.download_diag_advice_rate),
    REFUSED(R.string.download_diag_cause_refused, R.string.download_diag_advice_refused),
    FORMAT(R.string.download_diag_cause_format, R.string.download_diag_advice_format),
    NETWORK(R.string.download_diag_cause_network, R.string.download_diag_advice_network),
    SPACE(R.string.download_diag_cause_space, R.string.download_diag_advice_space),
    FOLDER(R.string.download_diag_cause_folder, R.string.download_diag_advice_folder),
    UNKNOWN(R.string.download_diag_cause_unknown, R.string.download_diag_advice_unknown),
}

@Serializable
internal data class DownloadAttempt(
    val songId: String,
    val title: String,
    val outcome: DownloadOutcome,
    val startedAt: Long,
    val finishedAt: Long,
    /** Saved in the user's folder, rather than kept inside the app only. */
    val exported: Boolean,
    val cause: DownloadFailureCause? = null,
    val stage: DownloadStage? = null,
    val engine: DownloadEngine? = null,
    val format: DownloadAudioFormat? = null,
    val bytes: Long = 0,
    val mime: String? = null,
    val bitrate: Int = 0,
    val sampleRate: Int = 0,
    val transferMs: Long = 0,
    val tries: Int = 0,
    val folders: List<String> = emptyList(),
    val track: Int = 0,
)

/** What the transfer learned about a song, kept until the attempt is written to the history. */
internal data class DownloadTrace(
    val startedAt: Long,
    val updatedAt: Long,
    val tries: Int,
    val format: DownloadAudioFormat,
    val ended: Boolean = false,
    val cause: DownloadFailureCause? = null,
    val engine: DownloadEngine? = null,
    val transferMs: Long = 0,
    val mime: String? = null,
    val bitrate: Int = 0,
    val sampleRate: Int = 0,
)

internal object DownloadDiagnostics {
    const val LIMIT = 500
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val lock = Mutex()
    private val traces = ConcurrentHashMap<String, DownloadTrace>()
    private val history = MutableStateFlow<List<DownloadAttempt>?>(null)

    /** Newest first; null until [load] has read the file. */
    val attempts: StateFlow<List<DownloadAttempt>?> = history.asStateFlow()

    fun beginTransfer(songId: String, format: DownloadAudioFormat, now: Long = System.currentTimeMillis()) {
        traces.compute(songId) { _, previous ->
            if (previous == null || previous.ended) DownloadTrace(now, now, 1, format)
            else previous.copy(updatedAt = now, tries = previous.tries + 1, format = format)
        }
    }

    fun transferDone(songId: String, engine: DownloadEngine, now: Long = System.currentTimeMillis()) {
        traces.computeIfPresent(songId) { _, trace ->
            trace.copy(transferMs = now - trace.updatedAt, updatedAt = now, cause = null, engine = engine)
        }
    }

    fun audioDetails(songId: String, mime: String, bitrate: Int, sampleRate: Int) {
        traces.computeIfPresent(songId) { _, trace -> trace.copy(mime = mime, bitrate = bitrate, sampleRate = sampleRate) }
    }

    fun transferFailed(songId: String, error: Throwable, now: Long = System.currentTimeMillis()) {
        traces.computeIfPresent(songId) { _, trace -> trace.copy(updatedAt = now, cause = failureCause(error)) }
    }

    /** Null when the last transfer belongs to an earlier request. */
    fun traceSince(songId: String, requestedAt: Long): DownloadTrace? = traces[songId]?.takeIf { it.updatedAt >= requestedAt }

    /** The app's own download has ended; an export of the same song may still follow. */
    suspend fun recordTransfer(context: Context, download: Download, error: Exception?) {
        val outcome = when (download.state) {
            Download.STATE_COMPLETED -> DownloadOutcome.SUCCESS
            Download.STATE_FAILED -> DownloadOutcome.FAILED
            else -> return
        }
        val songId = download.request.id
        val trace = traces.computeIfPresent(songId) { _, trace -> trace.copy(ended = true) }
        val now = System.currentTimeMillis()
        record(context, DownloadAttempt(
            songId = songId,
            title = String(download.request.data),
            outcome = outcome,
            startedAt = trace?.startedAt ?: download.startTimeMs,
            finishedAt = now,
            exported = false,
            cause = if (outcome == DownloadOutcome.FAILED) trace?.cause ?: error?.let(::failureCause) ?: DownloadFailureCause.UNKNOWN else null,
            stage = if (outcome == DownloadOutcome.FAILED) DownloadStage.TRANSFER else null,
            bytes = if (outcome == DownloadOutcome.SUCCESS) download.audioBytes() else 0,
        ).withTrace(trace))
    }

    suspend fun record(context: Context, attempt: DownloadAttempt) = change(context) { mergeAttempt(it, attempt) }

    suspend fun clear(context: Context) = change(context) { emptyList() }

    suspend fun load(context: Context) = change(context) { it }

    private suspend fun change(context: Context, transform: (List<DownloadAttempt>) -> List<DownloadAttempt>) =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val file = AtomicFile(File(context.filesDir, "download-diagnostics.json"))
                try {
                    val saved = history.value
                    val current = saved ?: read(context, file)
                    val updated = transform(current)
                    if (saved == null || updated != current) write(file, updated)
                    history.value = updated
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    // Diagnostics must never make a download fail.
                    Timber.w(error, "Download history could not be saved")
                }
            }
        }

    private fun read(context: Context, file: AtomicFile): List<DownloadAttempt> {
        if (!file.baseFile.exists()) return importEarlierExports(context)
        return runCatching { json.decodeFromString<List<DownloadAttempt>>(file.readFully().decodeToString()) }
            .getOrElse { emptyList() }
    }

    private fun write(file: AtomicFile, attempts: List<DownloadAttempt>) {
        val output = file.startWrite()
        try {
            output.write(json.encodeToString(attempts).encodeToByteArray())
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    /** The first opening shows the downloads Android still remembers from before this history existed. */
    private fun importEarlierExports(context: Context): List<DownloadAttempt> = runCatching {
        val downloads = FolderAudioDownloads.downloadUtil(context).downloads.value
        WorkManager.getInstance(context).getWorkInfosByTag(FolderAudioDownloads.TAG).get().mapNotNull { work ->
            val songId = work.tag(FolderAudioDownloads.SONG_TAG) ?: return@mapNotNull null
            val createdAt = work.tag("audio-created:")?.toLongOrNull() ?: return@mapNotNull null
            val outcome = when (work.state) {
                WorkInfo.State.SUCCEEDED -> DownloadOutcome.SUCCESS
                WorkInfo.State.FAILED -> DownloadOutcome.FAILED
                WorkInfo.State.CANCELLED -> DownloadOutcome.CANCELLED
                else -> return@mapNotNull null
            }
            DownloadAttempt(songId, work.tag(FolderAudioDownloads.TITLE_TAG).orEmpty(), outcome, createdAt, createdAt,
                exported = true,
                cause = if (outcome != DownloadOutcome.FAILED) null else when (work.outputData.getString("error")) {
                    "storage" -> DownloadFailureCause.FOLDER
                    "unavailable" -> DownloadFailureCause.REMOVED
                    else -> DownloadFailureCause.UNKNOWN
                },
                bytes = if (outcome == DownloadOutcome.SUCCESS) downloads[songId]?.audioBytes() ?: 0 else 0,
                mime = work.outputData.getString("mime"))
        }.sortedByDescending { it.finishedAt }.take(LIMIT)
    }.getOrDefault(emptyList())

    private fun WorkInfo.tag(prefix: String) = tags.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)
}

/** The player's own link is saved under "resolved"; every other file comes from yt-dlp. */
internal fun downloadEngine(file: File): DownloadEngine =
    if (file.parentFile?.name == "resolved") DownloadEngine.PLAYER else DownloadEngine.YT_DLP

internal fun Download.audioBytes(): Long = contentLength.takeIf { it > 0 } ?: bytesDownloaded

internal fun DownloadAttempt.withTrace(trace: DownloadTrace?): DownloadAttempt = if (trace == null) this else copy(
    engine = engine ?: trace.engine,
    format = format ?: trace.format,
    mime = mime ?: trace.mime,
    bitrate = trace.bitrate,
    sampleRate = trace.sampleRate,
    transferMs = trace.transferMs,
    tries = trace.tries,
)

/**
 * One request can end twice: inside the app, then in the user's folder. Both make a single entry, whichever
 * is written first, and the export wins because it says whether the user really got the file.
 */
internal fun mergeAttempt(history: List<DownloadAttempt>, attempt: DownloadAttempt): List<DownloadAttempt> {
    val twin = history.firstOrNull {
        it.songId == attempt.songId && it.exported != attempt.exported &&
            it.startedAt <= attempt.finishedAt && attempt.startedAt <= it.finishedAt
    }
    val kept = if (twin?.exported == true) twin else attempt
    return (listOf(kept) + history.filterNot { it === twin })
        .sortedByDescending { it.finishedAt }.take(DownloadDiagnostics.LIMIT)
}

internal fun failureCause(error: Throwable): DownloadFailureCause {
    val chain = generateSequence(error) { it.cause?.takeIf { cause -> cause !== it } }.take(8).toList()
    if (chain.any { it is AudioUnavailableException }) return DownloadFailureCause.REMOVED
    if (chain.any { it is AgeRestrictedAudioException }) return DownloadFailureCause.AGE_RESTRICTED
    if (chain.any { it is ErrnoException && it.errno == OsConstants.ENOSPC }) return DownloadFailureCause.SPACE
    val text = chain.joinToString(" ") { it.message.orEmpty() }.lowercase()
    fun says(vararg words: String) = words.any { it in text }
    return when {
        says("no space left", "enospc") -> DownloadFailureCause.SPACE
        says("try again later", "rate-limited", "http error 429", "status 429") -> DownloadFailureCause.RATE_LIMITED
        says("confirm your age", "age-restricted", "age restricted", "inappropriate for some users") -> DownloadFailureCause.AGE_RESTRICTED
        says("sign in", "login required", "log in", "use --cookies", "members-only", "premium members") -> DownloadFailureCause.SIGN_IN
        chain.any { it is java.net.UnknownHostException || it is java.net.SocketTimeoutException ||
            it is java.net.ConnectException || it is java.net.NoRouteToHostException } ||
            says("failed to resolve", "name resolution", "timed out", "network is unreachable", "connection reset", "connection refused", "unable to resolve host") ->
            DownloadFailureCause.NETWORK
        says("http error 403", "status 403") -> DownloadFailureCause.REFUSED
        says("requested format is not available", "original opus stream unavailable", "audio unavailable", "did not contain valid opus") ->
            DownloadFailureCause.FORMAT
        else -> DownloadFailureCause.UNKNOWN
    }
}

internal data class DownloadStats(
    val succeeded: Int,
    val failed: Int,
    val cancelled: Int,
    /** Cancelling is a choice, so it does not count against the rate; null without any result. */
    val successPercent: Int?,
    val averageBytes: Long,
    val averageTransferMs: Long,
    val causes: List<Pair<DownloadFailureCause, Int>>,
    /** Songs whose latest attempt failed and could still work. */
    val retryable: List<DownloadAttempt>,
)

internal fun downloadStats(attempts: List<DownloadAttempt>): DownloadStats {
    val byOutcome = attempts.groupBy { it.outcome }
    val succeeded = byOutcome[DownloadOutcome.SUCCESS].orEmpty()
    val failed = byOutcome[DownloadOutcome.FAILED].orEmpty()
    fun average(values: List<Long>) = if (values.isEmpty()) 0L else values.sum() / values.size
    return DownloadStats(
        succeeded = succeeded.size,
        failed = failed.size,
        cancelled = byOutcome[DownloadOutcome.CANCELLED].orEmpty().size,
        successPercent = (succeeded.size + failed.size).takeIf { it > 0 }?.let { succeeded.size * 100 / it },
        averageBytes = average(succeeded.map { it.bytes }.filter { it > 0 }),
        averageTransferMs = average(succeeded.map { it.transferMs }.filter { it > 0 }),
        causes = failed.groupingBy { it.cause ?: DownloadFailureCause.UNKNOWN }.eachCount().toList().sortedByDescending { it.second },
        retryable = attempts.sortedByDescending { it.finishedAt }.distinctBy { it.songId }
            .filter { it.outcome == DownloadOutcome.FAILED && it.cause?.worthRetrying != false },
    )
}
