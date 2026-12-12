package com.workbuddy.gateway.data

/**
 * 账号池支持的平台。chat 表示网关能否把对话请求转给这个平台。
 */
enum class Platform(
    val key: String,
    val label: String,
    val host: String,
    val api: String,
    val chat: Boolean,
) {
    WB_CN("wb_cn", "WorkBuddy 国内", "www.codebuddy.cn", "https://copilot.tencent.com", true),
    WB_INTL("wb_intl", "WorkBuddy 国际", "www.workbuddy.ai", "https://www.workbuddy.ai", true),
    QODER_CN("qoder_cn", "Qoder 国内", "qoder.cn", "https://qoder.cn", false),
    QODER_INTL("qoder_intl", "Qoder 国际", "qoder.com", "https://qoder.com", false),
    TRAE("trae", "TRAE", "trae.ai", "https://www.trae.ai", false),
    OPENCODE("opencode", "OpenCode", "opencode.ai", "https://opencode.ai", false),
    CODEEARTS("codearts", "华为云码道", "developer.huaweicloud.com", "https://officeace.cn-southwest-2.huaweicloud-agentarts.com", false),
    ASTUDIO("astudio", "讯飞 AStudio", "astudio.xfyun.cn", "https://astudio.xfyun.cn", false),
    QWENWORK("qwenwork", "千问办公", "qwenwork.cn", "https://qwenwork.cn", false),
    CODEGEEX("codegeex", "CodeGeeX", "codegeex.cn", "https://codegeex.cn", false);

    companion object {
        fun of(key: String?): Platform? =
            entries.firstOrNull { it.key == key?.trim()?.lowercase() }

        fun guess(domain: String): Platform {
            val d = domain.lowercase()
            return when {
                d.contains("qoder.com.cn") || d.contains("qoder.cn") -> QODER_CN
                d.contains("qoder") -> QODER_INTL
                d.contains("trae") -> TRAE
                d.contains("opencode") -> OPENCODE
                d.contains("huaweicloud") || d.contains("codearts") -> CODEEARTS
                d.contains("xfyun") || d.contains("astudio") -> ASTUDIO
                d.contains("qwenwork") -> QWENWORK
                d.contains("codegeex") -> CODEGEEX
                d.contains("workbuddy.ai") || d.contains("codebuddy.ai") -> WB_INTL
                else -> WB_CN
            }
        }
    }
}
