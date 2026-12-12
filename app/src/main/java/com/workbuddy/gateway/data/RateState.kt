package com.workbuddy.gateway.data

/** 账号级冷却（uid+model）与 6004 限频记录 */
data class Cooldown(
    val key: String,
    val uid: String,
    val model: String,
    val untilMs: Long,
    val reason: String,
)

data class RateLimitEntry(
    val model: String,
    val code: Int,
    val message: String,
    val resetAtMs: Long,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
)

/**
 * 风控状态机，口径对齐 workbuddy2api：
 *  - 账号级冷却 30 分钟（uid+model）
 *  - 6004 按模型记 resetAtMs
 *  - 11140 按 cn/global 分桶，阈值 max(2, 健康号//10)，30s 起 2 倍退避到 600s
 */
object RateState {

    private const val HOLD_MS = 30 * 60_000L
    private const val PAUSE_BASE_MS = 30_000L
    private const val PAUSE_MAX_MS = 600_000L
    private const val CALM_RESET_MS = 30 * 60_000L

    private val cooldowns = mutableMapOf<String, Cooldown>()
    private val rateLimits = mutableMapOf<String, RateLimitEntry>()
    private val buckets = mutableMapOf<String, MutableMap<String, Any>>()

    private fun bucket(realm: String): MutableMap<String, Any> {
        val key = if (realm == "global" || realm == "intl") "global" else "cn"
        return buckets.getOrPut(key) { mutableMapOf("hits" to mutableMapOf<String, Long>(), "holdUntil" to 0L, "streak" to 0) }
    }

    fun realmOf(account: Account): String = if (account.intl) "global" else "cn"

    @Synchronized
    fun isCooling(uid: String, model: String): Boolean {
        val key = "$uid|$model"
        val entry = cooldowns[key] ?: return false
        if (entry.untilMs <= System.currentTimeMillis()) {
            cooldowns.remove(key)
            return false
        }
        return true
    }

    @Synchronized
    fun coolDown(uid: String, model: String, reason: String) {
        val key = "$uid|$model"
        cooldowns[key] = Cooldown(key, uid, model, System.currentTimeMillis() + HOLD_MS, reason.take(80))
    }

    @Synchronized
    fun coolDowns(): List<Cooldown> {
        val now = System.currentTimeMillis()
        cooldowns.entries.removeAll { it.value.untilMs <= now }
        return cooldowns.values.toList()
    }

    @Synchronized
    fun noteRateLimit(model: String, message: String, resetAtMs: Long) {
        val now = System.currentTimeMillis()
        val existing = rateLimits[model]
        rateLimits[model] = RateLimitEntry(
            model = model,
            code = 6004,
            message = message.take(160),
            resetAtMs = if (resetAtMs > 0) resetAtMs else now + 60_000L,
            firstSeenMs = existing?.firstSeenMs ?: now,
            lastSeenMs = now,
        )
    }

    @Synchronized
    fun rateLimits(): List<RateLimitEntry> {
        val now = System.currentTimeMillis()
        rateLimits.entries.removeAll { it.value.resetAtMs + 600_000L < now }
        return rateLimits.values.toList()
    }

    /** 6004 是否还没到解除时间 */
    @Synchronized
    fun rateLimitedModel(model: String): RateLimitEntry? {
        val entry = rateLimits[model] ?: return null
        return if (entry.resetAtMs > System.currentTimeMillis()) entry else null
    }

    /** 11140：返回是否已经触发全池暂停 */
    @Synchronized
    fun onRestriction(uid: String, realm: String, healthyAccounts: Int): Boolean {
        val state = bucket(realm)
        val hits = state["hits"] as MutableMap<String, Long>
        val now = System.currentTimeMillis()
        val last = hits[uid]
        // 同一 uid 重复命中只更新时间，不增加计数
        if (last == null) {
            hits[uid] = now
        } else {
            hits[uid] = now
        }
        val threshold = maxOf(2, healthyAccounts / 10)
        if (hits.size < threshold) return false

        val holdUntil = state["holdUntil"] as Long
        if (holdUntil > now) return true

        val streak = (state["streak"] as Int) + 1
        val pause = minOf(PAUSE_MAX_MS, PAUSE_BASE_MS * (1L shl minOf(streak - 1, 4)))
        state["streak"] = streak
        state["holdUntil"] = now + pause
        state["lastTrigger"] = now
        return true
    }

    @Synchronized
    fun pausedRealms(): List<String> {
        val now = System.currentTimeMillis()
        return buckets.entries.filter { (it.value["holdUntil"] as? Long ?: 0L) > now }.map { it.key }
    }

    /** 所有域都暂停 → 全池闸 */
    @Synchronized
    fun fullyPaused(): Boolean = pausedRealms().size >= 2

    @Synchronized
    fun pausedUntil(realm: String): Long = bucket(realm)["holdUntil"] as Long

    @Synchronized
    fun clear() {
        cooldowns.clear()
        rateLimits.clear()
        buckets.clear()
    }
}
