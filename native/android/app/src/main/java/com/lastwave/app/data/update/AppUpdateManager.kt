package com.lastwave.app.data.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.lastwave.app.BuildConfig
import com.lastwave.app.R
import com.lastwave.app.util.AppLocaleManager
import com.lastwave.app.util.EarHavenLinks
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

data class UpdateInfo(
    val isChecking: Boolean = false,
    val isUpdateAvailable: Boolean = false,
    val latestVersion: String = "",
    val currentVersion: String = "",
    val releaseNotes: String = "",
    val isDismissed: Boolean = false,
    val message: String? = null,
    /** Release title and publish date, shown in the update dialog. */
    val releaseTitle: String = "",
    val publishedAt: String = "",
    val downloadAsset: ReleaseAsset? = null,
    /** The in-app update dialog is open (on launch, or from Settings / the banner). */
    val showDialog: Boolean = false,
)

internal data class UpdateDownload(
    val asset: ReleaseAsset? = null,
    val progress: Int? = null,
    val readyToInstall: Boolean = false,
    val isInstalling: Boolean = false,
    val error: String? = null,
) {
    val isBusy: Boolean get() = progress != null || isInstalling
}

internal data class AppRelease(
    val tag: String,
    val title: String,
    val notes: String,
    val publishedAt: String,
    val isPrerelease: Boolean,
    val assets: List<ReleaseAsset>,
)

data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long = 0L,
    val digest: String? = null,
)

enum class ApkVariant {
    UNCOMPRESSED,
    ANDROID7,
    UNIVERSAL,
    /** vivo Origin Island build (separate package); never mixed with the others. */
    VIVO_ORIGIN,
}

