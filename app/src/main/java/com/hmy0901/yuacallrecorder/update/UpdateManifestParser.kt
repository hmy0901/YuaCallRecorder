package com.hmy0901.yuacallrecorder.update

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

object UpdateManifestParser {
    fun parseManifest(json: String): UpdateManifest? = parseJson<JSONObject, UpdateManifest>(json) { value ->
        val schemaVersion = value.requireLong("schemaVersion")
        require(schemaVersion == 1L)
        UpdateManifest(
            schemaVersion = schemaVersion.toInt(),
            tag = value.requireString("tag"),
            versionName = value.requireString("versionName"),
            versionCode = value.requireLong("versionCode"),
            packageName = value.requireString("packageName"),
            abi = value.requireString("abi"),
            prerelease = value.requireBoolean("prerelease"),
            publishedAt = value.optionalString("publishedAt"),
            apkFileName = value.requireString("apkFileName"),
            apkSizeBytes = value.requireLong("apkSizeBytes"),
            apkSha256 = value.requireString("apkSha256"),
            signerCertSha256 = value.requireString("signerCertSha256"),
            releaseNotes = value.optionalString("releaseNotes")
        ).also { require(validatedManifestVersion(it) != null) }
    }

    fun parseReleases(json: String): List<GitHubReleaseInfo>? =
        parseJson<JSONArray, List<GitHubReleaseInfo>>(json) { releases ->
            List(releases.length()) { index ->
                val release = releases.getJSONObject(index)
                val assets = release.getJSONArray("assets")
                GitHubReleaseInfo(
                    tagName = release.requireString("tag_name"),
                    name = release.optionalString("name").orEmpty(),
                    body = release.optionalString("body").orEmpty(),
                    draft = release.requireBoolean("draft"),
                    prerelease = release.requireBoolean("prerelease"),
                    publishedAt = release.optionalString("published_at"),
                    htmlUrl = release.requireString("html_url"),
                    assets = List(assets.length()) { assetIndex ->
                        val asset = assets.getJSONObject(assetIndex)
                        GitHubReleaseAsset(
                            name = asset.requireString("name"),
                            downloadUrl = asset.requireString("browser_download_url"),
                            sizeBytes = asset.requireLong("size").also { require(it >= 0) }
                        )
                    }
                )
            }
        }

    fun parseChecksums(text: String): Map<String, String>? {
        val checksums = mutableMapOf<String, String>()
        for (line in text.lineSequence().filterNot(String::isBlank)) {
            val match = checksumLine.matchEntire(line) ?: return null
            val (digest, markedName) = match.destructured
            val name = markedName.removePrefix("*")
            if (name.isBlank() || name.any(Char::isISOControl) || checksums.put(name, digest) != null) {
                return null
            }
        }
        return checksums.takeIf { it.isNotEmpty() }
    }

    private inline fun <reified T, R> parseJson(json: String, read: (T) -> R): R? = try {
        require(hasBoundedJsonNesting(json))
        val tokener = JSONTokener(json.trim(' ', '\t', '\n', '\r'))
        val value = tokener.nextValue() as? T
        if (value == null || tokener.more()) null else read(value)
    } catch (_: JSONException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    // Android's JSONTokener parses nested objects recursively.
    private fun hasBoundedJsonNesting(json: String): Boolean {
        var depth = 0
        var inString = false
        var escaped = false
        for (character in json) {
            if (inString) {
                when {
                    character < ' ' -> return false
                    escaped -> escaped = false
                    character == '\\' -> escaped = true
                    character == '"' -> inString = false
                }
            } else {
                when (character) {
                    '"' -> inString = true
                    '{', '[' -> if (++depth > 64) return false
                    '}', ']' -> if (--depth < 0) return false
                    '/', '#', '\'' -> return false
                }
            }
        }
        return depth == 0 && !inString
    }

    private fun JSONObject.requireString(key: String): String =
        get(key) as? String ?: throw JSONException("$key must be a string")

    private fun JSONObject.optionalString(key: String): String? =
        if (isNull(key)) null else requireString(key)

    private fun JSONObject.requireBoolean(key: String): Boolean =
        get(key) as? Boolean ?: throw JSONException("$key must be a boolean")

    private fun JSONObject.requireLong(key: String): Long = when (val value = get(key)) {
        is Int -> value.toLong()
        is Long -> value
        else -> throw JSONException("$key must be a signed 64-bit integer")
    }

    private val checksumLine = Regex("([0-9a-f]{64})[ \\t]+(.+)")
}

internal fun validatedManifestVersion(manifest: UpdateManifest): SemVer? =
    SemVer.parse(manifest.tag)?.takeIf { version ->
        manifest.schemaVersion == 1 &&
            manifest.versionName == version.toString() &&
            manifest.prerelease == (version.preRelease != null) &&
            manifest.versionCode > 0 &&
            manifest.packageName.isNotBlank() &&
            (manifest.abi == "universal" || parseNativeAbis(manifest.abi) != null) &&
            isSafeApkFileName(manifest.apkFileName) &&
            manifest.apkSizeBytes in 1..MAX_APK_SIZE_BYTES &&
            sha256HexPattern.matches(manifest.apkSha256) &&
            sha256HexPattern.matches(manifest.signerCertSha256)
    }

internal fun isSafeApkFileName(name: String): Boolean =
    ".." !in name && apkFileNamePattern.matches(name)

internal fun parseNativeAbis(abi: String): Set<String>? {
    if (abi != abi.trim()) return null
    val abis = abi.split(',').map(String::trim).toSet()
    return abis.takeIf { supportedNativeAbis.containsAll(it) }
}

private val apkFileNamePattern = Regex("[A-Za-z0-9._-]+\\.apk")
private val supportedNativeAbis = setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
