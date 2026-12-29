package fr.makoff.music

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import fr.makoff.music.db.InternalDatabase
import fr.makoff.music.db.entities.PlaylistEntity
import fr.makoff.music.db.entities.PlaylistSongMap
import fr.makoff.music.db.entities.SongEntity
import fr.makoff.music.widget.PlaylistWidgetReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FoldableLayoutInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val name = "Foldable playlist"
    private val rows = By.textStartsWith("Fold track ")

    private fun text(value: String): UiObject2 {
        val found = device.wait(Until.findObject(By.text(value)), 20_000)
        if (found == null) screenshot("foldable-failure")
        assertNotNull("Visible text: $value", found)
        return found!!
    }

    /** Titles from top to bottom; rows that a settling list invalidates meanwhile are skipped. */
    private fun visibleRows(): List<String> {
        var invalidated = 0
        repeat(40) {
            // Android 14 and later can keep serving the nodes of the previous layout.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                InstrumentationRegistry.getInstrumentation().uiAutomation.clearCache()
            }
            val found = device.findObjects(rows).mapNotNull {
                try {
                    it.visibleBounds.top to it.text
                } catch (_: StaleObjectException) {
                    invalidated++
                    null
                }
            }
            if (found.isNotEmpty()) return found.sortedBy { it.first }.map { it.second }
            SystemClock.sleep(250)
        }
        screenshot("foldable-failure")
        error("No row in the list, $invalidated invalidated while reading")
    }

    private fun screenshot(name: String) {
        device.executeShellCommand("screencap -p /data/local/tmp/$name.png")
    }

    @Test(timeout = 120000)
    fun unfoldingKeepsTheScreenAndShowsTwoPanes() {
        val playlist = PlaylistEntity(name = name, isLocal = true)
        val songs = (10..49).map { SongEntity("${playlist.id}-$it", "Fold track $it") }
        val db = InternalDatabase.newInstance(context)
        try {
            db.insert(playlist)
            songs.forEachIndexed { index, song ->
                db.insert(song)
                db.insert(PlaylistSongMap(playlistId = playlist.id, songId = song.id, position = index))
            }
            context.startActivity(Intent(context, MainActivity::class.java).apply {
                action = MainActivity.ACTION_OPEN_WIDGET_TARGET
                putExtra(MainActivity.EXTRA_WIDGET_TARGET_TYPE, PlaylistWidgetReceiver.TARGET_TYPE_LOCAL)
                putExtra(MainActivity.EXTRA_WIDGET_TARGET_ID, playlist.id)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            })
            text(name)
            FoldableDisplay.fold()
            val activity = FoldableDisplay.activity()
            text(name)
            screenshot("foldable-playlist-folded")

            FoldableDisplay.unfold()
            assertSame("Unfolding keeps the running activity", activity, FoldableDisplay.activity())
            val title = text(name).visibleBounds
            val row = text("Fold track 10").visibleBounds
            screenshot("foldable-playlist-unfolded")
            assertTrue("Cover pane on the left, titles on the right: $title / $row", title.right <= row.left)

            device.swipe(device.displayWidth * 3 / 4, device.displayHeight * 7 / 10,
                device.displayWidth * 3 / 4, device.displayHeight * 3 / 10, 40)
            device.waitForIdle(2_500L)
            val pinnedTitle = text(name).visibleBounds
            assertEquals("The cover pane stays in place while the titles scroll", title, pinnedTitle)
            val visible = visibleRows()
            assertTrue("The titles scrolled", visible.first() != "Fold track 10")
            val middle = visible[visible.size / 2]

            FoldableDisplay.fold()
            assertSame("Folding keeps the running activity", activity, FoldableDisplay.activity())
            screenshot("foldable-playlist-folded-back")
            text(middle)
            println("FOLDABLE_LAYOUT_OK: same activity, two panes, scroll position kept")
        } finally {
            FoldableDisplay.reset()
            val activity = FoldableDisplay.activity()
            InstrumentationRegistry.getInstrumentation().runOnMainSync { activity?.finish() }
            db.delete(playlist)
            songs.forEach { db.delete(it) }
            db.close()
        }
    }
}
