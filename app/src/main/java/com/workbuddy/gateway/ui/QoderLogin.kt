package com.workbuddy.gateway.ui

import android.util.Base64
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.workbuddy.gateway.data.Platform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Qoder 设备码登录。
 *
 * 与 Qoder 桌面端/CLI 同一套流程：本地生成 PKCE，浏览器打开 /device/selectAccounts，
 * 用户确认后轮询 /api/v1/deviceToken/poll 拿设备令牌，直接进账号池。
 */
private object Qoder {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    data class Site(val plat: Platform, val web: String, val openapi: String, val clientId: String)

    fun site(intl: Boolean): Site = if (intl) {
        Site(Platform.QODER_INTL, "https://qoder.com", "https://openapi.qoder.sh", "732aef47-9cf2-46a2-95fe-4cebb5d0d1fa")
    } else {
        Site(Platform.QODER_CN, "https://qoder.cn", "https://openapi.qoder.com.cn", "e883ade2-e6e3-4d6d-adf7-f92ceff5fdcb")
    }

    data class Pkce(val verifier: String, val challenge: String, val nonce: String, val machineId: String)

    fun pkce(): Pkce {
        val raw = ByteArray(64).also { SecureRandom().nextBytes(it) }
        val verifier = b64(raw)
        val challenge = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        return Pkce(verifier, challenge, UUID.randomUUID().toString(), UUID.randomUUID().toString())
    }

    fun authUrl(site: Site, p: Pkce): String =
        site.web + "/device/selectAccounts?challenge=" + p.challenge +
            "&challenge_method=S256&nonce=" + p.nonce +
            "&machine_id=" + p.machineId + "&client_id=" + site.clientId

    fun poll(site: Site, p: Pkce): String? {
        val url = site.openapi + "/api/v1/deviceToken/poll?nonce=" + p.nonce +
            "&verifier=" + p.verifier + "&challenge_method=S256"
        val request = Request.Builder().url(url).get().build()
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
            return root["token"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        }
    }

    fun userInfo(site: Site, token: String): Pair<String, String> {
        val request = Request.Builder()
            .url(site.openapi + "/api/v1/userinfo")
            .header("Authorization", "Bearer " + token)
            .header("Cosy-ClientType", "10")
            .get()
            .build()
        return runCatching {
            client.newCall(request).execute().use { response ->
                val root = json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject
                val data = (root["data"] as? kotlinx.serialization.json.JsonObject) ?: root
                val uid = data["userId"]?.jsonPrimitive?.contentOrNull
                    ?: data["id"]?.jsonPrimitive?.contentOrNull
                    ?: data["uid"]?.jsonPrimitive?.contentOrNull ?: ""
                val name = data["name"]?.jsonPrimitive?.contentOrNull
                    ?: data["nickname"]?.jsonPrimitive?.contentOrNull ?: ""
                uid to name
            }
        }.getOrDefault("" to "")
    }

    private fun b64(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
}

@Composable
fun QoderLoginDialog(onDismiss: () -> Unit, onAdd: (Account) -> Unit) {
    var intl by remember { mutableStateOf(false) }
    var tip by remember { mutableStateOf("在下方页面登录并确认授权") }
    val site = remember(intl) { Qoder.site(intl) }
    val pkce = remember(site) { Qoder.pkce() }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(pkce) {
        repeat(90) {
            if (busy) return@LaunchedEffect
            val token = withContext(Dispatchers.IO) { runCatching { Qoder.poll(site, pkce) }.getOrNull() }
            if (token != null) {
                busy = true
                val (uid, name) = withContext(Dispatchers.IO) { Qoder.userInfo(site, token) }
                onAdd(
                    Account(
                        uid = uid.ifBlank { "qoder-" + System.currentTimeMillis() },
                        name = name.ifBlank { site.plat.label },
                        accessToken = token,
                        domain = site.web.removePrefix("https://"),
                        platform = site.plat.key,
                        deviceId = pkce.machineId,
                        status = "unknown",
                    )
                )
                return@LaunchedEffect
            }
            delay(2000)
        }
        tip = "等待超时，请重新发起"
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Qoder 登录", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
                Text(
                    text = tip,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(selected = !intl, onClick = { intl = false }, label = { Text("国内") })
                    FilterChip(selected = intl, onClick = { intl = true }, label = { Text("国际") })
                }
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { context ->
                        WebView(context).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            CookieManager.getInstance().setAcceptCookie(true)
                            settings.userAgentString = "Qoder"
                            webViewClient = WebViewClient()
                            loadUrl(Qoder.authUrl(site, pkce))
                        }
                    },
                    update = { view ->
                        val target = Qoder.authUrl(site, pkce)
                        if (view.url.orEmpty() != target) view.loadUrl(target)
                    },
                )
            }
        }
    }
}
