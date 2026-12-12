package com.workbuddy.gateway.data

/**
 * 模型目录与别名，口径对齐 workbuddy2api 的 DEFAULT_MODELS / MODEL_MAP。
 * 列表只上报正式名，别名只用于请求侧兼容。
 */
/** 免费额度模型 / 积分付费模型 */
enum class ModelTier(val label: String) {
    FREE("free"),
    CREATIVE("creative"),
}

object ModelCatalog {

    private val WB_MODELS: List<String> = listOf(
        "free",
        "auto",
        "gpt-6-astra",
        "gpt-5.6-sol",
        "gpt-5.6-terra",
        "gpt-5.6-luna",
        "gpt-5.5",
        "gpt-5.4",
        "gpt-5.3-codex",
        "gemini-3.5-flash",
        "hy4-preview",
        "hy4-preview-x",
        "hy3",
        "hy3-x",
        "glm-5.3",
        "glm-5.3-flash",
        "glm-5.2",
        "glm-5.1",
        "glm-5.0",
        "glm-5v-turbo",
        "glm-4.7",
        "glm-4.6",
        "glm-4.6v",
        "minimax-m3",
        "minimax-m2.5",
        "kimi-k3-1",
        "kimi-k3",
        "kimi-k2.7",
        "kimi-k2.6",
        "kimi-k2.5",
        "kimi-k2-thinking",
        "deepseek-v4.1-flash",
        "deepseek-v4-pro",
        "deepseek-v4-flash",
        "deepseek-v3-2-volc",
        "hunyuan-2.0-thinking",
        "hunyuan-chat",
        "fast-model",
        "default",
    )

    /** 别名 → 正式名 */
    private val ALIASES: Map<String, String> = mapOf(
        "hy4" to "hy4-preview",
        "hy4-preview-agent" to "hy4-preview",
        "hunyuan-4" to "hy4-preview",
        "hy3" to "hy3-x",
        "hy3-preview" to "hy3-x",
        "hy3-preview-agent" to "hy3-x",
        "kimi-k3" to "kimi-k3-1",
        "gpt-4o" to "gpt-5.6-luna",
        "gpt-4o-mini" to "fast-model",
        "gpt-4.1" to "gpt-5.5",
        "claude-sonnet-4" to "gpt-5.6-sol",
        "claude-3-5-sonnet" to "gpt-5.6-sol",
        "deepseek-v3" to "deepseek-v3-2-volc",
        "deepseek-chat" to "deepseek-v4-flash",
    )

    /** 别名行不上报，避免列表里同一模型出现两行 */
    fun officialModels(): List<String> = MODELS.filter { (ALIASES[it] ?: it) == it }.distinct()

    val MODELS: List<String> get() = WB_MODELS + QODER_MODELS + PLATFORM_MODELS.values.flatten()

    fun normalize(name: String?): String {
        val value = (name ?: "").trim()
        if (value.isEmpty()) return "auto"
        return ALIASES[value] ?: value
    }

    /** 上下文长度，模型列表里带出去；不知道的不编数字 */
    fun contextLength(name: String): Int? = when {
        name.startsWith("gpt-6") -> 400_000
        name.startsWith("gpt-5") -> 200_000
        name.startsWith("gemini") -> 1_000_000
        name.startsWith("glm") -> 128_000
        name.startsWith("kimi") -> 256_000
        name.startsWith("deepseek") -> 128_000
        name.startsWith("hunyuan") -> 128_000
        name.startsWith("minimax") -> 200_000
        name.startsWith("hy4") -> 256_000
        name.startsWith("hy3") -> 128_000
        else -> null
    }

    /** OpenAI 的最大输出上限：2^53-1 */
    const val MAX_OUTPUT_LIMIT: Long = (1L shl 53) - 1

    /** 不消耗积分的模型：自动路由与各家 flash / 轻量档 */
    private val FREE_SET: Set<String> = setOf(
        "auto",
        "default",
        "fast-model",
        "gemini-3.5-flash",
        "glm-5.3-flash",
        "glm-5v-turbo",
        "deepseek-v4-flash",
        "deepseek-v4.1-flash",
        "hunyuan-chat",
    )

