package com.couli.feature.web

import org.junit.Assert.assertEquals
import org.junit.Test

class DocumentTitleTest {
    @Test
    fun addressesAreNotTitles() {
        listOf(
            "",
            "  ",
            "about:blank",
            URL,
            "HTTP://other.example.test/x",
            "h5.example.test",
            "h5.example.test/help?article_id=a",
            "H5.example.test/help",
        ).forEach { assertEquals("「$it」", "", documentTitle(it, URL)) }
    }

    @Test
    fun realTitlesAreKept() {
        listOf("帮助中心", "h5.example.tests are fun", "双 12 会场 https", "a/b").forEach { assertEquals(it, documentTitle(" $it ", URL)) }
        assertEquals("还没有地址", "帮助中心", documentTitle("帮助中心", null))
    }

    private companion object {
        const val URL = "https://h5.example.test/help?article_id=a"
    }
}
