package com.couli.app.shell

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 协议正文的节点、标记、层级、链接规则与 H5 现行实现（rebate-platform 的文章正文白名单）逐项一致；唯一有意的不同：H5 把空文档显示成空白，
 * 这里没有可读文字就算坏正文（不能给人一片空白还让他点同意）。
 */
class ConsentArticleWhitelistTest {
    // ---------------------------------------------------------------- 标题

    @Test
    fun onlyHeadingLevelsOneToThreeAreKept() {
        val levels = listOf("1", "2", "3", "0", "4", "6", "-1", "1.5", "\"1\"", "true", "null", "{}")
        val blocks = levels.map { headingJson(it, "标题 ${it.filter(Char::isLetterOrDigit)}") }
        val withoutLevel = """{"type":"heading","content":[${textJson("没有级别")}]}"""
        val badAttrs = """{"type":"heading","attrs":[1],"content":[${textJson("属性不是对象")}]}"""
        assertEquals(
            listOf(
                ArticleBlock.Text(listOf(plain("标题 1")), ArticleHeading.PRIMARY),
                ArticleBlock.Text(listOf(plain("标题 2")), ArticleHeading.SECONDARY),
                ArticleBlock.Text(listOf(plain("标题 3")), ArticleHeading.TERTIARY),
            ),
            parse(*blocks.toTypedArray(), withoutLevel, badAttrs),
        )
    }

    // ---------------------------------------------------------------- 列表与引用

    @Test
    fun nestedListsKeepTheirLevelsAndNumbers() {
        val inner = list("bulletList", item(paragraphJson("内一")), item(paragraphJson("内二")))
        val blocks = parse(list("orderedList", item(paragraphJson("外一"), inner), item(paragraphJson("外二"), paragraphJson("外二续"))))
        assertEquals(
            listOf(
                ArticleBlock.ListBlock(
                    ordered = true,
                    items =
                        listOf(
                            listOf(
                                para("外一"),
                                ArticleBlock.ListBlock(ordered = false, items = listOf(listOf(para("内一")), listOf(para("内二")))),
                            ),
                            listOf(para("外二"), para("外二续")),
                        ),
                ),
            ),
            blocks,
        )

        val rows = consentArticleRows(blocks!!)
        assertEquals(listOf("外一", "内一", "内二", "外二", "外二续"), rows.map { it.text() })
        assertEquals(
            "序号与圆点各标一次，续段只缩进",
            listOf(listOf("1."), listOf(null, "•"), listOf(null, "•"), listOf("2."), listOf(null)),
            rows.map { row -> row.insets.map { (it as ArticleInset.ListItem).marker } },
        )
    }

    @Test
    fun listsOnlyHoldListItemsAndListItemsOnlyLiveInLists() {
        val stray = item(paragraphJson("不在列表里"))
        assertEquals(
            listOf(
                ArticleBlock.ListBlock(ordered = false, items = listOf(listOf(para("好的一项")))),
                ArticleBlock.Quote(listOf(para("引用"))),
            ),
            parse(
                stray,
                list("bulletList", paragraphJson("不是列表项"), item(paragraphJson("好的一项")), item(), item(stray)),
                list("orderedList"),
                list("orderedList", item()),
                block("blockquote", stray, paragraphJson("引用")),
                block("blockquote"),
                block("blockquote", stray),
            ),
        )
    }

    @Test
    fun quotesMayHoldEveryBlockAndNestInEachOther() {
        val quote = block("blockquote", headingJson("3", "引用标题"), block("blockquote", paragraphJson("里层")), RULE)
        val expected =
            ArticleBlock.Quote(
                listOf(
                    ArticleBlock.Text(listOf(plain("引用标题")), ArticleHeading.TERTIARY),
                    ArticleBlock.Quote(listOf(para("里层"))),
                    ArticleBlock.Rule,
                ),
            )
        assertEquals(listOf(expected), parse(quote))
        assertEquals("放在列表里也一样", listOf(ArticleBlock.ListBlock(true, listOf(listOf(expected)))), parse(list("orderedList", item(quote))))
    }

    // ---------------------------------------------------------------- 行内

    @Test
    fun hardBreaksStayInsideTextAndAreDroppedElsewhere() {
        val lines = """{"type":"paragraph","content":[${textJson("上")},$BREAK,$BREAK,${textJson("下")}]}"""
        assertEquals(
            listOf(ArticleBlock.Text(listOf(plain("上"), ArticleInline.Break, ArticleInline.Break, plain("下")))),
            parse(BREAK, lines),
        )
    }

