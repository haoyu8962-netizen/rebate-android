package com.couli.app.shell

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AgreementPageTest {
    @Test
    fun dateUsesShanghaiMidnightRegardlessOfSourceOffset() {
        assertEquals("2026-12-31", agreementDate("2026-12-31T15:59:59.999Z"))
        assertEquals("2027-01-01", agreementDate("2026-12-31T16:00:00Z"))
        assertEquals("2026-12-31", agreementDate("2027-01-01T00:30:00+09:00"))
        assertEquals("2026-01-02", agreementDate("2026-01-02T00:00:00+08:00"))
    }

    @Test
    fun missingOrInvalidPublicationTimeHasNoDate() {
        listOf("", "未知", "2026-02-30T00:00:00Z", "2026-12-01T12:00:00").forEach { assertNull(it, agreementDate(it)) }
    }

    @Test
    fun eachListKeepsItsOwnStartAndOnlyMarksTheFirstParagraph() {
        val inner = ordered("8", item("内一"), item("内二"))
        val outer = ordered("3", item("外一", inner), item("外二", paragraphJson("续段")))
        assertEquals(listOf("3.", "8.", "9.", "4.", null), markers(outer))
    }

    @Test
    fun absentAndInvalidStartsDefaultToOne() {
        listOf(null, "null", "0", "-2", "2.5", "\"7\"", "true", "{}", "[]").forEach { start ->
            assertEquals(start, listOf("1.", "2."), markers(ordered(start, item("甲"), item("乙"))))
        }
    }

    @Test
    fun nextNumberDoesNotOverflowTheLargestAllowedStart() {
        assertEquals(listOf("2147483647.", "2147483648."), markers(ordered(Int.MAX_VALUE.toString(), item("甲"), item("乙"))))
    }

    private fun markers(list: String): List<String?> {
        val body = Json.parseToJsonElement(articleJson(list)).jsonObject
        return consentArticleRows(checkNotNull(parseConsentArticle(body))).map { (it.insets.last() as ArticleInset.ListItem).marker }
    }

    private fun ordered(
        start: String?,
        vararg items: String,
    ): String {
        val attrs = start?.let { ""","attrs":{"start":$it}""" }.orEmpty()
        return """{"type":"orderedList"$attrs,"content":[${items.joinToString(",")}]}"""
    }

    private fun item(
        text: String,
        vararg children: String,
    ) = """{"type":"listItem","content":[${listOf(paragraphJson(text), *children).joinToString(",")}]}"""
}
