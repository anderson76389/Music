package fr.makoff.music.ui.screens.settings

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import fr.makoff.music.LocalPlayerAwareWindowInsets
import fr.makoff.music.R
import fr.makoff.music.downloads.AudioCopy
import fr.makoff.music.downloads.DuplicateAudioFiles
import fr.makoff.music.downloads.OldCopy
import fr.makoff.music.ui.component.IconButton
import fr.makoff.music.ui.utils.backToMain
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

internal val AUDIO_PERMISSION =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

internal fun canReadAudio(context: Context) =
    ContextCompat.checkSelfPermission(context, AUDIO_PERMISSION) == PackageManager.PERMISSION_GRANTED

internal data class DuplicatesState(
    val searching: Boolean = false,
    /** Technical reason of a failed search. */
    val error: String? = null,
    val moving: MovingFiles? = null,
    /** Null until the first search ends. */
    val found: List<OldCopy>? = null,
    val songs: Int = 0,
    val fromApp: Int = 0,
    val selected: Set<String> = emptySet(),
    val restorable: List<String> = emptyList(),
)

/** Files sent to the bin, or back from it, one Android question at a time. */
internal data class MovingFiles(val done: Int, val total: Int, val restores: Boolean)

/** Kept outside the screen so that folding the phone or answering Android's question loses nothing. */
@RequiresApi(30)
class DuplicateAudioViewModel(application: Application) : AndroidViewModel(application) {
    internal var state by mutableStateOf(DuplicatesState())
        private set
    internal var request by mutableStateOf<IntentSenderRequest?>(null)
        private set

    private var search: Job? = null
    /** Batches still to ask about; the first one is the question on screen. */
    private var removing = emptyList<List<OldCopy>>()
    private var restoring = emptyList<List<String>>()
    private var handled = 0
    private var failed = 0

    internal fun search() {
        if (search?.isActive == true) return
        state = state.copy(searching = true, error = null)
        search = viewModelScope.launch {
            state = try {
                val found = DuplicateAudioFiles.find(getApplication())
                DuplicatesState(found = found.old, songs = found.songs, fromApp = found.fromApp, selected = found.old.filter { it.certain }.map { it.copy.uri }.toSet(),
                    restorable = DuplicateAudioFiles.binned(getApplication()))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                state.copy(searching = false, error = reason(error))
            }
        }
    }

    internal fun select(uris: List<String>, selected: Boolean) {
        state = state.copy(selected = if (selected) state.selected + uris else state.selected - uris.toSet())
    }

    internal fun remove() {
        val chosen = state.found.orEmpty().filter { it.copy.uri in state.selected }
        if (isBusy() || chosen.isEmpty()) return
        removing = chosen.chunked(DuplicateAudioFiles.BATCH)
        start(MovingFiles(0, chosen.size, restores = false))
    }

    internal fun restore() {
        if (isBusy() || state.restorable.isEmpty()) return
        restoring = state.restorable.chunked(DuplicateAudioFiles.BATCH)
        start(MovingFiles(0, state.restorable.size, restores = true))
    }

    private fun isBusy() = search?.isActive == true || state.moving != null

    private fun start(files: MovingFiles) {
        handled = 0
        failed = 0
        state = state.copy(moving = files)
        moveFiles { next() }
    }

