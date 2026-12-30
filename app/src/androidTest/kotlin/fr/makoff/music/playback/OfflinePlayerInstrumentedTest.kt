package fr.makoff.music.playback

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.SystemClock
import androidx.datastore.preferences.core.edit
import androidx.media3.common.Player
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import fr.makoff.music.FoldableDisplay
import fr.makoff.music.MainActivity
import fr.makoff.music.R
import fr.makoff.music.constants.*
import fr.makoff.music.db.entities.RelatedSongMap
import fr.makoff.music.extensions.toMediaItem
import fr.makoff.music.extensions.toggleRepeatMode
import fr.makoff.music.models.MediaMetadata
import fr.makoff.music.playback.queues.ListQueue
import fr.makoff.music.ui.screens.settings.DarkMode
import fr.makoff.music.utils.InnerTubeXPlayer
import fr.makoff.music.utils.dataStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class OfflinePlayerInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)

    private fun <T> main(block: () -> T): T {
        val result = AtomicReference<T>()
        val failure = AtomicReference<Throwable?>()
        instrumentation.runOnMainSync {
            try { result.set(block()) } catch (error: Throwable) { failure.set(error) }
        }
        failure.get()?.let { throw it }
        return result.get()
    }

    private fun await(message: String, timeout: Long = 15000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { message }
            SystemClock.sleep(50)
        }
    }

    private fun freshControlBounds(label: String): android.graphics.Rect? {
        fun find(node: android.view.accessibility.AccessibilityNodeInfo): android.graphics.Rect? {
            try {
                if (!node.refresh()) return null
                if (node.isVisibleToUser && node.contentDescription?.toString()?.contains(label) == true) {
                    return android.graphics.Rect().also(node::getBoundsInScreen)
                }
                for (index in 0 until node.childCount) {
                    node.getChild(index)?.let { child -> find(child)?.let { return it } }
                }
                return null
            } finally { node.recycle() }
        }
        return instrumentation.uiAutomation.rootInActiveWindow?.let(::find)
    }

    private fun clickDescription(id: Int) {
        val label = context.getString(id)
        var bounds: android.graphics.Rect? = null
        await("Player control: $label", 10000) {
            bounds = freshControlBounds(label)
            bounds != null
        }
        val target = requireNotNull(bounds)
        assertTrue("UI click: $label", device.click(target.centerX(), target.centerY()))
    }

    /** Average brightness, from 0 to 1, of the row that shows the given menu entry. */
    private fun playerMenuBrightness(capture: String): Float {
        clickDescription(R.string.more_options)
        val label = By.text(context.getString(R.string.action_download))
        assertNotNull("Player menu opens", device.wait(Until.findObject(label), 5000))
        SystemClock.sleep(1200)
        device.executeShellCommand("screencap -p /data/local/tmp/$capture.png")
        val row = requireNotNull(device.findObject(label)).visibleBounds
        val screen = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
            .copy(android.graphics.Bitmap.Config.ARGB_8888, false)
        val brightness = (row.top until row.bottom).flatMap { y ->
            (row.left until row.right).map { x -> android.graphics.Color.luminance(screen.getPixel(x, y)) }
        }.average().toFloat()
        device.pressBack()
        assertTrue("Player menu closes", device.wait(Until.gone(label), 5000))
        await("Back to the expanded player") { freshControlBounds(context.getString(R.string.next)) != null }
        return brightness
    }

    private fun videoSurface(root: android.view.View): android.view.TextureView? = when (root) {
        is android.view.TextureView -> root
        is android.view.ViewGroup -> (0 until root.childCount).firstNotNullOfOrNull { videoSurface(root.getChildAt(it)) }
        else -> null
    }

    /** Unfolded, the video can fill the screen and come back beside its controls. */
    private suspend fun checkUnfoldedVideo(activity: android.app.Activity) {
        val clip = java.io.File(context.cacheDir, "foldable-player-video.mp4")
        clip.writeBytes(android.util.Base64.decode(
            instrumentation.context.assets.open("audio/player-video.mp4.base64").use { it.readBytes() },
            android.util.Base64.DEFAULT,
        ))
        // The system's own explanation of full screen would cover the player.
        device.executeShellCommand("settings put secure immersive_mode_confirmations confirmed")
        val enlarge = context.getString(R.string.player_video_enlarge)
        fun surfaceBounds() = main {
            videoSurface(activity.window.decorView)?.let { view ->
                val origin = IntArray(2).also(view::getLocationOnScreen)
                android.graphics.Rect(origin[0], origin[1], origin[0] + view.width, origin[1] + view.height)
            }
        }
        /** The picture is really drawn: neither the black background nor an empty surface. */
        fun pictureShown(): Boolean {
            val bounds = surfaceBounds()?.takeIf { it.width() > 0 && it.height() > 0 } ?: return false
            val screen = instrumentation.uiAutomation.takeScreenshot()
                ?.copy(android.graphics.Bitmap.Config.ARGB_8888, false) ?: return false
            val points = (1..9).flatMap { x -> (1..9).map { y ->
                screen.getPixel(bounds.left + bounds.width() * x / 10, bounds.top + bounds.height() * y / 10)
            } }
            return points.count { android.graphics.Color.luminance(it) > 0.03f } > points.size / 2
        }
        try {
            InnerTubeXPlayer.videoStreamForTests =
                InnerTubeXPlayer.VideoStream(android.net.Uri.fromFile(clip).toString(), "video/mp4", emptyMap())
            context.dataStore.edit { it[PlayerVideoModeEnabledKey] = true }
            await("The video can be selected and enlarged", 30000) {
                freshControlBounds(enlarge) != null || run {
                    clickDescription(R.string.player_video_label)
                    SystemClock.sleep(500)
                    false
                }
            }
            SystemClock.sleep(1500)
            device.executeShellCommand("screencap -p /data/local/tmp/foldable-player-video.png")
            val besideControls = requireNotNull(surfaceBounds())
            assertTrue("The video keeps a margin: $besideControls", besideControls.left > 0)
            val song = requireNotNull(device.findObject(By.desc(context.getString(R.string.player_cover_label)))).visibleBounds
            val video = requireNotNull(device.findObject(By.desc(context.getString(R.string.player_video_label)))).visibleBounds
            assertEquals("The switch is centred on the screen", device.displayWidth / 2f,
                (song.centerX() + video.centerX()) / 2f, device.displayWidth * 0.02f)
            val button = requireNotNull(freshControlBounds(enlarge))
            assertTrue("The full screen button is at the top right of the video: $button in $besideControls",
                button.centerX() > besideControls.centerX() && button.centerY() < besideControls.centerY() &&
                    besideControls.contains(button))
            clickDescription(R.string.player_video_enlarge)
            await("The video fills the screen") {
                (surfaceBounds()?.width() ?: 0) > device.displayWidth * 0.95f
            }
            SystemClock.sleep(800)
            device.executeShellCommand("screencap -p /data/local/tmp/foldable-player-video-enlarged.png")
            device.pressBack()
            await("The video is back beside its controls") {
                freshControlBounds(enlarge) != null && surfaceBounds()?.width() == besideControls.width()
            }
            FoldableDisplay.fold()
            await("Folded, the video is centred and has no full screen button") {
                freshControlBounds(enlarge) == null && surfaceBounds()?.let {
                    it.width() > 0 && kotlin.math.abs(it.exactCenterX() - device.displayWidth / 2f) <= 2f
                } == true
            }
            repeat(3) {
                clickDescription(R.string.player_cover_label)
                await("Song shows the cover") { main { videoSurface(activity.window.decorView)?.alpha == 0f } }
                clickDescription(R.string.player_video_label)
                await("Video shows the clip") { main { videoSurface(activity.window.decorView)?.alpha == 1f } }
                val revealed = SystemClock.elapsedRealtime()
                device.executeShellCommand("screencap -p /data/local/tmp/foldable-player-video-folded-$it.png")
                await("The clip is drawn once revealed, switch $it") { pictureShown() }
                println("VIDEO_PICTURE_DELAY: switch $it, ${SystemClock.elapsedRealtime() - revealed} ms after the reveal")
            }
            device.executeShellCommand("screencap -p /data/local/tmp/foldable-player-video-folded.png")
            FoldableDisplay.unfold()
            await("Unfolded again, the video is back beside its controls") { freshControlBounds(enlarge) != null }
        } finally {
            InnerTubeXPlayer.videoStreamForTests = null
            context.dataStore.edit { it[PlayerVideoModeEnabledKey] = false; it[PlayerVideoPreferredKey] = false }
            clip.delete()
        }
        await("Back to the cover") { freshControlBounds(context.getString(R.string.player_cover_toggle)) != null }
    }

    private fun audioFixture(): ByteArray = android.util.Base64.decode(
        instrumentation.context.assets.open("audio/player-aac.m4a.base64").use { it.readBytes() },
        android.util.Base64.DEFAULT,
    )

    private fun cacheAudio(cache: androidx.media3.datasource.cache.Cache, id: String, bytes: ByteArray) {
        val hole = cache.startReadWrite(id, 0, bytes.size.toLong())
        try {
            val file = cache.startFile(id, 0, bytes.size.toLong())
            file.writeBytes(bytes)
            cache.commitFile(file, bytes.size.toLong())
        } finally { cache.releaseHoleSpan(hole) }
        val metadata = ContentMetadataMutations()
        ContentMetadataMutations.setContentLength(metadata, bytes.size.toLong())
        cache.applyContentMetadataMutations(id, metadata)
    }

    @Test(timeout = 270000)
    fun realCachedAudioPlayerControlsQueueAndQuality() = runBlocking {
        await("Offline test requires no active Android network", 20000) {
            context.getSystemService(android.net.ConnectivityManager::class.java).activeNetwork == null
        }
        val keys = listOf(AutoplayKey, RandomModeKey, AutoLoadMoreKey, AutoRadioQueueKey, PersistentQueueKey,
            CrossfadeEnabledKey, AudioOffload, SkipSilenceKey, SkipSilenceInstantKey, AutoDownloadOnLikeKey, LiquidGlassEnabledKey,
            AudioTrackPlaybackParamsKey, EnableGoogleCastKey, EnableSongCacheKey, SeekExtraSeconds, PlayerVideoModeEnabledKey, PlayerVideoPreferredKey)
        val before = context.dataStore.data.first()
        context.dataStore.edit { prefs -> keys.forEach { prefs[it] = false }; prefs[LiquidGlassEnabledKey] = true; prefs[AudioTrackPlaybackParamsKey] = true; prefs[EnableSongCacheKey] = true; prefs[PlayerVideoModeEnabledKey] = true; prefs[AudioQualityKey] = AudioQuality.HIGH.name }
        val future = CompletableFuture<MusicService.MusicBinder>()
        val binding = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder is MusicService.MusicBinder) future.complete(binder)
                else future.completeExceptionally(IllegalStateException("Unexpected service binder: $binder"))
            }
            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        var connection: PlayerConnection? = null
        var service: MusicService? = null
        val artwork = java.io.File(context.cacheDir, "glass-validation-art.png")
        val bitmap = android.graphics.Bitmap.createBitmap(720, 400, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint().apply {
            shader = android.graphics.LinearGradient(0f, 0f, 720f, 400f,
                intArrayOf(0xFF12657F.toInt(), 0xFFD37B35.toInt(), 0xFF653C25.toInt()), null,
                android.graphics.Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, 720f, 400f, paint)
        artwork.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        val tracks = (0..3).map { index ->
            MediaMetadata(UUID.randomUUID().toString().replace("-", "").take(11),
                "Validation lecteur ${'A' + index}", listOf(MediaMetadata.Artist("test-local-artist", "Audio de test")), 20,
                thumbnailUrl = android.net.Uri.fromFile(artwork).toString())
        }
        var sharedUri: android.net.Uri? = null
        val extraSharedUris = mutableListOf<android.net.Uri>()
        var bound = false
        try {
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            bound = context.bindService(Intent(context, MusicService::class.java), binding, Context.BIND_AUTO_CREATE)
            check(bound)
            val binder = future.get(30, TimeUnit.SECONDS)
            println("PLAYER_STAGE: production service bound")
            val active = binder.service
            assertNotNull("Cast handler must exist even when Cast starts disabled", active.castConnectionHandler)
            service = active
            await("Production player not ready") { active.isPlayerReady.value }
            val audio = audioFixture()
            val cacheId = "cacheTst123"
            val staging = java.io.File(context.cacheDir, "cache-export-test")
            try {
                cacheAudio(active.playerCache, cacheId, audio)
                val file = requireNotNull(active.downloadUtil.stagePlayerAudio(cacheId, staging))
                assertEquals("m4a", file.extension)
                assertTrue("Cached export keeps original bytes", audio.contentEquals(file.readBytes()))
                active.playerCache.removeResource(cacheId)
                assertTrue(active.downloadUtil.stagePlayerAudio(cacheId, staging) == null)
            } finally {
                active.playerCache.removeResource(cacheId)
                staging.deleteRecursively()
            }
            println("PLAYER_STAGE: caching AAC/M4A fixtures")
            val opus = android.util.Base64.decode(
                instrumentation.context.assets.open("audio/player-opus.webm.base64").use { it.readBytes() }, android.util.Base64.DEFAULT)
            for ((index, track) in tracks.withIndex()) {
                val bytes = if (index == 1) opus else audio
                active.database.insert(track)
                val hole = active.downloadCache.startReadWrite(track.id, 0, bytes.size.toLong())
                try {
                    val file = active.downloadCache.startFile(track.id, 0, bytes.size.toLong())
                    file.writeBytes(bytes)
                    active.downloadCache.commitFile(file, bytes.size.toLong())
                } finally { active.downloadCache.releaseHoleSpan(hole) }
                val mutations = ContentMetadataMutations()
                ContentMetadataMutations.setContentLength(mutations, bytes.size.toLong())
                active.downloadCache.applyContentMetadataMutations(track.id, mutations)
            }
            // Migrate one real private download into a shared SAF file while offline.
            val first = tracks[0]
            val request = androidx.media3.exoplayer.offline.DownloadRequest.Builder(first.id, android.net.Uri.parse(first.id)).setCustomCacheKey(first.id).build()
            val completed = androidx.media3.exoplayer.offline.Download(request, androidx.media3.exoplayer.offline.Download.STATE_COMPLETED, 1, 1, audio.size.toLong(), 0, 0)
            (active.downloadUtil.downloadManager.downloadIndex as androidx.media3.exoplayer.offline.WritableDownloadIndex).putDownload(completed)
            active.downloadUtil.downloads.value = active.downloadUtil.downloads.value + (first.id to completed)
            val directory = java.io.File(context.cacheDir, "offline-export-${first.id}")
            val staged = active.downloadUtil.stageExistingAudio(first.id, directory)!!
            assertArrayEquals(audio, staged.readBytes())
            val testPackage = instrumentation.context.packageName
            device.executeShellCommand("am start -n $testPackage/fr.makoff.music.downloads.GrantAudioTreeActivity")
            val tree = android.provider.DocumentsContract.buildTreeDocumentUri("$testPackage.foldertest", "root")
            await("Document permission missing") {
                context.checkUriPermission(tree, android.os.Process.myPid(), android.os.Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) == android.content.pm.PackageManager.PERMISSION_GRANTED
            }
            // All NEW exports use the original portable AAC/M4A stream.
            // Do not label M4A data as FLAC or convert it to a fake lossless file.
            val portable = requireNotNull(fr.makoff.music.downloads.YtDlpAudioEngine.reuse(
                context, staged, fr.makoff.music.downloads.DownloadAudioFormat.M4A, directory, "offline-m4a"))
            val external = fr.makoff.music.downloads.saveAudioToTree(
                context, tree, portable, "${first.id}.m4a")
            sharedUri = external
            active.downloadUtil.registerExternalAudio(first, external, portable.length())

            // Existing Opus/WebM cached before this update must still play and
            // seek offline. It must NEVER be mislabeled/exported as M4A/AAC.
            val legacy = tracks[1]
            val legacyRequest = androidx.media3.exoplayer.offline.DownloadRequest.Builder(
                legacy.id, android.net.Uri.parse(legacy.id)).setCustomCacheKey(legacy.id).build()
            val legacyCompleted = androidx.media3.exoplayer.offline.Download(
                legacyRequest, androidx.media3.exoplayer.offline.Download.STATE_COMPLETED,
                1, 1, opus.size.toLong(), 0, 0)
            (active.downloadUtil.downloadManager.downloadIndex as androidx.media3.exoplayer.offline.WritableDownloadIndex)
                .putDownload(legacyCompleted)
            active.downloadUtil.downloads.value = active.downloadUtil.downloads.value + (legacy.id to legacyCompleted)
            val legacyStage = requireNotNull(active.downloadUtil.stageExistingAudio(legacy.id, directory))
            assertEquals("webm", legacyStage.extension)
            assertArrayEquals(opus, legacyStage.readBytes())
            assertNull(
                "Legacy WebM must not be exported with a misleading M4A extension",
                fr.makoff.music.downloads.YtDlpAudioEngine.reuse(
                    context, legacyStage, fr.makoff.music.downloads.DownloadAudioFormat.M4A,
                    directory, "legacy-webm"))
            main { active.playQueue(ListQueue("Ancien cache audio", listOf(legacy.toMediaItem())), playWhenReady = true) }
            await("Previously cached WebM/Opus must remain playable offline") {
                main { active.player.isPlaying && active.player.currentPosition > 200 }
            }
            main { active.player.seekTo(8000) }
            await("Legacy Opus offline seek failed") {
                main { active.player.playbackState == Player.STATE_READY &&
                    active.player.currentPosition in 7900..11000 && active.player.playerError == null }
            }
            println("LEGACY_OPUS_READ_OK: previously cached WebM plays offline but cannot be mislabeled M4A")

            // Export the remaining AAC fixture through the full metadata and
            // shared-folder pipeline; it must stay native M4A end to end.
            val track = tracks[2]
            val nativeRequest = androidx.media3.exoplayer.offline.DownloadRequest.Builder(
                track.id, android.net.Uri.parse(track.id)).setCustomCacheKey(track.id).build()
            val nativeCompleted = androidx.media3.exoplayer.offline.Download(
                nativeRequest, androidx.media3.exoplayer.offline.Download.STATE_COMPLETED,
                1, 1, audio.size.toLong(), 0, 0)
            (active.downloadUtil.downloadManager.downloadIndex as androidx.media3.exoplayer.offline.WritableDownloadIndex)
                .putDownload(nativeCompleted)
            active.downloadUtil.downloads.value = active.downloadUtil.downloads.value + (track.id to nativeCompleted)
            val stage = requireNotNull(active.downloadUtil.stageExistingAudio(track.id, directory))
            val exported = requireNotNull(fr.makoff.music.downloads.YtDlpAudioEngine.reuse(
                context, stage, fr.makoff.music.downloads.DownloadAudioFormat.M4A,
                directory, "offline-aac-export"))
            assertEquals("m4a", exported.extension)
            val tagged = fr.makoff.music.downloads.tagAudioFile(context, exported, track, 2, directory)
            val uri = fr.makoff.music.downloads.saveAudioToTree(context, tree, tagged, "${track.id}.m4a")
            extraSharedUris += uri
            active.downloadUtil.registerExternalAudio(track, uri, tagged.length())
            assertTrue(active.downloadCache.getCachedSpans(track.id).isEmpty())
            assertArrayEquals(tagged.readBytes(),
                context.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
            println("PORTABLE_M4A_EXPORT_OK: native AAC, embedded metadata, offline shared file")

            directory.deleteRecursively()
            assertTrue("Private copy was not removed", active.downloadCache.getCachedSpans(first.id).isEmpty())
            assertEquals(external, active.downloadUtil.externalAudioUri(first.id))
            println("PLAYER_STAGE: private cache exported and replaced by shared document without network")
            tracks.forEachIndexed { i, track ->
                active.database.insert(RelatedSongMap(songId = track.id, relatedSongId = tracks[(i + 1) % tracks.size].id))
            }
            println("PLAYER_STAGE: fixtures and local metadata ready")
            val parentJob = checkNotNull(scope.coroutineContext[kotlinx.coroutines.Job])
            repeat(5) {
                main { PlayerConnection(context, binder, active.database, scope).dispose() }
                await("Disposed connection still collecting player state") { parentJob.children.none() }
                check(parentJob.isActive)
            }
            val controller = main { PlayerConnection(context, binder, active.database, scope) }
            connection = controller
            for (index in listOf(2)) {
                main { active.playQueue(ListQueue("Formats exportés", listOf(tracks[index].toMediaItem())), playWhenReady = true) }
                await("Shared format $index did not decode: ${main { active.player.playerError }}") {
                    main { active.player.playbackState == Player.STATE_READY && active.player.duration >= 19000 }
                }
                await("Shared format $index rendered no audio") {
                    main { active.player.isPlaying && active.player.currentPosition > 200 &&
                        (active.player.audioDecoderCounters?.renderedOutputBufferCount ?: 0) > 0 }
                }
                main { active.player.seekTo(8000) }
                await("Shared format $index cannot seek") {
                    main { active.player.currentPosition in 7900..11000 && active.player.playbackState == Player.STATE_READY }
                }
                assertNull(main { active.player.playerError })
                main { active.player.pause() }
                assertTrue(active.downloadCache.getCachedSpans(tracks[index].id).isEmpty())
                assertTrue(active.playerCache.getCachedSpans(tracks[index].id).isEmpty())
                println("SHARED_FORMAT_PLAYBACK_OK: M4A; public file, no network, real rendered buffers and seek")
            }
            main { active.playQueue(ListQueue("Validation locale", tracks.take(2).map { it.toMediaItem() }), playWhenReady = false) }
            await("Shared M4A did not decode: ${main { active.player.playerError }}") {
                main { active.player.playbackState == Player.STATE_READY && active.player.duration >= 19000 }
            }
            assertNull(main { active.player.playerError })
            println("PLAYER_STAGE: cached audio prepared")
            val miniPlayer = device.wait(Until.findObject(By.desc(context.getString(R.string.player))), 15000)
            assertNotNull("Mini-player control", miniPlayer)
            delay(1200)
            device.executeShellCommand("screencap -p /data/local/tmp/glass-mini-player.png")
            val title = requireNotNull(device.wait(Until.findObject(By.text(tracks.first().title)), 10000))
            title.click()
            await("Expanded player is visible", 10000) {
                freshControlBounds(context.getString(R.string.player_cover_toggle)) != null
            }
            instrumentation.waitForIdleSync()
            delay(1200)
            // With Son/Vidéo enabled, NO legacy header may flash during or
            // after expansion, even if a local track has no video counterpart.
            assertNull(
                "En cours de lecture must NEVER leak into Son/Vidéo mode",
                device.findObject(By.text(context.getString(R.string.now_playing))),
            )
            assertNull(
                "No legacy queue title should float over the player artwork",
                device.findObject(By.text("Validation locale")),
            )
            val coverBounds = requireNotNull(
                freshControlBounds(context.getString(R.string.player_cover_toggle))
            )
            assertTrue(
                "The duplicate three-dot menu must not appear above the cover",
                device.findObjects(By.desc(context.getString(R.string.more_options)))
                    .none { it.visibleBounds.top < coverBounds.top },
            )
            val unavailableVideoTab = requireNotNull(
                device.findObject(By.desc(context.getString(R.string.player_video_label)))
            )
            // UiAutomator reports Compose child icons as enabled on some API
            // levels even when their parent selectable(enabled=false) is not.
            // Verify the user-visible result instead: tapping unavailable
            // Vidéo must never select it or replace the artwork.
            unavailableVideoTab.click()
            instrumentation.waitForIdleSync()
            assertFalse(
                "Tapping Vidéo without a resolved clip must not select video",
                device.findObject(By.desc(context.getString(R.string.player_video_label)))?.isSelected == true,
            )
            // Compose exposes Icon semantics separately from the parent Tab.
            // UIAutomator's isSelected on the icon isn't the tab state. The
            // actual DataStore choice must not change when Vidéo is unavailable.
            assertFalse(
                "An unavailable Vidéo tab must not change the saved player mode",
                context.dataStore.data.first()[PlayerVideoPreferredKey] ?: false,
            )
            assertNotNull(
                "The compact player must still provide its collapse control",
                device.findObject(By.desc(context.getString(R.string.player_collapse_label))),
            )
            // Switching the preference off must keep the header and audio player
            // working, while any video prefetch is cancelled.
            context.dataStore.edit { it[PlayerVideoModeEnabledKey] = false }
            await("Disabling video mode must restore the classic title") {
                device.findObject(By.text(context.getString(R.string.now_playing))) != null
            }
            val heading = requireNotNull(
                device.findObject(By.text(context.getString(R.string.now_playing)))
            )
            assertTrue(
                "Classic Now Playing must remain above the cover",
                heading.visibleBounds.bottom <= coverBounds.top,
            )
            assertEquals(
                "The legacy title must appear only once after disabling Son/Vidéo",
                1,
                device.findObjects(By.text(context.getString(R.string.now_playing))).size,
            )
            assertNull(
                "Disabled video mode must not advertise Vidéo",
                device.findObject(By.desc(context.getString(R.string.player_video_label))),
            )
            device.executeShellCommand("screencap -p /data/local/tmp/glass-player.png")
            device.waitForIdle()
            clickDescription(R.string.play)
            await("UI Play did not render audio") { main { active.player.isPlaying && active.player.currentPosition > 200 } }
            await("No audio buffers rendered") { main { (active.player.audioDecoderCounters?.renderedOutputBufferCount ?: 0) > 0 } }
            withTimeout(5000) { controller.isPlaying.first { it } }
            clickDescription(R.string.player_pause)
            await("UI Pause did not stop playback") { main { !active.player.playWhenReady } }
            println("PLAYER_UI_OK: cached AAC/M4A decoded; real UI play/pause and rendered audio buffers")
            clickDescription(R.string.player_cover_toggle)
            await("Cover tap must start actual playback") { main { active.player.isPlaying } }
            clickDescription(R.string.player_cover_toggle)
            await("Cover tap must pause actual playback") { main { !active.player.playWhenReady } }
            main { controller.seekTo(8000) }
            await("Cover double-tap seek setup") { main { active.player.currentPosition in 7800..8200 } }
            val cover = requireNotNull(freshControlBounds(context.getString(R.string.player_cover_toggle)))
            val tapX = cover.left + cover.width() * 3 / 4
            device.click(tapX, cover.centerY())
            android.os.SystemClock.sleep(80)
            device.click(tapX, cover.centerY())
            await("Cover double-tap must keep forward seeking") { main { active.player.currentPosition in 12500..13500 } }
            assertFalse("Double-tap must not toggle playback", main { active.player.playWhenReady })
            println("PLAYER_COVER_TAP_OK: single taps play and pause; double tap seeks without toggling; original button still works")


            main { controller.seekTo(8000) }
            await("Seek failed") { main { active.player.currentPosition in 7800..8200 } }
            clickDescription(R.string.previous)
            await("Previous should restart after 3 seconds") { main { active.player.currentMediaItemIndex == 0 && active.player.currentPosition < 3000 } }
            main { controller.pause() }
            clickDescription(R.string.next)
            await("UI Next failed") { main { active.player.currentMediaItem?.mediaId == tracks[1].id } }
            main { controller.pause(); controller.seekTo(0) }
            clickDescription(R.string.previous)
            await("UI Previous failed") { main { active.player.currentMediaItem?.mediaId == tracks[0].id } }
            main { controller.pause() }
            println("PLAYER_TRANSPORT_OK: seek, restart, UI next and previous")

            // Unfolding and folding again must neither restart the activity,
            // nor close the expanded player, nor interrupt the audio.
            try {
                FoldableDisplay.fold()
                val activity = FoldableDisplay.activity()
                main { active.player.repeatMode = Player.REPEAT_MODE_ONE; controller.play() }
                await("Playback before unfolding") { main { active.player.isPlaying } }
                val interrupted = java.util.concurrent.atomic.AtomicBoolean(false)
                val listener = object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (!isPlaying) interrupted.set(true)
                    }
                }
                main { active.player.addListener(listener) }
                try {
                    FoldableDisplay.unfold()
                    assertSame("Unfolding keeps the activity", activity, FoldableDisplay.activity())
                    val unfoldedCover = requireNotNull(freshControlBounds(context.getString(R.string.player_cover_toggle)))
                    val unfoldedPause = requireNotNull(freshControlBounds(context.getString(R.string.player_pause)))
                    device.executeShellCommand("screencap -p /data/local/tmp/foldable-player-unfolded.png")
                    assertTrue("The cover fills its half: $unfoldedCover",
                        unfoldedCover.width() > device.displayWidth * 0.45f)
                    context.dataStore.edit { it[DarkModeKey] = DarkMode.OFF.name }
                    val lightUnfolded = playerMenuBrightness("player-menu-light-unfolded")
                    assertTrue("Light menu once unfolded: $lightUnfolded", lightUnfolded > 0.5f)
                    assertTrue("Controls sit beside the cover: $unfoldedCover / $unfoldedPause",
                        unfoldedPause.centerX() > unfoldedCover.right)
                    checkUnfoldedVideo(requireNotNull(activity))
                    FoldableDisplay.fold()
                    assertSame("Folding keeps the activity", activity, FoldableDisplay.activity())
                    val foldedCover = requireNotNull(freshControlBounds(context.getString(R.string.player_cover_toggle)))
                    val foldedPause = requireNotNull(freshControlBounds(context.getString(R.string.player_pause)))
                    device.executeShellCommand("screencap -p /data/local/tmp/foldable-player-folded.png")
                    assertTrue("Controls are back under the cover", foldedPause.centerY() > foldedCover.bottom)
                    val lightFolded = playerMenuBrightness("player-menu-light-folded")
                    assertTrue("Light menu once folded: $lightFolded", lightFolded > 0.5f)
                    context.dataStore.edit { it[DarkModeKey] = DarkMode.ON.name }
                    val darkFolded = playerMenuBrightness("player-menu-dark-folded")
                    assertTrue("Dark menu in dark mode: $darkFolded", darkFolded < 0.4f)
                    assertFalse("Audio must not stop while folding", interrupted.get())
                } finally {
                    main { active.player.removeListener(listener); controller.pause(); active.player.repeatMode = Player.REPEAT_MODE_OFF }
                }
                println("FOLDABLE_PLAYER_OK: same activity, expanded player and uninterrupted audio")
            } finally {
                context.dataStore.edit { prefs ->
                    before[DarkModeKey]?.let { prefs[DarkModeKey] = it } ?: prefs.remove(DarkModeKey)
                }
                FoldableDisplay.reset()
            }
            main { controller.seekTo(0) }

            // Regression: selecting a single song from Home/Search used to
            // disable Suivant after the radio UI was removed. The explicit
            // click must navigate using the cached related track, even with
            // the emulator completely offline and no radio queue.
            main { active.playQueue(ListQueue("Single-song search", listOf(tracks[0].toMediaItem())), playWhenReady = false) }
            await("Single-song queue was not prepared") {
                main { active.player.mediaItemCount == 1 && active.player.currentMediaItem?.mediaId == tracks[0].id }
            }
            await("Suivant must be available for a standalone YouTube song") { controller.canSkipNext.value }
            clickDescription(R.string.next)
            await("Single-song Suivant must load a real next track without network", 15000) {
                main { active.player.currentMediaItem?.mediaId == tracks[1].id && active.player.mediaItemCount == 2 }
            }
            assertTrue("Single-song next must keep ordinary queue playback", main { active.player.currentMediaItemIndex == 1 })
            main { active.playQueue(ListQueue("Validation locale", tracks.take(2).map { it.toMediaItem() }), playWhenReady = false) }
            await("Original two-track queue was not restored") {
                main { active.player.mediaItemCount == 2 && active.player.currentMediaItemIndex == 0 }
            }
            println("PLAYER_SINGLE_NEXT_OK: offline one-song Suivant advances to cached related track without radio")

            // Random mode: a song tapped on Home is followed by songs from elsewhere, and
            // by the page's own songs again as soon as the setting is off.
            val page = ListQueue("Accueil", tracks.take(2).map { it.toMediaItem() })
            fun queuedIds() = main { (0 until active.player.mediaItemCount).map { active.player.getMediaItemAt(it).mediaId } }
            tracks.drop(2).forEach { track ->
                val song = requireNotNull(active.database.song(track.id).first()).song
                active.database.update(song.copy(isDownloaded = true))
            }
            context.dataStore.edit { it[RandomModeKey] = true }
            await("Random mode was not applied") { active.cachedRandomMode }
            main { controller.playFromPage(page) }
            await("Random mode did not bring songs from elsewhere: ${queuedIds()}") {
                queuedIds().containsAll(tracks.drop(2).map { it.id })
            }
            assertEquals("The tapped song plays first", tracks[0].id, queuedIds().first())
            assertFalse("The page's other songs must not follow", tracks[1].id in queuedIds())
            await("The tapped song must play in random mode") { main { active.player.isPlaying } }
            context.dataStore.edit { it[RandomModeKey] = false }
            await("Random mode was not turned off") { !active.cachedRandomMode }
            main { controller.playFromPage(page) }
            await("Without random mode the page's songs must follow") { queuedIds() == tracks.take(2).map { it.id } }
            tracks.drop(2).forEach { track ->
                val song = requireNotNull(active.database.song(track.id).first()).song
                active.database.update(song.copy(isDownloaded = false))
            }
            main { active.playQueue(ListQueue("Validation locale", tracks.take(2).map { it.toMediaItem() }), playWhenReady = false) }
            await("Original two-track queue was not restored after random mode") {
                main { active.player.mediaItemCount == 2 && active.player.playbackState == Player.STATE_READY && !active.player.isPlaying }
            }
            println("PLAYER_RANDOM_MODE_OK: tapped song then songs from elsewhere; off restores the page queue")

            main { controller.playNext(tracks[2].toMediaItem()); controller.addToQueue(tracks[3].toMediaItem()) }
            await("Queue insert/append failed") { main { active.player.mediaItemCount == 4 } }
            assertEquals(tracks[2].id, main { active.player.getMediaItemAt(1).mediaId })
            assertEquals(tracks[3].id, main { active.player.getMediaItemAt(3).mediaId })
            main { active.player.moveMediaItem(3, 2); active.player.removeMediaItem(2) }
            assertEquals(3, main { active.player.mediaItemCount })
            main { active.player.shuffleModeEnabled = true }
            await("Shuffle state not propagated") { controller.shuffleModeEnabled.value }
            main { active.player.shuffleModeEnabled = false; active.player.repeatMode = Player.REPEAT_MODE_OFF }
            for (expected in listOf(Player.REPEAT_MODE_ALL, Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_OFF)) {
                main { active.player.toggleRepeatMode() }
                await("Repeat state not propagated: $expected") { controller.repeatMode.value == expected }
            }
            val rememberedRepeat = context.dataStore.data.first()[RepeatModeKey]
            val rememberModes = context.dataStore.data.first()[RememberShuffleAndRepeatKey]
            try {
                context.dataStore.edit { it[RememberShuffleAndRepeatKey] = false; it[RepeatModeKey] = Player.REPEAT_MODE_ONE }
                main { active.player.repeatMode = Player.REPEAT_MODE_ALL }
                delay(300)
                assertEquals("Disabled mode memory must not persist repeat changes", Player.REPEAT_MODE_ONE,
                    context.dataStore.data.first()[RepeatModeKey])
                context.dataStore.edit { it[RememberShuffleAndRepeatKey] = true }
                main { active.player.repeatMode = Player.REPEAT_MODE_OFF }
                await("Enabled mode memory must persist repeat changes") {
                    runBlocking { context.dataStore.data.first()[RepeatModeKey] == Player.REPEAT_MODE_OFF }
                }
                println("PLAYER_REPEAT_MEMORY_OK: real repeat changes respect enabled/disabled setting")
            } finally {
                context.dataStore.edit { prefs ->
                    rememberedRepeat?.let { prefs[RepeatModeKey] = it } ?: prefs.remove(RepeatModeKey)
                    rememberModes?.let { prefs[RememberShuffleAndRepeatKey] = it } ?: prefs.remove(RememberShuffleAndRepeatKey)
                }
            }
            main { active.player.setPlaybackSpeed(1.25f) }
            assertEquals(1.25f, main { active.player.playbackParameters.speed }, 0.001f)
            main { active.player.setPlaybackSpeed(1f) }
            println("PLAYER_QUEUE_OK: insert, append, move, remove, shuffle, repeat cycle, speed")

            main {
                active.automixItems.value = listOf(tracks[3].toMediaItem())
                assertTrue(active.playNextAutomix(tracks[3].toMediaItem(), 99))
                assertFalse(active.playNextAutomix(tracks[3].toMediaItem(), 99))
                assertEquals(4, active.player.mediaItemCount)
                assertEquals(tracks[3].id, active.player.getMediaItemAt(1).mediaId)
                active.player.removeMediaItem(1)
                active.automixItems.value = listOf(tracks[3].toMediaItem())
                active.addToQueueAutomix(tracks[3].toMediaItem(), -1)
                active.addToQueueAutomix(tracks[3].toMediaItem(), -1)
                assertEquals(4, active.player.mediaItemCount)
                active.player.removeMediaItem(3)
            }
            println("PLAYER_AUTOMIX_OK: stale positions resolved by ID; consumed suggestions cannot be added twice")

            main { controller.toggleLibrary() }
            await("Library action not persisted") { runBlocking { active.database.song(tracks[0].id).first()?.song?.inLibrary != null } }
            main { controller.toggleLibrary() }
            await("Library removal not persisted") { runBlocking { active.database.song(tracks[0].id).first()?.song?.inLibrary == null } }
            main { controller.toggleLike() }
            await("Like not persisted") { runBlocking { active.database.song(tracks[0].id).first()?.song?.liked == true } }
            main { controller.toggleLike() }
            await("Unlike not persisted") { runBlocking { active.database.song(tracks[0].id).first()?.song?.liked == false } }
            println("PLAYER_LIBRARY_OK: library add/remove and like/unlike persisted locally")

            val originalPlayer = main { active.player }
            context.dataStore.edit { it[AudioTrackPlaybackParamsKey] = false }
            await("AudioTrack change did not recreate actual player") { main { active.player !== originalPlayer } }
            await("Queue lost during audio renderer recreation") { main { active.player.mediaItemCount == 3 && active.player.playbackState == Player.STATE_READY } }
            main { active.player.seekTo(0, 0); controller.pause() }

            main { active.player.setPlaybackSpeed(1.25f); controller.play() }
            val softwarePosition = main { active.player.currentPosition }
            delay(1200)
            assertTrue("Software processing must play audio", main { active.player.currentPosition > softwarePosition + 500 })
            main { controller.pause() }
            val softwarePlayer = main { active.player }
            context.dataStore.edit { it[AudioTrackPlaybackParamsKey] = true }
            await("Re-enabling AudioTrack did not recreate renderer") { main { active.player !== softwarePlayer && active.player.playbackState == Player.STATE_READY } }
            assertEquals(1.25f, main { active.player.playbackParameters.speed }, 0.001f)
            // A renderer switch may restore a paused stream with a pending seek
            // on emulators. Start this playback probe from a known position and
            // wait for actual progress rather than assuming a 1.2 s startup.
            main { active.player.seekTo(0, 0); controller.play() }
            await("AudioTrack processing must play audio after renderer recreation", 10000) {
                main {
                    active.player.playerError == null &&
                        active.player.isPlaying &&
                        active.player.currentPosition > 500
                }
            }
            main { controller.pause(); active.player.setPlaybackSpeed(1f) }
            println("PLAYER_RENDERER_OK: both modes preserve queue/speed and play actual cached audio")


            context.dataStore.edit { it[AudioOffload] = true }
            await("Audio offload preference did not reach player") { main {
                active.player.trackSelectionParameters.audioOffloadPreferences.audioOffloadMode ==
                    androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
            } }
            val durationBefore = before[CrossfadeDurationKey]
            val gaplessBefore = before[CrossfadeGaplessKey]
            try {
                main { active.player.seekTo(0, 17000) }
                context.dataStore.edit {
                    it[CrossfadeEnabledKey] = true
                    it[CrossfadeDurationKey] = 1f
                    it[CrossfadeGaplessKey] = false
                }
                await("Crossfade did not disable incompatible offload") { main {
                    active.player.trackSelectionParameters.audioOffloadPreferences.audioOffloadMode ==
                        androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
                } }
                val beforeCrossfade = main { active.player }
                main { controller.play() }
                await("Crossfade preference did not schedule a real player swap", 12000) { main {
                    active.player !== beforeCrossfade && active.player.currentMediaItem?.mediaId == tracks[2].id
                } }
                await("Crossfade did not restore full player volume", 5000) { main { active.player.volume > 0.99f } }
                main { controller.pause() }
                println("PLAYER_CROSSFADE_OK: changing preference schedules actual overlap/swap; offload excluded")
            } finally {
                context.dataStore.edit { prefs ->
                    prefs[CrossfadeEnabledKey] = false
                    prefs[AudioOffload] = false
                    durationBefore?.let { prefs[CrossfadeDurationKey] = it } ?: prefs.remove(CrossfadeDurationKey)
                    gaplessBefore?.let { prefs[CrossfadeGaplessKey] = it } ?: prefs.remove(CrossfadeGaplessKey)
                }
                main { active.player.seekTo(0, 0); controller.pause() }
            }

            context.dataStore.edit { it[SkipSilenceKey] = true }
            await("Skip-silence preference did not reach actual player") { main { active.player.skipSilenceEnabled } }
            cacheAudio(active.playerCache, tracks[3].id, audio)
            context.dataStore.edit { it[SkipSilenceKey] = false; it[AudioQualityKey] = AudioQuality.LOW.name }
            await("Quality change must clear queued streaming bytes") { active.playerCache.getCachedSpans(tracks[3].id).isEmpty() }
            cacheAudio(active.playerCache, tracks[3].id, audio)
            context.dataStore.edit { it[AudioQualityKey] = AudioQuality.HIGH.name }
            await("High quality must discard previous lower-quality streaming bytes") { active.playerCache.getCachedSpans(tracks[3].id).isEmpty() }
            println("PLAYER_QUALITY_CACHE_OK: LOW then HIGH clears queued streaming bytes; completed shared/private downloads kept")
            assertEquals("Changing quality lost shared download", sharedUri, active.downloadUtil.externalAudioUri(tracks[0].id))
            assertTrue("Playback recreated private download bytes", active.downloadCache.getCachedSpans(tracks[0].id).isEmpty())
            assertTrue("Playback recreated streaming cache bytes", active.playerCache.getCachedSpans(tracks[0].id).isEmpty())
            assertTrue("Changing quality erased another private download", active.downloadCache.isCached(tracks[3].id, 0, audio.size.toLong()))
            main { controller.play() }
            await("Playback after quality change failed") { main { active.player.isPlaying } }
            val volume = device.wait(Until.findObject(By.desc(context.getString(R.string.player_volume))), 10000)
            assertNotNull("Volume must be in the player", volume)
            val volumeBounds = volume!!.visibleBounds
            val previousVolume = active.playerVolume.value
            assertTrue(device.click(volumeBounds.left + volumeBounds.width() / 4, volumeBounds.centerY()))
            await("Visible volume slider must control service volume") { active.playerVolume.value < 0.8f }
            await("Volume must reach the audio player") { main { active.player.volume < 0.8f } }
            main { active.playerVolume.value = previousVolume }
            println("PLAYER_VOLUME_OK: visible slider changes actual player volume")
            clickDescription(R.string.more_options)
            assertNotNull("Player menu opens", device.wait(Until.findObject(By.text(context.getString(R.string.action_download))), 5000))
            delay(1200)
            device.executeShellCommand("screencap -p /data/local/tmp/glass-player-menu.png")
            device.pressBack()
            await("Closing the menu must return to the expanded player") {
                freshControlBounds(context.getString(R.string.player_volume)) != null &&
                    freshControlBounds(context.getString(R.string.next)) != null
            }
            assertEquals("Opening menu must keep the current track", tracks[0].id,
                main { active.player.currentMediaItem?.mediaId })
            println("PLAYER_MENU_OK: menu dismisses back to expanded player with the same track")
            clickDescription(R.string.more_options)
            assertNotNull(
                "Player menu must reopen after Back, not disappear with the prior hide animation",
                device.wait(Until.findObject(By.text(context.getString(R.string.action_download))), 5000),
            )
            var eq = device.wait(Until.findObject(By.text(context.getString(R.string.equalizer))), 3000)
            for (attempt in 0 until 8) {
                if (eq != null) break
                device.swipe(device.displayWidth / 2, device.displayHeight * 8 / 10,
                    device.displayWidth / 2, device.displayHeight * 4 / 10, 35)
                eq = device.findObject(By.text(context.getString(R.string.equalizer)))
            }
            assertNotNull("Built-in equalizer entry", eq)
            assertFalse("System equalizer must be absent", device.hasObject(By.text(context.getString(R.string.system_equalizer))))
            val share = device.findObject(By.text(context.getString(R.string.share)))
            val details = device.findObject(By.text(context.getString(R.string.details)))
            assertNotNull("Share must be in player menu", share)
            assertNotNull("Details must remain in player menu", details)
            assertTrue("Share must precede Details", share!!.visibleBounds.top < details!!.visibleBounds.top)
            // The menu is lazy/scrollable, and Compose can detach an earlier
            // accessibility node while checking Share/Details. Reacquire its
            // actual on-screen bounds and perform a coordinate tap instead of
            // retaining UiObject2 across recompositions.
            val eqLabel = context.getString(R.string.equalizer)
            val eqHeader = context.getString(R.string.equalizer_header)
            var equalizerOpened = false
            repeat(12) {
                if (!equalizerOpened) {
                    val visibleBounds = runCatching {
                        device.findObject(By.text(eqLabel))?.visibleBounds
                    }.getOrNull()
                    if (visibleBounds != null && !visibleBounds.isEmpty) {
                        device.click(visibleBounds.centerX(), visibleBounds.centerY())
                        equalizerOpened = device.wait(Until.hasObject(By.text(eqHeader)), 750)
                    }
                    if (!equalizerOpened) {
                        device.swipe(
                            device.displayWidth / 2, device.displayHeight * 8 / 10,
                            device.displayWidth / 2, device.displayHeight * 4 / 10, 35,
                        )
                        device.waitForIdle()
                    }
                }
            }
            assertTrue("Built-in equalizer screen", equalizerOpened)
            device.pressBack()
            println("PLAYER_EQUALIZER_OK: built-in equalizer remains reachable; system entry absent")
            println("PLAYER_SETTINGS_OK: renderer, skip-silence, cached playback and crossfade verified")
            assertNull("Streaming resolution should not be used for complete cached test audio", active.currentStreamClient.value)
            assertNull(main { active.player.playerError })
        } catch (failure: Throwable) {
            runCatching {
                val hierarchy = java.io.ByteArrayOutputStream()
                device.dumpWindowHierarchy(hierarchy)
                hierarchy.toString("UTF-8").replace("><", ">\n<").lineSequence()
                    .forEach { println("PLAYER_FAILURE_UI: $it") }
                device.executeShellCommand("screencap -p /data/local/tmp/offline-player-failure.png")
            }.onFailure { println("PLAYER_FAILURE_CAPTURE: $it") }
            throw failure
        } finally {
            main { connection?.pause(); connection?.dispose(); service?.takeIf { it.isPlayerReady.value }?.player?.clearMediaItems() }
            scope.cancel()
            service?.let { active -> tracks.forEach { track ->
                (active.downloadUtil.downloadManager.downloadIndex as androidx.media3.exoplayer.offline.WritableDownloadIndex).removeDownload(track.id)
                active.downloadUtil.downloads.value = active.downloadUtil.downloads.value - track.id
                active.downloadCache.removeResource(track.id)
                active.database.song(track.id).first()?.let { active.database.delete(it.song) }
            } }
            (extraSharedUris + listOfNotNull(sharedUri)).forEach { uri ->
                runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri) }
            }
            artwork.delete()
            if (bound) context.unbindService(binding)
            device.pressBack()
            device.waitForIdle()
            context.dataStore.edit { prefs ->
                keys.forEach { key -> before[key]?.let { prefs[key] = it } ?: prefs.remove(key) }
                before[AudioQualityKey]?.let { prefs[AudioQualityKey] = it } ?: prefs.remove(AudioQualityKey)
            }
        }
    }
}
