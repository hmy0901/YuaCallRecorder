package com.hmy0901.yuacallrecorder.update

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.time.Instant

class GitHubReleaseClientTest {
    @Test
    fun checksReleaseAndManifestWithGitHubHeadersAndBoundedTimeouts() = runBlocking {
        val manifest = otaManifest()
        val release = release(manifest)
        val transport = MockUpdateHttp(
            MockUpdateResponse(json = releaseListJson(release)),
            MockUpdateResponse(json = manifest.toTestJson().toString())
        )
        val result = check(transport.client()) as ReleaseCheckResult.UpdateAvailable
        assertEquals(manifest, result.candidate.manifest)
        assertFalse(result.fromCache)
        assertEquals(listOf(DEFAULT_RELEASES_API_URL, release.assets[0].downloadUrl), transport.urls)

        val api = transport.connections.first()
        assertEquals("application/vnd.github+json", api.getRequestProperty("Accept"))
        assertEquals("2022-11-28", api.getRequestProperty("X-GitHub-Api-Version"))
        assertEquals("YuaCallRecorder/1.0.0", api.getRequestProperty("User-Agent"))
        assertNull(api.getRequestProperty("Authorization"))
        assertEquals(10_000, api.connectTimeout)
        assertEquals(15_000, api.readTimeout)
        assertTrue(transport.connections.all { !it.instanceFollowRedirects && it.disconnected })
    }

    @Test
    fun etag304ReusesReleaseListAndReselectsForChannelAndInstalledVersion() = runBlocking {
        val preview = otaManifest("1.1.0-alpha.10")
        val etag = "W/\"some-release-list\""
        val transport = MockUpdateHttp(
            MockUpdateResponse(json = releaseListJson(release(preview)), headers = mapOf("ETag" to etag)),
            MockUpdateResponse(status = 304),
            MockUpdateResponse(json = preview.toTestJson().toString()),
            MockUpdateResponse(status = 304)
        )
        val client = transport.client()
        assertEquals(ReleaseCheckResult.UpToDate(UpdateChannel.STABLE, noStableReleaseYet = true), check(client))
        val cached = check(client, channel = UpdateChannel.PREVIEW) as ReleaseCheckResult.UpdateAvailable
        assertEquals(preview, cached.candidate.manifest)
        assertTrue(cached.fromCache)
        assertEquals(
            ReleaseCheckResult.UpToDate(UpdateChannel.PREVIEW, fromCache = true),
            check(client, channel = UpdateChannel.PREVIEW, installedVersion = preview.versionName)
        )
        assertNull(transport.connections[0].getRequestProperty("If-None-Match"))
        assertEquals(etag, transport.connections[1].getRequestProperty("If-None-Match"))
        assertNull(transport.connections[2].getRequestProperty("If-None-Match"))
        assertEquals(etag, transport.connections[3].getRequestProperty("If-None-Match"))
        assertFalse(transport.connections[1].inputOpened)
    }

    @Test
    fun unexpected304WithoutCacheIsInvalid() = runBlocking<Unit> {
        assertError(UpdateErrorCode.INVALID_RESPONSE, check(MockUpdateHttp(MockUpdateResponse(status = 304)).client()))
    }

    @Test
    fun distinguishesRateLimited403FromOtherHttpFailures() = runBlocking {
        val reset = Instant.now().epochSecond + 3600
        val limited = MockUpdateHttp(MockUpdateResponse(status = 403, headers = mapOf(
            "X-RateLimit-Remaining" to "0", "X-RateLimit-Reset" to reset.toString()
        )))
        val error = assertError(UpdateErrorCode.RATE_LIMITED, check(limited.client()))
        assertTrue(requireNotNull(error.retryAfterSeconds) in 3500L..3600L)
        assertEquals(1, limited.urls.size)
        assertError(UpdateErrorCode.HTTP_ERROR, check(MockUpdateHttp(MockUpdateResponse(status = 403)).client()))
        val secondaryLimit = MockUpdateHttp(MockUpdateResponse(status = 403, headers = mapOf("Retry-After" to "17")))
        assertEquals(17L, assertError(UpdateErrorCode.RATE_LIMITED, check(secondaryLimit.client())).retryAfterSeconds)
    }

