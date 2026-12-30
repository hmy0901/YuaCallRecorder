package com.hmy0901.yuacallrecorder.storage

import com.hmy0901.yuacallrecorder.model.CaptureMode
import com.hmy0901.yuacallrecorder.model.DiagnosticEvent
import com.hmy0901.yuacallrecorder.model.NlsReasonCode
import com.hmy0901.yuacallrecorder.model.RecordingSessionManifest
import com.hmy0901.yuacallrecorder.model.TerminationReason
import com.hmy0901.yuacallrecorder.model.TrackManifest
import com.hmy0901.yuacallrecorder.model.TrackMetrics
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * Strict-allowlist anonymous diagnostic JSON report generator.
 *
 * Unlike `ExportManager.Format.DiagnosticZip` (which includes raw WAV audio, `displayTitle`,
 * `sessionId`, `ruleId`, exact UTC timestamps, and `sha256`), this exporter builds a fresh JSON
 * object exclusively from allowlisted numeric metrics, enums, and sanitized error/event codes.
 *
 * Strictly forbidden (never emitted under any key):
 * `displayTitle`, `sessionId`, `ruleId`, `startedAtUtc`, `endedAtUtc`, `sha256`, `fileName`,
 * file paths, raw audio bytes, notification text, contact names, or phone numbers.
 */
object AnonymousDiagnosticsExporter {

    const val DEFAULT_FILE_NAME = "yua-diagnostic-anonymous.json"
    const val MIME_TYPE = "application/json"

    private const val REDACTED_CODE = "REDACTED_CODE"
    private const val REDACTED_EVENT_TYPE = "REDACTED_EVENT"
    private const val UNKNOWN_SOURCE = "UNKNOWN_SOURCE"
    private const val UNKNOWN_ENCODING = "unknown"
    private const val UNKNOWN_VERSION = "unknown"
    private const val UNKNOWN_BUILD_TYPE = "unknown"

    val ALLOWED_TOP_LEVEL_KEYS: Set<String> = setOf(
        "schemaVersion",
        "appVersion",
        "buildType",
        "captureMode",
        "fileStatus",
        "verificationLevel",
        "terminationReason",
        "durationMs",
        "audioModeObserved",
        "communicationDeviceType",
        "headsetIsolatedDeclared",
        "remotePeerConfirmedHeardLocal",
        "failureCode",
        "tracks",
        "events",
        "nlsReasonCounts"
    )

    val ALLOWED_TRACK_KEYS: Set<String> = setOf(
        "id",
        "source",
        "encoding",
        "sampleRateHz",
        "channels",
        "bitsPerSample",
        "startOffsetMs",
        "dataBytes",
        "durationMs",
        "fileStatus",
        "signalStatus",
        "errorCode",
        "metrics"
    )

    val ALLOWED_EVENT_KEYS: Set<String> = setOf(
        "elapsedMs",
        "eventType",
        "codes"
    )

    val FORBIDDEN_KEYS: Set<String> = setOf(
        "displayTitle",
        "sessionId",
        "ruleId",
        "startedAtUtc",
        "endedAtUtc",
        "sha256",
        "fileName",
        "detail",
        "displayAlias",
        "exactKeyOrAlias",
        "audioSessionId",
        "clientAudioSessionId",
        "path",
        "filePath",
        "uri"
    )

    private val SAFE_VERSION_REGEX = Regex("^[0-9]+\\.[0-9]+\\.[0-9]+(?:-[A-Za-z0-9.]+)?(?:\\+[A-Za-z0-9.]+)?$")
    private val SAFE_BUILD_TYPE_SET = setOf("debug", "release", "benchmark", "staging")
    private val SAFE_CODE_REGEX = Regex("^[A-Z][A-Za-z0-9_:]{1,79}(?:_-?\\d{1,4})?$")
    private val UUID_LIKE_REGEX = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val LONG_DIGIT_RUN_REGEX = Regex("\\d{7,}")
    private val INT_WITH_ENUM_REGEX = Regex("^(-?\\d+)\\(([A-Z][A-Z0-9_]{1,47})\\)$")
    private val SAFE_UNKNOWN_MODE_ENUM_REGEX = Regex("^MODE_UNKNOWN_-?\\d{1,3}$")
    private val SAFE_NUMERIC_DEVICE_ENUM_REGEX = Regex("^TYPE_\\d{1,3}$")

