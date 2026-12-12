package com.workbuddy.gateway.net

import com.workbuddy.gateway.data.Account
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Qoder 国内版的对话通道。
 *
 * Qoder 的聊天不是 OpenAI 接口：请求体要按它自己的字母表重编码，鉴权是
 * 一把 RSA 包住一次性 AES 密钥的 COSY 信封，路径固定
 * `/algo/api/v2/service/pro/sse/agent_chat_generation`。
 * 我们只做国内版（`gateway.qoder.com.cn`），并且要求账号里已经粘了
 * 本机产出的 machineToken（设备身份），缺了就直接报错，不伪造。
 */
object QoderChat {

    private const val HOST = "https://gateway.qoder.com.cn"

    private const val PATH =
        "/algo/api/v2/service/pro/sse/agent_chat_generation" +
            "?FetchKeys=llm_model_result&AgentId=agent_common&Encode=1"

    private const val COSY_VERSION = "1.1.107-hotfix.5"

    private const val ALPHABET =
        "_doRTgHZBKcGVjlvpC,@aFSx#DPuNJme&i*MzLOEn)sUrthbf%Y^w.(kIQyXqWA!"

    private const val RSA_KEY = """-----BEGIN PUBLIC KEY-----
MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDA8iMH5c02LilrsERw9t6Pv5Nc
4k6Pz1EaDicBMpdpxKduSZu5OANqUq8er4GM95omAGIOPOh+Nx0spthYA2BqGz+l
6HRkPJ7S236FZz73In/KVuLnwI8JJ2CbuJap8kvheCCZpmAWpb/cPx/3Vr/J6I17
XcW+ML9FoCI6AOvOzwIDAQAB
-----END PUBLIC KEY-----"""

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    /** 国内版可用的模型：key 就是 Qoder 自己的模型 id。 */
    val MODELS: List<Pair<String, String>> = listOf(
        "ultimate" to "Ultimate",
        "performance" to "Performance",
        "efficient" to "Efficient",
        "lite" to "Lite",
    )

    // ---------------- 报文编码 ----------------

    private fun segmentEncode(bytes: ByteArray): String {
        val out = StringBuilder()
        var acc = 0
        var nb = 0
        for (b in bytes) {
            acc = ((acc shl 8) or (b.toInt() and 0xff)) and 0xffffff
            nb += 8
            while (nb >= 6) {
                nb -= 6
                out.append(ALPHABET[(acc shr nb) and 63])
            }
        }
        if (nb > 0) out.append(ALPHABET[(acc shl (6 - nb)) and 63])
        while (out.length % 4 != 0) out.append('$')
        return out.toString()
    }

    private fun swapThirds(s: String): String {
        val t = s.length / 3
        return if (t == 0) s else s.substring(s.length - t) + s.substring(t, s.length - t) + s.substring(0, t)
    }

    fun encodeBody(text: String): String = swapThirds(segmentEncode(text.toByteArray(Charsets.UTF_8)))

    // ---------------- COSY 信封 ----------------

