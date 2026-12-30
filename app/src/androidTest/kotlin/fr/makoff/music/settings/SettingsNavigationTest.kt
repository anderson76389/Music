package fr.makoff.music.settings

import coil3.disk.directory
import coil3.imageLoader
import android.app.Activity
import android.content.Intent
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import fr.makoff.music.ui.screens.settings.DarkMode
import fr.makoff.music.db.entities.PlaylistEntity
import fr.makoff.music.db.entities.PlaylistSongMap
import fr.makoff.music.db.entities.SongEntity
import fr.makoff.music.widget.PlaylistWidgetReceiver
import fr.makoff.music.MainActivity
import fr.makoff.music.BuildConfig
import fr.makoff.music.R
import fr.makoff.music.constants.*
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import fr.makoff.music.playback.audio.SoundEffect
import fr.makoff.music.utils.dataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsNavigationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private fun label(id: Int) = context.getString(id)

    private data class VisibleControl(val text: String, val checkable: Boolean, val bounds: android.graphics.Rect)

    private fun visibleControls(): List<VisibleControl> {
        val result = mutableListOf<VisibleControl>()
        fun visit(node: android.view.accessibility.AccessibilityNodeInfo) {
            try {
                if (!node.refresh()) return
                if (node.isVisibleToUser) {
                    val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
                    if (bounds.width() > 20 && bounds.height() > 8) {
                        result += VisibleControl(node.text?.toString().orEmpty(), node.isCheckable, bounds)
                    }
                }
                for (index in 0 until node.childCount) node.getChild(index)?.let(::visit)
            } finally { node.recycle() }
        }
        instrumentation.uiAutomation.rootInActiveWindow?.let(::visit)
        return result
    }

    private fun findText(id: Int): android.graphics.Rect = findText(label(id))

    private fun findText(text: String, ready: () -> Boolean = { true }): android.graphics.Rect {
        fun current() = visibleControls().firstOrNull { it.text == text }?.bounds?.takeIf { ready() }
        // Accessibility actions are queued on the app main thread. Give a newly
        // opened screen/dialog a chance to compose before injecting scroll gestures.
        val appearDeadline = SystemClock.elapsedRealtime() + 2000
        do {
            current()?.let { return it }
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < appearDeadline)
        // Scroll along the padded edge, away from clickable setting rows. On slow
        // API 36 emulators a swipe starting on a destructive action can otherwise
        // trigger its confirmation dialog and hide the control being searched.
        val x = (device.displayWidth - (8 * context.resources.displayMetrics.density).toInt()).coerceAtLeast(1)
        val top = device.displayHeight * 3 / 10
        val bottom = device.displayHeight * 8 / 10
        for ((forward, limit) in listOf(true to 30, false to 60)) {
            var previous = ""
            var unchanged = 0
            for (attempt in 0 until limit) {
                device.swipe(x, if (forward) bottom else top, x, if (forward) top else bottom, 55)
                device.waitForIdle()
                current()?.let { return it }
                val signature = visibleControls().joinToString { it.text + it.bounds.toShortString() }
                unchanged = if (signature == previous) unchanged + 1 else 0
                previous = signature
                if (unchanged >= 2) break
            }
        }
        captureFailure()
        error("Missing control: $text; visible: ${visibleControls().map { it.text }.filter(String::isNotBlank)}")
    }

    private fun freshDescriptionBounds(label: String): android.graphics.Rect? {
        fun find(node: android.view.accessibility.AccessibilityNodeInfo): android.graphics.Rect? {
            try {
                if (!node.refresh()) return null
                if (node.isVisibleToUser && node.contentDescription?.toString() == label) {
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

    /** Wait for a freshly composed header, not a stale accessibility node. */
    private fun tapAccountHeader() {
        val deadline = SystemClock.elapsedRealtime() + 30_000L
        var bounds: android.graphics.Rect? = null
        val automation = instrumentation.uiAutomation
        do {
            automation.serviceInfo = automation.serviceInfo
            bounds = freshDescriptionBounds(label(R.string.account))
            if (bounds != null && !bounds.isEmpty) break
            SystemClock.sleep(250)
        } while (SystemClock.elapsedRealtime() < deadline)
        if (bounds == null || bounds.isEmpty) captureFailure()
        assertNotNull("Account header is visible", bounds)
        val target = requireNotNull(bounds)
        assertFalse("Account header has touch bounds", target.isEmpty)
        assertTrue("Tap account header", device.click(target.centerX(), target.centerY()))
        device.waitForIdle(2_500L)
    }

    /**
     * A previous, independent instrumentation suite makes the blue artwork
     * fixture. The real backup/restore check executed between suites may
     * restore the WorkManager row without preserving this test-owned image.
     * Recreate only that local fixture before navigating to Download history:
     * the UI must still decode and actually draw the saved file URI.
     */
    private fun ensureHistoryArtworkFixture() {
        val title = "Liked album routing test"
        val work = runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            androidx.work.WorkManager.getInstance(context)
                .getWorkInfosByTag(fr.makoff.music.downloads.FolderAudioDownloads.TAG).get()
                .firstOrNull {
                    it.state == androidx.work.WorkInfo.State.SUCCEEDED &&
                        it.tags.contains(fr.makoff.music.downloads.FolderAudioDownloads.TITLE_TAG + title)
                }
        }
        assertNotNull("Completed download-history fixture exists", work)
        val uri = android.net.Uri.parse(requireNotNull(work!!.outputData.getString("thumbnail")))
        assertEquals("file", uri.scheme)
        val path = java.io.File(requireNotNull(uri.path))
        assertTrue(
            "Artwork fixture must stay in app-private test storage",
            path.canonicalPath.startsWith(context.filesDir.canonicalPath + "/history-liked-cover-"),
        )
        if (!path.isFile) {
            val image = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(android.graphics.Color.BLUE)
                path.outputStream().use {
                    assertTrue("Blue fixture encoded", image.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it))
                }
            } finally {
                image.recycle()
            }
        }
        val decoded = android.graphics.BitmapFactory.decodeFile(path.absolutePath)
        assertNotNull("Artwork fixture is decodable after backup restore", decoded)
        try {
            val pixel = decoded!!.getPixel(decoded.width / 2, decoded.height / 2)
            assertTrue("Artwork fixture is blue", android.graphics.Color.blue(pixel) > 140 && android.graphics.Color.red(pixel) < 90)
        } finally {
            decoded?.recycle()
        }
    }

    private fun captureFailure() {
        runCatching {
            device.executeShellCommand("screencap -p /data/local/tmp/settings-failure.png")
            val xml = java.io.ByteArrayOutputStream()
            device.dumpWindowHierarchy(xml)
            xml.toString("UTF-8").replace("><", ">\n<").lineSequence().forEach { println("SETTINGS_FAILURE_UI: $it") }
        }
    }

    private fun keyboardShown() =
        device.executeShellCommand("dumpsys input_method").contains("mInputShown=true")

    private fun open(id: Int, switchOnly: Boolean = false) {
        var title = findText(id)
        // A scrolled row may remain in the accessibility tree underneath the fixed app bar.
        val safeTop = (96 * context.resources.displayMetrics.density).toInt()
        repeat(3) {
            if (title.top < safeTop) {
                val safeX = (device.displayWidth - (8 * context.resources.displayMetrics.density).toInt()).coerceAtLeast(1)
                device.swipe(safeX, device.displayHeight * 3 / 10,
                    safeX, device.displayHeight * 8 / 10, 40)
                device.waitForIdle()
                title = findText(id)
            }
        }
        assertTrue("Control is below the app bar: ${label(id)}", title.top >= safeTop)
        val text = label(id)
        // The list can still be settling after a scroll, so locate the switch again for each attempt.
        fun findSwitch(): android.graphics.Rect? = if (switchOnly) {
            title = findText(id)
            val control = visibleControls().filter { it.checkable }.minByOrNull {
                kotlin.math.abs(it.bounds.centerY() - title.centerY())
            }
            assertNotNull("Switch for $text", control)
            assertTrue("Switch belongs to $text row",
                kotlin.math.abs(control!!.bounds.centerY() - title.centerY()) < 150)
            control.bounds
        } else null
        var switchBounds: android.graphics.Rect? = null
        fun visit(node: android.view.accessibility.AccessibilityNodeInfo,
                  parentAction: android.view.accessibility.AccessibilityNodeInfo?): Boolean {
            try {
                if (!node.refresh()) return false
                val action = if (node.isClickable && node.isEnabled) node else parentAction
                val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
                if (switchOnly && node.isCheckable && node.isEnabled && node.isVisibleToUser && bounds == switchBounds) {
                    return node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                }
                if (!switchOnly && node.isVisibleToUser && node.text?.toString() == text && action != null) {
                    // Invoke the actual UI callback without a fling consuming a physical tap.
                    return action.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                }
                for (index in 0 until node.childCount) {
                    val child = node.getChild(index) ?: continue
                    if (visit(child, action)) return true
                }
                return false
            } finally { node.recycle() }
        }
        // Scrolling/recreation can replace accessibility nodes between lookup and action.
        var activated = false
        repeat(3) {
            if (!activated) {
                switchBounds = findSwitch()
                val root = instrumentation.uiAutomation.rootInActiveWindow
                activated = root != null && visit(root, null)
                if (!activated) SystemClock.sleep(300)
            }
        }
        if (!activated) captureFailure()
        assertTrue("Activate $text", activated)
        // Compose can animate indefinitely (marquee, glass or video thumbnails).
        // waitForIdleSync() has no timeout and previously stalled the API 36 run
        // for fifteen minutes. Keep the UI callback assertion, then use a bounded
        // idle wait: later checks still verify each setting's actual persisted value.
        SystemClock.sleep(500)
        device.waitForIdle(2_500L)
    }

    private fun assertNoRemovedEntries() {
        assertFalse(device.hasObject(By.text(label(R.string.integrations))))
        assertFalse(device.hasObject(By.text(label(R.string.about))))
        assertFalse(device.hasObject(By.text(label(R.string.changelog))))
        assertFalse(device.hasObject(By.text(label(R.string.disable_screenshot))))
        for (id in listOf(R.string.privacy, R.string.sleep_timer, R.string.alarm, R.string.lyrics, R.string.system_equalizer)) {
            assertFalse("Removed entry remains: ${label(id)}", device.hasObject(By.text(label(id))))
        }
        assertFalse(device.hasObject(By.textContains("Last.fm")))
        assertFalse(device.hasObject(By.textContains("Discord")))
        assertFalse(device.hasObject(By.textContains("AI lyrics translation")))
        assertFalse(device.hasObject(By.textContains("Listen Together")))
    }

    private fun awaitPreference(label: String, condition: suspend () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 5000
        while (!runBlocking { condition() }) {
            if (SystemClock.elapsedRealtime() >= deadline) {
                captureFailure()
                error("Preference did not change: $label")
            }
            SystemClock.sleep(50)
        }
    }

    private fun resumedMainActivity(): Activity? {
        var activity: Activity? = null
        instrumentation.runOnMainSync {
            activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .firstOrNull { it is MainActivity }
        }
        return activity
    }

    private fun awaitThemeRestart(previous: Activity?) {
        assertNotNull("Activity before theme change", previous)
        val deadline = SystemClock.elapsedRealtime() + 15000
        while (SystemClock.elapsedRealtime() < deadline) {
            val current = resumedMainActivity()
            if (current != null && current !== previous) {
                device.waitForIdle()
                findText(R.string.liquid_glass_theme)
                println("GLASS_RESTART_OK: activity recreated and appearance route restored")
                return
            }
            SystemClock.sleep(100)
        }
        error("Theme change did not recreate the activity")
    }

    private fun toggleAndRestore(id: Int, key: Preferences.Key<Boolean>, default: Boolean, effect: (() -> Boolean)? = null, clicker: (Int) -> Unit = { open(it) }) {
        val original = runBlocking { context.dataStore.data.first()[key] }
        val before = original ?: default
        try {
            val initialActivity = if (key == LiquidGlassEnabledKey) resumedMainActivity() else null
            clicker(id)
            awaitPreference(label(id)) { context.dataStore.data.first()[key] == !before }
            if (key == LiquidGlassEnabledKey) awaitThemeRestart(initialActivity)
            effect?.let { assertEquals("Consumer follows ${key.name}", !before, it()) }
            if (key == LiquidGlassEnabledKey && !before) {
                device.executeShellCommand("screencap -p /data/local/tmp/glass-settings-enabled.png")
                device.pressBack()
                device.pressBack()
                val account = device.wait(Until.findObject(By.desc(label(R.string.account))), 10000)
                assertNotNull("Home remains usable with glass enabled", account)
                device.waitForIdle()
                device.executeShellCommand("screencap -p /data/local/tmp/glass-home-enabled.png")
                account!!.click()
                open(R.string.settings)
                open(R.string.appearance)
            }
            val themedActivity = if (key == LiquidGlassEnabledKey) resumedMainActivity() else null
            clicker(id)
            awaitPreference(label(id) + " restored") { context.dataStore.data.first()[key] == before }
            if (key == LiquidGlassEnabledKey) awaitThemeRestart(themedActivity)
            effect?.let { assertEquals("Consumer restored ${key.name}", before, it()) }
            println("SETTINGS_TOGGLE_OK: ${label(id)} (${key.name}), stored and restored")
        } finally {
            runBlocking { context.dataStore.edit { prefs -> original?.let { prefs[key] = it } ?: prefs.remove(key) } }
        }
    }

    @Test(timeout = 90000) fun glassReferenceInLightAndDark() {
        val original = runBlocking { context.dataStore.data.first() }
        val localeManager = if (android.os.Build.VERSION.SDK_INT >= 33)
            context.getSystemService(android.app.LocaleManager::class.java) else null
        val originalLocales = if (android.os.Build.VERSION.SDK_INT >= 33)
            localeManager?.applicationLocales else null
        try {
            // The Library chip is a persisted user preference. Select the
            // playlists view explicitly so this visual test is independent of
            // another test's last-used library tab.
            runBlocking { context.dataStore.edit {
                it[LiquidGlassEnabledKey] = true
                it[DarkModeKey] = DarkMode.OFF.name
                it[ChipSortTypeKey] = LibraryFilter.PLAYLISTS.name
            } }
            context.startActivity(Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            val account = device.wait(Until.findObject(By.desc(label(R.string.account))), 15000)
            assertNotNull("Glass home remains accessible", account)
            device.waitForIdle()
            device.executeShellCommand("screencap -p /data/local/tmp/glass-home-light.png")
            account!!.click()
            open(R.string.settings)
            open(R.string.appearance)
            device.executeShellCommand("screencap -p /data/local/tmp/glass-settings-light.png")
            runBlocking { context.dataStore.edit { it[DarkModeKey] = DarkMode.ON.name } }
            SystemClock.sleep(1200)
            device.waitForIdle()
            findText(R.string.liquid_glass_theme)
            device.executeShellCommand("screencap -p /data/local/tmp/glass-settings-dark.png")
            device.pressBack()
            device.pressBack()
            assertTrue("Dark glass home remains accessible", device.wait(Until.hasObject(By.desc(label(R.string.account))), 10000))
            device.executeShellCommand("screencap -p /data/local/tmp/glass-home-dark.png")
            println("GLASS_APPEARANCES_OK: light and dark glass home/settings captured")
            runBlocking { context.dataStore.edit { it[AppLanguageKey] = "fr"; it[DarkModeKey] = DarkMode.OFF.name } }
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                localeManager!!.applicationLocales = android.os.LocaleList.forLanguageTags("fr")
            }
            context.startActivity(Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            assertTrue("French navigation is visible", device.wait(Until.hasObject(By.text("Bibliothèque")), 15000))
            device.findObjects(By.text("Bibliothèque")).maxByOrNull { it.visibleBounds.top }!!.click()
            assertTrue("Playlist library is visible", device.wait(Until.hasObject(By.text("Playlists")), 10000))
            SystemClock.sleep(1000)
            val title = device.findObjects(By.text("Bibliothèque")).minByOrNull { it.visibleBounds.top }
            assertNotNull("Full French library title", title)
            assertTrue("Library title must stay on one line",
                title!!.visibleBounds.height() < 48 * context.resources.displayMetrics.density)
            device.executeShellCommand("screencap -p /data/local/tmp/glass-library-fr.png")
            println("LIBRARY_TITLE_OK: French title remains on one line; library and create button captured")
        } finally {
            runBlocking { context.dataStore.edit { prefs ->
                original[LiquidGlassEnabledKey]?.let { prefs[LiquidGlassEnabledKey] = it } ?: prefs.remove(LiquidGlassEnabledKey)
                original[DarkModeKey]?.let { prefs[DarkModeKey] = it } ?: prefs.remove(DarkModeKey)
                original[AppLanguageKey]?.let { prefs[AppLanguageKey] = it } ?: prefs.remove(AppLanguageKey)
                original[ChipSortTypeKey]?.let { prefs[ChipSortTypeKey] = it } ?: prefs.remove(ChipSortTypeKey)
            } }
            val activity = resumedMainActivity()
            instrumentation.runOnMainSync { activity?.finish() }
            if (android.os.Build.VERSION.SDK_INT >= 33 && originalLocales != null) {
                localeManager!!.applicationLocales = originalLocales
            }
        }
    }

    @Test(timeout = 180000) fun accountControlsAndReadableDownloadDialog() {
        val original = runBlocking { context.dataStore.data.first() }
        device.executeShellCommand("cmd connectivity airplane-mode enable")
        val database = fr.makoff.music.db.InternalDatabase.newInstance(context)
        val fixture = fr.makoff.music.db.entities.SongEntity("accountTest", "Conserver ma bibliothèque")
        try {
            runBlocking(kotlinx.coroutines.Dispatchers.IO) { database.insert(fixture) }
            runBlocking { context.dataStore.edit {
                it[LiquidGlassEnabledKey] = true
                it[InnerTubeCookieKey] = "SAPISID=local-test-only"
                it[AccountNameKey] = "RYU 🌍🔥 — Compte de validation"
                it[DefaultOpenTabKey] = "HOME"
                it[UseLoginForBrowse] = false
                it[YtmSyncKey] = false
                it[AutoDownloadOnLikeKey] = false
            } }
            context.startActivity(Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            tapAccountHeader()
            findText(R.string.action_logout)
            device.executeShellCommand("screencap -p /data/local/tmp/glass-account-readable.png")
            open(R.string.more_content, switchOnly = true)
            awaitPreference("Authenticated browse enabled") {
                context.dataStore.data.first()[UseLoginForBrowse] == true
            }
            assertTrue("Browse switch reaches actual YouTube client",
                fr.makoff.music.innertube.YouTube.useLoginForBrowse)
            open(R.string.more_content, switchOnly = true)
            awaitPreference("Authenticated browse disabled") {
                context.dataStore.data.first()[UseLoginForBrowse] == false
            }
            assertFalse(fr.makoff.music.innertube.YouTube.useLoginForBrowse)
            open(R.string.yt_sync, switchOnly = true)
            awaitPreference("Automatic sync enabled") { context.dataStore.data.first()[YtmSyncKey] == true }
            open(R.string.yt_sync, switchOnly = true)
            awaitPreference("Automatic sync disabled") { context.dataStore.data.first()[YtmSyncKey] == false }
            open(R.string.token_hidden)
            open(R.string.token_shown)
            // The editor opens with the keyboard, which can hide its buttons on a small screen.
            val keyboardDeadline = SystemClock.elapsedRealtime() + 3000
            while (!keyboardShown() && SystemClock.elapsedRealtime() < keyboardDeadline) SystemClock.sleep(200)
            // Back also closes the editor when the keyboard is not ready to take it, so use it only for a hidden button.
            // A slow keyboard can still slide over the button: swiping there to look for it would type words.
            device.waitForIdle()
            var steady = 0
            val cancelDeadline = SystemClock.elapsedRealtime() + 15_000
            while (steady < 3 && SystemClock.elapsedRealtime() < cancelDeadline) {
                if (visibleControls().any { it.text == label(android.R.string.cancel) }) steady++
                else {
                    steady = 0
                    if (keyboardShown()) device.pressBack()
                }
                SystemClock.sleep(500)
            }
            open(android.R.string.cancel)
            open(R.string.switch_youtube_channel)
            findText(R.string.switch_youtube_channel)
            device.pressBack()
            device.waitForIdle()
            assertEquals("Leaving the channel choice keeps the session",
                "SAPISID=local-test-only", fr.makoff.music.innertube.YouTube.cookie)
            tapAccountHeader()
            open(R.string.action_logout)
            open(R.string.logout_keep)
            awaitPreference("Logout removes saved session") {
                context.dataStore.data.first()[InnerTubeCookieKey].isNullOrBlank()
            }
            assertTrue("Logout clears live YouTube session", fr.makoff.music.innertube.YouTube.cookie.isNullOrBlank())
            assertNotNull("Keep option preserves local library",
                runBlocking { database.song(fixture.id).first() })
            device.waitForIdle()
            tapAccountHeader()
            open(R.string.settings)
            open(R.string.storage)
            open(R.string.download_format_unified)
            SystemClock.sleep(700)
            device.executeShellCommand("screencap -p /data/local/tmp/glass-selection-readable.png")
            device.pressBack()
            println("ACCOUNT_ACTIONS_OK: authenticated browse reaches client, sync preference persists, token opens, channel choice can be left, logout keeps local library")
            println("READABLE_DIALOG_OK: Liquid Glass account and real download selection captured")
        } finally {
            runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                database.song(fixture.id).first()?.let { database.delete(it.song) }
                context.dataStore.updateData { original }
            }
            database.close()
            val activity = resumedMainActivity()
            instrumentation.runOnMainSync { activity?.finish() }
            device.executeShellCommand("cmd connectivity airplane-mode disable")
        }
    }

    @Test(timeout = 45000) fun updateNotificationOpensIntegratedInstaller() {
        val url = "https://github.com/anderson76389/Music/releases/download/test-notification-no-apk/Metrolist.apk"
        val release = fr.makoff.music.utils.ReleaseInfo("test-notification", "test-notification", "", "",
            listOf(fr.makoff.music.utils.ReleaseAsset("Metrolist.apk", url, 100, "universal", "gms")))
        var opened: Activity? = null
        try {
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val foregroundDeadline = SystemClock.elapsedRealtime() + 15000
            while (resumedMainActivity() == null && SystemClock.elapsedRealtime() < foregroundDeadline) SystemClock.sleep(100)
            assertNotNull("Foreground activity for notification action dispatch", resumedMainActivity())
            fr.makoff.music.utils.UpdateNotifications.show(context, release)
            device.openNotification()
            val notification = device.wait(Until.findObject(By.text(label(R.string.update_available_title))), 10000)
            assertNotNull("Update notification is visible", notification)
            // Android can auto-group media/download/update notifications. The group summary
            // opens the launcher; verify the actual individual notification's registered action.
            val manager = context.getSystemService(android.app.NotificationManager::class.java)
            val published = manager.activeNotifications.singleOrNull {
                it.id == 1001 && it.notification.extras.getString(android.app.Notification.EXTRA_TITLE) ==
                    label(R.string.update_available_title)
            }
            assertNotNull("Individual update notification is registered", published)
            val action = published!!.notification.contentIntent
            assertNotNull("Individual update notification has an installer action", action)
            device.pressBack()
            action.send()
            val deadline = SystemClock.elapsedRealtime() + 15000
            while (SystemClock.elapsedRealtime() < deadline && opened == null) {
                instrumentation.runOnMainSync {
                    opened = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .firstOrNull { it is fr.makoff.music.ui.screens.settings.ApkUpdateActivity }
                }
                if (opened == null) SystemClock.sleep(100)
            }
            assertNotNull("Notification opens integrated APK update activity", opened)
            assertEquals(url, opened!!.intent.getStringExtra("apk-url"))
            println("UPDATE_NOTIFICATION_OK: registered notification action opens integrated installer with own APK URL")
        } finally {
            instrumentation.runOnMainSync { opened?.finish() }
            fr.makoff.music.utils.UpdateNotifications.cancel(context)
            device.pressBack()
        }
    }

    @Test(timeout = 30000) fun legacyScreenshotPreferenceNoLongerBlocksCaptures() {
        val key = androidx.datastore.preferences.core.booleanPreferencesKey("disableScreenshot")
        val original = runBlocking { context.dataStore.data.first()[key] }
        try {
            runBlocking { context.dataStore.edit { it[key] = true } }
            context.startActivity(Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            val deadline = SystemClock.elapsedRealtime() + 15000
            while (resumedMainActivity() == null && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
            val activity = requireNotNull(resumedMainActivity())
            instrumentation.runOnMainSync {
                assertEquals(0, activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE)
            }
            println("SCREENSHOTS_OK: legacy true preference does not secure the window")
        } finally {
            runBlocking { context.dataStore.edit { prefs -> original?.let { prefs[key] = it } ?: prefs.remove(key) } }
            resumedMainActivity()?.let { activity -> instrumentation.runOnMainSync { activity.finish() } }
        }
    }

    @Test(timeout = 30000) fun removedFeatureMigrationCancelsLegacyAlarmAndKeepsOtherSettings() = runBlocking {
        val done = androidx.datastore.preferences.core.booleanPreferencesKey("removedPlaybackFeaturesV1")
        val oldAlarm = androidx.datastore.preferences.core.stringPreferencesKey("alarmEntries")
        val oldTimer = androidx.datastore.preferences.core.booleanPreferencesKey("sleepTimerEnabled")
        val before = context.dataStore.data.first()
        val prefs = context.createDeviceProtectedStorageContext().getSharedPreferences("alarm_store", android.content.Context.MODE_PRIVATE)
        val oldRaw = prefs.getString("alarm_entries", null)
        val id = "migration-test-legacy-alarm"
        val code = id.hashCode() and Int.MAX_VALUE
        val intent = Intent(context, fr.makoff.music.playback.MusicService::class.java).setAction("fr.makoff.music.action.ALARM_TRIGGER")
        val pending = android.app.PendingIntent.getForegroundService(context, code, intent,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        try {
            val raw = "[{\"id\":\"$id\",\"enabled\":true}]"
            prefs.edit().putString("alarm_entries", raw).commit()
            context.dataStore.edit {
                it[done] = false; it[oldAlarm] = raw; it[oldTimer] = true
            }
            context.getSystemService(android.app.AlarmManager::class.java).set(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + 60000, pending)
            fr.makoff.music.utils.RemovedPlaybackFeatures.clean(context)
            assertNull(android.app.PendingIntent.getForegroundService(context, code, intent,
                android.app.PendingIntent.FLAG_NO_CREATE or android.app.PendingIntent.FLAG_IMMUTABLE))
            val after = context.dataStore.data.first()
            assertNull(after[oldAlarm]); assertNull(after[oldTimer])
            assertEquals(before[PauseListenHistoryKey], after[PauseListenHistoryKey])
            assertEquals(before[AudioQualityKey], after[AudioQualityKey])
            assertEquals(before[ExternalDownloadFormatKey], after[ExternalDownloadFormatKey])
            println("REMOVED_FEATURES_OK: pending alarm cancelled; playback/history/download settings preserved")
        } finally {
            pending.cancel()
            prefs.edit().apply { if (oldRaw == null) remove("alarm_entries") else putString("alarm_entries", oldRaw) }.commit()
            context.dataStore.edit { it[done] = true; it.remove(oldAlarm); it.remove(oldTimer) }
        }
    }

    private fun swipeMenuTo(id: Int, towardEnd: Boolean) {
        val selector = By.text(label(id))
        val automation = instrumentation.uiAutomation
        fun targetVisible() = visibleControls().any { it.text == label(id) }
        repeat(12) {
            automation.serviceInfo = automation.serviceInfo
            if (targetVisible()) return
            // Start the physical swipe inside the actual scrollable menu.
            // Fixed screen percentages may start above a shorter bottom sheet.
            // Restrict the gesture to the active modal, not a larger scrollable
            // list belonging to the playlist or home screen behind it.
            val scrollableBounds = mutableListOf<android.graphics.Rect>()
            fun collectScrollables(node: android.view.accessibility.AccessibilityNodeInfo) {
                try {
                    if (!node.refresh() || !node.isVisibleToUser) return
                    if (node.isScrollable) {
                        val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
                        if (bounds.height() > 80 && bounds.width() > 80) scrollableBounds += bounds
                    }
                    for (index in 0 until node.childCount) node.getChild(index)?.let(::collectScrollables)
                } finally { node.recycle() }
            }
            automation.rootInActiveWindow?.let(::collectScrollables)
            val viewport = scrollableBounds.maxByOrNull { it.height().toLong() * it.width() }
            val top = viewport?.let { it.top + it.height() / 5 }
                ?: device.displayHeight * 3 / 10
            val bottom = viewport?.let { it.bottom - it.height() / 5 }
                ?: device.displayHeight * 8 / 10
            val x = viewport?.centerX() ?: device.displayWidth / 2
            val swipeX = viewport?.let { it.right - (12 * context.resources.displayMetrics.density).toInt() } ?: x
            device.swipe(swipeX, if (towardEnd) bottom else top, swipeX, if (towardEnd) top else bottom, 35)
            SystemClock.sleep(300)
            device.waitForIdle(2_500L)
        }
        if (!targetVisible()) captureFailure()
        assertTrue("Menu action reachable by touch: ${label(id)}", targetVisible() && device.hasObject(selector))
    }

    @Test(timeout = 90000) fun albumHeaderMenuScrollsBothWays() {
        val album = fr.makoff.music.db.entities.AlbumEntity(
            id = "menu-scroll-test", title = "Scrolling album", songCount = 1, duration = 60, isLocal = true,
        )
        val song = SongEntity("album-scroll", "Scroll test track")
        val db = fr.makoff.music.db.InternalDatabase.newInstance(context)
        try {
            db.insert(album)
            db.insert(song)
            db.insert(fr.makoff.music.db.entities.SongAlbumMap(song.id, album.id, 0))
            context.startActivity(Intent(context, MainActivity::class.java).apply {
                data = android.net.Uri.parse("https://music.youtube.com/browse/${album.id}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            })
            assertNotNull(device.wait(Until.findObject(By.desc(label(R.string.more_options))), 20000))
            val more = device.findObjects(By.desc(label(R.string.more_options)))
                .minByOrNull { it.visibleBounds.centerY() }
            assertNotNull("Album header overflow", more)
            more!!.click()
            assertTrue(device.wait(Until.hasObject(By.text(label(R.string.action_download))), 10000))
            swipeMenuTo(R.string.refetch, towardEnd = true)
            swipeMenuTo(R.string.action_download, towardEnd = false)
            device.pressBack()
            assertTrue(device.wait(Until.hasObject(By.desc(label(R.string.more_options))), 5000))
            // Reopen after dismissal; no stale modal, scrolled position or item.
            val reopened = device.findObjects(By.desc(label(R.string.more_options)))
                .minByOrNull { it.visibleBounds.centerY() }
            assertNotNull("Album overflow can reopen", reopened)
            reopened!!.click()
            assertTrue("Reopened album starts at the top",
                device.wait(Until.hasObject(By.text(label(R.string.action_download))), 10000))
            device.pressBack()
        } finally {
            val activity = resumedMainActivity()
            instrumentation.runOnMainSync { activity?.finish() }
            db.delete(album)
            db.delete(song)
            db.close()
        }
    }

    private fun verifyPlaylistDownloads() {
        val direct = By.desc(label(R.string.action_download))
        val chooser = By.text(label(R.string.download_choose_quality))
        val overflow = By.desc(label(R.string.more_options))
        val button = device.wait(Until.findObject(direct), 20000)
        assertNotNull("Direct playlist download button", button)
        button!!.click()
        assertTrue("Direct download opens quality choices", device.wait(Until.hasObject(chooser), 8000))
        device.pressBack()
        assertTrue(device.wait(Until.gone(chooser), 5000))
        device.waitForIdle(2000)
        val menu = device.findObjects(overflow).minByOrNull { it.visibleBounds.centerY() }
        assertNotNull("Playlist overflow", menu)
        menu!!.click()
        val action = device.wait(Until.findObject(By.text(label(R.string.action_download))), 8000)
        assertNotNull("Download action in overflow", action)
        action!!.click()
        assertTrue("Closing overflow keeps the quality dialog open", device.wait(Until.hasObject(chooser), 8000))
        device.pressBack()
        assertTrue(device.wait(Until.gone(chooser), 5000))
        device.waitForIdle(2000)
    }

    @Test(timeout = 90000) fun likedSongsHeaderOffersDownload() {
        val song = SongEntity("likeTest123", "Liked menu test", liked = true, likedDate = java.time.LocalDateTime.now())
        val db = fr.makoff.music.db.InternalDatabase.newInstance(context)
        try {
            db.insert(song)
            context.startActivity(Intent(context, MainActivity::class.java).apply {
                action = MainActivity.ACTION_OPEN_WIDGET_TARGET
                putExtra(MainActivity.EXTRA_WIDGET_TARGET_TYPE, PlaylistWidgetReceiver.TARGET_TYPE_LIKED)
                putExtra(MainActivity.EXTRA_WIDGET_TARGET_ID, "liked")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            })
            verifyPlaylistDownloads()
        } finally {
            val activity = resumedMainActivity()
            instrumentation.runOnMainSync { activity?.finish() }
            db.delete(song)
            db.close()
        }
    }

    @Test(timeout = 90000) fun playlistHeaderOffersActionsAndSelection() {
        val playlist = PlaylistEntity(name = "Playlist menu test", isLocal = true)
        val song = SongEntity(playlist.id, "Menu test track")
        val db = fr.makoff.music.db.InternalDatabase.newInstance(context)
        try {
            db.insert(playlist)
            db.insert(song)
            db.insert(PlaylistSongMap(playlistId = playlist.id, songId = song.id))
            context.startActivity(Intent(context, MainActivity::class.java).apply {
                action = MainActivity.ACTION_OPEN_WIDGET_TARGET
                putExtra(MainActivity.EXTRA_WIDGET_TARGET_TYPE, PlaylistWidgetReceiver.TARGET_TYPE_LOCAL)
                putExtra(MainActivity.EXTRA_WIDGET_TARGET_ID, playlist.id)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            })
            verifyPlaylistDownloads()
            assertNotNull(device.wait(Until.findObject(By.desc(label(R.string.more_options))), 20000))
            val more = device.findObjects(By.desc(label(R.string.more_options)))
                .minByOrNull { it.visibleBounds.centerY() }
            assertNotNull("Playlist header overflow is accessible", more)
            more!!.click()
            assertTrue(device.wait(Until.hasObject(By.text(label(R.string.pin_to_speed_dial))), 10000))
            assertTrue(device.hasObject(By.text(label(R.string.play_next))))
            val select = By.text(label(R.string.select))
            swipeMenuTo(R.string.select, towardEnd = true)
            swipeMenuTo(R.string.pin_to_speed_dial, towardEnd = false)
            swipeMenuTo(R.string.select, towardEnd = true)
            val last = device.wait(Until.findObject(select), 5000)
            assertNotNull("Last playlist action reachable", last)
            last!!.click()
            assertTrue("Selection mode opens", device.wait(Until.hasObject(By.checkable(true)), 5000))
        } finally {
            val activity = resumedMainActivity()
            instrumentation.runOnMainSync { activity?.finish() }
            db.delete(playlist)
            db.delete(song)
            db.close()
        }
    }

    @Test(timeout = 90000) fun historyScreenHostsStats() {
        try {
            context.startActivity(Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            val history = device.wait(Until.findObject(By.desc(label(R.string.history))), 20000)
            assertNotNull("History button", history)
            assertFalse("Stats no longer has its own header button", device.hasObject(By.desc(label(R.string.stats))))
            history!!.click()
            val stats = device.wait(Until.findObject(By.text(label(R.string.stats))), 10000)
            assertNotNull("Stats tab inside history", stats)
            assertTrue("History opens first", device.hasObject(By.text(label(R.string.local_history))))
            stats!!.click()
            assertTrue("Stats content opens", device.wait(Until.hasObject(By.text(label(R.string.continuous))), 10000))
            device.executeShellCommand("screencap -p /data/local/tmp/history-stats.png")
            device.findObject(By.text(label(R.string.history)))!!.click()
            assertTrue("Back to history", device.wait(Until.hasObject(By.text(label(R.string.local_history))), 10000))
        } finally {
            val activity = resumedMainActivity()
            instrumentation.runOnMainSync { activity?.finish() }
        }
    }

    @Test(timeout = 90000) fun libraryLayoutButtonOffersThreeAndTwoPerRow() = runBlocking {
        val before = context.dataStore.data.first()
        fun tapLayout(id: Int) {
            val button = device.wait(Until.findObject(By.desc(label(id))), 20000)
            assertNotNull("Layout button: ${label(id)}", button)
            button!!.click()
        }
        try {
            context.dataStore.edit {
                it[ChipSortTypeKey] = LibraryFilter.LIBRARY.name
                it[AlbumViewTypeKey] = LibraryViewType.LIST.name
                it[GridItemsSizeKey] = GridItemSize.BIG.name
            }
            context.startActivity(Intent(context, MainActivity::class.java)
                .setAction("fr.makoff.music.action.LIBRARY")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            tapLayout(R.string.switch_to_grid_view)
            awaitPreference("Three per row") {
                context.dataStore.data.first().let {
                    it[AlbumViewTypeKey] == LibraryViewType.GRID.name && it[GridItemsSizeKey] == GridItemSize.SMALL.name
                }
            }
            device.waitForIdle()
            tapLayout(R.string.switch_to_grid_view)
            awaitPreference("Two per row") {
                context.dataStore.data.first().let {
                    it[AlbumViewTypeKey] == LibraryViewType.GRID.name && it[GridItemsSizeKey] == GridItemSize.BIG.name
                }
            }
            tapLayout(R.string.switch_to_list_view)
            awaitPreference("List") { context.dataStore.data.first()[AlbumViewTypeKey] == LibraryViewType.LIST.name }
        } finally {
            val activity = resumedMainActivity()
            instrumentation.runOnMainSync { activity?.finish() }
            context.dataStore.updateData { before }
        }
    }

    @Test(timeout = 900000) fun settingsRoutesAndPlayerPreferences() {
        assertEquals("Apple Music", context.applicationInfo.loadLabel(context.packageManager).toString())
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val account = device.wait(Until.findObject(By.desc(label(R.string.account))), 20000)
        assertNotNull("Account button", account)
        val searches = device.findObjects(By.desc(label(R.string.search)))
        val headerSearch = searches.firstOrNull { it.visibleBounds.centerY() < device.displayHeight / 3 }
        assertNotNull("Search shortcut next to history", headerSearch)
        headerSearch!!.click()
        assertTrue("Search input opened", device.wait(Until.hasObject(By.clazz("android.widget.EditText")), 10000))
        device.waitForIdle()
        SystemClock.sleep(700)
        val searchBack = device.wait(Until.findObject(By.desc(label(R.string.dismiss))), 5000)
        assertNotNull("Search back button", searchBack)
        val backBounds = searchBack!!.visibleBounds
        device.click(backBounds.centerX(), backBounds.centerY())
        device.waitForIdle()
        // Refresh cached virtual nodes after Compose removes and restores the app bar.
        // Reapplying the same service info clears UiAutomation's cache on Android 11 too.
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo
        var homeAccount: android.graphics.Rect? = null
        val accountDeadline = SystemClock.elapsedRealtime() + 15000
        while (homeAccount == null && SystemClock.elapsedRealtime() < accountDeadline) {
            homeAccount = freshDescriptionBounds(label(R.string.account))
            if (homeAccount == null) SystemClock.sleep(100)
        }
        if (homeAccount == null) captureFailure()
        assertNotNull("Return from search to home", homeAccount)
        val accountBounds = requireNotNull(homeAccount)
        assertTrue(device.click(accountBounds.centerX(), accountBounds.centerY()))
        device.waitForIdle()
        assertNoRemovedEntries()
        open(R.string.settings)
        assertNoRemovedEntries()
        device.waitForIdle()
        device.executeShellCommand("screencap -p /data/local/tmp/settings-glass.png")

        val screens = listOf(
            R.string.appearance to R.string.theme,
            R.string.settings_player_entry to R.string.player_video_mode_setting,
            R.string.settings_audio_entry to R.string.audio_quality,
            R.string.audio_sources_title to R.string.sound_addons_title,
            R.string.content to R.string.content_language,
            R.string.storage to R.string.downloaded_songs,
            R.string.download_settings to R.string.folder_audio_recent,
        )
        for ((screen, marker) in screens) {
            if (screen == R.string.download_settings) ensureHistoryArtworkFixture()
            open(screen)
            findText(marker)
            device.executeShellCommand("screencap -p /data/local/tmp/settings-glass-${screen}.png")
            println("SETTINGS_ROUTE_OK: ${label(screen)} -> ${label(marker)}")
            when (screen) {
                R.string.appearance -> {
                    toggleAndRestore(R.string.liquid_glass_theme, LiquidGlassEnabledKey, false)
                    println("GLASS_SWITCH_OK: enabled and disabled from settings, preference persisted")
                    listOf(R.string.theme, R.string.appearance_display_section, R.string.appearance_navigation_section,
                        R.string.appearance_player_section, R.string.mini_player, R.string.appearance_gestures_section,
                        R.string.auto_playlists).forEach { findText(it) }
                    println("APPEARANCE_SECTIONS_OK: theme, display, navigation, full player, mini player, gestures and playlists accessible")
                    listOf(
                        Triple(R.string.enable_high_refresh_rate, EnableHighRefreshRateKey, true),
                        Triple(R.string.enable_landscape_scaling, EnableLandscapeScalingKey, false),
                        Triple(R.string.new_mini_player_design, UseNewMiniPlayerDesignKey, true),
                        Triple(R.string.new_player_design, UseNewPlayerDesignKey, true),
                        Triple(R.string.hide_player_thumbnail, HidePlayerThumbnailKey, false),
                        Triple(R.string.crop_album_art, CropAlbumArtKey, false),
                        Triple(R.string.enable_swipe_thumbnail, SwipeThumbnailKey, true),
                        Triple(R.string.swipe_song_to_add, SwipeToSongKey, false),
                        Triple(R.string.swipe_song_to_remove, SwipeToRemoveSongKey, false),
                        Triple(R.string.force_bottom_navbar, ForceBottomNavBarKey, false),
                        Triple(R.string.slim_navbar, SlimNavBarKey, false),
                        Triple(R.string.show_liked_playlist, ShowLikedPlaylistKey, true),
                        Triple(R.string.show_downloaded_playlist, ShowDownloadedPlaylistKey, true),
                        Triple(R.string.show_top_playlist, ShowTopPlaylistKey, true),
                        Triple(R.string.show_cached_playlist, ShowCachedPlaylistKey, true),
                    ).forEach { (id, key, default) -> toggleAndRestore(id, key, default) }
                    if (android.os.Build.VERSION.SDK_INT >= 31) {
                        toggleAndRestore(R.string.enable_dynamic_theme, DynamicThemeKey, true)
                    }
                    val appearanceBefore = runBlocking { context.dataStore.data.first() }
                    try {
                        val alias = android.content.ComponentName(context, "fr.makoff.music.MainActivityAlias")
                        for (enabled in listOf(!(appearanceBefore[EnableDynamicIconKey] ?: true), appearanceBefore[EnableDynamicIconKey] ?: true)) {
                            open(R.string.enable_dynamic_icon)
                            awaitPreference("Icon preference changed") { context.dataStore.data.first()[EnableDynamicIconKey] == enabled }
                            awaitPreference("Launcher alias must actually change") {
                                context.packageManager.getComponentEnabledSetting(alias) == if (enabled)
                                    android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                            }
                        }
                        val choices = listOf(
                            Triple(R.string.player_background_style, R.string.gradient, kotlin.Pair(PlayerBackgroundStyleKey, "GRADIENT")),
                            Triple(R.string.mini_player_background_style, R.string.gradient, kotlin.Pair(MiniPlayerBackgroundStyleKey, "GRADIENT")),
                            Triple(R.string.player_buttons_style, R.string.primary_color_style, kotlin.Pair(PlayerButtonsStyleKey, "PRIMARY")),
                            Triple(R.string.default_open_tab, R.string.filter_library, kotlin.Pair(DefaultOpenTabKey, "LIBRARY")),
                            Triple(R.string.default_lib_chips, R.string.albums, kotlin.Pair(ChipSortTypeKey, "ALBUMS")),
                            Triple(R.string.grid_cell_size, R.string.big, kotlin.Pair(GridItemsSizeKey, "BIG")),
                        )
                        for ((row, choice, preference) in choices) {
                            open(row); open(choice)
                            awaitPreference("Appearance selection ${preference.first.name}") {
                                context.dataStore.data.first()[preference.first] == preference.second
                            }
                        }
                        open(R.string.player_slider_style); open(R.string.slim)
                        awaitPreference("Slim slider selected") { context.dataStore.data.first()[SliderStyleKey] == "SLIM" }
                        open(R.string.display_density); findText(DensityScale.NATIVE.label); device.pressBack()
                        open(R.string.swipe_sensitivity); open(android.R.string.cancel)
                        println("APPEARANCE_ACTIONS_OK: all visible switches, six selectors, slider style, density and sensitivity dialogs; actual launcher alias change")
                    } finally {
                        runBlocking { context.dataStore.edit { prefs ->
                            for (key in listOf(PlayerBackgroundStyleKey, MiniPlayerBackgroundStyleKey, PlayerButtonsStyleKey, DefaultOpenTabKey, ChipSortTypeKey, GridItemsSizeKey, SliderStyleKey)) {
                                appearanceBefore[key]?.let { prefs[key] = it } ?: prefs.remove(key)
                            }
                            appearanceBefore[EnableDynamicIconKey]?.let { prefs[EnableDynamicIconKey] = it } ?: prefs.remove(EnableDynamicIconKey)
                            appearanceBefore[SquigglySliderKey]?.let { prefs[SquigglySliderKey] = it } ?: prefs.remove(SquigglySliderKey)
                        } }
                    }
                    open(R.string.theme_colors)
                    device.pressBack()
                    device.waitForIdle()
                }
                R.string.settings_player_entry -> {
                    listOf(
                        R.string.player_queue_section,
                        R.string.player_shuffle_section,
                        R.string.player_behavior_section,
                        R.string.player_devices_section,
                    ).forEach { findText(it) }
                    toggleAndRestore(R.string.player_video_mode_setting, PlayerVideoModeEnabledKey, true)
                    val videoBefore = runBlocking { context.dataStore.data.first() }
                    runBlocking { context.dataStore.edit { it[PlayerVideoModeEnabledKey] = true } }
                    try {
                        for ((label, quality) in listOf(
                            R.string.player_video_quality_best to PlayerVideoQuality.BEST,
                            R.string.player_video_quality_1080 to PlayerVideoQuality.FULL_HD,
                            R.string.player_video_quality_720 to PlayerVideoQuality.HD,
                            R.string.player_video_quality_480 to PlayerVideoQuality.ECONOMY,
                        )) {
                            open(R.string.player_video_quality_setting)
                            open(label)
                            awaitPreference("Video quality ${quality.name}") {
                                context.dataStore.data.first()[PlayerVideoQualityKey] == quality.name
                            }
                        }
                        open(R.string.player_video_theme_setting)
                        findText(R.string.player_video_theme_preview)
                        for ((label, mode) in listOf(
                            R.string.player_video_theme_light to PlayerVideoThemeMode.LIGHT,
                            R.string.player_video_theme_dark to PlayerVideoThemeMode.DARK,
                            R.string.player_video_theme_oled to PlayerVideoThemeMode.OLED,
                            R.string.player_video_theme_auto to PlayerVideoThemeMode.AUTO,
                            R.string.player_video_theme_cover to PlayerVideoThemeMode.COVER,
                            R.string.player_video_theme_custom to PlayerVideoThemeMode.CUSTOM,
                            R.string.player_video_theme_glass to PlayerVideoThemeMode.LIQUID_GLASS,
                            R.string.player_video_theme_off to PlayerVideoThemeMode.DISABLED,
                        )) {
                            // Click the text label, not a hard-coded circle coordinate.
                            open(label)
                            awaitPreference("Video theme ${mode.name}") {
                                context.dataStore.data.first()[PlayerVideoThemeModeKey] == mode.name
                            }
                        }
                        device.pressBack()
                        device.waitForIdle()
                        println("VIDEO_SETTINGS_OK: all four quality options and eight selector themes respond and persist")
                    } finally {
                        runBlocking { context.dataStore.edit { prefs ->
                            videoBefore[PlayerVideoModeEnabledKey]?.let { prefs[PlayerVideoModeEnabledKey] = it }
                                ?: prefs.remove(PlayerVideoModeEnabledKey)
                            videoBefore[PlayerVideoQualityKey]?.let { prefs[PlayerVideoQualityKey] = it }
                                ?: prefs.remove(PlayerVideoQualityKey)
                            videoBefore[PlayerVideoThemeModeKey]?.let { prefs[PlayerVideoThemeModeKey] = it }
                                ?: prefs.remove(PlayerVideoThemeModeKey)
                        } }
                    }
                    listOf(
                        Triple(R.string.google_cast, EnableGoogleCastKey, true),
                        Triple(R.string.persistent_queue, PersistentQueueKey, true),
                        Triple(R.string.auto_load_more, AutoLoadMoreKey, true),
                        Triple(R.string.autoplay, AutoplayKey, true),
                        Triple(R.string.random_mode, RandomModeKey, false),
                        Triple(R.string.disable_load_more_when_repeat_all, DisableLoadMoreWhenRepeatAllKey, false),
                        Triple(R.string.enable_similar_content, SimilarContent, true),
                        Triple(R.string.persistent_shuffle_title, PersistentShuffleAcrossQueuesKey, false),
                        Triple(R.string.remember_shuffle_and_repeat, RememberShuffleAndRepeatKey, true),
                        Triple(R.string.shuffle_playlist_first, ShufflePlaylistFirstKey, false),
                        Triple(R.string.prevent_duplicate_tracks_in_queue, PreventDuplicateTracksInQueueKey, false),
                        Triple(R.string.auto_skip_next_on_error, AutoSkipNextOnErrorKey, false),
                        Triple(R.string.stop_music_on_task_clear, StopMusicOnTaskClearKey, false),
                        Triple(R.string.pause_music_when_media_is_muted, PauseOnMute, false),
                        Triple(R.string.resume_on_bluetooth_connect, ResumeOnBluetoothConnectKey, false),
                        Triple(R.string.keep_screen_on_when_player_is_expanded, KeepScreenOn, false),
                    ).forEach { (id, key, default) ->
                        if (id != R.string.google_cast || BuildConfig.CAST_AVAILABLE) {
                            toggleAndRestore(id, key, default)
                        }
                    }
                    println("PLAYER_SECTIONS_OK: video mode, queue, shuffle, behavior and devices")
                }
                R.string.audio_sources_title -> {
                    listOf(
                        R.string.sound_bass_title to SoundEffect.BASS,
                        R.string.sound_clarity_title to SoundEffect.CLARITY,
                        R.string.sound_vocals_title to SoundEffect.VOCALS,
                        R.string.sound_spatial_title to SoundEffect.SPATIAL,
                        R.string.sound_headphones_title to SoundEffect.HEADPHONES,
                        R.string.sound_night_title to SoundEffect.NIGHT,
                        R.string.sound_mono_title to SoundEffect.MONO,
                    ).forEach { (title, effect) ->
                        toggleAndRestore(title, booleanPreferencesKey("soundAddon_${effect.name.lowercase()}"), false,
                            clicker = { open(it, switchOnly = true) })
                    }
                    toggleAndRestore(R.string.sponsorblock_title, SponsorBlockEnabledKey, false,
                        clicker = { open(it, switchOnly = true) })
                    println("SOUND_ADDONS_OK: seven sound effects and SponsorBlock respond and persist")
                    // The real Addons screen owns the single SoundProof setting;
                    // exercise the Compose switch and verify DataStore persistence.
                    toggleAndRestore(R.string.soundproof_skip_ai_title, SoundProofSkipAiKey, false,
                        clicker = { open(it, switchOnly = true) })
                    findText(R.string.soundproof_refresh_title)
                    findText(R.string.soundproof_source_title)
                    findText(R.string.audio_sources_list_title)
                    findText(R.string.audio_sources_add)
                    println("SOUNDPROOF_ADDONS_OK: Addons route, toggle, refresh, source and audio providers")
                }
                R.string.settings_audio_entry -> {
                    assertFalse("Download-format helper paragraph removed", device.hasObject(By.text(label(R.string.download_format_unified_help))))
                    open(R.string.download_format_unified)
                    findText(R.string.download_format_m4a)
                    findText(R.string.download_format_opus)
                    assertFalse("Legacy FLAC must not be offered", visibleControls().any {
                        it.text == label(R.string.download_format_flac)
                    })
                    assertFalse("Legacy BEST must not be offered", visibleControls().any {
                        it.text == label(R.string.download_format_best)
                    })
                    device.pressBack()
                    device.waitForIdle()
                    println("AUDIO_DOWNLOAD_FORMAT_OK: M4A/Opus-only chooser reachable in Audio")
                    listOf(R.string.player_audio_quality_section, R.string.player_transitions_section,
                        R.string.download_quality_settings,
                        R.string.listen_history, R.string.search_history).forEach { findText(it) }
                    val qualityBefore = runBlocking { context.dataStore.data.first()[AudioQualityKey] }
                    try {
                        open(R.string.audio_quality); open(R.string.audio_quality_high)
                        awaitPreference("High playback quality selected") { context.dataStore.data.first()[AudioQualityKey] == AudioQuality.HIGH.name }
                        findText(R.string.audio_quality_high)
                        assertFalse("Long audio quality paragraph is no longer displayed",
                            visibleControls().any { it.text == label(R.string.playback_quality_high_help) })
                        println("PLAYER_SECTIONS_OK: all playback groups accessible; HIGH selection persists and displays its compact value")
                    } finally {
                        runBlocking { context.dataStore.edit { prefs -> qualityBefore?.let { prefs[AudioQualityKey] = it } ?: prefs.remove(AudioQualityKey) } }
                    }
                    toggleAndRestore(R.string.crossfade, CrossfadeEnabledKey, false)
                    val crossfadeBefore = runBlocking { context.dataStore.data.first()[CrossfadeEnabledKey] }
                    try {
                        runBlocking { context.dataStore.edit { it[CrossfadeEnabledKey] = true } }
                        toggleAndRestore(R.string.crossfade_gapless, CrossfadeGaplessKey, true)
                        findText(R.string.crossfade_duration)
                    } finally {
                        runBlocking { context.dataStore.edit { prefs -> crossfadeBefore?.let { prefs[CrossfadeEnabledKey] = it } ?: prefs.remove(CrossfadeEnabledKey) } }
                    }
                    val silenceBefore = runBlocking { context.dataStore.data.first()[SkipSilenceKey] }
                    try {
                        runBlocking { context.dataStore.edit { it[SkipSilenceKey] = true } }
                        toggleAndRestore(R.string.skip_silence_instant, SkipSilenceInstantKey, false)
                    } finally {
                        runBlocking { context.dataStore.edit { prefs -> silenceBefore?.let { prefs[SkipSilenceKey] = it } ?: prefs.remove(SkipSilenceKey) } }
                    }
                    listOf(
                        Triple(R.string.audio_offload, AudioOffload, false),
                        Triple(R.string.varispeed, VarispeedKey, false),
                        Triple(R.string.audio_track_playback_params, AudioTrackPlaybackParamsKey, true),
                        Triple(R.string.auto_download_on_like, AutoDownloadOnLikeKey, false),
                        Triple(R.string.skip_silence, SkipSilenceKey, false),
                        Triple(R.string.audio_normalization, AudioNormalizationKey, false),
                        Triple(R.string.seek_seconds_addup, SeekExtraSeconds, false),

                    ).forEach { (id, key, default) -> toggleAndRestore(id, key, default) }
                    val originalQuality = runBlocking { context.dataStore.data.first()[AudioQualityKey] }
                    try {
                        for ((label, value) in listOf(R.string.audio_quality_low to AudioQuality.LOW,
                            R.string.audio_quality_auto to AudioQuality.AUTO, R.string.audio_quality_high to AudioQuality.HIGH)) {
                            open(R.string.audio_quality)
                            open(label)
                            awaitPreference("quality ${value.name}") { context.dataStore.data.first()[AudioQualityKey] == value.name }
                        }
                    } finally {
                        runBlocking { context.dataStore.edit { prefs ->
                            originalQuality?.let { prefs[AudioQualityKey] = it } ?: prefs.remove(AudioQualityKey)
                        } }
                    }
                    val normalizationBefore = runBlocking { context.dataStore.data.first()[AudioNormalizationKey] }
                    val loudnessBefore = runBlocking { context.dataStore.data.first()[LoudnessLevelKey] }
                    try {
                        runBlocking { context.dataStore.edit { it[AudioNormalizationKey] = true } }
                        for ((text, level) in listOf(
                            R.string.loudness_level_aggressive to LoudnessLevel.AGGRESSIVE,
                            R.string.loudness_level_loud to LoudnessLevel.LOUD,
                            R.string.loudness_level_balanced to LoudnessLevel.BALANCED,
                            R.string.loudness_level_quiet to LoudnessLevel.QUIET)) {
                            open(R.string.loudness_level)
                            open(text)
                            awaitPreference("loudness ${level.name}") { context.dataStore.data.first()[LoudnessLevelKey] == level.name }
                        }
                    } finally {
                        runBlocking { context.dataStore.edit { prefs ->
                            normalizationBefore?.let { prefs[AudioNormalizationKey] = it } ?: prefs.remove(AudioNormalizationKey)
                            loudnessBefore?.let { prefs[LoudnessLevelKey] = it } ?: prefs.remove(LoudnessLevelKey)
                        } }
                    }
                    println("SETTINGS_ENUM_OK: quality and all four normalization levels stored and restored")
                    toggleAndRestore(R.string.pause_listen_history, PauseListenHistoryKey, false)
                    toggleAndRestore(R.string.pause_search_history, PauseSearchHistoryKey, false)
                    open(R.string.clear_listen_history)
                    open(android.R.string.cancel)
                    open(R.string.clear_search_history)
                    open(android.R.string.cancel)
                    assertNoRemovedEntries()
                }
                R.string.content -> {
                    open(R.string.android_auto)
                    findText(R.string.android_auto_visible_sections)
                    device.pressBack()
                    device.waitForIdle()
                    println("SETTINGS_ANDROID_AUTO_OK: content route opens Android Auto")
                    listOf(R.string.content_locale_section, R.string.content_home_section, R.string.content_filters_section,
                        R.string.playlists, R.string.artist_page_settings, R.string.content_statistics_section,
                        R.string.content_devices_section, R.string.content_network_section).forEach { findText(it) }
                    println("CONTENT_SECTIONS_OK: languages, home, filters, playlists, artists, statistics, devices and network accessible")
                    listOf(
                    Triple(R.string.hide_explicit, HideExplicitKey, false),
                    Triple(R.string.hide_video_songs, HideVideoSongsKey, false),
                    Triple(R.string.hide_youtube_shorts, HideYoutubeShortsKey, false),
                    ).forEach { (id, key, default) -> toggleAndRestore(id, key, default) }
                }
                R.string.download_settings -> {
                    val recent = findText(R.string.folder_audio_recent)
                    val cleanup = findText(R.string.download_missing_clean)
                    assertTrue("Cleanup follows recent-files heading", recent.bottom <= cleanup.top)
                    println("DOWNLOAD_CLEANUP_UI_OK: cleanup action is between recent-files heading and history")
                    val title = "Liked album routing test"
                    val description = context.getString(R.string.download_history_cover, title)
                    // On small screens the title can enter the viewport before its cover.
                    val titleBounds = findText(title) {
                        (freshDescriptionBounds(description)?.height() ?: 0) >= 20
                    }
                    var imageBounds: android.graphics.Rect? = null
                    var blueCoverRendered = false
                    val deadline = SystemClock.elapsedRealtime() + 10000
                    while (!blueCoverRendered && SystemClock.elapsedRealtime() < deadline) {
                        imageBounds = freshDescriptionBounds(description)
                        val bounds = imageBounds
                        if (bounds != null) {
                            val screenshot = instrumentation.uiAutomation.takeScreenshot()
                            if (screenshot != null) {
                                val pixel = screenshot.getPixel(bounds.centerX(), bounds.centerY())
                                blueCoverRendered = android.graphics.Color.blue(pixel) > 140 && android.graphics.Color.red(pixel) < 90
                                screenshot.recycle()
                            }
                        }
                        if (!blueCoverRendered) SystemClock.sleep(150)
                    }
                    if (!blueCoverRendered) captureFailure()
                    assertTrue("Actual history artwork rendered", blueCoverRendered)
                    assertTrue("Cover is beside the song title", requireNotNull(imageBounds).right <= titleBounds.left)
                    device.executeShellCommand("screencap -p /data/local/tmp/download-history-covers.png")
                    context.filesDir.listFiles()?.filter { it.name.startsWith("history-liked-cover-") }?.forEach { it.delete() }
                    println("DOWNLOAD_HISTORY_COVER_OK: real local artwork rendered beside its title using completed-work metadata")
                    val history = runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                        androidx.work.WorkManager.getInstance(context).getWorkInfosByTag(fr.makoff.music.downloads.FolderAudioDownloads.TAG).get()
                            .filter { it.tags.contains(fr.makoff.music.downloads.FolderAudioDownloads.TITLE_TAG + title) }
                            .map { it.id.toString() }.toSet()
                    }
                    assertTrue("Missing-file history fixture exists", history.isNotEmpty())
                    // Restore restarts the app and revokes this test provider's transient grant.
                    // Real picker folders have persisted grants; renew the fixture before testing the button.
                    val testPackage = instrumentation.context.packageName
                    device.executeShellCommand("am start -n $testPackage/fr.makoff.music.downloads.GrantAudioTreeActivity")
                    val tree = android.provider.DocumentsContract.buildTreeDocumentUri("$testPackage.foldertest", "root")
                    awaitPreference("Fixture folder permission restored after backup restart") {
                        context.checkUriPermission(tree, android.os.Process.myPid(), android.os.Process.myUid(),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    }
                    device.waitForIdle()
                    open(R.string.download_missing_clean)
                    awaitPreference("Actual cleanup button must persist removal") {
                        context.dataStore.data.first()[fr.makoff.music.downloads.HiddenDownloadHistory].orEmpty().containsAll(history)
                    }
                    awaitPreference("Missing song must disappear from actual screen") { visibleControls().none { it.text == title } }
                    device.executeShellCommand("screencap -p /data/local/tmp/download-history-cleaned.png")
                    println("DOWNLOAD_CLEANUP_BUTTON_OK: actual UI action hides missing exported songs and persists history cleanup")

                }
                R.string.storage -> {
                    findText(R.string.action_backup)
                    findText(R.string.action_restore)
                    findText(R.string.import_online)
                    findText(R.string.import_csv)
                    println("STORAGE_BACKUP_ACTIONS_OK: backup, restore, M3U and CSV import visible inside Storage")
                    toggleAndRestore(R.string.enable_song_cache, EnableSongCacheKey, true)
                    val keys = listOf(UnifiedDownloadFormatKey, InternalDownloadFormatKey, ExternalDownloadFormatKey)
                    val original = runBlocking { context.dataStore.data.first() }
                    try {
                        for (format in fr.makoff.music.downloads.DownloadAudioFormat.portableChoices) {
                            open(R.string.download_format_unified)
                            open(format.label)
                            awaitPreference("unified download format ${format.name}") {
                                val prefs = context.dataStore.data.first()
                                keys.all { prefs[it] == format.name }
                            }
                        }
                    } finally {
                        runBlocking { context.dataStore.edit { prefs -> keys.forEach { key ->
                            original[key]?.let { prefs[key] = it } ?: prefs.remove(key)
                        } } }
                    }
                    println("DOWNLOAD_FORMAT_SETTINGS_OK: unified M4A/Opus selection updates both download paths")
                    assertFalse("Storage has no native-download explanatory paragraph", visibleControls().any { it.text == label(R.string.folder_audio_native) })
                    val libraryBefore = runBlocking { context.dataStore.data.first() }
                    open(R.string.downloaded_songs)
                    findText(R.string.offline)
                    val libraryAfter = runBlocking { context.dataStore.data.first() }
                    assertEquals("Downloaded-list shortcut keeps the library filter", libraryBefore[ChipSortTypeKey], libraryAfter[ChipSortTypeKey])
                    assertEquals("Downloaded-list shortcut keeps the song filter", libraryBefore[SongFilterKey], libraryAfter[SongFilterKey])
                    device.pressBack()
                    device.waitForIdle()
                    open(R.string.clear_all_downloads)
                    findText(R.string.clear_exported_downloads)
                    open(android.R.string.cancel)
                    println("STORAGE_DOWNLOAD_ACTIONS_OK: direct offline-list navigation without library preference changes and clear confirmation with public-file choice")
                }
            }
            device.pressBack()
            device.waitForIdle()
        }
        assertNoRemovedEntries()
    }
    @Test(timeout = 180000) fun storageCacheActionsReallyClearAndReconfigure() = runBlocking {
        val before = context.dataStore.data.first()
        val downloads = fr.makoff.music.downloads.FolderAudioDownloads.downloadUtil(context)
        val key = "storage-ui-cache"
        try {
            context.dataStore.edit { it[MaxImageCacheSizeKey] = 128; it[MaxSongCacheSizeKey] = 128 }
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            val account = device.wait(Until.findObject(By.desc(label(R.string.account))), 15000)
            assertNotNull(account); account!!.click(); open(R.string.settings); open(R.string.storage)
            awaitPreference("Live image cache selected") { context.imageLoader.diskCache?.maxSize == 128L * 1024 * 1024 }
            val disk = requireNotNull(context.imageLoader.diskCache)
            val editor = requireNotNull(disk.openEditor(key))
            editor.data.toFile().writeBytes(ByteArray(2048) { 1 })
            editor.metadata.toFile().writeText("test")
            editor.commit()
            assertNotNull(disk.openSnapshot(key)?.also { it.close() })
            val legacy = coil3.disk.DiskCache.Builder().directory(context.cacheDir.resolve("image_cache"))
                .maxSizeBytes(1024L * 1024).build()
            val legacyEditor = requireNotNull(legacy.openEditor(key))
            legacyEditor.data.toFile().writeBytes(ByteArray(1024) { 1 })
            legacyEditor.metadata.toFile().writeText("legacy")
            legacyEditor.commit()
            val legacySnapshot = requireNotNull(legacy.openSnapshot(key))
            val legacyData = legacySnapshot.data.toFile()
            legacySnapshot.close(); legacy.shutdown()
            open(R.string.clear_image_cache); open(android.R.string.ok)
            awaitPreference("Old default cache bytes must also be removed") { !legacyData.exists() }
            awaitPreference("Clear image button must remove real disk entry") { disk.openSnapshot(key)?.also { it.close() } == null }
            val hole = downloads.playerCache.startReadWrite(key, 0, 1024)
            try {
                val file = downloads.playerCache.startFile(key, 0, 1024)
                file.writeBytes(ByteArray(1024) { 1 }); downloads.playerCache.commitFile(file, 1024)
            } finally { downloads.playerCache.releaseHoleSpan(hole) }
            open(R.string.clear_song_cache); open(android.R.string.ok)
            awaitPreference("Clear audio button must remove real cache bytes") { downloads.playerCache.getCachedSpans(key).isEmpty() }
            context.dataStore.edit { it[MaxImageCacheSizeKey] = 0 }
            awaitPreference("Image disk cache disabled") { context.imageLoader.diskCache == null }
            findText(R.string.downloaded_songs)
            findText(R.string.action_backup)
            context.dataStore.edit { it[MaxImageCacheSizeKey] = 256 }
            awaitPreference("Image disk cache enabled with new limit") { context.imageLoader.diskCache?.maxSize == 256L * 1024 * 1024 }
            findText(R.string.clear_image_cache)
            println("STORAGE_REAL_ACTIONS_OK: image/audio clear buttons erase real entries; image cache 0 keeps Storage visible; 256 MB applies without restart")
        } finally {
            downloads.playerCache.removeResource(key)
            context.dataStore.updateData { before }
            resumedMainActivity()?.let { activity -> instrumentation.runOnMainSync { activity.finish() } }
        }
    }

}
