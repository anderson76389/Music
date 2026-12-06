package fr.makoff.music.downloads

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import fr.makoff.music.playback.CachedStreamUrl
import fr.makoff.music.playback.ChunkedStreamDataSource
import fr.makoff.music.playback.withResolvedStream
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.ServerSocket
import java.net.SocketException
import java.util.UUID
import kotlin.concurrent.thread

/** Local deterministic HTTP ranged audio transfer: no YouTube account/network required. */
@RunWith(AndroidJUnit4::class)
class DownloadRangeInstrumentedTest {
    private val context get() = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext

    private fun serve(server: ServerSocket, data: ByteArray, invalidOffset: Boolean) = thread(name = "audio-range-fixture") {
        try {
            server.use { listener ->
                while (!Thread.currentThread().isInterrupted) {
                    listener.accept().use { socket ->
                        socket.soTimeout = 5000
                        val reader = socket.getInputStream().bufferedReader()
                        val request = reader.readLine().orEmpty()
                        check(request.startsWith("GET "))
                        var range = ""
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isBlank()) break
                            if (line.startsWith("Range:", ignoreCase = true))
                                range = line.substringAfter(':').trim()
                        }
                        val values = Regex("bytes=(\\d+)-(\\d+)").matchEntire(range)
                            ?: error("Expected bounded Range request, got: $range")
                        val requestedStart = values.groupValues[1].toInt()
                        val requestedEnd = minOf(values.groupValues[2].toInt(), data.lastIndex)
                        val actualStart = requestedStart + if (invalidOffset) 1 else 0
                        val chunk = if (actualStart <= requestedEnd) data.copyOfRange(actualStart, requestedEnd + 1) else byteArrayOf()
                        val headers = ("HTTP/1.1 206 Partial Content\r\n" +
                            "Content-Type: audio/mp4\r\n" +
                            "Content-Range: bytes $actualStart-$requestedEnd/${data.size}\r\n" +
                            "Content-Length: ${chunk.size}\r\n" +
                            "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
                        socket.getOutputStream().use { out ->
                            out.write(headers)
                            out.write(chunk)
                            out.flush()
                        }
                    }
                }
            }
        } catch (_: SocketException) {
            // The test closes the listener once the client has finished.
        }
    }

    @Test(timeout = 25000) fun everyRangeIsCopiedByteForByteWithoutReencoding() = runBlocking {
        val data = ByteArray(51_431) { ((it * 31 + 17) and 0xff).toByte() }
        val destination = File(context.cacheDir, "audio-ranged-${UUID.randomUUID()}.m4a")
        val server = ServerSocket(0).apply { soTimeout = 10_000 }
        val worker = serve(server, data, invalidOffset = false)
        var finalPercent = -1f
        try {
            val result = downloadResolvedAudio(
                OkHttpClient(), "http://127.0.0.1:${server.localPort}/audio", emptyMap(),
                data.size.toLong(), destination, chunkSize = 4096L,
            ) { finalPercent = it }
            assertArrayEquals("Audio bytes must be lossless and complete", data, result.readBytes())
            assertTrue(finalPercent == 100f)
            assertFalse(File(destination.absolutePath + ".part").exists())
            println("AUDIO_RANGES_VERIFIED: bytes=${result.length()}; last_progress=$finalPercent")
        } finally {
            server.close()
            worker.join(2000)
            destination.delete()
            File(destination.absolutePath + ".part").delete()
        }
    }

    @Test(timeout = 15000) fun incorrectRangeOffsetRejectsAndRemovesPartialFile() = runBlocking {
        val data = ByteArray(8192) { (it and 0xff).toByte() }
        val destination = File(context.cacheDir, "audio-invalid-${UUID.randomUUID()}.m4a")
        val server = ServerSocket(0).apply { soTimeout = 5000 }
        val worker = serve(server, data, invalidOffset = true)
        try {
            val result = runCatching {
                downloadResolvedAudio(OkHttpClient(),
                    "http://127.0.0.1:${server.localPort}/invalid", emptyMap(),
                    data.size.toLong(), destination, chunkSize = 1024L)
            }
            assertTrue("Bad Content-Range must never produce a completed download", result.isFailure)
            assertFalse(destination.exists())
            assertFalse(File(destination.absolutePath + ".part").exists())
        } finally {
            server.close()
            worker.join(2000)
            destination.delete()
            File(destination.absolutePath + ".part").delete()
        }
    }

    @Test(timeout = 30_000) fun playbackReadsBeyondOneMegabyteWithAndWithoutStreamingCache() {
        val data = ByteArray(2_500_123) { ((it * 31 + 17) and 0xff).toByte() }
        val server = ServerSocket(0).apply { soTimeout = 15_000 }
        val worker = serve(server, data, invalidOffset = false)
        val cacheDirectory = File(context.cacheDir, "playback-range-cache-${UUID.randomUUID()}")
        val databaseProvider = StandaloneDatabaseProvider(context)
        val cache = SimpleCache(cacheDirectory, NoOpCacheEvictor(), databaseProvider)
        try {
            val network = androidx.media3.datasource.DataSource.Factory {
                ChunkedStreamDataSource(OkHttpDataSource.Factory(OkHttpClient()))
            }
            val url = "http://127.0.0.1:${server.localPort}/audio"
            val stream = CachedStreamUrl(url, emptyMap(), "fixture", requireBoundedRange = true,
                rangeChunkSizeBytes = 1_048_576L, contentLengthBytes = data.size.toLong())
            for (factory in listOf(network, CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(network))) {
                val source = factory.createDataSource()
                val spec = DataSpec.Builder().setUri(Uri.parse(url)).setKey("range-fixture").build()
                    .withResolvedStream(stream)
                assertEquals(C.LENGTH_UNSET.toLong(), spec.length)
                try {
                    assertEquals(data.size.toLong(), source.open(spec))
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(32_768)
                    while (true) {
                        val count = source.read(buffer, 0, buffer.size)
                        if (count == C.RESULT_END_OF_INPUT) break
                        output.write(buffer, 0, count)
                    }
                    assertArrayEquals(data, output.toByteArray())
                } finally { source.close() }
                val seek = factory.createDataSource()
                val start = 1_150_000
                try {
                    assertEquals(40_000L, seek.open(spec.subrange(start.toLong(), 40_000)))
                    val actual = ByteArray(40_000)
                    var read = 0
                    while (read < actual.size) {
                        val count = seek.read(actual, read, actual.size - read)
                        assertTrue(count > 0)
                        read += count
                    }
                    assertArrayEquals(data.copyOfRange(start, start + actual.size), actual)
                    assertEquals(C.RESULT_END_OF_INPUT, seek.read(actual, 0, 1))
                } finally { seek.close() }
            }
            assertTrue(cache.isCached("range-fixture", 0, data.size.toLong()))
            android.util.Log.i("MusicRangeProof", "PLAYBACK_RANGE_CONTINUITY_OK")
        } finally {
            cache.release()
            databaseProvider.close()
            cacheDirectory.deleteRecursively()
            server.close()
            worker.join(2000)
        }
    }

    @Test(timeout = 15_000) fun playbackRejectsWrongRangeInsteadOfSilentlyEnding() {
        val data = ByteArray(16_384)
        val server = ServerSocket(0).apply { soTimeout = 5000 }
        val worker = serve(server, data, invalidOffset = true)
        val url = "http://127.0.0.1:${server.localPort}/invalid"
        val source = ChunkedStreamDataSource(OkHttpDataSource.Factory(OkHttpClient()))
        try {
            val spec = DataSpec.Builder().setUri(Uri.parse(url)).build()
                .withResolvedStream(CachedStreamUrl(url, emptyMap(), "fixture", requireBoundedRange = true,
                    rangeChunkSizeBytes = 4096L, contentLengthBytes = data.size.toLong()))
            assertTrue(runCatching { source.open(spec) }.isFailure)
        } finally {
            source.close()
            server.close()
            worker.join(2000)
        }
    }
}
