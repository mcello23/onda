package io.github.mcello23.onda.data

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.FileProvider
import io.github.mcello23.onda.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

data class ReleaseUpdateInfo(
    val tagName: String,
    val versionLabel: String,
    val remoteVersionCode: Int?,
    val releaseNotes: String,
    val apkUrl: String,
    val apkName: String,
    val apkSizeBytes: Long,
    val sha256Hex: String?,
    val htmlUrl: String,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val info: ReleaseUpdateInfo) : UpdateState
    data class Downloading(val info: ReleaseUpdateInfo, val progress: Float) : UpdateState
    data class ReadyToInstall(
        val info: ReleaseUpdateInfo,
        val apkFile: File,
        val awaitingPermission: Boolean = false,
    ) : UpdateState
    data class Installing(val info: ReleaseUpdateInfo) : UpdateState
    data class Error(
        val messagePt: String,
        val messageEn: String,
        val info: ReleaseUpdateInfo? = null,
    ) : UpdateState

    val activeInfo: ReleaseUpdateInfo?
        get() = when (this) {
            is Available -> info
            is Downloading -> info
            is ReadyToInstall -> info
            is Installing -> info
            is Error -> info
            else -> null
        }
}

object AppUpdater {
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/mcello23/onda/releases/latest"
    private const val REPO_DOWNLOAD_PREFIX = "/mcello23/onda/releases/download/"
    private const val AUTO_CHECK_COOLDOWN_MS = 30 * 60_000L
    private const val MAX_APK_BYTES = 120L * 1024 * 1024

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val checking = AtomicBoolean(false)

    @Volatile
    private var downloadJob: Job? = null

    @Volatile
    private var lastAutoCheckElapsedMs: Long = 0L

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    @Serializable
    internal data class GithubReleaseDto(
        @SerialName("tag_name") val tagName: String = "",
        val name: String = "",
        val body: String = "",
        @SerialName("html_url") val htmlUrl: String = "",
        val draft: Boolean = false,
        val prerelease: Boolean = false,
        val assets: List<GithubAssetDto> = emptyList(),
    )

    @Serializable
    internal data class GithubAssetDto(
        val name: String = "",
        @SerialName("browser_download_url") val browserDownloadUrl: String = "",
        val size: Long = 0L,
        @SerialName("content_type") val contentType: String = "",
        val digest: String? = null,
    )

    internal data class SemVer(val major: Int, val minor: Int, val patch: Int) : Comparable<SemVer> {
        override fun compareTo(other: SemVer): Int {
            if (major != other.major) return major.compareTo(other.major)
            if (minor != other.minor) return minor.compareTo(other.minor)
            return patch.compareTo(other.patch)
        }
    }

    fun init(context: Context) {
        if (!BuildConfig.SELF_UPDATE_ENABLED) return
        val app = context.applicationContext
        io.launch {
            pruneStaleApks(app)
        }
    }

    fun checkIfStale(context: Context) {
        if (!BuildConfig.SELF_UPDATE_ENABLED) return
        if (!AppSettingsStore.current.autoCheckUpdates) return
        val now = SystemClock.elapsedRealtime()
        if (lastAutoCheckElapsedMs != 0L && now - lastAutoCheckElapsedMs < AUTO_CHECK_COOLDOWN_MS) return
        val cur = _state.value
        if (cur is UpdateState.Downloading || cur is UpdateState.ReadyToInstall || cur is UpdateState.Installing) return
        checkForUpdates(context, manual = false)
    }

