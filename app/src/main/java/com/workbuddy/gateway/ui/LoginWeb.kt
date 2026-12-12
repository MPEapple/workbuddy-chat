package com.workbuddy.gateway.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.workbuddy.gateway.data.Account
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 网页登录：在应用内浏览器里登录官方站点，登录后自动抓取 localStorage / sessionStorage
 * 里的 token 与账号标识，直接生成账号池条目。
 *
 * 登录动作始终发生在官方页面上，密码不经过网关。
 */
@Composable
fun LoginWebDialog(
    onDismiss: () -> Unit,
    onAdd: (Account) -> Unit,
) {
    var intl by remember { mutableStateOf(false) }
    var engine by remember { mutableStateOf("检测中…") }
    var harvested by remember { mutableStateOf<Account?>(null) }
    var scanning by remember { mutableStateOf(true) }

    val host = if (intl) "www.workbuddy.ai" else "www.codebuddy.cn"
    val entry = if (intl) "https://www.workbuddy.ai/" else "https://www.codebuddy.cn/"

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("网页登录", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = engine,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }

                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = !intl,
                        onClick = { intl = false; harvested = null; scanning = true },
                        label = { Text("国内") },
                    )
                    FilterChip(
                        selected = intl,
                        onClick = { intl = true; harvested = null; scanning = true },
                        label = { Text("国际") },
                    )
                    Spacer(Modifier.weight(1f))
                    if (scanning) {
                        CircularProgressIndicator(Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "登录后自动抓取",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                harvested?.let { account ->
                    OutlinedCard(Modifier.fillMaxWidth().padding(12.dp)) {
                        Column(Modifier.padding(12.dp)) {
                            Text("已抓到登录凭据", style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "账号 ${account.displayName}｜$host",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                "accessToken ${account.accessToken.take(18)}…（${account.accessToken.length} 位）",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { scanning = true; harvested = null }) { Text("重新抓取") }
                                TextButton(onClick = { onAdd(account) }) { Text("加入账号池") }
                            }
                        }
                    }
                }

                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { context ->
                        WebView(context).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.userAgentString = settings.userAgentString + " W2API/1.0"
                            engine = WebView.getCurrentWebViewPackage()?.let {
                                "${it.packageName} ${it.versionName}"
                            } ?: "系统 WebView"

                            addJavascriptInterface(
                                object {
                                    @JavascriptInterface
                                    fun onStorage(payload: String) {
                                        if (harvested != null) return
                                        val found = Harvest.parse(payload, host) ?: return
                                        harvested = found
                                        scanning = false
                                    }
                                },
                                "W2Bridge",
                            )

                            webViewClient = object : WebViewClient() {
                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    super.onPageStarted(view, url, favicon)
                                    view?.evaluateJavascript(Harvest.PROBE, null)
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    view?.evaluateJavascript(Harvest.PROBE, null)
                                }
                            }
                            loadUrl(entry)
                        }
                    },
                    update = { view ->
                        val target = if (intl) "https://www.workbuddy.ai/" else "https://www.codebuddy.cn/"
                        if (!view.url.orEmpty().contains(host)) view.loadUrl(target)
                    },
                )
            }
        }
    }
}

/** 从页面存储里挑出 token 与账号标识 */
object Harvest {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val tokenKeys = listOf("accesstoken", "access_token", "token", "authorization", "id_token")
    private val refreshKeys = listOf("refreshtoken", "refresh_token")
    private val uidKeys = listOf("uid", "userid", "user_id", "accountid", "account_id", "sub")
    private val entKeys = listOf("enterpriseid", "enterprise_id", "corpid", "corp_id", "tenantid")

    /** 页面里每 1.5 秒扫一次存储，有新值就回传 */
    val PROBE = """
        (function(){
          if (window.__w2probe) return;
          window.__w2probe = true;
          function dump(){
            var out = {};
            try {
              for (var i = 0; i < localStorage.length; i++) {
                var k = localStorage.key(i);
                out[k] = localStorage.getItem(k);
              }
            } catch (e) {}
            try {
              for (var i = 0; i < sessionStorage.length; i++) {
                var k = sessionStorage.key(i);
                out['s:' + k] = sessionStorage.getItem(k);
              }
            } catch (e) {}
            try { if (window.W2Bridge) window.W2Bridge.onStorage(JSON.stringify(out)); } catch (e) {}
          }
          dump();
          setInterval(dump, 1500);
        })();
    """.trimIndent()

    fun parse(payload: String, host: String): Account? {
        val root = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: return null
        val flat = flatten(root)

        val access = pick(flat, tokenKeys) ?: return null
        if (access.length < 20) return null
        val refresh = pick(flat, refreshKeys).orEmpty()
        val claims = claimsOf(access)

        val uid = pick(flat, uidKeys)
            ?: claims?.let { claim(it, uidKeys) }
            ?: ""
        if (uid.isEmpty()) return null

        val enterprise = pick(flat, entKeys)
            ?: claims?.let { claim(it, entKeys) }
            ?: ""

        return Account(
            uid = uid,
            name = uid,
            enterpriseId = enterprise,
            accessToken = access,
            refreshToken = refresh,
            domain = host,
        )
    }

    /** 把嵌套对象摊平成 路径末段 → 字符串，方便按 key 名匹配 */
    private fun flatten(root: JsonObject): Map<String, String> {
        val out = mutableMapOf<String, String>()
        fun walk(prefix: String, obj: JsonObject, depth: Int) {
            if (depth > 3) return
            obj.forEach { (key, value) ->
                val simple = key.substringAfterLast('.').lowercase()
                when (value) {
                    is JsonObject -> walk(simple, value, depth + 1)
                    is kotlinx.serialization.json.JsonArray -> Unit
                    else -> {
                        val text = value.jsonPrimitive.contentOrNull ?: return@forEach
                        if (text.isNotBlank()) out.putIfAbsent(simple, text)
                    }
                }
            }
        }
        walk("", root, 0)
        return out
    }

    private fun pick(flat: Map<String, String>, keys: List<String>): String? {
        keys.forEach { key ->
            flat[key]?.let { value -> if (value.isNotBlank()) return value }
        }
        return null
    }

    private fun claim(claims: JsonObject, keys: List<String>): String? {
        claims.forEach { (key, value) ->
            if (key.lowercase() in keys) {
                value.jsonPrimitive.contentOrNull?.let { if (it.isNotBlank()) return it }
            }
        }
        return null
    }

    @SuppressLint("NewApi")
    private fun claimsOf(token: String): JsonObject? {
        val parts = token.split('.')
        if (parts.size < 2) return null
        return runCatching {
            val padded = parts[1].replace('-', '+').replace('_', '/')
            val bytes = Base64.decode(padded, Base64.DEFAULT)
            json.parseToJsonElement(String(bytes)).jsonObject
        }.getOrNull()
    }
}