    @Test
    fun boldAndItalicCombineAndOtherMarksAreIgnored() {
        val cases =
            mapOf(
                BOLD to ArticleInline.Text(WORD, bold = true, italic = false, href = null),
                ITALIC to ArticleInline.Text(WORD, bold = false, italic = true, href = null),
                "$ITALIC,$BOLD,$BOLD" to ArticleInline.Text(WORD, bold = true, italic = true, href = null),
                """{"type":"underline"},{"type":"code"},{"type":"strike"}""" to plain(WORD),
                """"bold",null,7,{"type":1},{"attrs":{}},$BOLD""" to ArticleInline.Text(WORD, bold = true, italic = false, href = null),
            )
        cases.forEach { (marks, expected) -> assertEquals(marks, expected, inline(marks)) }
        val marksNotAList = """{"type":"paragraph","content":[{"type":"text","text":"$WORD","marks":{"type":"bold"}}]}"""
        assertEquals(listOf(para(WORD)), parse(marksNotAList))
    }

    @Test
    fun onlyAbsoluteHttpsLinksWithoutCredentialsAreKept() {
        val kept =
            mapOf(
                "https://example.test/a?b=1#c" to "https://example.test/a?b=1#c",
                "HTTPS://EXAMPLE.test" to "https://example.test/",
                "https://example.test:8443/a" to "https://example.test:8443/a",
                "https://example.test:443/a" to "https://example.test/a",
            )
        kept.forEach { (href, expected) -> assertEquals(href, expected, inline(link(href)).href) }

        val refused =
            listOf(
                "http://example.test/a",
                "https://user:pass@example.test/a",
                "https://user@example.test/a",
                "https://:pass@example.test/a",
                " https://example.test/a",
                "//example.test/a",
                "/a",
                "https:/example.test/a",
                "https://",
                "https://example.test:99999/a",
                "javascript:alert(1)",
                "data:text/html,a",
                "intent://example.test#Intent;scheme=https;end",
                "couli://open",
                "tel:10000",
                "",
            )
        refused.forEach { href -> assertEquals("「$href」只留文字", plain(WORD), inline(link(href))) }
        val broken =
            listOf(
                """{"type":"link"}""",
                """{"type":"link","attrs":{"href":1}}""",
                """{"type":"link","attrs":{"href":["https://example.test"]}}""",
            )
        broken.forEach { assertEquals(it, plain(WORD), inline(it)) }
    }

    @Test
    fun textMustBeANonEmptyString() {
        val broken = listOf("\"\"", "7", "null", "[\"a\"]", "true").joinToString(",") { """{"type":"text","text":$it}""" }
        assertEquals(
            listOf(para(WORD)),
            parse("""{"type":"paragraph","content":[$broken,{"type":"text"},"字",null,${textJson(WORD)}]}"""),
        )
    }

    // ---------------------------------------------------------------- 图片

    @Test
    fun imagesNeedAnExactlyMatchingMediaOrigin() {
        val document = Json.parseToJsonElement(articleJson(paragraphJson(WORD), image("https://media.example.test/a.png"))).jsonObject
        val withImage = listOf(para(WORD), ArticleBlock.Image(ArticleInline.Image("https://media.example.test/a.png", "图")))
        assertEquals("没有配置来源就没有图", listOf(para(WORD)), parseConsentArticle(document))
        listOf("https://media.example.test", "https://media.example.test/").forEach {
            assertEquals(it, withImage, parseConsentArticle(document, setOf(it)))
        }
        listOf(
            "http://media.example.test",
            "https://media.example.test/img",
            "https://media.example.test:444",
            "https://user@media.example.test",
            "https://example.test",
            "media.example.test",
        ).forEach { assertEquals(it, listOf(para(WORD)), parseConsentArticle(document, setOf(it))) }
    }

    // ---------------------------------------------------------------- 未知节点、坏正文

    @Test
    fun unknownNodesAreDroppedWithTheirWholeSubtree() {
        val unknown = listOf("table", "codeBlock", "iframe", "script", "doc", "listItem", "text", "Paragraph", "")
        val dropped = unknown.map { block(it, paragraphJson("忽略")) }
        val untyped = """{"content":[${paragraphJson("忽略")}]}"""
        val inlineUnknown = """{"type":"paragraph","content":[{"type":"mention","content":[${textJson("忽略")}]},${textJson(WORD)}]}"""
        assertEquals(listOf(para(WORD)), parse(*dropped.toTypedArray(), untyped, "null", "\"字\"", "[]", inlineUnknown))
        assertEquals(
            "引用里也一样",
            listOf(ArticleBlock.Quote(listOf(para(WORD)))),
            parse(block("blockquote", *dropped.toTypedArray(), paragraphJson(WORD))),
        )
    }

