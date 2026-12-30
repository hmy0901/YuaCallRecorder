package com.hmy0901.yuacallrecorder.storage

import com.hmy0901.yuacallrecorder.model.CaptureMode
import com.hmy0901.yuacallrecorder.model.DiagnosticEvent
import com.hmy0901.yuacallrecorder.model.RecordingFileStatus
import com.hmy0901.yuacallrecorder.model.RecordingSessionManifest
import com.hmy0901.yuacallrecorder.model.TerminationReason
import com.hmy0901.yuacallrecorder.model.TrackId
import com.hmy0901.yuacallrecorder.model.TrackManifest
import com.hmy0901.yuacallrecorder.model.TrackMetrics
import com.hmy0901.yuacallrecorder.model.TrackSignalStatus
import com.hmy0901.yuacallrecorder.model.VerificationLevel
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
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

class RecordingRepositoryTest {
    @get:Rule val temporaryFolder = TemporaryFolder()
    private lateinit var baseDir: File
    private lateinit var repository: RecordingRepository

    @Before
    fun setUp() {
        baseDir = File(temporaryFolder.root, "recordings")
        repository = RecordingRepository(baseDir)
    }

    @Test
    fun roundTripsSchemaTwoWithIndependentStatusAndMetricsFields() {
        val manifest = session()
        repository.writeManifest(manifest).getOrThrow()

        val file = File(baseDir, "${manifest.sessionId}/manifest.json")
        val json = JSONObject(file.readText())
        val mic = json.getJSONArray("tracks").getJSONObject(0)
        val playback = json.getJSONArray("tracks").getJSONObject(1)
        assertEquals(2, json.getInt("schemaVersion"))
        assertEquals("partial", json.getString("fileStatus"))
        assertEquals("level_2_local_only", json.getString("verificationLevel"))
        assertEquals("USER_STOPPED", json.getString("terminationReason"))
        assertEquals("DUAL_DIAGNOSTIC", json.getString("captureMode"))
        assertEquals("MIC", mic.getString("id"))
        assertEquals("mic.wav", mic.getString("fileName"))
        assertEquals("complete", mic.getString("fileStatus"))
        assertEquals("active_signal", mic.getString("signalStatus"))
        assertTrue(mic.getJSONObject("metrics").getBoolean("clientSilencedSeen"))
        assertEquals("failed", playback.getString("fileStatus"))
        assertEquals("api_rejected", playback.getString("signalStatus"))
        assertTrue(playback.isNull("fileName"))
        assertEquals(manifest, repository.loadManifest(manifest.sessionId))
        assertFalse(File(file.parentFile, "manifest.json.tmp").exists())
    }

    @Test
    fun listsOnlyReadablePublishedSessionsInChronologicalOrder() {
        val older = session("2026-12-30T10:00:00Z")
        val newer = session("2026-12-30T10:00:00.125Z")
        val staged = session("2026-12-30T10:00:01Z")
        val corrupt = session("2026-12-30T10:00:02Z")
        assertTrue(repository.listSessions().isEmpty())
        repository.writeManifest(older).getOrThrow()
        repository.writeManifest(newer).getOrThrow()
        repository.writeManifest(staged, inProgress = true).getOrThrow()
        repository.writeManifest(corrupt).getOrThrow()
        File(baseDir, "${corrupt.sessionId}/manifest.json").writeText("{")
        val wav = File(baseDir, "${newer.sessionId}/mic.wav")
        writeWav(wav)

        val list = repository.listSessions()
        assertEquals(listOf(newer.sessionId, older.sessionId), list.map { it.sessionId })
        assertTrue(list.first().hasMicTrack)
        assertFalse(list.first().hasPlaybackTrack)
        assertEquals(wav.length(), list.first().totalBytes)
        assertFalse(list.last().hasMicTrack)
        assertNull(repository.loadManifest(staged.sessionId))
        assertThrows(IOException::class.java) { repository.loadManifest(corrupt.sessionId) }
    }

    @Test
    fun renameChangesOnlyTitleAndLeavesPriorRevisionWhenReplacementFails() {
        val manifest = session()
        repository.writeManifest(manifest).getOrThrow()
        val directory = File(baseDir, manifest.sessionId)
        val wav = File(directory, "mic.wav")
        writeWav(wav)
        val originalAudio = wav.readBytes().toList()

        assertTrue(repository.renameSession(manifest.sessionId, "自訂錄音標題").getOrThrow())
        val renamed = manifest.copy(displayTitle = "自訂錄音標題")
        assertEquals(renamed, repository.loadManifest(manifest.sessionId))
        assertEquals(listOf(manifest.sessionId), baseDir.list()!!.toList())
        assertEquals(originalAudio, wav.readBytes().toList())
        assertFalse(repository.renameSession(UUID.randomUUID().toString(), "未找到").getOrThrow())
        assertTrue(repository.renameSession(manifest.sessionId, " ").isFailure)

        val obstructedTemp = File(directory, "manifest.json.tmp")
        assertTrue(obstructedTemp.mkdir())
        File(obstructedTemp, "obstruction").writeText("x")
        assertTrue(repository.renameSession(manifest.sessionId, "寫入失敗").isFailure)
        assertEquals(renamed, repository.loadManifest(manifest.sessionId))
    }