@Singleton
class AppUpdateManager @Inject constructor(
    @ApplicationContext private val context: Context,
    okHttpClient: OkHttpClient,
) {
    private val strings get() = AppLocaleManager.wrap(context)
    private val client = okHttpClient.newBuilder().followSslRedirects(false).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = context.getSharedPreferences("lastwave_updates", Context.MODE_PRIVATE)
    private val cacheCleanup = scope.launch { File(context.cacheDir, "updates").deleteRecursively() }

    private val _updateInfo = MutableStateFlow(
        UpdateInfo(
            currentVersion = getCurrentVersion(),
        )
    )
    val updateInfo: StateFlow<UpdateInfo> = _updateInfo.asStateFlow()

    private val _releaseHistoryVisible = MutableStateFlow(false)
    internal val releaseHistoryVisible = _releaseHistoryVisible.asStateFlow()
    private val _updateDownload = MutableStateFlow(UpdateDownload())
    internal val updateDownload = _updateDownload.asStateFlow()

    @Volatile private var autoDialogShown = false
    @Volatile private var activeDownload: okhttp3.Call? = null
    @Volatile private var downloadedApk: File? = null
    private var cancelBeforeCommit = false

    init {
        checkForUpdate(isSilent = true)
    }

    fun isUncompressedBuild(): Boolean {
        val pref = prefs.getString("preferred_variant", null)
        if (pref != null) {
            return pref.equals("uncompressed", ignoreCase = true) || pref.equals("raw", ignoreCase = true)
        }
        val buildType = runCatching { BuildConfig.BUILD_TYPE }.getOrDefault("")
        return buildType.equals("rawRelease", ignoreCase = true) ||
               buildType.contains("raw", ignoreCase = true) ||
               buildType.contains("uncompressed", ignoreCase = true)
    }

    fun getPreferredVariant(): String? = prefs.getString("preferred_variant", null)

    fun setPreferredVariant(variant: String?) {
        if (variant == null) {
            prefs.edit().remove("preferred_variant").apply()
        } else {
            prefs.edit().putString("preferred_variant", variant).apply()
        }
        checkForUpdate(isSilent = true)
    }

    fun getCurrentVersion(): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: BuildConfig.VERSION_NAME
    } catch (_: Exception) {
        BuildConfig.VERSION_NAME
    }

    fun checkForUpdate(isSilent: Boolean = false) {
        scope.launch {
            _updateInfo.update {
                it.copy(
                    isChecking = true,
                    message = if (!isSilent) strings.getString(R.string.earhaven_update_checking) else it.message,
                )
            }
            try {
                val release = client.newCall(releaseRequest(EarHavenLinks.LATEST_RELEASE_API)).execute().use { response ->
                    if (response.code == 404) null else {
                        check(response.isSuccessful) { "HTTP ${response.code}" }
                        parseRelease(JSONObject(checkNotNull(response.body).string()))
                    }
                }
                if (release == null) {
                    synchronized(this@AppUpdateManager) {
                        cancelReplacedDialogDownload(nextAsset = null)
                        _updateInfo.update {
                            UpdateInfo(
                                currentVersion = it.currentVersion,
                                message = if (isSilent) null else strings.getString(R.string.update_no_release),
                            )
                        }
                    }
                    return@launch
                }
                val currentVersion = getCurrentVersion()
                val versionIsNewer = isNewerVersion(release.tag, currentVersion)
                val bestAsset = installableAsset(release, currentVersion)
                val hasNewer = bestAsset != null
                val cleanTag = release.tag.removePrefix("v").removePrefix("V")
                synchronized(this@AppUpdateManager) {
                    cancelReplacedDialogDownload(bestAsset)
                    val isDismissed = prefs.getString("dismissed_version", null) == cleanTag
                    val autoOpen = isSilent && hasNewer && !isDismissed && !autoDialogShown && !_releaseHistoryVisible.value
                    if (autoOpen) autoDialogShown = true
                    _updateInfo.update {
                        it.copy(
                            isChecking = false,
                            isUpdateAvailable = hasNewer,
                            latestVersion = cleanTag,
                            currentVersion = currentVersion,
                            releaseNotes = release.notes,
                            releaseTitle = release.title,
                            publishedAt = release.publishedAt,
                            showDialog = it.showDialog || autoOpen,
                            downloadAsset = bestAsset,
                            isDismissed = isDismissed,
                            message = when {
                                isSilent -> null
                                hasNewer -> strings.getString(R.string.earhaven_update_latest, cleanTag)
                                versionIsNewer -> strings.getString(R.string.earhaven_update_no_compatible_apk, cleanTag)
                                else -> strings.getString(R.string.earhaven_update_latest_installed, currentVersion)
                            },
                        )
                    }
                }
            } catch (_: Exception) {
                _updateInfo.update {
                    it.copy(
                        isChecking = false,
                        message = if (!isSilent) strings.getString(R.string.earhaven_update_check_failed) else null,
                    )
                }
            }
        }
    }

    internal suspend fun loadReleaseHistory(): List<AppRelease> = withContext(Dispatchers.IO) {
        val releases = mutableListOf<AppRelease>()
        var page = 1
        do {
            ensureActive()
            val url = "${EarHavenLinks.RELEASES_API}?per_page=100&page=$page"
            val hasMore = client.newCall(releaseRequest(url)).execute().use { response ->
                check(response.isSuccessful) { "HTTP ${response.code}" }
                val entries = JSONArray(checkNotNull(response.body).string())
                for (index in 0 until entries.length()) {
                    val entry = entries.getJSONObject(index)
                    if (!entry.optBoolean("draft")) releases.add(parseRelease(entry))
                }
                response.header("Link").orEmpty().contains("rel=\"next\"")
            }
            page++
        } while (hasMore)
        releases.distinctBy(AppRelease::tag)
    }

    internal fun installableAsset(release: AppRelease, currentVersion: String): ReleaseAsset? {
        if (release.isPrerelease || !isNewerVersion(release.tag, currentVersion)) return null
        return selectBestAsset(
            assets = release.assets.filter { it.digest?.matches(APK_DIGEST) == true },
            isUncompressed = isUncompressedBuild(),
            sdkInt = Build.VERSION.SDK_INT,
            isVivoOrigin = BuildConfig.VIVO_ORIGIN,
        )
    }

    @Synchronized
    fun dismissUpdate(version: String) {
        val clean = version.removePrefix("v").removePrefix("V")
        prefs.edit().putString("dismissed_version", clean).apply()
        _updateInfo.update { if (it.latestVersion == clean) it.copy(isDismissed = true) else it }
    }

    /** Settings' "Update Ready" and the banner open the in-app dialog, not the browser. */
    fun openUpdate(context: Context) = showDialog()

    private fun cancelReplacedDialogDownload(nextAsset: ReleaseAsset?) {
        val info = _updateInfo.value
        val dialogAsset = info.downloadAsset ?: return
        val download = _updateDownload.value
        if (info.showDialog && download.isBusy && download.asset == dialogAsset && dialogAsset != nextAsset) {
            cancelDownload()
        }
    }

    @Synchronized
    fun showDialog() = _updateInfo.update { it.copy(showDialog = true) }

    @Synchronized
    internal fun closeUpdateDialog(version: String, asset: ReleaseAsset, skipVersion: Boolean) {
        val info = _updateInfo.value
        if (!info.showDialog || info.latestVersion != version || info.downloadAsset != asset) return
        if (_updateDownload.value.asset == asset) cancelDownload()
        if (skipVersion) dismissUpdate(version)
        _updateInfo.update { it.copy(showDialog = false) }
    }

    @Synchronized
    fun showReleaseHistory() {
        val info = _updateInfo.value
        val download = _updateDownload.value
        if (info.showDialog && download.isBusy && download.asset == info.downloadAsset) {
            cancelDownload()
        }
        _releaseHistoryVisible.value = true
        _updateInfo.update { it.copy(showDialog = false) }
    }

    @Synchronized
    internal fun hideReleaseHistory() {
        cancelDownload()
        _releaseHistoryVisible.value = false
    }

    @Synchronized
    internal fun startUpdate(context: Context, asset: ReleaseAsset) {
        val info = _updateInfo.value
        if (info.showDialog && info.downloadAsset == asset) startAssetUpdate(context, asset)
    }

    @Synchronized
    internal fun startReleaseUpdate(context: Context, release: AppRelease) {
        if (!_releaseHistoryVisible.value) return
        installableAsset(release, getCurrentVersion())?.let { startAssetUpdate(context, it) }
    }

    private fun startAssetUpdate(context: Context, asset: ReleaseAsset) {
        val digest = asset.digest ?: return
        val downloadInfo = _updateDownload.value
        if (downloadInfo.isBusy) return
        val cached = downloadedApk?.takeIf { downloadInfo.asset == asset && downloadInfo.readyToInstall && it.isFile }
        // Before Android 8 unknown sources is a global setting the installer prompt checks itself.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            if (cached == null) downloadedApk = null
            _updateDownload.value = UpdateDownload(
                asset = asset,
                readyToInstall = cached != null,
                error = strings.getString(R.string.earhaven_update_install_permission),
            )
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            return
        }
        cancelBeforeCommit = false
        if (cached != null) {
            install(cached)
            return
        }
        downloadedApk = null
        val request = Request.Builder().url(asset.downloadUrl).header("User-Agent", "EarHaven-Android").build()
        val call = client.newCall(request).also { activeDownload = it }
        _updateDownload.value = UpdateDownload(asset = asset, progress = 0)
        scope.launch {
            cacheCleanup.join()
            val file = runCatching { download(call, asset.name, asset.sizeBytes, digest) }.getOrNull()
            synchronized(this@AppUpdateManager) {
                val canceled = cancelBeforeCommit || call.isCanceled()
                if (file == null || canceled) {
                    activeDownload = null
                    file?.delete()
                    _updateDownload.value = UpdateDownload(
                        asset = asset,
                        error = if (canceled) null else strings.getString(R.string.earhaven_update_download_failed),
                    )
                } else {
                    downloadedApk = file
                    install(file)
                }
            }
        }
    }

    @Synchronized
    fun cancelDownload() {
        cancelBeforeCommit = true
        activeDownload?.cancel()
    }

    private fun download(call: okhttp3.Call, fileName: String, expectedSize: Long, digest: String): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach(File::delete)
        val partial = File(dir, "partial-$fileName")
        val output = File(dir, fileName)
        try {
            call.execute().use { response ->
                check(response.isSuccessful) { "HTTP ${response.code}" }
                val body = checkNotNull(response.body)
                val total = expectedSize.takeIf { it > 0 } ?: body.contentLength()
                check(dir.usableSpace > total + MIN_FREE_SPACE_BYTES) { "not enough storage" }
                var downloaded = 0L
                body.byteStream().use { input ->
                    partial.outputStream().buffered().use { target ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            downloaded += count
                            check(expectedSize <= 0 || downloaded <= expectedSize) { "file is larger than the release says" }
                            target.write(buffer, 0, count)
                            if (total > 0) {
                                val progress = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                                _updateDownload.update { it.copy(progress = progress) }
                            }
                        }
                    }
                }
                check(expectedSize <= 0 || downloaded == expectedSize) { "incomplete download" }
            }
            check(digestMatches(partial, digest)) { "checksum mismatch" }
            // A wrong-package APK would install as a second app instead of updating this one.
            // The system installer itself rejects an APK signed with a different key.
            val archive = context.packageManager.getPackageArchiveInfo(partial.absolutePath, 0)
            check(archive?.packageName == context.packageName) { "APK is not for this app" }
            check(partial.renameTo(output)) { "could not save the update" }
            return output
        } finally {
            partial.delete()
        }
    }

    private fun install(file: File) {
        _updateDownload.update { it.copy(progress = null, readyToInstall = true, isInstalling = true, error = null) }
        scope.launch {
            var sessionId = -1
            var installer: PackageInstaller? = null
            runCatching {
                val packageInstaller = checkNotNull(context.packageManager.packageInstaller)
                installer = packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setAppPackageName(context.packageName)
                    setSize(file.length())
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                    }
                }
                sessionId = packageInstaller.createSession(params)
                packageInstaller.openSession(sessionId).use { session ->
                    file.inputStream().use { input ->
                        session.openWrite("base.apk", 0, file.length()).use { out ->
                            input.copyTo(out)
                            session.fsync(out)
                        }
                    }
                    // FLAG_MUTABLE: the installer fills in the status extras.
                    val callback = PendingIntent.getBroadcast(
                        context,
                        sessionId,
                        Intent(context, UpdateInstallReceiver::class.java),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                    )
                    synchronized(this@AppUpdateManager) {
                        activeDownload = null
                        if (cancelBeforeCommit) {
                            packageInstaller.abandonSession(sessionId)
                            _updateDownload.update { it.copy(isInstalling = false) }
                        } else {
                            session.commit(callback.intentSender)
                        }
                    }
                }
            }.onFailure {
                if (sessionId >= 0) runCatching { installer?.abandonSession(sessionId) }
                synchronized(this@AppUpdateManager) {
                    activeDownload = null
                    _updateDownload.update {
                        it.copy(
                            isInstalling = false,
                            error = if (cancelBeforeCommit) null else strings.getString(R.string.earhaven_update_install_failed),
                        )
                    }
                }
            }
        }
    }

    /** Called by [UpdateInstallReceiver]; on success Android replaces and restarts the app. */
    internal fun onInstallResult(status: Int) {
        _updateDownload.update {
            when (status) {
                PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> it.copy(isInstalling = false)
                else -> it.copy(isInstalling = false, error = strings.getString(R.string.earhaven_update_install_failed))
            }
        }
    }

    private fun releaseRequest(url: String): Request = Request.Builder()
        .url(url)
        .header("Accept", "application/vnd.github+json")
        .header("User-Agent", "EarHaven-Android")
        .build()

    private fun parseRelease(json: JSONObject): AppRelease {
        val tag = json.getString("tag_name")
        check(tag.isNotBlank())
        val assets = json.optJSONArray("assets")
        val apkAssets = buildList {
            if (assets != null) {
                for (index in 0 until assets.length()) {
                    val asset = assets.optJSONObject(index) ?: continue
                    val name = asset.optString("name")
                    val url = asset.optString("browser_download_url").toHttpUrlOrNull() ?: continue
                    if (!APK_NAME.matches(name) || !url.isHttps || url.host != "github.com" ||
                        !url.encodedPath.startsWith(APK_RELEASE_PATH) || url.pathSegments.last() != name
                    ) continue
                    add(
                        ReleaseAsset(
                            name = name,
                            downloadUrl = url.toString(),
                            sizeBytes = asset.optLong("size"),
                            digest = asset.optString("digest").takeIf { it.matches(APK_DIGEST) },
                        ),
                    )
                }
            }
        }
        return AppRelease(
            tag = tag,
            title = json.optString("name", "").takeUnless { json.isNull("name") }.orEmpty(),
            notes = json.optString("body", "").takeUnless { json.isNull("body") }.orEmpty(),
            publishedAt = json.optString("published_at", "").takeUnless { json.isNull("published_at") }.orEmpty(),
            isPrerelease = json.optBoolean("prerelease"),
            assets = apkAssets,
        )
    }

    fun isNewerVersion(remote: String, local: String): Boolean {
        if (remote.isBlank() || local.isBlank()) return false
        val cleanRemote = remote.removePrefix("v").removePrefix("V").substringBefore('+')
        val cleanLocal = local.removePrefix("v").removePrefix("V").substringBefore('+')
        val rParts = cleanRemote.substringBefore('-').split('.').map { it.toIntOrNull() ?: return false }
        val cParts = cleanLocal.substringBefore('-').split('.').map { it.toIntOrNull() ?: return false }

        val maxLen = maxOf(rParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val c = cParts.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        return '-' !in cleanRemote && '-' in cleanLocal
    }

    companion object {
        private const val MIN_FREE_SPACE_BYTES = 16L * 1024 * 1024
        private const val APK_RELEASE_PATH = "/wenqa1/earhaven/releases/download/"
        private val APK_NAME = Regex("""earhaven-android-[A-Za-z0-9._-]+\.apk""", RegexOption.IGNORE_CASE)
        private val APK_DIGEST = Regex("sha256:[0-9a-fA-F]{64}")

        /** [digest] is GitHub's asset digest, "sha256:<64 hex>". Anything else never matches. */
        fun digestMatches(file: File, digest: String): Boolean {
            val expected = digest.takeIf { it.matches(APK_DIGEST) }
                ?.removePrefix("sha256:") ?: return false
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    md.update(buffer, 0, count)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }.equals(expected, ignoreCase = true)
        }

        fun classifyAsset(name: String): ApkVariant {
            val lower = name.lowercase()
            return when {
                lower.contains("vivo") -> ApkVariant.VIVO_ORIGIN
                lower.contains("uncompressed") || lower.contains("-raw") || lower.contains("_raw") -> ApkVariant.UNCOMPRESSED
                lower.contains("android7") || lower.contains("legacy") -> ApkVariant.ANDROID7
                else -> ApkVariant.UNIVERSAL
            }
        }

        fun selectBestAsset(
            assets: List<ReleaseAsset>,
            isUncompressed: Boolean,
            sdkInt: Int,
            isVivoOrigin: Boolean = false,
        ): ReleaseAsset? {
            // The vivo build is a different package: installing the other APK
            // would add a second app instead of updating, so each build only
            // ever picks from its own pool.
            val apkAssets = assets.filter {
                it.name.endsWith(".apk", ignoreCase = true) && it.downloadUrl.isNotBlank() &&
                    (classifyAsset(it.name) == ApkVariant.VIVO_ORIGIN) == isVivoOrigin
            }
            if (apkAssets.isEmpty()) return null
            if (isVivoOrigin) return apkAssets.firstOrNull()?.takeIf { sdkInt >= 29 }

            val target = when {
                sdkInt < 29 -> ApkVariant.ANDROID7
                isUncompressed -> ApkVariant.UNCOMPRESSED
                else -> ApkVariant.UNIVERSAL
            }

            // Direct match for target variant, preferring "universal" naming if present
            val matches = apkAssets.filter { classifyAsset(it.name) == target }
            if (matches.isNotEmpty()) {
                return matches.maxByOrNull { asset ->
                    val lower = asset.name.lowercase()
                    when (target) {
                        ApkVariant.UNIVERSAL -> if (lower.contains("universal")) 2 else 1
                        ApkVariant.UNCOMPRESSED -> if (lower.contains("universal")) 2 else 1
                        ApkVariant.ANDROID7 -> if (lower.contains("android7")) 2 else 1
                        ApkVariant.VIVO_ORIGIN -> 1
                    }
                }
            }

            // Fallback hierarchy if target variant was not present in this release:
            return when (target) {
                ApkVariant.UNCOMPRESSED -> {
                    apkAssets.firstOrNull { classifyAsset(it.name) == ApkVariant.UNIVERSAL }
                        ?: apkAssets.firstOrNull { classifyAsset(it.name) == ApkVariant.ANDROID7 }
                        ?: apkAssets.firstOrNull()
                }
                ApkVariant.UNIVERSAL -> {
                    apkAssets.firstOrNull { classifyAsset(it.name) == ApkVariant.UNCOMPRESSED }
                        ?: apkAssets.firstOrNull { classifyAsset(it.name) == ApkVariant.ANDROID7 }
                        ?: apkAssets.firstOrNull()
                }
                ApkVariant.ANDROID7 -> null
                ApkVariant.VIVO_ORIGIN -> apkAssets.firstOrNull()
            }
        }
    }
}
