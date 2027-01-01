package com.couli.core.me

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 设置页从 `/v1/config` 取的两样：昵称限制、自助换号开关。 */
class SettingsLimitsTest {
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun limits(block: String) = NicknameLimits.of(json("""{"nickname":$block}"""))

    @Test
    fun nicknameLimitsNeedAllThreePositiveNumbers() {
        assertEquals(NicknameLimits(2, 10, 5), limits("""{"min_len":2,"max_len":10,"monthly_limit":5}"""))
        assertNull(NicknameLimits.of(null))
        assertNull(NicknameLimits.of(json("{}")))
        listOf(
            "null",
            "[]",
            """{"min_len":1,"max_len":16}""",
            """{"min_len":0,"max_len":16,"monthly_limit":3}""",
            """{"min_len":1,"max_len":"16","monthly_limit":3}""",
            """{"min_len":1,"max_len":16.5,"monthly_limit":3}""",
            """{"min_len":1,"max_len":null,"monthly_limit":3}""",
            """{"min_len":9,"max_len":8,"monthly_limit":3}""",
        ).forEach { assertNull(it, limits(it)) }
    }

    @Test
    fun nicknameCheckFollowsTheLimits() {
        val limits = NicknameLimits(2, 4, 3)
        assertFalse(NicknameInput.model("旧", "一", limits).saveEnabled)
        assertTrue(NicknameInput.model("旧", "一二", limits).saveEnabled)
        assertTrue(NicknameInput.model("旧", " 一二三四 ", limits).saveEnabled)
        assertFalse(NicknameInput.model("旧", "一二三四五", limits).saveEnabled)
        assertTrue("没取到配置时上限 16", NicknameInput.model("旧", "一".repeat(16)).saveEnabled)
        assertFalse(NicknameInput.model("旧", "一".repeat(17)).saveEnabled)
    }

    @Test
    fun phoneChangeIsOffOnlyForAnExplicitFalse() {
        fun on(value: String) = PhoneChangeSwitch.isOn(json("""{"features":{"flags":{"account.phone_change_enabled":$value}}}"""))
        assertFalse(on("false"))
        listOf("true", "null", "\"false\"", "0", "{}").forEach { assertTrue(it, on(it)) }
        listOf("{}", """{"features":null}""", """{"features":{"flags":[]}}""", """{"features":{"flags":{}}}""")
            .forEach { assertTrue(it, PhoneChangeSwitch.isOn(json(it))) }
        assertTrue(PhoneChangeSwitch.isOn(null))
    }
}
