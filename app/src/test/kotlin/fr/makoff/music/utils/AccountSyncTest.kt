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
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
import java.io.IOException
import java.time.LocalDateTime
import java.util.concurrent.CopyOnWriteArrayList

/** Drives the real sync against a stand-in YouTube Music account. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class AccountSyncTest {
    private class Entry(val id: String, val setVideoId: String)
    private class RemotePlaylist(var title: String, val own: Boolean, val songs: MutableList<Entry> = mutableListOf())

    // The account as another YouTube Music client would see it.
    private val likes = CopyOnWriteArrayList<String>()
    private val playlists = LinkedHashMap<String, RemotePlaylist>()
    private val albums = CopyOnWriteArrayList<String>()
    private val artists = CopyOnWriteArrayList<String>()
    private val requests = CopyOnWriteArrayList<String>()
    private var signedOut = false
    private var offline = false
    private var refusedPlaylist = ""
    private var hiddenLikes = 0
    private var ignoreUnlikes = false
    private var added = 0

    private lateinit var internal: InternalDatabase
    private lateinit var database: MusicDatabase
    private lateinit var sync: SyncUtils

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        YouTube.useTransportForTesting(client())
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
        playlists["PLmine"] = RemotePlaylist("Mine", own = true, mutableListOf(Entry(song(3), "s3")))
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
        playlists["PLmine"] = RemotePlaylist("Mine", own = true, mutableListOf(Entry(song(3), "s3"), Entry(song(4), "s4")))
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
        playlists["PLmine"] = RemotePlaylist("Mine", own = true)
        playlists["PLother"] = RemotePlaylist("Other", own = true)
        fullSync()
        deleteLikeTheMenu("PLmine")
        waitUntil { "PLmine" !in playlists }
        fullSync()
        assertNull(playlist("PLmine"))
        assertNotNull(playlist("PLother"))
    }

    @Test
    fun `removing somebody else's playlist takes it out of the library`() = runBlocking {
        playlists["RDrecap"] = RemotePlaylist("2026 Recap", own = false)
        playlists["PLother"] = RemotePlaylist("Other", own = true)
        fullSync()
        deleteLikeTheMenu("RDrecap")
        waitUntil { "RDrecap" !in playlists }
        fullSync()
        assertNull(playlist("RDrecap"))
        assertTrue("like/removelike RDrecap" in requests)
    }

    @Test
    fun `a removed playlist stays out even if YouTube keeps listing it`() = runBlocking {
        playlists["RDrecap"] = RemotePlaylist("2026 Recap", own = false)
        playlists["PLother"] = RemotePlaylist("Other", own = true)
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
        playlists["PLmine"] = RemotePlaylist("Mine", own = true, mutableListOf(Entry(song(1), "s1"), Entry(song(2), "s2")))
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
        playlists["PLbroken"] = RemotePlaylist("Broken", own = false)
        playlists["PLmine"] = RemotePlaylist("Mine", own = true, mutableListOf(Entry(song(1), "s1")))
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

    private fun client() = HttpClient(
        MockEngine { request ->
            if (offline) throw IOException("offline")
            val path = request.url.encodedPath.substringAfter("/v1/")
            val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            val answer = if (path == "browse") {
                if ("VL$refusedPlaylist" == body.getValue("browseId").jsonPrimitive.content) null else browse(body.getValue("browseId").jsonPrimitive.content)
            } else {
                mutate(path, body)
            }
            respond(
                answer ?: "{}",
                if (answer == null) HttpStatusCode.Forbidden else HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType, "application/json"),
            )
        },
    ) {
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true })
        }
        defaultRequest { url("https://music.youtube.com/youtubei/v1/") }
    }

    private fun mutate(path: String, body: JsonObject): String? {
        val target = body["target"]?.jsonObject
        val videoId = target?.get("videoId")?.jsonPrimitive?.content
        val playlistId = (target?.get("playlistId") ?: body["playlistId"])?.jsonPrimitive?.content
        requests += "$path ${videoId ?: playlistId.orEmpty()}".trim()
        when (path) {
            "like/like" -> if (videoId != null) likes.add(0, videoId)
            "like/removelike" ->
                if (videoId != null) likes.remove(videoId)
                else if (playlistId!!.startsWith("OLAK")) albums.remove(playlistId.removePrefix("OLAK"))
                else if (!ignoreUnlikes) playlists.remove(playlistId)
            "playlist/delete" -> if (playlists[playlistId]?.own == true) playlists.remove(playlistId) else return null
            "subscription/subscribe" -> artists += body.getValue("channelIds").jsonArray.map { it.jsonPrimitive.content }
            "browse/edit_playlist" -> {
                val list = playlists.getValue(playlistId!!).songs
                val action = body.getValue("actions").jsonArray.single().jsonObject.mapValues { it.value.jsonPrimitive.content }
                if (action["action"] == "ACTION_ADD_VIDEO") {
                    val entry = Entry(action.getValue("addedVideoId"), "added${++added}")
                    list += entry
                    return """{"status":"STATUS_SUCCEEDED","playlistEditResults":[{"playlistEditVideoAddedResultData":{"videoId":"${entry.id}","setVideoId":"${entry.setVideoId}"}}]}"""
                }
                list.removeAll { it.setVideoId == action["setVideoId"] }
                return """{"status":"STATUS_SUCCEEDED"}"""
            }
        }
        return "{}"
    }

    private fun page(contents: String) =
        """{"responseContext":{"serviceTrackingParams":[{"service":"GFEEDBACK","params":[{"key":"logged_in","value":"${if (signedOut) 0 else 1}"}]}]}$contents}"""

    private fun library(renderer: String) = page(
        ""","contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[$renderer]}}}}]}}""",
    )

    private val thumbnail =
        """{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://example.com/i.jpg","width":60,"height":60}]}}}"""

    private fun browse(browseId: String): String {
        if (signedOut) return page("")
        return when {
            browseId == "VLLM" ->
                tracks("Likes", own = false, likes.map { Entry(it, "like$it") }, likes.size + hiddenLikes)
            browseId == "FEmusic_liked_playlists" -> library(
                """{"gridRenderer":{"items":[${playlists.entries.joinToString(",") { (id, list) ->
                    val menu = if (list.own) ""","menu":{"menuRenderer":{"items":[{"menuNavigationItemRenderer":{"text":{"runs":[]},"icon":{"iconType":"EDIT"},"navigationEndpoint":{}}}]}}""" else ""
                    """{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"${list.title}"}]},"subtitle":{"runs":[{"text":"${list.songs.size} titres"}]},"thumbnailRenderer":$thumbnail,"navigationEndpoint":{"browseEndpoint":{"browseId":"VL$id","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_PLAYLIST"}}}}$menu}}"""
                }}]}}""",
            )
            browseId == "FEmusic_liked_albums" -> library(
                """{"gridRenderer":{"items":[${albums.joinToString(",") {
                    """{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"$it"}]},"subtitle":{"runs":[{"text":"Album"}]},"thumbnailRenderer":$thumbnail,"navigationEndpoint":{"browseEndpoint":{"browseId":"MPRE$it","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ALBUM"}}}},"thumbnailOverlay":{"musicItemThumbnailOverlayRenderer":{"content":{"musicPlayButtonRenderer":{"playNavigationEndpoint":{"watchPlaylistEndpoint":{"playlistId":"OLAK$it"}}}}}}}}"""
                }}]}}""",
            )
            browseId == "FEmusic_library_corpus_artists" -> library(
                """{"musicShelfRenderer":{"contents":[${artists.joinToString(",") { id ->
                    """{"musicResponsiveListItemRenderer":{"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$id"}]}}}],"thumbnail":$thumbnail,"navigationEndpoint":{"browseEndpoint":{"browseId":"$id","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ARTIST"}}}}}}"""
                }}]}}""",
            )
            browseId.startsWith("VL") && browseId.removePrefix("VL") in playlists ->
                playlists.getValue(browseId.removePrefix("VL")).let { tracks(it.title, it.own, it.songs.toList(), it.songs.size) }
            else -> page("")
        }
    }

    private fun tracks(title: String, own: Boolean, songs: List<Entry>, count: Int): String {
        val header =
            """{"musicResponsiveHeaderRenderer":{"title":{"runs":[{"text":"$title"}]},"secondSubtitle":{"runs":[{"text":"$count titres"},{"text":" • "},{"text":"12 heures"}]}}}"""
        val base = if (own) """{"musicEditablePlaylistDetailHeaderRenderer":{"header":$header}}""" else header
        val rows = songs.joinToString(",") {
            """{"musicResponsiveListItemRenderer":{"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"${it.id}"}]}}}],"thumbnail":$thumbnail,"playlistItemData":{"videoId":"${it.id}","playlistSetVideoId":"${it.setVideoId}"}}}"""
        }
        return page(
            ""","contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[$base]}}}}],"secondaryContents":{"sectionListRenderer":{"contents":[{"musicPlaylistShelfRenderer":{"contents":[$rows]}}]}}}}""",
        )
    }
}