    private fun rsaKey(): java.security.PublicKey {
        val body = RSA_KEY.replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace("\\s".toRegex(), "")
        val der = Base64.getDecoder().decode(body)
        return KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(der))
    }

    private fun userBlob(account: Account): Pair<String, String> {
        val key = UUID.randomUUID().toString().replace("-", "").take(16).toByteArray(Charsets.UTF_8)
        val raw = buildJsonObject {
            put("uid", account.uid)
            put("aid", "")
            put("name", account.name)
            put("email", "")
            put("security_oauth_token", account.accessToken)
        }.toString()
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), SecretKeySpec(key, "AES"))
        val info = Base64.getEncoder().encodeToString(cipher.doFinal(raw.toByteArray(Charsets.UTF_8)))
        val wrap = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        wrap.init(Cipher.ENCRYPT_MODE, rsaKey())
        val wrapped = Base64.getEncoder().encodeToString(wrap.doFinal(key))
        return info to wrapped
    }

    private fun cosyHeaders(account: Account, wireBody: String): Map<String, String> {
        val machine = account.machineToken
        if (machine.isNullOrBlank()) {
            throw UpstreamException(400, "Qoder 国内版需要设备身份：请把本机产出的 machineToken 填进账号里")
        }
        val (info, wrapped) = userBlob(account)
        val payload = Base64.getEncoder().encodeToString(
            buildJsonObject {
                put("version", "v1")
                put("requestId", UUID.randomUUID().toString())
                put("info", info)
                put("cosyVersion", COSY_VERSION)
                put("ideVersion", "")
            }.toString().toByteArray(Charsets.UTF_8)
        )
        val ts = System.currentTimeMillis() / 1000
        val path = PATH.substringBefore("?")
        val sig = MessageDigest.getInstance("MD5")
            .digest("$payload\n$wrapped\n$ts\n$wireBody\n$path".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return mapOf(
            "Accept" to "text/event-stream",
            "Accept-Encoding" to "identity",
            "Content-Type" to "application/json",
            "Cache-Control" to "no-cache",
            "Authorization" to "Bearer COSY.$payload.$sig",
            "Cosy-Business-Product" to "app",
            "Cosy-Business-Type" to "agent",
            "Cosy-ClientType" to "10",
            "Cosy-Data-Policy" to "disagree",
            "Cosy-Date" to ts.toString(),
            "Cosy-Key" to wrapped,
            "Cosy-MachineId" to machine,
            "Cosy-MachineCode" to machine,
            "Cosy-MachineToken" to machine,
            "Cosy-MachineType" to (account.machineType ?: "5"),
            "Cosy-MachineOS" to "x86_64_linux",
            "Cosy-Scene" to "app",
            "Cosy-User" to account.uid,
            "Cosy-Version" to COSY_VERSION,
            "Login-Version" to "v2",
        )
    }

    // ---------------- 请求体 ----------------

    private fun modelConfig(key: String, display: String) = buildJsonObject {
        put("key", key)
        put("display_name", display)
        put("model", "")
        put("format", "openai")
        put("is_vl", false)
        put("is_reasoning", false)
        put("api_key", "")
        put("url", "")
        put("source", "system")
        put("max_input_tokens", 200000)
    }

    fun buildBody(
        key: String,
        display: String,
        system: String,
        messages: List<Pair<String, kotlinx.serialization.json.JsonArray>>,
        maxTokens: Int = 32000,
    ): String {
        val request = UUID.randomUUID().toString()
        val session = UUID.randomUUID().toString()
        val sys = buildJsonObject {
            put("type", "text")
            put("text", system)
        }
        val begin = System.currentTimeMillis()
        val list = buildJsonArray {
            for ((role, content) in messages) {
                add(
                    buildJsonObject {
                        put("role", role)
                        put("content", content)
                    }
                )
            }
        }
        return buildJsonObject {
            put("request_id", request)
            put("request_set_id", request)
            put("chat_record_id", request)
            put("session_id", session)
            putJsonObject("parameters") {
                put("enable_thinking", false)
                put("max_tokens", maxTokens)
            }
            putJsonObject("business") {
                put("product", "app")
                put("version", COSY_VERSION)
                put("type", "agent")
                put("id", request)
                put("name", "")
                put("begin_at", begin)
                put("stage", "start")
                put("model_key", key)
            }
            put("agent_id", "agent_common")
            put("task_id", "common")
            put("session_type", "app")
            put("model_config", modelConfig(key, display))
            putJsonArray("system") { add(sys) }
            putJsonArray("messages") {
                add(
                    buildJsonObject {
                        put("role", "system")
                        putJsonArray("content") { add(sys) }
                    }
                )
                addAll(list)
            }
        }.toString()
    }

    // ---------------- 对话 ----------------

    private fun httpError(code: Int, text: String): UpstreamException {
        val body = text.take(400)
        val fatal = code == 401 || code == 403
        return UpstreamException(code, "Qoder 上游 $code：$body", fatalAuth = fatal)
    }

    /**
     * 发一次对话，逐个回调上游的 OpenAI 风格分块 JSON。
     * 回调里给的是 `env.body` 解出来的那一层，即标准 chunk。
     */
    fun chat(
        account: Account,
        modelKey: String,
        system: String,
        messages: List<Pair<String, kotlinx.serialization.json.JsonArray>>,
        stream: Boolean,
        onChunk: (String) -> Unit,
        onUsage: (String) -> Unit = {},
    ) {
        val display = MODELS.firstOrNull { it.first == modelKey }?.second ?: modelKey
        val plain = buildBody(modelKey, display, system, messages)
        val wire = encodeBody(plain)
        val request = Request.Builder()
            .url(HOST + PATH)
            .post(wire.toRequestBody("application/json".toMediaType()))
        for ((k, v) in cosyHeaders(account, wire)) request.header(k, v)
        client.newCall(request.build()).execute().use { res ->
            if (!res.isSuccessful) throw httpError(res.code, res.body?.string().orEmpty())
            val source = res.body?.source() ?: throw UpstreamException(502, "Qoder 没有回包")
            while (true) {
                val line = source.readUtf8LineStrict() ?: break
                if (!line.startsWith("data:")) continue
                val payload = line.substring(5).trim()
                if (payload.isEmpty()) continue
                val env = runCatching { Json.parseToJsonElement(payload) as JsonObject }.getOrNull() ?: continue
                val status = (env["statusCodeValue"] as? JsonPrimitive)?.content?.toIntOrNull()
                val inner = (env["body"] as? JsonPrimitive)?.content ?: ""
                if (status != null && status != 200) throw UpstreamException(status, inner.ifEmpty { payload }.take(400))
                if (inner.trim() == "[DONE]") break
                if (inner.isBlank()) continue
                val chunk = runCatching { Json.parseToJsonElement(inner) as JsonObject }.getOrNull() ?: continue
                if (chunk["error"] != null) throw UpstreamException(502, inner.take(400))
                if (chunk["usage"] != null) runCatching { onUsage(inner) }
                onChunk(inner)
                if (!stream) {
                    val finish = chunk["choices"]?.toString()?.contains("\"finish_reason\":\"") == true &&
                        !chunk["choices"].toString().contains("\"finish_reason\":null")
                    if (finish) break
                }
            }
        }
    }

    /** 把一段 messages 拆成 Qoder 要的形状：system 单列，其余保留原样（含图片、文件块）。 */
    fun split(messages: List<Pair<String, kotlinx.serialization.json.JsonArray>>):
        Pair<String, List<Pair<String, kotlinx.serialization.json.JsonArray>>> {
        fun textOf(a: kotlinx.serialization.json.JsonArray): String =
            a.mapNotNull { part ->
                val o = part as? JsonObject ?: return@mapNotNull null
                fun field(k: String): String? =
                    (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
                if (field("type") == "text") field("text") else null
            }.joinToString("\n\n")
        val system = messages.filter { it.first == "system" || it.first == "developer" }
            .joinToString("\n\n") { textOf(it.second) }
        val rest = messages.filter { it.first != "system" && it.first != "developer" }
        return system to rest
    }
}