    private val ALLOWED_TRACK_SOURCES: Set<String> = setOf(
        "MIC",
        "DEFAULT",
        "VOICE_RECOGNITION",
        "UNPROCESSED",
        "VOICE_COMMUNICATION_EXPERIMENTAL",
        "AUDIO_PLAYBACK_CAPTURE(MEDIA|GAME|UNKNOWN)"
    )

    private val ALLOWED_ENCODINGS: Set<String> = setOf(
        "pcm_s16le",
        "pcm_float",
        "aac",
        "mp4a-latm"
    )

    private val ALLOWED_CODE_PREFIXES: List<String> = listOf(
        "START_FOREGROUND_",
        "PERMISSION_REVOKED",
        "PROJECTION_",
        "GET_MEDIA_PROJECTION",
        "NO_TRACK_",
        "INSUFFICIENT_STORAGE",
        "WRITE_",
        "MIC_",
        "PLAYBACK_",
        "READ_EX_",
        "START_EX_",
        "AUDIORECORD_",
        "STANDBY_",
        "REAUTH_",
        "CONSENT_",
        "WAV_",
        "DISK_",
        "IO_",
        "LOCAL_",
        "REMOTE_",
        "DUAL_",
        "MEDIA_CONTROL_",
        "CALL_INTEGRITY_",
        "HEADSET_",
        "BLUETOOTH_",
        "SERVICE_TIMEOUT",
        "AUDIO_INIT_FAILED",
        "MP4_",
        "M4A_",
        "EXPORT_",
        "OTA_",
        "NLS_",
        "RULE_",
        "POLICY_",
        "ANON_",
        "UNKNOWN"
    )

    private val ALLOWED_EVENT_TYPES: Set<String> = setOf(
        "SESSION_STARTED",
        "SESSION_STOPPING",
        "SERVICE_ON_TIMEOUT",
        "NOTIFICATION_DISMISSED_REPOSTED",
        "STANDBY_ENTERED",
        "STANDBY_EXITED",
        "STANDBY_REUSED_FOR_CAPTURE",
        "STANDBY_RETURNED_AFTER_CAPTURE",
        "STANDBY_ENTER_FAILED",
        "STANDBY_MIC_UPGRADE_BLOCKED",
        "PROJECTION_READY",
        "PROJECTION_INIT_FAILED",
        "PROJECTION_INIT_EXCEPTION",
        "PROJECTION_CALLBACK_ON_STOP",
        "MIC_SOURCE_EXPERIMENTAL_VOICE_COMM",
        "MIC_INIT_FAILED",
        "MIC_WRITER_OPEN_FAILED",
        "MIC_TRACK_INITIALIZED",
        "MIC_START_NOT_RECORDING",
        "MIC_RECORDING_STARTED",
        "MIC_START_EXCEPTION",
        "MIC_READ_EXCEPTION",
        "MIC_READ_ERROR",
        "MIC_WRITE_FAILED",
        "MIC_TIMESTAMP_FALLBACK",
        "MIC_CLIENT_SILENCED_TRUE",
        "PLAYBACK_CONFIG_FAILED",
        "PLAYBACK_INIT_FAILED",
        "PLAYBACK_WRITER_OPEN_FAILED",
        "PLAYBACK_TRACK_INITIALIZED",
        "PLAYBACK_START_NOT_RECORDING",
        "PLAYBACK_RECORDING_STARTED",
        "PLAYBACK_START_EXCEPTION",
        "PLAYBACK_READ_EXCEPTION",
        "PLAYBACK_READ_ERROR",
        "PLAYBACK_WRITE_FAILED",
        "PLAYBACK_TIMESTAMP_FALLBACK",
        "AUDIO_DIAG_INIT",
        "AUDIO_MODE_CHANGED",
        "COMM_DEVICE_CHANGED",
        "PLAYBACK_CONFIG_CHANGED",
        "RECORDING_CONFIG_CHANGED"
    )

    private val ALLOWED_CAPTURE_MODE_NAMES: Set<String> = CaptureMode.entries.map { it.name }.toSet()
    private val ALLOWED_TERMINATION_REASONS: Set<String> = TerminationReason.entries.map { it.wireName }.toSet()

    private val ALLOWED_AUDIO_MODE_ENUMS: Set<String> = setOf(
        "MODE_NORMAL",
        "MODE_RINGTONE",
        "MODE_IN_CALL",
        "MODE_IN_COMMUNICATION",
        "MODE_CALL_SCREENING",
        "MODE_CALL_REDIRECT",
        "MODE_COMMUNICATION_REDIRECT"
    )

