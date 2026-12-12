
package com.workbuddy.gateway.server

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.workbuddy.gateway.Gw
import com.workbuddy.gateway.data.Account
import com.workbuddy.gateway.data.LogStore
import com.workbuddy.gateway.data.ModelCatalog
import com.workbuddy.gateway.data.RateState
import com.workbuddy.gateway.data.SnapshotStore
import com.workbuddy.gateway.data.StatsStore
import com.workbuddy.gateway.data.Platform
import com.workbuddy.gateway.net.OpenAiCompat
import com.workbuddy.gateway.net.QoderChat
import com.workbuddy.gateway.net.TraeChat
import com.workbuddy.gateway.net.Upstream
import com.workbuddy.gateway.net.UpstreamException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * 三条对话协议：OpenAI Chat / Anthropic Messages / OpenAI Responses。
 * 请求侧按 workbuddy2api 的 anthropic_compat / responses_compat 口径翻译成 chat/completions，
 * 响应侧再把上游流式增量翻译回各自协议的事件序列。
 */
object ChatRoute {

    enum class Protocol { OPENAI, ANTHROPIC, RESPONSES }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 对齐 workbuddy2api 的 PASSTHROUGH_BODY_KEYS（22 个） */
    private val PASSTHROUGH = setOf(
        "model", "messages", "tools", "tool_choice", "temperature",
        "max_tokens", "top_p", "stream", "stream_options", "stop",
        "presence_penalty", "frequency_penalty", "n", "response_format",
        "seed", "user", "reasoning_effort", "verbosity", "reasoning_summary",
        "chat_template_kwargs", "service_tier", "thinking",
    )

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024

    // ---------------- OpenAI Chat ----------------

    fun completions(request: HttpRequest): GwResponse {
        val raw = request.bodyText()
        val payload = parse(raw) ?: return bad("bad json")
        if (payload["messages"] !is JsonArray) return bad("messages is required")
        SnapshotStore.add("/v1/chat/completions", raw)

        val limit = resolveOutputLimit(payload)
        if (limit.invalid) return limitError()
        val stream = payload.bool("stream")
        return execute(chatBody(payload, limit.value), stream, Protocol.OPENAI, request)
    }

    // ---------------- Anthropic Messages ----------------

    fun messages(request: HttpRequest): GwResponse {
        val raw = request.bodyText()
        val payload = parse(raw) ?: return anthropicError(400, "invalid_request_error", "bad json")
        SnapshotStore.add("/v1/messages", raw)
        val built = anthropicBody(payload) ?: return anthropicError(
            400, "invalid_request_error", "messages: field required and must be a non-empty list",
        )
        return execute(built.first, payload.bool("stream"), Protocol.ANTHROPIC, request)
    }

    // ---------------- OpenAI Responses ----------------

    fun responses(request: HttpRequest): GwResponse {
        val raw = request.bodyText()
        val payload = parse(raw) ?: return bad("bad json")
        SnapshotStore.add("/v1/responses", raw)
        return execute(responsesBody(payload), payload.bool("stream"), Protocol.RESPONSES, request)
    }

    // ---------------- 请求侧：OpenAI Chat ----------------

    private fun chatBody(payload: JsonObject, limit: Int?): JsonObject {
        val builder = mutableMapOf<String, JsonElement>()
        PASSTHROUGH.forEach { key -> payload[key]?.let { builder[key] = it } }

        var model = ModelCatalog.normalize(payload.str("model"))
        val tier = payload.str("service_tier")
        val fast = (tier == "priority" || tier == "fast") ||
            payload.str("speed") == "fast" ||
            (payload["fast_mode"] as? JsonPrimitive)?.booleanOrNull == true
        if (fast && model in listOf("auto", "default", "default-model")) model = "fast-model"

        builder["model"] = JsonPrimitive(model)
        if (limit != null) builder["max_tokens"] = JsonPrimitive(limit)
        builder["messages"] = inlineImages(builder["messages"] as? JsonArray ?: JsonArray(emptyList()))
        builder["stream"] = JsonPrimitive(true)
        if (builder["stream_options"] == null) {
            builder["stream_options"] = buildJsonObject { put("include_usage", true) }
        }
        return JsonObject(builder)
    }

    // ---------------- 请求侧：Anthropic → Chat ----------------

    private fun anthropicBody(payload: JsonObject): Pair<JsonObject, String>? {
        val rawMessages = payload["messages"] as? JsonArray ?: return null
        if (rawMessages.isEmpty()) return null

        val messages = mutableListOf<JsonElement>()

        systemText(payload["system"])?.let { text ->
            messages.add(buildJsonObject { put("role", "system"); put("content", text) })
        }

        rawMessages.forEach { item ->
            val msg = item as? JsonObject ?: return@forEach
            val role = msg.str("role") ?: "user"
            when (role) {
                "assistant" -> messages.addAll(anthropicAssistant(msg["content"]))
                "user" -> messages.addAll(anthropicUser(msg["content"]))
                "system" -> systemText(msg["content"])?.let {
                    messages.add(buildJsonObject { put("role", "system"); put("content", it) })
                }
            }
        }

        // 客户端末尾是 user，翻译后若以 assistant 收尾，补一条占位 user，避免被当成 prefill
        val lastUser = (rawMessages.lastOrNull() as? JsonObject)?.str("role") == "user"
        if (lastUser) {
            val tailRole = (messages.lastOrNull() as? JsonObject)?.str("role")
            if (tailRole != "user" && tailRole != "tool") {
                messages.add(buildJsonObject { put("role", "user"); put("content", "(no content)") })
            }
        }

        val model = ModelCatalog.normalize(payload.str("model"))
        val limit = (payload["max_tokens"] as? JsonPrimitive)?.intOrNull
            ?: (payload["max_output_tokens"] as? JsonPrimitive)?.intOrNull

        val body = buildJsonObject {
            put("model", model)
            put("messages", inlineImages(JsonArray(messages)))
            put("stream", true)
            putJsonObject("stream_options") { put("include_usage", true) }
            if (limit != null) put("max_tokens", limit)
            payload.num("temperature")?.let { put("temperature", it) }
            payload.num("top_p")?.let { put("top_p", it) }
            (payload["stop_sequences"] as? JsonArray)?.takeIf { it.isNotEmpty() }?.let { put("stop", it) }
            anthropicTools(payload["tools"])?.let { put("tools", it) }
            anthropicToolChoice(payload["tool_choice"])?.let { put("tool_choice", it) }
            anthropicThinking(payload).forEach { (k, v) -> put(k, v) }
            payload.responseFormatFromOutput()?.let { put("response_format", it) }
            payload.str("service_tier")?.let { put("service_tier", it) }
        }
        return body to model
    }

