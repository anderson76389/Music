package fr.makoff.music.downloads

import android.content.Intent
import android.media.MediaScannerConnection
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import androidx.work.WorkInfo
import androidx.work.WorkManager
import fr.makoff.music.FoldableDisplay
import fr.makoff.music.MainActivity
import fr.makoff.music.R
import fr.makoff.music.constants.FolderAudioTreeKey
import fr.makoff.music.innertube.models.Artist
import fr.makoff.music.innertube.models.SongItem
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

    private fun grantAudio() = shell("pm grant ${context.packageName} ${if (android.os.Build.VERSION.SDK_INT >= 33) "android.permission.READ_MEDIA_AUDIO" else "android.permission.READ_EXTERNAL_STORAGE"}")

    private fun openScreen() {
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
    }

    private fun removeOldFile() {
        val remove = By.text(context.getString(R.string.old_audio_remove_one))
        val seen = device.wait(Until.hasObject(remove), 60_000)
        check(seen) { "The old file is not offered" }
        await("Android asks") {
            runCatching { device.findObject(remove)?.click() }
            device.wait(Until.hasObject(By.text(Pattern.compile("(?i)allow"))), 5_000)
        }
        await("Android's question closed") {
            val allow = By.text(Pattern.compile("(?i)allow"))
            runCatching { device.findObject(allow)?.click() }
            device.wait(Until.gone(allow), 2_000)
        }
    }

    @Test(timeout = 60_000) fun aFileCanBeListenedTo() = runBlocking {
        val tone = File(context.cacheDir, "tone.m4a").apply {
            writeBytes(android.util.Base64.decode(instrumentation.context.assets.open("audio/long-tone.m4a.base64").use { it.readBytes() },
                android.util.Base64.DEFAULT))
        }
        try {
            val (pcm, rate) = fr.makoff.music.recognition.SongListener.excerpt(context, android.net.Uri.fromFile(tone), 14_000)
            assertEquals("Twelve seconds", 12.0, pcm.size / rate.toDouble(), 0.2)
            val crossings = (1 until pcm.size).count { (pcm[it - 1] < 0) != (pcm[it] < 0) }
            assertEquals("The 330 Hz tone is heard", 330.0, crossings / 2.0 / (pcm.size / rate.toDouble()), 5.0)
        } finally { tone.delete() }
    }

    /** The whole path in the real screen. Only YouTube's two answers are prepared: the song found and its audio bytes. */
    @Test(timeout = 240_000) fun aTickedSongIsDownloadedThenReplacesItsOldFile() = runBlocking {
        @Suppress("DEPRECATION")
        val work = File(context.externalMediaDirs.first(), "old-audio-path").apply { deleteRecursively(); mkdirs() }
        File(work, ".nomedia").createNewFile()
        val id = "oldAudio100"
        val downloads = FolderAudioDownloads.downloadUtil(context)
        val preferences = context.dataStore.data.first()
        val tree = DocumentsContract.buildTreeDocumentUri(instrumentation.context.packageName + ".foldertest", "root")
        val prepared = File(context.cacheDir, "authenticated-download/$id/M4A")
        val matches = File(context.filesDir, "old-audio-matches.json")
        val cover = File(context.filesDir, "old-audio-cover.jpg")
        shell("rm -rf $music")
        shell("mkdir -p $music")
        grantAudio()
        shell("am start -n ${instrumentation.context.packageName}/${GrantAudioTreeActivity::class.java.name}")
        try {
            await("Folder access") {
                context.checkUriPermission(tree, android.os.Process.myPid(), android.os.Process.myUid(),
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == android.content.pm.PackageManager.PERMISSION_GRANTED
            }
            android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888).let { image ->
                cover.outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
            }
            val audio = File(work, "audio.m4a").apply {
                writeBytes(android.util.Base64.decode(instrumentation.context.assets.open("audio/long-tone.m4a.base64").use { it.readBytes() },
                    android.util.Base64.DEFAULT))
            }
            prepared.deleteRecursively()
            audio.copyTo(File(prepared, "audio.m4a"))
            File(prepared, "complete.txt").writeText("audio.m4a")
            val staged = File(work, "staged.m4a")
            writeAudioTags(context, audio, MediaMetadata(id, "Whole path", listOf(MediaMetadata.Artist(null, "Path singer")), 0), 0,
                File(work, "tags"), null, "Old album", null).copyTo(staged)
            shell("cp ${staged.path} $music/old.m4a")
            check(shell("stat -c %s $music/old.m4a").trim() == staged.length().toString()) { "Cannot prepare the old file" }
            val scanned = CountDownLatch(1)
            MediaScannerConnection.scanFile(context, arrayOf("$music/old.m4a"), null) { _, _ -> scanned.countDown() }
            assertTrue("File indexed", scanned.await(30, TimeUnit.SECONDS))
            val old = DuplicateAudioFiles.readIndex(context).single { it.folder.endsWith("OldAudioTest") }
            context.dataStore.edit {
                it[FolderAudioTreeKey] = tree.toString()
                it.remove(pendingKey)
            }
            val song = SongItem(id = id, title = "Whole path", artists = listOf(Artist("Path singer", null)), duration = 40,
                thumbnail = android.net.Uri.fromFile(cover).toString())
            OldAudioMatches.save(context, listOf(OldAudioMatch(OldAudio(old, 12_000), song, MatchKind.SURE)))

            openScreen()
            instrumentation.runOnMainSync { OldAudioRedownloads.list(context) }
            val download = By.text(context.getString(R.string.old_audio_download_one))
            check(device.wait(Until.hasObject(download), 20_000)) { "The song found earlier is not offered: ${OldAudioRedownloads.state.value}" }
            assertEquals("Nothing starts alone", null, downloads.downloads.value[id])
            device.findObject(download).click()
            // A phone busy with a long list learns late that the audio has arrived.
            val asked = SystemClock.elapsedRealtime()
            while (downloads.downloadManager.downloadIndex.getDownload(id) == null && SystemClock.elapsedRealtime() < asked + 20_000) SystemClock.sleep(5)
            instrumentation.runOnMainSync { SystemClock.sleep(3_000) }
            val deadline = SystemClock.elapsedRealtime() + 90_000
            while (downloads.externalAudioUri(id) == null) {
                val jobs = WorkManager.getInstance(context).getWorkInfosByTag(FolderAudioDownloads.SONG_TAG + id).get()
                check(SystemClock.elapsedRealtime() < deadline && jobs.none { it.state == WorkInfo.State.FAILED }) {
                    "Not downloaded: ${jobs.map { it.state to it.outputData }} native=${downloads.downloads.value[id]?.state} " +
                        "attempts=${DownloadDiagnostics.attempts.value?.filter { it.songId == id }}"
                }
                SystemClock.sleep(300)
            }
            assertEquals("The old file is still there", setOf("old.m4a"), present())
            removeOldFile()
            await("The old file is in the bin") { present().isEmpty() }
            val new = requireNotNull(downloads.externalAudioUri(id))
            android.media.MediaMetadataRetriever().run {
                setDataSource(context, new)
                assertEquals("Whole path", extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE))
                assertEquals(40_000.0, extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toDouble(), 500.0)
                release()
            }
            println("OLD_AUDIO_PATH_OK")
        } catch (failure: Throwable) {
            val texts = device.findObjects(By.text(Pattern.compile("(?s).+"))).mapNotNull { runCatching { it.text }.getOrNull() }
            throw AssertionError("${failure.message} screen=$texts", failure)
        } finally {
            val activity = FoldableDisplay.activity()
            instrumentation.runOnMainSync { activity?.finish() }
            WorkManager.getInstance(context).cancelAllWorkByTag(FolderAudioDownloads.SONG_TAG + id).result.get()
            downloads.externalAudioUri(id)?.let { runCatching { DocumentsContract.deleteDocument(context.contentResolver, it) } }
            downloads.downloads.value[id]?.let { downloads.forgetMissingDownload(it) }
            DuplicateAudioFiles.onRestored(context, DuplicateAudioFiles.binned(context))
            context.dataStore.updateData { preferences }
            matches.delete()
            cover.delete()
            prepared.parentFile?.deleteRecursively()
            shell("rm -rf $music")
            work.deleteRecursively()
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
        grantAudio()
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

            openScreen()
            removeOldFile()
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
