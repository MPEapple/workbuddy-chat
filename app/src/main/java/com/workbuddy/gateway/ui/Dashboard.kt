package com.workbuddy.gateway.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.workbuddy.gateway.Gw
import com.workbuddy.gateway.data.StatsStore
import com.workbuddy.gateway.net.Upstream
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

    val ready = accounts.count { it.enabled && !it.dead }
    val addresses = remember(port, running) { Gw.localAddresses() }

    var billing by remember { mutableStateOf("") }
    var billingBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("网关", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)
                Text(
                    text = if (running) "监听 0.0.0.0:$port" else "未启动",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(
                        Modifier
                            .size(7.dp)
                            .background(if (running) Ink.Moss else Ink.Muted, CircleShape)
                    )
                    Spacer(Modifier.size(6.dp))
                    Text(
                        text = if (running) "RUNNING" else "STOPPED",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (running) Ink.Moss else Ink.Muted,
                    )
                }
                Text(
                    text = "$ready/${accounts.size} 账号可用",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        SolidButton(
            text = if (running) "停止网关" else "启动网关",
            enabled = accounts.isNotEmpty() || running,
            onClick = { onToggleGateway(!running) },
        )
        if (bindError != null && !running) {
            Text(
                text = "启动失败：$bindError",
                style = MaterialTheme.typography.labelMedium,
                color = Ink.Vermilion,
            )
        }

        Panel {
            SectionLabel("连接地址")
            if (addresses.isEmpty()) {
                Text("未启动", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                addresses.forEach { address ->
                    KV("base_url", "http://$address/v1")
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "密钥：${Gw.settings.current().localKey.ifBlank { "未设置（网关对外开放）" }}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Panel {
            SectionLabel("实时计数")
            KV("requests", stats.requests.toString())
            KV("success", stats.success.toString(), Ink.Moss)
            KV("failed", stats.failed.toString(), if (stats.failed > 0) Ink.Vermilion else Ink.Muted)
            KV("inflight", stats.active.toString())
        }

        Panel {
            SectionLabel("当前账号用量")
            GhostButton(
                text = if (billingBusy) "查询中…" else "查积分",
            ) {
                if (billingBusy) return@GhostButton
                billingBusy = true
                scope.launch {
                    billing = withContext(Dispatchers.IO) {
                        val account = Gw.accounts.snapshot().firstOrNull { it.enabled && !it.dead }
                            ?: return@withContext "账号池为空"
                        runCatching {
                            val readyAccount = Gw.ensureToken(account)
                            val data = Upstream.billing(readyAccount)
                            "剩余 ${fmt(data.remain)} / 共 ${fmt(data.total)}（已用 ${fmt(data.used)}）"
                        }.getOrElse { "查询失败：${it.message}" }
                    }
                    billingBusy = false
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = billing.ifBlank { "点上面的按钮拉一次" },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Panel {
            SectionLabel("已实现端点")
            KV("GET", "/health")
            KV("GET", "/v1/models")
            KV("POST", "/v1/chat/completions")
            KV("POST", "/v1/messages")
            KV("POST", "/v1/responses")
            KV("GET", "/api/usage_summary")
            KV("GET", "/api/rate_limit")
            KV("GET", "/api/snapshots")
            KV("POST", "/api/desensitize_check")
            KV("GET", "/api/checkin/status")
            KV("POST", "/api/checkin/claim")
        }
    }
}

private fun fmt(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString() else String.format("%.2f", value)
