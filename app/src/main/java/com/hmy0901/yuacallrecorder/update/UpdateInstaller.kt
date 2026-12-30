package com.hmy0901.yuacallrecorder.update

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.hmy0901.yuacallrecorder.audio.RecordingSessionController
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.Locale

/**
 * Native Android package installer coordinator backed by `FileProvider` and
 * `REQUEST_INSTALL_PACKAGES`.
 *
 * Security invariants:
 * - Never performs silent installation, never auto-grants permissions, and never uninstalls the app.
 * - Refuses to launch while recording is active or when the APK has not been verified.
 * - Strictly restricts APK files to regular, non-symlink files inside `cacheDir/updates/`
 *   matching `res/xml/file_paths.xml`.
 * - Install cancellation or failure never touches rules, recordings, diagnostics, or preferences.
 */
object UpdateInstaller {
    const val UPDATES_DIR_NAME = "updates"
    const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    const val DEFAULT_CLEANUP_MAX_AGE_MS = 24L * 60 * 60 * 1000L

    enum class BlockReason {
        RECORDING_IN_PROGRESS,
        VERIFICATION_REQUIRED,
        INVALID_APK_PATH
    }

    sealed interface InstallLaunchResult {
        data object Launched : InstallLaunchResult
        data class PermissionRequired(val settingsIntent: Intent) : InstallLaunchResult
        data class Blocked(val reason: BlockReason, val userMessage: String) : InstallLaunchResult
        data class Failed(val errorCode: String, val userMessage: String) : InstallLaunchResult
    }

    /**
     * Checks whether the system currently allows this app to launch package installation
     * (API 26+ `PackageManager.canRequestPackageInstalls()`).
     */
    fun canRequestPackageInstalls(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        return runCatching {
            context.packageManager.canRequestPackageInstalls()
        }.getOrDefault(false)
    }

