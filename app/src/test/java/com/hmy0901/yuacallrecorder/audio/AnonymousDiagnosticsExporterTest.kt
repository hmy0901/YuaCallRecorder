package com.hmy0901.yuacallrecorder.audio

import com.hmy0901.yuacallrecorder.model.CaptureMode
import com.hmy0901.yuacallrecorder.model.DiagnosticEvent
import com.hmy0901.yuacallrecorder.model.NlsReasonCode
import com.hmy0901.yuacallrecorder.model.RecordingFileStatus
import com.hmy0901.yuacallrecorder.model.RecordingSessionManifest
import com.hmy0901.yuacallrecorder.model.TerminationReason
import com.hmy0901.yuacallrecorder.model.TrackId
import com.hmy0901.yuacallrecorder.model.TrackManifest
import com.hmy0901.yuacallrecorder.model.TrackMetrics
import com.hmy0901.yuacallrecorder.model.TrackSignalStatus
import com.hmy0901.yuacallrecorder.model.VerificationLevel
import com.hmy0901.yuacallrecorder.storage.AnonymousDiagnosticsExporter
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

class AnonymousDiagnosticsExporterTest {

    @Test
    fun exportJson_stripsAllSentinelPiiAndForbiddenKeys_whilePreservingMetricsAndNlsCounts() {
        val sentinelName = "王小明"
        val sentinelPhone = "0912345678"
        val sentinelSecretText = "秘密通話內容"
        val sentinelPath = "/data/user/0/com.hmy0901.yuacallrecorder/no_backup/recordings/a1b2c3"
        val sentinelRuleId = "secret-rule-uuid"
        val sentinelSessionId = "11111111-2222-3333-4444-555555555555"
        val sentinelStartedUtc = "2026-12-30T11:22:33.456Z"
        val sentinelEndedUtc = "2026-12-30T11:25:44.789Z"
        val sentinelSha256 = "deadbeefcafebabe0123456789abcdef0123456789abcdef0123456789abcdef"

        val micMetrics = TrackMetrics(
            sampleCount = 480_000L,
            rmsDbfs = -18.25,
            peakDbfs = -4.5,
            maxAbsSample = 19_500,
            zeroSampleRatio = 0.012,
            allZeroFrameRatio = 0.005,
            maxConsecutiveZeroMs = 40L,
            digitalSilenceFloorRatio = 0.02,
            clientSilencedSeen = true,
            clientSilencedEverTrue = true
        )
        val playbackMetrics = TrackMetrics(
            sampleCount = 960_000L,
            rmsDbfs = TrackMetrics.SILENCE_FLOOR_DBFS,
            peakDbfs = TrackMetrics.SILENCE_FLOOR_DBFS,
            maxAbsSample = 0,
            zeroSampleRatio = 1.0,
            allZeroFrameRatio = 1.0,
            maxConsecutiveZeroMs = 10_000L,
            digitalSilenceFloorRatio = 1.0,
            clientSilencedSeen = false,
            clientSilencedEverTrue = false
        )

        val manifest = RecordingSessionManifest(
            schemaVersion = 2,
            sessionId = sentinelSessionId,
            displayTitle = "$sentinelName $sentinelPhone $sentinelSecretText",
            appVersion = "0.1.0-alpha.2",
            buildType = "release",
            captureMode = CaptureMode.DUAL_DIAGNOSTIC,
            fileStatus = RecordingFileStatus.COMPLETE,
            verificationLevel = VerificationLevel.LEVEL_4_SILENCE_OR_ZERO,
            terminationReason = TerminationReason.USER_STOPPED,
            startedAtUtc = sentinelStartedUtc,
            endedAtUtc = sentinelEndedUtc,
            durationMs = 10_000L,
            audioModeObserved = 3,
            communicationDeviceType = 22,
            headsetIsolatedDeclared = true,
            remotePeerConfirmedHeardLocal = true,
            ruleId = sentinelRuleId,
            failureCode = "MIC_FGS_BG_BLOCKED_ENTERED_STANDBY",
            tracks = listOf(
                TrackManifest(
                    id = TrackId.MIC,
                    fileName = "$sentinelPath/mic.wav",
                    source = "MIC",
                    encoding = "pcm_s16le",
                    sampleRateHz = 48_000,
                    channels = 1,
                    bitsPerSample = 16,
                    startOffsetMs = 12L,
                    dataBytes = 960_000L,
                    durationMs = 10_000L,
                    fileStatus = RecordingFileStatus.COMPLETE,
                    signalStatus = TrackSignalStatus.ACTIVE_SIGNAL,
                    sha256 = sentinelSha256,
                    errorCode = "MIC_INIT_EX_SecurityException",
                    metrics = micMetrics
                ),
                TrackManifest(
                    id = TrackId.PLAYBACK,
                    fileName = "playback.wav",
                    source = "AUDIO_PLAYBACK_CAPTURE(MEDIA|GAME|UNKNOWN)",
                    encoding = "pcm_s16le",
                    sampleRateHz = 48_000,
                    channels = 2,
                    bitsPerSample = 16,
                    startOffsetMs = 0L,
                    dataBytes = 1_920_000L,
                    durationMs = 10_000L,
                    fileStatus = RecordingFileStatus.COMPLETE,
                    signalStatus = TrackSignalStatus.NO_REMOTE_SIGNAL,
                    sha256 = sentinelSha256,
                    errorCode = "$sentinelPhone $sentinelPath $sentinelRuleId",
                    metrics = playbackMetrics
                )
            ),
            events = listOf(
                DiagnosticEvent(
                    elapsedMs = 10L,
                    eventType = "MIC_TRACK_INITIALIZED",
                    detail = "source=MIC,rate=48000,ch=1,sessionId=987654,name=$sentinelName"
                ),
                DiagnosticEvent(
                    elapsedMs = 50L,
                    eventType = "AUDIO_MODE_CHANGED",
                    detail = "mode=3(MODE_IN_COMMUNICATION),phone=$sentinelPhone,path=$sentinelPath"
                ),
                DiagnosticEvent(
                    elapsedMs = 80L,
                    eventType = "PLAYBACK_CONFIG_CHANGED",
                    detail = "count=2,usages=[2, 1],policies=[3],note=$sentinelSecretText"
                ),
                DiagnosticEvent(
                    elapsedMs = 120L,
                    eventType = "RECORDING_CONFIG_CHANGED",
                    detail = "count=1,anySilenced=true,ownSilenced=true,ruleId=$sentinelRuleId"
                ),
                DiagnosticEvent(
                    elapsedMs = 200L,
                    eventType = "MALICIOUS_$sentinelName",
                    detail = "$sentinelSecretText $sentinelPhone $sentinelPath $sentinelRuleId"
                )
            )
        )

        val nlsCounts = mapOf(
            NlsReasonCode.IGNORED_NOT_LINE to 14,
            NlsReasonCode.NOT_CALL_STYLE to 3,
            NlsReasonCode.NO_EXACT_RULE to 2,
            NlsReasonCode.RULE_MATCHED_POSTED to 1
        )

        val exportedString = AnonymousDiagnosticsExporter.exportJsonString(manifest, nlsCounts)

        // 1. Assert ZERO sentinel PII strings appear anywhere in the exported JSON.
        val sentinels = listOf(
            sentinelName,
            sentinelPhone,
            sentinelSecretText,
            sentinelPath,
            "/data/user/0",
            sentinelRuleId,
            sentinelSessionId,
            sentinelStartedUtc,
            sentinelEndedUtc,
            sentinelSha256,
            "987654",
            "mic.wav",
            "playback.wav"
        )
        for (sentinel in sentinels) {
            assertFalse(
                "Exported anonymous report must NEVER contain sentinel: $sentinel",
                exportedString.contains(sentinel)
            )
        }

        val root = JSONObject(exportedString)

        // 2. Assert strict key allowlist & zero forbidden keys anywhere in the JSON tree.
        val allKeys = collectAllKeys(root)
        for (forbidden in AnonymousDiagnosticsExporter.FORBIDDEN_KEYS) {
            assertFalse(
                "Exported anonymous report must NEVER contain forbidden key: $forbidden",
                forbidden in allKeys
            )
        }
        val topLevelKeys = root.keys().asSequence().toSet()
        assertEquals(AnonymousDiagnosticsExporter.ALLOWED_TOP_LEVEL_KEYS, topLevelKeys)

        // 3. Assert all allowlisted session metadata fields are preserved accurately.
        assertEquals(2, root.getInt("schemaVersion"))
        assertEquals("0.1.0-alpha.2", root.getString("appVersion"))
        assertEquals("release", root.getString("buildType"))
        assertEquals("DUAL_DIAGNOSTIC", root.getString("captureMode"))
        assertEquals("complete", root.getString("fileStatus"))
        assertEquals("level_4_silence_or_zero", root.getString("verificationLevel"))
        assertEquals("USER_STOPPED", root.getString("terminationReason"))
        assertEquals(10_000L, root.getLong("durationMs"))
        assertEquals(3, root.getInt("audioModeObserved"))
        assertEquals(22, root.getInt("communicationDeviceType"))
        assertTrue(root.getBoolean("headsetIsolatedDeclared"))
        assertTrue(root.getBoolean("remotePeerConfirmedHeardLocal"))
        assertEquals("MIC_FGS_BG_BLOCKED_ENTERED_STANDBY", root.getString("failureCode"))

        // 4. Assert all track metrics and structural fields are preserved while unsafe errorCode is redacted.
        val tracks = root.getJSONArray("tracks")
        assertEquals(2, tracks.length())
        for (i in 0 until tracks.length()) {
            val trackObj = tracks.getJSONObject(i)
            val trackKeys = trackObj.keys().asSequence().toSet()
            assertEquals(AnonymousDiagnosticsExporter.ALLOWED_TRACK_KEYS, trackKeys)
        }

        val micTrack = tracks.getJSONObject(0)
        assertEquals("MIC", micTrack.getString("id"))
        assertEquals("MIC", micTrack.getString("source"))
        assertEquals("pcm_s16le", micTrack.getString("encoding"))
        assertEquals(48_000, micTrack.getInt("sampleRateHz"))
        assertEquals(1, micTrack.getInt("channels"))
        assertEquals(16, micTrack.getInt("bitsPerSample"))
        assertEquals(12L, micTrack.getLong("startOffsetMs"))
        assertEquals(960_000L, micTrack.getLong("dataBytes"))
        assertEquals(10_000L, micTrack.getLong("durationMs"))
        assertEquals("complete", micTrack.getString("fileStatus"))
        assertEquals("active_signal", micTrack.getString("signalStatus"))
        assertEquals("MIC_INIT_EX_SecurityException", micTrack.getString("errorCode"))

        val micMetricsObj = micTrack.getJSONObject("metrics")
        assertEquals(480_000L, micMetricsObj.getLong("sampleCount"))
        assertEquals(-18.25, micMetricsObj.getDouble("rmsDbfs"), 0.0001)
        assertEquals(-4.5, micMetricsObj.getDouble("peakDbfs"), 0.0001)
        assertEquals(19_500, micMetricsObj.getInt("maxAbsSample"))
        assertEquals(0.012, micMetricsObj.getDouble("zeroSampleRatio"), 0.0001)
        assertEquals(0.005, micMetricsObj.getDouble("allZeroFrameRatio"), 0.0001)
        assertEquals(40L, micMetricsObj.getLong("maxConsecutiveZeroMs"))
        assertEquals(0.02, micMetricsObj.getDouble("digitalSilenceFloorRatio"), 0.0001)
        assertTrue(micMetricsObj.getBoolean("clientSilencedSeen"))
        assertTrue(micMetricsObj.getBoolean("clientSilencedEverTrue"))

        val pbTrack = tracks.getJSONObject(1)
        assertEquals("PLAYBACK", pbTrack.getString("id"))
        assertEquals("REDACTED_CODE", pbTrack.getString("errorCode"))
        assertEquals(960_000L, pbTrack.getJSONObject("metrics").getLong("sampleCount"))

        // 5. Assert sanitized events preserve numeric/enum codes while dropping unsafe text & sessionId.
        val events = root.getJSONArray("events")
        assertEquals(5, events.length())

        val ev0 = events.getJSONObject(0)
        assertEquals(10L, ev0.getLong("elapsedMs"))
        assertEquals("MIC_TRACK_INITIALIZED", ev0.getString("eventType"))
        assertEquals("MIC", ev0.getJSONObject("codes").getString("source"))
        assertEquals(48_000, ev0.getJSONObject("codes").getInt("rate"))
        assertEquals(1, ev0.getJSONObject("codes").getInt("ch"))
        assertFalse(ev0.getJSONObject("codes").has("sessionId"))
        assertFalse(ev0.getJSONObject("codes").has("name"))

        val ev1 = events.getJSONObject(1)
        assertEquals(3, ev1.getJSONObject("codes").getInt("mode"))
        assertEquals("MODE_IN_COMMUNICATION", ev1.getJSONObject("codes").getString("modeName"))

        val ev2 = events.getJSONObject(2)
        assertEquals(2, ev2.getJSONObject("codes").getInt("count"))
        assertEquals(2, ev2.getJSONObject("codes").getJSONArray("usages").getInt(0))
        assertEquals(1, ev2.getJSONObject("codes").getJSONArray("usages").getInt(1))
        assertEquals(3, ev2.getJSONObject("codes").getJSONArray("policies").getInt(0))

        val ev3 = events.getJSONObject(3)
        assertTrue(ev3.getJSONObject("codes").getBoolean("anySilenced"))
        assertTrue(ev3.getJSONObject("codes").getBoolean("ownSilenced"))

        val ev4 = events.getJSONObject(4)
        assertEquals("REDACTED_EVENT", ev4.getString("eventType"))
        assertEquals(0, ev4.getJSONObject("codes").length())

        // 6. Assert all anonymous NLS reason counts are preserved accurately.
        val nlsObj = root.getJSONObject("nlsReasonCounts")
        assertEquals(14, nlsObj.getInt(NlsReasonCode.IGNORED_NOT_LINE.wireName))
        assertEquals(3, nlsObj.getInt(NlsReasonCode.NOT_CALL_STYLE.wireName))
        assertEquals(2, nlsObj.getInt(NlsReasonCode.NO_EXACT_RULE.wireName))
        assertEquals(1, nlsObj.getInt(NlsReasonCode.RULE_MATCHED_POSTED.wireName))
    }

