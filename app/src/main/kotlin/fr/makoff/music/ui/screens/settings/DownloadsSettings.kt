package fr.makoff.music.ui.screens.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import fr.makoff.music.LocalPlayerAwareWindowInsets
import fr.makoff.music.R
import fr.makoff.music.downloads.DownloadDiagnosticsContent
import fr.makoff.music.downloads.FolderAudioHistory
import fr.makoff.music.downloads.YouTubeCookiesSection
import fr.makoff.music.ui.component.IconButton
import fr.makoff.music.ui.utils.backToMain

private val tabs = listOf(R.string.download_diag_tab_downloads, R.string.download_diag_tab_diagnostics)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsSettings(navController: NavController) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val stateHolder = rememberSaveableStateHolder()
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
        TopAppBar(title = { Text(stringResource(R.string.download_settings)) }, navigationIcon = {
            IconButton(onClick = navController::navigateUp, onLongClick = navController::backToMain) {
                Icon(painterResource(R.drawable.arrow_back), contentDescription = null)
            }
        })
        },
    ) { innerPadding ->
    Column(Modifier.padding(innerPadding).windowInsetsPadding(LocalPlayerAwareWindowInsets.current.only(
        WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            tabs.forEachIndexed { index, label ->
                SegmentedButton(selected = index == tab, onClick = { tab = index },
                    shape = SegmentedButtonDefaults.itemShape(index, tabs.size)) { Text(stringResource(label)) }
            }
        }
        stateHolder.SaveableStateProvider(tab) {
            if (tab == 0) Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                YouTubeCookiesSection()
                FolderAudioHistory()
            } else DownloadDiagnosticsContent()
        }
    }
    }
}
