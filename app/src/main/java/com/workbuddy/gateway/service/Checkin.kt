package com.workbuddy.gateway.service

import com.workbuddy.gateway.Gw
import com.workbuddy.gateway.data.Account
import com.workbuddy.gateway.data.Platform
import com.workbuddy.gateway.net.Upstream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class CheckinResult(val ok: Boolean, val message: String)

/**
 * 账号池每日签到。
 *
 * 网关前台运行时每分钟对一次表：过了设定时间、当天还没签过的账号逐个补签。
 * 每个平台一个适配器，WorkBuddy 走官方积分接口，其它平台接口未公开的如实标记跳过。
 */
object Checkin {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null
    private val day = SimpleDateFormat("yyyyMMdd", Locale.US)

    fun start() {
        if (loop?.isActive == true) return
        loop = scope.launch {
            while (isActive) {
                runCatching { tick() }
                delay(60_000)
            }
        }
    }

    fun stop() {
        loop?.cancel()
        loop = null
    }

    fun checkedToday(account: Account): Boolean {
        if (account.lastCheckinAt <= 0L) return false
        return day.format(Date(account.lastCheckinAt)) == day.format(Date())
    }

    private suspend fun tick() {
        val s = Gw.settings.current()
        if (!s.autoCheckin) return
        val cal = Calendar.getInstance()
        val nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        if (nowMin < s.checkinHour * 60 + s.checkinMinute) return
        val pending = Gw.accounts.snapshot().filter { it.enabled && !checkedToday(it) }
        if (pending.isEmpty()) return
        runAll(pending)
    }

    /** 手动或定时都走这里，返回一行结果摘要 */
    suspend fun runAll(list: List<Account> = Gw.accounts.snapshot().filter { it.enabled }): String =
        withContext(Dispatchers.IO) {
            var ok = 0
            var skipped = 0
            for (account in list) {
                val result = runCatching { runOne(account) }
                    .getOrElse { CheckinResult(false, it.message ?: "未知错误") }
                if (result.ok) ok++ else if (result.message.contains("暂无公开签到接口")) skipped++
                Gw.accounts.update(account.uid) {
                    it.copy(
                        lastCheckinAt = System.currentTimeMillis(),
                        checkinNote = result.message,
                    )
                }
            }
            "签到完成：成功 $ok，跳过 $skipped，共 ${list.size}"
        }

    fun runOne(account: Account): CheckinResult = when (account.plat) {
        Platform.WB_CN, Platform.WB_INTL -> workbuddy(account)
        else -> CheckinResult(false, "${account.plat.label} 暂无公开签到接口，已跳过")
    }

    private fun workbuddy(account: Account): CheckinResult {
        val live = Gw.ensureToken(account)
        val root = Upstream.checkinClaim(live)
        val code = root["code"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
        val message = root["message"]?.jsonPrimitive?.contentOrNull
            ?: root["msg"]?.jsonPrimitive?.contentOrNull
            ?: ""
        val data = root["data"] as? JsonObject
        val gained = data?.get("GainedCredits")?.jsonPrimitive?.contentOrNull
            ?: data?.get("gainedCredits")?.jsonPrimitive?.contentOrNull
            ?: data?.get("Credits")?.jsonPrimitive?.contentOrNull
        if (code != 0) {
            return CheckinResult(false, message.ifBlank { "签到失败（code=$code）" })
        }
        val text = buildString {
            append("已签到")
            if (!gained.isNullOrBlank()) append("，+$gained 积分")
            if (message.isNotBlank()) append("，$message")
        }
        return CheckinResult(true, text)
    }
}
