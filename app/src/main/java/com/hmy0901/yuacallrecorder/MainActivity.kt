package com.hmy0901.yuacallrecorder

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.hmy0901.yuacallrecorder.audio.DiagnosticCaptureService
import com.hmy0901.yuacallrecorder.audio.RecordingSessionController
import com.hmy0901.yuacallrecorder.model.CallCandidate
import com.hmy0901.yuacallrecorder.model.CaptureMode
import com.hmy0901.yuacallrecorder.model.ConsentState
import com.hmy0901.yuacallrecorder.model.ContactRule
import com.hmy0901.yuacallrecorder.model.ImportedAudioTrackInfo
import com.hmy0901.yuacallrecorder.model.RecordingFileStatus
import com.hmy0901.yuacallrecorder.model.TrackId
import com.hmy0901.yuacallrecorder.notifications.LineCallNotificationListener
import com.hmy0901.yuacallrecorder.notifications.NlsDiagnostics
import com.hmy0901.yuacallrecorder.rules.ContactRuleStore
import com.hmy0901.yuacallrecorder.storage.AnonymousDiagnosticsExporter
import com.hmy0901.yuacallrecorder.storage.ExportManager
import com.hmy0901.yuacallrecorder.storage.ImportException
import com.hmy0901.yuacallrecorder.storage.ImportResult
import com.hmy0901.yuacallrecorder.storage.ImportedRecordingStore
import com.hmy0901.yuacallrecorder.storage.RecordingRepository
import com.hmy0901.yuacallrecorder.storage.SamsungVideoAudioImporter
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
    private lateinit var importedStore: ImportedRecordingStore
    private lateinit var ruleStore: ContactRuleStore
    private lateinit var updatePreferences: UpdatePreferences
    private lateinit var releaseClient: GitHubReleaseClient
    private lateinit var apkDownloader: SafeApkDownloader

    private var uiState by mutableStateOf(MainUiState())
    private var consentCompleted by mutableStateOf(false)
    private var selectedTab by mutableStateOf(AppTab.HOME)
    private var showQuickTestGuide by mutableStateOf(false)
    private var pendingImportUri by mutableStateOf<Uri?>(null)
    private var pendingImportTracks by mutableStateOf<List<ImportedAudioTrackInfo>>(emptyList())

    private var pendingProjectionMode: CaptureMode? = null
    private var pendingStandbyLaunch = false
    private var pendingExport: Pair<String, ExportManager.Format>? = null
    private var pendingAnonDiagSessionId: String? = null
    private var pendingExportImportId: String? = null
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
        val enterStandbyOnly = pendingStandbyLaunch
        val mode = pendingProjectionMode
        pendingStandbyLaunch = false
        pendingProjectionMode = null
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            if (enterStandbyOnly) {
                try {
                    RecordingSessionController.enterStandby(
                        context = this,
                        projectionResultCode = result.resultCode,
                        projectionResultData = result.data!!
                    )
                    updateMessage(
                        status = "已請求進入可見待命（僅持有 MediaProjection，未採集音訊）。",
                        error = null
                    )
                } catch (_: Exception) {
                    updateMessage(status = null, error = "無法啟動可見待命服務，請確認通知與系統狀態。")
                }
            } else if (mode != null) {
                try {
                    // Single-use token passed directly to foreground service. Never cached or reused.
                    RecordingSessionController.startCapture(
                        context = this,
                        captureMode = mode,
                        projectionResultCode = result.resultCode,
                        projectionResultData = result.data,
                        returnToStandby = false,
                        explicitConsentConfirmed = true
                    )
                    updateMessage(
                        status = "正在啟動 ${mode.labelZhTw} 診斷服務（未驗證雙向原始音訊）。",
                        error = null
                    )
                } catch (_: Exception) {
                    updateMessage(status = null, error = "無法啟動前景錄音服務，請確認權限與系統狀態。")
                }
            }
        } else {
            updateMessage(status = null, error = "使用者取消或系統拒絕 MediaProjection 授權，未啟動待命或錄音。")
        }
    }

    private val openVideoLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = if (result.resultCode == Activity.RESULT_OK) result.data?.data else null
        if (uri != null) {
            inspectSelectedVideoUri(uri)
        } else {
            uiState = uiState.copy(importStatusMessage = "已取消選取影片。")
        }
    }

    private val exportAnonDiagLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val sessionId = pendingAnonDiagSessionId
        pendingAnonDiagSessionId = null
        val destUri = if (result.resultCode == Activity.RESULT_OK) result.data?.data else null
        if (sessionId == null || destUri == null) {
            updateMessage(status = "已取消匯出匿名診斷報告。", error = null)
            return@registerForActivityResult
        }
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                val manifest = repository.loadManifest(sessionId) ?: return@withContext false
                val nlsCounts = NlsDiagnostics.getCounts(this@MainActivity)
                runCatching {
                    contentResolver.openOutputStream(destUri, "wt")?.use { out ->
                        AnonymousDiagnosticsExporter.exportToStream(manifest, out, nlsCounts)
                    } != null
                }.getOrDefault(false)
            }
            if (ok) {
                updateMessage(status = "已匯出匿名診斷 JSON（不含錄音與個資）。", error = null)
            } else {
                updateMessage(status = null, error = "匯出匿名診斷報告失敗。")
            }
        }
    }

    private val exportImportedM4aLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val importId = pendingExportImportId
        pendingExportImportId = null
        val destUri = if (result.resultCode == Activity.RESULT_OK) result.data?.data else null
        if (importId == null || destUri == null) {
            uiState = uiState.copy(importStatusMessage = "已取消匯出 M4A。")
            return@registerForActivityResult
        }
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                val source = importedStore.resolveAudioFile(importId) ?: return@withContext false
                runCatching {
                    contentResolver.openOutputStream(destUri, "wt")?.use { out ->
                        source.inputStream().use { input -> input.copyTo(out) }
                    } != null
                }.getOrDefault(false)
            }
            uiState = uiState.copy(
                importStatusMessage = if (ok) {
                    "已匯出 M4A（私有匯入檔與原影片仍保留）。"
                } else {
                    "匯出 M4A 失敗，私有匯入檔仍保留。"
                }
            )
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
        importedStore = app.importedRecordingStore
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
        handleIncomingSharedVideo(intent)

        RecordingSessionController.onSessionFinished = {
            lifecycleScope.launch {
                refreshRecordings()
                refreshNlsDiagnostics()
                maybeNotifyDeferredUpdate()
            }
        }

        lifecycleScope.launch {
            NlsDiagnostics.isListenerConnected.collect { connected ->
                uiState = uiState.copy(
                    permissions = uiState.permissions.copy(nlsConnected = connected)
                )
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

                    if (pendingImportUri != null && pendingImportTracks.isNotEmpty()) {
                        val importUri = pendingImportUri!!
                        AlertDialog(
                            onDismissRequest = {
                                pendingImportUri = null
                                pendingImportTracks = emptyList()
                            },
                            title = { Text("選擇要提取的音軌（三星錄影匯入／混合音軌）") },
                            text = {
                                Column(
                                    modifier = Modifier.verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        "只會無重編碼提取單一 AAC 音軌為 M4A，不會修改或刪除原影片。",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    pendingImportTracks.forEach { track ->
                                        Button(
                                            onClick = {
                                                pendingImportUri = null
                                                pendingImportTracks = emptyList()
                                                runSamsungImport(importUri, track.trackIndex)
                                            },
                                            enabled = track.supportedForLosslessM4a,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            val label = if (track.supportedForLosslessM4a) {
                                                "音軌 #${track.trackIndex}（${track.mimeType}・${track.sampleRateHz} Hz・${track.channels} ch）"
                                            } else {
                                                "音軌 #${track.trackIndex} 不支援：${track.unsupportedReason ?: track.mimeType}"
                                            }
                                            Text(label)
                                        }
                                    }
                                }
                            },
                            confirmButton = {},
                            dismissButton = {
                                TextButton(onClick = {
                                    pendingImportUri = null
                                    pendingImportTracks = emptyList()
                                }) {
                                    Text("取消")
                                }
                            }
                        )
                    }

                    if (showQuickTestGuide) {
                        AlertDialog(
                            onDismissRequest = { showQuickTestGuide = false },
                            title = { Text("簡短實機測試（Q0–Q8，約 5–10 分鐘）") },
                            text = {
                                Column(
                                    modifier = Modifier.verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        "請與自願並知情同意的測試對象通話，使用非敏感固定語句：「蘋果本地七號」（本地獨講 5–8 秒）、「香蕉遠端九號」（遠端獨講 5–8 秒）、雙講與靜默。若通話受損請立即停止。",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Text("• Q0：確認 Alpha.2（10002）原地安裝與舊設定保留", style = MaterialTheme.typography.bodySmall)
                                    Text("• Q1（優先）：無通話測一般媒體與麥克風控制組", style = MaterialTheme.typography.bodySmall)
                                    Text("• Q2（優先）：三星原廠錄影「媒體 / 媒體與麥克風」× 耳機 / 聽筒 / 擴音", style = MaterialTheme.typography.bodySmall)
                                    Text("• Q3（優先）：App 手動雙軌 LINE 通話，並分別播放 Mic 軌 / Playback 軌", style = MaterialTheme.typography.bodySmall)
                                    Text("• Q4（優先）：低漏音耳機隔離測試（確認是否為真正雙向數位軌）", style = MaterialTheme.typography.bodySmall)
                                    Text("• Q5：指定對象來電/去電，檢視 NLS 匿名原因碼摘要", style = MaterialTheme.typography.bodySmall)
                                    Text("• Q6：啟用可見待命 → 再錄一次，記錄跳窗次數與鎖屏/晶片行為", style = MaterialTheme.typography.bodySmall)
                                    Text("• Q7（優先）：匯入剛錄好的三星測試 MP4，確認可播放與「混合音軌」標籤", style = MaterialTheme.typography.bodySmall)
                                    Text("• Q8：撤銷權限/手動停止/掛斷，並匯出匿名診斷 JSON 確認無個資", style = MaterialTheme.typography.bodySmall)
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = { showQuickTestGuide = false }) {
                                    Text("關閉")
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SELECTED_TAB, selectedTab.name)
        outState.putBoolean(STATE_WAITING_INSTALL_PERMISSION, waitingForInstallPermission)
        outState.putBoolean(STATE_PENDING_STANDBY_LAUNCH, pendingStandbyLaunch)
        verifiedUpdateApkFile?.name?.let { outState.putString(STATE_VERIFIED_APK_NAME, it) }
        verifiedUpdateSha256?.let { outState.putString(STATE_VERIFIED_APK_SHA256, it) }
        verifiedUpdateVersionCode?.let { outState.putLong(STATE_VERIFIED_APK_VERSION_CODE, it) }
        pendingProjectionMode?.let { outState.putString(STATE_PENDING_PROJECTION_MODE, it.name) }
        pendingAnonDiagSessionId?.let { outState.putString(STATE_PENDING_ANON_DIAG_SESSION, it) }
        pendingExportImportId?.let { outState.putString(STATE_PENDING_EXPORT_IMPORT_ID, it) }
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
        handleIncomingSharedVideo(intent)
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
        val hasStandbyProjection = RecordingSessionController.isStandbyActive() &&
            RecordingSessionController.hasLiveProjection()
        if (mode == CaptureMode.MIC_ONLY || hasStandbyProjection) {
            try {
                RecordingSessionController.startCapture(
                    context = this,
                    captureMode = mode,
                    returnToStandby = hasStandbyProjection,
                    explicitConsentConfirmed = true
                )
                updateMessage(
                    status = if (hasStandbyProjection) {
                        "已沿用目前可見待命投影開始 ${mode.labelZhTw}（免重跳授權視窗）。"
                    } else {
                        "已啟動僅麥克風診斷錄音（未驗證雙向原始音訊）。"
                    },
                    error = null
                )
            } catch (_: Exception) {
                updateMessage(status = null, error = "無法啟動前景錄音服務，請確認權限狀態。")
            }
        } else {
            launchMediaProjectionPrompt(mode, enterStandbyOnly = false)
        }
    }

    override fun onStopCapture() {
        val returnToStandby = RecordingSessionController.hasLiveProjection() &&
            uiState.liveCapture.standbyActive
        RecordingSessionController.stopCapture(this, returnToStandby = returnToStandby)
        updateMessage(
            status = if (returnToStandby) "已停止錄音，正在安全寫入並退回可見待命…" else "已要求停止錄音，正在安全寫入檔案…",
            error = null
        )
    }

    override fun onEnterStandby() {
        if (uiState.liveCapture.isRecording) return
        if (!checkRequiredPermissionsForCapture()) return
        launchMediaProjectionPrompt(CaptureMode.DUAL_DIAGNOSTIC, enterStandbyOnly = true)
    }

    override fun onExitStandby() {
        RecordingSessionController.exitStandby(this)
        updateMessage(status = "已停止可見待命並釋放投影。", error = null)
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
        onStartPlaybackTrack(sessionId, TrackId.MIC)
    }

    override fun onStartPlaybackTrack(sessionId: String, trackId: TrackId) {
        releasePlayer()
        lifecycleScope.launch {
            val wavFile = withContext(Dispatchers.IO) {
                val sessionDir = File(File(noBackupFilesDir, "recordings"), sessionId)
                val target = File(sessionDir, trackId.fileName)
                if (target.isFile && target.length() > 44L) target else null
            }
            if (wavFile == null) {
                updateMessage(status = null, error = "找不到有效的 ${trackId.fileName} 音軌。")
                return@launch
            }
            try {
                val player = MediaPlayer().apply {
                    setDataSource(wavFile.absolutePath)
                    setOnCompletionListener {
                        releasePlayer()
                        uiState = uiState.copy(
                            activePlaybackSessionId = null,
                            activePlaybackTrackId = null,
                            activePlaybackImportId = null
                        )
                    }
                    setOnErrorListener { _, _, _ ->
                        releasePlayer()
                        uiState = uiState.copy(
                            activePlaybackSessionId = null,
                            activePlaybackTrackId = null,
                            activePlaybackImportId = null
                        )
                        updateMessage(status = null, error = "播放失敗，音軌可能不完整。")
                        true
                    }
                    prepare()
                    start()
                }
                mediaPlayer = player
                uiState = uiState.copy(
                    activePlaybackSessionId = sessionId,
                    activePlaybackTrackId = trackId,
                    activePlaybackImportId = null,
                    statusMessage = "正在播放 ${wavFile.name}（獨立音軌）。",
                    errorMessage = null
                )
            } catch (_: Exception) {
                releasePlayer()
                updateMessage(status = null, error = "無法播放 ${trackId.fileName}。")
            }
        }
    }

    override fun onStopPlayback() {
        releasePlayer()
        uiState = uiState.copy(
            activePlaybackSessionId = null,
            activePlaybackTrackId = null,
            activePlaybackImportId = null
        )
    }

    override fun onExportAnonymousDiagnostics(sessionId: String) {
        pendingAnonDiagSessionId = sessionId
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = AnonymousDiagnosticsExporter.MIME_TYPE
            putExtra(Intent.EXTRA_TITLE, AnonymousDiagnosticsExporter.DEFAULT_FILE_NAME)
        }
        runCatching { exportAnonDiagLauncher.launch(intent) }
            .onFailure {
                pendingAnonDiagSessionId = null
                updateMessage(status = null, error = "無法開啟檔案儲存選擇器。")
            }
    }

    override fun onCopyAnonymousDiagnostics(sessionId: String) {
        lifecycleScope.launch {
            val json = withContext(Dispatchers.IO) {
                val manifest = repository.loadManifest(sessionId) ?: return@withContext null
                AnonymousDiagnosticsExporter.exportJsonString(
                    manifest,
                    NlsDiagnostics.getCounts(this@MainActivity)
                )
            }
            if (json == null) {
                updateMessage(status = null, error = "找不到該筆診斷紀錄，無法複製摘要。")
                return@launch
            }
            val clipboard = getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText("YuaCallRecorder anonymous diagnostics", json))
            updateMessage(status = "已複製匿名診斷 JSON 至剪貼簿（不含錄音與個資）。", error = null)
        }
    }

    override fun onResetNlsDiagnostics() {
        NlsDiagnostics.reset(this)
        refreshNlsDiagnostics()
        updateMessage(status = "已重設 NLS 匿名原因碼計數。", error = null)
    }

    override fun onImportSamsungVideo() {
        if (uiState.isImportingVideo) return
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/*"
        }
        runCatching { openVideoLauncher.launch(intent) }
            .onFailure {
                uiState = uiState.copy(importStatusMessage = "無法開啟系統影片選擇器。")
            }
    }

    override fun onPlayImportedAudio(importId: String) {
        releasePlayer()
        lifecycleScope.launch {
            val audioFile = withContext(Dispatchers.IO) { importedStore.resolveAudioFile(importId) }
            if (audioFile == null || !audioFile.isFile) {
                uiState = uiState.copy(importStatusMessage = "找不到匯入的音訊檔。")
                return@launch
            }
            try {
                val player = MediaPlayer().apply {
                    setDataSource(audioFile.absolutePath)
                    setOnCompletionListener {
                        releasePlayer()
                        uiState = uiState.copy(activePlaybackImportId = null)
                    }
                    setOnErrorListener { _, _, _ ->
                        releasePlayer()
                        uiState = uiState.copy(activePlaybackImportId = null)
                        true
                    }
                    prepare()
                    start()
                }
                mediaPlayer = player
                uiState = uiState.copy(
                    activePlaybackSessionId = null,
                    activePlaybackTrackId = null,
                    activePlaybackImportId = importId,
                    importStatusMessage = "正在播放匯入音檔（三星錄影匯入／混合音軌）。"
                )
            } catch (_: Exception) {
                releasePlayer()
                uiState = uiState.copy(importStatusMessage = "無法播放此匯入音檔。")
            }
        }
    }

    override fun onExportImportedAudio(importId: String) {
        lifecycleScope.launch {
            val record = withContext(Dispatchers.IO) {
                importedStore.listImports().find { it.importId == importId }
            } ?: return@launch
            pendingExportImportId = importId
            runCatching {
                exportImportedM4aLauncher.launch(importedStore.createSafExportIntent(record))
            }.onFailure {
                pendingExportImportId = null
                uiState = uiState.copy(importStatusMessage = "無法開啟系統儲存選擇器。")
            }
        }
    }

    override fun onDeleteImportedAudio(importId: String) {
        if (uiState.activePlaybackImportId == importId) {
            onStopPlayback()
        }
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                importedStore.deleteImport(importId).getOrDefault(false)
            }
            refreshImports()
            uiState = uiState.copy(
                importStatusMessage = if (ok) {
                    "已刪除 App 內匯入副本（原影片與外部匯出檔不受影響）。"
                } else {
                    "刪除匯入副本失敗。"
                }
            )
        }
    }

    override fun onOpenQuickTestGuide() {
        showQuickTestGuide = true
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

    private fun launchMediaProjectionPrompt(mode: CaptureMode, enterStandbyOnly: Boolean = false) {
        val manager = getSystemService(MediaProjectionManager::class.java)
        pendingProjectionMode = mode
        pendingStandbyLaunch = enterStandbyOnly
        try {
            mediaProjectionLauncher.launch(manager.createScreenCaptureIntent())
        } catch (_: Exception) {
            pendingProjectionMode = null
            pendingStandbyLaunch = false
            updateMessage(status = null, error = "無法啟動 MediaProjection 系統授權視窗。")
        }
    }

    private fun handleIncomingSharedVideo(intent: Intent?) {
        val uri = SamsungVideoAudioImporter.extractSingleSharedVideoUri(intent) ?: return
        if (intent?.getBooleanExtra(DiagnosticCaptureService.EXTRA_OPENED_FROM_STANDBY_NOTIFICATION, false) == true) {
            selectedTab = AppTab.HOME
        }
        intent?.action = null
        inspectSelectedVideoUri(uri)
    }

    private fun inspectSelectedVideoUri(uri: Uri) {
        uiState = uiState.copy(isImportingVideo = true, importStatusMessage = "正在解析選定影片音軌…")
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                SamsungVideoAudioImporter.inspectTracks(this@MainActivity, uri)
            }
            uiState = uiState.copy(isImportingVideo = false)
            result.onSuccess { tracks ->
                if (tracks.isEmpty()) {
                    uiState = uiState.copy(importStatusMessage = "該影片不含音訊軌道（MP4_NO_AUDIO_TRACK）。")
                } else {
                    pendingImportUri = uri
                    pendingImportTracks = tracks
                    uiState = uiState.copy(importStatusMessage = "已偵測到 ${tracks.size} 條音軌，請選擇要無重編碼匯入的 AAC 音軌。")
                }
            }.onFailure { err ->
                val msg = if (err is ImportException) {
                    "無法讀取影片（${err.errorCode}）：${err.messageZhTw}"
                } else {
                    "無法解析選定影片，請確認檔案未損壞且仍可讀取。"
                }
                uiState = uiState.copy(importStatusMessage = msg)
            }
        }
    }

    private fun runSamsungImport(uri: Uri, trackIndex: Int) {
        uiState = uiState.copy(isImportingVideo = true, importStatusMessage = "正在無重編碼封裝 AAC→M4A…")
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                SamsungVideoAudioImporter.importAudioTrack(
                    context = this@MainActivity,
                    uri = uri,
                    selectedTrackIndex = trackIndex,
                    cancelled = AtomicBoolean(false),
                    onProgress = { pct ->
                        lifecycleScope.launch(Dispatchers.Main) {
                            uiState = uiState.copy(importStatusMessage = "正在匯入三星錄影音訊… $pct%")
                        }
                    }
                )
            }
            uiState = uiState.copy(isImportingVideo = false)
            when (result) {
                is ImportResult.Success -> {
                    refreshImports()
                    selectedTab = AppTab.RECORDINGS
                    uiState = uiState.copy(
                        importStatusMessage = "匯入完成：${result.record.sourceLabel}（原影片未被修改或刪除）。"
                    )
                }
                is ImportResult.Failure -> {
                    uiState = uiState.copy(
                        importStatusMessage = "匯入失敗（${result.errorCode}）：${result.message}"
                    )
                }
            }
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
        val candidateChannelEnabled = NlsDiagnostics.isCandidateChannelEnabled(this)
        uiState = uiState.copy(
            permissions = PermissionStatusState(
                recordAudioGranted = micGranted,
                postNotificationsGranted = notifGranted,
                nlsEnabled = nlsEnabled,
                nlsConnected = NlsDiagnostics.isListenerConnected.value,
                candidateChannelEnabled = candidateChannelEnabled,
                recordingChannelEnabled = channelEnabled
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
        pendingStandbyLaunch = savedInstanceState.getBoolean(STATE_PENDING_STANDBY_LAUNCH, false)
        pendingAnonDiagSessionId = savedInstanceState.getString(STATE_PENDING_ANON_DIAG_SESSION)
        pendingExportImportId = savedInstanceState.getString(STATE_PENDING_EXPORT_IMPORT_ID)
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
        refreshImports()
        refreshNlsDiagnostics()
    }

    private fun refreshImports() {
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching { importedStore.listImports() }.getOrDefault(emptyList())
            }
            uiState = uiState.copy(importedRecordings = loaded)
        }
    }

    private fun refreshNlsDiagnostics() {
        val counts = NlsDiagnostics.getCounts(this)
        uiState = uiState.copy(nlsReasonCounts = counts)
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
            uiState = uiState.copy(
                recordings = loaded,
                lastSessionSummary = loaded.firstOrNull()
            )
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
        private const val STATE_PENDING_STANDBY_LAUNCH = "pending_standby_launch"
        private const val STATE_PENDING_ANON_DIAG_SESSION = "pending_anon_diag_session"
        private const val STATE_PENDING_EXPORT_IMPORT_ID = "pending_export_import_id"
    }
}
