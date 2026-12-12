package com.workbuddy.gateway.net

import com.workbuddy.gateway.data.Account
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

class UpstreamException(
    val code: Int,
    override val message: String,
    val fatalAuth: Boolean = false,
) : IOException(message)

/**
 * 直连 WorkBuddy 后端的薄客户端。
 *
 * 只做三件事：拼鉴权头、刷新 token、把上游 SSE 归一成 OpenAI 的 chat.completion.chunk。
 * 协议口径对齐 workbuddy2api：/v2/chat/completions + /v2/plugin/auth/token/refresh。
 */
object Upstream {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val JSON_BODY = "application/json; charset=utf-8".toMediaType()

    fun userAgent(intl: Boolean): String =
        if (intl) "WorkBuddy/5.5.2 WorkBuddy AI/5.5.2 CLI/5.5.2" else "CLI/2.63.2 CodeBuddy/2.63.2"

    private fun authHeaders(account: Account): MutableMap<String, String> {
        val headers = mutableMapOf(
            "Content-Type" to "application/json",
            "Accept" to "application/json",
            "Authorization" to "Bearer ${account.accessToken}",
            "X-User-Id" to account.uid,
            "X-Domain" to account.domain,
            "User-Agent" to userAgent(account.intl),
        )
        if (account.intl) {
            headers["X-No-Enterprise-Id"] = "1"
            headers["Origin"] = "https://www.workbuddy.ai"
            headers["Referer"] = "https://www.workbuddy.ai/"
        } else {
            headers["X-Enterprise-Id"] = account.enterpriseId
            headers["X-Tenant-Id"] = account.enterpriseId
        }
        return headers
    }

    /**
     * 用 refreshToken 换新 accessToken。
     * 只在 token 过期或上游 401 时调用；失败会带上致命标记，方便账号池标记失效。
     */
    fun refresh(account: Account): Account {
        if (account.refreshToken.isEmpty()) {
            throw UpstreamException(401, "账号没有 refreshToken，无法刷新", fatalAuth = true)
        }
        val request = Request.Builder()
            .url("${account.backend}/v2/plugin/auth/token/refresh")
            .apply {
                authHeaders(account).forEach { (k, v) -> header(k, v) }
                header("X-Refresh-Token", account.refreshToken)
                header("X-Auth-Refresh-Source", "plugin")
            }
            .post("{}".toRequestBody(JSON_BODY))
            .build()

        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                ?: throw UpstreamException(response.code, "刷新返回不可解析：${text.take(160)}")
            val code = root["code"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: -1
            val data = root["data"] as? JsonObject
            if (!response.isSuccessful || code != 0 || data == null) {
                val message = root["message"]?.jsonPrimitive?.contentOrNull
                    ?: root["msg"]?.jsonPrimitive?.contentOrNull
                    ?: "HTTP ${response.code}"
                throw UpstreamException(response.code, "刷新 token 失败：$message", fatalAuth = response.code in listOf(400, 401, 403))
            }
            val now = System.currentTimeMillis()
            val access = data["accessToken"]?.jsonPrimitive?.contentOrNull ?: ""
            val refresh = data["refreshToken"]?.jsonPrimitive?.contentOrNull ?: account.refreshToken
            val expiresAt = data["expiresAt"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                ?: data["expiresIn"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()?.let { now + it * 1000L }
                ?: now + 3_600_000L
            return account.copy(
                accessToken = access,
                refreshToken = refresh,
                expiresAt = expiresAt,
                status = if (access.isEmpty()) "expired" else "ok",
                lastError = "",
            )
        }
    }

    /**
     * 发起一次对话。body 是客户端原始 OpenAI JSON，原样转发。
     * onEvent 收到的是已经归一好的 OpenAI chunk（以及最后的 [DONE]）。
     */
    fun chat(account: Account, body: String, onEvent: (String) -> Unit) {
        val request = Request.Builder()
            .url("${account.backend}/v2/chat/completions")
            .apply {
                authHeaders(account).forEach { (k, v) -> header(k, v) }
                header("Accept", "text/event-stream")
            }
            .post(body.toRequestBody(JSON_BODY))
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val err = response.body?.string().orEmpty()
                throw UpstreamException(
                    response.code,
                    "上游 HTTP ${response.code}：${err.take(200)}",
                    fatalAuth = response.code == 401 || response.code == 403,
                )
            }
            val source = response.body?.source() ?: throw UpstreamException(response.code, "上游响应为空")
            val chunkId = "chatcmpl-" + UUID.randomUUID().toString().replace("-", "").take(20)
            val model = runCatching {
                json.parseToJsonElement(body).jsonObject["model"]?.jsonPrimitive?.contentOrNull
            }.getOrNull() ?: "auto"

            while (true) {
                val line = source.readUtf8Line() ?: break
                if (line.isEmpty() || !line.startsWith("data:")) continue
                val payload = line.removePrefix("data:").trim()
                if (payload.isEmpty()) continue
                if (payload == "[DONE]") {
                    onEvent("[DONE]")
                    break
                }
                val chunk = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: continue
                normalize(chunk, chunkId, model).forEach(onEvent)
            }
        }
    }