    fun tierOf(model: String): ModelTier =
        if (model in FREE_PLATFORM_MODELS) ModelTier.FREE else
        if (model == "qoder/lite" || model == "qoder/efficient") ModelTier.FREE else
        if (normalize(model) == "auto" || normalize(model) == "free") ModelTier.FREE
        else if (normalize(model) in FREE_SET) ModelTier.FREE
        else ModelTier.CREATIVE

    /** 免费档统一叫 free，落到上游的 auto */
    fun resolve(requested: String?): String {
        val normalized = normalize(requested)
        return if (normalized == "free") "auto" else normalized
    }

    /** 主模型失败后依次尝试的备选模型 */
    private val FALLBACK_CHAIN = listOf("auto", "fast-model", "gpt-5.6-luna", "glm-5.3", "deepseek-v4-flash")

    /** 某平台能接哪些模型。目前只有 WorkBuddy 提供对话 */
    fun supports(platform: Platform, model: String): Boolean = when (platform) {
        Platform.WB_CN, Platform.WB_INTL -> !model.startsWith("qoder/") && !model.contains("/")
        Platform.QODER_CN -> model.startsWith("qoder/")
        Platform.TRAE -> model.startsWith("trae/")
        else -> model.startsWith(platform.key + "/") && PLATFORM_MODELS[platform]?.contains(model) == true
    }

    /** 平台支持对话即参与路由 */
    fun hasChat(platform: Platform): Boolean =
        platform.chat || PLATFORM_MODELS.containsKey(platform)

    /** 各平台自己的模型，名字统一是 "<平台key>/<上游模型名>" */
    val PLATFORM_MODELS: Map<Platform, List<String>> = mapOf(
        Platform.TRAE to listOf("trae/auto", "trae/claude-sonnet", "trae/gpt-5", "trae/doubao-seed"),
        Platform.ZHIPU to listOf("zhipu/glm-4.6", "zhipu/glm-4.6-flash", "zhipu/glm-4.5-air"),
        Platform.KIMI to listOf("kimi/kimi-k2-turbo-preview", "kimi/kimi-k2-thinking"),
        Platform.MINIMAX to listOf("minimax/MiniMax-M2", "minimax/MiniMax-Text-01"),
        Platform.STEPFUN to listOf("stepfun/step-3", "stepfun/step-2-mini"),
        Platform.ARK to listOf("ark/doubao-seed-1-6", "ark/doubao-seed-1-6-flash", "ark/deepseek-v3-2"),
        Platform.HUNYUAN to listOf("hunyuan/hunyuan-turbos-latest", "hunyuan/hunyuan-lite"),
        Platform.BAILIAN to listOf("bailian/qwen3-max", "bailian/qwen3-coder-plus", "bailian/qwen-flash"),
    )

    /** 这些条目不花积分，对外按 free 档展示 */
    val FREE_PLATFORM_MODELS: Set<String> = setOf(
        "zhipu/glm-4.6-flash", "zhipu/glm-4.5-air",
        "trae/auto", "trae/doubao-seed",
        "ark/doubao-seed-1-6-flash", "stepfun/step-2-mini",
        "hunyuan/hunyuan-lite", "bailian/qwen-flash",
    )

    /** Qoder 国内版模型，名字带 qoder/ 前缀，分数按价格档走 */
    val QODER_MODELS: List<String> = listOf(
        "qoder/ultimate", "qoder/performance", "qoder/efficient", "qoder/lite",
    )

    fun chain(requested: String?): List<String> {
        val primary = resolve(requested)
        return (listOf(primary) + FALLBACK_CHAIN.filter { it != primary }).distinct()
    }

    fun freeModels(): List<String> = MODELS.filter { it in FREE_SET }

    fun creativeModels(): List<String> = MODELS.filter { it !in FREE_SET }
}
