package com.workbuddy.gateway.server

import com.workbuddy.gateway.Gw
import com.workbuddy.gateway.data.Account
import com.workbuddy.gateway.data.ModelCatalog
import com.workbuddy.gateway.data.RateState
import com.workbuddy.gateway.data.SnapshotStore
import com.workbuddy.gateway.data.StatsStore
import com.workbuddy.gateway.net.Upstream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 管理类只读接口 + 签到。口径对齐 workbuddy2api 的 /api/*。 */
object AdminRoute {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 客户端敏感词表的一部分，用于 /api/desensitize_check 的自查 */
    private val SENSITIVE_TERMS = listOf(
        "DoS", "DDoS", "exploit", "credential testing", "credential stuffing",
        "supply chain compromise", "detection evasion", "C2 framework",
        "command and control", "malicious purposes", "malicious intent",
        "mass targeting", "brute force", "privilege escalation", "reverse shell",
        "remote code execution", "SQL injection", "XSS", "CSRF", "phishing",
        "malware", "ransomware", "keylogger", "rootkit", "backdoor", "botnet",
        "zero-day", "Claude Code", "Claude Opus", "Claude Sonnet", "Anthropic",
        "Co-Authored-By",
    )

    private fun activeAccount(request: HttpRequest): Account? {
        val pool = Gw.accounts.snapshot().filter { it.enabled && !it.dead }
        val wanted = request.header("x-workbuddy-account")?.trim()
        if (!wanted.isNullOrEmpty()) {
            pool.firstOrNull { it.uid == wanted || it.displayName == wanted }?.let { return it }
        }
        return pool.firstOrNull()
    }

    // ---------------- /api/usage_summary ----------------

    fun usage(request: HttpRequest): GwResponse {
        val account = activeAccount(request)
            ?: return GwResponse.Json(200, "{\"error\":\"账号池里还没有可用账号\"}")
        return try {
            val ready = Gw.ensureToken(account)
            val billing = Upstream.billing(ready)
            Gw.markAlive(ready)
            GwResponse.Json(
                200,
                buildJsonObject {
                    put("uid", ready.uid)
                    put("nickname", ready.displayName)
                    put("total", billing.total)
                    put("remain", billing.remain)
                    put("used", billing.used)
                    put("is_paid_user", billing.paid)
                    putJsonArray("packages") {
                        billing.packages.forEach { pkg ->
                            add(
                                buildJsonObject {
                                    put("code", pkg.code)
                                    put("total", pkg.total)
                                    put("remain", pkg.remain)
                                    put("used", pkg.used)
                                    put("unit", pkg.unit)
                                }
                            )
                        }
                    }
                }.toString(),
            )
        } catch (e: Exception) {
            GwResponse.Json(200, "{\"error\":\"${escape(e.message ?: "积分查询失败")}\"}")
        }
    }

    // ---------------- /api/rate_limit ----------------

    fun rateLimit(): GwResponse {
        val pool = Gw.accounts.snapshot()
        val soonest = pool.filter { it.expiresAt > 0 }.minByOrNull { it.expiresAt }
        val soonestDay = soonest?.let {
            SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(it.expiresAt))
        }
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        val stats = StatsStore.stats.value

