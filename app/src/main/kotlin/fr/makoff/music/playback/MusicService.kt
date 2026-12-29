/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

@file:Suppress("DEPRECATION")

package fr.makoff.music.playback

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.database.SQLException
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import fr.makoff.music.playback.addons.AudioAddon
import fr.makoff.music.playback.addons.AudioAddons
import fr.makoff.music.playback.addons.SponsorBlock
import fr.makoff.music.playback.addons.enabledSoundEffects
import fr.makoff.music.playback.audio.VolumeNormalizationAudioProcessor
import fr.makoff.music.utils.safeDataStoreEdit
import android.net.ConnectivityManager
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.LruCache
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.core.app.ServiceCompat
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Player.EVENT_POSITION_DISCONTINUITY
import androidx.media3.common.Player.EVENT_TIMELINE_CHANGED
import androidx.media3.common.Player.REPEAT_MODE_ALL
import androidx.media3.common.Player.REPEAT_MODE_OFF
import androidx.media3.common.Player.REPEAT_MODE_ONE
import androidx.media3.common.Player.STATE_IDLE
import androidx.media3.common.Timeline
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.PlaybackStats
import androidx.media3.exoplayer.analytics.PlaybackStatsListener
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaController
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.MoreExecutors
import fr.makoff.music.innertube.YouTube
import fr.makoff.music.innertube.models.SongItem
import fr.makoff.music.innertube.models.WatchEndpoint
import fr.makoff.music.innertubex.extraction.ContentHints
import fr.makoff.music.MainActivity
import fr.makoff.music.R
import fr.makoff.music.constants.AddToPlaylistPosition
import fr.makoff.music.constants.AddToPlaylistPositionKey
import fr.makoff.music.constants.AndroidAutoTargetPlaylistKey
import fr.makoff.music.constants.AudioNormalizationKey
import fr.makoff.music.constants.RawYouTubeAudioMigrationKey
import fr.makoff.music.constants.VarispeedKey
import fr.makoff.music.constants.AudioOffload
import fr.makoff.music.constants.AudioQualityKey
import fr.makoff.music.constants.AudioTrackPlaybackParamsKey
import fr.makoff.music.constants.AutoDownloadOnLikeKey
import fr.makoff.music.constants.AutoLoadMoreKey
import fr.makoff.music.constants.AutoSkipNextOnErrorKey
import fr.makoff.music.constants.AutoplayKey
import fr.makoff.music.constants.CrossfadeDurationKey
import fr.makoff.music.constants.CrossfadeEnabledKey
import fr.makoff.music.constants.CrossfadeGaplessKey
import fr.makoff.music.constants.DisableLoadMoreWhenRepeatAllKey
import fr.makoff.music.constants.EnableSongCacheKey
import fr.makoff.music.constants.HideExplicitKey
import fr.makoff.music.constants.SoundProofSkipAiKey
import fr.makoff.music.constants.SoundProofRefreshGenerationKey
import fr.makoff.music.constants.SponsorBlockEnabledKey
import fr.makoff.music.constants.HideVideoSongsKey
import fr.makoff.music.constants.HistoryDuration
import fr.makoff.music.constants.MediaSessionConstants
import fr.makoff.music.constants.MediaSessionConstants.CommandAddToTargetPlaylist
import fr.makoff.music.constants.MediaSessionConstants.CommandToggleLike
import fr.makoff.music.constants.MediaSessionConstants.CommandToggleRepeatMode
import fr.makoff.music.constants.MediaSessionConstants.CommandToggleShuffle
import fr.makoff.music.constants.MediaSessionConstants.CommandToggleStartRadio
import fr.makoff.music.constants.PauseListenHistoryKey
import fr.makoff.music.constants.YtmSyncKey
import fr.makoff.music.constants.PauseOnMute
import fr.makoff.music.constants.PersistentQueueKey
import fr.makoff.music.constants.PersistentShuffleAcrossQueuesKey
import fr.makoff.music.constants.PlayerVolumeKey
import fr.makoff.music.constants.PreventDuplicateTracksInQueueKey
import fr.makoff.music.constants.RememberShuffleAndRepeatKey
import fr.makoff.music.constants.RepeatModeKey
import fr.makoff.music.constants.ResumeOnBluetoothConnectKey
import fr.makoff.music.constants.ShuffleModeKey
import fr.makoff.music.constants.ShufflePlaylistFirstKey
import fr.makoff.music.constants.RandomModeKey
import fr.makoff.music.constants.SimilarContent
import fr.makoff.music.constants.SkipSilenceInstantKey
import fr.makoff.music.constants.SkipSilenceKey
import fr.makoff.music.constants.StopMusicOnTaskClearKey
import fr.makoff.music.db.MusicDatabase
import fr.makoff.music.db.entities.Event
import fr.makoff.music.db.entities.FormatEntity
import fr.makoff.music.db.entities.PlaylistEntity
import fr.makoff.music.db.entities.RelatedSongMap
import fr.makoff.music.db.entities.Song
import fr.makoff.music.di.DownloadCache
import fr.makoff.music.di.PlayerCache
import fr.makoff.music.eq.EqualizerService
import fr.makoff.music.eq.audio.CustomEqualizerAudioProcessor
import fr.makoff.music.eq.data.EQProfileRepository
import fr.makoff.music.extensions.SilentHandler
import fr.makoff.music.extensions.collect
import fr.makoff.music.extensions.collectLatest
import fr.makoff.music.extensions.currentMetadata
import fr.makoff.music.extensions.findNextMediaItemById
import fr.makoff.music.extensions.mediaItems
import fr.makoff.music.extensions.metadata
import fr.makoff.music.extensions.isInternetConnected
import fr.makoff.music.extensions.setOffloadEnabled
import fr.makoff.music.extensions.toEnum
import fr.makoff.music.extensions.toMediaItem
import fr.makoff.music.extensions.toPersistQueue
import fr.makoff.music.extensions.toQueue
import fr.makoff.music.models.MediaMetadata
import fr.makoff.music.models.PersistPlayerState
import fr.makoff.music.models.PersistQueue
import fr.makoff.music.models.toMediaMetadata
import fr.makoff.music.playback.audio.SilenceDetectorAudioProcessor
import fr.makoff.music.playback.audio.SoundEffect
import fr.makoff.music.playback.audio.SoundEnhancerAudioProcessor
import fr.makoff.music.playback.queues.EmptyQueue
import fr.makoff.music.playback.queues.ListQueue
import fr.makoff.music.playback.queues.Queue
import fr.makoff.music.playback.queues.RandomMixQueue
import fr.makoff.music.playback.queues.YouTubeQueue
import fr.makoff.music.playback.queues.YouTubePlaylistQueue
import fr.makoff.music.playback.queues.filterExplicit
import fr.makoff.music.playback.queues.filterVideoSongs
import fr.makoff.music.constants.LoudnessLevel
import fr.makoff.music.constants.LoudnessLevelKey
import fr.makoff.music.utils.CoilBitmapLoader
import fr.makoff.music.utils.NetworkConnectivityObserver
import fr.makoff.music.utils.SyncUtils
import fr.makoff.music.utils.getArtistSeparator
import fr.makoff.music.utils.joinToArtistString
import fr.makoff.music.utils.InnerTubeXPlayer
import fr.makoff.music.innertube.models.YouTubeClient
import fr.makoff.music.utils.dataStore
import fr.makoff.music.utils.get
import fr.makoff.music.utils.reportException
import fr.makoff.music.widget.MusicWidgetManager
import fr.makoff.music.widget.MusicWidgetReceiver
import fr.makoff.music.widget.PlaylistWidgetReceiver
import fr.makoff.music.ui.utils.resize
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlin.coroutines.coroutineContext
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import timber.log.Timber
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.time.LocalDateTime
import javax.inject.Inject
import kotlin.random.Random
import java.util.Collections

