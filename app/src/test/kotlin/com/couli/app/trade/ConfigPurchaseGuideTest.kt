package com.couli.app.trade

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 后台配置的授权说明与下单须知开关（/v1/config 的 auth_tips、jump_tip；BR-TEXT-12）：认不出的都按没有配置。 */
class ConfigPurchaseGuideTest {
    private fun guide(config: String?) = ConfigPurchaseGuide { config?.let { Json.parseToJsonElement(it).jsonObject } }

    private fun tips(value: String) = guide("""{"auth_tips":{"taobao":$value}}""").authTips("taobao")

    private fun claims(value: String) = guide("""{"jump_tip":{"taobao":$value}}""").claimsEnabled("taobao")

    @Test fun theConfiguredTextIsUsedOneSentencePerLine() {
        assertEquals(listOf("第一条", "第二条"), tips(""""第一条\n\n 第二条 """"))
        assertEquals(listOf("第一条", "第二条"), tips("""["第一条","","第二条"]"""))
    }

    @Test fun anythingElseMeansNotConfigured() {
        for (value in listOf("null", "1", "true", """""""", """"  """", "[]", "[1,null]", """{"text":"第一条"}""")) {
            assertEquals(value, emptyList<String>(), tips(value))
        }
        for (config in listOf(null, "{}", """{"auth_tips":{}}""", """{"auth_tips":"第一条"}""", """{"auth_tips":{"pdd":"别的平台"}}""")) {
            assertEquals("$config", emptyList<String>(), guide(config).authTips("taobao"))
        }
    }

    @Test fun theSwitchIsOffUnlessItIsExactlyTrue() {
        assertTrue(claims("""{"claims_enabled":true}"""))
        for (value in listOf(
            "null",
            "true",
            "{}",
            """{"claims_enabled":false}""",
            """{"claims_enabled":"true"}""",
            """{"claims_enabled":1}""",
        )) {
            assertFalse(value, claims(value))
        }
        for (config in listOf(null, "{}", """{"jump_tip":{}}""", """{"jump_tip":{"pdd":{"claims_enabled":true}}}""")) {
            assertFalse("$config", guide(config).claimsEnabled("taobao"))
        }
    }
}
