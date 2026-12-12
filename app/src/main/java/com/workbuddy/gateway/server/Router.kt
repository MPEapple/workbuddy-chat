package com.workbuddy.gateway.server

import com.workbuddy.gateway.Gw
import com.workbuddy.gateway.data.LogStore
import com.workbuddy.gateway.data.ModelCatalog
import com.workbuddy.gateway.data.StatsStore
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** 路由表。鉴权口径与 workbuddy2api 一致：配置了 key 才校验，未配置则开放。 */
object Router {

    fun handle(request: HttpRequest): GwResponse {
        if (request.method == "OPTIONS") return GwResponse.Empty
        return when (request.path) {
            "/", "/health" -> GwResponse.Json(200, health())
            "/stats" -> GwResponse.Json(200, stats())
            "/v1/models", "/models" -> auth(request) { GwResponse.Json(200, models()) }
            "/v1/chat/completions", "/chat/completions" -> auth(request) { ChatRoute.completions(request) }
            "/v1/messages", "/messages" -> auth(request) { ChatRoute.messages(request) }
            "/v1/responses", "/responses" -> auth(request) { ChatRoute.responses(request) }
            "/api/usage_summary" -> auth(request) { AdminRoute.usage(request) }
            "/api/rate_limit" -> auth(request) { AdminRoute.rateLimit() }
            "/api/snapshots" -> auth(request) { AdminRoute.snapshots(request) }
            "/api/desensitize_check" -> auth(request) { AdminRoute.desensitize(request) }
            "/api/checkin/status" -> auth(request) { AdminRoute.checkinStatus(request) }
            "/api/checkin/claim" -> auth(request) { AdminRoute.checkinClaim(request) }
            else -> GwResponse.Json(404, errorBody("未知路径 ${request.path}"))
        }
    }

    private fun auth(request: HttpRequest, block: () -> GwResponse): GwResponse {
        val key = Gw.settings.current().localKey
        if (key.isBlank()) return block()
        val bearer = request.header("authorization")
            ?.removePrefix("Bearer ")
            ?.removePrefix("bearer ")
            ?.trim()
        val header = request.header("x-api-key")?.trim()
        return if (bearer == key || header == key) block() else unauthorized()
    }

    private fun unauthorized(): GwResponse = GwResponse.Json(
        401,
        buildJsonObject {
            putJsonObject("error") {
                put("message", "invalid api key")
                put("type", "auth_error")
            }
        }.toString(),
    )

    private fun health(): String {
        val pool = Gw.accounts.snapshot()
        return buildJsonObject {
            put("status", "ok")
            put("authenticated", pool.any { it.enabled && !it.dead })
            put("service", "workbuddy-gateway")
            put("running", Gw.running.value)
            put("port", Gw.port.value)
            put("accounts", pool.size)
            put("accounts_ready", pool.count { it.enabled && !it.dead })
            put("version", "1.0.0")
        }.toString()
    }

    private fun stats(): String {
        val s = StatsStore.stats.value
        return buildJsonObject {
            put("requests", s.requests)
            put("success", s.success)
            put("failed", s.failed)
            put("active", s.active)
            put("uptime_ms", if (s.startedAt == 0L) 0L else System.currentTimeMillis() - s.startedAt)
        }.toString()
    }

    /** 模型列表：正式名 + availability + context_length，别名行不上报 */
    private fun models(): String = buildJsonObject {
        put("object", "list")
        putJsonArray("data") {
            ModelCatalog.officialModels().forEach { name ->
                add(
                    buildJsonObject {
                        put("id", name)
                        put("object", "model")
                        put("created", 1_700_000_000)
                        put("owned_by", "codebuddy")
                        put("availability", "available")
                        ModelCatalog.contextLength(name)?.let { put("context_length", it) }
                    }
                )
            }
        }
    }.toString()

    private fun errorBody(message: String): String = buildJsonObject {
        putJsonObject("error") {
            put("message", message)
            put("type", "gateway_error")
        }
    }.toString()

    fun logRequest(path: String) {
        LogStore.info("$path ← 请求")
    }

    private fun unusedPrimitive(): JsonPrimitive = JsonPrimitive("")
}