private const val INSTANT_SILENCE_SKIP_STEP_MS = 15_000L
private const val INSTANT_SILENCE_SKIP_SETTLE_MS = 350L

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@androidx.annotation.OptIn(UnstableApi::class)
@AndroidEntryPoint
class MusicService :
    MediaLibraryService(),
    Player.Listener,
    PlaybackStatsListener.Callback {
    @Inject
    lateinit var database: MusicDatabase

    @Inject
    lateinit var syncUtils: SyncUtils

    @Inject
    lateinit var downloadUtil: DownloadUtil

    @Inject
    lateinit var mediaLibrarySessionCallback: MediaLibrarySessionCallback

    @Inject
    lateinit var equalizerService: EqualizerService

    @Inject
    lateinit var eqProfileRepository: EQProfileRepository

    @Inject
    lateinit var widgetManager: MusicWidgetManager


    private lateinit var audioManager: AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    private var lastAudioFocusState = AudioManager.AUDIOFOCUS_NONE
    private var wasPlayingBeforeAudioFocusLoss = false
    private var hasAudioFocus = false
    private var reentrantFocusGain = false
    private var wasPlayingBeforeVolumeMute = false
    private var isPausedByVolumeMute = false

    private var crossfadeEnabled = false
    private var crossfadeDuration = 5000f
    private var crossfadeGapless = true
    private var crossfadeMessage: PlayerMessage? = null

    private val secondaryPlayerListener =
        object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val addonFailed = secondaryPlayer?.currentMediaItem?.mediaId?.let(::markAddonFailed) == true
                if (!addonFailed) Timber.tag(TAG).e(error, "Secondary player error")
                secondaryPlayer?.let { failedPlayer ->
                    failedPlayer.removeListener(this)
                    failedPlayer.stop()
                    failedPlayer.clearMediaItems()
                    releaseExoPlayer(failedPlayer)
                }
                secondaryPlayer = null
            }
        }

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private val binder = MusicBinder()

    inner class MusicBinder : Binder() {
        val service: MusicService
            get() = this@MusicService
    }

    private lateinit var connectivityManager: ConnectivityManager
    lateinit var connectivityObserver: NetworkConnectivityObserver
    val waitingForNetworkConnection = MutableStateFlow(false)
    private val isNetworkConnected = MutableStateFlow(false)
    val currentStreamClient = MutableStateFlow<String?>(null)

    private lateinit var audioQuality: fr.makoff.music.constants.AudioQuality

    private var currentQueue: Queue = EmptyQueue
    var queueTitle: String? = null

    val currentMediaMetadata = MutableStateFlow<fr.makoff.music.models.MediaMetadata?>(null)
    private val currentSong =
        currentMediaMetadata
            .flatMapLatest { mediaMetadata ->
                database.song(mediaMetadata?.id)
            }.stateIn(scope, SharingStarted.Lazily, null)
    private val currentFormat =
        currentMediaMetadata.flatMapLatest { mediaMetadata ->
            database.format(mediaMetadata?.id)
        }

    lateinit var playerVolume: MutableStateFlow<Float>
    val isMuted = MutableStateFlow(false)
    private val audioFocusVolumeMultiplier = MutableStateFlow(1f)

    fun toggleMute() {
        val newMutedState = !isMuted.value
        isMuted.value = newMutedState
        applyEffectiveVolume()
    }

    fun setMuted(muted: Boolean) {
        isMuted.value = muted
        applyEffectiveVolume()
    }

    private fun calculateEffectiveVolume(
        volume: Float = playerVolume.value,
        muted: Boolean = isMuted.value,
        focusMultiplier: Float = audioFocusVolumeMultiplier.value,
    ): Float {
        if (muted) return 0f
        return (volume * focusMultiplier).coerceIn(0f, 1f)
    }

    private fun applyEffectiveVolume() {
        if (!::player.isInitialized || isCrossfading) return
        player.volume = calculateEffectiveVolume()
    }


    @Inject
    @PlayerCache
    lateinit var playerCache: Cache

    @Inject
    @DownloadCache
    lateinit var downloadCache: Cache

    lateinit var player: ExoPlayer
        private set
    private var secondaryPlayer: ExoPlayer? = null
    private var fadingPlayer: ExoPlayer? = null
    private var isCrossfading = false
    private var crossfadeJob: Job? = null
    private var taskCleared = false
    private var lastSavedPlayerState: PersistPlayerState? = null
    private var mediaSession: MediaLibrarySession? = null
    private var controllerFuture: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null

    private val playerInitialized = MutableStateFlow(false)
    val isPlayerReady: kotlinx.coroutines.flow.StateFlow<Boolean> = playerInitialized.asStateFlow()

    // Single batch-read of all DataStore preferences needed during onCreate().
    // Populated once at the very top of onCreate() to replace 15+ individual
    // runBlocking reads that were each blocking the main thread.
    @Volatile
    private var startupPrefs: Preferences? = null

    private val _playerFlow = MutableStateFlow<ExoPlayer?>(null)
    val playerFlow = _playerFlow.asStateFlow()

    private val playerSilenceProcessors = HashMap<Player, SilenceDetectorAudioProcessor>()

    private val instantSilenceSkipEnabled = MutableStateFlow(false)

    private var isAudioEffectSessionOpened = false
    private var openedAudioEffectSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private val playerNormalizationProcessors = HashMap<Player, VolumeNormalizationAudioProcessor>()
    private val playerEqualizerProcessors = HashMap<Player, CustomEqualizerAudioProcessor>()

    private var loudnessSetupJob: Job? = null
    private var loudnessSetupGeneration: Long = 0L

    @Volatile
    private var normalizationEnabledCached: Boolean = false

    @Volatile
    private var loudnessLevelCached: LoudnessLevel = LoudnessLevel.DEFAULT

    private var cachedNormalizationMediaId: String? = null
    private var cachedNormalizationGainMb: Int? = null
    private var cachedNormalizationEnabled: Boolean = false

    @Volatile private var isScreenOff = false
    @Volatile
    private var latestMediaNotification: Notification? = null


    val automixItems = MutableStateFlow<List<MediaItem>>(emptyList())

    // Tracks the original queue size to distinguish original items from auto-added ones
    private var originalQueueSize: Int = 0

    private var consecutivePlaybackErr = 0
    private var retryJob: Job? = null
    private var retryCount = 0
    private var initialBufferRecoveryJob: Job? = null
    private val bufferStallRecovery = BufferStallRecoveryPolicy()
    // True only when stopOnError() paused playback purely because of a network outage
    // (waitOnNetworkError exhausting its attempts). Lets triggerRetry() know it's safe —
    // and necessary — to explicitly resume playback once connectivity returns, rather than
    // leaving the player "prepared but paused" forever.
    private var pausedDueToNetworkError = false
    private var silenceSkipJob: Job? = null
    private val queueSaver by lazy { QueueSaver(scope) }

    // Cached preferences to avoid runBlocking DataStore reads in hot paths
    @Volatile
    private var cachedPersistentQueue = true
    @Volatile
    private var cachedAutoplay = true
    @Volatile internal var cachedRandomMode = false
        private set
    @Volatile
    private var cachedDisableLoadMoreWhenRepeatAll = false
    @Volatile
    private var cachedHideExplicit = false
    @Volatile
    private var cachedHideVideoSongs = false
    @Volatile
    private var cachedSoundProofSkipAi = false
    private var consecutiveSoundProofAutoSkips = 0
    private var soundProofCheckJob: Job? = null
    private val soundProofRepository by lazy { SoundProofRepository(applicationContext) }
    @Volatile
    private var cachedShufflePlaylistFirst = false
    @Volatile
    private var cachedPersistentShuffleAcrossQueues = false
    @Volatile
    private var cachedAutoLoadMore = true
    @Volatile private var cachedSimilarContent = true

    // URL cache for stream URLs - class-level so it can be invalidated on errors
    private val songUrlCache = StreamUrlCache()
    private val activeAddonStreams = LruCache<String, AudioAddons.Stream>(32)
    private val addonFailures = LruCache<String, Long>(32)
    @Volatile private var audioAddons: List<AudioAddon> = emptyList()
    @Volatile private var soundEffects: Set<SoundEffect> = emptySet()
    private var sponsorBlockEnabled = false
    private var sponsorBlockJob: Job? = null

    private fun markAddonFailed(mediaId: String): Boolean {
        if (activeAddonStreams.remove(mediaId) == null) return false
        addonFailures.put(mediaId, SystemClock.elapsedRealtime() + 60_000)
        return true
    }

    // Tracks mediaIds for which a recoverSong() coroutine is currently in flight.
    //
    // resolveDataSpec() (createDataSourceFactory()) calls recoverSong() on every
    // dataSpec/chunk resolution, not just once per song. For a song cached a long
    // time ago the cache index can be fragmented into many small CacheSpans
    // (interrupted downloads, LeastRecentlyUsedCacheEvictor reclaiming arbitrary
    // spans), so a single playback can re-resolve dozens or hundreds of times in a
    // very short window. Without this guard, every single resolve would launch its
    // own coroutine doing a Room read + a hop to Dispatchers.Main + a Room
    // transaction — all redundant, since they all converge on the same mediaId and
    // mostly no-op. If those launches outpace how fast they can drain (e.g. the
    // Main thread is busy with playback/UI work), dozens of them pile up in memory
    // at once, which is enough to blow past this app's heap limit on low-RAM
    // devices and surface as an OutOfMemoryError that looks like a leak.
    //
    // This set makes recoverSong() effectively a no-op while a call for the same
    // mediaId is already running, so at most one is ever in flight per song.
    private val recoveringSongs = Collections.synchronizedSet(mutableSetOf<String>())

    private val sessionKey
        get() = YouTube.dataSyncId.takeIf { !it.isNullOrBlank() }
            ?: YouTube.visitorData.takeIf { !it.isNullOrBlank() }
            ?: ""

    private fun cacheKey(mediaId: String) = "${sessionKey}:${YouTube.authUser}:${YouTube.cookie.orEmpty().hashCode()}:$mediaId"

    private val historyTrackingCache = Collections.synchronizedMap(
        object : LinkedHashMap<String, YouTubeListeningHistoryReporter.Tracking>(0, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, YouTubeListeningHistoryReporter.Tracking>,
            ): Boolean = size > 350
        }
    )

    // A WEB_REMIX playback response provides account-bound statistics URLs even
    // when the actual audio was served from a guest/embedded fallback client.
    // Throttle authenticated lookups to avoid hammering YouTube during skips.
    private val historyLookupAt = Collections.synchronizedMap(
        object : LinkedHashMap<String, Long>(0, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>): Boolean =
                size > 350
        }
    )

    private val youtubeHistoryReporter = YouTubeListeningHistoryReporter(
        sendPlayback = { url, cpn, format ->
            YouTube.registerPlayback(playbackTracking = url, cpn = cpn, format = format)
                .onFailure { Timber.tag(TAG).w("YouTube history playback registration rejected") }
                .isSuccess
        },
        sendWatchtime = { url, cpn, startSeconds, endSeconds, currentSeconds, realSeconds, final, format ->
            YouTube.registerWatchtime(
                watchtimeTracking = url,
                cpn = cpn,
                startSeconds = startSeconds,
                endSeconds = endSeconds,
                currentSeconds = currentSeconds,
                realSeconds = realSeconds,
                final = final,
                format = format,
            ).onFailure { Timber.tag(TAG).w("YouTube history watchtime registration rejected") }
                .isSuccess
        },
    )

    // Flag to bypass cache when quality changes - forces fresh stream fetch
    private val bypassCacheForQualityChange = mutableSetOf<String>()

    private var currentMediaIdRetryCount = mutableMapOf<String, Int>()
    private val MAX_RETRY_PER_SONG = 3
    private val RETRY_DELAY_MS = 1000L

    // Track failed songs to prevent infinite retry loops
    private val recentlyFailedSongs = mutableSetOf<String>()
    private var failedSongsClearJob: Job? = null

    var castConnectionHandler: CastConnectionHandler? = null
        private set

    private val screenStateReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        isScreenOff = true
                        stopWidgetUpdates()
                    }

                    Intent.ACTION_SCREEN_ON -> {
                        isScreenOff = false
                        if (::player.isInitialized && player.isPlaying) {
                            startWidgetUpdates()
                        }
                    }
                }
            }
        }

    private val audioDeviceCallback =
        object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                super.onAudioDevicesAdded(addedDevices)
                val hasBluetooth =
                    addedDevices?.any {
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                    } == true

                if (hasBluetooth) {
                    if (dataStore.get(ResumeOnBluetoothConnectKey, false)) {
                        if (player.playbackState == Player.STATE_READY && !player.isPlaying) {
                            player.play()
                        }
                    }
                }
            }
        }

    override fun onCreate() {
        super.onCreate()
        scope.launch { AudioAddons.sources(this@MusicService).collect { audioAddons = it } }
        isRunning = true
        shutdownDeferred = kotlinx.coroutines.CompletableDeferred<Unit>()

        setListener(
            object : MediaSessionService.Listener {
                override fun onForegroundServiceStartNotAllowedException() {
                    handleForegroundServiceStartNotAllowed(null)
                }
            },
        )

        playerInitialized.value = false

        // Call startForeground() as early as possible to satisfy the
        // 5-second timeout imposed by Context.startForegroundService().
        // On some OEMs (e.g. MIUI), even a DataStore read can be slow
        // enough to miss the window, so we promote before any I/O.
        ensureForegroundChannelExists()
        if (!ensureStartedAsForegroundOrStop()) {
            return
        }

        // Read ALL startup preferences in one shot so that subsequent code
        // never calls dataStore.get() (which does runBlocking internally).
        // This consolidates ~15 main-thread-blocking DataStore reads into 1.
        // One-time reset of previously stored DSP/volume settings. Keep the
        // user's downloads, playlists and EQ profiles; only deactivate the
        // active EQ for the requested unprocessed YouTube Music sound.
        // After migration, users can explicitly opt into an effect again.
        startupPrefs = runBlocking(Dispatchers.IO) {
            var prefs = dataStore.data.first()
            if (prefs[RawYouTubeAudioMigrationKey] != true) {
                dataStore.edit { settings ->
                    settings[AudioQualityKey] = fr.makoff.music.constants.AudioQuality.HIGH.name
                    settings[AudioNormalizationKey] = false
                    settings[SkipSilenceKey] = false
                    settings[SkipSilenceInstantKey] = false
                    settings[CrossfadeEnabledKey] = false
                    settings[VarispeedKey] = false
                    settings[AudioOffload] = false
                    settings[PlayerVolumeKey] = 1f
                    settings[AutoplayKey] = true
                    settings[AutoLoadMoreKey] = true
                    settings[SimilarContent] = true
                    settings[RawYouTubeAudioMigrationKey] = true
                }
                eqProfileRepository.setActiveProfile(null)
                // Enabled third-party source add-ons can supply lower-quality
                // audio and add up to three seconds to every track change.
                // Preserve all custom manifests, but make original YouTube
                // Music the source again until the user explicitly opts in.
                if (!AudioAddons.update(this@MusicService) { sources ->
                        sources.map { it.copy(enabled = false) }
                    }
                ) Timber.tag(TAG).w("Could not reset custom audio sources")
                prefs = dataStore.data.first()
            }
            prefs
        }

        // 3. Connect the processor to the service
        // handled in createExoPlayer

        seedLoudnessCacheFromPrefs()

        val defaultMediaNotificationProvider =
            DefaultMediaNotificationProvider(
                this,
                { NOTIFICATION_ID },
                CHANNEL_ID,
                R.string.music_player,
            ).apply {
                setSmallIcon(R.drawable.small_icon)
            }

        setMediaNotificationProvider(
            object : MediaNotification.Provider {
                override fun createNotification(
                    mediaSession: MediaSession,
                    mediaButtonPreferences: ImmutableList<CommandButton>,
                    actionFactory: MediaNotification.ActionFactory,
                    onNotificationChangedCallback: MediaNotification.Provider.Callback,
                ): MediaNotification {
                    val trackingCallback =
                        MediaNotification.Provider.Callback { notification ->
                            if (taskCleared) return@Callback
                            latestMediaNotification = notification.notification
                            onNotificationChangedCallback.onNotificationChanged(notification)
                        }

                    return defaultMediaNotificationProvider
                        .createNotification(
                            mediaSession,
                            mediaButtonPreferences,
                            actionFactory,
                            trackingCallback,
                        ).also { mediaNotification ->
                            latestMediaNotification = mediaNotification.notification
                        }
                }

                override fun handleCustomCommand(
                    session: MediaSession,
                    action: String,
                    extras: Bundle,
                ): Boolean = defaultMediaNotificationProvider.handleCustomCommand(session, action, extras)

                override fun getNotificationChannelInfo(): MediaNotification.Provider.NotificationChannelInfo =
                    defaultMediaNotificationProvider.notificationChannelInfo
            },
        )
        player = createExoPlayer(prefs = startupPrefs!!)
        player.addListener(this@MusicService)

        playerInitialized.value = true
        Timber.tag(TAG).d("Player successfully initialized")
        startYouTubeListeningHistoryReporting()

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        setupAudioFocusRequest()

        mediaLibrarySessionCallback.apply {
            service = this@MusicService
            toggleLike = ::toggleLike
            toggleStartRadio = ::toggleStartRadio
            toggleLibrary = ::toggleLibrary
            addToTargetPlaylist = ::addToTargetPlaylist
        }
        mediaSession =
            MediaLibrarySession
                .Builder(this, player, mediaLibrarySessionCallback)
                .setSessionActivity(
                    PendingIntent.getActivity(
                        this,
                        0,
                        Intent(this, MainActivity::class.java),
                        PendingIntent.FLAG_IMMUTABLE,
                    ),
                ).setBitmapLoader(CoilBitmapLoader(this, scope))
                .build()
        if (startupPrefs!![RememberShuffleAndRepeatKey] ?: true) {
            player.repeatMode = startupPrefs!![RepeatModeKey] ?: REPEAT_MODE_OFF
            player.shuffleModeEnabled = startupPrefs!![ShuffleModeKey] ?: false
        }

        // Keep a connected controller so that notification works
        val sessionToken = SessionToken(this, ComponentName(this, MusicService::class.java))
        controllerFuture = MediaController.Builder(this, sessionToken).buildAsync()
        controllerFuture?.addListener({
            try {
                controllerFuture?.get()
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Failed to initialize MediaController")
                controllerFuture = null
                stopSelf()
            }
        }, MoreExecutors.directExecutor())

        connectivityManager = getSystemService()!!
        connectivityObserver = NetworkConnectivityObserver(this)

        isScreenOff = getSystemService<PowerManager>()?.isInteractive == false
        val screenStateFilter =
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
        registerReceiver(screenStateReceiver, screenStateFilter)

        audioManager.registerAudioDeviceCallback(audioDeviceCallback, null)

        audioQuality = startupPrefs!![AudioQualityKey]?.let { value ->
            if (value == "VERY_HIGH") fr.makoff.music.constants.AudioQuality.HIGH
            else fr.makoff.music.constants.AudioQuality.entries.find { it.name == value }
        } ?: fr.makoff.music.constants.AudioQuality.HIGH
        playerVolume = MutableStateFlow((startupPrefs!![PlayerVolumeKey] ?: 1f).coerceIn(0f, 1f))

        initializeCast()


        // 4. Watch for EQ profile changes
        scope.launch {
            eqProfileRepository.activeProfile.collect { profile ->
                if (profile != null) {
                    val result = equalizerService.applyProfile(profile)
                    if (result.isSuccess && player.playbackState == Player.STATE_READY && player.isPlaying) {
                        // Instant update: flush buffers and seek slightly to re-process audio
                        player.seekTo(player.currentPosition)
                    }
                } else {
                    equalizerService.disable()
                    if (player.playbackState == Player.STATE_READY && player.isPlaying) {
                        player.seekTo(player.currentPosition)
                    }
                }
            }
        }

        scope.launch {
            connectivityObserver.networkStatus.collect { isConnected ->
                isNetworkConnected.value = isConnected
                if (isConnected && waitingForNetworkConnection.value) {
                    triggerRetry()
                }
                if (playerInitialized.value) updateInitialBufferRecovery(player.playbackState)
                if (isConnected && playerInitialized.value) {
                    scheduleAutoplayRecommendations()
                    if (continuousPlaybackAllowed() && player.playbackState == Player.STATE_ENDED) {
                        requestNextSongOnDemand(automatic = true)
                    }
                }
            }
        }

        scope.launch {
            var previous = emptyMap<String, Pair<Int, android.net.Uri>>()
            downloadUtil.downloads.collect { downloads ->
                val id = player.currentMediaItem?.mediaId
                val ready = id?.let(downloads::get)?.takeIf {
                    it.state == androidx.media3.exoplayer.offline.Download.STATE_COMPLETED
                }
                val next = downloads.mapValues { (_, value) -> value.state to value.request.uri }
                val changed = id != null && ready != null && previous[id] != next[id]
                previous = next
                if (changed && playerInitialized.value) rebuildOfflineSource()
            }
        }

        // Watch for audio quality setting changes
        var isFirstQualityEmit = true
        scope.launch {
            dataStore.data
                .map {
                    it[AudioQualityKey]?.let { value ->
                        if (value == "VERY_HIGH") fr.makoff.music.constants.AudioQuality.HIGH
                        else fr.makoff.music.constants.AudioQuality.entries.find { it.name == value }
                    } ?: fr.makoff.music.constants.AudioQuality.HIGH
                }.distinctUntilChanged()
                .collect { newQuality ->
                    val oldQuality = audioQuality
                    audioQuality = newQuality

                    if (isFirstQualityEmit) {
                        isFirstQualityEmit = false
                        Timber.tag(TAG).i("QUALITY INIT: $newQuality")
                        return@collect
                    }

                    Timber.tag(TAG).i("QUALITY CHANGED: $oldQuality -> $newQuality")

                    val mediaId = player.currentMediaItem?.mediaId
                    val currentPosition = player.currentPosition
                    val wasPlaying = player.playWhenReady
                    val currentIndex = player.currentMediaItemIndex
                    val completedDownload = mediaId?.let { id ->
                        downloadUtil.downloads.value[id]?.state == androidx.media3.exoplayer.offline.Download.STATE_COMPLETED ||
                            ContentMetadata.getContentLength(downloadCache.getContentMetadata(id)).let { size ->
                                size > 0 && downloadCache.isCached(id, 0, size)
                            }
                    } == true
                    if (mediaId != null && !completedDownload) player.stop()
                    // Queued URLs and streaming bytes must not retain the previous quality.
                    songUrlCache.invalidateAll()
                    runBlocking(Dispatchers.IO) {
                        playerCache.keys.toList().forEach { id ->
                            runCatching { playerCache.removeResource(id) }
                                .onFailure { Timber.tag(TAG).w(it, "Could not clear streaming cache after quality change") }
                        }
                    }
                    // Existing downloads keep their original encoding until explicitly downloaded again.
                    if (mediaId == null || completedDownload) return@collect
                    bypassCacheForQualityChange.add(mediaId)
                    player.seekTo(currentIndex, currentPosition)
                    player.prepare()
                    if (wasPlaying) {
                        player.play()
                    }
                }
        }

        combine(
            playerVolume,
            isMuted,
            audioFocusVolumeMultiplier,
        ) { volume, muted, focusMultiplier ->
            calculateEffectiveVolume(
                volume = volume,
                muted = muted,
                focusMultiplier = focusMultiplier,
            )
        }.collectLatest(scope) {
            if (!isCrossfading) {
                player.volume = it
            }
        }

        playerVolume.debounce(1000).collect(scope) { volume ->
            safeDataStoreEdit { settings ->
                settings[PlayerVolumeKey] = volume
            }
        }

        currentSong.debounce(1000).collect(scope) { song ->
            updateNotification()
            updateWidgetUI(player.isPlaying)
            // Queue media items can initially lack artist credits. Retry the
            // SoundProof lookup as soon as Room hydrates the active song,
            // otherwise the first track silently bypasses the enabled filter.
            if (cachedSoundProofSkipAi && song?.song?.id == player.currentMediaItem?.mediaId) {
                checkSoundProofForCurrent(player.currentMediaItem)
            }
        }

        dataStore.data
            .map { it[SponsorBlockEnabledKey] ?: false }
            .distinctUntilChanged()
            .collect(scope) { enabled ->
                sponsorBlockEnabled = enabled
                watchSponsorBlockSegments(player.currentMediaItem)
            }

        // Community database downloads happen only after explicit opt-in.
        // The dump is cached on device; no artist or track name is sent online.
        dataStore.data
            .map { (it[SoundProofSkipAiKey] ?: false) to (it[SoundProofRefreshGenerationKey] ?: 0L) }
            .distinctUntilChanged()
            .collect(scope) { (enabled, generation) ->
                val justEnabled = enabled && !cachedSoundProofSkipAi
                cachedSoundProofSkipAi = enabled
                if (!enabled) {
                    consecutiveSoundProofAutoSkips = 0
                    soundProofCheckJob?.cancel()
                } else {
                    // A manual Settings refresh updates the same on-device dump.
                    // Reload it in this long-lived service even if the file
                    // timestamp has coarse resolution, and apply immediately.
                    scope.launch {
                        if (!justEnabled && generation > 0L) soundProofRepository.invalidateCachedIndex()
                        if (cachedSoundProofSkipAi) checkSoundProofForCurrent(player.currentMediaItem)
                    }
                    if (justEnabled) {
                        scope.launch(Dispatchers.IO) {
                            soundProofRepository.refresh()
                            withContext(Dispatchers.Main) {
                                if (cachedSoundProofSkipAi) checkSoundProofForCurrent(player.currentMediaItem)
                            }
                        }
                    }
                }
            }

        dataStore.data
            .map { (it[SkipSilenceKey] ?: false) to (it[SkipSilenceInstantKey] ?: false) }
            .distinctUntilChanged()
            .collectLatest(scope) { (skipSilence, instantSkip) ->
                player.skipSilenceEnabled = skipSilence
                secondaryPlayer?.skipSilenceEnabled = skipSilence

                val enableInstant = skipSilence && instantSkip
                instantSilenceSkipEnabled.value = enableInstant

                playerSilenceProcessors.values.forEach { processor ->
                    processor.instantModeEnabled = enableInstant
                    if (!enableInstant) {
                        processor.resetTracking()
                    }
                }

                if (!enableInstant) {
                    silenceSkipJob?.cancel()
                }
            }

        combine(
            currentFormat,
            dataStore.data
                .map { it[AudioNormalizationKey] ?: false }
                .distinctUntilChanged(),
            dataStore.data
                .map { prefs -> prefs[LoudnessLevelKey].toEnum(LoudnessLevel.DEFAULT) }
                .distinctUntilChanged(),
        ) { format, normalizeAudio, loudnessLevel ->
            Triple(format, normalizeAudio, loudnessLevel)
        }.collectLatest(scope) { (_, normalizeAudio, loudnessLevel) ->
            normalizationEnabledCached = normalizeAudio
            loudnessLevelCached = loudnessLevel
            setupAudioNormalization()
        }

        combine(
            dataStore.data.map { it[AudioOffload] ?: false },
            dataStore.data.map { it[CrossfadeEnabledKey] ?: false },
            dataStore.data.map { it.enabledSoundEffects() }.distinctUntilChanged(),
        ) { offloadPref, crossfadeEnabled, effects ->
            soundEffects = effects
            // Crossfade needs volume ramps, and offloaded audio bypasses the sound add-ons.
            offloadPref && !crossfadeEnabled && effects.isEmpty()
        }.distinctUntilChanged()
            .collectLatest(scope) { useOffload ->
                player.setOffloadEnabled(useOffload)
                secondaryPlayer?.setOffloadEnabled(useOffload)
            }

        var isFirstAudioTrackParamsEmit = true
        dataStore.data
            .map { it[AudioTrackPlaybackParamsKey] ?: true }
            .distinctUntilChanged()
            .collectLatest(scope) { useAudioTrackParams ->
                if (isFirstAudioTrackParamsEmit) {
                    isFirstAudioTrackParamsEmit = false
                    return@collectLatest
                }

                Timber.tag("MusicService").i("AudioTrackPlaybackParams changed to: $useAudioTrackParams")

                val currentIndex = player.currentMediaItemIndex
                val currentPosition = player.currentPosition
                val playWhenReady = player.playWhenReady
                val repeatMode = player.repeatMode
                val shuffleModeEnabled = player.shuffleModeEnabled
                val shuffleOrder = player.shuffleOrder
                val playbackParameters = player.playbackParameters
                val volume = player.volume
                val mediaItems = List(player.mediaItemCount) { index ->
                    player.getMediaItemAt(index)
                }

                player.removeListener(this)
                releaseExoPlayer(player)

                val newPlayer = createExoPlayer()
                newPlayer.addListener(this@MusicService)


                try {
                    mediaSession?.let { (it as MediaSession).player = newPlayer }
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Failed to swap player in MediaSession")
                }

                newPlayer.setMediaItems(mediaItems, currentIndex, currentPosition)
                newPlayer.repeatMode = repeatMode
                newPlayer.shuffleModeEnabled = shuffleModeEnabled
                newPlayer.setShuffleOrder(shuffleOrder)
                newPlayer.playbackParameters = playbackParameters
                newPlayer.volume = volume
                newPlayer.playWhenReady = playWhenReady
                newPlayer.prepare()

                player = newPlayer
                _playerFlow.value = newPlayer

                Timber.tag("MusicService").i("Player recreated with AudioTrackPlaybackParams: $useAudioTrackParams")
            }

        dataStore.data.map { prefs ->
            Triple(
                prefs[CrossfadeEnabledKey] ?: false,
                prefs[CrossfadeDurationKey] ?: 5f,
                prefs[CrossfadeGaplessKey] ?: true,
            )
        }.distinctUntilChanged()
            .collect(scope) { (enabled, duration, gapless) ->
                crossfadeEnabled = enabled
                crossfadeDuration = duration * 1000f
                crossfadeGapless = gapless
                scheduleCrossfade()
            }

        // Observe and cache common preferences to avoid runBlocking reads in playback callbacks
        scope.launch {
            dataStore.data.map { it[PersistentQueueKey] ?: true }.distinctUntilChanged().collect { cachedPersistentQueue = it }
        }
        scope.launch {
            dataStore.data.map { it[AutoplayKey] ?: true }.distinctUntilChanged().collect {
                cachedAutoplay = it
                if (it) scheduleAutoplayRecommendations()
                else {
                    refillWatchJob?.cancel()
                    recommendationsJob?.cancel()
                }
            }
        }
        cachedRandomMode = startupPrefs!![RandomModeKey] ?: false
        scope.launch {
            dataStore.data.map { it[RandomModeKey] ?: false }.distinctUntilChanged().collect { cachedRandomMode = it }
        }
        scope.launch {
            dataStore.data.map { it[DisableLoadMoreWhenRepeatAllKey] ?: false }.distinctUntilChanged().collect { cachedDisableLoadMoreWhenRepeatAll = it }
        }
        scope.launch {
            dataStore.data.map { it[HideExplicitKey] ?: false }.distinctUntilChanged().collect { cachedHideExplicit = it }
        }
        scope.launch {
            dataStore.data.map { it[HideVideoSongsKey] ?: false }.distinctUntilChanged().collect { cachedHideVideoSongs = it }
        }
        scope.launch {
            dataStore.data.map { it[ShufflePlaylistFirstKey] ?: false }.distinctUntilChanged().collect { cachedShufflePlaylistFirst = it }
        }
        cachedPersistentShuffleAcrossQueues = startupPrefs!![PersistentShuffleAcrossQueuesKey] ?: false
        scope.launch {
            dataStore.data.map { it[PersistentShuffleAcrossQueuesKey] ?: false }.distinctUntilChanged()
                .collect { cachedPersistentShuffleAcrossQueues = it }
        }
        scope.launch {
            dataStore.data.map { it[AutoLoadMoreKey] ?: true }.distinctUntilChanged().collect { cachedAutoLoadMore = it }
        }
        scope.launch {
            dataStore.data.map { it[SimilarContent] ?: true }.distinctUntilChanged().collect {
                cachedSimilarContent = it
                if (!it) automixItems.value = emptyList()
            }
        }
        if (startupPrefs!![PersistentQueueKey] ?: true) {
            val queueFile = filesDir.resolve(PERSISTENT_QUEUE_FILE)
            if (queueFile.exists()) {
                runCatching {
                    queueFile.inputStream().use { fis ->
                        ObjectInputStream(fis).use { oos ->
                            oos.readObject() as PersistQueue
                        }
                    }
                }.onSuccess { queue ->
                    runCatching {
                        val restoredQueue = queue.toQueue()
                        scope.launch {
                            playerInitialized.first { it }
                            if (isActive) {
                                playQueue(
                                    queue = restoredQueue,
                                    playWhenReady = false,
                                    restoringQueue = true,
                                )
                            }
                        }
                    }.onFailure { error ->
                        Timber.tag(TAG).w(error, "Failed to restore persisted queue, clearing data")
                        clearPersistedQueueFiles()
                    }
                }.onFailure { error ->
                    Timber.tag(TAG).w(error, "Failed to read persisted queue, clearing data")
                    clearPersistedQueueFiles()
                }
            }

            val automixFile = filesDir.resolve(PERSISTENT_AUTOMIX_FILE)
            if (automixFile.exists()) {
                runCatching {
                    automixFile.inputStream().use { fis ->
                        ObjectInputStream(fis).use { oos ->
                            oos.readObject() as PersistQueue
                        }
                    }
                }.onSuccess { queue ->
                    runCatching {
                        automixItems.value = queue.items.map { it.toMediaItem() }
                    }.onFailure { error ->
                        Timber.tag(TAG).w(error, "Failed to restore automix queue, clearing data")
                        clearPersistedQueueFiles()
                    }
                }.onFailure { error ->
                    Timber.tag(TAG).w(error, "Failed to read automix queue, clearing data")
                    clearPersistedQueueFiles()
                }
            }

            val playerStateFile = filesDir.resolve(PERSISTENT_PLAYER_STATE_FILE)
            if (playerStateFile.exists()) {
                runCatching {
                    playerStateFile.inputStream().use { fis ->
                        ObjectInputStream(fis).use { oos ->
                            oos.readObject() as PersistPlayerState
                        }
                    }
                }.onSuccess { playerState ->
                    scope.launch {
                        delay(1000) // Wait for queue to be loaded
                        // DataStore is also the source of truth for volume.
                        // Restoring an older playerState.volume used to undo the
                        // new full-volume setting one second after startup.
                        // Keep the saved listening position, not a stale gain.
                        // Repeat and shuffle already follow DataStore.

                        if (playerState.currentMediaItemIndex < player.mediaItemCount) {
                            player.seekTo(playerState.currentMediaItemIndex, playerState.currentPosition)
                        }
                    }
                }.onFailure { error ->
                    Timber.tag(TAG).w(error, "Failed to read player state, clearing data")
                    clearPersistedQueueFiles()
                }
            }
        }

        // Save queue periodically to prevent queue loss from crash or force kill
        scope.launch {
            while (isActive) {
                delay(60.seconds)
                if (cachedPersistentQueue) {
                    saveQueueToDisk()
                }
            }
        }

        scope.launch {
            while (isActive) {
                delay(15.seconds)
                if (cachedPersistentQueue) {
                    savePlayerStateToDisk()
                }
                val currentMetadata = player.currentMediaItem?.metadata
                if (currentMetadata?.isEpisode == true && player.isPlaying && player.currentPosition > 0) {
                    previousEpisodePosition = player.currentPosition
                    saveEpisodePosition(currentMetadata.id, player.currentPosition)
                }
            }
        }
    }

    private fun createExoPlayer(prefs: Preferences? = null): ExoPlayer {
        val normalizationProcessor = VolumeNormalizationAudioProcessor()
        val eqProcessor = CustomEqualizerAudioProcessor()

        val enhancerProcessor = SoundEnhancerAudioProcessor { soundEffects }
        val silenceProcessor = SilenceDetectorAudioProcessor { handleLongSilenceDetected() }

        // Set initial state — use pre-read prefs when available, otherwise fall back to DataStore
        prefs?.let { soundEffects = it.enabledSoundEffects() }
        val useAudioTrackPlaybackParams = if (prefs != null) {
            val skipSilence = prefs[SkipSilenceKey] ?: false
            val instantSkip = prefs[SkipSilenceInstantKey] ?: false
            silenceProcessor.instantModeEnabled = skipSilence && instantSkip
            prefs[AudioTrackPlaybackParamsKey] ?: true
        } else {
            runBlocking {
                val skipSilence = dataStore.get(SkipSilenceKey, false)
                val instantSkip = dataStore.get(SkipSilenceInstantKey, false)
                silenceProcessor.instantModeEnabled = skipSilence && instantSkip
                dataStore.get(AudioTrackPlaybackParamsKey, true)
            }
        }

        var createdPlayer: ExoPlayer? = null
        val player =
            ExoPlayer
                .Builder(this)
                .setMediaSourceFactory(
                    createMediaSourceFactory(normalizationProcessor) { createdPlayer },
                )
                .setRenderersFactory(createRenderersFactory(normalizationProcessor, eqProcessor, enhancerProcessor, silenceProcessor, useAudioTrackPlaybackParams))
                .setLoadControl(
                    // Start playback once ~750ms is buffered (media3's default is 1000ms) so first
                    // audio is audible a touch sooner. min/max/after-rebuffer match the media3 1.x
                    // defaults (50s / 50s / 2000ms) so buffering and post-stall recovery are unchanged.
                    DefaultLoadControl
                        .Builder()
                        .setBufferDurationsMs(50_000, 50_000, 750, 2_000)
                        .build(),
                )
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .setAudioAttributes(
                    AudioAttributes
                        .Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .build(),
                    false,
                ).setSeekBackIncrementMs(5000)
                .setSeekForwardIncrementMs(5000)
                .setDeviceVolumeControlEnabled(true)
                .build()
        createdPlayer = player

        playerNormalizationProcessors[player] = normalizationProcessor
        playerSilenceProcessors[player] = silenceProcessor
        playerEqualizerProcessors[player] = eqProcessor
        equalizerService.addAudioProcessor(eqProcessor)

        if (prefs != null) {
            val offload = prefs[AudioOffload] ?: false
            val crossfade = prefs[CrossfadeEnabledKey] ?: false
            player.setOffloadEnabled(offload && !crossfade && soundEffects.isEmpty())
            player.skipSilenceEnabled = prefs[SkipSilenceKey] ?: false
        } else {
            player.apply {
                runBlocking {
                    val offload = dataStore.get(AudioOffload, false)
                    val crossfade = dataStore.get(CrossfadeEnabledKey, false)
                    setOffloadEnabled(offload && !crossfade && soundEffects.isEmpty())
                    skipSilenceEnabled = dataStore.get(SkipSilenceKey, false)
                }
            }
        }
        player.addAnalyticsListener(PlaybackStatsListener(false, this@MusicService))

        // Cleanup handled manually in onDestroy/release
        _playerFlow.value = player
        return player
    }

    private fun setupAudioFocusRequest() {
        audioFocusRequest =
            AudioFocusRequest
                .Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    android.media.AudioAttributes
                        .Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                ).setOnAudioFocusChangeListener { focusChange ->
                    handleAudioFocusChange(focusChange)
                }.setAcceptsDelayedFocusGain(true)
                .build()
    }

    private fun handleAudioFocusChange(focusChange: Int) {
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
            -> {
                hasAudioFocus = true
                audioFocusVolumeMultiplier.value = 1f

                if (wasPlayingBeforeAudioFocusLoss && !player.isPlaying && !reentrantFocusGain) {
                    reentrantFocusGain = true
                    scope.launch {
                        delay(300)
                        if (hasAudioFocus && wasPlayingBeforeAudioFocusLoss && !player.isPlaying) {
                            if (castConnectionHandler?.isCasting?.value != true) {
                                player.play()
                            }
                            wasPlayingBeforeAudioFocusLoss = false
                        }
                        reentrantFocusGain = false
                    }
                }

                applyEffectiveVolume()
                lastAudioFocusState = focusChange
            }

            AudioManager.AUDIOFOCUS_LOSS -> {
                hasAudioFocus = false
                audioFocusVolumeMultiplier.value = 1f
                wasPlayingBeforeAudioFocusLoss = player.isPlaying
                if (player.isPlaying) {
                    player.pause()
                }
                abandonAudioFocus()
                lastAudioFocusState = focusChange
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                hasAudioFocus = false
                audioFocusVolumeMultiplier.value = 1f
                wasPlayingBeforeAudioFocusLoss = player.isPlaying
                if (player.isPlaying) {
                    player.pause()
                }
                lastAudioFocusState = focusChange
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                hasAudioFocus = false
                audioFocusVolumeMultiplier.value = 0.2f
                wasPlayingBeforeAudioFocusLoss = player.isPlaying
                if (player.isPlaying) {
                    applyEffectiveVolume()
                }
                lastAudioFocusState = focusChange
            }

            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK -> {
                hasAudioFocus = true
                audioFocusVolumeMultiplier.value = 1f
                applyEffectiveVolume()
                lastAudioFocusState = focusChange
            }
        }
    }

    private fun requestAudioFocus(): Boolean {
        if (hasAudioFocus) return true

        audioFocusRequest?.let { request ->
            val result = audioManager.requestAudioFocus(request)
            hasAudioFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            return hasAudioFocus
        }
        return false
    }

    private fun abandonAudioFocus() {
        if (hasAudioFocus) {
            audioFocusRequest?.let { request ->
                audioManager.abandonAudioFocusRequest(request)
                hasAudioFocus = false
            }
        }
    }

    private fun clearPersistedQueueFiles() {
        runCatching { filesDir.resolve(PERSISTENT_QUEUE_FILE).delete() }
        runCatching { filesDir.resolve(PERSISTENT_AUTOMIX_FILE).delete() }
        runCatching { filesDir.resolve(PERSISTENT_PLAYER_STATE_FILE).delete() }
        lastSavedPlayerState = null
    }

    private fun waitOnNetworkError() {
        if (waitingForNetworkConnection.value) return

        // Always arm the reconnect listener (connectivityObserver.networkStatus.collect)
        // before anything else can return early. Previously, hitting MAX_RETRY_COUNT while
        // still offline called stopOnError() and returned WITHOUT setting
        // waitingForNetworkConnection = true. That meant the "isConnected && waitingFor...
        // -> triggerRetry()" listener never fired once the network actually came back —
        // the player was left paused in a post-error state, and since ExoPlayer requires an
        // explicit prepare() after a fatal error before play() does anything, no song would
        // play again until the app was killed and relaunched (which recreates the player).
        waitingForNetworkConnection.value = true
        pausedDueToNetworkError = false

        if (retryCount >= MAX_RETRY_COUNT) {
            Timber.tag(TAG).w("Max retry count ($MAX_RETRY_COUNT) reached, pausing until network returns")
            pausedDueToNetworkError = true
            stopOnError()
            retryCount = 0
            // Don't schedule another backoff job — we're out of attempts for now — but stay
            // "waiting" so the connectivity listener can still auto-resume on reconnect.
            retryJob?.cancel()
            return
        }

        retryJob?.cancel()
        retryJob =
            scope.launch {
                // Exponential backoff: 3s, 6s, 12s, 24s... max 30s
                val delayMs = minOf(3000L * (1 shl retryCount), 30000L)
                Timber.tag(TAG).d("Waiting ${delayMs}ms before retry attempt ${retryCount + 1}/$MAX_RETRY_COUNT")
                delay(delayMs)

                if (isNetworkConnected.value && waitingForNetworkConnection.value) {
                    retryCount++
                    triggerRetry()
                }
                // If still offline when the timer fires, just let the job end — we stay
                // "waiting" and the connectivityObserver listener (not this job) is what
                // will catch the eventual reconnection and call triggerRetry().
            }
    }

    private fun triggerRetry() {
        waitingForNetworkConnection.value = false
        retryJob?.cancel()
        val shouldResumePlayback = pausedDueToNetworkError
        pausedDueToNetworkError = false

        if (player.currentMediaItem != null) {
            // After 3+ failed retries, try to refresh the stream URL by seeking to current position
            // This forces ExoPlayer to re-resolve the data source and get a fresh URL
            if (retryCount > 3) {
                Timber.tag(TAG).d("Retry count > 3, attempting to refresh stream URL")
                val currentPosition = player.currentPosition
                player.seekTo(player.currentMediaItemIndex, currentPosition)
            }
            player.prepare()
            if (shouldResumePlayback) {
                // We explicitly paused this ourselves (stopOnError) purely because of the
                // network outage — playWhenReady is now false, so prepare() alone would just
                // sit there "ready but paused" until the user manually pressed play again on
                // this exact item. Resume explicitly so reconnecting actually resumes audio.
                player.playWhenReady = true
            }
            // Otherwise (we never force-paused), leave playWhenReady as-is and let the
            // player auto-resume on its own — this avoids stealing audio focus on ordinary
            // mid-stream retries where the user never lost the "should be playing" intent.
        }
    }

    private fun skipOnError() {
        /**
         * Auto skip to the next media item on error.
         *
         * To prevent a "runaway diesel engine" scenario, force the user to take action after
         * too many errors come up too quickly. Pause to show player "stopped" state
         */
        consecutivePlaybackErr += 2
        val nextWindowIndex = player.nextMediaItemIndex

        if (consecutivePlaybackErr <= MAX_CONSECUTIVE_ERR && nextWindowIndex != C.INDEX_UNSET) {
            player.seekTo(nextWindowIndex, C.TIME_UNSET)
            player.prepare()
            if (castConnectionHandler?.isCasting?.value != true) {
                player.play()
            }
            return
        }

        player.pause()
        consecutivePlaybackErr = 0
    }

    private fun stopOnError() {
        player.pause()
    }

    private fun updateNotification(isLiked: Boolean? = currentSong.value?.song?.let { if (it.isEpisode) it.inLibrary != null else it.liked }) {
        mediaSession?.setCustomLayout(
            listOf(
                CommandButton
                    .Builder()
                    .setDisplayName(getString(if (player.shuffleModeEnabled) R.string.action_shuffle_off else R.string.action_shuffle_on))
                    .setIconResId(if (player.shuffleModeEnabled) R.drawable.shuffle_on else R.drawable.shuffle)
                    .setSessionCommand(CommandToggleShuffle)
                    .build(),
                CommandButton
                    .Builder()
                    .setDisplayName(
                        getString(
                            if (isLiked == true) {
                                R.string.action_remove_like
                            } else {
                                R.string.action_like
                            },
                        ),
                    ).setIconResId(if (isLiked == true) R.drawable.ic_heart else R.drawable.ic_heart_outline)
                    .setSessionCommand(CommandToggleLike)
                    .setEnabled(currentSong.value != null)
                    .build(),
                CommandButton
                    .Builder()
                    .setDisplayName(
                        getString(
                            when (player.repeatMode) {
                                REPEAT_MODE_OFF -> R.string.repeat_mode_off
                                REPEAT_MODE_ONE -> R.string.repeat_mode_one
                                REPEAT_MODE_ALL -> R.string.repeat_mode_all
                                else -> throw IllegalStateException()
                            },
                        ),
                    ).setIconResId(
                        when (player.repeatMode) {
                            REPEAT_MODE_OFF -> R.drawable.repeat
                            REPEAT_MODE_ONE -> R.drawable.repeat_one_on
                            REPEAT_MODE_ALL -> R.drawable.repeat_on
                            else -> throw IllegalStateException()
                        },
                    ).setSessionCommand(CommandToggleRepeatMode)
                    .build(),
                CommandButton
                    .Builder()
                    .setDisplayName(getString(R.string.android_auto_target_playlist))
                    .setIconResId(R.drawable.playlist_add)
                    .setSessionCommand(CommandAddToTargetPlaylist)
                    .setEnabled(currentSong.value != null)
                    .build(),
            ),
        )
    }

    private suspend fun findPlaybackMetadata(mediaId: String): MediaMetadata? =
        withContext(Dispatchers.Main) {
            player.findNextMediaItemById(mediaId)?.metadata
                ?: secondaryPlayer?.findNextMediaItemById(mediaId)?.metadata
                ?: fadingPlayer?.findNextMediaItemById(mediaId)?.metadata
        }

    /**
     * Registers / refreshes song metadata (title, duration, isVideo, related songs)
     * for [mediaId]. Pure metadata bookkeeping only — does NOT touch [dateDownload].
     *
     * Looks across player, secondaryPlayer and fadingPlayer so metadata is still
     * found correctly while a crossfade swap is in progress.
     *
     * Safe to call frequently (e.g. on every dataSpec resolution) since it no longer
     * has any side effect tied to caching completeness.
     */
    private suspend fun recoverSong(
        mediaId: String,
        playbackData: InnerTubeXPlayer.PlaybackData? = null,
    ) {
        val song = database.song(mediaId).first()
        val mediaMetadata = findPlaybackMetadata(mediaId)

        if (mediaMetadata == null && song == null) return

        val duration =
            song?.song?.duration?.takeIf { it != -1 }
                ?: mediaMetadata?.duration?.takeIf { it != -1 }
                ?: (
                    playbackData?.videoDetails
                )?.lengthSeconds?.toInt()
                ?: -1

        database.query {
            if (mediaMetadata != null && (song == null || song.orderedArtists.isEmpty())) {
                insert(mediaMetadata.copy(duration = duration))
            }
            if (song != null) {
                var updatedSong = song.song
                if (song.song.duration == -1) {
                    updatedSong = updatedSong.copy(duration = duration)
                }
                if (mediaMetadata != null && song.song.isVideo != mediaMetadata.isVideoSong) {
                    updatedSong = updatedSong.copy(isVideo = mediaMetadata.isVideoSong)
                }
                if (updatedSong != song.song) {
                    update(updatedSong)
                }
            }
        }

        if (!database.hasRelatedSongs(mediaId)) {
            val relatedEndpoint =
                YouTube.next(WatchEndpoint(videoId = mediaId)).getOrNull()?.relatedEndpoint
                    ?: return
            val relatedPage = YouTube.related(relatedEndpoint).getOrNull() ?: return
            database.query {
                relatedPage.songs
                    .map(SongItem::toMediaMetadata)
                    .onEach(::insert)
                    .map {
                        RelatedSongMap(
                            songId = mediaId,
                            relatedSongId = it.id,
                        )
                    }.forEach(::insert)
            }
        }
    }

    /**
     * Launches [recoverSong] for [mediaId] unless a call for the same mediaId is
     * already in flight, in which case this is a no-op.
     *
     * recoverSong() is called from resolveDataSpec() on every dataSpec/chunk
     * resolution rather than once per song, so without this guard a heavily
     * fragmented (e.g. long-cached) file can fan out dozens of redundant,
     * concurrent recoverSong() coroutines — each doing a Room read, a hop to
     * Dispatchers.Main, and a Room transaction — for work that's already done
     * after the first one completes. Always call this instead of launching
     * recoverSong() directly.
     */
    private fun recoverSongDeduped(
        mediaId: String,
        playbackData: InnerTubeXPlayer.PlaybackData? = null,
    ) {
        if (!recoveringSongs.add(mediaId)) return
        scope.launch(Dispatchers.IO) {
            try {
                recoverSong(mediaId, playbackData)
            } finally {
                recoveringSongs.remove(mediaId)
            }
        }
    }

    /**
     * Marks [mediaId] as belonging to the Cache Playlist by setting [dateDownload],
     * but ONLY if the full file (byte 0 through contentLength) is actually present
     * in playerCache. This must only be called from a genuine "track finished
     * naturally" signal (see onMediaItemTransition's AUTO-reason handling) —
     * never from raw dataSpec/chunk resolution, since the player's background
     * prefetch can finish downloading a short file in seconds, long before the
     * user has actually listened to it (or even if they skipped away early).
     *
     * No-op if already marked downloaded, or if the file's content length is unknown.
     */
    private suspend fun markCachedIfFullyDownloaded(mediaId: String) {
        val song = database.song(mediaId).first() ?: return
        if (song.song.dateDownload != null || song.song.isDownloaded) return
        val contentLength =
            song.format?.contentLength
                ?: ContentMetadata
                    .getContentLength(playerCache.getContentMetadata(mediaId))
                    .takeIf { it > 0L }
                ?: return
        if (!playerCache.isCached(mediaId, 0, contentLength)) {
            delay(1_000)
            if (!playerCache.isCached(mediaId, 0, contentLength)) return
        }
        database.query {
            update(song.song.copy(dateDownload = java.time.LocalDateTime.now()))
        }
    }

    /**
     * A song tapped among the songs of a page. They follow it as usual, or a varied mix
     * from elsewhere does when random mode is on.
     */
    fun playFromPage(pageQueue: ListQueue) {
        val song = pageQueue.items.getOrNull(pageQueue.startIndex)?.metadata
        if (!cachedRandomMode || song == null) {
            playQueue(pageQueue)
            return
        }
        playQueue(
            RandomMixQueue(
                preloadItem = song,
                pageQueue = pageQueue,
                librarySongs = { limit ->
                    database.randomKnownSongs(limit, downloadedOnly = !isNetworkConnected.value).map { it.toMediaItem() }
                },
                songMix = { seedId ->
                    if (isNetworkConnected.value) PlaybackRecommendations.mix(seedId) else emptyList()
                },
            ),
        )
    }

    fun playQueue(
        queue: Queue,
        playWhenReady: Boolean = true,
        restoringQueue: Boolean = false,
    ) {
        if (taskCleared) return
        if (!playerInitialized.value) {
            Timber.tag(TAG).w("playQueue called before player initialization, queuing request")
            scope.launch {
                playerInitialized.first { it }
                playQueue(queue, playWhenReady)
            }
            return
        }

        // A delayed YouTube response from the previous song must not mutate
        // the newly selected queue or cause a late jump back to the old title.
        queueGeneration++
        recommendationsJob?.cancel()
        recommendationsJob = null
        refillWatchJob?.cancel()
        refillWatchJob = null
        manualNextSongJob?.cancel()
        manualNextSongJob = null
        nextStreamPrefetchJob?.cancel()
        nextStreamPrefetchJob = null
        pendingPrefetchId = null
        lastRecommendationSeed = null
        initialRecommendationsAdded = false
        if (!restoringQueue) automixItems.value = emptyList()
        currentQueue = queue
        queueTitle = null
        if (!cachedPersistentShuffleAcrossQueues && !restoringQueue) {
            player.shuffleModeEnabled = false
        }
        originalQueueSize = 0
        if (queue.preloadItem != null) {
            player.setMediaItem(queue.preloadItem!!.toMediaItem())
            player.prepare()
            player.playWhenReady = playWhenReady
        }
        queueFillJob = scope.launch(SilentHandler) {
            val initialStatus =
                withContext(Dispatchers.IO) {
                    queue
                        .getInitialStatus()
                        .filterExplicit(dataStore.get(HideExplicitKey, false))
                        .filterVideoSongs(dataStore.get(HideVideoSongsKey, false))
                }
            if (currentQueue !== queue) return@launch
            if (queue.preloadItem != null && player.playbackState == STATE_IDLE) return@launch
            if (initialStatus.title != null) {
                queueTitle = initialStatus.title
            }
            if (initialStatus.items.isEmpty()) return@launch
            // Track original queue size for shuffle playlist first feature
            originalQueueSize = initialStatus.items.size
            if (queue.preloadItem != null) {
                player.addMediaItems(
                    0,
                    initialStatus.items.subList(0, initialStatus.mediaItemIndex),
                )
                player.addMediaItems(
                    initialStatus.items.subList(
                        initialStatus.mediaItemIndex + 1,
                        initialStatus.items.size,
                    ),
                )
            } else {
                player.setMediaItems(
                    initialStatus.items,
                    if (initialStatus.mediaItemIndex >
                        0
                    ) {
                        initialStatus.mediaItemIndex
                    } else {
                        0
                    },
                    initialStatus.position,
                )
                player.prepare()
                player.playWhenReady = playWhenReady
            }

            if (player.shuffleModeEnabled) {
                applyShuffleOrder(player.currentMediaItemIndex, player.mediaItemCount, cachedShufflePlaylistFirst)
            }
            scheduleAutoplayRecommendations()
            prefetchNextAudioStream()
        }
    }

    fun adoptQueue(queue: Queue, title: String? = null, initialQueueSize: Int = 0) {
        queueGeneration++
        recommendationsJob?.cancel()
        recommendationsJob = null
        refillWatchJob?.cancel()
        refillWatchJob = null
        manualNextSongJob?.cancel()
        manualNextSongJob = null
        nextStreamPrefetchJob?.cancel()
        pendingPrefetchId = null
        lastRecommendationSeed = null
        initialRecommendationsAdded = false
        currentQueue = queue
        queueTitle = title
        originalQueueSize = initialQueueSize
    }

    // YouTube Music-style autoplay: recommendations are fetched in the
    // background while the current song is already playing.
    private var queueGeneration = 0L
    private var queueFillJob: Job? = null
    private var recommendationsJob: Job? = null
    private var refillWatchJob: Job? = null
    private var lastRecommendationSeed: String? = null
    private var lastRecommendationAttemptMs = 0L
    private var initialRecommendationsAdded = false
    private var manualNextSongJob: Job? = null
    private var nextStreamPrefetchJob: Job? = null
    private var pendingPrefetchId: String? = null

    private fun continuousPlaybackAllowed(): Boolean =
        cachedAutoplay && playerInitialized.value && !taskCleared &&
            player.playWhenReady && player.repeatMode == REPEAT_MODE_OFF &&
            castConnectionHandler?.isCasting?.value != true &&
            player.currentMediaItem?.metadata?.isEpisode != true &&
            player.mediaItemCount > 0 && player.playbackState != STATE_IDLE

    // Count the actual playback order, including shuffle, without wrapping.
    private fun upcomingTrackCount(): Int {
        val timeline = player.currentTimeline
        var index = player.currentMediaItemIndex
        if (timeline.isEmpty || index == C.INDEX_UNSET) return 0
        var count = 0
        while (count < 12) {
            index = timeline.getNextWindowIndex(index, REPEAT_MODE_OFF, player.shuffleModeEnabled)
            if (index == C.INDEX_UNSET) break
            count++
        }
        return count
    }

    private fun recommendationExclusions(): Set<String> =
        PlaybackRecommendations.excludedIds(
            (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId },
            player.currentMediaItemIndex, player.shuffleModeEnabled,
        )

    // Service-owned, not tied to opening the full player. Retry a sparse/empty
    // response while listening and even after natural completion. Stop on
    // pause, repeat, casting, a replaced queue, or service destruction.
    private fun ensureRefillWatch() {
        if (!continuousPlaybackAllowed() || refillWatchJob?.isActive == true) return
        val generation = queueGeneration
        refillWatchJob = scope.launch(SilentHandler) {
            while (isActive && generation == queueGeneration && continuousPlaybackAllowed()) {
                delay(10_000L)
                if (generation != queueGeneration || !continuousPlaybackAllowed()) break
                if (player.playbackState == Player.STATE_ENDED) {
                    requestNextSongOnDemand(automatic = true)
                } else {
                    scheduleAutoplayRecommendations()
                }
            }
        }
    }

    // Random mode stays varied when the queue is refilled; null outside of it.
    private suspend fun randomSuggestions(): List<MediaItem>? =
        (currentQueue as? RandomMixQueue)?.nextPage()?.takeIf { it.isNotEmpty() }

    private fun scheduleAutoplayRecommendations() {
        if (!continuousPlaybackAllowed()) return
        ensureRefillWatch()
        // Do not compete with initial audio buffering or another refill.
        if (player.playbackState != Player.STATE_READY || recommendationsJob?.isActive == true ||
            manualNextSongJob?.isActive == true) return
        // The varied mix is on its way: similar songs must not take its place.
        if (currentQueue is RandomMixQueue && queueFillJob?.isActive == true) return
        val initialListRefill = currentQueue is ListQueue && !initialRecommendationsAdded
        if (!initialListRefill && upcomingTrackCount() >= 12) return
        if (cachedAutoLoadMore && currentQueue.hasNextPage() && upcomingTrackCount() > 0) return
        val seedId = player.currentMediaItem?.mediaId
            ?.takeIf(NextTrackPolicy::canRequestNextSong) ?: return
        if (lastRecommendationSeed == seedId && recommendationsJob?.isActive == true) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastRecommendationSeed == seedId && now - lastRecommendationAttemptMs < 15_000L) return
        lastRecommendationSeed = seedId
        lastRecommendationAttemptMs = now
        val generation = queueGeneration
        val queueAtRequest = currentQueue
        recommendationsJob?.cancel()
        recommendationsJob = scope.launch(SilentHandler) {
            try {
                val exclusions = recommendationExclusions()
                val online = if (isNetworkConnected.value) {
                    randomSuggestions() ?: PlaybackRecommendations.fetch(seedId, exclusions)
                } else emptyList()
                if (!isActive || currentQueue !== queueAtRequest || queueGeneration != generation ||
                    !continuousPlaybackAllowed()
                ) return@launch
                val recommendations = recommendationCandidates(seedId, online)
                if (!isActive || currentQueue !== queueAtRequest || queueGeneration != generation ||
                    !continuousPlaybackAllowed()
                ) return@launch
                if (recommendations.isNotEmpty()) {
                    val existing = recommendationExclusions()
                    val fresh = PlaybackRecommendations.distinctCandidates(seedId, recommendations, existing)
                    if (fresh.isNotEmpty()) {
                        val (autoplayNext, suggested) = if (cachedSimilarContent) {
                            PlaybackRecommendations.splitSuggestions(fresh)
                        } else fresh.take(12) to emptyList()
                        player.addMediaItems(autoplayNext)
                        initialRecommendationsAdded = true
                        // The Queue screen's "Similar content" section is
                        // backed by automixItems, not the player playlist.
                        // Populate both without duplicating queued tracks.
                        automixItems.value = if (cachedSimilarContent) suggested.take(30) else emptyList()
                        prefetchNextAudioStream()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Timber.tag(TAG).w(error, "YouTube Music autoplay suggestions unavailable")
            }
        }
    }

    // Apply exclusions before deciding that online suggestions are usable.
    // Fall back to known related tracks and finally the user's listening history
    // (only online, since history alone does not guarantee cached audio).
    private suspend fun recommendationCandidates(seedId: String, online: List<MediaItem>): List<MediaItem> {
        val existing = recommendationExclusions()
        fun filtered(items: List<MediaItem>) = PlaybackRecommendations.distinctCandidates(
            seedId, items.filterExplicit(cachedHideExplicit).filterVideoSongs(cachedHideVideoSongs), existing,
        )
        val primary = filtered(online + automixItems.value)
        if (primary.size >= 12) return primary
        val related = withContext(Dispatchers.IO) {
            database.relatedSongs(seedId).map { it.toMediaItem() }
        }
        val combined = filtered(primary + related)
        if (combined.size >= 12 || !isNetworkConnected.value) return combined
        val history = withContext(Dispatchers.IO) {
            database.mostPlayedSongs(
                fromTimeStamp = LocalDateTime.now().minusWeeks(8),
                limit = 50, offset = 0, toTimeStamp = LocalDateTime.now(),
            ).first().map { it.toMediaItem() }
        }
        return filtered(combined + history).take(40)
    }

    /**
     * Resolve only the NEXT stream URL (no extra audio download) ahead of time
     * to avoid a full YouTube player-response round trip when skipping songs.
     * An expired URL, quality change, or replaced queue cannot reuse it.
     */
    private fun prefetchNextAudioStream() {
        if (!playerInitialized.value || !player.playWhenReady || !isNetworkConnected.value ||
            player.playbackState != Player.STATE_READY
        ) return
        val nextIndex = player.nextMediaItemIndex
        if (nextIndex == C.INDEX_UNSET || nextIndex >= player.mediaItemCount) return
        val nextId = player.getMediaItemAt(nextIndex).mediaId
        if (!NextTrackPolicy.canRequestNextSong(nextId) || songUrlCache[nextId] != null) return
        if (pendingPrefetchId == nextId && nextStreamPrefetchJob?.isActive == true) return
        nextStreamPrefetchJob?.cancel()
        pendingPrefetchId = nextId
        val generation = queueGeneration
        val quality = audioQuality
        val cacheGeneration = songUrlCache.generation(nextId)
        nextStreamPrefetchJob = scope.launch(Dispatchers.IO + SilentHandler) {
            try {
                val song = database.songEntity(nextId)
                val stream = InnerTubeXPlayer.playerResponseForPlayback(
                    nextId,
                    audioQuality = quality,
                    connectivityManager = connectivityManager,
                    contentHints = ContentHints(
                        isExplicit = song?.explicit,
                        isUploaded = song?.isUploaded,
                    ),
                ).getOrNull() ?: return@launch
                withContext(Dispatchers.Main) {
                    if (!isActive || queueGeneration != generation || quality != audioQuality) return@withContext
                    // Do not write signed, time-limited URLs for a discarded queue.
                    if ((0 until player.mediaItemCount).none { player.getMediaItemAt(it).mediaId == nextId }) return@withContext
                    val cached = songUrlCache.put(
                        mediaId = nextId,
                        url = stream.streamUrl,
                        requestHeaders = stream.streamHeaders,
                        clientName = stream.streamClient,
                        expiresInSeconds = stream.streamExpiresInSeconds,
                        requireBoundedRange = stream.requireBoundedRange,
                        rangeChunkSizeBytes = stream.rangeChunkSizeBytes,
                        useRangeChunks = stream.useRangeChunks,
                        contentLengthBytes = stream.format.contentLength,
                        expectedGeneration = cacheGeneration,
                    )
                    if (cached) {
                        // Prefetched songs must retain the same
                        // history-tracking metadata as normally fetched songs.
                        stream.playbackTracking?.let { tracking ->
                            if (tracking.videostatsPlaybackUrl?.baseUrl != null ||
                                tracking.videostatsWatchtimeUrl?.baseUrl != null
                            ) {
                                historyTrackingCache[cacheKey(nextId)] = YouTubeListeningHistoryReporter.Tracking(
                                    playbackUrl = tracking.videostatsPlaybackUrl?.baseUrl,
                                    watchtimeUrl = tracking.videostatsWatchtimeUrl?.baseUrl,
                                    format = stream.format.itag,
                                    isAccountBound = stream.streamClient == YouTubeClient.WEB_REMIX.clientName,
                                )
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Timber.tag(TAG).d(error, "Non-blocking next-song stream prefetch unavailable")
            }
        }
    }

    fun requestNextSongOnDemand(automatic: Boolean = false) {
        if (taskCleared || !playerInitialized.value) return
        val currentId = player.currentMediaItem?.mediaId
            ?.takeIf(NextTrackPolicy::canRequestNextSong) ?: return
        if (manualNextSongJob?.isActive == true) return
        val generation = queueGeneration
        val queueAtRequest = currentQueue
        fun stillCurrent() = queueGeneration == generation && currentQueue === queueAtRequest &&
            player.currentMediaItem?.mediaId == currentId &&
            (!automatic || continuousPlaybackAllowed())
        manualNextSongJob = scope.launch(SilentHandler) {
            try {
                // A background recommendation request may already be finishing.
                recommendationsJob?.takeIf { it.isActive }?.join()
                if (queueAtRequest is RandomMixQueue) queueFillJob?.join()
                if (!stillCurrent()) return@launch
                if (!player.hasNextMediaItem()) {
                    val exclusions = recommendationExclusions()
                    val ready = PlaybackRecommendations.distinctCandidates(currentId, automixItems.value, exclusions)
                    val online = if (ready.size >= 12 || !isNetworkConnected.value) emptyList()
                        else randomSuggestions() ?: PlaybackRecommendations.fetch(currentId, exclusions)
                    if (!stillCurrent()) return@launch
                    val candidates = recommendationCandidates(currentId, online)
                    if (!stillCurrent()) return@launch
                    val existing = recommendationExclusions()
                    val next = PlaybackRecommendations.distinctCandidates(currentId, candidates, existing).take(12)
                    if (next.isNotEmpty()) {
                        player.addMediaItems(next)
                        val added = next.map { it.mediaId }.toSet()
                        automixItems.value = automixItems.value.filterNot { it.mediaId in added }
                    }
                }
                if (!stillCurrent() || !player.hasNextMediaItem()) return@launch
                player.seekToNextMediaItem()
                if (player.playbackState == STATE_IDLE || player.playbackState == Player.STATE_ENDED) player.prepare()
                player.playWhenReady = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Timber.tag(TAG).w(error, "Could not load a next track on demand")
            }
        }
    }

    fun startRadioSeamlessly() {
        if (!playerInitialized.value) {
            Timber.tag(TAG).w("startRadioSeamlessly called before player initialization")
            return
        }

        val currentMediaMetadata = player.currentMetadata ?: return

        val currentIndex = player.currentMediaItemIndex
        val currentMediaId = currentMediaMetadata.id

        scope.launch(SilentHandler) {
            // Use simple videoId to let YouTube personalize recommendations
            val radioQueue =
                YouTubeQueue(
                    endpoint =
                        WatchEndpoint(
                            videoId = currentMediaId,
                        ),
                )

            try {
                val initialStatus =
                    withContext(Dispatchers.IO) {
                        radioQueue
                            .getInitialStatus()
                            .filterExplicit(dataStore.get(HideExplicitKey, false))
                            .filterVideoSongs(dataStore.get(HideVideoSongsKey, false))
                    }

                if (initialStatus.title != null) {
                    queueTitle = initialStatus.title
                }

                val radioItems =
                    initialStatus.items.filter { item ->
                        item.mediaId != currentMediaId
                    }

                if (radioItems.isNotEmpty()) {
                    val itemCount = player.mediaItemCount

                    if (itemCount > currentIndex + 1) {
                        player.removeMediaItems(currentIndex + 1, itemCount)
                    }

                    player.addMediaItems(currentIndex + 1, radioItems)
                    if (player.shuffleModeEnabled) {
                        val shufflePlaylistFirst = dataStore.get(ShufflePlaylistFirstKey, false)
                        applyShuffleOrder(player.currentMediaItemIndex, player.mediaItemCount, shufflePlaylistFirst)
                    }
                }

                currentQueue = radioQueue
            } catch (e: Exception) {
                try {
                    val nextResult =
                        withContext(Dispatchers.IO) {
                            YouTube.next(WatchEndpoint(videoId = currentMediaId)).getOrNull()
                        }
                    nextResult?.relatedEndpoint?.let { relatedEndpoint ->
                        val relatedPage =
                            withContext(Dispatchers.IO) {
                                YouTube.related(relatedEndpoint).getOrNull()
                            }
                        relatedPage?.songs?.let { songs ->
                            val radioItems =
                                songs
                                    .filter { it.id != currentMediaId }
                                    .map { it.toMediaItem() }
                                    .filterExplicit(cachedHideExplicit)
                                    .filterVideoSongs(cachedHideVideoSongs)

                            if (radioItems.isNotEmpty()) {
                                val itemCount = player.mediaItemCount
                                if (itemCount > currentIndex + 1) {
                                    player.removeMediaItems(currentIndex + 1, itemCount)
                                }
                                player.addMediaItems(currentIndex + 1, radioItems)
                                if (player.shuffleModeEnabled) {
                                    applyShuffleOrder(
                                        player.currentMediaItemIndex,
                                        player.mediaItemCount,
                                        cachedShufflePlaylistFirst,
                                    )
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    fun getAutomix(playlistId: String) {
        if (dataStore.get(SimilarContent, true) &&
            !(dataStore.get(DisableLoadMoreWhenRepeatAllKey, false) && player.repeatMode == REPEAT_MODE_ALL)
        ) {
            scope.launch(SilentHandler) {
                try {
                    YouTube
                        .next(WatchEndpoint(playlistId = playlistId))
                        .onSuccess { firstResult ->
                            YouTube
                                .next(WatchEndpoint(playlistId = firstResult.endpoint.playlistId))
                                .onSuccess { secondResult ->
                                    automixItems.value =
                                        secondResult.items.map { song ->
                                            song.toMediaItem()
                                        }
                                }.onFailure {
                                    if (firstResult.items.isNotEmpty()) {
                                        automixItems.value =
                                            firstResult.items.map { song ->
                                                song.toMediaItem()
                                            }
                                    }
                                }
                        }.onFailure {
                            val currentSong = player.currentMetadata
                            if (currentSong != null) {
                                // Use simple videoId for better personalized recommendations
                                YouTube
                                    .next(
                                        WatchEndpoint(
                                            videoId = currentSong.id,
                                        ),
                                    ).onSuccess { radioResult ->
                                        val filteredItems =
                                            radioResult.items
                                                .filter { it.id != currentSong.id }
                                                .map { it.toMediaItem() }
                                        if (filteredItems.isNotEmpty()) {
                                            automixItems.value = filteredItems
                                        }
                                    }.onFailure {
                                        YouTube
                                            .next(WatchEndpoint(videoId = currentSong.id))
                                            .getOrNull()
                                            ?.relatedEndpoint
                                            ?.let { relatedEndpoint ->
                                                YouTube.related(relatedEndpoint).onSuccess { relatedPage ->
                                                    val relatedItems =
                                                        relatedPage.songs
                                                            .filter { it.id != currentSong.id }
                                                            .map { it.toMediaItem() }
                                                    if (relatedItems.isNotEmpty()) {
                                                        automixItems.value = relatedItems
                                                    }
                                                }
                                            }
                                    }
                            }
                        }
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun takeAutomixSuggestion(item: MediaItem, position: Int): Boolean {
        while (true) {
            val current = automixItems.value
            val index = if (current.getOrNull(position)?.mediaId == item.mediaId) position
                else current.indexOfFirst { it.mediaId == item.mediaId }
            if (index < 0) return false
            val remaining = current.toMutableList().apply { removeAt(index) }
            if (automixItems.compareAndSet(current, remaining)) return true
        }
    }

    fun addToQueueAutomix(item: MediaItem, position: Int) {
        if (takeAutomixSuggestion(item, position)) addToQueue(listOf(item))
    }

    fun playNextAutomix(item: MediaItem, position: Int): Boolean {
        if (!takeAutomixSuggestion(item, position)) return false
        playNext(listOf(item))
        return true
    }

    fun clearAutomix() {
        automixItems.value = emptyList()
    }

    fun playNext(items: List<MediaItem>) {
        // If queue is empty or player is idle, play immediately instead
        if (player.mediaItemCount == 0 || player.playbackState == STATE_IDLE) {
            player.setMediaItems(items)
            player.prepare()
            if (castConnectionHandler?.isCasting?.value != true) {
                player.play()
            }
            return
        }

        if (dataStore.get(PreventDuplicateTracksInQueueKey, false)) {
            val itemIds = items.map { it.mediaId }.toSet()
            val indicesToRemove = mutableListOf<Int>()
            val currentIndex = player.currentMediaItemIndex

            for (i in 0 until player.mediaItemCount) {
                if (i != currentIndex && player.getMediaItemAt(i).mediaId in itemIds) {
                    indicesToRemove.add(i)
                }
            }

            // Remove from highest index to lowest to maintain index stability
            indicesToRemove.sortedDescending().forEach { index ->
                player.removeMediaItem(index)
            }
        }

        val insertIndex = player.currentMediaItemIndex + 1
        val shuffleEnabled = player.shuffleModeEnabled

        // Insert items immediately after the current item in the window/index space
        player.addMediaItems(insertIndex, items)
        player.prepare()

        if (shuffleEnabled) {
            // Rebuild shuffle order so that newly inserted items are played next
            val timeline = player.currentTimeline
            if (!timeline.isEmpty) {
                val size = timeline.windowCount
                val currentIndex = player.currentMediaItemIndex

                // Newly inserted indices are a contiguous range [insertIndex, insertIndex + items.size)
                val newIndices = (insertIndex until (insertIndex + items.size)).toSet()

                // Collect existing shuffle traversal order excluding current index
                val orderAfter = mutableListOf<Int>()
                var idx = currentIndex
                while (true) {
                    idx = timeline.getNextWindowIndex(idx, Player.REPEAT_MODE_OFF, /*shuffleModeEnabled=*/true)
                    if (idx == C.INDEX_UNSET) break
                    if (idx != currentIndex) orderAfter.add(idx)
                }

                val prevList = mutableListOf<Int>()
                var pIdx = currentIndex
                while (true) {
                    pIdx = timeline.getPreviousWindowIndex(pIdx, Player.REPEAT_MODE_OFF, /*shuffleModeEnabled=*/true)
                    if (pIdx == C.INDEX_UNSET) break
                    if (pIdx != currentIndex) prevList.add(pIdx)
                }
                prevList.reverse() // preserve original forward order

                val existingOrder = (prevList + orderAfter).filter { it != currentIndex && it !in newIndices }

                // Build new shuffle order: current -> newly inserted (in insertion order) -> rest
                val nextBlock = (insertIndex until (insertIndex + items.size)).toList()
                val finalOrder = IntArray(size)
                var pos = 0
                prevList
                    .filter { it !in newIndices }
                    .forEach { if (it in 0 until size) finalOrder[pos++] = it }
                finalOrder[pos++] = currentIndex
                nextBlock.forEach { if (it in 0 until size) finalOrder[pos++] = it }
                orderAfter
                    .filter { it !in newIndices }
                    .forEach { if (pos < size) finalOrder[pos++] = it }

                // Fill any missing indices (safety) to ensure a full permutation
                if (pos < size) {
                    for (i in 0 until size) {
                        if (!finalOrder.contains(i)) {
                            finalOrder[pos++] = i
                            if (pos == size) break
                        }
                    }
                }

                player.setShuffleOrder(DefaultShuffleOrder(finalOrder, System.currentTimeMillis()))
            }
        }
    }

    fun addToQueue(items: List<MediaItem>) {
        if (dataStore.get(PreventDuplicateTracksInQueueKey, false)) {
            val itemIds = items.map { it.mediaId }.toSet()
            val indicesToRemove = mutableListOf<Int>()
            val currentIndex = player.currentMediaItemIndex

            for (i in 0 until player.mediaItemCount) {
                if (i != currentIndex && player.getMediaItemAt(i).mediaId in itemIds) {
                    indicesToRemove.add(i)
                }
            }

            // Remove from highest index to lowest to maintain index stability
            indicesToRemove.sortedDescending().forEach { index ->
                player.removeMediaItem(index)
            }
        }

        player.addMediaItems(items)
        if (player.shuffleModeEnabled) {
            val shufflePlaylistFirst = dataStore.get(ShufflePlaylistFirstKey, false)
            applyShuffleOrder(player.currentMediaItemIndex, player.mediaItemCount, shufflePlaylistFirst)
        }
        player.prepare()
    }

    fun toggleLibrary() {
        val songId = player.currentMediaItem?.mediaId ?: return
        scope.launch {
            // Read and write in one transaction; the observed song can lag behind a rapid second tap.
            val previous = database.withTransaction {
                val latest = songEntity(songId) ?: return@withTransaction null
                update(latest.toggleLibrary())
                latest
            } ?: return@launch
            currentMediaMetadata.value = player.currentMetadata
            syncUtils.setLibraryMembership(songId, previous.inLibrary == null)
        }
    }

    fun toggleLike() {
        val songId = player.currentMediaItem?.mediaId ?: return
        scope.launch {
            val song = database.withTransaction {
                val latest = songEntity(songId) ?: return@withTransaction null
                val updated = if (latest.isEpisode) {
                    latest.copy(inLibrary = if (latest.inLibrary != null) null else java.time.LocalDateTime.now())
                } else {
                    latest.toggleLike()
                }
                updated.also(::update)
            } ?: return@launch
            val isLikedOrSaved = if (song.isEpisode) song.inLibrary != null else song.liked
            updateNotification(isLiked = isLikedOrSaved)
            updateWidgetUI(player.isPlaying, isLiked = isLikedOrSaved)
            currentMediaMetadata.value = player.currentMetadata
            if (song.isEpisode) {
                syncUtils.saveEpisode(songId, isLikedOrSaved)
            } else {
                syncUtils.likeSong(song)

            }
        }
    }

    fun addToTargetPlaylist() {
        scope.launch {
            val currentSong = currentSong.first() ?: return@launch
            val targetPlaylistId = dataStore.get(AndroidAutoTargetPlaylistKey, MediaSessionConstants.TARGET_PLAYLIST_AUTO)

            if (targetPlaylistId == MediaSessionConstants.TARGET_PLAYLIST_AUTO) {
                Handler(Looper.getMainLooper()).post {
                    Toast
                        .makeText(
                            this@MusicService,
                            getString(R.string.android_auto_target_playlist_not_set),
                            Toast.LENGTH_SHORT,
                        ).show()
                }
                return@launch
            }

            val targetPlaylist = database.playlist(targetPlaylistId).first()
            if (targetPlaylist != null) {
                val addToPlaylistPosition =
                    dataStore
                        .get(AddToPlaylistPositionKey, AddToPlaylistPosition.BEGINNING.name)
                        .toEnum(AddToPlaylistPosition.BEGINNING)
                database.addSongsToPlaylist(
                    targetPlaylist,
                    listOf(currentSong.id to null),
                    prepend = addToPlaylistPosition.prepend,
                )
                targetPlaylist.playlist.browseId?.let {
                    syncUtils.scheduleAddToPlaylist(it, targetPlaylist.id, listOf(currentSong.id))
                }
            }
        }
    }

    fun toggleStartRadio() {
        startRadioSeamlessly()
    }

    private fun seedLoudnessCacheFromPrefs() {
        val prefs = startupPrefs!!
        normalizationEnabledCached = prefs[AudioNormalizationKey] ?: false
        loudnessLevelCached = prefs[LoudnessLevelKey].toEnum(LoudnessLevel.DEFAULT)

        Timber.tag(TAG).d(
            "Seeded loudness cache: normalization=$normalizationEnabledCached, level=$loudnessLevelCached"
        )
    }

    private fun applyCachedAudioNormalizationNow() {
        if (isCrossfading) return
        val processor = playerNormalizationProcessors[player] ?: return
        try {
            val gain = cachedNormalizationGainMb
            if (cachedNormalizationMediaId == player.currentMediaItem?.mediaId &&
                cachedNormalizationEnabled &&
                gain != null
            ) {
                processor.setTargetGain(gain)
                processor.enabled = true
            } else {
                processor.enabled = false
            }
        } catch (e: Exception) {
            reportException(e)
            processor.enabled = false
        }
    }

    private fun applyAudioNormalization(
        processor: VolumeNormalizationAudioProcessor,
        mediaId: String,
        loudnessDb: Double?,
        perceptualLoudnessDb: Double?,
        updateCache: Boolean,
    ) {
        val gain =
            if (normalizationEnabledCached) {
                normalizationGainMb(loudnessDb, perceptualLoudnessDb, loudnessLevelCached.targetLufs)
            } else {
                null
            }

        if (gain != null) {
            processor.setTargetGain(gain)
            processor.enabled = true
        } else {
            processor.setTargetGain(0)
            processor.enabled = false
        }

        if (updateCache) {
            cachedNormalizationMediaId = mediaId
            cachedNormalizationGainMb = gain
            cachedNormalizationEnabled = gain != null
        }
    }

    private fun applyAudioNormalizationBeforePlayback(
        processor: VolumeNormalizationAudioProcessor,
        playerProvider: () -> ExoPlayer?,
        mediaId: String,
        loudnessDb: Double?,
        perceptualLoudnessDb: Double?,
        preserveCachedIfMissing: Boolean = false,
    ) = runBlocking(Dispatchers.Main.immediate) {
        val targetPlayer = playerProvider() ?: return@runBlocking
        if (playerNormalizationProcessors[targetPlayer] !== processor ||
            targetPlayer.currentMediaItem?.mediaId != mediaId
        ) {
            return@runBlocking
        }

        val isCurrentPlayer = ::player.isInitialized && targetPlayer === player
        if (preserveCachedIfMissing &&
            loudnessDb == null &&
            perceptualLoudnessDb == null &&
            isCurrentPlayer &&
            cachedNormalizationMediaId == mediaId
        ) {
            return@runBlocking
        }
        if (isCurrentPlayer) {
            loudnessSetupGeneration++
            loudnessSetupJob?.cancel()
            loudnessSetupJob = null
        }
        applyAudioNormalization(
            processor = processor,
            mediaId = mediaId,
            loudnessDb = loudnessDb,
            perceptualLoudnessDb = perceptualLoudnessDb,
            updateCache = isCurrentPlayer,
        )
    }

    private fun setupAudioNormalization() {
        val requestGeneration = ++loudnessSetupGeneration
        loudnessSetupJob?.cancel()

        loudnessSetupJob = scope.launch {
            try {
                val currentMediaId = withContext(Dispatchers.Main) {
                    player.currentMediaItem?.mediaId
                }

                val normalizeAudio = normalizationEnabledCached

                if (normalizeAudio && currentMediaId != null) {
                    val format = withContext(Dispatchers.IO) {
                        database.format(currentMediaId).first()
                    }

                    Timber.tag(TAG).d("Audio normalization enabled: $normalizeAudio")

                    withContext(Dispatchers.Main) {
                        if (!isActive || requestGeneration != loudnessSetupGeneration) return@withContext
                        if (player.currentMediaItem?.mediaId != currentMediaId) return@withContext

                        val processor = playerNormalizationProcessors[player] ?: return@withContext
                        if (format != null || cachedNormalizationMediaId != currentMediaId) {
                            applyAudioNormalization(
                                processor = processor,
                                mediaId = currentMediaId,
                                loudnessDb = format?.loudnessDb,
                                perceptualLoudnessDb = format?.perceptualLoudnessDb,
                                updateCache = true,
                            )
                        }
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        if (!isActive || requestGeneration != loudnessSetupGeneration) return@withContext
                        cachedNormalizationMediaId = null
                        cachedNormalizationGainMb = null
                        cachedNormalizationEnabled = false
                        playerNormalizationProcessors.values.forEach { it.enabled = false }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportException(e)
                playerNormalizationProcessors.values.forEach { it.enabled = false }
            }
        }
    }

    private fun openAudioEffectSession() {
        val audioSessionId = player.audioSessionId
        if (audioSessionId == C.AUDIO_SESSION_ID_UNSET || audioSessionId <= 0) {
            return
        }

        if (isAudioEffectSessionOpened && openedAudioEffectSessionId == audioSessionId) {
            return
        }

        if (isAudioEffectSessionOpened && openedAudioEffectSessionId > 0) {
            closeAudioEffectSession(sessionIdOverride = openedAudioEffectSessionId, clearNormalizationCache = false)
        }

        isAudioEffectSessionOpened = true
        openedAudioEffectSessionId = audioSessionId


    }

    private fun closeAudioEffectSession(sessionIdOverride: Int? = null, clearNormalizationCache: Boolean = true) {
        val sessionIdToClose = sessionIdOverride ?: openedAudioEffectSessionId

        loudnessSetupGeneration++
        loudnessSetupJob?.cancel()
        loudnessSetupJob = null

        // Guard: only release/reset state if closing the currently active session
        val isClosingCurrentSession =
            isAudioEffectSessionOpened &&
                    openedAudioEffectSessionId != C.AUDIO_SESSION_ID_UNSET &&
                    sessionIdToClose == openedAudioEffectSessionId

        if (isClosingCurrentSession) {

            isAudioEffectSessionOpened = false
            openedAudioEffectSessionId = C.AUDIO_SESSION_ID_UNSET
        }


    }

    /** Skips each reported segment once, so that seeking back into it still plays it. */
    private fun watchSponsorBlockSegments(mediaItem: MediaItem?) {
        sponsorBlockJob?.cancel()
        val mediaId = mediaItem?.mediaId
        if (!sponsorBlockEnabled || mediaId == null) return
        sponsorBlockJob = scope.launch {
            val pending = SponsorBlock.segments(mediaId).toMutableList()
            while (pending.isNotEmpty() && player.currentMediaItem?.mediaId == mediaId) {
                // An add-on source plays another recording, whose timing can differ from the video.
                if (player.isPlaying && activeAddonStreams.get(mediaId) == null &&
                    castConnectionHandler?.isCasting?.value != true
                ) {
                    val position = player.currentPosition
                    val duration = player.duration
                    pending.firstOrNull { SponsorBlock.skipTarget(it, position, duration) != null }?.let { segment ->
                        pending.remove(segment)
                        SponsorBlock.skipTarget(segment, position, duration)?.let { player.seekTo(it) }
                    }
                }
                delay(if (player.isPlaying) 500 else 2_000)
            }
        }
    }

    /** Called on both track transitions and when SoundProof is enabled/refreshed.
     * The database lookup runs off the main thread, never holds a network lock,
     * and the playback action is guarded against stale asynchronous results.
     */
    private fun checkSoundProofForCurrent(mediaItem: MediaItem?) {
        soundProofCheckJob?.cancel()
        if (!cachedSoundProofSkipAi || mediaItem == null) return
        val candidateId = mediaItem.mediaId
        // Some queue items have not hydrated their metadata yet; the
        // service's active media metadata can contain the proper artist names.
        val artists = (mediaItem.metadata?.artists?.map { it.name }.orEmpty()
            .ifEmpty {
                currentMediaMetadata.value?.takeIf { it.id == candidateId }
                    ?.artists?.map { it.name }.orEmpty()
            }
            .ifEmpty {
                currentSong.value?.takeIf { it.song.id == candidateId }
                    ?.orderedArtists?.map { it.name }.orEmpty()
            }).filter { it.isNotBlank() }
        if (artists.isEmpty()) {
            consecutiveSoundProofAutoSkips = 0
            return
        }
        val candidateIndex = player.currentMediaItemIndex
        soundProofCheckJob = scope.launch {
            val reported = soundProofRepository.shouldSkipArtist(artists)
            if (cachedSoundProofSkipAi &&
                player.currentMediaItem?.mediaId == candidateId &&
                player.currentMediaItemIndex == candidateIndex &&
                castConnectionHandler?.isCasting?.value != true
            ) {
                if (!reported) {
                    consecutiveSoundProofAutoSkips = 0
                } else if (SoundProofPolicy.fullQueueAlreadySkipped(
                        consecutiveSoundProofAutoSkips, player.mediaItemCount
                    )
                ) {
                    // With repeat-all and every artist reported, repeated
                    // seeks would otherwise spin through the queue forever.
                    player.pause()
                } else {
                    consecutiveSoundProofAutoSkips++
                    Timber.tag("SoundProof").i("Skipping community-reported AI artist in queue")
                    if (player.hasNextMediaItem()) player.seekToNextMediaItem()
                    else player.pause()
                }
            }
        }
    }

    private var previousMediaItemIndex = C.INDEX_UNSET
    private var previousEpisodeId: String? = null

    // Tracks the mediaId that was playing immediately before the current
    // onMediaItemTransition call, so we can decide whether IT finished
    // naturally (and is therefore safe to mark as fully cached).
    private var lastTransitionedMediaId: String? = null
    private var previousEpisodePosition: Long = 0L

    /**
     * Save podcast episode playback position to database.
     * Only saves if the item is an episode and position is meaningful (> 3 seconds).
     */
    private fun saveEpisodePosition(
        episodeId: String,
        positionMs: Long,
    ) {
        if (positionMs < 3000) return // Don't save if less than 3 seconds played
        scope.launch(Dispatchers.IO + SilentHandler) {
            database.updatePlaybackPosition(episodeId, positionMs)
            Timber.tag(TAG).d("Saved episode position: $episodeId at ${positionMs}ms")
        }
    }

    /**
     * Restore podcast episode playback position from database.
     * Seeks to saved position if available.
     */
    private fun restoreEpisodePosition(episodeId: String) {
        scope.launch(Dispatchers.IO + SilentHandler) {
            val savedPosition = database.getPlaybackPosition(episodeId)
            if (savedPosition != null && savedPosition > 0) {
                withContext(Dispatchers.Main) {
                    if (player.currentMediaItem?.mediaId == episodeId) {
                        player.seekTo(savedPosition)
                        Timber.tag(TAG).d("Restored episode position: $episodeId to ${savedPosition}ms")
                    }
                }
            }
        }
    }

    override fun onMediaItemTransition(
        mediaItem: MediaItem?,
        reason: Int,
    ) {
        // Only natural completion transitions mark the previous track as fully cached,
        // never a manual skip or seek. Read lastTransitionedMediaId before replacing it.
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
            reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
        ) {
            lastTransitionedMediaId?.let { previousId ->
                scope.launch(Dispatchers.IO) { markCachedIfFullyDownloaded(previousId) }
            }
        }
        lastTransitionedMediaId = mediaItem?.mediaId
        initialBufferRecoveryJob?.cancel()
        initialBufferRecoveryJob = null
        bufferStallRecovery.reset()
        retryJob?.cancel()
        retryJob = null
        updateInitialBufferRecovery(player.playbackState)

        previousEpisodeId?.let { episodeId ->
            if (previousEpisodePosition > 0) {
                saveEpisodePosition(episodeId, previousEpisodePosition)
            }
        }
        previousEpisodeId = null
        previousEpisodePosition = 0L

        val newMetadata = mediaItem?.metadata
        if (newMetadata?.isEpisode == true) {
            previousEpisodeId = newMetadata.id
            scope.launch {
                delay(100)
                restoreEpisodePosition(newMetadata.id)
            }
        }

        // Force Repeat One if the player ignored it and auto-advanced
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
            if (player.repeatMode == REPEAT_MODE_ONE &&
                previousMediaItemIndex != C.INDEX_UNSET &&
                previousMediaItemIndex != player.currentMediaItemIndex
            ) {
                player.seekTo(previousMediaItemIndex, 0)
            }
        }
        previousMediaItemIndex = player.currentMediaItemIndex


        setupAudioNormalization()
        // Fill recommendations before reaching the end of a standalone track;
        // the current audio must continue without waiting for this request.
        scheduleAutoplayRecommendations()
        prefetchNextAudioStream()

        checkSoundProofForCurrent(mediaItem)
        watchSponsorBlockSegments(mediaItem)

        // Skip if this change was triggered by Cast sync (to prevent loops)
        if (castConnectionHandler?.isCasting?.value == true &&
            castConnectionHandler?.isSyncingFromCast != true &&
            mediaItem != null
        ) {
            val metadata = mediaItem.metadata
            if (metadata != null) {
                // Try to navigate to the item if it's already in Cast queue
                // This avoids a full reload which causes the widget to refresh
                val navigated = castConnectionHandler?.navigateToMediaIfInQueue(metadata.id) ?: false
                if (!navigated) {
                    castConnectionHandler?.loadMedia(metadata)
                }
            }
        }

        if (cachedAutoLoadMore &&
            reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT &&
            player.mediaItemCount - player.currentMediaItemIndex <= 5 &&
            currentQueue.hasNextPage() &&
            !(cachedDisableLoadMoreWhenRepeatAll && player.repeatMode == REPEAT_MODE_ALL)
        ) {
            val queueAtRequest = currentQueue
            val generation = queueGeneration
            scope.launch(SilentHandler) {
                val mediaItems =
                    withContext(Dispatchers.IO) {
                        queueAtRequest
                            .nextPage()
                            .filterExplicit(cachedHideExplicit)
                            .filterVideoSongs(cachedHideVideoSongs)
                    }
                if (generation != queueGeneration || currentQueue !== queueAtRequest) return@launch
                if (player.playbackState != STATE_IDLE && mediaItems.isNotEmpty()) {
                    val existing = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }.toSet()
                    player.addMediaItems(mediaItems.filterNot { it.mediaId in existing }.distinctBy { it.mediaId })
                    if (player.shuffleModeEnabled) {
                        applyShuffleOrder(player.currentMediaItemIndex, player.mediaItemCount, cachedShufflePlaylistFirst)
                    }
                }
            }
        }

        if (cachedPersistentQueue) {
            saveQueueToDisk()
        }
    }

    override fun onPlaybackStateChanged(
        @Player.State playbackState: Int,
    ) {
        updateInitialBufferRecovery(playbackState)

        if (playbackState == Player.STATE_ENDED) {
            player.currentMediaItem?.mediaId?.let { mediaId ->
                scope.launch(Dispatchers.IO) { markCachedIfFullyDownloaded(mediaId) }
            }

            val repeatMode = player.repeatMode

            if (player.playWhenReady && repeatMode == REPEAT_MODE_ALL && player.mediaItemCount > 0) {
                player.seekTo(0, 0)
                player.prepare()
                player.play()
                return
            }

            if (player.playWhenReady && repeatMode == REPEAT_MODE_ONE) {
                player.seekTo(player.currentMediaItemIndex, 0)
                player.prepare()
                player.play()
                return
            }

            if (player.playWhenReady && cachedAutoplay) {
                if (player.hasNextMediaItem()) {
                    player.seekToNextMediaItem()
                    player.prepare()
                    if (castConnectionHandler?.isCasting?.value != true) player.play()
                } else if (castConnectionHandler?.isCasting?.value != true) {
                    // If YouTube's recommendation response arrives a little
                    // after the last track ended, keep autoplay continuous.
                    ensureRefillWatch()
                    requestNextSongOnDemand(automatic = true)
                }
            }
        }

        // Save state when playback state changes (but not during silence skipping)
        if (cachedPersistentQueue && !isSilenceSkipping) {
            saveQueueToDisk()
        }

        if (playbackState == Player.STATE_READY) {
            consecutivePlaybackErr = 0
            retryCount = 0
            waitingForNetworkConnection.value = false
            retryJob?.cancel()

            player.currentMediaItem?.mediaId?.let { mediaId ->
                resetRetryCount(mediaId)
                Timber.tag(TAG).d("Playback successful for $mediaId, reset retry count")
            }
            scheduleCrossfade()
            scheduleAutoplayRecommendations()
            prefetchNextAudioStream()
        }

    }

    override fun onPlayWhenReadyChanged(
        playWhenReady: Boolean,
        reason: Int,
    ) {
        // Safety net: if local player tries to start while casting, immediately pause it
        if (playWhenReady && castConnectionHandler?.isCasting?.value == true) {
            player.pause()
            return
        }

        if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
            if (playWhenReady) {
                isPausedByVolumeMute = false
            }

            if (!playWhenReady && !isPausedByVolumeMute) {
                wasPlayingBeforeVolumeMute = false
            }
        }

        if (!playWhenReady) {
            val currentMetadata = player.currentMediaItem?.metadata
            if (currentMetadata?.isEpisode == true && player.currentPosition > 0) {
                saveEpisodePosition(currentMetadata.id, player.currentPosition)
                previousEpisodePosition = player.currentPosition
            }
        }

        if (playWhenReady) {
            applyCachedAudioNormalizationNow()
            scheduleAutoplayRecommendations()
            prefetchNextAudioStream()
        }

        updateInitialBufferRecovery(player.playbackState)
    }

    private fun canWatchStreamStall(mediaId: String): Boolean =
        playerInitialized.value && !taskCleared && player.playWhenReady &&
            player.playbackState == Player.STATE_BUFFERING &&
            player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
            player.currentMediaItem?.mediaId == mediaId && player.playerError == null &&
            castConnectionHandler?.isCasting?.value != true && isNetworkConnected.value &&
            retryJob?.isActive != true &&
            downloadUtil.downloads.value[mediaId]?.state != androidx.media3.exoplayer.offline.Download.STATE_COMPLETED

    private fun updateInitialBufferRecovery(@Player.State playbackState: Int) {
        if (!playerInitialized.value) return
        val mediaId = player.currentMediaItem?.mediaId
        if (playbackState != Player.STATE_BUFFERING || mediaId == null ||
            !canWatchStreamStall(mediaId) || !bufferStallRecovery.canAttempt(mediaId, player.currentPosition)
        ) {
            initialBufferRecoveryJob?.cancel()
            initialBufferRecoveryJob = null
            return
        }
        if (initialBufferRecoveryJob?.isActive == true) return
        val watchedPlayer = player
        val generation = queueGeneration
        val initialPosition = player.currentPosition
        initialBufferRecoveryJob = scope.launch {
            delay(if (initialPosition < 5_000L) 15_000L else 12_000L)
            if (player !== watchedPlayer || generation != queueGeneration || !canWatchStreamStall(mediaId) ||
                kotlin.math.abs(player.currentPosition - initialPosition) > 1_000L
            ) return@launch
            if (!bufferStallRecovery.recordAttempt(mediaId, player.currentPosition)) return@launch

            val position = player.currentPosition.coerceAtLeast(0L)
            val index = player.currentMediaItemIndex
            if (index == C.INDEX_UNSET) return@launch
            val failedClient = songUrlCache.clientName(mediaId)
            Timber.tag(TAG).w("Stream stalled at %d ms; reopening current track", position)
            // Do not call stop/seek while the watchdog job is still registered:
            // state callbacks synchronously cancel that job. No suspension after
            // this point, and the same item/position/play intent is preserved.
            initialBufferRecoveryJob = null
            watchedPlayer.stop()
            if (!markAddonFailed(mediaId)) {
                songUrlCache.invalidate(mediaId)
                failedClient?.let { InnerTubeXPlayer.markStreamClientFailed(mediaId, it) }
                bypassCacheForQualityChange.add(mediaId)
                // Force the resolver to fetch a fresh stream and repair the
                // disposable cache; never clear a downloaded audio document.
                runCatching { playerCache.removeResource(mediaId) }
                    .onFailure { Timber.tag(TAG).w("Could not clear stalled streaming cache") }
            }
            watchedPlayer.seekTo(index, position)
            watchedPlayer.prepare()
        }
    }

    override fun onEvents(
        player: Player,
        events: Player.Events,
    ) {
        if (events.containsAny(
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED,
            )
        ) {
            scheduleCrossfade()
            updateInitialBufferRecovery(player.playbackState)
            val isBufferingOrReady =
                player.playbackState == Player.STATE_BUFFERING || player.playbackState == Player.STATE_READY
            if (isBufferingOrReady && player.playWhenReady) {
                val focusGranted = requestAudioFocus()
                if (focusGranted) {
                    openAudioEffectSession()
                }
            } else if (player.playbackState == Player.STATE_IDLE) {
                closeAudioEffectSession()
            }
        }
        if (events.containsAny(EVENT_TIMELINE_CHANGED, EVENT_POSITION_DISCONTINUITY)) {
            currentMediaMetadata.value = player.currentMetadata
        }

        if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED)) {
            updateWidgetUI(player.isPlaying)
            if (player.isPlaying) {
                startWidgetUpdates()
            } else {
                stopWidgetUpdates()
            }
        }

    }

    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
        updateNotification()
        if (shuffleModeEnabled) {
            if (player.mediaItemCount == 0) return

            // Already observed asynchronously from DataStore; never block the
            // audio/main looper reading preferences during a shuffle tap.
            val shufflePlaylistFirst = cachedShufflePlaylistFirst
            val currentIndex = player.currentMediaItemIndex
            val totalCount = player.mediaItemCount

            applyShuffleOrder(currentIndex, totalCount, shufflePlaylistFirst)
        }

        scope.launch {
            safeDataStoreEdit { settings ->
                if (settings[RememberShuffleAndRepeatKey] ?: true) {
                    settings[ShuffleModeKey] = shuffleModeEnabled
                }
            }
        }

        // No queue items or position changed: repeat/shuffle preference is
        // persisted above in DataStore. Serializing the entire queue to disk
        // here blocked the main/audio playback thread on every button tap.
        // The periodic, transition and shutdown queue backups remain intact.
    }

    override fun onRepeatModeChanged(repeatMode: Int) {
        updateNotification()
        scope.launch {
            safeDataStoreEdit { settings ->
                if (settings[RememberShuffleAndRepeatKey] ?: true) {
                    settings[RepeatModeKey] = repeatMode
                }
            }
        }

        // Repeat only changes the mode, not the queue content or its position.
        // DataStore above remembers it; avoid synchronous disk IO on this tap.
    }

    /**
     * Applies a new shuffle order to the player, maintaining the current item's position.
     * If `shufflePlaylistFirst` is true, it attempts to shuffle original items separately from added items.
     */
    private fun applyShuffleOrder(
        currentIndex: Int,
        totalCount: Int,
        shufflePlaylistFirst: Boolean,
    ) {
        if (totalCount == 0) return

        if (shufflePlaylistFirst && originalQueueSize > 0 && originalQueueSize < totalCount) {
            // Shuffle original items and added items separately
            val originalIndices = (0 until originalQueueSize).filter { it != currentIndex }.toMutableList()
            val addedIndices = (originalQueueSize until totalCount).filter { it != currentIndex }.toMutableList()

            originalIndices.shuffle()
            addedIndices.shuffle()

            val shuffledIndices = IntArray(totalCount)
            var pos = 0
            shuffledIndices[pos++] = currentIndex

            if (currentIndex < originalQueueSize) {
                originalIndices.forEach { shuffledIndices[pos++] = it }
                addedIndices.forEach { shuffledIndices[pos++] = it }
            } else {
                (0 until originalQueueSize).shuffled().forEach { shuffledIndices[pos++] = it }
                addedIndices.forEach { shuffledIndices[pos++] = it }
            }
            player.setShuffleOrder(DefaultShuffleOrder(shuffledIndices, System.currentTimeMillis()))
        } else {
            val shuffledIndices = IntArray(totalCount) { it }
            shuffledIndices.shuffle()
            // Ensure current item is first in the shuffle order
            val currentItemIndexInShuffled = shuffledIndices.indexOf(currentIndex)
            if (currentItemIndexInShuffled != -1) { // Should always be true if totalCount > 0
                val temp = shuffledIndices[0]
                shuffledIndices[0] = shuffledIndices[currentItemIndexInShuffled]
                shuffledIndices[currentItemIndexInShuffled] = temp
            }
            player.setShuffleOrder(DefaultShuffleOrder(shuffledIndices, System.currentTimeMillis()))
        }
    }

    /**
     * Extracts the HTTP response code from an error's cause chain.
     * Returns null if no HTTP response code is found.
     */
    private fun getHttpResponseCode(error: PlaybackException): Int? {
        var cause: Throwable? = error.cause
        while (cause != null) {
            if (cause is HttpDataSource.InvalidResponseCodeException) {
                return cause.responseCode
            }
            cause = cause.cause
        }
        return null
    }

    /**
     * Checks if the error is caused by an expired/forbidden URL (HTTP 403 or 410).
     * This typically happens when a YouTube stream URL expires.
     */
    private fun isExpiredUrlError(error: PlaybackException): Boolean {
        val responseCode = getHttpResponseCode(error)
        return responseCode == 403 || responseCode == 410
    }

    /**
     * Checks if the error is a Range Not Satisfiable error (HTTP 416).
     * This happens when cached data doesn't match the actual stream size.
     */
    private fun isRangeNotSatisfiableError(error: PlaybackException): Boolean {
        val responseCode = getHttpResponseCode(error)
        return responseCode == 416
    }

    /**
     * Checks if the error is a "page needs to be reloaded" error.
     * This is a YouTube-specific error that requires refreshing the stream.
     */
    private fun isPageReloadError(error: PlaybackException): Boolean {
        val errorMessage = error.message?.lowercase() ?: ""
        val causeMessage = error.cause?.message?.lowercase() ?: ""
        val innerCauseMessage =
            error.cause
                ?.cause
                ?.message
                ?.lowercase() ?: ""

        val reloadKeywords =
            listOf(
                "page needs to be reloaded",
                "pagina deve essere ricaricata",
                "la pagina deve essere ricaricata",
                "page must be reloaded",
                "reload",
                "ricaricata",
            )

        return reloadKeywords.any { keyword ->
            errorMessage.contains(keyword) ||
                causeMessage.contains(keyword) ||
                innerCauseMessage.contains(keyword)
        }
    }

    private fun isNetworkRelatedError(error: PlaybackException): Boolean {
        // Don't treat specific errors as network errors - they need special handling
        if (isExpiredUrlError(error) || isRangeNotSatisfiableError(error) || isPageReloadError(error)) {
            return false
        }
        return error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            error.cause is java.net.ConnectException ||
            error.cause is java.net.UnknownHostException ||
            (error.cause as? PlaybackException)?.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
    }

    /**
     * Checks if the error is caused by AudioTrack write or initialization failures.
     * These errors indicate the audio renderer is in a corrupted/invalid state.
     */
    private fun isAudioRendererError(error: PlaybackException): Boolean =
        error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
            (error.cause as? PlaybackException)?.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED ||
            (error.cause as? PlaybackException)?.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED

    /**
     * Checks if the error is an IO_FILE_NOT_FOUND (ENOENT).
     *
     * In practice this surfaces when the player cache reports a chunk as cached
     * but the backing file has been evicted/removed (e.g. LRU eviction racing
     * with a buffer read, an external cache wipe, or partial corruption).
     * CacheDataSource then falls back to the upstream DefaultDataSource with a
     * URI that is just the bare mediaId (no scheme), which is interpreted as a
     * local file path and fails to open.
     */
    private fun isFileNotFoundError(error: PlaybackException): Boolean =
        error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
            (error.cause as? PlaybackException)?.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND

    private fun isRemotePlaybackError(error: PlaybackException): Boolean =
        error.errorCode == PlaybackException.ERROR_CODE_REMOTE_ERROR

    private fun isStreamClientError(error: PlaybackException): Boolean =
        error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED

    private fun rebuildOfflineSource() {
        val index = player.currentMediaItemIndex
        if (index == C.INDEX_UNSET) return
        val items = List(player.mediaItemCount) { player.getMediaItemAt(it) }
        val position = player.currentPosition.coerceAtLeast(0L)
        val playing = player.playWhenReady
        val order = player.shuffleOrder
        retryJob?.cancel()
        waitingForNetworkConnection.value = false
        currentStreamClient.value = null
        player.setMediaItems(items, index, position)
        player.setShuffleOrder(order)
        player.playWhenReady = playing
        player.prepare()
    }

    override fun onPlayerError(error: PlaybackException) {
        super.onPlayerError(error)

        if (!playerInitialized.value) {
            Timber.tag(TAG).e(error, "Player error occurred but player not initialized")
            return
        }

        val mediaId = player.currentMediaItem?.mediaId
        if (mediaId != null && markAddonFailed(mediaId)) {
            rebuildOfflineSource()
            return
        }
        val failedStreamClient = mediaId?.let(songUrlCache::clientName)
        Timber
            .tag(TAG)
            .w(error, "Player error occurred for $mediaId: errorCode=${error.errorCode}, message=${error.message}")
        reportException(error)

        if (mediaId != null && hasExceededRetryLimit(mediaId)) {
            Timber.tag(TAG).w("Song $mediaId has exceeded retry limit, skipping")
            markSongAsFailed(mediaId)
            handleFinalFailure()
            return
        }

        if (mediaId != null && (isStreamClientError(error) || isFileNotFoundError(error)) &&
            downloadUtil.downloads.value[mediaId]?.state == androidx.media3.exoplayer.offline.Download.STATE_COMPLETED) {
            incrementRetryCount(mediaId)
            rebuildOfflineSource()
            return
        }

        if (mediaId != null) {
            performAggressiveCacheClear(mediaId)
        }

        when {
            isAudioRendererError(error) -> {
                Timber.tag(TAG).d("AudioTrack error detected (${error.errorCode}), performing safe recovery")
                handleAudioRendererError(mediaId)
                return
            }

            isRangeNotSatisfiableError(error) -> {
                Timber.tag(TAG).d("Range Not Satisfiable (416) detected, performing strict recovery")
                handleRangeNotSatisfiableError(mediaId)
                return
            }

            isPageReloadError(error) -> {
                Timber.tag(TAG).d("Page reload error detected, performing strict recovery")
                handlePageReloadError(mediaId)
                return
            }

            isExpiredUrlError(error) -> {
                Timber.tag(TAG).d("Expired URL (403/410) detected, refreshing stream URL")
                handleExpiredUrlError(mediaId, failedStreamClient)
                return
            }

            isFileNotFoundError(error) -> {
                Timber.tag(TAG).d("Cache file missing (ENOENT) detected, refreshing stream")
                handleFileNotFoundError(mediaId)
                return
            }

            isRemotePlaybackError(error) -> {
                Timber.tag(TAG).d("Remote playback error detected (${error.errorCode}), refreshing stream URL")
                handleExpiredUrlError(mediaId, failedStreamClient)
                return
            }

            !isNetworkConnected.value -> {
                Timber.tag(TAG).d("No internet connection, waiting for connection")
                waitOnNetworkError()
                return
            }

            isNetworkRelatedError(error) -> {
                Timber.tag(TAG).d("Network-related error detected while connected, attempting recovery")
                handleGenericIOError(mediaId)
                return
            }

            isStreamClientError(error) -> {
                Timber.tag(TAG).d("Stream client error detected (${error.errorCode}), trying the next client")
                handleStreamClientError(mediaId, failedStreamClient)
                return
            }
        }

        if (dataStore.get(AutoSkipNextOnErrorKey, false)) {
            Timber.tag(TAG).d("Auto-skipping to next track due to unrecoverable error")
            skipOnError()
        } else {
            Timber.tag(TAG).d("Stopping playback due to unrecoverable error")
            stopOnError()
        }
    }

    /**
     * Performs aggressive cache clearing for a media item.
     * Clears both player cache and download cache, plus URL cache.
     */
    private fun performAggressiveCacheClear(mediaId: String) {
        Timber.tag(TAG).d("Performing aggressive cache clear")

        songUrlCache.invalidate(mediaId)

        try {
            playerCache.removeResource(mediaId)
            Timber.tag(TAG).d("Cleared player cache")
        } catch (e: Exception) {
            Timber.tag(TAG).e("Failed to clear player cache type=${e::class.simpleName ?: "unknown"}")
        }
    }

    /**
     * Checks if a song has exceeded the retry limit.
     */
    private fun hasExceededRetryLimit(mediaId: String): Boolean {
        val currentRetries = currentMediaIdRetryCount[mediaId] ?: 0
        return currentRetries >= MAX_RETRY_PER_SONG
    }

    /**
     * Increments the retry count for a song.
     */
    private fun incrementRetryCount(mediaId: String) {
        val currentRetries = currentMediaIdRetryCount[mediaId] ?: 0
        currentMediaIdRetryCount[mediaId] = currentRetries + 1
        Timber.tag(TAG).d("Retry count for $mediaId: ${currentRetries + 1}/$MAX_RETRY_PER_SONG")
    }

    /**
     * Resets the retry count for a song (called on successful playback).
     */
    private fun resetRetryCount(mediaId: String) {
        currentMediaIdRetryCount.remove(mediaId)
        recentlyFailedSongs.remove(mediaId)
    }

    /**
     * Marks a song as failed to prevent further retry attempts.
     */
    private fun markSongAsFailed(mediaId: String) {
        recentlyFailedSongs.add(mediaId)
        currentMediaIdRetryCount.remove(mediaId)

        failedSongsClearJob?.cancel()
        failedSongsClearJob =
            scope.launch {
                delay(5 * 60 * 1000L) // 5 minutes
                recentlyFailedSongs.clear()
                Timber.tag(TAG).d("Cleared recently failed songs list")
            }
    }

    /**
     * Handles AudioTrack errors (write failed, init failed) with safe recovery.
     * These errors indicate the audio renderer is corrupted and needs careful reset.
     */
    private fun handleAudioRendererError(mediaId: String?) {
        if (mediaId == null) {
            handleFinalFailure()
            return
        }

        incrementRetryCount(mediaId)

        retryJob?.cancel()
        retryJob =
            scope.launch {
                try {
                    player.pause()
                    Timber.tag(TAG).d("Paused playback due to AudioTrack error")

                    // Wait longer for audio renderer to settle before retry
                    // This prevents the renderer from continuing to fail in a loop
                    delay(RETRY_DELAY_MS * 3) // 3 seconds instead of 1 second

                    if (!playerInitialized.value) {
                        Timber.tag(TAG).w("Player no longer initialized, aborting AudioTrack recovery")
                        return@launch
                    }

                    val currentIndex = player.currentMediaItemIndex
                    if (currentIndex != C.INDEX_UNSET) {
                        // Seek to current position to force a clean audio renderer reinit
                        val currentPosition = player.currentPosition
                        player.seekTo(currentIndex, currentPosition)
                        player.prepare()

                        Timber.tag(TAG).d("Retrying playback for $mediaId after AudioTrack error")

                        if (wasPlayingBeforeAudioFocusLoss) {
                            delay(500) // Brief delay to allow renderer to be ready
                            if (hasAudioFocus && playerInitialized.value) {
                                if (castConnectionHandler?.isCasting?.value != true) {
                                    player.play()
                                }
                            }
                        }
                    } else {
                        Timber.tag(TAG).w("Invalid media item index during AudioTrack recovery")
                        handleFinalFailure()
                    }
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error during AudioTrack error recovery")
                    handleFinalFailure()
                }
            }
    }

    /**
     * Handles Range Not Satisfiable (416) errors with strict recovery.
     * This error occurs when cached data doesn't match the actual stream size.
     */
    private fun handleRangeNotSatisfiableError(mediaId: String?) {
        if (mediaId == null) {
            handleFinalFailure()
            return
        }

        incrementRetryCount(mediaId)

        retryJob?.cancel()
        retryJob =
            scope.launch {
                performAggressiveCacheClear(mediaId)

                delay(RETRY_DELAY_MS)

                // Force re-prepare from position 0 to avoid range issues
                val currentIndex = player.currentMediaItemIndex
                player.seekTo(currentIndex, 0)
                player.prepare()

                Timber.tag(TAG).d("Retrying playback for $mediaId after 416 error (from position 0)")
            }
    }

    /**
     * Handles "page needs to be reloaded" errors with strict recovery.
     * This requires clearing decryption caches and getting fresh stream URLs.
     */
    private fun handlePageReloadError(mediaId: String?) {
        if (mediaId == null) {
            handleFinalFailure()
            return
        }

        incrementRetryCount(mediaId)

        retryJob?.cancel()
        retryJob =
            scope.launch {
                Timber.tag(TAG).d("Handling page reload error for $mediaId")

                performAggressiveCacheClear(mediaId)

                // Additional delay for page reload errors as they may be rate-limited
                delay(RETRY_DELAY_MS * 2)

                val currentPosition = player.currentPosition
                val currentIndex = player.currentMediaItemIndex
                player.seekTo(currentIndex, currentPosition)
                player.prepare()

                Timber.tag(TAG).d("Retrying playback for $mediaId after page reload error")
            }
    }

    /**
     * Handles expired URL (403/410) errors by clearing caches and retrying.
     */
    private fun handleExpiredUrlError(
        mediaId: String?,
        failedStreamClient: String?,
    ) {
        if (mediaId == null) {
            handleFinalFailure()
            return
        }

        refreshStreamAndRetry(
            mediaId = mediaId,
            failedStreamClient = failedStreamClient,
            refreshCipherConfig = true,
            retryReason = "expired URL error",
        )
    }

    private fun refreshStreamAndRetry(
        mediaId: String,
        failedStreamClient: String?,
        refreshCipherConfig: Boolean,
        retryReason: String,
    ) {
        if (hasExceededRetryLimit(mediaId)) {
            Timber.tag(TAG).w("Song reached the retry limit during $retryReason")
            markSongAsFailed(mediaId)
            handleFinalFailure()
            return
        }

        incrementRetryCount(mediaId)

        songUrlCache.invalidate(mediaId)
        failedStreamClient?.let { InnerTubeXPlayer.markStreamClientFailed(mediaId, it) }
        Timber.tag(TAG).d("Cleared cached URL after $retryReason (client=$failedStreamClient)")

        if (refreshCipherConfig) {
            // A rejection can mean the cipher produced a wrong-but-non-throwing signature. If a
            // rate-limited refresh corrects the table, allow failed clients again on the next resolution.
            scope.launch {
                if (InnerTubeXPlayer.refreshAfterStreamRejection()) {
                    Timber.tag(TAG).d("Player config changed after stream rejection: restoring stream clients")
                    InnerTubeXPlayer.clearStreamClientFailures()
                }
            }
        }

        val retryPosition = player.currentPosition
        val retryIndex = player.currentMediaItemIndex
        val retryPlayWhenReady = player.playWhenReady
        retryJob?.cancel()
        retryJob =
            scope.launch {
                delay(RETRY_DELAY_MS)

                if (player.currentMediaItem?.mediaId != mediaId ||
                    player.currentMediaItemIndex != retryIndex ||
                    player.currentPosition != retryPosition ||
                    player.playWhenReady != retryPlayWhenReady
                ) {
                    Timber.tag(TAG).d("Skipping stale retry for $mediaId after $retryReason")
                    return@launch
                }

                retryJob = null
                player.seekTo(retryIndex, retryPosition)
                player.prepare()

                Timber.tag(TAG).d("Retrying playback for $mediaId after $retryReason")
            }
    }

    /**
     * Handles IO_FILE_NOT_FOUND (ENOENT) by purging any cached state for the
     * media item and forcing the resolver to fetch a fresh stream URL.
     *
     * The aggressive cache clear at the top of [onPlayerError] already drops
     * the player cache entry and the cached stream URL, so re-preparing the
     * player here causes the resolver to take the "fetch fresh stream" path
     * instead of attempting another cache read for a file that no longer
     * exists on disk.
     */
    private fun handleFileNotFoundError(mediaId: String?) {
        if (mediaId == null) {
            handleFinalFailure()
            return
        }

        incrementRetryCount(mediaId)

        retryJob?.cancel()
        retryJob =
            scope.launch {
                val currentPosition = player.currentPosition
                val currentIndex = player.currentMediaItemIndex
                if (currentIndex == C.INDEX_UNSET) {
                    Timber.tag(TAG).w("Invalid media item index during file-not-found recovery")
                    handleFinalFailure()
                    return@launch
                }
                player.seekTo(currentIndex, currentPosition)
                player.prepare()

                Timber.tag(TAG).d("Retrying playback for $mediaId after IO_FILE_NOT_FOUND")
            }
    }

    private fun handleStreamClientError(
        mediaId: String?,
        failedStreamClient: String?,
    ) {
        if (mediaId == null) {
            handleFinalFailure()
            return
        }

        refreshStreamAndRetry(
            mediaId = mediaId,
            failedStreamClient = failedStreamClient,
            refreshCipherConfig = false,
            retryReason = "stream client error",
        )
    }

    /**
     * Handles generic IO errors with recovery attempt.
     */
    private fun handleGenericIOError(mediaId: String?) {
        if (mediaId == null) {
            handleFinalFailure()
            return
        }

        incrementRetryCount(mediaId)

        retryJob?.cancel()
        retryJob =
            scope.launch {
                performAggressiveCacheClear(mediaId)
                delay(RETRY_DELAY_MS)

                val currentPosition = player.currentPosition
                val currentIndex = player.currentMediaItemIndex
                if (currentIndex != C.INDEX_UNSET) {
                    player.seekTo(currentIndex, currentPosition)
                }
                player.prepare()

                Timber.tag(TAG).d("Retrying playback for $mediaId after generic IO error")
            }
    }

    /**
     * Handles final failure when all recovery attempts have been exhausted.
     */
    private fun handleFinalFailure() {
        val autoSkipOnError = dataStore.get(AutoSkipNextOnErrorKey, false)
        val autoplay = dataStore.get(AutoplayKey, true)
        val canAdvance = player.hasNextMediaItem()

        if (autoSkipOnError || (autoplay && canAdvance)) {
            Timber.tag(TAG).d("All recovery attempts exhausted, auto-skipping to next track")
            skipOnError()
        } else {
            Timber.tag(TAG).d("All recovery attempts exhausted, stopping playback")
            stopOnError()
        }
    }

    override fun onDeviceVolumeChanged(
        volume: Int,
        muted: Boolean,
    ) {
        super.onDeviceVolumeChanged(volume, muted)
        val pauseOnMute = dataStore.get(PauseOnMute, false)

        if ((volume == 0 || muted) && pauseOnMute) {
            if (player.isPlaying) {
                wasPlayingBeforeVolumeMute = true
                isPausedByVolumeMute = true
                player.pause()
            }
        } else if (volume > 0 && !muted && pauseOnMute) {
            if (wasPlayingBeforeVolumeMute && !player.isPlaying && castConnectionHandler?.isCasting?.value != true) {
                wasPlayingBeforeVolumeMute = false
                isPausedByVolumeMute = false
                player.play()
            }
        }
    }

    private fun streamingCacheEnabled() =
        dataStore.get(EnableSongCacheKey, true) && dataStore.get(fr.makoff.music.constants.MaxSongCacheSizeKey, 10240) != 0

    private fun createCacheDataSource(includeDownloads: Boolean = true): DataSource.Factory {
        val httpNetwork = DefaultDataSource.Factory(this,
            OkHttpDataSource.Factory(OkHttpClient.Builder().proxy(YouTube.proxy)
                .proxyAuthenticator { _, response ->
                    YouTube.proxyAuth?.let { auth -> response.request.newBuilder()
                        .header("Proxy-Authorization", auth).build() } ?: response.request
                }.build()))
        // Cache sees the complete logical stream. Only the HTTP transport
        // divides it into ranges, including when streaming cache is disabled.
        val network = DataSource.Factory { ChunkedStreamDataSource(httpNetwork) }
        return DataSource.Factory {
            val useStreamingCache = streamingCacheEnabled()
            val upstream: DataSource.Factory = if (useStreamingCache) CacheDataSource.Factory().setCache(playerCache)
                .setUpstreamDataSourceFactory(network).setFlags(FLAG_IGNORE_CACHE_ON_ERROR) else network
            (if (includeDownloads) CacheDataSource.Factory().setCache(downloadCache)
                .setUpstreamDataSourceFactory(upstream).setCacheWriteDataSinkFactory(null)
                .setFlags(FLAG_IGNORE_CACHE_ON_ERROR) else upstream).createDataSource()
        }
    }

    // Repair only the disposable streaming cache. Previous builds could record
    // the first 512 KiB / 1 MiB as the whole file; never truncate real downloads.
    private fun repairTruncatedStreamingCache(mediaId: String, knownLength: Long?) {
        if (knownLength == null || knownLength <= 0L) return
        val cachedLength = ContentMetadata.getContentLength(playerCache.getContentMetadata(mediaId))
        if (cachedLength > 0L && cachedLength != knownLength) {
            runCatching { playerCache.removeResource(mediaId) }
                .onFailure { Timber.tag(TAG).w("Could not repair stale streaming cache length") }
        }
    }

    private var isSilenceSkipping = false

    private fun handleLongSilenceDetected() {
        if (!instantSilenceSkipEnabled.value) return
        if (silenceSkipJob?.isActive == true) return

        silenceSkipJob =
            scope.launch {
                // Debounce so short fades or transitions do not trigger a jump.
                delay(200)
                performInstantSilenceSkip()
            }
    }

    private suspend fun performInstantSilenceSkip() {
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        if (duration <= INSTANT_SILENCE_SKIP_STEP_MS) return

        isSilenceSkipping = true
        try {
            var hops = 0
            val silenceProcessor = playerSilenceProcessors[player] ?: return
            while (coroutineContext.isActive && instantSilenceSkipEnabled.value && silenceProcessor.isCurrentlySilent()) {
                val current = player.currentPosition
                val target = (current + INSTANT_SILENCE_SKIP_STEP_MS).coerceAtMost(duration - 500)

                if (target <= current) break

                // Reset silence tracking before seeking to prevent immediate re-trigger
                silenceProcessor.resetTracking()
                player.seekTo(target)
                hops++

                if (hops >= 80 || target >= duration - 500) break

                delay(INSTANT_SILENCE_SKIP_SETTLE_MS)
            }
            if (hops > 0) {
                Timber.tag(TAG).d("Silence skip: jumped $hops times")
            }
        } finally {
            isSilenceSkipping = false
        }
    }

    private fun createDataSourceFactory(
        normalizationProcessor: VolumeNormalizationAudioProcessor,
        playerProvider: () -> ExoPlayer?,
    ): DataSource.Factory {
        val cachedFactory = createCacheDataSource()
        val streamingFactory = createCacheDataSource(includeDownloads = false)
        val addonFactory by lazy { OkHttpDataSource.Factory(AudioAddons.mediaClient) }
        return DataSource.Factory {
            // A progressive extractor cannot switch containers or byte offsets between opens.
            var bound = false
            var document: android.net.Uri? = null
            var useDownloadCache = false
            var addonStream: AudioAddons.Stream? = null
            val upstream = fr.makoff.music.downloads.LocalAudioDataSource(this, DataSource.Factory {
                when {
                    addonStream != null -> addonFactory
                    useDownloadCache -> cachedFactory
                    else -> streamingFactory
                }.createDataSource()
            })
            ResolvingDataSource(upstream) { dataSpec ->
            val mediaId = dataSpec.key ?: error("No media id")
            if (!bound) {
                document = downloadUtil.externalAudioUri(mediaId)
                val downloadState = downloadUtil.downloads.value[mediaId]?.state
                val cachedLength = ContentMetadata.getContentLength(downloadCache.getContentMetadata(mediaId))
                useDownloadCache = downloadState == androidx.media3.exoplayer.offline.Download.STATE_COMPLETED ||
                    (downloadState == null && cachedLength > 0L && downloadCache.isCached(mediaId, 0, cachedLength))
                val sources = audioAddons
                val canTryAddons = document == null && !useDownloadCache &&
                    sources.any(AudioAddon::enabled) && isNetworkConnected.value &&
                    (addonFailures.get(mediaId) ?: 0L) <= SystemClock.elapsedRealtime()
                if (canTryAddons) {
                    addonStream = runBlocking(Dispatchers.IO) {
                        findPlaybackMetadata(mediaId)?.let { AudioAddons.resolve(sources, it) }
                    }
                }
                val selected = addonStream
                if (selected != null) {
                    activeAddonStreams.put(mediaId, selected)
                    recoverSongDeduped(mediaId)
                } else {
                    activeAddonStreams.remove(mediaId)
                }
                bound = true
            }
            addonStream?.let { stream ->
                applyAudioNormalizationBeforePlayback(processor = normalizationProcessor, playerProvider = playerProvider,
                    mediaId = mediaId, loudnessDb = null, perceptualLoudnessDb = null, preserveCachedIfMissing = false)
                currentStreamClient.value = stream.name
                return@ResolvingDataSource dataSpec.withUri(stream.url.toUri())
            }
            document?.let { uri ->
                applyAudioNormalizationBeforePlayback(processor = normalizationProcessor, playerProvider = playerProvider,
                    mediaId = mediaId, loudnessDb = null, perceptualLoudnessDb = null, preserveCachedIfMissing = false)
                currentStreamClient.value = null
                return@ResolvingDataSource dataSpec.withUri(uri)
            }
            val storedFormat = runBlocking(Dispatchers.IO) { database.format(mediaId).first() }
            applyAudioNormalizationBeforePlayback(
                processor = normalizationProcessor,
                playerProvider = playerProvider,
                mediaId = mediaId,
                loudnessDb = storedFormat?.loudnessDb,
                perceptualLoudnessDb = storedFormat?.perceptualLoudnessDb,
                preserveCachedIfMissing = true,
            )

            val shouldBypassCache = bypassCacheForQualityChange.contains(mediaId)

            if (!shouldBypassCache) {
                val usePlayerCache = streamingCacheEnabled()

                val cachedStream = songUrlCache[mediaId]
                val knownLength = cachedStream?.contentLengthBytes?.takeIf { it > 0L }
                    ?: storedFormat?.contentLength?.takeIf { it > 0L }
                if (usePlayerCache && !useDownloadCache) {
                    repairTruncatedStreamingCache(mediaId, knownLength)
                }
                val contentLength =
                    knownLength
                        ?: ContentMetadata.getContentLength(playerCache.getContentMetadata(mediaId)).takeIf {
                            usePlayerCache && !useDownloadCache && it > 0L &&
                                !(isNetworkConnected.value && it in setOf(512L * 1024, 1024L * 1024))
                        }
                        ?: ContentMetadata
                            .getContentLength(downloadCache.getContentMetadata(mediaId))
                            .takeIf { it > 0L }
                val requiredLength =
                    when {
                        dataSpec.length >= 0 -> dataSpec.length
                        contentLength != null -> (contentLength - dataSpec.position).coerceAtLeast(1)
                        else -> null // A cached prefix is not proof of a complete stream.
                    }

                if (useDownloadCache && requiredLength != null && downloadCache.isCached(mediaId, dataSpec.position, requiredLength)) {
                    recoverSongDeduped(mediaId)
                    return@ResolvingDataSource dataSpec
                }

                if (usePlayerCache && requiredLength != null && playerCache.isCached(mediaId, dataSpec.position, requiredLength)) {
                    recoverSongDeduped(mediaId)
                    return@ResolvingDataSource dataSpec
                }

                cachedStream?.let { cachedStream ->
                    recoverSongDeduped(mediaId)
                    currentStreamClient.value = cachedStream.clientName
                    return@ResolvingDataSource dataSpec.withResolvedStream(cachedStream)
                }
            } else {
                Timber.tag(TAG).i("BYPASSING CACHE for $mediaId due to quality change")
            }

            val cacheGeneration = songUrlCache.generation(mediaId)
            Timber.tag(TAG).i("FETCHING STREAM: $mediaId | quality=$audioQuality")
            val playbackData =
                runBlocking(Dispatchers.IO) {
                    val song = database.songEntity(mediaId)
                    InnerTubeXPlayer.playerResponseForPlayback(
                        mediaId,
                        audioQuality = audioQuality,
                        connectivityManager = connectivityManager,
                        contentHints = ContentHints(
                            isExplicit = song?.explicit,
                            isUploaded = song?.isUploaded,
                        ),
                    )
                }.getOrElse { throwable ->
                    when (throwable) {
                        is PlaybackException -> {
                            throw throwable
                        }

                        is java.net.ConnectException, is java.net.UnknownHostException -> {
                            throw PlaybackException(
                                getString(R.string.error_no_internet),
                                throwable,
                                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                            )
                        }

                        is java.net.SocketTimeoutException -> {
                            throw PlaybackException(
                                getString(R.string.error_timeout),
                                throwable,
                                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                            )
                        }

                        else -> {
                            throw PlaybackException(
                                getString(R.string.error_unknown),
                                throwable,
                                PlaybackException.ERROR_CODE_REMOTE_ERROR,
                            )
                        }
                    }
                }

            val nonNullPlayback =
                requireNotNull(playbackData) {
                    getString(R.string.error_unknown)
                }
            run {
                val format = nonNullPlayback.format
                if (!useDownloadCache && streamingCacheEnabled()) {
                    repairTruncatedStreamingCache(mediaId, format.contentLength)
                }
                val loudnessDb = nonNullPlayback.audioConfig?.loudnessDb
                val perceptualLoudnessDb = nonNullPlayback.audioConfig?.perceptualLoudnessDb

                Timber
                    .tag(TAG)
                    .d("Storing format for $mediaId with loudnessDb: $loudnessDb, perceptualLoudnessDb: $perceptualLoudnessDb")
                if (loudnessDb == null && perceptualLoudnessDb == null) {
                    Timber.tag(TAG).w("No loudness data available from YouTube for video: $mediaId")
                }
                applyAudioNormalizationBeforePlayback(
                    processor = normalizationProcessor,
                    playerProvider = playerProvider,
                    mediaId = mediaId,
                    loudnessDb = loudnessDb,
                    perceptualLoudnessDb = perceptualLoudnessDb,
                )

                format.contentLength?.let { contentLength ->
                    database.query {
                        upsert(
                            FormatEntity(
                                id = mediaId,
                                itag = format.itag,
                                mimeType = format.mimeType.substringBefore(";"),
                                codecs =
                                    format.mimeType
                                        .substringAfter("codecs=", missingDelimiterValue = "")
                                        .substringBefore(";")
                                        .trim()
                                        .removeSurrounding("\""),
                                bitrate = format.bitrate,
                                sampleRate = format.audioSampleRate,
                                contentLength = contentLength,
                                loudnessDb = loudnessDb,
                                perceptualLoudnessDb = perceptualLoudnessDb,
                                playbackUrl = nonNullPlayback.playbackTracking?.videostatsPlaybackUrl?.baseUrl,
                            ),
                        )
                    }
                } ?: Timber.tag(TAG).w("Skipping format persistence without content length for $mediaId")
                recoverSongDeduped(mediaId, nonNullPlayback)

                if (bypassCacheForQualityChange.remove(mediaId)) {
                    Timber.tag(TAG).d("Cleared bypass cache flag for $mediaId after fresh fetch")
                }

                val streamUrl = nonNullPlayback.streamUrl
                currentStreamClient.value = nonNullPlayback.streamClient

                songUrlCache.put(
                    mediaId = mediaId,
                    url = streamUrl,
                    requestHeaders = nonNullPlayback.streamHeaders,
                    clientName = nonNullPlayback.streamClient,
                    expiresInSeconds = nonNullPlayback.streamExpiresInSeconds,
                    requireBoundedRange = nonNullPlayback.requireBoundedRange,
                    rangeChunkSizeBytes = nonNullPlayback.rangeChunkSizeBytes,
                    useRangeChunks = nonNullPlayback.useRangeChunks,
                    contentLengthBytes = format.contentLength,
                    expectedGeneration = cacheGeneration,
                )

                nonNullPlayback.playbackTracking?.let { tracking ->
                    if (tracking.videostatsPlaybackUrl?.baseUrl != null ||
                        tracking.videostatsWatchtimeUrl?.baseUrl != null
                    ) {
                        historyTrackingCache[cacheKey(mediaId)] =
                            YouTubeListeningHistoryReporter.Tracking(
                                playbackUrl = tracking.videostatsPlaybackUrl?.baseUrl,
                                watchtimeUrl = tracking.videostatsWatchtimeUrl?.baseUrl,
                                format = nonNullPlayback.format.itag,
                                isAccountBound = nonNullPlayback.streamClient == YouTubeClient.WEB_REMIX.clientName,
                            )
                    }
                }

                return@ResolvingDataSource dataSpec.withResolvedStream(
                    CachedStreamUrl(
                        url = streamUrl,
                        requestHeaders = nonNullPlayback.streamHeaders,
                        clientName = nonNullPlayback.streamClient,
                        requireBoundedRange = nonNullPlayback.requireBoundedRange,
                        rangeChunkSizeBytes = nonNullPlayback.rangeChunkSizeBytes,
                        useRangeChunks = nonNullPlayback.useRangeChunks,
                        contentLengthBytes = format.contentLength,
                    ),
                )
            }
        }
        }
    }

    private fun createMediaSourceFactory(
        normalizationProcessor: VolumeNormalizationAudioProcessor,
        playerProvider: () -> ExoPlayer?,
    ) =
        DefaultMediaSourceFactory(
            createDataSourceFactory(normalizationProcessor, playerProvider),
            ExtractorsFactory {
                arrayOf(MatroskaExtractor(), FragmentedMp4Extractor(), Mp4Extractor(), androidx.media3.extractor.flac.FlacExtractor(), androidx.media3.extractor.ogg.OggExtractor(), androidx.media3.extractor.mp3.Mp3Extractor(),
                    androidx.media3.extractor.wav.WavExtractor(), androidx.media3.extractor.ts.AdtsExtractor())
            },
        )

    private fun createRenderersFactory(
        normalizationProcessor: VolumeNormalizationAudioProcessor,
        eqProcessor: CustomEqualizerAudioProcessor,
        enhancerProcessor: SoundEnhancerAudioProcessor,
        silenceProcessor: SilenceDetectorAudioProcessor,
        useAudioTrackPlaybackParams: Boolean,
    ) = object : DefaultRenderersFactory(this) {
        override fun buildAudioRenderers(
            context: Context,
            extensionRendererMode: Int,
            mediaCodecSelector: MediaCodecSelector,
            enableDecoderFallback: Boolean,
            audioSink: AudioSink,
            eventHandler: Handler,
            eventListener: AudioRendererEventListener,
            out: ArrayList<Renderer>,
        ) {
            super.buildAudioRenderers(
                context,
                extensionRendererMode,
                mediaCodecSelector,
                enableDecoderFallback,
                audioSink,
                eventHandler,
                eventListener,
                out,
            )
            val coreRendererIndex = out.indexOfFirst { it is MediaCodecAudioRenderer }
            if (coreRendererIndex == -1) return
            out[coreRendererIndex] =
                object : MediaCodecAudioRenderer(
                    context,
                    mediaCodecSelector,
                    enableDecoderFallback,
                    eventHandler,
                    eventListener,
                    audioSink,
                ) {
                    override fun getCodecOperatingRateV23(
                        targetPlaybackSpeed: Float,
                        format: Format,
                        streamFormats: Array<Format>,
                    ): Float =
                        super.getCodecOperatingRateV23(
                            if (targetPlaybackSpeed in 0.95f..1.05f) 1f else targetPlaybackSpeed,
                            format,
                            streamFormats,
                        )
                }
        }

        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioTrackPlaybackParams: Boolean,
        ) = DefaultAudioSink
            .Builder(this@MusicService)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(useAudioTrackPlaybackParams)
            .setAudioProcessorChain(
                DefaultAudioSink.DefaultAudioProcessorChain(
                    arrayOf(
                        normalizationProcessor,
                        eqProcessor,
                        enhancerProcessor,
                        silenceProcessor,
                    ),
                    SilenceSkippingAudioProcessor(2_000_000, 20_000, 256),
                    SonicAudioProcessor(),
                ),
            ).build()
    }

    override fun onPlaybackStatsReady(
        eventTime: AnalyticsListener.EventTime,
        playbackStats: PlaybackStats,
    ) {
        val mediaItem = eventTime.timeline.getWindow(eventTime.windowIndex, Timeline.Window()).mediaItem
        val historyDurationMs = dataStore[HistoryDuration]?.times(1000f) ?: 30000f

        if (playbackStats.totalPlayTimeMs >= historyDurationMs &&
            !dataStore.get(PauseListenHistoryKey, false)
        ) {
            database.query {
                incrementTotalPlayTime(mediaItem.mediaId, playbackStats.totalPlayTimeMs)
                try {
                    insert(
                        Event(
                            songId = mediaItem.mediaId,
                            timestamp = LocalDateTime.now(),
                            playTime = playbackStats.totalPlayTimeMs,
                        ),
                    )
                } catch (_: SQLException) {
                }
            }
        }

        // Do NOT send a one-off YouTube playback ping only after the track
        // finishes: the active tracker reports genuine played time and progress
        // throughout listening, using the same cpn. The local history above
        // remains independent and retains its existing duration setting.
    }

    /**
     * Observe the *actual* local ExoPlayer position on the main dispatcher,
     * then do the private YouTube Music network reporting on IO. No per-frame
     * Compose work, wake locks, WebView timers or additional media players.
     */
    private fun startYouTubeListeningHistoryReporting() {
        scope.launch {
            while (isActive) {
                delay(5_000L)
                val media = player.currentMediaItem
                val metadata = media?.metadata
                val videoId = media?.mediaId
                val isLocalOrUploaded = metadata?.uploadEntityId != null ||
                    media?.localConfiguration?.uri?.scheme in listOf("file", "content")
                val account = buildString {
                    append(YouTube.dataSyncId.orEmpty())
                    append(':')
                    append(YouTube.authUser)
                    append(':')
                    append(YouTube.cookie.orEmpty().hashCode())
                }
                val snapshot = YouTubeListeningHistoryReporter.Sample(
                    mediaId = videoId,
                    account = account,
                    positionMs = player.currentPosition.coerceAtLeast(0L),
                    elapsedRealtimeMs = SystemClock.elapsedRealtime(),
                    isPlaying = player.isPlaying &&
                        castConnectionHandler?.isCasting?.value != true && !isLocalOrUploaded,
                    canSync = false,
                    tracking = videoId?.let { historyTrackingCache[cacheKey(it)] },
                )

                withContext(Dispatchers.IO) {
                    val syncAllowed = runCatching {
                        dataStore.get(YtmSyncKey, true) &&
                            !dataStore.get(PauseListenHistoryKey, false) &&
                            !YouTube.cookie.isNullOrBlank() &&
                            YouTube.cookie.orEmpty().contains("SAPISID") &&
                            isInternetConnected()
                    }.getOrDefault(false)

                    var tracking = snapshot.tracking
                    if (syncAllowed && snapshot.isPlaying && videoId != null &&
                        YouTubeListeningHistoryReporter.isYouTubeVideoId(videoId) &&
                        (tracking?.playbackUrl == null || tracking.watchtimeUrl == null || !tracking.isAccountBound)
                    ) {
                        val key = cacheKey(videoId)
                        val now = SystemClock.elapsedRealtime()
                        val last = historyLookupAt[key] ?: 0L
                        if (last == 0L || now - last > 120_000L) {
                            historyLookupAt[key] = now
                            // Authentication is intentional here: the stream
                            // extractor may use an unauthenticated playback
                            // client, and its tracking URL may not record
                            // history against the signed-in music account.
                            val remote = kotlinx.coroutines.withTimeoutOrNull(8_000L) {
                                YouTube.player(
                                    videoId = videoId,
                                    client = YouTubeClient.WEB_REMIX,
                                    signatureTimestamp = webPlayerSignatureTimestamp(),
                                )
                                    .getOrNull()
                            }?.playbackTracking
                            if (remote != null &&
                                (remote.videostatsPlaybackUrl?.baseUrl != null ||
                                 remote.videostatsWatchtimeUrl?.baseUrl != null)
                            ) {
                                tracking = YouTubeListeningHistoryReporter.Tracking(
                                    playbackUrl = remote.videostatsPlaybackUrl?.baseUrl ?: tracking?.playbackUrl,
                                    watchtimeUrl = remote.videostatsWatchtimeUrl?.baseUrl ?: tracking?.watchtimeUrl,
                                    format = tracking?.format,
                                    isAccountBound = true,
                                )
                                historyTrackingCache[key] = tracking!!
                            }
                        }
                    }
                    youtubeHistoryReporter.observe(
                        snapshot.copy(canSync = syncAllowed, tracking = tracking),
                    )
                }
            }
        }
    }

    /**
     * Player state is read here, on the main thread, but a long queue takes too long to serialize
     * there: it froze the UI several times for each selected song. Only shutdown waits for the write.
     */
    private fun saveQueueToDisk(blocking: Boolean = false) {
        if (player.mediaItemCount == 0) {
            Timber.tag(TAG).d("Skipping queue save - no media items")
            return
        }

        try {
            val persistQueue =
                currentQueue.toPersistQueue(
                    title = queueTitle,
                    items = player.mediaItems.mapNotNull { it.metadata },
                    mediaItemIndex = player.currentMediaItemIndex,
                    position = player.currentPosition,
                )

            val persistAutomix =
                PersistQueue(
                    title = "automix",
                    items = automixItems.value.mapNotNull { it.metadata },
                    mediaItemIndex = 0,
                    position = 0,
                )

            queueSaver.save(
                listOf(
                    filesDir.resolve(PERSISTENT_QUEUE_FILE) to persistQueue,
                    filesDir.resolve(PERSISTENT_AUTOMIX_FILE) to persistAutomix,
                ),
                blocking,
            )
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error during queue save operation")
            reportException(e)
        }
    }

    private fun savePlayerStateToDisk() {
        if (player.mediaItemCount == 0) return

        val playerState = PersistPlayerState(
            playWhenReady = player.playWhenReady,
            repeatMode = player.repeatMode,
            shuffleModeEnabled = player.shuffleModeEnabled,
            volume = playerVolume.value,
            currentPosition = player.currentPosition,
            currentMediaItemIndex = player.currentMediaItemIndex,
            playbackState = player.playbackState,
        )
        // While paused nothing changes, so skip the periodic rewrite.
        if (playerState == lastSavedPlayerState) return
        runCatching {
            filesDir.resolve(PERSISTENT_PLAYER_STATE_FILE).outputStream().use { fos ->
                ObjectOutputStream(fos).use { oos ->
                    oos.writeObject(playerState)
                }
            }
            lastSavedPlayerState = playerState
            Timber.tag(TAG).d("Player state saved successfully")
        }.onFailure {
            Timber.tag(TAG).e(it, "Failed to save player state")
            reportException(it)
        }
    }

    /**
     * [Context.startForegroundService] requires [startForeground] to succeed quickly. If we cannot
     * enter the foreground state, stop immediately so the system does not ANR the app process.
     */
    private fun ensureStartedAsForegroundOrStop(): Boolean =
        startForegroundSafely(
            notification = createFallbackForegroundNotification(),
            deniedMessage = "Foreground service start not allowed; stopping service to avoid ANR",
            failureMessage = "Failed to enter foreground; stopping service to avoid ANR",
        )

    private fun ensureForegroundWithLatestNotificationOrStop(): Boolean =
        startForegroundSafely(
            notification = latestMediaNotification ?: createFallbackForegroundNotification(),
            deniedMessage = "Foreground promotion denied during notification update; stopping service",
            failureMessage = "Failed to promote service during notification update; stopping service",
            stopOnFailure = true,
        )

    private fun tryEnsureForegroundWithLatestNotification(): Boolean =
        startForegroundSafely(
            notification = latestMediaNotification ?: createFallbackForegroundNotification(),
            deniedMessage = "Foreground promotion denied during notification update",
            failureMessage = "Failed to promote service during notification update",
            stopOnFailure = false,
        )

    private fun ensureForegroundChannelExists() {
        val nm = getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.music_player),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    private fun createFallbackForegroundNotification(): Notification {
        ensureForegroundChannelExists()
        val pending =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat
            .Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.music_player))
            .setContentText("")
            .setSmallIcon(R.drawable.small_icon)
            .setContentIntent(pending)
            .setOngoing(true)
            .build()
    }

    private fun startForegroundSafely(
        notification: Notification,
        deniedMessage: String,
        failureMessage: String,
        stopOnFailure: Boolean = true,
    ): Boolean =
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: ForegroundServiceStartNotAllowedException) {
            Timber.tag(TAG).w(e, deniedMessage)
            if (stopOnFailure) {
                stopSelf()
            }
            false
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, failureMessage)
            reportException(e)
            if (stopOnFailure) {
                stopSelf()
            }
            false
        }

    override fun onDestroy() {
        isRunning = false

        if (!::player.isInitialized) {
            try {
                scope.cancel()
            } catch (_: Exception) {
            }
            super.onDestroy()
            shutdownDeferred.complete(Unit)
            return
        }

        val currentMetadata = player.currentMediaItem?.metadata
        if (currentMetadata?.isEpisode == true) {
            val positionMs = player.currentPosition
            if (positionMs > 0) {
                try {
                    runBlocking(Dispatchers.IO) {
                        database.updatePlaybackPosition(currentMetadata.id, positionMs)
                    }
                } catch (e: Exception) {
                    Timber.tag(TAG).w(e, "Could not save final episode position")
                }
            }
        }

        try {
            unregisterReceiver(screenStateReceiver)
        } catch (e: Exception) {
        }
        audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
        castConnectionHandler?.release()
        if (dataStore.get(PersistentQueueKey, true)) {
            saveQueueToDisk(blocking = true)
            savePlayerStateToDisk()
        }
        connectivityObserver.unregister()
        abandonAudioFocus()
        closeAudioEffectSession()
        mediaLibrarySessionCallback.release()
        mediaSession?.release()
        crossfadeMessage?.cancel()
        crossfadeMessage = null
        crossfadeJob?.cancel()
        crossfadeJob = null
        secondaryPlayer?.let { pendingPlayer ->
            pendingPlayer.removeListener(secondaryPlayerListener)
            releaseExoPlayer(pendingPlayer)
        }
        secondaryPlayer = null
        fadingPlayer?.let(::releaseExoPlayer)
        fadingPlayer = null
        isCrossfading = false
        player.removeListener(this)
        initialBufferRecoveryJob?.cancel()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        releaseExoPlayer(player)
        scope.cancel()
        super.onDestroy()
        shutdownDeferred.complete(Unit)
    }

    override fun onBind(intent: Intent?) =
        super.onBind(intent) ?: binder.also {
            // The app UI rebinding to a still-alive instance means the user is back.
            taskCleared = false
        }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (dataStore.get(StopMusicOnTaskClearKey, false)) {
            stopOnTaskClear()
        } else {
            super.onTaskRemoved(rootIntent)
        }
    }

    /**
     * Idempotent hard stop: besides the current player, in-flight playQueue work, crossfade
     * players and late Media3 notification updates can otherwise resume audio or repost the
     * notification after the task is cleared.
     */
    fun stopOnTaskClear() {
        if (taskCleared) return
        taskCleared = true
        crossfadeJob?.cancel()
        crossfadeJob = null
        crossfadeMessage?.cancel()
        // Remote playback (Cast) is independent of the local ExoPlayer; ending the session
        // is required or audio keeps playing on the Cast device.
        runCatching {
            if (castConnectionHandler?.isCasting?.value == true) {
                castConnectionHandler?.disconnect()
            }
            if (::player.isInitialized) {
                listOfNotNull(player, secondaryPlayer, fadingPlayer).forEach {
                    it.pause()
                    it.stop()
                }
                wasPlayingBeforeAudioFocusLoss = false
                abandonAudioFocus()
            }
        }.onFailure { Timber.tag(TAG).e(it, "Failed to stop playback on task clear") }
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        latestMediaNotification = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        // Media3: coordinates notification/foreground teardown and stopSelf; required when
        // playback was ongoing (default super.onTaskRemoved keeps the service alive).
        runCatching { pauseAllPlayersAndStopSelf() }.onFailure { stopSelf() }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        // External controllers (Android Auto, Bluetooth, Wear) only connect when the user is using
        // them, and they keep this instance alive after a task clear, so they must lift the guard.
        if (controllerInfo.packageName != packageName) taskCleared = false
        return mediaSession
    }

    override fun onUpdateNotification(
        session: MediaSession,
        startInForegroundRequired: Boolean,
    ) {
        if (taskCleared) return
        try {
            super.onUpdateNotification(session, startInForegroundRequired)
        } catch (e: ForegroundServiceStartNotAllowedException) {
            handleForegroundServiceStartNotAllowed(e)
        } catch (e: IllegalStateException) {
            if (isForegroundServiceStartNotAllowedException(e)) {
                handleForegroundServiceStartNotAllowed(e)
            } else {
                throw e
            }
        }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action == "fr.makoff.music.action.ALARM_TRIGGER") {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (taskCleared) {
            // A media button press (headset, car) is the user resuming; anything else is a stale restart.
            if (intent?.action != Intent.ACTION_MEDIA_BUTTON) {
                stopSelf()
                return START_NOT_STICKY
            }
            taskCleared = false
        }
        // On Android O+, every startForegroundService() call requires
        // Service.startForeground() to be called within a short timeout.
        // Some OEMs (e.g. MIUI) strictly enforce this even when the
        // service is already in the foreground, so promote here unless Media3 is handling a
        // notification dismissal. Re-promoting that intent immediately restores the dismissed
        // media control.
        val isNotificationDismissal =
            intent?.getBooleanExtra(MediaNotification.NOTIFICATION_DISMISSED_EVENT_KEY, false) == true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isNotificationDismissal) {
            if (!ensureForegroundWithLatestNotificationOrStop()) {
                return START_NOT_STICKY
            }
        }

        when (intent?.action) {
MusicWidgetReceiver.ACTION_PLAY_PAUSE -> {
                if (player.isPlaying) player.pause() else player.play()
                updateWidgetUI(player.isPlaying)
            }

            MusicWidgetReceiver.ACTION_LIKE -> {
                toggleLike()
            }

            MusicWidgetReceiver.ACTION_NEXT -> {
                if (player.hasNextMediaItem()) player.seekToNextMediaItem()
                else requestNextSongOnDemand()
                updateWidgetUI(player.isPlaying)
            }

            MusicWidgetReceiver.ACTION_PREVIOUS -> {
                player.seekToPrevious()
                updateWidgetUI(player.isPlaying)
            }

            MusicWidgetReceiver.ACTION_UPDATE_WIDGET,
            PlaylistWidgetReceiver.ACTION_UPDATE_WIDGET -> {
                updateWidgetUI(player.isPlaying)
            }

            PlaylistWidgetReceiver.ACTION_PLAY_TARGET -> {
                handlePlaylistWidgetPlay(intent)
            }
        }

        return super.onStartCommand(intent, flags, startId)
    }


    private fun handlePlaylistWidgetPlay(intent: Intent) {
        scope.launch {
            try {
                val queue = withContext(Dispatchers.IO) {
                    buildPlaylistWidgetQueue(intent)
                }
                if (queue == null) {
                    openPlaylistWidgetTarget(intent)
                    return@launch
                }
                playQueue(queue, playWhenReady = true)
                updateWidgetUI(true)
            } catch (t: Throwable) {
                Timber.tag(TAG).e(t, "Failed to start playlist widget target")
                openPlaylistWidgetTarget(intent)
            }
        }
    }

    private fun openPlaylistWidgetTarget(source: Intent) {
        val activityIntent = Intent(this, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_WIDGET_TARGET
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(
                MainActivity.EXTRA_WIDGET_TARGET_TYPE,
                source.getStringExtra(PlaylistWidgetReceiver.EXTRA_TARGET_TYPE),
            )
            putExtra(
                MainActivity.EXTRA_WIDGET_TARGET_ID,
                source.getStringExtra(PlaylistWidgetReceiver.EXTRA_TARGET_ID),
            )
        }
        try {
            startActivity(activityIntent)
        } catch (t: Throwable) {
            Timber.tag(TAG).e(t, "Failed to open playlist widget target")
        }
    }

    private suspend fun buildPlaylistWidgetQueue(intent: Intent): Queue? {
        val targetType = intent.getStringExtra(PlaylistWidgetReceiver.EXTRA_TARGET_TYPE) ?: return null
        val targetId = intent.getStringExtra(PlaylistWidgetReceiver.EXTRA_TARGET_ID).orEmpty()
        val targetTitle = intent.getStringExtra(PlaylistWidgetReceiver.EXTRA_TARGET_TITLE)

        return when (targetType) {
            PlaylistWidgetReceiver.TARGET_TYPE_LOCAL -> {
                if (targetId.isBlank()) return null
                val songs = database.playlistSongs(targetId).first()
                if (songs.isEmpty()) return null
                val playlistName = database.playlist(targetId).first()?.playlist?.name ?: targetTitle
                ListQueue(
                    title = playlistName,
                    items = songs.map { it.song.toMediaItem() },
                )
            }

            PlaylistWidgetReceiver.TARGET_TYPE_ONLINE -> {
                if (targetId.isBlank()) return null
                val cachedPlaylist = database.playlistByBrowseId(targetId).first()
                val cachedSongs = cachedPlaylist?.let { database.playlistSongs(it.playlist.id).first() }.orEmpty()
                if (cachedSongs.isNotEmpty()) {
                    ListQueue(
                        title = cachedPlaylist?.playlist?.name ?: targetTitle,
                        items = cachedSongs.map { it.song.toMediaItem() },
                    )
                } else {
                    YouTubePlaylistQueue(
                        playlistId = targetId,
                        playlistTitle = targetTitle,
                    )
                }
            }

            PlaylistWidgetReceiver.TARGET_TYPE_LIKED -> {
                val songs = database.likedSongsByCreateDateAsc().first()
                if (songs.isEmpty()) return null
                ListQueue(
                    title = getString(R.string.liked_songs),
                    items = songs.map { it.toMediaItem() },
                )
            }

            PlaylistWidgetReceiver.TARGET_TYPE_DOWNLOADED -> {
                val songs = database.downloadedSongsByCreateDateAsc().first()
                if (songs.isEmpty()) return null
                ListQueue(
                    title = getString(R.string.downloaded_songs),
                    items = songs.map { it.toMediaItem() },
                )
            }

            PlaylistWidgetReceiver.TARGET_TYPE_TOP -> {
                val limit = targetId.toIntOrNull() ?: 50
                val songs = database.mostPlayedSongs(LocalDateTime.of(1970, 1, 1, 0, 0), limit = limit).first()
                if (songs.isEmpty()) return null
                ListQueue(
                    title = getString(R.string.my_top),
                    items = songs.map { it.toMediaItem() },
                )
            }

            else -> null
        }
    }

    private fun handleForegroundServiceStartNotAllowed(error: Throwable?) {
        if (error != null) {
            Timber.tag(TAG).w(error, "Foreground service start denied during notification update")
        } else {
            Timber.tag(TAG).w("Foreground service start denied by MediaSessionService listener")
        }

        if (tryEnsureForegroundWithLatestNotification()) {
            return
        }

        if (!::player.isInitialized) {
            stopSelf()
            return
        }

        if (player.isPlaying) {
            Timber.tag(TAG).w("Keeping playback alive after denied foreground restart request")
            return
        }

        runCatching {
            pauseAllPlayersAndStopSelf()
        }.onFailure {
            Timber.tag(TAG).w(it, "Failed to stop service after foreground start denial")
            stopSelf()
        }
    }

    private fun isForegroundServiceStartNotAllowedException(error: IllegalStateException): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            error.javaClass.name == ForegroundServiceStartNotAllowedException::class.java.name

    /**
     * Updates all app widgets with current playback state
     */
    private var widgetUpdateInFlight = false
    private var pendingWidgetUpdate: Pair<Boolean, Boolean?>? = null

    private fun updateWidgetUI(
        isPlaying: Boolean,
        isLiked: Boolean? = currentSong.value?.song?.let { if (it.isEpisode) it.inLibrary != null else it.liked }
    ) {
        pendingWidgetUpdate = isPlaying to isLiked
        if (widgetUpdateInFlight) return
        widgetUpdateInFlight = true

        scope.launch {
            try {
                while (true) {
                    val (playing, isLikedRequested) = pendingWidgetUpdate ?: break
                    pendingWidgetUpdate = null

                    val songData = currentSong.value
                    val song = songData?.song
                    val songTitle = song?.title ?: getString(R.string.no_song_playing)
                    val artistName = songData?.artists?.joinToArtistString(getArtistSeparator(this@MusicService)) { it.name } ?: getString(R.string.tap_to_open)
                    val resolvedIsLiked = isLikedRequested == true

                    widgetManager.updateWidgets(
                        title = songTitle,
                        artist = artistName,
                        artworkUri = song?.thumbnailUrl,
                        isPlaying = playing,
                        isLiked = resolvedIsLiked,
                        duration = if (player.duration != C.TIME_UNSET) player.duration else 0,
                        currentPosition = player.currentPosition,
                    )
                }
            } catch (e: Exception) {
            } finally {
                widgetUpdateInFlight = false
            }
        }
    }

    private var widgetUpdateJob: Job? = null

    private fun startWidgetUpdates() {
        widgetUpdateJob?.cancel()
        if (isScreenOff) {
            widgetUpdateJob = null
            return
        }
        widgetUpdateJob =
            scope.launch {
                while (isActive) {
                    delay(1.seconds)
                    if (player.isPlaying) {
                        widgetManager.updateProgress(
                            duration = if (player.duration != C.TIME_UNSET) player.duration else 0,
                            currentPosition = player.currentPosition,
                        )
                    }
                }
            }
    }

    private fun stopWidgetUpdates() {
        widgetUpdateJob?.cancel()
        widgetUpdateJob = null
    }

    /**
     * Get the stream URL for a given media ID.
     * This is used for Google Cast to send the audio URL to Chromecast.
     */
    suspend fun getStreamUrl(mediaId: String): String? =
        withContext(Dispatchers.IO) {
            try {
                val song = database.songEntity(mediaId)
                val playbackData =
                    InnerTubeXPlayer
                        .playerResponseForPlayback(
                            videoId = mediaId,
                            audioQuality = audioQuality,
                            connectivityManager = connectivityManager,
                            contentHints = ContentHints(
                                isExplicit = song?.explicit,
                                isUploaded = song?.isUploaded,
                            ),
                        ).getOrNull()
                playbackData?.streamUrl
            } catch (e: Exception) {
                timber.log.Timber.e(e, "Failed to get stream URL for Cast")
                null
            }
        }

    /**
     * Initialize Google Cast support
     */
    private fun initializeCast() {
        try {
            // Keep the same handler/flows when Cast starts disabled and is enabled later.
            castConnectionHandler = CastConnectionHandler(this, scope, this)
            if (dataStore.get(fr.makoff.music.constants.EnableGoogleCastKey, true)) {
                castConnectionHandler?.initialize()
            }
        } catch (e: Exception) {
            timber.log.Timber.e(e, "Failed to initialize Google Cast")
        }
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            initialBufferRecoveryJob?.cancel()
            initialBufferRecoveryJob = null
            updateInitialBufferRecovery(player.playbackState)
            scheduleCrossfade()
        }
    }

    private fun scheduleCrossfade() {
        crossfadeMessage?.cancel()
        crossfadeMessage = null

        val mediaCrossfadeDuration = crossfadeDuration.toLong()

        if (!crossfadeEnabled || crossfadeDuration <= 0f || player.duration == C.TIME_UNSET || player.duration <= mediaCrossfadeDuration) return
        if (crossfadeGapless && isNextItemGapless()) return
        if (!player.hasNextMediaItem() && player.repeatMode != REPEAT_MODE_ONE) return

        val triggerTime = player.duration - mediaCrossfadeDuration
        val mediaTimeRemaining = triggerTime - player.currentPosition
        if (mediaTimeRemaining <= 0) return

        val targetMediaId = player.currentMediaItem?.mediaId

        crossfadeMessage = player.createMessage { _, _ ->
            if (player.isPlaying && player.currentMediaItem?.mediaId == targetMediaId) {
                startCrossfade()
            }
        }.apply {
            setLooper(Looper.getMainLooper())
            setPosition(triggerTime)
            send()
        }
    }

    private fun isNextItemGapless(): Boolean {
        val current = player.currentMediaItem?.mediaMetadata ?: return false
        val nextIndex = player.nextMediaItemIndex
        if (nextIndex == C.INDEX_UNSET) return false
        val next = player.getMediaItemAt(nextIndex).mediaMetadata
        return current.albumTitle != null && current.albumTitle == next.albumTitle
    }

    private fun startCrossfade() {
        if (isCrossfading) return

        val repeatMode = player.repeatMode
        val shuffleModeEnabled = player.shuffleModeEnabled

        // For repeat-one, crossfade back into the same track
        val targetIndex =
            if (repeatMode == REPEAT_MODE_ONE) {
                player.currentMediaItemIndex
            } else {
                player.nextMediaItemIndex
            }
        if (targetIndex == C.INDEX_UNSET) return

        secondaryPlayer = createExoPlayer()
        val secPlayer = secondaryPlayer!!
        secPlayer.addListener(secondaryPlayerListener)

        val itemCount = player.mediaItemCount
        val items = mutableListOf<MediaItem>()
        for (i in 0 until itemCount) {
            items.add(player.getMediaItemAt(i))
        }

        secPlayer.setMediaItems(items)
        secPlayer.seekTo(targetIndex, 0)
        secPlayer.volume = 0f

        secPlayer.setPlaybackParameters(player.playbackParameters)

        secPlayer.repeatMode = repeatMode
        secPlayer.shuffleModeEnabled = shuffleModeEnabled
        secPlayer.setShuffleOrder(player.shuffleOrder)
        secPlayer.playbackParameters = player.playbackParameters

        try {
            secPlayer.prepare()
            secPlayer.playWhenReady = true
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Failed to prepare secondary player for crossfade")
            secPlayer.removeListener(secondaryPlayerListener)
            releaseExoPlayer(secPlayer)
            secondaryPlayer = null
            return
        }

        performCrossfadeSwap()
    }

    private fun performCrossfadeSwap() {
        isCrossfading = true
        val nextPlayer = secondaryPlayer ?: return
        val currentPlayer = player

        fadingPlayer = currentPlayer
        player = nextPlayer
        _playerFlow.value = player
        secondaryPlayer = null

        // Do not persist the retired player's temporary repeat-off state.
        fadingPlayer?.removeListener(this)
        fadingPlayer?.repeatMode = Player.REPEAT_MODE_OFF
        fadingPlayer?.let {
            val currentIndex = it.currentMediaItemIndex
            if (currentIndex < it.mediaItemCount - 1) {
                it.removeMediaItems(currentIndex + 1, it.mediaItemCount)
            }
        }

        player.addListener(
            object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isCrossfading && fadingPlayer != null) {
                        if (isPlaying) {
                            fadingPlayer?.play()
                        } else {
                            fadingPlayer?.pause()
                        }
                    } else {
                        player.removeListener(this)
                    }
                }
            },
        )

        nextPlayer.removeListener(secondaryPlayerListener)
        nextPlayer.addListener(this)


        try {
            mediaSession?.let { (it as MediaSession).player = player }
        } catch (e: Exception) {
            timber.log.Timber.e(e, "Failed to swap player in MediaSession")
        }

        // secondaryPlayer was playing this item silently in the background without
        // `this` attached as a listener, so its real transition into this item never
        // reached onMediaItemTransition. Re-fire it manually now that the swap is done
        // so metadata recovery, cache marking, scrobbling, and normalization all run.
        onMediaItemTransition(player.currentMediaItem, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)

        val previousAudioSessionId = fadingPlayer?.audioSessionId ?: C.AUDIO_SESSION_ID_UNSET

        openAudioEffectSession()

        crossfadeJob =
            scope.launch {
                val speed = fadingPlayer?.playbackParameters?.speed?.coerceAtLeast(0.01f) ?: 1f
                val duration = (crossfadeDuration / speed).toLong()
                val steps = 20
                val stepTime = duration / steps
                val startVolume =
                    try {
                        fadingPlayer?.volume ?: 1f
                    } catch (e: Exception) {
                        1f
                    }

                for (i in 0..steps) {
                    if (!isActive) break
                    while (!player.isPlaying && isActive) {
                        delay(100)
                    }

                    val progress = i / steps.toFloat()
                    val fadeIn = 1.0f - (1.0f - progress) * (1.0f - progress)
                    val fadeOut = (1.0f - progress) * (1.0f - progress)

                    try {
                        player.volume = startVolume * fadeIn
                        fadingPlayer?.volume = startVolume * fadeOut
                    } catch (e: Exception) {
                        break
                    }

                    delay(stepTime)
                }

                try {
                    fadingPlayer?.volume = 0f
                    player.volume = startVolume
                } catch (e: Exception) {
                }

                cleanupCrossfade(fadingPlayerSessionId = previousAudioSessionId)
            }
    }

    private fun cleanupCrossfade(fadingPlayerSessionId: Int = C.AUDIO_SESSION_ID_UNSET) {
        fadingPlayer?.let { previousPlayer ->
            previousPlayer.stop()
            previousPlayer.clearMediaItems()
            releaseExoPlayer(previousPlayer)
        }
        fadingPlayer = null
        crossfadeJob = null
        isCrossfading = false
        applyEffectiveVolume()

        applyCachedAudioNormalizationNow()

        if (fadingPlayerSessionId != C.AUDIO_SESSION_ID_UNSET && fadingPlayerSessionId > 0) {
            closeAudioEffectSession(sessionIdOverride = fadingPlayerSessionId, clearNormalizationCache = true)
        }
    }

    private fun releaseExoPlayer(player: ExoPlayer) {
        playerNormalizationProcessors.remove(player)
        playerSilenceProcessors.remove(player)
        playerEqualizerProcessors.remove(player)?.let(equalizerService::removeAudioProcessor)
        player.release()
    }

    companion object {

        const val ROOT = "root"
        const val SONG = "song"
        const val ARTIST = "artist"
        const val ALBUM = "album"
        const val PLAYLIST = "playlist"
        const val YOUTUBE_PLAYLIST = "youtube_playlist"
        const val SEARCH = "search"
        const val SHUFFLE_ACTION = "__shuffle__"

        const val CHANNEL_ID = "music_channel_01"
        const val NOTIFICATION_ID = 888
        const val ERROR_CODE_NO_STREAM = 1000001
        const val CHUNK_LENGTH = 512 * 1024L
        const val PERSISTENT_QUEUE_FILE = "persistent_queue.data"
        const val PERSISTENT_AUTOMIX_FILE = "persistent_automix.data"
        const val PERSISTENT_PLAYER_STATE_FILE = "persistent_player_state.data"
        const val MAX_CONSECUTIVE_ERR = 5
        const val MAX_RETRY_COUNT = 10

        private const val TAG = "MusicService"

        @Volatile
        var isRunning = false
            private set

        @Volatile
        var shutdownDeferred = kotlinx.coroutines.CompletableDeferred<Unit>().apply { complete(Unit) }
    }
}

internal fun normalizationGainMb(
    loudnessDb: Double?,
    perceptualLoudnessDb: Double?,
    targetLufs: Float,
): Int? {
    val measuredLufs = perceptualLoudnessDb ?: loudnessDb?.let { it + LoudnessLevel.AGGRESSIVE.targetLufs }
    return measuredLufs
        ?.let { (-(it - targetLufs) * 100.0).toInt() }
        ?.coerceIn(-1500, 600)
}
