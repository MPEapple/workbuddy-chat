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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.workbuddy.gateway.Gw
import com.workbuddy.gateway.data.Account
import com.workbuddy.gateway.data.Platform
import com.workbuddy.gateway.data.ModelCatalog
import com.workbuddy.gateway.net.Upstream
import com.workbuddy.gateway.service.Checkin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val accountJson = Json { ignoreUnknownKeys = true; isLenient = true }

@Composable
fun AccountsScreen() {
    val accounts by Gw.accounts.accounts.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var showAdd by remember { mutableStateOf(false) }
    var showLogin by remember { mutableStateOf(false) }
    var showQoder by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf<String?>(null) }
    val kinds = remember(accounts) { accounts.map { it.plat }.distinct() }
    val shown = if (filter == null) accounts else accounts.filter { it.plat.key == filter }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "共 ${accounts.size} 个，启用 ${accounts.count { it.enabled }} 个",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { showLogin = true }) {
                Icon(Icons.Filled.Language, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text("网页登录")
            }
            TextButton(onClick = { showQoder = true }) { Text("Qoder") }
            TextButton(onClick = { showAdd = true }) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text("添加账号")
            }
        }

        if (kinds.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = filter == null,
                    onClick = { filter = null },
                    label = { Text("全部 ${accounts.size}") },
                )
                kinds.forEach { kind ->
                    FilterChip(
                        selected = filter == kind.key,
                        onClick = { filter = kind.key },
                        label = { Text(kind.label + " " + accounts.count { it.plat == kind }) },
                    )
                }
            }
        }

        if (accounts.isEmpty()) {
            Column(Modifier.padding(24.dp)) {
                Text(
                    text = "账号池为空",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "添加账号后网关才能转发请求。可以直接粘贴 accounts.json 里的一条记录。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(shown, key = { it.uid }) { account ->
                    AccountCard(
                        account = account,
                        onToggle = { enabled -> Gw.accounts.update(account.uid) { it.copy(enabled = enabled) } },
                        onDelete = { Gw.accounts.remove(account.uid) },
                        onRefresh = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    runCatching { Gw.ensureToken(account) }
                                }
                            }
                        },
                        onCheckin = { scope.launch { Checkin.runAll(listOf(account)) } },
                    )
                }
            }
        }
    }

    if (showLogin) {
        LoginWebDialog(
            onDismiss = { showLogin = false },
            onAdd = {
                Gw.accounts.upsert(it)
                showLogin = false
            },
        )
    }

    if (showQoder) {
        QoderLoginDialog(
            onDismiss = { showQoder = false },
            onAdd = {
                Gw.accounts.upsert(it)
                showQoder = false
            },
        )
    }

    if (showAdd) {
        AddAccountDialog(
            onDismiss = { showAdd = false },
            onAdd = {
                Gw.accounts.upsert(it)
                showAdd = false
            },
        )
    }
}

