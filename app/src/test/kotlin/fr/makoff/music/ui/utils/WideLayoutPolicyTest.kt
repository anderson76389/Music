package fr.makoff.music.ui.utils

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WideLayoutPolicyTest {
    @Test
    fun `header pane is reserved to unfolded displays`() {
        assertTrue(WideLayoutPolicy.useHeaderPane(724, 784))
        assertTrue(WideLayoutPolicy.useHeaderPane(784, 724))
        assertFalse("folded cover display", WideLayoutPolicy.useHeaderPane(360, 806))
        assertFalse("phone in landscape", WideLayoutPolicy.useHeaderPane(806, 360))
        assertFalse("half of the unfolded display", WideLayoutPolicy.useHeaderPane(360, 784))
    }

    @Test
    fun `header pane keeps room for its buttons and for the titles`() {
        fun width(available: Int) = with(WideLayoutPolicy) { Density(2f).headerPaneWidth(available * 2) / 2 }
        assertEquals(264, width(560))
        assertEquals(270, width(644))
        assertEquals(420, width(1000))
    }

    @Test
    fun `song grids show two columns next to the navigation rail`() {
        assertEquals(0.475f, WideLayoutPolicy.songColumnFraction(644.dp))
        assertEquals(0.9f, WideLayoutPolicy.songColumnFraction(411.dp))
    }

    @Test
    fun `mood buttons follow the width even in portrait`() {
        assertEquals(2, WideLayoutPolicy.moodColumns(360, isLandscape = false))
        assertEquals(3, WideLayoutPolicy.moodColumns(724, isLandscape = false))
        assertEquals(3, WideLayoutPolicy.moodColumns(640, isLandscape = true))
        assertEquals(4, WideLayoutPolicy.moodColumns(900, isLandscape = false))
    }

    @Test
    fun `player only grows once unfolded`() {
        assertEquals(1.2f, WideLayoutPolicy.playerScale(724, 784))
        assertEquals("folded", 1f, WideLayoutPolicy.playerScale(360, 806))
        assertEquals("phone in landscape", 1f, WideLayoutPolicy.playerScale(806, 360))
    }

    @Test
    fun `artist photo leaves room for the songs once unfolded`() {
        assertTrue(WideLayoutPolicy.artistImageHeight(724.dp, 784) < 784.dp * 0.6f)
    }
}