    @Test
    fun exportJson_redactsInjectedPiiInFailureCodeSourceVersionAndNonFiniteMetrics() {
        val manifest = RecordingSessionManifest(
            schemaVersion = 2,
            sessionId = "secret-session",
            displayTitle = "王小明 0912345678",
            appVersion = "/data/user/0/王小明",
            buildType = "秘密通話內容",
            captureMode = CaptureMode.MIC_ONLY,
            fileStatus = RecordingFileStatus.FAILED,
            verificationLevel = VerificationLevel.LEVEL_5_API_REJECTED,
            terminationReason = TerminationReason.AUDIO_INIT_FAILED,
            startedAtUtc = "2026-12-30T00:00:00Z",
            endedAtUtc = null,
            durationMs = -50L,
            failureCode = "MIC_0912345678",
            tracks = listOf(
                TrackManifest(
                    id = TrackId.MIC,
                    fileName = null,
                    source = "/data/user/0/王小明",
                    encoding = "secret-rule-uuid",
                    sampleRateHz = -1,
                    channels = -1,
                    fileStatus = RecordingFileStatus.FAILED,
                    signalStatus = TrackSignalStatus.API_REJECTED,
                    errorCode = "MIC_secret-rule-uuid",
                    metrics = TrackMetrics(
                        sampleCount = 0L,
                        rmsDbfs = Double.NaN,
                        peakDbfs = Double.POSITIVE_INFINITY,
                        zeroSampleRatio = Double.NEGATIVE_INFINITY
                    )
                )
            ),
            events = listOf(
                DiagnosticEvent(
                    elapsedMs = 5L,
                    eventType = "COMM_DEVICE_CHANGED",
                    detail = "deviceType=22(TYPE_0912345678)"
                )
            )
        )

        val out = ByteArrayOutputStream()
        AnonymousDiagnosticsExporter.exportToStream(manifest, out)
        val text = out.toString(StandardCharsets.UTF_8.name())

        assertFalse(text.contains("王小明"))
        assertFalse(text.contains("0912345678"))
        assertFalse(text.contains("秘密通話內容"))
        assertFalse(text.contains("/data/user/0"))
        assertFalse(text.contains("secret-rule-uuid"))

        val root = JSONObject(text)
        assertEquals("unknown", root.getString("appVersion"))
        assertEquals("unknown", root.getString("buildType"))
        assertEquals(0L, root.getLong("durationMs"))
        assertEquals("REDACTED_CODE", root.getString("failureCode"))

        val track = root.getJSONArray("tracks").getJSONObject(0)
        assertEquals("UNKNOWN_SOURCE", track.getString("source"))
        assertEquals("unknown", track.getString("encoding"))
        assertEquals("REDACTED_CODE", track.getString("errorCode"))
        assertEquals(
            TrackMetrics.SILENCE_FLOOR_DBFS,
            track.getJSONObject("metrics").getDouble("rmsDbfs"),
            0.001
        )
    }

    private fun collectAllKeys(node: Any?): Set<String> {
        val keys = mutableSetOf<String>()
        when (node) {
            is JSONObject -> {
                val iter = node.keys()
                while (iter.hasNext()) {
                    val key = iter.next()
                    keys.add(key)
                    keys.addAll(collectAllKeys(node.opt(key)))
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    keys.addAll(collectAllKeys(node.opt(i)))
                }
            }
        }
        return keys
    }
}
