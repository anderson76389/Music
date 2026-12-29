/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package fr.makoff.music.utils

import android.content.SharedPreferences
import fr.makoff.music.innertube.SignedOutException
import fr.makoff.music.innertubex.InnerTubeHttpException
import java.io.IOException

/** What the user changed in the app and YouTube has to be told about. */
internal enum class RemoteChange(val key: String) {
    SONG_LIKE("song"),
    ALBUM("album"),
    PLAYLIST("playlist"),
    ARTIST("artist"),
    PODCAST("podcast"),
    EPISODE("episode"),
    LIBRARY("library"),
    PLAYLIST_CREATE("playlist_create"),
    PLAYLIST_NAME("playlist_name"),
    PLAYLIST_DELETE("playlist_delete"),
    PLAYLIST_SONG_ADD("playlist_song_add"),
    PLAYLIST_SONG_REMOVE("playlist_song_remove"),
}

internal data class PendingChange(
    val type: RemoteChange,
    val id: String,
    val value: String,
    val recordedAt: Long,
    val sentAt: Long = 0L,
    val attempts: Int = 0,
) {
    val isSent get() = sentAt > 0L
    val enabled get() = value == "true"

    fun encode() = "$recordedAt|$sentAt|$attempts|$value"

    companion object {
        fun decode(type: RemoteChange, id: String, encoded: String): PendingChange? {
            val parts = encoded.split("|", limit = 4)
            if (parts.size != 4) return null
            return PendingChange(
                type = type,
                id = id,
                value = parts[3],
                recordedAt = parts[0].toLongOrNull() ?: return null,
                sentAt = parts[1].toLongOrNull() ?: return null,
                attempts = parts[2].toIntOrNull() ?: return null,
            )
        }
    }
}

internal interface OutboxStorage {
    fun all(): Map<String, String>
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun remove(key: String)
}

internal class PreferencesOutboxStorage(private val preferences: SharedPreferences) : OutboxStorage {
    override fun all(): Map<String, String> =
        preferences.all.mapNotNull { (key, value) -> (value as? String)?.let { key to it } }.toMap()

    override fun get(key: String): String? = preferences.getString(key, null)

    override fun put(key: String, value: String) = preferences.edit().putString(key, value).apply()

    override fun remove(key: String) = preferences.edit().remove(key).apply()
}

/**
 * Changes made in the app, kept until YouTube shows them. They survive a lost connection and a
 * restart, and are kept apart for each account.
 */