    @Test
    fun deleteIsRecursiveAndRejectsInvalidIdsAndStagingDirectories() {
        val manifest = session()
        repository.writeManifest(manifest).getOrThrow()
        val directory = File(baseDir, manifest.sessionId)
        val nested = File(directory, "nested")
        assertTrue(nested.mkdir())
        File(nested, "nested-file").writeText("test")

        val stage = session()
        repository.writeManifest(stage, inProgress = true).getOrThrow()
        val stageDirectory = File(baseDir, ".inprogress-${stage.sessionId}")
        assertTrue(repository.deleteSession("../recordings").isFailure)
        assertTrue(repository.deleteSession(stageDirectory.name).isFailure)
        assertFalse(repository.deleteSession(stage.sessionId).getOrThrow())
        assertTrue(stageDirectory.isDirectory)
        assertTrue(repository.deleteSession(manifest.sessionId).getOrThrow())
        assertFalse(directory.exists())
        assertFalse(repository.deleteSession(manifest.sessionId).getOrThrow())
    }

    @Test
    fun deleteRefusesSymlinkSessionAndNeverFollowsNestedSymlink() {
        val target = temporaryFolder.newFolder("outside-recordings")
        val sentinel = File(target, "keep.txt").apply { writeText("keep") }
        val manifest = session()
        repository.writeManifest(manifest).getOrThrow()
        val sessionLink = File(baseDir, UUID.randomUUID().toString())
        Files.createSymbolicLink(sessionLink.toPath(), target.toPath())
        Files.createSymbolicLink(File(baseDir, "${manifest.sessionId}/link").toPath(), target.toPath())

        assertTrue(repository.deleteSession(sessionLink.name).isFailure)
        assertTrue(repository.deleteSession(manifest.sessionId).getOrThrow())
        assertTrue(sentinel.isFile)
    }

    @Test
    fun recoveryDowngradesPreviouslyCompleteManifestAndKeepsFinalizedAudio() {
        val manifest = session().copy(
            fileStatus = RecordingFileStatus.COMPLETE,
            tracks = session().tracks.take(1)
        )
        repository.writeManifest(manifest, inProgress = true).getOrThrow()
        val stageDirectory = File(baseDir, ".inprogress-${manifest.sessionId}")
        val wav = File(stageDirectory, "mic.wav")
        writeWav(wav)
        val audio = wav.readBytes().toList()

        val recovered = repository.recoverOrphanedSessions().getOrThrow().single()
        assertEquals(RecordingFileStatus.PARTIAL, recovered.fileStatus)
        assertEquals(TerminationReason.PROCESS_RECOVERED, recovered.terminationReason)
        assertEquals(VerificationLevel.UNKNOWN_NEEDS_HEADSET_CHECK, recovered.verificationLevel)
        assertEquals(RecordingFileStatus.PARTIAL, recovered.tracks.single().fileStatus)
        assertEquals(manifest.tracks.single().metrics, recovered.tracks.single().metrics)
        assertEquals(recovered, repository.loadManifest(manifest.sessionId))
        assertEquals(audio, File(baseDir, "${manifest.sessionId}/mic.wav").readBytes().toList())
        assertFalse(stageDirectory.exists())
        assertTrue(repository.recoverOrphanedSessions().getOrThrow().isEmpty())
    }

