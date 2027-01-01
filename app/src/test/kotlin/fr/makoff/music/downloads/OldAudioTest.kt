package fr.makoff.music.downloads

import fr.makoff.music.innertube.models.Artist
import fr.makoff.music.innertube.models.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OldAudioTest {
    private var next = 0

    private fun file(name: String, title: String = name.substringBeforeLast('.'), artist: String? = "<unknown>", seconds: Double = 200.0,
        modified: Long = 1, fromApp: Boolean = false) =
        AudioCopy("content://media/external_primary/audio/media/${next++}", name, "Music", title, artist, (seconds * 1000).toLong(),
            4_000_000L, modified, fromApp = fromApp)

    private fun song(title: String, artist: String, seconds: Int? = 200, explicit: Boolean = false, id: String = "video%06d".format(next++)) =
        SongItem(id = id, title = title, artists = listOf(Artist(artist, null)), duration = seconds, thumbnail = "", explicit = explicit)

    private fun offered(vararg copies: AudioCopy) = findOldAudio(copies.toList()).map { it.name }.toSet()

    private fun match(file: AudioCopy, vararg songs: SongItem, bitrate: Int = 128_000, video: Boolean = false) =
        matchOldAudio(OldAudio(file, bitrate), if (video) emptyList() else songs.toList(), if (video) songs.toList() else emptyList())

    @Test fun offersOnlyForeignSongsWithoutNewerCopy() {
        assertEquals(setOf("alone.mp3", "newer.mp3"), offered(
            file("alone.mp3", "Alone", "Singer"),
            file("played.m4a", "Played", "Singer", fromApp = true),
            file("double.mp3", "Played", "Singer", modified = 99),
            file("older.mp3", "Twice", "Singer", modified = 5), file("newer.mp3", "Twice", "Singer", modified = 9),
            file("ringtone.mp3", "Ringtone", "Singer", seconds = 12.0),
        ))
    }

    @Test fun ticksOnlyTheSameRecording() {
        val old = file("Song.mp3", "Song", "Singer")
        val good = song("Song (feat. Guest)", "Singer", 201)
        val found = match(old, song("Song (Live)", "Singer"), song("Song", "Another"), song("Song", "Singer", 230), song("Song", "Singer", null), good)
        assertEquals(good, found?.song)
        assertEquals(MatchKind.SURE, found?.kind)
        assertNull(match(old, song("Other", "Singer"), song("Song (Remix)", "Another"), song("Song (Remix)", "Singer", 240)))
        assertNull("No artist", match(old, song("Song", "")))
    }

    @Test fun recognisesNamesWrittenByOtherTools() {
        val song = song("One Dance (feat. Wizkid & Kyla)", "Drake", 174)
        for (name in listOf("Drake One Dance (Official Audio)_320kbps.mp3", "y2mate.com - Drake One Dance_128k.mp3", "ONE DANCE by DRAKE [MP3_160K].mp3"))
            assertEquals(name, MatchKind.SURE, match(file(name, seconds = 173.5), song)?.kind)
        assertNull("Version", match(file("Drake One Dance slowed.mp3", seconds = 173.5), song))
        assertNull("Length", match(file("Drake One Dance_320kbps.mp3", seconds = 190.0), song))
        assertNull("Artist", match(file("Someone One Dance hits.mp3", seconds = 173.5), song))
        assertNull("Title", match(file("Drake Other_320kbps.mp3", seconds = 173.5), song))
        assertNull("Only the artist's name", match(file("Drake Other_320kbps.mp3", seconds = 173.5), song("Drake", "Drake", 174)))
        assertEquals("Drake One Dance", SongClues(file("Drake One Dance (Official Audio) [320kbps].mp3")).queries().first())
    }

    @Test fun asksTheUserWhenUnsure() {
        val song = song("Song", "Singer")
        assertEquals(MatchKind.CHECK, match(file("Song.mp3"), song)?.kind)
        assertEquals(MatchKind.CHECK, match(file("Singer - Song.mp3"), song("Song (Radio Edit)", "Singer"))?.kind)
        assertEquals(MatchKind.SURE, match(file("Singer - Song.mp3"), song)?.kind)
        assertEquals(MatchKind.CHECK, match(file("Song.mp3", "Song", "Singer"), song, video = true)?.kind)
        assertEquals(MatchKind.CHECK, match(file("Song.mp3", "Song", "Singer"), song, song("Song", "Singer", explicit = true))?.kind)
    }

    @Test fun showsTheClosestUploadForLeaksAndFanVideos() = kotlinx.coroutines.runBlocking {
        suspend fun find(file: AudioCopy, vararg videos: SongItem) = findOldAudioMatch(OldAudio(file, 128_000)) { _, video ->
            Result.success(if (video) videos.toList() else listOf(song("Something else", "Nobody")))
        }.getOrThrow()
        val leak = file("ImSippinTeaInYoHood.mp3", "#ImSippinTeaInYoHood", "XXXTENTACION", 161.0)
        val upload = song("XXXTENTACION - #ImSippinTeaInYoHood (Audio)", "Some fan", 166)
        assertEquals(upload, find(leak, song("ImSippinTeaInYoHood", "Another", 161), upload)?.song)
        assertEquals(MatchKind.CHECK, find(leak, upload)?.kind)
        val nobody = song("Rare snippet nobody released", "", 90)
        assertEquals(nobody, find(file("Rare snippet nobody released.mp3", seconds = 90.0), nobody)?.song)
        assertNull("Version", find(leak, song("XXXTENTACION - #ImSippinTeaInYoHood (Slowed)", "Some fan", 166)))
        assertNull("Length", find(leak, song("XXXTENTACION - #ImSippinTeaInYoHood", "Some fan", 190)))
        assertNull("Title", find(leak, song("XXXTENTACION - Look At Me", "Some fan", 161)))
    }

    private fun kinds(song: SongItem, vararg files: AudioCopy) = files.associate { "${it.artist}/${it.title}/${it.name}" to match(it, song)?.kind }

    private fun assertAll(kind: MatchKind?, song: SongItem, vararg files: AudioCopy) =
        assertEquals(emptyMap<String, MatchKind?>(), kinds(song, *files).filterValues { it != kind })

    @Test fun readsNamesLikeAPersonWould() {
        assertAll(MatchKind.SURE, song("Lucid Dreams", "Juice WRLD", 240, explicit = true),
            file("Juice WRLD - Lucid Dreams.mp3", seconds = 239.6), file("Lucid Dreams - Juice WRLD.mp3", seconds = 239.6),
            file("juice_wrld_-_lucid_dreams_(official_video).mp3", seconds = 240.0), file("JuiceWRLD - LucidDreams.mp3", seconds = 240.0),
            file("Juice Wrld – Lucid Dream.mp3", seconds = 240.0), file("Juice World - Lucid Dreams.mp3", seconds = 240.0),
            file("Juice WRLD - Goodbye & Good Riddance - 03 - Lucid Dreams.mp3", seconds = 240.0), file("03. Lucid Draems.mp3", "Lucid Draems", "Juice WRLD", 240.0),
            file("Track 03.mp3", "Lucid Dreams", "Juice WRLD", 241.0), file("Juice WRLD - Lucid Dreams.mp3", "Track 3", "Unknown Artist", 240.0),
            file("Juice WRLD - Lucid Dreams (Dir. by Cole Bennett) [Official Video].mp3".replace(" (Dir. by Cole Bennett)", ""), seconds = 240.0),
            file("x.mp3", "Juice WRLD - Lucid Dreams (Lyrics)", "Some uploader", 240.0), file("Lucid Dreams [prod. Nick Mira].mp3", "Lucid Dreams [prod. Nick Mira]", "Juice WRLD", 240.0))
        assertAll(MatchKind.SURE, song("RIP Roach (feat. Ski Mask The Slump God)", "XXXTENTACION", 171),
            file("XXXTENTACION & $" + "ki Mask the Slump God - RIP Roach.mp3", seconds = 171.0), file("RIP ROACH.mp3", "RIP ROACH ft. $" + "ki Mask", "xxxtentacion", 171.0))
        assertAll(MatchKind.SURE, song("Tout oublier (feat. Roméo Elvis)", "Angèle", 203),
            file("Angele - Tout Oublier ft. Romeo Elvis [CLIP OFFICIEL].mp3", seconds = 203.0), file("Angèle feat. Roméo Elvis - Tout oublier.mp3", seconds = 203.0))
        assertAll(MatchKind.SURE, song("Goosebumps", "Travis Scott", 244), file("goosebumps.mp3", "goosebumps", "Travi$ Scott", 244.0))
        assertAll(MatchKind.SURE, song("Fuck Love (feat. Trippie Redd)", "XXXTENTACION", 146), file("F**k Love.mp3", "F**k Love", "XXXTENTACION", 146.0))
        assertAll(MatchKind.SURE, song("Metallica", "Metallica", 200), file("Metallica - Metallica.mp3"))
        assertAll(MatchKind.SURE, song("Part II (On the Run)", "JAY-Z", 200), file("Jay-Z - Part 2 (On The Run).mp3"))
        assertAll(MatchKind.SURE, song("Music", "Madonna", 200), file("x.mp3", "Music", "Madonna"))
        assertAll(MatchKind.SURE, song("Any words at all", "Nobody", 203, id = "ki0Ocze98U8"), file("whatever [ki0Ocze98U8].mp3"), file("whatever-ki0Ocze98U8.mp3"))
    }

    @Test fun prefersTheOfficialAndBestKnownRecording() {
        val adele = song("Rolling in the Deep", "Adele", 229)
        val cover = song("Rolling in the Deep", "Vázquez Sounds", 228)
        val old = OldAudio(file("Rolling in the Deep.mp3", seconds = 228.0), 128_000)
        assertEquals(adele, matchOldAudio(old, listOf(adele, song("Other", "Nobody"), cover), listOf(song("Rolling in the Deep", "Fan", 228)))?.song)
        val edit = song("Alors on danse (Radio Edit)", "Stromae", 208)
        val fan = song("Stromae - Alors on danse (Official Video)", "ROAD RHYTHM", 208)
        assertEquals(OldAudioMatch(old, edit, MatchKind.CHECK),
            matchOldAudio(old.copy(file = file("Stromae - Alors on danse.mp3", seconds = 207.0)), listOf(edit), listOf(fan))?.copy(old = old))
        assertAll(MatchKind.SURE, song("Fuck Love", "XXXTENTACION", 147), file("XXXTENTACION - 17 - 07 - F**k Love (feat. Trippie Redd).mp3", seconds = 146.0))
    }

    @Test fun neverTakesAnotherSongForTheRightOne() {
        assertAll(null, song("Lucid Dreams", "Juice WRLD", 200), file("Juice WRLD - Lucid Dreams (Slowed).mp3"), file("Juice WRLD - Lucid Dreams (Live).mp3"),
            file("Juice WRLD - Lucid Dreams 2.mp3"), file("Juice WRLD - Robbery.mp3"), file("Juice WRLD.mp3"), file("Lucid Dreams.mp3", "Lucid Dreams", "Nirvana"),
            file("Juice WRLD - Lucid Dreams.mp3", seconds = 220.0), file("Dreams.mp3"), file("Juice WRLD - All Girls Are The Same.mp3"))
        assertAll(null, song("Song (Remix)", "Singer"), file("Singer - Song.mp3"))
        assertAll(null, song("Part 1", "Singer"), file("Singer - Part 2.mp3"))
        assertAll(null, song("Bad", "Singer"), file("Singer - Sad.mp3"), file("Singer - Bed.mp3"))
        assertAll(null, song("Hate", "Singer"), file("Singer - Date.mp3"))
        assertAll(MatchKind.CHECK, song("Lucid Dreams", "Juice WRLD", 200), file("Lucid Dreams.mp3"), file("Juice WRLD - Lucid Dreams.mp3", seconds = 207.0))
    }

    @Test fun triesOtherSearchesThenListens() = kotlinx.coroutines.runBlocking {
        val right = song("Lucid Dreams", "Juice WRLD", 240)
        val asked = mutableListOf<String>()
        suspend fun find(file: AudioCopy, heard: HeardSong?, answer: (String) -> List<SongItem>) = findOldAudioMatch(OldAudio(file, 128_000), { asked += "listen"; heard }) { query, video ->
            asked += query
            Result.success(if (video) emptyList() else answer(query))
        }.getOrThrow()
        val voice = find(file("AUD-20230512-WA0003.mp3", seconds = 240.0), HeardSong("Lucid Dreams", "Juice WRLD")) { if (it == "Juice WRLD Lucid Dreams") listOf(right) else emptyList() }
        assertEquals(listOf("listen", "Juice WRLD Lucid Dreams"), asked)
        assertEquals(OldAudioMatch(voice!!.old, right, MatchKind.SURE, heard = true), voice)
        assertEquals("AUD-20230512-WA0003.mp3", voice.old.file.name)
        asked.clear()
        val named = find(file("Juice WRLD - Lucid Dreams.mp3", "Lucid Dreams (feat. Nobody)", "Juice WRLD, Friend, Other", 240.0), null) { if (words(it).size == 4) listOf(right) else emptyList() }
        assertEquals(MatchKind.SURE, named?.kind)
        assertFalse("listen" in asked)
        assertNull("Slowed", find(file("lucid slowed.mp3", seconds = 240.0), HeardSong("Lucid Dreams", "Juice WRLD")) { listOf(right) })
        assertTrue(findOldAudioMatch(OldAudio(file("Singer - Song.mp3"), 1)) { _, _ -> Result.failure(java.io.IOException()) }.isFailure)
    }

    @Test fun offersFormerFormatsTheAppForgot() {
        assertEquals(setOf("raw.aac"), offered(file("raw.aac", fromApp = true), file("known.aac", fromApp = true).copy(use = CopyUse.PLAYED),
            file("good.m4a", fromApp = true)))
        assertEquals(OldAudioCount(3, 1, 1), countOldAudio(listOf(file("a.m4a", fromApp = true), file("b.mp3"), file("b.mp3")), 1))
    }

    @Test fun neverTicksFilesThatSoundBetter() {
        val song = song("Song", "Singer")
        assertEquals(MatchKind.BETTER, match(file("Song.flac", "Song", "Singer"), song, bitrate = 0)?.kind)
        assertEquals(MatchKind.BETTER, match(file("Song.mp3", "Song", "Singer"), song, bitrate = 320_000)?.kind)
        assertEquals(MatchKind.SURE, match(file("Song.mp3", "Song", "Singer"), song, bitrate = 0)?.kind)
    }

    @Test fun searchesWithTagsOrACleanFileName() {
        fun queries(file: AudioCopy) = SongClues(file).queries()
        assertEquals("Singer Song", queries(file("x.mp3", "Song", "Singer")).first())
        assertEquals("Singer - Song", queries(file("03 - Singer - Song (2).mp3")).first())
        assertEquals(listOf("Singer, Guest Song (feat. Other) [Remix]", "Singer Song"),
            queries(file("Track 07.mp3", "Song (feat. Other) [Remix]", "Singer, Guest")))
        assertEquals(emptyList<String>(), queries(file("AUD-20230512-WA0003.mp3")))
    }

    @Test fun remembersTheExactFileToReplace() {
        val old = file("Song.mp3")
        val pending = PendingReplacement("abcdefghijk", old.size, old.modified, old.uri)
        assertEquals(pending, PendingReplacement.parse(pending.encode()))
        assertTrue(pending.isStill(old))
        assertFalse(pending.isStill(old.copy(size = 1)))
        assertFalse(pending.isStill(old.copy(use = CopyUse.PLAYED)))
        assertNull(PendingReplacement.parse("broken"))
    }
}
