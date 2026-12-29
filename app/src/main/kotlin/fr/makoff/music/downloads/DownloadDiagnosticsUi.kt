package fr.makoff.music.downloads

import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fr.makoff.music.R
import fr.makoff.music.ui.component.Material3SettingsGroup
import fr.makoff.music.ui.component.Material3SettingsItem
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

private const val PAGE = 20

private enum class AttemptFilter(@param:StringRes val label: Int, val outcome: DownloadOutcome?) {
    ALL(R.string.download_diag_filter_all, null),
    SUCCEEDED(R.string.download_diag_succeeded, DownloadOutcome.SUCCESS),
    FAILED(R.string.download_diag_failed, DownloadOutcome.FAILED),
}

@Composable
fun DownloadDiagnosticsContent() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val history by DownloadDiagnostics.attempts.collectAsStateWithLifecycle()
    val downloads by remember { FolderAudioDownloads.downloadUtil(context).downloads }.collectAsStateWithLifecycle()
    val stored = remember(downloads) { storedAudio(downloads.values) }
    var checks by remember { mutableStateOf(emptyList<DownloadCheck>()) }
    var testing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        DownloadDiagnostics.load(context)
        checks = runDownloadChecks(context, full = false)
    }
    fun retry(targets: List<DownloadAttempt>) {
        scope.launch {
            val started = targets.count { retryDownload(context, it) }
            val message = if (started > 0) context.getString(R.string.download_diag_retry_done, started)
                else context.getString(R.string.download_diag_retry_none)
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }
    DiagnosticsList(
        attempts = history.orEmpty(),
        stored = stored,
        checks = checks,
        testing = testing,
        onTest = {
            testing = true
            scope.launch {
                try {
                    checks = runDownloadChecks(context, full = true)
                } finally { testing = false }
            }
        },
        onRetry = ::retry,
        onClear = { scope.launch { DownloadDiagnostics.clear(context) } },
    )
}

@Composable
internal fun DiagnosticsList(attempts: List<DownloadAttempt>, stored: List<StoredAudio>, checks: List<DownloadCheck>, testing: Boolean,
    onTest: () -> Unit, onRetry: (List<DownloadAttempt>) -> Unit, onClear: () -> Unit) {
    val context = LocalContext.current
    val stats = remember(attempts) { downloadStats(attempts) }
    var filter by rememberSaveable { mutableStateOf(AttemptFilter.ALL) }
    var shown by rememberSaveable { mutableIntStateOf(PAGE) }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val filtered = remember(attempts, filter) { attempts.filter { filter.outcome == null || it.outcome == filter.outcome } }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 840.dp).fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { SectionTitle(R.string.download_diag_summary) }
            item { Summary(stats) }
            if (stats.retryable.isNotEmpty()) item {
                FilledTonalButton(onClick = { onRetry(stats.retryable) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.download_diag_retry_all, stats.retryable.size))
                }
            }

            if (stats.causes.isNotEmpty()) {
                item { SectionTitle(R.string.download_diag_causes) }
                items(stats.causes) { (cause, count) ->
                    Panel {
                        Text(stringResource(R.string.download_diag_cause_count, stringResource(cause.label), count),
                            style = MaterialTheme.typography.titleSmall)
                        LinearProgressIndicator(progress = { count.toFloat() / stats.failed }, color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                        Text(stringResource(cause.advice), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            item { SectionTitle(R.string.download_diag_stored) }
            item { StoredFiles(stored) }

            item {
                Material3SettingsGroup(
                    title = stringResource(R.string.download_diag_checks),
                    items = checks.map { check ->
                        Material3SettingsItem(
                            leadingContent = { CheckIcon(check.level) },
                            title = { Text(stringResource(check.label)) },
                            description = { Text(check.detail) },
                        )
                    } + Material3SettingsItem(
                        icon = painterResource(R.drawable.refresh),
                        title = { Text(stringResource(if (testing) R.string.download_diag_running else R.string.download_diag_run)) },
                        description = { Text(stringResource(R.string.download_diag_run_description)) },
                        enabled = !testing,
                        onClick = onTest,
                    ),
                )
            }

            item { SectionTitle(R.string.download_diag_attempts) }
            item {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    AttemptFilter.entries.forEachIndexed { index, entry ->
                        SegmentedButton(
                            selected = entry == filter,
                            onClick = { filter = entry; shown = PAGE },
                            shape = SegmentedButtonDefaults.itemShape(index, AttemptFilter.entries.size),
                        ) { Text(stringResource(entry.label), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
            if (filtered.isEmpty()) item {
                Text(stringResource(R.string.download_diag_empty_filter), textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().padding(16.dp))
            }
            items(filtered.take(shown)) { attempt ->
                val key = "${attempt.songId}:${attempt.finishedAt}"
                AttemptRow(attempt, expanded = opened == key, onToggle = { opened = if (opened == key) null else key },
                    onRetry = { onRetry(listOf(attempt)) })
            }
            if (filtered.size > shown) item {
                TextButton(onClick = { shown += PAGE }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.download_diag_more))
                }
            }

            item {
                Material3SettingsGroup(items = listOf(
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.share),
                        title = { Text(stringResource(R.string.download_diag_share)) },
                        onClick = { shareReport(context, downloadReport(context, stats, stored, checks, attempts)) },
                    ),
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.delete),
                        title = { Text(stringResource(R.string.download_diag_clear)) },
                        description = { Text(stringResource(R.string.download_diag_reset_note)) },
                        enabled = attempts.isNotEmpty(),
                        onClick = { confirmClear = true },
                    ),
                ))
            }
        }
    }

    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text(stringResource(R.string.download_diag_clear)) },
        text = { Text(stringResource(R.string.download_diag_clear_message)) },
        confirmButton = {
            TextButton(onClick = {
                confirmClear = false
                onClear()
            }) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@Composable
private fun SectionTitle(@StringRes title: Int) {
    Text(stringResource(title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 16.dp))
}

@Composable
private fun Panel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)).padding(16.dp)) { content() }
}

