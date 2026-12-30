package com.hmy0901.yuacallrecorder.ui.screens

import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.hmy0901.yuacallrecorder.model.CaptureMode
import com.hmy0901.yuacallrecorder.model.NlsReasonCode
import com.hmy0901.yuacallrecorder.model.TrackMetrics
import com.hmy0901.yuacallrecorder.ui.MainUiActions
import com.hmy0901.yuacallrecorder.ui.MainUiState
import com.hmy0901.yuacallrecorder.ui.components.MetricRow
import com.hmy0901.yuacallrecorder.ui.components.UnverifiedAudioBanner
import com.hmy0901.yuacallrecorder.ui.components.VerificationLevelBadge

@Composable
fun HomeScreen(
    state: MainUiState,
    actions: MainUiActions
) {
    val recording = state.liveCapture.isRecording
    var showConsentDialog by remember { mutableStateOf(false) }
    var pendingCaptureMode by remember { mutableStateOf(state.liveCapture.captureMode) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("首頁", style = MaterialTheme.typography.headlineMedium)
        UnverifiedAudioBanner()

        SectionCard(title = "目前狀態") {
            StatusLine(
                "① LINE 錄音能力",
                "未驗證雙向數位音訊"
            )
            StatusLine(
                "② NLS 候選監聽",
                if (!state.permissions.nlsEnabled) "未授權通知存取權"
                else if (state.permissions.nlsConnected) "已連線（不啟動錄音 FGS）"
                else "已授權、尚未連線"
            )
            StatusLine(
                "投影待命",
                when {
                    state.liveCapture.standbyNeedsReauth -> "需重新授權"
                    state.liveCapture.standbyActive -> "投影零採集待命"
                    else -> "已停止待命"
                }
            )
            StatusLine(
                "候選提醒",
                when {
                    !state.consent.candidatePromptEnabled -> "關閉"
                    !state.permissions.candidateChannelEnabled -> "候選通知頻道已封鎖"
                    else -> "已啟用"
                }
            )
            StatusLine(
                "錄音",
                if (recording) "錄音中・可立即停止" else "未錄音"
            )
        }

        state.candidateBanner?.let { candidate ->
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer
                )
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("通話候選提示", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${candidate.direction.labelZhTw}・${candidate.confidence.labelZhTw}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        "候選僅供辨識參考；不會自動開始錄音。請確認後自行點擊。",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Button(onClick = {
                        actions.onConfirmCandidate(candidate)
                        pendingCaptureMode = state.liveCapture.captureMode
                        showConsentDialog = true
                    }) {
                        Text("確認候選並繼續")
                    }
                }
            }
        }

        SectionCard(title = "權限與系統能力") {
            PermissionRow(
                title = "麥克風",
                detail = "所有診斷錄音模式（包含僅播放擷取）都需要 RECORD_AUDIO。",
                granted = state.permissions.recordAudioGranted,
                grantedLabel = "已授權",
                actionLabel = "請求麥克風權限",
                onAction = actions::onRequestRecordAudioPermission
            )
            PermissionRow(
                title = "通知權限",
                detail = "未授權將禁止開始錄音；通知用於顯示錄音服務狀態。",
                granted = state.permissions.postNotificationsGranted,
                grantedLabel = "已授權",
                actionLabel = "請求通知權限",
                onAction = actions::onRequestNotificationPermission
            )
            StatusLine(
                "通知存取權（NLS）",
                if (state.permissions.nlsEnabled) "已授權" else "未授權（選用）"
            )
            if (!state.permissions.nlsEnabled) {
                TextButton(onClick = actions::onOpenNotificationAccessSettings) {
                    Text("前往通知存取權設定")
                }
            }
            StatusLine(
                "NLS 服務連線",
                if (state.permissions.nlsConnected) "已連線" else "尚未連線"
            )
            StatusLine(
                "候選通知頻道",
                if (state.permissions.candidateChannelEnabled) "未封鎖" else "已封鎖"
            )
            StatusLine(
                "錄音通知頻道",
                if (state.permissions.recordingChannelEnabled) "未封鎖" else "已封鎖"
            )
            Text(
                "Android 13 以上若無法直接啟用通知存取權，可能需先在系統 App 資訊中允許「受限制設定」。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "可見待命僅保留系統投影授權、不採集音訊；開始診斷錄音仍須每次由使用者確認。Android 15 QPR1 以上，鎖定螢幕可能停止擷取。",
                style = MaterialTheme.typography.bodyMedium
            )
            if (state.liveCapture.standbyNeedsReauth) {
                Text(
                    "系統已撤銷待命授權，需重新授權才能啟用。",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            OutlinedButton(
                onClick = {
                    if (state.liveCapture.standbyActive) actions.onExitStandby()
                    else actions.onEnterStandby()
                },
                enabled = !recording,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    if (state.liveCapture.standbyActive) "停止可見待命"
                    else "啟用可見待命（減少重複跳窗）"
                )
            }
        }

        SectionCard(title = "診斷錄音") {
            Text("選擇本次診斷模式：", style = MaterialTheme.typography.bodyMedium)
            CaptureMode.entries.forEach { mode ->
                FilterChip(
                    selected = state.liveCapture.captureMode == mode,
                    onClick = {
                        if (!recording) actions.onSelectCaptureMode(mode)
                    },
                    label = { Text(mode.labelZhTw) },
                    enabled = !recording,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (recording) {
                Button(
                    onClick = actions::onStopCapture,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("立即停止")
                }
            } else {
                Button(
                    onClick = {
                        pendingCaptureMode = state.liveCapture.captureMode
                        showConsentDialog = true
                    },
                    enabled = state.permissions.recordAudioGranted &&
                        state.permissions.postNotificationsGranted,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("開始診斷錄音")
                }
                if (!state.permissions.recordAudioGranted ||
                    !state.permissions.postNotificationsGranted
                ) {
                    Text(
                        if (!state.permissions.postNotificationsGranted) {
                            "必須先授權通知，才能開始錄音。"
                        } else {
                            "目前模式需要先授權麥克風，才能開始錄音。"
                        },
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        SectionCard(title = "匿名 NLS 診斷") {
            Text(
                "僅保存原因碼累計次數，不含通知文字、姓名、規則或時間明細。",
                style = MaterialTheme.typography.bodySmall
            )
            val countedReasons = NlsReasonCode.entries.filter { (state.nlsReasonCounts[it] ?: 0) > 0 }
            if (countedReasons.isEmpty()) {
                Text("目前沒有原因碼計數。", style = MaterialTheme.typography.bodyMedium)
            } else {
                countedReasons.forEach { reason ->
                    MetricRow(reason.labelZhTw, (state.nlsReasonCounts[reason] ?: 0).toString())
                }
            }
            OutlinedButton(
                onClick = actions::onResetNlsDiagnostics,
                enabled = countedReasons.isNotEmpty(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("重設匿名計數")
            }
        }

        SectionCard(title = "實機診斷工具") {
            OutlinedButton(
                onClick = actions::onImportSamsungVideo,
                enabled = !state.isImportingVideo,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (state.isImportingVideo) "正在匯入…" else "匯入三星螢幕錄影音訊")
            }
            OutlinedButton(
                onClick = actions::onOpenQuickTestGuide,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("簡短實機測試")
            }
            state.importStatusMessage?.let {
                Text(it, style = MaterialTheme.typography.bodySmall)
            }
        }

        if (recording) {
            SectionCard(title = "錄音中・即時診斷") {
                UnverifiedAudioBanner()
                MetricRow("已錄製時間", formatDuration(state.liveCapture.elapsedMs))
                MetricRow(
                    "系統音訊模式",
                    state.liveCapture.audioMode?.let(::audioModeLabel) ?: "尚無資料"
                )
                MetricRow(
                    "通訊裝置",
                    state.liveCapture.commDeviceType?.let(::audioDeviceLabel) ?: "尚無資料"
                )
                VerificationLevelBadge(state.liveCapture.provisionalLevel)
                TrackMetricsCard("Mic 音軌", state.liveCapture.micMetrics)
                TrackMetricsCard("Playback 音軌", state.liveCapture.playbackMetrics)
            }
        }

        state.lastSessionSummary?.let { summary ->
            SectionCard(title = "最近一次診斷摘要") {
                Text(summary.displayTitle, style = MaterialTheme.typography.titleMedium)
                MetricRow("模式", summary.captureMode.labelZhTw)
                MetricRow(
                    "音訊模式",
                    state.liveCapture.audioMode?.let(::audioModeLabel) ?: "未取得"
                )
                MetricRow(
                    "通訊裝置",
                    state.liveCapture.commDeviceType?.let(::audioDeviceLabel) ?: "未回報"
                )
                MetricRow("驗證結果", summary.verificationLevel.labelZhTw)
                MetricRow("結束狀態", summary.terminationReason.labelZhTw)
            }
        }

        state.statusMessage?.let {
            MessageCard(title = "狀態", message = it, isError = false)
        }
        state.errorMessage?.let {
            MessageCard(title = "錯誤", message = it, isError = true)
        }
        state.liveCapture.lastError?.let {
            MessageCard(title = "錄音錯誤", message = it, isError = true)
        }
    }

    if (showConsentDialog) {
        AlertDialog(
            onDismissRequest = { showConsentDialog = false },
            title = { Text("確認本次通話同意") },
            text = {
                Text("開始擷取前，請確認已取得本次通話各方適當同意。加入指定對象規則不代表對方同意。")
            },
            confirmButton = {
                TextButton(onClick = {
                    showConsentDialog = false
                    actions.onStartCapture(pendingCaptureMode)
                }) {
                    Text("已取得本次各方適當同意")
                }
            },
            dismissButton = {
                TextButton(onClick = { showConsentDialog = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}

@Composable
private fun StatusLine(title: String, status: String) {
    Text("$title：$status", style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun PermissionRow(
    title: String,
    detail: String,
    granted: Boolean,
    grantedLabel: String,
    actionLabel: String,
    onAction: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            "$title：${if (granted) grantedLabel else "未授權"}",
            style = MaterialTheme.typography.titleSmall
        )
        Text(detail, style = MaterialTheme.typography.bodySmall)
        if (!granted) {
            TextButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}

@Composable
private fun TrackMetricsCard(title: String, metrics: TrackMetrics) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            MetricRow("RMS", "${metrics.rmsDbfs.toInt()} dBFS")
            MetricRow("Peak", "${metrics.peakDbfs.toInt()} dBFS")
            MetricRow("zeroRatio", "${(metrics.zeroSampleRatio * 100).toInt()}%")
            MetricRow(
                "isClientSilenced 回報",
                if (metrics.clientSilencedSeen) "已回報" else "尚未回報"
            )
            MetricRow(
                "曾回報 isClientSilenced=true",
                if (metrics.clientSilencedEverTrue) "是" else "否"
            )
        }
    }
}

@Composable
private fun MessageCard(title: String, message: String, isError: Boolean) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isError) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.secondaryContainer
            }
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(message, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private fun audioModeLabel(mode: Int): String = when (mode) {
    AudioManager.MODE_NORMAL -> "一般模式"
    AudioManager.MODE_RINGTONE -> "鈴聲模式"
    AudioManager.MODE_IN_CALL -> "通話模式"
    AudioManager.MODE_IN_COMMUNICATION -> "通訊模式"
    AudioManager.MODE_CALL_SCREENING -> "來電篩選模式"
    AudioManager.MODE_CALL_REDIRECT -> "通話轉接模式"
    AudioManager.MODE_COMMUNICATION_REDIRECT -> "通訊轉接模式"
    else -> "其他系統音訊模式"
}

private fun audioDeviceLabel(type: Int): String = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "聽筒"
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "內建喇叭"
    AudioDeviceInfo.TYPE_WIRED_HEADSET -> "有線耳機"
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "有線耳機"
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "藍牙通話裝置"
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "藍牙音訊裝置"
    AudioDeviceInfo.TYPE_BLE_HEADSET -> "藍牙 LE 耳機"
    AudioDeviceInfo.TYPE_USB_HEADSET -> "USB 耳機"
    else -> "其他通訊裝置"
}

private fun formatDuration(durationMs: Long): String {
    val totalSeconds = durationMs.coerceAtLeast(0L) / 1_000L
    return "%02d:%02d".format(totalSeconds / 60L, totalSeconds % 60L)
}
