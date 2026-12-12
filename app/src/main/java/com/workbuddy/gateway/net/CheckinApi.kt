package com.workbuddy.gateway.net

import com.workbuddy.gateway.data.Account
import com.workbuddy.gateway.data.Platform
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * 各平台的签到接口。
 *
 * TRAE 国内：api.trae.cn，Authorization 值前缀 Cloud-IDE-JWT，claim 必须带 x-device-id。
 * Qoder：openapi 上的 /sash/api/v1/me/campaigns，用设备令牌 Bearer，Cosy-ClientType: 10，
 *        国际版还需要客户端原生的机器身份（Cosy-MachineToken / Cosy-MachineType）。
 */
object CheckinApi {

    private const val TRAE = "https://api.trae.cn"
    private const val QODER_INTL = "https://openapi.qoder.sh"
    private const val QODER_CN = "https://openapi.qoder.com.cn"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val body = """{"req_source":1}""".toRequestBody("application/json".toMediaType())

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    fun traeStatus(account: Account): JsonObject = trae(account, "/trae/api/v2/ug/checkin_credits/status")

    fun traeClaim(account: Account): JsonObject = trae(account, "/trae/api/v2/ug/checkin_credits/claim")

    private fun trae(account: Account, path: String): JsonObject {
        val builder = Request.Builder()
            .url(TRAE + path)
            .header("Authorization", "Cloud-IDE-JWT " + account.accessToken)
            .header("Content-Type", "application/json")
        if (account.deviceId.isNotBlank()) builder.header("x-device-id", account.deviceId)
        if (account.uid.isNotBlank()) builder.header("x-user-id", account.uid)
        return read(builder.post(body).build())
    }

    fun qoderCampaigns(account: Account): JsonArray {
        val root = qoder(account, "/sash/api/v1/me/campaigns")
        (root["data"] as? JsonArray)?.let { return it }
        (root["campaigns"] as? JsonArray)?.let { return it }
        (root["data"] as? JsonObject)?.let { inner ->
            (inner["campaigns"] as? JsonArray)?.let { return it }
        }
        return JsonArray(emptyList())
    }

    fun qoderClaim(account: Account, id: String): JsonObject =
        qoder(account, "/sash/api/v1/me/campaigns/" + id + "/claim")

    private fun qoder(account: Account, path: String): JsonObject {
        val base = if (account.plat == Platform.QODER_CN) QODER_CN else QODER_INTL
        val builder = Request.Builder()
            .url(base + path)
            .header("Authorization", "Bearer " + account.accessToken)
            .header("Cosy-ClientType", "10")
            .header("Content-Type", "application/json")
        if (account.machineToken.isNotBlank()) builder.header("Cosy-MachineToken", account.machineToken)
        if (account.machineType.isNotBlank()) builder.header("Cosy-MachineType", account.machineType)
        return read(builder.post(body).build())
    }

    private fun read(request: Request): JsonObject {
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            if (root == null) {
                throw UpstreamException(response.code, "签到接口返回不可解析（HTTP ${response.code}）：" + text.take(120))
            }
            return root
        }
    }
}
