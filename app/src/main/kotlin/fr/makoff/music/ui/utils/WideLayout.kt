package fr.makoff.music.ui.utils

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fr.makoff.music.LocalPlayerAwareWindowInsets
import kotlin.math.roundToInt

/**
 * Layout choices for unfolded foldables and tablets. They only depend on the
 * window size: the near-square inner display of a foldable reports PORTRAIT.
 */
internal object WideLayoutPolicy {
    private val HeaderPaneMinWidth = 264.dp
    private const val HEADER_PANE_FRACTION = 0.42f

    fun isUnfolded(widthDp: Int, heightDp: Int): Boolean = widthDp >= 600 && heightDp >= 560

    /** Cover and actions stay on the left while the titles scroll on the right. */
    fun useHeaderPane(widthDp: Int, heightDp: Int): Boolean = widthDp >= 640 && heightDp >= 560

    fun Density.headerPaneWidth(availableWidth: Int): Int =
        (availableWidth * HEADER_PANE_FRACTION).roundToInt()
            .coerceAtLeast(HeaderPaneMinWidth.roundToPx())
            .coerceAtMost(availableWidth)

    /** An unfolded display is held further away: grow the player with the room it has. */
    fun playerScale(widthDp: Int, heightDp: Int): Float =
        when {
            !isUnfolded(widthDp, heightDp) -> 1f
            widthDp >= 840 -> 1.35f
            widthDp >= 700 -> 1.2f
            else -> 1.1f
        }

    /** Share of the width taken by one column of a horizontally scrolling song grid. */
    fun songColumnFraction(availableWidth: Dp): Float = if (availableWidth >= 560.dp) 0.475f else 0.9f

    fun moodColumns(widthDp: Int, isLandscape: Boolean): Int =
        when {
            widthDp >= 840 -> 4
            widthDp >= 600 || isLandscape -> 3
            else -> 2
        }

    /** A square artist photo would push the name and buttons off an unfolded display. */
    fun artistImageHeight(widthDp: Dp, windowHeightDp: Int): Dp = minOf(widthDp, windowHeightDp.dp * 0.55f)
}

@Composable
fun isUnfoldedWindow(): Boolean {
    val configuration = LocalConfiguration.current
    return WideLayoutPolicy.isUnfolded(configuration.screenWidthDp, configuration.screenHeightDp)
}

@Composable
fun playerScale(): Float {
    val configuration = LocalConfiguration.current
    return WideLayoutPolicy.playerScale(configuration.screenWidthDp, configuration.screenHeightDp)
}

/** Enlarges icons, texts and touch targets alike, unlike a drawing scale which would blur them. */
@Composable
fun ScaledContent(scale: Float, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(density.density * scale, density.fontScale),
        content = content,
    )
}

/** Lets the content reach into the empty margins on both sides. */
fun Modifier.extendHorizontally(margin: Dp): Modifier =
    layout { measurable, constraints ->
        val extra = margin.roundToPx()
        val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = constraints.maxWidth + extra * 2))
        layout(constraints.maxWidth, placeable.height) { placeable.place(-extra, 0) }
    }

/** Draws a header over the neighbouring pane too, so that its centre is the centre of the screen. */
fun Modifier.spanPanes(widthRatio: Float): Modifier =
    layout { measurable, constraints ->
        val width = (constraints.maxWidth * widthRatio).roundToInt()
        val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
        layout(constraints.maxWidth, placeable.height) { placeable.placeRelative(0, 0) }
    }

@Composable
fun canShowHeaderPane(): Boolean {
    val configuration = LocalConfiguration.current
    return WideLayoutPolicy.useHeaderPane(configuration.screenWidthDp, configuration.screenHeightDp)
}

/** Fixed pane at the start of the screen; pair it with [besideHeaderPane] on the list. */
@Composable
fun HeaderPane(content: @Composable () -> Unit) {
    Box(
        Modifier
            .layout { measurable, constraints ->
                val width = with(WideLayoutPolicy) { headerPaneWidth(constraints.maxWidth) }
                val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
                layout(width, placeable.height) { placeable.placeRelative(0, 0) }
            }
            .fillMaxHeight()
            .verticalScroll(rememberScrollState())
            .padding(LocalPlayerAwareWindowInsets.current.asPaddingValues()),
    ) {
        content()
    }
}

/** The list keeps its first visible key, which would hide a header coming back above it. */
@Composable
fun KeepListTopWhenHeaderMoves(state: LazyListState, headerPane: Boolean) {
    val wasAtTop =
        remember(headerPane) {
            Snapshot.withoutReadObservation {
                state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0
            }
        }
    LaunchedEffect(headerPane) {
        if (wasAtTop) state.scrollToItem(0)
    }
}

/** Same list node folded and unfolded, so its scroll position survives the change. */
fun Modifier.besideHeaderPane(visible: Boolean): Modifier =
    if (!visible) {
        this
    } else {
        layout { measurable, constraints ->
            val start = with(WideLayoutPolicy) { headerPaneWidth(constraints.maxWidth) }
            val width = constraints.maxWidth - start
            val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
            layout(constraints.maxWidth, placeable.height) { placeable.placeRelative(start, 0) }
        }
    }
