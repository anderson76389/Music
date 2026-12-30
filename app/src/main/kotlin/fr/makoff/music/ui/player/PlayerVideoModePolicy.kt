package fr.makoff.music.ui.player

import fr.makoff.music.innertube.models.WatchEndpoint.WatchEndpointMusicSupportedConfigs.WatchEndpointMusicConfig.Companion.MUSIC_VIDEO_TYPE_ATV

/**
 * The mode header and classic "Now Playing" header are mutually exclusive.
 * A mode selector must never be shown for local tracks or unavailable clips.
 */
internal object PlayerVideoModePolicy {
    enum class HeaderMode { SELECTOR, CLASSIC, LOADING }

    /** Exactly one header is rendered; never combine En cours de lecture
     * with Son/Vidéo. Don't flash the old header during video discovery.
     */
    fun headerMode(selectorVisible: Boolean, waitingForClip: Boolean, modeEnabled: Boolean = false): HeaderMode = when {
        selectorVisible -> HeaderMode.SELECTOR
        // When enabled, the classic header must NEVER appear even if the
        // current item is audio-only or video lookup fails. This invariant is
        // also covered by Android 11's real player UI instrumentation.
        modeEnabled -> HeaderMode.LOADING
        else -> HeaderMode.CLASSIC
    }

    /** The cover's independent legacy header must not leak through while
     * the full-screen sheet is opening or closing with Son/Vidéo enabled.
     */
    fun suppressLegacyThumbnailHeader(modeEnabled: Boolean, expanded: Boolean): Boolean =
        modeEnabled || expanded

    fun showSelector(
        enabled: Boolean,
        expanded: Boolean,
        hasPlayableClip: Boolean,
    ): Boolean = enabled && expanded
    // Always reserve the same centered Son/Vidéo row for every track while
    // enabled. The video action itself is available only after a playable
    // clip resolves, and stays disabled for tracks without video.

    /** The persistent user choice survives songs without clips or temporary
     * Cast, but actual video is displayed only for a verified clip.
     */
    fun lockedVideoForTrack(
        modeEnabled: Boolean, preferVideo: Boolean, playableClip: Boolean, casting: Boolean,
    ): Boolean = modeEnabled && preferVideo && playableClip && !casting

    /** Do not request video for a local/uploaded track, Cast, or malformed ID. */
    fun canProbeVideo(videoId: String?, enabled: Boolean, localOrUploaded: Boolean, casting: Boolean): Boolean =
        enabled && !localOrUploaded && !casting &&
            videoId != null && videoId.length == 11 &&
            videoId.all { it.isLetterOrDigit() || it == '_' || it == '-' }

    /**
     * Only a confirmed usable stream may enable the Son/Vidéo tabs.
     * An official counterpart alone is not proof the clip can be played.
     */
    fun clipSelectable(
        youtubeTrack: Boolean,
        clipId: String?,
        unavailableClipId: String?,
        hasResolvedStream: Boolean,
    ): Boolean = youtubeTrack && clipId != null && clipId != unavailableClipId && hasResolvedStream

    /** The video stream of an audio-only YouTube Music track is a still picture of its cover. */
    fun mayBeItsOwnClip(musicVideoType: String?): Boolean = musicVideoType != MUSIC_VIDEO_TYPE_ATV

    /** Do not keep retrying a failed clip. For a valid YouTube song with an
     * unavailable paired video, the original item may itself have a video stream.
     */
    fun bestClipId(
        originalId: String?,
        preferredId: String?,
        youtubeTrack: Boolean,
        localOrUploaded: Boolean,
        counterpartLookupDone: Boolean,
        failedIds: Set<String>,
    ): String? = when {
        !youtubeTrack || localOrUploaded -> null
        preferredId != null && preferredId !in failedIds -> preferredId
        counterpartLookupDone && originalId != null && originalId !in failedIds -> originalId
        else -> null
    }

    /** Avoid decoder-flushing seeks for tiny drift when changing Son/Vidéo.
     * Never seek to invalid negative positions (unprepared/unknown clock).
     */
    fun shouldSeekOnVideoSelection(audioPositionMs: Long, videoPositionMs: Long, toleranceMs: Long = 80L): Boolean =
        audioPositionMs >= 0L && videoPositionMs >= 0L && toleranceMs >= 0L &&
            kotlin.math.abs(audioPositionMs - videoPositionMs) > toleranceMs

    /** A visible drift is corrected as soon as the decoder is ready. When a
     * correction was not enough, the next ones wait longer and longer, so
     * that a slow network never freezes the picture at every check.
     */
    fun shouldCorrectVideoDrift(
        audioPositionMs: Long, videoPositionMs: Long,
        videoReady: Boolean, timeSinceLastSeekMs: Long, corrections: Int = 0,
    ): Boolean = videoReady && timeSinceLastSeekMs >= (500L shl corrections.coerceIn(0, 4)) &&
        // Slightly early, the picture simply waits for the song.
        (audioPositionMs - videoPositionMs > 400L || videoPositionMs - audioPositionMs > 5_000L) &&
        shouldSeekOnVideoSelection(audioPositionMs, videoPositionMs, toleranceMs = 400L)

    /** Exclusive rendering: Son always owns the cover; Vidéo keeps it above
     * the native TextureView only until the clip's picture is drawn.
     */
    fun showSongArtwork(videoSelected: Boolean, clipDrawn: Boolean = true): Boolean = !videoSelected || !clipDrawn

    /** Collapse and temporary layout detach do not invalidate a user's
     * selected video. Only disabling, Cast, or proven clip failure does.
     */
    fun shouldResetVideoSelection(
        modeEnabled: Boolean, casting: Boolean,
        lookupFinished: Boolean, hasPlayableClip: Boolean,
    ): Boolean = !modeEnabled || casting || (lookupFinished && !hasPlayableClip)

    /** Landscape video replaces the entire music player canvas, never a
     * two-pane artwork slot. The audio and normal landscape player are unchanged.
     */
    fun fullscreenLandscapeVideo(videoActive: Boolean, isLandscape: Boolean): Boolean =
        videoActive && isLandscape

    /** Wake and permit sensor rotation only while the selected video is on
     * screen. Audio-only playback and Cast must not acquire these flags.
     */
    fun videoModeActive(
        videoSelected: Boolean,
        modeEnabled: Boolean,
        expanded: Boolean,
        casting: Boolean,
    ): Boolean = videoSelected && modeEnabled && expanded && !casting

    /** Prefer YouTube Music's actual paired clip; otherwise probe the same
     * item's video stream, but never an arbitrary unrelated video.
     */
    fun candidateVideoId(
        originalId: String?,
        isYouTubeTrack: Boolean,
        isLocalOrUploaded: Boolean,
        isVideoSong: Boolean,
        pairedId: String?,
        counterpartLookupDone: Boolean,
    ): String? = when {
        !isYouTubeTrack || isLocalOrUploaded -> null
        isVideoSong -> originalId
        pairedId != null -> pairedId
        counterpartLookupDone -> originalId
        else -> null
    }
}
