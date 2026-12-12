package com.workbuddy.gateway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.workbuddy.gateway.Gw
import com.workbuddy.gateway.data.LogStore
import com.workbuddy.gateway.data.StatsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun DashboardScreen(onToggleGateway: (Boolean) -> Unit) {
    val running by Gw.running.collectAsStateWithLifecycle()
    val port by Gw.port.collectAsStateWithLifecycle()
    val accounts by Gw.accounts.accounts.collectAsStateWithLifecycle()
    val stats by StatsStore.stats.collectAsStateWithLifecycle()
    val bindError by Gw.bindError.collectAsStateWithLifecycle()
    val settings by Gw.settings.settings.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    val ready = accounts.count { it.enabled && !it.dead }
    val addresses = remember(port, running) { Gw.localAddresses() }
    val primary = addresses.firstOrNull()

    var billing by remember { mutableStateOf("") }
    var billingBusy by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionCard("服务状态") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(if (running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, 10)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = if (running) "运行中" else "已停止",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = if (running) "监听 0.0.0.0:$port · $ready/${accounts.size} 个账号可用"
                        else "前台服务未启动",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Button(onClick = { onToggleGateway(!running) }) {
                    if (!running) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(if (running) "停止" else "启动")
                }
            }

            if (bindError != null && !running) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "启动失败：$bindError",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Spacer(Modifier.height(12.dp))
            if (primary != null) {
                KeyValueRow("Base URL", "http://$primary/v1", mono = true)
                KeyValueRow("API Key", settings.localKey.ifBlank { "未设置（开放访问）" }, mono = true)
                KeyValueRow("路由策略", settings.routeMode.name.lowercase(), mono = true)
                KeyValueRow("默认模型", settings.defaultModel, mono = true)
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { clipboard.setText(AnnotatedString("http://$primary/v1")) }) {
                    Text("复制地址")
                }
            } else {
                Text(
                    text = "启动后这里会显示局域网可用的接入地址。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricTile("请求", stats.requests.toString(), Modifier.weight(1f))
            MetricTile("成功", stats.success.toString(), Modifier.weight(1f), MaterialTheme.colorScheme.primary)
            MetricTile(
                "失败",
                stats.failed.toString(),
                Modifier.weight(1f),
                if (stats.failed > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
            MetricTile("进行中", stats.active.toString(), Modifier.weight(1f))
        }

        SectionCard("客户端接入") {
            MonoBlock(
                listOf(
                    "export OPENAI_BASE_URL=http://${primary ?: "127.0.0.1"}:$port/v1",
                    "export OPENAI_API_KEY=${settings.localKey.ifBlank { "任意值" }}",
                    "前缀 /v1 同时支持 chat/completions、messages、responses",
                )
            )
        }

        SectionCard("账号额度") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "读取账号池里第一个可用账号的积分余额。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    enabled = !billingBusy,
                    onClick = {
                        if (billingBusy) return@OutlinedButton
                        billingBusy = true
                        scope.launch {
                            billing = withContext(Dispatchers.IO) {
                                val account = Gw.accounts.snapshot().firstOrNull { it.enabled && !it.dead }
                                    ?: return@withContext "账号池为空"
                                runCatching {
                                    val readyAccount = Gw.ensureToken(account)
                                    val data = com.workbuddy.gateway.net.Upstream.billing(readyAccount)
                                    "剩余 ${fmt(data.remain)} / 共 ${fmt(data.total)}，已用 ${fmt(data.used)}"
                                }.getOrElse {
                                    LogStore.warn("额度查询失败：${it.message}")
                                    "查询失败：${it.message}"
                                }
                            }
                            billingBusy = false
                        }
                    },
                ) { Text(if (billingBusy) "查询中" else "查询") }
            }
            if (billing.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = billing,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        SectionCard("端点") {
            listOf(
                "GET  /health" to "健康检查",
                "GET  /v1/models" to "模型目录",
                "POST /v1/chat/completions" to "OpenAI 对话",
                "POST /v1/messages" to "Anthropic 对话",
                "POST /v1/responses" to "OpenAI Responses",
                "GET  /api/usage_summary" to "额度汇总",
                "GET  /api/rate_limit" to "冷却状态",
                "GET  /api/snapshots" to "账号快照",
                "POST /api/desensitize_check" to "内容预检",
                "GET  /api/checkin/status" to "签到状态",
                "POST /api/checkin/claim" to "领取签到",
            ).forEach { (path, desc) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                ) {
                    Text(
                        text = path,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = desc,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

private fun fmt(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString() else String.format("%.2f", value)
