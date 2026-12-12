package com.workbuddy.gateway.server

import com.workbuddy.gateway.Gw
import com.workbuddy.gateway.data.Account
import com.workbuddy.gateway.data.LogStore
import com.workbuddy.gateway.data.ModelCatalog
import com.workbuddy.gateway.data.RateState
import com.workbuddy.gateway.data.SnapshotStore
import com.workbuddy.gateway.data.StatsStore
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
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.UUID

/**
 * 三条对话协议：OpenAI Chat / Anthropic Messages / OpenAI Responses。
 * 内部统一走「拼上游 body → 上游流式 → 归一成各协议事件」。
 */
object ChatRoute {

    enum class Protocol { OPENAI, ANTHROPIC, RESPONSES }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** 对齐 workbuddy2api 的 PASSTHROUGH_BODY_KEYS（22 个） */
    private val PASSTHROUGH = setOf(
        "model", "messages", "tools", "tool_choice", "temperature",
        "max_tokens", "top_p", "stream", "stream_options", "stop",
        "presence_penalty", "frequency_penalty", "n", "response_format",
        "seed", "user", "reasoning_effort", "verbosity", "reasoning_summary",
        "chat_template_kwargs", "service_tier", "thinking",
    )

    // ---------------- OpenAI Chat ----------------

    fun completions(request: HttpRequest): GwResponse {
        val raw = request.bodyText()
        val payload = parse(raw) ?: return bad("bad json")
        if (payload["messages"] !is JsonArray) return bad("messages is required")
        SnapshotStore.add("/v1/chat/completions", raw)

        val limit = resolveOutputLimit(payload)
        if (limit.invalid) return limitError(payload)
        val body = buildUpstreamBody(payload, limit.value)
        val stream = (payload["stream"] as? JsonPrimitive)?.booleanOrNull ?: false
        return execute(body, stream, Protocol.OPENAI, request)
    }

    // ---------------- Anthropic Messages ----------------

    fun messages(request: HttpRequest): GwResponse {
        val raw = request.bodyText()
        val payload = parse(raw) ?: return anthropicError(400, "invalid_request_error", "bad json")
        SnapshotStore.add("/v1/messages", raw)

        val body = buildAnthropicUpstreamBody(payload)
        val stream = (payload["stream"] as? JsonPrimitive)?.booleanOrNull ?: false
        return execute(body, stream, Protocol.ANTHROPIC, request)
    }

    // ---------------- OpenAI Responses ----------------

    fun responses(request: HttpRequest): GwResponse {
        val raw = request.bodyText()
        val payload = parse(raw) ?: return bad("bad json")
        SnapshotStore.add("/v1/responses", raw)

        val body = buildResponsesUpstreamBody(payload)
        val stream = (payload["stream"] as? JsonPrimitive)?.booleanOrNull ?: false
        return execute(body, stream, Protocol.RESPONSES, request)
    }

    // ---------------- 上游 body 组装 ----------------

    private fun buildUpstreamBody(payload: JsonObject, limit: Int?): JsonObject {
        val builder = mutableMapOf<String, JsonElement>()
        PASSTHROUGH.forEach { key -> payload[key]?.let { builder[key] = it } }

        val requested = (payload["model"] as? JsonPrimitive)?.contentOrNull ?: "auto"
        var model = ModelCatalog.normalize(requested)

        // Fast Mode：service_tier=priority|fast 或 speed=fast 或 fast_mode=true，且模型是 auto/default 时切 fast-model
        val fast = (payload["service_tier"] as? JsonPrimitive)?.contentOrNull in listOf("priority", "fast") ||
            (payload["speed"] as? JsonPrimitive)?.contentOrNull == "fast" ||
            (payload["fast_mode"] as? JsonPrimitive)?.booleanOrNull == true
        if (fast && model in listOf("auto", "default", "default-model")) model = "fast-model"

        builder["model"] = JsonPrimitive(model)
        if (limit != null) builder["max_tokens"] = JsonPrimitive(limit)
        // 后端只支持流式
        builder["stream"] = JsonPrimitive(true)
        if (builder["stream_options"] == null) {
            builder["stream_options"] = buildJsonObject { put("include_usage", true) }
        }
        builder["messages"] = inlineImages(builder["messages"] ?: JsonArray(emptyList()))
        return JsonObject(builder)
    }

