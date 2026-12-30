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
                isPlaying = state.activePlaybackSessionId == recording.sessionId,
                actions = actions,
                onRename = { renamingRecording = recording },
                onDelete = { deletingRecording = recording }
            )
        }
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
}

@Composable
private fun RecordingCard(
    recording: RecordingSessionSummary,
    isPlaying: Boolean,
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

            Button(
                onClick = {
                    if (isPlaying) actions.onStopPlayback()
                    else actions.onStartPlayback(recording.sessionId)
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (isPlaying) "停止播放" else "播放")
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
            OutlinedButton(
                onClick = { actions.onExportDiagnosticZip(recording.sessionId) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("匯出診斷 ZIP")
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