@Composable
private fun Summary(stats: DownloadStats) {
    val context = LocalContext.current
    Panel {
        Row(Modifier.fillMaxWidth()) {
            Figure(stats.succeeded, R.string.download_diag_succeeded, Modifier.weight(1f))
            Figure(stats.failed, R.string.download_diag_failed, Modifier.weight(1f))
            Figure(stats.cancelled, R.string.download_diag_cancelled, Modifier.weight(1f))
        }
        val percent = stats.successPercent
        if (percent != null) LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp))
        val lines = listOfNotNull(
            if (percent == null) stringResource(R.string.download_diag_no_result) else stringResource(R.string.download_diag_success_rate, percent),
            stats.averageBytes.takeIf { it > 0 }?.let { stringResource(R.string.download_diag_average, Formatter.formatShortFileSize(context, it)) },
            stats.averageTransferMs.takeIf { it > 0 }?.let { stringResource(R.string.download_diag_average_time, shortDuration(it)) },
        )
        lines.forEach {
            Text(it, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 2.dp))
        }
    }
}

@Composable
private fun Figure(value: Int, @StringRes label: Int, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value.toString(), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun StoredFiles(stored: List<StoredAudio>) {
    val context = LocalContext.current
    fun size(files: List<StoredAudio>) = Formatter.formatShortFileSize(context, files.sumOf { it.bytes })
    val (inFolder, inApp) = remember(stored) { stored.partition { it.exported } }
    val formats = remember(stored) { stored.groupBy { it.format }.toList().sortedByDescending { (_, files) -> files.sumOf { it.bytes } } }
    val biggest = remember(stored) { stored.sortedByDescending { it.bytes }.take(5) }
    Panel {
        Text(stringResource(R.string.download_diag_stored_total, stored.size, size(stored)), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.download_diag_stored_folder, inFolder.size, size(inFolder)), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.download_diag_stored_app, inApp.size, size(inApp)), style = MaterialTheme.typography.bodyMedium)
        if (stored.isNotEmpty()) {
            Column(Modifier.padding(top = 12.dp)) {
                formats.forEach { (format, files) -> Detail(format, "${files.size} · ${size(files)}") }
            }
            Text(stringResource(R.string.download_diag_biggest), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
            biggest.forEach { Detail(it.title, Formatter.formatShortFileSize(context, it.bytes)) }
        }
    }
}

