package fr.makoff.music.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoDisplayAspectRatioTest {
    @Test fun respectsSourceDimensionsAndPixelAspect() {
        assertEquals(16f / 9f, videoDisplayAspectRatio(1920, 1080, 1f), 0.0001f)
        assertEquals(4f / 3f, videoDisplayAspectRatio(640, 480, 1f), 0.0001f)
        assertEquals(9f / 16f, videoDisplayAspectRatio(1080, 1920, 1f), 0.0001f)
        assertEquals(2.4f, videoDisplayAspectRatio(1920, 800, 1f), 0.0001f)
        assertEquals(16f / 9f, videoDisplayAspectRatio(720, 576, 64f / 45f), 0.0001f)
    }

    @Test fun invalidDimensionsUseSafeFallbackWhileUnknownPixelsAreSquare() {
        assertEquals(16f / 9f, videoDisplayAspectRatio(0, 0, 1f), 0.0001f)
        assertEquals(4f / 3f, videoDisplayAspectRatio(640, 480, Float.NaN), 0.0001f)
        assertEquals(4f / 3f, videoDisplayAspectRatio(640, 480, 0f), 0.0001f)
    }
}