    private val ALLOWED_DEVICE_TYPE_ENUMS: Set<String> = setOf(
        "NONE",
        "TYPE_BUILTIN_EARPIECE",
        "TYPE_BUILTIN_SPEAKER",
        "TYPE_WIRED_HEADSET",
        "TYPE_WIRED_HEADPHONES",
        "TYPE_BLUETOOTH_SCO",
        "TYPE_BLUETOOTH_A2DP",
        "TYPE_USB_DEVICE",
        "TYPE_USB_HEADSET",
        "TYPE_BLE_HEADSET",
        "TYPE_BLE_SPEAKER",
        "TYPE_HEARING_AID"
    )

    private val ALLOWED_FALLBACK_ENUMS: Set<String> = setOf(
        "elapsedRealtimeNanos"
    )

    /**
     * Builds a strictly allowlisted anonymous diagnostic [JSONObject] from [manifest]
     * and optional anonymous [nlsReasonCounts].
     */
    fun buildJson(
        manifest: RecordingSessionManifest,
        nlsReasonCounts: Map<NlsReasonCode, Int> = emptyMap()
    ): JSONObject {
        return JSONObject().apply {
            put("schemaVersion", manifest.schemaVersion)
            put("appVersion", sanitizeAppVersion(manifest.appVersion))
            put("buildType", sanitizeBuildType(manifest.buildType))
            put("captureMode", manifest.captureMode.name)
            put("fileStatus", manifest.fileStatus.wireName)
            put("verificationLevel", manifest.verificationLevel.wireName)
            put("terminationReason", manifest.terminationReason.wireName)
            put("durationMs", manifest.durationMs.coerceAtLeast(0L))
            put("audioModeObserved", manifest.audioModeObserved ?: JSONObject.NULL)
            put("communicationDeviceType", manifest.communicationDeviceType ?: JSONObject.NULL)
            put("headsetIsolatedDeclared", manifest.headsetIsolatedDeclared)
            put("remotePeerConfirmedHeardLocal", manifest.remotePeerConfirmedHeardLocal)
            put("failureCode", sanitizeErrorCode(manifest.failureCode) ?: JSONObject.NULL)

            val tracksArray = JSONArray()
            manifest.tracks.forEach { track ->
                tracksArray.put(buildTrackJson(track))
            }
            put("tracks", tracksArray)

            val eventsArray = JSONArray()
            manifest.events.forEach { event ->
                eventsArray.put(buildEventJson(event))
            }
            put("events", eventsArray)

            put("nlsReasonCounts", buildNlsCountsJson(nlsReasonCounts))
        }
    }

    /**
     * Serializes the strictly allowlisted anonymous diagnostic report as formatted UTF-8 JSON.
     */
    fun exportJsonString(
        manifest: RecordingSessionManifest,
        nlsReasonCounts: Map<NlsReasonCode, Int> = emptyMap(),
        indentSpaces: Int = 2
    ): String {
        val json = buildJson(manifest, nlsReasonCounts)
        return if (indentSpaces > 0) json.toString(indentSpaces) else json.toString()
    }

    /**
     * Writes the strictly allowlisted anonymous diagnostic report to [output] as UTF-8 JSON
     * (suitable for SAF `ACTION_CREATE_DOCUMENT` export).
     */
    fun exportToStream(
        manifest: RecordingSessionManifest,
        output: OutputStream,
        nlsReasonCounts: Map<NlsReasonCode, Int> = emptyMap(),
        indentSpaces: Int = 2
    ) {
        val bytes = exportJsonString(manifest, nlsReasonCounts, indentSpaces)
            .toByteArray(StandardCharsets.UTF_8)
        output.write(bytes)
        output.flush()
    }

    private fun buildTrackJson(track: TrackManifest): JSONObject {
        return JSONObject().apply {
            put("id", track.id.name)
            put("source", sanitizeTrackSource(track.source))
            put("encoding", sanitizeEncoding(track.encoding))
            put("sampleRateHz", track.sampleRateHz.coerceAtLeast(0))
            put("channels", track.channels.coerceAtLeast(0))
            put("bitsPerSample", track.bitsPerSample.coerceAtLeast(0))
            put("startOffsetMs", track.startOffsetMs.coerceAtLeast(0L))
            put("dataBytes", track.dataBytes.coerceAtLeast(0L))
            put("durationMs", track.durationMs.coerceAtLeast(0L))
            put("fileStatus", track.fileStatus.wireName)
            put("signalStatus", track.signalStatus.wireName)
            put("errorCode", sanitizeErrorCode(track.errorCode) ?: JSONObject.NULL)
            put("metrics", buildMetricsJson(track.metrics))
        }
    }

