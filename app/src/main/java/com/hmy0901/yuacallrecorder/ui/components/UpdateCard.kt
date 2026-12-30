package com.hmy0901.yuacallrecorder.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.hmy0901.yuacallrecorder.ui.UpdateChannelOption
import com.hmy0901.yuacallrecorder.ui.UpdatePanelActions
import com.hmy0901.yuacallrecorder.ui.UpdatePanelState
import com.hmy0901.yuacallrecorder.ui.UpdateUiPhase

@Composable
fun UpdateCard(
    state: UpdatePanelState,
    actions: UpdatePanelActions,
    modifier: Modifier = Modifier
) {
    var showInstallConfirmation by remember { mutableStateOf(false) }

    Card(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("版本更新", style = MaterialTheme.typography.titleLarge)
            DetailRow("目前版本", state.currentVersionName)
            DetailRow("版本代碼", state.currentVersionCode.toString())
            DetailRow(
                "簽章類型",
                if (state.isReleaseSigningBuild) "正式簽章" else "本機測試 Debug 簽章"
            )

            Text("更新頻道", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                UpdateChannelOption.entries.forEach { channel ->
                    FilterChip(
                        selected = state.channel == channel,
                        onClick = { actions.onSelectChannel(channel) },
                        label = { Text(channel.labelZhTw) }
                    )
                }
            }
            SupportingText("切換頻道不會自動降版。")
            if (state.noStableReleaseYet) {
                Text(
                    "目前尚無正式版（Stable）發布，可切換至預覽版接收 Alpha 更新。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("自動檢查更新", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "每 24 小時最多於冷啟動時檢查一次；錄音或通話中不會彈窗、下載或安裝。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = state.autoCheckEnabled,
                    onCheckedChange = actions::onToggleAutoCheck
                )
            }

            DetailRow("上次檢查", state.lastCheckedLabel)
            if (state.phase == UpdateUiPhase.CHECKING) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text("正在檢查更新…", style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                Button(
                    onClick = actions::onCheckNow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("立即檢查更新")
                }
            }

            state.statusMessage?.let { SupportingText(it) }
            if (state.isDeferredDueToRecording) {
                SupportingText("錄音進行中，將於結束後再繼續")
            }

            when (state.phase) {
                UpdateUiPhase.AVAILABLE -> AvailableUpdate(state, actions)
                UpdateUiPhase.DOWNLOADING -> DownloadingUpdate(state, actions)
                UpdateUiPhase.VERIFYING -> Text(
                    "正在驗證檔案大小、SHA-256 與簽章憑證…",
                    style = MaterialTheme.typography.bodyMedium
                )
                UpdateUiPhase.PERMISSION_REQUIRED -> {
                    Text(
                        "請在系統設定中開啟「允許安裝未知應用程式」。返回此頁後即可繼續安裝；App 不會自動開啟此權限。",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedButton(
                        onClick = actions::onRequestInstallPermission,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("前往系統設定")
                    }
                }
                UpdateUiPhase.READY_TO_INSTALL -> {
                    Button(
                        onClick = { showInstallConfirmation = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("安裝更新")
                    }
                }
                UpdateUiPhase.ERROR -> {
                    Text(
                        state.errorMessage ?: "更新時發生問題，請稍後重試。",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedButton(
                        onClick = actions::onRetry,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("重試")
                    }
                }
                UpdateUiPhase.IDLE,
                UpdateUiPhase.CHECKING,
                UpdateUiPhase.UP_TO_DATE -> {
                    if (state.phase == UpdateUiPhase.UP_TO_DATE && state.statusMessage == null) {
                        SupportingText("目前已是最新版本。")
                    }
                }
            }

            if (!state.isReleaseSigningBuild) {
                SupportingText(
                    "Debug 測試版與正式版簽章不同；首次改裝正式簽章 APK 前請先匯出並備份重要錄音"
                )
            }
        }
    }

    if (showInstallConfirmation) {
        AlertDialog(
            onDismissRequest = { showInstallConfirmation = false },
            title = { Text("確認安裝更新") },
            text = {
                Text("安裝將啟動 Android 系統安裝器；既有錄音、規則與設定皆會保留")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showInstallConfirmation = false
                        actions.onConfirmInstall()
                    }
                ) {
                    Text("繼續安裝")
                }
            },
            dismissButton = {
                TextButton(onClick = { showInstallConfirmation = false }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun AvailableUpdate(
    state: UpdatePanelState,
    actions: UpdatePanelActions
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("發現新版本", style = MaterialTheme.typography.titleMedium)
        DetailRow("版本", state.availableVersionName ?: "未知")
        state.availableVersionCode?.let { DetailRow("版本代碼", it.toString()) }
        DetailRow(
            "版本類型",
            if (state.availableIsPrerelease) "預發布版本（Alpha／Beta／RC）" else "正式版"
        )
        state.availableSizeBytes?.let {
            DetailRow("檔案大小", formatBytes(it))
        }
        state.availableChangelog?.takeIf(String::isNotBlank)?.let {
            Text("更新說明", style = MaterialTheme.typography.labelLarge)
            Text(
                text = it,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 180.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 2.dp),
                style = MaterialTheme.typography.bodyMedium
            )
        }
        Button(
            onClick = actions::onStartDownload,
            enabled = !state.isDeferredDueToRecording,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("下載更新")
        }
    }
}

@Composable
private fun DownloadingUpdate(
    state: UpdatePanelState,
    actions: UpdatePanelActions
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val progress = state.downloadProgressPercent
        if (progress == null) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(
                progress = { progress.coerceIn(0, 100) / 100f },
                modifier = Modifier.fillMaxWidth()
            )
        }
        val downloadLabel = buildList {
            progress?.let { add("${it.coerceIn(0, 100)}%") }
            state.downloadedBytesLabel?.let { add(it) }
        }.joinToString("・").ifBlank { "正在下載更新…" }
        Text(downloadLabel, style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(
            onClick = actions::onCancelDownload,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("取消下載")
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun SupportingText(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unitIndex = -1
    while (value >= 1024 && unitIndex < units.lastIndex) {
        value /= 1024
        unitIndex++
    }
    return "%.1f %s".format(value, units[unitIndex])
}