    private fun moveFiles(work: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                work()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                toast(getApplication<Application>().getString(R.string.duplicates_request_error, reason(error)))
                finish()
            }
        }
    }

    /** Asks Android about the next batch, checked just before since the previous questions took time. */
    private suspend fun next() {
        while (removing.isNotEmpty()) {
            val batch = removing.first()
            val safe = DuplicateAudioFiles.stillSafe(getApplication(), batch)
            failed += batch.size - safe.size
            if (safe.isNotEmpty()) {
                removing = listOf(safe) + removing.drop(1)
                return ask(safe.map { it.copy.uri }, restore = false)
            }
            removing = removing.drop(1)
        }
        restoring.firstOrNull()?.let { return ask(it, restore = true) }
        finish()
    }

    private fun ask(uris: List<String>, restore: Boolean) {
        request = IntentSenderRequest.Builder(DuplicateAudioFiles.binRequest(getApplication(), uris, restore).intentSender).build()
    }

    internal fun requestShown() { request = null }

    internal fun answered(accepted: Boolean) {
        val removed = removing.firstOrNull().orEmpty()
        val restored = restoring.firstOrNull().orEmpty()
        // The process was restarted behind Android's question: the new search shows what is left.
        if (removed.isEmpty() && restored.isEmpty()) return
        if (!accepted) return finish()
        moveFiles {
            val asked = removed.map { it.copy.uri } + restored
            val outside = DuplicateAudioFiles.outsideBin(getApplication(), asked)
            val moved = if (restored.isEmpty()) asked.filter { it !in outside } else asked.filter { it in outside }
            if (restored.isEmpty()) DuplicateAudioFiles.onBinned(getApplication(), removed.filter { it.copy.uri !in outside })
            else DuplicateAudioFiles.onRestored(getApplication(), moved)
            handled += moved.size
            failed += asked.size - moved.size
            state = state.copy(moving = state.moving?.copy(done = handled + failed))
            removing = removing.drop(1)
            restoring = restoring.drop(1)
            next()
        }
    }

    private fun finish() {
        val restores = state.moving?.restores == true
        val changed = handled > 0 || failed > 0
        if (changed) {
            val text = getApplication<Application>().getString(if (restores) R.string.duplicates_restored else R.string.duplicates_removed, handled)
            toast(if (failed == 0) text else text + "\n" + getApplication<Application>().getString(R.string.duplicates_not_moved, failed))
        }
        removing = emptyList()
        restoring = emptyList()
        state = state.copy(moving = null)
        if (changed) search()
    }

    private fun reason(error: Exception) = listOfNotNull(error.javaClass.simpleName, error.message).joinToString(" : ").take(200)

    private fun toast(message: String) = Toast.makeText(getApplication(), message, Toast.LENGTH_LONG).show()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DuplicateAudioSettings(navController: NavController) {
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.duplicates_title)) }, navigationIcon = {
                IconButton(onClick = navController::navigateUp, onLongClick = navController::backToMain) {
                    Icon(painterResource(R.drawable.arrow_back), contentDescription = null)
                }
            })
        },
    ) { innerPadding ->
        Box(Modifier.padding(innerPadding).windowInsetsPadding(LocalPlayerAwareWindowInsets.current.only(
            WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))) {
            if (Build.VERSION.SDK_INT >= 30) DuplicateAudioContent()
        }
    }
}

@RequiresApi(30)
@Composable
private fun DuplicateAudioContent(model: DuplicateAudioViewModel = viewModel()) {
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
    LifecycleResumeEffect(Unit) {
        allowed = canReadAudio(context)
        onPauseOrDispose { }
    }
    LaunchedEffect(allowed) { if (allowed && model.state.found == null) model.search() }
    LaunchedEffect(model.request) {
        model.request?.let {
            model.requestShown()
            confirmation.launch(it)
        }
    }
    if (allowed) DuplicatesList(model.state, model::select, model::remove, model::restore, model::search)
    else Message(stringResource(R.string.duplicates_permission),
        stringResource(if (refused) R.string.duplicates_open_settings else R.string.duplicates_allow)) {
        if (refused) context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        else permission.launch(AUDIO_PERMISSION)
    }
}

