package fr.makoff.music.ui

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** With Navigation 2.9.0, Home stopped following its data after any return through its tab. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NavigationLifecycleTest {
    class Counter : ViewModel() {
        val value = MutableStateFlow(0)
    }

    private lateinit var navController: NavHostController
    private lateinit var counter: Counter
    private var shown = -1

    @Test
    fun `home keeps following its data after returning to its tab`() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().get().setContent {
            navController = rememberNavController()
            NavHost(navController, startDestination = "home") {
                composable("home") {
                    counter = viewModel()
                    val value by counter.value.collectAsStateWithLifecycle()
                    shown = value
                }
                composable("library") { }
            }
        }
        assertHomeIsLive("at launch")

        openTab("home")
        assertHomeIsLive("after opening Home from Home")

        openTab("library")
        openTab("home")
        assertHomeIsLive("after returning from Library")

        openTab("library")
        navController.popBackStack()
        assertHomeIsLive("after going back")
    }

    private fun openTab(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.startDestinationId) { saveState = route != "home" }
            launchSingleTop = true
            restoreState = route != "home"
        }
        settle()
    }

    private fun assertHomeIsLive(moment: String) {
        settle()
        assertEquals(moment, Lifecycle.State.RESUMED, navController.currentBackStackEntry?.lifecycle?.currentState)
        counter.value.value++
        settle()
        assertEquals(moment, counter.value.value, shown)
    }

    private fun settle() = repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400)) }
}
