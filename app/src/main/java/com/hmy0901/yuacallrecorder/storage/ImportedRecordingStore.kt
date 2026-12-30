package com.hmy0901.yuacallrecorder.storage

import android.content.Context
import android.content.Intent
import com.hmy0901.yuacallrecorder.model.ImportedAudioRecord
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.time.Instant
import java.util.UUID
import org.json.JSONObject

class ImportedRecordingStore(private val baseDir: File) {
    constructor(context: Context) : this(File(context.noBackupFilesDir, "imports"))

    fun listImports(): List<ImportedAudioRecord> = synchronized(lock) {
        importDirectories()
            .filter { isOpaqueUuid(it.name) }
            .mapNotNull { runCatching { readImport(it) }.getOrNull() }
            .sortedByDescending { Instant.parse(it.importedAtUtc) }
    }

    /** Save metadata for an audio file already present in the import directory. */
    fun saveImport(record: ImportedAudioRecord): Result<Unit> = synchronized(lock) {
        runCatching { writeImport(importDirectory(record.importId), record) }
    }

    fun renameImport(importId: String, newTitle: String): Result<Boolean> = synchronized(lock) {
        runCatching {
            require(newTitle.isNotBlank()) { "EMPTY_IMPORT_TITLE" }
            val directory = importDirectory(importId)
            val record = readImport(directory) ?: return@runCatching false
            writeImport(directory, record.copy(displayTitle = newTitle.trim()))
            true
        }
    }

    fun deleteImport(importId: String): Result<Boolean> = synchronized(lock) {
        runCatching {
            val directory = importDirectory(importId)
            if (Files.notExists(directory.toPath(), NOFOLLOW_LINKS)) return@runCatching false
            if (!directory.isRealDirectory()) throw IOException("INVALID_IMPORT_DIRECTORY")

            val audio = File(directory, AUDIO_FILE_NAME)
            if (!Files.notExists(audio.toPath(), NOFOLLOW_LINKS) && !audio.isRegularFile()) {
                throw IOException("INVALID_IMPORTED_AUDIO_FILE")
            }

            val staging = File(baseDir, IN_PROGRESS_PREFIX + UUID.randomUUID())
            Files.move(directory.toPath(), staging.toPath(), ATOMIC_MOVE)
            try {
                Files.deleteIfExists(File(staging, AUDIO_FILE_NAME).toPath())
            } catch (failure: IOException) {
                try {
                    Files.move(staging.toPath(), directory.toPath(), ATOMIC_MOVE)
                } catch (restoreFailure: IOException) {
                    failure.addSuppressed(restoreFailure)
                }
                throw failure
            }
            // Audio deletion committed. Startup cleanup can retry removing residual metadata.
            try {
                deleteImportTree(staging)
            } catch (_: IOException) {
            }
            true
        }
    }

    fun resolveAudioFile(importId: String): File? = synchronized(lock) {
        runCatching {
            val directory = importDirectory(importId)
            readImport(directory)?.let { File(directory, AUDIO_FILE_NAME) }
        }.getOrNull()
    }

    /** Clear only abandoned staging directories. Active imports are protected within this process. */
    fun cleanupOrphanedStagingDirs(): Result<Int> = synchronized(lock) {
        runCatching {
            var removed = 0
            var failure: IOException? = null
            for (directory in importDirectories()) {
                if (!directory.name.startsWith(IN_PROGRESS_PREFIX) || !directory.isRealDirectory()) continue
                if (directory.canonicalFile in activeStaging) continue
                try {
                    deleteImportTree(directory)
                    removed++
                } catch (error: IOException) {
                    if (failure == null) failure = IOException("IMPORT_STAGING_CLEANUP_FAILED")
                    failure.addSuppressed(error)
                }
            }
            failure?.let { throw it }
            removed
        }
    }

