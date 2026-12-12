package com.workbuddy.gateway.data

/**
 * 账号池支持的平台。chat 表示网关能否把对话请求转给这个平台，
 * img / file 表示这家收不收图片与文件（能收的一律透传，不做阉割）。
 */
enum class Platform(
    val key: String,
    val label: String,
    val host: String,
    val api: String,
    val chat: Boolean,
    val img: Boolean = false,
    val file: Boolean = false,
) {
    WB_CN("wb_cn", "WorkBuddy 国内", "www.codebuddy.cn", "https://copilot.tencent.com", true, true, true),
    WB_INTL("wb_intl", "WorkBuddy 国际", "www.workbuddy.ai", "https://www.workbuddy.ai", true, true, true),
    QODER_CN("qoder_cn", "Qoder 国内", "qoder.cn", "https://gateway.qoder.com.cn", true, true, false),
    QODER_INTL("qoder_intl", "Qoder 国际", "qoder.com", "https://qoder.com", false, true, false),
    TRAE("trae", "TRAE 国内", "trae.cn", "https://api.trae.cn", false, true, true),
    OPENCODE("opencode", "OpenCode", "opencode.ai", "https://opencode.ai", false, false, false),
    CODEEARTS("codearts", "华为云码道", "developer.huaweicloud.com", "https://officeace.cn-southwest-2.huaweicloud-agentarts.com", false, true, true),
    ASTUDIO("astudio", "讯飞 AStudio", "astudio.xfyun.cn", "https://astudio.xfyun.cn", false, true, true),
    IFLYCODE("iflycode", "讯飞 iFlyCode", "iflycode.xfyun.cn", "https://iflycode.xfyun.cn", false, true, true),
    QWENWORK("qwenwork", "千问办公", "qwenwork.cn", "https://gateway.qwenwork.cn", false, true, true),
    CODEGEEX("codegeex", "CodeGeeX", "codegeex.cn", "https://codegeex.cn", false, true, true),
    COMATE("comate", "百度 Comate", "comate.baidu.com", "https://comate.baidu.com", false, true, true),
    ZHIPU("zhipu", "智谱 GLM", "bigmodel.cn", "https://open.bigmodel.cn", false, true, true),
    KIMI("kimi", "Kimi", "kimi.moonshot.cn", "https://api.moonshot.cn", false, true, true),
    MINIMAX("minimax", "MiniMax", "minimaxi.com", "https://api.minimaxi.com", false, true, true),
    STEPFUN("stepfun", "阶跃星辰", "stepfun.com", "https://api.stepfun.com", false, true, true),
    ARK("ark", "火山方舟", "volcengine.com", "https://ark.cn-beijing.volces.com", false, true, true),
    HUNYUAN("hunyuan", "腾讯混元", "hunyuan.tencent.com", "https://api.hunyuan.cloud.tencent.com", false, true, true),
    BAILIAN("bailian", "阿里百炼", "bailian.console.aliyun.com", "https://dashscope.aliyuncs.com", false, true, true);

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
                d.contains("iflycode") -> IFLYCODE
                d.contains("xfyun") || d.contains("astudio") -> ASTUDIO
                d.contains("qwenwork") -> QWENWORK
                d.contains("codegeex") -> CODEGEEX
                d.contains("comate") || d.contains("baidu") -> COMATE
                d.contains("bigmodel") || d.contains("zhipu") -> ZHIPU
                d.contains("moonshot") || d.contains("kimi") -> KIMI
                d.contains("minimax") -> MINIMAX
                d.contains("stepfun") -> STEPFUN
                d.contains("volces") || d.contains("ark.cn") -> ARK
                d.contains("hunyuan") -> HUNYUAN
                d.contains("dashscope") || d.contains("bailian") -> BAILIAN
                d.contains("workbuddy.ai") || d.contains("codebuddy.ai") -> WB_INTL
                else -> WB_CN
            }
        }
    }
}
