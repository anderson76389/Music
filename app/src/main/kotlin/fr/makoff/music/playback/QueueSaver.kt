package fr.makoff.music.playback

import fr.makoff.music.utils.reportException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import timber.log.Timber
import java.io.File
import java.io.ObjectOutputStream
import java.io.Serializable
import java.util.concurrent.atomic.AtomicLong

/** Writes queue snapshots in order, off the calling thread, and skips those a newer one replaces. */
internal class QueueSaver(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val latest = AtomicLong()
    private val writeLock = Any()

    fun save(files: List<Pair<File, Serializable>>, blocking: Boolean = false) {
        val request = latest.incrementAndGet()
        if (blocking) write(request, files) else scope.launch(dispatcher) { write(request, files) }
    }

    private fun write(request: Long, files: List<Pair<File, Serializable>>) =
        synchronized(writeLock) {
            if (request != latest.get()) return
            files.forEach { (file, content) ->
                runCatching {
                    ObjectOutputStream(file.outputStream().buffered()).use { it.writeObject(content) }
                }.onFailure {
                    Timber.tag("QueueSaver").e(it, "Failed to save ${file.name}")
                    reportException(it)
                }
            }
        }
}
