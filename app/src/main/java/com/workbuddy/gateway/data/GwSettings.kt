package com.workbuddy.gateway.data

import android.content.Context
import com.tencent.mmkv.MMKV
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 路由策略 */
enum class RouteMode {
    /** 轮询，均摊额度（round_robin） */
    ROUND_ROBIN,

    /** 只用主号，失败才换（failover） */
    FAILOVER,

    /** 优先用快过期的号（expire_priority） */
    EXPIRE_PRIORITY,

    /** 只用当前活跃账号（direct / off） */
    DIRECT;

    val label: String
        get() = when (this) {
            ROUND_ROBIN -> "轮询"
            FAILOVER -> "失败切换"
            EXPIRE_PRIORITY -> "临期优先"
            DIRECT -> "固定单号"
        }
}

data class GwSettings(
    val port: Int = DEFAULT_PORT,
    val localKey: String = "",
    val routeMode: RouteMode = RouteMode.ROUND_ROBIN,
    val autoStart: Boolean = false,
    val defaultModel: String = "auto",
    val allowLan: Boolean = true,
    val autoCheckin: Boolean = true,
    val checkinHour: Int = 9,
    val checkinMinute: Int = 5,
) {
    companion object {
        const val DEFAULT_PORT = 8787
    }
}

class GwSettingsStore(context: Context) {

    private val kv: MMKV = MMKV.mmkvWithID(ID, MMKV.SINGLE_PROCESS_MODE) ?: MMKV.defaultMMKV()

    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<GwSettings> = _settings.asStateFlow()

    private fun read(): GwSettings = GwSettings(
        port = kv.decodeInt(KEY_PORT, GwSettings.DEFAULT_PORT),
        localKey = kv.decodeString(KEY_KEY, "") ?: "",
        routeMode = runCatching {
            RouteMode.valueOf(kv.decodeString(KEY_ROUTE, RouteMode.ROUND_ROBIN.name) ?: RouteMode.ROUND_ROBIN.name)
        }.getOrDefault(RouteMode.ROUND_ROBIN),
        autoStart = kv.decodeBool(KEY_AUTOSTART, false),
        defaultModel = kv.decodeString(KEY_MODEL, "auto") ?: "auto",
        allowLan = kv.decodeBool(KEY_LAN, true),
        autoCheckin = kv.decodeBool(KEY_CHECKIN, true),
        checkinHour = kv.decodeInt(KEY_CHECKIN_H, 9),
        checkinMinute = kv.decodeInt(KEY_CHECKIN_M, 5),
    )

    fun current(): GwSettings = _settings.value

    fun save(settings: GwSettings) {
        kv.encode(KEY_PORT, settings.port)
        kv.encode(KEY_KEY, settings.localKey.trim())
        kv.encode(KEY_ROUTE, settings.routeMode.name)
        kv.encode(KEY_AUTOSTART, settings.autoStart)
        kv.encode(KEY_MODEL, settings.defaultModel.trim())
        kv.encode(KEY_LAN, settings.allowLan)
        kv.encode(KEY_CHECKIN, settings.autoCheckin)
        kv.encode(KEY_CHECKIN_H, settings.checkinHour)
        kv.encode(KEY_CHECKIN_M, settings.checkinMinute)
        _settings.value = settings.copy(localKey = settings.localKey.trim())
    }

    private companion object {
        const val ID = "workbuddy_gateway"
        const val KEY_PORT = "port"
        const val KEY_KEY = "local_key"
        const val KEY_ROUTE = "route_mode"
        const val KEY_AUTOSTART = "auto_start"
        const val KEY_MODEL = "default_model"
        const val KEY_LAN = "allow_lan"
        const val KEY_CHECKIN = "auto_checkin"
        const val KEY_CHECKIN_H = "checkin_hour"
        const val KEY_CHECKIN_M = "checkin_minute"
    }
}
