package com.hmy0901.yuacallrecorder.storage

import android.content.Context
import com.hmy0901.yuacallrecorder.BuildConfig
import com.hmy0901.yuacallrecorder.model.CaptureMode
import com.hmy0901.yuacallrecorder.model.DiagnosticEvent
import com.hmy0901.yuacallrecorder.model.RecordingFileStatus
import com.hmy0901.yuacallrecorder.model.RecordingSessionManifest
import com.hmy0901.yuacallrecorder.model.RecordingSessionSummary
import com.hmy0901.yuacallrecorder.model.TerminationReason
import com.hmy0901.yuacallrecorder.model.TrackId
import com.hmy0901.yuacallrecorder.model.TrackManifest
import com.hmy0901.yuacallrecorder.model.TrackMetrics
import com.hmy0901.yuacallrecorder.model.TrackSignalStatus
import com.hmy0901.yuacallrecorder.model.VerificationLevel
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.time.DateTimeException
import java.time.Instant
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

class RecordingRepository(private val baseDir: File) {
    constructor(
        context: Context,
        baseDir: File = File(context.noBackupFilesDir, "recordings")
    ) : this(baseDir)

    fun listSessions(): List<RecordingSessionSummary> = synchronized(lock) {
        directories().mapNotNull { directory ->
            if (!isOpaqueUuid(directory.name) || !directory.isRealDirectory()) {
                return@mapNotNull null
            }
            try {
                readManifest(directory, directory.name)?.let { manifest ->
                    val files = TrackId.entries.associateWith { directory.finalizedTrack(manifest, it) }
                    RecordingSessionSummary(
                        sessionId = manifest.sessionId,
                        displayTitle = manifest.displayTitle,
                        startedAtUtc = manifest.startedAtUtc,
                        durationMs = manifest.durationMs,
                        captureMode = manifest.captureMode,
                        fileStatus = manifest.fileStatus,
                        verificationLevel = manifest.verificationLevel,
                        terminationReason = manifest.terminationReason,
                        hasMicTrack = files[TrackId.MIC] != null,
                        hasPlaybackTrack = files[TrackId.PLAYBACK] != null,
                        totalBytes = files.values.sumOf { it?.length() ?: 0L },
                        failureCode = manifest.failureCode
                    )
                }
            } catch (_: IOException) {
                null
            }
        }.sortedByDescending { Instant.parse(it.startedAtUtc) }
    }

    fun loadManifest(sessionId: String): RecordingSessionManifest? = synchronized(lock) {
        readManifest(sessionDirectory(sessionId), sessionId)
    }

    /** The capture writer may checkpoint in the staging directory before publishing it. */
    fun writeManifest(
        manifest: RecordingSessionManifest,
        inProgress: Boolean = false
    ): Result<Unit> = synchronized(lock) {
        runCatching {
            val directory = sessionDirectory(manifest.sessionId, inProgress)
            writeManifest(directory, manifest)
        }
    }

    fun renameSession(sessionId: String, newTitle: String): Result<Boolean> = synchronized(lock) {
        runCatching {
            require(newTitle.isNotBlank()) { "EMPTY_SESSION_TITLE" }
            val directory = sessionDirectory(sessionId)
            val manifest = readManifest(directory, sessionId) ?: return@runCatching false
            writeManifest(directory, manifest.copy(displayTitle = newTitle))
            true
        }
    }

    fun deleteSession(sessionId: String): Result<Boolean> = synchronized(lock) {
        runCatching {
            val directory = sessionDirectory(sessionId)
            if (Files.notExists(directory.toPath(), NOFOLLOW_LINKS)) return@runCatching false
            if (!directory.isRealDirectory()) throw IOException("INVALID_SESSION_DIRECTORY")
            deleteTree(directory)
            true
        }
    }

    /** Call during app startup before any capture can create or use a staging directory. */
    fun recoverOrphanedSessions(): Result<List<RecordingSessionManifest>> = synchronized(lock) {
        runCatching {
            val recovered = mutableListOf<RecordingSessionManifest>()
            var recoveryFailed = false
            for (directory in directories()) {
                if (!directory.name.startsWith(IN_PROGRESS_PREFIX)) continue
                val sessionId = directory.name.removePrefix(IN_PROGRESS_PREFIX)
                if (!isOpaqueUuid(sessionId) || !directory.isRealDirectory()) continue
                try {
                    recovered += recoverSession(directory, sessionId)
                } catch (_: IOException) {
                    recoveryFailed = true
                }
            }
            if (recoveryFailed) throw IOException("SESSION_RECOVERY_FAILED")
            recovered
        }
    }