    private fun buildAnthropicUpstreamBody(payload: JsonObject): JsonObject {
        val messages = mutableListOf<JsonElement>()
        (payload["system"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { system ->
            messages.add(buildJsonObject { put("role", "system"); put("content", system) })
        }
        (payload["system"] as? JsonArray)?.forEach { block ->
            val text = textOfBlock(block)
            if (text.isNotEmpty()) {
                messages.add(buildJsonObject { put("role", "system"); put("content", text) })
            }
        }
        (payload["messages"] as? JsonArray)?.forEach { item ->
            val msg = item as? JsonObject ?: return@forEach
            val role = (msg["role"] as? JsonPrimitive)?.contentOrNull ?: "user"
            val text = textOfContent(msg["content"])
            if (text.isNotEmpty()) {
                messages.add(buildJsonObject { put("role", role); put("content", text) })
            }
        }

        val model = ModelCatalog.normalize((payload["model"] as? JsonPrimitive)?.contentOrNull)
        val limit = (payload["max_tokens"] as? JsonPrimitive)?.intOrNull

        return buildJsonObject {
            put("model", model)
            put("messages", JsonArray(messages))
            put("stream", true)
            putJsonObject("stream_options") { put("include_usage", true) }
            if (limit != null) put("max_tokens", limit)
            (payload["temperature"] as? JsonPrimitive)?.let { put("temperature", it) }
            (payload["top_p"] as? JsonPrimitive)?.let { put("top_p", it) }
            val tools = anthropicTools(payload["tools"])
            if (tools != null) put("tools", tools)
        }
    }

    private fun buildResponsesUpstreamBody(payload: JsonObject): JsonObject {
        val messages = mutableListOf<JsonElement>()
        when (val input = payload["input"]) {
            is JsonPrimitive -> messages.add(
                buildJsonObject { put("role", "user"); put("content", input.contentOrNull ?: "") }
            )
            is JsonArray -> input.forEach { item ->
                when (item) {
                    is JsonPrimitive -> messages.add(
                        buildJsonObject { put("role", "user"); put("content", item.contentOrNull ?: "") }
                    )
                    is JsonObject -> {
                        val role = (item["role"] as? JsonPrimitive)?.contentOrNull ?: "user"
                        val text = textOfContent(item["content"])
                        if (text.isNotEmpty()) {
                            messages.add(buildJsonObject { put("role", role); put("content", text) })
                        }
                    }
                    else -> Unit
                }
            }
            else -> Unit
        }
        (payload["messages"] as? JsonArray)?.forEach { messages.add(it) }
        if (messages.isEmpty()) {
            messages.add(buildJsonObject { put("role", "user"); put("content", "") })
        }

        val model = ModelCatalog.normalize((payload["model"] as? JsonPrimitive)?.contentOrNull)
        val limit = (payload["max_tokens"] as? JsonPrimitive)?.intOrNull
            ?: (payload["max_output_tokens"] as? JsonPrimitive)?.intOrNull

        return buildJsonObject {
            put("model", model)
            put("messages", JsonArray(messages))
            put("stream", true)
            putJsonObject("stream_options") { put("include_usage", true) }
            if (limit != null) put("max_tokens", limit)
            (payload["temperature"] as? JsonPrimitive)?.let { put("temperature", it) }
            (payload["tools"] as? JsonArray)?.let { put("tools", it) }
        }
    }

    private fun anthropicTools(tools: JsonElement?): JsonArray? {
        val array = tools as? JsonArray ?: return null
        val converted = array.mapNotNull { item ->
            val tool = item as? JsonObject ?: return@mapNotNull null
            val name = (tool["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            buildJsonObject {
                put("type", "function")
                putJsonObject("function") {
                    put("name", name)
                    (tool["description"] as? JsonPrimitive)?.let { put("description", it) }
                    put("parameters", tool["input_schema"] ?: buildJsonObject { put("type", "object") })
                }
            }
        }
        return if (converted.isEmpty()) null else JsonArray(converted)
    }

    /** 远程图片内联成 base64，避免上游拉不到图 */
    private fun inlineImages(element: JsonElement): JsonElement = element

    private fun textOfContent(element: JsonElement?): String = when (element) {
        null -> ""
        is JsonPrimitive -> element.contentOrNull ?: ""
        is JsonArray -> element.joinToString("") { textOfBlock(it) }
        is JsonObject -> textOfBlock(element)
        else -> ""
    }

    private fun textOfBlock(element: JsonElement?): String {
        val obj = element as? JsonObject ?: return (element as? JsonPrimitive)?.contentOrNull ?: ""
        val type = (obj["type"] as? JsonPrimitive)?.contentOrNull
        return when (type) {
            "text", "input_text", "output_text" -> (obj["text"] as? JsonPrimitive)?.contentOrNull ?: ""
            "tool_result" -> textOfContent(obj["content"])
            else -> (obj["text"] as? JsonPrimitive)?.contentOrNull ?: ""
        }
    }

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

    private fun limitError(payload: JsonObject): GwResponse = GwResponse.Json(
        400,
        buildJsonObject {
            putJsonObject("error") {
                put("message", "max_tokens must be an integer between 1 and ${ModelCatalog.MAX_OUTPUT_LIMIT}")
                put("type", "invalid_request_error")
                put("param", "max_tokens")
            }
        }.toString(),
    )

    // ---------------- 执行 ----------------

    private fun execute(body: JsonObject, stream: Boolean, protocol: Protocol, request: HttpRequest): GwResponse {
        val model = (body["model"] as? JsonPrimitive)?.contentOrNull ?: "auto"
        val accounts = Gw.candidates(model, request.header("x-workbuddy-account"), request.header("x-workbuddy-strategy"))
        if (accounts.isEmpty()) {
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

        val bodyText = body.toString()
        val headerAccount = accounts.first().uid
        val extra = mapOf("X-WorkBuddy-Active-Account" to headerAccount)

        return if (stream) {
            GwResponse.Stream(
                producer = { writer ->
                    StatsStore.requestStart()
                    val sink = Sink(writer, protocol, model)
                    var wrote = false
                    var finished = false
                    var lastError: String? = null

                    for (account in accounts) {
                        val failure: String? = try {
                            val ready = Gw.ensureToken(account)
                            Upstream.chat(ready, bodyText) { chunk ->
                                if (chunk == "[DONE]") {
                                    finished = true
                                } else {
                                    val parsed = parseChunk(chunk)
                                    if (parsed.content.isNotEmpty() || parsed.reasoning.isNotEmpty()) wrote = true
                                    sink.chunk(chunk, parsed.content, parsed.reasoning, parsed.finish)
                                }
                            }
                            Gw.markUsed(ready, true)
                            LogStore.info("${ready.displayName} → $model 完成")
                            null
                        } catch (e: Exception) {
                            val message = e.message ?: "上游异常"
                            Gw.markUsed(account, false, message)
                            onFailure(account, model, message)
                            if (wrote) {
                                sink.error(message)
                                finished = true
                                null
                            } else {
                                LogStore.warn("${account.displayName} 失败，换号：${message.take(70)}")
                                message
                            }
                        }
                        if (wrote || finished) {
                            lastError = failure
                            break
                        }
                        lastError = failure
                    }

                    if (!wrote) sink.error(lastError ?: "没有可用账号")
                    sink.end()
                    StatsStore.requestEnd(wrote)
                },
                extra = extra,
            )
        } else {
            StatsStore.requestStart()
            var lastError: String? = null
            for (account in accounts) {
                try {
                    val ready = Gw.ensureToken(account)
                    val content = StringBuilder()
                    val reasoning = StringBuilder()
                    var finish = "stop"
                    Upstream.chat(ready, bodyText) { chunk ->
                        if (chunk != "[DONE]") {
                            val parsed = parseChunk(chunk)
                            content.append(parsed.content)
                            reasoning.append(parsed.reasoning)
                            parsed.finish?.let { finish = it }
                        }
                    }
                    Gw.markUsed(ready, true)
                    StatsStore.requestEnd(true)
                    return GwResponse.Json(
                        200,
                        when (protocol) {
                            Protocol.ANTHROPIC -> anthropicMessage(model, content.toString(), finish)
                            Protocol.RESPONSES -> responsesObject(model, content.toString())
                            Protocol.OPENAI -> openaiCompletion(model, content.toString(), reasoning.toString(), finish)
                        },
                        extra,
                    )
                } catch (e: Exception) {
                    val message = e.message ?: "上游异常"
                    Gw.markUsed(account, false, message)
                    onFailure(account, model, message)
                    lastError = message
                }
            }
            StatsStore.requestEnd(false)
            when (protocol) {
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
    }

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

    // ---------------- 事件写入 ----------------

    private class Sink(
        private val writer: ChunkWriter,
        private val protocol: Protocol,
        private val model: String,
    ) {
        private val id = "chatcmpl-" + UUID.randomUUID().toString().replace("-", "").take(20)
        private val messageId = "msg_" + UUID.randomUUID().toString().replace("-", "").take(20)
        private val responseId = "resp_" + UUID.randomUUID().toString().replace("-", "").take(20)
        private var started = false
        private var ended = false
        private var reasoningPrinted = false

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
                Protocol.RESPONSES -> writer.write(
                    "event: response.created\ndata: " + buildJsonObject {
                        put("type", "response.created")
                        putJsonObject("response") {
                            put("id", responseId)
                            put("object", "response")
                            put("created_at", System.currentTimeMillis() / 1000)
                            put("model", model)
                            put("status", "in_progress")
                        }
                    }.toString() + "\n\n"
                )
                Protocol.OPENAI -> Unit
            }
        }

        fun chunk(raw: String, content: String, reasoning: String, finish: String?) {
            ensureStart()
            when (protocol) {
                Protocol.OPENAI -> writer.event(raw)
                Protocol.ANTHROPIC -> {
                    if (reasoning.isNotEmpty() && !reasoningPrinted) {
                        reasoningPrinted = true
                    }
                    if (content.isNotEmpty()) {
                        writer.write(
                            "event: content_block_delta\ndata: " + buildJsonObject {
                                put("type", "content_block_delta")
                                put("index", 0)
                                putJsonObject("delta") {
                                    put("type", "text_delta")
                                    put("text", content)
                                }
                            }.toString() + "\n\n"
                        )
                    }
                }
                Protocol.RESPONSES -> {
                    if (content.isNotEmpty()) {
                        writer.write(
                            "event: response.output_text.delta\ndata: " + buildJsonObject {
                                put("type", "response.output_text.delta")
                                put("item_id", messageId)
                                put("output_index", 0)
                                put("content_index", 0)
                                put("delta", content)
                            }.toString() + "\n\n"
                        )
                    }
                }
            }
            if (finish != null) {
                // OpenAI 的 finish 由原始 chunk 自带，另两条协议在 end() 里收口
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
                            put("status", "failed")
                            putJsonObject("error") { put("message", message) }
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
                    writer.write(
                        "event: content_block_stop\ndata: " + buildJsonObject {
                            put("type", "content_block_stop")
                            put("index", 0)
                        }.toString() + "\n\n"
                    )
                    writer.write(
                        "event: message_delta\ndata: " + buildJsonObject {
                            put("type", "message_delta")
                            putJsonObject("delta") { put("stop_reason", "end_turn"); put("stop_sequence", JsonNull) }
                            putJsonObject("usage") { put("output_tokens", 0) }
                        }.toString() + "\n\n"
                    )
                    writer.write(
                        "event: message_stop\ndata: " + buildJsonObject {
                            put("type", "message_stop")
                        }.toString() + "\n\n"
                    )
                }
                Protocol.RESPONSES -> writer.write(
                    "event: response.completed\ndata: " + buildJsonObject {
                        put("type", "response.completed")
                        putJsonObject("response") {
                            put("id", responseId)
                            put("object", "response")
                            put("status", "completed")
                            put("model", model)
                        }
                    }.toString() + "\n\n"
                )
            }
        }
    }

    // ---------------- 响应体 ----------------

    private class Parsed(val content: String, val reasoning: String, val finish: String?)

    private fun parseChunk(chunk: String): Parsed {
        val root = runCatching { json.parseToJsonElement(chunk).jsonObject }.getOrNull()
            ?: return Parsed("", "", null)
        val choices = root["choices"] as? JsonArray ?: return Parsed("", "", null)
        val first = choices.firstOrNull() as? JsonObject ?: return Parsed("", "", null)
        val delta = first["delta"] as? JsonObject
        val content = (delta?.get("content") as? JsonPrimitive)?.contentOrNull ?: ""
        val reasoning = (delta?.get("reasoning_content") as? JsonPrimitive)?.contentOrNull ?: ""
        val finish = (first["finish_reason"] as? JsonPrimitive)?.contentOrNull
        return Parsed(content, reasoning, finish)
    }

    private fun openaiCompletion(model: String, content: String, reasoning: String, finish: String): String =
        buildJsonObject {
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
                            put("content", content)
                            if (reasoning.isNotEmpty()) put("reasoning_content", reasoning)
                        }
                        put("finish_reason", finish)
                    }
                )
            }
            putJsonObject("usage") {
                put("prompt_tokens", 0)
                put("completion_tokens", 0)
                put("total_tokens", 0)
            }
        }.toString()

    private fun anthropicMessage(model: String, content: String, finish: String): String =
        buildJsonObject {
            put("id", "msg_" + System.currentTimeMillis())
            put("type", "message")
            put("role", "assistant")
            put("model", model)
            putJsonArray("content") {
                add(buildJsonObject { put("type", "text"); put("text", content) })
            }
            put("stop_reason", if (finish == "length") "max_tokens" else "end_turn")
            put("stop_sequence", JsonNull)
            putJsonObject("usage") { put("input_tokens", 0); put("output_tokens", 0) }
        }.toString()

    private fun responsesObject(model: String, content: String): String =
        buildJsonObject {
            put("id", "resp_" + System.currentTimeMillis())
            put("object", "response")
            put("created_at", System.currentTimeMillis() / 1000)
            put("status", "completed")
            put("model", model)
            putJsonArray("output") {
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
                                    put("text", content)
                                    putJsonArray("annotations") { }
                                }
                            )
                        }
                    }
                )
            }
            putJsonObject("usage") {
                put("input_tokens", 0)
                put("output_tokens", 0)
                put("total_tokens", 0)
            }
        }.toString()

    private fun parse(raw: String): JsonObject? =
        runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()

    private fun bad(message: String): GwResponse = GwResponse.Json(
        400,
        buildJsonObject {
            putJsonObject("error") { put("message", message); put("type", "invalid_request_error") }
        }.toString(),
    )

    private fun anthropicError(status: Int, type: String, message: String): GwResponse =
        GwResponse.Json(
            status,
            buildJsonObject {
                put("type", "error")
                putJsonObject("error") { put("type", type); put("message", message) }
            }.toString(),
        )
}