    /** 把上游各种 shape 归一成 OpenAI chunk；已经是 choices 结构的原样放行。 */
    private fun normalize(chunk: JsonObject, id: String, model: String): List<String> {
        (chunk["data"] as? JsonObject)?.let { inner ->
            if (inner.containsKey("choices") || inner.containsKey("delta") || inner.containsKey("content")) {
                return normalize(inner, id, model)
            }
        }
        if (chunk["error"] != null) {
            val message = (chunk["error"] as? JsonObject)?.get("message")?.let { textOf(it) }
                ?: textOf(chunk["error"]!!)
            return listOf(errorChunk(id, model, message.ifBlank { "上游返回错误" }))
        }
        if (chunk["choices"] is JsonArray) {
            return listOf(chunk.toString())
        }

        val (content, reasoning) = extractText(chunk)
        if (content.isEmpty() && reasoning.isEmpty()) {
            val finish = chunk["finish_reason"]?.jsonPrimitive?.contentOrNull
                ?: chunk["stop_reason"]?.jsonPrimitive?.contentOrNull
            if (finish != null) return listOf(finishChunk(id, model, finish))
            return emptyList()
        }
        return listOf(deltaChunk(id, model, content, reasoning))
    }

    private fun extractText(obj: JsonObject): Pair<String, String> {
        var content = ""
        var reasoning = ""
        val nested = (obj["delta"] as? JsonObject) ?: (obj["message"] as? JsonObject)
        if (nested != null) {
            content = textOf(nested["content"])
            reasoning = textOf(nested["reasoning_content"])
        }
        if (content.isEmpty()) content = textOf(obj["content"])
        if (reasoning.isEmpty()) reasoning = textOf(obj["reasoning_content"])
        if (content.isEmpty()) content = textOf(obj["text"])
        return content to reasoning
    }

    private fun textOf(element: JsonElement?): String = when (element) {
        null, is JsonNull -> ""
        is JsonPrimitive -> if (element.isString) element.content else ""
        is JsonArray -> element.joinToString("") { part ->
            (part as? JsonObject)?.get("text")?.let { textOf(it) } ?: textOf(part)
        }
        is JsonObject -> textOf(element["text"])
    }

    private fun deltaChunk(id: String, model: String, content: String, reasoning: String): String {
        val delta = buildJsonObject {
            if (reasoning.isNotEmpty()) put("reasoning_content", reasoning)
            if (content.isNotEmpty()) put("content", content)
        }
        return buildJsonObject {
            put("id", id)
            put("object", "chat.completion.chunk")
            put("created", System.currentTimeMillis() / 1000)
            put("model", model)
            putJsonArray("choices") {
                add(
                    buildJsonObject {
                        put("index", 0)
                        put("delta", delta)
                        put("finish_reason", JsonNull)
                    }
                )
            }
        }.toString()
    }

    private fun finishChunk(id: String, model: String, reason: String): String = buildJsonObject {
        put("id", id)
        put("object", "chat.completion.chunk")
        put("created", System.currentTimeMillis() / 1000)
        put("model", model)
        putJsonArray("choices") {
            add(
                buildJsonObject {
                    put("index", 0)
                    put("delta", buildJsonObject { })
                    put("finish_reason", reason)
                }
            )
        }
    }.toString()

