package fr.makoff.music.recognition

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import fr.makoff.music.shazamkit.Shazam
import fr.makoff.music.shazamkit.ShazamException
import fr.makoff.music.shazamkit.models.RecognitionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.IOException
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext

/** Recognises a file of the phone by its sound. Only a fingerprint leaves the phone, never the file. */
internal object SongListener {
    private const val EXCERPT_MS = 12_000L
    private const val PAUSE_MS = 3_000L
    private const val REST_MS = 120_000L
    private const val DECODING_LIMIT_MS = 15_000L
    private const val DEQUEUE_US = 10_000L
    private val PLACES = listOf(0.35, 0.65)
    private val oneAtATime = Mutex()

    @Volatile private var restUntil = 0L

    /** How long Shazam still wants to be left alone. */
    fun restMs(): Long = (restUntil - SystemClock.elapsedRealtime()).coerceAtLeast(0)

    /** Null when the song is unknown, unreadable, or when Shazam asked to slow down. */
    suspend fun identify(context: Context, uri: Uri, durationMs: Long): RecognitionResult? = oneAtATime.withLock {
        for (place in PLACES) {
            if (restMs() > 0) return null
            val (pcm, rate) = try {
                excerpt(context, uri, (durationMs * place).toLong().coerceAtMost((durationMs - EXCERPT_MS).coerceAtLeast(0)))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Timber.tag("SongListener").w(failure, "The file could not be read")
                return null
            }
            if (pcm.size < rate * 3 || pcm.all { it == 0.toShort() }) continue
            val samples = withContext(Dispatchers.Default) { AudioResampler.resample(pcm, rate, ShazamSignatureGenerator.SAMPLE_RATE) }
            val answer = Shazam.recognize(ShazamSignatureGenerator.generate(samples), samples.size * 1000L / ShazamSignatureGenerator.SAMPLE_RATE, 1)
            delay(PAUSE_MS)
            answer.onSuccess { return it }
            if (answer.exceptionOrNull() !is ShazamException.NoMatch) {
                restUntil = SystemClock.elapsedRealtime() + REST_MS
                return null
            }
        }
        null
    }

    /** Mono sound around [startMs], with its sample rate. */
    internal suspend fun excerpt(context: Context, uri: Uri, startMs: Long): Pair<ShortArray, Int> = withContext(Dispatchers.Default) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("No audio track")
            extractor.selectTrack(track)
            val input = extractor.getTrackFormat(track)
            extractor.seekTo(startMs * 1000, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val decoder = MediaCodec.createDecoderByType(requireNotNull(input.getString(MediaFormat.KEY_MIME)))
            codec = decoder
            decoder.configure(input, null, null, 0)
            decoder.start()
            var rate = input.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = input.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var samples = ShortArray((rate * EXCERPT_MS / 1000).toInt())
            var count = 0
            var sent = false
            val info = MediaCodec.BufferInfo()
            val deadline = SystemClock.elapsedRealtime() + DECODING_LIMIT_MS
            while (count < samples.size) {
                coroutineContext.ensureActive()
                if (SystemClock.elapsedRealtime() > deadline) throw IOException("Decoding takes too long")
                if (!sent) {
                    val index = decoder.dequeueInputBuffer(DEQUEUE_US)
                    if (index >= 0) {
                        val size = extractor.readSampleData(requireNotNull(decoder.getInputBuffer(index)), 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sent = true
                        } else {
                            decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val output = decoder.dequeueOutputBuffer(info, DEQUEUE_US)
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val format = decoder.outputFormat
                    if (format.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        format.getInteger(MediaFormat.KEY_PCM_ENCODING) != AudioFormat.ENCODING_PCM_16BIT) throw IOException("Unexpected sound format")
                    channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (count == 0) samples = ShortArray((rate * EXCERPT_MS / 1000).toInt())
                }
                if (output < 0) continue
                val buffer = requireNotNull(decoder.getOutputBuffer(output)).order(ByteOrder.nativeOrder())
                buffer.position(info.offset).limit(info.offset + info.size)
                val pcm = buffer.asShortBuffer()
                while (pcm.remaining() >= channels && count < samples.size) {
                    var sum = 0
                    repeat(channels) { sum += pcm.get() }
                    samples[count++] = (sum / channels).toShort()
                }
                decoder.releaseOutputBuffer(output, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            samples.copyOf(count) to rate
        } finally {
            codec?.release()
            extractor.release()
        }
    }
}
