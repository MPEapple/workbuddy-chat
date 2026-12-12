package com.workbuddy.gateway.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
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
    var savedTip by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("设置", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)

        Panel {
            SectionLabel("监听")
            Field("端口", port, "8787", KeyboardType.Number) { port = it.filter { ch -> ch.isDigit() } }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "改端口要重启网关才生效。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Panel {
            SectionLabel("本地密钥")
            Field("API Key", key, "留空则网关对局域网开放", KeyboardType.Text) { key = it }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "客户端用 Authorization: Bearer <密钥> 或 X-Api-Key。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Panel {
            SectionLabel("路由策略")
            RouteMode.entries.forEach { item ->
                val picked = item == mode
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .background(
                            if (picked) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surface,
                            RoundedCornerShape(2.dp),
                        )
                        .clickable { mode = item }
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = item.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = item.name.lowercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Panel {
            SectionLabel("默认模型")
            Field("model", model, "auto", KeyboardType.Text) { model = it }
            Spacer(Modifier.height(8.dp))
            Row {
                listOf("auto", "fast-model", "gpt-5.6-sol", "deepseek-v4-pro").forEach { preset ->
                    Text(
                        text = preset,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (model == preset) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(2.dp))
                            .clickable { model = preset }
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "目录里共 ${ModelCatalog.officialModels().size} 个正式模型，别名会自动映射。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("开机自启网关", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                    Text(
                        text = "打开 App 时自动拉起前台服务",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = autoStart, onCheckedChange = { autoStart = it })
            }
        }

        SolidButton("保存设置") {
            val parsedPort = port.toIntOrNull()?.takeIf { it in 1024..65535 } ?: GwSettings.DEFAULT_PORT
            Gw.settings.save(
                saved.copy(
                    port = parsedPort,
                    localKey = key,
                    routeMode = mode,
                    defaultModel = model.ifBlank { "auto" },
                    autoStart = autoStart,
                )
            )
            savedTip = "已保存"
        }
        if (savedTip.isNotBlank()) {
            Text(savedTip, style = MaterialTheme.typography.labelSmall, color = Ink.Moss)
        }

        Text(
            text = "签名证书与 keystore.properties 随仓库公开，仅用于产出可安装的包。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
