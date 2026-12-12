package com.workbuddy.gateway.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 内存日志环，最近 300 条。网关跑起来之后每来一个请求都会往里写。 */
object LogStore {

    private const val CAPACITY = 300
    private var seq = 0L
    private val ring = ArrayDeque<LogEntry>(CAPACITY)

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    @Synchronized
    fun add(level: LogLevel, text: String) {
        seq += 1
        ring.addLast(LogEntry(System.currentTimeMillis(), level, text, seq))
        while (ring.size > CAPACITY) ring.removeFirst()
        _logs.value = ring.toList()
    }

    fun info(text: String) = add(LogLevel.INFO, text)
    fun warn(text: String) = add(LogLevel.WARN, text)
    fun error(text: String) = add(LogLevel.ERROR, text)

    @Synchronized
    fun clear() {
        ring.clear()
        _logs.value = emptyList()
    }
}

/** 运行期计数，重启归零。 */
object StatsStore {

    private val _stats = MutableStateFlow(Stats())
    val stats: StateFlow<Stats> = _stats.asStateFlow()

    @Synchronized
    fun started() {
        _stats.value = Stats(startedAt = System.currentTimeMillis())
    }

    @Synchronized
    fun stopped() {
        _stats.value = _stats.value.copy(active = 0, startedAt = 0L)
    }

    @Synchronized
    fun requestStart() {
        _stats.value = _stats.value.copy(requests = _stats.value.requests + 1, active = _stats.value.active + 1)
    }

    @Synchronized
    fun requestEnd(ok: Boolean) {
        val s = _stats.value
        _stats.value = s.copy(
            active = (s.active - 1).coerceAtLeast(0),
            success = if (ok) s.success + 1 else s.success,
            failed = if (ok) s.failed else s.failed + 1,
        )
    }
}
