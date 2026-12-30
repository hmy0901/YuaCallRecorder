package com.hmy0901.yuacallrecorder.update

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import java.util.zip.ZipFile

object UpdateVerifier {
    enum class VerificationResult {
        VERIFIED,
        INVALID_DIGEST_OR_PIN,
        APK_UNREADABLE,
        SHA256_MISMATCH,
        PACKAGE_MISMATCH,
        VERSION_CODE_REJECTED,
        DEBUGGABLE_APK,
        SIGNER_MISMATCH,
        SIZE_MISMATCH,
        VERSION_NAME_MISMATCH,
        ABI_MISMATCH,
        INVALID_MANIFEST
    }

    data class ApkMetadata(
        val packageName: String?,
        val versionCode: Long,
        val versionName: String?,
        val nativeAbis: Set<String>,
        val signerCertificateDer: ByteArray?,
        val debuggable: Boolean
    )

    fun verifySha256(file: File, expectedSha256: String): Result<Boolean> = runCatching {
        val expected = decodeSha256(expectedSha256) ?: return@runCatching false
        MessageDigest.isEqual(sha256(file), expected)
    }

    fun verifySignerCertificate(certificateDer: ByteArray, pinnedSha256: String): Boolean {
        val pin = decodeSha256(pinnedSha256) ?: return false
        return matchesSigner(certificateDer, pin)
    }

    fun isPackageUpgrade(
        expectedPackageName: String,
        installedVersionCode: Long,
        archivePackageName: String?,
        archiveVersionCode: Long,
        expectedVersionCode: Long? = null
    ): Boolean =
        expectedPackageName.isNotBlank() &&
            archivePackageName == expectedPackageName &&
            installedVersionCode >= 0 &&
            archiveVersionCode > installedVersionCode &&
            (expectedVersionCode == null || archiveVersionCode == expectedVersionCode)

