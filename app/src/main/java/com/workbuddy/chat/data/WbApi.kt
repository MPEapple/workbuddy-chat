package com.workbuddy.chat.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * WorkBuddy2API（OpenAI 兼容网关）的最小客户端。
 *
 * 只用到两个接口：
 *  - GET  {base}/v1/models          → 可用模型
 *  - POST {base}/v1/chat/completions → 流式对话
 *
 * base 传 `http://host:8787` 或 `http://host:8787/v1` 都可以，内部会自动补 `/v1`。
 */
class WbApi {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        // 流式响应可能长时间没有新分片，读超时设为 0（不限）
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private fun endpoint(baseUrl: String): String {
        val base = baseUrl.trim().trimEnd('/')
        return if (base.endsWith("/v1")) base else "$base/v1"
    }

    /** 拉取模型列表 */
    suspend fun listModels(baseUrl: String, apiKey: String): List<String> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("${endpoint(baseUrl)}/models")
            .header("Authorization", "Bearer $apiKey")
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code}：${text.take(300)}")
            }
            json.decodeFromString(ModelListResponse.serializer(), text)
                .data
                .map { it.id }
                .sorted()
        }
    }

    /** 流式对话：逐段吐出 content / reasoning_content */
    fun chatStream(
        baseUrl: String,
        apiKey: String,
        model: String,
        messages: List<ChatMessage>,
        temperature: Double?,
        systemPrompt: String,
    ): Flow<StreamEvent> = flow {
        val payload = buildJsonObject {
            put("model", model)
            put("stream", true)
            temperature?.let { put("temperature", it) }
            putJsonArray("messages") {
                if (systemPrompt.isNotBlank()) {
                    add(
                        buildJsonObject {
                            put("role", "system")
                            put("content", systemPrompt)
                        }
                    )
                }
                messages.forEach { message ->
                    add(
                        buildJsonObject {
                            put("role", message.role)
                            put("content", message.content)
                        }
                    )
                }
            }
        }

        val request = Request.Builder()
            .url("${endpoint(baseUrl)}/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "text/event-stream")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val err = response.body?.string().orEmpty()
                throw IOException("HTTP ${response.code}：${err.take(300)}")
            }
            val source = response.body?.source() ?: throw IOException("响应为空")

            while (true) {
                val line = source.readUtf8Line() ?: break
                if (line.isEmpty() || !line.startsWith("data:")) continue

                val data = line.removePrefix("data:").trim()
                if (data.isEmpty()) continue
                if (data == "[DONE]") break

                val chunk = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue
                val choices = runCatching { chunk["choices"]?.jsonArray }.getOrNull() ?: continue
                val delta = runCatching {
                    choices.firstOrNull()?.jsonObject?.get("delta")?.jsonObject
                }.getOrNull() ?: continue

                delta["reasoning_content"]?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { emit(StreamEvent(StreamKind.THINKING, it)) }

                delta["content"]?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { emit(StreamEvent(StreamKind.CONTENT, it)) }
            }
        }
    }.flowOn(Dispatchers.IO)

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
