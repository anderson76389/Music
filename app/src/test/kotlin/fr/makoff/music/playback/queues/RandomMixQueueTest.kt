package fr.makoff.music.playback.queues

import androidx.media3.common.MediaItem
import fr.makoff.music.models.MediaMetadata
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RandomMixQueueTest {
    private fun item(id: String) = MediaItem.Builder().setMediaId(id).build()
    private fun items(prefix: String, count: Int) = (1..count).map { item(prefix + "%06d".format(it)) }
    private val List<MediaItem>.ids get() = map { it.mediaId }

    private val page = items("PAGE_", 10)

    private fun queue(
        startIndex: Int = 0,
        library: suspend (Int) -> List<MediaItem> = { emptyList() },
        mix: suspend (String) -> List<MediaItem> = { emptyList() },
    ) = RandomMixQueue(
        MediaMetadata(page[startIndex].mediaId, "Tapped", emptyList(), 180),
        ListQueue("Page", page, startIndex),
        library,
        mix,
    )

    @Test fun tappedSongIsFollowedBySongsFromSeveralSourcesOutsideThePage() = runBlocking {
        val seeds = mutableListOf<String>()
        val library = items("LIBR_", 60).drop(20)
        val queue = queue(
            startIndex = 3,
            library = { library.shuffled() },
            mix = { seed -> synchronized(seeds) { seeds += seed }; page + items("M" + seed.takeLast(4), 20) },
        )
        val status = queue.getInitialStatus()
        assertEquals(0, status.mediaItemIndex)
        assertEquals(page[3].mediaId, status.items.first().mediaId)
        val following = status.items.drop(1).ids
        assertTrue(following.none { it in page.ids })
        assertEquals(following.size, following.toSet().size)
        assertEquals(page[3].mediaId, seeds.first())
        assertEquals(3, seeds.toSet().size)
        assertEquals("Three mixes and the library contribute", 4, following.map { it.take(5) }.toSet().size)
    }

    @Test fun laterPagesNeverRepeatWhatWasServed() = runBlocking {
        val library = items("LIBR_", 30)
        val queue = queue(library = { library.shuffled() })
        assertFalse(queue.hasNextPage())
        val first = queue.getInitialStatus().items.ids
        assertTrue(queue.hasNextPage())
        val second = queue.nextPage().ids
        assertTrue(second.isNotEmpty())
        assertTrue(second.none { it in first })
    }

    @Test fun smallLibraryRepeatsInsteadOfStopping() = runBlocking {
        val library = items("LIBR_", 4)
        val queue = queue(library = { library })
        assertEquals(5, queue.getInitialStatus().items.size)
        assertEquals(library.ids.toSet(), queue.nextPage().ids.toSet())
    }

    @Test fun nothingReachableKeepsThePageQueue() = runBlocking {
        val status = queue(startIndex = 2, mix = { error("offline") }, library = { error("database") }).getInitialStatus()
        assertEquals(page.ids, status.items.ids)
        assertEquals(2, status.mediaItemIndex)
    }
}
