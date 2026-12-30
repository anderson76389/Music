package fr.makoff.music.ui.player

import androidx.media3.common.Player
import fr.makoff.music.innertube.VideoCounterpart
import kotlin.math.abs
import kotlin.math.roundToInt

/** Owns the muted video clock independently of portrait/landscape surfaces. */
internal class PlayerVideoSynchronizer(
    private val audio: Player,
    private val video: Player,
    private val audioId: String,
    private var segments: List<VideoCounterpart.Segment> = emptyList(),
    private val nowMs: () -> Long,
) : Player.Listener {
    private var active = false
    private var lastSeekMs: Long? = null
    private var seeking = false
    private var holding = false
    private var corrections = 0

    /** How long this clip takes to show a new position: the next seek aims that far ahead. */
    private var seekLatencyMs: Long? = null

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

    /** The place of the song in the clip was found while the clip was already playing. */
    fun setSegments(value: List<VideoCounterpart.Segment>) {
        if (segments == value) return
        segments = value
        synchronize(alignPosition = true)
    }

    /** Returns the delay before the next check, short while the picture is being lined up. */
    fun tick(): Long {
        synchronize(alignPosition = false)
        return if (active && audio.isPlaying && (seeking || holding)) 40L else 250L
    }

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
                clipPosition(newPosition.positionMs), video.currentPosition, toleranceMs = 80L,
            )
        ) {
            corrections = 0
            seek(clipPosition(newPosition.positionMs))
        }
    }

    private fun clipPosition(songMs: Long) = VideoCounterpart.clipPositionMs(segments, songMs)

    private fun synchronize(alignPosition: Boolean) {
        if (!active || audio.currentMediaItem?.mediaId != audioId) {
            video.playWhenReady = false
            seeking = false
            holding = false
            return
        }
        val target = clipPosition(audio.currentPosition)
        val videoPosition = video.currentPosition
        val ready = video.playbackState == Player.STATE_READY
        val playing = audio.isPlaying
        val sinceLastSeek = lastSeekMs?.let { nowMs() - it }
        if (seeking && ready && !alignPosition) {
            seeking = false
            seekLatencyMs = sinceLastSeek?.coerceIn(0L, MAX_SEEK_LEAD_MS)
        }
        // The clip can be shorter than the song.
        if (video.playbackState == Player.STATE_ENDED) seeking = false
        val drift = target - videoPosition
        if (ready && abs(drift) < 150L) corrections = 0
        val shouldSeek = if (alignPosition) {
            PlayerVideoModePolicy.shouldSeekOnVideoSelection(target, videoPosition)
        } else {
            PlayerVideoModePolicy.shouldCorrectVideoDrift(
                audioPositionMs = target,
                videoPositionMs = videoPosition,
                videoReady = ready,
                timeSinceLastSeekMs = sinceLastSeek ?: Long.MAX_VALUE,
                corrections = corrections,
            )
        }
        if (shouldSeek) {
            corrections = if (alignPosition) 0 else corrections + 1
            holding = false
            seek(target)
        } else {
            // The picture is early: it waits for the song instead of being decoded again.
            holding = ready && playing && drift < (if (holding) -40L else -200L)
        }
        val base = audio.playbackParameters
        // Ease the muted decoder back onto the audio clock between hard seeks, by
        // steps: a new speed at every check would make the picture stutter.
        val adjustment = if (!shouldSeek && ready && playing && abs(drift) > 40L) {
            ((drift / 2_000f).coerceIn(-0.14f, 0.14f) * 50f).roundToInt() / 50f
        } else 0f
        val targetSpeed = if (adjustment != 0f) base.withSpeed(base.speed * (1f + adjustment)) else base
        if (video.playbackParameters != targetSpeed) video.playbackParameters = targetSpeed
        // playWhenReady alone stays true during audio buffering or focus loss.
        // Following isPlaying prevents the picture running ahead of the sound.
        val shouldPlay = playing && !holding
        if (video.playWhenReady != shouldPlay) video.playWhenReady = shouldPlay
    }

    private fun seek(clipMs: Long) {
        // The song goes on while the clip loads: aim at where the song will then be.
        val buffered = clipMs in video.currentPosition..video.bufferedPosition
        val latency = seekLatencyMs ?: if (buffered) 0L else DEFAULT_SEEK_LEAD_MS
        val lead = if (audio.isPlaying) (latency * audio.playbackParameters.speed).toLong() else 0L
        video.seekTo((clipMs + lead).coerceAtLeast(0L))
        lastSeekMs = nowMs()
        seeking = true
    }

    fun detach() {
        audio.removeListener(this)
        active = false
        video.playWhenReady = false
    }

    private companion object {
        const val DEFAULT_SEEK_LEAD_MS = 500L
        const val MAX_SEEK_LEAD_MS = 5_000L
    }
}
