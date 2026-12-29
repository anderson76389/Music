/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package fr.makoff.music.utils

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PreprocessedPlayerCacheTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun key(index: Int) = index.toString().padStart(40, '0')

    @Test
    fun `stored players survive a new cache instance until removed`() =
        runBlocking {
            val directory = File(folder.root, "players")
            PreprocessedPlayerCache(directory).write(key(1), "code")

            val cache = PreprocessedPlayerCache(directory)
            assertEquals("code", cache.read(key(1)))
            cache.write(key(1), null)
            assertNull(cache.read(key(1)))
        }

    @Test
    fun `old players and unexpected keys are not kept`() =
        runBlocking {
            val directory = File(folder.root, "players")
            val cache = PreprocessedPlayerCache(directory)
            for (index in 1..6) {
                cache.write(key(index), "code")
                File(directory, key(index)).setLastModified(index * 10_000L)
            }
            cache.write("../outside", "code")

            assertEquals(4, directory.listFiles().orEmpty().size)
            assertEquals("code", cache.read(key(6)))
            assertNull(cache.read("../outside"))
        }
}
