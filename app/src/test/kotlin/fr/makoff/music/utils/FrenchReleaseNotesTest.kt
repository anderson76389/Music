package fr.makoff.music.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrenchReleaseNotesTest {
    private val body =
        "## Apple Music pour Android\n\nIntro\n## Modifications de cette version\n\n" +
            "- start explicit songs quickly\n\nSources : `abc`\n"

    @Test
    fun englishNotesAreReplacedAndTheRestIsKept() {
        val translated = FrenchReleaseNotes.translate("v13.7.0.171", body)

        assertFalse(translated.contains("start explicit"))
        assertTrue(translated.startsWith("## Apple Music pour Android\n\nIntro\n"))
        assertTrue(translated.endsWith("\nSources : `abc`\n"))
        assertEquals(
            listOf("Lecture : les titres explicites démarrent plus vite et l’application reste réactive au toucher."),
            ReleaseNotesFormatter.changes(translated),
        )
    }

    @Test
    fun otherReleasesAreLeftAsPublished() {
        assertEquals(body, FrenchReleaseNotes.translate("v13.7.0.999", body))
    }
}