    private fun anthropicAssistant(content: JsonElement?): List<JsonElement> {
        if (content is JsonPrimitive) {
            val text = content.contentOrNull ?: ""
            return listOf(buildJsonObject { put("role", "assistant"); put("content", text) })
        }
        val blocks = content as? JsonArray ?: return emptyList()

        val textParts = mutableListOf<String>()
        val thinkingParts = mutableListOf<String>()
        val toolCalls = mutableListOf<JsonElement>()

        for (element in blocks) {
            val block = element as? JsonObject ?: continue
            when (block.str("type")) {
                "text" -> block.str("text")?.takeIf { it.isNotEmpty() }?.let { textParts.add(it) }
                "thinking" -> block.str("thinking")?.takeIf { it.isNotEmpty() }?.let { thinkingParts.add(it) }
                "redacted_thinking" -> {
                    val data = block.str("data") ?: ""
                    thinkingParts.add(if (data.isNotEmpty()) "[redacted_thinking: ${data.take(16)}...]" else "[redacted_thinking]")
                }
                "tool_use" -> {
                    val id = block.str("id") ?: continue
                    toolCalls.add(
                        buildJsonObject {
                            put("id", id)
                            put("type", "function")
                            putJsonObject("function") {
                                put("name", block.str("name") ?: "")
                                put("arguments", compact(block["input"] ?: buildJsonObject { }))
                            }
                        }
                    )
                }
            }
        }

        val message = buildJsonObject {
            put("role", "assistant")
            put(
                "content",
                when {
                    textParts.isNotEmpty() -> JsonPrimitive(textParts.joinToString("\n"))
                    toolCalls.isNotEmpty() -> JsonNull
                    else -> JsonPrimitive("")
                },
            )
            if (toolCalls.isNotEmpty()) put("tool_calls", JsonArray(toolCalls))
            if (thinkingParts.isNotEmpty()) put("reasoning_content", thinkingParts.joinToString("\n"))
        }
        return listOf(message)
    }

    private fun anthropicUser(content: JsonElement?): List<JsonElement> {
        if (content is JsonPrimitive) {
            return listOf(buildJsonObject { put("role", "user"); put("content", content.contentOrNull ?: "") })
        }
        val blocks = content as? JsonArray ?: return emptyList()

        val out = mutableListOf<JsonElement>()
        val toolResults = blocks.filter { it is JsonObject && it.str("type") == "tool_result" }
        val others = blocks.filter { !(it is JsonObject && it.str("type") == "tool_result") }

        toolResults.forEach { element ->
            val block = element.jsonObject
            out.add(
                buildJsonObject {
                    put("role", "tool")
                    put("tool_call_id", block.str("tool_use_id") ?: block.str("id") ?: "")
                    put("content", toolResultText(block["content"]))
                }
            )
        }

        if (others.isNotEmpty()) {
            val hasImage = others.any { it is JsonObject && it.str("type") in listOf("image", "document") }
            if (!hasImage) {
                val text = others.mapNotNull { element ->
                    val block = element as? JsonObject ?: return@mapNotNull null
                    when (block.str("type")) {
                        "text" -> block.str("text")
                        else -> block.str("text")
                    }
                }.filter { it.isNotBlank() }.joinToString("\n")
                if (text.isNotBlank()) {
                    out.add(buildJsonObject { put("role", "user"); put("content", text) })
                }
            } else {
                out.add(
                    buildJsonObject {
                        put("role", "user")
                        put("content", JsonArray(others.mapNotNull { anthropicPart(it) }))
                    }
                )
            }
        }
        return out
    }

    private fun anthropicPart(element: JsonElement): JsonElement? {
        val block = element as? JsonObject ?: return null
        return when (block.str("type")) {
            "text" -> buildJsonObject {
                put("type", "text")
                put("text", block.str("text") ?: "")
            }
            "image" -> {
                val source = block["source"] as? JsonObject
                val url = when (source?.str("type")) {
                    "base64" -> "data:${source.str("media_type") ?: "image/png"};base64,${source.str("data") ?: ""}"
                    "url" -> source.str("url") ?: ""
                    else -> source?.str("data") ?: ""
                }
                if (url.isEmpty()) null else buildJsonObject {
                    put("type", "image_url")
                    putJsonObject("image_url") { put("url", url) }
                }
            }
            "tool_result" -> buildJsonObject {
                put("type", "text")
                put("text", toolResultText(block["content"]))
            }
            else -> block.str("text")?.let {
                buildJsonObject { put("type", "text"); put("text", it) }
            }
        }
    }

    private fun toolResultText(content: JsonElement?): String = when (content) {
        null -> ""
        is JsonPrimitive -> content.contentOrNull ?: ""
        is JsonArray -> content.joinToString("\n") { element ->
            val block = element as? JsonObject
            when (block?.str("type")) {
                "text" -> block.str("text") ?: ""
                "image" -> "[image]"
                else -> if (block != null) block.str("text") ?: "" else (element as? JsonPrimitive)?.contentOrNull ?: ""
            }
        }
        is JsonObject -> content.str("text") ?: ""
        else -> ""
    }

    private fun systemText(element: JsonElement?): String? = when (element) {
        null -> null
        is JsonPrimitive -> element.contentOrNull?.takeIf { it.isNotBlank() }
        is JsonArray -> element.mapNotNull { item ->
            val block = item as? JsonObject
            block?.str("text") ?: (item as? JsonPrimitive)?.contentOrNull
        }.filter { it.isNotBlank() }.joinToString("\n\n").takeIf { it.isNotBlank() }
        is JsonObject -> element.str("text")
        else -> null
    }

    private fun anthropicTools(tools: JsonElement?): JsonArray? {
        val array = tools as? JsonArray ?: return null
        val converted = array.mapNotNull { item ->
            val tool = item as? JsonObject ?: return@mapNotNull null
            if (tool.str("type") == "function" && tool["function"] is JsonObject) return@mapNotNull tool
            val name = tool.str("name") ?: return@mapNotNull null
            buildJsonObject {
                put("type", "function")
                putJsonObject("function") {
                    put("name", name)
                    tool.str("description")?.let { put("description", it) }
                    put("parameters", tool["input_schema"] ?: buildJsonObject { put("type", "object") })
                }
            }
        }
        return if (converted.isEmpty()) null else JsonArray(converted)
    }

    private fun anthropicToolChoice(choice: JsonElement?): JsonElement? {
        return when (choice) {
            null -> null
            is JsonPrimitive -> when (choice.contentOrNull) {
                "auto" -> JsonPrimitive("auto")
                "any" -> JsonPrimitive("required")
                "none" -> JsonPrimitive("none")
                else -> choice
            }
            is JsonObject -> when (choice.str("type")) {
                "auto" -> JsonPrimitive("auto")
                "any" -> JsonPrimitive("required")
                "none" -> JsonPrimitive("none")
                "tool" -> buildJsonObject {
                    put("type", "function")
                    putJsonObject("function") { put("name", choice.str("name") ?: "") }
                }
                else -> choice
            }
            else -> null
        }
    }

    /** Anthropic thinking / reasoning_effort 透传 */
    private fun anthropicThinking(payload: JsonObject): Map<String, JsonElement> {
        val out = mutableMapOf<String, JsonElement>()
        val thinking = payload["thinking"] as? JsonObject
        if (thinking != null) {
            when (thinking.str("type")) {
                "disabled" -> {
                    out["reasoning_effort"] = JsonPrimitive("disable")
                    out["chat_template_kwargs"] = buildJsonObject { put("enable_thinking", false) }
                    out["thinking"] = thinking
                }
                "enabled" -> {
                    out["chat_template_kwargs"] = buildJsonObject { put("enable_thinking", true) }
                    val budget = (thinking["budget_tokens"] as? JsonPrimitive)?.intOrNull
                    if (budget != null) {
                        out["thinking_budget"] = JsonPrimitive(budget)
                        out["reasoning_effort"] = JsonPrimitive(
                            when {
                                budget <= 1024 -> "low"
                                budget <= 4096 -> "medium"
                                else -> "high"
                            }
                        )
                    } else {
                        out["reasoning_effort"] = JsonPrimitive("high")
                    }
                }
            }
        }
        payload.str("reasoning_effort")?.let { out["reasoning_effort"] = JsonPrimitive(it) }
        return out
    }

