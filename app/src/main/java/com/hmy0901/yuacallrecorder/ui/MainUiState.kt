package com.hmy0901.yuacallrecorder.ui

import com.hmy0901.yuacallrecorder.BuildConfig
import com.hmy0901.yuacallrecorder.model.ImportedAudioRecord
import com.hmy0901.yuacallrecorder.model.CallCandidate
import com.hmy0901.yuacallrecorder.model.CaptureMode
import com.hmy0901.yuacallrecorder.model.ConsentState
import com.hmy0901.yuacallrecorder.model.ContactRule
import com.hmy0901.yuacallrecorder.model.LiveCaptureState
import com.hmy0901.yuacallrecorder.model.NlsReasonCode
import com.hmy0901.yuacallrecorder.model.RecordingSessionSummary
import com.hmy0901.yuacallrecorder.model.TrackId

enum class AppTab(val label: String) {
    HOME("首頁"),
    RULES("指定對象"),
    RECORDINGS("錄音紀錄"),
    SETTINGS("設定與關於")
}

enum class UpdateChannelOption(val labelZhTw: String) {
    STABLE("正式版（Stable）"),
    PREVIEW("預覽版（Preview）")
}

enum class UpdateUiPhase {
    IDLE,
    CHECKING,
    UP_TO_DATE,
    AVAILABLE,
    DOWNLOADING,
    VERIFYING,
    READY_TO_INSTALL,
    PERMISSION_REQUIRED,
    ERROR
}

data class UpdatePanelState(
    val currentVersionName: String = BuildConfig.VERSION_NAME,
    val currentVersionCode: Long = BuildConfig.VERSION_CODE.toLong(),
    val channel: UpdateChannelOption = UpdateChannelOption.PREVIEW,
    val autoCheckEnabled: Boolean = true,
    val lastCheckedLabel: String = "尚未檢查",
    val phase: UpdateUiPhase = UpdateUiPhase.IDLE,
    val noStableReleaseYet: Boolean = false,
    val availableVersionName: String? = null,
    val availableVersionCode: Long? = null,
    val availableIsPrerelease: Boolean = false,
    val availableSizeBytes: Long? = null,
    val availableChangelog: String? = null,
    val downloadProgressPercent: Int? = null,
    val downloadedBytesLabel: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val isDeferredDueToRecording: Boolean = false,
    val isReleaseSigningBuild: Boolean = false
)

interface UpdatePanelActions {
    fun onSelectChannel(channel: UpdateChannelOption)
    fun onToggleAutoCheck(enabled: Boolean)
    fun onCheckNow()
    fun onStartDownload()
    fun onCancelDownload()
    fun onRetry()
    fun onRequestInstallPermission()
    fun onConfirmInstall()
}

data class PermissionStatusState(
    val recordAudioGranted: Boolean = false,
    val postNotificationsGranted: Boolean = false,
    val nlsEnabled: Boolean = false,
    val nlsConnected: Boolean = false,
    val candidateChannelEnabled: Boolean = true,
    val recordingChannelEnabled: Boolean = true
)

data class MainUiState(
    val consent: ConsentState = ConsentState(),
    val permissions: PermissionStatusState = PermissionStatusState(),
    val liveCapture: LiveCaptureState = LiveCaptureState(),
    val rules: List<ContactRule> = emptyList(),
    val recordings: List<RecordingSessionSummary> = emptyList(),
    val activePlaybackSessionId: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val candidateBanner: CallCandidate? = null,
    val updatePanel: UpdatePanelState = UpdatePanelState(),
    val nlsReasonCounts: Map<NlsReasonCode, Int> = emptyMap(),
    val importedRecordings: List<ImportedAudioRecord> = emptyList(),
    val activePlaybackTrackId: TrackId? = null,
    val activePlaybackImportId: String? = null,
    val lastSessionSummary: RecordingSessionSummary? = null,
    val isImportingVideo: Boolean = false,
    val importStatusMessage: String? = null
)

interface MainUiActions {
    fun onConsentChanged(consent: ConsentState)
    fun onContinueAfterConsent()
    fun onRequestRecordAudioPermission()
    fun onRequestNotificationPermission()
    fun onOpenNotificationAccessSettings()
    fun onRequestMediaProjection()
    fun onSelectCaptureMode(mode: CaptureMode)
    fun onStartCapture(mode: CaptureMode)
    fun onStopCapture()
    fun onConfirmCandidate(candidate: CallCandidate)
    fun onCreateRule(
        displayAlias: String,
        exactKeyOrAlias: String,
        allowIncoming: Boolean,
        allowOutgoing: Boolean
    )
    fun onUpdateRule(rule: ContactRule)
    fun onDeleteRule(ruleId: String)
    fun onStartPlayback(sessionId: String)
    fun onStopPlayback()
    fun onRenameRecording(sessionId: String, displayTitle: String)
    fun onExportTrack(sessionId: String, trackId: TrackId)
    fun onExportDiagnosticZip(sessionId: String)
    fun onShareRecording(sessionId: String)
    fun onDeleteRecording(sessionId: String)
    fun onEnterStandby() = Unit
    fun onExitStandby() = Unit
    fun onStartPlaybackTrack(sessionId: String, trackId: TrackId) = Unit
    fun onExportAnonymousDiagnostics(sessionId: String) = Unit
    fun onCopyAnonymousDiagnostics(sessionId: String) = Unit
    fun onResetNlsDiagnostics() = Unit
    fun onImportSamsungVideo() = Unit
    fun onPlayImportedAudio(importId: String) = Unit
    fun onExportImportedAudio(importId: String) = Unit
    fun onDeleteImportedAudio(importId: String) = Unit
    fun onOpenQuickTestGuide() = Unit
}
