package fr.makoff.music.innertubex

import com.dokar.quickjs.QuickJsException
import fr.makoff.music.innertubex.cipher.QuickJsEngine
import fr.makoff.music.innertubex.cipher.readYtEjsSolverScript
import fr.makoff.music.innertubex.utils.sha1
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class NativeRuntimeTest {
    @Test
    fun nativeImplementationsWork() =
        runBlocking {
            assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", sha1("abc"))
            assertEquals("f92c973ee6b91d0ad8eb8541e199f7b47e2aa9da", sha1(readYtEjsSolverScript("yt.solver.core.min.js")))
            assertEquals("c54e882189570e6a02b80ade459042d264396b61", sha1(readYtEjsSolverScript("yt.solver.lib.min.js")))

            val engine = QuickJsEngine()
            try {
                engine.initialize()
                assertEquals("2", engine.evaluate("1 + 1", maxResultLength = 1))
                assertFailsWith<QuickJsException> {
                    engine.evaluate("(function recurse() { return recurse(); })()", maxResultLength = 1)
                }
                Unit
            } finally {
                engine.dispose()
            }
        }
}
