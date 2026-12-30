package com.hmy0901.yuacallrecorder.storage

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.hmy0901.yuacallrecorder.model.RecordingFileStatus
import com.hmy0901.yuacallrecorder.model.TrackId
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ExportManager(
    private val context: Context,
    private val repository: RecordingRepository = RecordingRepository(context)
) {
    sealed class Format(val mimeType: String, val extension: String) {
        data class Wav(val trackId: TrackId) : Format("audio/wav", "wav")
        data object DiagnosticZip : Format("application/zip", "zip")
    }

    sealed interface ExportResult {
        data object Success : ExportResult
        data object Cancelled : ExportResult {
            const val userMessage = "已取消匯出。私有原檔已保留。"
        }
        data class Failed(val destinationMayBeIncomplete: Boolean) : ExportResult {
            val userMessage: String
                get() = if (destinationMayBeIncomplete) {
                    "匯出失敗，目標位置可能留有不完整副本。私有原檔已保留。"
                } else {
                    "匯出失敗。私有原檔已保留。"
                }
        }
    }

    private val exportsDir = File(context.cacheDir, "exports")

    fun createDocumentIntent(format: Format, isPartial: Boolean = false): Intent {
        val suffix = if (isPartial) "-partial" else ""
        val baseName = when (format) {
            is Format.Wav -> format.trackId.fileName.substringBeforeLast('.')
            Format.DiagnosticZip -> "diagnostic"
        }
        return Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = format.mimeType
            putExtra(Intent.EXTRA_TITLE, "$baseName$suffix.${format.extension}")
        }
    }

    /** Run the copy on an I/O thread after receiving the document picker result. */
    fun export(sessionId: String, format: Format, destination: Uri?): ExportResult {
        if (destination == null) return ExportResult.Cancelled

        // The picker can have created the document before the source is opened.
        return try {
            copySession(sessionId, format) {
                context.contentResolver.openOutputStream(destination, "wt")
                    ?: throw IOException("EXPORT_DESTINATION_UNAVAILABLE")
            }
            ExportResult.Success
        } catch (_: Exception) {
            ExportResult.Failed(destinationMayBeIncomplete = true)
        }
    }

    /** Run on an I/O thread and pass the returned intent to the system chooser. */
    fun createShareIntent(sessionId: String, format: Format): Result<Intent> = synchronized(shareLock) {
        val file = File(exportsDir, "${UUID.randomUUID()}.${format.extension}")
        var created = false
        try {
            Files.createDirectories(exportsDir.toPath())
            if (!exportsDir.isRealDirectory()) throw IOException("INVALID_EXPORT_DIRECTORY")
            copySession(sessionId, format) {
                Files.newOutputStream(file.toPath(), CREATE_NEW, WRITE).also { created = true }
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            Result.success(Intent(Intent.ACTION_SEND).apply {
                type = format.mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("YuaCallRecorder", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (_: Exception) {
            if (created) file.delete()
            Result.failure(IOException("SHARE_COPY_FAILED"))
        }
    }

    fun cleanupStaleExports(maxAgeMs: Long = DEFAULT_MAX_AGE_MS): Result<Int> = synchronized(shareLock) {
        runCatching {
            require(maxAgeMs >= 0) { "INVALID_EXPORT_MAX_AGE" }
            if (Files.notExists(exportsDir.toPath(), NOFOLLOW_LINKS)) return@runCatching 0
            if (!exportsDir.isRealDirectory()) throw IOException("INVALID_EXPORT_DIRECTORY")
            val files = exportsDir.listFiles() ?: throw IOException("EXPORT_CACHE_UNREADABLE")
            val cutoff = System.currentTimeMillis() - maxAgeMs
            var removed = 0
            var failed = false
            for (file in files) {
                if (file.extension !in shareExtensions || !isOpaqueUuid(file.nameWithoutExtension) ||
                    !file.isRegularFile() || file.lastModified() > cutoff
                ) continue

                if (file.delete()) removed++ else if (file.exists()) failed = true
            }
            if (failed) throw IOException("EXPORT_CACHE_CLEANUP_FAILED")
            removed
        }
    }

    private fun copySession(sessionId: String, format: Format, openOutput: () -> OutputStream) {
        repository.withSessionFiles(sessionId) { manifest, manifestFile, directory ->
            when (format) {
                is Format.Wav -> {
                    val source = directory.finalizedTrack(manifest, format.trackId)
                        ?: throw IOException("FINALIZED_TRACK_UNAVAILABLE")
                    openOutput().buffered().use { output ->
                        source.inputStream().use { input -> input.copyTo(output) }
                    }
                }
                Format.DiagnosticZip -> {
                    val tracks = manifest.tracks.filter {
                        it.fileStatus != RecordingFileStatus.FAILED && it.fileName != null
                    }.map {
                        directory.finalizedTrack(manifest, it.id)
                            ?: throw IOException("FINALIZED_TRACK_UNAVAILABLE")
                    }
                    ZipOutputStream(openOutput().buffered()).use { zip ->
                        for (file in listOf(manifestFile) + tracks) {
                            zip.putNextEntry(ZipEntry(file.name))
                            file.inputStream().use { it.copyTo(zip) }
                            zip.closeEntry()
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val DEFAULT_MAX_AGE_MS = 24 * 60 * 60 * 1000L
        private val shareLock = Any()
        private val shareExtensions = setOf("wav", "zip")
    }
}
