package com.couli.app.shell

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConsentArticleTest {
    @Test
    fun rejectsUnreadableDocuments() {
        listOf(
            """{"type":"paragraph"}""",
            """{"type":"doc","content":{}}""",
            """{"type":"doc","content":[]}""",
            """{"type":"doc","content":[{"type":"paragraph","content":[{"type":"text","text":" "},{"type":"text","text":42}]}]}""",
            """{"type":"doc","content":[{"type":"heading","attrs":{"level":"1"},"content":[{"type":"text","text":"标题"}]}]}""",
        ).forEach { assertNull(parse(it)) }
    }

    @Test
    fun preservesAllowedHierarchyAndDropsUnknownSubtrees() {
        val expectedText = ArticleBlock.Text(listOf(text("正文"), ArticleInline.Break, text("说明")), heading = ArticleHeading.SECONDARY)
        val expectedList = ArticleBlock.ListBlock(ordered = false, items = listOf(listOf(expectedText)))
        val body =
            """
            {"type":"doc","content":[
              {"type":"unknown","content":[{"type":"paragraph","content":[{"type":"text","text":"忽略"}]}]},
              {"type":"blockquote","content":[{"type":"bulletList","content":[
                {"type":"paragraph","content":[{"type":"text","text":"忽略"}]},
                {"type":"listItem","content":[{"type":"heading","attrs":{"level":2},"content":[
                  {"type":"text","text":"正文"},{"type":"hardBreak"},{"type":"text","text":"说明"}
                ]}]}
              ]}]},
              {"type":"horizontalRule"}
            ]}
            """.trimIndent()

        assertEquals(listOf(ArticleBlock.Quote(listOf(expectedList)), ArticleBlock.Rule), parse(body))
    }

    @Test
    fun linksUseFirstValidMarkAndImagesRequireExactOrigins() {
        val body =
            """
            {"type":"doc","content":[
              {"type":"paragraph","content":[{"type":"text","text":"正文","marks":[
                {"type":"bold"},{"type":"italic"},{"type":"underline"},
                {"type":"link","attrs":{"href":"https://user:pass@example.test/policy"}},
                {"type":"link","attrs":{"href":"http://example.test/policy"}},
                {"type":"link","attrs":{"href":"HTTPS://EXAMPLE.TEST/policy"}},
                {"type":"link","attrs":{"href":"https://example.test/unused"}}
              ]}]},
              {"type":"image","attrs":{"src":"https://media.example.test/policy.png","alt":"图片"}},
              {"type":"image","attrs":{"src":"https://media.example.test:444/other.png"}},
              {"type":"image","attrs":{"src":"https://media.example.test.evil.test/other.png"}}
            ]}
            """.trimIndent()
        val expectedText = ArticleBlock.Text(listOf(ArticleInline.Text("正文", true, true, "https://example.test/policy")))
        val expectedImage = ArticleBlock.Image(ArticleInline.Image("https://media.example.test/policy.png", "图片"))

        assertEquals(listOf(expectedText), parse(body))
        assertEquals(listOf(expectedText, expectedImage), parse(body, setOf("https://media.example.test/")))
    }

    private fun parse(
        body: String,
        origins: Set<String> = emptySet(),
    ) = parseConsentArticle(Json.parseToJsonElement(body).jsonObject, origins)

    private fun text(value: String) = ArticleInline.Text(value, bold = false, italic = false, href = null)
}
