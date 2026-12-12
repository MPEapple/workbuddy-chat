package com.workbuddy.gateway

import android.content.Context
import com.workbuddy.gateway.data.Account
import com.workbuddy.gateway.data.AccountStore
import com.workbuddy.gateway.data.GwSettings
import com.workbuddy.gateway.data.GwSettingsStore
import com.workbuddy.gateway.data.LogStore
import com.workbuddy.gateway.data.ModelCatalog
import com.workbuddy.gateway.data.RateState
import com.workbuddy.gateway.data.RouteMode
import com.workbuddy.gateway.data.StatsStore
import com.workbuddy.gateway.net.Upstream
import com.workbuddy.gateway.net.UpstreamException
import com.workbuddy.gateway.server.GwServer
import com.workbuddy.gateway.server.Router
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketException

/**
 * 进程内单例：持有账号池、配置、HTTP 服务。
 * UI 直接读这里的 StateFlow，网关线程也走这里，避免两边状态不一致。
 */
object Gw {

    private lateinit var appContext: Context

    val accounts: AccountStore by lazy { AccountStore(appContext) }
    val settings: GwSettingsStore by lazy { GwSettingsStore(appContext) }

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _bindError = MutableStateFlow<String?>(null)
    val bindError: StateFlow<String?> = _bindError.asStateFlow()

    private val _port = MutableStateFlow(GwSettings.DEFAULT_PORT)
    val port: StateFlow<Int> = _port.asStateFlow()

    private var server: GwServer? = null
    private var cursor = 0

    fun init(context: Context) {
        appContext = context.applicationContext
        _port.value = settings.current().port
    }

    /** 启动失败会返回原因，成功返回 null */
    @Synchronized
    fun start(): String? {
        if (_running.value) return null
        val current = settings.current()
        return try {
            val instance = GwServer(current.port) { request -> Router.handle(request) }
            instance.start()
            server = instance
            _port.value = current.port
            _bindError.value = null
            _running.value = true
            StatsStore.started()
            LogStore.info("网关已启动：0.0.0.0:${current.port}")
            null
        } catch (e: Exception) {
            val message = e.message ?: "端口被占用"
            _bindError.value = message
            LogStore.error("启动失败：$message")
            message
        }
    }

    @Synchronized
    fun stop() {
        server?.stop()
        server = null
        if (_running.value) {
            LogStore.info("网关已停止")
        }
        _running.value = false
        StatsStore.stopped()
    }

    /** 按路由策略给出候选账号顺序，口径对齐 workbuddy2api 的四种策略 */
    fun candidates(model: String = "auto", wantAccount: String? = null, wantStrategy: String? = null): List<Account> {
        val healthy = accounts.snapshot().filter { it.enabled && !it.dead && ModelCatalog.hasChat(it.plat) && ModelCatalog.supports(it.plat, model) }
        if (healthy.isEmpty()) return emptyList()

        // 11140 全池闸：只有所有域都暂停才彻底拒绝，单域暂停只跳过该域
        val paused = RateState.pausedRealms()
        if (paused.size >= 2) return emptyList()
        val pool = healthy.filter { RateState.realmOf(it) !in paused }
            .filterNot { RateState.isCooling(it.uid, model) }
        if (pool.isEmpty()) return emptyList()

        // 请求头指定账号：uid 精确匹配优先，其次 nickname 唯一匹配
        val pinned = wantAccount?.trim()?.takeIf { it.isNotEmpty() }?.let { wanted ->
            pool.firstOrNull { it.uid == wanted }
                ?: pool.filter { it.displayName == wanted }.takeIf { it.size == 1 }?.first()
        }
        if (pinned != null) {
            return listOf(pinned) + pool.filterNot { it.uid == pinned.uid }
        }

        val mode = when ((wantStrategy ?: "").lowercase()) {
            "round_robin", "roundrobin" -> RouteMode.ROUND_ROBIN
            "failover" -> RouteMode.FAILOVER
            "expire_priority" -> RouteMode.EXPIRE_PRIORITY
            "direct", "off" -> RouteMode.DIRECT
            else -> settings.current().routeMode
        }

        return when (mode) {
            RouteMode.DIRECT -> listOf(pool.first()) 
            RouteMode.FAILOVER -> pool.sortedByDescending { it.lastUsedAt }
            RouteMode.EXPIRE_PRIORITY -> pool.sortedBy { if (it.expiresAt <= 0L) Long.MAX_VALUE else it.expiresAt }
            RouteMode.ROUND_ROBIN -> {
                cursor += 1
                val start = cursor % pool.size
                pool.drop(start) + pool.take(start)
            }
        }
    }

    /** token 过期就先刷新；刷新失败抛出，让路由换下一个账号 */
    fun ensureToken(account: Account): Account {
        if (account.tokenUsable()) return account
        val refreshed = Upstream.refresh(account)
        accounts.upsert(refreshed)
        LogStore.info("账号 ${account.displayName} token 已刷新")
        return refreshed
    }

    fun markUsed(account: Account, ok: Boolean, error: String = "") {
        accounts.update(account.uid) {
            it.copy(
                lastUsedAt = System.currentTimeMillis(),
                requests = it.requests + 1,
                failures = if (ok) it.failures else it.failures + 1,
                status = if (ok) "ok" else if (it.status == "unknown") "error" else it.status,
                lastError = if (ok) "" else error.take(120),
            )
        }
    }

    fun markAuthDead(account: Account, reason: String) {
        accounts.update(account.uid) {
            it.copy(status = "expired", lastError = reason.take(120), accessToken = "")
        }
        LogStore.warn("账号 ${account.displayName} 凭据失效：${reason.take(80)}")
    }

    fun markAlive(account: Account) {
        accounts.update(account.uid) { it.copy(status = "ok", lastError = "") }
    }

    /** 本机可用地址，给客户端填 base_url 用 */
    fun localAddresses(): List<String> {
        val current = settings.current()
        val list = mutableListOf("127.0.0.1:${current.port}")
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return list
            for (network in interfaces) {
                if (!network.isUp || network.isLoopback) continue
                for (address in network.inetAddresses) {
                    if (address is Inet4Address && !address.isLoopbackAddress) {
                        list.add("${address.hostAddress}:${current.port}")
                    }
                }
            }
        } catch (ignored: SocketException) {
            // 取不到就只给回环
        }
        return list
    }

    fun isAuthFailure(error: Throwable): Boolean =
        error is UpstreamException && error.fatalAuth
}