    /** Anthropic output_config.format(json_schema) → OpenAI response_format */
    private fun JsonObject.responseFormatFromOutput(): JsonElement? {
        val fmt = (this["output_config"] as? JsonObject)?.get("format") as? JsonObject ?: return null
        if (fmt.str("type") != "json_schema") return null
        val schema = fmt["schema"] as? JsonObject ?: return null
        if (schema.isEmpty()) return null
        return buildJsonObject {
            put("type", "json_schema")
            putJsonObject("json_schema") {
                put("name", "response")
                put("strict", true)
                put("schema", schema)
            }
        }
    }

    // ---------------- 请求侧：Responses → Chat ----------------

    private fun responsesBody(payload: JsonObject): JsonObject {
        val messages = mutableListOf<JsonElement>()

        payload.str("instructions")?.takeIf { it.isNotBlank() }?.let {
            messages.add(buildJsonObject { put("role", "system"); put("content", it) })
        }

        when (val input = payload["input"]) {
            is JsonPrimitive -> messages.add(
                buildJsonObject { put("role", "user"); put("content", input.contentOrNull ?: "") }
            )
            is JsonArray -> input.forEach { item -> responsesItem(item, messages) }
            else -> Unit
        }

        if (messages.isEmpty()) {
            messages.add(buildJsonObject { put("role", "user"); put("content", "") })
        }

        val model = ModelCatalog.normalize(payload.str("model"))
        val limit = (payload["max_output_tokens"] as? JsonPrimitive)?.intOrNull
            ?: (payload["max_tokens"] as? JsonPrimitive)?.intOrNull

        return buildJsonObject {
            put("model", model)
            put("messages", inlineImages(JsonArray(messages)))
            put("stream", true)
            putJsonObject("stream_options") { put("include_usage", true) }
            if (limit != null) put("max_tokens", limit)
            payload.num("temperature")?.let { put("temperature", it) }
            payload.num("top_p")?.let { put("top_p", it) }
            responsesTools(payload["tools"])?.let { put("tools", it) }
            responsesToolChoice(payload["tool_choice"])?.let { put("tool_choice", it) }
            (payload["reasoning"] as? JsonObject)?.str("effort")?.let { put("reasoning_effort", it) }
            payload.str("service_tier")?.let { put("service_tier", it) }
            (payload["text"] as? JsonObject)?.let { text ->
                val fmt = text["format"] as? JsonObject
                if (fmt?.str("type") == "json_schema") {
                    putJsonObject("response_format") {
                        put("type", "json_schema")
                        putJsonObject("json_schema") {
                            put("name", fmt.str("name") ?: "response")
                            put("strict", true)
                            put("schema", fmt["schema"] ?: buildJsonObject { put("type", "object") })
                        }
                    }
                }
            }
        }
    }

    private fun responsesItem(item: JsonElement, messages: MutableList<JsonElement>) {
        when (item) {
            is JsonPrimitive -> messages.add(
                buildJsonObject { put("role", "user"); put("content", item.contentOrNull ?: "") }
            )
            is JsonObject -> when (item.str("type")) {
                "message", null -> {
                    val role = item.str("role") ?: "user"
                    val parts = item["content"]
                    if (parts is JsonArray) {
                        val hasImage = parts.any { part ->
                            val p = part as? JsonObject
                            p?.str("type") in listOf("input_image", "image_url")
                        }
                        if (hasImage) {
                            messages.add(
                                buildJsonObject {
                                    put("role", role)
                                    put("content", JsonArray(parts.mapNotNull { responsesPart(it) }))
                                }
                            )
                        } else {
                            val text = parts.mapNotNull { part ->
                                val p = part as? JsonObject ?: return@mapNotNull null
                                if (p.str("type") in listOf("input_text", "output_text", "text")) p.str("text") else null
                            }.filter { it.isNotBlank() }.joinToString("\n")
                            messages.add(buildJsonObject { put("role", role); put("content", text) })
                        }
                    } else {
                        messages.add(
                            buildJsonObject { put("role", role); put("content", (parts as? JsonPrimitive)?.contentOrNull ?: "") }
                        )
                    }
                }
                "input_text" -> messages.add(
                    buildJsonObject { put("role", "user"); put("content", item.str("text") ?: "") }
                )
                "input_image" -> {
                    val url = item.str("image_url") ?: ""
                    messages.add(
                        buildJsonObject {
                            put("role", "user")
                            put("content", buildJsonArray {
                                add(buildJsonObject {
                                    put("type", "image_url")
                                    putJsonObject("image_url") { put("url", url) }
                                })
                            })
                        }
                    )
                }
                "function_call" -> {
                    val callId = item.str("call_id") ?: item.str("id") ?: ""
                    val call = buildJsonObject {
                        put("id", callId)
                        put("type", "function")
                        putJsonObject("function") {
                            put("name", item.str("name") ?: "")
                            put("arguments", item.str("arguments") ?: "{}")
                        }
                    }
                    val last = messages.lastOrNull() as? JsonObject
                    if (last != null && last.str("role") == "assistant") {
                        messages[messages.lastIndex] = buildJsonObject {
                            last.forEach { (k, v) -> put(k, v) }
                            put("tool_calls", JsonArray((last["tool_calls"] as? JsonArray ?: JsonArray(emptyList())) + call))
                            if (last["content"] == null || last["content"] is JsonNull) put("content", JsonNull)
                        }
                    } else {
                        messages.add(
                            buildJsonObject {
                                put("role", "assistant")
                                put("content", JsonNull)
                                put("tool_calls", JsonArray(listOf(call)))
                            }
                        )
                    }
                }
                "function_call_output" -> {
                    val output = item["output"]
                    val text = when (output) {
                        is JsonPrimitive -> output.contentOrNull ?: ""
                        is JsonArray -> output.joinToString("\n") { element ->
                            val p = element as? JsonObject
                            if (p?.str("type") == "input_image") "[image]" else p?.str("text") ?: ""
                        }
                        else -> ""
                    }
                    messages.add(
                        buildJsonObject {
                            put("role", "tool")
                            put("tool_call_id", item.str("call_id") ?: "")
                            put("content", text)
                        }
                    )
                }
                "reasoning" -> Unit
                else -> {
                    item.str("text")?.let {
                        messages.add(buildJsonObject { put("role", "user"); put("content", it) })
                    }
                }
            }
            else -> Unit
        }
    }

    private fun responsesPart(element: JsonElement): JsonElement? {
        val part = element as? JsonObject ?: return null
        return when (part.str("type")) {
            "input_text", "output_text", "text" -> buildJsonObject {
                put("type", "text")
                put("text", part.str("text") ?: "")
            }
            "input_image", "image_url" -> {
                val url = part.str("image_url")
                    ?: (part["image_url"] as? JsonObject)?.str("url")
                    ?: part.str("url")
                    ?: ""
                if (url.isEmpty()) null else buildJsonObject {
                    put("type", "image_url")
                    putJsonObject("image_url") { put("url", url) }
                }
            }
            else -> part.str("text")?.let {
                buildJsonObject { put("type", "text"); put("text", it) }
            }
        }
    }

