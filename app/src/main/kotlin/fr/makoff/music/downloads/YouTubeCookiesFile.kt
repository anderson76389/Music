package fr.makoff.music.downloads

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal enum class CookiesImport { ADDED, UNREADABLE, NOT_COOKIES, NO_YOUTUBE, SIGNED_OUT, EXPIRED }

internal data class CookiesStatus(val addedAt: Long, val rejected: Boolean)

/** [toString] is redacted because these lines open the Google account they come from. */
internal class StoredCookies(val jar: String, val addedAt: Long, val rejected: Boolean) {
    override fun toString() = "StoredCookies"
}

internal class ParsedCookies(val result: CookiesImport, val jar: String = "")

/**
 * Reads a Netscape cookies.txt and keeps only its YouTube lines: yt-dlp needs nothing else,
 * and an export often holds the sessions of every other site.
 */
internal fun parseYouTubeCookies(text: String, nowMs: Long = System.currentTimeMillis()): ParsedCookies {
    val authentication = setOf("SAPISID", "__Secure-1PAPISID", "__Secure-3PAPISID")
    val lines = StringBuilder()
    val names = mutableSetOf<String>()
    val expiredNames = mutableSetOf<String>()
    var cookies = 0
    var youTube = 0
    text.removePrefix("\uFEFF").lineSequence().forEach { raw ->
        val line = raw.trimEnd('\r').trimStart().removePrefix("#HttpOnly_")
        if (line.isBlank() || line.startsWith("#")) return@forEach
        // Some clipboards and notes apps turn tabs into spaces.
        val fields = if ('\t' in line) line.split('\t') else line.trim().split(Regex(" +"))
        if (fields.size != 7) return@forEach
        val (domainField, _, path, secure, expiry) = fields
        val domain = domainField.trim().lowercase()
        val name = fields[5].trim()
        val value = fields[6].trim()
        if (!domain.matches(Regex("\\.?[a-z0-9-]+(\\.[a-z0-9-]+)+")) || !path.startsWith("/")) return@forEach
        cookies++
        if (domain.removePrefix(".") != "youtube.com" && !domain.endsWith(".youtube.com")) return@forEach
        youTube++
        if (!name.matches(Regex("[A-Za-z0-9_.-]+")) || value.isEmpty() || (path + value).any { it.isISOControl() }) return@forEach
        val expiresAt = expiry.trim().toDoubleOrNull()?.toLong()?.coerceAtLeast(0L) ?: 0L
        if (expiresAt in 1..(nowMs / 1000)) {
            expiredNames += name
            return@forEach
        }
        names += name
        lines.append(listOf(domain, if (domain.startsWith(".")) "TRUE" else "FALSE", path,
            if (secure.trim().equals("TRUE", true)) "TRUE" else "FALSE", expiresAt, name, value).joinToString("\t")).append('\n')
    }
    fun signedIn(found: Set<String>) = "LOGIN_INFO" in found && authentication.any { it in found }
    return when {
        cookies == 0 -> ParsedCookies(CookiesImport.NOT_COOKIES)
        youTube == 0 -> ParsedCookies(CookiesImport.NO_YOUTUBE)
        signedIn(names) -> ParsedCookies(CookiesImport.ADDED, NETSCAPE_HEADER + lines)
        signedIn(names + expiredNames) -> ParsedCookies(CookiesImport.EXPIRED)
        else -> ParsedCookies(CookiesImport.SIGNED_OUT)
    }
}

private const val NETSCAPE_HEADER = "# Netscape HTTP Cookie File\n"

/** The optional cookies.txt chosen by the user. It never leaves private storage and is never backed up. */
internal object YouTubeCookiesFile {
    private const val MAX_BYTES = 1024 * 1024
    private val state = MutableStateFlow<CookiesStatus?>(null)
    val status: StateFlow<CookiesStatus?> = state.asStateFlow()

    private fun file(context: Context) = File(context.noBackupFilesDir, "youtube-cookies.txt")

    suspend fun import(context: Context, uri: Uri): CookiesImport = withContext(Dispatchers.IO) {
        val text = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    if (output.size() > MAX_BYTES) return@withContext CookiesImport.NOT_COOKIES
                }
                output.toString("UTF-8")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return@withContext CookiesImport.UNREADABLE
        import(context, text)
    }

    suspend fun import(context: Context, text: String): CookiesImport = withContext(Dispatchers.IO) {
        if (text.length > MAX_BYTES) return@withContext CookiesImport.NOT_COOKIES
        val parsed = parseYouTubeCookies(text)
        if (parsed.result != CookiesImport.ADDED) return@withContext parsed.result
        try {
            write(context, StoredCookies(parsed.jar, System.currentTimeMillis(), rejected = false))
            CookiesImport.ADDED
        } catch (_: IOException) {
            CookiesImport.UNREADABLE
        }
    }

    @Synchronized
    fun load(context: Context): StoredCookies? {
        val stored = runCatching {
            file(context).takeIf { it.isFile }?.readText()?.let { text ->
                val (header, jar) = text.split('\n', limit = 2)
                val (addedAt, rejected) = header.removePrefix("# ").split(' ')
                StoredCookies(jar, addedAt.toLong(), rejected.toBooleanStrict())
            }
        }.getOrNull()
        state.value = stored?.let { CookiesStatus(it.addedAt, it.rejected) }
        return stored
    }

    @Synchronized
    fun delete(context: Context): Boolean {
        val target = file(context)
        val deleted = !target.exists() || target.delete()
        load(context)
        return deleted
    }

    /** YouTube renews these cookies as they are used; without the new ones the file would stop working sooner. */
    @Synchronized
    fun update(context: Context, used: StoredCookies, jar: String?, rejected: Boolean) {
        val current = load(context) ?: return
        // Another download renewed the file, or the user replaced it, in the meantime.
        if (current.addedAt != used.addedAt || current.jar != used.jar) return
        val renewed = jar?.takeUnless { rejected }?.let(::parseYouTubeCookies)?.takeIf { it.result == CookiesImport.ADDED }?.jar
        if (renewed == null && current.rejected == rejected) return
        runCatching { write(context, StoredCookies(renewed ?: current.jar, current.addedAt, rejected)) }
    }

    @Synchronized
    private fun write(context: Context, cookies: StoredCookies) {
        val target = file(context)
        val replacement = File(target.parentFile, "${target.name}.new")
        try {
            replacement.writeText("# ${cookies.addedAt} ${cookies.rejected}\n${cookies.jar}")
            Files.move(replacement.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            replacement.delete()
        }
        load(context)
    }
}
