/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package fr.makoff.music.ui.component

import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import fr.makoff.music.R
import fr.makoff.music.constants.GridItemSize
import fr.makoff.music.constants.GridItemsSizeKey
import fr.makoff.music.constants.LibraryViewType
import fr.makoff.music.utils.rememberEnumPreference

/** Cycles through list, three per row and two per row. The grid size is shared with Appearance settings. */
@Composable
fun LibraryViewTypeButton(
    viewType: LibraryViewType,
    onViewTypeChange: (LibraryViewType) -> Unit,
    modifier: Modifier = Modifier,
) {
    var gridItemSize by rememberEnumPreference(GridItemsSizeKey, GridItemSize.SMALL)
    val (nextType, nextSize) = nextLibraryLayout(viewType, gridItemSize)

    IconButton(
        onClick = {
            if (nextSize != gridItemSize) gridItemSize = nextSize
            if (nextType != viewType) onViewTypeChange(nextType)
        },
        modifier = modifier,
    ) {
        Icon(
            painter =
                painterResource(
                    when {
                        viewType == LibraryViewType.LIST -> R.drawable.list
                        gridItemSize == GridItemSize.SMALL -> R.drawable.grid_view_small
                        else -> R.drawable.grid_view
                    },
                ),
            contentDescription =
                stringResource(
                    when (nextType) {
                        LibraryViewType.LIST -> R.string.switch_to_list_view
                        LibraryViewType.GRID -> R.string.switch_to_grid_view
                    },
                ),
        )
    }
}

internal fun nextLibraryLayout(
    viewType: LibraryViewType,
    size: GridItemSize,
): Pair<LibraryViewType, GridItemSize> =
    when {
        viewType == LibraryViewType.LIST -> LibraryViewType.GRID to GridItemSize.SMALL
        size == GridItemSize.SMALL -> LibraryViewType.GRID to GridItemSize.BIG
        else -> LibraryViewType.LIST to size
    }
