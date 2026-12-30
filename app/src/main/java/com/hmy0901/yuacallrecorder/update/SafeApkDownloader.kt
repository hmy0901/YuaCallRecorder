package com.hmy0901.yuacallrecorder.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

sealed interface ApkDownloadResult {
    data class Success(val file: File) : ApkDownloadResult
    data class Error(
        val code: UpdateErrorCode,
        val messageZhTw: String,
        val retryAfterSeconds: Long? = null
    ) : ApkDownloadResult
}

class SafeApkDownloader(
    versionName: String,
    connectionFactory: (URL) -> HttpURLConnection = ::openGitHubConnection,
    private val usableSpace: (File) -> Long = File::getUsableSpace
) {
    private val http = GitHubHttp(versionName, connectionFactory)

    suspend fun download(
        candidate: UpdateCandidate,
        stagingDir: File,
        cancelled: AtomicBoolean = AtomicBoolean(false),
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): ApkDownloadResult = download(
        candidate.apkAsset.downloadUrl, stagingDir, candidate.manifest.apkFileName,
        candidate.manifest.apkSizeBytes, candidate.manifest.apkSha256, cancelled, onProgress
    )

    /** Use an app-private staging directory. The caller verifies the APK before offering installation. */
    suspend fun download(
        downloadUrl: String,
        stagingDir: File,
        apkFileName: String,
        expectedSizeBytes: Long,
        expectedSha256: String,
        cancelled: AtomicBoolean = AtomicBoolean(false),
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): ApkDownloadResult = withContext(Dispatchers.IO) {
        val checkCancellation = {
            coroutineContext.ensureActive()
            if (cancelled.get()) updateFailure(UpdateErrorCode.CANCELLED, "已取消下載更新。")
        }
        try {
            checkCancellation()
            if (!isSafeApkFileName(apkFileName)) {
                updateFailure(UpdateErrorCode.INVALID_RESPONSE, "APK 檔名無效。")
            }
            if (expectedSizeBytes > MAX_APK_SIZE_BYTES) {
                updateFailure(UpdateErrorCode.SIZE_LIMIT_EXCEEDED, "APK 超過 200 MiB。")
            }
            if (expectedSizeBytes <= 0) {
                updateFailure(UpdateErrorCode.INVALID_RESPONSE, "APK 大小必須大於零。")
            }
            val digest = UpdateVerifier.decodeSha256(expectedSha256)
                ?: updateFailure(UpdateErrorCode.INVALID_RESPONSE, "APK 的 SHA-256 格式無效。")

            val directory = Files.createDirectories(stagingDir.toPath())
            if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) {
                updateFailure(UpdateErrorCode.IO_ERROR, "APK 暫存目錄無效。")
            }
            if (usableSpace(stagingDir) < expectedSizeBytes + SPACE_RESERVE_BYTES) {
                updateFailure(UpdateErrorCode.INSUFFICIENT_STORAGE, "沒有足夠的空間下載更新。")
            }

            val target = directory.resolve(apkFileName)
            val part = directory.resolve("$apkFileName.part")
            var ownsPart = false
            try {
                FileChannel.open(part, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { file ->
                    ownsPart = true
                    val output = Channels.newOutputStream(file)
                    http.get(
                        downloadUrl, "application/octet-stream", checkCancellation = checkCancellation
                    ) { response, status, _ ->
                        if (status != HttpURLConnection.HTTP_OK) response.failStatus(status)
                        val contentLength = response.contentLengthLong
                        if (contentLength >= 0 && contentLength != expectedSizeBytes) {
                            rejectDownloadSize(contentLength, expectedSizeBytes)
                        }
                        var downloaded = 0L
                        response.inputStream.use { input ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                checkCancellation()
                                val count = input.read(buffer)
                                checkCancellation()
                                if (count < 0) break
                                if (downloaded + count > expectedSizeBytes) {
                                    rejectDownloadSize(downloaded + count, expectedSizeBytes)
                                }
                                output.write(buffer, 0, count)
                                downloaded += count
                                onProgress(downloaded, expectedSizeBytes)
                            }
                        }
                        if (downloaded != expectedSizeBytes) rejectDownloadSize(downloaded, expectedSizeBytes)
                    }
                    file.force(true)
                }

                if (!MessageDigest.isEqual(UpdateVerifier.sha256(part.toFile(), checkCancellation), digest)) {
                    updateFailure(UpdateErrorCode.INVALID_RESPONSE, "APK 的 SHA-256 驗證失敗。")
                }
                checkCancellation()
                Files.move(part, target, ATOMIC_MOVE, REPLACE_EXISTING)
                ownsPart = false
                ApkDownloadResult.Success(target.toFile())
            } finally {
                if (ownsPart) Files.deleteIfExists(part)
            }
        } catch (failure: UpdateRequestException) {
            val error = failure.error
            ApkDownloadResult.Error(error.code, error.messageZhTw, error.retryAfterSeconds)
        } catch (failure: IOException) {
            val error = failure.toUpdateError()
            ApkDownloadResult.Error(error.code, error.messageZhTw)
        }
    }

    private fun rejectDownloadSize(actual: Long, expected: Long): Nothing {
        val code = if (actual > expected) UpdateErrorCode.SIZE_LIMIT_EXCEEDED else UpdateErrorCode.INVALID_RESPONSE
        updateFailure(code, "APK 的下載大小與版本資料不符。")
    }

    private companion object {
        const val SPACE_RESERVE_BYTES = 32L * 1024 * 1024
    }
}
