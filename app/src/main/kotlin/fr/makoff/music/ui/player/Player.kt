/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package fr.makoff.music.ui.player

import fr.makoff.music.ui.theme.LocalLiquidGlassEnabled
import fr.makoff.music.ui.theme.liquidGlass
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.pm.ActivityInfo
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import fr.makoff.music.ui.component.downloadState
import fr.makoff.music.ui.component.BottomSheetMenu
import fr.makoff.music.ui.component.MenuState
import fr.makoff.music.ui.theme.LocalChromeGlass
import fr.makoff.music.ui.theme.LocalGlassBackdropTint
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Player.STATE_ENDED
import androidx.navigation.NavController
import androidx.palette.graphics.Palette
import fr.makoff.music.LocalNavController
import coil3.compose.AsyncImage
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import fr.makoff.music.LocalDatabase
import fr.makoff.music.LocalDownloadUtil
import fr.makoff.music.LocalPlayerConnection
import fr.makoff.music.R
import fr.makoff.music.innertube.VideoCounterpart
import fr.makoff.music.constants.CropAlbumArtKey
import fr.makoff.music.constants.DarkModeKey
import fr.makoff.music.constants.HidePlayerThumbnailKey
import fr.makoff.music.constants.HideStatusBarOnFullscreenKey
import fr.makoff.music.constants.KeepScreenOn
import fr.makoff.music.constants.PlayerBackgroundStyle
import fr.makoff.music.constants.PlayerBackgroundStyleKey
import fr.makoff.music.constants.PlayerButtonsStyle
import fr.makoff.music.constants.PlayerButtonsStyleKey
import fr.makoff.music.constants.PlayerHorizontalPadding
import fr.makoff.music.constants.QueuePeekHeight
import fr.makoff.music.constants.SliderStyle
import fr.makoff.music.constants.SliderStyleKey
import fr.makoff.music.constants.SquigglySliderKey
import fr.makoff.music.constants.ThumbnailCornerRadius
import fr.makoff.music.constants.UseNewPlayerDesignKey
import fr.makoff.music.constants.PlayerVideoModeEnabledKey
import fr.makoff.music.constants.PlayerVideoPreferredKey
import fr.makoff.music.constants.PlayerVideoQuality
import fr.makoff.music.constants.PlayerVideoQualityKey
import fr.makoff.music.constants.PlayerVideoThemeMode
import fr.makoff.music.constants.PlayerVideoThemeModeKey
import fr.makoff.music.constants.PlayerVideoCustomColorKey
import fr.makoff.music.extensions.metadata
import fr.makoff.music.extensions.togglePlayPause
import fr.makoff.music.extensions.toggleRepeatMode
import fr.makoff.music.models.MediaMetadata
import fr.makoff.music.ui.component.BottomSheet
import fr.makoff.music.ui.component.BottomSheetState
import fr.makoff.music.ui.component.LocalBottomSheetPageState
import fr.makoff.music.ui.component.LocalMenuState
import fr.makoff.music.ui.component.PlayerSliderTrack
import fr.makoff.music.ui.component.ResizableIconButton
import fr.makoff.music.ui.component.SquigglySlider
import fr.makoff.music.ui.component.WavySlider
import fr.makoff.music.ui.component.rememberBottomSheetState
import fr.makoff.music.ui.menu.PlayerMenu
import fr.makoff.music.ui.screens.settings.DarkMode
import fr.makoff.music.ui.theme.PlayerColorExtractor
import fr.makoff.music.ui.theme.PlayerSliderColors
import fr.makoff.music.ui.utils.ShowMediaInfo
import fr.makoff.music.ui.utils.ScaledContent
import fr.makoff.music.ui.utils.extendHorizontally
import fr.makoff.music.ui.utils.isUnfoldedWindow
import fr.makoff.music.ui.utils.playerScale
import fr.makoff.music.utils.dataStore
import fr.makoff.music.utils.makeTimeString
import fr.makoff.music.utils.rememberEnumPreference
import fr.makoff.music.utils.rememberPreference
import fr.makoff.music.utils.safeDataStoreEdit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt
import fr.makoff.music.ui.component.Icon as MIcon


