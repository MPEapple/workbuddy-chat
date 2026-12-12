package com.workbuddy.chat

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.workbuddy.chat.data.AppSettings
import com.workbuddy.chat.data.ChatMessage
import com.workbuddy.chat.data.Conversation
import com.workbuddy.chat.data.ConversationStore
import com.workbuddy.chat.data.SettingsStore
import com.workbuddy.chat.data.StreamEvent
import com.workbuddy.chat.data.StreamKind
import com.workbuddy.chat.data.WbApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

class ChatViewModel(app: Application) : AndroidViewModel(app) {

    private val settingsStore = SettingsStore(app)
    private val conversationStore = ConversationStore(app)
    private val api = WbApi()

    val settings: StateFlow<AppSettings> = settingsStore.settings

    private val _conversations = MutableStateFlow<List<Conversation>>(emptyList())
    val conversations: StateFlow<List<Conversation>> = _conversations.asStateFlow()

    private val _activeId = MutableStateFlow<String?>(null)
    val activeId: StateFlow<String?> = _activeId.asStateFlow()

    private val _streaming = MutableStateFlow(false)
    val streaming: StateFlow<Boolean> = _streaming.asStateFlow()

    private val _models = MutableStateFlow<List<String>>(emptyList())
    val models: StateFlow<List<String>> = _models.asStateFlow()

    private val _loadingModels = MutableStateFlow(false)
    val loadingModels: StateFlow<Boolean> = _loadingModels.asStateFlow()

    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    private var streamJob: Job? = null

    init {
        viewModelScope.launch {
            val loaded = conversationStore.load().sortedByDescending { it.updatedAt }
            _conversations.value = loaded
            _activeId.value = loaded.firstOrNull()?.id
            // 首次进入自动拉一次模型列表
            if (settings.value.apiKey.isNotBlank()) refreshModels(silent = true)
        }
    }

    fun activeConversation(): Conversation? =
        _conversations.value.firstOrNull { it.id == _activeId.value }

    fun selectConversation(id: String?) {
        if (_streaming.value) stop()
        _activeId.value = id
    }

    fun newConversation() {
        if (_streaming.value) stop()
        _activeId.value = null
    }

    fun deleteConversation(id: String) {
        _conversations.value = _conversations.value.filterNot { it.id == id }
        if (_activeId.value == id) _activeId.value = _conversations.value.firstOrNull()?.id
        persist()
    }

    fun consumeNotice() {
        _notice.value = null
    }

    fun saveSettings(newSettings: AppSettings) {
        viewModelScope.launch {
            settingsStore.save(newSettings)
            _notice.value = "设置已保存"
            if (newSettings.apiKey.isNotBlank()) refreshModels(silent = true)
        }
    }

    fun refreshModels(silent: Boolean = false) {
        val s = settings.value
        if (s.apiKey.isBlank()) {
            if (!silent) _notice.value = "请先填写 API Key"
            return
        }
        viewModelScope.launch {
            _loadingModels.value = true
            try {
                val list = api.listModels(s.baseUrl, s.apiKey)
                _models.value = list
                when {
                    list.isEmpty() && !silent -> _notice.value = "网关可用，但账号池里还没有可用模型（先在上游扫码登录账号）"
                    !silent -> _notice.value = "已获取 ${list.size} 个模型"
                }
                if (settings.value.model.isBlank() && list.isNotEmpty()) {
                    settingsStore.save(settings.value.copy(model = list.first()))
                }
            } catch (e: Exception) {
                if (!silent) _notice.value = e.message ?: "获取模型失败"
            } finally {
                _loadingModels.value = false
            }
        }
    }