internal class SyncOutbox(
    private val storage: OutboxStorage,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var lastRecordedAt = 0L

    private fun prefix(account: String) = "$account/"

    private fun key(account: String, type: RemoteChange, id: String) = "${prefix(account)}${type.key}/$id"

    @Synchronized
    fun record(account: String, type: RemoteChange, id: String, value: String): PendingChange {
        // Two taps in the same millisecond must still be told apart by [stillCurrent].
        lastRecordedAt = maxOf(clock(), lastRecordedAt + 1)
        return PendingChange(type, id, value, lastRecordedAt)
            .also { storage.put(key(account, type, id), it.encode()) }
    }

    @Synchronized
    fun find(account: String, type: RemoteChange, id: String): PendingChange? =
        storage.get(key(account, type, id))?.let { PendingChange.decode(type, id, it) }

    @Synchronized
    fun changes(account: String): List<PendingChange> {
        val prefix = prefix(account)
        return storage.all()
            .filterKeys { it.startsWith(prefix) }
            .mapNotNull { (key, value) ->
                val typeAndId = key.removePrefix(prefix)
                val type = RemoteChange.entries.find { it.key == typeAndId.substringBefore('/') } ?: return@mapNotNull null
                PendingChange.decode(type, typeAndId.substringAfter('/'), value)
            }.sortedBy { it.recordedAt }
    }

    fun unsent(account: String): List<PendingChange> = changes(account).filterNot { it.isSent }

    private fun stillCurrent(account: String, change: PendingChange) =
        find(account, change.type, change.id)?.recordedAt == change.recordedAt

    /** Ignored when the user changed their mind during the request: the newer choice is still to send. */
    @Synchronized
    fun markSent(account: String, change: PendingChange) {
        if (stillCurrent(account, change)) {
            storage.put(key(account, change.type, change.id), change.copy(sentAt = clock()).encode())
        }
    }

    @Synchronized
    fun forget(account: String, change: PendingChange) {
        if (stillCurrent(account, change)) storage.remove(key(account, change.type, change.id))
    }

    /** Returns false once YouTube refused the change too often to keep trying. */
    @Synchronized
    fun markFailed(account: String, change: PendingChange, error: Throwable): Boolean {
        if (isTemporaryFailure(error) || !stillCurrent(account, change)) return true
        val attempts = change.attempts + 1
        if (attempts >= MAX_REFUSALS) {
            if (isLastingRemoval(change)) markSent(account, change) else forget(account, change)
            return false
        }
        storage.put(key(account, change.type, change.id), change.copy(attempts = attempts).encode())
        return true
    }

    /**
     * Whether what YouTube lists may replace the local state. A choice not yet sent always wins.
     * Once sent, it is protected while YouTube's lists catch up, then the account decides: the
     * user may have changed it back in another client.
     */
    @Synchronized
    fun acceptsRemote(account: String, type: RemoteChange, id: String, remoteEnabled: Boolean): Boolean {
        val change = find(account, type, id) ?: return true
        val matches = remoteBookmarkMatchesIntent(change.enabled, remoteEnabled)
        if (!matches && isProtected(change)) return false
        storage.remove(key(account, type, id))
        return true
    }

    fun isProtected(change: PendingChange) =
        !change.isSent || isLastingRemoval(change) || clock() - change.sentAt < REMOTE_CATCH_UP_MS

    /**
     * YouTube keeps listing some playlists after their removal, such as its yearly recaps. What the
     * user removed must not come back for that, so it stays out until a list without it is seen.
     */
    private fun isLastingRemoval(change: PendingChange) = change.type in LASTING_REMOVALS && !change.enabled

    @Synchronized
    fun clear() = storage.all().keys.forEach(storage::remove)

    companion object {
        const val REMOTE_CATCH_UP_MS = 15 * 60 * 1000L
        const val MAX_REFUSALS = 5
        private val LASTING_REMOVALS =
            setOf(RemoteChange.PLAYLIST, RemoteChange.PLAYLIST_DELETE, RemoteChange.ALBUM)
    }
}

/** No connection, an expired session or an overloaded server say nothing about the change itself. */
internal fun isTemporaryFailure(error: Throwable): Boolean =
    when (error) {
        is IOException, is SignedOutException -> true
        is InnerTubeHttpException -> error.status.value.let { it == 401 || it == 408 || it == 429 || it >= 500 }
        else -> false
    }

/**
 * Tells entries the user removed on YouTube from entries YouTube merely stopped showing.
 *
 * YouTube counts unavailable songs in a list without returning them. A list that misses more
 * entries than before therefore hides some, or was cut: what disappeared is then kept.
 */
internal class RemoteListState(
    /** Entries counted but not returned, last time. */
    val missing: Int?,
    /** Entries kept although YouTube no longer returns them. */
    val hidden: Set<String> = emptySet(),
) {
    class Decision(val removed: Set<String>, val next: RemoteListState)

    fun resolve(absent: Set<String>, returned: Int, advertised: Int?): Decision {
        val nowMissing = ((advertised ?: returned) - returned).coerceAtLeast(0)
        if (nowMissing == 0) return Decision(absent, RemoteListState(0))
        val stillHidden = hidden intersect absent
        val unexplained = absent - stillHidden
        val trustworthy = missing != null && nowMissing <= missing && nowMissing < PAGE_SIZE
        return if (trustworthy) {
            Decision(unexplained, RemoteListState(nowMissing, stillHidden))
        } else {
            Decision(emptySet(), RemoteListState(nowMissing, stillHidden + unexplained))
        }
    }

    fun encode() = (listOf(missing?.toString().orEmpty()) + hidden).joinToString("\n")

    companion object {
        private const val PAGE_SIZE = 100

        fun decode(encoded: String?): RemoteListState {
            val lines = encoded?.split("\n") ?: return RemoteListState(null)
            return RemoteListState(lines.first().toIntOrNull(), lines.drop(1).filterTo(mutableSetOf()) { it.isNotBlank() })
        }
    }
}