    // ---------------- 管理侧：积分 / 签到 ----------------

    data class BillingPackage(
        val code: String,
        val total: Double,
        val remain: Double,
        val used: Double,
        val unit: String,
    )

    data class Billing(
        val total: Double,
        val remain: Double,
        val used: Double,
        val paid: Boolean,
        val packages: List<BillingPackage>,
    )

    /** 积分概览：POST {backend}/billing/meter/get-user-resource-summary */
    fun billing(account: Account): Billing {
        val root = postJson(account, "${account.backend}/billing/meter/get-user-resource-summary")
        val code = root["code"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
        if (code != null && code != 0) {
            throw UpstreamException(400, "积分查询失败：${messageOf(root)}")
        }
        val data = root["data"] as? JsonObject ?: throw UpstreamException(400, "积分响应缺少 data")
        var total = 0.0
        var remain = 0.0
        var used = 0.0
        val packages = mutableListOf<BillingPackage>()
        (data["Packages"] as? JsonArray)?.forEach { item ->
            val pkg = item as? JsonObject ?: return@forEach
            val t = number(pkg["CycleTotalCapacity"])
            val r = number(pkg["CycleRemainCapacity"])
            val u = number(pkg["CycleUsedCapacity"])
            total += t
            remain += r
            used += u
            packages.add(
                BillingPackage(
                    code = pkg["PackageCode"]?.jsonPrimitive?.contentOrNull ?: "",
                    total = t,
                    remain = r,
                    used = u,
                    unit = pkg["CapacityUnit"]?.jsonPrimitive?.contentOrNull ?: "credits",
                )
            )
        }
        val paid = (data["IsPaidUser"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: false
        return Billing(total, remain, used, paid, packages)
    }

    /** 签到活动状态：POST {backend}/v2/billing/meter/checkin-activity-status，返回 data */
    fun checkinStatus(account: Account): JsonObject {
        val root = postJson(account, "${account.backend}/v2/billing/meter/checkin-activity-status")
        val code = root["code"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
        if (code != null && code != 0) {
            throw UpstreamException(400, messageOf(root))
        }
        return root["data"] as? JsonObject ?: JsonObject(emptyMap())
    }

    /** 每日签到领取：POST {backend}/v2/billing/meter/daily-checkin */
    fun checkinClaim(account: Account): JsonObject =
        postJson(account, "${account.backend}/v2/billing/meter/daily-checkin")

    private fun postJson(account: Account, url: String): JsonObject {
        val request = Request.Builder()
            .url(url)
            .apply { authHeaders(account).forEach { (k, v) -> header(k, v) } }
            .post("{}".toRequestBody(JSON_BODY))
            .build()
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                ?: throw UpstreamException(response.code, "上游返回不可解析：${text.take(160)}")
            if (!response.isSuccessful && root["code"] == null) {
                throw UpstreamException(response.code, "上游 HTTP ${response.code}：${text.take(160)}")
            }
            return root
        }
    }

    private fun messageOf(root: JsonObject): String =
        root["msg"]?.jsonPrimitive?.contentOrNull
            ?: root["message"]?.jsonPrimitive?.contentOrNull
            ?: root["displayMsg"]?.jsonPrimitive?.contentOrNull
            ?: "上游返回错误"

    private fun number(element: JsonElement?): Double = when (element) {
        null -> 0.0
        is JsonPrimitive -> element.contentOrNull?.toDoubleOrNull() ?: 0.0
        else -> 0.0
    }

    /** 上游业务码（11128/11140/6004…），拿不到返回 null */
    fun codeOf(text: String): Int? = runCatching {
        val root = json.parseToJsonElement(text).jsonObject
        root["code"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            ?: ((root["error"] as? JsonObject)?.get("code") as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
    }.getOrNull()

    private fun errorChunk(id: String, model: String, message: String): String = buildJsonObject {
        put("id", id)
        put("object", "chat.completion.chunk")
        put("created", System.currentTimeMillis() / 1000)
        put("model", model)
        putJsonArray("choices") {
            add(
                buildJsonObject {
                    put("index", 0)
                    put("delta", buildJsonObject { put("content", "上游错误：$message") })
                    put("finish_reason", "error")
                }
            )
        }
    }.toString()
}
