package com.hmy0901.yuacallrecorder.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

class GitHubReleaseClient(
    versionName: String,
    private val releasesApiUrl: String = DEFAULT_RELEASES_API_URL,
    connectionFactory: (URL) -> HttpURLConnection = ::openGitHubConnection
) {
    private val http = GitHubHttp(versionName, connectionFactory)

    @Volatile
    private var releaseCache: CachedReleases? = null

    suspend fun checkForUpdate(
        channel: UpdateChannel,
        currentVersion: SemVer,
        currentVersionCode: Long,
        expectedPackageName: String,
        supportedAbis: List<String>
    ): ReleaseCheckResult = withContext(Dispatchers.IO) {
        val checkCancellation = { coroutineContext.ensureActive() }
        try {
            val (releases, fromCache) = loadReleases(checkCancellation)
            when (val result = ReleaseSelector.select(
                channel, currentVersion, currentVersionCode, expectedPackageName, supportedAbis, releases
            ) { asset -> loadManifest(asset, checkCancellation) }) {
                is ReleaseCheckResult.UpdateAvailable -> result.copy(fromCache = fromCache)
                is ReleaseCheckResult.UpToDate -> result.copy(fromCache = fromCache)
                is ReleaseCheckResult.Error -> result
            }
        } catch (failure: UpdateRequestException) {
            failure.error
        } catch (failure: IOException) {
            failure.toUpdateError()
        }
    }

    private fun loadReleases(checkCancellation: () -> Unit): Pair<List<GitHubReleaseInfo>, Boolean> {
        val cached = releaseCache
        return http.get(
            releasesApiUrl,
            "application/vnd.github+json",
            etag = cached?.etag,
            checkCancellation = checkCancellation
        ) { response, status, requestSentEtag ->
            when (status) {
                HttpURLConnection.HTTP_NOT_MODIFIED -> {
                    if (cached == null || !requestSentEtag) {
                        updateFailure(UpdateErrorCode.INVALID_RESPONSE, "伺服器回傳 304，但沒有可用的版本快取。")
                    }
                    cached.releases to true
                }
                HttpURLConnection.HTTP_OK -> {
                    val releases = UpdateManifestParser.parseReleases(response.readUpdateJson(checkCancellation))
                        ?: updateFailure(UpdateErrorCode.INVALID_RESPONSE, "GitHub 發布清單格式無效。")
                    releaseCache = response.getHeaderField("ETag")?.takeIf(String::isNotBlank)
                        ?.let { CachedReleases(it, releases) }
                    releases to false
                }
                else -> response.failStatus(status)
            }
        }
    }

    private fun loadManifest(asset: GitHubReleaseAsset, checkCancellation: () -> Unit): UpdateManifest? =
        http.get(asset.downloadUrl, "application/octet-stream", checkCancellation = checkCancellation) { response, status, _ ->
            when (status) {
                HttpURLConnection.HTTP_NOT_FOUND, HttpURLConnection.HTTP_GONE -> null
                HttpURLConnection.HTTP_OK -> UpdateManifestParser.parseManifest(response.readUpdateJson(checkCancellation))
                else -> response.failStatus(status)
            }
        }

    private data class CachedReleases(val etag: String, val releases: List<GitHubReleaseInfo>)
}

internal fun openGitHubConnection(url: URL): HttpURLConnection =
    url.openConnection() as HttpURLConnection

