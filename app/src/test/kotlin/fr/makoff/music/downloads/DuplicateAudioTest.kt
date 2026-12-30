package fr.makoff.music.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicateAudioTest {
    private var next = 0

    private fun copy(name: String, title: String = name.substringBeforeLast('.'), artist: String? = "<unknown>", seconds: Double = 200.0,
        size: Long = 4_000_000L + next, modified: Long = 1, use: CopyUse = CopyUse.NONE, document: String? = null,
        folder: String = "Music") =
        AudioCopy("content://media/external_primary/audio/media/${next++}", name, folder, title, artist, (seconds * 1000).toLong(),
            size, modified, use, document)

    private fun removed(vararg copies: AudioCopy) = findOldCopies(copies.toList()).map { it.copy.name to it.certain }.toSet()

    @Test fun keepsTheLatestOfASongSavedAgainInTheSameFolder() {
        val oldest = copy("Song.m4a", "Song", "Singer", modified = 10)
        val older = copy("Song (2).m4a", "Song", "Singer", modified = 20)
        val latest = copy("Song (3).m4a", "Song", "Singer, Guest", modified = 30)
        val found = findOldCopies(listOf(older, latest, oldest))
        assertEquals(setOf(oldest, older), found.map { it.copy }.toSet())
        assertTrue(found.all { it.kept == latest && it.certain })
    }

    @Test fun aSongInTwoPlaylistsIsOnlyASuggestion() {
        val first = copy("Song.m4a", "Song", "Singer", modified = 10, folder = "Playlists/One")
        val firstAgain = copy("Song (2).m4a", "Song", "Singer", modified = 20, folder = "Playlists/One")
        val second = copy("Song.m4a", "Song", "Singer", modified = 30, folder = "Playlists/Two", use = CopyUse.PLAYED)
        assertEquals(setOf(OldCopy(first, firstAgain, true), OldCopy(firstAgain, second, false)),
            findOldCopies(listOf(first, firstAgain, second)).toSet())
        assertEquals(emptyList<OldCopy>(), findOldCopies(listOf(first)))
        assertEquals("From elsewhere", emptyList<OldCopy>(), findOldCopies(listOf(first.copy(fromApp = false), firstAgain)))
    }

    @Test fun nothingNewerLargerOrOfAnotherLengthIsTickedInAdvance() {
        val played = copy("Song.m4a", "Song", "Singer", size = 4_000, modified = 10, use = CopyUse.PLAYED)
        assertEquals(setOf("Song (2).m4a" to false), removed(played, copy("Song (2).m4a", "Song", "Singer", size = 4_000, modified = 20)))
        assertEquals(setOf("Song (2).m4a" to false), removed(played, copy("Song (2).m4a", "Song", "Singer", size = 8_000)))
        assertEquals(setOf("Song (2).m4a" to false), removed(played, copy("Song (2).m4a", "Song", "Singer", 201.0, size = 4_000)))
    }

    @Test fun musicFromElsewhereIsNotTheApps() {
        val root = exportRoot("external_primary:/Music/Metrolist/Playlists/Every song/")!!
        fun mine(folder: String, name: String = "Song (2).m4a", title: String = "Song") =
            isAppExport("external_primary:/$folder/", name, title, setOf(root))
        for (folder in listOf("Playlists/Other", "Albums/Album", "Sélections/Mix", "Audio", "J'aime")) assertTrue(folder, mine("Music/Metrolist/$folder"))
        for (folder in listOf("Download", "Music", "Music/Metrolist", "Music/Other/Audio", "Music/Metrolist/Playlists")) assertFalse(folder, mine(folder))
        assertFalse("Other format", mine("Music/Metrolist/Audio", "Song.mp3"))
        assertFalse("Other name", mine("Music/Metrolist/Audio", "01 - Singer - Song.m4a"))
        assertTrue("No tags", mine("Music/Metrolist/Audio", "Song.aac", "Song"))
        assertTrue(isAppExport("external_primary:/Playlists/Mix/", "\"18\" by.m4a".replace("\"", ""), "\"18\" by", setOf(exportRoot("external_primary:/Audio/")!!)))
    }

    @Test fun leavesOtherVersionsOfASong() {
        val song = copy("Song.m4a", "Song", "Singer", modified = 99)
        for (title in listOf("Song (Live)", "Song (Remix)", "Song - Acoustic", "Song [Sped Up]", "Song (Instrumental)", "Song 2",
            "Song (feat. Guest) [Remix]", "Song feat. Guest - Remix"))
            assertEquals(title, emptySet<Any>(), removed(song, copy("$title.mp3", title, "Singer")))
        assertEquals("Length", emptySet<Any>(), removed(song, copy("Song.mp3", "Song", "Singer", 204.0)))
        assertEquals("Artist", emptySet<Any>(), removed(song, copy("Song.mp3", "Song", "Someone else")))
    }

    @Test fun understandsAccentsFeaturedArtistsAndChannelNames() {
        val latest = copy("a.m4a", "L’été (feat. Zoé)", "Stromae, Zoé", modified = 99)
        assertEquals(setOf("b.mp3" to false, "c.mp3" to false, "d.mp3" to false), removed(latest,
            copy("b.mp3", "L'ete", "STROMAE"), copy("c.mp3", "Stromae - L'été [Clip officiel]", "StromaeVEVO"),
            copy("d.mp3", "L'été ft. Zoé", "Stromae - Topic")))
    }

    @Test fun aMissingArtistIsOnlyASuggestionUnlessTheFilesAreIdentical() {
        val latest = copy("Song.m4a", "Song", "Singer", size = 5_000, modified = 99)
        assertEquals(setOf("Song.aac" to false), removed(latest, copy("Song.aac", seconds = 203.0)))
        assertEquals(setOf("Song (2).aac" to true), removed(copy("Song.aac", size = 7, modified = 99), copy("Song (2).aac", size = 7)))
    }

    @Test fun theFilePlayedByTheAppStaysEvenWithAnOlderDate() {
        val played = copy("Song (2).m4a", "Song", "Singer", modified = 10, use = CopyUse.PLAYED)
        val retagged = copy("Song.m4a", "Song", "Singer", modified = 50)
        assertEquals(setOf("Song.m4a" to false), removed(retagged, played))
        val clip = copy("Song (3).m4a", "Song", "Singer", modified = 5, use = CopyUse.PLAYED)
        assertEquals(setOf("Song.m4a" to false), removed(retagged, played, clip))
    }

    @Test fun ignoresUnreadableEntriesAndDoesNotMixUpNames() {
        assertEquals(emptySet<Any>(), removed(copy("Song.m4a", "Song", "Singer", seconds = 0.0, modified = 99), copy("Song.mp3", "Song", "Singer")))
        assertEquals(emptySet<Any>(), removed(copy("a.m4a", "7 rings", "Singer"), copy("b.m4a", "rings", "Singer")))
        assertEquals(emptySet<Any>(), removed(copy("a.m4a", "???", "Singer"), copy("b.m4a", "!!!", "Singer")))
    }
}
