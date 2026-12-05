package fr.makoff.music.ui.screens.settings

import android.app.DownloadManager
import android.content.Context
import android.os.Environment
import androidx.core.content.pm.PackageInfoCompat
import android.content.BroadcastReceiver
import android.content.Intent
import kotlin.concurrent.thread
import java.io.File

/**
 * Music's in-app update always uses ONE staged installer. Android replaces the
 * installed package, but its DownloadManager record and staged APK are not
 * automatically removed after package installation.
 *
 * Only an installer for THIS package at an already installed version may be
 * deleted. A newer update waiting to be installed must be left untouched.
 * This never touches offline songs, Media3 caches or other user downloads.
 */
internal object ApkUpdateStorage {
    private const val PREFS = "apk-update"
    private const val STAGED_APK = "updates/Apple Music.apk"

    fun apkFile(context: Context): File {
        // A null external-files directory must never resolve to a relative
        // "updates/..." path. DownloadManager requires a real, app-owned path.
        val directory = requireNotNull(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)) {
            "Le stockage temporaire des mises à jour est indisponible"
        }
        return File(directory, STAGED_APK)
    }

    fun isObsoleteInstaller(
        installedPackage: String,
        installedVersion: Long,
        archivePackage: String?,
        archiveVersion: Long?,
    ): Boolean =
        archivePackage == installedPackage && archiveVersion != null &&
            archiveVersion > 0 && archiveVersion <= installedVersion

    /**
     * An update the user abandons or that fails verification should not leave
     * a ~200 MB installer in app storage. The only affected file is the fixed,
     * app-private staging path and its own DownloadManager row; never touch
     * exported media, downloads, offline tracks, or the player cache.
     */
    @Synchronized
    fun discardPendingInstaller(context: Context, expectedId: Long? = null) {
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val downloadId = preferences.getLong("id", -1L)
        if (expectedId != null && expectedId != downloadId) return
        if (downloadId >= 0L) {
            runCatching {
                context.getSystemService(DownloadManager::class.java)?.remove(downloadId)
            }
        }
        val staged = apkFile(context)
        if (staged.isFile && !staged.delete()) return
        preferences.edit().remove("id").remove("url").apply()
    }

    @Suppress("DEPRECATION")
    @Synchronized
    fun cleanupIfInstalled(context: Context) {
        val staged = apkFile(context)
        val directory = staged.parentFile ?: return
        val root = directory.canonicalFile
        if (root != File(directory.parentFile?.canonicalFile, "updates")) return
        val pm = context.packageManager
        val installed = PackageInfoCompat.getLongVersionCode(pm.getPackageInfo(context.packageName, 0))
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id = preferences.getLong("id", -1L)
        val downloads = context.getSystemService(DownloadManager::class.java)
        val status = if (id < 0) null else downloads?.query(DownloadManager.Query().setFilterById(id))?.use {
            if (it.moveToFirst()) it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) else null
        }
        val active = status == DownloadManager.STATUS_PENDING || status == DownloadManager.STATUS_RUNNING ||
            status == DownloadManager.STATUS_PAUSED
        for (file in directory.listFiles().orEmpty()) {
            if (!file.isFile || file.canonicalFile != File(root, file.name)) continue
            if (file == staged && active) continue
            val partial = file.name.endsWith(".apk.part", ignoreCase = true)
            if (!partial && !file.extension.equals("apk", ignoreCase = true)) continue
            val age = System.currentTimeMillis() - file.lastModified()
            val archive = if (partial) null else pm.getPackageArchiveInfo(file.absolutePath, 0)
            val remove = when {
                archive != null -> isObsoleteInstaller(context.packageName, installed, archive.packageName,
                    PackageInfoCompat.getLongVersionCode(archive))
                file == staged && status == DownloadManager.STATUS_FAILED -> true
                partial -> age >= 24L * 60 * 60 * 1000
                else -> age >= 7L * 24 * 60 * 60 * 1000
            }
            if (remove) {
                if (file == staged) discardPendingInstaller(context) else file.delete()
            }
        }
        if (!active && !staged.exists() && id >= 0) discardPendingInstaller(context)
    }
}

class UpdateInstalledReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        thread(name = "music-update-cleanup") {
            try {
                ApkUpdateStorage.cleanupIfInstalled(context)
            } catch (e: Exception) {
                android.util.Log.w("MusicUpdater", "Installer cleanup will be retried on launch", e)
            } finally {
                pending.finish()
            }
        }
    }
}
