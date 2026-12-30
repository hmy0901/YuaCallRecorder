package com.hmy0901.yuacallrecorder.update

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UpdateManifestParserTest {
    @Test
    fun parsesManifestWithLargeVersionCodeAndOptionalFields() {
        val manifest = otaManifest(
            version = "2.0.0-rc.10+build.1", versionCode = 3_000_000_000,
            abi = "arm64-v8a, x86_64", apkSize = MAX_APK_SIZE_BYTES
        ).copy(publishedAt = "2026-12-30T01:00:00Z", releaseNotes = "修正更新流程 [APK] / GitHub")
        assertEquals(manifest, UpdateManifestParser.parseManifest(manifest.toTestJson().toString()))
        assertEquals(otaManifest(), UpdateManifestParser.parseManifest(otaManifest().toTestJson().toString()))
    }

    @Test
    fun validatesTagVersionAndPrereleaseIncludingBuildMetadata() {
        val baseline = otaManifest(version = "1.1.0-beta.2+build.1")
        assertNotNull(UpdateManifestParser.parseManifest(baseline.copy(tag = baseline.versionName).toTestJson().toString()))
        for (manifest in listOf(
            baseline.copy(tag = "vv1.1.0-beta.2+build.1"),
            baseline.copy(versionName = "v1.1.0-beta.2+build.1"),
            baseline.copy(tag = "v1.1.0-beta.02+build.1", versionName = "1.1.0-beta.02+build.1"),
            baseline.copy(versionName = "1.1.0-beta.2+build.2"),
            baseline.copy(prerelease = false),
            otaManifest().copy(prerelease = true)
        )) {
            assertNull(manifest.toString(), UpdateManifestParser.parseManifest(manifest.toTestJson().toString()))
        }
    }

    @Test
    fun rejectsMissingFieldsWrongTypesAndOutOfRangeValues() {
        val invalidFields = listOf(
            "schemaVersion" to 2, "schemaVersion" to "1", "versionCode" to 0, "versionCode" to -1,
            "versionCode" to "42", "versionCode" to 1.5, "packageName" to " ",
            "prerelease" to "false", "apkSizeBytes" to 0, "apkSizeBytes" to (MAX_APK_SIZE_BYTES + 1),
            "apkSizeBytes" to "12", "apkSha256" to "A".repeat(64), "signerCertSha256" to "1".repeat(63),
            "apkSha256" to "g".repeat(64), "releaseNotes" to 42, "apkFileName" to JSONObject.NULL
        )
        for ((key, value) in invalidFields) {
            val json = otaManifest().toTestJson().put(key, value)
            assertNull(json.toString(), UpdateManifestParser.parseManifest(json.toString()))
        }
        val missing = otaManifest().toTestJson().apply { remove("apkSha256") }
        assertNull(UpdateManifestParser.parseManifest(missing.toString()))
        assertNull(UpdateManifestParser.parseManifest(otaManifest().toTestJson().toString() + "{}"))
        assertNull(UpdateManifestParser.parseManifest("{\"versionCode\":9223372036854775808}"))
    }

    @Test
    fun rejectsPathTraversalUnsafeCharactersAndNonApkExtensions() {
        for (name in listOf(
            "../test.apk", "a/../test.apk", "/root/test.apk", "C:\\test.apk", "a..b.apk",
            "x\n.apk", "x\u0000.apk", "x?.apk", "x y.apk", "x%2f.apk", "test.apk.zip", ".apk"
        )) {
            val json = otaManifest().copy(apkFileName = name).toTestJson().toString()
            assertNull(name, UpdateManifestParser.parseManifest(json))
        }
    }

    @Test
    fun acceptsOnlySupportedAbisAndWellFormedLists() {
        for (abi in listOf("universal", "arm64-v8a", "armeabi-v7a", "x86", "x86_64", "arm64-v8a,x86_64")) {
            val json = otaManifest(abi = abi).toTestJson().toString()
            assertEquals(abi, UpdateManifestParser.parseManifest(json)?.abi)
        }
        for (abi in listOf("", "mips", "arm64", "arm64-v8a,", "universal,arm64-v8a", "x86|x86_64", " x86 ")) {
            assertNull(abi, UpdateManifestParser.parseManifest(otaManifest(abi = abi).toTestJson().toString()))
        }
    }

    @Test
    fun parsesGitHubFieldsAndAssetsWithoutCoercingTypes() {
        val json = """
            [{
              "tag_name": "v2.0.0-beta.1", "name": null, "body": null, "draft": true,
              "prerelease": true, "published_at": null, "html_url": "https://github.com/example/releases/2",
              "assets": [
                {"name":"app.apk","size":3000000000,"browser_download_url":"https://github.com/example/app.apk"}
              ]
            }]
        """.trimIndent()
        assertEquals(
            listOf(GitHubReleaseInfo(
                "v2.0.0-beta.1", "", "", true, true, null, "https://github.com/example/releases/2",
                listOf(GitHubReleaseAsset("app.apk", "https://github.com/example/app.apk", 3_000_000_000))
            )),
            UpdateManifestParser.parseReleases(json)
        )
        assertEquals(emptyList<GitHubReleaseInfo>(), UpdateManifestParser.parseReleases("[]"))
        assertNull(UpdateManifestParser.parseReleases(json.replace("3000000000", "\"3000000000\"")))
        assertNull(UpdateManifestParser.parseReleases(json.replace("3000000000", "-1")))
        assertNull(UpdateManifestParser.parseReleases("{\"assets\":[]}"))
        assertNull(UpdateManifestParser.parseReleases("["))
    }

    @Test
    fun rejectsDeeplyNestedReleaseData() {
        assertNull(UpdateManifestParser.parseReleases("[".repeat(100) + "]".repeat(100)))
    }

    @Test
    fun parsesTextAndBinarySha256sumRecordsAndRejectsAmbiguity() {
        val first = "a".repeat(64)
        val second = "0".repeat(64)
        assertEquals(
            mapOf("app.apk" to first, "update-manifest.json" to second),
            UpdateManifestParser.parseChecksums("$first  app.apk\r\n\r\n$second *update-manifest.json\n")
        )
        for (text in listOf(
            "", "${first.uppercase()}  app.apk", "${first.drop(1)}  app.apk",
            "$first  app.apk\n$second  app.apk", "$first *", "$first  app\u0000.apk"
        )) {
            assertNull(text, UpdateManifestParser.parseChecksums(text))
        }
    }
}

