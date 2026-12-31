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
        matchOldAudio(OldAudio(file, bitrate), songs.toList(), video)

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
        assertEquals("Drake One Dance", oldAudioQuery(file("Drake One Dance (Official Audio) [320kbps].mp3")))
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
        suspend fun find(file: AudioCopy, vararg videos: SongItem) = findOldAudioMatch(OldAudio(file, 128_000)) { video ->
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
        assertEquals("Singer Song", oldAudioQuery(file("x.mp3", "Song", "Singer")))
        assertEquals("Singer - Song", oldAudioQuery(file("03 - Singer - Song (2).mp3")))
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
