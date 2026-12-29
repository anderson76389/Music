package fr.makoff.music.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import fr.makoff.music.db.entities.SongEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RandomKnownSongsTest {
    private lateinit var database: InternalDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, InternalDatabase::class.java).build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `only songs the user knows are drawn, and only downloads when offline`() =
        runBlocking {
            withContext(Dispatchers.IO) {
                listOf(
                    SongEntity(id = "unknown", title = "Only cached metadata"),
                    SongEntity(id = "liked", title = "Liked", liked = true),
                    SongEntity(id = "library", title = "Library", inLibrary = LocalDateTime.of(2026, 1, 1, 0, 0)),
                    SongEntity(id = "played", title = "Played", totalPlayTime = 60_000),
                    SongEntity(id = "downloaded", title = "Downloaded", isDownloaded = true),
                    SongEntity(id = "episode", title = "Episode", isEpisode = true, isDownloaded = true, liked = true),
                ).forEach { database.dao.insert(it) }
            }
            suspend fun draw(limit: Int, downloadedOnly: Boolean) =
                database.dao.randomKnownSongs(limit, downloadedOnly).map { it.id }

            assertEquals(setOf("liked", "library", "played", "downloaded"), draw(10, false).toSet())
            assertEquals(2, draw(2, false).size)
            assertEquals(listOf("downloaded"), draw(10, true))
        }
}
