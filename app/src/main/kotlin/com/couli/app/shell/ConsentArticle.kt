package com.couli.app.shell

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal sealed interface ArticleInline {
    data class Text(
        val text: String,
        val bold: Boolean,
        val italic: Boolean,
        val href: String?,
    ) : ArticleInline

    data object Break : ArticleInline

    data class Image(
        val url: String,
        val alt: String,
    ) : ArticleInline
}

@Suppress("MagicNumber") // Heading levels allowed by the article format.
internal enum class ArticleHeading(
    val level: Double,
) {
    PRIMARY(1.0),
    SECONDARY(2.0),
    TERTIARY(3.0),
}

internal sealed interface ArticleBlock {
    data class Text(
        val content: List<ArticleInline>,
        val heading: ArticleHeading? = null,
    ) : ArticleBlock

    data class Quote(
        val blocks: List<ArticleBlock>,
    ) : ArticleBlock

    data class ListBlock(
        val ordered: Boolean,
        val items: List<List<ArticleBlock>>,
        val start: Int = 1,
    ) : ArticleBlock

    data class Image(
        val image: ArticleInline.Image,
    ) : ArticleBlock

    data object Rule : ArticleBlock
}

/** A null result means there is no readable policy to consent to. */
internal fun parseConsentArticle(
    body: JsonObject,
    mediaOrigins: Set<String> = emptySet(),
): List<ArticleBlock>? {
    if (body.string("type") != "doc") return null
    val blocks = ArticleParser(mediaOrigins.mapNotNull(::normalizeMediaOrigin).toSet()).blocks(body, depth = 1)
    return blocks.takeIf { it.any(ArticleBlock::hasText) }
}

private class ArticleParser(
    private val origins: Set<String>,
) {
    fun blocks(
        container: JsonObject,
        depth: Int,
    ): List<ArticleBlock> = container.children().mapNotNull { block(it, depth) }

    private fun block(
        node: JsonObject,
        depth: Int,
    ): ArticleBlock? {
        if (depth > MAX_DEPTH) return null
        return when (node.string("type")) {
            "paragraph" -> ArticleBlock.Text(inline(node))
            "heading" -> heading(node)
            "image" -> image(node)?.let { ArticleBlock.Image(it) }
            "horizontalRule" -> ArticleBlock.Rule
            "blockquote" -> blocks(node, depth + 1).takeIf { it.isNotEmpty() }?.let { ArticleBlock.Quote(it) }
            "bulletList" -> list(node, depth, ordered = false)
            "orderedList" -> list(node, depth, ordered = true)
            else -> null
        }
    }

    private fun heading(node: JsonObject): ArticleBlock.Text? {
        val raw = node.attrs()["level"] as? JsonPrimitive
        val level = raw?.takeUnless { it.isString }?.doubleOrNull
        val heading = ArticleHeading.entries.firstOrNull { it.level == level } ?: return null
        return ArticleBlock.Text(inline(node), heading)
    }

    private fun list(
        node: JsonObject,
        depth: Int,
        ordered: Boolean,
    ): ArticleBlock.ListBlock? {
        if (depth >= MAX_DEPTH) return null
        val items =
            node
                .children()
                .filter { it.string("type") == "listItem" }
                .map { blocks(it, depth + 2) }
                .filter { it.isNotEmpty() }
        val start = if (ordered) node.orderedListStart() else 1
        return items.takeIf { it.isNotEmpty() }?.let { ArticleBlock.ListBlock(ordered, it, start) }
    }

    private fun inline(node: JsonObject): List<ArticleInline> =
        node.children().mapNotNull { child ->
            when (child.string("type")) {
                "text" -> text(child)
                "hardBreak" -> ArticleInline.Break
                "image" -> image(child)
                else -> null
            }
        }

    private fun text(node: JsonObject): ArticleInline.Text? {
        val text = node.string("text")?.takeIf { it.isNotEmpty() } ?: return null
        val marks = (node["marks"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        return ArticleInline.Text(
            text = text,
            bold = marks.any { it.string("type") == "bold" },
            italic = marks.any { it.string("type") == "italic" },
            href =
                marks.firstNotNullOfOrNull { mark ->
                    if (mark.string("type") == "link") safeArticleUrl(mark.attrs().string("href"))?.toString() else null
                },
        )
    }

    private fun image(node: JsonObject): ArticleInline.Image? {
        val attrs = node.attrs()
        val url = safeArticleUrl(attrs.string("src"))?.takeIf { it.origin() in origins } ?: return null
        return ArticleInline.Image(url.toString(), attrs.string("alt").orEmpty())
    }
}

private fun ArticleBlock.hasText(): Boolean =
    when (this) {
        is ArticleBlock.Text -> content.any { it is ArticleInline.Text && it.text.isNotBlank() }
        is ArticleBlock.Quote -> blocks.any(ArticleBlock::hasText)
        is ArticleBlock.ListBlock -> items.any { it.any(ArticleBlock::hasText) }
        is ArticleBlock.Image, ArticleBlock.Rule -> false
    }

private fun JsonObject.orderedListStart(): Int {
    val raw = attrs()["start"] as? JsonPrimitive
    if (raw == null || raw.isString) return 1
    return raw.content.toIntOrNull()?.takeIf { it > 0 } ?: 1
}

private fun JsonObject.children(): List<JsonObject> = (get("content") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

private fun JsonObject.attrs(): JsonObject = get("attrs") as? JsonObject ?: JsonObject(emptyMap())

private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun safeArticleUrl(value: String?): HttpUrl? =
    value
        ?.takeIf { it.startsWith("https://", ignoreCase = true) }
        ?.toHttpUrlOrNull()
        ?.takeIf { it.username.isEmpty() && it.password.isEmpty() }

private fun normalizeMediaOrigin(value: String): String? {
    val origin = safeArticleUrl(value)?.origin() ?: return null
    return origin.takeIf { value == it || value == "$it/" }
}

private fun HttpUrl.origin(): String =
    newBuilder()
        .encodedPath("/")
        .query(null)
        .fragment(null)
        .build()
        .toString()
        .removeSuffix("/")

private const val MAX_DEPTH = 32
