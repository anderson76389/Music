package fr.makoff.music

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import android.view.accessibility.AccessibilityNodeInfo
import androidx.datastore.preferences.core.edit
import androidx.media3.common.Player
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.navigation.NavHostController
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import fr.makoff.music.constants.ChipSortTypeKey
import fr.makoff.music.constants.LastSeenVersionKey
import fr.makoff.music.constants.LibraryFilter
import fr.makoff.music.constants.SongFilter
import fr.makoff.music.constants.SongFilterKey
import fr.makoff.music.db.InternalDatabase
import fr.makoff.music.db.MusicDatabase
import fr.makoff.music.db.entities.AlbumArtistMap
import fr.makoff.music.db.entities.AlbumEntity
import fr.makoff.music.db.entities.ArtistEntity
import fr.makoff.music.db.entities.Event
import fr.makoff.music.db.entities.PlaylistEntity
import fr.makoff.music.db.entities.PlaylistSongMap
import fr.makoff.music.db.entities.SongAlbumMap
import fr.makoff.music.db.entities.SongArtistMap
import fr.makoff.music.db.entities.SongEntity
import fr.makoff.music.downloads.DownloadAttempt
import fr.makoff.music.downloads.DownloadDiagnostics
import fr.makoff.music.downloads.DownloadFailureCause
import fr.makoff.music.downloads.DownloadOutcome
import fr.makoff.music.downloads.YouTubeCookiesFile
import fr.makoff.music.extensions.toMediaItem
import fr.makoff.music.models.MediaMetadata
import fr.makoff.music.playback.MusicService
import fr.makoff.music.playback.queues.ListQueue
import fr.makoff.music.utils.dataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDateTime
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Touches every reachable control of every screen and checks that the app
 * survives, that Back returns and that something visible happens. A crash ends
 * the instrumentation process, and the last CRAWL_CLICK line names the culprit.
 */
