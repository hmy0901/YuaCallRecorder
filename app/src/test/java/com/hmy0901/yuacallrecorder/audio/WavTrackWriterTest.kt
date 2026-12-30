package com.hmy0901.yuacallrecorder.audio

import com.hmy0901.yuacallrecorder.model.RecordingFileStatus
import com.hmy0901.yuacallrecorder.model.TerminationReason
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

class WavTrackWriterTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun writeAndFinalize_producesValidRiffHeaderAndExactSha256() {
        val dir = tempFolder.newFolder("wav_basic")
        val target = File(dir, "mic.wav")
        val sampleRate = 16_000
        val channels = 2
        val writer = WavTrackWriter(
            targetFile = target,
            sampleRateHz = sampleRate,
            channels = channels,
            availableSpaceProvider = { 512L * 1024L * 1024L }
        )

        assertTrue(writer.open() is WavTrackWriter.OpenResult.Success)
        assertTrue(writer.partFile.exists())
        assertFalse(target.exists())

        // 100 ms of 16 kHz stereo PCM16 = 1600 frames = 3200 samples = 6400 bytes
        val samples = ShortArray(3_200) { i -> ((i * 13) % 20_000 - 10_000).toShort() }
        val writeRes = writer.writePcm16(samples)
        assertTrue(writeRes is WavTrackWriter.WriteResult.Success)
        assertEquals(6_400L, (writeRes as WavTrackWriter.WriteResult.Success).totalDataBytes)

        val result = writer.finalize()
        assertEquals(RecordingFileStatus.COMPLETE, result.fileStatus)
        assertEquals(target, result.outputFile)
        assertEquals(6_400L, result.dataBytes)
        assertEquals(100L, result.durationMs)
        assertNull(result.errorCode)

        // Atomic rename completed: .wav exists, .wav.part gone
        assertTrue(target.exists())
        assertFalse(writer.partFile.exists())
        assertEquals(44L + 6_400L, target.length())

        // Verify SHA-256 is lowercase 64-hex and matches exact on-disk WAV bytes
        val sha256 = result.sha256
        assertNotNull(sha256)
        assertTrue(sha256!!.matches(Regex("^[0-9a-f]{64}$")))
        assertEquals(sha256OfBytes(target.readBytes()), sha256)

        // Verify every RIFF/WAVE header field
        val raw = target.readBytes()
        val header = ByteBuffer.wrap(raw, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(raw, 0, 4, Charsets.US_ASCII))
        assertEquals(36 + 6_400, header.getInt(4))
        assertEquals("WAVE", String(raw, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(raw, 12, 4, Charsets.US_ASCII))
        assertEquals(16, header.getInt(16)) // PCM fmt chunk size
        assertEquals(1.toShort(), header.getShort(20)) // AudioFormat = PCM
        assertEquals(channels.toShort(), header.getShort(22))
        assertEquals(sampleRate, header.getInt(24))
        assertEquals(sampleRate * channels * 2, header.getInt(28)) // byteRate = 64000
        assertEquals((channels * 2).toShort(), header.getShort(32)) // blockAlign = 4
        assertEquals(16.toShort(), header.getShort(34)) // bitsPerSample
        assertEquals("data", String(raw, 36, 4, Charsets.US_ASCII))
        assertEquals(6_400, header.getInt(40))

        // Verify PCM16 LE payload matches written samples
        val payloadBuf = ByteBuffer.wrap(raw, 44, 6_400).order(ByteOrder.LITTLE_ENDIAN)
        val decoded = ShortArray(samples.size) { payloadBuf.short }
        assertArrayEquals(samples, decoded)
    }

    @Test
    fun open_rejectsStartWhenAvailableSpaceBelow64MiBPlus60Seconds() {
        val dir = tempFolder.newFolder("wav_low_space_start")
        val target = File(dir, "mic.wav")
        val sampleRate = 48_000
        val channels = 1
        val expectedMinimum = (64L * 1024L * 1024L) + (48_000L * 2L * 60L)

        val writerInsufficient = WavTrackWriter(
            targetFile = target,
            sampleRateHz = sampleRate,
            channels = channels,
            availableSpaceProvider = { expectedMinimum - 1L }
        )
        assertEquals(expectedMinimum, writerInsufficient.requiredStartSpaceBytes)

        val openRes = writerInsufficient.open()
        assertTrue(openRes is WavTrackWriter.OpenResult.Failure)
        val failure = openRes as WavTrackWriter.OpenResult.Failure
        assertEquals(TerminationReason.INSUFFICIENT_STORAGE, failure.reason)
        assertEquals("INSUFFICIENT_STORAGE", failure.errorCode)
        assertFalse(target.exists())
        assertFalse(writerInsufficient.partFile.exists())

        // Finalize on a failed writer must honestly return FAILED and create no fake .wav
        val fin = writerInsufficient.finalize()
        assertEquals(RecordingFileStatus.FAILED, fin.fileStatus)
        assertNull(fin.outputFile)
        assertNull(fin.sha256)
        assertEquals(TerminationReason.INSUFFICIENT_STORAGE, fin.terminationReason)
        assertFalse(target.exists())

        // Exactly at the threshold should succeed
        val writerExact = WavTrackWriter(
            targetFile = target,
            sampleRateHz = sampleRate,
            channels = channels,
            availableSpaceProvider = { expectedMinimum }
        )
        assertTrue(writerExact.open() is WavTrackWriter.OpenResult.Success)
        assertEquals(RecordingFileStatus.COMPLETE, writerExact.finalize().fileStatus)
    }