@Composable
private fun CheckIcon(level: CheckLevel) {
    val (icon, color) = when (level) {
        CheckLevel.OK -> R.drawable.check to MaterialTheme.colorScheme.primary
        CheckLevel.WARNING -> R.drawable.warning to MaterialTheme.colorScheme.tertiary
        CheckLevel.ERROR -> R.drawable.error to MaterialTheme.colorScheme.error
    }
    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { Icon(painterResource(icon), contentDescription = null, tint = color) }
}

@Composable
private fun Detail(name: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Text(name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 12.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End, modifier = Modifier.widthIn(max = 220.dp))
    }
}

@Composable
private fun AttemptRow(attempt: DownloadAttempt, expanded: Boolean, onToggle: () -> Unit, onRetry: () -> Unit) {
    val context = LocalContext.current
    val size = attempt.bytes.takeIf { it > 0 }?.let { Formatter.formatShortFileSize(context, it) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))) {
        Row(
            Modifier.fillMaxWidth().clickable(
                onClickLabel = stringResource(if (expanded) R.string.download_diag_hide_details else R.string.download_diag_show_details),
                onClick = onToggle,
            ).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CheckIcon(when (attempt.outcome) {
                DownloadOutcome.SUCCESS -> CheckLevel.OK
                DownloadOutcome.CANCELLED -> CheckLevel.WARNING
                DownloadOutcome.FAILED -> CheckLevel.ERROR
            })
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(attempt.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(when (attempt.outcome) {
                    DownloadOutcome.SUCCESS -> listOfNotNull(size, containerName(attempt)).joinToString(" · ")
                        .ifEmpty { stringResource(R.string.download_diag_succeeded) }
                    DownloadOutcome.CANCELLED -> stringResource(R.string.download_diag_cancelled)
                    DownloadOutcome.FAILED -> stringResource((attempt.cause ?: DownloadFailureCause.UNKNOWN).label)
                }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(painterResource(if (expanded) R.drawable.expand_less else R.drawable.expand_more), contentDescription = null)
        }
        if (expanded) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
            val date = remember(attempt.finishedAt) {
                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(attempt.finishedAt))
            }
            Detail(stringResource(R.string.download_diag_field_date), date)
            size?.let { Detail(stringResource(R.string.download_diag_field_size), it) }
            containerName(attempt)?.let { Detail(stringResource(R.string.download_diag_field_format), it) }
            audioQualityText(attempt)?.let { Detail(stringResource(R.string.download_diag_field_quality), it) }
            if (attempt.transferMs > 0) Detail(stringResource(R.string.download_diag_field_time), shortDuration(attempt.transferMs))
            if (attempt.tries > 0) Detail(stringResource(R.string.download_diag_field_tries), attempt.tries.toString())
            attempt.engine?.let { Detail(stringResource(R.string.download_diag_field_engine), stringResource(it.label)) }
            if (attempt.outcome == DownloadOutcome.SUCCESS && (!attempt.exported || attempt.folders.isNotEmpty()))
                Detail(stringResource(R.string.download_diag_field_place),
                    if (attempt.exported) attempt.folders.joinToString(" / ") else stringResource(R.string.download_diag_place_app))
            attempt.stage?.let { Detail(stringResource(R.string.download_diag_field_stage), stringResource(it.label)) }
            if (attempt.outcome == DownloadOutcome.FAILED) {
                val cause = attempt.cause ?: DownloadFailureCause.UNKNOWN
                Text(stringResource(cause.advice), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
                if (cause.worthRetrying) FilledTonalButton(onClick = onRetry, modifier = Modifier.padding(top = 8.dp)) {
                    Text(stringResource(R.string.download_diag_retry))
                }
            }
        }
    }
}

internal fun containerName(attempt: DownloadAttempt): String? = when (attempt.mime?.lowercase()) {
    null -> attempt.format?.name
    "audio/mp4", "audio/mp4a-latm" -> "M4A (AAC)"
    "audio/ogg", "audio/opus" -> "Opus"
    else -> attempt.mime.substringAfter('/').uppercase()
}

internal fun audioQualityText(attempt: DownloadAttempt): String? = listOfNotNull(
    attempt.bitrate.takeIf { it > 0 }?.let { "${(it + 500) / 1000} kbit/s" },
    attempt.sampleRate.takeIf { it > 0 }?.let { "%.1f kHz".format(it / 1000.0) },
).joinToString(" · ").ifEmpty { null }

private fun shareReport(context: Context, report: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
    context.startActivity(Intent.createChooser(send, null))
}
