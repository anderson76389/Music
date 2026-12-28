package fr.makoff.music

import android.app.Activity
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.UiDevice

/**
 * Same dp sizes as the HONOR Magic V6 displays (2172 x 2352 inside, 1080 x 2420
 * outside, at 480 dpi), rendered at half resolution for software emulators.
 */
internal object FoldableDisplay {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)

    fun unfold() = apply(1086, 1176, 240) { it in 700..740 }

    fun fold() = apply(540, 1210, 240) { it in 340..380 }

    fun reset() {
        device.executeShellCommand("wm size reset")
        device.executeShellCommand("wm density reset")
        SystemClock.sleep(1000)
    }

    fun activity(): Activity? {
        var activity: Activity? = null
        instrumentation.runOnMainSync {
            activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .firstOrNull { it is MainActivity }
        }
        return activity
    }

    private fun apply(width: Int, height: Int, density: Int, expectedWidthDp: (Int) -> Boolean) {
        device.executeShellCommand("wm size ${width}x$height")
        device.executeShellCommand("wm density $density")
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (activity()?.resources?.configuration?.screenWidthDp?.let(expectedWidthDp) != true) {
            check(SystemClock.elapsedRealtime() < deadline) { "Display did not change to ${width}x$height" }
            SystemClock.sleep(100)
        }
        SystemClock.sleep(1500)
        device.waitForIdle(2_500L)
    }
}
