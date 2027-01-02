package com.couli.core.clipboard

import com.couli.core.clientcore.BundledConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 粘贴识别的白名单与包里自带的链接规则（BR-ATTR-29 的平台链接形态表）说的是同一批平台：规则里的商品与分享链接，粘贴时都认成同一个平台。 */
class BundledLinkRulesClipboardTest {
    @Test
    fun everyProductAndShareHostInThePackageIsRecognizedAsTheSamePlatform() {
        val rules =
            Json
                .parseToJsonElement(BundledConfig.dataJson)
                .jsonObject
                .getValue("link_patterns")
                .jsonObject
                .getValue("rules")
                .jsonArray
                .map { it.jsonObject }
                .filter { it.getValue("category").jsonPrimitive.content in setOf("product", "promo") }
        val expected =
            rules
                .flatMap { rule ->
                    rule.getValue("hosts").jsonArray.map { it.jsonPrimitive.content to rule.getValue("platform").jsonPrimitive.content }
                }.toMap()
        assertEquals("包里有三个平台的规则", setOf("taobao", "jd", "pdd"), expected.values.toSet())
        val actual = expected.mapValues { (host, _) -> ClipboardHostPolicy.check("https://$host/a", ClipboardRules.defaults).platform }
        assertEquals(expected, actual)
        assertTrue("普通网页不认", !ClipboardHostPolicy.check("https://www.example.com/a", ClipboardRules.defaults).allowed)
    }
}
