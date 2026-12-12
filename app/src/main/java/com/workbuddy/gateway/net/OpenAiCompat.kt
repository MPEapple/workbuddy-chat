package com.workbuddy.gateway.net

import com.workbuddy.gateway.data.Account
import com.workbuddy.gateway.data.Platform
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * 除 WorkBuddy、Qoder 之外那些平台的对话通道。
 *
 * 这些家的接口形状沿用 OpenAI 的 chat.completions（火山方舟、智谱、Kimi、
 * MiniMax、阶跃、百炼、混元都是这一套），差别只在域名、鉴权头和模型名。
 * 所以这里只做一件事：把请求原样送到对应平台的域名，把 SSE 原样回吐，
 * 别的什么都不改——图片、文件块因此天然透传。
 */
object OpenAiCompat {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    /** 各家的对话路径，缺省是 /v1/chat/completions。 */
    private fun pathOf(platform: Platform): String = when (platform) {
        Platform.ARK -> "/api/v3/chat/completions"
        Platform.BAILIAN -> "/compatible-mode/v1/chat/completions"
        Platform.HUNYUAN -> "/v1/chat/completions"
        else -> "/v1/chat/completions"
    }

    /** 鉴权头：绝大多数是 Bearer，混元新版也是 Bearer。 */
    private fun authOf(account: Account): Pair<String, String> =
        "Authorization" to "Bearer " + account.accessToken

    fun chat(account: Account, bodyText: String, onChunk: (String) -> Unit) {
        val platform = account.plat
        val url = platform.api + pathOf(platform)
        val (hk, hv) = authOf(account)
        val request = Request.Builder()
            .url(url)
            .post(bodyText.toRequestBody("application/json".toMediaType()))
            .header("Accept", "text/event-stream")
            .header("Content-Type", "application/json")
            .header(hk, hv)
        client.newCall(request.build()).execute().use { res ->
            if (!res.isSuccessful) {
                val text = res.body?.string().orEmpty().take(400)
                throw UpstreamException(res.code, platform.label + " 上游 " + res.code + "：" + text, res.code == 401 || res.code == 403)
            }
            val source = res.body?.source() ?: throw UpstreamException(502, platform.label + " 没有回包")
            while (true) {
                val line = source.readUtf8LineStrict() ?: break
                if (!line.startsWith("data:")) continue
                val payload = line.substring(5).trim()
                if (payload.isEmpty()) continue
                if (payload == "[DONE]") {
                    onChunk("[DONE]")
                    break
                }
                onChunk(payload)
            }
        }
    }
}
