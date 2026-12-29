package fr.makoff.music.ui.component

import androidx.compose.ui.unit.Density
import fr.makoff.music.constants.GridItemSize
import fr.makoff.music.constants.LibraryViewType
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryGridCellsTest {
    private fun columns(size: GridItemSize, widthDp: Int): Int {
        val density = Density(2f)
        return with(libraryGridCells(size)) {
            density.calculateCrossAxisCellSizes(availableSize = widthDp * 2, spacing = 0).size
        }
    }

    @Test
    fun `small grid shows three cells on every phone width`() {
        listOf(300, 320, 360, 411, 432, 479).forEach { width ->
            assertEquals("$width dp", 3, columns(GridItemSize.SMALL, width))
        }
    }

    @Test
    fun `small grid uses the extra room of wide windows`() {
        assertEquals(5, columns(GridItemSize.SMALL, 600))
        assertEquals(7, columns(GridItemSize.SMALL, 800))
    }

    @Test
    fun `big grid keeps two cells on phones`() {
        listOf(300, 320, 360, 411, 479).forEach { width ->
            assertEquals("$width dp", 2, columns(GridItemSize.BIG, width))
        }
    }

    @Test
    fun `layout button cycles through list, three and two per row`() {
        val three = nextLibraryLayout(LibraryViewType.LIST, GridItemSize.BIG)
        assertEquals(LibraryViewType.GRID to GridItemSize.SMALL, three)
        val two = nextLibraryLayout(three.first, three.second)
        assertEquals(LibraryViewType.GRID to GridItemSize.BIG, two)
        assertEquals(LibraryViewType.LIST, nextLibraryLayout(two.first, two.second).first)
    }
}