/** Width of the cover compared with the controls beside it. */
private const val UNFOLDED_COVER_WEIGHT = 1.1f

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BottomSheetPlayer(
    state: BottomSheetState,
    navController: NavController,
    modifier: Modifier = Modifier,
    pureBlack: Boolean,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val playerMenuState = remember { MenuState() }
    val playerGlass = remember { HazeState() }
    val copiedTitleStr = stringResource(R.string.copied_title)
    val copiedArtistStr = stringResource(R.string.copied_artist)
    val bottomSheetPageState = LocalBottomSheetPageState.current
    val playerConnection = LocalPlayerConnection.current ?: return

    val (useNewPlayerDesign, onUseNewPlayerDesignChange) =
        rememberPreference(
            UseNewPlayerDesignKey,
            defaultValue = true,
        )
    val playerVideoModeEnabled by rememberPreference(PlayerVideoModeEnabledKey, defaultValue = true)
    val (preferVideo, setPreferVideo) = rememberPreference(PlayerVideoPreferredKey, defaultValue = false)
    val playerVideoQuality by rememberEnumPreference(PlayerVideoQualityKey, PlayerVideoQuality.BEST)
    val selectorTheme by rememberEnumPreference(PlayerVideoThemeModeKey, PlayerVideoThemeMode.AUTO)
    val selectorCustomColorInt by rememberPreference(PlayerVideoCustomColorKey, defaultValue = 0xFF9158BC.toInt())
    val (hidePlayerThumbnail, onHidePlayerThumbnailChange) = rememberPreference(HidePlayerThumbnailKey, false)
    val (hideStatusBarOnFullscreen) = rememberPreference(HideStatusBarOnFullscreenKey, false)
    val cropAlbumArt by rememberPreference(CropAlbumArtKey, false)


    var isFullScreen by rememberSaveable {
        mutableStateOf(false)
    }

    val selectedPlayerBackground by rememberEnumPreference(
        key = PlayerBackgroundStyleKey,
        defaultValue = PlayerBackgroundStyle.DEFAULT,
    )
    val playerBackground = if (LocalLiquidGlassEnabled.current) PlayerBackgroundStyle.GRADIENT else selectedPlayerBackground
    val playerButtonsStyle by rememberEnumPreference(
        key = PlayerButtonsStyleKey,
        defaultValue = PlayerButtonsStyle.DEFAULT,
    )

    val isSystemInDarkTheme = isSystemInDarkTheme()
    val darkTheme by rememberEnumPreference(DarkModeKey, defaultValue = DarkMode.AUTO)
    val useDarkTheme =
        remember(darkTheme, isSystemInDarkTheme) {
            if (darkTheme == DarkMode.AUTO) isSystemInDarkTheme else darkTheme == DarkMode.ON
        }

    val shouldUseDarkButtonColors =
        remember(playerBackground, useDarkTheme) {
            when (playerBackground) {
                PlayerBackgroundStyle.BLUR, PlayerBackgroundStyle.GRADIENT -> true
                PlayerBackgroundStyle.DEFAULT -> useDarkTheme
            }
        }

    val isPlaying by playerConnection.isPlaying.collectAsState()
    val isKeepScreenOn by rememberPreference(KeepScreenOn, false)
    BackHandler(enabled = state.isExpanded) {
        state.collapseSoft()
    }

    val onBackgroundColor =
        if (LocalLiquidGlassEnabled.current) Color.White else when (playerBackground) {
            PlayerBackgroundStyle.DEFAULT -> MaterialTheme.colorScheme.secondary
            else -> MaterialTheme.colorScheme.onSurface
        }
    val useBlackBackground =
        remember(isSystemInDarkTheme, darkTheme, pureBlack) {
            val useDarkTheme =
                if (darkTheme == DarkMode.AUTO) isSystemInDarkTheme else darkTheme == DarkMode.ON
            useDarkTheme && pureBlack
        }

    val playbackState by playerConnection.playbackState.collectAsState()
    val mediaMetadata by playerConnection.mediaMetadata.collectAsState()
    val currentSong by playerConnection.currentSong.collectAsStateWithLifecycle(initialValue = null)
    val repeatMode by playerConnection.repeatMode.collectAsStateWithLifecycle()
    val shuffleEnabled by playerConnection.shuffleModeEnabled.collectAsStateWithLifecycle()
    val canSkipPrevious by playerConnection.canSkipPrevious.collectAsStateWithLifecycle()
    val canSkipNext by playerConnection.canSkipNext.collectAsStateWithLifecycle()
    val isMuted by playerConnection.isMuted.collectAsStateWithLifecycle()

    val sliderStyle by rememberEnumPreference(SliderStyleKey, SliderStyle.DEFAULT)
    val squigglySlider by rememberPreference(SquigglySliderKey, defaultValue = false)


    // Cast state - safely access castConnectionHandler to prevent crashes during service lifecycle changes
    val castHandler =
        remember(playerConnection) {
            try {
                playerConnection.service.castConnectionHandler
            } catch (e: Exception) {
                null
            }
        }
    val isCasting by castHandler?.isCasting?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(false) }
    // The preferred Son/Vidéo tab is saved in DataStore, NOT tied to the
    // currently playing ID. On an audio-only track we show its artwork while
    // retaining the preference for the next playable clip and app restart.
    // Save only the verified clip ID (never a temporary signed stream URL), so
    // turning the phone can reuse the official Song/Video pairing immediately.
    var verifiedVideoPairOwner by rememberSaveable { mutableStateOf<String?>(null) }
    var verifiedVideoPairId by rememberSaveable { mutableStateOf<String?>(null) }
    // Song start, clip start and duration of each segment, flattened so that it can be saved.
    var verifiedVideoPairSegments by rememberSaveable { mutableStateOf(longArrayOf()) }
    // Store a successfully extracted clip's ID, not its expiring URL. This
    // preserves the buttons for direct-video tracks across layout recreation.
    var playableClipOwner by rememberSaveable { mutableStateOf<String?>(null) }
    var playableClipId by rememberSaveable { mutableStateOf<String?>(null) }
    // Start clip discovery as soon as the song reaches the mini player.
    // This subtree survives collapsing the expanded player, so neither the
    // network probe nor the video prebuffer restarts on every reopen.
    val activeVideoId = mediaMetadata?.id
    // Room's enriched currentSong arrives asynchronously after the Media3
    // metadata event. Never use PREVIOUS-song flags/credits to probe the new
    // song's clip; doing so causes Son/Vidéo tabs to appear late or incorrectly.
    val matchedVideoSong = currentSong?.takeIf { it.song.id == activeVideoId }
    val videoIsLocalOrUploaded = matchedVideoSong?.song?.isLocal == true ||
        matchedVideoSong?.song?.isUploaded == true || mediaMetadata?.uploadEntityId != null
    val videoIsMusicClip = mediaMetadata?.isVideoSong == true ||
        matchedVideoSong?.song?.isVideo == true
    val videoArtistNames = mediaMetadata?.artists?.map { it.name }.orEmpty()
        .ifEmpty { matchedVideoSong?.orderedArtists?.map { it.name }.orEmpty() }
    var failedVideoClipIds by remember(activeVideoId, playerVideoModeEnabled, playerVideoQuality) { mutableStateOf(emptySet<String>()) }
    val videoPreview = rememberPlayerVideoPreview(
        videoId = activeVideoId,
        enabled = playerVideoModeEnabled,
        quality = playerVideoQuality,
        isVideoSong = videoIsMusicClip,
        musicVideoType = mediaMetadata?.musicVideoType,
        localOrUploaded = videoIsLocalOrUploaded,
        casting = isCasting,
        title = mediaMetadata?.title ?: currentSong?.song?.title,
        artists = videoArtistNames,
        knownCompanion = verifiedVideoPairId?.takeIf { verifiedVideoPairOwner == activeVideoId }?.let { pairedId ->
            VideoCounterpart(
                pairedId,
                verifiedVideoPairSegments.toList().chunked(3) { (song, clip, duration) ->
                    VideoCounterpart.Segment(song, clip, duration)
                },
            )
        },
        knownPlayableClipId = if (playableClipOwner == activeVideoId) playableClipId else null,
        failedClipIds = failedVideoClipIds,
        playbackState = playerConnection.playbackState,
        onCompanionResolved = { paired ->
            if (activeVideoId != null) {
                verifiedVideoPairOwner = activeVideoId
                verifiedVideoPairId = paired.videoId
                verifiedVideoPairSegments =
                    paired.segments.flatMap { listOf(it.songStartMs, it.clipStartMs, it.durationMs) }.toLongArray()
            }
        },
        onPlayableResolved = { clipId ->
            if (activeVideoId != null) {
                playableClipOwner = activeVideoId
                playableClipId = clipId
            }
        },
    )
    // Never show video until THIS track has a proven playable stream.
    // The saved user choice survives next/previous, unavailable clips, collapse,
    // rotation and a process restart. Disabling the setting still wins immediately.
    val selectedVideoForTrack = PlayerVideoModePolicy.lockedVideoForTrack(
        modeEnabled = playerVideoModeEnabled,
        preferVideo = preferVideo,
        playableClip = videoPreview.clip != null,
        casting = isCasting,
    )
    val videoModeActive = PlayerVideoModePolicy.videoModeActive(
        selectedVideoForTrack, playerVideoModeEnabled, state.isExpanded, isCasting,
    )
    val preparedVideoPlayer = rememberPreparedVideoPlayer(
        clip = videoPreview.clip,
        audioId = activeVideoId,
        audioPlayer = runCatching { playerConnection.player }.getOrNull(),
        videoActive = videoModeActive,
        onUnavailable = { clipId ->
            if (videoPreview.clip?.id == clipId) {
                failedVideoClipIds = failedVideoClipIds + clipId
                if (playableClipOwner == activeVideoId && playableClipId == clipId) {
                    playableClipOwner = null
                    playableClipId = null
                }
            }
        },
    )
    val onVideoClipUnavailable: (String) -> Unit = { clipId ->
        if (videoPreview.clip?.id == clipId) {
            failedVideoClipIds = failedVideoClipIds + clipId
            if (playableClipOwner == activeVideoId && playableClipId == clipId) {
                playableClipOwner = null
                playableClipId = null
            }
        }
    }
    // An unfolded display is nearly square: rotating it is no way to enlarge the video, its button is.
    val videoUnfolded = isUnfoldedWindow()
    val videoRotated = !videoUnfolded && LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var videoEnlarged by rememberSaveable { mutableStateOf(false) }
    val fullscreenLandscapeVideo = PlayerVideoModePolicy.fullscreenLandscapeVideo(
        videoActive = videoModeActive,
        isLandscape = videoRotated || (videoEnlarged && videoUnfolded),
    )
    val exitFullscreenVideo = {
        // An enlarged video goes back beside its controls; a rotated one goes back to the song.
        if (videoRotated) setPreferVideo(false)
        videoEnlarged = false
    }
    // Android back and the exit button both restore the normal music layout.
    BackHandler(enabled = fullscreenLandscapeVideo) { exitFullscreenVideo() }
    val keepScreenOn = (isPlaying && isKeepScreenOn) || videoModeActive

    // Video alone enables device-sensor rotation (including with orientation
    // lock on). Returning to Son restores the previous Activity policy.
    val videoFollowsSensor = videoModeActive && !videoUnfolded
    DisposableEffect(videoFollowsSensor) {
        val previousOrientation = activity?.requestedOrientation
        if (videoFollowsSensor && activity != null) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }
        onDispose {
            if (videoFollowsSensor && activity != null && previousOrientation != null &&
                activity.requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR &&
                !activity.isChangingConfigurations
            ) {
                activity.requestedOrientation = previousOrientation
            }
        }
    }

    // The video surface stays awake even if audio is paused or buffering.
    // Respect the existing explicit Keep screen on preference for audio.
    DisposableEffect(playerBackground, state.isExpanded, useDarkTheme, keepScreenOn, isFullScreen, hideStatusBarOnFullscreen, fullscreenLandscapeVideo) {
        val window = activity?.window
        if (window != null && state.isExpanded) {
            val insetsController = WindowCompat.getInsetsController(window, window.decorView)

            when (playerBackground) {
                PlayerBackgroundStyle.BLUR, PlayerBackgroundStyle.GRADIENT -> {
                    insetsController.isAppearanceLightStatusBars = false
                }

                PlayerBackgroundStyle.DEFAULT -> {
                    insetsController.isAppearanceLightStatusBars = !useDarkTheme
                }
            }

            if (fullscreenLandscapeVideo) {
                // Video expands across the whole landscape window, including
                // the status/navigation insets, with swipe-to-reveal controls.
                insetsController.hide(WindowInsetsCompat.Type.systemBars())
                insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else if (isFullScreen && hideStatusBarOnFullscreen) {
                insetsController.hide(WindowInsetsCompat.Type.statusBars())
                insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                insetsController.show(WindowInsetsCompat.Type.systemBars())
            }

            if (keepScreenOn && state.isExpanded) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        onDispose {
            if (window != null) {
                val insetsController = WindowCompat.getInsetsController(window, window.decorView)
                insetsController.isAppearanceLightStatusBars = !useDarkTheme
                insetsController.show(WindowInsetsCompat.Type.systemBars())
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }


    val castPosition by castHandler?.castPosition?.collectAsStateWithLifecycle() ?: remember { mutableLongStateOf(0L) }
    val castDuration by castHandler?.castDuration?.collectAsStateWithLifecycle() ?: remember { mutableLongStateOf(0L) }
    val castIsPlaying by castHandler?.castIsPlaying?.collectAsState() ?: remember { mutableStateOf(false) }

    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(state.isExpanded) {
        if (state.isExpanded) {
            delay(100)
            try {
                focusRequester.requestFocus()
            } catch (e: Exception) {
                // Ignore if focus request fails
            }
        }
    }

    // Use Cast state when casting, otherwise local player
    val effectiveIsPlaying = if (isCasting) castIsPlaying else isPlaying
    val playPauseLabel = stringResource(if (effectiveIsPlaying) R.string.player_pause else R.string.play)

    // Use State objects for position/duration to pass to MiniPlayer without causing recomposition
    // These states persist across playback state changes to ensure continuous progress updates.
    // Seed from the player's current values so re-entering composition on resume shows the real
    // time immediately instead of flashing 0:00 until the first poll fires. runCatching guards the
    // player-not-ready race; the poll loop corrects duration if it isn't known yet.
    // Reset the clock BEFORE the new song is drawn. Reusing the old state
    // flashed the outgoing track's minutes under the incoming title, notably
    // when Son/Vidéo lookup triggers an extra recomposition.
    val activeTimelineId = mediaMetadata?.id
    val positionState = remember(playerConnection, activeTimelineId) {
        mutableLongStateOf(runCatching {
            PlayerTimelinePolicy.positionMs(
                activeTimelineId, playerConnection.player.currentMediaItem?.mediaId,
                playerConnection.player.currentPosition,
            )
        }.getOrDefault(0L))
    }
    val durationState = remember(playerConnection, activeTimelineId) {
        mutableLongStateOf(runCatching {
            PlayerTimelinePolicy.durationMs(
                activeTimelineId, playerConnection.player.currentMediaItem?.mediaId,
                playerConnection.player.duration, mediaMetadata?.duration?.toLong(),
            )
        }.getOrDefault(0L))
    }

    // Convenience accessors for local use
    var position by positionState
    var duration by durationState

    // Do not wrap these in unkeyed remember/derivedStateOf: the captured Cast
    // mode and Cast clock then become stale after changing playback modes.
    var sliderPosition by remember(activeTimelineId) { mutableStateOf<Long?>(null) }
    var lastManualSeekTime by remember(activeTimelineId) { mutableLongStateOf(0L) }
    var pendingCastSeek by remember(activeTimelineId) { mutableLongStateOf(-1L) }
    val effectiveDuration = if (isCasting) {
        castDuration.takeIf { it > 0L } ?: 0L
    } else duration
    val effectivePosition: () -> Long = {
        if (isCasting) {
            if (pendingCastSeek >= 0L && System.currentTimeMillis() - lastManualSeekTime < 1_500L)
                pendingCastSeek else castPosition
        } else position
    }
    // Read only by the slider and the elapsed time. Reading the clock here would
    // recompose the whole player several times a second, even while collapsed.
    val shownPosition: () -> Long = {
        PlayerTimelinePolicy.displayPosition(sliderPosition ?: effectivePosition(), effectiveDuration)
    }
    LaunchedEffect(isCasting, lastManualSeekTime) {
        if (isCasting && pendingCastSeek >= 0L) {
            delay(1_500L)
            pendingCastSeek = -1L
        }
    }
    // The mini-player progress ring reads the same State instances; keep
    // those synchronized with Cast rather than the paused local ExoPlayer.
    LaunchedEffect(isCasting, castPosition, castDuration, pendingCastSeek) {
        if (isCasting) {
            duration = castDuration.coerceAtLeast(0L)
            position = PlayerTimelinePolicy.displayPosition(
                pendingCastSeek.takeIf { it >= 0L } ?: castPosition,
                duration,
            )
        }
    }

    var gradientColors by remember {
        mutableStateOf<List<Color>>(emptyList())
    }
    // Palette sampling happens asynchronously. Never render the preceding
    // track's palette while the newly selected cover is still loading.
    var gradientColorsOwner by remember { mutableStateOf<String?>(null) }
    val gradientColorsCache = remember { mutableMapOf<String, List<Color>>() }

    val glassMode = LocalLiquidGlassEnabled.current
    val playerConfiguration = LocalConfiguration.current
    val wideVideoLandscape = fullscreenLandscapeVideo
    // Magic V6 internal display is nearly square and may still be PORTRAIT.
    // Choose layout by available dp on BOTH axes, not by orientation alone.
    val twoPanePlayer = PlayerLayoutPolicy.useTwoPane(
        isLandscape = playerConfiguration.orientation == Configuration.ORIENTATION_LANDSCAPE,
        widthDp = playerConfiguration.screenWidthDp,
        heightDp = playerConfiguration.screenHeightDp,
    )
    val artworkBlurRadius = PlayerLayoutPolicy.artworkBlurRadiusDp(
        playerConfiguration.screenWidthDp, playerConfiguration.screenHeightDp,
    ).dp
    val defaultGradientColors = if (glassMode) listOf(Color(0xFF242426), Color(0xFF1C1C1E))
        else listOf(MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.surfaceVariant)
    val fallbackColor = if (glassMode) Color(0xFF242426).toArgb() else MaterialTheme.colorScheme.surface.toArgb()
    val visibleGradientColors =
        if (gradientColorsOwner == mediaMetadata?.id) gradientColors else defaultGradientColors

    LaunchedEffect(mediaMetadata?.id, playerBackground, glassMode, selectorTheme) {
        // Sample every song's artwork for the selector, regardless of the
        // player's own background setting.
        if (playerBackground == PlayerBackgroundStyle.GRADIENT || selectorTheme == PlayerVideoThemeMode.COVER) {
            gradientColorsOwner = mediaMetadata?.id
            gradientColors = gradientColorsCache["${mediaMetadata?.id}_$glassMode"] ?: defaultGradientColors
            val currentMetadata = mediaMetadata
            if (currentMetadata != null && currentMetadata.thumbnailUrl != null) {
                val cachedColors = gradientColorsCache["${currentMetadata.id}_$glassMode"]
                if (cachedColors != null) {
                    gradientColors = cachedColors
                    return@LaunchedEffect
                }
                withContext(Dispatchers.IO) {
                    val request =
                        ImageRequest
                            .Builder(context)
                            .data(currentMetadata.thumbnailUrl)
                            .size(100, 100)
                            .allowHardware(false)
                            .memoryCacheKey("gradient_${currentMetadata.id}")
                            .build()

                    val result = runCatching { context.imageLoader.execute(request) }.getOrNull()
                    if (result != null) {
                        val bitmap = result.image?.toBitmap()
                        if (bitmap != null) {
                            val palette =
                                withContext(Dispatchers.Default) {
                                    Palette
                                        .from(bitmap)
                                        .maximumColorCount(8)
                                        .resizeBitmapArea(100 * 100)
                                        .generate()
                                }
                            val extractedColors =
                                PlayerColorExtractor.extractGradientColors(
                                    palette = palette,
                                    fallbackColor = fallbackColor,
                                    glass = glassMode,
                                )
                            gradientColorsCache["${currentMetadata.id}_$glassMode"] = extractedColors
                            withContext(Dispatchers.Main) { gradientColors = extractedColors }
                        }
                    }
                }
            }
        } else {
            gradientColorsOwner = mediaMetadata?.id
            gradientColors = emptyList()
        }
    }

    val TextBackgroundColor by animateColorAsState(
        targetValue =
            when (playerBackground) {
                PlayerBackgroundStyle.DEFAULT -> MaterialTheme.colorScheme.onBackground
                PlayerBackgroundStyle.BLUR -> Color.White
                PlayerBackgroundStyle.GRADIENT -> Color.White
            },
        label = "TextBackgroundColor",
    )

    val icBackgroundColor by animateColorAsState(
        targetValue =
            when (playerBackground) {
                PlayerBackgroundStyle.DEFAULT -> MaterialTheme.colorScheme.surface
                PlayerBackgroundStyle.BLUR -> Color.Black
                PlayerBackgroundStyle.GRADIENT -> Color.Black
            },
        label = "icBackgroundColor",
    )

    val (textButtonColor, iconButtonColor) =
        when {
            LocalLiquidGlassEnabled.current -> Pair(Color.White.copy(alpha = 0.16f), Color.White)
            playerBackground == PlayerBackgroundStyle.BLUR ||
                playerBackground == PlayerBackgroundStyle.GRADIENT -> {
                when (playerButtonsStyle) {
                    PlayerButtonsStyle.DEFAULT -> {
                        Pair(Color.White, Color.Black)
                    }

                    PlayerButtonsStyle.PRIMARY -> {
                        Pair(
                            MaterialTheme.colorScheme.primary,
                            MaterialTheme.colorScheme.onPrimary,
                        )
                    }

                    PlayerButtonsStyle.TERTIARY -> {
                        Pair(
                            MaterialTheme.colorScheme.tertiary,
                            MaterialTheme.colorScheme.onTertiary,
                        )
                    }
                }
            }

            else -> {
                when (playerButtonsStyle) {
                    PlayerButtonsStyle.DEFAULT -> {
                        if (useDarkTheme) {
                            Pair(Color.White, Color.Black)
                        } else {
                            Pair(Color.Black, Color.White)
                        }
                    }

                    PlayerButtonsStyle.PRIMARY -> {
                        Pair(
                            MaterialTheme.colorScheme.primary,
                            MaterialTheme.colorScheme.onPrimary,
                        )
                    }

                    PlayerButtonsStyle.TERTIARY -> {
                        Pair(
                            MaterialTheme.colorScheme.tertiary,
                            MaterialTheme.colorScheme.onTertiary,
                        )
                    }
                }
            }
        }

    // Separate colors for Previous/Next buttons in PRIMARY/TERTIARY modes
    val (sideButtonContainerColor, sideButtonContentColor) =
        when {
            playerBackground == PlayerBackgroundStyle.BLUR ||
                playerBackground == PlayerBackgroundStyle.GRADIENT -> {
                when (playerButtonsStyle) {
                    PlayerButtonsStyle.DEFAULT -> {
                        Pair(
                            Color.White.copy(alpha = 0.2f),
                            Color.White,
                        )
                    }

                    PlayerButtonsStyle.PRIMARY -> {
                        Pair(
                            MaterialTheme.colorScheme.primaryContainer,
                            MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }

                    PlayerButtonsStyle.TERTIARY -> {
                        Pair(
                            MaterialTheme.colorScheme.tertiaryContainer,
                            MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
                }
            }

            else -> {
                when (playerButtonsStyle) {
                    PlayerButtonsStyle.DEFAULT -> {
                        Pair(
                            MaterialTheme.colorScheme.surfaceContainerHighest,
                            MaterialTheme.colorScheme.onSurface,
                        )
                    }

                    PlayerButtonsStyle.PRIMARY -> {
                        Pair(
                            MaterialTheme.colorScheme.primaryContainer,
                            MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }

                    PlayerButtonsStyle.TERTIARY -> {
                        Pair(
                            MaterialTheme.colorScheme.tertiaryContainer,
                            MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
                }
            }
        }

    val download by LocalDownloadUtil.current
        .downloadState(mediaMetadata?.id ?: "")

    val playerVolume by playerConnection.service.playerVolume.collectAsStateWithLifecycle()
    val castVolume by castHandler?.castVolume?.collectAsStateWithLifecycle() ?: remember { mutableFloatStateOf(1f) }
    val scope = rememberCoroutineScope()

    var showChoosePlaylistDialog by rememberSaveable {
        mutableStateOf(false)
    }

    // One authoritative clock: the audio service. Poll also while paused or
    // buffering so an external seek is reflected without another play/pause.
    // Never copy the outgoing stream's duration while the new track resolves.
    val timelineLifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(activeTimelineId, playbackState, isPlaying, isCasting, playerConnection, timelineLifecycle) {
        if (isCasting) return@LaunchedEffect
        timelineLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                val audioPlayer = playerConnection.player
                val playerId = audioPlayer.currentMediaItem?.mediaId
                val nextDuration = PlayerTimelinePolicy.durationMs(
                    activeTimelineId, playerId, audioPlayer.duration,
                    mediaMetadata?.duration?.toLong(),
                )
                duration = nextDuration
                if (sliderPosition == null) {
                    position = PlayerTimelinePolicy.displayPosition(
                        PlayerTimelinePolicy.positionMs(
                            activeTimelineId, playerId, audioPlayer.currentPosition,
                        ),
                        nextDuration,
                    )
                }
                delay(if (isPlaying) 180L else 400L)
            }
        }
    }

    // Auto-switch from repeat one to repeat all when song ends naturally
    var previousMediaId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(playbackState, mediaMetadata?.id) {
        val currentId = mediaMetadata?.id

        // Only switch from REPEAT_ONE to REPEAT_ALL when playback naturally ended
        // (i.e., the player transitioned to ENDED state and then moved to next track).
        // Do NOT switch on manual skips.
        if (currentId != null && currentId != previousMediaId && previousMediaId != null && playbackState == Player.STATE_ENDED && repeatMode == Player.REPEAT_MODE_ONE) {
            playerConnection.player.setRepeatMode(Player.REPEAT_MODE_ALL)
        }

        previousMediaId = currentId
    }

    val dismissedBound = QueuePeekHeight + WindowInsets.systemBars.asPaddingValues().calculateBottomPadding()

    val queueSheetState =
        rememberBottomSheetState(
            dismissedBound = dismissedBound,
            expandedBound = state.expandedBound,
            collapsedBound = dismissedBound + 1.dp,
            initialAnchor = 1,
        )

    val bottomSheetBackgroundColor =
        if (glassMode) Color(0xFF242426) else when (playerBackground) {
            PlayerBackgroundStyle.BLUR, PlayerBackgroundStyle.GRADIENT -> {
                MaterialTheme.colorScheme.surfaceContainer
            }

            else -> {
                if (useBlackBackground) {
                    Color.Black
                } else {
                    MaterialTheme.colorScheme.surfaceContainer
                }
            }
        }

    // Sheet progress changes on every frame of a swipe: read it while drawing only.
    val backgroundAlpha = { state.progress.coerceIn(0f, 1f) }
    // Render controls as the sheet starts to open,
    // not only after the spring reaches its exact final anchor.
    val showExpandedControls by remember(state) {
        derivedStateOf { state.progress >= 0.16f || state.isExpanded }
    }
    // Artwork-derived colors belong to the entire player scope, so both the
    // queue and the overflow menu see the SAME active-song palette.
    val glassQueueSurface by animateColorAsState(
        targetValue = PlayerColorExtractor.glassQueueSurface(
            visibleGradientColors,
            Color(0xFF242426),
        ),
        animationSpec = tween(260),
        label = "glassQueueArtworkSurface",
    )
    val glassQueueAccent by animateColorAsState(
        targetValue = PlayerColorExtractor.glassQueueAccent(
            visibleGradientColors,
            MaterialTheme.colorScheme.primary,
        ),
        animationSpec = tween(260),
        label = "glassQueueArtworkAccent",
    )

    CompositionLocalProvider(
        LocalMenuState provides playerMenuState,
    ) {
    // Capture the player separately: the navigation canvas sits behind it.
    // Capture the artwork-backed background only, not the chrome itself;
    // this prevents the Haze glass selector from feeding back on itself.
    Box {
    BottomSheet(
        state = state,
        modifier = modifier,
        background = {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .then(
                            if (glassMode || selectorTheme == PlayerVideoThemeMode.LIQUID_GLASS) {
                                Modifier.hazeSource(playerGlass)
                            } else Modifier
                        )
                        .drawBehind {
                            drawRect(
                                if (glassMode) bottomSheetBackgroundColor.copy(alpha = backgroundAlpha())
                                else bottomSheetBackgroundColor,
                            )
                        },
            ) {
                when (playerBackground) {
                    PlayerBackgroundStyle.BLUR -> {
                        // Do not crossfade the previous song's cover onto the next
                        // one. Key the blurred layer to the active media ID; the
                        // stationary surface remains underneath while Coil loads.
                        key(mediaMetadata?.id) {
                            val thumbnailUrl = mediaMetadata?.thumbnailUrl
                            if (thumbnailUrl != null) {
                                Box(modifier = Modifier.graphicsLayer { alpha = backgroundAlpha(); clip = true }) {
                                    AsyncImage(
                                        model =
                                            ImageRequest
                                                .Builder(context)
                                                .data(thumbnailUrl)
                                                .size(100, 100)
                                                .allowHardware(false)
                                                .build(),
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier =
                                            Modifier
                                                .fillMaxSize()
                                                .blur(if (twoPanePlayer) 64.dp else if (useDarkTheme) 120.dp else 96.dp),
                                    )
                                    Box(
                                        modifier =
                                            Modifier
                                                .fillMaxSize()
                                                .background(Color.Black.copy(alpha = 0.3f)),
                                    )
                                }
                            }
                        }
                    }

                    PlayerBackgroundStyle.GRADIENT -> {
                        // AnimatedContent kept the OLD song's complete blurred
                        // artwork layer alive during its 800 ms fade-out, even
                        // when the new thumbnail was keyed correctly. Never
                        // crossfade entire artwork layers between track IDs.
                        // Animate only solid palette colors (no stale image).
                        val palette = visibleGradientColors.ifEmpty { defaultGradientColors }
                        val gradientTop by animateColorAsState(
                            targetValue = palette.firstOrNull() ?: Color.Black,
                            animationSpec = tween(260),
                            label = "gradientTop",
                        )
                        val gradientMiddle by animateColorAsState(
                            targetValue = palette.getOrElse(1) { palette.firstOrNull() ?: Color.Black },
                            animationSpec = tween(260),
                            label = "gradientMiddle",
                        )
                        val gradientBottom by animateColorAsState(
                            targetValue = palette.getOrElse(2) { Color.Black },
                            animationSpec = tween(260),
                            label = "gradientBottom",
                        )
                        val thumbnailUrl = mediaMetadata?.thumbnailUrl
                        // Glass colors must be deterministic for this cover, independent
                        // of repeated expand/collapse taps. The artwork itself
                        // stays visible in the center of the expanded player.
                        val showArtworkBackdrop = !glassMode && state.isExpanded && !thumbnailUrl.isNullOrBlank()
                        Box(Modifier.fillMaxSize().graphicsLayer { alpha = backgroundAlpha(); clip = true }) {
                            Box(
                                Modifier.fillMaxSize().background(
                                    Brush.verticalGradient(listOf(gradientTop, gradientMiddle, gradientBottom)),
                                ),
                            )
                            if (showArtworkBackdrop) {
                                key(mediaMetadata?.id) {
                                    val request = remember(context, thumbnailUrl) {
                                        ImageRequest.Builder(context)
                                            .data(thumbnailUrl)
                                            .size(160, 160)
                                            .build()
                                    }
                                    AsyncImage(
                                        model = request,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize().blur(artworkBlurRadius).alpha(0.48f),
                                    )
                                }
                            }
                            Box(
                                Modifier.fillMaxSize().background(
                                    Brush.verticalGradient(
                                        0f to Color.Transparent,
                                        0.43f to gradientMiddle.copy(alpha = 0.48f),
                                        1f to gradientBottom.copy(alpha = 0.94f),
                                    ),
                                ),
                            )
                        }
                    }

                    else -> {
                        PlayerBackgroundStyle.DEFAULT
                    }
                }
            }
        },
        onDismiss =
            run {
                {
                    playerConnection.service.clearAutomix()
                    playerConnection.player.stop()
                    playerConnection.player.clearMediaItems()
                }
            },
        collapsedContent = {
            MiniPlayer(
                positionState = positionState,
                durationState = durationState,
                onClick = { state.expandSoft() },
            )
        },
    ) {
        val controlsContent: @Composable ColumnScope.(MediaMetadata) -> Unit = { mediaMetadata ->
            val playPauseRoundness by animateDpAsState(
                targetValue = if (isPlaying) 24.dp else 36.dp,
                animationSpec = tween(durationMillis = 90, easing = LinearEasing),
                label = "playPauseRoundness",
            )

            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = PlayerHorizontalPadding),
            ) {

                        Spacer(modifier = Modifier.width(0.dp))

                Column(
                    modifier = Modifier.weight(1f),
                ) {
                    AnimatedContent(
                        targetState = mediaMetadata.title,
                        transitionSpec = { fadeIn() togetherWith fadeOut() },
                        label = "",
                    ) { title ->
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = TextBackgroundColor,
                            modifier =
                                Modifier
                                    .basicMarquee(iterations = 1, initialDelayMillis = 3000, velocity = 30.dp)
                                    .combinedClickable(
                                        enabled = true,
                                        indication = null,
                                        interactionSource = remember { MutableInteractionSource() },
                                        onClick = {
                                            val albumId = mediaMetadata.album?.id
                                                ?: currentSong?.album?.id
                                                ?: currentSong?.song?.albumId
                                            if (albumId != null) {
                                                navController.navigate("album/$albumId")
                                                state.collapseSoft()
                                            }
                                        },
                                        onLongClick = {
                                            val clip = ClipData.newPlainText(copiedTitleStr, title)
                                            clipboardManager.setPrimaryClip(clip)
                                            Toast
                                                .makeText(context, copiedTitleStr, Toast.LENGTH_SHORT)
                                                .show()
                                        },
                                    ),
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (mediaMetadata.explicit) MIcon.Explicit(tint = TextBackgroundColor)

                        if (mediaMetadata.artists.any { it.name.isNotBlank() }) {
                            val annotatedString =
                                buildAnnotatedString {
                                    mediaMetadata.artists.forEachIndexed { index, artist ->
                                        val tag = "artist_${artist.id.orEmpty()}"
                                        pushStringAnnotation(tag = tag, annotation = artist.id.orEmpty())
                                        withStyle(SpanStyle(color = TextBackgroundColor, fontSize = 16.sp)) {
                                            append(artist.name)
                                        }
                                        pop()
                                        if (index != mediaMetadata.artists.lastIndex) append(", ")
                                    }
                                }

                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .basicMarquee(iterations = 1, initialDelayMillis = 3000, velocity = 30.dp)
                                        .padding(end = 12.dp),
                            ) {
                                var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
                                var clickOffset by remember { mutableStateOf<Offset?>(null) }
                                Text(
                                    text = annotatedString,
                                    style = MaterialTheme.typography.titleMedium.copy(color = TextBackgroundColor),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    onTextLayout = { layoutResult = it },
                                    modifier =
                                        Modifier
                                            .pointerInput(Unit) {
                                                awaitPointerEventScope {
                                                    while (true) {
                                                        val event = awaitPointerEvent()
                                                        val tapPosition = event.changes.firstOrNull()?.position
                                                        if (tapPosition != null) {
                                                            clickOffset = tapPosition
                                                        }
                                                    }
                                                }
                                            }.combinedClickable(
                                                enabled = true,
                                                indication = null,
                                                interactionSource = remember { MutableInteractionSource() },
                                                onClick = {
                                                    val tapPosition = clickOffset
                                                    val layout = layoutResult
                                                    if (tapPosition != null && layout != null) {
                                                        val offset = layout.getOffsetForPosition(tapPosition)
                                                        annotatedString
                                                            .getStringAnnotations(offset, offset)
                                                            .firstOrNull()
                                                            ?.let { ann ->
                                                                val artistId = ann.item
                                                                if (artistId.isNotBlank()) {
                                                                    navController.navigate("artist/$artistId")
                                                                    state.collapseSoft()
                                                                }
                                                            }
                                                    }
                                                },
                                                onLongClick = {
                                                    val clip =
                                                        ClipData.newPlainText(
                                                            copiedArtistStr,
                                                            annotatedString,
                                                        )
                                                    clipboardManager.setPrimaryClip(clip)
                                                    Toast
                                                        .makeText(
                                                            context,
                                                            copiedArtistStr,
                                                            Toast.LENGTH_SHORT,
                                                        ).show()
                                                },
                                            ),
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                if (useNewPlayerDesign) {
                    val favShape = RoundedCornerShape(50)

                    val middleShape = if (LocalLiquidGlassEnabled.current) RoundedCornerShape(50) else RoundedCornerShape(3.dp)

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {

                                // For episodes, show saved state (inLibrary); for songs, show liked state
                                val isEpisode = currentSong?.song?.isEpisode == true
                                val isFavorite = if (isEpisode) currentSong?.song?.inLibrary != null else currentSong?.song?.liked == true
                                FilledIconButton(
                                    onClick = playerConnection::toggleLike,
                                    shape = favShape,
                                    colors =
                                        IconButtonDefaults.filledIconButtonColors(
                                            containerColor = textButtonColor,
                                            contentColor = iconButtonColor,
                                        ),
                                    modifier = Modifier.size(42.dp),
                                ) {
                                    Icon(
                                        painter =
                                            painterResource(
                                                if (isFavorite) {
                                                    R.drawable.favorite
                                                } else {
                                                    R.drawable.favorite_border
                                                },
                                            ),
                                        contentDescription = null,
                                        modifier = Modifier.size(24.dp),
                                    )
                                }

                    }
                } else {

                            PlayerMoreMenuButton(
                                mediaMetadata = mediaMetadata,
                                state = state,
                                textButtonColor = textButtonColor,
                                iconButtonColor = iconButtonColor,
                                idleIconColor = TextBackgroundColor,
                            )

                }
            }

            Spacer(Modifier.height(16.dp))

            // Every visual slider and the time labels share the same bounded
            // position and duration, even in video mode or while Cast seeks.
            val seekableDuration = effectiveDuration.coerceAtLeast(0L)
            val commitTimelineSeek: () -> Unit = {
                val requested = sliderPosition?.let {
                    PlayerTimelinePolicy.seekPosition(it, seekableDuration)
                }
                if (requested != null) {
                    if (isCasting) {
                        castHandler?.seekTo(requested)
                        lastManualSeekTime = System.currentTimeMillis()
                        pendingCastSeek = requested
                    } else if (playerConnection.player.currentMediaItem?.mediaId == activeTimelineId) {
                        playerConnection.player.seekTo(requested)
                        position = requested
                    }
                }
                sliderPosition = null
            }

            // Dispose old gesture handlers when the media ID changes; custom
            // sliders capture onSeek callbacks in pointerInput(valueRange).
            // Two consecutive songs may have identical durations.
            key(activeTimelineId) {
            TimelineScope {
            when (if (LocalLiquidGlassEnabled.current) SliderStyle.SLIM else sliderStyle) {
                SliderStyle.DEFAULT -> {
                    Slider(
                        value = shownPosition().toFloat(),
                        valueRange = 0f..seekableDuration.toFloat(),
                        onValueChange = {
                            run {
                                sliderPosition = it.toLong()
                            }
                        },
                        onValueChangeFinished = commitTimelineSeek,
                        enabled = seekableDuration > 0L,
                        colors = PlayerSliderColors.getSliderColors(textButtonColor, playerBackground, useDarkTheme),
                        modifier = Modifier.padding(horizontal = PlayerHorizontalPadding),
                    )
                }

                SliderStyle.WAVY -> {
                    if (squigglySlider) {
                        SquigglySlider(
                            value = shownPosition().toFloat(),
                            valueRange = 0f..seekableDuration.toFloat(),
                            onValueChange = {
                                sliderPosition = it.toLong()
                            },
                            onValueChangeFinished = commitTimelineSeek,
                            modifier = Modifier.padding(horizontal = PlayerHorizontalPadding),
                            colors = PlayerSliderColors.getSliderColors(textButtonColor, playerBackground, useDarkTheme),
                            isPlaying = effectiveIsPlaying,
                            enabled = seekableDuration > 0L,
                        )
                    } else {
                        WavySlider(
                            value = shownPosition().toFloat(),
                            valueRange = 0f..seekableDuration.toFloat(),
                            onValueChange = {
                                sliderPosition = it.toLong()
                            },
                            onValueChangeFinished = commitTimelineSeek,
                            colors = PlayerSliderColors.getSliderColors(textButtonColor, playerBackground, useDarkTheme),
                            modifier = Modifier.padding(horizontal = PlayerHorizontalPadding),
                            isPlaying = effectiveIsPlaying,
                            enabled = seekableDuration > 0L,
                        )
                    }
                }

                SliderStyle.SLIM -> {
                    val sliderValue = shownPosition().toFloat()
                    val sliderRange = 0f..seekableDuration.toFloat()
                    val sliderState = remember(sliderRange) {
                        SliderState(value = sliderValue, trackRange = sliderRange)
                    }
                    sliderState.value = sliderValue
                    Slider(
                        state = sliderState,
                        onValueChange = {
                            run {
                                sliderPosition = it.toLong()
                            }
                        },
                        onValueChangeFinished = commitTimelineSeek,
                        enabled = seekableDuration > 0L,
                        thumb = {
                            if (LocalLiquidGlassEnabled.current) {
                                // Slider gives its thumb at least 16 dp of height and puts a smaller one at the top.
                                Box(Modifier.size(8.dp, 16.dp), contentAlignment = Alignment.Center) {
                                    Box(Modifier.size(8.dp).background(Color.White, CircleShape))
                                }
                            }
                            else Spacer(modifier = Modifier.size(0.dp))
                        },
                        track = { sliderState ->
                            PlayerSliderTrack(
                                sliderState = sliderState,
                                colors = PlayerSliderColors.getSliderColors(textButtonColor, playerBackground, useDarkTheme),
                                trackHeight = if (LocalLiquidGlassEnabled.current) 4.dp else 10.dp,
                            )
                        },
                        modifier = Modifier.padding(horizontal = PlayerHorizontalPadding),
                    )
                }
            }
            }
            }

            Spacer(Modifier.height(4.dp))

            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = PlayerHorizontalPadding + 4.dp),
            ) {
                TimelineScope {
                    Text(
                        text = makeTimeString(shownPosition()),
                        style = MaterialTheme.typography.labelMedium,
                        color = TextBackgroundColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Text(
                    text = if (seekableDuration > 0L) makeTimeString(seekableDuration) else "",
                    style = MaterialTheme.typography.labelMedium,
                    color = TextBackgroundColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(16.dp))

            AnimatedVisibility(
                visible = !isFullScreen,
                enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                exit = shrinkVertically(shrinkTowards = Alignment.Top) + slideOutVertically(targetOffsetY = { it }) + fadeOut(),
            ) {
                Column {
                    if (useNewPlayerDesign) {
                        Row(
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = PlayerHorizontalPadding),
                        ) {
                            val backInteractionSource = remember { MutableInteractionSource() }
                            val nextInteractionSource = remember { MutableInteractionSource() }
                            val playPauseInteractionSource = remember { MutableInteractionSource() }

                            val isPlayPausePressed by playPauseInteractionSource.collectIsPressedAsState()
                            val isBackPressed by backInteractionSource.collectIsPressedAsState()
                            val isNextPressed by nextInteractionSource.collectIsPressedAsState()

                            val playPauseWeight by animateFloatAsState(
                                targetValue =
                                    if (isPlayPausePressed) {
                                        1.9f
                                    } else if (isBackPressed || isNextPressed) {
                                        1.1f
                                    } else {
                                        1.3f
                                    },
                                animationSpec =
                                    spring(
                                        dampingRatio = 0.6f,
                                        stiffness = 500f,
                                    ),
                                label = "playPauseWeight",
                            )

                            // Symmetric side widths keep Play/Pause precisely centered when pressed.
                            val sideButtonWeight by animateFloatAsState(
                                targetValue =
                                    if (isPlayPausePressed) {
                                        0.35f
                                    } else if (isBackPressed || isNextPressed) {
                                        0.55f
                                    } else {
                                        0.45f
                                    },
                                animationSpec =
                                    spring(
                                        dampingRatio = 0.6f,
                                        stiffness = 500f,
                                    ),
                                label = "sideButtonWeight",
                            )

                            FilledIconButton(
                                onClick = playerConnection::seekToPrevious,
                                enabled = canSkipPrevious,
                                shape = RoundedCornerShape(50),
                                interactionSource = backInteractionSource,
                                colors =
                                    IconButtonDefaults.filledIconButtonColors(
                                        containerColor = if (LocalLiquidGlassEnabled.current) Color.Transparent else sideButtonContainerColor,
                                        contentColor = if (LocalLiquidGlassEnabled.current) Color.White else sideButtonContentColor,
                                    ),
                                modifier =
                                    Modifier
                                        .height(76.dp)
                                        .weight(sideButtonWeight),
                            ) {
                                Icon(
                                    painter = painterResource(if (LocalLiquidGlassEnabled.current) R.drawable.glass_previous else R.drawable.skip_previous),
                                    contentDescription = stringResource(R.string.previous),
                                    modifier = Modifier.size(40.dp),
                                )
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            FilledIconButton(
                                onClick = {

                                    if (isCasting) {
                                        if (castIsPlaying) {
                                            castHandler?.pause()
                                        } else {
                                            castHandler?.play()
                                        }
                                    } else if (playbackState == STATE_ENDED) {
                                        playerConnection.player.seekTo(0, 0)
                                        playerConnection.player.playWhenReady = true
                                    } else {
                                        playerConnection.togglePlayPause()
                                    }
                                },
                                shape = RoundedCornerShape(50),
                                interactionSource = playPauseInteractionSource,
                                colors =
                                    IconButtonDefaults.filledIconButtonColors(
                                        containerColor = if (LocalLiquidGlassEnabled.current) Color.Transparent else textButtonColor,
                                        contentColor = iconButtonColor,
                                    ),
                                modifier =
                                    Modifier
                                        .height(76.dp)
                                        .weight(playPauseWeight)
                                        .semantics { contentDescription = playPauseLabel }
                                        .focusRequester(focusRequester),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    Icon(
                                        painter =
                                            painterResource(
                                                run {
                                                    if (effectiveIsPlaying) R.drawable.pause else R.drawable.play
                                                },
                                            ),
                                        contentDescription = null,
                                        modifier = Modifier.size(40.dp),
                                    )
                                    if (!LocalLiquidGlassEnabled.current) {
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text =
                                            run {
                                                if (effectiveIsPlaying) stringResource(R.string.player_pause) else stringResource(R.string.play)
                                            },
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            FilledIconButton(
                                onClick = playerConnection::seekToNext,
                                enabled = canSkipNext,
                                shape = RoundedCornerShape(50),
                                interactionSource = nextInteractionSource,
                                colors =
                                    IconButtonDefaults.filledIconButtonColors(
                                        containerColor = if (LocalLiquidGlassEnabled.current) Color.Transparent else sideButtonContainerColor,
                                        contentColor = if (LocalLiquidGlassEnabled.current) Color.White else sideButtonContentColor,
                                    ),
                                modifier =
                                    Modifier
                                        .height(76.dp)
                                        .weight(sideButtonWeight),
                            ) {
                                Icon(
                                    painter = painterResource(if (LocalLiquidGlassEnabled.current) R.drawable.glass_next else R.drawable.skip_next),
                                    contentDescription = stringResource(R.string.next),
                                    modifier = Modifier.size(40.dp),
                                )
                            }
                        }
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = PlayerHorizontalPadding),
                        ) {
                            Box(modifier = Modifier.weight(1f)) {
                                ResizableIconButton(
                                    icon =
                                        when (repeatMode) {
                                            Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ALL -> R.drawable.repeat
                                            Player.REPEAT_MODE_ONE -> R.drawable.repeat_one
                                            else -> throw IllegalStateException()
                                        },
                                    color = TextBackgroundColor,
                                    modifier =
                                        Modifier
                                            .size(32.dp)
                                            .padding(4.dp)
                                            .align(Alignment.Center)
                                            .alpha(
                                                if (repeatMode == Player.REPEAT_MODE_OFF) 0.5f else 1f,
                                            ),
                                    enabled = true,
                                    onClick = {
                                        playerConnection.player.toggleRepeatMode()
                                    },
                                )
                            }

                            Box(modifier = Modifier.weight(1f)) {
                                ResizableIconButton(
                                    icon = if (LocalLiquidGlassEnabled.current) R.drawable.glass_previous else R.drawable.skip_previous,
                                    contentDescription = stringResource(R.string.previous),
                                    enabled = canSkipPrevious,
                                    color = TextBackgroundColor,
                                    modifier =
                                        Modifier
                                            .size(32.dp)
                                            .align(Alignment.Center)
                                            .alpha(1f),
                                    onClick = playerConnection::seekToPrevious,
                                )
                            }

                            Spacer(Modifier.width(8.dp))

                            Box(
                                modifier =
                                    Modifier
                                        .size(72.dp)
                                        .clip(RoundedCornerShape(playPauseRoundness))
                                        .background(textButtonColor)
                                        .semantics { contentDescription = playPauseLabel }
                                        .clickable {

                                            if (isCasting) {
                                                if (castIsPlaying) {
                                                    castHandler?.pause()
                                                } else {
                                                    castHandler?.play()
                                                }
                                            } else if (playbackState == STATE_ENDED) {
                                                playerConnection.player.seekTo(0, 0)
                                                playerConnection.player.playWhenReady = true
                                            } else {
                                                playerConnection.player.togglePlayPause()
                                            }
                                        }
                                        .focusRequester(focusRequester),
                            ) {
                                Image(
                                    painter =
                                        painterResource(
                                            if (playbackState ==
                                                STATE_ENDED
                                            ) {
                                                R.drawable.replay
                                            } else if (effectiveIsPlaying) {
                                                R.drawable.pause
                                            } else {
                                                R.drawable.play
                                            },
                                        ),
                                    contentDescription = null,
                                    colorFilter = ColorFilter.tint(iconButtonColor),
                                    modifier =
                                        Modifier
                                            .align(Alignment.Center)
                                            .size(36.dp),
                                )
                            }

                            Spacer(Modifier.width(8.dp))

                            Box(modifier = Modifier.weight(1f)) {
                                ResizableIconButton(
                                    icon = if (LocalLiquidGlassEnabled.current) R.drawable.glass_next else R.drawable.skip_next,
                                    contentDescription = stringResource(R.string.next),
                                    enabled = canSkipNext,
                                    color = TextBackgroundColor,
                                    modifier =
                                        Modifier
                                            .size(32.dp)
                                            .align(Alignment.Center)
                                            .alpha(1f),
                                    onClick = playerConnection::seekToNext,
                                )
                            }

                            Box(modifier = Modifier.weight(1f)) {
                                // For episodes, show saved state (inLibrary); for songs, show liked state
                                val isEpisode = currentSong?.song?.isEpisode == true
                                val isFavorite = if (isEpisode) currentSong?.song?.inLibrary != null else currentSong?.song?.liked == true
                                ResizableIconButton(
                                    icon = if (isFavorite) R.drawable.favorite else R.drawable.favorite_border,
                                    color = if (isFavorite) MaterialTheme.colorScheme.error else TextBackgroundColor,
                                    modifier =
                                        Modifier
                                            .size(32.dp)
                                            .padding(4.dp)
                                            .align(Alignment.Center),
                                    onClick = playerConnection::toggleLike,
                                )
                            }
                        }
                    }
                }
            }
            if (!isFullScreen) {
                val volumeValue = (if (isCasting) castVolume else playerVolume).coerceIn(0f, 1f)
                val volumeState = remember { SliderState(value = volumeValue, trackRange = 0f..1f) }
                volumeState.value = volumeValue
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = PlayerHorizontalPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(painterResource(R.drawable.volume_down), null, Modifier.size(16.dp), tint = TextBackgroundColor)
                    Slider(
                        state = volumeState,
                        onValueChange = { volume ->
                            if (isCasting) castHandler?.setVolume(volume)
                            else playerConnection.service.playerVolume.value = volume
                        },
                        modifier = Modifier.weight(1f).height(40.dp).semantics { contentDescription = context.getString(R.string.player_volume) },
                        thumb = { Spacer(Modifier.size(0.dp)) },
                        track = { slider ->
                            PlayerSliderTrack(
                                sliderState = slider,
                                colors = PlayerSliderColors.getSliderColors(textButtonColor, playerBackground, useDarkTheme),
                                trackHeight = 4.dp
                            )
                        }
                    )
                    Icon(painterResource(R.drawable.volume_up), null, Modifier.size(16.dp), tint = TextBackgroundColor)
                }
            }
        }

        when {
            fullscreenLandscapeVideo && preparedVideoPlayer != null &&
                videoPreview.clip != null && mediaMetadata?.id != null -> {
                FullscreenVideoPlayer(
                    audioId = mediaMetadata?.id.orEmpty(),
                    videoPlayer = preparedVideoPlayer,
                    playerConnection = playerConnection,
                    isPlaying = isPlaying,
                    title = mediaMetadata?.title.orEmpty(),
                    canSkipPrevious = canSkipPrevious,
                    canSkipNext = canSkipNext,
                    shuffleEnabled = shuffleEnabled,
                    repeatMode = repeatMode,
                    onPrevious = playerConnection::seekToPrevious,
                    onNext = playerConnection::seekToNext,
                    onShuffleToggle = {
                        playerConnection.player.shuffleModeEnabled = !playerConnection.player.shuffleModeEnabled
                    },
                    onRepeatToggle = { playerConnection.player.toggleRepeatMode() },
                    onExit = exitFullscreenVideo,
                    onUnavailable = { videoPreview.clip?.id?.let(onVideoClipUnavailable) },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            twoPanePlayer -> {
                val scale = playerScale()
                val enlarged = scale > 1f
                // Calculate vertical padding like OuterTune
                val density = LocalDensity.current
                val verticalPadding =
                    max(
                        WindowInsets.systemBars.getTop(density),
                        WindowInsets.systemBars.getBottom(density),
                    )
                val verticalPaddingDp = with(density) { verticalPadding.toDp() }
                val verticalWindowInsets = WindowInsets(left = 0.dp, top = verticalPaddingDp, right = 0.dp, bottom = verticalPaddingDp)

                Row(
                    modifier =
                        Modifier
                            .windowInsetsPadding(
                                WindowInsets.systemBars.only(WindowInsetsSides.Horizontal).add(verticalWindowInsets),
                            ).padding(bottom = if (enlarged) 52.dp else 24.dp)
                            .fillMaxSize(),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier =
                            Modifier
                                .weight(if (wideVideoLandscape) 1.75f else if (enlarged) UNFOLDED_COVER_WEIGHT else 1f)
                                .nestedScroll(state.preUpPostDownNestedScrollConnection),
                    ) {
                        // Remember lambdas to prevent unnecessary recomposition
                        val sliderPositionProvider = remember(activeTimelineId) { { sliderPosition } }
                        val isExpandedProvider = remember(state) { { state.isExpanded } }

                        CompositionLocalProvider(
                            LocalChromeGlass provides playerGlass,
                            LocalGlassBackdropTint provides when (playerBackground) {
                                PlayerBackgroundStyle.GRADIENT -> visibleGradientColors.firstOrNull() ?: defaultGradientColors.first()
                                PlayerBackgroundStyle.DEFAULT -> bottomSheetBackgroundColor
                                else -> null // Real blurred artwork is captured by Haze.
                            },
                        ) {
                            PlayerArtworkSwitcher(
                                videoId = mediaMetadata?.id,
                                videoModeEnabled = playerVideoModeEnabled,
                                selectorTheme = selectorTheme,
                                appDarkTheme = LocalLiquidGlassEnabled.current || useDarkTheme,
                                artworkThemeColor = visibleGradientColors.firstOrNull() ?: MaterialTheme.colorScheme.primary,
                                customThemeColor = Color(selectorCustomColorInt),
                                videoPreview = videoPreview,
                                videoPlayer = preparedVideoPlayer,
                                thumbnailUrl = mediaMetadata?.thumbnailUrl,
                                songTitle = mediaMetadata?.title ?: currentSong?.song?.title,
                                onVideoUnavailable = onVideoClipUnavailable,
                                isCasting = isCasting,
                                isExpanded = showExpandedControls,
                                isPlaying = isPlaying,
                                showVideo = selectedVideoForTrack,
                                onShowVideoChange = { selected ->
                                    videoEnlarged = false
                                    setPreferVideo(selected)
                                },
                                playerConnection = playerConnection,
                                modeTextColor = TextBackgroundColor,
                                onCollapse = { state.collapseSoft() },
                                isLandscape = true,
                                headerWidthRatio =
                                    if (enlarged) (UNFOLDED_COVER_WEIGHT + 1f) / UNFOLDED_COVER_WEIGHT else 1f,
                                onEnlargeVideo = if (enlarged) ({ videoEnlarged = true }) else null,
                                modifier = Modifier.fillMaxSize(),
                            ) { showModeBar ->
                                Thumbnail(
                                    sliderPositionProvider = sliderPositionProvider,
                                    modifier = Modifier.fillMaxSize(),
                                    isPlayerExpanded = isExpandedProvider,
                                    isLandscape = true,
                                    showPlayerModeBar = showModeBar,
                                )
                            }
                        }

                    }

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier =
                            Modifier
                                .weight(if (wideVideoLandscape) 0.75f else 1f, false)
                                .then(if (wideVideoLandscape) Modifier else Modifier.animateContentSize())
                                .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Top))
                                // Line the controls up with the cover, which sits below the player header.
                                .padding(top = if (enlarged) (PlayerHeaderHeight + 12.dp) * scale else 0.dp),
                    ) {
                        Spacer(Modifier.weight(1f))

                        mediaMetadata?.let {
                            ScaledContent(scale) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = if (enlarged) Modifier.extendHorizontally(16.dp) else Modifier,
                                ) {
                                    controlsContent(it)
                                }
                            }
                        }

                        Spacer(Modifier.weight(1f))
                    }
                }
            }

            else -> {
                val bottomPadding by animateDpAsState(
                    targetValue = if (isFullScreen) 0.dp else queueSheetState.collapsedBound,
                    label = "bottomPadding",
                )
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier =
                        Modifier
                            .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal))
                            .padding(bottom = bottomPadding)
                            .animateContentSize(),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.weight(1f),
                    ) {
                        // Remember lambdas to prevent unnecessary recomposition
                        val sliderPositionProvider = remember(activeTimelineId) { { sliderPosition } }
                        val isExpandedProvider = remember(state) { { state.isExpanded } }

                        CompositionLocalProvider(
                            LocalChromeGlass provides playerGlass,
                            LocalGlassBackdropTint provides when (playerBackground) {
                                PlayerBackgroundStyle.GRADIENT -> visibleGradientColors.firstOrNull() ?: defaultGradientColors.first()
                                PlayerBackgroundStyle.DEFAULT -> bottomSheetBackgroundColor
                                else -> null // Real blurred artwork is captured by Haze.
                            },
                        ) {
                            PlayerArtworkSwitcher(
                                videoId = mediaMetadata?.id,
                                videoModeEnabled = playerVideoModeEnabled,
                                selectorTheme = selectorTheme,
                                appDarkTheme = LocalLiquidGlassEnabled.current || useDarkTheme,
                                artworkThemeColor = visibleGradientColors.firstOrNull() ?: MaterialTheme.colorScheme.primary,
                                customThemeColor = Color(selectorCustomColorInt),
                                videoPreview = videoPreview,
                                videoPlayer = preparedVideoPlayer,
                                thumbnailUrl = mediaMetadata?.thumbnailUrl,
                                songTitle = mediaMetadata?.title ?: currentSong?.song?.title,
                                onVideoUnavailable = onVideoClipUnavailable,
                                isCasting = isCasting,
                                isExpanded = showExpandedControls,
                                isPlaying = isPlaying,
                                showVideo = selectedVideoForTrack,
                                onShowVideoChange = { selected ->
                                    setPreferVideo(selected)
                                },
                                playerConnection = playerConnection,
                                modeTextColor = TextBackgroundColor,
                                onCollapse = { state.collapseSoft() },
                                modifier = Modifier.fillMaxSize().nestedScroll(state.preUpPostDownNestedScrollConnection),
                            ) { showModeBar ->
                                Thumbnail(
                                    sliderPositionProvider = sliderPositionProvider,
                                    modifier = Modifier.fillMaxSize(),
                                    isPlayerExpanded = isExpandedProvider,
                                    showPlayerModeBar = showModeBar,
                                )
                            }
                        }

                    }

                    mediaMetadata?.let {
                        controlsContent(it)
                    }

                    Spacer(Modifier.height(12.dp))
                }
            }
        }

        AnimatedVisibility(
            visible = !isFullScreen && !fullscreenLandscapeVideo,
            enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
            exit = shrinkVertically(shrinkTowards = Alignment.Top) + slideOutVertically(targetOffsetY = { it }) + fadeOut(),
        ) {
            val queueContent: @Composable () -> Unit = {
            Queue(
                state = queueSheetState,
                playerBottomSheetState = state,
                background =
                    if (glassMode) {
                        glassQueueSurface
                    } else if (useBlackBackground) {
                        Color.Black
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer
                    },
                onBackgroundColor = onBackgroundColor,
                TextBackgroundColor = TextBackgroundColor,
                textButtonColor = textButtonColor,
                iconButtonColor = iconButtonColor,
                pureBlack = if (glassMode) false else pureBlack,

                playerBackground = playerBackground,
            )
            }
            if (LocalLiquidGlassEnabled.current) {
                // Follow the playing artwork in both the player and the entire
                // "Morceaux suivants" sheet without changing the app-wide theme.
                fr.makoff.music.ui.theme.MusicTheme(darkTheme = true, themeColor = glassQueueAccent) {
                    val queueColors = MaterialTheme.colorScheme.copy(
                        secondary = Color(0xFFE4E4E7),
                        onSurface = Color.White,
                    )
                    MaterialTheme(colorScheme = queueColors) {
                        CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides queueColors.onSurface) {
                            queueContent()
                        }
                    }
                }
            } else queueContent()
        }
    }
    }
    val menuContent: @Composable () -> Unit = {
        CompositionLocalProvider(LocalChromeGlass provides playerGlass) {
            BottomSheetMenu(state = playerMenuState)
        }
    }
    // In light mode the menu keeps the app theme instead of the dark player palette.
    if (glassMode && useDarkTheme) {
        fr.makoff.music.ui.theme.MusicTheme(
            darkTheme = true,
            themeColor = glassQueueAccent,
            content = menuContent,
        )
    } else {
        menuContent()
    }
    }
}

