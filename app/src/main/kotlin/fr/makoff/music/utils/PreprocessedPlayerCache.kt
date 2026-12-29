/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package fr.makoff.music.utils

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Keeps solved YouTube player scripts on disk: preparing one again takes seconds, reading it back does not. */
internal class PreprocessedPlayerCache(private val directory: File) {
    suspend fun read(key: String): String? =
        withContext(Dispatchers.IO) { file(key)?.takeIf(File::isFile)?.readText() }

    suspend fun write(
        key: String,
        value: String?,
    ) = withContext(Dispatchers.IO) {
        val target = file(key) ?: return@withContext
        if (value == null) {
            target.delete()
            return@withContext
        }
        directory.mkdirs()
        val partial = File(directory, "$key.tmp")
        partial.writeText(value)
        if (!partial.renameTo(target)) partial.delete()
        directory
            .listFiles()
            .orEmpty()
            .sortedByDescending(File::lastModified)
            .drop(MAX_PLAYERS)
            .forEach(File::delete)
    }

    private fun file(key: String): File? = key.takeIf(KEY_REGEX::matches)?.let { File(directory, it) }

    private companion object {
        const val MAX_PLAYERS = 4
        val KEY_REGEX = Regex("[a-f0-9]{40}")
    }
}
