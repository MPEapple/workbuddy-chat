package com.workbuddy.chat.data

import android.content.Context
import com.tencent.mmkv.MMKV
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 设置存储，MMKV 落地。
 * 读写都是同步的，改完立刻生效，不需要协程等待。
 */
class SettingsStore(context: Context) {

    private val kv: MMKV = MMKV.mmkvWithID(ID, MMKV.SINGLE_PROCESS_MODE) ?: MMKV.defaultMMKV()

    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun read(): AppSettings = AppSettings(
        baseUrl = kv.decodeString(KEY_BASE_URL, AppSettings.DEFAULT_BASE_URL) ?: AppSettings.DEFAULT_BASE_URL,
        apiKey = kv.decodeString(KEY_API_KEY, "") ?: "",
        model = kv.decodeString(KEY_MODEL, "") ?: "",
        temperature = kv.decodeDouble(KEY_TEMPERATURE, 0.7),
        systemPrompt = kv.decodeString(KEY_SYSTEM_PROMPT, "") ?: "",
    )

    suspend fun save(settings: AppSettings) {
        val next = settings.copy(
            baseUrl = settings.baseUrl.trim(),
            apiKey = settings.apiKey.trim(),
            model = settings.model.trim(),
        )
        kv.encode(KEY_BASE_URL, next.baseUrl)
        kv.encode(KEY_API_KEY, next.apiKey)
        kv.encode(KEY_MODEL, next.model)
        kv.encode(KEY_TEMPERATURE, next.temperature)
        kv.encode(KEY_SYSTEM_PROMPT, next.systemPrompt)
        _settings.value = next
    }

    private companion object {
        const val ID = "workbuddy_settings"
        const val KEY_BASE_URL = "base_url"
        const val KEY_API_KEY = "api_key"
        const val KEY_MODEL = "model"
        const val KEY_TEMPERATURE = "temperature"
        const val KEY_SYSTEM_PROMPT = "system_prompt"
    }
}
