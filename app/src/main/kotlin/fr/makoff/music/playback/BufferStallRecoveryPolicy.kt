package fr.makoff.music.playback

/** Bounded recovery attempts at one stalled position, reset only after real progress or a new track. */
internal class BufferStallRecoveryPolicy {
    private var mediaId: String? = null
    private var lastAttemptPosition = 0L
    private var attempts = 0

    fun reset() {
        mediaId = null
        lastAttemptPosition = 0L
        attempts = 0
    }

    fun canAttempt(id: String, positionMs: Long): Boolean {
        if (mediaId != id || positionMs >= lastAttemptPosition + 15_000L) {
            mediaId = id
            attempts = 0
            lastAttemptPosition = positionMs
        }
        return attempts < 2
    }

    fun recordAttempt(id: String, positionMs: Long): Boolean {
        if (!canAttempt(id, positionMs)) return false
        lastAttemptPosition = positionMs
        attempts++
        return true
    }
}
