/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package fr.makoff.music.ui.utils

import androidx.compose.foundation.lazy.LazyListState
// Keep the last direction while idle and always expose actions at the start.
fun LazyListState.isScrollingUp(): Boolean = !canScrollBackward || !lastScrolledForward