internal const val OTA_TEST_PACKAGE = "com.hmy0901.yuacallrecorder"
internal const val OTA_TEST_APK_NAME = "YuaCallRecorder.apk"

internal fun otaManifest(
    version: String = "1.1.0",
    versionCode: Long = 42,
    abi: String = "universal",
    apkSize: Long = 3
): UpdateManifest = UpdateManifest(
    1, "v$version", version, versionCode, OTA_TEST_PACKAGE, abi,
    requireNotNull(SemVer.parse(version)).preRelease != null, null, OTA_TEST_APK_NAME, apkSize,
    "a".repeat(64), "b".repeat(64), null
)

internal fun UpdateManifest.toTestJson(): JSONObject = JSONObject()
    .put("schemaVersion", schemaVersion)
    .put("tag", tag)
    .put("versionName", versionName)
    .put("versionCode", versionCode)
    .put("packageName", packageName)
    .put("abi", abi)
    .put("prerelease", prerelease)
    .put("publishedAt", publishedAt ?: JSONObject.NULL)
    .put("apkFileName", apkFileName)
    .put("apkSizeBytes", apkSizeBytes)
    .put("apkSha256", apkSha256)
    .put("signerCertSha256", signerCertSha256)
    .put("releaseNotes", releaseNotes ?: JSONObject.NULL)
