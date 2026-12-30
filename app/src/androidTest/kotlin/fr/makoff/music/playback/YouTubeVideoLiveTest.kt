package fr.makoff.music.playback

import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import android.view.Surface
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fr.makoff.music.innertube.VideoCounterpart
import fr.makoff.music.innertube.YouTube
import fr.makoff.music.innertubex.extraction.StreamResolveException
import fr.makoff.music.ui.player.PlayerVideoSynchronizer
import fr.makoff.music.ui.player.highestAvailableVideoTracks
import fr.makoff.music.utils.InnerTubeXPlayer
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Online diagnostic: actually resolves a YouTube Music song/clip pair and the
 * signed video URL through the same independent engine used by the player.
 * YouTube availability varies by region/account and CI networking, therefore
 * the script records failures instead of treating an external outage as an APK
 * regression. The parser and player code are covered by deterministic tests.
 */
@RunWith(AndroidJUnit4::class)
class YouTubeVideoLiveTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val report = StringBuilder()

    /** Shown in the test output as well as in logcat. Never pass a signed URL. */
    private fun report(line: String) {
        println(line)
        report.append(line).append('\n')
    }

    private fun <T> main(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }

    private suspend fun <T> attempt(name: String, block: suspend () -> T?): T? =
        try {
            withTimeoutOrNull(40_000L) { block() }.also { if (it == null) report("$name: nothing returned") }
        } catch (error: Exception) {
            val reason = (error as? StreamResolveException)?.reason
            report("$name: ${error.javaClass.simpleName} ${reason ?: ""}")
            null
        }

    @Test(timeout = 140_000L)
    fun realMusicVideosFollowTheirSong() = runBlocking(Dispatchers.IO) {
        val context = instrumentation.targetContext
        InnerTubeXPlayer.initialize(context)
        try {
            for (song in SONGS) {
                val pair = attempt("VIDEO_PAIR ${song.title}") {
                    YouTube.videoCounterpart(song.id, song.title, listOf(song.artist)).getOrThrow()
                }
                report("VIDEO_PAIR ${song.title}: clip=${pair?.videoId} segments=${pair?.segments?.size}")
                val clip = attempt("VIDEO_STREAM ${song.title}") {
                    InnerTubeXPlayer.resolveVideoStream(pair?.videoId ?: song.clipId, 720)
                } ?: continue
                report("VIDEO_STREAM_PROBE_OK: ${song.title} mime=${clip.mimeType.substringBefore(';')}")
                playWithSong(song, clip, pair?.segments.orEmpty())
                break
            }
        } finally {
            instrumentation.addResults(Bundle().apply { putString("video_live_report", report.toString()) })
        }
    }

    /** The song is replaced by a local one: only the clip needs the network here. */
    private suspend fun playWithSong(
        song: Song,
        clip: InnerTubeXPlayer.VideoStream,
        segments: List<VideoCounterpart.Segment>,
    ) {
        val context = instrumentation.targetContext
        val file = File(context.cacheDir, "live-clock.m4a")
        file.writeBytes(Base64.decode(
            instrumentation.context.assets.open("audio/player-aac.m4a.base64").use { it.readBytes() }, Base64.DEFAULT,
        ))
        val texture = SurfaceTexture(false).apply { setDefaultBufferSize(1280, 720) }
        val surface = Surface(texture)
        val audio = main {
            ExoPlayer.Builder(context).build().apply {
                setMediaItem(MediaItem.Builder().setMediaId(song.id).setUri(Uri.fromFile(file)).build())
                prepare()
                play()
            }
        }
        val http = DefaultHttpDataSource.Factory().setDefaultRequestProperties(clip.headers)
        val frames = AtomicInteger()
        val video = main {
            ExoPlayer.Builder(context)
                .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(context, http)))
                .build().apply {
                    trackSelectionParameters = highestAvailableVideoTracks(trackSelectionParameters, 720)
                    setVideoSurface(surface)
                    setMediaItem(MediaItem.Builder().setUri(clip.url).setMimeType(clip.mimeType).build())
                    addListener(object : Player.Listener {
                        override fun onRenderedFirstFrame() { frames.incrementAndGet() }
                        override fun onPlayerError(error: PlaybackException) { report("VIDEO_ERROR ${error.errorCodeName}") }
                    })
                    prepare()
                }
        }
        val session = main {
            PlayerVideoSynchronizer(audio, video, song.id, segments) { SystemClock.elapsedRealtime() }.apply { attach() }
        }
        /** Difference between the clip and where the song wants it, in ms, at each second. */
        suspend fun follow(step: String, seconds: Int) {
            val started = SystemClock.elapsedRealtime()
            val drifts = mutableListOf<String>()
            while (SystemClock.elapsedRealtime() - started < seconds * 1_000L) {
                repeat(5) { delay(main { session.tick() }.coerceAtMost(200L)) }
                drifts += main {
                    val drift = VideoCounterpart.clipPositionMs(segments, audio.currentPosition) - video.currentPosition
                    if (video.playbackState == Player.STATE_READY) "$drift" else "loading"
                }
            }
            report("VIDEO_DRIFT $step: $drifts frames=${frames.get()} size=${main { video.videoSize.height }}p")
        }
        try {
            delay(3_000L)
            main { session.setActive(true) }
            follow("switch to video", 6)
            main { session.setActive(false) }
            delay(3_000L)
            main { session.setActive(true) }
            follow("back to video", 4)
            main { audio.seekTo(1_000L) }
            follow("after a seek", 5)
        } finally {
            main { session.detach(); audio.release(); video.release() }
            surface.release()
            texture.release()
            file.delete()
        }
    }

    private class Song(val id: String, val title: String, val artist: String, val clipId: String)

    private companion object {
        val SONGS = listOf(
            Song("hpSrLjc5SMs", "Wonderwall", "Oasis", "bx1Bh8ZvH84"),
            Song("J7p4bzqLvCw", "Blinding Lights", "The Weeknd", "4NRXx6U8ABQ"),
            Song("UHUTniML67s", "Au DD", "PNL", "BtyHYIpykN0"),
        )
    }
}