    fun checkForUpdates(context: Context, manual: Boolean = false) {
        if (!BuildConfig.SELF_UPDATE_ENABLED) return
        val cur = _state.value
        if (cur is UpdateState.Downloading || cur is UpdateState.Installing) return
        if (!checking.compareAndSet(false, true)) return

        val app = context.applicationContext
        if (!manual) lastAutoCheckElapsedMs = SystemClock.elapsedRealtime()
        if (manual || cur is UpdateState.Idle || cur is UpdateState.Error) {
            _state.value = UpdateState.Checking
        }

        io.launch {
            try {
                val raw = fetchReleaseJson()
                val update = parseLatestRelease(
                    rawJson = raw,
                    installedVersionName = BuildConfig.VERSION_NAME,
                    installedVersionCode = BuildConfig.VERSION_CODE,
                )
                if (update == null) {
                    _state.value = UpdateState.UpToDate
                    return@launch
                }

                val cachedApk = targetApkFile(app, update)
                if (cachedApk.exists() && isValidDownloadedApk(app, cachedApk, update)) {
                    _state.value = UpdateState.ReadyToInstall(update, cachedApk)
                    return@launch
                }

                _state.value = UpdateState.Available(update)
                if (!manual && AppSettingsStore.current.autoCheckUpdates && isUnmeteredWifi(app)) {
                    startDownload(app, update, installWhenDone = false)
                }
            } catch (_: Exception) {
                if (manual) {
                    _state.value = UpdateState.Error(
                        messagePt = "Não foi possível verificar atualizações no GitHub.",
                        messageEn = "Could not check GitHub for updates.",
                    )
                } else if (_state.value is UpdateState.Checking) {
                    _state.value = UpdateState.Idle
                }
            } finally {
                checking.set(false)
            }
        }
    }

    fun downloadAndInstall(context: Context) {
        if (!BuildConfig.SELF_UPDATE_ENABLED) return
        val app = context.applicationContext
        when (val cur = _state.value) {
            is UpdateState.ReadyToInstall -> installReadyUpdate(app, cur.info, cur.apkFile)
            is UpdateState.Available -> startDownload(app, cur.info, installWhenDone = true)
            is UpdateState.Error -> {
                val info = cur.info
                if (info != null) {
                    val cached = targetApkFile(app, info)
                    if (cached.exists() && isValidDownloadedApk(app, cached, info)) {
                        installReadyUpdate(app, info, cached)
                    } else {
                        startDownload(app, info, installWhenDone = true)
                    }
                } else {
                    checkForUpdates(app, manual = true)
                }
            }
            else -> Unit
        }
    }

    fun onHostResume(context: Context) {
        if (!BuildConfig.SELF_UPDATE_ENABLED) return
        val cur = _state.value
        if (cur is UpdateState.ReadyToInstall && cur.awaitingPermission) {
            if (canInstallPackages(context)) {
                installReadyUpdate(context.applicationContext, cur.info, cur.apkFile)
            }
        }
    }