    fun send(text: String) {
        val content = text.trim()
        if (content.isEmpty() || _streaming.value) return

        val s = settings.value
        if (s.apiKey.isBlank()) {
            _notice.value = "请先在「设置」里填写 API Key"
            return
        }
        if (s.model.isBlank()) {
            _notice.value = "请先在「设置」里选择模型"
            return
        }

        val existing = activeConversation()
        val now = System.currentTimeMillis()
        val conversationId = existing?.id ?: UUID.randomUUID().toString()
        val history = existing?.messages.orEmpty()

        val outgoing = history + ChatMessage(role = "user", content = content)
        var conversation = Conversation(
            id = conversationId,
            title = if (history.isEmpty()) content.take(24) else existing?.title.orEmpty(),
            messages = outgoing + ChatMessage(role = "assistant", content = ""),
            updatedAt = now,
            model = s.model,
        )
        upsert(conversation, moveToTop = history.isEmpty())
        _activeId.value = conversationId
        _streaming.value = true

        val assistantIndex = conversation.messages.lastIndex
        streamJob = viewModelScope.launch {
            try {
                api.chatStream(
                    baseUrl = s.baseUrl,
                    apiKey = s.apiKey,
                    model = s.model,
                    messages = outgoing,
                    temperature = if (s.temperature in 0.0..2.0) s.temperature else null,
                    systemPrompt = s.systemPrompt,
                ).collect { event ->
                    conversation = appendDelta(conversationId, assistantIndex, event) ?: conversation
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                conversation = markError(conversationId, assistantIndex, e.message ?: "请求失败") ?: conversation
            } finally {
                _streaming.value = false
                persist()
            }
        }
    }

    fun stop() {
        streamJob?.cancel()
        streamJob = null
        _streaming.value = false
        persist()
    }

    fun retryLast() {
        val conversation = activeConversation() ?: return
        val lastUser = conversation.messages.lastOrNull { it.role == "user" } ?: return
        // 去掉最后一条助手回复，重新发
        val trimmed = conversation.copy(
            messages = conversation.messages.dropLastWhile { it.role == "assistant" },
        )
        upsert(trimmed, moveToTop = false)
        send(lastUser.content)
    }

    // ---- 内部状态维护 ----

    private fun upsert(conversation: Conversation, moveToTop: Boolean) {
        val list = _conversations.value.toMutableList()
        val index = list.indexOfFirst { it.id == conversation.id }
        if (index >= 0) {
            list[index] = conversation
            if (moveToTop) {
                list.removeAt(index)
                list.add(0, conversation)
            }
        } else {
            if (moveToTop || list.isEmpty()) list.add(0, conversation) else list.add(0, conversation)
        }
        _conversations.value = list
    }

    private fun appendDelta(conversationId: String, index: Int, event: StreamEvent): Conversation? {
        val list = _conversations.value.toMutableList()
        val position = list.indexOfFirst { it.id == conversationId }
        if (position < 0) return null

        val conversation = list[position]
        val messages = conversation.messages.toMutableList()
        if (index !in messages.indices) return null

        val message = messages[index]
        messages[index] = when (event.kind) {
            StreamKind.CONTENT -> message.copy(content = message.content + event.text)
            StreamKind.THINKING -> message.copy(reasoning = message.reasoning + event.text)
        }
        val updated = conversation.copy(messages = messages, updatedAt = System.currentTimeMillis())
        list[position] = updated
        _conversations.value = list
        return updated
    }

    private fun markError(conversationId: String, index: Int, message: String): Conversation? {
        val list = _conversations.value.toMutableList()
        val position = list.indexOfFirst { it.id == conversationId }
        if (position < 0) return null

        val conversation = list[position]
        val messages = conversation.messages.toMutableList()
        if (index !in messages.indices) return null

        val current = messages[index]
        messages[index] = current.copy(
            content = if (current.content.isBlank()) message else current.content,
            error = true,
        )
        val updated = conversation.copy(messages = messages, updatedAt = System.currentTimeMillis())
        list[position] = updated
        _conversations.value = list
        return updated
    }

    private fun persist() {
        viewModelScope.launch { conversationStore.save(_conversations.value) }
    }
}
