/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package fr.makoff.music.playback.queues

import androidx.media3.common.MediaItem
import fr.makoff.music.models.MediaMetadata
import fr.makoff.music.playback.NextTrackPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Plays the tapped song at once, then an endless varied mix instead of the songs of the page.
 * Each batch blends random library songs with the mixes of several unrelated seed songs.
 */
class RandomMixQueue(
    override val preloadItem: MediaMetadata,
    private val pageQueue: ListQueue,
    private val librarySongs: suspend (limit: Int) -> List<MediaItem>,
    private val songMix: suspend (seedId: String) -> List<MediaItem>,
) : Queue {
    private val mutex = Mutex()
    private val pageIds = pageQueue.items.map { it.mediaId }.toSet()
    @Volatile private var loaded = false
    private val served = mutableSetOf(preloadItem.id)

    override suspend fun getInitialStatus(): Queue.Status {
        val page = pageQueue.getInitialStatus()
        val mix = nextBatch(listOf(preloadItem.id))
        loaded = true
        // Nothing else is reachable, for example offline without downloads: keep the page's songs.
        if (mix.isEmpty()) return page
        return Queue.Status(page.title, listOf(page.items[page.mediaItemIndex]) + mix, 0)
    }

    // False until the first batch is ready, so the tapped song's own start does not request a second one.
    override fun hasNextPage(): Boolean = loaded

    override suspend fun nextPage(): List<MediaItem> = nextBatch(emptyList())

    private suspend fun nextBatch(firstSeeds: List<String>): List<MediaItem> = mutex.withLock {
        val library = orEmpty { librarySongs(LIBRARY_POOL) }
        val seeds = (firstSeeds + library.map { it.mediaId } + pageIds.shuffled())
            .filter(NextTrackPolicy::canRequestNextSong)
            .distinct()
            .take(SEEDS)
        val mixes = coroutineScope {
            seeds.map { seed -> async { orEmpty { songMix(seed) } } }.awaitAll()
        }
        var batch = pick(library, mixes)
        if (batch.isEmpty() && served.size > 1) {
            // Everything reachable was already played: allow repeats rather than stopping.
            served.clear()
            batch = pick(library, mixes)
        }
        served += batch.map { it.mediaId }
        batch
    }

    private fun pick(library: List<MediaItem>, mixes: List<List<MediaItem>>): List<MediaItem> {
        val seen = (served + pageIds).toMutableSet()
        return (mixes + listOf(library))
            .flatMap { source -> source.shuffled().filter { seen.add(it.mediaId) }.take(PER_SOURCE) }
            .shuffled()
    }

    private suspend fun orEmpty(load: suspend () -> List<MediaItem>): List<MediaItem> =
        try {
            load()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }

    private companion object {
        const val SEEDS = 3
        const val PER_SOURCE = 8
        const val LIBRARY_POOL = 60
    }
}