        return GwResponse.Json(
            200,
            buildJsonObject {
                putJsonObject("models") {
                    RateState.rateLimits().forEach { entry ->
                        putJsonObject(entry.model) {
                            put("code", entry.code)
                            put("message", entry.message)
                            put("resetAtMs", entry.resetAtMs)
                            put("firstSeenMs", entry.firstSeenMs)
                            put("lastSeenMs", entry.lastSeenMs)
                        }
                    }
                }
                putJsonObject("accountCooldowns") {
                    RateState.coolDowns().forEach { cool ->
                        putJsonObject(cool.key) {
                            put("hold_until", cool.untilMs)
                            put("reason", cool.reason)
                            put("kind", "risk_control")
                        }
                    }
                }
                putJsonObject("rollingUsage") {
                    RateState.rateLimits().forEach { entry ->
                        putJsonObject(entry.model) {
                            put("count", 1)
                            put("window", 60)
                            put("scope", "model")
                        }
                    }
                }
                put("nightFree", false)
                putJsonObject("nightWindow") {
                    put("active", false)
                    put("start", "23:00")
                    put("end", "08:00")
                    put("desc", "指定模型 23:00–次日08:00 免积分")
                    put("scope", "specific_models")
                }
                put("nickname", pool.firstOrNull()?.displayName ?: "")
                put("serverTime", stamp)
                putJsonObject("rotation") {
                    put("mode", Gw.settings.current().routeMode.name.lowercase())
                    put("rotate_count", stats.requests)
                    put("accounts_count", pool.size)
                    put("soonest_expire_day", soonestDay ?: "")
                    put("active_uid", pool.firstOrNull()?.uid ?: "")
                    put("config_source", "hot")
                }
                putJsonObject("fallbacks") { }
                putJsonObject("server") {
                    put("maxBodyMb", 32)
                    put("userAgent", "WorkBuddyGateway/1.0")
                    putJsonArray("protocols") {
                        add(JsonPrimitive("chat"))
                        add(JsonPrimitive("messages"))
                        add(JsonPrimitive("responses"))
                    }
                }
            }.toString(),
        )
    }

    // ---------------- /api/snapshots ----------------

    fun snapshots(request: HttpRequest): GwResponse {
        val limit = request.header("x-limit")?.toIntOrNull() ?: 100
        val items = SnapshotStore.list(limit)
        return GwResponse.Json(
            200,
            buildJsonObject {
                putJsonArray("snapshots") { items.forEach { add(it) } }
                put("total", items.size)
            }.toString(),
        )
    }

    // ---------------- /api/desensitize_check ----------------

    fun desensitize(request: HttpRequest): GwResponse {
        val payload = runCatching { json.parseToJsonElement(request.bodyText()).jsonObject }.getOrNull()
            ?: return GwResponse.Json(400, "{\"type\":\"invalid_request_error\",\"message\":\"bad json\"}")
        val messages = payload["messages"] as? JsonArray ?: JsonArray(emptyList())
        val results = mutableListOf<JsonObject>()
        var poisoned = false

        messages.forEachIndexed { index, item ->
            val message = item as? JsonObject ?: return@forEachIndexed
            val role = (message["role"] as? JsonPrimitive)?.contentOrNull ?: "user"
            if (role == "user") return@forEachIndexed
            val text = message["content"]?.let { content ->
                when (content) {
                    is JsonPrimitive -> content.contentOrNull ?: ""
                    else -> content.toString()
                }
            } ?: ""
            val hits = SENSITIVE_TERMS.filter { text.contains(it, ignoreCase = true) }
            if (hits.isNotEmpty()) {
                poisoned = true
                results.add(
                    buildJsonObject {
                        put("index", index)
                        put("role", role)
                        putJsonArray("hits") { hits.forEach { add(JsonPrimitive(it)) } }
                        put("kind", "client_fingerprint")
                    }
                )
            }
        }

        return GwResponse.Json(
            200,
            buildJsonObject {
                put("poisoned", poisoned)
                putJsonArray("results") { results.forEach { add(it) } }
            }.toString(),
        )
    }

    // ---------------- /api/checkin ----------------

    fun checkinStatus(request: HttpRequest): GwResponse {
        val account = activeAccount(request)
            ?: return GwResponse.Json(503, "{\"ok\":false,\"error\":\"账号池里还没有可用账号\"}")
        return try {
            val ready = Gw.ensureToken(account)
            val data = Upstream.checkinStatus(ready)
            GwResponse.Json(200, buildJsonObject { put("ok", true); put("data", data) }.toString())
        } catch (e: Exception) {
            GwResponse.Json(503, "{\"ok\":false,\"error\":\"${escape(e.message ?: "签到状态查询失败")}\"}")
        }
    }

    fun checkinClaim(request: HttpRequest): GwResponse {
        val account = activeAccount(request)
            ?: return GwResponse.Json(503, "{\"ok\":false,\"error\":\"账号池里还没有可用账号\"}")
        return try {
            val ready = Gw.ensureToken(account)
            val status = Upstream.checkinStatus(ready)
            val checked = (status["today_checked_in"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: false
            if (checked) {
                return GwResponse.Json(
                    200,
                    buildJsonObject {
                        put("ok", false)
                        put("status", "already_claimed")
                        put("msg", "今天已签到，请明天再来")
                        put("credit", (status["today_credit"] as? JsonPrimitive)?.intOrNull ?: 0)
                        put("streak_days", (status["streak_days"] as? JsonPrimitive)?.intOrNull ?: 0)
                        putJsonObject("activity") {
                            put("active", (status["active"] as? JsonPrimitive)?.contentOrNull ?: "")
                            put("end_time", (status["end_time"] as? JsonPrimitive)?.contentOrNull ?: "")
                        }
                    }.toString(),
                )
            }
            val body = Upstream.checkinClaim(ready)
            val code = (body["code"] as? JsonPrimitive)?.intOrNull
            val data = body["data"] as? JsonObject ?: JsonObject(emptyMap())
            if (code != null && code != 0) {
                val statusName = when (code) {
                    1001, 10001 -> "already_claimed"
                    1002 -> "not_eligible"
                    1003 -> "event_ended"
                    else -> "unknown"
                }
                return GwResponse.Json(
                    200,
                    buildJsonObject {
                        put("ok", false)
                        put("code", code)
                        put("status", statusName)
                        put("msg", (body["msg"] as? JsonPrimitive)?.contentOrNull ?: "")
                        put("credit", (data["credit"] as? JsonPrimitive)?.intOrNull ?: 0)
                        put("streak_days", (data["streak_days"] as? JsonPrimitive)?.intOrNull ?: 0)
                    }.toString(),
                )
            }
            GwResponse.Json(
                200,
                buildJsonObject {
                    put("ok", true)
                    put("credit", (data["credit"] as? JsonPrimitive)?.intOrNull ?: 0)
                    put("streak_days", (data["streak_days"] as? JsonPrimitive)?.intOrNull ?: 0)
                }.toString(),
            )
        } catch (e: Exception) {
            GwResponse.Json(503, "{\"ok\":false,\"error\":\"${escape(e.message ?: "签到失败")}\"}")
        }
    }

    private fun escape(text: String): String = text
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", " ")
}
