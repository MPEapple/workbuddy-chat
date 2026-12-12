package com.workbuddy.gateway.net

import com.workbuddy.gateway.data.Account
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * TRAE 国内版的对话通道。
 *
 * 路径 /api/ide/v1/chat_completion，鉴权和签到同源：
 * Authorization: Cloud-IDE-JWT <token>，且必须带 x-device-id（缺了上游回 9004）。
 * 请求体就是 OpenAI 那一套字段，模型名走 "<前缀>/<TRAE 模型名>"，发出去时去掉前缀。
 */
object TraeChat {

    private const val HOST = "https://api.trae.cn"

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    fun chat(account: Account, bodyText: String, onChunk: (String) -> Unit) {
        val device = account.deviceId
        if (device.isNullOrBlank()) {
            throw UpstreamException(400, "TRAE 需要设备号：账号里填 x-device-id（IDE 登录时生成的那个）")
        }
        val obj = runCatching { Json.parseToJsonElement(bodyText) as JsonObject }.getOrNull()
            ?: throw UpstreamException(400, "请求体不是 JSON")
        val model = (obj["model"] as? JsonPrimitive)?.content.orEmpty().substringAfter("/", "")
        val body = JsonObject(obj.toMutableMap().apply {
            if (model.isNotEmpty()) put("model", JsonPrimitive(model))
            put("stream", JsonPrimitive(true))
        }).toString()
        val request = Request.Builder()
            .url(HOST + "/api/ide/v1/chat_completion")
            .post(body.toRequestBody("application/json".toMediaType()))
            .header("Accept", "text/event-stream")
            .header("Content-Type", "application/json")
            .header("Authorization", "Cloud-IDE-JWT " + account.accessToken)
            .header("x-device-id", device)
        client.newCall(request.build()).execute().use { res ->
            if (!res.isSuccessful) {
                val text = res.body?.string().orEmpty().take(400)
                throw UpstreamException(res.code, "TRAE 上游 " + res.code + "：" + text, res.code == 401 || res.code == 403)
            }
            val source = res.body?.source() ?: throw UpstreamException(502, "TRAE 没有回包")
            while (true) {
                val line = source.readUtf8LineStrict() ?: break
                if (!line.startsWith("data:")) continue
                val payload = line.substring(5).trim()
                if (payload.isEmpty()) continue
                if (payload == "[DONE]") {
                    onChunk("[DONE]")
                    break
                }
                // 有的分块外面还裹一层 {"data": {...}}，拆掉再交出去
                val inner = runCatching {
                    val env = Json.parseToJsonElement(payload) as JsonObject
                    val data = env["data"]
                    if (data is JsonObject && data["choices"] != null) data.toString() else payload
                }.getOrDefault(payload)
                onChunk(inner)
            }
        }
    }
}
