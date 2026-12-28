package fr.makoff.music.playback.addons

import fr.makoff.music.playback.addons.SponsorBlock.Segment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SponsorBlockTest {
    @Test
    fun onlyAHashPrefixIsSent() {
        val url = SponsorBlock.url("dQw4w9WgXcQ")
        assertTrue(url.encodedPath, Regex("/api/skipSegments/[0-9a-f]{4}").matches(url.encodedPath))
        assertTrue("dQw4w9WgXcQ" !in url.toString())
        assertTrue("music_offtopic" in url.queryParameter("categories").orEmpty())
    }

    @Test
    fun keepsTheRightVideoAndMergesOverlaps() {
        val json = """[
            {"videoID":"other_video","segments":[{"segment":[0,30],"category":"music_offtopic"}]},
            {"videoID":"dQw4w9WgXcQ","segments":[
                {"segment":[200.5,212],"category":"music_offtopic"},
                {"segment":[0,10.25],"category":"music_offtopic"},
                {"segment":[8,14],"category":"sponsor"},
                {"segment":[50,50.2],"category":"sponsor"},
                {"segment":[60],"category":"sponsor"},
                {"segment":["a","b"],"category":"sponsor"}
            ]}
        ]"""
        assertEquals(
            listOf(Segment(0, 14_000), Segment(200_500, 212_000)),
            SponsorBlock.parse(json, "dQw4w9WgXcQ"),
        )
        assertEquals(emptyList<Segment>(), SponsorBlock.parse("Not Found", "dQw4w9WgXcQ"))
    }

    @Test
    fun skipsOnlyInsideASegment() {
        val intro = Segment(0, 14_000)
        assertEquals(14_000L, SponsorBlock.skipTarget(intro, 100, 212_000))
        assertNull(SponsorBlock.skipTarget(intro, 14_000, 212_000))
        assertNull(SponsorBlock.skipTarget(intro, 13_900, 212_000))
        assertNull(SponsorBlock.skipTarget(intro, 100, 0))
    }

    @Test
    fun outroReachesTheEndAndAFullSongIsNeverSkipped() {
        assertEquals(211_700L, SponsorBlock.skipTarget(Segment(200_000, 230_000), 200_100, 212_000))
        assertNull(SponsorBlock.skipTarget(Segment(0, 212_000), 100, 212_000))
    }
}