    internal fun <T> withSessionFiles(
        sessionId: String,
        action: (manifest: RecordingSessionManifest, manifestFile: File, directory: File) -> T
    ): T = synchronized(lock) {
        val directory = sessionDirectory(sessionId)
        val manifest = readManifest(directory, sessionId) ?: throw IOException("SESSION_NOT_FOUND")
        action(manifest, File(directory, MANIFEST_NAME), directory)
    }

    private fun recoverSession(directory: File, sessionId: String): RecordingSessionManifest {
        val destination = sessionDirectory(sessionId)
        if (!Files.notExists(destination.toPath(), NOFOLLOW_LINKS)) {
            throw IOException("SESSION_ALREADY_EXISTS")
        }
        val previous = try {
            readManifest(directory, sessionId)
        } catch (_: IOException) {
            null
        }

        val tracks = TrackId.entries.mapNotNull { id ->
            val previousTrack = previous?.tracks?.find { it.id == id }
            val finalized = readRecoveredWav(File(directory, id.fileName), id)
            if (finalized == null) {
                previousTrack?.copy(
                    fileName = null,
                    fileStatus = RecordingFileStatus.FAILED,
                    dataBytes = 0L,
                    durationMs = 0L,
                    sha256 = null,
                    signalStatus = if (previousTrack.signalStatus == TrackSignalStatus.NOT_REQUESTED) {
                        TrackSignalStatus.NOT_REQUESTED
                    } else {
                        TrackSignalStatus.UNAVAILABLE
                    },
                    metrics = TrackMetrics()
                )
            } else if (previousTrack != null &&
                previousTrack.fileName == id.fileName &&
                previousTrack.fileStatus != RecordingFileStatus.FAILED &&
                previousTrack.dataBytes == finalized.dataBytes &&
                previousTrack.sampleRateHz == finalized.sampleRateHz &&
                previousTrack.channels == finalized.channels &&
                previousTrack.bitsPerSample == finalized.bitsPerSample
            ) {
                previousTrack.copy(fileStatus = RecordingFileStatus.PARTIAL)
            } else {
                finalized
            }
        }
        val fallbackMode = when (tracks.filter { it.fileName != null }.map { it.id }) {
            listOf(TrackId.MIC) -> CaptureMode.MIC_ONLY
            listOf(TrackId.PLAYBACK) -> CaptureMode.PLAYBACK_ONLY
            else -> CaptureMode.DUAL_DIAGNOSTIC
        }
        val now = Instant.now()
        val fallbackStart = directory.lastModified().takeIf { it > 0L }
            ?.let(Instant::ofEpochMilli) ?: now
        val manifest = RecordingSessionManifest(
            sessionId = sessionId,
            displayTitle = previous?.displayTitle ?: "復原錄音",
            appVersion = previous?.appVersion ?: BuildConfig.VERSION_NAME,
            buildType = previous?.buildType ?: BuildConfig.BUILD_TYPE,
            captureMode = previous?.captureMode ?: fallbackMode,
            fileStatus = if (tracks.any { it.fileName != null }) {
                RecordingFileStatus.PARTIAL
            } else {
                RecordingFileStatus.FAILED
            },
            verificationLevel = VerificationLevel.UNKNOWN_NEEDS_HEADSET_CHECK,
            terminationReason = TerminationReason.PROCESS_RECOVERED,
            startedAtUtc = previous?.startedAtUtc ?: fallbackStart.toString(),
            endedAtUtc = previous?.endedAtUtc ?: now.toString(),
            durationMs = tracks.maxOfOrNull { it.startOffsetMs + it.durationMs } ?: 0L,
            audioModeObserved = previous?.audioModeObserved,
            communicationDeviceType = previous?.communicationDeviceType,
            headsetIsolatedDeclared = previous?.headsetIsolatedDeclared ?: false,
            remotePeerConfirmedHeardLocal = previous?.remotePeerConfirmedHeardLocal ?: false,
            ruleId = previous?.ruleId,
            failureCode = TerminationReason.PROCESS_RECOVERED.wireName,
            tracks = tracks,
            events = previous?.events.orEmpty()
        )

        writeManifest(directory, manifest)
        Files.move(directory.toPath(), destination.toPath(), ATOMIC_MOVE)
        return manifest
    }

    private fun directories(): Array<File> = if (Files.notExists(baseDir.toPath(), NOFOLLOW_LINKS)) {
        emptyArray()
    } else {
        if (!baseDir.isRealDirectory()) throw IOException("INVALID_RECORDING_DIRECTORY")
        baseDir.listFiles() ?: throw IOException("RECORDING_DIRECTORY_UNREADABLE")
    }

