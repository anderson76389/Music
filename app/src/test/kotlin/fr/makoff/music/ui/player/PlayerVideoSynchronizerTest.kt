package fr.makoff.music.ui.player

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.FlagSet
import fr.makoff.music.innertube.VideoCounterpart
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
class PlayerVideoSynchronizerTest {
    private class ClockPlayer(var id: String = "test-song") {
        var position = 0L
        var buffered = Long.MAX_VALUE
        var state = Player.STATE_READY
        var playing = true
        var ready = true
        var volume = 1f
        var parameters = PlaybackParameters.DEFAULT
        val seeks = mutableListOf<Long>()
        val mutations = mutableListOf<String>()
        val listeners = mutableSetOf<Player.Listener>()
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { proxy, method, args ->
            when (method.name) {
                "getCurrentMediaItem" -> MediaItem.Builder().setMediaId(id).build()
                "getCurrentPosition" -> position
                "getBufferedPosition" -> buffered
                "getPlaybackState" -> state
                "isPlaying" -> playing
                "getPlayWhenReady" -> ready
                "getPlaybackParameters" -> parameters
                "setPlaybackParameters" -> { mutations += method.name; parameters = args!![0] as PlaybackParameters; null }
                "setPlayWhenReady" -> { mutations += method.name; ready = args!![0] as Boolean; null }
                "setVolume" -> { mutations += method.name; volume = args!![0] as Float; null }
                "seekTo" -> { mutations += method.name; position = args!!.last() as Long; seeks += position; null }
                "addListener" -> { listeners += args!![0] as Player.Listener; null }
                "removeListener" -> { listeners -= args!![0] as Player.Listener; null }
                "equals" -> proxy === args!![0]
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "ClockPlayer($id)"
                else -> error("Unexpected Player call: ${method.name}")
            }
        } as Player
    }

    private val audio = ClockPlayer()
    private val video = ClockPlayer()
    private var now = 0L
    private val session = PlayerVideoSynchronizer(audio.player, video.player, "test-song") { now }

    @Test fun switchingAlignsOnlyTheMutedVideoWithoutChangingAudio() {
        audio.position = 12_000L
        session.attach()
        session.setActive(true)
        assertEquals(listOf(12_000L), video.seeks)
        assertEquals(0f, video.volume, 0f)
        assertTrue(video.ready)
        assertTrue(audio.mutations.isEmpty())
    }

    @Test fun subsecondSwitchAndSmallDriftFollowAudioWithoutRepeatedSeeks() {
        session.attach()
        audio.position = 800L
        session.setActive(true)
        assertEquals(listOf(800L), video.seeks)
        for (lag in listOf(160L, -160L, 15L)) {
            video.position = audio.position - lag
            session.tick()
            when (lag) {
                160L -> assertTrue(video.parameters.speed > audio.parameters.speed)
                -160L -> assertTrue(video.parameters.speed < audio.parameters.speed)
                else -> assertEquals(audio.parameters, video.parameters)
            }
        }
        assertEquals(listOf(800L), video.seeks)
        assertTrue(audio.mutations.isEmpty())
    }

    @Test fun rapidSwitchesStopImmediatelyAndNeverFlushAnAlignedDecoder() {
        session.attach()
        repeat(20) {
            session.setActive(true)
            assertTrue(video.ready)
            session.setActive(false)
            assertFalse(video.ready)
        }
        assertTrue(video.seeks.isEmpty())
        assertTrue(audio.mutations.isEmpty())
    }

    @Test fun audioBufferingAndFocusLossPauseVideoDespitePlayWhenReady() {
        session.attach()
        session.setActive(true)
        audio.playing = false
        audio.ready = true
        session.tick()
        assertFalse(video.ready)
        audio.playing = true
        session.tick()
        assertTrue(video.ready)
        assertTrue(audio.mutations.isEmpty())
    }

    @Test fun audioEventsStopVideoImmediatelyWithoutWaitingForThePeriodicTick() {
        session.attach()
        session.setActive(true)
        audio.playing = false
        val event = Player.Events(FlagSet.Builder().add(Player.EVENT_IS_PLAYING_CHANGED).build())
        audio.listeners.single().onEvents(audio.player, event)
        assertFalse(video.ready)
        assertTrue(audio.mutations.isEmpty())
    }

    @Test fun speedChangesFollowTheAudioClockWithoutPeriodicSeekLoops() {
        session.attach()
        session.setActive(true)
        audio.parameters = PlaybackParameters(1.75f)
        session.tick()
        assertEquals(audio.parameters, video.parameters)
        assertTrue(video.seeks.isEmpty())
        assertTrue(audio.mutations.isEmpty())
    }