    /**
     * Verify a single APK staged in app-private storage. Keep the verified file immutable
     * until the system installer opens it. The pin comes from local trusted configuration.
     */
    fun verifyApk(
        context: Context,
        file: File,
        expectedSha256: String,
        pinnedSignerCertSha256: String,
        expectedVersionCode: Long? = null
    ): VerificationResult {
        val expected = decodeSha256(expectedSha256) ?: return VerificationResult.INVALID_DIGEST_OR_PIN
        val pin = decodeSha256(pinnedSignerCertSha256) ?: return VerificationResult.INVALID_DIGEST_OR_PIN
        return readableApk {
            if (!MessageDigest.isEqual(sha256(file), expected)) return VerificationResult.SHA256_MISMATCH
            val packageManager = context.packageManager
            val installed = readInstalled(packageManager, context.packageName)
            val archive = readArchive(packageManager, file) ?: return VerificationResult.APK_UNREADABLE
            if (archive.packageName != context.packageName) return VerificationResult.PACKAGE_MISMATCH
            if (!isPackageUpgrade(
                    context.packageName, installed.longVersionCode, archive.packageName,
                    archive.longVersionCode, expectedVersionCode
                )
            ) return VerificationResult.VERSION_CODE_REJECTED

            val appInfo = archive.applicationInfo ?: return VerificationResult.APK_UNREADABLE
            if ((appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                return VerificationResult.DEBUGGABLE_APK
            }
            if (!matchesSigner(signerCertificate(archive), pin) || !matchesSigner(signerCertificate(installed), pin)) {
                return VerificationResult.SIGNER_MISMATCH
            }
            VerificationResult.VERIFIED
        }
    }

    fun isAbiCompatible(manifestAbi: String, deviceAbis: List<String>): Boolean =
        manifestAbi == "universal" || parseNativeAbis(manifestAbi)?.any(deviceAbis::contains) == true

    /**
     * The caller supplies the signer pin from trusted local configuration and keeps the
     * app-private APK immutable until the system installer takes ownership.
     */
    fun verifyManifestAndApk(
        context: Context,
        file: File,
        manifest: UpdateManifest,
        pinnedSignerCertSha256: String,
        deviceAbis: List<String> = Build.SUPPORTED_ABIS.toList()
    ): VerificationResult {
        if (validatedManifestVersion(manifest) == null) return VerificationResult.INVALID_MANIFEST
        // Reject an untrusted manifest signer before reading the archive.
        val pin = decodeSha256(pinnedSignerCertSha256) ?: return VerificationResult.INVALID_DIGEST_OR_PIN
        if (!MessageDigest.isEqual(decodeSha256(manifest.signerCertSha256), pin)) {
            return VerificationResult.SIGNER_MISMATCH
        }
        return readableApk {
            val fileResult = verifyManifestFile(file, manifest)
            if (fileResult != VerificationResult.VERIFIED) return fileResult
            val manager = context.packageManager
            val installed = readInstalled(manager, context.packageName)
            val archive = readArchive(manager, file) ?: return VerificationResult.APK_UNREADABLE
            val appInfo = archive.applicationInfo ?: return VerificationResult.APK_UNREADABLE
            verifyMetadataMatch(
                manifest = manifest,
                expectedPackageName = context.packageName,
                installedVersionCode = installed.longVersionCode,
                installedVersionName = installed.versionName,
                deviceAbis = deviceAbis,
                pinnedSignerCertSha256 = pinnedSignerCertSha256,
                installedSignerCertificateDer = signerCertificate(installed),
                archive = ApkMetadata(
                    archive.packageName, archive.longVersionCode, archive.versionName,
                    readNativeAbis(file), signerCertificate(archive),
                    (appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
                )
            )
        }
    }

    fun verifyMetadataMatch(
        manifest: UpdateManifest,
        expectedPackageName: String,
        installedVersionCode: Long,
        deviceAbis: List<String>,
        pinnedSignerCertSha256: String,
        installedSignerCertificateDer: ByteArray?,
        archive: ApkMetadata,
        installedVersionName: String? = null
    ): VerificationResult {
        val version = validatedManifestVersion(manifest) ?: return VerificationResult.INVALID_MANIFEST
        val pin = decodeSha256(pinnedSignerCertSha256) ?: return VerificationResult.INVALID_DIGEST_OR_PIN
        if (manifest.packageName != expectedPackageName || archive.packageName != expectedPackageName) {
            return VerificationResult.PACKAGE_MISMATCH
        }
        if (!isPackageUpgrade(
                expectedPackageName, installedVersionCode, archive.packageName, archive.versionCode,
                manifest.versionCode
            )
        ) return VerificationResult.VERSION_CODE_REJECTED
        if (archive.versionName != manifest.versionName) return VerificationResult.VERSION_NAME_MISMATCH
        val installedVersion = installedVersionName?.let(SemVer::parse)
        if (installedVersion != null && version <= installedVersion) {
            return VerificationResult.VERSION_NAME_MISMATCH
        }
        if (archive.debuggable) return VerificationResult.DEBUGGABLE_APK
        if (!isAbiCompatible(manifest.abi, deviceAbis)) return VerificationResult.ABI_MISMATCH
        val declaredAbis = parseNativeAbis(manifest.abi)
        if ((declaredAbis != null && archive.nativeAbis != declaredAbis) ||
            (archive.nativeAbis.isNotEmpty() && archive.nativeAbis.none(deviceAbis::contains))
        ) return VerificationResult.ABI_MISMATCH

        if (!MessageDigest.isEqual(decodeSha256(manifest.signerCertSha256), pin) ||
            !matchesSigner(installedSignerCertificateDer, pin) || !matchesSigner(archive.signerCertificateDer, pin)
        ) return VerificationResult.SIGNER_MISMATCH
        return VerificationResult.VERIFIED
    }

    internal fun verifyManifestFile(file: File, manifest: UpdateManifest): VerificationResult = readableApk {
        val expected = decodeSha256(manifest.apkSha256) ?: return VerificationResult.INVALID_DIGEST_OR_PIN
        if (!Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) return VerificationResult.APK_UNREADABLE
        if (Files.size(file.toPath()) != manifest.apkSizeBytes) return VerificationResult.SIZE_MISMATCH
        if (MessageDigest.isEqual(sha256(file), expected)) VerificationResult.VERIFIED
        else VerificationResult.SHA256_MISMATCH
    }

    internal fun readNativeAbis(file: File): Set<String> = ZipFile(file).use { apk ->
        apk.entries().asSequence().mapNotNull { entry ->
            nativeLibraryPath.matchEntire(entry.name)?.groupValues?.get(1)
        }.toSet()
    }

    private inline fun readableApk(verify: () -> VerificationResult): VerificationResult =
        try {
            verify()
        } catch (_: IOException) {
            VerificationResult.APK_UNREADABLE
        } catch (_: PackageManager.NameNotFoundException) {
            VerificationResult.APK_UNREADABLE
        } catch (_: SecurityException) {
            VerificationResult.APK_UNREADABLE
        }

    private fun signerCertificate(info: PackageInfo): ByteArray? =
        info.signingInfo?.apkContentsSigners?.singleOrNull()?.toByteArray()

    private fun matchesSigner(certificateDer: ByteArray?, pin: ByteArray): Boolean =
        certificateDer != null && certificateDer.isNotEmpty() &&
            MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(certificateDer), pin)

    @Suppress("DEPRECATION")
    private fun readInstalled(manager: PackageManager, packageName: String): PackageInfo =
        if (Build.VERSION.SDK_INT >= 33) {
            manager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(signingFlags.toLong()))
        } else {
            manager.getPackageInfo(packageName, signingFlags)
        }

    @Suppress("DEPRECATION")
    private fun readArchive(manager: PackageManager, file: File): PackageInfo? =
        if (Build.VERSION.SDK_INT >= 33) {
            manager.getPackageArchiveInfo(file.absolutePath, PackageManager.PackageInfoFlags.of(signingFlags.toLong()))
        } else {
            manager.getPackageArchiveInfo(file.absolutePath, signingFlags)
        }

    internal fun sha256(file: File, checkCancellation: () -> Unit = {}): ByteArray {
        if (!Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) throw IOException("APK_UNREADABLE")
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                checkCancellation()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest()
    }

    internal fun decodeSha256(value: String): ByteArray? {
        if (!sha256HexPattern.matches(value)) return null
        return ByteArray(32) { index ->
            val start = index * 2
            ((value[start].digitToInt(16) shl 4) or value[start + 1].digitToInt(16)).toByte()
        }
    }

    private const val signingFlags = PackageManager.GET_SIGNING_CERTIFICATES
    private val nativeLibraryPath = Regex("lib/([^/]+)/[^/]+\\.so")
}
