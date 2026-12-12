package com.workbuddy.gateway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.workbuddy.gateway.Gw
import com.workbuddy.gateway.data.GwSettings
import com.workbuddy.gateway.data.ModelCatalog
import com.workbuddy.gateway.data.RouteMode

@Composable
fun SettingsScreen() {
    val saved by Gw.settings.settings.collectAsStateWithLifecycle()
    var port by remember { mutableStateOf(saved.port.toString()) }
    var key by remember { mutableStateOf(saved.localKey) }
    var mode by remember { mutableStateOf(saved.routeMode) }
    var model by remember { mutableStateOf(saved.defaultModel) }
    var autoStart by remember { mutableStateOf(saved.autoStart) }
    var autoCheckin by remember { mutableStateOf(saved.autoCheckin) }
    var checkinHour by remember { mutableStateOf(saved.checkinHour.toString()) }
    var checkinMinute by remember { mutableStateOf(saved.checkinMinute.toString()) }
    var tip by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionCard("服务") {
            OutlinedTextField(
                value = port,
                onValueChange = { port = it.filter { ch -> ch.isDigit() }.take(5) },
                label = { Text("监听端口") },
                supportingText = { Text("修改后需重启网关生效") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = key,
                onValueChange = { key = it },
                label = { Text("API Key") },
                supportingText = { Text("留空则局域网内无需鉴权") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("开机自动启动", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "打开 App 时启动前台服务",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = autoStart, onCheckedChange = { autoStart = it })
            }
        }

        SectionCard("账号签到") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("每日自动签到", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "网关运行时到点自动为池内账号签到",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = autoCheckin, onCheckedChange = { autoCheckin = it })
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = checkinHour,
                    onValueChange = { checkinHour = it.filter { ch -> ch.isDigit() }.take(2) },
                    label = { Text("时") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = checkinMinute,
                    onValueChange = { checkinMinute = it.filter { ch -> ch.isDigit() }.take(2) },
                    label = { Text("分") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "每天到这个点之后，当天还没签到的账号会被逐个补签；WorkBuddy 走官方积分接口，其它平台接口未公开时跳过。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionCard("路由策略") {
            RouteMode.entries.toList().forEach { item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.RadioButton(
                        selected = mode == item,
                        onClick = { mode = item },
                    )
                    Column(Modifier.weight(1f)) {
                        Text(item.label, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = item.name.lowercase(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        SectionCard("默认模型") {
            OutlinedTextField(
                value = model,
                onValueChange = { model = it },
                label = { Text("model") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("auto", "fast-model", "gpt-5.6-sol").forEach { preset ->
                    androidx.compose.material3.AssistChip(
                        onClick = { model = preset },
                        label = { Text(preset) },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "目录含 ${ModelCatalog.officialModels().size} 个正式模型，别名自动映射。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Button(
            onClick = {
                val parsed = port.toIntOrNull()?.takeIf { it in 1024..65535 } ?: GwSettings.DEFAULT_PORT
                Gw.settings.save(
                    saved.copy(
                        port = parsed,
                        localKey = key,
                        routeMode = mode,
                        defaultModel = model.ifBlank { "auto" },
                        autoStart = autoStart,
                        autoCheckin = autoCheckin,
                        checkinHour = checkinHour.toIntOrNull()?.coerceIn(0, 23) ?: 9,
                        checkinMinute = checkinMinute.toIntOrNull()?.coerceIn(0, 59) ?: 5,
                    )
                )
                tip = "已保存；端口变更需重启网关"
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("保存") }

        if (tip.isNotBlank()) {
            Text(tip, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }

        Text(
            text = "签名证书与口令随仓库公开，仅用于产出可安装的包。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