    private fun responsesTools(tools: JsonElement?): JsonArray? {
        val array = tools as? JsonArray ?: return null
        val converted = array.mapNotNull { item ->
            val tool = item as? JsonObject ?: return@mapNotNull null
            if (tool.str("type") == "function" && tool["function"] is JsonObject) return@mapNotNull tool
            if (tool.str("type") != null && tool.str("type") != "function") return@mapNotNull null
            val name = tool.str("name") ?: return@mapNotNull null
            buildJsonObject {
                put("type", "function")
                putJsonObject("function") {
                    put("name", name)
                    tool.str("description")?.let { put("description", it) }
                    put("parameters", tool["parameters"] ?: buildJsonObject { put("type", "object") })
                }
            }
        }
        return if (converted.isEmpty()) null else JsonArray(converted)
    }

    private fun responsesToolChoice(choice: JsonElement?): JsonElement? = when (choice) {
        null -> null
        is JsonPrimitive -> choice
        is JsonObject -> when (choice.str("type")) {
            "function" -> buildJsonObject {
                put("type", "function")
                putJsonObject("function") { put("name", choice.str("name") ?: "") }
            }
            else -> JsonPrimitive(choice.str("type") ?: "auto")
        }
        else -> null
    }

    // ---------------- 图片内联 ----------------

    /** 远程 http(s) 图片下载成 data URI；BMP 统一转 PNG，避免上游拒收。 */
    private fun inlineImages(messages: JsonArray): JsonArray = JsonArray(
        messages.map { message ->
            val msg = message as? JsonObject ?: return@map message
            val content = msg["content"] as? JsonArray ?: return@map message
            var changed = false
            val parts = content.map { element ->
                val part = element as? JsonObject ?: return@map element
                val type = part.str("type")
                if (type != "image_url" && type != "input_image") return@map element
                val holder = part["image_url"] as? JsonObject
                val current = part.str("image_url") ?: holder?.str("url") ?: part.str("url") ?: return@map element
                val normalized = normalizeImageUri(current)
                if (normalized == current) return@map element
                changed = true
                buildJsonObject {
                    put("type", "image_url")
                    putJsonObject("image_url") { put("url", normalized) }
                }
            }
            if (!changed) message else buildJsonObject {
                msg.forEach { (k, v) -> put(k, v) }
                put("content", JsonArray(parts))
            }
        }
    )

    private fun normalizeImageUri(uri: String): String {
        val resolved = if (uri.startsWith("http://") || uri.startsWith("https://")) downloadAsDataUri(uri) else uri
        return bmpToPng(resolved)
    }

