package fr.makoff.music.downloads

import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.text.format.DateFormat
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fr.makoff.music.R
import fr.makoff.music.ui.component.Material3SettingsGroup
import fr.makoff.music.ui.component.Material3SettingsItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

private val CookiesImport.message: Int
    get() = when (this) {
        CookiesImport.ADDED -> R.string.youtube_cookies_added
        CookiesImport.UNREADABLE -> R.string.youtube_cookies_unreadable
        CookiesImport.NOT_COOKIES -> R.string.youtube_cookies_invalid
        CookiesImport.NO_YOUTUBE -> R.string.youtube_cookies_no_youtube
        CookiesImport.SIGNED_OUT -> R.string.youtube_cookies_signed_out
        CookiesImport.EXPIRED -> R.string.youtube_cookies_expired
    }

@Composable
fun YouTubeCookiesSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by YouTubeCookiesFile.status.collectAsStateWithLifecycle()
    var showTutorial by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { YouTubeCookiesFile.load(context) } }

    fun report(result: CookiesImport) = Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { report(YouTubeCookiesFile.import(context, uri)) }
    }
    fun paste() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
        scope.launch {
            val result = YouTubeCookiesFile.import(context, text)
            // Other apps could read the account session as long as it stays there.
            if (result == CookiesImport.ADDED && Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip()
            report(result)
        }
    }

    val current = status
    Material3SettingsGroup(
        title = stringResource(R.string.youtube_cookies_title),
        items = buildList {
            add(Material3SettingsItem(
                icon = painterResource(if (current?.rejected == true) R.drawable.warning else R.drawable.lock),
                title = { Text(stringResource(if (current == null) R.string.youtube_cookies_choose else R.string.youtube_cookies_replace)) },
                description = {
                    Text(when {
                        current == null -> stringResource(R.string.youtube_cookies_none)
                        current.rejected -> stringResource(R.string.youtube_cookies_rejected)
                        else -> stringResource(R.string.youtube_cookies_active,
                            DateFormat.getMediumDateFormat(context).format(Date(current.addedAt)))
                    })
                },
                // File managers disagree on the type of a .txt file, so none is filtered out.
                onClick = { picker.launch(arrayOf("*/*")) },
            ))
            add(Material3SettingsItem(
                icon = painterResource(R.drawable.content_copy),
                title = { Text(stringResource(R.string.youtube_cookies_paste)) },
                onClick = ::paste,
            ))
            add(Material3SettingsItem(
                icon = painterResource(R.drawable.info),
                title = { Text(stringResource(R.string.youtube_cookies_tutorial)) },
                trailingContent = {
                    Icon(painterResource(if (showTutorial) R.drawable.expand_less else R.drawable.expand_more), contentDescription = null)
                },
                onClick = { showTutorial = !showTutorial },
            ))
            if (showTutorial) add(Material3SettingsItem(
                title = { Text(stringResource(R.string.youtube_cookies_tutorial_text), style = MaterialTheme.typography.bodyMedium) },
            ))
            if (current != null) add(Material3SettingsItem(
                icon = painterResource(R.drawable.delete),
                title = { Text(stringResource(R.string.youtube_cookies_delete)) },
                onClick = { confirmDelete = true },
            ))
        },
    )

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text(stringResource(R.string.youtube_cookies_delete)) },
        text = { Text(stringResource(R.string.youtube_cookies_delete_confirm)) },
        confirmButton = {
            TextButton(onClick = {
                confirmDelete = false
                scope.launch {
                    val deleted = withContext(Dispatchers.IO) { YouTubeCookiesFile.delete(context) }
                    Toast.makeText(context, if (deleted) R.string.youtube_cookies_deleted else R.string.youtube_cookies_delete_failed,
                        Toast.LENGTH_LONG).show()
                }
            }) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(android.R.string.cancel)) } },
    )
}
