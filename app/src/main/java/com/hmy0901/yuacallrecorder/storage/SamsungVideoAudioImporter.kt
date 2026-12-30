package com.hmy0901.yuacallrecorder.storage

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Parcelable
import android.os.StatFs
import android.os.ext.SdkExtensions
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.hmy0901.yuacallrecorder.model.ImportedAudioRecord
import com.hmy0901.yuacallrecorder.model.ImportedAudioTrackInfo
import com.hmy0901.yuacallrecorder.storage.ImportedRecordingStore.Companion.AUDIO_FILE_NAME
import com.hmy0901.yuacallrecorder.storage.ImportedRecordingStore.Companion.DEFAULT_TITLE
import com.hmy0901.yuacallrecorder.storage.ImportedRecordingStore.Companion.PART_FILE_NAME
import com.hmy0901.yuacallrecorder.storage.ImportedRecordingStore.Companion.SOURCE_LABEL
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

sealed interface ImportResult {
    data class Success(val record: ImportedAudioRecord) : ImportResult
    data class Failure(val errorCode: String, val message: String) : ImportResult
}

/** Track inspection exposes this exception through Result.failure. */
class ImportException internal constructor(
    val errorCode: String,
    val messageZhTw: String,
    cause: Throwable? = null
) : IOException(errorCode, cause)

object SamsungVideoAudioImporter {
    /** Opens only the given URI. Call from a worker thread while its read grant is valid. */
    fun inspectTracks(context: Context, uri: Uri): Result<List<ImportedAudioTrackInfo>> = runCatching {
        atImportStage(UNREADABLE) {
            ImportedRecordingStore(context).withStagingDirectory { staging, _ ->
                withSourceExtractor(context, uri, staging, AtomicBoolean()) { extractor ->
                    extractor.audioTracks()
                }
            }
        }
    }

    /**
     * Call from a worker thread. Progress is a percentage on the calling thread, with 100
     * reserved for a committed import. Cancellation is checked between provider reads and samples.
     */
    fun importAudioTrack(
        context: Context,
        uri: Uri,
        selectedTrackIndex: Int,
        displayTitle: String? = null,
        cancelled: AtomicBoolean,
        onProgress: (Int) -> Unit = {}
    ): ImportResult {
        var currentProgress = -1
        val reportProgress: (Int) -> Unit = { progress ->
            if (progress > currentProgress) {
                currentProgress = progress
                // A progress observer can be detached without changing the transaction's outcome.
                try {
                    onProgress(progress)
                } catch (_: RuntimeException) {
                }
            }
        }
        return try {
            val record = atImportStage(MUX_FAILED) {
                cancelled.checkImportCancellation()
                reportProgress(0)
                val store = ImportedRecordingStore(context)
                store.withStagingDirectory { staging, importId ->
                    val part = File(staging, PART_FILE_NAME)
                    val track = withSourceExtractor(context, uri, staging, cancelled) { extractor ->
                        val selected = atImportStage(UNREADABLE) {
                            extractor.audioTracks().firstOrNull { it.trackIndex == selectedTrackIndex }
                                ?: importFailure(NO_AUDIO, "找不到所選的音軌")
                        }
                        if (!selected.supportedForLosslessM4a) {
                            importFailure(UNSUPPORTED_CODEC, "不支援無重編碼匯入 ${selected.mimeType} 音軌")
                        }
                        muxAudio(extractor, selected, part, cancelled, reportProgress)
                        selected
                    }
                    cancelled.checkImportCancellation()
                    reportProgress(95)
                    val durationUs = verifyOutput(part, track)
                    val sha256 = atImportStage(VERIFY_FAILED) { hashOutput(part, cancelled) }
                    val imported = ImportedAudioRecord(
                        importId = importId,
                        displayTitle = displayTitle?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_TITLE,
                        fileName = AUDIO_FILE_NAME,
                        sourceLabel = SOURCE_LABEL,
                        originalTrackIndex = track.trackIndex,
                        mimeType = track.mimeType,
                        sampleRateHz = track.sampleRateHz,
                        channels = track.channels,
                        durationMs = durationUs / 1_000,
                        sizeBytes = part.length(),
                        sha256 = sha256,
                        importedAtUtc = Instant.now().toString()
                    )
                    requireFreeSpace(staging, 0L)
                    store.publishImport(imported) { cancelled.checkImportCancellation() }
                    imported
                }
            }
            reportProgress(100)
            ImportResult.Success(record)
        } catch (failure: ImportException) {
            ImportResult.Failure(failure.errorCode, failure.messageZhTw)
        }
    }

