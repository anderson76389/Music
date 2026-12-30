package fr.makoff.music.downloads

import android.content.Intent
import android.media.MediaScannerConnection
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.core.content.FileProvider
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import fr.makoff.music.FoldableDisplay
import fr.makoff.music.MainActivity
import fr.makoff.music.R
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

/** Only the search and the transfer are left out: files, audio index and Android's question are real. */
@RunWith(AndroidJUnit4::class)
class OldAudioInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val music = "/sdcard/Music/OldAudioTest"
    private val pendingKey = stringSetPreferencesKey("oldAudioReplacements")
    private val songId = "oldAudio001"

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
        .bufferedReader().use { it.readText() }

    private fun present() = shell("ls $music").lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { "$message, files=${present()}" }
            SystemClock.sleep(200)
        }
    }

    @Test(timeout = 150_000) fun anOldFileGoesToTheBinOnlyOnceItsNewDownloadIsThere() = runBlocking {
        // The shell copies the files so that they belong to no app; on Android 11 it cannot read Android/data.
        @Suppress("DEPRECATION")
        val work = File(context.externalMediaDirs.first(), "old-audio").apply { deleteRecursively(); mkdirs() }
        File(work, ".nomedia").createNewFile()
        // Stands for the exported file: it is readable and registered, but outside the audio index.
        val downloaded = File(context.cacheDir, "old-audio-test.m4a")
        val downloads = FolderAudioDownloads.downloadUtil(context)
        shell("rm -rf $music")
        shell("mkdir -p $music")
        shell("pm grant ${context.packageName} ${if (android.os.Build.VERSION.SDK_INT >= 33) "android.permission.READ_MEDIA_AUDIO" else "android.permission.READ_EXTERNAL_STORAGE"}")
        try {
            val sample = File(work, "sample.m4a").apply {
                writeBytes(android.util.Base64.decode(instrumentation.context.assets.open("audio/player-aac.m4a.base64").use { it.readBytes() },
                    android.util.Base64.DEFAULT))
            }
            for (name in listOf("first", "second")) {
                val media = MediaMetadata("oldAudio000", "Old $name", listOf(MediaMetadata.Artist(null, "Old singer")), 0)
                val tagged = writeAudioTags(context, sample, media, 0, File(work, "tags"), null, "Old album", null)
                val staged = File(work, "staged.m4a").also { tagged.copyTo(it, overwrite = true) }
                shell("cp ${staged.path} $music/$name.m4a")
                check(shell("stat -c %s $music/$name.m4a").trim() == staged.length().toString()) { "Cannot prepare $name" }
            }
            val files = present()
            assertEquals(setOf("first.m4a", "second.m4a"), files)
            val scanned = CountDownLatch(files.size)
            MediaScannerConnection.scanFile(context, files.map { "$music/$it" }.toTypedArray(), null) { _, _ -> scanned.countDown() }
            assertTrue("Files indexed", scanned.await(30, TimeUnit.SECONDS))
            val index = DuplicateAudioFiles.readIndex(context).filter { it.folder.endsWith("OldAudioTest") }.associateBy { it.name }
            assertEquals(files, index.keys)

            fun pending(name: String, id: String) = index.getValue(name).let { PendingReplacement(id, it.size, it.modified, it.uri).encode() }
            context.dataStore.edit { it[pendingKey] = setOf(pending("first.m4a", songId), pending("second.m4a", "oldAudio002")) }
            assertEquals("Nothing is downloaded yet", emptyList<OldCopy>(), OldAudioRedownloads.replaced(context))

            sample.copyTo(downloaded, overwrite = true)
            downloads.registerExternalAudio(MediaMetadata(songId, "Old first", listOf(MediaMetadata.Artist(null, "Old singer")), 0),
                FileProvider.getUriForFile(context, "${context.packageName}.FileProvider", downloaded), downloaded.length())
            assertEquals(listOf("first.m4a"), OldAudioRedownloads.replaced(context).map { it.copy.name })

            context.startActivity(Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            await("Main screen") {
                var ready = false
                (FoldableDisplay.activity() as? MainActivity)?.let { activity ->
                    instrumentation.runOnMainSync { ready = activity.navController?.currentDestination != null }
                }
                ready
            }
            SystemClock.sleep(1500)
            val activity = FoldableDisplay.activity() as MainActivity
            instrumentation.runOnMainSync { activity.navController!!.navigate("settings/old_audio") }
            val remove = By.text(context.getString(R.string.old_audio_remove_one))
            check(device.wait(Until.hasObject(remove), 15_000)) { "The old file is not offered" }
            await("Android asks") {
                runCatching { device.findObject(remove)?.click() }
                device.wait(Until.hasObject(By.text(Pattern.compile("(?i)allow"))), 5_000)
            }
            await("Android's question closed") {
                val allow = By.text(Pattern.compile("(?i)allow"))
                runCatching { device.findObject(allow)?.click() }
                device.wait(Until.gone(allow), 2_000)
            }
            await("Only the replaced file is in the bin") { present() == setOf("second.m4a") }
            await("Replacement forgotten") {
                runBlocking { context.dataStore.data.first()[pendingKey].orEmpty().none { it.startsWith(songId) } }
            }
            assertEquals("The new file stays registered", true, downloads.externalAudioUri(songId) != null)
            assertEquals("Can be put back", 1, DuplicateAudioFiles.binned(context).size)
            println("OLD_AUDIO_OK")
        } catch (failure: Throwable) {
            val texts = device.findObjects(By.text(Pattern.compile("(?s).+"))).mapNotNull { runCatching { it.text }.getOrNull() }
            throw AssertionError("${failure.message} screen=$texts", failure)
        } finally {
            val activity = FoldableDisplay.activity()
            instrumentation.runOnMainSync { activity?.finish() }
            context.dataStore.edit { it.remove(pendingKey) }
            DuplicateAudioFiles.onRestored(context, DuplicateAudioFiles.binned(context))
            downloads.downloads.value[songId]?.let { downloads.forgetMissingDownload(it) }
            downloaded.delete()
            shell("rm -rf $music")
            work.deleteRecursively()
        }
    }
}