/** Own recomposition scope, so the running clock only refreshes what displays it. */
@Composable
private fun TimelineScope(content: @Composable () -> Unit) {
    content()
}

@Composable
private fun PlayerMoreMenuButton(
    mediaMetadata: MediaMetadata,
    state: BottomSheetState,
    textButtonColor: Color,
    iconButtonColor: Color,
    idleIconColor: Color,
) {
    val navController = LocalNavController.current
    val menuState = LocalMenuState.current
    val bottomSheetPageState = LocalBottomSheetPageState.current
    // Do not retain a pressed ripple while an Android modal owns input.
    // Highlight only for a brief tap, not while the menu is open.
    var tapHighlight by remember { mutableStateOf(false) }
    LaunchedEffect(tapHighlight) {
        if (tapHighlight) {
            delay(160L)
            tapHighlight = false
        }
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(if (tapHighlight) idleIconColor.copy(alpha = 0.15f) else Color.Transparent)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    tapHighlight = true
                    menuState.showMediaActions {
                        PlayerMenu(
                            mediaMetadata = mediaMetadata,
                            playerBottomSheetState = state,
                            onShowDetailsDialog = {
                                mediaMetadata.id.let {
                                    bottomSheetPageState.show {
                                        ShowMediaInfo(it)
                                    }
                                }
                            },
                            onDismiss = menuState::dismiss,
                        )
                    }
                },
    ) {
        Image(
            painter = painterResource(R.drawable.more_horiz),
            contentDescription = stringResource(R.string.more_options),
            colorFilter = ColorFilter.tint(idleIconColor),
        )
    }
}
