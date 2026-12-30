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
    val failed: Boolean = false,
    /** Null until the first search ends. */
    val found: List<OldCopy>? = null,
    val selected: Set<String> = emptySet(),
    val restorable: List<String> = emptyList(),
)

/** Kept outside the screen so that folding the phone or answering Android's question loses nothing. */
@RequiresApi(30)
class DuplicateAudioViewModel(application: Application) : AndroidViewModel(application) {
    internal var state by mutableStateOf(DuplicatesState())
        private set
    internal var request by mutableStateOf<IntentSenderRequest?>(null)
        private set

    private var search: Job? = null
    private var removing = emptyList<List<OldCopy>>()
    private var restoring = emptyList<List<String>>()
    private var handled = 0

    internal fun search() {
        if (search?.isActive == true) return
        state = state.copy(searching = true, failed = false)
        search = viewModelScope.launch {
            state = try {
                val found = DuplicateAudioFiles.find(getApplication())
                DuplicatesState(found = found, selected = found.filter { it.certain }.map { it.copy.uri }.toSet(),
                    restorable = DuplicateAudioFiles.binned(getApplication()))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                state.copy(searching = false, failed = true)
            }
        }
    }

    internal fun select(uris: List<String>, selected: Boolean) {
        state = state.copy(selected = if (selected) state.selected + uris else state.selected - uris.toSet())
    }

    internal fun remove() {
        if (isBusy()) return
        search = viewModelScope.launch {
            val safe = DuplicateAudioFiles.stillSafe(getApplication(), state.found.orEmpty().filter { it.copy.uri in state.selected })
            handled = 0
            removing = safe.chunked(DuplicateAudioFiles.BATCH)
            if (removing.isEmpty()) requestFailed() else next()
        }
    }

    internal fun restore() {
        if (isBusy()) return
        handled = 0
        restoring = state.restorable.chunked(DuplicateAudioFiles.BATCH)
        next()
    }

    private fun isBusy() = search?.isActive == true || request != null || removing.isNotEmpty() || restoring.isNotEmpty()

    private fun next() {
        val batch = removing.firstOrNull()?.map { it.copy.uri } ?: restoring.firstOrNull() ?: return
        try {
            val intent = DuplicateAudioFiles.binRequest(getApplication(), batch, restore = restoring.isNotEmpty())
            request = IntentSenderRequest.Builder(intent.intentSender).build()
        } catch (_: Exception) {
            requestFailed()
        }
    }

    private fun requestFailed() {
        toast(getApplication<Application>().getString(R.string.duplicates_request_failed))
        finish()
    }

    internal fun requestShown() { request = null }

    internal fun answered(accepted: Boolean) {
        val removed = removing.firstOrNull().orEmpty()
        val restored = restoring.firstOrNull().orEmpty()
        // The process was restarted behind Android's question: the new search shows what is left.
        if (removed.isEmpty() && restored.isEmpty()) return
        viewModelScope.launch {
            if (accepted) {
                if (removed.isNotEmpty()) DuplicateAudioFiles.onBinned(getApplication(), removed)
                else DuplicateAudioFiles.onRestored(getApplication(), restored)
                handled += removed.size + restored.size
            }
            val restores = restored.isNotEmpty()
            removing = removing.drop(1)
            restoring = restoring.drop(1)
            if (accepted && (removing.isNotEmpty() || restoring.isNotEmpty())) return@launch next()
            if (handled > 0) toast(getApplication<Application>().getString(
                if (restores) R.string.duplicates_restored else R.string.duplicates_removed, handled))
            finish()
        }
    }

    private fun finish() {
        removing = emptyList()
        restoring = emptyList()
        if (handled == 0) return
        handled = 0
        search = null
        search()
    }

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

@Composable
internal fun DuplicatesList(state: DuplicatesState, onSelect: (List<String>, Boolean) -> Unit, onRemove: () -> Unit,
    onRestore: () -> Unit, onSearch: () -> Unit) {
    val context = LocalContext.current
    val found = state.found
    if (state.searching) return Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        Alignment.CenterHorizontally) {
        CircularProgressIndicator()
        Text(stringResource(R.string.duplicates_searching))
    }
    if (state.failed || found == null) return Message(stringResource(R.string.duplicates_failed), stringResource(R.string.duplicates_again), onSearch)

    val (certain, unsure) = remember(found) { found.partition { it.certain } }
    val selected = remember(found, state.selected) { found.filter { it.copy.uri in state.selected } }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        LazyColumn(
            modifier = Modifier.weight(1f).widthIn(max = 840.dp).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
        ) {
            item {
                Text(stringResource(if (found.isEmpty()) R.string.duplicates_none else R.string.duplicates_rule),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
            }
            copies(certain, R.string.duplicates_certain, R.string.duplicates_certain_help, state.selected, onSelect)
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
