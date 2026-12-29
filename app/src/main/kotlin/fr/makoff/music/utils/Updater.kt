/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package fr.makoff.music.utils

import fr.makoff.music.BuildConfig
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.CancellationException
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class ReleaseInfo(
    val tagName: String,
    val versionName: String,
    val description: String,
    val releaseDate: String,
    val assets: List<ReleaseAsset>,
    val versionCode: Long? = null,
)

data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val size: Long,
    val architecture: String,
    val variant: String // "foss" or "gms"
)

object Updater {
    private val client = HttpClient {
        install(HttpTimeout) { requestTimeoutMillis = 15_000 }
    }
    var lastCheckTime = -1L
        private set
    
    private var cachedReleaseInfo: ReleaseInfo? = null
    private var cachedAllReleases: List<ReleaseInfo> = emptyList()
    
    private const val CHECK_INTERVAL_MILLIS = 5 * 60 * 1000L // Automatic checks also run when returning to the app.
    internal const val GITHUB_API_BASE = "https://api.github.com/repos/anderson76389/Music"
    internal const val RENAMED_GITHUB_API_BASE = "https://api.github.com/repos/anderson76389/Apple-Music"

    private suspend fun fetchRepositoryApi(httpClient: HttpClient, endpoint: String): HttpResponse {
        // GitHub normally redirects the former repo URL, but a direct fallback
        // also covers API clients or proxies that do not preserve redirects.
        try {
            val old = httpClient.get("$GITHUB_API_BASE/$endpoint")
            if (old.status.value != 404 && old.status.value !in 300..399) return old
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Try the renamed repository endpoint after old-path failures.
        }
        return httpClient.get("$RENAMED_GITHUB_API_BASE/$endpoint")
    }

    /**
     * Compares two version strings.
     * Returns: 1 if v1 > v2, -1 if v1 < v2, 0 if equal
     */
    fun compareVersions(v1: String, v2: String): Int {
        val v1Parts = v1.removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
        val v2Parts = v2.removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
        val maxLength = maxOf(v1Parts.size, v2Parts.size)
        
        for (i in 0 until maxLength) {
            val part1 = v1Parts.getOrNull(i) ?: 0
            val part2 = v2Parts.getOrNull(i) ?: 0
            when {
                part1 > part2 -> return 1
                part1 < part2 -> return -1
            }
        }
        return 0
    }

    /**
     * Checks if the latest version is newer than the current version.
     * Returns true if an update is available (latestVersion > currentVersion)
     */
    fun isUpdateAvailable(currentVersion: String, latestVersion: String): Boolean {
        return compareVersions(latestVersion, currentVersion) > 0
    }

