package com.hmy0901.yuacallrecorder.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import com.hmy0901.yuacallrecorder.model.RecordingFileStatus
import com.hmy0901.yuacallrecorder.model.VerificationLevel

@Composable
fun UnverifiedAudioBanner(modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "未驗證雙向原始音訊",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Text(
                text = "這是診斷原型，尚未驗證能擷取通話雙方的原始音訊；錄音結果可能只有單方、靜音或不可用。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
        }
    }
}

@Composable
fun VerificationLevelBadge(
    level: VerificationLevel,
    modifier: Modifier = Modifier
) {
    val darkSurface = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val label = when (level) {
        VerificationLevel.LEVEL_1_TRUE_DUAL_DIGITAL -> "Level 1・雙向數位（待驗證）"
        VerificationLevel.LEVEL_2_LOCAL_ONLY -> "Level 2・僅本地"
        VerificationLevel.LEVEL_2_REMOTE_ONLY -> "Level 2・僅遠端"
        VerificationLevel.LEVEL_3_ACOUSTIC_COUPLING -> "Level 3・擴音環境收音"
        VerificationLevel.LEVEL_4_SILENCE_OR_ZERO -> "Level 4・靜音或零資料"
        VerificationLevel.LEVEL_5_API_REJECTED -> "Level 5・不支援或 API 拒絕"
        VerificationLevel.UNKNOWN_NEEDS_HEADSET_CHECK -> "待確認・未完成耳機對照"
    }
    val color = when (level) {
        VerificationLevel.LEVEL_1_TRUE_DUAL_DIGITAL ->
            if (darkSurface) Color(0xFF81C784) else Color(0xFF2E7D32)
        VerificationLevel.LEVEL_2_LOCAL_ONLY, VerificationLevel.LEVEL_2_REMOTE_ONLY ->
            if (darkSurface) Color(0xFFFFD54F) else Color(0xFF705800)
        VerificationLevel.LEVEL_3_ACOUSTIC_COUPLING ->
            if (darkSurface) Color(0xFFFFB74D) else Color(0xFF8A4300)
        VerificationLevel.LEVEL_4_SILENCE_OR_ZERO ->
            if (darkSurface) Color(0xFFBFC2CA) else Color(0xFF50535A)
        VerificationLevel.LEVEL_5_API_REJECTED ->
            if (darkSurface) Color(0xFFFFB4AB) else Color(0xFFB3261E)
        VerificationLevel.UNKNOWN_NEEDS_HEADSET_CHECK -> MaterialTheme.colorScheme.primary
    }
    Text(
        text = label,
        modifier = modifier
            .background(color.copy(alpha = 0.14f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        color = color,
        style = MaterialTheme.typography.labelMedium
    )
}

@Composable
fun FileStatusBadge(
    status: RecordingFileStatus,
    modifier: Modifier = Modifier
) {
    val darkSurface = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val color = when (status) {
        RecordingFileStatus.COMPLETE ->
            if (darkSurface) Color(0xFF81C784) else Color(0xFF2E7D32)
        RecordingFileStatus.PARTIAL ->
            if (darkSurface) Color(0xFFFFD54F) else Color(0xFF705800)
        RecordingFileStatus.FAILED ->
            if (darkSurface) Color(0xFFFFB4AB) else Color(0xFFB3261E)
    }
    Text(
        text = "檔案：${status.labelZhTw}",
        modifier = modifier
            .background(color.copy(alpha = 0.14f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        color = color,
        style = MaterialTheme.typography.labelMedium
    )
}

@Composable
fun MetricRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    supportingText: String? = null
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            supportingText?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
