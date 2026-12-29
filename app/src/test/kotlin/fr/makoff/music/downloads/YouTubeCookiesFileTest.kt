package fr.makoff.music.downloads

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class YouTubeCookiesFileTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val now = 1_800_000_000_000L
    private val later = 4_000_000_000L

    private fun line(name: String, value: String = "v-$name", domain: String = ".youtube.com", expiry: Any = later) =
        "$domain\tTRUE\t/\tTRUE\t$expiry\t$name\t$value"

    private val signedIn = listOf("# Netscape HTTP Cookie File", line("SAPISID"), "#HttpOnly_" + line("LOGIN_INFO")).joinToString("\n")

    @After
    fun tearDown() {
        YouTubeCookiesFile.delete(context)
    }

    @Test
    fun `only YouTube cookies are kept`() {
        val parsed = parseYouTubeCookies(signedIn + "\n" + listOf(
            line("SID", "google-secret", ".google.com"),
            line("session", "bank-secret", "bank.example"),
            line("trap", "evil-secret", "notyoutube.com"),
            line("PREF", "tz", "music.youtube.com"),
        ).joinToString("\r\n"), now)
        assertEquals(CookiesImport.ADDED, parsed.result)
        assertFalse("secret" in parsed.jar)
        assertTrue(".youtube.com\tTRUE\t/\tTRUE\t$later\tLOGIN_INFO\tv-LOGIN_INFO\n" in parsed.jar)
        // Python's cookie jar refuses a file whose second column disagrees with the leading dot.
        assertTrue("music.youtube.com\tFALSE\t/\tTRUE\t$later\tPREF\ttz\n" in parsed.jar)
    }

    @Test
    fun `text whose tabs became spaces is accepted`() {
        assertEquals(CookiesImport.ADDED, parseYouTubeCookies(signedIn.replace('\t', ' '), now).result)
    }

    @Test
    fun `session and fractional expiry dates are accepted`() {
        val parsed = parseYouTubeCookies(listOf(line("SAPISID", expiry = 0), line("LOGIN_INFO", expiry = "$later.52")).joinToString("\n"), now)
        assertEquals(CookiesImport.ADDED, parsed.result)
        assertTrue("\t$later\tLOGIN_INFO" in parsed.jar)
    }

    @Test
    fun `unusable files are explained`() {
        assertEquals(CookiesImport.NOT_COOKIES, parseYouTubeCookies("", now).result)
        assertEquals(CookiesImport.NOT_COOKIES, parseYouTubeCookies("""[{"domain": ".youtube.com", "name": "SAPISID"}]""", now).result)
        assertEquals(CookiesImport.NO_YOUTUBE, parseYouTubeCookies(line("SID", domain = ".google.com"), now).result)
        assertEquals(CookiesImport.SIGNED_OUT, parseYouTubeCookies(line("PREF"), now).result)
        assertEquals(CookiesImport.SIGNED_OUT, parseYouTubeCookies(line("SAPISID"), now).result)
        assertEquals(CookiesImport.EXPIRED, parseYouTubeCookies(
            line("SAPISID") + "\n" + line("LOGIN_INFO", expiry = now / 1000 - 1), now).result)
    }

    @Test
    fun `an invalid import keeps the previous file`() = runBlocking {
        assertEquals(CookiesImport.ADDED, YouTubeCookiesFile.import(context, signedIn))
        val stored = requireNotNull(YouTubeCookiesFile.load(context))
        assertEquals(CookiesImport.NOT_COOKIES, YouTubeCookiesFile.import(context, "hello"))
        assertEquals(stored.jar, YouTubeCookiesFile.load(context)?.jar)
        assertFalse("v-SAPISID" in stored.toString())
        assertTrue(File(context.noBackupFilesDir, "youtube-cookies.txt").isFile)
    }

    @Test
    fun `renewed cookies are saved unless the file was deleted or replaced`() = runBlocking {
        YouTubeCookiesFile.import(context, signedIn)
        val used = requireNotNull(YouTubeCookiesFile.load(context))
        YouTubeCookiesFile.update(context, used, signedIn.replace("v-LOGIN_INFO", "renewed"), rejected = false)
        assertTrue("renewed" in YouTubeCookiesFile.load(context)!!.jar)

        YouTubeCookiesFile.update(context, used, signedIn, rejected = false)
        assertTrue("renewed" in YouTubeCookiesFile.load(context)!!.jar)

        YouTubeCookiesFile.delete(context)
        YouTubeCookiesFile.update(context, used, signedIn, rejected = false)
        assertNull(YouTubeCookiesFile.load(context))
        assertNull(YouTubeCookiesFile.status.value)
    }

    @Test
    fun `a refused file is flagged and kept`() = runBlocking {
        YouTubeCookiesFile.import(context, signedIn)
        val used = requireNotNull(YouTubeCookiesFile.load(context))
        YouTubeCookiesFile.update(context, used, line("PREF"), rejected = true)
        assertTrue(YouTubeCookiesFile.status.value!!.rejected)
        assertEquals(used.jar, YouTubeCookiesFile.load(context)?.jar)
    }

    @Test
    fun `yt-dlp messages are recognised`() {
        assertTrue(isAgeRestrictedByYouTube("ERROR: [youtube] abc: Sign in to confirm your age. This video may be inappropriate for some users."))
        assertFalse(isAgeRestrictedByYouTube("ERROR: [youtube] abc: Sign in to confirm you're not a bot"))
        assertFalse(isAgeRestrictedByYouTube("WARNING: This video is age-restricted"))
        assertTrue(areCookiesRejected("WARNING: [youtube] The provided YouTube account cookies are no longer valid. They have likely been rotated"))
        assertFalse(areCookiesRejected(null))
    }

    @Test
    fun `the account is used when the file fails`() = runBlocking {
        assertEquals("account", withAccountFallback(null, hasAccount = true) { "account" })
        assertEquals("file", withAccountFallback({ "file" }, hasAccount = true) { "account" })
        assertEquals("account", withAccountFallback({ throw IOException() }, hasAccount = true) { "account" })
        assertEquals("account", withAccountFallback({ throw AgeRestrictedAudioException() }, hasAccount = true) { "account" })
        assertThrows(AgeRestrictedAudioException::class.java) {
            runBlocking { withAccountFallback<String>({ throw AgeRestrictedAudioException() }, hasAccount = false) { "account" } }
        }
        assertThrows(AudioUnavailableException::class.java) {
            runBlocking { withAccountFallback<String>({ throw AudioUnavailableException() }, hasAccount = true) { "account" } }
        }
        Unit
    }
}
