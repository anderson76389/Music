package fr.makoff.music.utils

import fr.makoff.music.innertube.SignedOutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SyncOutboxTest {
    private val stored = mutableMapOf<String, String>()
    private var now = 1_000_000L
    private val outbox = SyncOutbox(
        object : OutboxStorage {
            override fun all() = stored.toMap()
            override fun get(key: String) = stored[key]
            override fun put(key: String, value: String) { stored[key] = value }
            override fun remove(key: String) { stored.remove(key) }
        },
    ) { now }

    @Test
    fun `an unsent choice is kept for its own account only`() {
        outbox.record("a", RemoteChange.SONG_LIKE, "x", "true")
        assertEquals(listOf("x"), outbox.unsent("a").map { it.id })
        assertTrue(outbox.unsent("b").isEmpty())
        assertFalse(outbox.acceptsRemote("a", RemoteChange.SONG_LIKE, "x", remoteEnabled = false))
        assertTrue(outbox.acceptsRemote("b", RemoteChange.SONG_LIKE, "x", remoteEnabled = false))
    }

    @Test
    fun `a newer choice is not marked as sent by the older request`() {
        val like = outbox.record("a", RemoteChange.SONG_LIKE, "x", "true")
        outbox.record("a", RemoteChange.SONG_LIKE, "x", "false")
        outbox.markSent("a", like)
        assertEquals("false", outbox.unsent("a").single().value)
    }

    @Test
    fun `once sent, another client can change a like again`() {
        val like = outbox.record("a", RemoteChange.SONG_LIKE, "x", "true")
        outbox.markSent("a", like)
        assertFalse(outbox.acceptsRemote("a", RemoteChange.SONG_LIKE, "x", remoteEnabled = false))
        now += SyncOutbox.REMOTE_CATCH_UP_MS
        assertTrue(outbox.acceptsRemote("a", RemoteChange.SONG_LIKE, "x", remoteEnabled = false))
    }

    @Test
    fun `a removed playlist stays removed until a list without it is seen`() {
        val change = outbox.record("a", RemoteChange.PLAYLIST, "recap", "false")
        outbox.markSent("a", change)
        now += 100 * SyncOutbox.REMOTE_CATCH_UP_MS
        assertFalse(outbox.acceptsRemote("a", RemoteChange.PLAYLIST, "recap", remoteEnabled = true))
        assertTrue(outbox.acceptsRemote("a", RemoteChange.PLAYLIST, "recap", remoteEnabled = false))
        assertTrue(outbox.acceptsRemote("a", RemoteChange.PLAYLIST, "recap", remoteEnabled = true))
    }

    @Test
    fun `lost connections are retried forever, refusals are not`() {
        outbox.record("a", RemoteChange.SONG_LIKE, "x", "true")
        repeat(20) {
            assertTrue(outbox.markFailed("a", outbox.unsent("a").single(), IOException()))
            assertTrue(outbox.markFailed("a", outbox.unsent("a").single(), SignedOutException()))
        }
        repeat(SyncOutbox.MAX_REFUSALS - 1) {
            assertTrue(outbox.markFailed("a", outbox.unsent("a").single(), IllegalStateException()))
        }
        assertFalse(outbox.markFailed("a", outbox.unsent("a").single(), IllegalStateException()))
        assertNull(outbox.find("a", RemoteChange.SONG_LIKE, "x"))
    }

    @Test
    fun `ids and values may contain the separators`() {
        outbox.record("a", RemoteChange.PLAYLIST_SONG_REMOVE, "list/set", "song|set")
        outbox.record("a", RemoteChange.PLAYLIST_NAME, "list", "Rap | 2026")
        assertEquals(listOf("list/set" to "song|set", "list" to "Rap | 2026"), outbox.unsent("a").map { it.id to it.value })
    }

    @Test
    fun `entries are removed when the list lacks no more than before`() {
        val decision = RemoteListState(missing = 3).resolve(setOf("x"), returned = 33, advertised = 36)
        assertEquals(setOf("x"), decision.removed)
    }

    @Test
    fun `entries YouTube started to hide are kept, also later`() {
        val first = RemoteListState(missing = 0).resolve(setOf("x"), returned = 99, advertised = 100)
        assertTrue(first.removed.isEmpty())
        val restored = RemoteListState.decode(first.next.encode())
        assertTrue(restored.resolve(setOf("x"), returned = 99, advertised = 100).removed.isEmpty())
        assertEquals(setOf("y"), restored.resolve(setOf("x", "y"), returned = 98, advertised = 99).removed)
    }

    @Test
    fun `a list cut by a whole page removes nothing, even twice`() {
        val cut = RemoteListState(missing = 0).resolve(setOf("x"), returned = 100, advertised = 321)
        assertTrue(cut.removed.isEmpty())
        assertTrue(cut.next.resolve(setOf("x", "y"), returned = 100, advertised = 321).removed.isEmpty())
    }

    @Test
    fun `a dataSyncId identifies the channel whatever the cookie`() {
        val first = accountScopedSyncSnapshotFileName("s", "0", "SAPISID=a", "channel-1")
        assertEquals(first, accountScopedSyncSnapshotFileName("s", "1", "SAPISID=b", "channel-1"))
        assertFalse(first == accountScopedSyncSnapshotFileName("s", "0", "SAPISID=a", "channel-2"))
    }
}
