/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package fr.makoff.music.ui.screens

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import fr.makoff.music.R

private enum class HistoryTab(@StringRes val label: Int) {
    HISTORY(R.string.history),
    STATS(R.string.stats),
}

@Composable
fun HistoryAndStatsScreen(navController: NavController) {
    var selected by rememberSaveable { mutableStateOf(HistoryTab.HISTORY) }
    val stateHolder = rememberSaveableStateHolder()
    val tabs: @Composable () -> Unit = {
        HistoryTabs(selected = selected, onSelect = { selected = it })
    }

    stateHolder.SaveableStateProvider(selected) {
        when (selected) {
            HistoryTab.HISTORY -> HistoryScreen(navController, tabs)
            HistoryTab.STATS -> StatsScreen(navController, tabs)
        }
    }
}

@Composable
private fun HistoryTabs(
    selected: HistoryTab,
    onSelect: (HistoryTab) -> Unit,
) {
    SingleChoiceSegmentedButtonRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        HistoryTab.entries.forEachIndexed { index, tab ->
            SegmentedButton(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                shape = SegmentedButtonDefaults.itemShape(index, HistoryTab.entries.size),
            ) {
                Text(stringResource(tab.label))
            }
        }
    }
}