    /**
     * Get the current app's architecture and variant
     */
    private fun getCurrentAppVariant(): Pair<String, String> {
        val architecture = android.os.Build.SUPPORTED_ABIS.firstOrNull { it in setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86") } ?: BuildConfig.ARCHITECTURE
        val variant = if (BuildConfig.CAST_AVAILABLE) "gms" else "foss"
        return architecture to variant
    }

    // Keep the existing repository URL while accepting assets from the renamed
    // GitHub repository. Ship this before changing the repository name: old
    // installed versions must be able to upgrade to a rename-aware APK.
    private val trustedReleasePaths = listOf(
        "/anderson76389/Music/releases/download/",
        "/anderson76389/Apple-Music/releases/download/",
    )

    private fun isOwnReleaseAssetUrl(url: String, validFile: (String) -> Boolean): Boolean = runCatching {
        val uri = java.net.URI(url)
        val rawPath = uri.rawPath.orEmpty()
        val prefix = trustedReleasePaths.firstOrNull { rawPath.startsWith(it) }
            ?: return@runCatching false
        val relative = rawPath.removePrefix(prefix)
        val tag = relative.substringBefore('/', missingDelimiterValue = "")
        val filename = relative.substringAfter('/', missingDelimiterValue = "")
        uri.scheme == "https" && uri.host == "github.com" && uri.userInfo == null &&
            uri.port == -1 && uri.rawQuery == null && uri.rawFragment == null &&
            tag.isNotBlank() && filename.isNotBlank() && '/' !in filename && validFile(filename)
    }.getOrDefault(false)

    internal fun isOwnApkUrl(url: String): Boolean =
        isOwnReleaseAssetUrl(url) { it.endsWith(".apk") }

    internal fun isOwnBuildInfoUrl(url: String): Boolean =
        isOwnReleaseAssetUrl(url) { it == "BUILD.txt" }

    /**
     * Parse release assets from GitHub API response
     */
    internal fun parseAssets(assetsArray: JSONArray): List<ReleaseAsset> {
        val assets = mutableListOf<ReleaseAsset>()
        
        for (i in 0 until assetsArray.length()) {
            val asset = assetsArray.getJSONObject(i)
            val name = asset.getString("name")
            
            // Skip non-APK files
            if (!name.endsWith(".apk")) continue
            
            val downloadUrl = asset.getString("browser_download_url")
            val size = asset.getLong("size")
            if (!isOwnApkUrl(downloadUrl) || size <= 0) continue
            
            // Parse architecture and variant from filename
            val (arch, variant) = when {
                // Small signed APKs use the same application ID and key as the
                // universal build, so updates replace the existing installation.
                name.startsWith("Apple.Music-") && name.endsWith(".apk") &&
                    name.removePrefix("Apple.Music-").removeSuffix(".apk") in
                    setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64") ->
                    name.removePrefix("Apple.Music-").removeSuffix(".apk") to "gms"
                name == "Apple.Music.apk" || name == "Apple Music.apk" || name == "Metrolist.apk" || name == "MAKOFF-Music-universal.apk" -> "universal" to "gms"
                name == "MAKOFF-Music.apk" -> "universal" to "foss"
                name == "MAKOFF-Music-Google-Cast.apk" -> "universal" to "gms"
                name.startsWith("app-") && name.endsWith("-release.apk") -> {
                    val arch = name.removePrefix("app-").removeSuffix("-release.apk")
                    arch to "foss"
                }
                name.startsWith("app-") && name.endsWith("-with-Google-Cast.apk") -> {
                    val arch = name.removePrefix("app-").removeSuffix("-with-Google-Cast.apk")
                    arch to "gms"
                }
                else -> null to null
            }
            
            if (arch != null && variant != null) {
                assets.add(ReleaseAsset(name, downloadUrl, size, arch, variant))
            }
        }
        
        return assets
    }

    /**
     * Fetch latest release from GitHub API
     */
    suspend fun getLatestRelease(forceRefresh: Boolean = false): Result<ReleaseInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                // Return cached if available and not forcing refresh
                if (cachedReleaseInfo != null && !forceRefresh) {
                    return@runCatching cachedReleaseInfo!!
                }
                
                check(BuildConfig.UPDATER_AVAILABLE) { "Mises à jour non configurées pour Apple Music" }
                val releaseInfo = fetchLatestRelease(client)

                cachedReleaseInfo = releaseInfo
                lastCheckTime = System.currentTimeMillis()
                releaseInfo
            }
        }

    internal suspend fun fetchLatestRelease(httpClient: HttpClient): ReleaseInfo {
        val response = fetchRepositoryApi(httpClient, "releases/latest")
        check(response.status.value in 200..299) { "GitHub HTTP ${response.status.value}" }
        val json = JSONObject(response.bodyAsText())
        val rawAssets = json.getJSONArray("assets")
        var versionCode: Long? = null
        for (index in 0 until rawAssets.length()) {
            val asset = rawAssets.getJSONObject(index)
            if (asset.optString("name") != "BUILD.txt") continue
            val url = asset.getString("browser_download_url")
            check(isOwnBuildInfoUrl(url)) { "GitHub BUILD.txt URL non reconnue" }
            val metadata = httpClient.get(url)
            check(metadata.status.value in 200..299) { "GitHub HTTP ${metadata.status.value}" }
            versionCode = parsePublishedVersionCode(metadata.bodyAsText())
            break
        }
        return ReleaseInfo(
            tagName = json.getString("tag_name"),
            versionName = json.getString("tag_name").removePrefix("v"),
            description = FrenchReleaseNotes.translate(
                json.getString("tag_name"),
                json.optString("body").takeUnless { json.isNull("body") }.orEmpty(),
            ),
            releaseDate = json.getString("published_at"),
            assets = parseAssets(rawAssets),
            versionCode = versionCode,
        )
    }

    internal fun parsePublishedVersionCode(metadata: String): Long {
        val code = metadata.lineSequence().firstOrNull { it.startsWith("MUSIC_VERSION_CODE=") }
            ?.substringAfter('=')?.trim()?.toLongOrNull()
        check(code != null && code in 1..2100000000L) { "Numéro de version publié invalide" }
        return code
    }

    internal fun isNewerRelease(currentCode: Long, currentName: String, release: ReleaseInfo): Boolean =
        release.versionCode?.let { it > currentCode } ?: isUpdateAvailable(currentName, release.versionName)

    /**
     * Fetch all releases from GitHub API (paginated)
     */
    suspend fun getAllReleases(forceRefresh: Boolean = false): Result<List<ReleaseInfo>> =
        withContext(Dispatchers.IO) {
            try {
                val releases = if (cachedAllReleases.isNotEmpty() && !forceRefresh) {
                    cachedAllReleases
                } else {
                    fetchReleaseHistory(client).also { cachedAllReleases = it }
                }
                Result.success(releases)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    // Reading release notes is available even when APK auto-updates are disabled.
    internal suspend fun fetchReleaseHistory(httpClient: HttpClient): List<ReleaseInfo> {
        val releases = mutableListOf<ReleaseInfo>()
        for (page in 1..10) {
            val response = fetchRepositoryApi(httpClient, "releases?page=$page&per_page=30")
            check(response.status.value in 200..299) { "GitHub HTTP ${response.status.value}" }
            val json = JSONArray(response.bodyAsText())
            for (i in 0 until json.length()) {
                val release = json.getJSONObject(i)
                if (release.optBoolean("draft")) continue
                releases.add(ReleaseInfo(
                    tagName = release.getString("tag_name"),
                    versionName = release.getString("tag_name").removePrefix("v"),
                    description = FrenchReleaseNotes.translate(
                        release.getString("tag_name"),
                        release.optString("body").takeUnless { release.isNull("body") }.orEmpty(),
                    ),
                    releaseDate = release.getString("published_at"),
                    assets = parseAssets(release.getJSONArray("assets"))
                ))
            }
            if (json.length() < 30) break
        }
        return releases.sortedByDescending { it.releaseDate }
    }

    /**
     * Get the download URL for the correct app variant
     */
    fun getDownloadUrlForCurrentVariant(releaseInfo: ReleaseInfo): String? {
        val (currentArch, currentVariant) = getCurrentAppVariant()
        
        return selectUpdateAsset(releaseInfo.assets, currentArch, currentVariant)?.downloadUrl
    }

    internal fun selectUpdateAsset(assets: List<ReleaseAsset>, architecture: String, variant: String): ReleaseAsset? =
        // Prefer the exact device ABI when available (HONOR arm64 among them).
        // Preserve the universal APK for old releases or unsupported devices.
        assets.firstOrNull { it.name == "Apple.Music-$architecture.apk" && it.variant == variant }
            ?: assets.firstOrNull { it.name == "Apple.Music.apk" && it.architecture == "universal" }
            ?: assets.firstOrNull { it.name == "Apple Music.apk" && it.architecture == "universal" }
            ?: assets.firstOrNull { it.name == "Metrolist.apk" && it.architecture == "universal" }
            ?: assets.firstOrNull { it.architecture == architecture && it.variant == variant }
            ?: assets.firstOrNull { it.architecture == "universal" && it.variant == variant }

    /**
     * Check if update is needed (respects the automatic check interval)
     */
    suspend fun checkForUpdate(forceRefresh: Boolean = false): Result<Pair<ReleaseInfo?, Boolean>> =
        withContext(Dispatchers.IO) {
            runCatching {
                // A manual check always bypasses the automatic cache.
                val shouldFetch = forceRefresh || 
                    (System.currentTimeMillis() - lastCheckTime) > CHECK_INTERVAL_MILLIS
                
                if (!shouldFetch && cachedReleaseInfo != null) {
                    val hasUpdate = isNewerRelease(BuildConfig.VERSION_CODE.toLong(), BuildConfig.BASE_VERSION_NAME, cachedReleaseInfo!!)
                    return@runCatching cachedReleaseInfo!! to hasUpdate
                }
                
                val result = getLatestRelease(forceRefresh = true)
                if (result.isSuccess) {
                    val releaseInfo = result.getOrThrow()
                    val hasUpdate = isNewerRelease(BuildConfig.VERSION_CODE.toLong(), BuildConfig.BASE_VERSION_NAME, releaseInfo)
                    releaseInfo to hasUpdate
                } else {
                    throw result.exceptionOrNull() ?: Exception("Unknown error")
                }
            }
        }

    /**
     * Get the latest release info (cached)
     */
    fun getCachedLatestRelease(): ReleaseInfo? = cachedReleaseInfo
}
