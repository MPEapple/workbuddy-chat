package com.workbuddy.gateway.data

import kotlinx.serialization.Serializable

/**
 * 账号池里的一条 WorkBuddy 账号。
 *
 * 字段口径对齐 workbuddy2api 的 accounts.json：
 * uid / enterpriseId / auth.accessToken / auth.refreshToken / auth.expiresAt / auth.domain
 */
@Serializable
data class Account(
    val uid: String,
    val name: String = "",
    val enterpriseId: String = "",
    val accessToken: String = "",
    val refreshToken: String = "",
    val expiresAt: Long = 0L,
    val refreshExpiresAt: Long = 0L,
    val domain: String = "www.codebuddy.cn",
    val enabled: Boolean = true,
    val status: String = "unknown",
    val lastError: String = "",
    val lastUsedAt: Long = 0L,
    val requests: Long = 0L,
    val failures: Long = 0L,
    val platform: String = "",
    val deviceId: String = "",
    val machineToken: String = "",
    val machineType: String = "",
    val lastCheckinAt: Long = 0L,
    val checkinNote: String = "",
    val checkinCredits: String = "",
) {
    val intl: Boolean
        get() = domain.contains("workbuddy.ai") || domain.contains("codebuddy.ai")

    /** 上游 gateway 主机：国内 copilot.tencent.com，国际 workbuddy.ai */
    val backend: String
        get() = if (intl) "https://www.workbuddy.ai" else "https://copilot.tencent.com"

    /** 平台：没写就按 domain 推断，兼容老数据 */
    val plat: Platform
        get() = Platform.of(platform) ?: Platform.guess(domain)

    val displayName: String
        get() = name.ifBlank { uid }

    /** accessToken 是否还能直接用（留 60 秒余量） */
    fun tokenUsable(now: Long = System.currentTimeMillis()): Boolean =
        accessToken.isNotEmpty() && (expiresAt <= 0L || expiresAt - 60_000L > now)

    /** 没有任何可用凭据 */
    val dead: Boolean
        get() = accessToken.isEmpty() && refreshToken.isEmpty()
}

@Serializable
data class AccountBundle(
    val accounts: List<Account> = emptyList(),
)

/** 日志级别：请求量太大，只留在内存环里，不落盘 */
enum class LogLevel { INFO, WARN, ERROR }

data class LogEntry(
    val at: Long,
    val level: LogLevel,
    val text: String,
    val id: Long = at,
)

/** 实时计数，供首页显示 */
data class Stats(
    val requests: Long = 0L,
    val success: Long = 0L,
    val failed: Long = 0L,
    val active: Int = 0,
    val startedAt: Long = 0L,
)