    @Test
    fun checkpoint_backfillsHeaderAndDetectsMidRecordingLowStorageHonestly() {
        val dir = tempFolder.newFolder("wav_checkpoint")
        val target = File(dir, "playback.wav")
        var simulatedFreeBytes = 256L * 1024L * 1024L
        var simulatedClockMs = 1_000L

        val writer = WavTrackWriter(
            targetFile = target,
            sampleRateHz = 48_000,
            channels = 1,
            availableSpaceProvider = { simulatedFreeBytes },
            checkpointIntervalMs = 5_000L,
            clockMs = { simulatedClockMs }
        )
        assertTrue(writer.open() is WavTrackWriter.OpenResult.Success)

        // Write first 4000 bytes (2000 samples) and checkpoint
        val chunk = ShortArray(2_000) { 1000.toShort() }
        assertTrue(writer.writePcm16(chunk) is WavTrackWriter.WriteResult.Success)
        assertTrue(writer.checkpoint() is WavTrackWriter.WriteResult.Success)

        // Verify .wav.part header already reflects 4000 bytes after checkpoint
        val partHeader = ByteArray(44)
        RandomAccessFile(writer.partFile, "r").use { it.readFully(partHeader) }
        val bb = ByteBuffer.wrap(partHeader).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + 4_000, bb.getInt(4))
        assertEquals(4_000, bb.getInt(40))

        // Drop available space below 64 MiB and advance clock past checkpoint interval
        simulatedFreeBytes = 10L * 1024L * 1024L
        simulatedClockMs += 6_000L

        val lowSpaceWrite = writer.writePcm16(chunk)
        assertTrue(lowSpaceWrite is WavTrackWriter.WriteResult.Failure)
        val fail = lowSpaceWrite as WavTrackWriter.WriteResult.Failure
        assertEquals(TerminationReason.INSUFFICIENT_STORAGE, fail.reason)
        assertEquals("INSUFFICIENT_STORAGE", fail.errorCode)

        // Finalize MUST honestly report FAILED and MUST NOT create a fake success .wav file
        val finalResult = writer.finalize()
        assertEquals(RecordingFileStatus.FAILED, finalResult.fileStatus)
        assertEquals(TerminationReason.INSUFFICIENT_STORAGE, finalResult.terminationReason)
        assertNull(finalResult.outputFile)
        assertFalse(target.exists())
    }

    @Test
    fun recoverPartFile_repairsHeaderAlignsFrameAndReturnsPartialNeverComplete() {
        val dir = tempFolder.newFolder("wav_recover")
        val partFile = File(dir, "mic.wav.part")
        val expectedWav = File(dir, "mic.wav")

        // Simulate crash: stale zeroed 44-byte header + 3203 bytes payload (16 kHz stereo -> blockAlign=4 -> 3 trailing bytes)
        val payloadBytes = ByteArray(3_203) { idx -> (idx % 127).toByte() }
        RandomAccessFile(partFile, "rw").use { raf ->
            raf.write(ByteArray(44)) // stale/corrupt zeroed header
            raf.write(payloadBytes)
            raf.fd.sync()
        }

        val recovered = WavTrackWriter.recoverPartFile(
            partFile = partFile,
            sampleRateHz = 16_000,
            channels = 2
        )

        // MUST be PARTIAL, NEVER COMPLETE
        assertEquals(RecordingFileStatus.PARTIAL, recovered.fileStatus)
        assertEquals(TerminationReason.PROCESS_RECOVERED, recovered.terminationReason)
        assertEquals(expectedWav, recovered.outputFile)
        assertEquals(3_200L, recovered.dataBytes) // 3203 truncated to 4-byte stereo PCM16 frame boundary
        assertEquals(50L, recovered.durationMs) // 3200 / (16000 * 4) = 0.05 s = 50 ms
        assertNotNull(recovered.sha256)
        assertNull(recovered.errorCode)

        assertTrue(expectedWav.exists())
        assertFalse(partFile.exists())
        assertEquals(44L + 3_200L, expectedWav.length())
        assertEquals(sha256OfBytes(expectedWav.readBytes()), recovered.sha256)

        val repairedBytes = expectedWav.readBytes()
        val header = ByteBuffer.wrap(repairedBytes, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(repairedBytes, 0, 4, Charsets.US_ASCII))
        assertEquals(36 + 3_200, header.getInt(4))
        assertEquals(16_000, header.getInt(24))
        assertEquals(2.toShort(), header.getShort(22))
        assertEquals(3_200, header.getInt(40))
    }

    @Test
    fun recoverPartFile_rejectsMissingOrTruncatedPartFile() {
        val dir = tempFolder.newFolder("wav_recover_bad")
        val missing = File(dir, "missing.wav.part")
        assertEquals(
            RecordingFileStatus.FAILED,
            WavTrackWriter.recoverPartFile(missing, 48_000, 1).fileStatus
        )

        val tooSmall = File(dir, "tiny.wav.part").apply { writeBytes(ByteArray(20)) }
        assertEquals(
            RecordingFileStatus.FAILED,
            WavTrackWriter.recoverPartFile(tooSmall, 48_000, 1).fileStatus
        )
    }

    private fun sha256OfBytes(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString(separator = "") { b -> "%02x".format(b.toInt() and 0xFF) }
    }
}
