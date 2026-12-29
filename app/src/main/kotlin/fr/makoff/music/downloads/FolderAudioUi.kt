package fr.makoff.music.downloads

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import fr.makoff.music.LocalDatabase
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.work.WorkInfo
import androidx.work.WorkManager
import fr.makoff.music.R
import fr.makoff.music.constants.FolderAudioTreeKey
import fr.makoff.music.models.MediaMetadata
import fr.makoff.music.ui.component.Material3MenuItemData
import fr.makoff.music.ui.component.Material3SettingsGroup
import fr.makoff.music.ui.component.Material3SettingsItem
import fr.makoff.music.utils.rememberPreference
import fr.makoff.music.utils.safeDataStoreEdit
import fr.makoff.music.utils.dataStore
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun persistFolder(context: android.content.Context, uri: Uri) {
    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    check(DocumentFile.fromTreeUri(context, uri)?.canWrite() == true)
}

@Composable
fun rememberFolderAudioItem(
    media: MediaMetadata,
    downloadInLiked: Boolean = false,
    onStarted: () -> Unit = {},
): Material3MenuItemData {
    val context = LocalContext.current
    val requestDownload = rememberAudioDownloadAction(onStarted) { uri, format ->
        (context.applicationContext as fr.makoff.music.App).applicationScope.launch(Dispatchers.Main.immediate) {
            runCatching {
                withContext(Dispatchers.IO) {
                    FolderAudioDownloads.enqueue(context, media, uri,
                        if (downloadInLiked) listOf(AutoLikedDownloads.FOLDER) else emptyList(),
                        requestedFormat = format)
                }
            }
                .onSuccess { Toast.makeText(context, R.string.folder_audio_queued, Toast.LENGTH_SHORT).show() }
                .onFailure { Toast.makeText(context, R.string.folder_audio_invalid, Toast.LENGTH_LONG).show() }
        }
    }
    return Material3MenuItemData(
        title = { Text(stringResource(R.string.action_download)) },
        description = { Text(stringResource(R.string.folder_audio_description)) },
        icon = { Icon(painterResource(R.drawable.download), contentDescription = null) },
        onClick = requestDownload,
    )
}

@Composable
fun FolderAudioSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val (tree) = rememberPreference(FolderAudioTreeKey, "")
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch {
            try {
                withContext(Dispatchers.IO) { persistFolder(context, uri) }
                if (!context.safeDataStoreEdit { it[FolderAudioTreeKey] = uri.toString() }) {
                    Toast.makeText(context, R.string.folder_audio_access_error, Toast.LENGTH_LONG).show()
                }
            } catch (_: Exception) {
                Toast.makeText(context, R.string.folder_audio_access_error, Toast.LENGTH_LONG).show()
            }
        }
    }
    val retagJobs by remember { WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(AlbumRetagWorker.NAME) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val retag = retagJobs.lastOrNull()
    val retagStatus = when {
        retag == null || retag.state == WorkInfo.State.CANCELLED -> stringResource(R.string.album_retag_description)
        retag.state == WorkInfo.State.FAILED -> stringResource(R.string.album_retag_failed)
        retag.state == WorkInfo.State.SUCCEEDED -> {
            val result = retag.outputData
            val changed = result.getInt("changed", 0)
            val ready = result.getInt("ready", 0)
            val untouched = result.getInt("untouched", 0)
            if (untouched > 0) stringResource(R.string.album_retag_partial, changed, ready, untouched)
            else stringResource(R.string.album_retag_done, changed, ready)
        }
        else -> stringResource(R.string.album_retag_running, retag.progress.getInt("done", 0), retag.progress.getInt("total", 0))
    }
    DownloadFormatSettings(showHelp = false)
    Material3SettingsGroup(
        title = stringResource(R.string.folder_audio_settings),
        items = listOf(
            Material3SettingsItem(
                icon = painterResource(R.drawable.storage),
                title = { Text(stringResource(R.string.folder_audio_choose)) },
                onClick = { picker.launch(tree.takeIf(String::isNotBlank)?.let(Uri::parse)) },
            ),
            Material3SettingsItem(
                icon = painterResource(R.drawable.album),
                title = { Text(stringResource(R.string.album_retag_title)) },
                description = { Text(retagStatus) },
                enabled = tree.isNotBlank() && retag?.state?.isFinished != false,
                onClick = { AlbumRetagWorker.start(context, Uri.parse(tree)) },
            ),
        ),
    )
}

