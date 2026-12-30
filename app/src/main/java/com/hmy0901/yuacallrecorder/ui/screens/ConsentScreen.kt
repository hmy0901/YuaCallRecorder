package com.hmy0901.yuacallrecorder.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.hmy0901.yuacallrecorder.model.ConsentState
import com.hmy0901.yuacallrecorder.ui.components.UnverifiedAudioBanner

@Composable
fun ConsentScreen(
    consent: ConsentState,
    onConsentChanged: (ConsentState) -> Unit,
    onContinue: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("開始使用前", style = MaterialTheme.typography.headlineMedium)
        Text(
            "請閱讀並確認以下事項。前三項皆為必要條件；NLS 為選擇性功能。",
            style = MaterialTheme.typography.bodyLarge
        )
        UnverifiedAudioBanner()
        ConsentCheckRow(
            checked = consent.legalConsentAccepted,
            text = "我已了解並會遵守所在地法規，且負責在開始前取得通話各方適當同意。",
            onCheckedChange = {
                onConsentChanged(consent.copy(legalConsentAccepted = it))
            }
        )
        ConsentCheckRow(
            checked = consent.privacyLocalStorageAccepted,
            text = "我了解錄音預設僅儲存在本機私有空間、不會上傳；未來唯一連網用途僅限手動檢查更新。",
            onCheckedChange = {
                onConsentChanged(consent.copy(privacyLocalStorageAccepted = it))
            }
        )
        ConsentCheckRow(
            checked = consent.unverifiedDualAudioAcknowledged,
            text = "我了解目前「未驗證雙向原始音訊」，且 App 不會隱藏錄音狀態。",
            onCheckedChange = {
                onConsentChanged(consent.copy(unverifiedDualAudioAcknowledged = it))
            }
        )
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ConsentCheckRow(
                    checked = consent.nlsOptInEnabled,
                    text = "（選擇性）我了解通知存取權（NLS）僅供本機比對 LINE 通話候選；只會以提示通知等待我手動點擊開始，絕不在背景靜默啟動。",
                    onCheckedChange = {
                        onConsentChanged(
                            consent.copy(
                                nlsOptInEnabled = it,
                                candidatePromptEnabled = it
                            )
                        )
                    }
                )
            }
        }
        Button(
            onClick = onContinue,
            enabled = consent.canProceedToApp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("進入 App")
        }
        if (!consent.canProceedToApp) {
            Text(
                "請先勾選前三項必要確認。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun ConsentCheckRow(
    checked: Boolean,
    text: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Text(
            text = text,
            modifier = Modifier.padding(top = 12.dp, end = 8.dp),
            style = MaterialTheme.typography.bodyMedium
        )
    }
}
