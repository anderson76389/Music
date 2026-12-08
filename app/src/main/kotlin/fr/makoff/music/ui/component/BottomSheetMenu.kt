/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package fr.makoff.music.ui.component

import fr.makoff.music.ui.theme.LocalLiquidGlassEnabled
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetDefaults
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetState
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState as rememberMaterialBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

val LocalMenuState = compositionLocalOf { MenuState() }

// A confirmed action (e.g. pin or export) may finish after the menu closes.
// This scope belongs to the host, not the disposable sheet content.
internal val LocalMediaMenuActionScope = compositionLocalOf<kotlinx.coroutines.CoroutineScope?> { null }

@Stable
class MenuState(
    isVisible: Boolean = false,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    var isVisible by mutableStateOf(isVisible)
    var content by mutableStateOf(content)

    var openExpanded by mutableStateOf(false)
        private set

    var scrollActions by mutableStateOf(false)
        private set

    var openingId by mutableIntStateOf(0)
        private set

    fun showCollectionActions(content: @Composable ColumnScope.() -> Unit) =
        showMediaActions(content)

    fun showMediaActions(content: @Composable ColumnScope.() -> Unit) =
        present(content, expanded = true, scroll = true)

    fun showMediaActionsIf(enabled: Boolean, content: @Composable ColumnScope.() -> Unit) {
        if (enabled) showMediaActions(content) else show(content)
    }

    fun showExpanded(content: @Composable ColumnScope.() -> Unit) =
        present(content, expanded = true, scroll = false)

    fun show(content: @Composable ColumnScope.() -> Unit) =
        present(content, expanded = false, scroll = false)

    private fun present(content: @Composable ColumnScope.() -> Unit, expanded: Boolean, scroll: Boolean) {
        // Set the content and layout before making the modal visible. A new
        // media menu always gets a fresh sheet and fresh remembered item state.
        this.content = content
        openExpanded = expanded
        scrollActions = scroll
        openingId++
        isVisible = true
    }

    fun dismiss() {
        isVisible = false
        if (scrollActions) content = {}
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnimatedBottomSheet(
    isVisible: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberMaterialBottomSheetState(initialValue = SheetValue.Hidden),
    sheetMaxWidth: Dp = BottomSheetDefaults.SheetMaxWidth,
    shape: Shape = BottomSheetDefaults.ExpandedShape,
    containerColor: Color = BottomSheetDefaults.ContainerColor,
    contentColor: Color = contentColorFor(containerColor),
    tonalElevation: Dp = 0.dp,
    scrimColor: Color = BottomSheetDefaults.ScrimColor,
    dragHandle: @Composable (() -> Unit)? = { BottomSheetDefaults.DragHandle() },
    contentWindowInsets: @Composable () -> WindowInsets = { BottomSheetDefaults.modalWindowInsets },
    sheetGesturesEnabled: Boolean = true,
    properties: ModalBottomSheetProperties = ModalBottomSheetDefaults.properties,
    content: @Composable ColumnScope.() -> Unit,
) {
    var lastContent by remember { mutableStateOf(content) }

    LaunchedEffect(content) {
        if (isVisible) {
            lastContent = content
        }
    }

    LaunchedEffect(isVisible) {
        if (isVisible) {
            sheetState.show()
        } else {
            sheetState.hide()
        }
    }

    if (!sheetState.isVisible && !isVisible) {
        return
    }

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        // A ModalBottomSheet lives in a separate Android dialog window.
        // Haze/ChromeGlass cannot reliably sample the player behind that
        // window; applying it to the full modal produced a nearly black
        // empty area instead of the visible album artwork.
        // Keep the same rounded Material3 sheet, with a translucent surface.
        modifier = modifier,
        sheetState = sheetState,
        sheetMaxWidth = sheetMaxWidth,
        shape = shape,
        containerColor = if (LocalLiquidGlassEnabled.current)
            MaterialTheme.colorScheme.surface.copy(alpha = 0.90f) else containerColor,
        contentColor = contentColor,
        tonalElevation = tonalElevation,
        scrimColor = scrimColor,
        dragHandle = dragHandle,
        contentWindowInsets = contentWindowInsets,
        sheetGesturesEnabled = sheetGesturesEnabled,
        properties = properties,
        content = lastContent,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BottomSheetMenu(
    modifier: Modifier = Modifier,
    state: MenuState,
    background: Color = MaterialTheme.colorScheme.surface,
) {
    val focusManager = LocalFocusManager.current
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val actionScope = rememberCoroutineScope()
    // Unmount the modal immediately after dismissal. A hidden ModalBottomSheet
    // retained across opens can finish its previous hide animation AFTER the
    // next tap and close the newly reopened menu (observed in Android 11).
    // Every new open receives a fresh SheetState and freshly composed content.
    if (!state.isVisible) return
    if (state.scrollActions) {
        // A media menu is a bounded, independently scrollable list. The
        // Material modal owns its animation; don't race a second show() call.
        key(state.openingId) {
            val currentOpening = state.openingId
            val mediaSheetState = rememberMaterialBottomSheetState(
                initialValue = SheetValue.Hidden,
                enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
            )
            ModalBottomSheet(
                onDismissRequest = {
                    if (state.openingId == currentOpening) {
                        focusManager.clearFocus()
                        state.dismiss()
                    }
                },
                modifier = modifier,
                sheetState = mediaSheetState,
                sheetGesturesEnabled = false,
                containerColor = if (LocalLiquidGlassEnabled.current)
                    MaterialTheme.colorScheme.surface.copy(alpha = 0.90f) else background,
                contentColor = MaterialTheme.colorScheme.onSurface,
                tonalElevation = 0.dp,
                scrimColor = Color.Black.copy(alpha = 0.18f),
                dragHandle = {
                    androidx.compose.material3.IconButton(onClick = state::dismiss) {
                        androidx.compose.material3.Icon(
                            androidx.compose.ui.res.painterResource(fr.makoff.music.R.drawable.close),
                            androidx.compose.ui.res.stringResource(fr.makoff.music.R.string.dismiss),
                        )
                    }
                },
            ) {
                CompositionLocalProvider(LocalMediaMenuActionScope provides actionScope) {
                    Column(
                        Modifier.fillMaxWidth()
                            .heightIn(max = screenHeight * 0.90f)
                            .padding(horizontal = 20.dp),
                    ) {
                        state.content(this)
                    }
                }
            }
        }
        return
    }
    val sheetState = if (state.openExpanded) {
        rememberMaterialBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
    } else {
        rememberMaterialBottomSheetState(initialValue = SheetValue.Hidden)
    }

    AnimatedBottomSheet(
        isVisible = state.isVisible,
        onDismissRequest = {
            focusManager.clearFocus()
            state.isVisible = false
        },
        sheetState = sheetState,
        sheetGesturesEnabled = !state.scrollActions,
        containerColor = background,
        contentColor = MaterialTheme.colorScheme.onSurface,
        // Keep the player and its artwork visibly present behind the menu.
        scrimColor = Color.Black.copy(alpha = 0.18f),
        dragHandle = {
            if (state.scrollActions) {
                androidx.compose.material3.IconButton(onClick = state::dismiss) {
                    androidx.compose.material3.Icon(
                        androidx.compose.ui.res.painterResource(fr.makoff.music.R.drawable.close),
                        androidx.compose.ui.res.stringResource(fr.makoff.music.R.string.dismiss),
                    )
                }
            } else Box(
                modifier = Modifier
                    .padding(vertical = 12.dp)
                    .size(width = 40.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
            )
        },
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (state.openExpanded) Modifier else Modifier.heightIn(max = screenHeight * 0.78f))
                .padding(horizontal = 20.dp)
        ) {
            state.content(this)
        }
    }
}
