package fr.makoff.music.ui.player

import androidx.media3.common.VideoSize

/** Media3 reports the decoded, rotation-corrected video size. Pixel aspect
 * ratio matters for anamorphic streams; don't assume all clips are 16:9. */
internal fun videoDisplayAspectRatio(size: VideoSize): Float =
    videoDisplayAspectRatio(size.width, size.height, size.pixelWidthHeightRatio)

internal fun videoDisplayAspectRatio(width: Int, height: Int, pixelAspectRatio: Float): Float {
    if (width <= 0 || height <= 0) return 16f / 9f
    val pixelRatio = pixelAspectRatio.takeIf { it.isFinite() && it > 0f } ?: 1f
    val ratio = width.toFloat() / height * pixelRatio
    return ratio.takeIf { it.isFinite() && it > 0f } ?: 16f / 9f
}