    internal fun onInstallStatusFromSystem(
        context: Context,
        status: Int,
        statusMessage: String?,
        confirmIntent: Intent?,
    ) {
        val cur = _state.value
        val info = cur.activeInfo
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    val launched = runCatching { context.startActivity(confirmIntent) }.isSuccess
                    if (!launched && info != null) {
                        val apk = targetApkFile(context, info)
                        if (apk.exists()) launchFileProviderInstall(context, info, apk)
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                if (info != null) {
                    runCatching { targetApkFile(context, info).delete() }
                }
                _state.value = UpdateState.UpToDate
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                if (info != null) {
                    val apk = targetApkFile(context, info)
                    if (apk.exists()) {
                        _state.value = UpdateState.ReadyToInstall(info, apk, awaitingPermission = false)
                        return
                    }
                }
                _state.value = UpdateState.Idle
            }
            else -> {
                if (info != null) {
                    val apk = targetApkFile(context, info)
                    if (apk.exists() && launchFileProviderInstall(context, info, apk)) {
                        _state.value = UpdateState.ReadyToInstall(info, apk, awaitingPermission = false)
                        return
                    }
                }
                val detail = statusMessage?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                _state.value = UpdateState.Error(
                    messagePt = "Falha ao instalar atualização$detail.",
                    messageEn = "Failed to install update$detail.",
                    info = info,
                )
            }
        }
    }

    private fun startDownload(app: Context, info: ReleaseUpdateInfo, installWhenDone: Boolean) {
        if (downloadJob?.isActive == true) return
        downloadJob = io.launch {
            _state.value = UpdateState.Downloading(info, 0f)
            val updatesDir = updatesDir(app).apply { mkdirs() }
            val finalFile = targetApkFile(app, info)
            val partFile = File(updatesDir, "${finalFile.name}.part")
            try {
                downloadApkToFile(info, partFile) { progress ->
                    _state.value = UpdateState.Downloading(info, progress)
                }
                if (!isValidDownloadedApk(app, partFile, info)) {
                    partFile.delete()
                    throw IOException("Invalid APK archive or checksum mismatch")
                }
                if (finalFile.exists()) finalFile.delete()
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
                _state.value = UpdateState.ReadyToInstall(info, finalFile)
                if (installWhenDone) {
                    withContext(Dispatchers.Main) {
                        installReadyUpdate(app, info, finalFile)
                    }
                }
            } catch (_: Exception) {
                partFile.delete()
                _state.value = UpdateState.Error(
                    messagePt = "Falha ao baixar o APK da atualização.",
                    messageEn = "Failed to download the update APK.",
                    info = info,
                )
            }
        }
    }

    private fun installReadyUpdate(app: Context, info: ReleaseUpdateInfo, apkFile: File) {
        if (!apkFile.exists()) {
            startDownload(app, info, installWhenDone = true)
            return
        }
        if (!canInstallPackages(app)) {
            _state.value = UpdateState.ReadyToInstall(info, apkFile, awaitingPermission = true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${app.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { app.startActivity(permIntent) }
            }
            return
        }

        _state.value = UpdateState.Installing(info)
        io.launch {
            val committed = runCatching {
                commitPackageInstallerSession(app, apkFile)
            }.isSuccess
            if (!committed) {
                val fallbackLaunched = withContext(Dispatchers.Main) {
                    launchFileProviderInstall(app, info, apkFile)
                }
                _state.value = if (fallbackLaunched) {
                    UpdateState.ReadyToInstall(info, apkFile, awaitingPermission = false)
                } else {
                    UpdateState.Error(
                        messagePt = "Não foi possível abrir o instalador do Android.",
                        messageEn = "Could not launch the Android package installer.",
                        info = info,
                    )
                }
            }
        }
    }

    private fun commitPackageInstallerSession(app: Context, apkFile: File) {
        val installer = app.packageManager.packageInstaller
        runCatching {
            installer.mySessions.forEach { stale ->
                installer.abandonSession(stale.sessionId)
            }
        }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(apkFile.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                setRequestUpdateOwnership(true)
            }
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            apkFile.inputStream().buffered(32 * 1024).use { input ->
                session.openWrite("onda-update.apk", 0L, apkFile.length()).use { out ->
                    input.copyTo(out, 32 * 1024)
                    session.fsync(out)
                }
            }
            val callbackIntent = Intent(app, UpdateInstallReceiver::class.java).apply {
                action = UpdateInstallReceiver.ACTION_INSTALL_STATUS
                setPackage(app.packageName)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            val pending = PendingIntent.getBroadcast(app, sessionId, callbackIntent, flags)
            session.commit(pending.intentSender)
        }
    }

    private fun launchFileProviderInstall(context: Context, info: ReleaseUpdateInfo, apkFile: File): Boolean =
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apkFile)
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(viewIntent)
            _state.value = UpdateState.ReadyToInstall(info, apkFile, awaitingPermission = false)
            true
        }.getOrDefault(false)

    private fun canInstallPackages(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }

    private fun isUnmeteredWifi(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        return cm.activeNetwork != null && !cm.isActiveNetworkMetered
    }

    private fun updatesDir(context: Context): File = File(context.cacheDir, "updates")

    private fun targetApkFile(context: Context, info: ReleaseUpdateInfo): File {
        val safeTag = info.tagName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(updatesDir(context), "onda-$safeTag.apk")
    }

    private fun pruneStaleApks(app: Context) {
        val dir = updatesDir(app)
        val files = dir.listFiles() ?: return
        for (f in files) {
            if (f.name.endsWith(".part")) {
                f.delete()
                continue
            }
            val pkgInfo = readArchivePackageInfo(app, f)
            val archiveCode = pkgInfo?.let(::packageVersionCode) ?: -1L
            if (pkgInfo == null || archiveCode <= BuildConfig.VERSION_CODE.toLong()) {
                f.delete()
            }
        }
    }

    private fun isValidDownloadedApk(app: Context, file: File, info: ReleaseUpdateInfo): Boolean {
        if (!file.exists() || file.length() <= 0L) return false
        if (info.apkSizeBytes > 0L && file.length() != info.apkSizeBytes) return false
        if (info.sha256Hex != null) {
            val actualHash = sha256File(file)
            if (!actualHash.equals(info.sha256Hex, ignoreCase = true)) return false
        }
        val archive = readArchivePackageInfo(app, file) ?: return false
        if (archive.packageName != app.packageName) return false
        return packageVersionCode(archive) >= BuildConfig.VERSION_CODE.toLong()
    }

    private fun readArchivePackageInfo(app: Context, file: File): PackageInfo? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            app.packageManager.getPackageArchiveInfo(
                file.absolutePath,
                PackageManager.PackageInfoFlags.of(0L),
            )
        } else {
            @Suppress("DEPRECATION")
            app.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
        }
    }.getOrNull()

    private fun packageVersionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(32 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun fetchReleaseJson(): String {
        val conn = URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", RadioBrowserApi.USER_AGENT)
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("GitHub API HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadApkToFile(
        info: ReleaseUpdateInfo,
        destFile: File,
        onProgress: (Float) -> Unit,
    ) {
        var currentUrl = URL(info.apkUrl)
        if (!isTrustedGithubAssetUrl(info.apkUrl)) {
            throw IOException("Untrusted APK download URL")
        }
        repeat(6) {
            if (!isTrustedGithubRedirectUrl(currentUrl)) {
                throw IOException("Untrusted redirect host: ${currentUrl.host}")
            }
            val conn = currentUrl.openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("User-Agent", RadioBrowserApi.USER_AGENT)
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: throw IOException("Redirect missing Location")
                    currentUrl = URL(currentUrl, loc)
                    return@repeat
                }
                if (code !in 200..299) throw IOException("Download HTTP $code")

                val expectedBytes = conn.contentLengthLong.takeIf { it > 0L } ?: info.apkSizeBytes
                if (expectedBytes > MAX_APK_BYTES) throw IOException("APK exceeds size limit")

                val digest = if (info.sha256Hex != null) MessageDigest.getInstance("SHA-256") else null
                var totalRead = 0L
                var lastReportedStep = -1
                val buf = ByteArray(32 * 1024)

                conn.inputStream.use { input ->
                    FileOutputStream(destFile).use { out ->
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            totalRead += n
                            if (totalRead > MAX_APK_BYTES) throw IOException("APK stream exceeds size limit")
                            out.write(buf, 0, n)
                            digest?.update(buf, 0, n)
                            if (expectedBytes > 0L) {
                                val pct = (totalRead.toFloat() / expectedBytes.toFloat()).coerceIn(0f, 1f)
                                val step = (pct * 50f).toInt()
                                if (step > lastReportedStep) {
                                    lastReportedStep = step
                                    onProgress(pct)
                                }
                            }
                        }
                        out.fd.sync()
                    }
                }
                if (info.apkSizeBytes > 0L && totalRead != info.apkSizeBytes) {
                    throw IOException("Truncated APK download ($totalRead != ${info.apkSizeBytes})")
                }
                if (digest != null && info.sha256Hex != null) {
                    val actualHex = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!actualHex.equals(info.sha256Hex, ignoreCase = true)) {
                        throw IOException("SHA-256 mismatch")
                    }
                }
                onProgress(1f)
                return
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("Too many redirects downloading APK")
    }

    internal fun parseLatestRelease(
        rawJson: String,
        installedVersionName: String,
        installedVersionCode: Int,
    ): ReleaseUpdateInfo? {
        val dto = runCatching { json.decodeFromString<GithubReleaseDto>(rawJson) }.getOrNull() ?: return null
        if (dto.draft || dto.tagName.isBlank()) return null

        val apkAsset = dto.assets.firstOrNull { asset ->
            asset.name.endsWith(".apk", ignoreCase = true) &&
                !asset.name.contains("unsigned", ignoreCase = true) &&
                isTrustedGithubAssetUrl(asset.browserDownloadUrl)
        } ?: return null

        val remoteCode = extractBuildCode(dto.tagName, apkAsset.name, dto.body)
        if (!isRemoteNewer(installedVersionName, installedVersionCode, dto.tagName, remoteCode)) {
            return null
        }

        val sha256 = apkAsset.digest
            ?.trim()
            ?.takeIf { it.startsWith("sha256:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.takeIf { it.length == 64 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F' } }

        val cleanLabel = dto.tagName.trim().let { if (it.startsWith("v", ignoreCase = true)) it else "v$it" }
        val cleanNotes = dto.body
            .lineSequence()
            .filterNot { it.trim().startsWith("[build:") }
            .joinToString("\n")
            .trim()

        return ReleaseUpdateInfo(
            tagName = dto.tagName.trim(),
            versionLabel = cleanLabel,
            remoteVersionCode = remoteCode,
            releaseNotes = cleanNotes,
            apkUrl = apkAsset.browserDownloadUrl.trim(),
            apkName = apkAsset.name.trim(),
            apkSizeBytes = apkAsset.size.coerceAtLeast(0L),
            sha256Hex = sha256,
            htmlUrl = dto.htmlUrl.trim(),
        )
    }

    internal fun extractBuildCode(tagName: String, assetName: String, body: String): Int? {
        val tagOrAssetMatch = Regex("-b(\\d+)\\b", RegexOption.IGNORE_CASE)
            .find("$tagName $assetName")
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
        if (tagOrAssetMatch != null) return tagOrAssetMatch

        return Regex("\\[build:(\\d+)]", RegexOption.IGNORE_CASE)
            .find(body)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
    }

    internal fun parseSemVer(raw: String): SemVer? {
        val match = Regex("v?(\\d+)\\.(\\d+)\\.(\\d+)", RegexOption.IGNORE_CASE).find(raw.trim()) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        val minor = match.groupValues[2].toIntOrNull() ?: return null
        val patch = match.groupValues[3].toIntOrNull() ?: return null
        return SemVer(major, minor, patch)
    }

    internal fun isRemoteNewer(
        installedVersionName: String,
        installedVersionCode: Int,
        remoteTag: String,
        remoteVersionCode: Int?,
    ): Boolean {
        val installedSem = parseSemVer(installedVersionName)
        val remoteSem = parseSemVer(remoteTag)
        if (installedSem != null && remoteSem != null) {
            val cmp = remoteSem.compareTo(installedSem)
            if (cmp > 0) return true
            if (cmp < 0) {
                return remoteVersionCode != null && installedVersionCode >= 100 && remoteVersionCode > installedVersionCode
            }
            // Equal semantic version (e.g. two successive main-branch builds v1.2.3-b110 -> v1.2.3-b111)
            return remoteVersionCode != null && remoteVersionCode > installedVersionCode
        }
        if (remoteVersionCode != null) {
            return remoteVersionCode > installedVersionCode
        }
        return false
    }

    internal fun isTrustedGithubAssetUrl(raw: String): Boolean {
        val url = runCatching { URL(raw.trim()) }.getOrNull() ?: return false
        if (!url.protocol.equals("https", ignoreCase = true)) return false
        val host = url.host?.lowercase(Locale.ROOT).orEmpty()
        return when {
            host == "github.com" -> url.path.startsWith(REPO_DOWNLOAD_PREFIX)
            host == "objects.githubusercontent.com" || host == "release-assets.githubusercontent.com" -> true
            else -> false
        }
    }

    internal fun isTrustedGithubRedirectUrl(url: URL): Boolean {
        if (!url.protocol.equals("https", ignoreCase = true)) return false
        val host = url.host?.lowercase(Locale.ROOT).orEmpty()
        return host == "github.com" ||
            host == "objects.githubusercontent.com" ||
            host == "release-assets.githubusercontent.com" ||
            host.endsWith(".githubusercontent.com")
    }
}
