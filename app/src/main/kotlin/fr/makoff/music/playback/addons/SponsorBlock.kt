package fr.makoff.music.playback.addons

import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Community timestamps of the parts of a video that are not music (https://sponsor.ajay.app).
 *
 * Only the first four characters of the video ID's hash are sent, so the service cannot tell which
 * song is playing.
 */
internal object SponsorBlock {
    data class Segment(val startMs: Long, val endMs: Long)

    const val WEBSITE = "https://sponsor.ajay.app"
    private const val CATEGORIES = """["music_offtopic","sponsor","selfpromo","interaction"]"""
    private const val MAX_JSON_BYTES = 2 * 1024 * 1024L
    private const val MIN_SEGMENT_MS = 1_000L
    private val videoIdPattern = Regex("[A-Za-z0-9_-]{11}")

    private val client by lazy { OkHttpClient.Builder().callTimeout(8, TimeUnit.SECONDS).build() }
    private val cache = LruCache<String, List<Segment>>(100)

    suspend fun segments(videoId: String): List<Segment> {
        if (!videoIdPattern.matches(videoId)) return emptyList()
        cache.get(videoId)?.let { return it }
        return try {
            runInterruptible(Dispatchers.IO) { fetch(videoId) }.also { cache.put(videoId, it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            emptyList()
        }
    }

    internal fun url(videoId: String): HttpUrl {
        val hash = MessageDigest.getInstance("SHA-256").digest(videoId.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return "$WEBSITE/api/skipSegments".toHttpUrl().newBuilder()
            .addPathSegment(hash.take(4))
            .addQueryParameter("categories", CATEGORIES)
            .addQueryParameter("actionType", "skip")
            .build()
    }

    private fun fetch(videoId: String): List<Segment> =
        client.newCall(Request.Builder().url(url(videoId)).build()).execute().use { response ->
            // 404 means that nobody reported anything for this hash prefix.
            if (response.code == 404) return emptyList()
            if (!response.isSuccessful) throw IOException("SponsorBlock HTTP ${response.code}")
            val body = response.body?.source() ?: return emptyList()
            if (body.request(MAX_JSON_BYTES + 1)) throw IOException("SponsorBlock response too large")
            parse(body.readUtf8(), videoId)
        }

    /** The reply covers every video that shares the hash prefix. Overlapping segments are merged. */
    internal fun parse(json: String, videoId: String): List<Segment> {
        val videos = runCatching { Json.parseToJsonElement(json) as? JsonArray }.getOrNull() ?: return emptyList()
        val segments = videos.filterIsInstance<JsonObject>()
            .filter { (it["videoID"] as? JsonPrimitive)?.contentOrNull == videoId }
            .flatMap { (it["segments"] as? JsonArray).orEmpty() }
            .mapNotNull { row ->
                val bounds = ((row as? JsonObject)?.get("segment") as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull?.takeIf(Double::isFinite) }
                if (bounds?.size != 2 || bounds[0] < 0) return@mapNotNull null
                Segment((bounds[0] * 1000).toLong(), (bounds[1] * 1000).toLong())
            }
            .filter { it.endMs - it.startMs >= MIN_SEGMENT_MS }
            .sortedBy { it.startMs }
        return segments.fold(emptyList()) { merged, next ->
            val last = merged.lastOrNull()
            if (last != null && next.startMs <= last.endMs) {
                merged.dropLast(1) + last.copy(endMs = maxOf(last.endMs, next.endMs))
            } else {
                merged + next
            }
        }
    }

    /** Where to jump from [positionMs], or null to keep playing. A segment that covers the whole song is ignored. */
    internal fun skipTarget(segment: Segment, positionMs: Long, durationMs: Long): Long? {
        if (durationMs <= 0 || positionMs !in segment.startMs until segment.endMs) return null
        if (segment.endMs - segment.startMs >= durationMs * 9 / 10) return null
        // Stop just before the end so that the player moves to the next song by itself.
        val target = minOf(segment.endMs, durationMs - 300)
        return target.takeIf { it - positionMs > 300 }
    }
}
