package com.hmy0901.yuacallrecorder.update

enum class UpdateChannel { STABLE, PREVIEW }

data class UpdateManifest(
    val schemaVersion: Int,
    val tag: String,
    val versionName: String,
    val versionCode: Long,
    val packageName: String,
    val abi: String,
    val prerelease: Boolean,
    val publishedAt: String?,
    val apkFileName: String,
    val apkSizeBytes: Long,
    val apkSha256: String,
    val signerCertSha256: String,
    val releaseNotes: String?
)

data class GitHubReleaseAsset(val name: String, val downloadUrl: String, val sizeBytes: Long)

data class GitHubReleaseInfo(
    val tagName: String,
    val name: String,
    val body: String,
    val draft: Boolean,
    val prerelease: Boolean,
    val publishedAt: String?,
    val htmlUrl: String,
    val assets: List<GitHubReleaseAsset>
)

data class UpdateCandidate(
    val release: GitHubReleaseInfo,
    val version: SemVer,
    val manifest: UpdateManifest,
    val apkAsset: GitHubReleaseAsset,
    val manifestAsset: GitHubReleaseAsset,
    val checksumsAsset: GitHubReleaseAsset?
)

sealed interface ReleaseCheckResult {
    data class UpdateAvailable(val candidate: UpdateCandidate, val fromCache: Boolean = false) : ReleaseCheckResult
    data class UpToDate(
        val channel: UpdateChannel,
        val noStableReleaseYet: Boolean = false,
        val fromCache: Boolean = false
    ) : ReleaseCheckResult
    data class Error(
        val code: UpdateErrorCode,
        val messageZhTw: String,
        val retryAfterSeconds: Long? = null
    ) : ReleaseCheckResult
}

enum class UpdateErrorCode {
    OFFLINE, RATE_LIMITED, HTTP_ERROR, TIMEOUT, INVALID_RESPONSE, INVALID_URL,
    SIZE_LIMIT_EXCEEDED, INSUFFICIENT_STORAGE, CANCELLED, IO_ERROR
}

const val DEFAULT_RELEASES_API_URL = "https://api.github.com/repos/hmy0901/YuaCallRecorder/releases"

internal const val MAX_APK_SIZE_BYTES = 200L * 1024 * 1024
internal val sha256HexPattern = Regex("[0-9a-f]{64}")
