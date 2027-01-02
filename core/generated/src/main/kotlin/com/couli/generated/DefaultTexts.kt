// 生成物，禁止手改；来源 contract.lock（tools/codegen/gen.py 由 contracts/snapshot/ 生成）
package com.couli.generated

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 取字的统一入口（BR-TEXT-12）：下发的文字（[deliver] 接上的 /v1/config.texts、/v1/dict）→ 包内默认。包内默认读 Java 资源
 * texts.default.json（快照原样复制），由 classloader 加载，JVM 单测与 Robolectric 都能读到。没有下发时就是包内那一句。
 * 有没有某个键只看包内：下发只换句子，不增减键，所以「这个键有没有文字」的判断不受下发影响。
 */
object DefaultTexts {
    private const val RESOURCE = "texts.default.json"

    /** 下发文字的来源：给出能替换包内（或草稿）那一句 bundled 的文字；没有下发或下发的不能用时为 null。 */
    fun interface Delivered {
        fun text(
            key: kotlin.String,
            bundled: kotlin.String,
        ): kotlin.String?
    }

    @Volatile private var delivered: Delivered? = null

    /** 接上下发来源（App 启动时一次）；null 为不接，只用包内。 */
    fun deliver(source: Delivered?) {
        delivered = source
    }

    private class Loaded(
        val texts: kotlin.collections.Map<kotlin.String, kotlin.String>,
        val fallbacks: kotlin.collections.Map<kotlin.String, kotlin.String>,
    )

    private val loaded: Loaded by lazy {
        val stream =
            DefaultTexts::class.java.classLoader?.getResourceAsStream(RESOURCE)
                ?: error("missing resource $RESOURCE")
        val root = stream.use { Json.parseToJsonElement(it.readBytes().decodeToString()).jsonObject }
        Loaded(
            texts = root.getValue("texts").jsonObject.mapValues { (_, value) -> value.jsonPrimitive.content },
            fallbacks = root.getValue("fallbacks").jsonObject.mapValues { (_, value) -> value.jsonPrimitive.content },
        )
    }

    /** 这个键此刻显示的文字（原文，变量没填）；包内没有这个键为 null。 */
    fun text(key: kotlin.String): kotlin.String? = loaded.texts[key]?.let { resolve(key, it) }

    /** 包内没有的键（页面草稿 [bundled]）同样先看下发。 */
    fun resolve(
        key: kotlin.String,
        bundled: kotlin.String,
    ): kotlin.String = delivered?.text(key, bundled) ?: bundled

    /** 包内的原文，不看下发。 */
    fun bundled(key: kotlin.String): kotlin.String? = loaded.texts[key]

    /** fallbacks 里的值。 */
    fun fallback(key: kotlin.String): kotlin.String? = loaded.fallbacks[key]

    /** texts 的全部键（契约顺序）。 */
    val allKeys: kotlin.collections.List<kotlin.String> get() = loaded.texts.keys.toList()
}
