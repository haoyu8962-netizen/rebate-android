package com.couli.app.privacy

import com.couli.core.network.RequestSigner
import java.io.InputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 包内的一份协议。[body] 是后台发布的 Tiptap 文档（标题 1–3 级、段落、列表、引用、链接），允许的节点见 tools/legal/bundle.py。
 */
internal class LegalCopy(
    val type: String,
    val version: Int,
    val title: String,
    val publishedAt: String,
    val body: JsonObject,
)

/**
 * 包内协议副本（BR-ID-11 细则「包内协议副本」）：由 tools/legal/bundle.py 在打包前导出到各构建类型的 assets。
 * 四份要么都能用、要么当作没有：资源缺失（没有导出过的开发包）、损坏、缺一份或正文与哈希不符都返回 null，调用方照旧开线上页。
 */
internal object LegalCopies {
    const val ASSET = "legal_pages_v1.json"
    private const val SCHEMA = 1

    /** 随包的四类；劳务协议不随包，永远开线上页。 */
    val TYPES = setOf("privacy", "agreement", "sdk_list", "collect_list")

    /** [open] 按文件名打开包内资源（assets::open），没有时抛异常。 */
    fun load(open: (String) -> InputStream): Map<String, LegalCopy>? =
        runCatching { open(ASSET).use { it.readBytes().decodeToString() } }.getOrNull()?.let(::parse)

    fun parse(raw: String): Map<String, LegalCopy>? =
        runCatching {
            val root = Json.parseToJsonElement(raw).jsonObject
            require(root.getValue("schema").jsonPrimitive.int == SCHEMA)
            val pages = root.getValue("pages").jsonArray.map { page(it.jsonObject) }
            require(pages.size == TYPES.size && pages.map { it.type }.toSet() == TYPES)
            pages.associateBy { it.type }
        }.getOrNull()

    private fun page(item: JsonObject): LegalCopy {
        fun text(key: String): String {
            val value = item.getValue(key).jsonPrimitive
            require(value.isString)
            return value.content
        }
        val body = text("body")
        val version = item.getValue("version").jsonPrimitive.int
        require(version > 0)
        require(RequestSigner.sha256Hex(body.encodeToByteArray()) == text("text_sha256"))
        return LegalCopy(
            type = text("type"),
            version = version,
            title = text("title"),
            publishedAt = text("published_at"),
            body = Json.parseToJsonElement(body).jsonObject,
        )
    }
}
