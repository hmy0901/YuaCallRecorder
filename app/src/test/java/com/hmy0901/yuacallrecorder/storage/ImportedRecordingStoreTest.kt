package com.hmy0901.yuacallrecorder.storage

import com.hmy0901.yuacallrecorder.model.ImportedAudioRecord
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImportedRecordingStoreTest {
    @get:Rule val temporaryFolder = TemporaryFolder()
    private lateinit var baseDir: File
    private lateinit var store: ImportedRecordingStore

    @Before
    fun setUp() {
        baseDir = File(temporaryFolder.root, "imports")
        store = ImportedRecordingStore(baseDir)
    }

    @Test
    fun savesAndResolvesPrivateImport() {
        val record = newRecord()
        val audio = createAudio(record)
        store.saveImport(record).getOrThrow()

        assertEquals(listOf(record), ImportedRecordingStore(baseDir).listImports())
        assertEquals(audio, store.resolveAudioFile(record.importId))
        assertTrue(File(audio.parentFile, "import.json").isFile)
        assertFalse(File(audio.parentFile, "import.json.tmp").exists())
    }

    @Test
    fun sortsByInstantFromNewestToOldestIncludingFractionalSeconds() {
        val older = newRecord(importedAtUtc = "2026-12-30T10:00:00Z")
        val newer = newRecord(importedAtUtc = "2026-12-30T10:00:00.125Z")
        val newest = newRecord(importedAtUtc = "2026-12-30T10:00:01Z")
        for (record in listOf(newer, older, newest)) save(record)

        assertEquals(listOf(newest, newer, older), store.listImports())
    }

    @Test
    fun renamesOnlyTitleAndPreservesAudioAndImportTime() {
        val record = newRecord()
        val audio = save(record)
        assertTrue(store.renameImport(record.importId, "  新標題  ").getOrThrow())
        assertEquals(listOf(record.copy(displayTitle = "新標題")), store.listImports())
        assertEquals("aac fixture", audio.readText())
        assertFalse(File(audio.parentFile, "import.json.tmp").exists())
    }

    @Test
    fun failedRenameKeepsCommittedMetadata() {
        val record = newRecord()
        val audio = save(record)
        val blockedTemp = File(audio.parentFile, "import.json.tmp")
        assertTrue(blockedTemp.mkdir())
        File(blockedTemp, "child").writeText("block the atomic write")

        assertTrue(store.renameImport(record.importId, "新標題").isFailure)
        assertEquals(listOf(record), store.listImports())
        assertEquals(audio, store.resolveAudioFile(record.importId))
    }

    @Test
    fun deletesRecordingAndItsDirectoryAndReportsMissingImports() {
        val record = newRecord()
        val audio = save(record)
        assertTrue(store.deleteImport(record.importId).getOrThrow())
        assertFalse(requireNotNull(audio.parentFile).exists())
        assertNull(store.resolveAudioFile(record.importId))
        assertTrue(store.listImports().isEmpty())
        assertFalse(store.deleteImport(record.importId).getOrThrow())
        assertFalse(store.renameImport(record.importId, "不存在").getOrThrow())
    }

    @Test
    fun failedDeleteLeavesImportDirectoryAndMetadataInPlace() {
        val record = newRecord()
        val audio = save(record)
        Files.delete(audio.toPath())
        assertTrue(audio.mkdir())
        File(audio, "child").writeText("invalid audio entry")

        assertTrue(store.deleteImport(record.importId).isFailure)
        assertTrue(File(audio.parentFile, "import.json").isFile)
        assertTrue(File(audio, "child").isFile)
    }

    @Test
    fun writesAndReadsOnlyTheMixedTrackSourceLabel() {
        val record = newRecord().copy(sourceLabel = "Level 1")
        val audio = save(record)
        val metadata = File(audio.parentFile, "import.json")
        val json = JSONObject(metadata.readText())
        assertEquals("三星錄影匯入／混合音軌", json.getString("sourceLabel"))

        metadata.writeText(json.put("sourceLabel", "偽造來源").toString())
        assertEquals("三星錄影匯入／混合音軌", store.listImports().single().sourceLabel)
        assertTrue(store.renameImport(record.importId, "改名").getOrThrow())
        assertEquals("三星錄影匯入／混合音軌", JSONObject(metadata.readText()).getString("sourceLabel"))
    }

    @Test
    fun rejectsInvalidUuidAndTraversalInIdOrStoredFileName() {
        val record = newRecord()
        val audio = save(record)
        val relativeEscape = "../imports/${record.importId}"
        for (invalidId in listOf(relativeEscape, requireNotNull(audio.parentFile).absolutePath, "1-1-1-1-1")) {
            assertNull(store.resolveAudioFile(invalidId))
            assertTrue(store.deleteImport(invalidId).isFailure)
            assertTrue(store.renameImport(invalidId, "壞標題").isFailure)
            assertTrue(store.saveImport(record.copy(importId = invalidId)).isFailure)
        }
        assertTrue(store.saveImport(record.copy(fileName = "../outside.m4a")).isFailure)

        val metadata = File(audio.parentFile, "import.json")
        val json = JSONObject(metadata.readText())
        metadata.writeText(json.put("fileName", "../outside.m4a").toString())
        assertNull(store.resolveAudioFile(record.importId))
        assertTrue(store.listImports().isEmpty())
        assertEquals("aac fixture", audio.readText())
    }

    @Test
    fun rejectsSymlinkedImportDirectoriesAndAudioFiles() {
        val record = newRecord()
        val audio = save(record)
        val directoryLinkId = UUID.randomUUID().toString()
        Files.createSymbolicLink(File(baseDir, directoryLinkId).toPath(), requireNotNull(audio.parentFile).toPath())
        assertNull(store.resolveAudioFile(directoryLinkId))
        assertTrue(store.deleteImport(directoryLinkId).isFailure)

        val external = temporaryFolder.newFile("outside.m4a").apply { writeText("outside") }
        Files.delete(audio.toPath())
        Files.createSymbolicLink(audio.toPath(), external.toPath())
        assertNull(store.resolveAudioFile(record.importId))
        assertTrue(store.deleteImport(record.importId).isFailure)
        assertEquals("outside", external.readText())
    }

    @Test
    fun cleanupRemovesAbandonedStagingAndKeepsActiveAndPublishedImports() {
        val record = newRecord()
        val audio = save(record)
        val orphan = File(baseDir, ".inprogress-${UUID.randomUUID()}")
        assertTrue(orphan.mkdir())
        File(orphan, "imported.m4a.part").writeText("unfinished")
        File(orphan, "source.mp4").writeText("temporary input")
        val external = temporaryFolder.newFile("keep.mp4")
        Files.createSymbolicLink(File(orphan, "link.mp4").toPath(), external.toPath())

        store.withStagingDirectory { active, _ ->
            File(active, "source.mp4").writeText("active input")
            assertEquals(1, ImportedRecordingStore(baseDir).cleanupOrphanedStagingDirs().getOrThrow())
            assertTrue(active.isDirectory)
            assertFalse(orphan.exists())
            assertTrue(external.isFile)
            assertEquals(audio, store.resolveAudioFile(record.importId))
        }
        assertEquals(0, store.cleanupOrphanedStagingDirs().getOrThrow())
        assertEquals(listOf(record), store.listImports())
    }

    @Test
    fun publishesVerifiedPartAndMetadataTogether() {
        val record = store.withStagingDirectory { staging, id ->
            val record = newRecord().copy(importId = id)
            File(staging, "imported.m4a.part").writeText("verified fixture")
            assertTrue(store.listImports().isEmpty())
            store.publishImport(record) {
                assertTrue(store.listImports().isEmpty())
                assertNull(store.resolveAudioFile(id))
            }
            assertFalse(staging.exists())
            record
        }

        assertEquals(listOf(record), store.listImports())
        assertEquals("verified fixture", store.resolveAudioFile(record.importId)?.readText())
    }

    @Test
    fun abortedPublicationCleansStagingAndLeavesNoImport() {
        assertThrows(IOException::class.java) {
            store.withStagingDirectory { staging, id ->
                File(staging, "imported.m4a.part").writeText("verified fixture")
                store.publishImport(newRecord().copy(importId = id)) { throw IOException("cancelled") }
            }
        }

        assertTrue(store.listImports().isEmpty())
        assertEquals(emptyList<File>(), baseDir.listFiles()?.toList())
    }

    private fun newRecord(importedAtUtc: String = "2026-12-30T10:00:00Z") = ImportedAudioRecord(
        importId = UUID.randomUUID().toString(),
        displayTitle = "錄影音軌",
        fileName = "imported.m4a",
        originalTrackIndex = 1,
        mimeType = "audio/mp4a-latm",
        sampleRateHz = 48_000,
        channels = 2,
        durationMs = 100,
        sizeBytes = 11,
        sha256 = "ab".repeat(32),
        importedAtUtc = importedAtUtc
    )

    private fun createAudio(record: ImportedAudioRecord): File {
        val directory = File(baseDir, record.importId)
        assertTrue(directory.mkdirs())
        return File(directory, record.fileName).apply { writeText("aac fixture") }
    }

    private fun save(record: ImportedAudioRecord): File {
        val audio = createAudio(record)
        store.saveImport(record).getOrThrow()
        return audio
    }
}