@Composable
fun FolderAudioHistory() {
    val context = LocalContext.current
    val database = LocalDatabase.current
    val manager = remember { WorkManager.getInstance(context) }
    val scope = rememberCoroutineScope()
    val preferences by context.dataStore.data.collectAsStateWithLifecycle(initialValue = emptyPreferences())
    val hidden = preferences[HiddenDownloadHistory].orEmpty()
    var cleaning by remember { mutableStateOf(false) }
    val jobs by remember(manager) {
        manager.getWorkInfosByTagFlow(FolderAudioDownloads.TAG)
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    Text(stringResource(R.string.folder_audio_recent), modifier = Modifier.padding(12.dp))
    TextButton(enabled = !cleaning, onClick = {
        cleaning = true
        scope.launch {
            try {
                val count = cleanMissingDownloads(context, FolderAudioDownloads.downloadUtil(context))
                Toast.makeText(context, context.getString(R.string.download_missing_cleaned, count), Toast.LENGTH_LONG).show()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(context, R.string.download_missing_error, Toast.LENGTH_LONG).show()
            } finally { cleaning = false }
        }
    }) { Text(stringResource(R.string.download_missing_clean)) }
    val visibleJobs = jobs.filter { it.id.toString() !in hidden }
    if (visibleJobs.isEmpty()) Text(stringResource(R.string.download_history_empty), modifier = Modifier.padding(12.dp))
    visibleJobs.sortedByDescending { work -> work.tags.firstOrNull { it.startsWith("audio-created:") }?.substringAfter(':')?.toLongOrNull() ?: 0L }.take(15).forEach { work ->
        val songId = work.tags.firstOrNull { it.startsWith(FolderAudioDownloads.SONG_TAG) }
            ?.removePrefix(FolderAudioDownloads.SONG_TAG).orEmpty()
        val song by remember(database, songId) { database.song(songId) }.collectAsStateWithLifecycle(initialValue = null)
        val title = work.tags.firstOrNull { it.startsWith(FolderAudioDownloads.TITLE_TAG) }
            ?.removePrefix(FolderAudioDownloads.TITLE_TAG).orEmpty()
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(
                model = song?.song?.thumbnailUrl?.takeIf { it.isNotBlank() }
                    ?: work.outputData.getString("thumbnail")?.takeIf { it.isNotBlank() }
                    ?: songId.takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) }?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" },
                contentDescription = stringResource(R.string.download_history_cover, title),
                placeholder = painterResource(R.drawable.music_note),
                error = painterResource(R.drawable.music_note),
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)),
            )
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(title)
                val status = when (work.state) {
                    WorkInfo.State.SUCCEEDED -> R.string.folder_audio_completed
                    WorkInfo.State.FAILED -> when (work.outputData.getString("error")) {
                        "storage" -> R.string.folder_audio_write_error
                        "unavailable" -> R.string.folder_audio_unavailable
                        "age" -> R.string.folder_audio_age_restricted
                        "active" -> R.string.folder_audio_internal_busy
                        else -> R.string.folder_audio_failed
                    }
                    WorkInfo.State.CANCELLED -> R.string.folder_audio_cancelled
                    WorkInfo.State.RUNNING -> when {
                        work.progress.getBoolean("waiting", false) -> R.string.folder_audio_waiting
                        work.progress.getBoolean("copying", false) -> R.string.folder_audio_copying
                        else -> R.string.folder_audio_running
                    }
                    else -> R.string.folder_audio_waiting
                }
                Text(stringResource(status))
                if (!work.state.isFinished) {
                    val percent = work.progress.getInt("percent", -1)
                    if (percent >= 0) LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
                    TextButton(onClick = { manager.cancelWorkById(work.id) }) { Text(stringResource(R.string.folder_audio_cancel)) }
                } else if (work.state == WorkInfo.State.SUCCEEDED) {
                    TextButton(onClick = {
                        try {
                            val intent = Intent(Intent.ACTION_VIEW)
                                .setDataAndType(Uri.parse(requireNotNull(work.outputData.getString("uri"))), work.outputData.getString("mime"))
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            context.startActivity(intent)
                        } catch (_: Exception) {
                            Toast.makeText(context, R.string.folder_audio_open_error, Toast.LENGTH_LONG).show()
                        }
                    }) { Text(stringResource(R.string.folder_audio_open)) }
                }
            }
        }
    }
}

/** The exported document is also registered as the app's offline audio source. */
@Composable
fun rememberFolderCollectionItem(kind: String, title: String, id: String,
    downloadInLiked: Boolean = false, fromPlayerCache: Boolean = false, onStarted: () -> Unit = {}, load: suspend () -> List<MediaMetadata>): Material3MenuItemData {
    val context = LocalContext.current.applicationContext
    val scope = (context as fr.makoff.music.App).applicationScope
    var loading by remember { mutableStateOf(false) }
    fun enqueue(uri: Uri, format: DownloadAudioFormat) {
        if (loading) return
        loading = true
        // A confirmed batch must survive dismissal of the menu or recycling of the lazy header.
        scope.launch(Dispatchers.Main.immediate) {
            try {
                val (queued, skipped) = withContext(Dispatchers.IO) {
                    val tracks = load().toList()
                    val folders = if (downloadInLiked) listOf(AutoLikedDownloads.FOLDER)
                        else if (kind == "Sélections" && tracks.size == 1) emptyList()
                        else collectionAudioFolders(kind, title, id)
                    enqueueCollectionTracks(tracks) { index, media ->
                        FolderAudioDownloads.enqueue(context, media, uri, folders, index + 1,
                            requestedFormat = format, fromPlayerCache = fromPlayerCache)
                    }
                }
                val message = when {
                    queued == 0 -> context.getString(R.string.folder_collection_empty)
                    skipped > 0 -> context.getString(R.string.folder_collection_partial, queued, skipped)
                    else -> context.getString(R.string.folder_collection_queued, queued)
                }
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(context, R.string.folder_audio_failed, Toast.LENGTH_LONG).show()
            } finally { loading = false }
        }
    }
    val requestDownload = rememberAudioDownloadAction(onStarted) { uri, format -> enqueue(uri, format) }
    return Material3MenuItemData(
        title = { Text(stringResource(if (loading) R.string.folder_audio_waiting else R.string.action_download)) },
        description = { Text(stringResource(R.string.folder_collection_description, kind, title)) },
        icon = { Icon(painterResource(R.drawable.download), contentDescription = null) },
        onClick = { if (!loading) requestDownload() },
    )
}
