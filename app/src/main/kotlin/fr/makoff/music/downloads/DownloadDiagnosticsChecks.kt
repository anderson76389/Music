package fr.makoff.music.downloads

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.StatFs
import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.core.content.getSystemService
import androidx.documentfile.provider.DocumentFile
import androidx.media3.exoplayer.offline.Download
import fr.makoff.music.BuildConfig
import fr.makoff.music.R
import fr.makoff.music.constants.FolderAudioTreeKey
import fr.makoff.music.constants.InnerTubeCookieKey
import fr.makoff.music.innertube.YouTube
import fr.makoff.music.models.toMediaMetadata
import fr.makoff.music.utils.dataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

internal enum class CheckLevel { OK, WARNING, ERROR }

internal data class DownloadCheck(@param:StringRes val label: Int, val level: CheckLevel, val detail: String)

private const val LOW_SPACE = 500L * 1024 * 1024

/** Reads what the phone already knows. The [full] run also tries the network, the folder, the engine and every file. */
internal suspend fun runDownloadChecks(context: Context, full: Boolean): List<DownloadCheck> = withContext(Dispatchers.IO) {
    val preferences = context.dataStore.data.first()
    fun check(label: Int, level: CheckLevel, detail: Int, vararg args: Any) = DownloadCheck(label, level, context.getString(detail, *args))
    buildList {
        val network = context.getSystemService<ConnectivityManager>()?.let { it.getNetworkCapabilities(it.activeNetwork) }
        add(when {
            network?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true ->
                check(R.string.download_diag_check_network, CheckLevel.ERROR, R.string.download_diag_network_none)
            network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                check(R.string.download_diag_check_network, CheckLevel.OK, R.string.download_diag_network_wifi)
            network.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                check(R.string.download_diag_check_network, CheckLevel.OK, R.string.download_diag_network_mobile)
            else -> check(R.string.download_diag_check_network, CheckLevel.OK, R.string.download_diag_network_other)
        })
        if (full) add(
            if (youtubeAnswers()) check(R.string.download_diag_check_youtube, CheckLevel.OK, R.string.download_diag_youtube_ok)
            else check(R.string.download_diag_check_youtube, CheckLevel.ERROR, R.string.download_diag_youtube_error))

        val tree = preferences[FolderAudioTreeKey].orEmpty()
        val folder = tree.takeIf { it.isNotBlank() }?.let { runCatching { DocumentFile.fromTreeUri(context, Uri.parse(it)) }.getOrNull() }
        add(when {
            tree.isBlank() -> check(R.string.download_diag_check_folder, CheckLevel.WARNING, R.string.download_diag_folder_none)
            runCatching { folder?.canWrite() }.getOrNull() != true || (full && !canCreateFile(folder!!)) ->
                check(R.string.download_diag_check_folder, CheckLevel.ERROR, R.string.download_diag_folder_error)
            else -> check(R.string.download_diag_check_folder, CheckLevel.OK, R.string.download_diag_folder_ok, folder?.name.orEmpty())
        })

        val free = StatFs(context.filesDir.path).availableBytes
        add(check(R.string.download_diag_check_space, if (free < LOW_SPACE) CheckLevel.WARNING else CheckLevel.OK,
            R.string.download_diag_space_free, Formatter.formatShortFileSize(context, free)))

        val signedIn = "SAPISID=" in preferences[InnerTubeCookieKey].orEmpty()
        YouTubeCookiesFile.load(context)
        val cookies = YouTubeCookiesFile.status.value
        add(check(R.string.download_diag_check_account, if (signedIn || cookies != null) CheckLevel.OK else CheckLevel.WARNING,
            if (signedIn) R.string.download_diag_account_ok else R.string.download_diag_account_none))
        add(when {
            cookies == null -> check(R.string.download_diag_check_cookies, CheckLevel.OK, R.string.download_diag_cookies_none)
            cookies.rejected -> check(R.string.download_diag_check_cookies, CheckLevel.WARNING, R.string.youtube_cookies_rejected)
            else -> check(R.string.download_diag_check_cookies, CheckLevel.OK, R.string.download_diag_cookies_used)
        })

        val engineWorks = !full || try {
            YtDlpAudioEngine.initialize(context)
            true
        } catch (_: Exception) { false } catch (_: LinkageError) { false }
        add(check(R.string.download_diag_check_engine, if (engineWorks) CheckLevel.OK else CheckLevel.ERROR,
            if (engineWorks) R.string.download_diag_engine_version else R.string.download_diag_engine_error, YtDlpAudioEngine.VERSION))

        if (full) {
            val files = FolderAudioDownloads.downloadUtil(context).downloads.value.values
                .filter { it.state == Download.STATE_COMPLETED && it.request.uri.scheme == "content" }
            val missing = files.count { documentIsMissing(context, it.request.uri) }
            add(check(R.string.download_diag_check_files, if (missing == 0) CheckLevel.OK else CheckLevel.WARNING,
                if (missing == 0) R.string.download_diag_files_ok else R.string.download_diag_files_missing,
                if (missing == 0) files.size else missing))
        }
    }
}

