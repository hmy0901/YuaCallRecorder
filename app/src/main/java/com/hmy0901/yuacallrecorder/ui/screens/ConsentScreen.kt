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
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("首次使用設定", style = MaterialTheme.typography.headlineMedium)
        Text(
            "此為一次性 App 設定精靈；必要的 Android 系統權限仍須依各功能要求逐項授權，不能由此略過。",
            style = MaterialTheme.typography.bodyLarge
        )
        UnverifiedAudioBanner()
        Text(
            "加入指定對象規則 ≠ 對方同意。每次通話仍須在開始擷取前，取得通話各方適當同意。",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.error
        )
        ConsentCheckRow(
            checked = consent.legalConsentAccepted,
            text = "我已了解並會遵守所在地法規，且負責在每次開始前取得通話各方適當同意。",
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
            text = "我了解目前未驗證雙向數位音訊，且 App 不會隱藏錄音狀態。",
            onCheckedChange = {
                onConsentChanged(consent.copy(unverifiedDualAudioAcknowledged = it))
            }
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("選用：NLS 候選監聽", style = MaterialTheme.typography.titleMedium)
                Text(
                    "通知存取權只在本機比對候選並可顯示提醒；它不會啟動錄音，也不會啟動麥克風或 MediaProjection 前景服務。",
                    style = MaterialTheme.typography.bodySmall
                )
                ConsentCheckRow(
                    checked = consent.nlsOptInEnabled,
                    text = "我選擇啟用本機 NLS 候選提醒；提醒不會自動開始錄音。",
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

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("可見投影待命", style = MaterialTheme.typography.titleMedium)
                Text(
                    "待命只保留 Android 投影授權、零音訊採集；開始診斷錄音時仍須確認本次通話同意，並由系統提供可見狀態。",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        Button(
            onClick = onContinue,
            enabled = consent.canProceedToApp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("完成設定並進入 App")
        }
        if (!consent.canProceedToApp) {
            Text(
                "請完成三項必要確認；可選 NLS 不影響設定完成。",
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
