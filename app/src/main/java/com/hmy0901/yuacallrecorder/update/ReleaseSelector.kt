package com.hmy0901.yuacallrecorder.update

object ReleaseSelector {
    suspend fun select(
        channel: UpdateChannel,
        currentVersion: SemVer,
        currentVersionCode: Long,
        expectedPackageName: String,
        supportedAbis: List<String>,
        releases: List<GitHubReleaseInfo>,
        manifestLoader: suspend (GitHubReleaseAsset) -> UpdateManifest?
    ): ReleaseCheckResult {
        val channelReleases = releases.mapNotNull { release ->
            if (release.draft) return@mapNotNull null
            val version = SemVer.parse(release.tagName) ?: return@mapNotNull null
            if (release.prerelease != (version.preRelease != null)) return@mapNotNull null
            if (channel == UpdateChannel.STABLE && release.prerelease) return@mapNotNull null
            version to release
        }.sortedWith(compareByDescending<Pair<SemVer, GitHubReleaseInfo>> { it.first }
            .thenBy { it.second.tagName })

        for ((version, release) in channelReleases) {
            if (version <= currentVersion) break
            val manifestAsset = release.assets.singleOrNull { it.name == "update-manifest.json" } ?: continue
            val manifest = manifestLoader(manifestAsset) ?: continue
            if (manifest.tag != release.tagName || validatedManifestVersion(manifest) == null ||
                manifest.packageName != expectedPackageName || manifest.versionCode <= currentVersionCode ||
                !UpdateVerifier.isAbiCompatible(manifest.abi, supportedAbis)
            ) continue

            val apk = release.assets.singleOrNull { it.name == manifest.apkFileName } ?: continue
            if (apk.sizeBytes != manifest.apkSizeBytes) continue
            val checksums = release.assets.singleOrNull { it.name == "SHA256SUMS.txt" }
            return ReleaseCheckResult.UpdateAvailable(
                UpdateCandidate(release, version, manifest, apk, manifestAsset, checksums)
            )
        }
        return ReleaseCheckResult.UpToDate(
            channel,
            noStableReleaseYet = channel == UpdateChannel.STABLE && channelReleases.isEmpty()
        )
    }
}