private fun youtubeAnswers(): Boolean = runCatching {
    OkHttpClient.Builder().proxy(YouTube.proxy).callTimeout(10, TimeUnit.SECONDS).build()
        .newCall(Request.Builder().url("https://www.youtube.com/generate_204").build()).execute().use { it.isSuccessful }
}.getOrDefault(false)

private fun canCreateFile(folder: DocumentFile): Boolean = runCatching {
    val probe = folder.createFile("application/octet-stream", "diagnostic-${System.currentTimeMillis()}.tmp")
    probe != null && probe.delete()
}.getOrDefault(false)

/** A file present now, whatever the history remembers. */
internal data class StoredAudio(val songId: String, val title: String, val bytes: Long, val format: String, val exported: Boolean)

internal fun storedAudio(downloads: Collection<Download>): List<StoredAudio> = downloads
    .filter { it.state == Download.STATE_COMPLETED }
    .map { download ->
        val uri = download.request.uri
        val exported = uri.scheme == "content"
        val format = if (exported) uri.lastPathSegment.orEmpty().substringAfterLast('.', "").takeIf { it.length in 1..4 }
            else uri.getQueryParameter("downloadFormat")
        StoredAudio(download.request.id, String(download.request.data), download.audioBytes().coerceAtLeast(0),
            format?.uppercase() ?: "?", exported)
    }

internal fun shortDuration(ms: Long): String = when {
    ms < 60_000 -> "%.1f s".format(ms / 1000.0)
    else -> "%d min %02d s".format(ms / 60_000, ms / 1000 % 60)
}

/** Plain text to share. It names songs and settings only: no link, account, folder address or cookie. */
internal fun downloadReport(context: Context, stats: DownloadStats, stored: List<StoredAudio>,
    checks: List<DownloadCheck>, attempts: List<DownloadAttempt>): String = buildString {
    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
    val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
    appendLine(context.getString(R.string.download_diag_report_title))
    appendLine("${BuildConfig.VERSION_NAME} · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE}")
    appendLine(date.format(Date()))
    appendLine()
    appendLine("${context.getString(R.string.download_diag_succeeded)} : ${stats.succeeded}")
    appendLine("${context.getString(R.string.download_diag_failed)} : ${stats.failed}")
    appendLine("${context.getString(R.string.download_diag_cancelled)} : ${stats.cancelled}")
    appendLine("${context.getString(R.string.download_diag_stored)} : ${stored.size} · ${size(stored.sumOf { it.bytes })}")
    appendLine()
    checks.forEach { appendLine("[${it.level}] ${context.getString(it.label)} : ${it.detail}") }
    if (attempts.isNotEmpty()) appendLine()
    attempts.take(50).forEach { attempt ->
        val result = when (attempt.outcome) {
            DownloadOutcome.SUCCESS -> size(attempt.bytes)
            DownloadOutcome.CANCELLED -> context.getString(R.string.download_diag_cancelled)
            DownloadOutcome.FAILED -> listOfNotNull(attempt.cause?.label, attempt.stage?.label).joinToString(" / ") { context.getString(it) }
        }
        appendLine("${date.format(Date(attempt.finishedAt))} · ${attempt.title} · $result")
    }
}

/** Queue the same request again; false when the song or its folder is no longer known. */
internal suspend fun retryDownload(context: Context, attempt: DownloadAttempt): Boolean = withContext(Dispatchers.IO) {
    try {
        val downloads = FolderAudioDownloads.downloadUtil(context)
        val media = downloads.database.getSongByIdBlocking(attempt.songId)?.toMediaMetadata() ?: return@withContext false
        val tree = context.dataStore.data.first()[FolderAudioTreeKey].orEmpty()
        if (attempt.exported) {
            if (tree.isBlank()) return@withContext false
            FolderAudioDownloads.enqueue(context, media, Uri.parse(tree), attempt.folders, attempt.track, requestedFormat = attempt.format)
        } else downloads.download(media, requestedFormat = attempt.format)
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }
}