    fun createSafExportIntent(record: ImportedAudioRecord): Intent {
        val title = record.displayTitle.map { character ->
            if (character == '/' || character == '\\' || character.isISOControl()) '_' else character
        }.joinToString("").trim().ifBlank { DEFAULT_TITLE }
        val fileName = if (title.endsWith(".m4a", ignoreCase = true)) {
            title.dropLast(4) + ".m4a"
        } else {
            "$title.m4a"
        }
        return Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/mp4"
            putExtra(Intent.EXTRA_TITLE, fileName)
        }
    }

    internal fun <T> withStagingDirectory(block: (File, String) -> T): T {
        val importId = UUID.randomUUID().toString()
        val staging = synchronized(lock) {
            checkBaseDirectory()
            Files.createDirectories(baseDir.toPath())
            val directory = File(baseDir.canonicalFile, IN_PROGRESS_PREFIX + importId)
            Files.createDirectory(directory.toPath())
            activeStaging.add(directory)
            directory
        }
        return Closeable {
            synchronized(lock) {
                try {
                    deleteImportTree(staging)
                } finally {
                    activeStaging.remove(staging)
                }
            }
        }.use { block(staging, importId) }
    }

    internal fun publishImport(record: ImportedAudioRecord, beforePublish: () -> Unit) = synchronized(lock) {
        val destination = importDirectory(record.importId)
        val staging = File(baseDir.canonicalFile, IN_PROGRESS_PREFIX + record.importId)
        check(staging in activeStaging && staging.isRealDirectory()) { "INVALID_IMPORT_STAGING" }
        if (!Files.notExists(destination.toPath(), NOFOLLOW_LINKS)) throw IOException("IMPORT_ALREADY_EXISTS")

        val part = File(staging, PART_FILE_NAME)
        if (!part.isRegularFile()) throw IOException("IMPORT_PART_MISSING")
        Files.move(part.toPath(), File(staging, AUDIO_FILE_NAME).toPath(), ATOMIC_MOVE)
        writeImport(staging, record)
        beforePublish()
        Files.move(staging.toPath(), destination.toPath(), ATOMIC_MOVE)
    }

    private fun importDirectories(): Array<File> {
        if (Files.notExists(baseDir.toPath(), NOFOLLOW_LINKS)) return emptyArray()
        checkBaseDirectory()
        return baseDir.listFiles() ?: throw IOException("IMPORTS_DIRECTORY_UNREADABLE")
    }

    private fun importDirectory(importId: String): File {
        require(isOpaqueUuid(importId)) { "INVALID_IMPORT_ID" }
        checkBaseDirectory()
        return File(baseDir, importId)
    }

    private fun checkBaseDirectory() {
        if (!Files.notExists(baseDir.toPath(), NOFOLLOW_LINKS) && !baseDir.isRealDirectory()) {
            throw IOException("INVALID_IMPORTS_DIRECTORY")
        }
    }

    private fun readImport(directory: File): ImportedAudioRecord? {
        if (!directory.isRealDirectory() || !File(directory, AUDIO_FILE_NAME).isRegularFile()) return null
        val metadata = File(directory, METADATA_FILE_NAME)
        if (!metadata.isRegularFile()) return null
        val json = JSONObject(metadata.readText())
        if (json.getString("importId") != directory.name || json.getString("fileName") != AUDIO_FILE_NAME) {
            return null
        }
        return ImportedAudioRecord(
            importId = directory.name,
            displayTitle = json.getString("displayTitle"),
            fileName = AUDIO_FILE_NAME,
            sourceLabel = SOURCE_LABEL,
            originalTrackIndex = json.getInt("originalTrackIndex"),
            mimeType = json.getString("mimeType"),
            sampleRateHz = json.getInt("sampleRateHz"),
            channels = json.getInt("channels"),
            durationMs = json.getLong("durationMs"),
            sizeBytes = json.getLong("sizeBytes"),
            sha256 = json.getString("sha256"),
            importedAtUtc = json.getString("importedAtUtc").also { Instant.parse(it) }
        )
    }

    private fun writeImport(directory: File, record: ImportedAudioRecord) {
        require(record.fileName == AUDIO_FILE_NAME) { "INVALID_IMPORTED_AUDIO_FILE_NAME" }
        require(record.displayTitle.isNotBlank()) { "EMPTY_IMPORT_TITLE" }
        Instant.parse(record.importedAtUtc)
        if (!directory.isRealDirectory() || !File(directory, AUDIO_FILE_NAME).isRegularFile()) {
            throw IOException("IMPORTED_AUDIO_FILE_MISSING")
        }
        val json = JSONObject().apply {
            put("importId", record.importId)
            put("displayTitle", record.displayTitle)
            put("fileName", AUDIO_FILE_NAME)
            put("sourceLabel", SOURCE_LABEL)
            put("originalTrackIndex", record.originalTrackIndex)
            put("mimeType", record.mimeType)
            put("sampleRateHz", record.sampleRateHz)
            put("channels", record.channels)
            put("durationMs", record.durationMs)
            put("sizeBytes", record.sizeBytes)
            put("sha256", record.sha256)
            put("importedAtUtc", record.importedAtUtc)
        }
        writeAtomicText(File(directory, METADATA_FILE_NAME), json.toString(2))
    }

    companion object {
        internal const val AUDIO_FILE_NAME = "imported.m4a"
        internal const val PART_FILE_NAME = "$AUDIO_FILE_NAME.part"
        internal const val SOURCE_LABEL = "三星錄影匯入／混合音軌"
        internal const val DEFAULT_TITLE = "三星錄影匯入"
        private const val IN_PROGRESS_PREFIX = ".inprogress-"
        private const val METADATA_FILE_NAME = "import.json"
        private val lock = Any()
        private val activeStaging = mutableSetOf<File>()
    }
}

private fun deleteImportTree(file: File) {
    if (file.isRealDirectory()) {
        val children = file.listFiles() ?: throw IOException("IMPORT_DIRECTORY_UNREADABLE")
        children.forEach(::deleteImportTree)
    }
    Files.deleteIfExists(file.toPath())
}