internal class GitHubHttp(
    versionName: String,
    private val connectionFactory: (URL) -> HttpURLConnection
) {
    private val userAgent = "YuaCallRecorder/$versionName"

    fun <T> get(
        url: String,
        accept: String,
        etag: String? = null,
        checkCancellation: () -> Unit,
        read: (response: HttpURLConnection, status: Int, requestSentEtag: Boolean) -> T
    ): T {
        var uri = parseGitHubUri(url)
        val originalHost = uri.host
        var redirects = 0
        while (true) {
            checkCancellation()
            val connection = connectionFactory(uri.toURL())
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.requestMethod = "GET"
                connection.connectTimeout = 10_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("Accept", accept)
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("User-Agent", userAgent)
                if (accept == "application/vnd.github+json" && uri.host.equals("api.github.com", ignoreCase = true)) {
                    connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                }
                val sendEtag = etag != null && uri.host.equals(originalHost, ignoreCase = true)
                if (sendEtag) connection.setRequestProperty("If-None-Match", etag)
                val status = connection.responseCode
                checkCancellation()
                if (status !in redirectStatuses) return read(connection, status, sendEtag)

                if (redirects == MAX_REDIRECTS) {
                    updateFailure(UpdateErrorCode.INVALID_RESPONSE, "GitHub 下載重新導向次數過多。")
                }
                val location = connection.getHeaderField("Location")?.takeIf(String::isNotBlank)
                    ?: updateFailure(UpdateErrorCode.INVALID_RESPONSE, "GitHub 回應缺少重新導向位置。")
                uri = parseGitHubUri(location, base = uri)
                redirects++
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun parseGitHubUri(value: String, base: URI? = null): URI {
        val uri = try {
            val reference = URI(value)
            base?.resolve(reference) ?: reference
        } catch (_: URISyntaxException) {
            updateFailure(UpdateErrorCode.INVALID_URL, "GitHub 更新網址格式無效。")
        }
        val host = uri.host
        if (!"https".equals(uri.scheme, ignoreCase = true) || host == null ||
            uri.rawUserInfo != null || uri.rawFragment != null ||
            !(uri.rawAuthority.equals(host, ignoreCase = true) ||
                uri.rawAuthority.equals("$host:443", ignoreCase = true)) ||
            !(allowedHosts.any { host.equals(it, ignoreCase = true) } ||
                host.endsWith(".githubusercontent.com", ignoreCase = true))
        ) {
            updateFailure(UpdateErrorCode.INVALID_URL, "更新網址必須使用受信任的 GitHub HTTPS 來源。")
        }
        return uri
    }

    private companion object {
        const val MAX_REDIRECTS = 5
        val redirectStatuses = setOf(301, 302, 303, 307, 308)
        val allowedHosts = setOf("api.github.com", "github.com")
    }
}

private const val MAX_JSON_SIZE_BYTES = 4L * 1024 * 1024

private fun HttpURLConnection.readUpdateJson(checkCancellation: () -> Unit): String {
    val expectedSize = contentLengthLong
    if (expectedSize > MAX_JSON_SIZE_BYTES) {
        updateFailure(UpdateErrorCode.SIZE_LIMIT_EXCEEDED, "版本資料超過 4 MiB。")
    }
    val bytes = ByteArrayOutputStream()
    inputStream.use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            checkCancellation()
            val count = input.read(buffer)
            if (count < 0) break
            if (bytes.size() + count > MAX_JSON_SIZE_BYTES) {
                updateFailure(UpdateErrorCode.SIZE_LIMIT_EXCEEDED, "版本資料超過 4 MiB。")
            }
            bytes.write(buffer, 0, count)
        }
    }
    if (expectedSize >= 0 && bytes.size().toLong() != expectedSize) {
        updateFailure(UpdateErrorCode.INVALID_RESPONSE, "GitHub 回傳的版本資料大小不符。")
    }
    return try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
    } catch (_: CharacterCodingException) {
        updateFailure(UpdateErrorCode.INVALID_RESPONSE, "GitHub 回傳的版本資料不是有效的 UTF-8。")
    }
}

internal fun HttpURLConnection.failStatus(status: Int): Nothing {
    val retryAfter = getHeaderField("Retry-After")?.trim()
    val rateLimitExhausted = getHeaderField("X-RateLimit-Remaining")?.trim() == "0"
    if (status == 429 || (status == 403 && (retryAfter != null || rateLimitExhausted))) {
        val now = Instant.now().epochSecond
        val retrySeconds = retryAfter?.toLongOrNull()?.takeIf { it >= 0 }
            ?: retryAfter?.let { value ->
                try {
                    (ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() - now)
                        .coerceAtLeast(0)
                } catch (_: DateTimeParseException) {
                    null
                }
            }
            ?: getHeaderField("X-RateLimit-Reset")?.trim()?.toLongOrNull()?.takeIf { it >= 0 }
                ?.let { (it - now).coerceAtLeast(0) }
        updateFailure(UpdateErrorCode.RATE_LIMITED, "GitHub 請求次數已達上限，請稍後再試。", retrySeconds)
    }
    updateFailure(UpdateErrorCode.HTTP_ERROR, "GitHub 回應 HTTP $status。")
}

internal class UpdateRequestException(val error: ReleaseCheckResult.Error) : IOException(error.messageZhTw)

internal fun updateFailure(code: UpdateErrorCode, message: String, retryAfter: Long? = null): Nothing =
    throw UpdateRequestException(ReleaseCheckResult.Error(code, message, retryAfter))

internal fun IOException.toUpdateError(): ReleaseCheckResult.Error = when (this) {
    is UnknownHostException, is ConnectException, is NoRouteToHostException ->
        ReleaseCheckResult.Error(UpdateErrorCode.OFFLINE, "無法連線至 GitHub，請檢查網路連線。")
    is SocketTimeoutException ->
        ReleaseCheckResult.Error(UpdateErrorCode.TIMEOUT, "GitHub 連線逾時，請稍後再試。")
    else -> ReleaseCheckResult.Error(UpdateErrorCode.IO_ERROR, "讀寫更新資料時發生錯誤。")
}
