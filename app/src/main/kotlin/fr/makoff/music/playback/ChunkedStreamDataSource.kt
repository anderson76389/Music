package fr.makoff.music.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.EOFException
import java.io.IOException

internal data class StreamRangePolicy(val chunkSize: Long, val contentLength: Long?)

/**
 * Present a single logical audio stream to the extractor and the cache.
 * Bounded ranges belong to the transport only, never the media duration.
 * No re-encoding, extra full-file download, or memory buffer is needed.
 */
internal class ChunkedStreamDataSource(private val factory: DataSource.Factory) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var source: DataSource? = null
    private var request: DataSpec? = null
    private var policy: StreamRangePolicy? = null
    private var remaining = 0L
    private var chunkRemaining = 0L
    private var position = 0L

    override fun addTransferListener(transferListener: TransferListener) {
        listeners.add(transferListener)
        source?.addTransferListener(transferListener)
    }

    private fun newSource(): DataSource = factory.createDataSource().also { next ->
        listeners.forEach(next::addTransferListener)
        source = next
    }

    override fun open(dataSpec: DataSpec): Long {
        check(source == null && request == null) { "DataSource already open" }
        val range = dataSpec.customData as? StreamRangePolicy
        if (range == null) return newSource().open(dataSpec)
        val total = range.contentLength?.takeIf { it > 0L }
            ?: throw IOException("Bounded audio stream is missing its full length")
        if (range.chunkSize <= 0 || dataSpec.position > total) throw IOException("Invalid audio range")
        policy = range
        request = dataSpec
        position = dataSpec.position
        val available = total - position
        remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) available else minOf(available, dataSpec.length)
        if (remaining > 0) openChunk()
        return remaining
    }

    private fun openChunk() {
        source?.close()
        source = null
        val original = checkNotNull(request)
        val range = checkNotNull(policy)
        val length = minOf(remaining, range.chunkSize)
        val spec = original.subrange(position - original.position, length)
        val next = newSource()
        try {
            val opened = next.open(spec)
            // HTTP sources sometimes report the requested length even if
            // the response covers a different offset; reject corrupted ranges.
            val header = next.responseHeaders.entries.firstOrNull {
                it.key.equals("Content-Range", ignoreCase = true)
            }?.value?.firstOrNull()
            val match = header?.let { CONTENT_RANGE.matchEntire(it.trim()) }
            val fullFile = position == 0L && length == range.contentLength
            if (match == null && !(header == null && fullFile)) {
                throw IOException("Missing or invalid audio Content-Range")
            }
            if (match != null &&
                (match.groupValues[1].toLongOrNull() != position ||
                    match.groupValues[2].toLongOrNull() != position + length - 1 ||
                    match.groupValues[3].toLongOrNull() != range.contentLength)
            ) throw IOException("Unexpected audio Content-Range")
            if (opened != C.LENGTH_UNSET.toLong() && opened != length) {
                throw EOFException("Incomplete audio range")
            }
            chunkRemaining = length
        } catch (error: Throwable) {
            runCatching { next.close() }
            source = null
            throw error
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (policy == null) return checkNotNull(source).read(buffer, offset, length)
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        if (chunkRemaining == 0L) openChunk()
        val read = checkNotNull(source).read(buffer, offset, minOf(length.toLong(), chunkRemaining).toInt())
        if (read == C.RESULT_END_OF_INPUT) throw EOFException("Audio range ended before its declared length")
        if (read > 0) {
            position += read
            remaining -= read
            chunkRemaining -= read
        }
        return read
    }

    override fun getUri(): Uri? = source?.uri ?: request?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = source?.responseHeaders.orEmpty()

    override fun close() {
        try {
            source?.close()
        } finally {
            source = null
            request = null
            policy = null
            remaining = 0L
            chunkRemaining = 0L
            position = 0L
        }
    }

    private companion object {
        val CONTENT_RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE)
    }
}
