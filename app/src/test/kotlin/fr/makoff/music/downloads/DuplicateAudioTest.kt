package fr.makoff.music.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicateAudioTest {
    private var next = 0

    private fun copy(name: String, title: String = name.substringBeforeLast('.'), artist: String? = "<unknown>", seconds: Double = 200.0,
        size: Long = 4_000_000L + next, modified: Long = 1, use: CopyUse = CopyUse.NONE, document: String? = null) =
        AudioCopy("content://media/external_primary/audio/media/${next++}", name, "Music", title, artist, (seconds * 1000).toLong(),
            size, modified, use, document)

    private fun removed(vararg copies: AudioCopy) = findOldCopies(copies.toList()).map { it.copy.name to it.certain }.toSet()

    @Test fun keepsOnlyTheLatestCopyWhateverItsNameFormatAndAlbum() {
        val oldest = copy("01 - Song.mp3", "Song", "Singer", 200.4, modified = 10)
        val older = copy("Singer - Song (Official Video).mp3", modified = 20)
        val latest = copy("Song.m4a", "Song", "Singer, Guest", modified = 30)
        val found = findOldCopies(listOf(older, latest, oldest))
        assertEquals(setOf(oldest, older), found.map { it.copy }.toSet())
        assertTrue(found.all { it.kept == latest && it.certain })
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
        assertEquals(setOf("b.mp3" to true, "c.mp3" to true, "d.mp3" to true), removed(latest,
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
        assertEquals(setOf("Song.m4a" to true), removed(retagged, played))
        val clip = copy("Song (3).m4a", "Song", "Singer", modified = 5, use = CopyUse.PLAYED)
        assertEquals(setOf("Song.m4a" to true), removed(retagged, played, clip))
    }

    @Test fun ignoresUnreadableEntriesAndDoesNotMixUpNames() {
        assertEquals(emptySet<Any>(), removed(copy("Song.m4a", "Song", "Singer", seconds = 0.0, modified = 99), copy("Song.mp3", "Song", "Singer")))
        assertEquals(emptySet<Any>(), removed(copy("a.m4a", "7 rings", "Singer"), copy("b.m4a", "rings", "Singer")))
        assertEquals(emptySet<Any>(), removed(copy("a.m4a", "???", "Singer"), copy("b.m4a", "!!!", "Singer")))
    }
}