    private fun sessionDirectory(sessionId: String, inProgress: Boolean = false): File {
        require(isOpaqueUuid(sessionId)) { "INVALID_SESSION_ID" }
        if (!Files.notExists(baseDir.toPath(), NOFOLLOW_LINKS) && !baseDir.isRealDirectory()) {
            throw IOException("INVALID_RECORDING_DIRECTORY")
        }
        return File(baseDir, if (inProgress) IN_PROGRESS_PREFIX + sessionId else sessionId)
    }

    private fun readManifest(directory: File, sessionId: String): RecordingSessionManifest? {
        if (Files.notExists(directory.toPath(), NOFOLLOW_LINKS)) return null
        if (!directory.isRealDirectory()) throw IOException("INVALID_SESSION_DIRECTORY")
        val manifestFile = File(directory, MANIFEST_NAME)
        if (Files.notExists(manifestFile.toPath(), NOFOLLOW_LINKS)) return null
        if (!manifestFile.isRegularFile()) throw IOException("INVALID_MANIFEST_FILE")

        val manifest = try {
            JSONObject(manifestFile.readText()).toManifest().also(::validateManifest)
        } catch (_: JSONException) {
            throw IOException("INVALID_MANIFEST")
        } catch (_: IllegalArgumentException) {
            throw IOException("INVALID_MANIFEST")
        } catch (_: DateTimeException) {
            throw IOException("INVALID_MANIFEST")
        }
        if (manifest.sessionId != sessionId) throw IOException("MANIFEST_SESSION_MISMATCH")
        return manifest
    }

    private fun writeManifest(directory: File, manifest: RecordingSessionManifest) {
        validateManifest(manifest)
        // Serialize before writing so a bad field cannot disturb the previous revision.
        val json = manifest.toJson().toString(2)
        Files.createDirectories(directory.toPath())
        if (!directory.isRealDirectory()) throw IOException("INVALID_SESSION_DIRECTORY")
        writeAtomicText(File(directory, MANIFEST_NAME), json)
    }

    companion object {
        private const val IN_PROGRESS_PREFIX = ".inprogress-"
        private const val MANIFEST_NAME = "manifest.json"
        private val lock = Any()
    }
}

