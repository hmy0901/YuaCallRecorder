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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import com.hmy0901.yuacallrecorder.model.ContactRule
import com.hmy0901.yuacallrecorder.ui.MainUiActions
import com.hmy0901.yuacallrecorder.ui.MainUiState

@Composable
fun RulesScreen(state: MainUiState, actions: MainUiActions) {
    var editingRule by remember { mutableStateOf<ContactRule?>(null) }
    var creatingRule by remember { mutableStateOf(false) }
    var ruleToDelete by remember { mutableStateOf<ContactRule?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("指定對象規則", style = MaterialTheme.typography.headlineMedium)
        Card {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "無法可靠辨識時不自動錄音。Android 14–16 不支援背景直接啟動錄音；僅能發送提示通知，等待使用者手動點擊。",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    "規則只用於本機比對通知候選，不會自行開始錄音；任何錄音都必須由使用者確認並手動啟動。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Button(
            onClick = { creatingRule = true },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("新增指定對象")
        }
        if (state.rules.isEmpty()) {
            Text(
                "目前沒有指定對象規則。",
                modifier = Modifier.padding(vertical = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        state.rules.forEach { rule ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(rule.displayAlias, style = MaterialTheme.typography.titleMedium)
                            Text(
                                "完整比對：${rule.exactKeyOrAlias}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (rule.enabled) "啟用" else "停用")
                            Switch(
                                checked = rule.enabled,
                                onCheckedChange = {
                                    actions.onUpdateRule(rule.copy(enabled = it))
                                }
                            )
                        }
                    }
                    val directions = listOfNotNull(
                        "來電".takeIf { rule.allowIncoming },
                        "去電".takeIf { rule.allowOutgoing }
                    ).joinToString("、").ifBlank { "未設定" }
                    Text(
                        "方向：$directions",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { editingRule = rule },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("編輯")
                        }
                        OutlinedButton(
                            onClick = { ruleToDelete = rule },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("刪除")
                        }
                    }
                }
            }
        }
    }

    if (creatingRule) {
        RuleEditorDialog(
            initialRule = null,
            onDismiss = { creatingRule = false },
            onSave = { alias, key, incoming, outgoing ->
                actions.onCreateRule(alias, key, incoming, outgoing)
                creatingRule = false
            }
        )
    }
    editingRule?.let { rule ->
        RuleEditorDialog(
            initialRule = rule,
            onDismiss = { editingRule = null },
            onSave = { alias, key, incoming, outgoing ->
                actions.onUpdateRule(
                    rule.copy(
                        displayAlias = alias,
                        exactKeyOrAlias = key,
                        allowIncoming = incoming,
                        allowOutgoing = outgoing
                    )
                )
                editingRule = null
            }
        )
    }
    ruleToDelete?.let { rule ->
        AlertDialog(
            onDismissRequest = { ruleToDelete = null },
            title = { Text("確認刪除規則") },
            text = { Text("確定刪除「${rule.displayAlias}」？此操作無法復原。") },
            confirmButton = {
                TextButton(onClick = {
                    actions.onDeleteRule(rule.ruleId)
                    ruleToDelete = null
                }) {
                    Text("刪除")
                }
            },
            dismissButton = {
                TextButton(onClick = { ruleToDelete = null }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun RuleEditorDialog(
    initialRule: ContactRule?,
    onDismiss: () -> Unit,
    onSave: (String, String, Boolean, Boolean) -> Unit
) {
    var alias by remember(initialRule) { mutableStateOf(initialRule?.displayAlias.orEmpty()) }
    var key by remember(initialRule) { mutableStateOf(initialRule?.exactKeyOrAlias.orEmpty()) }
    var incoming by remember(initialRule) { mutableStateOf(initialRule?.allowIncoming ?: true) }
    var outgoing by remember(initialRule) { mutableStateOf(initialRule?.allowOutgoing ?: false) }
    val canSave = alias.isNotBlank() && key.isNotBlank() && (incoming || outgoing)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initialRule == null) "新增指定對象" else "編輯指定對象") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = alias,
                    onValueChange = { alias = it },
                    label = { Text("顯示別名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text("完整比對別名或識別字串") },
                    supportingText = { Text("請輸入完整值；通知比對不使用模糊配對。") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = incoming, onCheckedChange = { incoming = it })
                    Text("來電")
                    Checkbox(checked = outgoing, onCheckedChange = { outgoing = it })
                    Text("去電")
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(alias.trim(), key.trim(), incoming, outgoing) },
                enabled = canSave
            ) {
                Text("儲存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
