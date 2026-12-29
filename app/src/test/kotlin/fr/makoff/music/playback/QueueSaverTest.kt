package fr.makoff.music.playback

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.ObjectInputStream
import kotlin.coroutines.CoroutineContext

class QueueSaverTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val pending = ArrayDeque<Runnable>()
    private val dispatcher =
        object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                pending += block
            }
        }
    private val saver = QueueSaver(CoroutineScope(dispatcher), dispatcher)

    private fun runPending() {
        while (pending.isNotEmpty()) pending.removeFirst().run()
    }

    private fun read(file: File) = ObjectInputStream(file.inputStream()).use { it.readObject() }

    @Test
    fun `saving does not write on the calling thread`() {
        val file = File(folder.root, "queue")
        saver.save(listOf(file to "first"))
        assertFalse(file.exists())
        runPending()
        assertEquals("first", read(file))
    }

    @Test
    fun `a late write never replaces the shutdown snapshot`() {
        val file = File(folder.root, "queue")
        saver.save(listOf(file to "old"))
        saver.save(listOf(file to "shutdown"), blocking = true)
        runPending()
        assertEquals("shutdown", read(file))
    }
}