    @Test fun closingOrDisposingStopsTheDecoderAndRemovesTheListener() {
        session.attach()
        assertEquals(setOf(session), audio.listeners)
        session.setActive(true)
        session.detach()
        assertFalse(video.ready)
        assertTrue(audio.listeners.isEmpty())
        session.tick()
        assertFalse(video.ready)
    }

    @Test fun changingSongCannotLeaveThePreviousVideoPlaying() {
        session.attach()
        session.setActive(true)
        audio.id = "next-song"
        session.tick()
        assertFalse(video.ready)
        assertTrue(audio.mutations.isEmpty())
    }

    @Test fun driftCorrectionWaitsForReadyAndDoesNotSeekAgainWhileRebuffering() {
        session.attach()
        session.setActive(true)
        audio.position = 10_000L
        video.state = Player.STATE_BUFFERING
        now = 6_000L
        session.tick()
        assertTrue(video.seeks.isEmpty())
        video.state = Player.STATE_READY
        session.tick()
        assertEquals(listOf(10_000L), video.seeks)
        audio.position = 15_000L
        now += 400L
        session.tick()
        assertEquals("No seek loop right after a correction", 1, video.seeks.size)
        now += 5_000L
        session.tick()
        assertEquals(2, video.seeks.size)
    }

    @Test fun slowNetworkCannotLeaveTheVideoBehindTheSong() {
        session.attach()
        audio.position = 60_000L
        video.buffered = 12_000L
        session.setActive(true)
        assertEquals("Aims ahead of the song while the clip loads", listOf(60_500L), video.seeks)
        video.state = Player.STATE_BUFFERING
        now += 2_000L
        audio.position += 2_000L
        video.state = Player.STATE_READY
        session.tick()
        assertEquals("The next seek uses the measured delay", listOf(60_500L, 64_000L), video.seeks)
        now += 1_200L
        audio.position += 1_200L
        session.tick()
        assertFalse("An early picture waits for the song", video.ready)
        audio.position = 63_990L
        session.tick()
        assertTrue(video.ready)
        assertEquals(2, video.seeks.size)
        assertTrue(audio.mutations.isEmpty())
    }

    @Test fun clipWithAnIntroStartsAtTheSongItself() {
        val withIntro = PlayerVideoSynchronizer(
            audio.player, video.player, "test-song",
            listOf(VideoCounterpart.Segment(0L, 15_000L, 60_000L), VideoCounterpart.Segment(60_000L, 95_000L, 60_000L)),
        ) { now }
        withIntro.attach()
        audio.position = 10_000L
        withIntro.setActive(true)
        assertEquals(listOf(25_000L), video.seeks)
        withIntro.tick()
        audio.position = 61_000L
        video.position = 76_000L
        now += 60_000L
        withIntro.tick()
        assertEquals("Follows the song over an added scene", listOf(25_000L, 96_000L), video.seeks)
    }

    @Test fun repeatAndExplicitSeeksFollowTheAudioTimelineImmediately() {
        session.attach()
        session.setActive(true)
        video.position = 19_000L
        val end = Player.PositionInfo(null, 0, null, 0, 19_000L, 19_000L, -1, -1)
        val start = Player.PositionInfo(null, 0, null, 0, 0L, 0L, -1, -1)
        session.onPositionDiscontinuity(end, start, Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
        assertEquals(listOf(500L), video.seeks)
        val sought = Player.PositionInfo(null, 0, null, 0, 8_000L, 8_000L, -1, -1)
        session.onPositionDiscontinuity(start, sought, Player.DISCONTINUITY_REASON_SEEK)
        assertEquals(listOf(500L, 8_000L), video.seeks)
        assertTrue(audio.mutations.isEmpty())
    }

    @Test fun returningToVideoAlignsEvenIfTheOldDecoderWasStillBuffering() {
        session.attach()
        audio.position = 25_000L
        video.state = Player.STATE_BUFFERING
        session.setActive(true)
        assertEquals(listOf(25_000L), video.seeks)
        assertTrue(audio.mutations.isEmpty())
    }

    @Test fun anIntroFoundDuringPlaybackMovesOnlyTheClip() {
        audio.position = 25_000L
        video.position = 25_000L
        session.attach()
        session.setActive(true)
        video.seeks.clear()
        val intro = listOf(VideoCounterpart.Segment(0L, 12_000L, 200_000L))
        session.setSegments(intro)
        session.setSegments(intro)
        assertEquals(1, video.seeks.size)
        assertTrue(video.seeks.single() in 37_000L..37_500L)
        assertTrue(audio.mutations.isEmpty())
    }
}
