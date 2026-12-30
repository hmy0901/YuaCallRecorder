package com.hmy0901.yuacallrecorder

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.hmy0901.yuacallrecorder.audio.DiagnosticCaptureService
import com.hmy0901.yuacallrecorder.audio.RecordingSessionController
import com.hmy0901.yuacallrecorder.model.CallCandidate
import com.hmy0901.yuacallrecorder.model.CaptureMode
import com.hmy0901.yuacallrecorder.model.ConsentState
import com.hmy0901.yuacallrecorder.model.ContactRule
import com.hmy0901.yuacallrecorder.model.RecordingFileStatus
import com.hmy0901.yuacallrecorder.model.TrackId
import com.hmy0901.yuacallrecorder.notifications.LineCallNotificationListener
import com.hmy0901.yuacallrecorder.rules.ContactRuleStore
import com.hmy0901.yuacallrecorder.storage.ExportManager
import com.hmy0901.yuacallrecorder.storage.RecordingRepository
import com.hmy0901.yuacallrecorder.ui.AppTab
import com.hmy0901.yuacallrecorder.ui.MainUiActions
import com.hmy0901.yuacallrecorder.ui.MainUiState
import com.hmy0901.yuacallrecorder.ui.PermissionStatusState
import com.hmy0901.yuacallrecorder.ui.UpdateChannelOption
import com.hmy0901.yuacallrecorder.ui.UpdatePanelActions
import com.hmy0901.yuacallrecorder.ui.UpdatePanelState
import com.hmy0901.yuacallrecorder.ui.UpdateUiPhase
import com.hmy0901.yuacallrecorder.ui.screens.ConsentScreen
import com.hmy0901.yuacallrecorder.ui.screens.HomeScreen
import com.hmy0901.yuacallrecorder.ui.screens.RecordingsScreen
import com.hmy0901.yuacallrecorder.ui.screens.RulesScreen
import com.hmy0901.yuacallrecorder.ui.screens.SettingsAndAboutScreen
import com.hmy0901.yuacallrecorder.ui.theme.YuaCallRecorderTheme
import com.hmy0901.yuacallrecorder.update.ApkDownloadResult
import com.hmy0901.yuacallrecorder.update.GitHubReleaseClient
import com.hmy0901.yuacallrecorder.update.ReleaseCheckResult
import com.hmy0901.yuacallrecorder.update.SafeApkDownloader
import com.hmy0901.yuacallrecorder.update.SemVer
import com.hmy0901.yuacallrecorder.update.UpdateCandidate
import com.hmy0901.yuacallrecorder.update.UpdateChannel
import com.hmy0901.yuacallrecorder.update.UpdateCheckNotifier
import com.hmy0901.yuacallrecorder.update.UpdateErrorCode
import com.hmy0901.yuacallrecorder.update.UpdateInstaller
import com.hmy0901.yuacallrecorder.update.UpdatePreferences
import com.hmy0901.yuacallrecorder.update.UpdateVerifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : ComponentActivity(), MainUiActions, UpdatePanelActions {

    private lateinit var repository: RecordingRepository
    private lateinit var exportManager: ExportManager
    private lateinit var ruleStore: ContactRuleStore
    private lateinit var updatePreferences: UpdatePreferences
    private lateinit var releaseClient: GitHubReleaseClient
    private lateinit var apkDownloader: SafeApkDownloader

    private var uiState by mutableStateOf(MainUiState())
    private var consentCompleted by mutableStateOf(false)
    private var selectedTab by mutableStateOf(AppTab.HOME)

    private var pendingProjectionMode: CaptureMode? = null
    private var pendingExport: Pair<String, ExportManager.Format>? = null
    private var mediaPlayer: MediaPlayer? = null

    private var currentCandidate: UpdateCandidate? = null
    private var verifiedUpdateApkFile: File? = null
    private var verifiedUpdateSha256: String? = null
    private var verifiedUpdateVersionCode: Long? = null
    private var checkJob: Job? = null
    private var downloadJob: Job? = null
    private var downloadCancelled = AtomicBoolean(false)
    private var waitingForInstallPermission = false
    private var autoCheckTriggered = false
    private var notifiedUpdateVersion: String? = null

    private val installPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (!waitingForInstallPermission) return@registerForActivityResult
        waitingForInstallPermission = false
        if (UpdateInstaller.canRequestPackageInstalls(this)) {
            if (verifiedUpdateApkFile != null && !RecordingSessionController.isRecording()) {
                updateUpdatePanel {
                    copy(
                        phase = UpdateUiPhase.READY_TO_INSTALL,
                        statusMessage = "已開啟安裝權限，請點擊「安裝更新」確認啟動系統安裝器。",
                        errorMessage = null
                    )
                }
            }
        } else {
            updateUpdatePanel {
                copy(
                    phase = UpdateUiPhase.PERMISSION_REQUIRED,
                    errorMessage = "尚未開啟「允許安裝未知應用程式」權限，已暫停安裝。"
                )
            }
        }
    }

    private val requestAudioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        refreshPermissions()
        updateMessage(
            status = if (granted) "已取得麥克風權限。" else null,
            error = if (!granted) "未授予麥克風權限，無法開始錄音。" else null
        )
    }

    private val requestNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        refreshPermissions()
        updateMessage(
            status = if (granted) "已取得通知權限。" else null,
            error = if (!granted) "未授予通知權限。為維持持續可見狀態與立即停止入口，本原型禁止開始錄音。" else null
        )
    }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val mode = pendingProjectionMode
        pendingProjectionMode = null
        if (mode == null) return@registerForActivityResult
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            try {
                // Single-use token passed directly to foreground service. Never cached or reused.
                RecordingSessionController.startCapture(
                    context = this,
                    captureMode = mode,
                    projectionResultCode = result.resultCode,
                    projectionResultData = result.data
                )
                updateMessage(
                    status = "已啟動 ${mode.labelZhTw} 診斷服務（未驗證雙向原始音訊）。",
                    error = null
                )
            } catch (_: Exception) {
                updateMessage(status = null, error = "無法啟動前景錄音服務，請確認權限與系統狀態。")
            }
        } else {
            updateMessage(status = null, error = "使用者取消或系統拒絕 MediaProjection 授權，未開始錄音。")
        }
    }

    private val createDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val exportRequest = pendingExport
        pendingExport = null
        if (exportRequest == null) return@registerForActivityResult
        val (sessionId, format) = exportRequest
        if (result.resultCode != Activity.RESULT_OK || result.data?.data == null) {
            updateMessage(status = ExportManager.ExportResult.Cancelled.userMessage, error = null)
            return@registerForActivityResult
        }
        val destinationUri = result.data?.data
        lifecycleScope.launch {
            val exportResult = withContext(Dispatchers.IO) {
                exportManager.export(sessionId, format, destinationUri)
            }
            when (exportResult) {
                ExportManager.ExportResult.Success ->
                    updateMessage(status = "匯出完成（私有原檔仍保留）。", error = null)
                ExportManager.ExportResult.Cancelled ->
                    updateMessage(status = ExportManager.ExportResult.Cancelled.userMessage, error = null)
                is ExportManager.ExportResult.Failed ->
                    updateMessage(status = null, error = exportResult.userMessage)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val app = application as YuaCallRecorderApp
        repository = app.recordingRepository
        exportManager = app.exportManager
        ruleStore = ContactRuleStore(this)
        updatePreferences = UpdatePreferences(this, BuildConfig.VERSION_NAME)
        releaseClient = GitHubReleaseClient(
            versionName = BuildConfig.VERSION_NAME,
            releasesApiUrl = BuildConfig.RELEASES_API_URL
        )
        apkDownloader = SafeApkDownloader(BuildConfig.VERSION_NAME)

        restorePendingRequests(savedInstanceState)

        val savedConsent = loadConsent()
        consentCompleted = savedConsent.canProceedToApp && isConsentAcknowledged()
        uiState = uiState.copy(
            consent = savedConsent,
            updatePanel = buildInitialUpdatePanelState()
        )
        refreshPermissions()
        refreshData()
        handleUpdateIntent(intent)

        RecordingSessionController.onSessionFinished = {
            lifecycleScope.launch {
                refreshRecordings()
                maybeNotifyDeferredUpdate()
            }
        }

        lifecycleScope.launch {
            RecordingSessionController.liveState.collect { live ->
                val wasRecording = uiState.liveCapture.isRecording
                uiState = uiState.copy(
                    liveCapture = live,
                    updatePanel = uiState.updatePanel.copy(isDeferredDueToRecording = live.isRecording)
                )
                if (live.isRecording && !wasRecording) {
                    UpdateCheckNotifier.cancelUpdateNotification(this@MainActivity)
                    if (downloadJob?.isActive == true) {
                        onCancelDownload()
                    }
                }
            }
        }

        if (!autoCheckTriggered) {
            autoCheckTriggered = true
            lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    UpdateInstaller.cleanupStaleUpdates(this@MainActivity)
                }
                if (consentCompleted && updatePreferences.shouldAutoCheck(RecordingSessionController.isRecording())) {
                    performUpdateCheck(isAutoCheck = true)
                }
            }
        }

        setContent {
            YuaCallRecorderTheme {
                if (!consentCompleted) {
                    ConsentScreen(
                        consent = uiState.consent,
                        onConsentChanged = ::onConsentChanged,
                        onContinue = ::onContinueAfterConsent
                    )
                } else {
                    Scaffold(
                        bottomBar = {
                            NavigationBar {
                                AppTab.entries.forEach { tab ->
                                    NavigationBarItem(
                                        selected = selectedTab == tab,
                                        onClick = { selectedTab = tab },
                                        icon = {
                                            Icon(
                                                imageVector = when (tab) {
                                                    AppTab.HOME -> Icons.Default.Home
                                                    AppTab.RULES -> Icons.Default.People
                                                    AppTab.RECORDINGS -> Icons.Default.FiberManualRecord
                                                    AppTab.SETTINGS -> Icons.Default.Settings
                                                },
                                                contentDescription = tab.label
                                            )
                                        },
                                        label = { Text(tab.label) }
                                    )
                                }
                            }
                        }
                    ) { innerPadding ->
                        Box(modifier = Modifier.padding(innerPadding)) {
                            when (selectedTab) {
                                AppTab.HOME -> HomeScreen(state = uiState, actions = this@MainActivity)
                                AppTab.RULES -> RulesScreen(state = uiState, actions = this@MainActivity)
                                AppTab.RECORDINGS -> RecordingsScreen(state = uiState, actions = this@MainActivity)
                                AppTab.SETTINGS -> SettingsAndAboutScreen(
                                    actions = this@MainActivity,
                                    updateState = uiState.updatePanel,
                                    updateActions = this@MainActivity
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SELECTED_TAB, selectedTab.name)
        outState.putBoolean(STATE_WAITING_INSTALL_PERMISSION, waitingForInstallPermission)
        verifiedUpdateApkFile?.name?.let { outState.putString(STATE_VERIFIED_APK_NAME, it) }
        verifiedUpdateSha256?.let { outState.putString(STATE_VERIFIED_APK_SHA256, it) }
        verifiedUpdateVersionCode?.let { outState.putLong(STATE_VERIFIED_APK_VERSION_CODE, it) }
        pendingProjectionMode?.let { outState.putString(STATE_PENDING_PROJECTION_MODE, it.name) }
        pendingExport?.let { (sessionId, format) ->
            outState.putString(STATE_PENDING_EXPORT_SESSION_ID, sessionId)
            when (format) {
                is ExportManager.Format.Wav -> {
                    outState.putString(STATE_PENDING_EXPORT_FORMAT, "WAV")
                    outState.putString(STATE_PENDING_EXPORT_TRACK, format.trackId.name)
                }
                ExportManager.Format.DiagnosticZip -> {
                    outState.putString(STATE_PENDING_EXPORT_FORMAT, "ZIP")
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleUpdateIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
        refreshData()
    }

    override fun onDestroy() {
        if (RecordingSessionController.onSessionFinished != null) {
            RecordingSessionController.onSessionFinished = null
        }
        releasePlayer()
        super.onDestroy()
    }

    override fun onConsentChanged(consent: ConsentState) {
        uiState = uiState.copy(consent = consent)
        saveConsent(consent, accepted = consentCompleted)
        LineCallNotificationListener.setCandidatePromptEnabled(
            this,
            consent.nlsOptInEnabled && consent.candidatePromptEnabled
        )
    }

    override fun onContinueAfterConsent() {
        if (!uiState.consent.canProceedToApp) return
        consentCompleted = true
        val updated = uiState.consent.copy(candidatePromptEnabled = uiState.consent.nlsOptInEnabled)
        uiState = uiState.copy(consent = updated)
        saveConsent(updated, accepted = true)
        LineCallNotificationListener.setCandidatePromptEnabled(this, updated.candidatePromptEnabled)
    }

    override fun onRequestRecordAudioPermission() {
        requestAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    override fun onRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            refreshPermissions()
        }
    }

    override fun onOpenNotificationAccessSettings() {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        runCatching { startActivity(intent) }
            .onFailure {
                updateMessage(status = null, error = "無法開啟系統通知存取權設定頁，請手動前往系統設定。")
            }
    }

    override fun onRequestMediaProjection() {
        if (!checkRequiredPermissionsForCapture()) return
        launchMediaProjectionPrompt(uiState.liveCapture.captureMode.let {
            if (it == CaptureMode.MIC_ONLY) CaptureMode.DUAL_DIAGNOSTIC else it
        })
    }

    override fun onSelectCaptureMode(mode: CaptureMode) {
        if (uiState.liveCapture.isRecording) return
        uiState = uiState.copy(liveCapture = uiState.liveCapture.copy(captureMode = mode))
    }

    override fun onStartCapture(mode: CaptureMode) {
        if (uiState.liveCapture.isRecording) return
        if (!checkRequiredPermissionsForCapture()) return
        if (mode == CaptureMode.MIC_ONLY) {
            try {
                RecordingSessionController.startCapture(
                    context = this,
                    captureMode = CaptureMode.MIC_ONLY
                )
                updateMessage(status = "已啟動僅麥克風診斷錄音（未驗證雙向原始音訊）。", error = null)
            } catch (_: Exception) {
                updateMessage(status = null, error = "無法啟動前景錄音服務，請確認權限狀態。")
            }
        } else {
            launchMediaProjectionPrompt(mode)
        }
    }

    override fun onStopCapture() {
        RecordingSessionController.stopCapture(this)
        updateMessage(status = "已要求停止錄音，正在安全寫入檔案…", error = null)
    }

    override fun onConfirmCandidate(candidate: CallCandidate) {
        uiState = uiState.copy(candidateBanner = null)
        selectedTab = AppTab.HOME
        updateMessage(
            status = "已確認候選提示（來源仍屬未驗證），請確認權限後手動按下開始錄音。",
            error = null
        )
    }

    override fun onCreateRule(
        displayAlias: String,
        exactKeyOrAlias: String,
        allowIncoming: Boolean,
        allowOutgoing: Boolean
    ) {
        val trimmedAlias = displayAlias.trim()
        val trimmedKey = exactKeyOrAlias.trim()
        if (trimmedAlias.isBlank() || trimmedKey.isBlank()) {
            updateMessage(status = null, error = "顯示名稱與完整比對鍵不可為空白。")
            return
        }
        val rule = ContactRule(
            ruleId = UUID.randomUUID().toString(),
            displayAlias = trimmedAlias,
            enabled = true,
            allowIncoming = allowIncoming,
            allowOutgoing = allowOutgoing,
            exactKeyOrAlias = trimmedKey,
            verifiedStableId = false
        )
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { ruleStore.upsertRule(rule) }
            if (result.isSuccess) {
                refreshRules()
                updateMessage(status = "已新增指定對象規則。", error = null)
            } else {
                updateMessage(status = null, error = "新增規則失敗，請重試。")
            }
        }
    }

    override fun onUpdateRule(rule: ContactRule) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { ruleStore.upsertRule(rule) }
            if (result.isSuccess) {
                refreshRules()
                updateMessage(status = "已更新規則。", error = null)
            } else {
                updateMessage(status = null, error = "更新規則失敗，請重試。")
            }
        }
    }

    override fun onDeleteRule(ruleId: String) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { ruleStore.deleteRule(ruleId) }
            if (result.isSuccess) {
                refreshRules()
                updateMessage(status = "已刪除規則（不會影響既有錄音）。", error = null)
            } else {
                updateMessage(status = null, error = "刪除規則失敗，原規則仍保留。")
            }
        }
    }

    override fun onStartPlayback(sessionId: String) {
        releasePlayer()
        lifecycleScope.launch {
            val wavFile = withContext(Dispatchers.IO) {
                val sessionDir = File(File(noBackupFilesDir, "recordings"), sessionId)
                val mic = File(sessionDir, TrackId.MIC.fileName)
                val playback = File(sessionDir, TrackId.PLAYBACK.fileName)
                when {
                    mic.isFile && mic.length() > 44L -> mic
                    playback.isFile && playback.length() > 44L -> playback
                    else -> null
                }
            }
            if (wavFile == null) {
                updateMessage(status = null, error = "找不到可播放的有效音軌。")
                return@launch
            }
            try {
                val player = MediaPlayer().apply {
                    setDataSource(wavFile.absolutePath)
                    setOnCompletionListener {
                        releasePlayer()
                        uiState = uiState.copy(activePlaybackSessionId = null)
                    }
                    setOnErrorListener { _, _, _ ->
                        releasePlayer()
                        uiState = uiState.copy(activePlaybackSessionId = null)
                        updateMessage(status = null, error = "播放失敗，音軌可能不完整。")
                        true
                    }
                    prepare()
                    start()
                }
                mediaPlayer = player
                uiState = uiState.copy(
                    activePlaybackSessionId = sessionId,
                    statusMessage = "正在播放 ${wavFile.name}（獨立音軌）。",
                    errorMessage = null
                )
            } catch (_: Exception) {
                releasePlayer()
                updateMessage(status = null, error = "無法播放此音軌。")
            }
        }
    }

    override fun onStopPlayback() {
        releasePlayer()
        uiState = uiState.copy(activePlaybackSessionId = null)
    }

    override fun onRenameRecording(sessionId: String, displayTitle: String) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                repository.renameSession(sessionId, displayTitle.trim())
            }
            if (result.getOrDefault(false)) {
                refreshRecordings()
                updateMessage(status = "已重新命名紀錄。", error = null)
            } else {
                updateMessage(status = null, error = "重新命名失敗。")
            }
        }
    }

    override fun onExportTrack(sessionId: String, trackId: TrackId) {
        launchExport(sessionId, ExportManager.Format.Wav(trackId))
    }

    override fun onExportDiagnosticZip(sessionId: String) {
        launchExport(sessionId, ExportManager.Format.DiagnosticZip)
    }

    override fun onShareRecording(sessionId: String) {
        lifecycleScope.launch {
            val shareResult = withContext(Dispatchers.IO) {
                exportManager.createShareIntent(sessionId, ExportManager.Format.DiagnosticZip)
            }
            shareResult
                .onSuccess { intent ->
                    runCatching {
                        startActivity(Intent.createChooser(intent, "分享診斷包"))
                    }.onFailure {
                        updateMessage(status = null, error = "找不到可用的分享應用程式。")
                    }
                }
                .onFailure {
                    updateMessage(status = null, error = "建立分享副本失敗，私有原檔已保留。")
                }
        }
    }

    override fun onDeleteRecording(sessionId: String) {
        if (uiState.activePlaybackSessionId == sessionId) {
            onStopPlayback()
        }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { repository.deleteSession(sessionId) }
            if (result.getOrDefault(false)) {
                refreshRecordings()
                updateMessage(status = "已刪除本機錄音（不影響已匯出副本）。", error = null)
            } else {
                updateMessage(status = null, error = "刪除失敗，檔案可能仍存在。")
            }
        }
    }

    override fun onSelectChannel(channel: UpdateChannelOption) {
        updatePreferences.updateChannel = channel.name
        updateUpdatePanel {
            copy(
                channel = channel,
                noStableReleaseYet = false,
                statusMessage = "已切換至${channel.labelZhTw}（切換頻道不會自動降版）。",
                errorMessage = null
            )
        }
        performUpdateCheck(isAutoCheck = false)
    }

    override fun onToggleAutoCheck(enabled: Boolean) {
        updatePreferences.autoCheckEnabled = enabled
        updateUpdatePanel {
            copy(
                autoCheckEnabled = enabled,
                statusMessage = if (enabled) "已開啟每 24 小時冷啟動自動檢查更新。" else "已關閉自動檢查更新，仍可手動檢查。",
                errorMessage = null
            )
        }
    }

    override fun onCheckNow() {
        performUpdateCheck(isAutoCheck = false)
    }

    override fun onStartDownload() {
        val candidate = currentCandidate ?: return
        if (RecordingSessionController.isRecording()) {
            updateUpdatePanel {
                copy(
                    isDeferredDueToRecording = true,
                    statusMessage = "錄音進行中，將於結束後再繼續下載。"
                )
            }
            return
        }
        downloadJob?.cancel()
        downloadCancelled = AtomicBoolean(false)
        verifiedUpdateApkFile = null
        updateUpdatePanel {
            copy(
                phase = UpdateUiPhase.DOWNLOADING,
                downloadProgressPercent = 0,
                downloadedBytesLabel = "0 B / ${formatBytes(candidate.manifest.apkSizeBytes)}",
                statusMessage = "正在安全下載更新…",
                errorMessage = null
            )
        }
        downloadJob = lifecycleScope.launch {
            var lastReportedPercent = -1
            val result = try {
                apkDownloader.download(
                    candidate = candidate,
                    stagingDir = UpdateInstaller.getUpdatesDir(this@MainActivity),
                    cancelled = downloadCancelled
                ) { downloaded, total ->
                    val percent = if (total > 0) ((downloaded * 100L) / total).toInt().coerceIn(0, 100) else 0
                    if (percent != lastReportedPercent || downloaded == total) {
                        lastReportedPercent = percent
                        lifecycleScope.launch(Dispatchers.Main) {
                            updateUpdatePanel {
                                copy(
                                    downloadProgressPercent = percent,
                                    downloadedBytesLabel = "${formatBytes(downloaded)} / ${formatBytes(total)}"
                                )
                            }
                        }
                    }
                }
            } catch (_: CancellationException) {
                ApkDownloadResult.Error(UpdateErrorCode.CANCELLED, "已取消下載更新。")
            }
            when (result) {
                is ApkDownloadResult.Error -> {
                    val isCancel = result.code == UpdateErrorCode.CANCELLED
                    updateUpdatePanel {
                        copy(
                            phase = if (isCancel) UpdateUiPhase.AVAILABLE else UpdateUiPhase.ERROR,
                            downloadProgressPercent = null,
                            downloadedBytesLabel = null,
                            statusMessage = if (isCancel) result.messageZhTw else null,
                            errorMessage = if (isCancel) null else result.messageZhTw
                        )
                    }
                }
                is ApkDownloadResult.Success -> {
                    updateUpdatePanel {
                        copy(
                            phase = UpdateUiPhase.VERIFYING,
                            downloadProgressPercent = 100,
                            statusMessage = "正在驗證檔案大小、SHA-256、ABI 與簽章憑證…",
                            errorMessage = null
                        )
                    }
                    val verifyResult = withContext(Dispatchers.IO) {
                        UpdateVerifier.verifyManifestAndApk(
                            context = this@MainActivity,
                            file = result.file,
                            manifest = candidate.manifest,
                            pinnedSignerCertSha256 = BuildConfig.PINNED_RELEASE_SIGNER_SHA256
                        )
                    }
                    if (verifyResult == UpdateVerifier.VerificationResult.VERIFIED) {
                        verifiedUpdateApkFile = result.file
                        verifiedUpdateSha256 = candidate.manifest.apkSha256
                        verifiedUpdateVersionCode = candidate.manifest.versionCode
                        val needsPerm = !UpdateInstaller.canRequestPackageInstalls(this@MainActivity)
                        updateUpdatePanel {
                            copy(
                                phase = if (needsPerm) UpdateUiPhase.PERMISSION_REQUIRED else UpdateUiPhase.READY_TO_INSTALL,
                                statusMessage = if (needsPerm) {
                                    "驗證通過，請先開啟「允許安裝未知應用程式」權限。"
                                } else {
                                    "已通過完整性與簽章驗證，請確認後安裝。"
                                },
                                errorMessage = null
                            )
                        }
                    } else {
                        withContext(Dispatchers.IO) { runCatching { result.file.delete() } }
                        verifiedUpdateApkFile = null
                        updateUpdatePanel {
                            copy(
                                phase = UpdateUiPhase.ERROR,
                                downloadProgressPercent = null,
                                downloadedBytesLabel = null,
                                errorMessage = mapVerificationError(verifyResult)
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onCancelDownload() {
        downloadCancelled.set(true)
        updateUpdatePanel {
            copy(
                phase = if (currentCandidate != null) UpdateUiPhase.AVAILABLE else UpdateUiPhase.IDLE,
                downloadProgressPercent = null,
                downloadedBytesLabel = null,
                statusMessage = "已取消下載更新。",
                errorMessage = null
            )
        }
    }

    override fun onRetry() {
        if (currentCandidate != null) {
            onStartDownload()
        } else {
            onCheckNow()
        }
    }

    override fun onRequestInstallPermission() {
        waitingForInstallPermission = true
        val intent = UpdateInstaller.createUnknownAppSourcesIntent(this)
        runCatching { installPermissionLauncher.launch(intent) }
            .onFailure {
                waitingForInstallPermission = false
                updateUpdatePanel {
                    copy(
                        phase = UpdateUiPhase.ERROR,
                        errorMessage = "無法開啟系統「安裝未知應用程式」設定頁，請手動前往設定。"
                    )
                }
            }
    }

    override fun onConfirmInstall() {
        val apkFile = verifiedUpdateApkFile
        val expectedSha256 = verifiedUpdateSha256
        val expectedVersionCode = verifiedUpdateVersionCode
        if (apkFile == null || expectedSha256 == null || expectedVersionCode == null) {
            updateUpdatePanel {
                copy(phase = UpdateUiPhase.ERROR, errorMessage = "找不到已驗證的更新檔或驗證資訊已失效，請重新下載。")
            }
            return
        }
        val recheck = UpdateVerifier.verifyApk(
            context = this,
            file = apkFile,
            expectedSha256 = expectedSha256,
            pinnedSignerCertSha256 = BuildConfig.PINNED_RELEASE_SIGNER_SHA256,
            expectedVersionCode = expectedVersionCode
        )
        if (recheck != UpdateVerifier.VerificationResult.VERIFIED) {
            runCatching { apkFile.delete() }
            verifiedUpdateApkFile = null
            verifiedUpdateSha256 = null
            verifiedUpdateVersionCode = null
            updateUpdatePanel {
                copy(phase = UpdateUiPhase.ERROR, errorMessage = mapVerificationError(recheck))
            }
            return
        }
        when (
            val launchResult = UpdateInstaller.launchSystemInstaller(
                context = this,
                verifiedApkFile = apkFile,
                isRecording = RecordingSessionController.isRecording(),
                isVerified = true
            )
        ) {
            UpdateInstaller.InstallLaunchResult.Launched -> {
                updateUpdatePanel {
                    copy(statusMessage = "已開啟 Android 系統安裝器，請在系統畫面確認安裝。", errorMessage = null)
                }
            }
            is UpdateInstaller.InstallLaunchResult.PermissionRequired -> {
                waitingForInstallPermission = true
                updateUpdatePanel {
                    copy(
                        phase = UpdateUiPhase.PERMISSION_REQUIRED,
                        statusMessage = "請開啟「允許安裝未知應用程式」權限，返回後可繼續安裝。"
                    )
                }
                runCatching { installPermissionLauncher.launch(launchResult.settingsIntent) }
                    .onFailure { waitingForInstallPermission = false }
            }
            is UpdateInstaller.InstallLaunchResult.Blocked -> {
                updateUpdatePanel {
                    copy(
                        isDeferredDueToRecording = launchResult.reason == UpdateInstaller.BlockReason.RECORDING_IN_PROGRESS,
                        errorMessage = launchResult.userMessage
                    )
                }
            }
            is UpdateInstaller.InstallLaunchResult.Failed -> {
                updateUpdatePanel {
                    copy(phase = UpdateUiPhase.ERROR, errorMessage = launchResult.userMessage)
                }
            }
        }
    }

    private fun performUpdateCheck(isAutoCheck: Boolean) {
        if (isAutoCheck && RecordingSessionController.isRecording()) return
        val selectedChannelOption = uiState.updatePanel.channel
        val channel = if (selectedChannelOption == UpdateChannelOption.STABLE) {
            UpdateChannel.STABLE
        } else {
            UpdateChannel.PREVIEW
        }
        val currentSemVer = SemVer.parse(BuildConfig.VERSION_NAME) ?: return
        if (!isAutoCheck) {
            updateUpdatePanel {
                copy(
                    phase = UpdateUiPhase.CHECKING,
                    noStableReleaseYet = false,
                    statusMessage = "正在檢查 GitHub Releases…",
                    errorMessage = null
                )
            }
        }
        checkJob?.cancel()
        checkJob = lifecycleScope.launch {
            val result = releaseClient.checkForUpdate(
                channel = channel,
                currentVersion = currentSemVer,
                currentVersionCode = BuildConfig.VERSION_CODE.toLong(),
                expectedPackageName = BuildConfig.APPLICATION_ID,
                supportedAbis = Build.SUPPORTED_ABIS.toList()
            )
            val nowMs = System.currentTimeMillis()
            when (result) {
                is ReleaseCheckResult.UpdateAvailable -> {
                    updatePreferences.lastCheckedAtMs = nowMs
                    updatePreferences.retryAfterUntilMs = 0L
                    updatePreferences.pendingUpdateVersionName = result.candidate.manifest.versionName
                    currentCandidate = result.candidate
                    verifiedUpdateApkFile = null
                    val recordingNow = RecordingSessionController.isRecording()
                    if (isAutoCheck && recordingNow) {
                        updatePreferences.deferredNotificationVersion = null
                    } else if (isAutoCheck) {
                        UpdateCheckNotifier.notifyUpdateAvailable(
                            context = this@MainActivity,
                            versionName = result.candidate.manifest.versionName,
                            isPrerelease = result.candidate.manifest.prerelease,
                            preferences = updatePreferences,
                            isRecording = false
                        )
                    }
                    updateUpdatePanel {
                        copy(
                            lastCheckedLabel = formatEpochMs(nowMs),
                            phase = UpdateUiPhase.AVAILABLE,
                            noStableReleaseYet = false,
                            availableVersionName = result.candidate.manifest.versionName,
                            availableVersionCode = result.candidate.manifest.versionCode,
                            availableIsPrerelease = result.candidate.manifest.prerelease,
                            availableSizeBytes = result.candidate.manifest.apkSizeBytes,
                            availableChangelog = result.candidate.manifest.releaseNotes?.takeIf { it.isNotBlank() }
                                ?: result.candidate.release.body.takeIf { it.isNotBlank() },
                            isDeferredDueToRecording = recordingNow,
                            statusMessage = if (recordingNow) {
                                "偵測到新版，但錄音進行中不會下載或安裝。"
                            } else {
                                "發現可更新版本 ${result.candidate.manifest.versionName}。"
                            },
                            errorMessage = null
                        )
                    }
                }
                is ReleaseCheckResult.UpToDate -> {
                    updatePreferences.lastCheckedAtMs = nowMs
                    updatePreferences.retryAfterUntilMs = 0L
                    updatePreferences.pendingUpdateVersionName = null
                    currentCandidate = null
                    verifiedUpdateApkFile = null
                    if (!isAutoCheck || result.noStableReleaseYet) {
                        updateUpdatePanel {
                            copy(
                                lastCheckedLabel = formatEpochMs(nowMs),
                                phase = UpdateUiPhase.UP_TO_DATE,
                                noStableReleaseYet = result.noStableReleaseYet,
                                availableVersionName = null,
                                availableVersionCode = null,
                                availableSizeBytes = null,
                                availableChangelog = null,
                                statusMessage = if (result.noStableReleaseYet) {
                                    "目前尚無正式版（Stable）發布。"
                                } else {
                                    "目前已是最新版本。"
                                },
                                errorMessage = null
                            )
                        }
                    }
                }
                is ReleaseCheckResult.Error -> {
                    if (result.code == UpdateErrorCode.RATE_LIMITED) {
                        val backoffSec = result.retryAfterSeconds ?: 900L
                        updatePreferences.retryAfterUntilMs = nowMs + backoffSec * 1000L
                    }
                    if (!isAutoCheck) {
                        updateUpdatePanel {
                            copy(
                                phase = UpdateUiPhase.ERROR,
                                errorMessage = result.messageZhTw
                            )
                        }
                    }
                }
            }
        }
    }

    private fun maybeNotifyDeferredUpdate() {
        val candidate = currentCandidate ?: return
        if (RecordingSessionController.isRecording()) return
        val versionName = candidate.manifest.versionName
        if (notifiedUpdateVersion == versionName) return
        if (uiState.updatePanel.phase == UpdateUiPhase.AVAILABLE) {
            val posted = UpdateCheckNotifier.notifyUpdateAvailable(
                context = this,
                versionName = versionName,
                isPrerelease = candidate.manifest.prerelease,
                preferences = updatePreferences,
                isRecording = false
            )
            if (posted) {
                notifiedUpdateVersion = versionName
                updatePreferences.deferredNotificationVersion = versionName
            }
            updateUpdatePanel { copy(isDeferredDueToRecording = false) }
        }
    }

    private fun handleUpdateIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(UpdateCheckNotifier.EXTRA_OPEN_UPDATE_PANEL, false) == true) {
            intent.removeExtra(UpdateCheckNotifier.EXTRA_OPEN_UPDATE_PANEL)
            intent.removeExtra(UpdateCheckNotifier.EXTRA_UPDATE_VERSION_NAME)
            UpdateCheckNotifier.cancelUpdateNotification(this)
            if (consentCompleted) {
                selectedTab = AppTab.SETTINGS
            }
        }
    }

    private fun buildInitialUpdatePanelState(): UpdatePanelState {
        val storedChannel = runCatching {
            UpdateChannelOption.valueOf(updatePreferences.updateChannel)
        }.getOrDefault(UpdateChannelOption.PREVIEW)
        val lastChecked = updatePreferences.lastCheckedAtMs
        return UpdatePanelState(
            currentVersionName = BuildConfig.VERSION_NAME,
            currentVersionCode = BuildConfig.VERSION_CODE.toLong(),
            channel = storedChannel,
            autoCheckEnabled = updatePreferences.autoCheckEnabled,
            lastCheckedLabel = if (lastChecked > 0L) formatEpochMs(lastChecked) else "尚未檢查",
            isReleaseSigningBuild = BuildConfig.IS_RELEASE_SIGNING_BUILD
        )
    }

    private fun updateUpdatePanel(transform: UpdatePanelState.() -> UpdatePanelState) {
        uiState = uiState.copy(updatePanel = uiState.updatePanel.transform())
    }

    private fun mapVerificationError(result: UpdateVerifier.VerificationResult): String = when (result) {
        UpdateVerifier.VerificationResult.SHA256_MISMATCH -> "APK SHA-256 校驗不符，已刪除暫存檔。"
        UpdateVerifier.VerificationResult.SIGNER_MISMATCH -> "APK 簽章憑證與正式信任指紋不符，已拒絕安裝。"
        UpdateVerifier.VerificationResult.PACKAGE_MISMATCH -> "APK 套件名稱與目前 App 不符，已拒絕安裝。"
        UpdateVerifier.VerificationResult.VERSION_CODE_REJECTED -> "APK 版本碼不是有效升級（禁止降版），已拒絕安裝。"
        UpdateVerifier.VerificationResult.DEBUGGABLE_APK -> "拒絕安裝 Debug 偵錯簽章套件。"
        UpdateVerifier.VerificationResult.ABI_MISMATCH -> "APK ABI 與目前裝置不相容，已拒絕安裝。"
        UpdateVerifier.VerificationResult.SIZE_MISMATCH -> "APK 檔案大小與清單不符，已刪除暫存檔。"
        UpdateVerifier.VerificationResult.VERSION_NAME_MISMATCH -> "APK 版本名稱與清單不符，已拒絕安裝。"
        UpdateVerifier.VerificationResult.INVALID_DIGEST_OR_PIN,
        UpdateVerifier.VerificationResult.INVALID_MANIFEST -> "更新清單或簽章指紋格式無效，已拒絕安裝。"
        UpdateVerifier.VerificationResult.APK_UNREADABLE -> "無法讀取或解析下載的 APK 檔案。"
        UpdateVerifier.VerificationResult.VERIFIED -> ""
    }

    private fun formatEpochMs(epochMs: Long): String {
        val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.TAIWAN)
        return Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(formatter)
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MiB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1f KiB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private fun launchExport(sessionId: String, format: ExportManager.Format) {
        val summary = uiState.recordings.find { it.sessionId == sessionId }
        val isPartial = summary?.fileStatus != RecordingFileStatus.COMPLETE
        pendingExport = sessionId to format
        try {
            createDocumentLauncher.launch(exportManager.createDocumentIntent(format, isPartial))
        } catch (_: Exception) {
            pendingExport = null
            updateMessage(status = null, error = "無法開啟系統檔案儲存選擇器。")
        }
    }

    private fun launchMediaProjectionPrompt(mode: CaptureMode) {
        val manager = getSystemService(MediaProjectionManager::class.java)
        pendingProjectionMode = mode
        try {
            mediaProjectionLauncher.launch(manager.createScreenCaptureIntent())
        } catch (_: Exception) {
            pendingProjectionMode = null
            updateMessage(status = null, error = "無法啟動 MediaProjection 系統授權視窗。")
        }
    }

    private fun checkRequiredPermissionsForCapture(): Boolean {
        val app = application as YuaCallRecorderApp
        if (!app.isRecoveryCompleted) {
            updateMessage(status = null, error = "正在完成啟動復原檢查，請稍候再開始錄音。")
            return false
        }
        refreshPermissions()
        val perms = uiState.permissions
        if (!perms.recordAudioGranted) {
            updateMessage(status = null, error = "請先授予麥克風權限（RECORD_AUDIO）。")
            return false
        }
        if (!perms.postNotificationsGranted) {
            updateMessage(status = null, error = "請先授予並開啟通知權限與「錄音診斷狀態」通知頻道，以維持錄音狀態與立即停止按鈕可見。")
            return false
        }
        return true
    }

    private fun refreshPermissions() {
        val micGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val runtimeNotifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val notifManager = getSystemService(NotificationManager::class.java)
        val appNotifsEnabled = notifManager?.areNotificationsEnabled() ?: true
        val channel = notifManager?.getNotificationChannel(DiagnosticCaptureService.NOTIFICATION_CHANNEL_ID)
        val channelEnabled = channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE
        val notifGranted = runtimeNotifGranted && appNotifsEnabled && channelEnabled
        val nlsEnabled = isNotificationListenerEnabled()
        uiState = uiState.copy(
            permissions = PermissionStatusState(
                recordAudioGranted = micGranted,
                postNotificationsGranted = notifGranted,
                nlsEnabled = nlsEnabled
            )
        )
    }

    private fun restorePendingRequests(savedInstanceState: Bundle?) {
        if (savedInstanceState == null) return
        savedInstanceState.getString(STATE_SELECTED_TAB)?.let { tabName ->
            selectedTab = runCatching { AppTab.valueOf(tabName) }.getOrDefault(AppTab.HOME)
        }
        waitingForInstallPermission = savedInstanceState.getBoolean(STATE_WAITING_INSTALL_PERMISSION, false)
        savedInstanceState.getString(STATE_VERIFIED_APK_NAME)?.let { rawName ->
            val safeName = com.hmy0901.yuacallrecorder.update.UpdateThrottlePolicy.sanitizeCacheFileName(rawName)
            val savedSha = savedInstanceState.getString(STATE_VERIFIED_APK_SHA256)
            val savedCode = savedInstanceState.getLong(STATE_VERIFIED_APK_VERSION_CODE, -1L)
            if (safeName != null && !savedSha.isNullOrBlank() && savedCode > 0L) {
                val candidateFile = File(UpdateInstaller.getUpdatesDir(this), safeName)
                if (candidateFile.isFile) {
                    verifiedUpdateApkFile = candidateFile
                    verifiedUpdateSha256 = savedSha
                    verifiedUpdateVersionCode = savedCode
                }
            }
        }
        savedInstanceState.getString(STATE_PENDING_PROJECTION_MODE)?.let { modeName ->
            pendingProjectionMode = runCatching { CaptureMode.valueOf(modeName) }.getOrNull()
        }
        val sessionId = savedInstanceState.getString(STATE_PENDING_EXPORT_SESSION_ID)
        val formatName = savedInstanceState.getString(STATE_PENDING_EXPORT_FORMAT)
        if (!sessionId.isNullOrBlank() && formatName != null) {
            pendingExport = when (formatName) {
                "WAV" -> {
                    val trackName = savedInstanceState.getString(STATE_PENDING_EXPORT_TRACK)
                    val trackId = trackName?.let { runCatching { TrackId.valueOf(it) }.getOrNull() }
                    trackId?.let { sessionId to ExportManager.Format.Wav(it) }
                }
                "ZIP" -> sessionId to ExportManager.Format.DiagnosticZip
                else -> null
            }
        }
    }

    private fun isNotificationListenerEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
            ?: return false
        val expected = ComponentName(this, LineCallNotificationListener::class.java).flattenToString()
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    private fun refreshData() {
        refreshRules()
        refreshRecordings()
    }

    private fun refreshRules() {
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching { ruleStore.loadRules() }.getOrDefault(emptyList())
            }
            uiState = uiState.copy(rules = loaded)
        }
    }

    private fun refreshRecordings() {
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching { repository.listSessions() }.getOrDefault(emptyList())
            }
            uiState = uiState.copy(recordings = loaded)
        }
    }

    private fun releasePlayer() {
        runCatching { mediaPlayer?.stop() }
        runCatching { mediaPlayer?.release() }
        mediaPlayer = null
    }

    private fun updateMessage(status: String?, error: String?) {
        uiState = uiState.copy(statusMessage = status, errorMessage = error)
    }

    private fun loadConsent(): ConsentState {
        val prefs = getSharedPreferences(CONSENT_PREFS, Context.MODE_PRIVATE)
        return ConsentState(
            legalConsentAccepted = prefs.getBoolean(KEY_LEGAL, false),
            privacyLocalStorageAccepted = prefs.getBoolean(KEY_PRIVACY, false),
            unverifiedDualAudioAcknowledged = prefs.getBoolean(KEY_UNVERIFIED_ACK, false),
            nlsOptInEnabled = prefs.getBoolean(KEY_NLS_OPT_IN, false),
            candidatePromptEnabled = LineCallNotificationListener.isCandidatePromptEnabled(this)
        )
    }

    private fun isConsentAcknowledged(): Boolean =
        getSharedPreferences(CONSENT_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_COMPLETED, false)

    private fun saveConsent(state: ConsentState, accepted: Boolean) {
        getSharedPreferences(CONSENT_PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_LEGAL, state.legalConsentAccepted)
            .putBoolean(KEY_PRIVACY, state.privacyLocalStorageAccepted)
            .putBoolean(KEY_UNVERIFIED_ACK, state.unverifiedDualAudioAcknowledged)
            .putBoolean(KEY_NLS_OPT_IN, state.nlsOptInEnabled)
            .putBoolean(KEY_COMPLETED, accepted)
            .apply()
    }

    companion object {
        private const val CONSENT_PREFS = "consent_preferences"
        private const val KEY_LEGAL = "legal_consent"
        private const val KEY_PRIVACY = "privacy_local_storage"
        private const val KEY_UNVERIFIED_ACK = "unverified_dual_audio_ack"
        private const val KEY_NLS_OPT_IN = "nls_opt_in"
        private const val KEY_COMPLETED = "consent_completed"
        private const val STATE_PENDING_PROJECTION_MODE = "pending_projection_mode"
        private const val STATE_PENDING_EXPORT_SESSION_ID = "pending_export_session_id"
        private const val STATE_PENDING_EXPORT_FORMAT = "pending_export_format"
        private const val STATE_PENDING_EXPORT_TRACK = "pending_export_track"
        private const val STATE_SELECTED_TAB = "selected_tab"
        private const val STATE_WAITING_INSTALL_PERMISSION = "waiting_install_permission"
        private const val STATE_VERIFIED_APK_NAME = "verified_apk_name"
        private const val STATE_VERIFIED_APK_SHA256 = "verified_apk_sha256"
        private const val STATE_VERIFIED_APK_VERSION_CODE = "verified_apk_version_code"
    }
}
