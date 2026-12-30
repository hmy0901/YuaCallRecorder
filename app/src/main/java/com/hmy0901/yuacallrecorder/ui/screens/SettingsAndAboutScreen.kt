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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.hmy0901.yuacallrecorder.ui.MainUiActions
import com.hmy0901.yuacallrecorder.ui.UpdateChannelOption
import com.hmy0901.yuacallrecorder.ui.UpdatePanelActions
import com.hmy0901.yuacallrecorder.ui.UpdatePanelState
import com.hmy0901.yuacallrecorder.ui.components.UnverifiedAudioBanner
import com.hmy0901.yuacallrecorder.ui.components.UpdateCard

@Composable
fun SettingsAndAboutScreen(
    actions: MainUiActions,
    updateState: UpdatePanelState = UpdatePanelState(),
    updateActions: UpdatePanelActions? = null
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("設定與關於", style = MaterialTheme.typography.headlineMedium)
        UnverifiedAudioBanner()

        InfoCard(title = "關於 YuaCallRecorder") {
            Detail(
                "版本",
                "YuaCallRecorder v${updateState.currentVersionName}（versionCode ${updateState.currentVersionCode}）"
            )
            Detail("套件名稱", "com.hmy0901.yuacallrecorder")
            Detail("授權條款", "AGPL-3.0-only（完整授權文本隨附於專案 LICENSE）")
            Text(
                "本程式與 LINE 官方無關；目前為技術診斷驗證版，雙向通話錄音與指定對象錄音尚未完成實機證實。",
                style = MaterialTheme.typography.bodyMedium
            )
        }

        UpdateCard(
            state = updateState,
            actions = updateActions ?: DefaultUpdatePanelActions
        )

        InfoCard(title = "隱私摘要") {
            Detail("儲存位置", "錄音存放於本機私有 noBackupFilesDir。")
            Detail("備份與轉移", "關閉備份與裝置轉移。")
            Detail("追蹤與廣告", "零追蹤、零廣告。")
            Detail("網路", "錄音不會上傳；更新檢查依自動檢查設定執行。")
        }

        InfoCard(title = "通知存取權") {
            Text(
                "通知存取權（NLS）為選用功能，只在本機比對 LINE 通話候選並送出手動提示；絕不背景靜默啟動錄音。",
                style = MaterialTheme.typography.bodyMedium
            )
            Button(
                onClick = actions::onOpenNotificationAccessSettings,
                modifier = Modifier.fillMaxWidth()
            ) { Text("前往系統通知存取權設定") }
            Text(
                "Android 13 以上可能需先在 App 資訊中允許「受限制設定」。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private object DefaultUpdatePanelActions : UpdatePanelActions {
    override fun onSelectChannel(channel: UpdateChannelOption) = Unit
    override fun onToggleAutoCheck(enabled: Boolean) = Unit
    override fun onCheckNow() = Unit
    override fun onStartDownload() = Unit
    override fun onCancelDownload() = Unit
    override fun onRetry() = Unit
    override fun onRequestInstallPermission() = Unit
    override fun onConfirmInstall() = Unit
}

@Composable
private fun InfoCard(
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
private fun Detail(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
