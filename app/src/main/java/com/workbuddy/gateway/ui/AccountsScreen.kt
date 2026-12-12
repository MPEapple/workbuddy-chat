package com.workbuddy.gateway.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.workbuddy.gateway.data.Account
import com.workbuddy.gateway.data.ModelCatalog
import com.workbuddy.gateway.net.Upstream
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

private val json = Json { ignoreUnknownKeys = true; isLenient = true }

@Composable
fun AccountsScreen() {
    val accounts by Gw.accounts.accounts.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var showAdd by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("账号池", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)
                Text(
                    text = "${accounts.count { it.enabled }} 启用 / ${accounts.size} 总数",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            GhostButton("添加") { showAdd = true }
        }
        ThinDivider()

        if (accounts.isEmpty()) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    text = "还没有账号。点右上角「添加」，把 accounts.json 里的那一条粘进来。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(accounts, key = { it.uid }) { account ->
                    AccountRow(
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
                    )
                    ThinDivider(alpha = 0.5f)
                }
            }
        }
    }

    if (showAdd) {
        AddAccountDialog(
            onDismiss = { showAdd = false },
            onAdd = { saved ->
                Gw.accounts.upsert(saved)
                showAdd = false
            },
        )
    }
}

@Composable
private fun AccountRow(
    account: Account,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onRefresh: () -> Unit,
) {
    val stamp = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    val statusColor = when (account.status) {
        "ok" -> Ink.Moss
        "expired" -> Ink.Ochre
        "error" -> Ink.Vermilion
        else -> Ink.Muted
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .padding(end = 10.dp)
                    .height(30.dp)
                    .background(statusColor, RoundedCornerShape(1.dp))
                    .width2()
            )
            Column(Modifier.weight(1f)) {
                Text(
                    text = account.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = "${account.uid.take(12)}… · ${account.domain}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = account.enabled, onCheckedChange = onToggle)
        }

        Spacer(Modifier.height(6.dp))
        Row {
            Text(
                text = account.status.uppercase(),
                style = MaterialTheme.typography.labelSmall,
                color = statusColor,
            )
            Text(
                text = "  ·  ${account.requests} 次 / 失败 ${account.failures}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (account.expiresAt > 0) {
            Text(
                text = "token 到期 ${stamp.format(Date(account.expiresAt))}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (account.lastError.isNotBlank()) {
            Text(
                text = account.lastError,
                style = MaterialTheme.typography.labelSmall,
                color = Ink.Vermilion,
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostButton("刷新 token", onClick = onRefresh)
            GhostButton("删除", onClick = onDelete)
        }
    }
}

private fun Modifier.width2(): Modifier = this.then(Modifier.width(2.dp))

@Composable
private fun AddAccountDialog(onDismiss: () -> Unit, onAdd: (Account) -> Unit) {
    var raw by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var uid by remember { mutableStateOf("") }
    var enterprise by remember { mutableStateOf("") }
    var domain by remember { mutableStateOf("www.codebuddy.cn") }
    var access by remember { mutableStateOf("") }
    var refresh by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text("添加账号", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SectionLabel("粘贴 accounts.json 片段（可选）")
                Field(
                    label = "JSON",
                    value = raw,
                    hint = "{\"account\":{...},\"auth\":{...}} 或单行 token",
                    onChange = { raw = it },
                )
                Spacer(Modifier.height(8.dp))
                SectionLabel("或者逐项填写")
                Field("备注名", name, "例如 主号") { name = it }
                Field("uid", uid, "账号 uid") { uid = it }
                Field("enterpriseId", enterprise, "国内号必填") { enterprise = it }
                Field("domain", domain, "www.codebuddy.cn / www.workbuddy.ai") { domain = it }
                Field("accessToken", access, "accessToken") { access = it }
                Field("refreshToken", refresh, "refreshToken") { refresh = it }
                if (error.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(error, style = MaterialTheme.typography.labelSmall, color = Ink.Vermilion)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val parsed = if (raw.isNotBlank()) parseAccount(raw) else null
                val account = parsed ?: buildAccount(name, uid, enterprise, domain, access, refresh)
                if (account == null) {
                    error = "至少要有 uid 或能解析出账号"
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
): Account? {
    if (uid.isBlank() && access.isBlank()) return null
    return Account(
        uid = uid.ifBlank { "acc-" + System.currentTimeMillis() },
        name = name,
        enterpriseId = enterprise,
        accessToken = access.trim(),
        refreshToken = refresh.trim(),
        domain = domain.ifBlank { "www.codebuddy.cn" },
        status = if (access.isBlank()) "expired" else "unknown",
    )
}

/** 兼容两种形状：{account:{},auth:{}} 和扁平字段 */
private fun parseAccount(raw: String): Account? {
    val root = runCatching { json.parseToJsonElement(raw.trim()).jsonObject }.getOrNull() ?: return null
    val accountNode = (root["account"] as? JsonObject) ?: root
    val authNode = (root["auth"] as? JsonObject) ?: root

    val uid = str(accountNode, "uid") ?: str(root, "uid") ?: return null
    val nickname = str(accountNode, "nickname") ?: str(root, "name") ?: ""
    val enterprise = str(accountNode, "enterpriseId") ?: str(root, "enterpriseId") ?: ""
    val access = str(authNode, "accessToken") ?: str(root, "accessToken") ?: ""
    val refresh = str(authNode, "refreshToken") ?: str(root, "refreshToken") ?: ""
    val domain = str(authNode, "domain") ?: str(root, "domain") ?: "www.codebuddy.cn"
    val expiresAt = str(authNode, "expiresAt")?.toLongOrNull() ?: 0L

    if (access.isBlank() && refresh.isBlank()) return null
    return Account(
        uid = uid,
        name = nickname,
        enterpriseId = enterprise,
        accessToken = access,
        refreshToken = refresh,
        expiresAt = expiresAt,
        domain = domain,
        status = if (access.isBlank()) "expired" else "unknown",
    )
}

private fun str(node: JsonObject, key: String): String? =
    (node[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

@Suppress("unused")
private fun modelHint(): String = ModelCatalog.MODELS.first()
