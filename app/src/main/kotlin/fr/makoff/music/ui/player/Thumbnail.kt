/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package fr.makoff.music.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import fr.makoff.music.constants.ImmersiveArtworkKey
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import fr.makoff.music.LocalPlayerConnection
import fr.makoff.music.R
import fr.makoff.music.constants.CropAlbumArtKey
import fr.makoff.music.constants.HidePlayerThumbnailKey
import fr.makoff.music.constants.PlayerBackgroundStyle
import fr.makoff.music.constants.PlayerBackgroundStyleKey
import fr.makoff.music.constants.PlayerHorizontalPadding
import fr.makoff.music.ui.theme.LocalLiquidGlassEnabled
import fr.makoff.music.constants.SeekExtraSeconds
import fr.makoff.music.constants.SwipeThumbnailKey
import fr.makoff.music.constants.ThumbnailCornerRadius
import fr.makoff.music.ui.component.CastButton
import fr.makoff.music.ui.utils.resize
import fr.makoff.music.utils.rememberEnumPreference
import fr.makoff.music.utils.rememberPreference
import kotlinx.coroutines.delay

/**
 * Pre-calculated thumbnail dimensions to avoid repeated calculations during recomposition.
 * All values are computed once and cached.
 */
@Immutable
data class ThumbnailDimensions(
    val itemWidth: Dp,
    val containerSize: Dp,
    val thumbnailSize: Dp,
    val cornerRadius: Dp
)

/**
 * Cached media items data to prevent recalculation on every recomposition.
 */
@Immutable
data class MediaItemsData(
    val items: List<MediaItem>,
    val currentIndex: Int
)

internal val UnfoldedCoverPadding = 20.dp

/**
 * Calculate thumbnail dimensions once based on container size.
 * This function is marked as @Stable to indicate it produces stable results.
 * In landscape mode, uses the smaller dimension (height) to ensure square thumbnail fits.
 */
@Stable
private fun calculateThumbnailDimensions(
    containerWidth: Dp,
    containerHeight: Dp = containerWidth,
    horizontalPadding: Dp = PlayerHorizontalPadding,
    cornerRadius: Dp = ThumbnailCornerRadius,
    isLandscape: Boolean = false
): ThumbnailDimensions {
    // In landscape, use height as the constraining dimension for a square thumbnail
    val effectiveSize = if (isLandscape) {
        minOf(containerWidth, containerHeight) - (horizontalPadding * 2)
    } else {
        containerWidth - (horizontalPadding * 2)
    }
    return ThumbnailDimensions(
        itemWidth = containerWidth,
        containerSize = containerWidth,
        thumbnailSize = effectiveSize,
        cornerRadius = cornerRadius * 2
    )
}

/**
 * Get media items for the thumbnail carousel.
 * Calculates previous, current, and next items based on shuffle mode.
 */
@Stable
private fun getMediaItems(
    player: Player,
    swipeThumbnail: Boolean
): MediaItemsData {
    val timeline = player.currentTimeline
    val currentIndex = player.currentMediaItemIndex
    val shuffleModeEnabled = player.shuffleModeEnabled

    val currentMediaItem = try {
        player.currentMediaItem
    } catch (e: Exception) { null }

    val previousMediaItem = if (swipeThumbnail && !timeline.isEmpty) {
        val previousIndex = timeline.getPreviousWindowIndex(
            currentIndex,
            Player.REPEAT_MODE_OFF,
            shuffleModeEnabled
        )
        if (previousIndex != C.INDEX_UNSET) {
            try { player.getMediaItemAt(previousIndex) } catch (e: Exception) { null }
        } else null
    } else null

    val nextMediaItem = if (swipeThumbnail && !timeline.isEmpty) {
        val nextIndex = timeline.getNextWindowIndex(
            currentIndex,
            Player.REPEAT_MODE_OFF,
            shuffleModeEnabled
        )
        if (nextIndex != C.INDEX_UNSET) {
            try { player.getMediaItemAt(nextIndex) } catch (e: Exception) { null }
        } else null
    } else null

    val items = listOfNotNull(previousMediaItem, currentMediaItem, nextMediaItem)
    val currentMediaIndex = items.indexOf(currentMediaItem)

    return MediaItemsData(items, currentMediaIndex)
}

/**
 * Get text color based on player background style.
 * Computed once per background style change.
 */
