package fr.makoff.music.ui.screens.settings

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import fr.makoff.music.LocalPlayerAwareWindowInsets
import fr.makoff.music.R
import fr.makoff.music.constants.FolderAudioTreeKey
import fr.makoff.music.downloads.DuplicateAudioFiles
import fr.makoff.music.downloads.MatchKind
import fr.makoff.music.downloads.OldAudio
import fr.makoff.music.downloads.OldAudioMatch
import fr.makoff.music.downloads.OldAudioRedownloads
import fr.makoff.music.downloads.OldAudioState
import fr.makoff.music.downloads.OldCopy
import fr.makoff.music.downloads.ReplacementCounts
import fr.makoff.music.downloads.persistFolder
import fr.makoff.music.ui.component.IconButton
import fr.makoff.music.ui.utils.backToMain
import fr.makoff.music.utils.dataStore
import fr.makoff.music.utils.safeDataStoreEdit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Kept outside the screen so that folding the phone or answering Android's question loses nothing. */
@RequiresApi(30)
class OldAudioViewModel(application: Application) : AndroidViewModel(application) {
    internal var request by mutableStateOf<IntentSenderRequest?>(null)
        private set
    internal var busy by mutableStateOf(false)
        private set
    private var removing = emptyList<OldCopy>()

    internal fun remove() {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                removing = OldAudioRedownloads.replaced(getApplication())
                if (removing.isEmpty()) return@launch finish(R.string.old_audio_nothing_to_remove)
                val intent = DuplicateAudioFiles.binRequest(getApplication(), removing.map { it.copy.uri })
                request = IntentSenderRequest.Builder(intent.intentSender).build()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                finish(R.string.duplicates_request_failed)
            }
        }
    }

    internal fun requestShown() { request = null }

    internal fun answered(accepted: Boolean) {
        val removed = removing
        viewModelScope.launch {
            if (accepted && removed.isNotEmpty()) {
                OldAudioRedownloads.onBinned(getApplication(), removed)
                finish(R.string.duplicates_removed, removed.size)
            } else finish()
        }
    }

    private fun finish(message: Int? = null, vararg arguments: Any) {
        removing = emptyList()
        busy = false
        if (message != null) Toast.makeText(getApplication(), getApplication<Application>().getString(message, *arguments), Toast.LENGTH_LONG).show()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OldAudioSettings(navController: NavController) {
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.old_audio_title)) }, navigationIcon = {
                IconButton(onClick = navController::navigateUp, onLongClick = navController::backToMain) {
                    Icon(painterResource(R.drawable.arrow_back), contentDescription = null)
                }
            })
        },
    ) { innerPadding ->
        Box(Modifier.padding(innerPadding).windowInsetsPadding(LocalPlayerAwareWindowInsets.current.only(
            WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))) {
            if (Build.VERSION.SDK_INT >= 30) OldAudioContent()
        }
    }
}

@RequiresApi(30)
@Composable
private fun OldAudioContent(model: OldAudioViewModel = viewModel()) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(canReadAudio(context)) }
    var refused by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        refused = !it
    }
    val confirmation = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        model.answered(it.resultCode == Activity.RESULT_OK)
    }
    val state by OldAudioRedownloads.state.collectAsStateWithLifecycle()
    val counts by remember(context) { OldAudioRedownloads.counts(context) }.collectAsStateWithLifecycle(ReplacementCounts())
    val download = rememberFolderAction { OldAudioRedownloads.download(context, it) }
    LifecycleResumeEffect(Unit) {
        allowed = canReadAudio(context)
        onPauseOrDispose { }
    }
    LaunchedEffect(allowed) { if (allowed && state.files == null) OldAudioRedownloads.list(context) }
    LaunchedEffect(model.request) {
        model.request?.let {
            model.requestShown()
            confirmation.launch(it)
        }
    }
    if (allowed) OldAudioList(state, counts, model.busy, OldAudioActions(
        list = { OldAudioRedownloads.list(context) }, search = { OldAudioRedownloads.search(context) }, stop = { OldAudioRedownloads.stop(context) },
        select = OldAudioRedownloads::select, download = download, remove = model::remove))
    else Message(stringResource(R.string.old_audio_permission),
        stringResource(if (refused) R.string.duplicates_open_settings else R.string.duplicates_allow)) {
        if (refused) context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        else permission.launch(AUDIO_PERMISSION)
    }
}

/** Runs [action] with the download folder, after asking for one when there is none to write to. */
@Composable
private fun rememberFolderAction(action: (Uri) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch {
            val saved = withContext(Dispatchers.IO) { runCatching { persistFolder(context, uri) }.isSuccess } &&
                context.safeDataStoreEdit { it[FolderAudioTreeKey] = uri.toString() }
            if (saved) action(uri) else Toast.makeText(context, R.string.folder_audio_access_error, Toast.LENGTH_LONG).show()
        }
    }
    return {
        scope.launch {
            val uri = context.dataStore.data.first()[FolderAudioTreeKey]?.takeIf(String::isNotBlank)?.let(Uri::parse)
            val writable = uri != null && withContext(Dispatchers.IO) {
                runCatching { DocumentFile.fromTreeUri(context, uri)?.canWrite() == true }.getOrDefault(false)
            }
            if (uri != null && writable) action(uri) else picker.launch(uri)
        }
    }
}

internal class OldAudioActions(val list: () -> Unit = {}, val search: () -> Unit = {}, val stop: () -> Unit = {},
    val select: (List<String>, Boolean) -> Unit = { _, _ -> }, val download: () -> Unit = {}, val remove: () -> Unit = {})