    private fun buildMetricsJson(metrics: TrackMetrics): JSONObject {
        return JSONObject().apply {
            put("sampleCount", metrics.sampleCount.coerceAtLeast(0L))
            put("rmsDbfs", finiteOrDefault(metrics.rmsDbfs, TrackMetrics.SILENCE_FLOOR_DBFS))
            put("peakDbfs", finiteOrDefault(metrics.peakDbfs, TrackMetrics.SILENCE_FLOOR_DBFS))
            put("maxAbsSample", metrics.maxAbsSample.coerceAtLeast(0))
            put("zeroSampleRatio", finiteOrDefault(metrics.zeroSampleRatio, 1.0))
            put("allZeroFrameRatio", finiteOrDefault(metrics.allZeroFrameRatio, 1.0))
            put("maxConsecutiveZeroMs", metrics.maxConsecutiveZeroMs.coerceAtLeast(0L))
            put("digitalSilenceFloorRatio", finiteOrDefault(metrics.digitalSilenceFloorRatio, 1.0))
            put("clientSilencedSeen", metrics.clientSilencedSeen)
            put("clientSilencedEverTrue", metrics.clientSilencedEverTrue)
        }
    }

    private fun buildEventJson(event: DiagnosticEvent): JSONObject {
        val safeEventType = if (event.eventType in ALLOWED_EVENT_TYPES) {
            event.eventType
        } else {
            REDACTED_EVENT_TYPE
        }
        val codes = if (safeEventType == REDACTED_EVENT_TYPE) {
            JSONObject()
        } else {
            parseSafeEventCodes(event.detail)
        }
        return JSONObject().apply {
            put("elapsedMs", event.elapsedMs.coerceAtLeast(0L))
            put("eventType", safeEventType)
            put("codes", codes)
        }
    }

    private fun buildNlsCountsJson(counts: Map<NlsReasonCode, Int>): JSONObject {
        val obj = JSONObject()
        counts.entries
            .sortedBy { it.key.ordinal }
            .forEach { (reason, count) ->
                obj.put(reason.wireName, count.coerceAtLeast(0))
            }
        return obj
    }

    /**
     * Extracts ONLY allowlisted numeric, boolean, integer-array, and enum codes from an event
     * detail string. Free-form text, file paths, session/rule IDs, contact names, and phone
     * numbers are unconditionally dropped.
     */
    private fun parseSafeEventCodes(detail: String): JSONObject {
        val result = JSONObject()
        if (detail.isBlank()) return result

        // Split on top-level commas (not inside `[1, 2, 3]` lists).
        val tokens = splitTopLevelCommas(detail)
        for (rawToken in tokens) {
            val token = rawToken.trim()
            val eqIndex = token.indexOf('=')
            if (eqIndex <= 0 || eqIndex >= token.length - 1) continue

            val key = token.substring(0, eqIndex).trim()
            val value = token.substring(eqIndex + 1).trim()

            when (key) {
                "fgsType", "rate", "ch", "state", "status", "pbCount", "recCount", "count" -> {
                    value.toIntOrNull()?.let { result.put(key, it) }
                }
                "mode" -> {
                    if (value in ALLOWED_CAPTURE_MODE_NAMES) {
                        result.put("captureMode", value)
                    } else {
                        val intVal = value.toIntOrNull()
                        if (intVal != null) {
                            result.put("mode", intVal)
                        } else {
                            val match = INT_WITH_ENUM_REGEX.matchEntire(value)
                            val num = match?.groupValues?.get(1)?.toIntOrNull()
                            val enumName = match?.groupValues?.get(2)
                            if (num != null) {
                                result.put("mode", num)
                                if (enumName != null && (enumName in ALLOWED_AUDIO_MODE_ENUMS || SAFE_UNKNOWN_MODE_ENUM_REGEX.matches(enumName))) {
                                    result.put("modeName", enumName)
                                }
                            }
                        }
                    }
                }
                "deviceType" -> {
                    val intVal = value.toIntOrNull()
                    if (intVal != null) {
                        result.put("deviceType", intVal)
                    } else {
                        val match = INT_WITH_ENUM_REGEX.matchEntire(value)
                        val num = match?.groupValues?.get(1)?.toIntOrNull()
                        val enumName = match?.groupValues?.get(2)
                        if (num != null) {
                            result.put("deviceType", num)
                            if (enumName != null && (enumName in ALLOWED_DEVICE_TYPE_ENUMS || SAFE_NUMERIC_DEVICE_ENUM_REGEX.matches(enumName))) {
                                result.put("deviceTypeName", enumName)
                            }
                        }
                    }
                }
                "anySilenced" -> {
                    parseStrictBoolean(value)?.let { result.put("anySilenced", it) }
                }
                "ownSilenced" -> {
                    val boolVal = parseStrictBoolean(value)
                    if (boolVal != null) {
                        result.put("ownSilenced", boolVal)
                    } else if (value == "unknown") {
                        result.put("ownSilenced", "unknown")
                    }
                }
                "usages", "policies" -> {
                    parseIntList(value)?.let { result.put(key, it) }
                }
                "reason" -> {
                    if (value in ALLOWED_TERMINATION_REASONS) {
                        result.put("reason", value)
                    }
                }
                "source" -> {
                    if (value in ALLOWED_TRACK_SOURCES) {
                        result.put("source", value)
                    }
                }
                "code" -> {
                    val intVal = value.toIntOrNull()
                    if (intVal != null) {
                        result.put("code", intVal)
                    } else {
                        val safeCode = sanitizeErrorCode(value)
                        if (safeCode != null && safeCode != REDACTED_CODE) {
                            result.put("errorCode", safeCode)
                        }
                    }
                }
                "fallback" -> {
                    if (value in ALLOWED_FALLBACK_ENUMS) {
                        result.put("fallback", value)
                    }
                }
                // Explicitly drop sessionId, ruleId, paths, names, and any unknown keys.
                else -> Unit
            }
        }
        return result
    }

