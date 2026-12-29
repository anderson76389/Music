/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package fr.makoff.music.ui.component

import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fr.makoff.music.constants.GridItemSize
import fr.makoff.music.constants.GridThumbnailHeight

private val PhoneMaxWidth = 480.dp

fun libraryGridCells(size: GridItemSize): GridCells =
    when (size) {
        GridItemSize.BIG -> BigGridCells
        GridItemSize.SMALL -> SmallGridCells
    }

private val BigGridCells = PhoneFixedGridCells(phoneColumns = 2, wideMinWidth = GridThumbnailHeight + 24.dp)
private val SmallGridCells = PhoneFixedGridCells(phoneColumns = 3, wideMinWidth = GridThumbnailHeight - 24.dp)

/** A fixed number of cells per row at any phone width; wider windows fit as many as they can. */
private class PhoneFixedGridCells(phoneColumns: Int, wideMinWidth: Dp) : GridCells {
    private val phone = GridCells.Fixed(phoneColumns)
    private val wide = GridCells.Adaptive(wideMinWidth)

    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val cells = if (availableSize.toDp() < PhoneMaxWidth) phone else wide
        return with(cells) { calculateCrossAxisCellSizes(availableSize, spacing) }
    }
}
