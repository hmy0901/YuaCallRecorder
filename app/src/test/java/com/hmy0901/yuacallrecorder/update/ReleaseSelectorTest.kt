package com.hmy0901.yuacallrecorder.update

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseSelectorTest {
    @Test
    fun stableSelectsTheHighestFinalSemverRegardlessOfPublishDate() = runBlocking {
        val older = otaManifest("1.9.0")
        val highest = otaManifest("1.10.0")
        val prerelease = otaManifest("1.11.0-rc.1")
        val result = select(
            releases = listOf(
                release(older).copy(publishedAt = "2026-12-30T01:00:00Z"),
                release(prerelease),
                release(highest).copy(publishedAt = "2026-12-01T01:00:00Z")
            ),
            manifests = listOf(older, highest, prerelease)
        ) as ReleaseCheckResult.UpdateAvailable
        assertEquals(highest, result.candidate.manifest)
        assertEquals("SHA256SUMS.txt", result.candidate.checksumsAsset?.name)
    }

    @Test
    fun previewOrdersPrereleaseIdentifiersNumericallyAndIncludesFinalReleases() = runBlocking {
        val alphaNine = otaManifest("1.1.0-alpha.9", versionCode = 99)
        val alphaTen = otaManifest("1.1.0-alpha.10")
        val stable = otaManifest("1.0.1")
        val manifests = listOf(alphaNine, stable, alphaTen)
        val preview = select(UpdateChannel.PREVIEW, manifests = manifests) as ReleaseCheckResult.UpdateAvailable
        assertEquals(alphaTen, preview.candidate.manifest)

        val final = otaManifest("1.1.0")
        val previewWithFinal = select(UpdateChannel.PREVIEW, manifests = manifests + final)
            as ReleaseCheckResult.UpdateAvailable
        assertEquals(final, previewWithFinal.candidate.manifest)
    }

    @Test
    fun onlyDraftsPrereleasesAndInvalidTagsMeanThereIsNoStableReleaseYet() = runBlocking {
        val preview = otaManifest("1.1.0-beta.1")
        val draft = release(otaManifest("2.0.0")).copy(draft = true)
        val badFlag = release(otaManifest("3.0.0")).copy(prerelease = true)
        val noStable = select(releases = listOf(draft, release(preview), badFlag, draft.copy(tagName = "latest", draft = false)),
            manifests = listOf(preview))
        assertEquals(ReleaseCheckResult.UpToDate(UpdateChannel.STABLE, noStableReleaseYet = true), noStable)
        assertEquals(ReleaseCheckResult.UpToDate(UpdateChannel.PREVIEW), select(UpdateChannel.PREVIEW))
        val previewResult = select(UpdateChannel.PREVIEW, releases = listOf(draft, release(preview), badFlag),
            manifests = listOf(preview)) as ReleaseCheckResult.UpdateAvailable
        assertEquals(preview, previewResult.candidate.manifest)
    }

    @Test
    fun switchingChannelsNeverDowngradesSemverOrVersionCode() = runBlocking {
        val olderStable = otaManifest("1.0.1", versionCode = 1000)
        val newerStableWithEqualCode = otaManifest("1.2.0", versionCode = 10)
        val newerStableWithLowerCode = otaManifest("1.3.0", versionCode = 9)
        val previewWithNewBuild = otaManifest("1.1.0-rc.2+different", versionCode = 1001)
        val manifests = listOf(olderStable, newerStableWithEqualCode, newerStableWithLowerCode, previewWithNewBuild)
        for (channel in UpdateChannel.entries) {
            assertEquals(ReleaseCheckResult.UpToDate(channel), select(channel, "1.1.0-rc.2", manifests = manifests))
        }
    }

    @Test
    fun filtersManifestTagPackageAndDeviceAbiAndFallsBackToValidCandidate() = runBlocking {
        val wrongTag = otaManifest("1.5.0")
        val wrongPackage = otaManifest("1.4.0").copy(packageName = "com.other.app")
        val wrongAbi = otaManifest("1.3.0", abi = "x86_64")
        val valid = otaManifest("1.2.0", abi = "arm64-v8a,armeabi-v7a")
        val manifests = listOf(wrongTag, wrongPackage, wrongAbi, valid)
        val result = select(
            releases = listOf(release(wrongTag).copy(tagName = "v1.5.0+new-build")) + manifests.drop(1).map(::release),
            manifests = manifests
        ) { asset -> if (asset == release(wrongTag).assets.first()) wrongTag else null }
        assertTrue(result is ReleaseCheckResult.UpdateAvailable)
        assertEquals(valid, (result as ReleaseCheckResult.UpdateAvailable).candidate.manifest)
    }

    @Test
    fun skipsMissingAmbiguousAndWrongSizedAssets() = runBlocking {
        val noManifest = otaManifest("1.5.0")
        val noApk = otaManifest("1.4.0")
        val wrongSize = otaManifest("1.3.0")
        val ambiguous = otaManifest("1.2.0")
        val valid = otaManifest()
        val result = select(
            releases = listOf(
                release(noManifest).let { it.copy(assets = it.assets.drop(1)) },
                release(noApk).let { it.copy(assets = it.assets.take(1)) },
                release(wrongSize).let { it.copy(assets = listOf(it.assets[0], it.assets[1].copy(sizeBytes = 99))) },
                release(ambiguous).let { it.copy(assets = it.assets + it.assets[1]) },
                release(valid).let { it.copy(assets = it.assets.take(2)) }
            ),
            manifests = listOf(noManifest, noApk, wrongSize, ambiguous, valid)
        ) as ReleaseCheckResult.UpdateAvailable
        assertEquals(valid, result.candidate.manifest)
        assertEquals(null, result.candidate.checksumsAsset)
    }

    private suspend fun select(
        channel: UpdateChannel = UpdateChannel.STABLE,
        version: String = "1.0.0",
        manifests: List<UpdateManifest> = emptyList(),
        releases: List<GitHubReleaseInfo> = manifests.map(::release),
        overrideLoader: (GitHubReleaseAsset) -> UpdateManifest? = { null }
    ): ReleaseCheckResult {
        val byAsset = manifests.associateBy { release(it).assets.first() }
        return ReleaseSelector.select(
            channel, requireNotNull(SemVer.parse(version)), 10, OTA_TEST_PACKAGE, listOf("arm64-v8a"), releases
        ) { asset -> overrideLoader(asset) ?: byAsset[asset] }
    }
}

internal fun release(manifest: UpdateManifest): GitHubReleaseInfo {
    val releaseUrl = "https://github.com/hmy0901/YuaCallRecorder/releases"
    val assetsUrl = "$releaseUrl/download/${manifest.tag}"
    return GitHubReleaseInfo(
        manifest.tag, manifest.versionName, "", false, manifest.prerelease, null, "$releaseUrl/tag/${manifest.tag}",
        listOf(
            GitHubReleaseAsset("update-manifest.json", "$assetsUrl/update-manifest.json", 256),
            GitHubReleaseAsset(manifest.apkFileName, "$assetsUrl/${manifest.apkFileName}", manifest.apkSizeBytes),
            GitHubReleaseAsset("SHA256SUMS.txt", "$assetsUrl/SHA256SUMS.txt", 128)
        )
    )
}