    /** Accept a single content URI from the stream extra, a single clip item, or both if equal. */
    @Suppress("DEPRECATION")
    fun extractSingleSharedVideoUri(intent: Intent?): Uri? {
        if (intent?.action != Intent.ACTION_SEND) return null
        val mimeType = Intent.normalizeMimeType(intent.type) ?: return null
        if (!videoMimeType.matches(mimeType)) return null
        return try {
            val stream = if (intent.hasExtra(Intent.EXTRA_STREAM)) {
                intent.getParcelableExtra<Parcelable>(Intent.EXTRA_STREAM) as? Uri ?: return null
            } else {
                null
            }
            val clipUri = intent.clipData?.let { clip ->
                if (clip.itemCount != 1) return null
                val item = clip.getItemAt(0)
                if (item.intent != null) return null
                item.uri ?: return null
            }
            val uri = stream ?: clipUri ?: return null
            if (clipUri != null && uri != clipUri) return null
            if (intent.data != null && uri != intent.data) return null
            uri.takeIf { it.isContentUri() }
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun <T> withSourceExtractor(
        context: Context,
        uri: Uri,
        staging: File,
        cancelled: AtomicBoolean,
        action: (MediaExtractor) -> T
    ): T {
        val sourceCopy = File(staging, "source.mp4")
        val extractor = atImportStage(UNREADABLE) { MediaExtractor() }
        val result = Closeable { extractor.release() }.use {
            atImportStage(UNREADABLE) {
                cancelled.checkImportCancellation()
                if (!uri.isContentUri()) importFailure(UNREADABLE)
                openSource(context.contentResolver, uri).use { asset ->
                    cancelled.checkImportCancellation()
                    if (!asset.isSeekable()) {
                        copySource(asset, sourceCopy, cancelled)
                        extractor.setDataSource(sourceCopy.absolutePath)
                    } else if (asset.declaredLength != AssetFileDescriptor.UNKNOWN_LENGTH) {
                        extractor.setDataSource(asset.fileDescriptor, asset.startOffset, asset.declaredLength)
                    } else {
                        check(asset.startOffset == 0L)
                        extractor.setDataSource(asset.fileDescriptor)
                    }
                }
                cancelled.checkImportCancellation()
            }
            action(extractor)
        }
        Files.deleteIfExists(sourceCopy.toPath())
        return result
    }

    private fun openSource(resolver: ContentResolver, uri: Uri): AssetFileDescriptor {
        val asset = if (uri.authority == MediaStore.AUTHORITY &&
            (Build.VERSION.SDK_INT >= 36 || SdkExtensions.getExtensionVersion(Build.VERSION_CODES.R) >= 15)
        ) {
            MediaStore.openAssetFileDescriptor(resolver, uri, "r", null)
        } else {
            resolver.openAssetFileDescriptor(uri, "r")
        }
        return asset ?: importFailure(UNREADABLE)
    }

    private fun AssetFileDescriptor.isSeekable(): Boolean = try {
        Os.lseek(fileDescriptor, 0L, OsConstants.SEEK_CUR)
        true
    } catch (error: ErrnoException) {
        if (error.errno != OsConstants.ESPIPE) throw error
        false
    }

    private fun copySource(asset: AssetFileDescriptor, file: File, cancelled: AtomicBoolean) {
        val length = asset.declaredLength
        val staging = requireNotNull(file.parentFile)
        requireFreeSpace(staging, length.coerceAtLeast(0))
        val buffer = ByteArray(COPY_BUFFER_BYTES)

        // A pipe has no seek position. Consume the asset offset and cap reads at its declared length.
        ParcelFileDescriptor.AutoCloseInputStream(asset.parcelFileDescriptor).use { input ->
            var skip = asset.startOffset
            while (skip > 0L) {
                cancelled.checkImportCancellation()
                val count = input.read(buffer, 0, minOf(skip, buffer.size.toLong()).toInt())
                if (count <= 0) importFailure(UNREADABLE)
                skip -= count
            }
            atImportStage(MUX_FAILED) {
                FileOutputStream(file).use { output ->
                    var remaining = length
                    var bytesUntilSpaceCheck = 0L
                    while (remaining != 0L) {
                        cancelled.checkImportCancellation()
                        val limit = if (remaining < 0) {
                            buffer.size
                        } else {
                            minOf(remaining, buffer.size.toLong()).toInt()
                        }
                        val count = atImportStage(UNREADABLE) { input.read(buffer, 0, limit) }
                        if (count < 0) {
                            if (remaining > 0) importFailure(UNREADABLE)
                            break
                        }
                        if (bytesUntilSpaceCheck <= 0L) {
                            val nextBytes = if (remaining < 0L) {
                                SPACE_CHECK_INTERVAL_BYTES
                            } else {
                                minOf(remaining, SPACE_CHECK_INTERVAL_BYTES)
                            }
                            requireFreeSpace(staging, nextBytes)
                            bytesUntilSpaceCheck = nextBytes
                        }
                        output.write(buffer, 0, count)
                        bytesUntilSpaceCheck -= count
                        if (remaining > 0) remaining -= count
                    }
                }
            }
        }
    }

    private fun MediaExtractor.audioTracks(): List<ImportedAudioTrackInfo> {
        var hasVideo = false
        val audio = mutableListOf<ImportedAudioTrackInfo>()
        for (index in 0 until trackCount) {
            val format = getTrackFormat(index)
            val mimeType = format.getString(MediaFormat.KEY_MIME) ?: continue
            when {
                mimeType.startsWith("video/") -> hasVideo = true
                mimeType.startsWith("audio/") -> {
                    val supported = supportedForLosslessM4a(mimeType)
                    audio += ImportedAudioTrackInfo(
                        trackIndex = index,
                        mimeType = mimeType,
                        sampleRateHz = format.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0),
                        channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0),
                        durationUs = format.getLong(MediaFormat.KEY_DURATION, 0L).coerceAtLeast(0L),
                        supportedForLosslessM4a = supported,
                        unsupportedReason = if (supported) null else
                            "$UNSUPPORTED_CODEC：不支援無重編碼匯入 $mimeType 音軌"
                    )
                }
            }
        }
        if (!hasVideo) importFailure("MP4_NO_VIDEO_TRACK")
        if (audio.isEmpty()) importFailure(NO_AUDIO)
        return audio
    }

