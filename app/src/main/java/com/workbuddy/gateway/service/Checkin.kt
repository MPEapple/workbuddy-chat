package com.workbuddy.gateway.service

import com.workbuddy.gateway.Gw
import com.workbuddy.gateway.data.Account
import com.workbuddy.gateway.data.Platform
import com.workbuddy.gateway.net.CheckinApi
import com.workbuddy.gateway.net.Upstream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class CheckinResult(val ok: Boolean, val message: String, val credits: String = "")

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
                        checkinCredits = result.credits,
                    )
                }
            }
            "签到完成：成功 $ok，跳过 $skipped，共 ${list.size}"
        }

    fun runOne(account: Account): CheckinResult = when (account.plat) {
        Platform.WB_CN, Platform.WB_INTL -> workbuddy(account)
        Platform.TRAE -> trae(account)
        Platform.QODER_CN, Platform.QODER_INTL -> qoder(account)
        Platform.OPENCODE -> CheckinResult(false, "OpenCode 没有每日签到机制，已跳过")
        else -> CheckinResult(false, "该平台没有签到接口，已跳过")
    }

    // TRAE 国内：先查状态，未签再 claim。9004 缺设备号、9095 本机今日已领、9074 设备不匹配。
    private fun trae(account: Account): CheckinResult {
        val status = CheckinApi.traeStatus(account)
        val checked = status["checked_in"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false
        if (checked) return CheckinResult(true, "今日已签到")
        val claim = CheckinApi.traeClaim(account)
        val code = claim["code"]?.jsonPrimitive?.intOrNull ?: 0
        val credits = claim["credits"]?.jsonPrimitive?.contentOrNull
            ?: claim["reward"]?.jsonPrimitive?.contentOrNull
        return when (code) {
            0 -> CheckinResult(true, buildString {
                append("已签到")
                if (!credits.isNullOrBlank()) append("，+$credits 积分")
            }, credits.orEmpty())
            9004 -> CheckinResult(false, "签到失败：缺少 x-device-id，请在账号里填设备 ID")
            9074 -> CheckinResult(false, "签到失败：该设备不被此账号接受（9074）")
            9095 -> CheckinResult(false, "本机今日已签（9095）")
            else -> CheckinResult(false, "签到失败：code=$code")
        }
    }

    // Qoder：拉活动列表，找可领的 CLAIM_BENEFIT 再 claim（官方幂等，重复领回 replayed）
    private fun qoder(account: Account): CheckinResult {
        val list: JsonArray = CheckinApi.qoderCampaigns(account)
        if (list.isEmpty()) return CheckinResult(false, "没有返回活动列表（国际版需要机器身份，可能因此为空）")
        var claimable: String? = null
        var amount: String? = null
        for (item in list) {
            val obj = item as? JsonObject ?: continue
            val type = obj["actionType"]?.jsonPrimitive?.contentOrNull
                ?: obj["action_type"]?.jsonPrimitive?.contentOrNull ?: ""
            val canClaim = obj["claimable"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false
            val done = obj["claimed"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false
            if (type.contains("CLAIM", ignoreCase = true) && canClaim && !done) {
                claimable = obj["id"]?.jsonPrimitive?.contentOrNull
                    ?: obj["campaignId"]?.jsonPrimitive?.contentOrNull
                amount = obj["credits"]?.jsonPrimitive?.contentOrNull
                    ?: obj["benefit"]?.jsonPrimitive?.contentOrNull
                break
            }
        }
        val id = claimable ?: return CheckinResult(true, "今日无可领活动")
        val result = CheckinApi.qoderClaim(account, id)
        val state = result["status"]?.jsonPrimitive?.contentOrNull
            ?: result["result"]?.jsonPrimitive?.contentOrNull
            ?: result["code"]?.jsonPrimitive?.contentOrNull ?: ""
        return when {
            state.contains("CLAIMED", true) -> CheckinResult(
                true,
                "已领取" + (amount?.let { "，+$it Credits" } ?: " 100 Credits"),
                amount ?: "100",
            )
            state.contains("replay", true) -> CheckinResult(true, "今日已领过（幂等回放）")
            else -> CheckinResult(true, "已发起领取：" + state.take(30))
        }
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
        return CheckinResult(true, text, gained.orEmpty())
    }
}