    private fun splitTopLevelCommas(input: String): List<String> {
        val parts = mutableListOf<String>()
        var bracketDepth = 0
        var start = 0
        for (i in input.indices) {
            when (input[i]) {
                '[' -> bracketDepth++
                ']' -> if (bracketDepth > 0) bracketDepth--
                ',' -> if (bracketDepth == 0) {
                    parts.add(input.substring(start, i))
                    start = i + 1
                }
            }
        }
        if (start <= input.length) {
            parts.add(input.substring(start))
        }
        return parts
    }

    private fun parseIntList(raw: String): JSONArray? {
        if (!raw.startsWith("[") || !raw.endsWith("]")) return null
        val inner = raw.substring(1, raw.length - 1).trim()
        val arr = JSONArray()
        if (inner.isEmpty()) return arr
        for (part in inner.split(',')) {
            val number = part.trim().toIntOrNull() ?: return null
            arr.put(number)
        }
        return arr
    }

    private fun parseStrictBoolean(raw: String): Boolean? = when (raw) {
        "true" -> true
        "false" -> false
        else -> null
    }

    private fun sanitizeAppVersion(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.length <= 48 && SAFE_VERSION_REGEX.matches(trimmed)) {
            trimmed
        } else {
            UNKNOWN_VERSION
        }
    }

    private fun sanitizeBuildType(raw: String): String {
        val lower = raw.trim().lowercase()
        return if (lower in SAFE_BUILD_TYPE_SET) lower else UNKNOWN_BUILD_TYPE
    }

    private fun sanitizeTrackSource(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed in ALLOWED_TRACK_SOURCES) trimmed else UNKNOWN_SOURCE
    }

    private fun sanitizeEncoding(raw: String): String {
        val trimmed = raw.trim().lowercase()
        return if (trimmed in ALLOWED_ENCODINGS) trimmed else UNKNOWN_ENCODING
    }

    private fun sanitizeErrorCode(raw: String?): String? {
        if (raw == null) return null
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (!SAFE_CODE_REGEX.matches(trimmed)) return REDACTED_CODE
        if (UUID_LIKE_REGEX.containsMatchIn(trimmed)) return REDACTED_CODE
        if (LONG_DIGIT_RUN_REGEX.containsMatchIn(trimmed)) return REDACTED_CODE
        val hasAllowedPrefix = ALLOWED_CODE_PREFIXES.any { trimmed.startsWith(it) }
        return if (hasAllowedPrefix) trimmed else REDACTED_CODE
    }

    private fun finiteOrDefault(value: Double, fallback: Double): Double {
        return if (value.isFinite()) value else fallback
    }
}