    /**
     * Builds the system settings intent directing the user to grant "Install unknown apps"
     * specifically for this application package (`package:<pkg>`).
     */
    fun createUnknownAppSourcesIntent(context: Context): Intent {
        val packageUri = Uri.fromParts("package", context.packageName, null)
        return Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, packageUri).apply {
            if (!context.isActivityContext()) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    /**
     * Returns the dedicated update staging directory `cacheDir/updates`, strictly aligned with
     * `<cache-path name="updates" path="updates/" />` in `res/xml/file_paths.xml`.
     */
    fun getUpdatesDir(context: Context): File = File(context.cacheDir, UPDATES_DIR_NAME)

    /**
     * Launches Android's system package installer for a verified APK inside `cacheDir/updates/`.
     *
     * Performs defense-in-depth checks for:
     * 1. Active recording state & verification gate ([UpdateThrottlePolicy.canInstallNow]).
     * 2. Regular file, non-symlink, safe filename, and `canonicalPath` containment inside
     *    `cacheDir/updates/`.
     * 3. Unknown-sources install permission ([canRequestPackageInstalls]).
     * 4. `FileProvider` URI + `FLAG_GRANT_READ_URI_PERMISSION` + `ClipData`.
     */
    fun launchSystemInstaller(
        context: Context,
        verifiedApkFile: File,
        isRecording: Boolean = RecordingSessionController.isRecording(),
        isVerified: Boolean = true
    ): InstallLaunchResult {
        if (isRecording) {
            return InstallLaunchResult.Blocked(
                reason = BlockReason.RECORDING_IN_PROGRESS,
                userMessage = "錄音進行中，為避免中斷錄音，無法啟動更新安裝器。請先停止錄音後再繼續。"
            )
        }
        if (!UpdateThrottlePolicy.canInstallNow(isRecording = false, isVerified = isVerified)) {
            return InstallLaunchResult.Blocked(
                reason = BlockReason.VERIFICATION_REQUIRED,
                userMessage = "更新檔尚未通過完整性與簽章驗證，已禁止啟動安裝器。"
            )
        }

        val canonicalApk = validateStagedApkFile(context, verifiedApkFile)
            ?: return InstallLaunchResult.Blocked(
                reason = BlockReason.INVALID_APK_PATH,
                userMessage = "更新檔路徑無效或檔案已遺失，已中止安裝。既有錄音與設定不受影響。"
            )

        if (!canRequestPackageInstalls(context)) {
            return InstallLaunchResult.PermissionRequired(createUnknownAppSourcesIntent(context))
        }

        val authority = "${context.packageName}.fileprovider"
        val contentUri = try {
            FileProvider.getUriForFile(context, authority, canonicalApk)
        } catch (_: IllegalArgumentException) {
            return InstallLaunchResult.Failed(
                errorCode = "FILE_PROVIDER_URI_REJECTED",
                userMessage = "無法建立安全更新檔案連結，安裝未啟動。既有錄音與設定不受影響。"
            )
        } catch (_: SecurityException) {
            return InstallLaunchResult.Failed(
                errorCode = "FILE_PROVIDER_SECURITY_ERROR",
                userMessage = "系統拒絕存取暫存更新檔，安裝未啟動。既有錄音與設定不受影響。"
            )
        }

        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, APK_MIME_TYPE)
            clipData = ClipData.newRawUri("YuaCallRecorder Update", contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (!context.isActivityContext()) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        return try {
            context.startActivity(installIntent)
            InstallLaunchResult.Launched
        } catch (_: ActivityNotFoundException) {
            InstallLaunchResult.Failed(
                errorCode = "INSTALLER_ACTIVITY_NOT_FOUND",
                userMessage = "找不到系統套件安裝程式，無法開啟更新檔。既有錄音與設定不受影響。"
            )
        } catch (_: SecurityException) {
            InstallLaunchResult.Failed(
                errorCode = "INSTALLER_SECURITY_EXCEPTION",
                userMessage = "系統拒絕開啟安裝畫面，請確認已允許「安裝未知應用程式」權限。既有錄音與設定不受影響。"
            )
        }
    }

    /**
     * Cleans up stale `.apk` files (older than [maxAgeMs]) and residual `.apk.part` files
     * inside `cacheDir/updates/`, preserving [keepFileName] when specified and valid.
     *
     * Never follows symlinks and never touches any directory outside `cacheDir/updates/`.
     *
     * @return Number of files deleted.
     */
    fun cleanupStaleUpdates(
        context: Context,
        keepFileName: String? = null,
        maxAgeMs: Long = DEFAULT_CLEANUP_MAX_AGE_MS
    ): Int {
        val updatesDir = getUpdatesDir(context)
        val updatesPath = updatesDir.toPath()
        if (Files.notExists(updatesPath, NOFOLLOW_LINKS)) return 0
        if (Files.isSymbolicLink(updatesPath) || !Files.isDirectory(updatesPath, NOFOLLOW_LINKS)) {
            return 0
        }

        val updatesCanonical = try {
            updatesDir.canonicalFile
        } catch (_: IOException) {
            return 0
        }
        val updatesPrefix = updatesCanonical.path + File.separator
        val safeKeepName = keepFileName?.let { UpdateThrottlePolicy.sanitizeCacheFileName(it) }
        val effectiveMaxAgeMs = maxAgeMs.coerceAtLeast(0L)
        val cutoffMs = System.currentTimeMillis() - effectiveMaxAgeMs

        val entries = updatesDir.listFiles() ?: return 0
        var removedCount = 0
        for (entry in entries) {
            val fileName = entry.name
            if (safeKeepName != null && fileName == safeKeepName) continue
            if (UpdateThrottlePolicy.sanitizeCacheFileName(fileName) == null) continue

            val lowerName = fileName.lowercase(Locale.US)
            val isPartFile = lowerName.endsWith(".apk.part")
            val isApkFile = lowerName.endsWith(".apk")
            if (!isPartFile && !isApkFile) continue

            val entryPath = entry.toPath()
            if (Files.isSymbolicLink(entryPath) || !Files.isRegularFile(entryPath, NOFOLLOW_LINKS)) {
                continue
            }

            val canonicalEntry = try {
                entry.canonicalFile
            } catch (_: IOException) {
                continue
            }
            if (!canonicalEntry.path.startsWith(updatesPrefix) ||
                canonicalEntry.parentFile != updatesCanonical
            ) {
                continue
            }

            val shouldDelete = isPartFile || entry.lastModified() <= cutoffMs
            if (shouldDelete && runCatching { Files.deleteIfExists(entryPath) }.getOrDefault(false)) {
                removedCount++
            }
        }
        return removedCount
    }

    private fun validateStagedApkFile(context: Context, candidate: File): File? {
        val safeName = UpdateThrottlePolicy.sanitizeCacheFileName(candidate.name) ?: return null
        if (!safeName.lowercase(Locale.US).endsWith(".apk")) return null

        val updatesDir = getUpdatesDir(context)
        val updatesPath = updatesDir.toPath()
        if (Files.notExists(updatesPath, NOFOLLOW_LINKS) ||
            Files.isSymbolicLink(updatesPath) ||
            !Files.isDirectory(updatesPath, NOFOLLOW_LINKS)
        ) {
            return null
        }

        val candidatePath = candidate.toPath()
        if (Files.isSymbolicLink(candidatePath) ||
            !Files.isRegularFile(candidatePath, NOFOLLOW_LINKS)
        ) {
            return null
        }

        return try {
            val updatesCanonical = updatesDir.canonicalFile
            val updatesPrefix = updatesCanonical.path + File.separator
            val candidateCanonical = candidate.canonicalFile
            if (!candidateCanonical.path.startsWith(updatesPrefix)) return null
            if (candidateCanonical.parentFile != updatesCanonical) return null
            if (!candidateCanonical.exists() || candidateCanonical.length() <= 0L) return null
            candidateCanonical
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private fun Context.isActivityContext(): Boolean {
        var current: Context? = this
        while (current is ContextWrapper) {
            if (current is Activity) return true
            current = current.baseContext
        }
        return current is Activity
    }
}
