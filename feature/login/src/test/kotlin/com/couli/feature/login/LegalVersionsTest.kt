package com.couli.feature.login

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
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

    /** 当前版本：每一项各取包内与线上较高的；线上缺失、不是正整数时用包内的（BR-ID-11 细则「包内协议副本」）。 */
    @Test
    fun theCurrentVersionIsTheHigherOfBundledAndOnlinePerItem() {
        val bundled = LegalVersions(privacy = 3, agreement = 3)
        val cases =
            mapOf(
                config("4", "2") to LegalVersions(4, 3),
                config("2", "5") to LegalVersions(3, 5),
                config("0", "\"9\"") to bundled,
                """{"legal":{"privacy":{"version":4}}}""" to LegalVersions(4, 3),
                """{"legal":[]}""" to bundled,
                "{}" to bundled,
            )
        cases.forEach { (json, expected) -> assertEquals(json, expected, bundled.raisedBy(Json.parseToJsonElement(json).jsonObject)) }
    }

    private fun config(
        privacy: String,
        agreement: String,
    ) = """{"legal":{"privacy":{"version":$privacy,"min_version":1},"agreement":{"version":$agreement}}}"""
}