@Composable
internal fun OldAudioList(state: OldAudioState, counts: ReplacementCounts, removing: Boolean, actions: OldAudioActions) {
    if (state.listing) return Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        Alignment.CenterHorizontally) {
        CircularProgressIndicator()
        Text(stringResource(R.string.old_audio_listing))
    }
    val files = state.files
    if (state.failed || files == null) return Message(stringResource(R.string.duplicates_failed), stringResource(R.string.duplicates_again), actions.list)

    val groups = remember(state.matches) { state.matches.groupBy { it.kind } }
    val left = files.size - state.searched.size
    val selected = state.selected.size
    val main = Modifier.widthIn(max = 840.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        LazyColumn(
            modifier = Modifier.weight(1f).widthIn(max = 840.dp).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
        ) {
            item { Replacements(counts, removing, actions.remove) }
            item {
                Help(stringResource(R.string.old_audio_rule))
                Text(if (files.isEmpty()) stringResource(R.string.old_audio_none) else stringResource(R.string.old_audio_found, files.size),
                    style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 8.dp))
                if (state.count.seen > 0) Help(stringResource(R.string.old_audio_count, state.count.seen, state.count.fromApp, state.count.copies))
                if (state.searching) {
                    Text(stringResource(R.string.old_audio_searching, state.searched.size, files.size))
                    LinearProgressIndicator(progress = { state.searched.size / files.size.coerceAtLeast(1).toFloat() },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                    TextButton(onClick = actions.stop) { Text(stringResource(R.string.old_audio_stop)) }
                } else if (state.offline) Text(stringResource(R.string.old_audio_offline), color = MaterialTheme.colorScheme.error)
                else if (files.isNotEmpty() && state.searched.isEmpty()) Help(stringResource(R.string.old_audio_search_help))
                if (state.alreadyInApp > 0) Help(stringResource(R.string.old_audio_known, state.alreadyInApp))
            }
            matches(groups[MatchKind.SURE], R.string.old_audio_sure, R.string.old_audio_sure_help, state.selected, actions.select)
            matches(groups[MatchKind.CHECK], R.string.old_audio_check, R.string.old_audio_check_help, state.selected, actions.select)
            matches(groups[MatchKind.BETTER], R.string.old_audio_better, R.string.old_audio_better_help, state.selected, actions.select)
            if (state.missing.isNotEmpty()) {
                item {
                    Text(stringResource(R.string.old_audio_missing, state.missing.size), style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 16.dp))
                }
                items(state.missing, key = { "missing:" + it.file.uri }) { Help(describe(it)) }
            }
            if (!state.searching) item {
                if (state.matches.isNotEmpty() && left > 0) TextButton(onClick = actions.search) {
                    Text(stringResource(R.string.old_audio_continue, left))
                }
                TextButton(onClick = actions.list) { Text(stringResource(R.string.old_audio_refresh)) }
            }
        }
        when {
            state.matches.isNotEmpty() -> Button(onClick = actions.download, enabled = selected > 0 && !state.starting,
                modifier = main) {
                Text(when (selected) {
                    0 -> stringResource(R.string.old_audio_download_none)
                    1 -> stringResource(R.string.old_audio_download_one)
                    else -> stringResource(R.string.old_audio_download, selected)
                })
            }
            left > 0 && !state.searching -> Button(onClick = actions.search, modifier = main) { Text(stringResource(R.string.old_audio_search)) }
        }
    }
}

@Composable
private fun Replacements(counts: ReplacementCounts, removing: Boolean, onRemove: () -> Unit) {
    if (counts.running > 0) Text(stringResource(R.string.old_audio_running, counts.running), modifier = Modifier.padding(vertical = 4.dp))
    if (counts.failed > 0) Text(stringResource(R.string.old_audio_failed, counts.failed), modifier = Modifier.padding(vertical = 4.dp),
        color = MaterialTheme.colorScheme.error)
    if (counts.ready > 0) {
        Text(stringResource(R.string.old_audio_ready, counts.ready), modifier = Modifier.padding(vertical = 4.dp))
        OutlinedButton(onClick = onRemove, enabled = !removing, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            val batch = counts.ready.coerceAtMost(DuplicateAudioFiles.BATCH)
            Text(if (batch == 1) stringResource(R.string.old_audio_remove_one) else stringResource(R.string.old_audio_remove, batch))
        }
    }
}

@Composable
private fun Help(text: String) = Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 4.dp))

private fun LazyListScope.matches(matches: List<OldAudioMatch>?, title: Int, help: Int, selected: Set<String>,
    onSelect: (List<String>, Boolean) -> Unit) {
    if (matches.isNullOrEmpty()) return
    item {
        Text(stringResource(title, matches.size), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 16.dp))
        Text(stringResource(help), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        CheckRow(matches.all { it.old.file.uri in selected }, { onSelect(matches.map { match -> match.old.file.uri }, it) }) {
            Text(stringResource(R.string.duplicates_select_all))
        }
    }
    items(matches, key = { it.old.file.uri }) { match ->
        CheckRow(match.old.file.uri in selected, { onSelect(listOf(match.old.file.uri), it) }) {
            Text(listOf(match.song.title, match.song.artists.joinToString { it.name }).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.titleSmall)
            if (match.heard) Text(stringResource(R.string.old_audio_heard), style = MaterialTheme.typography.bodySmall)
            if (match.song.explicit) Text(stringResource(R.string.old_audio_explicit), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.duplicates_old, describe(match.old)), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun describe(old: OldAudio): String {
    val context = LocalContext.current
    return remember(old) { describe(context, old) }
}

private fun describe(context: Context, old: OldAudio): String = listOfNotNull("${old.file.folder}/${old.file.name}",
    old.bitrate.takeIf { it > 0 }?.let { context.getString(R.string.old_audio_bitrate, (it + 500) / 1000) },
    Formatter.formatShortFileSize(context, old.file.size)).joinToString(" · ")