@Composable
private fun AccountCard(
    account: Account,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onRefresh: () -> Unit,
    onCheckin: () -> Unit,
) {
    val stamp = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    var credit by remember(account.uid) { mutableStateOf<String?>(null) }
    LaunchedEffect(account.uid, account.accessToken) {
        credit = if (!account.plat.chat) {
            "额度：该平台未接入查询"
        } else withContext(Dispatchers.IO) {
            runCatching { Upstream.billing(Gw.ensureToken(account)) }
                .fold(
                    onSuccess = { b ->
                        "积分 " + b.remain.toInt() + " / " + b.total.toInt() +
                            "（已用 " + b.used.toInt() + "）"
                    },
                    onFailure = { "积分查询失败" },
                )
        }
    }
    val statusColor = when {
        !account.enabled -> MaterialTheme.colorScheme.outline
        account.status == "ok" -> MaterialTheme.colorScheme.primary
        account.status == "expired" -> MaterialTheme.colorScheme.error
        account.status == "error" -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.outline
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(statusColor)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = account.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "${account.uid} · ${account.domain}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                Switch(checked = account.enabled, onCheckedChange = onToggle)
            }

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(
                    text = "状态 ${account.status}",
                    style = MaterialTheme.typography.bodySmall,
                    color = statusColor,
                )
                Text(
                    text = "请求 ${account.requests}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "失败 ${account.failures}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (account.failures > 0) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (account.expiresAt > 0) {
                Text(
                    text = "token 到期 ${stamp.format(Date(account.expiresAt))}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (account.lastError.isNotBlank()) {
                Text(
                    text = account.lastError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                )
            }

            Spacer(Modifier.height(6.dp))
            Text(
                text = credit ?: "积分读取中…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = buildString {
                    append(account.plat.label)
                    append(" · ")
                    append(if (account.lastCheckinAt <= 0L) "未签到" else "签到 " + stamp.format(Date(account.lastCheckinAt)))
                    if (account.checkinCredits.isNotBlank()) append(" +" + account.checkinCredits)
                    if (account.checkinNote.isNotBlank()) append("（" + account.checkinNote + "）")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onCheckin) { Text("签到") }
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Filled.Refresh, contentDescription = "刷新 token")
                }
                TextButton(onClick = onDelete) {
                    Text("移除", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun AddAccountDialog(onDismiss: () -> Unit, onAdd: (Account) -> Unit) {
    var raw by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var uid by remember { mutableStateOf("") }
    var enterprise by remember { mutableStateOf("") }
    var platform by remember { mutableStateOf(Platform.WB_CN) }
    var deviceId by remember { mutableStateOf("") }
    var machineToken by remember { mutableStateOf("") }
    var domain by remember { mutableStateOf("www.codebuddy.cn") }
    var access by remember { mutableStateOf("") }
    var refresh by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加账号") },
        text = {
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = raw,
                    onValueChange = { raw = it },
                    label = { Text("粘贴 accounts.json 中的一条记录") },
                    placeholder = { Text("{\"account\":{\"uid\":\"...\"},\"auth\":{\"accessToken\":\"...\"}}") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "贴了这个就不用再逐项填，uid 和 token 会自动解析。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Platform.entries.forEach { item ->
                        FilterChip(
                            selected = platform == item,
                            onClick = {
                                platform = item
                                domain = item.host
                            },
                            label = { Text(item.label, style = MaterialTheme.typography.labelSmall) },
                        )
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("备注名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = uid,
                    onValueChange = { uid = it },
                    label = { Text("uid") },
                    supportingText = { Text("accounts.json 里 account.uid，登录后的账号标识") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = enterprise,
                    onValueChange = { enterprise = it },
                    label = { Text("enterpriseId") },
                    supportingText = { Text("account.enterpriseId，国内 codebuddy 账号才有") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (platform == Platform.TRAE) {
                    OutlinedTextField(
                        value = deviceId,
                        onValueChange = { deviceId = it },
                        label = { Text("x-device-id") },
                        supportingText = { Text("TRAE 签到必填，缺失会返回 9004") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (platform == Platform.QODER_INTL) {
                    OutlinedTextField(
                        value = machineToken,
                        onValueChange = { machineToken = it },
                        label = { Text("Cosy-MachineToken") },
                        supportingText = { Text("Qoder 国际版领奖需要客户端原生机器身份") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                OutlinedTextField(
                    value = domain,
                    onValueChange = { domain = it },
                    label = { Text("domain") },
                    supportingText = { Text("国内 www.codebuddy.cn，国际 www.workbuddy.ai") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = access,
                    onValueChange = { access = it },
                    label = { Text("accessToken") },
                    supportingText = { Text("auth.accessToken，过期可用 refreshToken 换新") },
                    minLines = 1,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = refresh,
                    onValueChange = { refresh = it },
                    label = { Text("refreshToken") },
                    supportingText = { Text("auth.refreshToken，建议一起填") },
                    minLines = 1,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error.isNotBlank()) {
                    Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val parsed = if (raw.isNotBlank()) parseAccount(raw) else null
                val account = parsed
                    ?: buildAccount(name, uid, enterprise, domain, access, refresh, platform, deviceId, machineToken)
                if (account == null) {
                    error = "至少要能解析出 uid 或 accessToken"
                } else {
                    onAdd(account)
                }
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private fun buildAccount(
    name: String,
    uid: String,
    enterprise: String,
    domain: String,
    access: String,
    refresh: String,
    platform: Platform,
    deviceId: String,
    machineToken: String,
): Account? {
    if (uid.isBlank() && access.isBlank()) return null
    return Account(
        uid = uid.ifBlank { "acc-" + System.currentTimeMillis() },
        name = name,
        enterpriseId = enterprise,
        accessToken = access.trim(),
        refreshToken = refresh.trim(),
        domain = domain.ifBlank { platform.host },
        platform = platform.key,
        deviceId = deviceId.trim(),
        machineToken = machineToken.trim(),
        status = if (access.isBlank()) "expired" else "unknown",
    )
}

private fun parseAccount(raw: String): Account? {
    val root = runCatching { accountJson.parseToJsonElement(raw.trim()).jsonObject }.getOrNull() ?: return null
    val accountNode = (root["account"] as? JsonObject) ?: root
    val authNode = (root["auth"] as? JsonObject) ?: root

    val uid = str(accountNode, "uid") ?: str(root, "uid") ?: return null
    val nickname = str(accountNode, "nickname") ?: str(root, "name") ?: ""
    val enterprise = str(accountNode, "enterpriseId") ?: str(root, "enterpriseId") ?: ""
    val access = str(authNode, "accessToken") ?: str(root, "accessToken") ?: ""
    val refresh = str(authNode, "refreshToken") ?: str(root, "refreshToken") ?: ""
    val domain = str(authNode, "domain") ?: str(root, "domain") ?: "www.codebuddy.cn"
    val expiresAt = str(authNode, "expiresAt")?.toLongOrNull() ?: 0L
    val deviceId = str(authNode, "deviceId") ?: str(root, "deviceId") ?: ""
    val machineToken = str(authNode, "machineToken") ?: str(root, "machineToken") ?: ""

    if (access.isBlank() && refresh.isBlank()) return null
    return Account(
        uid = uid,
        name = nickname,
        enterpriseId = enterprise,
        accessToken = access,
        refreshToken = refresh,
        expiresAt = expiresAt,
        domain = domain,
        platform = Platform.guess(domain).key,
        deviceId = deviceId,
        machineToken = machineToken,
        status = if (access.isBlank()) "expired" else "unknown",
    )
}

private fun str(node: JsonObject, key: String): String? =
    (node[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