@RunWith(AndroidJUnit4::class)
class ButtonCrawlInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private lateinit var database: MusicDatabase
    private lateinit var service: MusicService
    private val playlist = PlaylistEntity(id = "LPcrawl", name = "Crawl playlist", isLocal = true, bookmarkedAt = LocalDateTime.now())
    private val songs = (1000 until 1000 + SONG_COUNT).map { "crawlSg$it" }

    /** Home stays in the accessibility tree under the expanded player. */
    private var behindPlayer = emptySet<String>()

    private class Control(val label: String, val bounds: Rect, val checkable: Boolean) {
        val identity = "$label|$checkable|${bounds.width()}x${bounds.height()}|${bounds.left}"
    }

    private class Ui(val controls: List<Control>, val labels: Set<String>, val signature: String, val external: Boolean)

    private class CrawlScreen(val name: String, val pages: Int = 3, val budget: Long = 75_000L, val isOpen: () -> Boolean = { true }, val open: () -> Unit)

    private val binding = object : ServiceConnection {
        val service = CompletableFuture<MusicService>()
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            (binder as? MusicService.MusicBinder)?.let { service.complete(it.service) }
        }
        override fun onServiceDisconnected(name: ComponentName?) = Unit
    }

    private fun log(message: String) = Log.i(TAG, message)

    private fun <T> main(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    /** A slow emulator can freeze its own home screen, whose question then covers the app. */
    private fun waitForLauncher() {
        if (mainWindowFocused() || !device.hasObject(By.textContains("Launcher isn't responding"))) return
        android.util.Log.i("ButtonCrawl", "Emulator launcher not responding, waiting for it")
        runCatching { device.findObject(By.text("Wait"))?.click() }
        SystemClock.sleep(500)
    }

    private fun await(message: String, timeout: Long = 15_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (!condition()) {
            waitForLauncher()
            check(SystemClock.elapsedRealtime() < deadline) {
                "$message, focus=${mainWindowFocused()} route=${route()} screen=${readUi().labels.take(40)}"
            }
            SystemClock.sleep(50)
        }
    }

    @Before
    fun prepare() {
        val cover = File(context.filesDir, "crawl-cover.png")
        val bitmap = android.graphics.Bitmap.createBitmap(240, 240, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.rgb(40, 110, 170))
        cover.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        val coverUrl = android.net.Uri.fromFile(cover).toString()
        val now = LocalDateTime.now()
        database = InternalDatabase.newInstance(context)
        runBlocking { database.withTransaction {
            val artist = ArtistEntity("LAcrawlArtist", "Crawl artist", coverUrl, bookmarkedAt = now, isLocal = true)
            val album = AlbumEntity("LBcrawlAlbum", title = "Crawl album", thumbnailUrl = coverUrl, songCount = 12,
                duration = 240, bookmarkedAt = now, isLocal = true)
            database.insert(artist)
            database.insert(album)
            database.insert(AlbumArtistMap(album.id, artist.id, 0))
            database.insert(playlist)
            songs.forEachIndexed { index, id ->
                database.insert(SongEntity(id, "Crawl track ${1000 + index}", duration = 20, thumbnailUrl = coverUrl,
                    liked = true, likedDate = now.minusMinutes(index.toLong()), inLibrary = now.minusMinutes(index.toLong()),
                    totalPlayTime = 60_000L, explicit = index % 5 == 0))
                database.insert(SongArtistMap(id, artist.id, 0))
                if (index < 12) database.insert(SongAlbumMap(id, album.id, index))
                if (index < 40) database.insert(PlaylistSongMap(playlistId = playlist.id, songId = id, position = index))
                if (index < 8) database.insert(Event(songId = id, timestamp = now.minusMinutes(index.toLong()), playTime = 20_000L))
            }
        } }
        runBlocking { context.dataStore.edit { it[LastSeenVersionKey] = BuildConfig.BASE_VERSION_NAME } }
        launch()
        check(context.bindService(Intent(context, MusicService::class.java), binding, Context.BIND_AUTO_CREATE))
        service = binding.service.get(30, TimeUnit.SECONDS)
        await("Player ready") { service.isPlayerReady.value }
        startPlayback()
    }

    /** Real cached audio keeps the player clock running, as when someone browses while listening. */
    private fun startPlayback() {
        val bytes = android.util.Base64.decode(
            instrumentation.context.assets.open("audio/player-aac.m4a.base64").use { it.readBytes() }, android.util.Base64.DEFAULT)
        val played = songs.take(3)
        played.forEach { id ->
            if (service.downloadCache.isCached(id, 0, bytes.size.toLong())) return@forEach
            val hole = service.downloadCache.startReadWrite(id, 0, bytes.size.toLong())
            try {
                val file = service.downloadCache.startFile(id, 0, bytes.size.toLong())
                file.writeBytes(bytes)
                service.downloadCache.commitFile(file, bytes.size.toLong())
            } finally { service.downloadCache.releaseHoleSpan(hole) }
            val length = ContentMetadataMutations()
            ContentMetadataMutations.setContentLength(length, bytes.size.toLong())
            service.downloadCache.applyContentMetadataMutations(id, length)
        }
        val items = played.mapIndexed { index, id ->
            MediaMetadata(id, "Crawl track ${1000 + index}", listOf(MediaMetadata.Artist("LAcrawlArtist", "Crawl artist")), 20,
                thumbnailUrl = android.net.Uri.fromFile(File(context.filesDir, "crawl-cover.png")).toString()).toMediaItem()
        }
        main {
            service.playQueue(ListQueue("Crawl queue", items), playWhenReady = true)
            service.player.repeatMode = Player.REPEAT_MODE_ONE
        }
    }

    @After
    fun finish() {
        runCatching { main { service.player.pause() } }
        runCatching { context.unbindService(binding) }
        val activity = FoldableDisplay.activity()
        instrumentation.runOnMainSync { activity?.finish() }
        database.close()
    }

    private fun launch() {
        context.startActivity(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        await("Main screen", 30_000) { navController() != null }
        SystemClock.sleep(1200)
    }

    private fun navController(): NavHostController? {
        val activity = FoldableDisplay.activity() as? MainActivity ?: return null
        return main { activity.navController?.takeIf { it.currentDestination != null } }
    }

    private fun navigate(route: String) {
        if (navController() == null) launch()
        val controller = navController()!!
        main {
            controller.navigate(route) {
                popUpTo(controller.graph.startDestinationId)
                launchSingleTop = true
            }
        }
        SystemClock.sleep(900)
    }

    private fun route(): String? = navController()?.let { controller -> main { controller.currentDestination?.route } }

    private fun readUi(): Ui {
        val controls = mutableListOf<Control>()
        val labels = linkedSetOf<String>()
        val signature = StringBuilder()
        fun text(node: AccessibilityNodeInfo, depth: Int = 0): String {
            val own = listOfNotNull(node.text, node.contentDescription).joinToString(" ").trim()
            if (own.isNotEmpty() || depth > 4) return own
            return (0 until node.childCount).mapNotNull { node.getChild(it) }
                .joinToString(" ") { text(it, depth + 1) }.trim()
        }
        // Asking for each node again is far slower than starting from an empty cache.
        val fresh = Build.VERSION.SDK_INT >= 34 && instrumentation.uiAutomation.clearCache()
        fun visit(node: AccessibilityNodeInfo) {
            if ((!fresh && !node.refresh()) || !node.isVisibleToUser) return
            val bounds = Rect().also(node::getBoundsInScreen)
            val own = listOfNotNull(node.text, node.contentDescription).joinToString(" ")
            if (own.isNotBlank()) labels += own
            signature.append(own).append(node.isChecked).append(node.isSelected).append(node.isEnabled).append(node.isFocused)
                .append(bounds.toShortString()).append('\n')
            if (node.isClickable && node.isEnabled && bounds.width() > 8 && bounds.height() > 8) {
                controls += Control(text(node).ifEmpty { "(sans nom)" }.replace('\n', ' ').take(60), bounds, node.isCheckable)
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(::visit)
        }
        val root = instrumentation.uiAutomation.rootInActiveWindow
        root?.let(::visit)
        return Ui(controls, labels, signature.toString(), root != null && root.packageName != context.packageName)
    }

    private fun stableUi(): Ui {
        var previous = readUi()
        repeat(6) {
            SystemClock.sleep(150)
            val next = readUi()
            if (next.signature == previous.signature) return next
            previous = next
        }
        return previous
    }

    /** On a slow emulator a late frame makes a gliding list look still: both looks must agree. */
    private fun settledUi(): Ui {
        var previous = stableUi()
        repeat(5) {
            SystemClock.sleep(250)
            val next = stableUi()
            if (next.signature == previous.signature) return next
            previous = next
        }
        return previous
    }

    private fun sameScreen(base: Ui, baseRoute: String?): Boolean {
        val ui = readUi()
        if (ui.external || route() != baseRoute) return false
        return base.labels.isEmpty() || base.labels.count { it in ui.labels } * 10 >= base.labels.size * 6
    }

    private fun scroll(forward: Boolean = true) {
        val x = device.displayWidth / 2
        val low = device.displayHeight * 7 / 10
        val high = device.displayHeight * 3 / 10
        device.swipe(x, if (forward) low else high, x, if (forward) high else low, 30)
        SystemClock.sleep(500)
    }

    private fun nudge(down: Boolean) {
        val x = device.displayWidth / 2
        val middle = device.displayHeight / 2
        val distance = device.displayHeight / 8
        device.swipe(x, middle, x, if (down) middle + distance else middle - distance, 60)
        SystemClock.sleep(500)
    }

    /** Menus and dialogs live in their own window, above the one of the activity. */
    private fun mainWindowFocused(): Boolean =
        FoldableDisplay.activity()?.let { activity -> main { activity.hasWindowFocus() } } ?: false

    private fun back(screen: CrawlScreen, base: Ui, baseRoute: String?) = sameScreen(base, baseRoute) && screen.isOpen()

    private fun restore(screen: CrawlScreen, base: Ui, baseRoute: String?, page: Int) {
        repeat(3) {
            if (back(screen, base, baseRoute)) return
            if (it > 0 && mainWindowFocused() && route() == baseRoute) return@repeat
            device.pressBack()
            SystemClock.sleep(450)
        }
        if (back(screen, base, baseRoute)) return
        reopen(screen)
        repeat(page) { scroll() }
    }

    private fun reopen(screen: CrawlScreen) {
        repeat(4) {
            if (FoldableDisplay.activity() == null || readUi().external || mainWindowFocused()) return@repeat
            device.pressBack()
            SystemClock.sleep(450)
        }
        if (FoldableDisplay.activity() == null || readUi().external || !mainWindowFocused()) launch()
        try {
            screen.open()
        } catch (stuck: IllegalStateException) {
            log("CRAWL_STUCK ${screen.name}|${stuck.message}")
            launch()
            screen.open()
        }
    }

    private fun navigationBarTop(): Int {
        val activity = FoldableDisplay.activity() ?: return device.displayHeight
        val inset = main {
            androidx.core.view.ViewCompat.getRootWindowInsets(activity.window.decorView)
                ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars())?.bottom
        }
        return device.displayHeight - (inset ?: 0)
    }

    /** What the control looks like: icon-only switches say nothing in the accessibility tree. */
    private fun look(bounds: Rect): Int {
        val screen = instrumentation.uiAutomation.takeScreenshot() ?: return 0
        val area = Rect(bounds).apply { if (!intersect(0, 0, screen.width, screen.height)) return 0 }
        val pixels = IntArray(area.width() * area.height())
        val copy = screen.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
        copy.getPixels(pixels, 0, area.width(), area.left, area.top, area.width(), area.height())
        return pixels.contentHashCode()
    }

    private fun crawl(vararg screens: CrawlScreen) {
        val watchdog = StallWatchdog().apply { start() }
        // The mini player and the tabs stay on every screen: once is enough.
        val seenAtBottom = hashSetOf<String>()
        try {
            for (screen in screens) {
                var clicks = 0
                var silent = 0
                val seen = hashSetOf<String>()
                val started = SystemClock.elapsedRealtime()
                watchdog.where = "${screen.name}|ouverture"
                reopen(screen)
                val baseRoute = route()
                val bottom = navigationBarTop()
                val playerTop = miniPlayerBounds(context.getString(R.string.player))?.top ?: Int.MAX_VALUE
                val opened = stableUi().controls
                log("CRAWL_SCREEN ${screen.name} route=$baseRoute controls=${opened.size}")
                opened.forEach { log("CRAWL_CONTROL ${screen.name}|${it.label}|${it.bounds.toShortString()}") }
                pages@ for (page in 0 until screen.pages) {
                    if (page > 0) {
                        val before = readUi().signature
                        scroll()
                        if (readUi().signature == before) break
                    }
                    var base = stableUi()
                    while (true) {
                        val control = stableUi().controls.firstOrNull { candidate ->
                            candidate.identity !in seen && candidate.bounds.centerY() < bottom &&
                                candidate.identity !in seenAtBottom &&
                                (!screen.name.endsWith("player") || candidate.identity !in behindPlayer) && IGNORED.none { candidate.label.contains(it, ignoreCase = true) } &&
                                seen.count { it.startsWith(candidate.label.trimEnd { c -> c.isDigit() }.take(14)) } < MAX_ALIKE
                        } ?: break
                        if (SystemClock.elapsedRealtime() - started > screen.budget) {
                            log("CRAWL_BUDGET ${screen.name} page=$page")
                            break@pages
                        }
                        seen += control.identity
                        if (control.bounds.top >= playerTop) seenAtBottom += control.identity
                        val before = readUi().signature
                        val appearance = look(control.bounds)
                        val preferences = runBlocking { context.dataStore.data.first() }
                        watchdog.where = "${screen.name}|${control.label}"
                        log("CRAWL_CLICK ${screen.name}|${control.label}|${control.bounds.toShortString()}")
                        device.click(control.bounds.centerX(), control.bounds.centerY())
                        clicks++
                        var changed = false
                        val deadline = SystemClock.elapsedRealtime() + 1500
                        while (!changed && SystemClock.elapsedRealtime() < deadline) {
                            SystemClock.sleep(150)
                            changed = readUi().signature != before || route() != baseRoute ||
                                runBlocking { context.dataStore.data.first() } != preferences
                        }
                        if (!changed && look(control.bounds) == appearance) {
                            silent++
                            log("CRAWL_NO_EFFECT ${screen.name}|${control.label}|${control.bounds.toShortString()}")
                        }
                        SystemClock.sleep(250)
                        restore(screen, base, baseRoute, page)
                        if (!back(screen, base, baseRoute)) base = stableUi()
                    }
                }
                log("CRAWL_DONE ${screen.name} clicks=$clicks silent=$silent")
                assertTrue("No control found on ${screen.name}", clicks > 0)
            }
        } finally {
            watchdog.stop()
        }
    }

    /** Reports every time the interface thread stays blocked. */
    private inner class StallWatchdog {
        @Volatile var where = ""
        @Volatile private var running = true
        private val main = Handler(Looper.getMainLooper())
        private val thread = Thread {
            while (running) {
                val asked = SystemClock.elapsedRealtime()
                val latch = java.util.concurrent.CountDownLatch(1)
                val place = where
                main.post { latch.countDown() }
                if (!latch.await(700, TimeUnit.MILLISECONDS)) {
                    val stack = Looper.getMainLooper().thread.stackTrace.take(25).filter { it.className.startsWith("fr.makoff") }
                        .take(3).joinToString(" < ") { "${it.fileName}:${it.lineNumber}" }
                    latch.await(20, TimeUnit.SECONDS)
                    log("CRAWL_STALL ${SystemClock.elapsedRealtime() - asked}ms $place [$stack]")
                }
                SystemClock.sleep(80)
            }
        }
        fun start() = thread.start()
        fun stop() { running = false }
    }

    private fun screen(name: String, route: String = name, pages: Int = 3) = CrawlScreen(name, pages) { navigate(route) }

    private fun library(filter: LibraryFilter) = CrawlScreen("library-${filter.name}", 2) {
        runBlocking { context.dataStore.edit { it[ChipSortTypeKey] = filter.name; it[SongFilterKey] = SongFilter.LIKED.name } }
        navigate("home")
        navigate("library")
    }

    /** A sheet or a menu: opened by tapping the [index]th control carrying this description. */
    private fun menu(name: String, route: String, description: Int, index: Int = 0, pages: Int = 4) = CrawlScreen(name, pages, 130_000L) {
        navigate("home")
        navigate(route)
        val label = context.getString(description)
        await("$name opener", 10_000) { readUi().controls.count { it.label == label } > index }
        val target = readUi().controls.filter { it.label == label }.sortedBy { it.bounds.top }[index]
        device.click(target.bounds.centerX(), target.bounds.centerY())
        SystemClock.sleep(900)
    }

    private fun accountMenu(name: String) = CrawlScreen(name, 2) {
        navigate("home")
        val account = context.getString(R.string.account)
        await("Account button") { readUi().controls.any { it.label.contains(account) } }
        val bounds = readUi().controls.first { it.label.contains(account) }.bounds
        device.click(bounds.centerX(), bounds.centerY())
        SystemClock.sleep(900)
    }

    private fun playerIsExpanded(): Boolean {
        val collapse = context.getString(R.string.player_collapse_label)
        return readUi().labels.any { it.contains(collapse) }
    }

    private fun expandPlayer() {
        navigate("home")
        if (!playerIsExpanded()) {
            val mini = context.getString(R.string.player)
            await("Mini player", 15_000) { miniPlayerBounds(mini) != null }
            val bounds = miniPlayerBounds(mini)!!
            behindPlayer = readUi().controls.map { it.identity }.toSet()
            device.click(bounds.left + bounds.width() / 3, bounds.centerY())
        }
        await("Expanded player", 10_000, ::playerIsExpanded)
        SystemClock.sleep(600)
    }

    private fun miniPlayerBounds(label: String): Rect? {
        fun find(node: AccessibilityNodeInfo): Rect? {
            if (node.contentDescription?.toString() == label && node.isVisibleToUser) return Rect().also(node::getBoundsInScreen)
            for (index in 0 until node.childCount) node.getChild(index)?.let(::find)?.let { return it }
            return null
        }
        return instrumentation.uiAutomation.rootInActiveWindow?.let(::find)
    }

    @Test(timeout = 600_000)
    fun home() = crawl(
        CrawlScreen("home", 6, 330_000L) { navigate("home") },
    )

    @Test(timeout = 600_000)
    fun library() = crawl(
        library(LibraryFilter.LIBRARY),
        library(LibraryFilter.PLAYLISTS),
        library(LibraryFilter.SONGS),
        library(LibraryFilter.ALBUMS),
        library(LibraryFilter.ARTISTS),
        library(LibraryFilter.PODCASTS),
    )

    @Test(timeout = 600_000)
    fun listsAndSearch() = crawl(
        screen("liked", "auto_playlist/liked", 1),
        screen("downloaded", "auto_playlist/downloaded", 1),
        screen("cached", "cache_playlist/cached", 1),
        screen("top", "top_playlist/50", 1),
        screen("playlist", "local_playlist/LPcrawl", 1),
        screen("album", "album/LBcrawlAlbum", 1),
        screen("artist", "artist/LAcrawlArtist", 2),
        screen("artist-songs", "artist/LAcrawlArtist/songs", 1),
        screen("search", "search_input", 1),
        screen("search-result", "search/daft%20punk", 1),
        screen("history", pages = 1),
    )

    @Test(timeout = 600_000)
    fun menus() = crawl(
        menu("menu-album", "album/LBcrawlAlbum", R.string.more_options),
        menu("menu-playlist", "local_playlist/LPcrawl", R.string.more_options),
        menu("menu-song", "artist/LAcrawlArtist/songs", R.string.more_options),
        accountMenu("account-menu"),
    )

    @Test(timeout = 600_000)
    fun playerAndQueue() = crawl(
        CrawlScreen("player", 1, 200_000L, ::playerIsExpanded) { expandPlayer() },
        CrawlScreen("player-menu", 4, 120_000L) {
            expandPlayer()
            val label = context.getString(R.string.more_options)
            val more = readUi().controls.filter { it.label == label }.maxBy { it.bounds.top }
            device.click(more.bounds.centerX(), more.bounds.centerY())
            SystemClock.sleep(900)
        },
        screen("equalizer", pages = 2),
        screen("eq_wizard", pages = 1),
        screen("recognition", pages = 1),
        screen("recognition_history", pages = 1),
    )

    @Test(timeout = 600_000)
    fun settingsPages() = crawl(
        screen("settings", pages = 3),
        screen("settings/content", pages = 8),
        screen("settings/android_auto", pages = 5),
        screen("settings/appearance/theme", pages = 4),
        screen("settings/updater", pages = 2),
    )

    @Test(timeout = 600_000)
    fun settingsPagesWithManyControls() = crawl(
        screen("settings/appearance", pages = 9),
        screen("settings/audio_sources", pages = 5),
        screen("settings/downloads", pages = 3),
        screen("settings/player/video_theme", pages = 4),
    )

    @Test(timeout = 600_000)
    fun settingsPagesForSoundAndStorage() = crawl(
        CrawlScreen("settings/player", 9, 130_000L) { navigate("settings/player") },
        CrawlScreen("settings/audio", 9, 130_000L) { navigate("settings/audio") },
        screen("settings/storage", pages = 4),
        screen("settings/duplicates", pages = 1),
        screen("settings/old_audio", pages = 1),
        screen("settings/backup_restore", pages = 2),
    )

    private fun touch(description: Int) {
        val label = context.getString(description)
        // While the list still glides after a swipe, a tap only stops it.
        fun target(ui: Ui = stableUi()) = ui.controls.firstOrNull { it.label.startsWith(label.take(60)) }
        // A swipe can go past the control, which is then above.
        for (forward in listOf(true, false)) repeat(12) { if (target() == null) scroll(forward) }
        var found: Control? = null
        await("Control $label", 5_000) { target(settledUi()).also { found = it } != null }
        // At the edge of a list only a sliver may be in view, where the touch can reach the bar next to it.
        val sliver = 24 * context.resources.displayMetrics.density
        repeat(2) {
            if (found!!.bounds.height() < sliver) {
                nudge(down = found!!.bounds.centerY() < device.displayHeight / 2)
                target(settledUi())?.let { found = it }
            }
        }
        val bounds = found!!.bounds
        device.click(bounds.centerX(), bounds.centerY())
        SystemClock.sleep(900)
    }

    private fun shows(text: String) = readUi().labels.any { it.contains(text) }

    /** The two tabs of the downloads settings: every control, then what the main ones really do. */
    @Test(timeout = 600_000)
    fun downloadsAndDiagnostics() {
        val now = System.currentTimeMillis()
        fun attempt(index: Int, title: String, outcome: DownloadOutcome, cause: DownloadFailureCause? = null) =
            DownloadAttempt(songs[index], title, outcome, now - 60_000L * (index + 1), now - 50_000L * (index + 1), exported = false,
                cause = cause, bytes = if (outcome == DownloadOutcome.SUCCESS) 4_000_000L else 0L, mime = "audio/mp4", transferMs = 9_000L, tries = 1)
        runBlocking {
            DownloadDiagnostics.clear(context)
            DownloadDiagnostics.record(context, attempt(20, "Crawl saved", DownloadOutcome.SUCCESS))
            DownloadDiagnostics.record(context, attempt(21, "Crawl refused", DownloadOutcome.FAILED, DownloadFailureCause.NETWORK))
            DownloadDiagnostics.record(context, attempt(22, "Crawl stopped", DownloadOutcome.CANCELLED))
        }
        navigate("settings/downloads")
        touch(R.string.download_diag_tab_diagnostics)
        repeat(12) { if (!shows("Crawl stopped")) scroll() }
        touch(R.string.download_diag_failed)
        for (forward in listOf(true, false)) repeat(3) { if (!shows("Crawl refused")) scroll(forward) }
        assertTrue("The failed filter hides the failed download", shows("Crawl refused"))
        // "Crawl refused" can be on screen before the filter is applied.
        await("The failed filter hides the other downloads") { !shows("Crawl saved") && !shows("Crawl stopped") }
        touch(R.string.download_diag_clear)
        touch(android.R.string.ok)
        await("Diagnostics cleared") { DownloadDiagnostics.attempts.value?.isEmpty() == true }

        navigate("home")
        navigate("settings/downloads")
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        main { clipboard.setPrimaryClip(ClipData.newPlainText("test", "not a cookies file")) }
        touch(R.string.youtube_cookies_paste)
        assertTrue("A text that is not a cookies file was accepted", YouTubeCookiesFile.status.value == null)
        val expiry = now / 1000 + 86_400
        main {
            clipboard.setPrimaryClip(ClipData.newPlainText("test", listOf("SAPISID", "LOGIN_INFO")
                .joinToString("\n") { ".youtube.com\tTRUE\t/\tTRUE\t$expiry\t$it\tcrawl-test" }))
        }
        touch(R.string.youtube_cookies_paste)
        await("Pasted cookies saved") { YouTubeCookiesFile.status.value != null }
        await("Delete button shown") { shows(context.getString(R.string.youtube_cookies_delete)) }
        touch(R.string.youtube_cookies_delete)
        touch(android.R.string.ok)
        await("Cookies deleted") { YouTubeCookiesFile.status.value == null }

        runBlocking {
            DownloadDiagnostics.record(context, attempt(20, "Crawl saved", DownloadOutcome.SUCCESS))
            DownloadDiagnostics.record(context, attempt(21, "Crawl refused", DownloadOutcome.FAILED, DownloadFailureCause.NETWORK))
        }
        crawl(
            CrawlScreen("downloads-tab", 3) {
                navigate("home")
                navigate("settings/downloads")
            },
            CrawlScreen("diagnostics-tab", 7, 150_000L) {
                navigate("home")
                navigate("settings/downloads")
                touch(R.string.download_diag_tab_diagnostics)
            },
        )
    }

    @Test(timeout = 600_000)
    fun onlinePages() = crawl(
        screen("mood_and_genres", pages = 1),
        screen("new_release", pages = 1),
        screen("charts_screen", pages = 1),
        screen("account", pages = 1),
    )

    /** The same controls once the phone is unfolded, where most screens are laid out differently. */
    @Test(timeout = 600_000)
    fun unfolded() {
        launch()
        FoldableDisplay.unfold()
        try {
            crawl(
                CrawlScreen("unfolded-player", 1, 130_000L, ::playerIsExpanded) { expandPlayer() },
                screen("unfolded-home", "home", 1),
                screen("unfolded-library", "library", 1),
                screen("unfolded-playlist", "local_playlist/LPcrawl", 1),
                screen("unfolded-settings", "settings", 1),
                screen("unfolded-downloads", "settings/downloads", 1),
                accountMenu("unfolded-account-menu"),
            )
        } finally {
            FoldableDisplay.reset()
        }
    }

    /** Pictures of every screen on both displays of a foldable phone. */
    @Test(timeout = 600_000)
    fun everyScreenOnBothDisplays() {
        val folder = File(context.getExternalFilesDir(null), "screens").apply { deleteRecursively(); mkdirs() }
        fun capture(name: String) {
            val screen = instrumentation.uiAutomation.takeScreenshot() ?: return
            File(folder, "$name.webp").outputStream().use {
                @Suppress("DEPRECATION")
                screen.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                    .compress(android.graphics.Bitmap.CompressFormat.WEBP, 60, it)
            }
        }
        fun clickLowest(description: Int) {
            val label = context.getString(description)
            val control = readUi().controls.filter { it.label == label }.maxBy { it.bounds.top }
            device.click(control.bounds.centerX(), control.bounds.centerY())
            SystemClock.sleep(900)
        }
        val screens = listOf(
            screen("home", pages = 3),
            library(LibraryFilter.LIBRARY), library(LibraryFilter.PLAYLISTS), library(LibraryFilter.SONGS),
            library(LibraryFilter.ALBUMS), library(LibraryFilter.ARTISTS), library(LibraryFilter.PODCASTS),
            screen("liked", "auto_playlist/liked", 1),
            screen("downloaded", "auto_playlist/downloaded", 1),
            screen("cached", "cache_playlist/cached", 1),
            screen("top", "top_playlist/50", 1),
            screen("playlist", "local_playlist/LPcrawl", 2),
            screen("album", "album/LBcrawlAlbum", 1),
            screen("artist", "artist/LAcrawlArtist", 2),
            screen("artist-songs", "artist/LAcrawlArtist/songs", 1),
            screen("search", "search_input", 1),
            screen("search-result", "search/daft%20punk", 1),
            screen("history", pages = 1),
            screen("mood_and_genres", pages = 1),
            screen("new_release", pages = 1),
            screen("charts_screen", pages = 1),
            screen("account", pages = 1),
            screen("equalizer", pages = 2),
            screen("eq_wizard", pages = 1),
            screen("recognition", pages = 1),
            screen("recognition_history", pages = 1),
            screen("settings", pages = 2),
            screen("settings/content", pages = 2),
            screen("settings/android_auto", pages = 1),
            screen("settings/appearance", pages = 2),
            screen("settings/appearance/theme", pages = 2),
            screen("settings/player", pages = 2),
            screen("settings/player/video_theme", pages = 2),
            screen("settings/audio", pages = 2),
            screen("settings/audio_sources", pages = 2),
            screen("settings/downloads", pages = 2),
            screen("settings/storage", pages = 2),
            screen("settings/duplicates", pages = 1),
            screen("settings/old_audio", pages = 1),
            screen("settings/backup_restore", pages = 1),
            screen("settings/updater", pages = 1),
            menu("menu-album", "album/LBcrawlAlbum", R.string.more_options, pages = 1),
            menu("menu-song", "artist/LAcrawlArtist/songs", R.string.more_options, pages = 1),
            CrawlScreen("player", 1) { expandPlayer() },
            CrawlScreen("player-menu", 1) { expandPlayer(); clickLowest(R.string.more_options) },
        )
        try {
            for ((display, change) in listOf("folded" to FoldableDisplay::fold, "unfolded" to FoldableDisplay::unfold)) {
                launch()
                change()
                for (screen in screens) {
                    reopen(screen)
                    repeat(screen.pages) { page ->
                        if (page > 0) scroll()
                        capture("${screen.name.replace('/', '-')}-$page-$display")
                    }
                }
            }
        } finally {
            FoldableDisplay.reset()
        }
    }

    /** Main-thread cost per frame. The emulator draws in software, so the GPU part is left out. */
    @Test(timeout = 240_000)
    fun smoothness() {
        fun measure(name: String, action: () -> Unit) {
            val frames = java.util.Collections.synchronizedList(mutableListOf<Long>())
            val thread = HandlerThread("frames").apply { start() }
            val window = FoldableDisplay.activity()!!.window
            val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
                frames += (metrics.getMetric(FrameMetrics.INPUT_HANDLING_DURATION) +
                    metrics.getMetric(FrameMetrics.ANIMATION_DURATION) +
                    metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) +
                    metrics.getMetric(FrameMetrics.DRAW_DURATION)) / 1000
            }
            main { window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper)) }
            val started = SystemClock.elapsedRealtime()
            val cpu = android.os.Process.getElapsedCpuTime()
            action()
            val duration = SystemClock.elapsedRealtime() - started
            val used = android.os.Process.getElapsedCpuTime() - cpu
            main { window.removeOnFrameMetricsAvailableListener(listener) }
            thread.quitSafely()
            val sorted = frames.toList().sorted()
            fun percentile(value: Int) = sorted.getOrElse(sorted.size * value / 100) { 0L } / 1000.0
            log("SMOOTHNESS $name frames=${sorted.size} p50=${percentile(50)}ms p90=${percentile(90)}ms p99=${percentile(99)}ms " +
                "over16=${sorted.count { it > 16_600 } * 100 / sorted.size.coerceAtLeast(1)}% " +
                "main=${sorted.sum() / duration.coerceAtLeast(1) / 10.0}% cpu=${used * 100 / duration}%")
        }
        fun flings(count: Int) = repeat(count) {
            val x = device.displayWidth / 2
            val up = it % 6 < 4
            device.swipe(x, device.displayHeight * (if (up) 65 else 35) / 100, x, device.displayHeight * (if (up) 35 else 65) / 100, 6)
            SystemClock.sleep(700)
        }
        library(LibraryFilter.SONGS).open()
        await("Playing") { main { service.player.isPlaying } }
        SystemClock.sleep(3000)
        repeat(2) { pass ->
            measure("immobile-en-lecture#$pass") { SystemClock.sleep(6000) }
            measure("defilement-titres-en-lecture#$pass") { flings(12) }
        }
        navigate("local_playlist/LPcrawl")
        measure("defilement-playlist") { flings(10) }
        library(LibraryFilter.LIBRARY).open()
        measure("defilement-bibliotheque") { flings(8) }
        navigate("home")
        SystemClock.sleep(2000)
        measure("defilement-accueil") { flings(10) }
        expandPlayer()
        SystemClock.sleep(1500)
        measure("lecteur-ouvert") { SystemClock.sleep(6000) }
        measure("ouvrir-fermer-lecteur") {
            repeat(5) {
                device.pressBack()
                SystemClock.sleep(900)
                expandPlayer()
            }
        }
    }

    /** The categories above Home react to a tap at once, before their page is loaded. */
    @Test(timeout = 180_000)
    fun homeCategories() {
        navigate("home")
        fun chip(label: String? = null): AccessibilityNodeInfo? {
            fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
                val bounds = Rect().also(node::getBoundsInScreen)
                if (node.isCheckable && node.isClickable && bounds.top in 80..100 &&
                    (label == null || textOf(node) == label)) return node
                for (index in 0 until node.childCount) node.getChild(index)?.let(::find)?.let { return it }
                return null
            }
            if (Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
            return instrumentation.uiAutomation.rootInActiveWindow?.let(::find)
        }
        await("Home categories", 40_000) { chip() != null }
        SystemClock.sleep(3000)
        val label = textOf(chip()!!)
        fun follow(step: String): Boolean {
            val started = SystemClock.elapsedRealtime()
            var selected = false
            while (SystemClock.elapsedRealtime() - started < 5000) {
                val node = chip(label)
                val state = node?.let { "checked=${it.isChecked} selected=${it.isSelected} ${Rect().also(it::getBoundsInScreen).toShortString()}" }
                log("CATEGORY $step +${SystemClock.elapsedRealtime() - started}ms $label $state")
                selected = selected || node?.isChecked == true || node?.isSelected == true
                SystemClock.sleep(250)
            }
            return selected
        }
        val bounds = Rect().also(chip(label)!!::getBoundsInScreen)
        device.click(bounds.centerX(), bounds.centerY())
        val byTouch = follow("touch")
        if (!byTouch) {
            chip(label)!!.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            follow("action")
        }
        assertTrue("Category $label did not react to a tap", byTouch)
    }

    private fun textOf(node: AccessibilityNodeInfo): String = listOfNotNull(node.text, node.contentDescription)
        .joinToString(" ").ifEmpty { (0 until node.childCount).mapNotNull { node.getChild(it) }.joinToString(" ") { textOf(it) } }

    private companion object {
        const val TAG = "ButtonCrawl"
        const val SONG_COUNT = 400
        /** Rows of one list all behave the same: a few of them are enough. */
        const val MAX_ALIKE = 3
        // Ends the test process on purpose.
        val IGNORED = listOf("Restart")
    }
}
