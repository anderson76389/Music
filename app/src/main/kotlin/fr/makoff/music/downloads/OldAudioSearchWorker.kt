package fr.makoff.music.downloads

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.util.AtomicFile
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import fr.makoff.music.R
import fr.makoff.music.innertube.models.Album
import fr.makoff.music.innertube.models.Artist
import fr.makoff.music.innertube.models.SongItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@RequiresApi(30)
class OldAudioSearchWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            setForeground(notification())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { /* Refused in the background; the search can still run. */ }
        OldAudioRedownloads.runSearch(applicationContext)
        Result.success()
    }

    private fun notification(): ForegroundInfo {
        val manager = requireNotNull(applicationContext.getSystemService(NotificationManager::class.java))
        val title = applicationContext.getString(R.string.old_audio_title)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, title, NotificationManager.IMPORTANCE_LOW))
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.sync)
            .setContentTitle(title)
            .setContentText(applicationContext.getString(R.string.old_audio_search_running))
            .setProgress(0, 0, true)
            .setOngoing(true)
            .addAction(0, applicationContext.getString(R.string.folder_audio_cancel),
                WorkManager.getInstance(applicationContext).createCancelPendingIntent(id))
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(id.hashCode(), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(id.hashCode(), notification)
    }

    private companion object { const val CHANNEL = "old-audio-search" }
}

@Serializable
internal data class SavedMatch(val id: String, val title: String, val artists: List<Pair<String, String?>>, val album: Pair<String, String>?,
    val duration: Int?, val thumbnail: String, val explicit: Boolean, val kind: MatchKind, val heard: Boolean = false) {
    fun toMatch(old: OldAudio) = OldAudioMatch(old, SongItem(id = id, title = title, artists = artists.map { Artist(it.first, it.second) },
        album = album?.let { Album(it.first, it.second) }, duration = duration, thumbnail = thumbnail, explicit = explicit), kind, heard)
}

/** Songs already found, so that closing the app does not start a long search over again. */
internal object OldAudioMatches {
    private val json = Json { ignoreUnknownKeys = true }

    fun key(file: AudioCopy) = "${file.uri}|${file.size}|${file.modified}"

    private fun file(context: Context) = AtomicFile(File(context.filesDir, "old-audio-matches.json"))

    fun load(context: Context): Map<String, SavedMatch> =
        runCatching { json.decodeFromString<Map<String, SavedMatch>>(file(context).readFully().decodeToString()) }.getOrDefault(emptyMap())

    fun save(context: Context, matches: List<OldAudioMatch>) {
        val saved = matches.associate { match ->
            val song = match.song
            key(match.old.file) to SavedMatch(song.id, song.title, song.artists.map { it.name to it.id }, song.album?.let { it.name to it.id },
                song.duration, song.thumbnail, song.explicit, match.kind, match.heard)
        }
        val target = file(context)
        val stream = runCatching { target.startWrite() }.getOrNull() ?: return
        try {
            stream.write(json.encodeToString(saved).encodeToByteArray())
            target.finishWrite(stream)
        } catch (_: Exception) {
            target.failWrite(stream)
        }
    }
}
