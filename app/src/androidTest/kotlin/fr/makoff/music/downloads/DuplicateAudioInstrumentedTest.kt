package fr.makoff.music.downloads

import android.content.Intent
import android.media.MediaScannerConnection
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import fr.makoff.music.FoldableDisplay
import fr.makoff.music.MainActivity
import fr.makoff.music.R
import fr.makoff.music.models.MediaMetadata
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/** Real files of another app, Android's real index and its real confirmation. */
@RunWith(AndroidJUnit4::class)
class DuplicateAudioInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val music = "/sdcard/Music/DuplicateTest"

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
        .bufferedReader().use { it.readText() }

    private fun present() = shell("ls $music").lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    /** What Android answers to the app, then to the shell. */
    private fun index(): String {
        val columns = arrayOf("_display_name", "relative_path", "title", "artist", "duration", "_size", "is_music", "date_modified")
        val seen = context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, columns, null, null, null)?.use { cursor ->
            generateSequence { if (cursor.moveToNext()) columns.indices.joinToString("|") { cursor.getString(it).orEmpty() } else null }.toList()
        }
        return "$seen shell=" + shell("content query --uri content://media/external/audio/media --projection ${columns.joinToString(":")}")
    }

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { "$message, files=${present()}" }
            SystemClock.sleep(200)
        }
    }

    private fun tap(text: String) = tap(Pattern.compile(Pattern.quote(text) + ".*", Pattern.DOTALL))

    private fun tap(text: Pattern) {
        repeat(4) {
            val target = device.wait(Until.findObject(By.text(text)), 5_000)
            if (target != null && runCatching { target.click() }.isSuccess) return
            device.swipe(device.displayWidth / 2, device.displayHeight * 7 / 10, device.displayWidth / 2, device.displayHeight * 4 / 10, 30)
        }
        error("Nothing to tap for $text")
    }

    /** Android's question ignores a touch until its list of files is ready. */
    private fun allow() {
        val button = By.text(Pattern.compile("(?i)allow"))
        check(device.wait(Until.hasObject(button), 10_000)) { "Android asks nothing" }
        await("Android's question closed") {
            runCatching { device.findObject(button)?.click() }
            device.wait(Until.gone(button), 2_000)
        }
    }

    @Test(timeout = 180_000) fun oldCopiesGoToTheBinAndComeBack() = runBlocking {
        // The shell copies the files so that they belong to no app; on Android 11 it cannot read Android/data.
        @Suppress("DEPRECATION")
        val work = File(context.externalMediaDirs.first(), "duplicates").apply { deleteRecursively(); mkdirs() }
        File(work, ".nomedia").createNewFile()
        shell("rm -rf $music")
        shell("mkdir -p $music")
        shell("pm grant ${context.packageName} ${if (android.os.Build.VERSION.SDK_INT >= 33) "android.permission.READ_MEDIA_AUDIO" else "android.permission.READ_EXTERNAL_STORAGE"}")
        val source = File(work, "source.m4a").apply {
            writeBytes(android.util.Base64.decode(instrumentation.context.assets.open("audio/player-aac.m4a.base64").use { it.readBytes() },
                android.util.Base64.DEFAULT))
        }
        suspend fun add(name: String, title: String, artist: String, album: String, date: String) {
            val media = MediaMetadata("duplicates1", title, listOf(MediaMetadata.Artist(null, artist)), 0)
            val tagged = writeAudioTags(context, source, media, 0, File(work, "tags"), null, album, null)
            val staged = File(work, "staged.m4a").also { tagged.copyTo(it, overwrite = true) }
            shell("cp ${staged.path} $music/$name")
            shell("touch -t $date $music/$name")
            check(shell("stat -c %s $music/$name").trim() == staged.length().toString()) { "Cannot prepare $name" }
        }
        try {
            add("old.m4a", "Dup song (Official Video)", "Dup singer", "Old album", "202001010000")
            add("older.m4a", "Dup song", "Dup singer, Guest", "Album", "201901010000")
            add("latest.m4a", "Dup song", "Dup singer", "Album", "202101010000")
            add("live.m4a", "Dup song (Live)", "Dup singer", "Album", "201801010000")
            add("other.m4a", "Dup song", "Another singer", "Album", "201801010000")
            val files = present()
            val scanned = CountDownLatch(files.size)
            MediaScannerConnection.scanFile(context, files.map { "$music/$it" }.toTypedArray(), null) { _, _ -> scanned.countDown() }
            assertTrue("Files indexed", scanned.await(30, TimeUnit.SECONDS))

            val found = DuplicateAudioFiles.find(context).filter { it.copy.folder.endsWith("DuplicateTest") }
            assertEquals("Index: ${index()}", setOf("old.m4a", "older.m4a"), found.map { it.copy.name }.toSet())
            assertTrue(found.all { it.kept.name == "latest.m4a" && it.certain })

            context.startActivity(Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            fun ready(): Boolean {
                val activity = FoldableDisplay.activity() as? MainActivity ?: return false
                var ready = false
                instrumentation.runOnMainSync { ready = activity.navController?.currentDestination != null }
                return ready
            }
            await("Main screen", ::ready)
            SystemClock.sleep(1500)
            val activity = FoldableDisplay.activity() as MainActivity
            instrumentation.runOnMainSync { activity.navController!!.navigate("settings/duplicates") }
            tap(context.getString(R.string.duplicates_remove, 2, ""))
            allow()
            await("Old copies in the bin") { present() == setOf("latest.m4a", "live.m4a", "other.m4a") }
            await("Removal remembered") { runBlocking { DuplicateAudioFiles.binned(context).size == 2 } }

            tap(context.getString(R.string.duplicates_restore, 2))
            allow()
            await("Old copies back") { present() == files }
            await("Restore remembered") { runBlocking { DuplicateAudioFiles.binned(context).isEmpty() } }
            println("DUPLICATES_OK")
        } catch (failure: Throwable) {
            device.takeScreenshot(File(work, "failure.png"))
            val texts = device.findObjects(By.text(Pattern.compile("(?s).+"))).mapNotNull { runCatching { it.text }.getOrNull() }
            throw AssertionError("${failure.message} screen=$texts", failure)
        } finally {
            val activity = FoldableDisplay.activity()
            instrumentation.runOnMainSync { activity?.finish() }
            shell("rm -rf $music")
            work.deleteRecursively()
        }
    }
}
