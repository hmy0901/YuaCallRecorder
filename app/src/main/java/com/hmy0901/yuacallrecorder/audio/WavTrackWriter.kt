package com.hmy0901.yuacallrecorder.audio

import android.os.StatFs
import com.hmy0901.yuacallrecorder.model.RecordingFileStatus
import com.hmy0901.yuacallrecorder.model.TerminationReason
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Provides available disk space in bytes for a target directory.
 * Injectable for deterministic unit testing of low-storage conditions.
 */
fun interface AvailableSpaceProvider {
    fun availableBytes(directory: File): Long
}

/**
 * Default [AvailableSpaceProvider] backed by Android [StatFs].
 */
object StatFsAvailableSpaceProvider : AvailableSpaceProvider {
    override fun availableBytes(directory: File): Long {
        var probe: File? = directory
        while (probe != null && !probe.exists()) {
            probe = probe.parentFile
        }
        val target = probe ?: return 0L
        return try {
            StatFs(target.absolutePath).availableBytes
        } catch (_: Throwable) {
            target.usableSpace
        }
    }
}

/**
 * Standard RIFF/WAVE PCM16 LE track writer with crash-resilient `.wav.part` staging,
 * periodic header checkpointing + `fsync`, 3.5 GiB RIFF 32-bit overflow protection,
 * pre-flight & runtime storage guards, SHA-256 verification, and atomic rename on finalize.
 */
