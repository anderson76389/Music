package fr.makoff.music.utils

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import fr.makoff.music.constants.DataSyncIdKey
import fr.makoff.music.constants.InnerTubeAuthUserKey
import fr.makoff.music.constants.InnerTubeCookieKey
import fr.makoff.music.db.InternalDatabase
import fr.makoff.music.db.MusicDatabase
import fr.makoff.music.db.entities.AlbumEntity
import fr.makoff.music.db.entities.ArtistEntity
import fr.makoff.music.db.entities.PlaylistEntity
import fr.makoff.music.db.entities.SongEntity
import fr.makoff.music.innertube.YouTube
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDateTime

/** Drives the real sync against a stand-in YouTube Music account. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class AccountSyncTest {
    private val remote = FakeYouTubeMusic()

    // The account as another YouTube Music client would see it.
    private val likes = remote.main.likes
    private val playlists = remote.main.playlists
    private val albums = remote.main.albums
    private val artists = remote.main.artists
    private val requests = remote.requests
    private var signedOut by remote::signedOut
    private var offline by remote::offline
    private var refusedPlaylist by remote::refusedPlaylist
    private var hiddenLikes by remote::hiddenLikes
    private var ignoreUnlikes by remote::ignoreUnlikes

    private lateinit var internal: InternalDatabase
    private lateinit var database: MusicDatabase
    private lateinit var sync: SyncUtils

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        YouTube.useTransportForTesting(remote.client())
        YouTube.cookie = "SAPISID=test"
        YouTube.dataSyncId = "channel"
        YouTube.authUser = "0"
        context.dataStore.edit {
            it[InnerTubeCookieKey] = "SAPISID=test"
            it[DataSyncIdKey] = "channel"
            it[InnerTubeAuthUserKey] = "0"
        }
        internal = Room.inMemoryDatabaseBuilder(context, InternalDatabase::class.java).allowMainThreadQueries().build()
        database = MusicDatabase(internal)
        sync = SyncUtils(context, database)
    }

    @After
    fun tearDown() {
        internal.close()
    }

    @Test
    fun `an expired session erases nothing`() = runBlocking {
        likes += listOf(song(1), song(2))
        playlists["PLmine"] = FakeYouTubeMusic.Playlist("Mine", own = true, mutableListOf(FakeYouTubeMusic.Entry(song(3), "s3")))
        artists += "UCartist"
        fullSync()
        assertEquals(2, database.likedSongIds().size)
        assertEquals(1, database.bookmarkedArtistEntitiesByNameAsc().size)

        signedOut = true
        fullSync()

        assertEquals(2, database.likedSongIds().size)
        assertEquals(1, database.bookmarkedArtistEntitiesByNameAsc().size)
        assertNotNull(playlist("PLmine")?.bookmarkedAt)
        assertEquals(listOf(song(3)), songsOf("PLmine"))
        assertTrue(sync.sessionExpired.value)
    }

    @Test
    fun `changes made in another client arrive here`() = runBlocking {
        likes += listOf(song(1), song(2))
        artists += listOf("UCone", "UCtwo")
        playlists["PLmine"] = FakeYouTubeMusic.Playlist("Mine", own = true, mutableListOf(FakeYouTubeMusic.Entry(song(3), "s3"), FakeYouTubeMusic.Entry(song(4), "s4")))
        fullSync()

        likes.remove(song(1)); likes.add(0, song(5))
        artists.remove("UCone")
        playlists.getValue("PLmine").songs.removeAt(0)
        fullSync()

        assertEquals(setOf(song(2), song(5)), database.likedSongIds().toSet())
        assertEquals(listOf("UCtwo"), database.bookmarkedArtistEntitiesByNameAsc().map { it.id })
        assertEquals(listOf(song(4)), songsOf("PLmine"))
    }

    @Test
    fun `an unlike elsewhere still arrives when YouTube hides some liked songs`() = runBlocking {
        hiddenLikes = 3
        likes += listOf(song(1), song(2))
        fullSync()
        likes.remove(song(1))
        fullSync()
        assertEquals(listOf(song(2)), database.likedSongIds())
    }

    @Test
    fun `a like that YouTube starts hiding is kept`() = runBlocking {
        likes += listOf(song(1), song(2))
        fullSync()
        likes.remove(song(1)); hiddenLikes = 1
        fullSync()
        fullSync()
        assertEquals(setOf(song(1), song(2)), database.likedSongIds().toSet())
    }

    @Test
    fun `an unlike made offline is sent later and does not come back`() = runBlocking {
        likes += listOf(song(1), song(2))
        fullSync()

        offline = true
        unlike(song(1))
        delay(300)
        assertTrue(song(1) in likes)

        offline = false
        fullSync()
        assertEquals(listOf(song(2)), likes.toList())
        assertEquals(listOf(song(2)), database.likedSongIds())
    }

    @Test
    fun `an unlike reaches the account at once and survives a late list`() = runBlocking {
        likes += listOf(song(1), song(2))
        fullSync()
        unlike(song(1))
        waitUntil { song(1) !in likes }
        likes.add(song(1)) // YouTube's list is not up to date yet.
        fullSync()
        assertEquals(listOf(song(2)), database.likedSongIds())
    }

    @Test
    fun `deleting my playlist deletes it on the account`() = runBlocking {
        playlists["PLmine"] = FakeYouTubeMusic.Playlist("Mine", own = true)
        playlists["PLother"] = FakeYouTubeMusic.Playlist("Other", own = true)
        fullSync()
        deleteLikeTheMenu("PLmine")
        waitUntil { "PLmine" !in playlists }
        fullSync()
        assertNull(playlist("PLmine"))
        assertNotNull(playlist("PLother"))
    }

    @Test
    fun `removing somebody else's playlist takes it out of the library`() = runBlocking {
        playlists["RDrecap"] = FakeYouTubeMusic.Playlist("2026 Recap", own = false)
        playlists["PLother"] = FakeYouTubeMusic.Playlist("Other", own = true)
        fullSync()
        deleteLikeTheMenu("RDrecap")
        waitUntil { "RDrecap" !in playlists }
        fullSync()
        assertNull(playlist("RDrecap"))
        assertTrue("like/removelike RDrecap" in requests)
    }

    @Test
    fun `a removed playlist stays out even if YouTube keeps listing it`() = runBlocking {
        playlists["RDrecap"] = FakeYouTubeMusic.Playlist("2026 Recap", own = false)
        playlists["PLother"] = FakeYouTubeMusic.Playlist("Other", own = true)
        fullSync()
        ignoreUnlikes = true
        deleteLikeTheMenu("RDrecap")
        waitUntil { "like/removelike RDrecap" in requests }
        fullSync()
        fullSync()
        assertNull(playlist("RDrecap"))
        assertTrue("RDrecap" in sync.removedPlaylistIds())
    }

    @Test
    fun `removing an album takes it out of the account and it stays out`() = runBlocking {
        listOf("one", "two").forEach {
            albums += it
            database.insert(AlbumEntity(id = "MPRE$it", playlistId = "OLAK$it", title = it, songCount = 1, duration = 1))
        }
        fullSync()
        assertEquals(setOf("MPREone", "MPREtwo"), savedAlbums())

        database.update(database.albumEntity("MPREone")!!.localToggleLike())
        sync.bookmarkAlbum("MPREone", false)
        waitUntil { "one" !in albums }
        albums += "one" // YouTube's list is not up to date yet.
        fullSync()
        assertEquals(setOf("MPREtwo"), savedAlbums())

        albums.remove("one")
        fullSync()
        albums += "one" // Saved again in another client.
        fullSync()
        assertEquals(setOf("MPREone", "MPREtwo"), savedAlbums())
    }

    @Test
    fun `an album removed elsewhere leaves the library here`() = runBlocking {
        listOf("one", "two").forEach {
            albums += it
            database.insert(AlbumEntity(id = "MPRE$it", playlistId = "OLAK$it", title = it, songCount = 1, duration = 1))
        }
        fullSync()
        albums.remove("one")
        fullSync()
        assertEquals(setOf("MPREtwo"), savedAlbums())
    }

    @Test
    fun `songs added and removed offline reach my playlist once`() = runBlocking {
        playlists["PLmine"] = FakeYouTubeMusic.Playlist("Mine", own = true, mutableListOf(FakeYouTubeMusic.Entry(song(1), "s1"), FakeYouTubeMusic.Entry(song(2), "s2")))
        fullSync()
        offline = true
        val local = playlist("PLmine")!!
        database.insert(SongEntity(id = song(3), title = "New"))
        database.addSongsToPlaylist(database.playlistBlocking(local.id)!!, listOf(song(3) to null))
        sync.scheduleAddToPlaylist("PLmine", local.id, listOf(song(3)))
        database.playlistSongMaps(local.id, 0).first { it.songId == song(1) }.let(database::delete)
        sync.removeFromPlaylist("PLmine", song(1), "s1")
        delay(300)

        offline = false
        fullSync()
        waitUntil { playlists.getValue("PLmine").songs.map { it.id } == listOf(song(2), song(3)) }
        fullSync()
        assertEquals(listOf(song(2), song(3)), playlists.getValue("PLmine").songs.map { it.id })
        assertEquals(listOf(song(2), song(3)), songsOf("PLmine"))
    }

    @Test
    fun `a playlist YouTube refuses does not keep the sync from finishing`() = runBlocking {
        playlists["PLbroken"] = FakeYouTubeMusic.Playlist("Broken", own = false)
        playlists["PLmine"] = FakeYouTubeMusic.Playlist("Mine", own = true, mutableListOf(FakeYouTubeMusic.Entry(song(1), "s1")))
        refusedPlaylist = "PLbroken"
        fullSync()
        assertEquals(listOf(song(1)), songsOf("PLmine"))
        assertEquals(1, finishedSyncs())
    }

    @Test
    fun `an expired session leaves the sync unfinished`() = runBlocking {
        signedOut = true
        fullSync()
        assertEquals(0, finishedSyncs())
    }

    @Test
    fun `nothing syncs while another channel is only being previewed`() = runBlocking {
        likes += song(1)
        YouTube.dataSyncId = "other-channel"
        fullSync()
        assertTrue(database.likedSongIds().isEmpty())
        YouTube.dataSyncId = "channel"
        fullSync()
        assertEquals(listOf(song(1)), database.likedSongIds())
    }

    @Test
    fun `a library of several pages arrives whole`() = runBlocking {
        remote.pageSize = 100
        likes += (1..350).map(::song)
        artists += (1..120).map { "UC$it" }
        playlists["PLmine"] = FakeYouTubeMusic.Playlist(
            "Mine", own = true, (1..250).mapTo(mutableListOf()) { FakeYouTubeMusic.Entry(song(it), "s$it") },
        )
        fullSync()
        assertEquals(likes.toSet(), database.likedSongIds().toSet())
        assertEquals(120, database.bookmarkedArtistEntitiesByNameAsc().size)
        assertEquals((1..250).map(::song), songsOf("PLmine"))
    }

    @Test
    fun `a page lost on the way erases nothing`() = runBlocking {
        remote.pageSize = 100
        likes += (1..350).map(::song)
        artists += (1..120).map { "UC$it" }
        playlists["PLmine"] = FakeYouTubeMusic.Playlist(
            "Mine", own = true, (1..250).mapTo(mutableListOf()) { FakeYouTubeMusic.Entry(song(it), "s$it") },
        )
        fullSync()
        for (lost in FakeYouTubeMusic.LostPage.entries) {
            remote.lostPage = lost
            fullSync()
            assertEquals("$lost", 350, database.likedSongIds().size)
            assertEquals("$lost", 120, database.bookmarkedArtistEntitiesByNameAsc().size)
            assertEquals("$lost", 250, songsOf("PLmine").size)
        }
    }

    @Test
    fun `each channel keeps its own library`() = runBlocking {
        val other = remote.other
        likes += listOf(song(1), song(2))
        artists += "UCmain"
        playlists["PLmain"] = FakeYouTubeMusic.Playlist("Main", own = true, mutableListOf(FakeYouTubeMusic.Entry(song(3), "s3")))
        other.likes += song(9)
        other.artists += "UCother"
        other.playlists["PLother"] = FakeYouTubeMusic.Playlist("Other", own = true)
        database.insert(SongEntity(id = "LOCAL", title = "Only here", liked = true, likedDate = LocalDateTime.now()))
        database.insert(PlaylistEntity(name = "Only here", bookmarkedAt = LocalDateTime.now()))
        fullSync()

        switchTo("other")
        fullSync()
        assertEquals(setOf(song(9), "LOCAL"), database.likedSongIds().toSet())
        assertEquals(listOf("UCother"), database.bookmarkedArtistEntitiesByNameAsc().map { it.id })
        assertEquals(setOf("Other", "Only here"), savedPlaylistNames())

        switchTo("channel")
        fullSync()
        assertEquals(setOf(song(1), song(2), "LOCAL"), database.likedSongIds().toSet())
        assertEquals(listOf("UCmain"), database.bookmarkedArtistEntitiesByNameAsc().map { it.id })
        assertEquals(setOf("Main", "Only here"), savedPlaylistNames())
        assertEquals(listOf(song(3)), songsOf("PLmain"))

        assertEquals("Nothing is removed on YouTube", listOf(song(1), song(2)), likes.toList())
        assertEquals(listOf(song(9)), other.likes.toList())
        assertEquals(emptyList<String>(), requests.filterNot { it.startsWith("browse") })
    }

    @Test
    fun `a like made offline waits for its own channel`() = runBlocking {
        likes += song(1)
        fullSync()
        offline = true
        database.insert(SongEntity(id = song(2), title = "New"))
        unlike(song(2)) // Toggles: this one becomes liked.
        delay(300)
        offline = false

        switchTo("other")
        fullSync()
        assertTrue(remote.other.likes.isEmpty())
        assertTrue(database.likedSongIds().isEmpty())

        switchTo("channel")
        fullSync()
        assertEquals(setOf(song(1), song(2)), likes.toSet())
        assertEquals(setOf(song(1), song(2)), database.likedSongIds().toSet())
    }

    @Test
    fun `the first part of a dataSyncId names the channel`() {
        assertEquals("user", normalizeDataSyncId("user||"))
        assertEquals("channel", normalizeDataSyncId("channel||user"))
        assertEquals("channel", normalizeDataSyncId("channel"))
        assertNull(normalizeDataSyncId(null))
    }

    @Test
    fun `an artist followed offline is followed on the account`() = runBlocking {
        artists += "UCone"
        fullSync()
        offline = true
        database.insert(ArtistEntity(id = "UCtwo", name = "Two", bookmarkedAt = LocalDateTime.now()))
        sync.subscribeArtist("UCtwo", true)
        delay(300)
        offline = false
        fullSync()
        assertEquals(setOf("UCone", "UCtwo"), artists.toSet())
        assertEquals(2, database.bookmarkedArtistEntitiesByNameAsc().size)
    }

    private fun song(number: Int) = "song%07d".format(number)

    /** What choosing another channel does, up to the restart. */
    private suspend fun switchTo(channel: String) {
        sync.leaveChannel(YouTube.authUser, YouTube.cookie.orEmpty(), YouTube.dataSyncId.orEmpty())
        ApplicationProvider.getApplicationContext<Context>().dataStore.edit { it[DataSyncIdKey] = channel }
        YouTube.dataSyncId = channel
    }

    private suspend fun savedPlaylistNames() =
        database.playlistEntitiesByNameAsc().filter { it.bookmarkedAt != null }.map { it.name }.toSet()

    private fun finishedSyncs() = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("ytm_account_sync_epochs", Context.MODE_PRIVATE).all.size

    private suspend fun savedAlbums() = database.likedAlbumEntitiesByNameAsc().map { it.id }.toSet()

    private suspend fun fullSync() = sync.performFullSyncSuspend()

    private suspend fun playlist(browseId: String): PlaylistEntity? =
        database.playlistEntitiesByNameAsc().find { it.browseId == browseId }

    private suspend fun songsOf(browseId: String) =
        database.playlistSongMaps(playlist(browseId)!!.id, 0).map { it.songId }

    private suspend fun unlike(id: String) {
        val toggled = database.songEntity(id)!!.toggleLike()
        database.update(toggled)
        sync.likeSong(toggled)
    }

    private suspend fun deleteLikeTheMenu(browseId: String) {
        database.delete(playlist(browseId)!!)
        sync.deletePlaylist(browseId)
    }

    private suspend fun waitUntil(condition: () -> Boolean) = withContext(Dispatchers.Default) {
        repeat(200) {
            if (condition()) return@withContext
            delay(25)
        }
        throw AssertionError("Not reached; requests: $requests")
    }
}
