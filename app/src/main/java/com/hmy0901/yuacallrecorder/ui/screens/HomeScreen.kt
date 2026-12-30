package com.hmy0901.yuacallrecorder.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.hmy0901.yuacallrecorder.model.CaptureMode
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
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("首頁", style = MaterialTheme.typography.headlineMedium)
        UnverifiedAudioBanner()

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
                    Button(onClick = { actions.onConfirmCandidate(candidate) }) {
                        Text("確認候選並手動開始")
                    }
                }
            }
        }

        SectionCard(title = "權限與系統能力") {
            PermissionRow(
                title = "麥克風",
                detail = "僅播放擷取模式不需要此權限；麥克風與雙軌診斷模式需要。",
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
            PermissionRow(
                title = "通知存取權（NLS，可選）",
                detail = "僅在本機比對 LINE 通話候選，並送出等待手動點擊的提示；不會背景靜默啟動。",
                granted = state.permissions.nlsEnabled,
                grantedLabel = "已啟用",
                actionLabel = "前往通知存取權設定",
                onAction = actions::onOpenNotificationAccessSettings
            )
            Text(
                "Android 13 以上若無法直接啟用通知存取權，可能需先在系統的 App 資訊中允許「受限制設定」。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "MediaProjection：每次會話都會由系統視窗單次授權。Android 15 QPR1 以上，鎖定螢幕可能停止擷取；狀態列會顯示系統停止晶片。",
                style = MaterialTheme.typography.bodyMedium
            )
            OutlinedButton(
                onClick = actions::onRequestMediaProjection,
                enabled = !recording,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("授權本次系統音訊擷取")
            }
        }

        SectionCard(title = "診斷錄音") {
            Text("選擇本次診斷模式：", style = MaterialTheme.typography.bodyMedium)
            CaptureMode.values().forEach { mode ->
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
                    onClick = { actions.onStartCapture(state.liveCapture.captureMode) },
                    enabled = (state.liveCapture.captureMode == CaptureMode.PLAYBACK_ONLY ||
                        state.permissions.recordAudioGranted) &&
                        state.permissions.postNotificationsGranted,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("開始診斷錄音")
                }
                if (!state.permissions.postNotificationsGranted ||
                    (state.liveCapture.captureMode != CaptureMode.PLAYBACK_ONLY &&
                        !state.permissions.recordAudioGranted)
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

        if (recording) {
            SectionCard(title = "錄音中・即時診斷") {
                UnverifiedAudioBanner()
                MetricRow("已錄製時間", formatDuration(state.liveCapture.elapsedMs))
                MetricRow("系統音訊模式", state.liveCapture.audioMode?.toString() ?: "尚無資料")
                MetricRow("通訊裝置類型", state.liveCapture.commDeviceType?.toString() ?: "尚無資料")
                VerificationLevelBadge(state.liveCapture.provisionalLevel)
                TrackMetricsCard("Mic 音軌", state.liveCapture.micMetrics)
                TrackMetricsCard("Playback 音軌", state.liveCapture.playbackMetrics)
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

private fun formatDuration(durationMs: Long): String {
    val totalSeconds = durationMs.coerceAtLeast(0L) / 1_000L
    return "%02d:%02d".format(totalSeconds / 60L, totalSeconds % 60L)
}