/** Same-directory replacement leaves the last committed JSON readable if a write fails. */
internal fun writeAtomicText(destination: File, text: String) {
    val temporary = File(destination.parentFile, destination.name + ".tmp")
    // Remove an interrupted temporary file or symlink without following it.
    Files.deleteIfExists(temporary.toPath())
    Files.createFile(temporary.toPath())
    try {
        FileOutputStream(temporary).use { output ->
            output.write(text.toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        Files.move(temporary.toPath(), destination.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(temporary.toPath())
    }
}

private val uuidPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
internal fun isOpaqueUuid(value: String): Boolean = uuidPattern.matches(value)

internal fun File.isRegularFile(): Boolean = Files.isRegularFile(toPath(), NOFOLLOW_LINKS)
internal fun File.isRealDirectory(): Boolean = Files.isDirectory(toPath(), NOFOLLOW_LINKS)

internal fun File.finalizedTrack(manifest: RecordingSessionManifest, id: TrackId): File? {
    val track = manifest.tracks.find { it.id == id } ?: return null
    if (track.fileName != id.fileName || track.fileStatus == RecordingFileStatus.FAILED) return null
    return File(this, id.fileName).takeIf(File::isRegularFile)
}

private fun deleteTree(file: File) {
    if (file.isRealDirectory()) {
        val children = file.listFiles() ?: throw IOException("SESSION_DELETE_FAILED")
        // Leave the manifest visible if deleting any of the audio files fails.
        children.sortedBy { it.name == "manifest.json" }.forEach(::deleteTree)
    }
    Files.deleteIfExists(file.toPath())
}

/** Recover the recorder's standard 44-byte RIFF PCM16 header and only whole frames. */
private fun readRecoveredWav(file: File, id: TrackId): TrackManifest? {
    if (!file.isRegularFile() || file.length() <= 44L) return null
    val bytes = ByteArray(44)
    try {
        DataInputStream(file.inputStream()).use { it.readFully(bytes) }
    } catch (_: EOFException) {
        return null
    }
    val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    fun hasTag(offset: Int, tag: String) =
        tag.indices.all { bytes[offset + it] == tag[it].code.toByte() }

    val dataBytes = Integer.toUnsignedLong(header.getInt(40))
    val riffSize = Integer.toUnsignedLong(header.getInt(4))
    val channels = header.getShort(22).toInt()
    val sampleRate = header.getInt(24)
    val bytesPerFrame = channels * 2
    if (!hasTag(0, "RIFF") || !hasTag(8, "WAVE") || !hasTag(12, "fmt ") ||
        !hasTag(36, "data") || header.getInt(16) != 16 || header.getShort(20).toInt() != 1 ||
        header.getShort(34).toInt() != 16 || channels < 1 || sampleRate < 1 ||
        header.getShort(32).toInt() != bytesPerFrame ||
        Integer.toUnsignedLong(header.getInt(28)) != sampleRate.toLong() * bytesPerFrame ||
        dataBytes <= 0L || dataBytes % bytesPerFrame != 0L ||
        riffSize != dataBytes + 36L || file.length() != dataBytes + 44L
    ) return null

    return TrackManifest(
        id = id,
        fileName = id.fileName,
        source = when (id) {
            TrackId.MIC -> "AudioRecord"
            TrackId.PLAYBACK -> "AudioPlaybackCapture"
        },
        sampleRateHz = sampleRate,
        channels = channels,
        dataBytes = dataBytes,
        durationMs = dataBytes * 1000L / (bytesPerFrame * sampleRate.toLong()),
        fileStatus = RecordingFileStatus.PARTIAL,
        signalStatus = TrackSignalStatus.UNAVAILABLE
    )
}

private fun validateManifest(manifest: RecordingSessionManifest) {
    require(manifest.schemaVersion == 2) { "UNSUPPORTED_MANIFEST_VERSION" }
    require(isOpaqueUuid(manifest.sessionId)) { "INVALID_SESSION_ID" }
    require(manifest.ruleId == null || isOpaqueUuid(manifest.ruleId)) { "INVALID_RULE_ID" }
    require(manifest.tracks.distinctBy { it.id }.size == manifest.tracks.size) { "DUPLICATE_TRACK" }
    require(manifest.tracks.all { it.fileName == null || it.fileName == it.id.fileName }) {
        "INVALID_TRACK_FILE_NAME"
    }
    Instant.parse(manifest.startedAtUtc)
    manifest.endedAtUtc?.let(Instant::parse)
}

private fun RecordingSessionManifest.toJson() = JSONObject()
    .put("schemaVersion", schemaVersion)
    .put("sessionId", sessionId)
    .put("displayTitle", displayTitle)
    .put("appVersion", appVersion)
    .put("buildType", buildType)
    .put("captureMode", captureMode.name)
    .put("fileStatus", fileStatus.wireName)
    .put("verificationLevel", verificationLevel.wireName)
    .put("terminationReason", terminationReason.wireName)
    .put("startedAtUtc", startedAtUtc)
    .put("endedAtUtc", endedAtUtc ?: JSONObject.NULL)
    .put("durationMs", durationMs)
    .put("audioModeObserved", audioModeObserved ?: JSONObject.NULL)
    .put("communicationDeviceType", communicationDeviceType ?: JSONObject.NULL)
    .put("headsetIsolatedDeclared", headsetIsolatedDeclared)
    .put("remotePeerConfirmedHeardLocal", remotePeerConfirmedHeardLocal)
    .put("ruleId", ruleId ?: JSONObject.NULL)
    .put("failureCode", failureCode ?: JSONObject.NULL)
    .put("tracks", JSONArray().apply { tracks.forEach { put(it.toJson()) } })
    .put("events", JSONArray().apply {
        events.forEach {
            put(JSONObject().put("elapsedMs", it.elapsedMs).put("eventType", it.eventType).put("detail", it.detail))
        }
    })

private fun TrackManifest.toJson() = JSONObject()
    .put("id", id.name)
    .put("fileName", fileName ?: JSONObject.NULL)
    .put("source", source)
    .put("encoding", encoding)
    .put("sampleRateHz", sampleRateHz)
    .put("channels", channels)
    .put("bitsPerSample", bitsPerSample)
    .put("startOffsetMs", startOffsetMs)
    .put("dataBytes", dataBytes)
    .put("durationMs", durationMs)
    .put("fileStatus", fileStatus.wireName)
    .put("signalStatus", signalStatus.wireName)
    .put("sha256", sha256 ?: JSONObject.NULL)
    .put("errorCode", errorCode ?: JSONObject.NULL)
    .put("metrics", metrics.toJson())

private fun TrackMetrics.toJson() = JSONObject()
    .put("sampleCount", sampleCount)
    .put("rmsDbfs", rmsDbfs)
    .put("peakDbfs", peakDbfs)
    .put("maxAbsSample", maxAbsSample)
    .put("zeroSampleRatio", zeroSampleRatio)
    .put("allZeroFrameRatio", allZeroFrameRatio)
    .put("maxConsecutiveZeroMs", maxConsecutiveZeroMs)
    .put("digitalSilenceFloorRatio", digitalSilenceFloorRatio)
    .put("clientSilencedSeen", clientSilencedSeen)
    .put("clientSilencedEverTrue", clientSilencedEverTrue)

private fun JSONObject.toManifest() = RecordingSessionManifest(
    schemaVersion = getInt("schemaVersion"),
    sessionId = getString("sessionId"),
    displayTitle = getString("displayTitle"),
    appVersion = getString("appVersion"),
    buildType = getString("buildType"),
    captureMode = CaptureMode.valueOf(getString("captureMode")),
    fileStatus = readWireValue("fileStatus", RecordingFileStatus.entries, RecordingFileStatus::wireName),
    verificationLevel = readWireValue("verificationLevel", VerificationLevel.entries, VerificationLevel::wireName),
    terminationReason = readWireValue("terminationReason", TerminationReason.entries, TerminationReason::wireName),
    startedAtUtc = getString("startedAtUtc"),
    endedAtUtc = nullableString("endedAtUtc"),
    durationMs = getLong("durationMs"),
    audioModeObserved = if (isNull("audioModeObserved")) null else getInt("audioModeObserved"),
    communicationDeviceType = if (isNull("communicationDeviceType")) null else getInt("communicationDeviceType"),
    headsetIsolatedDeclared = optBoolean("headsetIsolatedDeclared"),
    remotePeerConfirmedHeardLocal = optBoolean("remotePeerConfirmedHeardLocal"),
    ruleId = nullableString("ruleId"),
    failureCode = nullableString("failureCode"),
    tracks = readObjects("tracks") { toTrack() },
    events = readObjects("events") {
        DiagnosticEvent(getLong("elapsedMs"), getString("eventType"), getString("detail"))
    }
)

private fun JSONObject.toTrack() = TrackManifest(
    id = TrackId.valueOf(getString("id")),
    fileName = nullableString("fileName"),
    source = getString("source"),
    encoding = optString("encoding", "pcm_s16le"),
    sampleRateHz = getInt("sampleRateHz"),
    channels = getInt("channels"),
    bitsPerSample = optInt("bitsPerSample", 16),
    startOffsetMs = optLong("startOffsetMs"),
    dataBytes = optLong("dataBytes"),
    durationMs = optLong("durationMs"),
    fileStatus = readWireValue("fileStatus", RecordingFileStatus.entries, RecordingFileStatus::wireName),
    signalStatus = readWireValue("signalStatus", TrackSignalStatus.entries, TrackSignalStatus::wireName),
    sha256 = nullableString("sha256"),
    errorCode = nullableString("errorCode"),
    metrics = if (isNull("metrics")) TrackMetrics() else getJSONObject("metrics").toMetrics()
)

private fun JSONObject.toMetrics() = TrackMetrics(
    sampleCount = optLong("sampleCount"),
    rmsDbfs = optDouble("rmsDbfs", TrackMetrics.SILENCE_FLOOR_DBFS),
    peakDbfs = optDouble("peakDbfs", TrackMetrics.SILENCE_FLOOR_DBFS),
    maxAbsSample = optInt("maxAbsSample"),
    zeroSampleRatio = optDouble("zeroSampleRatio", 1.0),
    allZeroFrameRatio = optDouble("allZeroFrameRatio", 1.0),
    maxConsecutiveZeroMs = optLong("maxConsecutiveZeroMs"),
    digitalSilenceFloorRatio = optDouble("digitalSilenceFloorRatio", 1.0),
    clientSilencedSeen = optBoolean("clientSilencedSeen"),
    clientSilencedEverTrue = optBoolean("clientSilencedEverTrue")
)

private fun JSONObject.nullableString(key: String): String? =
    if (isNull(key)) null else getString(key)

private fun <T> JSONObject.readObjects(key: String, read: JSONObject.() -> T): List<T> {
    if (isNull(key)) return emptyList()
    val array = getJSONArray(key)
    return List(array.length()) { array.getJSONObject(it).read() }
}

private fun <T> JSONObject.readWireValue(key: String, values: List<T>, wireName: (T) -> String): T {
    val value = getString(key)
    return values.find { wireName(it) == value } ?: throw JSONException("INVALID_ENUM_VALUE")
}
