package com.hmy0901.yuacallrecorder.model

/**
 * Shared immutable contracts for YuaCallRecorder v0.1.0-alpha.1.
 * No PII (contact names, notification raw text, LINE chat content) belongs in manifests or logs.
 */
enum class CaptureMode(val labelZhTw: String) {
    MIC_ONLY("僅麥克風"),
    PLAYBACK_ONLY("僅播放擷取"),
    DUAL_DIAGNOSTIC("雙軌診斷（獨立音軌）")
}

enum class CallDirection(val labelZhTw: String) {
    INCOMING("來電"),
    OUTGOING("去電"),
    UNKNOWN("不明")
}

enum class TrackId(val fileName: String) {
    MIC("mic.wav"),
    PLAYBACK("playback.wav")
}

enum class RecordingFileStatus(val wireName: String, val labelZhTw: String) {
    COMPLETE("complete", "已完成"),
    PARTIAL("partial", "部分完成"),
    FAILED("failed", "失敗")
}

enum class TrackSignalStatus(val wireName: String, val labelZhTw: String) {
    ACTIVE_SIGNAL("active_signal", "偵測到有效訊號"),
    SILENCE_OR_ZERO("silence_or_zero", "靜音或全零"),
    NO_REMOTE_SIGNAL("no_remote_signal", "未偵測到遠端語音"),
    UNAVAILABLE("unavailable", "不可用"),
    API_REJECTED("api_rejected", "API 拒絕"),
    NOT_REQUESTED("not_requested", "未啟用")
}

enum class VerificationLevel(val wireName: String, val labelZhTw: String) {
    LEVEL_1_TRUE_DUAL_DIGITAL("level_1_true_dual_digital", "Level 1：真正雙向數位音訊（須經耳機隔離與對端聽感確認）"),
    LEVEL_2_LOCAL_ONLY("level_2_local_only", "Level 2：僅本地單方音訊"),
    LEVEL_2_REMOTE_ONLY("level_2_remote_only", "Level 2：僅遠端單方音訊"),
    LEVEL_3_ACOUSTIC_COUPLING("level_3_acoustic_coupling", "Level 3：擴音環境收音（非雙向數位音訊）"),
    LEVEL_4_SILENCE_OR_ZERO("level_4_silence_or_zero", "Level 4：靜音／零資料"),
    LEVEL_5_API_REJECTED("level_5_api_rejected", "Level 5：不支援／API 拒絕"),
    UNKNOWN_NEEDS_HEADSET_CHECK("unknown_needs_headset_check", "待確認（未完成耳機隔離對照）")
}

enum class TerminationReason(val wireName: String, val labelZhTw: String) {
    USER_STOPPED("USER_STOPPED", "使用者停止"),
    PROJECTION_STOPPED("PROJECTION_STOPPED", "系統停止 MediaProjection"),
    INSUFFICIENT_STORAGE("INSUFFICIENT_STORAGE", "儲存空間不足"),
    WRITE_IO_ERROR("WRITE_IO_ERROR", "寫入失敗"),
    SERVICE_TIMEOUT("SERVICE_TIMEOUT", "前景服務逾時停止"),
    PERMISSION_REVOKED("PERMISSION_REVOKED", "權限被撤銷"),
    AUDIO_INIT_FAILED("AUDIO_INIT_FAILED", "音訊初始化失敗"),
    PROCESS_RECOVERED("PROCESS_RECOVERED", "程序異常中斷後復原"),
    UNKNOWN("UNKNOWN", "未知原因")
}

data class TrackMetrics(
    val sampleCount: Long = 0L,
    val rmsDbfs: Double = SILENCE_FLOOR_DBFS,
    val peakDbfs: Double = SILENCE_FLOOR_DBFS,
    val maxAbsSample: Int = 0,
    val zeroSampleRatio: Double = 1.0,
    val allZeroFrameRatio: Double = 1.0,
    val maxConsecutiveZeroMs: Long = 0L,
    val digitalSilenceFloorRatio: Double = 1.0,
    val clientSilencedSeen: Boolean = false,
    val clientSilencedEverTrue: Boolean = false
) {
    companion object {
        const val SILENCE_FLOOR_DBFS = -120.0
    }
}

data class TrackManifest(
    val id: TrackId,
    val fileName: String?,
    val source: String,
    val encoding: String = "pcm_s16le",
    val sampleRateHz: Int,
    val channels: Int,
    val bitsPerSample: Int = 16,
    val startOffsetMs: Long = 0L,
    val dataBytes: Long = 0L,
    val durationMs: Long = 0L,
    val fileStatus: RecordingFileStatus,
    val signalStatus: TrackSignalStatus,
    val sha256: String? = null,
    val errorCode: String? = null,
    val metrics: TrackMetrics = TrackMetrics()
)

data class DiagnosticEvent(
    val elapsedMs: Long,
    val eventType: String,
    val detail: String
)

data class RecordingSessionManifest(
    val schemaVersion: Int = 2,
    val sessionId: String,
    val displayTitle: String,
    val appVersion: String,
    val buildType: String,
    val captureMode: CaptureMode,
    val fileStatus: RecordingFileStatus,
    val verificationLevel: VerificationLevel,
    val terminationReason: TerminationReason,
    val startedAtUtc: String,
    val endedAtUtc: String?,
    val durationMs: Long,
    val audioModeObserved: Int? = null,
    val communicationDeviceType: Int? = null,
    val headsetIsolatedDeclared: Boolean = false,
    val remotePeerConfirmedHeardLocal: Boolean = false,
    val ruleId: String? = null,
    val failureCode: String? = null,
    val tracks: List<TrackManifest> = emptyList(),
    val events: List<DiagnosticEvent> = emptyList()
)