@Stable
@Composable
private fun getTextColor(playerBackground: PlayerBackgroundStyle): Color {
    return when (playerBackground) {
        PlayerBackgroundStyle.DEFAULT -> MaterialTheme.colorScheme.onBackground
        PlayerBackgroundStyle.BLUR -> Color.White
        PlayerBackgroundStyle.GRADIENT -> Color.White
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Thumbnail(
    sliderPositionProvider: () -> Long?,
    modifier: Modifier = Modifier,
    isPlayerExpanded: () -> Boolean = { true },
    isLandscape: Boolean = false,
    showPlayerModeBar: Boolean = false,
) {
    val playerConnection = LocalPlayerConnection.current ?: return
    val context = LocalContext.current
    val layoutDirection = LocalLayoutDirection.current

    // Collect states
    val mediaMetadata by playerConnection.mediaMetadata.collectAsState()
    val error by playerConnection.error.collectAsState()
    val queueTitle by playerConnection.queueTitle.collectAsStateWithLifecycle()
    val canSkipPrevious by playerConnection.canSkipPrevious.collectAsStateWithLifecycle()
    val canSkipNext by playerConnection.canSkipNext.collectAsStateWithLifecycle()

    // Preferences - computed once
    val swipeThumbnailPref by rememberPreference(SwipeThumbnailKey, true)
    val swipeThumbnail = swipeThumbnailPref
    val hidePlayerThumbnail by rememberPreference(HidePlayerThumbnailKey, false)
    val immersiveArtwork by rememberPreference(ImmersiveArtworkKey, true)
    val cropAlbumArt by rememberPreference(CropAlbumArtKey, false)
    val selectedPlayerBackground by rememberEnumPreference(
        key = PlayerBackgroundStyleKey,
        defaultValue = PlayerBackgroundStyle.DEFAULT
    )

    val glass = LocalLiquidGlassEnabled.current
    val config = LocalConfiguration.current
    val unfoldedCanvas = config.screenWidthDp >= 600 && config.screenHeightDp >= 560
    val coverPadding = if (unfoldedCanvas && isLandscape) UnfoldedCoverPadding else PlayerHorizontalPadding
    val playerBackground = if (glass) PlayerBackgroundStyle.GRADIENT else selectedPlayerBackground

    // Pre-calculate text color based on background style
    val textBackgroundColor = getTextColor(playerBackground)

    // Calculate media items data - memoized
    val mediaItemsData by remember(
        playerConnection.player.currentMediaItemIndex,
        playerConnection.player.shuffleModeEnabled,
        swipeThumbnail,
        mediaMetadata
    ) {
        derivedStateOf {
            getMediaItems(playerConnection.player, swipeThumbnail)
        }
    }

    val mediaItems = mediaItemsData.items
    val currentMediaIndex = mediaItemsData.currentIndex

    // A freshly composed LazyGrid defaults to item 0 (the PREVIOUS song when
    // the carousel holds previous/current/next). The old side-effect jumped
    // to the middle only after its first draw: the exact stale-cover flash.
    // Give every track its own scroll state, already centered before layout.
    val thumbnailLazyGridState = key(mediaMetadata?.id) {
        rememberLazyGridState(initialFirstVisibleItemIndex = currentMediaIndex.coerceAtLeast(0))
    }

    // Snap behavior - created once per grid state
    val thumbnailSnapLayoutInfoProvider = remember(thumbnailLazyGridState) {
        ThumbnailSnapLayoutInfoProvider(
            lazyGridState = thumbnailLazyGridState,
            positionInLayout = { layoutSize, itemSize ->
                (layoutSize / 2f - itemSize / 2f)
            },
            velocityThreshold = 500f
        )
    }

    // Handle swipe to change song. The offset is observed outside composition,
    // otherwise every frame of a swipe would recompose the whole cover.
    val onCoverSettled by rememberUpdatedState<(Int) -> Unit>(
        { item ->
            if (swipeThumbnail && currentMediaIndex >= 0) {
                if (item > currentMediaIndex && canSkipNext) {
                    playerConnection.player.seekToNext()
                } else if (item < currentMediaIndex && canSkipPrevious) {
                    playerConnection.player.seekToPreviousMediaItem()
                }
            }
        },
    )
    LaunchedEffect(thumbnailLazyGridState) {
        snapshotFlow { thumbnailLazyGridState.firstVisibleItemScrollOffset }.collect { offset ->
            if (offset == 0 && thumbnailLazyGridState.isScrollInProgress) {
                onCoverSettled(thumbnailLazyGridState.firstVisibleItemIndex)
            }
        }
    }

    // Only one scroll owner. The previous pair of competing effects could
    // briefly re-center the OLD item while the new Media3 metadata arrived.
    // A skip jumps directly to the current slot; user-driven swipes retain
    // the grid's native smooth fling/snap behavior.
    LaunchedEffect(mediaMetadata?.id, currentMediaIndex) {
        if (currentMediaIndex >= 0 && currentMediaIndex < mediaItems.size &&
            !thumbnailLazyGridState.isScrollInProgress &&
            (currentMediaIndex != thumbnailLazyGridState.firstVisibleItemIndex ||
                thumbnailLazyGridState.firstVisibleItemScrollOffset != 0)
        ) {
            thumbnailLazyGridState.scrollToItem(currentMediaIndex)
        }
    }

    // Seek effect state
    var showSeekEffect by remember { mutableStateOf(false) }
    var seekDirection by remember { mutableStateOf("") }

    Box(
        modifier = modifier.then(
            if (unfoldedCanvas) Modifier
            else Modifier.graphicsLayer {
                // Avoid an extra full-screen GPU framebuffer on the large
                // foldable display. Small-screen drawing stays unchanged.
                compositingStrategy = CompositingStrategy.Offscreen
            },
        ),
    ) {
        // Error view
        AnimatedVisibility(
            visible = error != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .padding(32.dp)
                .align(Alignment.Center),
        ) {
            error?.let { playbackError ->
                PlaybackError(
                    error = playbackError,
                    retry = playerConnection.player::prepare,
                )
            }
        }

        // Main thumbnail view
        AnimatedVisibility(
            visible = error == null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .fillMaxSize()
                // PlayerArtworkSwitcher already owns the system-bar inset
                // whenever its unified top bar is visible.
                .then(if (!isLandscape && !showPlayerModeBar) Modifier.statusBarsPadding() else Modifier),
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = if (isLandscape) Arrangement.Center else Arrangement.Top
            ) {
                // Now Playing header - hide in landscape mode
                // Only render the legacy title when no external player
                // top bar is present (e.g. the sheet is collapsed). In the
                // expanded player the single shared toolbar owns this area.
                if (!isLandscape && !showPlayerModeBar) {
                    ThumbnailHeader(
                        queueTitle = queueTitle,
                        albumTitle = mediaMetadata?.album?.title,
                        textColor = textBackgroundColor
                    )
                }

                // Thumbnail content
                BoxWithConstraints(
                    contentAlignment = Alignment.Center,
                    modifier = if (isLandscape) {
                        Modifier.weight(1f, false)
                    } else if (showPlayerModeBar) {
                        // Fill only the space remaining below the header. A
                        // fillMaxSize child inside this Column would overflow
                        // by the header height and clip the cover on phones.
                        Modifier.weight(1f)
                    } else {
                        Modifier.fillMaxSize()
                    }
                ) {
                    // Calculate dimensions once per size change, considering landscape mode
                    val dimensions = remember(maxWidth, maxHeight, isLandscape, glass, showPlayerModeBar, coverPadding) {
                        val calculated = calculateThumbnailDimensions(
                            containerWidth = maxWidth,
                            containerHeight = maxHeight,
                            isLandscape = isLandscape,
                            horizontalPadding = coverPadding,
                            cornerRadius = if (glass) 6.dp else ThumbnailCornerRadius,
                        )
                        if (glass || showPlayerModeBar) {
                            // Keep the entire cover visible even on short
                            // devices, split screen and accessibility scaling.
                            calculated.copy(thumbnailSize = minOf(calculated.thumbnailSize, maxHeight).coerceAtLeast(1.dp))
                        } else {
                            calculated
                        }
                    }

                    // Remember the onSeek callback to prevent recomposition
                    val onSeekCallback = remember {
                        { direction: String, showEffect: Boolean ->
                            seekDirection = direction
                            showSeekEffect = showEffect
                        }
                    }

                    // Derive scroll enabled state to prevent unnecessary recomposition
                    val isScrollEnabled by remember(swipeThumbnail) {
                        derivedStateOf { swipeThumbnail && isPlayerExpanded() }
                    }

                    key(mediaMetadata?.id) {
                    LazyHorizontalGrid(
                        state = thumbnailLazyGridState,
                        rows = GridCells.Fixed(1),
                        flingBehavior = rememberSnapFlingBehavior(thumbnailSnapLayoutInfoProvider),
                        userScrollEnabled = isScrollEnabled,
                        modifier = if (isLandscape) {
                            Modifier.size(dimensions.thumbnailSize + (coverPadding * 2))
                        } else {
                            Modifier.fillMaxSize()
                        }
                    ) {
                        itemsIndexed(
                            items = mediaItems,
                            key = { index, item ->
                                thumbnailArtworkKey(mediaMetadata?.id, index, item.mediaId)
                            },
                        ) { _, item ->
                            ThumbnailItem(
                                item = item,
                                dimensions = dimensions,
                                hidePlayerThumbnail = hidePlayerThumbnail,
                                immersive = immersiveArtwork && !isLandscape && !hidePlayerThumbnail,
                                cropAlbumArt = cropAlbumArt,
                                textBackgroundColor = textBackgroundColor,
                                layoutDirection = layoutDirection,
                                onSeek = onSeekCallback,
                                playerConnection = playerConnection,
                                context = context,
                                isLandscape = isLandscape,
                                currentMediaId = mediaMetadata?.id,
                                currentMediaThumbnail = mediaMetadata?.thumbnailUrl,
                                showArtworkCastButton = !showPlayerModeBar,
                            )
                        }
                    }
                    }
                }
            }
        }

        // Seek effect
        LaunchedEffect(showSeekEffect) {
            if (showSeekEffect) {
                delay(1000)
                showSeekEffect = false
            }
        }

        AnimatedVisibility(
            visible = showSeekEffect,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            SeekEffectOverlay(seekDirection = seekDirection)
        }
    }
}

/**
 * Header component showing "Now Playing" and queue/album title.
 */
@Composable
private fun ThumbnailHeader(
    queueTitle: String?,
    albumTitle: String?,
    textColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 48.dp)
        ) {
            Text(
                text = stringResource(R.string.now_playing),
                style = MaterialTheme.typography.titleMedium,
                color = textColor
            )
            val playingFrom = queueTitle ?: albumTitle
            if (!playingFrom.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = playingFrom,
                    style = MaterialTheme.typography.titleMedium,
                    color = textColor.copy(alpha = 0.8f),
                    maxLines = 1,
                    modifier = Modifier.basicMarquee()
                )
            }
        }
    }
}

