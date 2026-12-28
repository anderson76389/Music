package fr.makoff.music.shazamkit

import fr.makoff.music.shazamkit.models.RecognitionResult
import fr.makoff.music.shazamkit.models.ShazamRequestJson
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import timber.log.Timber
import java.io.IOException
import java.util.UUID
import kotlin.random.Random

sealed class ShazamException(message: String) : Exception(message) {
    class NoMatch : ShazamException("No match found")

    class RateLimited : ShazamException("Too many requests")

    class Unavailable(status: Int) : ShazamException("Shazam unavailable (HTTP $status)")

    class Rejected(status: Int) : ShazamException("Shazam refused the request (HTTP $status)")
}

object Shazam {
    private val api by lazy {
        ShazamApi(
            HttpClient(OkHttp) {
                install(HttpTimeout) {
                    connectTimeoutMillis = 8_000
                    requestTimeoutMillis = 12_000
                }
            },
        )
    }

    suspend fun recognize(
        signature: String,
        sampleDurationMs: Long,
        maxAttempts: Int,
    ): Result<RecognitionResult> = api.recognize(signature, sampleDurationMs, maxAttempts)
}

internal class ShazamApi(
    private val client: HttpClient,
    private val retryDelayMs: Long = 1_000L,
) {
    /** Retries only failures that can heal by themselves; "no match" is a final answer for this signature. */
    suspend fun recognize(
        signature: String,
        sampleDurationMs: Long,
        maxAttempts: Int,
    ): Result<RecognitionResult> {
        var attempt = 1
        while (true) {
            try {
                return Result.success(request(signature, sampleDurationMs))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                Timber.tag(TAG).w(exception, "Attempt %d/%d failed", attempt, maxAttempts)
                val retryable =
                    exception is IOException ||
                        exception is ShazamException.RateLimited ||
                        exception is ShazamException.Unavailable
                if (!retryable || attempt >= maxAttempts) return Result.failure(exception)
                delay(retryDelayMs shl (attempt - 1))
                attempt++
            }
        }
    }

    private suspend fun request(
        signature: String,
        sampleDurationMs: Long,
    ): RecognitionResult {
        val timestamp = System.currentTimeMillis() / 1000
        val body =
            ShazamRequestJson(
                geolocation =
                    ShazamRequestJson.Geolocation(
                        altitude = Random.nextDouble() * 400 + 100,
                        latitude = Random.nextDouble() * 180 - 90,
                        longitude = Random.nextDouble() * 360 - 180,
                    ),
                signature =
                    ShazamRequestJson.Signature(
                        samplems = sampleDurationMs,
                        timestamp = timestamp,
                        uri = signature,
                    ),
                timestamp = timestamp,
                timezone = TIMEZONES.random(),
            )
        val tagId = UUID.randomUUID().toString().uppercase()
        val response =
            client.post("https://amp.shazam.com/discovery/v5/en/US/android/-/tag/$tagId/${UUID.randomUUID()}") {
                parameter("sync", "true")
                parameter("webv3", "true")
                parameter("sampling", "true")
                parameter("connected", "")
                parameter("shazamapiversion", "v3")
                parameter("sharehub", "true")
                parameter("video", "v3")
                header("User-Agent", USER_AGENTS.random())
                header("Content-Language", "en_US")
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(ShazamRequestJson.serializer(), body))
            }

        val status = response.status
        return when {
            status.isSuccess() -> parseShazamResponse(response.bodyAsText()) ?: throw ShazamException.NoMatch()
            status.value == 404 -> throw ShazamException.NoMatch()
            status.value == 429 -> throw ShazamException.RateLimited()
            status.value >= 500 -> throw ShazamException.Unavailable(status.value)
            else -> throw ShazamException.Rejected(status.value)
        }
    }

    private companion object {
        const val TAG = "ShazamApi"

        val USER_AGENTS =
            listOf(
                "Dalvik/2.1.0 (Linux; U; Android 5.0.2; VS980 4G Build/LRX22G)",
                "Dalvik/1.6.0 (Linux; U; Android 4.4.2; SM-T210 Build/KOT49H)",
                "Dalvik/2.1.0 (Linux; U; Android 5.1.1; SM-P905V Build/LMY47X)",
                "Dalvik/2.1.0 (Linux; U; Android 6.0.1; SM-G920F Build/MMB29K)",
                "Dalvik/2.1.0 (Linux; U; Android 5.0; SM-G900F Build/LRX21T)",
            )

        val TIMEZONES =
            listOf(
                "Europe/Paris",
                "Europe/London",
                "America/New_York",
                "America/Los_Angeles",
                "Asia/Tokyo",
                "Asia/Dubai",
            )
    }
}

private val json = Json { ignoreUnknownKeys = true }
private val youtubeIdRegex = Regex("(?:v=|/)([A-Za-z0-9_-]{11})(?:[?&#]|$)")

/**
 * Reads only the fields the app displays. The API is undocumented and its secondary sections change shape,
 * so an unexpected type there must not discard a song that was actually identified.
 *
 * @return null when Shazam answered but did not identify a track
 */
internal fun parseShazamResponse(body: String): RecognitionResult? {
    if (body.isBlank()) return null
    val root =
        try {
            json.parseToJsonElement(body)
        } catch (_: SerializationException) {
            null
        } as? JsonObject
            // Typically the login page of a public Wi-Fi: the request never reached Shazam.
            ?: throw IOException("Shazam answered something else than JSON")
    val track = root["track"]
    val title = track["title"].text ?: return null

    val sections = track["sections"].items
    val metadata = sections.firstOrNull { it["type"].text == "SONG" }["metadata"].items
    val options = track["hub"]["options"].items

    fun metadata(name: String) = metadata.firstOrNull { it["title"].text == name }["text"].text

    return RecognitionResult(
        trackId = track["key"].text ?: root["tagid"].text.orEmpty(),
        title = title,
        artist = track["subtitle"].text.orEmpty(),
        album = metadata("Album"),
        coverArtUrl = track["images"]["coverart"].text,
        coverArtHqUrl = track["images"]["coverarthq"].text,
        genre = track["genres"]["primary"].text,
        releaseDate = metadata("Released"),
        label = metadata("Label"),
        lyrics =
            sections
                .firstOrNull { it["type"].text == "LYRICS" }["text"]
                .items
                .mapNotNull { it.text }
                .ifEmpty { null },
        shazamUrl = track["url"].text,
        appleMusicUrl =
            options
                .firstOrNull { it["providername"].text?.contains("apple", ignoreCase = true) == true }["actions"]
                .items
                .firstOrNull()["uri"]
                .text,
        spotifyUrl =
            track["hub"]["providers"]
                .items
                .firstOrNull { it["caption"].text?.contains("spotify", ignoreCase = true) == true }["actions"]
                .items
                .firstOrNull()["uri"]
                .text,
        isrc = track["isrc"].text,
        youtubeVideoId =
            options
                .firstOrNull { it["type"].text?.contains("video", ignoreCase = true) == true }["actions"]
                .items
                .firstOrNull()["uri"]
                .text
                ?.let { youtubeIdRegex.find(it)?.groupValues?.get(1) },
    )
}

private operator fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)

private val JsonElement?.items: List<JsonElement> get() = (this as? JsonArray).orEmpty()

private val JsonElement?.text: String? get() = (this as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