    private fun muxAudio(
        extractor: MediaExtractor,
        track: ImportedAudioTrackInfo,
        part: File,
        cancelled: AtomicBoolean,
        reportProgress: (Int) -> Unit
    ) = atImportStage(MUX_FAILED, part.parentFile) {
        cancelled.checkImportCancellation()
        val staging = requireNotNull(part.parentFile)
        val format = extractor.getTrackFormat(track.trackIndex)
        extractor.selectTrack(track.trackIndex)
        if (extractor.sampleTrackIndex != track.trackIndex) importFailure(NO_AUDIO, "所選音軌沒有可匯入的 AAC 樣本")
        if (format.getByteBuffer("csd-0")?.hasRemaining() != true ||
            track.sampleRateHz <= 0 || track.channels <= 0
        ) {
            importFailure(UNREADABLE, "所選 AAC 音軌缺少編碼設定")
        }

        requireFreeSpace(staging, 0L)
        val muxer = MediaMuxer(part.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var started = false
        Closeable {
            try {
                if (started) muxer.stop()
            } finally {
                muxer.release()
            }
        }.use {
            val targetTrack = muxer.addTrack(format)
            muxer.start()
            started = true

            val info = MediaCodec.BufferInfo()
            var sample = ByteBuffer.allocateDirect(16 * 1024)
            var basePtsUs: Long? = null
            var lastPtsUs = -1L
            var sampleCount = 0L
            var payloadBytes = 0L
            var bytesUntilSpaceCheck = 0L
            while (extractor.sampleTrackIndex != -1) {
                cancelled.checkImportCancellation()
                val flags = when (val mapped = mapExtractorSampleFlags(extractor.sampleFlags)) {
                    is MappedSampleFlag.Mapped -> mapped.muxerFlags
                    is MappedSampleFlag.Rejected -> importFailure(mapped.errorCode)
                }
                val size = extractor.checkedSampleSize(UNREADABLE)
                if (bytesUntilSpaceCheck < size || sampleCount % 1_024 == 0L) {
                    requireMuxSpace(part, payloadBytes + size, sampleCount + 1)
                    bytesUntilSpaceCheck = SPACE_CHECK_INTERVAL_BYTES
                }
                if (sample.capacity() < size) {
                    sample = ByteBuffer.allocateDirect(maxOf(sample.capacity() * 2, size))
                }
                sample.clear()
                if (extractor.readSampleData(sample, 0) != size) importFailure(UNREADABLE)
                val sourcePtsUs = extractor.sampleTime
                val ptsUs = normalizePtsUs(sourcePtsUs, basePtsUs, lastPtsUs)
                if (basePtsUs == null) basePtsUs = sourcePtsUs
                info.set(0, size, ptsUs, flags)
                muxer.writeSampleData(targetTrack, sample, info)
                lastPtsUs = ptsUs
                sampleCount++
                payloadBytes += size
                bytesUntilSpaceCheck -= size
                if (track.durationUs > 0) {
                    val fraction = (ptsUs.toDouble() / track.durationUs).coerceAtMost(1.0)
                    reportProgress((fraction * 90).roundToInt())
                }
                if (!extractor.advance()) break
            }
            cancelled.checkImportCancellation()
            requireMuxSpace(part, payloadBytes, sampleCount)
        }
        RandomAccessFile(part, "rw").use { it.fd.sync() }
    }

    private fun verifyOutput(part: File, expected: ImportedAudioTrackInfo): Long =
        atImportStage(VERIFY_FAILED) {
            val extractor = MediaExtractor()
            Closeable { extractor.release() }.use {
                extractor.setDataSource(part.absolutePath)
                if (extractor.trackCount != 1) importFailure(VERIFY_FAILED)
                val format = extractor.getTrackFormat(0)
                if (!supportedForLosslessM4a(format.getString(MediaFormat.KEY_MIME)) ||
                    format.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0) != expected.sampleRateHz ||
                    format.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0) != expected.channels
                ) importFailure(VERIFY_FAILED)

                extractor.selectTrack(0)
                val size = extractor.checkedSampleSize(VERIFY_FAILED)
                if (extractor.readSampleData(ByteBuffer.allocateDirect(size), 0) != size) {
                    importFailure(VERIFY_FAILED)
                }
                format.getLong(MediaFormat.KEY_DURATION, expected.durationUs).coerceAtLeast(0L)
            }
        }

    private fun MediaExtractor.checkedSampleSize(errorCode: String): Int {
        val size = sampleSize
        if (size !in 1L..MAX_SAMPLE_BYTES.toLong()) importFailure(errorCode, "音訊樣本無效或超過大小上限")
        return size.toInt()
    }

    private fun hashOutput(file: File, cancelled: AtomicBoolean): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        file.inputStream().use { input ->
            while (true) {
                cancelled.checkImportCancellation()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun requireMuxSpace(part: File, payloadBytes: Long, sampleCount: Long) {
        // Account for queued AAC payload and MP4 sample tables still to be written by stop().
        val pendingPayload = (payloadBytes - part.length()).coerceAtLeast(0L)
        requireFreeSpace(requireNotNull(part.parentFile), pendingPayload + sampleCount * 32)
    }

    private fun requireFreeSpace(directory: File, nextBytes: Long) {
        val available = StatFs(directory.absolutePath).availableBytes
        if (available < STORAGE_RESERVE_BYTES || nextBytes > available - STORAGE_RESERVE_BYTES) {
            importFailure(NO_SPACE)
        }
    }
}

internal sealed interface MappedSampleFlag {
    data class Mapped(val muxerFlags: Int) : MappedSampleFlag
    data class Rejected(val errorCode: String) : MappedSampleFlag
}

internal fun mapExtractorSampleFlags(extractorFlags: Int): MappedSampleFlag = when {
    extractorFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0 ->
        MappedSampleFlag.Rejected("MP4_DRM_PROTECTED")
    extractorFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME != 0 ->
        MappedSampleFlag.Rejected("MP4_PARTIAL_FRAME_UNSUPPORTED")
    extractorFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0 ->
        MappedSampleFlag.Mapped(MediaCodec.BUFFER_FLAG_KEY_FRAME)
    else -> MappedSampleFlag.Mapped(0)
}

/** Shift by the first source PTS and move repeated or regressing timestamps past the last output. */
internal fun normalizePtsUs(sampleTimeUs: Long, basePtsUs: Long?, lastOutputPtsUs: Long): Long {
    val base = basePtsUs ?: sampleTimeUs
    val shifted = if (sampleTimeUs < base) 0L else Math.subtractExact(sampleTimeUs, base)
    return if (shifted > lastOutputPtsUs) shifted else Math.incrementExact(lastOutputPtsUs)
}

internal fun supportedForLosslessM4a(mimeType: String?): Boolean =
    mimeType == MediaFormat.MIMETYPE_AUDIO_AAC

private fun Uri.isContentUri(): Boolean =
    scheme == ContentResolver.SCHEME_CONTENT && !authority.isNullOrEmpty()

private fun AtomicBoolean.checkImportCancellation() {
    if (get()) importFailure("IMPORT_CANCELLED")
}

private inline fun <T> atImportStage(
    errorCode: String,
    outputDirectory: File? = null,
    action: () -> T
): T = try {
    action()
} catch (failure: ImportException) {
    throw failure
} catch (failure: Exception) {
    val noSpace = generateSequence<Throwable>(failure) { it.cause }.any { cause ->
        (cause is ErrnoException && (cause.errno == OsConstants.ENOSPC || cause.errno == OsConstants.EDQUOT)) ||
            cause.message.orEmpty().let {
                it.contains("ENOSPC", ignoreCase = true) ||
                    it.contains("No space left", ignoreCase = true) ||
                    it.contains("EDQUOT", ignoreCase = true) ||
                    it.contains("Disk quota exceeded", ignoreCase = true)
            }
    }
    // MediaMuxer can report a generic native failure after the filesystem runs short of space.
    val belowReserve = outputDirectory?.let {
        runCatching { StatFs(it.absolutePath).availableBytes < STORAGE_RESERVE_BYTES }.getOrDefault(false)
    } ?: false
    importFailure(if (noSpace || belowReserve) NO_SPACE else errorCode, cause = failure)
}

private fun importFailure(errorCode: String, detail: String? = null, cause: Throwable? = null): Nothing {
    val message = detail ?: when (errorCode) {
        "MP4_NO_VIDEO_TRACK" -> "找不到影片軌"
        NO_AUDIO -> "找不到可匯入的音軌"
        UNSUPPORTED_CODEC -> "此音訊編碼不支援無重編碼匯入"
        "MP4_DRM_PROTECTED" -> "音軌含加密樣本，無法匯入"
        "MP4_PARTIAL_FRAME_UNSUPPORTED" -> "音軌含未完成的音訊幀，無法匯入"
        UNREADABLE -> "無法讀取影片，請重新選取或分享"
        NO_SPACE -> "可用儲存空間不足"
        "IMPORT_CANCELLED" -> "已取消匯入"
        MUX_FAILED -> "無法封裝或儲存 M4A 音檔"
        VERIFY_FAILED -> "無法驗證 M4A 音檔"
        else -> errorCode
    }
    throw ImportException(errorCode, message, cause)
}

private const val NO_AUDIO = "MP4_NO_AUDIO_TRACK"
private const val UNSUPPORTED_CODEC = "MP4_UNSUPPORTED_AUDIO_CODEC"
private const val UNREADABLE = "MP4_UNREADABLE_URI"
private const val NO_SPACE = "INSUFFICIENT_STORAGE"
private const val MUX_FAILED = "M4A_MUX_FAILED"
private const val VERIFY_FAILED = "M4A_VERIFY_FAILED"
private const val COPY_BUFFER_BYTES = 256 * 1024
private const val MAX_SAMPLE_BYTES = 2 * 1024 * 1024
private const val SPACE_CHECK_INTERVAL_BYTES = 4L * 1024 * 1024
private const val STORAGE_RESERVE_BYTES = 32L * 1024 * 1024
private val videoMimeType = Regex("video/[a-z0-9!#$&^_.+*-]+")
