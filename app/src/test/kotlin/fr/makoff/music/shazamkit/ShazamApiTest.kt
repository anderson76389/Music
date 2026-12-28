package fr.makoff.music.shazamkit

import fr.makoff.music.shazamkit.models.RecognitionResult
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ShazamApiTest {
    private var requests = 0

    private fun recognize(
        maxAttempts: Int = 3,
        answer: (request: Int) -> Pair<HttpStatusCode, String>,
    ): Result<RecognitionResult> {
        requests = 0
        val engine =
            MockEngine {
                val (status, body) = answer(++requests)
                respond(body, status)
            }
        return runBlocking { ShazamApi(HttpClient(engine), retryDelayMs = 1).recognize("data:sig", 5_000, maxAttempts) }
    }

    @Test
    fun `temporary failures are retried`() {
        val result =
            recognize { request ->
                when (request) {
                    1 -> throw IOException("connection reset")
                    2 -> HttpStatusCode.TooManyRequests to ""
                    else -> HttpStatusCode.OK to TRACK
                }
            }
        assertEquals("Get Lucky", result.getOrThrow().title)
        assertEquals(3, requests)
    }

    @Test
    fun `an outage is reported once the attempts are used`() {
        val result = recognize(maxAttempts = 2) { HttpStatusCode.ServiceUnavailable to "" }
        assertTrue(result.exceptionOrNull() is ShazamException.Unavailable)
        assertEquals(2, requests)
    }

    @Test
    fun `no match is final`() {
        val result = recognize { HttpStatusCode.OK to """{"matches":[],"retryms":12000,"tagid":"x"}""" }
        assertTrue(result.exceptionOrNull() is ShazamException.NoMatch)
        assertEquals(1, requests)
    }

    @Test
    fun `a captive portal is a network failure and not a missing song`() {
        val result = recognize(maxAttempts = 1) { HttpStatusCode.OK to "<html>Login</html>" }
        assertTrue(result.exceptionOrNull() is IOException)
    }

    @Test
    fun `all displayed fields are read`() {
        val track = parseShazamResponse(TRACK)!!
        assertEquals("104", track.trackId)
        assertEquals("Daft Punk", track.artist)
        assertEquals("Random Access Memories", track.album)
        assertEquals("2013", track.releaseDate)
        assertEquals("https://img/hq.jpg", track.coverArtHqUrl)
        assertEquals("Pop", track.genre)
        assertEquals(listOf("line 1", "line 2"), track.lyrics)
        assertEquals("https://music.apple.com/x", track.appleMusicUrl)
        assertEquals("spotify:search:x", track.spotifyUrl)
        assertEquals("5NV6Rdv1a3I", track.youtubeVideoId)
    }

    @Test
    fun `unexpected types in secondary sections keep the identified song`() {
        val track =
            parseShazamResponse(
                """{"track":{"title":"Song","subtitle":"Artist","sections":[{"type":"LYRICS","text":"plain"},null,
                    {"type":"SONG","metadata":{}}],"hub":"none","images":[],"genres":null}}""",
            )!!
        assertEquals("Song", track.title)
        assertNull(track.lyrics)
        assertNull(track.album)
    }

    private companion object {
        const val TRACK =
            """{"tagid":"t","track":{"key":"104","title":"Get Lucky","subtitle":"Daft Punk",
            "images":{"coverart":"https://img/a.jpg","coverarthq":"https://img/hq.jpg"},"genres":{"primary":"Pop"},
            "hub":{"options":[{"providername":"applemusic","actions":[{"uri":"https://music.apple.com/x"}]},
            {"type":"video","actions":[{"uri":"https://youtu.be/5NV6Rdv1a3I?autoplay=1"}]}],
            "providers":[{"caption":"Open in Spotify","actions":[{"uri":"spotify:search:x"}]}]},
            "sections":[{"type":"SONG","metadata":[{"title":"Album","text":"Random Access Memories"},
            {"title":"Released","text":"2013"}]},{"type":"LYRICS","text":["line 1","line 2"]}]}}"""
    }
}