    @Test
    fun rateLimited429ReportsRetryAfterWithoutRetrying() = runBlocking {
        val transport = MockUpdateHttp(MockUpdateResponse(status = 429, headers = mapOf("Retry-After" to "90")))
        val error = assertError(UpdateErrorCode.RATE_LIMITED, check(transport.client()))
        assertEquals(90L, error.retryAfterSeconds)
        assertEquals(1, transport.urls.size)
        assertFalse(transport.connections.single().inputOpened)
    }

    @Test
    fun reportsOfflineAndTimeoutForConnectionAndBodyReads() = runBlocking {
        val offline = MockUpdateHttp(MockUpdateResponse(failure = UnknownHostException("offline")))
        assertError(UpdateErrorCode.OFFLINE, check(offline.client()))
        val connectTimeout = MockUpdateHttp(MockUpdateResponse(failure = SocketTimeoutException("connect")))
        assertError(UpdateErrorCode.TIMEOUT, check(connectTimeout.client()))
        val readTimeout = MockUpdateHttp(MockUpdateResponse(input = { throw SocketTimeoutException("read") }))
        assertError(UpdateErrorCode.TIMEOUT, check(readTimeout.client()))
        assertTrue(readTimeout.connections.single().disconnected)
    }

    @Test
    fun rejectsInvalidUrlsBeforeOpeningConnections() = runBlocking {
        val transport = MockUpdateHttp()
        for (url in listOf(
            "http://api.github.com/releases", "https://api.github.com:8443/releases",
            "https://api.github.com:/releases", "https://token:secret@api.github.com/releases",
            "https://api.github.com.evil.test/releases", "https://evilgithubusercontent.com/releases",
            "https://[::1]/releases", "https://api.github.com./releases", "https:///api.github.com/releases"
        )) {
            assertError(UpdateErrorCode.INVALID_URL, check(transport.client(url)))
        }
        assertTrue(transport.urls.isEmpty())
    }

    @Test
    fun blocksMaliciousReleaseApiRedirectWithoutOpeningTarget() = runBlocking {
        val transport = MockUpdateHttp(MockUpdateResponse(
            status = 302, headers = mapOf("Location" to "https://evil.test/releases")
        ))
        assertError(UpdateErrorCode.INVALID_URL, check(transport.client()))
        assertEquals(listOf(DEFAULT_RELEASES_API_URL), transport.urls)
        assertTrue(transport.connections.single().disconnected)
    }

    @Test
    fun rejectsOversizedJsonFromLengthHeaderAndStreamingBody() = runBlocking {
        val max = 4 * 1024 * 1024
        val advertised = MockUpdateHttp(MockUpdateResponse(headers = mapOf("Content-Length" to "${max + 1}")))
        assertError(UpdateErrorCode.SIZE_LIMIT_EXCEEDED, check(advertised.client()))
        assertFalse(advertised.connections.single().inputOpened)
        val streamed = MockUpdateHttp(MockUpdateResponse(input = { ByteArrayInputStream(ByteArray(max + 1)) }))
        assertError(UpdateErrorCode.SIZE_LIMIT_EXCEEDED, check(streamed.client()))
        assertTrue(streamed.connections.single().disconnected)

        val exactLimit = MockUpdateHttp(MockUpdateResponse(json = "[]" + " ".repeat(max - 2)))
        assertEquals(ReleaseCheckResult.UpToDate(UpdateChannel.STABLE, noStableReleaseYet = true), check(exactLimit.client()))
    }

    @Test
    fun rejectsMalformedTruncatedOrInvalidUtf8ReleaseJson() = runBlocking {
        val responses = listOf(
            MockUpdateResponse(json = "{\"message\":\"unexpected\"}"),
            MockUpdateResponse(json = "[]", headers = mapOf("Content-Length" to "3")),
            MockUpdateResponse(input = { ByteArrayInputStream(byteArrayOf(0xc3.toByte(), 0x28)) })
        )
        for (response in responses) {
            assertError(UpdateErrorCode.INVALID_RESPONSE, check(MockUpdateHttp(response).client()))
        }
    }

