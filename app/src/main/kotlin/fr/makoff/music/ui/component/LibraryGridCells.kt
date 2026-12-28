/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package fr.makoff.music.ui.component

import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import fr.makoff.music.constants.GridItemSize
import fr.makoff.music.constants.GridThumbnailHeight

private const val PHONE_COLUMNS = 3
private val PhoneMaxWidth = 480.dp
private val BigCellMinWidth = GridThumbnailHeight + 24.dp
private val SmallCellMinWidth = GridThumbnailHeight - 24.dp

fun libraryGridCells(size: GridItemSize): GridCells =
    when (size) {
        GridItemSize.BIG -> GridCells.Adaptive(BigCellMinWidth)
        GridItemSize.SMALL -> SmallGridCells
    }

/** Three cells per row at any phone width; wider windows fit as many as they can. */
private object SmallGridCells : GridCells {
    private val phone = GridCells.Fixed(PHONE_COLUMNS)
    private val wide = GridCells.Adaptive(SmallCellMinWidth)

    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val cells = if (availableSize.toDp() < PhoneMaxWidth) phone else wide
        return with(cells) { calculateCrossAxisCellSizes(availableSize, spacing) }
    }
}
