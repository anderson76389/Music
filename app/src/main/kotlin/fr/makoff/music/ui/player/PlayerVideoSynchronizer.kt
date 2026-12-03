package fr.makoff.music.ui.player

import androidx.media3.common.Player

/** Owns the muted video clock independently of portrait/landscape surfaces. */
internal class PlayerVideoSynchronizer(
    private val audio: Player,
    private val video: Player,
    private val audioId: String,
    private val nowMs: () -> Long,
) : Player.Listener {
    private var active = false
    private var lastSeekMs: Long? = null

    fun attach() {
        audio.addListener(this)
        video.volume = 0f
        video.playWhenReady = false
    }

    fun setActive(value: Boolean) {
        if (active == value) return
        active = value
        synchronize(alignPosition = value)
    }

    fun tick() = synchronize(alignPosition = false)

    override fun onEvents(player: Player, events: Player.Events) {
        synchronize(alignPosition = false)
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        // Covers explicit seeks and repeat-one returning to the same media ID.
        if (active && audio.currentMediaItem?.mediaId == audioId &&
            PlayerVideoModePolicy.shouldSeekOnVideoSelection(
                newPosition.positionMs, video.currentPosition, toleranceMs = 80L,
            )
        ) {
            seek(newPosition.positionMs)
        }
    }

    private fun synchronize(alignPosition: Boolean) {
        if (!active || audio.currentMediaItem?.mediaId != audioId) {
            video.playWhenReady = false
            return
        }
        val audioPosition = audio.currentPosition
        val videoPosition = video.currentPosition
        val ready = video.playbackState == Player.STATE_READY
        val now = nowMs()
        val shouldSeek = if (alignPosition) {
            PlayerVideoModePolicy.shouldSeekOnVideoSelection(audioPosition, videoPosition)
        } else {
            PlayerVideoModePolicy.shouldCorrectVideoDrift(
                audioPositionMs = audioPosition,
                videoPositionMs = videoPosition,
                videoReady = ready,
                timeSinceLastSeekMs = lastSeekMs?.let { now - it } ?: 5_000L,
            )
        }
        if (shouldSeek) seek(audioPosition)
        val drift = audioPosition - videoPosition
        val base = audio.playbackParameters
        // Ease the muted decoder back onto the audio clock between hard seeks.
        val target = if (!shouldSeek && ready && audio.isPlaying &&
            audioPosition >= 0L && videoPosition >= 0L && kotlin.math.abs(drift) > 40L
        ) {
            val adjustment = (drift / 2_000f).coerceIn(-0.08f, 0.08f)
            base.withSpeed(base.speed * (1f + adjustment))
        } else base
        if (video.playbackParameters != target) video.playbackParameters = target
        // playWhenReady alone stays true during audio buffering or focus loss.
        // Following isPlaying prevents the picture running ahead of the sound.
        if (video.playWhenReady != audio.isPlaying) video.playWhenReady = audio.isPlaying
    }

    private fun seek(positionMs: Long) {
        video.seekTo(positionMs.coerceAtLeast(0L))
        lastSeekMs = nowMs()
    }

    fun detach() {
        audio.removeListener(this)
        active = false
        video.playWhenReady = false
    }
}
