package fr.makoff.music.downloads

import fr.makoff.music.innertube.YouTube
import fr.makoff.music.innertube.models.SongItem
import fr.makoff.music.innertube.models.YouTubeLocale
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Finds real songs on YouTube Music the way the storage tool does; run by scripts/check_online_services.sh. */
class OldAudioLiveTest {
    private class Wanted(val name: String, val seconds: Int, val title: String, val singer: String, val tagTitle: String? = null, val tagArtist: String = "<unknown>")

    @Test fun findsRealSongs() = runBlocking {
        assumeTrue(System.getenv("OLD_AUDIO_LIVE") == "1")
        // The app sets it at startup; a CI machine has no country of its own.
        YouTube.locale = YouTubeLocale(gl = "FR", hl = "fr")
        val songs = listOf(
            Wanted("01 - Get Lucky.mp3", 369, "Get Lucky", "Daft Punk", "Get Lucky (feat. Pharrell Williams & Nile Rodgers)", "Daft Punk"),
            Wanted("Stromae - Alors on danse.mp3", 207, "Alors on danse", "Stromae"),
            Wanted("x.mp3", 228, "Rolling in the Deep", "Adele", "Rolling in the Deep", "Adele"),
            Wanted("Rolling in the Deep.mp3", 228, "Rolling in the Deep", "Adele"),
            Wanted("juice_wrld_lucid_draems_(Official Music Video)_320kbps.mp3", 240, "Lucid Dreams", "Juice WRLD"),
            Wanted("Lucid Dreams - Juice World.mp3", 240, "Lucid Dreams", "Juice WRLD"),
            Wanted("y2mate.com - XXXTENTACION SAD Official Audio_128k.mp3", 167, "SAD!", "XXXTENTACION"),
            Wanted("xxxtentacion - jocelin flores.mp3", 119, "Jocelyn Flores", "XXXTENTACION"),
            Wanted("XXXTENTACION - 17 - 07 - F**k Love (feat. Trippie Redd).mp3", 146, "Fuck Love", "XXXTENTACION"),
            Wanted("Angele - Tout Oublier ft. Romeo Elvis [CLIP OFFICIEL].mp3", 203, "Tout oublier", "Angèle"),
            Wanted("Joji - Slow Dancing in the Dark (Official Video).mp3", 209, "SLOW DANCING IN THE DARK", "Joji"),
            Wanted("Track 05.mp3", 244, "goosebumps", "Travis Scott", "Goosebumps", "Travi$ Scott"),
            Wanted("XXXTENTACION - #ImSippinTeaInYoHood.mp3", 172, "ImSippinTeaInYoHood", "XXXTENTACION"),
            Wanted("18 by Kris Wu, Rich Brian, Trippie Redd, Joji.mp3", 253, "18", "Kris Wu"),
        )
        val missed = songs.filter { wanted ->
            val stem = wanted.name.substringBeforeLast('.')
            val file = AudioCopy(wanted.name, wanted.name, "Music", wanted.tagTitle ?: stem, wanted.tagArtist, wanted.seconds * 1000L, 4_000_000, 1, fromApp = false)
            val seen = mutableListOf<SongItem>()
            var searches = 0
            val match = findOldAudioMatch(OldAudio(file, 128_000)) { query, video ->
                searches++
                YouTube.search(query, if (video) YouTube.SearchFilter.FILTER_VIDEO else YouTube.SearchFilter.FILTER_SONG)
                    .map { it.items.filterIsInstance<SongItem>().also { found -> seen += found.take(4) } }
            }.getOrThrow()
            delay(200)
            val right = match != null && words(wanted.title).joinToString("").let { it in words(match.song.title).joinToString("") } &&
                (words(match.song.artists.joinToString(" ") { it.name } + " " + match.song.title)).containsAll(words(wanted.singer))
            println("OLD_AUDIO_LIVE ${if (right) "OK" else "MISSED"} ${wanted.name} -> ${match?.song?.title} / ${match?.song?.artists?.map { it.name }} " +
                "${match?.song?.duration} ${match?.kind} after $searches search(es)" + if (right) "" else " " +
                seen.joinToString { "[${it.title} ${it.artists.map { artist -> artist.name }} ${it.duration}]" })
            !right
        }
        assertTrue("Not found: ${missed.map { it.name }}", missed.isEmpty())
    }
}
