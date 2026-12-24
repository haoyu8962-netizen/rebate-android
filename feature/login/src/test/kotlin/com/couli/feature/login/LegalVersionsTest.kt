package com.couli.feature.login

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** 首启同意与登录共用的协议版本；读不出就报错，不悄悄按 1 上报（BR-ID-04、BR-ID-12）。 */
class LegalVersionsTest {
    @Test
    fun readsBothVersions() {
        assertEquals(LegalVersions(privacy = 7, agreement = 5), LegalVersions.parse(config("7", "5")))
    }

    @Test
    fun anUnreadableVersionFails() {
        val missing = listOf("", "[]", "{}", """{"legal":{"privacy":{"version":1}}}""")
        val wrong = listOf(config("0", "1"), config("1", "\"2\""), config("1", "null"))
        (missing + wrong).forEach { json -> assertThrows(json, IllegalStateException::class.java) { LegalVersions.parse(json) } }
    }

    private fun config(
        privacy: String,
        agreement: String,
    ) = """{"legal":{"privacy":{"version":$privacy,"min_version":1},"agreement":{"version":$agreement}}}"""
}
