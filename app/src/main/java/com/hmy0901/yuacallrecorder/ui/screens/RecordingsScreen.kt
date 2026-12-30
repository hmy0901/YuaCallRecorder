package com.hmy0901.yuacallrecorder.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.hmy0901.yuacallrecorder.model.ImportedAudioRecord
import com.hmy0901.yuacallrecorder.model.RecordingSessionSummary
import com.hmy0901.yuacallrecorder.model.TrackId
import com.hmy0901.yuacallrecorder.ui.MainUiActions
import com.hmy0901.yuacallrecorder.ui.MainUiState
import com.hmy0901.yuacallrecorder.ui.components.FileStatusBadge
import com.hmy0901.yuacallrecorder.ui.components.VerificationLevelBadge

@Composable
fun RecordingsScreen(state: MainUiState, actions: MainUiActions) {
    var renamingRecording by remember { mutableStateOf<RecordingSessionSummary?>(null) }
    var deletingRecording by remember { mutableStateOf<RecordingSessionSummary?>(null) }
    var deletingImport by remember { mutableStateOf<ImportedAudioRecord?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("錄音紀錄", style = MaterialTheme.typography.headlineMedium)
        if (state.recordings.isEmpty()) {
            Text(
                "目前沒有錄音紀錄。",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        state.recordings.forEach { recording ->
            RecordingCard(
                recording = recording,
                activeSessionId = state.activePlaybackSessionId,
                activeTrackId = state.activePlaybackTrackId,
                actions = actions,
                onRename = { renamingRecording = recording },
                onDelete = { deletingRecording = recording }
            )
        }

        ImportedAudioSection(
            state = state,
            actions = actions,
            onDelete = { deletingImport = it }
        )
    }

    renamingRecording?.let { recording ->
        RenameDialog(
            recording = recording,
            onDismiss = { renamingRecording = null },
            onSave = { title ->
                actions.onRenameRecording(recording.sessionId, title)
                renamingRecording = null
            }
        )
    }
    deletingRecording?.let { recording ->
        AlertDialog(
            onDismissRequest = { deletingRecording = null },
            title = { Text("再次確認刪除錄音") },
            text = {
                Text(
                    "確定刪除「${recording.displayTitle}」的本機原始錄音？已匯出到其他位置的副本不會一併刪除。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    actions.onDeleteRecording(recording.sessionId)
                    deletingRecording = null
                }) {
                    Text("刪除本機錄音")
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingRecording = null }) { Text("取消") }
            }
        )
    }
    deletingImport?.let { imported ->
        AlertDialog(
            onDismissRequest = { deletingImport = null },
            title = { Text("再次確認刪除匯入音訊") },
            text = {
                Text("確定刪除本機匯入檔「${imported.displayTitle}」？原始三星影片不會受影響。")
            },
            confirmButton = {
                TextButton(onClick = {
                    actions.onDeleteImportedAudio(imported.importId)
                    deletingImport = null
                }) {
                    Text("刪除匯入音訊")
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingImport = null }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun RecordingCard(
    recording: RecordingSessionSummary,
    activeSessionId: String?,
    activeTrackId: TrackId?,
    actions: MainUiActions,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(recording.displayTitle, style = MaterialTheme.typography.titleLarge)
            Text("開始時間（UTC）：${recording.startedAtUtc}", style = MaterialTheme.typography.bodyMedium)
            Text("時長：${formatDuration(recording.durationMs)}", style = MaterialTheme.typography.bodyMedium)
            Text("模式：${recording.captureMode.labelZhTw}", style = MaterialTheme.typography.bodyMedium)
            Text("終止原因：${recording.terminationReason.labelZhTw}", style = MaterialTheme.typography.bodyMedium)
            Text("失敗碼：${recording.failureCode ?: "無"}", style = MaterialTheme.typography.bodyMedium)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FileStatusBadge(recording.fileStatus)
                VerificationLevelBadge(recording.verificationLevel)
            }

            if (recording.hasMicTrack) {
                TrackPlaybackButton(
                    label = "播放 Mic 軌",
                    sessionId = recording.sessionId,
                    trackId = TrackId.MIC,
                    activeSessionId = activeSessionId,
                    activeTrackId = activeTrackId,
                    actions = actions
                )
            }
            if (recording.hasPlaybackTrack) {
                TrackPlaybackButton(
                    label = "播放 Playback 軌",
                    sessionId = recording.sessionId,
                    trackId = TrackId.PLAYBACK,
                    activeSessionId = activeSessionId,
                    activeTrackId = activeTrackId,
                    actions = actions
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onRename, modifier = Modifier.weight(1f)) {
                    Text("重新命名")
                }
                OutlinedButton(
                    onClick = { actions.onShareRecording(recording.sessionId) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("分享")
                }
            }
            Text("匯出單軌 WAV（使用系統 SAF 選擇儲存位置）", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (recording.hasMicTrack) {
                    OutlinedButton(
                        onClick = { actions.onExportTrack(recording.sessionId, TrackId.MIC) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("匯出 Mic WAV")
                    }
                }
                if (recording.hasPlaybackTrack) {
                    OutlinedButton(
                        onClick = { actions.onExportTrack(recording.sessionId, TrackId.PLAYBACK) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("匯出 Playback WAV")
                    }
                }
            }
            Text("匿名診斷僅含狀態資訊，不含錄音與個資。", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(
                onClick = { actions.onExportAnonymousDiagnostics(recording.sessionId) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("匯出匿名診斷 JSON")
            }
            OutlinedButton(
                onClick = { actions.onCopyAnonymousDiagnostics(recording.sessionId) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("複製匿名摘要")
            }
            OutlinedButton(
                onClick = { actions.onExportDiagnosticZip(recording.sessionId) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("匯出診斷 ZIP（包含診斷資料）")
            }
            Text(
                "取消 SAF 選擇或匯出失敗，不會移除原始檔案。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = onDelete,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("刪除本機錄音")
            }
        }
    }
}

@Composable
private fun TrackPlaybackButton(
    label: String,
    sessionId: String,
    trackId: TrackId,
    activeSessionId: String?,
    activeTrackId: TrackId?,
    actions: MainUiActions
) {
    val isPlaying = activeSessionId == sessionId && activeTrackId == trackId
    Button(
        onClick = {
            if (isPlaying) actions.onStopPlayback()
            else actions.onStartPlaybackTrack(sessionId, trackId)
        },
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(if (isPlaying) "停止 $label" else label)
    }
}

@Composable
private fun ImportedAudioSection(
    state: MainUiState,
    actions: MainUiActions,
    onDelete: (ImportedAudioRecord) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("三星錄影匯入／混合音軌", style = MaterialTheme.typography.titleLarge)
        Text(
            "此為從螢幕錄影匯入的混合音軌，非雙軌數位錄音。",
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.titleSmall
        )
        if (state.importedRecordings.isEmpty()) {
            Text("尚無匯入音訊。", style = MaterialTheme.typography.bodyMedium)
        }
        state.importedRecordings.forEach { imported ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(imported.displayTitle, style = MaterialTheme.typography.titleMedium)
                    Text(imported.sourceLabel, style = MaterialTheme.typography.bodySmall)
                    Text("格式：${imported.mimeType}", style = MaterialTheme.typography.bodySmall)
                    Text(
                        "時長：${formatDuration(imported.durationMs)}・${imported.channels} 聲道・${formatBytes(imported.sizeBytes)}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Button(
                        onClick = { actions.onPlayImportedAudio(imported.importId) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (state.activePlaybackImportId == imported.importId) "播放中：混合音軌"
                            else "播放混合音軌"
                        )
                    }
                    OutlinedButton(
                        onClick = { actions.onExportImportedAudio(imported.importId) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("匯出 M4A（使用系統 SAF）")
                    }
                    OutlinedButton(
                        onClick = { onDelete(imported) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("刪除匯入音訊")
                    }
                }
            }
        }
        state.importStatusMessage?.let {
            Text(it, style = MaterialTheme.typography.bodySmall)
        }
        if (state.isImportingVideo) {
            Text("正在匯入螢幕錄影音訊…", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun RenameDialog(
    recording: RecordingSessionSummary,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    var title by remember(recording.sessionId) {
        mutableStateOf(recording.displayTitle)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("重新命名錄音") },
        text = {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("錄音名稱") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(title.trim()) },
                enabled = title.isNotBlank()
            ) {
                Text("儲存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

private fun formatDuration(durationMs: Long): String {
    val totalSeconds = durationMs.coerceAtLeast(0L) / 1_000L
    return "%02d:%02d".format(totalSeconds / 60L, totalSeconds % 60L)
}

private fun formatBytes(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "%.1f KB".format(bytes / 1024.0)
    else -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
}
