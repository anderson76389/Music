package fr.makoff.music.ui

import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.datastore.preferences.core.edit
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import fr.makoff.music.LocalPlayerAwareWindowInsets
import fr.makoff.music.LocalSyncUtils
import fr.makoff.music.R
import fr.makoff.music.constants.AccountNameKey
import fr.makoff.music.constants.DataSyncIdKey
import fr.makoff.music.constants.InnerTubeAuthUserKey
import fr.makoff.music.constants.InnerTubeCookieKey
import fr.makoff.music.db.InternalDatabase
import fr.makoff.music.db.MusicDatabase
import fr.makoff.music.innertube.YouTube
import fr.makoff.music.ui.screens.LoginScreen
import fr.makoff.music.utils.FakeYouTubeMusic
import fr.makoff.music.utils.SyncUtils
import fr.makoff.music.utils.dataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import kotlin.concurrent.thread

/** Walks through "Switch YouTube channel" with a stand-in web page and account. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ChannelSwitchTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val remote = FakeYouTubeMusic()
    private val internal = Room.inMemoryDatabaseBuilder(context, InternalDatabase::class.java).allowMainThreadQueries().build()
    private val database = MusicDatabase(internal)
    private val sync = SyncUtils(context, database)
    private lateinit var navController: NavHostController
    private var restarts = 0

    /** The web page always opens on the main channel, whichever one the app uses. */
    private val pageDataSyncId = "${FakeYouTubeMusic.MAIN}||"

    @Volatile private var page: Any? = null

    /** Like a real page, answers the screen from another thread. */
    private val answers = thread(isDaemon = true) {
        while (!Thread.interrupted()) {
            try {
                page?.let(::answer)
                Thread.sleep(50)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    @Before
    fun setUp() {
        // Otherwise the endless progress animation keeps the main thread busy forever.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    @After
    fun tearDown() {
        answers.interrupt()
        answers.join()
        internal.close()
    }

    /** One test, because Compose does not start twice in the same Robolectric sandbox. */
    @Test
    fun `leaving the channel page keeps the channel and choosing one switches to it`() {
        openHome(FakeYouTubeMusic.OTHER)

        remote.offline = true
        openChannelPage()
        waitUntil("the error") { node(context.getString(R.string.youtube_channels_failed)) != null }
        navController.navigateUp()
        assertBackOn(FakeYouTubeMusic.OTHER)
        remote.offline = false

        openChannelPage()
        waitUntil("the channels") { node("Main channel") != null }
        tap("Main channel")
        tap(context.getString(android.R.string.cancel))
        assertBackOn(FakeYouTubeMusic.OTHER)

        openChannelPage()
        waitUntil("the channels") { node("Other channel") != null }
        tap(context.getString(R.string.continue_action))
        assertBackOn(FakeYouTubeMusic.OTHER)

        remote.other.likes += "song0000001"
        runBlocking { sync.performFullSyncSuspend() }
        assertEquals(1, runBlocking { database.likedSongIds() }.size)
        openChannelPage()
        waitUntil("the channels") { node("Main channel") != null }
        tap("Main channel")
        tap(context.getString(R.string.continue_action))
        waitUntil("the channel's page") { webView()?.let { shadowOf(it).lastLoadedUrl }.orEmpty().contains("channel=channel") }
        finishPage()
        waitUntil("the restart") { restarts == 1 }
        assertEquals(FakeYouTubeMusic.MAIN, saved(DataSyncIdKey))
        assertEquals("Main channel", saved(AccountNameKey))
        assertTrue(runBlocking { database.likedSongIds() }.isEmpty())
        assertEquals("Nothing is removed on YouTube", listOf("song0000001"), remote.other.likes.toList())
    }

    private fun assertBackOn(channel: String) {
        waitUntil("the return to Home") { navController.currentDestination?.route == "home" && webView() == null }
        assertEquals(channel, YouTube.dataSyncId)
        assertEquals(COOKIE, YouTube.cookie)
        assertEquals(channel, saved(DataSyncIdKey))
        assertEquals(0, restarts)
    }

    private fun openHome(channel: String) {
        YouTube.useTransportForTesting(remote.client())
        YouTube.cookie = COOKIE
        YouTube.dataSyncId = channel
        YouTube.authUser = "0"
        runBlocking {
            context.dataStore.edit {
                it[InnerTubeCookieKey] = COOKIE
                it[DataSyncIdKey] = channel
                it[InnerTubeAuthUserKey] = "0"
            }
        }
        Robolectric.buildActivity(ComponentActivity::class.java).setup().get().setContent {
            navController = rememberNavController()
            CompositionLocalProvider(
                LocalSyncUtils provides sync,
                LocalPlayerAwareWindowInsets provides WindowInsets(0, 0, 0, 0),
            ) {
                NavHost(navController, startDestination = "home") {
                    composable("home") { }
                    composable("switch_channel") {
                        LoginScreen(navController, isSwitchingChannel = true, onSessionSaved = { restarts++ })
                    }
                }
            }
        }
        settle()
    }

    private fun openChannelPage() {
        navController.navigate("switch_channel")
        waitUntil("the web page") { webView() != null }
        finishPage()
    }

    private fun finishPage() {
        val webView = webView()!!
        page = shadowOf(webView).getJavascriptInterface("Android")
        shadowOf(webView).webViewClient.onPageFinished(webView, "https://music.youtube.com/")
    }

    private fun answer(page: Any) {
        fun call(method: String, value: String) =
            page.javaClass.getMethod(method, String::class.java).apply { isAccessible = true }.invoke(page, value)
        call("onRetrieveVisitorData", "visitor")
        call("onRetrieveDataSyncId", pageDataSyncId)
        call("onRetrieveAuthUser", "0")
    }

    private fun tap(text: String) {
        val clickable = generateSequence(node(text) ?: error("No \"$text\" on screen")) { it.parent }
            .first { SemanticsActions.OnClick in it.config }
        clickable.config[SemanticsActions.OnClick].action!!.invoke()
        settle()
    }

    private fun node(text: String): SemanticsNode? =
        WindowInspector.getGlobalWindowViews().flatMap(::views).filterIsInstance<RootForTest>()
            .flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false) }
            .firstOrNull { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }

    private fun webView(): WebView? =
        WindowInspector.getGlobalWindowViews().flatMap(::views).filterIsInstance<WebView>().firstOrNull()

    private fun views(view: View): List<View> =
        listOf(view) + (view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { views(group.getChildAt(it)) } }.orEmpty()

    private fun <T> saved(key: androidx.datastore.preferences.core.Preferences.Key<T>) =
        runBlocking { context.dataStore.data.first()[key] }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        repeat(400) {
            settle()
            if (condition()) return
            Thread.sleep(25)
        }
        throw AssertionError("Still waiting for $what")
    }

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))

    private companion object {
        const val COOKIE = "SAPISID=test"
    }
}
