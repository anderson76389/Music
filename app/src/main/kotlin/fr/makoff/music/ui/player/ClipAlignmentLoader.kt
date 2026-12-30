package fr.makoff.music.ui.player

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.ConnectivityManager
import android.util.LruCache
import androidx.core.content.getSystemService
import fr.makoff.music.constants.AudioQuality
import fr.makoff.music.downloads.PlaybackAudioEngine
import fr.makoff.music.innertube.VideoCounterpart
import fr.makoff.music.utils.InnerTubeXPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext

/** Listens to the song and to its clip once, in the lightest quality, to line them up. */
internal object ClipAlignmentLoader {
    private const val LONGEST_US = 12 * 60 * 1_000_000L
    private const val DEQUEUE_US = 10_000L
    private val known = LruCache<String, List<VideoCounterpart.Segment>>(50)

    fun known(songId: String?, clipId: String): List<VideoCounterpart.Segment> =
        known.get("$songId/$clipId").orEmpty()

    /** Empty when the clip has another sound (live, remix), or when a sound cannot be read. */
    suspend fun load(context: Context, songId: String, clipId: String): List<VideoCounterpart.Segment> {
        val key = "$songId/$clipId"
        known.get(key)?.let { return it }
        return try {
            withContext(Dispatchers.Default) {
                val song = profile(context, songId)
                val clip = profile(context, clipId)
                val scope = coroutineContext
                ClipAlignment.align(song, clip) { scope.ensureActive() }
            }.also { known.put(key, it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // The clip keeps the clock of the song, as before.
            Timber.tag("ClipAlignment").w(failure, "The clip could not be compared with its song")
            emptyList()
        }
    }

    private suspend fun profile(context: Context, videoId: String): AudioProfile {
        val stream = InnerTubeXPlayer.playerResponseForPlayback(
            videoId,
            audioQuality = AudioQuality.LOW,
            connectivityManager = requireNotNull(context.getSystemService<ConnectivityManager>()),
        ).getOrThrow()
        val file = File.createTempFile("clip-alignment", ".audio", context.cacheDir)
        return try {
            PlaybackAudioEngine.save(stream, file)
            profile(file)
        } finally {
            withContext(Dispatchers.IO) { file.delete() }
        }
    }

    suspend fun profile(file: File): AudioProfile = withContext(Dispatchers.Default) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("No audio track")
            extractor.selectTrack(track)
            val input = extractor.getTrackFormat(track)
            val decoder = MediaCodec.createDecoderByType(requireNotNull(input.getString(MediaFormat.KEY_MIME)))
            codec = decoder
            decoder.configure(input, null, null, 0)
            decoder.start()

            var sampleRate = input.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = input.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var builder: AudioProfile.Builder? = null
            val info = MediaCodec.BufferInfo()
            var sent = false
            while (true) {
                coroutineContext.ensureActive()
                if (!sent) {
                    val index = decoder.dequeueInputBuffer(DEQUEUE_US)
                    if (index >= 0) {
                        val size = extractor.readSampleData(requireNotNull(decoder.getInputBuffer(index)), 0)
                        if (size < 0 || extractor.sampleTime > LONGEST_US) {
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
                    sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (format.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        format.getInteger(MediaFormat.KEY_PCM_ENCODING) != AudioFormat.ENCODING_PCM_16BIT
                    ) throw IOException("Unexpected sound format")
                }
                if (output < 0) continue
                val samples = requireNotNull(decoder.getOutputBuffer(output)).order(ByteOrder.nativeOrder())
                samples.position(info.offset).limit(info.offset + info.size)
                val pcm = samples.asShortBuffer()
                val profile = builder ?: AudioProfile.Builder(sampleRate).also { builder = it }
                repeat(pcm.remaining() / channels) {
                    var sum = 0
                    repeat(channels) { sum += pcm.get() }
                    profile.add(sum / (channels * 32_768f))
                }
                decoder.releaseOutputBuffer(output, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            (builder ?: throw IOException("Empty sound")).build()
        } finally {
            // Releasing alone also stops a decoder that failed.
            codec?.release()
            extractor.release()
        }
    }
}