@RequiresApi(30)
@Composable
internal fun DuplicatesList(state: DuplicatesState, onSelect: (List<String>, Boolean) -> Unit, onRemove: () -> Unit,
    onRestore: () -> Unit, onSearch: () -> Unit) {
    val context = LocalContext.current
    val found = state.found
    val list = rememberLazyListState()
    state.moving?.let {
        return Waiting(stringResource(if (it.restores) R.string.duplicates_restoring else R.string.duplicates_removing, it.done, it.total),
            if (it.total > DuplicateAudioFiles.BATCH) stringResource(R.string.duplicates_batches, DuplicateAudioFiles.BATCH) else null)
    }
    if (state.searching) return Waiting(stringResource(R.string.duplicates_searching))
    if (state.error != null || found == null) return Message(
        listOfNotNull(stringResource(R.string.duplicates_failed), state.error).joinToString("\n\n"), stringResource(R.string.duplicates_again), onSearch)

    val certain = remember(found) { found.filter { it.certain } }
    val replaced = remember(found) { found.filter { !it.certain && it.replaced } }
    val unsure = remember(found) { found.filter { !it.certain && !it.replaced } }
    val selected = remember(found, state.selected) { found.filter { it.copy.uri in state.selected } }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        LazyColumn(
            state = list,
            modifier = Modifier.weight(1f).widthIn(max = 840.dp).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
        ) {
            item {
                Text(stringResource(if (found.isEmpty()) R.string.duplicates_none else R.string.duplicates_rule),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                Text(stringResource(R.string.duplicates_compared, state.songs, state.fromApp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            copies(certain, R.string.duplicates_certain, R.string.duplicates_certain_help, state.selected, onSelect)
            copies(replaced, R.string.duplicates_replaced, R.string.duplicates_replaced_help, state.selected, onSelect)
            copies(unsure, R.string.duplicates_unsure, R.string.duplicates_unsure_help, state.selected, onSelect)
            item {
                TextButton(onClick = onSearch) { Text(stringResource(R.string.duplicates_again)) }
                if (state.restorable.isNotEmpty()) TextButton(onClick = onRestore) {
                    Text(stringResource(R.string.duplicates_restore, state.restorable.size))
                }
            }
        }
        if (found.isNotEmpty()) Button(onClick = onRemove, enabled = selected.isNotEmpty(),
            modifier = Modifier.widthIn(max = 840.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            val size = Formatter.formatShortFileSize(context, selected.sumOf { it.copy.size })
            Text(when (selected.size) {
                0 -> stringResource(R.string.duplicates_remove_none)
                1 -> stringResource(R.string.duplicates_remove_one, size)
                else -> stringResource(R.string.duplicates_remove, selected.size, size)
            })
        }
    }
}

@Composable
private fun Waiting(text: String, help: String? = null) {
    Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        CircularProgressIndicator()
        Text(text, textAlign = TextAlign.Center)
        if (help != null) Text(help, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(max = 480.dp))
    }
}

private fun LazyListScope.copies(copies: List<OldCopy>, title: Int, help: Int, selected: Set<String>, onSelect: (List<String>, Boolean) -> Unit) {
    if (copies.isEmpty()) return
    item {
        val all = copies.all { it.copy.uri in selected }
        Text(stringResource(title, copies.size), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 16.dp))
        Text(stringResource(help), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        CheckRow(all, { onSelect(copies.map { it.copy.uri }, it) }) { Text(stringResource(R.string.duplicates_select_all)) }
    }
    items(copies, key = { it.copy.uri }) { old ->
        CheckRow(old.copy.uri in selected, { onSelect(listOf(old.copy.uri), it) }) {
            Text(old.kept.title.ifBlank { old.kept.name }, style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.duplicates_old, details(old.copy)), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.duplicates_kept, details(old.kept)), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun details(copy: AudioCopy): String {
    val context = LocalContext.current
    return remember(copy) {
        listOf("${copy.folder}/${copy.name}", DateFormat.getDateInstance(DateFormat.SHORT).format(Date(copy.modified * 1000)),
            Formatter.formatShortFileSize(context, copy.size)).joinToString(" · ")
    }
}

@Composable
internal fun CheckRow(checked: Boolean, onChange: (Boolean) -> Unit, content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp))
        Column(Modifier.weight(1f)) { content() }
    }
}

@Composable
internal fun Message(text: String, action: String, onAction: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Text(text, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 480.dp))
        Button(onClick = onAction) { Text(action) }
    }
}
