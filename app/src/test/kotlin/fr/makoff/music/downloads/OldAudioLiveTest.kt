package fr.makoff.music.downloads

import fr.makoff.music.innertube.YouTube
import fr.makoff.music.innertube.models.SongItem
import fr.makoff.music.innertube.models.YouTubeLocale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Finds real songs on YouTube Music the way the storage tool does; run by scripts/check_online_services.sh. */
class OldAudioLiveTest {
    private class Wanted(val name: String, val title: String, val artist: String, val seconds: Long, val certain: Boolean, val singer: String = artist)

    @Test fun findsRealSongs() = runBlocking {
        assumeTrue(System.getenv("OLD_AUDIO_LIVE") == "1")
        // The app sets it at startup; a CI machine has no country of its own.
        YouTube.locale = YouTubeLocale(gl = "FR", hl = "fr")
        val songs = listOf(
            Wanted("01 - Get Lucky.mp3", "Get Lucky (feat. Pharrell Williams & Nile Rodgers)", "Daft Punk", 369, true),
            Wanted("Stromae - Alors on danse.mp3", "Stromae - Alors on danse", "<unknown>", 207, false, "Stromae"),
            Wanted("x.mp3", "Rolling in the Deep", "Adele", 228, true),
            Wanted("Rolling in the Deep.mp3", "Rolling in the Deep", "<unknown>", 228, false, "Adele"),
        )
        val failures = songs.mapNotNull { wanted ->
            val file = AudioCopy(wanted.name, wanted.name, "Music", wanted.title, wanted.artist, wanted.seconds * 1000, 4_000_000, 1, fromApp = false)
            val items = YouTube.search(oldAudioQuery(file), YouTube.SearchFilter.FILTER_SONG).getOrThrow().items.filterIsInstance<SongItem>()
            assertTrue("Lengths of ${wanted.title}", items.any { it.duration != null })
            val match = matchOldAudio(OldAudio(file, 128_000), items)
            println("OLD_AUDIO_LIVE ${wanted.name} -> ${match?.song?.title} / ${match?.song?.artists?.map { it.name }} ${match?.kind} " +
                items.take(4).joinToString { "[${it.title} ${it.artists.map { artist -> artist.name }} ${it.duration} ${it.explicit}]" })
            wanted.name.takeIf { match == null || match.song.artists.none { artist -> artist.name == wanted.singer } || (match.kind == MatchKind.SURE) != wanted.certain }
        }
        assertEquals(emptyList<String>(), failures)
        // Leaks and fan uploads, which only exist as videos.
        for ((name, seconds) in listOf("XXXTENTACION - #ImSippinTeaInYoHood.mp3" to 172L, "18 by Kris Wu, Rich Brian, Trippie Redd, Joji.mp3" to 252L)) {
            val file = AudioCopy(name, name, "Music", name.substringBeforeLast('.'), "<unknown>", seconds * 1000, 4_000_000, 1, fromApp = false)
            val match = findOldAudioMatch(OldAudio(file, 128_000)) { video ->
                YouTube.search(oldAudioQuery(file), if (video) YouTube.SearchFilter.FILTER_VIDEO else YouTube.SearchFilter.FILTER_SONG)
                    .map { it.items.filterIsInstance<SongItem>().also { found -> println("OLD_AUDIO_LIVE $name video=$video " +
                        found.take(5).joinToString { "[${it.title} ${it.artists.map { artist -> artist.name }} ${it.duration}]" }) } }
            }.getOrThrow()
            println("OLD_AUDIO_LIVE $name -> ${match?.song?.title} ${match?.song?.duration} ${match?.kind}")
            assertTrue("Nothing found for $name", match != null)
        }
    }
}
