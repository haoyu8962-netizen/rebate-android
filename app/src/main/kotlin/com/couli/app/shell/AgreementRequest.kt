package com.couli.app.shell

import com.couli.app.privacy.LegalCopies
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** 协议页要看的文档；[version] 为 null 表示没有指定版本（看现行的）。 */
internal data class AgreementRequest(
    val type: String,
    val version: Int?,
) {
    /** 两份清单没有同意版本、config.legal 里也没有它们（D10-465）：先看包内，再问一次线上版本。 */
    private val isList: Boolean get() = type == "sdk_list" || type == "collect_list"

    /** 要不要在显示包内之后问一次线上版本。指定了版本的就是要看那一版，不问。 */
    val asksOnline: Boolean get() = isList && version == null

    /**
     * 显示包内还是线上（BR-ID-11 细则「包内协议副本」、BR-ID-12）。[bundled] 包内版本，null = 没有副本；[online] 生效配置里的线上版本，没有为 null。
     * 指定了版本的只有与包内相等才显示包内：同意记录写的是打开时带的那一版，绝不拿包内的顶替别的版本。
     */
    fun showsBundled(
        bundled: Int?,
        online: Int?,
    ): Boolean =
        when {
            bundled == null -> false
            version != null -> version == bundled
            isList -> true
            else -> online == null || online <= bundled
        }

    companion object {
        /** 路由参数 → 请求；包内不可能有的（没有类型、劳务协议、不认识的类型、版本读不出）为 null，照旧开线上页。 */
        fun of(paramsJson: String): AgreementRequest? {
            val params = runCatching { Json.parseToJsonElement(paramsJson) as? JsonObject }.getOrNull()
            val type = (params?.get("type") as? JsonPrimitive)?.takeIf { it.isString }?.content
            val version = params?.get("version")
            val number = (version as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
            return type?.takeIf { it in LegalCopies.TYPES && (version == null || number != null) }?.let { AgreementRequest(it, number) }
        }
    }
}
