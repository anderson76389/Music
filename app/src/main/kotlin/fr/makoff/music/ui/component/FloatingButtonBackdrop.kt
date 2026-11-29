package fr.makoff.music.ui.component

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.FloatingActionButtonElevation
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import fr.makoff.music.ui.theme.LocalLiquidGlassEnabled
import fr.makoff.music.ui.theme.liquidGlass

// Only the list behind the floating controls belongs to this capture.
@Composable
internal fun rememberFloatingButtonBackdrop(): HazeState? =
    if (LocalLiquidGlassEnabled.current) remember { HazeState() } else null

internal fun Modifier.floatingButtonSource(backdrop: HazeState?): Modifier =
    if (backdrop == null) this else hazeSource(backdrop)

@Composable
internal fun FloatingMusicButton(
    backdrop: HazeState?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(16.dp),
    containerColor: Color = FloatingActionButtonDefaults.containerColor,
    contentColor: Color = contentColorFor(containerColor),
    elevation: FloatingActionButtonElevation = FloatingActionButtonDefaults.elevation(),
    content: @Composable () -> Unit,
) {
    FloatingActionButton(
        onClick = onClick,
        modifier = if (backdrop == null) modifier else modifier.liquidGlass(
            shape = shape, chrome = true, showBorder = false, source = backdrop,
        ),
        shape = shape,
        containerColor = if (backdrop == null) containerColor else Color.Transparent,
        contentColor = if (backdrop == null) contentColor else MaterialTheme.colorScheme.onSurface,
        elevation = if (backdrop == null) elevation else FloatingActionButtonDefaults.elevation(0.dp, 0.dp, 0.dp, 0.dp),
        content = content,
    )
}