class WavTrackWriter(
    val targetFile: File,
    val sampleRateHz: Int,
    val channels: Int,
    val bitsPerSample: Int = 16,
    private val availableSpaceProvider: AvailableSpaceProvider = StatFsAvailableSpaceProvider,
    private val checkpointIntervalMs: Long = DEFAULT_CHECKPOINT_INTERVAL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    init {
        require(sampleRateHz > 0) { "sampleRateHz must be > 0, was $sampleRateHz" }
        require(channels > 0) { "channels must be > 0, was $channels" }
        require(bitsPerSample == 16) { "Only PCM16 LE (bitsPerSample=16) is supported, was $bitsPerSample" }
    }

    val partFile: File = File(targetFile.parentFile, "${targetFile.name}$PART_SUFFIX")
    val bytesPerFrame: Int = channels * (bitsPerSample / 8)
    val bytesPerSecond: Long = sampleRateHz.toLong() * bytesPerFrame.toLong()

    /** Minimum free space required before opening: 64 MiB + 60 seconds of estimated PCM payload. */
    val requiredStartSpaceBytes: Long = MIN_RESERVE_BYTES + (bytesPerSecond * START_BUFFER_SECONDS)

    private var raf: RandomAccessFile? = null
    private var opened: Boolean = false
    private var finalized: Boolean = false
    private var dataBytesWritten: Long = 0L
    private var lastCheckpointMs: Long = 0L
    private var scratchByteBuffer: ByteArray = ByteArray(0)

    private var failureReason: TerminationReason? = null
    private var failureCode: String? = null

    sealed class OpenResult {
        data object Success : OpenResult()
        data class Failure(
            val reason: TerminationReason,
            val errorCode: String
        ) : OpenResult()
    }

    sealed class WriteResult {
        data class Success(val totalDataBytes: Long) : WriteResult()
        data class Failure(
            val reason: TerminationReason,
            val errorCode: String,
            val totalDataBytes: Long
        ) : WriteResult()
    }

    data class FinalizeResult(
        val fileStatus: RecordingFileStatus,
        val outputFile: File?,
        val dataBytes: Long,
        val durationMs: Long,
        val sha256: String?,
        val terminationReason: TerminationReason? = null,
        val errorCode: String? = null
    )

    val currentDataBytes: Long
        get() = dataBytesWritten

    /**
     * Checks free storage (64 MiB + 60s estimated payload) and initializes `<target>.part`
     * with a valid 44-byte RIFF/WAVE header.
     */
    @Synchronized
    fun open(): OpenResult {
        if (opened) return OpenResult.Success
        val parentDir = targetFile.parentFile
            ?: return failOpen(TerminationReason.WRITE_IO_ERROR, "INVALID_PARENT_DIR")

        if (!parentDir.exists() && !parentDir.mkdirs()) {
            return failOpen(TerminationReason.WRITE_IO_ERROR, "MKDIR_FAILED")
        }

        val freeBytes = try {
            availableSpaceProvider.availableBytes(parentDir)
        } catch (_: Throwable) {
            return failOpen(TerminationReason.WRITE_IO_ERROR, "STORAGE_CHECK_FAILED")
        }

        if (freeBytes < requiredStartSpaceBytes) {
            return failOpen(TerminationReason.INSUFFICIENT_STORAGE, "INSUFFICIENT_STORAGE")
        }

        return try {
            val file = RandomAccessFile(partFile, "rw")
            file.setLength(0L)
            file.write(buildWavHeader(sampleRateHz, channels, bitsPerSample, 0L))
            file.fd.sync()
            raf = file
            opened = true
            lastCheckpointMs = clockMs()
            OpenResult.Success
        } catch (ioe: IOException) {
            closeQuietly()
            partFile.delete()
            val reason = classifyIoFailure(ioe)
            val code = if (reason == TerminationReason.INSUFFICIENT_STORAGE) {
                "INSUFFICIENT_STORAGE"
            } else {
                "OPEN_IO_ERROR"
            }
            failOpen(reason, code)
        }
    }

    /**
     * Writes signed 16-bit PCM samples as little-endian bytes to the `.wav.part` file.
     */
    @Synchronized
    fun writePcm16(samples: ShortArray, offset: Int = 0, length: Int = samples.size - offset): WriteResult {
        if (length <= 0) {
            return currentFailureOrSuccess()
        }
        require(offset >= 0 && offset + length <= samples.size) {
            "Invalid slice offset=$offset length=$length for array size=${samples.size}"
        }
        val byteLen = length * 2
        if (scratchByteBuffer.size < byteLen) {
            scratchByteBuffer = ByteArray(byteLen)
        }
        var outIdx = 0
        val end = offset + length
        for (i in offset until end) {
            val v = samples[i].toInt()
            scratchByteBuffer[outIdx] = (v and 0xFF).toByte()
            scratchByteBuffer[outIdx + 1] = ((v ushr 8) and 0xFF).toByte()
            outIdx += 2
        }
        return writePcm16LeBytes(scratchByteBuffer, 0, byteLen)
    }

    /**
     * Writes little-endian PCM16 bytes directly to the `.wav.part` file.
     * Enforces the 3.5 GiB RIFF hard cap and runs periodic checkpoints with storage verification.
     */
    @Synchronized
    fun writePcm16LeBytes(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): WriteResult {
        if (length <= 0) return currentFailureOrSuccess()
        require(offset >= 0 && offset + length <= bytes.size) {
            "Invalid slice offset=$offset length=$length for array size=${bytes.size}"
        }

        if (failureReason != null) {
            return WriteResult.Failure(
                reason = failureReason!!,
                errorCode = failureCode ?: "WRITE_IO_ERROR",
                totalDataBytes = dataBytesWritten
            )
        }
        val file = raf
        if (!opened || finalized || file == null) {
            return WriteResult.Failure(
                reason = TerminationReason.WRITE_IO_ERROR,
                errorCode = "WRITER_NOT_OPEN",
                totalDataBytes = dataBytesWritten
            )
        }

        if (dataBytesWritten + length.toLong() > MAX_DATA_BYTES) {
            return recordFailure(TerminationReason.INSUFFICIENT_STORAGE, "RIFF_MAX_SIZE_REACHED")
        }

        try {
            file.write(bytes, offset, length)
            dataBytesWritten += length.toLong()
        } catch (ioe: IOException) {
            val reason = classifyIoFailure(ioe)
            val code = if (reason == TerminationReason.INSUFFICIENT_STORAGE) {
                "INSUFFICIENT_STORAGE"
            } else {
                "WRITE_IO_ERROR"
            }
            return recordFailure(reason, code)
        }

        val now = clockMs()
        if (checkpointIntervalMs > 0L && (now - lastCheckpointMs) >= checkpointIntervalMs) {
            val cpResult = checkpoint()
            if (cpResult is WriteResult.Failure) {
                return cpResult
            }
        }

        return WriteResult.Success(dataBytesWritten)
    }

    /**
     * Checks free disk space, backfills the 44-byte RIFF header with current payload length,
     * and calls `fd.sync()` to flush buffered data to storage.
     */
    @Synchronized
    fun checkpoint(): WriteResult {
        if (failureReason != null) {
            return WriteResult.Failure(
                reason = failureReason!!,
                errorCode = failureCode ?: "WRITE_IO_ERROR",
                totalDataBytes = dataBytesWritten
            )
        }
        val file = raf
        if (!opened || finalized || file == null) {
            return WriteResult.Failure(
                reason = TerminationReason.WRITE_IO_ERROR,
                errorCode = "WRITER_NOT_OPEN",
                totalDataBytes = dataBytesWritten
            )
        }

        val parentDir = targetFile.parentFile
        if (parentDir != null) {
            val freeBytes = try {
                availableSpaceProvider.availableBytes(parentDir)
            } catch (_: Throwable) {
                return recordFailure(TerminationReason.WRITE_IO_ERROR, "STORAGE_CHECK_FAILED")
            }
            if (freeBytes < MIN_RESERVE_BYTES) {
                // Best-effort backfill before failing so .part stays structurally valid
                tryBackfillHeaderAndSync(file)
                return recordFailure(TerminationReason.INSUFFICIENT_STORAGE, "INSUFFICIENT_STORAGE")
            }
        }

        return try {
            val pos = file.filePointer
            file.seek(0L)
            file.write(buildWavHeader(sampleRateHz, channels, bitsPerSample, dataBytesWritten))
            file.seek(pos)
            file.fd.sync()
            lastCheckpointMs = clockMs()
            WriteResult.Success(dataBytesWritten)
        } catch (ioe: IOException) {
            val reason = classifyIoFailure(ioe)
            val code = if (reason == TerminationReason.INSUFFICIENT_STORAGE) {
                "INSUFFICIENT_STORAGE"
            } else {
                "CHECKPOINT_IO_ERROR"
            }
            recordFailure(reason, code)
        }
    }

    /**
     * Backfills final RIFF header, calls `fd.sync()`, computes SHA-256 over the finalized
     * `.wav.part` file, and atomically renames to [targetFile].
     *
     * If any storage or I/O failure occurred earlier, honestly returns [RecordingFileStatus.FAILED]
     * without producing a false-success `.wav` file.
     */
    @Synchronized
    fun finalize(markAsPartial: Boolean = false): FinalizeResult {
        if (finalized) {
            val existingFile = if (targetFile.exists()) targetFile else null
            val status = if (failureReason != null || existingFile == null) {
                RecordingFileStatus.FAILED
            } else if (markAsPartial) {
                RecordingFileStatus.PARTIAL
            } else {
                RecordingFileStatus.COMPLETE
            }
            return FinalizeResult(
                fileStatus = status,
                outputFile = existingFile,
                dataBytes = dataBytesWritten,
                durationMs = calculateDurationMs(dataBytesWritten, sampleRateHz, channels, bitsPerSample),
                sha256 = existingFile?.let { runCatching { computeSha256Hex(it) }.getOrNull() },
                terminationReason = failureReason,
                errorCode = failureCode
            )
        }
        finalized = true

        // If writer never opened or encountered a fatal storage/IO error, do NOT fabricate a .wav file.
        if (!opened || failureReason != null) {
            val file = raf
            if (file != null && dataBytesWritten > 0L) {
                tryBackfillHeaderAndSync(file)
            }
            closeQuietly()
            if (dataBytesWritten == 0L) {
                partFile.delete()
            }
            return FinalizeResult(
                fileStatus = RecordingFileStatus.FAILED,
                outputFile = null,
                dataBytes = dataBytesWritten,
                durationMs = calculateDurationMs(dataBytesWritten, sampleRateHz, channels, bitsPerSample),
                sha256 = null,
                terminationReason = failureReason ?: TerminationReason.WRITE_IO_ERROR,
                errorCode = failureCode ?: "WRITER_NOT_OPEN"
            )
        }

        val file = raf
            ?: return FinalizeResult(
                fileStatus = RecordingFileStatus.FAILED,
                outputFile = null,
                dataBytes = dataBytesWritten,
                durationMs = calculateDurationMs(dataBytesWritten, sampleRateHz, channels, bitsPerSample),
                sha256 = null,
                terminationReason = TerminationReason.WRITE_IO_ERROR,
                errorCode = "WRITER_CLOSED"
            )

        return try {
            // Ensure aligned frame length
            val alignedDataBytes = (dataBytesWritten / bytesPerFrame) * bytesPerFrame
            if (alignedDataBytes != dataBytesWritten) {
                file.setLength(WAV_HEADER_SIZE.toLong() + alignedDataBytes)
                dataBytesWritten = alignedDataBytes
            }
            file.seek(0L)
            file.write(buildWavHeader(sampleRateHz, channels, bitsPerSample, dataBytesWritten))
            file.fd.sync()
            file.close()
            raf = null

            val sha256 = computeSha256Hex(partFile)
            atomicMove(partFile, targetFile)

            FinalizeResult(
                fileStatus = if (markAsPartial) RecordingFileStatus.PARTIAL else RecordingFileStatus.COMPLETE,
                outputFile = targetFile,
                dataBytes = dataBytesWritten,
                durationMs = calculateDurationMs(dataBytesWritten, sampleRateHz, channels, bitsPerSample),
                sha256 = sha256,
                terminationReason = null,
                errorCode = null
            )
        } catch (ioe: IOException) {
            closeQuietly()
            val reason = classifyIoFailure(ioe)
            val code = if (reason == TerminationReason.INSUFFICIENT_STORAGE) {
                "INSUFFICIENT_STORAGE"
            } else {
                "FINALIZE_IO_ERROR"
            }
            failureReason = reason
            failureCode = code
            FinalizeResult(
                fileStatus = RecordingFileStatus.FAILED,
                outputFile = null,
                dataBytes = dataBytesWritten,
                durationMs = calculateDurationMs(dataBytesWritten, sampleRateHz, channels, bitsPerSample),
                sha256 = null,
                terminationReason = reason,
                errorCode = code
            )
        }
    }

    private fun failOpen(reason: TerminationReason, code: String): OpenResult.Failure {
        failureReason = reason
        failureCode = code
        return OpenResult.Failure(reason, code)
    }

    private fun recordFailure(reason: TerminationReason, code: String): WriteResult.Failure {
        failureReason = reason
        failureCode = code
        return WriteResult.Failure(reason, code, dataBytesWritten)
    }

    private fun currentFailureOrSuccess(): WriteResult {
        val reason = failureReason
        return if (reason != null) {
            WriteResult.Failure(reason, failureCode ?: "WRITE_IO_ERROR", dataBytesWritten)
        } else {
            WriteResult.Success(dataBytesWritten)
        }
    }

    private fun tryBackfillHeaderAndSync(file: RandomAccessFile) {
        try {
            val pos = file.filePointer
            file.seek(0L)
            file.write(buildWavHeader(sampleRateHz, channels, bitsPerSample, dataBytesWritten))
            file.seek(pos)
            file.fd.sync()
        } catch (_: Throwable) {
            // Best-effort only during failure path
        }
    }

    private fun closeQuietly() {
        try {
            raf?.close()
        } catch (_: Throwable) {
        } finally {
            raf = null
        }
    }

    companion object {
        const val WAV_HEADER_SIZE = 44
        const val PART_SUFFIX = ".part"
        const val MIN_RESERVE_BYTES: Long = 64L * 1024L * 1024L // 64 MiB
        const val START_BUFFER_SECONDS: Long = 60L
        const val DEFAULT_CHECKPOINT_INTERVAL_MS: Long = 5_000L

        /** Hard 3.5 GiB payload cap to prevent 32-bit unsigned RIFF header overflow. */
        const val MAX_DATA_BYTES: Long = 3_758_096_384L // 3.5 * 1024^3

        /**
         * Builds a standard 44-byte RIFF/WAVE PCM16 LE header using the actual delivered
         * [sampleRateHz], [channels], [bitsPerSample], and [dataBytes].
         */
        fun buildWavHeader(
            sampleRateHz: Int,
            channels: Int,
            bitsPerSample: Int = 16,
            dataBytes: Long
        ): ByteArray {
            require(sampleRateHz > 0) { "sampleRateHz must be > 0" }
            require(channels > 0) { "channels must be > 0" }
            require(bitsPerSample == 16) { "bitsPerSample must be 16" }
            require(dataBytes in 0L..MAX_DATA_BYTES) { "dataBytes out of safe RIFF range: $dataBytes" }

            val blockAlign = channels * (bitsPerSample / 8)
            val byteRate = sampleRateHz * blockAlign
            val riffChunkSize = 36L + dataBytes

            val buffer = ByteBuffer.allocate(WAV_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            // RIFF chunk descriptor
            buffer.put('R'.code.toByte())
            buffer.put('I'.code.toByte())
            buffer.put('F'.code.toByte())
            buffer.put('F'.code.toByte())
            buffer.putInt((riffChunkSize and 0xFFFFFFFFL).toInt())
            buffer.put('W'.code.toByte())
            buffer.put('A'.code.toByte())
            buffer.put('V'.code.toByte())
            buffer.put('E'.code.toByte())

            // fmt sub-chunk (16 bytes for PCM)
            buffer.put('f'.code.toByte())
            buffer.put('m'.code.toByte())
            buffer.put('t'.code.toByte())
            buffer.put(' '.code.toByte())
            buffer.putInt(16) // Subchunk1Size (PCM)
            buffer.putShort(1.toShort()) // AudioFormat = 1 (PCM)
            buffer.putShort(channels.toShort())
            buffer.putInt(sampleRateHz)
            buffer.putInt(byteRate)
            buffer.putShort(blockAlign.toShort())
            buffer.putShort(bitsPerSample.toShort())

            // data sub-chunk
            buffer.put('d'.code.toByte())
            buffer.put('a'.code.toByte())
            buffer.put('t'.code.toByte())
            buffer.put('a'.code.toByte())
            buffer.putInt((dataBytes and 0xFFFFFFFFL).toInt())

            return buffer.array()
        }

        /**
         * Best-effort crash recovery for an unfinalized `.wav.part` file.
         *
         * Truncates any incomplete trailing PCM frame, rewrites the 44-byte RIFF header,
         * calls `fd.sync()`, computes SHA-256, and atomically moves the recovered file to its
         * final `.wav` path. Always reports [RecordingFileStatus.PARTIAL] (never COMPLETE).
         */
        fun recoverPartFile(
            partFile: File,
            sampleRateHz: Int,
            channels: Int,
            bitsPerSample: Int = 16
        ): FinalizeResult {
            if (!partFile.exists() || !partFile.isFile) {
                return FinalizeResult(
                    fileStatus = RecordingFileStatus.FAILED,
                    outputFile = null,
                    dataBytes = 0L,
                    durationMs = 0L,
                    sha256 = null,
                    terminationReason = TerminationReason.PROCESS_RECOVERED,
                    errorCode = "PART_FILE_MISSING"
                )
            }
            val fileLength = partFile.length()
            if (fileLength < WAV_HEADER_SIZE.toLong()) {
                return FinalizeResult(
                    fileStatus = RecordingFileStatus.FAILED,
                    outputFile = null,
                    dataBytes = 0L,
                    durationMs = 0L,
                    sha256 = null,
                    terminationReason = TerminationReason.PROCESS_RECOVERED,
                    errorCode = "PART_FILE_TOO_SMALL"
                )
            }

            val blockAlign = channels * (bitsPerSample / 8)
            val rawPayloadBytes = minOf(fileLength - WAV_HEADER_SIZE.toLong(), MAX_DATA_BYTES)
            val alignedDataBytes = (rawPayloadBytes / blockAlign.toLong()) * blockAlign.toLong()
            if (alignedDataBytes <= 0L) {
                return FinalizeResult(
                    fileStatus = RecordingFileStatus.FAILED,
                    outputFile = null,
                    dataBytes = 0L,
                    durationMs = 0L,
                    sha256 = null,
                    terminationReason = TerminationReason.PROCESS_RECOVERED,
                    errorCode = "PART_FILE_NO_AUDIO_PAYLOAD"
                )
            }

            val recoveredTarget = if (partFile.name.endsWith(PART_SUFFIX)) {
                File(partFile.parentFile, partFile.name.removeSuffix(PART_SUFFIX))
            } else {
                File(partFile.parentFile, "${partFile.name}.recovered.wav")
            }

            return try {
                RandomAccessFile(partFile, "rw").use { raf ->
                    raf.setLength(WAV_HEADER_SIZE.toLong() + alignedDataBytes)
                    raf.seek(0L)
                    raf.write(buildWavHeader(sampleRateHz, channels, bitsPerSample, alignedDataBytes))
                    raf.fd.sync()
                }
                val sha256 = computeSha256Hex(partFile)
                atomicMove(partFile, recoveredTarget)
                FinalizeResult(
                    fileStatus = RecordingFileStatus.PARTIAL,
                    outputFile = recoveredTarget,
                    dataBytes = alignedDataBytes,
                    durationMs = calculateDurationMs(alignedDataBytes, sampleRateHz, channels, bitsPerSample),
                    sha256 = sha256,
                    terminationReason = TerminationReason.PROCESS_RECOVERED,
                    errorCode = null
                )
            } catch (ioe: IOException) {
                FinalizeResult(
                    fileStatus = RecordingFileStatus.FAILED,
                    outputFile = null,
                    dataBytes = alignedDataBytes,
                    durationMs = calculateDurationMs(alignedDataBytes, sampleRateHz, channels, bitsPerSample),
                    sha256 = null,
                    terminationReason = classifyIoFailure(ioe),
                    errorCode = "RECOVERY_IO_ERROR"
                )
            }
        }

        fun calculateDurationMs(
            dataBytes: Long,
            sampleRateHz: Int,
            channels: Int,
            bitsPerSample: Int = 16
        ): Long {
            val byteRate = sampleRateHz.toLong() * channels.toLong() * (bitsPerSample / 8).toLong()
            if (byteRate <= 0L || dataBytes <= 0L) return 0L
            return (dataBytes * 1000L) / byteRate
        }

        fun computeSha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            FileInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString(separator = "") { b ->
                "%02x".format(b.toInt() and 0xFF)
            }
        }

        internal fun classifyIoFailure(ioe: IOException): TerminationReason {
            val message = buildString {
                var cur: Throwable? = ioe
                while (cur != null) {
                    cur.message?.let { append(it).append(' ') }
                    cur = cur.cause
                }
            }.lowercase()

            return if (
                message.contains("enospc") ||
                message.contains("no space left") ||
                message.contains("disk full") ||
                message.contains("edquot")
            ) {
                TerminationReason.INSUFFICIENT_STORAGE
            } else {
                TerminationReason.WRITE_IO_ERROR
            }
        }

        private fun atomicMove(source: File, destination: File) {
            try {
                Files.move(
                    source.toPath(),
                    destination.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: UnsupportedOperationException) {
                Files.move(
                    source.toPath(),
                    destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: IOException) {
                // Fallback for filesystems where ATOMIC_MOVE fails (e.g. certain FUSE mounts)
                Files.move(
                    source.toPath(),
                    destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        }
    }
}
