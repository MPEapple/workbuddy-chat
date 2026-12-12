package com.workbuddy.chat.data

import android.content.Context
import com.tencent.mmkv.MMKV
import kotlinx.serialization.json.Json

/**
 * 会话存储：整个会话列表序列化成一个字符串放进 MMKV。
 * 省掉数据库和文件 IO，几万条消息也能一次读完。
 */
class ConversationStore(context: Context) {

    private val kv: MMKV = MMKV.mmkvWithID(ID, MMKV.SINGLE_PROCESS_MODE) ?: MMKV.defaultMMKV()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun load(): List<Conversation> {
        val raw = kv.decodeString(KEY_CONVERSATIONS, null) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            json.decodeFromString(ConversationBundle.serializer(), raw).conversations
        }.getOrDefault(emptyList())
    }

    suspend fun save(conversations: List<Conversation>) {
        // 只留最近 100 个会话，避免单条 KV 无限膨胀
        val trimmed = conversations.sortedByDescending { it.updatedAt }.take(100)
        val payload = json.encodeToString(ConversationBundle.serializer(), ConversationBundle(trimmed))
        kv.encode(KEY_CONVERSATIONS, payload)
    }

    private companion object {
        const val ID = "workbuddy_data"
        const val KEY_CONVERSATIONS = "conversations"
    }
}
