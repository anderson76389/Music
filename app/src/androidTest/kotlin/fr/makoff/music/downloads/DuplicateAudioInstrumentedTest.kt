package fr.makoff.music.downloads

import android.content.Intent
import android.media.MediaScannerConnection
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.datastore.preferences.core.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import fr.makoff.music.FoldableDisplay
import fr.makoff.music.MainActivity
import fr.makoff.music.R
import fr.makoff.music.constants.FolderAudioTreeKey
import fr.makoff.music.models.MediaMetadata
import fr.makoff.music.utils.dataStore
import kotlinx.coroutines.flow.first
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

    private fun present() = shell("find $music -type f -not -name .*").lines().map { it.trim().removePrefix("$music/") }.filter { it.isNotEmpty() }.toSet()

    /** What Android answers to the app, then to the shell. */
    private fun index(): String {
        val columns = arrayOf("_display_name", "relative_path", "title", "artist", "duration", "_size", "is_music", "date_modified")
        val seen = context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, columns, null, null, null)?.use { cursor ->
            generateSequence { if (cursor.moveToNext()) columns.indices.joinToString("|") { cursor.getString(it).orEmpty() } else null }.toList()
        }
        return "$seen shell=" + shell("content query --uri content://media/external/audio/media --projection ${columns.joinToString(":")}")
    }

    private fun await(message: String, seconds: Int = 20, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + seconds * 1_000L
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { "$message, files=${present().take(20)}" }
            SystemClock.sleep(200)
        }
    }

    private fun tap(text: String) = tap(Pattern.compile(Pattern.quote(text) + ".*", Pattern.DOTALL))

    private fun tap(text: Pattern) {
        repeat(4) {
            val target = device.wait(Until.findObject(By.text(text)), 5_000)
            if (target != null && runCatching { settle(target); target.click() }.isSuccess) return
            device.swipe(device.displayWidth / 2, device.displayHeight * 7 / 10, device.displayWidth / 2, device.displayHeight * 4 / 10, 30)
        }
        error("Nothing to tap for $text")
    }

    /** A touch on a list that still glides after a swipe only stops it, without pressing the button. */
    private fun settle(target: UiObject2) {
        var bounds = target.visibleBounds
        repeat(20) {
            SystemClock.sleep(250)
            val now = target.visibleBounds
            if (now == bounds) return
            bounds = now
        }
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

    private inner class Files(val work: File, val source: File) {
        private val script = File(work, "script.sh")

        // Names with spaces need a real shell.
        fun run(command: String): String {
            script.writeText(command)
            return shell("sh ${script.path}")
        }

        fun index(files: Set<String>) {
            val scanned = CountDownLatch(files.size)
            MediaScannerConnection.scanFile(context, files.map { "$music/$it" }.toTypedArray(), null) { _, _ -> scanned.countDown() }
            assertTrue("Files indexed", scanned.await(120, TimeUnit.SECONDS))
        }
    }

    /** Shown in the test log. */
    private fun report(text: String) = instrumentation.sendStatus(0, android.os.Bundle().apply { putString("stream", "\n$text\n") })

    private fun openScreen() {
        context.startActivity(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        fun ready(): Boolean {
            val activity = FoldableDisplay.activity() as? MainActivity ?: return false
            var ready = false
            instrumentation.runOnMainSync { ready = activity.navController?.currentDestination != null }
            return ready
        }
        await("Main screen") { ready() }
        SystemClock.sleep(1500)
        val activity = FoldableDisplay.activity() as MainActivity
        instrumentation.runOnMainSync { activity.navController!!.navigate("settings/duplicates") }
    }

    private fun withFiles(test: suspend Files.() -> Unit) = runBlocking {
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
        val preferences = context.dataStore.data.first()
        try {
            context.dataStore.edit { it[FolderAudioTreeKey] = DocumentsContract
                .buildTreeDocumentUri("com.android.externalstorage.documents", "primary:Music/DuplicateTest").toString() }
            Files(work, source).test()
            println("DUPLICATES_OK")
        } catch (failure: Throwable) {
            device.takeScreenshot(File(work, "failure.png"))
            val texts = device.findObjects(By.text(Pattern.compile("(?s).+"))).mapNotNull { runCatching { it.text }.getOrNull() }
            throw AssertionError("${failure.message} screen=$texts", failure)
        } finally {
            context.dataStore.updateData { preferences }
            val activity = FoldableDisplay.activity()
            instrumentation.runOnMainSync { activity?.finish() }
            shell("rm -rf $music")
            work.deleteRecursively()
        }
    }

    @Test(timeout = 180_000) fun oldCopiesGoToTheBinAndComeBack() = withFiles {
        suspend fun add(name: String, title: String, artist: String, album: String, date: String) {
            val media = MediaMetadata("duplicates1", title, listOf(MediaMetadata.Artist(null, artist)), 0)
            val tagged = writeAudioTags(context, source, media, 0, File(work, "tags"), null, album, null)
            val staged = File(work, "staged.m4a").also { tagged.copyTo(it, overwrite = true) }
            run("mkdir -p \"$music/${name.substringBeforeLast('/', "")}\"; cp ${staged.path} \"$music/$name\"")
            run("touch -t $date \"$music/$name\"")
            check(run("stat -c %s \"$music/$name\"").trim() == staged.length().toString()) { "Cannot prepare $name" }
        }
        add("Playlists/Mix/Dup song.m4a", "Dup song", "Dup singer", "Album", "202001010000")
        add("Playlists/Mix/Dup song (2).m4a", "Dup song", "Dup singer", "Album", "202101010000")
        add("Playlists/Other/Dup song.m4a", "Dup song", "Dup singer", "Album", "201901010000")
        add("Playlists/Mix/Dup song (Live).m4a", "Dup song (Live)", "Dup singer", "Album", "201801010000")
        add("Playlists/Mix/Dup alone.m4a", "Dup alone", "Dup singer", "Album", "201801010000")
        // Not in the app's folders: the first is the same song, the others have no duplicate from the app.
        add("Dup singer - Dup song (Official Audio) [320kbps].m4a", "", "", "Album", "202201010000")
        add("Dup singer - Dup unknown.m4a", "", "", "Album", "201801010000")
        add("Dup unknown.m4a", "Dup unknown", "Dup singer", "Album", "201801010000")
        val files = present()
        index(files)

        val found = DuplicateAudioFiles.find(context).old.filter { "DuplicateTest" in it.copy.folder }
        assertEquals("Index: ${index()}", setOf("Playlists/Mix/Dup song.m4a" to true, "Playlists/Other/Dup song.m4a" to false,
            "Dup singer - Dup song (Official Audio) [320kbps].m4a" to false),
            found.map { "${it.copy.folder}/${it.copy.name}".substringAfter("DuplicateTest/") to it.certain }.toSet())
        assertTrue(found.all { it.kept.name == "Dup song (2).m4a" })

        openScreen()
        tap(context.getString(R.string.duplicates_remove_one, ""))
        allow()
        await("Old copies in the bin") { present() == files - "Playlists/Mix/Dup song.m4a" }
        await("Removal remembered") { runBlocking { DuplicateAudioFiles.binned(context).size == 1 } }

        tap(context.getString(R.string.duplicates_restore, 1))
        allow()
        await("Old copies back") { present() == files }
        await("Restore remembered") { runBlocking { DuplicateAudioFiles.binned(context).isEmpty() } }
    }

    /** More files than Android is asked about at once, as on a phone where every song was downloaded again. */
    @Test(timeout = 400_000) fun hundredsOfOldCopiesGoToTheBin() = withFiles {
        val songs = DuplicateAudioFiles.BATCH + 20
        // Untagged files: Android's index then gives the file name as the title.
        run("mkdir -p $music/Audio; cd $music/Audio; i=0; while [ \$i -lt $songs ]; do i=\$((i+1)); " +
            "cp ${source.path} \"Many \$i.m4a\"; cp ${source.path} \"Many \$i (2).m4a\"; done; touch -t 202001010000 *; touch -t 202101010000 *\\(2\\).m4a")
        val files = present()
        assertEquals("Files prepared", songs * 2, files.size)
        index(files)

        val start = SystemClock.elapsedRealtime()
        val found = DuplicateAudioFiles.find(context).old.filter { "DuplicateTest" in it.copy.folder }
        report("DUPLICATES_MANY search=${SystemClock.elapsedRealtime() - start}ms")
        assertEquals("Index: ${index().take(3000)}", songs, found.count { it.certain })

        openScreen()
        tap(context.getString(R.string.duplicates_remove, songs, ""))
        val accept = By.text(Pattern.compile("(?i)allow"))
        await("Every old copy in the bin", 180) {
            runCatching { device.findObject(accept)?.click() }
            SystemClock.sleep(500)
            present().size == songs
        }
        assertTrue("The latest copies are kept", present().all { it.endsWith(" (2).m4a") })
        await("Removal remembered") { runBlocking { DuplicateAudioFiles.binned(context).size == songs } }
        assertTrue("Nothing left to remove", device.wait(Until.hasObject(By.text(context.getString(R.string.duplicates_none))), 60_000))
        report("DUPLICATES_MANY total=${SystemClock.elapsedRealtime() - start}ms")
    }
}
