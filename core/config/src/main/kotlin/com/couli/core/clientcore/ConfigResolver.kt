package com.couli.core.clientcore

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 配置取值顺序（03 §4.3；BR-PROD-10 细则「按平台的搜索开关」；BR-ATTR-29）。纯函数，三端同一规则。
 * 三层都是 /v1/config 的 data 对象（JSON 文本）：[current] 本进程最近一次成功的响应，[lkg] 上一次成功的响应（文件），
 * [bundled] 包内 default_config.json。不能解析或不是对象的层按缺失处理。
 *
 * - [resolve]：顶层键按 当前 → LKG → 包内 取第一个有值的（JSON null 按缺失）。
 * - [searchStatus]：逐个平台取第一个带该平台取值的层，明确的 off 有效，缺字段、缺平台不当作 off、继续回落。
 *   TODO(N-21): 三层都缺、取值为 null 或不认识时结果未定（rule-gaps 第 4 条）：这里按缺失回落，都没有返回 null，由调用方决定。
 * - [linkPatterns]：带版本的完整链接形态表（version 为非空字符串、rules 为数组）按 当前 → 上一次成功 → 包内 取用；
 *   明确的空规则数组是完整的表，不等于缺失。TODO(N-21): 损坏、同版本异内容、版本回退的处理未定，按「不完整即跳过」。
 * - [conservative]：配置过期或只有包内默认时用的保守值（02 §10）：购买按维护中，AI 入口关。
 * - [bridgeDisabledMethodsIn]：只读调用方选定的那一份生效配置（不逐层回落），整键校验，形状不对整键按 `[]`。
 */
@Suppress("TooManyFunctions") // 配置里每个键一个取值入口
object ConfigResolver {
    private val SEARCH_VALUES = setOf("on", "off")
    private const val FEATURES = "features"
    private const val PLATFORM_STATUS = "platform_status"
    private const val FLAGS = "flags"
    private const val AGENT = "agent"
    private const val AGENT_ENTRY = "agent.entry.visible"

    /** features.platform_status 的取值（PlatformPurchaseStatus）。 */
    const val PURCHASE_MAINTENANCE = "maintenance"
    const val PURCHASE_NOT_LAUNCHED = "not_launched"

    /** 配置可用多久（秒）：没有 lkg_max_age_sec 或它不是正整数时 7 天（04 §10.1）。 */
    private const val DEFAULT_MAX_AGE_SEC = 604_800
    private const val MILLIS_PER_SECOND = 1_000L
    private const val BRIDGE_DISABLED_METHODS = "bridge_disabled_methods"

    /** 契约 Config.bridge_disabled_methods 的 items pattern（`域.方法`）。 */
    private val BRIDGE_METHOD_NAME = Regex("^[a-z][a-zA-Z0-9]*\\.[a-z][a-zA-Z0-9]*$")

    fun resolve(
        current: String?,
        lkg: String?,
        bundled: String,
        key: String,
    ): String? =
        layers(current, lkg, bundled)
            .firstNotNullOfOrNull { layer -> layer[key]?.takeIf { it != JsonNull } }
            ?.toString()

    fun searchStatus(
        current: String?,
        lkg: String?,
        bundled: String,
        platformKey: String,
    ): String? = layers(current, lkg, bundled).firstNotNullOfOrNull { searchStatusIn(it, platformKey) }

    fun linkPatterns(
        current: String?,
        lkg: String?,
        bundled: String,
    ): String? = layers(current, lkg, bundled).firstNotNullOfOrNull(::linkPatternsIn)?.toString()