    @Test
    fun recoveryUsesFinalizedWavWithoutManifestAndRetainsUnusableFilesAsFailed() {
        val finalizedId = UUID.randomUUID().toString()
        val finalized = File(baseDir, ".inprogress-$finalizedId").apply { assertTrue(mkdirs()) }
        writeWav(File(finalized, "playback.wav"))
        File(finalized, "manifest.json").writeText("{")
        val failedId = UUID.randomUUID().toString()
        val failed = File(baseDir, ".inprogress-$failedId").apply { assertTrue(mkdir()) }
        writeWav(File(failed, "mic.wav.part"))
        File(failed, "mic.wav").writeText("invalid header")

        val recovered = repository.recoverOrphanedSessions().getOrThrow().associateBy { it.sessionId }
        val partial = recovered.getValue(finalizedId)
        assertEquals(RecordingFileStatus.PARTIAL, partial.fileStatus)
        assertEquals(CaptureMode.PLAYBACK_ONLY, partial.captureMode)
        assertEquals(TrackSignalStatus.UNAVAILABLE, partial.tracks.single().signalStatus)
        assertEquals(16_000, partial.tracks.single().sampleRateHz)
        assertEquals(1L, partial.durationMs)
        val unusable = recovered.getValue(failedId)
        assertEquals(RecordingFileStatus.FAILED, unusable.fileStatus)
        assertEquals(TerminationReason.PROCESS_RECOVERED, unusable.terminationReason)
        assertTrue(unusable.tracks.isEmpty())
        assertTrue(File(baseDir, "$failedId/mic.wav.part").exists())
        assertFalse(repository.listSessions().first { it.sessionId == failedId }.hasMicTrack)
    }

    @Test
    fun recoveryDoesNotOverwritePublishedSessionWithSameUuid() {
        val manifest = session()
        repository.writeManifest(manifest).getOrThrow()
        repository.writeManifest(manifest.copy(displayTitle = "staged"), inProgress = true).getOrThrow()
        val recoverable = session()
        repository.writeManifest(recoverable, inProgress = true).getOrThrow()

        assertTrue(repository.recoverOrphanedSessions().isFailure)
        assertEquals(manifest, repository.loadManifest(manifest.sessionId))
        assertTrue(File(baseDir, ".inprogress-${manifest.sessionId}/manifest.json").isFile)
        assertEquals(RecordingFileStatus.FAILED, repository.loadManifest(recoverable.sessionId)?.fileStatus)
    }

    private fun session(start: String = "2026-12-30T10:00:00Z") = RecordingSessionManifest(
        sessionId = UUID.randomUUID().toString(),
        displayTitle = "錄音診斷",
        appVersion = "0.1.0-alpha.1",
        buildType = "debug",
        captureMode = CaptureMode.DUAL_DIAGNOSTIC,
        fileStatus = RecordingFileStatus.PARTIAL,
        verificationLevel = VerificationLevel.LEVEL_2_LOCAL_ONLY,
        terminationReason = TerminationReason.USER_STOPPED,
        startedAtUtc = start,
        endedAtUtc = "2026-12-30T10:00:02Z",
        durationMs = 1000L,
        audioModeObserved = 3,
        communicationDeviceType = 8,
        headsetIsolatedDeclared = true,
        remotePeerConfirmedHeardLocal = true,
        ruleId = UUID.randomUUID().toString(),
        failureCode = "PLAYBACK_CAPTURE_UNAVAILABLE",
        tracks = listOf(
            TrackManifest(
                id = TrackId.MIC,
                fileName = "mic.wav",
                source = "MIC",
                sampleRateHz = 16_000,
                channels = 1,
                startOffsetMs = 24L,
                dataBytes = 32L,
                durationMs = 1L,
                fileStatus = RecordingFileStatus.COMPLETE,
                signalStatus = TrackSignalStatus.ACTIVE_SIGNAL,
                sha256 = "a".repeat(64),
                metrics = TrackMetrics(
                    sampleCount = 16L,
                    rmsDbfs = -24.1,
                    peakDbfs = -6.0,
                    maxAbsSample = 18_228,
                    zeroSampleRatio = 0.12,
                    allZeroFrameRatio = 0.13,
                    maxConsecutiveZeroMs = 1L,
                    digitalSilenceFloorRatio = 0.2,
                    clientSilencedSeen = true,
                    clientSilencedEverTrue = true
                )
            ),
            TrackManifest(
                id = TrackId.PLAYBACK,
                fileName = null,
                source = "AudioPlaybackCapture",
                sampleRateHz = 48_000,
                channels = 2,
                fileStatus = RecordingFileStatus.FAILED,
                signalStatus = TrackSignalStatus.API_REJECTED,
                errorCode = "PLAYBACK_CAPTURE_UNAVAILABLE"
            )
        ),
        events = listOf(DiagnosticEvent(5L, "TRACK_STARTED", "MIC"))
    )

    private fun writeWav(file: File) {
        val dataBytes = 32
        val wav = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        wav.put("RIFF".toByteArray()).putInt(36 + dataBytes)
        wav.put("WAVEfmt ".toByteArray()).putInt(16)
        wav.putShort(1).putShort(1).putInt(16_000).putInt(32_000)
        wav.putShort(2).putShort(16)
        wav.put("data".toByteArray()).putInt(dataBytes)
        file.writeBytes(wav.array())
    }
}
