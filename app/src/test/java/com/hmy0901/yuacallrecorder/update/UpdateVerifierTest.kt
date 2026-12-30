package com.hmy0901.yuacallrecorder.update

import com.hmy0901.yuacallrecorder.update.UpdateVerifier.VerificationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class UpdateVerifierTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val signer = byteArrayOf(1, 11, 22, 33)
    private val trustedPin = testSha256(signer)
    private val manifest = otaManifest().copy(signerCertSha256 = trustedPin)
    private val archive = UpdateVerifier.ApkMetadata(
        manifest.packageName, manifest.versionCode, manifest.versionName, emptySet(), signer, debuggable = false
    )

    @Test
    fun verifiesOnlyMatchingMetadataWithTrustedPinAndBothSigners() {
        assertEquals(VerificationResult.VERIFIED, verify())
        assertTrue(UpdateVerifier.verifySignerCertificate(signer, trustedPin))
        assertFalse(UpdateVerifier.verifySignerCertificate(byteArrayOf(), trustedPin))
        assertFalse(UpdateVerifier.verifySignerCertificate(signer, trustedPin.uppercase()))
    }

    @Test
    fun rejectsManifestSignerArchiveSignerAndInstalledSignerIndependently() {
        val differentSigner = byteArrayOf(99)
        val mismatchedManifest = manifest.copy(signerCertSha256 = testSha256(differentSigner))
        assertEquals(VerificationResult.SIGNER_MISMATCH, verify(manifest = mismatchedManifest))
        assertEquals(VerificationResult.SIGNER_MISMATCH, verify(archive = archive.copy(signerCertificateDer = differentSigner)))
        assertEquals(VerificationResult.SIGNER_MISMATCH, verify(installedSigner = differentSigner))
        assertEquals(VerificationResult.SIGNER_MISMATCH, verify(archive = archive.copy(signerCertificateDer = null)))
        assertEquals(VerificationResult.SIGNER_MISMATCH, verify(installedSigner = null))
        assertEquals(VerificationResult.INVALID_DIGEST_OR_PIN, verify(pin = "unconfigured"))
        assertEquals(
            VerificationResult.SIGNER_MISMATCH,
            verify(mismatchedManifest, archive.copy(signerCertificateDer = differentSigner), installedSigner = differentSigner)
        )
    }

    @Test
    fun rejectsManifestAndArchiveForOtherPackages() {
        assertEquals(VerificationResult.PACKAGE_MISMATCH, verify(manifest = manifest.copy(packageName = "other")))
        assertEquals(VerificationResult.PACKAGE_MISMATCH, verify(archive = archive.copy(packageName = "other")))
        assertFalse(UpdateVerifier.isPackageUpgrade(OTA_TEST_PACKAGE, 10, "other", manifest.versionCode))
    }

    @Test
    fun rejectsVersionMismatchesAndDowngrades() {
        assertEquals(VerificationResult.VERSION_NAME_MISMATCH, verify(archive = archive.copy(versionName = "1.0.9")))
        assertEquals(VerificationResult.VERSION_NAME_MISMATCH, verify(installedVersion = "2.0.0"))
        assertEquals(VerificationResult.VERSION_NAME_MISMATCH, verify(installedVersion = "1.1.0+other"))
        assertEquals(VerificationResult.VERSION_CODE_REJECTED, verify(installedCode = manifest.versionCode))
        assertEquals(VerificationResult.VERSION_CODE_REJECTED, verify(installedCode = manifest.versionCode + 1))
        assertEquals(VerificationResult.VERSION_CODE_REJECTED, verify(archive = archive.copy(versionCode = 99)))
    }

    @Test
    fun rejectsDebuggableArchives() {
        assertEquals(VerificationResult.DEBUGGABLE_APK, verify(archive = archive.copy(debuggable = true)))
    }

    @Test
    fun checksDeclaredAbiAgainstDeviceAndActualNativeLibraries() {
        assertTrue(UpdateVerifier.isAbiCompatible("universal", emptyList()))
        assertTrue(UpdateVerifier.isAbiCompatible("x86_64,arm64-v8a", listOf("arm64-v8a")))
        assertFalse(UpdateVerifier.isAbiCompatible("x86", listOf("x86_64")))
        assertFalse(UpdateVerifier.isAbiCompatible("universal,x86", listOf("x86")))

        val arm64Archive = archive.copy(nativeAbis = setOf("arm64-v8a"))
        val arm64Manifest = manifest.copy(abi = "arm64-v8a")
        assertEquals(VerificationResult.VERIFIED, verify(arm64Manifest, arm64Archive))
        assertEquals(VerificationResult.ABI_MISMATCH, verify(arm64Manifest, archive))
        assertEquals(VerificationResult.ABI_MISMATCH, verify(arm64Manifest, arm64Archive, device = listOf("x86_64")))

        val multiAbiArchive = archive.copy(nativeAbis = setOf("arm64-v8a", "x86_64"))
        assertEquals(VerificationResult.ABI_MISMATCH, verify(arm64Manifest, multiAbiArchive))
        assertEquals(VerificationResult.VERIFIED, verify(manifest.copy(abi = "x86_64,arm64-v8a"), multiAbiArchive))
        assertEquals(VerificationResult.VERIFIED, verify(manifest, multiAbiArchive))
        assertEquals(VerificationResult.ABI_MISMATCH, verify(manifest, archive.copy(nativeAbis = setOf("x86_64"))))
        assertEquals(VerificationResult.INVALID_MANIFEST, verify(manifest.copy(abi = "unknown"), arm64Archive))
    }

    @Test
    fun readsOnlyPackagedNativeLibrariesForAbiVerification() {
        val file = temp.newFile("test.apk")
        ZipOutputStream(file.outputStream()).use { zip ->
            for (entry in listOf(
                "AndroidManifest.xml", "assets/armeabi-v7a/libapp.so", "lib/x86/libapp.so.bak",
                "lib/arm64-v8a/libapp.so", "lib/arm64-v8a/libother.so", "lib/x86_64/libapp.so"
            )) {
                zip.putNextEntry(ZipEntry(entry))
                zip.write(byteArrayOf(1))
                zip.closeEntry()
            }
        }
        assertEquals(setOf("arm64-v8a", "x86_64"), UpdateVerifier.readNativeAbis(file))
    }

    @Test
    fun checksManifestSizeAndActualSha256AndRejectsSymbolicLinks() {
        val bytes = "abc".toByteArray()
        val file = temp.newFile("test.apk").apply { writeBytes(bytes) }
        val manifest = manifest.copy(apkSha256 = testSha256(bytes))
        assertEquals(VerificationResult.VERIFIED, UpdateVerifier.verifyManifestFile(file, manifest))
        assertEquals(VerificationResult.SIZE_MISMATCH, UpdateVerifier.verifyManifestFile(file, manifest.copy(apkSizeBytes = 2)))
        assertEquals(
            VerificationResult.SHA256_MISMATCH,
            UpdateVerifier.verifyManifestFile(file, manifest.copy(apkSha256 = testSha256("abd".toByteArray())))
        )
        assertTrue(UpdateVerifier.verifySha256(file, manifest.apkSha256).getOrThrow())

        val link = Files.createSymbolicLink(file.toPath().resolveSibling("link.apk"), file.toPath())
        assertEquals(VerificationResult.APK_UNREADABLE, UpdateVerifier.verifyManifestFile(link.toFile(), manifest))
        assertTrue(UpdateVerifier.verifySha256(link.toFile(), manifest.apkSha256).isFailure)
    }

    private fun verify(
        manifest: UpdateManifest = this.manifest,
        archive: UpdateVerifier.ApkMetadata = this.archive,
        installedCode: Long = 10,
        installedVersion: String = "1.0.0",
        installedSigner: ByteArray? = signer,
        pin: String = trustedPin,
        device: List<String> = listOf("arm64-v8a")
    ): VerificationResult = UpdateVerifier.verifyMetadataMatch(
        manifest, OTA_TEST_PACKAGE, installedCode, device, pin, installedSigner, archive, installedVersion
    )
}
