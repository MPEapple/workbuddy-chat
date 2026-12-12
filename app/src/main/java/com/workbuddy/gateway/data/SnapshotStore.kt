package com.workbuddy.gateway.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 请求快照：最新在前，最多 200 条，只留摘要不存全文 */
object SnapshotStore {

    private const val CAPACITY = 200
    private val ring = ArrayDeque<JsonObject>(CAPACITY)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Synchronized
    fun add(path: String, bodyJson: String) {
        val body = runCatching { json.parseToJsonElement(bodyJson).let { it as? JsonObject } }.getOrNull()
        val model = body?.get("model")?.toString()?.trim('"') ?: ""
        val messages = body?.get("messages")?.toString() ?: ""
        val entry = buildJsonObject {
            put("ts", System.currentTimeMillis())
            put("at", java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.getDefault())
                .format(java.util.Date()))
            put("path", path)
            put("model", model)
            put("bytes", bodyJson.length)
            put("messages", countMessages(messages))
        }
        ring.addFirst(entry)
        while (ring.size > CAPACITY) ring.removeLast()
    }

    private fun countMessages(raw: String): Int {
        if (raw.isEmpty()) return 0
        return raw.split("\"role\"").size - 1
    }

    @Synchronized
    fun list(limit: Int): List<JsonObject> = ring.take(limit.coerceIn(1, 500))
}