    private fun downloadAsDataUri(url: String): String {
        return try {
            val request = Request.Builder().url(url).header("User-Agent", "W2API/1.0").build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    LogStore.warn("远程图片 HTTP ${response.code}，保留原地址：${url.take(60)}")
                    return url
                }
                val body = response.body ?: return url
                val type = body.contentType()?.toString()?.split(";")?.firstOrNull()?.trim() ?: ""
                if (!type.startsWith("image/")) {
                    LogStore.warn("远程资源不是图片（$type），保留原地址")
                    return url
                }
                if (body.contentLength() > MAX_IMAGE_BYTES) {
                    LogStore.warn("远程图片超过 8MB，保留原地址")
                    return url
                }
                val bytes = body.bytes()
                if (bytes.size > MAX_IMAGE_BYTES) {
                    LogStore.warn("远程图片超过 8MB，保留原地址")
                    return url
                }
                val actual = if (bytes.size > 2 && bytes[0] == 'B'.code.toByte() && bytes[1] == 'M'.code.toByte()) {
                    "image/png"
                } else {
                    type
                }
                val payload = if (actual == "image/png" && type != "image/png") bmpBytesToPng(bytes) ?: bytes else bytes
                "data:$actual;base64," + Base64.encodeToString(payload, Base64.NO_WRAP)
            }
        } catch (e: Exception) {
            LogStore.warn("下载远程图片失败：${e.message}")
            url
        }
    }

    private fun bmpToPng(uri: String): String {
        if (!uri.startsWith("data:")) return uri
        val comma = uri.indexOf(',')
        if (comma <= 0) return uri
        val meta = uri.substring(5, comma)
        if (!meta.contains("base64")) return uri
        val mime = meta.split(";").firstOrNull()?.lowercase() ?: return uri
        val raw = try {
            Base64.decode(uri.substring(comma + 1), Base64.DEFAULT)
        } catch (e: Exception) {
            return uri
        }
        val isBmp = mime in listOf("image/bmp", "image/x-ms-bmp", "image/x-bmp", "application/octet-stream") ||
            (raw.size > 2 && raw[0] == 'B'.code.toByte() && raw[1] == 'M'.code.toByte())
        if (!isBmp) return uri
        val png = bmpBytesToPng(raw) ?: return uri
        return "data:image/png;base64," + Base64.encodeToString(png, Base64.NO_WRAP)
    }

    private fun bmpBytesToPng(raw: ByteArray): ByteArray? = try {
        val bitmap: Bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return null
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        out.toByteArray()
    } catch (e: Exception) {
        null
    }

    // ---------------- 执行 ----------------

    private fun execute(body: JsonObject, stream: Boolean, protocol: Protocol, request: HttpRequest): GwResponse {
        val requested = body.str("model") ?: "free"
        val modelChain = ModelCatalog.chain(requested)
        if (modelChain.isEmpty()) return GwResponse.Json(400, "{\"error\":{\"message\":\"没有可用模型\"}}")
        val primaryModel = modelChain.first()
        val payloads = modelChain.associateWith { m -> withModel(body, m) }
        return executeChain(payloads, modelChain, primaryModel, requested, stream, protocol, request)
    }

    /** 把请求体里的 model 换成实际要发的模型 */
    private fun withModel(body: JsonObject, model: String): String =
        JsonObject(body.toMutableMap().apply { put("model", JsonPrimitive(model)) }).toString()

    private fun executeChain(
        payloads: Map<String, String>,
        modelChain: List<String>,
        primaryModel: String,
        requested: String,
        stream: Boolean,
        protocol: Protocol,
        request: HttpRequest,
    ): GwResponse {
        val firstBatch = Gw.candidates(primaryModel, request.header("x-workbuddy-account"), request.header("x-workbuddy-strategy"))
        if (firstBatch.isEmpty() && modelChain.size == 1) {
            return when (protocol) {
                Protocol.ANTHROPIC -> anthropicError(503, "overloaded_error", "所有账号都在冷却或已停用")
                else -> GwResponse.Json(
                    503,
                    buildJsonObject {
                        putJsonObject("error") {
                            put("message", "所有账号都在冷却或已停用")
                            put("type", "all_cooldown")
                        }
                    }.toString(),
                )
            }
        }
        val extra = mapOf("X-WorkBuddy-Active-Account" to (firstBatch.firstOrNull()?.uid ?: ""))

        if (stream) {
            return GwResponse.Stream(
                producer = { writer ->
                    StatsStore.requestStart()
                    var wrote = false
                    var finished = false
                    var lastError: String? = null
                    var activeModel = primaryModel
                    var sink: Sink? = null

                    outer@ for (model in modelChain) {
                        activeModel = model
                        val current = Sink(writer, protocol, model, bannerFor(requested, model))
                        sink = current
                        val bodyText = payloads[model] ?: return@outer
                        val accounts = Gw.candidates(model, request.header("x-workbuddy-account"), request.header("x-workbuddy-strategy"))
                        for (account in accounts) {
                            try {
                                val ready = Gw.ensureToken(account)
                                sendUpstream(ready, bodyText) { chunk ->
                                    if (chunk == "[DONE]") {
                                        finished = true
                                    } else {
                                        val event = parseChunk(chunk)
                                        if (event.hasPayload) wrote = true
                                        current.chunk(chunk, event)
                                    }
                                }
                                Gw.markUsed(ready, true)
                                LogStore.info(ready.displayName + " → " + model + " 完成")
                                lastError = null
                                if (wrote || finished) break@outer
                            } catch (e: Exception) {
                                val message = e.message ?: "上游异常"
                                Gw.markUsed(account, false, message)
                                onFailure(account, model, message)
                                if (wrote) {
                                    current.error(message)
                                    finished = true
                                    break@outer
                                }
                                lastError = message
                                LogStore.warn(account.displayName + " 失败，换号或换模型：" + message.take(70))
                            }
                        }
                        if (wrote || finished) break@outer
                    }

                    val finalSink = sink
                    if (!wrote) {
                        if (finalSink != null) finalSink.error(lastError ?: "没有可用账号或模型") else writer.write("")
                    }
                    finalSink?.end()
                    StatsStore.requestEnd(wrote)
                    LogStore.info("实际模型：" + activeModel)
                },
                extra = extra,
            )
        }

        StatsStore.requestStart()
        var lastError: String? = null
        for (model in modelChain) {
            val bodyText = payloads[model] ?: continue
            val accounts = Gw.candidates(model, request.header("x-workbuddy-account"), request.header("x-workbuddy-strategy"))
            for (account in accounts) {
                try {
                    val ready = Gw.ensureToken(account)
                    val acc = Accumulator()
                    sendUpstream(ready, bodyText) { chunk ->
                        if (chunk != "[DONE]") acc.feed(parseChunk(chunk))
                    }
                    Gw.markUsed(ready, true)
                    StatsStore.requestEnd(true)
                    acc.text.insert(0, bannerFor(requested, model))
                    val payload = when (protocol) {
                        Protocol.ANTHROPIC -> anthropicMessage(model, acc)
                        Protocol.RESPONSES -> responsesObject(model, acc)
                        Protocol.OPENAI -> openaiCompletion(model, acc)
                    }
                    return GwResponse.Json(200, payload, extra)
                } catch (e: Exception) {
                    val message = e.message ?: "上游异常"
                    Gw.markUsed(account, false, message)
                    onFailure(account, model, message)
                    lastError = message
                }
            }
        }
        StatsStore.requestEnd(false)
        return when (protocol) {
            Protocol.ANTHROPIC -> anthropicError(502, "api_error", lastError ?: "没有可用账号")
            else -> GwResponse.Json(
                502,
                buildJsonObject {
                    putJsonObject("error") {
                        put("message", lastError ?: "没有可用账号")
                        put("type", "upstream_error")
                    }
                }.toString(),
                extra,
            )
        }
    }

    /** 按平台把请求送到对应上游：WorkBuddy 走 Upstream，Qoder 走它自己的 COSY 通道 */
    private fun sendUpstream(account: Account, bodyText: String, onChunk: (String) -> Unit) {
        if (account.plat == Platform.QODER_CN) {
            val obj = runCatching { Json.parseToJsonElement(bodyText) as JsonObject }.getOrNull()
                ?: throw UpstreamException(400, "请求体不是 JSON")
            // 每条消息的 content 原样保留：文本、图片、文件块都不丢
            val msgs = (obj["messages"] as? JsonArray)?.mapNotNull { m ->
                val o = m as? JsonObject ?: return@mapNotNull null
                val role = o.str("role") ?: "user"
                val content = when (val c = o["content"]) {
                    is JsonArray -> c
                    is JsonPrimitive -> buildJsonArray {
                        add(buildJsonObject { put("type", "text"); put("text", c.content) })
                    }
                    else -> JsonArray(emptyList())
                }
                role to content
            } ?: emptyList()
            val (sys, rest) = QoderChat.split(msgs)
            val key = (obj.str("model") ?: "qoder/performance").removePrefix("qoder/")
            val maxTokens = (obj["max_tokens"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 32000
            QoderChat.chat(account, key, sys.ifEmpty { "You are a helpful assistant." }, rest, true, onChunk)
            return
        }
        if (account.plat == Platform.TRAE) {
            TraeChat.chat(account, bodyText, onChunk)
            return
        }
        if (account.plat == Platform.WB_CN || account.plat == Platform.WB_INTL) {
            Upstream.chat(account, bodyText, onChunk)
            return
        }
        // 其余平台：模型名去掉 "<平台key>/" 前缀，请求体原样送过去
        val plain = runCatching {
            val obj = Json.parseToJsonElement(bodyText) as JsonObject
            val model = obj.str("model") ?: ""
            val cut = model.substringAfter("/", model)
            JsonObject(obj.toMutableMap().apply { put("model", JsonPrimitive(cut)) }).toString()
        }.getOrDefault(bodyText)
        OpenAiCompat.chat(account, plain, onChunk)
    }

    /** 首段固定标注模型 */
    private fun bannerFor(requested: String, used: String): String =
        "（模型：" + requested + " → " + used + "）\n\n"

    private fun onFailure(account: Account, model: String, message: String) {
        val code = Upstream.codeOf(message)
        if (code == 6004) {
            RateState.noteRateLimit(model, message, 0L)
            RateState.coolDown(account.uid, model, "6004 限频")
        } else if (code == 11140) {
            RateState.onRestriction(account.uid, RateState.realmOf(account), Gw.accounts.snapshot().size)
            LogStore.warn("命中 11140，账号 ${account.displayName} 进入冷却")
        } else if (code == 11128 || code == 11133 || code == 11129) {
            LogStore.warn("上游 $code：${message.take(60)}")
        }
    }

    // ---------------- 上游增量 ----------------

    private data class ChunkEvent(
        val text: String = "",
        val reasoning: String = "",
        val toolIndex: Int? = null,
        val toolId: String? = null,
        val toolName: String? = null,
        val toolArgs: String = "",
        val finish: String? = null,
        val promptTokens: Int? = null,
        val completionTokens: Int? = null,
    ) {
        val hasPayload: Boolean get() = text.isNotEmpty() || reasoning.isNotEmpty() ||
            toolIndex != null || toolArgs.isNotEmpty() || finish != null
    }

    private fun parseChunk(chunk: String): ChunkEvent {
        val root = runCatching { json.parseToJsonElement(chunk).jsonObject }.getOrNull()
            ?: return ChunkEvent()
        val usage = root["usage"] as? JsonObject
        val prompt = (usage?.get("prompt_tokens") as? JsonPrimitive)?.intOrNull
        val completion = (usage?.get("completion_tokens") as? JsonPrimitive)?.intOrNull

        val choice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
            ?: return ChunkEvent(promptTokens = prompt, completionTokens = completion)

        val delta = choice["delta"] as? JsonObject
        val content = delta?.str("content") ?: ""
        val reasoning = delta?.str("reasoning_content") ?: delta?.str("reasoning") ?: ""
        val finish = choice.str("finish_reason")

        val call = (delta?.get("tool_calls") as? JsonArray)?.firstOrNull() as? JsonObject
        return ChunkEvent(
            text = content,
            reasoning = reasoning,
            toolIndex = (call?.get("index") as? JsonPrimitive)?.intOrNull ?: if (call != null) 0 else null,
            toolId = call?.str("id"),
            toolName = (call?.get("function") as? JsonObject)?.str("name"),
            toolArgs = (call?.get("function") as? JsonObject)?.str("arguments") ?: "",
            finish = finish?.takeIf { it != "null" },
            promptTokens = prompt,
            completionTokens = completion,
        )
    }

    /** 非流式聚合 */
    private class Accumulator {
        val text = StringBuilder()
        val reasoning = StringBuilder()
        val tools = LinkedHashMap<Int, MutableToolCall>()
        var finish: String = "stop"
        var promptTokens = 0
        var completionTokens = 0

        class MutableToolCall(val id: String, val name: String) {
            val args = StringBuilder()
        }

        fun feed(event: ChunkEvent) {
            text.append(event.text)
            reasoning.append(event.reasoning)
            event.toolIndex?.let { index ->
                val call = tools.getOrPut(index) {
                    MutableToolCall(event.toolId ?: "call_${System.nanoTime()}", event.toolName ?: "")
                }
                call.args.append(event.toolArgs)
            }
            event.finish?.let { finish = it }
            event.promptTokens?.let { promptTokens = it }
            event.completionTokens?.let { completionTokens = it }
        }
    }

    // ---------------- 流式事件输出 ----------------

    private class Sink(
        private val writer: ChunkWriter,
        private val protocol: Protocol,
        private val model: String,
        private val banner: String = "",
    ) {
        private var bannerPending: String = banner

        private fun emitBanner() {
            val text = bannerPending
            if (text.isBlank()) return
            bannerPending = ""
            when (protocol) {
                Protocol.OPENAI -> writer.event(
                    buildJsonObject {
                        put("id", chatId)
                        put("object", "chat.completion.chunk")
                        put("created", System.currentTimeMillis() / 1000)
                        put("model", model)
                        putJsonArray("choices") {
                            add(buildJsonObject {
                                put("index", 0)
                                putJsonObject("delta") {
                                    put("role", "assistant")
                                    put("content", text)
                                }
                                put("finish_reason", JsonNull)
                            })
                        }
                    }.toString()
                )
                Protocol.ANTHROPIC -> {
                    if (openKind != "text") {
                        closeBlock()
                        startBlock("text")
                    }
                    writerAnthropicDelta("text_delta", "text", text)
                }
                Protocol.RESPONSES -> Unit
            }
        }
        private val messageId = "msg_" + UUID.randomUUID().toString().replace("-", "").take(20)
        private val responseId = "resp_" + UUID.randomUUID().toString().replace("-", "").take(20)
        private val chatId = "chatcmpl-" + UUID.randomUUID().toString().replace("-", "").take(20)

        private var started = false
        private var ended = false
        private var closed = false

        // Anthropic
        private var blockIndex = -1
        private var openKind: String? = null
        private var openToolIndex = -1

        // Responses
        private var outputIndex = 0
        private var textItemId: String? = null
        private var textOutputIndex = -1
        private var textAccum = StringBuilder()
        private val toolItemIds = mutableMapOf<Int, String>()
        private val toolOutputIndex = mutableMapOf<Int, Int>()

        private var stopReason = "end_turn"
        private var promptTokens = 0
        private var outputTokens = 0

        private fun ensureStart() {
            if (started) return
            started = true
            when (protocol) {
                Protocol.ANTHROPIC -> writer.write(
                    "event: message_start\ndata: " + buildJsonObject {
                        put("type", "message_start")
                        putJsonObject("message") {
                            put("id", messageId)
                            put("type", "message")
                            put("role", "assistant")
                            put("model", model)
                            putJsonArray("content") { }
                            put("stop_reason", JsonNull)
                            put("stop_sequence", JsonNull)
                            putJsonObject("usage") { put("input_tokens", 0); put("output_tokens", 0) }
                        }
                    }.toString() + "\n\n"
                )
                Protocol.RESPONSES -> {
                    writer.write(
                        "event: response.created\ndata: " + buildJsonObject {
                            put("type", "response.created")
                            putJsonObject("response") {
                                put("id", responseId)
                                put("object", "response")
                                put("created_at", System.currentTimeMillis() / 1000)
                                put("model", model)
                                put("status", "in_progress")
                                putJsonArray("output") { }
                            }
                        }.toString() + "\n\n"
                    )
                    writer.write(
                        "event: response.in_progress\ndata: " + buildJsonObject {
                            put("type", "response.in_progress")
                            putJsonObject("response") {
                                put("id", responseId)
                                put("object", "response")
                                put("status", "in_progress")
                            }
                        }.toString() + "\n\n"
                    )
                }
                Protocol.OPENAI -> Unit
            }
        }

        fun chunk(raw: String, event: ChunkEvent) {
            ensureStart()
            emitBanner()
            event.promptTokens?.let { promptTokens = it }
            event.completionTokens?.let { outputTokens = it }
            event.finish?.let { finish ->
                stopReason = when (finish) {
                    "length" -> "max_tokens"
                    "tool_calls", "function_call" -> "tool_use"
                    else -> "end_turn"
                }
            }

            when (protocol) {
                Protocol.OPENAI -> writer.event(raw)
                Protocol.ANTHROPIC -> anthropicDelta(event)
                Protocol.RESPONSES -> responsesDelta(event)
            }
        }

        private fun anthropicDelta(event: ChunkEvent) {
            if (event.reasoning.isNotEmpty()) {
                if (openKind != "thinking") {
                    closeBlock()
                    startBlock("thinking")
                }
                writerAnthropicDelta("thinking_delta", "thinking", event.reasoning)
            }
            if (event.text.isNotEmpty()) {
                if (openKind != "text") {
                    closeBlock()
                    startBlock("text")
                }
                writerAnthropicDelta("text_delta", "text", event.text)
            }
            val toolIndex = event.toolIndex
            if (toolIndex != null) {
                if (openKind != "tool" || openToolIndex != toolIndex) {
                    closeBlock()
                    openToolIndex = toolIndex
                    startBlock(
                        "tool_use",
                        id = event.toolId ?: "toolu_" + System.nanoTime(),
                        name = event.toolName ?: "",
                    )
                }
                if (event.toolArgs.isNotEmpty()) {
                    writer.write(
                        "event: content_block_delta\ndata: " + buildJsonObject {
                            put("type", "content_block_delta")
                            put("index", blockIndex)
                            putJsonObject("delta") {
                                put("type", "input_json_delta")
                                put("partial_json", event.toolArgs)
                            }
                        }.toString() + "\n\n"
                    )
                }
            }
        }

        private fun startBlock(kind: String, id: String = "", name: String = "") {
            openKind = kind
            blockIndex += 1
            val block = when (kind) {
                "thinking" -> buildJsonObject { put("type", "thinking"); put("thinking", "") }
                "tool_use" -> buildJsonObject {
                    put("type", "tool_use")
                    put("id", id)
                    put("name", name)
                    putJsonObject("input") { }
                }
                else -> buildJsonObject { put("type", "text"); put("text", "") }
            }
            writer.write(
                "event: content_block_start\ndata: " + buildJsonObject {
                    put("type", "content_block_start")
                    put("index", blockIndex)
                    put("content_block", block)
                }.toString() + "\n\n"
            )
        }

        private fun writerAnthropicDelta(deltaType: String, field: String, value: String) {
            writer.write(
                "event: content_block_delta\ndata: " + buildJsonObject {
                    put("type", "content_block_delta")
                    put("index", blockIndex)
                    putJsonObject("delta") {
                        put("type", deltaType)
                        put(field, value)
                    }
                }.toString() + "\n\n"
            )
        }

        private fun closeBlock() {
            if (openKind == null || closed) return
            writer.write(
                "event: content_block_stop\ndata: " + buildJsonObject {
                    put("type", "content_block_stop")
                    put("index", blockIndex)
                }.toString() + "\n\n"
            )
            openKind = null
            closed = false
        }

        private fun responsesDelta(event: ChunkEvent) {
            if (event.reasoning.isNotEmpty()) {
                // 思维链不作为 output 输出（Responses 规范里 reasoning item 可选），只透传为注释事件
                writer.write(
                    "event: response.reasoning_summary_text.delta\ndata: " + buildJsonObject {
                        put("type", "response.reasoning_summary_text.delta")
                        put("item_id", "$responseId-reasoning")
                        put("output_index", 0)
                        put("summary_index", 0)
                        put("delta", event.reasoning)
                    }.toString() + "\n\n"
                )
            }
            if (event.text.isNotEmpty()) {
                if (textItemId == null) {
                    textItemId = "msg_" + UUID.randomUUID().toString().replace("-", "").take(20)
                    textOutputIndex = outputIndex
                    outputIndex += 1
                    writer.write(
                        "event: response.output_item.added\ndata: " + buildJsonObject {
                            put("type", "response.output_item.added")
                            put("output_index", textOutputIndex)
                            putJsonObject("item") {
                                put("id", textItemId)
                                put("type", "message")
                                put("status", "in_progress")
                                put("role", "assistant")
                                putJsonArray("content") { }
                            }
                        }.toString() + "\n\n"
                    )
                    writer.write(
                        "event: response.content_part.added\ndata: " + buildJsonObject {
                            put("type", "response.content_part.added")
                            put("item_id", textItemId)
                            put("output_index", textOutputIndex)
                            put("content_index", 0)
                            putJsonObject("part") {
                                put("type", "output_text")
                                put("text", "")
                                putJsonArray("annotations") { }
                            }
                        }.toString() + "\n\n"
                    )
                }
                textAccum.append(event.text)
                writer.write(
                    "event: response.output_text.delta\ndata: " + buildJsonObject {
                        put("type", "response.output_text.delta")
                        put("item_id", textItemId)
                        put("output_index", textOutputIndex)
                        put("content_index", 0)
                        put("delta", event.text)
                    }.toString() + "\n\n"
                )
            }
            val toolIndex = event.toolIndex
            if (toolIndex != null) {
                val itemId = toolItemIds.getOrPut(toolIndex) {
                    "fc_" + UUID.randomUUID().toString().replace("-", "").take(20)
                }
                if (!toolOutputIndex.containsKey(toolIndex)) {
                    toolOutputIndex[toolIndex] = outputIndex
                    outputIndex += 1
                    val index = toolOutputIndex.getValue(toolIndex)
                    writer.write(
                        "event: response.output_item.added\ndata: " + buildJsonObject {
                            put("type", "response.output_item.added")
                            put("output_index", index)
                            putJsonObject("item") {
                                put("id", itemId)
                                put("type", "function_call")
                                put("status", "in_progress")
                                put("call_id", event.toolId ?: itemId)
                                put("name", event.toolName ?: "")
                                put("arguments", "")
                            }
                        }.toString() + "\n\n"
                    )
                }
                if (event.toolArgs.isNotEmpty()) {
                    writer.write(
                        "event: response.function_call_arguments.delta\ndata: " + buildJsonObject {
                            put("type", "response.function_call_arguments.delta")
                            put("item_id", itemId)
                            put("output_index", toolOutputIndex.getValue(toolIndex))
                            put("delta", event.toolArgs)
                        }.toString() + "\n\n"
                    )
                }
            }
        }

        fun error(message: String) {
            ensureStart()
            when (protocol) {
                Protocol.OPENAI -> writer.event(
                    buildJsonObject {
                        putJsonArray("choices") {
                            add(
                                buildJsonObject {
                                    put("index", 0)
                                    putJsonObject("delta") { put("content", "网关错误：$message") }
                                    put("finish_reason", "error")
                                }
                            )
                        }
                    }.toString()
                )
                Protocol.ANTHROPIC -> writer.write(
                    "event: error\ndata: " + buildJsonObject {
                        put("type", "error")
                        putJsonObject("error") { put("type", "api_error"); put("message", message) }
                    }.toString() + "\n\n"
                )
                Protocol.RESPONSES -> writer.write(
                    "event: response.failed\ndata: " + buildJsonObject {
                        put("type", "response.failed")
                        putJsonObject("response") {
                            put("id", responseId)
                            put("object", "response")
                            put("status", "failed")
                            putJsonObject("error") { put("code", "upstream_error"); put("message", message) }
                        }
                    }.toString() + "\n\n"
                )
            }
        }

        fun end() {
            if (ended) return
            ended = true
            ensureStart()
            when (protocol) {
                Protocol.OPENAI -> writer.event("[DONE]")
                Protocol.ANTHROPIC -> {
                    closeBlock()
                    writer.write(
                        "event: message_delta\ndata: " + buildJsonObject {
                            put("type", "message_delta")
                            putJsonObject("delta") {
                                put("stop_reason", stopReason)
                                put("stop_sequence", JsonNull)
                            }
                            putJsonObject("usage") {
                                put("input_tokens", promptTokens)
                                put("output_tokens", outputTokens)
                            }
                        }.toString() + "\n\n"
                    )
                    writer.write(
                        "event: message_stop\ndata: " + buildJsonObject {
                            put("type", "message_stop")
                        }.toString() + "\n\n"
                    )
                }
                Protocol.RESPONSES -> {
                    if (textItemId != null) {
                        val itemId = textItemId!!
                        writer.write(
                            "event: response.output_text.done\ndata: " + buildJsonObject {
                                put("type", "response.output_text.done")
                                put("item_id", itemId)
                                put("output_index", textOutputIndex)
                                put("content_index", 0)
                                put("text", textAccum.toString())
                            }.toString() + "\n\n"
                        )
                        writer.write(
                            "event: response.content_part.done\ndata: " + buildJsonObject {
                                put("type", "response.content_part.done")
                                put("item_id", itemId)
                                put("output_index", textOutputIndex)
                                put("content_index", 0)
                                putJsonObject("part") {
                                    put("type", "output_text")
                                    put("text", textAccum.toString())
                                    putJsonArray("annotations") { }
                                }
                            }.toString() + "\n\n"
                        )
                        writer.write(
                            "event: response.output_item.done\ndata: " + buildJsonObject {
                                put("type", "response.output_item.done")
                                put("output_index", textOutputIndex)
                                putJsonObject("item") {
                                    put("id", itemId)
                                    put("type", "message")
                                    put("status", "completed")
                                    put("role", "assistant")
                                    putJsonArray("content") {
                                        add(
                                            buildJsonObject {
                                                put("type", "output_text")
                                                put("text", textAccum.toString())
                                                putJsonArray("annotations") { }
                                            }
                                        )
                                    }
                                }
                            }.toString() + "\n\n"
                        )
                    }
                    toolItemIds.forEach { (toolIndex, itemId) ->
                        val index = toolOutputIndex[toolIndex] ?: 0
                        writer.write(
                            "event: response.function_call_arguments.done\ndata: " + buildJsonObject {
                                put("type", "response.function_call_arguments.done")
                                put("item_id", itemId)
                                put("output_index", index)
                            }.toString() + "\n\n"
                        )
                        writer.write(
                            "event: response.output_item.done\ndata: " + buildJsonObject {
                                put("type", "response.output_item.done")
                                put("output_index", index)
                                putJsonObject("item") {
                                    put("id", itemId)
                                    put("type", "function_call")
                                    put("status", "completed")
                                    put("call_id", itemId)
                                }
                            }.toString() + "\n\n"
                        )
                    }
                    writer.write(
                        "event: response.completed\ndata: " + buildJsonObject {
                            put("type", "response.completed")
                            putJsonObject("response") {
                                put("id", responseId)
                                put("object", "response")
                                put("created_at", System.currentTimeMillis() / 1000)
                                put("status", "completed")
                                put("model", model)
                                put("output", buildJsonArray { })
                                putJsonObject("usage") {
                                    put("input_tokens", promptTokens)
                                    put("output_tokens", outputTokens)
                                    put("total_tokens", promptTokens + outputTokens)
                                }
                            }
                        }.toString() + "\n\n"
                    )
                }
            }
        }
    }

    // ---------------- 非流式响应体 ----------------

    private fun openaiCompletion(model: String, acc: Accumulator): String = buildJsonObject {
        put("id", "chatcmpl-" + System.currentTimeMillis())
        put("object", "chat.completion")
        put("created", System.currentTimeMillis() / 1000)
        put("model", model)
        putJsonArray("choices") {
            add(
                buildJsonObject {
                    put("index", 0)
                    putJsonObject("message") {
                        put("role", "assistant")
                        put("content", acc.text.toString())
                        if (acc.reasoning.isNotEmpty()) put("reasoning_content", acc.reasoning.toString())
                        if (acc.tools.isNotEmpty()) {
                            putJsonArray("tool_calls") {
                                acc.tools.entries.forEach { (index, call) ->
                                    add(
                                        buildJsonObject {
                                            put("index", index)
                                            put("id", call.id)
                                            put("type", "function")
                                            putJsonObject("function") {
                                                put("name", call.name)
                                                put("arguments", call.args.ifEmpty { "{}" }.toString())
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                    put("finish_reason", if (acc.tools.isNotEmpty()) "tool_calls" else acc.finish)
                }
            )
        }
        putJsonObject("usage") {
            put("prompt_tokens", acc.promptTokens)
            put("completion_tokens", acc.completionTokens)
            put("total_tokens", acc.promptTokens + acc.completionTokens)
        }
    }.toString()

    private fun anthropicMessage(model: String, acc: Accumulator): String = buildJsonObject {
        put("id", "msg_" + System.currentTimeMillis())
        put("type", "message")
        put("role", "assistant")
        put("model", model)
        putJsonArray("content") {
            if (acc.reasoning.isNotEmpty()) {
                add(buildJsonObject { put("type", "thinking"); put("thinking", acc.reasoning.toString()) })
            }
            if (acc.text.isNotEmpty() || acc.tools.isEmpty()) {
                add(buildJsonObject { put("type", "text"); put("text", acc.text.toString()) })
            }
            acc.tools.entries.forEach { (_, call) ->
                add(
                    buildJsonObject {
                        put("type", "tool_use")
                        put("id", call.id)
                        put("name", call.name)
                        put("input", parseArguments(call.args.toString()))
                    }
                )
            }
        }
        put(
            "stop_reason",
            when {
                acc.tools.isNotEmpty() -> "tool_use"
                acc.finish == "length" -> "max_tokens"
                else -> "end_turn"
            },
        )
        put("stop_sequence", JsonNull)
        putJsonObject("usage") {
            put("input_tokens", acc.promptTokens)
            put("output_tokens", acc.completionTokens)
        }
    }.toString()

    private fun responsesObject(model: String, acc: Accumulator): String = buildJsonObject {
        put("id", "resp_" + System.currentTimeMillis())
        put("object", "response")
        put("created_at", System.currentTimeMillis() / 1000)
        put("status", "completed")
        put("model", model)
        putJsonArray("output") {
            if (acc.text.isNotEmpty() || acc.tools.isEmpty()) {
                add(
                    buildJsonObject {
                        put("type", "message")
                        put("id", "msg_" + System.currentTimeMillis())
                        put("status", "completed")
                        put("role", "assistant")
                        putJsonArray("content") {
                            add(
                                buildJsonObject {
                                    put("type", "output_text")
                                    put("text", acc.text.toString())
                                    putJsonArray("annotations") { }
                                }
                            )
                        }
                    }
                )
            }
            acc.tools.entries.forEach { (_, call) ->
                add(
                    buildJsonObject {
                        put("type", "function_call")
                        put("id", "fc_" + System.currentTimeMillis())
                        put("status", "completed")
                        put("call_id", call.id)
                        put("name", call.name)
                        put("arguments", call.args.ifEmpty { "{}" }.toString())
                    }
                )
            }
        }
        putJsonObject("usage") {
            put("input_tokens", acc.promptTokens)
            put("output_tokens", acc.completionTokens)
            put("total_tokens", acc.promptTokens + acc.completionTokens)
        }
    }.toString()

    private fun parseArguments(raw: String): JsonElement = runCatching {
        json.parseToJsonElement(raw.ifBlank { "{}" })
    }.getOrElse { JsonPrimitive(raw) }

    // ---------------- 工具 ----------------

    private class LimitResult(val value: Int?, val invalid: Boolean)

    private fun resolveOutputLimit(payload: JsonObject): LimitResult {
        var limit: Int? = null
        for (key in listOf("max_tokens", "max_completion_tokens")) {
            val element = payload[key] ?: continue
            val value = (element as? JsonPrimitive)?.intOrNull ?: return LimitResult(null, true)
            if (value < 1) return LimitResult(null, true)
            if (limit != null && value != limit) return LimitResult(null, true)
            limit = value
        }
        return LimitResult(limit, false)
    }

    private fun limitError(): GwResponse = GwResponse.Json(
        400,
        buildJsonObject {
            putJsonObject("error") {
                put("message", "max_tokens must be an integer between 1 and ${ModelCatalog.MAX_OUTPUT_LIMIT}")
                put("type", "invalid_request_error")
                put("param", "max_tokens")
            }
        }.toString(),
    )

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.num(key: String): JsonPrimitive? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString.not() || it.contentOrNull?.toDoubleOrNull() != null }

    private fun JsonObject.bool(key: String): Boolean =
        (this[key] as? JsonPrimitive)?.booleanOrNull ?: false

    private fun compact(element: JsonElement): String = element.toString()

    private fun parse(raw: String): JsonObject? =
        runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()

    private fun bad(message: String): GwResponse = GwResponse.Json(
        400,
        buildJsonObject {
            putJsonObject("error") { put("message", message); put("type", "invalid_request_error") }
        }.toString(),
    )

    private fun anthropicError(status: Int, type: String, message: String): GwResponse = GwResponse.Json(
        status,
        buildJsonObject {
            put("type", "error")
            putJsonObject("error") { put("type", type); put("message", message) }
        }.toString(),
    )
}