/**
 * Include the currently playing song in each carousel key. Compose LazyGrid
 * otherwise anchors the previously centered item by ID when it moves to the
 * "previous" slot, briefly flashing its cover before scrollToItem runs.
 * The index also keeps repeated occurrences of the same queue item distinct.
 */
internal fun thumbnailArtworkKey(activeTrackId: String?, position: Int, itemId: String): String =
    "${activeTrackId.orEmpty()}:${position}:${itemId}"

/**
 * Individual thumbnail item in the carousel.
 */
@Composable
private fun ThumbnailItem(
    item: MediaItem,
    dimensions: ThumbnailDimensions,
    hidePlayerThumbnail: Boolean,
    immersive: Boolean,
    cropAlbumArt: Boolean,
    textBackgroundColor: Color,
    layoutDirection: LayoutDirection,
    onSeek: (String, Boolean) -> Unit,
    playerConnection: fr.makoff.music.playback.PlayerConnection,
    context: android.content.Context,
    isLandscape: Boolean = false,
    currentMediaId: String? = null,
    currentMediaThumbnail: String? = null,
    showArtworkCastButton: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val incrementalSeekSkipEnabled by rememberPreference(SeekExtraSeconds, defaultValue = false)
    val config = LocalConfiguration.current
    val unfoldedCanvas = config.screenWidthDp >= 600 && config.screenHeightDp >= 560
    val coverPadding = if (unfoldedCanvas && isLandscape) UnfoldedCoverPadding else PlayerHorizontalPadding
    var skipMultiplier by remember { mutableIntStateOf(1) }
    var lastTapTime by remember { mutableLongStateOf(0L) }
    val coverToggleLabel = stringResource(R.string.player_cover_toggle)

    Box(
        modifier = modifier
            .then(
                if (isLandscape) {
                    Modifier.size(dimensions.thumbnailSize + (coverPadding * 2))
                } else {
                    Modifier
                        .width(dimensions.itemWidth)
                        .fillMaxSize()
                }
            )
            .padding(horizontal = if (immersive) 0.dp else coverPadding)
            .then(
                if (unfoldedCanvas) Modifier
                else Modifier.graphicsLayer {
                    compositingStrategy = CompositingStrategy.Offscreen
                },
            )
            .pointerInput(item.mediaId, incrementalSeekSkipEnabled, layoutDirection) {
                detectTapGestures(
                    onTap = {
                        if (item.mediaId == playerConnection.player.currentMediaItem?.mediaId) {
                            playerConnection.togglePlayPause()
                        }
                    },
                    onDoubleTap = { offset ->


                        val currentPosition = playerConnection.player.currentPosition
                        val duration = playerConnection.player.duration

                        val now = System.currentTimeMillis()
                        if (incrementalSeekSkipEnabled && now - lastTapTime < 1000) {
                            skipMultiplier++
                        } else {
                            skipMultiplier = 1
                        }
                        lastTapTime = now

                        val skipAmount = 5000 * skipMultiplier

                        val isLeftSide = (layoutDirection == LayoutDirection.Ltr && offset.x < size.width / 2) ||
                                (layoutDirection == LayoutDirection.Rtl && offset.x > size.width / 2)

                        if (isLeftSide) {
                            playerConnection.player.seekTo((currentPosition - skipAmount).coerceAtLeast(0))
                            onSeek(context.getString(R.string.seek_backward_dynamic, skipAmount / 1000), true)
                        } else {
                            playerConnection.player.seekTo((currentPosition + skipAmount).coerceAtMost(duration))
                            onSeek(context.getString(R.string.seek_forward_dynamic, skipAmount / 1000), true)
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        val coverShape = RoundedCornerShape(dimensions.cornerRadius)
        Box(
            modifier = (if (immersive) Modifier.fillMaxSize() else Modifier
                .size(dimensions.thumbnailSize)
                .clip(coverShape)
                .border(
                    1.dp,
                    Brush.linearGradient(listOf(Color.White.copy(alpha = 0.26f), Color.Transparent, Color.Black.copy(alpha = 0.22f))),
                    coverShape,
                ))
                .then(if (item.mediaId == currentMediaId) Modifier.semantics {
                    contentDescription = coverToggleLabel
                    onClick {
                        playerConnection.togglePlayPause()
                        true
                    }
                } else Modifier)
        ) {
            if (hidePlayerThumbnail) {
                HiddenThumbnailPlaceholder(textBackgroundColor = textBackgroundColor)
            } else {
                val artworkUriToUse = if (item.mediaId == currentMediaId && !currentMediaThumbnail.isNullOrBlank()) {
                    currentMediaThumbnail
                } else {
                    item.mediaMetadata.artworkUri?.toString()
                }

                ThumbnailImage(
                    mediaId = item.mediaId,
                    artworkUri = artworkUriToUse,
                    cropArtwork = immersive || cropAlbumArt || LocalLiquidGlassEnabled.current,
                    modifier = if (immersive) Modifier
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithCache {
                            val mask = Brush.verticalGradient(
                                0f to Color.Black, 0.64f to Color.Black, 1f to Color.Transparent,
                            )
                            onDrawWithContent {
                                drawContent()
                                drawRect(mask, blendMode = BlendMode.DstIn)
                            }
                        } else Modifier,
                )
            }

            // The official player mode bar already carries Cast. Keep the old
            // artwork placement for tracks without a video counterpart.
            if (showArtworkCastButton) {
                CastButton(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp),
                    tintColor = textBackgroundColor,
                )
            }
        }
    }
}

/**
 * Placeholder shown when thumbnail is hidden.
 */
@Composable
private fun HiddenThumbnailPlaceholder(
    textBackgroundColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(if (LocalLiquidGlassEnabled.current) Color.Transparent else MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(R.drawable.small_icon),
            contentDescription = stringResource(R.string.hide_player_thumbnail),
            tint = textBackgroundColor.copy(alpha = 0.7f),
            modifier = Modifier.size(120.dp)
        )
    }
}

/**
 * Actual thumbnail image with caching and hardware layer rendering.
 */
@Composable
private fun ThumbnailImage(
    mediaId: String,
    artworkUri: String?,
    cropArtwork: Boolean,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                // Use offscreen compositing for hardware acceleration during animations
                compositingStrategy = CompositingStrategy.Offscreen
            }
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        key(artworkUri) {
            val context = LocalContext.current
            var displayedUrl by remember { mutableStateOf(artworkUri?.resize(width = 1080, height = 1080)) }
            val request = remember(context, displayedUrl, mediaId, artworkUri) {
                ImageRequest.Builder(context)
                    .data(displayedUrl)
                    .placeholderMemoryCacheKey("mini-art:${mediaId}:${artworkUri}")
                    .memoryCachePolicy(CachePolicy.ENABLED)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .networkCachePolicy(CachePolicy.ENABLED)
                    .build()
            }
            AsyncImage(
                model = request,
                onError = { if (displayedUrl != artworkUri) displayedUrl = artworkUri },
                contentDescription = null,
                contentScale = if (cropArtwork) ContentScale.Crop else ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/**
 * Seek effect overlay showing seek direction.
 */
@Composable
private fun SeekEffectOverlay(
    seekDirection: String,
    modifier: Modifier = Modifier
) {
    Text(
        text = seekDirection,
        color = Color.White,
        fontSize = 16.sp,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
            .padding(8.dp)
    )
}