    @Test
    fun skipsMissingAndMalformedManifestAndUsesNextRelease() = runBlocking {
        val older = otaManifest("1.1.0")
        val invalid = otaManifest("1.2.0")
        val missing = otaManifest("1.3.0")
        val transport = MockUpdateHttp(
            MockUpdateResponse(json = releaseListJson(release(older), release(missing), release(invalid))),
            MockUpdateResponse(status = 404),
            MockUpdateResponse(json = "{}"),
            MockUpdateResponse(json = older.toTestJson().toString())
        )
        val available = check(transport.client()) as ReleaseCheckResult.UpdateAvailable
        assertEquals(older, available.candidate.manifest)
        assertEquals(listOf(missing, invalid, older).map { release(it).assets[0].downloadUrl }, transport.urls.drop(1))
    }

    @Test
    fun manifestFetchDoesNotTurnTimeoutIntoUpToDate() = runBlocking<Unit> {
        val transport = MockUpdateHttp(
            MockUpdateResponse(json = releaseListJson(release(otaManifest()))),
            MockUpdateResponse(failure = SocketTimeoutException())
        )
        assertError(UpdateErrorCode.TIMEOUT, check(transport.client()))
    }

    private fun MockUpdateHttp.client(url: String = DEFAULT_RELEASES_API_URL) =
        GitHubReleaseClient("1.0.0", url, ::open)

    private suspend fun check(
        client: GitHubReleaseClient,
        channel: UpdateChannel = UpdateChannel.STABLE,
        installedVersion: String = "1.0.0"
    ): ReleaseCheckResult = client.checkForUpdate(
        channel, requireNotNull(SemVer.parse(installedVersion)), 10, OTA_TEST_PACKAGE, listOf("arm64-v8a")
    )

    private fun assertError(code: UpdateErrorCode, result: ReleaseCheckResult): ReleaseCheckResult.Error {
        assertTrue(result.toString(), result is ReleaseCheckResult.Error)
        val error = result as ReleaseCheckResult.Error
        assertEquals(code, error.code)
        assertTrue(error.messageZhTw.isNotBlank())
        return error
    }
}

internal fun releaseListJson(vararg releases: GitHubReleaseInfo): String = JSONArray(releases.map { release ->
    JSONObject()
        .put("tag_name", release.tagName)
        .put("name", release.name)
        .put("body", release.body)
        .put("draft", release.draft)
        .put("prerelease", release.prerelease)
        .put("published_at", release.publishedAt ?: JSONObject.NULL)
        .put("html_url", release.htmlUrl)
        .put("assets", JSONArray(release.assets.map { asset ->
            JSONObject()
                .put("name", asset.name)
                .put("browser_download_url", asset.downloadUrl)
                .put("size", asset.sizeBytes)
        }))
}).toString()

internal class MockUpdateHttp(vararg responses: MockUpdateResponse) {
    private val remaining = ArrayDeque(responses.asList())
    val connections = mutableListOf<MockUpdateConnection>()
    val urls: List<String> get() = connections.map { it.url.toString() }

    fun open(url: URL): HttpURLConnection = synchronized(this) {
        check(remaining.isNotEmpty()) { "Unexpected request to $url" }
        MockUpdateConnection(url, remaining.removeFirst()).also(connections::add)
    }
}

internal class MockUpdateResponse(
    val status: Int = 200,
    json: String = "[]",
    val headers: Map<String, String> = emptyMap(),
    val failure: IOException? = null,
    val input: () -> InputStream = { ByteArrayInputStream(json.toByteArray(Charsets.UTF_8)) }
)

internal class MockUpdateConnection(url: URL, private val mock: MockUpdateResponse) : HttpURLConnection(url) {
    var disconnected = false
        private set
    var inputOpened = false
        private set

    override fun connect() = Unit
    override fun usingProxy() = false
    override fun disconnect() { disconnected = true }
    override fun getResponseCode(): Int = mock.failure?.let { throw it } ?: mock.status
    override fun getHeaderField(name: String): String? = mock.headers.entries
        .firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    override fun getInputStream(): InputStream {
        inputOpened = true
        return mock.input()
    }
}