    /** 一层里的 features.search_status.<platform>（只认 on / off）。 */
    @Suppress("ReturnCount") // 逐层缺失即 null
    fun searchStatusIn(
        layer: JsonObject,
        platformKey: String,
    ): String? {
        val features = layer["features"] as? JsonObject ?: return null
        val status = features["search_status"] as? JsonObject ?: return null
        val value = (status[platformKey] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        return value.takeIf { it in SEARCH_VALUES }
    }

    /** 一层里的 features.platform_status.<platform>；没有这个平台或不是字符串为 null。 */
    fun purchaseStatusIn(
        layer: JsonObject,
        platformKey: String,
    ): String? = (child(child(layer, FEATURES), PLATFORM_STATUS)[platformKey] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** 一层里的 lkg_max_age_sec，换成毫秒。 */
    fun maxAgeMillisIn(layer: JsonObject): Long {
        val seconds = (layer["lkg_max_age_sec"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()
        return (seconds?.takeIf { it > 0 } ?: DEFAULT_MAX_AGE_SEC) * MILLIS_PER_SECOND
    }

    /**
     * 保守值（02 §10、03 §4.3）：各平台购买按维护中，还没开放的平台照旧是没开放；AI 入口与 AI 总开关关掉。其余键原样，浏览、搜索、帮助、
     * 协议版本照常。
     */
    fun conservative(layer: JsonObject): JsonObject {
        val features = child(layer, FEATURES)
        val status =
            child(features, PLATFORM_STATUS).mapValues { (platform, value) ->
                if (purchaseStatusIn(layer, platform) == PURCHASE_NOT_LAUNCHED) value else JsonPrimitive(PURCHASE_MAINTENANCE)
            }
        val flags = child(features, FLAGS) + (AGENT_ENTRY to JsonPrimitive(false))
        val closed = features + mapOf(PLATFORM_STATUS to JsonObject(status), FLAGS to JsonObject(flags))
        val agent = child(layer, AGENT) + ("enabled" to JsonPrimitive(false))
        return JsonObject(layer + mapOf(FEATURES to JsonObject(closed), AGENT to JsonObject(agent)))
    }

    /** 一层的 texts（自定义文字键 → 文字），不是字符串的项不算。 */
    fun textsIn(layer: JsonObject): Map<String, String> =
        child(layer, "texts")
            .mapNotNull { (key, value) -> (value as? JsonPrimitive)?.takeIf { it.isString }?.let { key to it.content } }
            .toMap()

    /** 一层的 dict_version；没有或不是字符串为 null。 */
    fun dictVersionIn(layer: JsonObject): String? = (layer["dict_version"] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun child(
        layer: JsonObject,
        key: String,
    ): JsonObject = layer[key] as? JsonObject ?: JsonObject(emptyMap())

    /** 一层里完整的 link_patterns（version 为非空字符串、rules 为数组），否则 null。 */
    @Suppress("ReturnCount") // 缺失或不完整即 null
    fun linkPatternsIn(layer: JsonObject): JsonObject? {
        val patterns = layer["link_patterns"] as? JsonObject ?: return null
        val version = (patterns["version"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (version.isNullOrEmpty() || patterns["rules"] !is JsonArray) return null
        return patterns
    }

    /**
     * 一层里的 legal.ai_third_party.version（BR-AI-13 细则「当前版本的取值」②）：1 到 2147483647 的整数；缺失或其他形状（字符串、小数、越界）
     * 为 null。
     */
    fun aiConsentVersionIn(layer: JsonObject): Int? {
        val legal = layer["legal"] as? JsonObject
        val value = (legal?.get("ai_third_party") as? JsonObject)?.get("version") as? JsonPrimitive
        val version = if (value == null || value.isString) null else value.content.toIntOrNull()
        return version?.takeIf { it >= 1 }
    }

    /**
     * 一份生效配置里的 bridge_disabled_methods（03 §5.3「方法远程禁用（试行）」；04 契约 Config.bridge_disabled_methods）。
     * 缺失 → 空集合、不记日志；存在时须为数组、每项是合 pattern 的字符串且不重复（uniqueItems），任一不满足整键按空集合并
     * [warn] 一次键名（不带原值），不逐项挑拣。不核对方法名是否在桥契约里：未知名称留在集合里，无副作用。
     */
    fun bridgeDisabledMethodsIn(
        layer: JsonObject,
        warn: (String) -> Unit = {},
    ): Set<String> {
        // JSON null 是「存在但形状不对」，与缺失不同
        val raw = layer[BRIDGE_DISABLED_METHODS] ?: return emptySet()
        return wellFormedMethodNames(raw) ?: emptySet<String>().also { warn(BRIDGE_DISABLED_METHODS) }
    }

    /** 整个值是不重复的、每项合 pattern 的字符串数组时为它的集合，否则 null（不逐项挑拣）。 */
    private fun wellFormedMethodNames(raw: JsonElement): Set<String>? {
        val names = (raw as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { item -> item.isString }?.content }
        val allValid = names != null && names.all { it != null && BRIDGE_METHOD_NAME.matches(it) }
        return names?.filterNotNull()?.toSet()?.takeIf { allValid && it.size == names.size }
    }

    /** JSON 文本 → 对象；不能解析或不是对象为 null。 */
    fun parseObject(text: String?): JsonObject? = text?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() as? JsonObject }

    private fun layers(
        current: String?,
        lkg: String?,
        bundled: String,
    ): List<JsonObject> = listOfNotNull(parseObject(current), parseObject(lkg), parseObject(bundled))
}
