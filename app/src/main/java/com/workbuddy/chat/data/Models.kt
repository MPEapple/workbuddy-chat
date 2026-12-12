package com.workbuddy.chat.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** 一条对话消息（只保留 WorkBuddy2API 需要的 role/content，另存本地展示用的思考内容） */
@Serializable
data class ChatMessage(
    val role: String,
    val content: String,
    val reasoning: String = "",
    val error: Boolean = false,
)

/** 本地会话 */
@Serializable
data class Conversation(
    val id: String,
    val title: String,
    val messages: List<ChatMessage> = emptyList(),
    val updatedAt: Long = 0L,
    val model: String = "",
)

@Serializable
data class ConversationBundle(
    val conversations: List<Conversation> = emptyList(),
)

@Serializable
data class ModelListResponse(
    val data: List<ModelItem> = emptyList(),
)

@Serializable
data class ModelItem(
    val id: String,
    @SerialName("owned_by") val ownedBy: String? = null,
)

/** 应用设置 */
data class AppSettings(
    val baseUrl: String = DEFAULT_BASE_URL,
    val apiKey: String = "",
    val model: String = "",
    val temperature: Double = 0.7,
    val systemPrompt: String = "",
) {
    companion object {
        /** 模拟器访问宿主机；真机请改成你的服务器地址，如 http://192.168.1.10:8787 */
        const val DEFAULT_BASE_URL = "http://10.0.2.2:8787"
    }
}

enum class StreamKind { CONTENT, THINKING }

data class StreamEvent(val kind: StreamKind, val text: String)