data class RecordingSessionSummary(
    val sessionId: String,
    val displayTitle: String,
    val startedAtUtc: String,
    val durationMs: Long,
    val captureMode: CaptureMode,
    val fileStatus: RecordingFileStatus,
    val verificationLevel: VerificationLevel,
    val terminationReason: TerminationReason,
    val hasMicTrack: Boolean,
    val hasPlaybackTrack: Boolean,
    val totalBytes: Long,
    val failureCode: String? = null
)

data class ContactRule(
    val ruleId: String,
    val displayAlias: String,
    val enabled: Boolean = true,
    val allowIncoming: Boolean = true,
    val allowOutgoing: Boolean = false,
    val exactKeyOrAlias: String,
    val verifiedStableId: Boolean = false
)

enum class CandidateConfidence(val labelZhTw: String) {
    NONE("無符合"),
    AMBIGUOUS("模糊／多筆相符（已拒絕自動觸發）"),
    UNVERIFIED_NOTIFICATION("未驗證的通知候選（僅提示手動開始）"),
    EXACT_USER_CONFIRMED_ALIAS("使用者指定完整別名相符（仍須手動點擊確認）")
}

data class CallCandidate(
    val packageName: String,
    val observedAtElapsedMs: Long,
    val isCallCategory: Boolean,
    val callStyleType: Int?,
    val matchedRuleId: String?,
    val direction: CallDirection,
    val confidence: CandidateConfidence,
    val reasonCode: String
)

data class ConsentState(
    val legalConsentAccepted: Boolean = false,
    val privacyLocalStorageAccepted: Boolean = false,
    val unverifiedDualAudioAcknowledged: Boolean = false,
    val nlsOptInEnabled: Boolean = false,
    val candidatePromptEnabled: Boolean = false
) {
    val canProceedToApp: Boolean
        get() = legalConsentAccepted && privacyLocalStorageAccepted && unverifiedDualAudioAcknowledged
}

data class LiveCaptureState(
    val isRecording: Boolean = false,
    val activeSessionId: String? = null,
    val captureMode: CaptureMode = CaptureMode.DUAL_DIAGNOSTIC,
    val elapsedMs: Long = 0L,
    val audioMode: Int? = null,
    val commDeviceType: Int? = null,
    val micMetrics: TrackMetrics = TrackMetrics(),
    val playbackMetrics: TrackMetrics = TrackMetrics(),
    val provisionalLevel: VerificationLevel = VerificationLevel.UNKNOWN_NEEDS_HEADSET_CHECK,
    val lastError: String? = null,
    val projectionActive: Boolean = false,
    val standbyActive: Boolean = false,
    val standbyNeedsReauth: Boolean = false,
    val standbyStopReason: String? = null
)

/**
 * Source category for Route C (Samsung Screen Recording manual import).
 * Always labeled honestly as a mixed/imported audio track, never Level 1 dual-track digital.
 */
data class ImportedAudioTrackInfo(
    val trackIndex: Int,
    val mimeType: String,
    val sampleRateHz: Int,
    val channels: Int,
    val durationUs: Long,
    val supportedForLosslessM4a: Boolean,
    val unsupportedReason: String? = null
)

data class ImportedAudioRecord(
    val importId: String,
    val displayTitle: String,
    val fileName: String,
    val sourceLabel: String = "三星錄影匯入／混合音軌",
    val originalTrackIndex: Int,
    val mimeType: String,
    val sampleRateHz: Int,
    val channels: Int,
    val durationMs: Long,
    val sizeBytes: Long,
    val sha256: String,
    val importedAtUtc: String
)

enum class NlsReasonCode(val wireName: String, val labelZhTw: String) {
    IGNORED_NOT_LINE("IGNORED_NOT_LINE", "非 LINE 通知"),
    PROMPT_DISABLED("PROMPT_DISABLED", "候選提醒目前關閉"),
    NO_POST_NOTIF_PERM("NO_POST_NOTIF_PERM", "缺少通知權限"),
    APP_NOTIFICATIONS_DISABLED("APP_NOTIFICATIONS_DISABLED", "App 通知總開關關閉"),
    CHANNEL_BLOCKED("CHANNEL_BLOCKED", "候選通知頻道已被關閉"),
    GROUP_SUMMARY("GROUP_SUMMARY", "群組摘要通知"),
    MISSING_EXTRAS("MISSING_EXTRAS", "通知無可用 extras"),
    MISSING_CALL_CATEGORY("MISSING_CALL_CATEGORY", "非通話類別通知"),
    NOT_CALL_STYLE("NOT_CALL_STYLE", "非 CallStyle 通知樣式"),
    UNSUPPORTED_API_LEVEL("UNSUPPORTED_API_LEVEL", "系統低於 API 34"),
    NOT_INCOMING_CALL_TYPE("NOT_INCOMING_CALL_TYPE", "非明確來電型別"),
    MISSING_CALL_PERSON("MISSING_CALL_PERSON", "缺少來電聯絡人欄位"),
    AMBIGUOUS_PEOPLE("AMBIGUOUS_PEOPLE", "多人或身份欄位不一致"),
    MASKED_OR_MISSING_IDENTITY("MASKED_OR_MISSING_IDENTITY", "聯絡人身份被遮罩或空白"),
    NO_EXACT_RULE("NO_EXACT_RULE", "未符合任何指定規則"),
    DIRECTION_DISABLED("DIRECTION_DISABLED", "該規則未啟用來電提醒"),
    AMBIGUOUS_RULE_MATCH("AMBIGUOUS_RULE_MATCH", "同名或多筆規則衝突"),
    PROCESSING_ERROR("PROCESSING_ERROR", "通知處理例外"),
    RULE_MATCHED_POSTED("RULE_MATCHED_POSTED", "命中規則並已送出提示通知")
}