    @Test
    fun aBodyWithNothingToReadIsBroken() {
        val broken =
            listOf(
                "{}",
                """{"type":"doc"}""",
                """{"type":"doc","content":null}""",
                """{"type":"doc","content":"字"}""",
                """{"type":["doc"],"content":[${paragraphJson(WORD)}]}""",
                articleJson(),
                articleJson("""{"type":"paragraph"}"""),
                articleJson(paragraphJson(" \\n\\u3000")),
                articleJson(RULE),
                articleJson(block("table", paragraphJson(WORD))),
                articleJson("""{"type":"paragraph","content":[$BREAK]}"""),
                articleJson(image("https://media.example.test/a.png")),
            )
        broken.forEach { assertNull(it, parseConsentArticle(Json.parseToJsonElement(it).jsonObject, setOf("https://media.example.test"))) }
    }

    // ---------------------------------------------------------------- 层数

    /** 参考实现最多 32 层：引用每层算 1，列表连同列表项算 2。 */
    @Test
    fun nestingIsCutAtTheSameDepthAsTheWebPage() {
        assertNotNull("31 层引用里的段落在第 32 层", parseConsentArticle(nested(31, QUOTE)))
        assertNull("第 33 层丢掉", parseConsentArticle(nested(32, QUOTE)))
        assertNotNull("15 层列表里的段落在第 31 层", parseConsentArticle(nested(15, "bulletList", "listItem")))
        assertNull("16 层列表里的段落在第 33 层", parseConsentArticle(nested(16, "bulletList", "listItem")))
    }

    @Test
    fun aVeryDeepBodyIsCutWithoutCrashing() {
        assertNull(parseConsentArticle(nested(VERY_DEEP, QUOTE)))
        assertNull(parseConsentArticle(nested(VERY_DEEP, "orderedList", "listItem")))
        val readable = Json.parseToJsonElement(paragraphJson(WORD)).jsonObject
        val deep = nested(VERY_DEEP, QUOTE).getValue("content") as JsonArray
        val mixed = JsonObject(mapOf("type" to JsonPrimitive("doc"), "content" to JsonArray(listOf(readable) + deep)))
        assertEquals("其余照常显示", listOf(para(WORD)), parseConsentArticle(mixed))
    }

    // ---------------------------------------------------------------- 工具

    private fun parse(vararg blocks: String) = parseConsentArticle(Json.parseToJsonElement(articleJson(*blocks)).jsonObject)

    private fun inline(marks: String): ArticleInline.Text {
        val block = parse("""{"type":"paragraph","content":[${textJson(WORD, marks)}]}""")!!.single() as ArticleBlock.Text
        return block.content.single() as ArticleInline.Text
    }

    private fun plain(text: String) = ArticleInline.Text(text, bold = false, italic = false, href = null)

    private fun para(text: String) = ArticleBlock.Text(listOf(plain(text)))

    private fun ConsentArticleRow.text() = ((block as ArticleBlock.Text).content.single() as ArticleInline.Text).text

    private fun block(
        type: String,
        vararg children: String,
    ) = """{"type":"$type","content":[${children.joinToString(",")}]}"""

    private fun list(
        type: String,
        vararg items: String,
    ) = block(type, *items)

    private fun item(vararg children: String) = block("listItem", *children)

    private fun link(href: String) = """{"type":"link","attrs":{"href":"$href"}}"""

    private fun image(src: String) = """{"type":"image","attrs":{"src":"$src","alt":"图"}}"""

    /** [times] 层 [types]（由外到内）里放一段正文。逐层拼对象，不经过文字。 */
    private fun nested(
        times: Int,
        vararg types: String,
    ): JsonObject {
        var node = Json.parseToJsonElement(paragraphJson(WORD)).jsonObject
        repeat(times) { types.reversed().forEach { type -> node = wrap(type, node) } }
        return wrap("doc", node)
    }

    private fun wrap(
        type: String,
        child: JsonObject,
    ) = JsonObject(mapOf("type" to JsonPrimitive(type), "content" to JsonArray(listOf(child))))

    private companion object {
        const val WORD = "正文"
        const val QUOTE = "blockquote"
        const val VERY_DEEP = 20_000
        const val BREAK = """{"type":"hardBreak"}"""
        const val RULE = """{"type":"horizontalRule"}"""
        const val BOLD = """{"type":"bold"}"""
        const val ITALIC = """{"type":"italic"}"""
    }
}
