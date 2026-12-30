package com.hmy0901.yuacallrecorder.update

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class SafeApkDownloaderTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun downloadsSelectedCandidateAcrossGitHubRedirectsAndPublishesAfterVerification() = runBlocking {
        val manifest = otaManifest(apkSize = content.size.toLong()).copy(apkSha256 = testSha256(content))
        val release = release(manifest)
        val transport = MockUpdateHttp(
            MockUpdateResponse(json = releaseListJson(release)),
            MockUpdateResponse(json = manifest.toTestJson().toString()),
            redirect("/download/same-origin.apk"),
            redirect("https://release-assets.githubusercontent.com/app.apk?token=signed"),
            redirect("https://objects.githubusercontent.com/app.apk"),
            redirect("https://cdn.githubusercontent.com:443/app.apk"),
            redirect("/served.apk"),
            body(content, advertisedSize = content.size.toLong())
        )
        val check = GitHubReleaseClient("1.0.0", connectionFactory = transport::open).checkForUpdate(
            UpdateChannel.STABLE, requireNotNull(SemVer.parse("1.0.0")), 10, OTA_TEST_PACKAGE, listOf("arm64-v8a")
        ) as ReleaseCheckResult.UpdateAvailable
        val directory = temp.newFolder()
        val progress = mutableListOf<Long>()
        val result = downloader(transport, storage = content.size + 32L * 1024 * 1024)
            .download(check.candidate, directory) { downloaded, total ->
                assertTrue(File(directory, "$OTA_TEST_APK_NAME.part").isFile)
                assertFalse(File(directory, OTA_TEST_APK_NAME).exists())
                assertEquals(content.size.toLong(), total)
                progress += downloaded
            } as ApkDownloadResult.Success
        assertEquals(File(directory, OTA_TEST_APK_NAME), result.file)
        assertEquals(listOf(result.file), directory.listFiles()?.toList())
        assertArrayEquals(content, result.file.readBytes())
        assertEquals(content.size.toLong(), progress.last())
        assertTrue(progress.size > 1)
        assertTrue(progress.zipWithNext().all { (first, second) -> first < second })
        assertEquals(UpdateVerifier.VerificationResult.VERIFIED, UpdateVerifier.verifyManifestFile(result.file, manifest))
        assertEquals("https://cdn.githubusercontent.com:443/served.apk", transport.urls.last())
        assertTrue(transport.connections.all { it.disconnected })
    }

    @Test
    fun rejectsTraversalNamesAndOutOfRangeSizesBeforeNetwork() = runBlocking {
        val transport = MockUpdateHttp()
        val directory = temp.newFolder()
        for (name in listOf("../outside.apk", "..\\outside.apk", "a/b.apk", "app..apk", "test\n.apk")) {
            assertFailure(UpdateErrorCode.INVALID_RESPONSE, download(transport, directory, name = name))
        }
        assertFailure(UpdateErrorCode.INVALID_RESPONSE, download(transport, directory, size = 0))
        assertFailure(UpdateErrorCode.SIZE_LIMIT_EXCEEDED, download(transport, directory, size = MAX_APK_SIZE_BYTES + 1))
        assertFailure(UpdateErrorCode.INVALID_RESPONSE, download(transport, directory, hash = "g".repeat(64)))
        assertTrue(transport.urls.isEmpty())
        assertEmpty(directory)
    }

    @Test
    fun rejectsInsufficientStorageIncludingReservedSpace() = runBlocking {
        val transport = MockUpdateHttp()
        val directory = temp.newFolder()
        val available = content.size + 32L * 1024 * 1024 - 1
        val result = downloader(transport, available).download(
            source, directory, OTA_TEST_APK_NAME, content.size.toLong(), testSha256(content)
        )
        assertFailure(UpdateErrorCode.INSUFFICIENT_STORAGE, result)
        assertTrue(transport.urls.isEmpty())
        assertEmpty(directory)
    }

    @Test
    fun rejectsHttpDowngradeAndMaliciousRedirectBeforeOpeningTarget() = runBlocking {
        for (url in listOf(
            "http://github.com/app.apk",
            "//release-assets.githubusercontent.com.evil.test/app.apk",
            "https://user:pass@github.com/app.apk",
            "https://objects.githubusercontent.com:444/app.apk"
        )) {
            val transport = MockUpdateHttp(redirect(url))
            val directory = temp.newFolder()
            assertFailure(UpdateErrorCode.INVALID_URL, download(transport, directory))
            assertEquals(listOf(source), transport.urls)
            assertTrue(transport.connections.single().disconnected)
            assertEmpty(directory)
        }
    }

    @Test
    fun rejectsInitialHttpUrlAndStopsAfterFiveRedirects() = runBlocking {
        val noRequest = MockUpdateHttp()
        val directory = temp.newFolder()
        assertFailure(UpdateErrorCode.INVALID_URL, download(noRequest, directory, url = "http://github.com/app.apk"))
        assertTrue(noRequest.urls.isEmpty())
        val loop = MockUpdateHttp(*Array(6) { redirect("/loop.apk") })
        assertFailure(UpdateErrorCode.INVALID_RESPONSE, download(loop, directory))
        assertEquals(6, loop.urls.size)
        assertTrue(loop.connections.all { it.disconnected })
        assertEmpty(directory)
    }

    @Test
    fun rejectsAdvertisedSizeMismatchBeforeReadingBody() = runBlocking {
        val transport = MockUpdateHttp(body(content, advertisedSize = content.size.toLong() - 1))
        val directory = temp.newFolder()
        assertFailure(UpdateErrorCode.INVALID_RESPONSE, download(transport, directory))
        assertFalse(transport.connections.single().inputOpened)
        assertEmpty(directory)
    }

    @Test
    fun discardsTruncatedBodyEvenWhenContentLengthIsCorrect() = runBlocking {
        val transport = MockUpdateHttp(body(content.copyOf(content.size - 1), advertisedSize = content.size.toLong()))
        val directory = temp.newFolder()
        assertFailure(UpdateErrorCode.INVALID_RESPONSE, download(transport, directory))
        assertEmpty(directory)
    }

    @Test
    fun abortsOversizedStreamWithoutWritingOverflowBytes() = runBlocking {
        val transport = MockUpdateHttp(body(content + byteArrayOf(0)))
        val directory = temp.newFolder()
        val progress = mutableListOf<Long>()
        assertFailure(UpdateErrorCode.SIZE_LIMIT_EXCEEDED, download(transport, directory) { done, _ -> progress += done })
        assertTrue(progress.isNotEmpty())
        assertTrue(progress.max() <= content.size)
        assertEmpty(directory)
    }

    @Test
    fun rejectsSameSizeCorruptionWithWrongSha256AndPreservesPreviousApk() = runBlocking {
        val corrupted = content.copyOf().also { it[0] = 42 }
        val transport = MockUpdateHttp(body(corrupted), body(content))
        val directory = temp.newFolder()
        val target = File(directory, OTA_TEST_APK_NAME)
        val previous = byteArrayOf(1, 2, 3)
        target.writeBytes(previous)
        assertFailure(UpdateErrorCode.INVALID_RESPONSE, download(transport, directory))
        assertArrayEquals(previous, target.readBytes())
        assertEquals(listOf(target), directory.listFiles()?.toList())

        val retry = download(transport, directory) as ApkDownloadResult.Success
        assertEquals(target, retry.file)
        assertArrayEquals(content, retry.file.readBytes())
        assertEquals(listOf(target), directory.listFiles()?.toList())
    }

    @Test
    fun handlesReadFailuresAndCleansUpPartialOutput() = runBlocking {
        val transport = MockUpdateHttp(MockUpdateResponse(input = {
            object : InputStream() {
                private var first = true

                override fun read(): Int = error("Expected buffered read")

                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    if (!first) throw EOFException("Connection dropped")
                    first = false
                    content.copyInto(bytes, offset, 0, length)
                    return length
                }
            }
        }))
        val directory = temp.newFolder()
        val progress = mutableListOf<Long>()
        assertFailure(UpdateErrorCode.IO_ERROR, download(transport, directory) { done, _ -> progress += done })
        assertEquals(1, progress.size)
        assertTrue(transport.connections.single().disconnected)
        assertEmpty(directory)
    }

    @Test
    fun atomicBooleanCancellationDuringDownloadRemovesPartialFile() = runBlocking {
        val transport = MockUpdateHttp(body(content))
        val directory = temp.newFolder()
        val cancelled = AtomicBoolean()
        val result = download(transport, directory, cancelled = cancelled) { _, _ -> cancelled.set(true) }
        assertFailure(UpdateErrorCode.CANCELLED, result)
        assertEmpty(directory)
    }

    @Test
    fun coroutineCancellationRemovesPartialFile() = runBlocking {
        val transport = MockUpdateHttp(body(content))
        val directory = temp.newFolder()
        val wrotePart = CompletableDeferred<Unit>()
        val unblockCallback = CountDownLatch(1)
        val job = launch {
            download(transport, directory) { _, _ ->
                wrotePart.complete(Unit)
                check(unblockCallback.await(5, TimeUnit.SECONDS))
            }
        }
        try {
            withTimeout(5_000) { wrotePart.await() }
            assertTrue(File(directory, "$OTA_TEST_APK_NAME.part").isFile)
            job.cancel()
        } finally {
            unblockCallback.countDown()
            job.cancelAndJoin()
        }
        assertTrue(job.isCancelled)
        assertEmpty(directory)
    }

    @Test
    fun concurrentDownloadCannotOverwriteOrDeleteAnOwnedPartFile() = runBlocking {
        val transport = MockUpdateHttp(body(content))
        val directory = temp.newFolder()
        val part = File(directory, "$OTA_TEST_APK_NAME.part").apply { writeBytes(byteArrayOf(7)) }
        assertFailure(UpdateErrorCode.IO_ERROR, download(transport, directory))
        assertArrayEquals(byteArrayOf(7), part.readBytes())
        assertTrue(transport.urls.isEmpty())
    }

    private suspend fun download(
        transport: MockUpdateHttp,
        directory: File,
        url: String = source,
        size: Long = content.size.toLong(),
        hash: String = testSha256(content),
        name: String = OTA_TEST_APK_NAME,
        cancelled: AtomicBoolean = AtomicBoolean(false),
        progress: (Long, Long) -> Unit = { _, _ -> }
    ): ApkDownloadResult = downloader(transport).download(url, directory, name, size, hash, cancelled, progress)

    private fun downloader(transport: MockUpdateHttp, storage: Long = Long.MAX_VALUE) =
        SafeApkDownloader("1.0.0", transport::open) { storage }

    private fun body(bytes: ByteArray, advertisedSize: Long? = null) = MockUpdateResponse(
        headers = advertisedSize?.let { mapOf("Content-Length" to it.toString()) }.orEmpty(),
        input = { ByteArrayInputStream(bytes) }
    )

    private fun redirect(location: String) =
        MockUpdateResponse(status = 302, headers = mapOf("Location" to location))

    private fun assertFailure(code: UpdateErrorCode, result: ApkDownloadResult) {
        assertTrue(result.toString(), result is ApkDownloadResult.Error)
        assertEquals(code, (result as ApkDownloadResult.Error).code)
    }

    private fun assertEmpty(directory: File) {
        assertEquals(emptyList<File>(), directory.listFiles()?.toList())
    }

    private val source = "https://github.com/hmy0901/YuaCallRecorder/releases/download/v1.1.0/app.apk"
    private val content = ByteArray(20_000) { (it % 127).toByte() }
}

internal fun testSha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString("") { "%02x".format(it.toInt() and 0xff) }
