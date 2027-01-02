package com.couli.core.clientcore

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 链接形态表的「上一次成功的版本」（BR-ATTR-29 细则「平台链接形态表」；规划/03 §4.3）：不能用的表不存下来，也不顶掉原来那份。
 * 能不能用由注入的判断决定（整表校验在 core:bridge），这里用「规则不为空」代替。
 */
class ConfigStoreLinkPatternsTest {
    private var disk: String? = null
    private val callbacks = ArrayDeque<(ConfigReply) -> Unit>()

    private fun store(
        bundled: String = body("bundled", 1),
        usable: (JsonObject) -> Boolean = { (it["rules"] as JsonArray).isNotEmpty() },
    ) = ConfigStore(
        readFile = { disk },
        writeFile = { disk = it },
        fetcher = { _, done -> callbacks += done },
        clock = { 0L },
        bundled = bundled,
        linkPatternsUsable = usable,
    )

    private fun ConfigStore.receive(reply: ConfigReply) {
        onForeground()
        callbacks.removeFirst()(reply)
    }

    private fun ConfigStore.receive(body: String) = receive(ConfigReply(ConfigReply.OK, body, "\"e\""))

    private fun ConfigStore.versions() =
        linkPatternLayers().map { layer ->
            val version = ConfigResolver.parseObject(layer)?.get("version") as JsonPrimitive
            version.content
        }

    @Test
    fun anUnusableTableNeitherReplacesNorIsStoredOverTheLastGoodOne() {
        val store = store()
        store.receive(body("good", 1))
        store.receive(body("empty", 0))
        assertEquals(listOf("good", "bundled"), store.versions())
        store.receive(ConfigReply(ConfigReply.NOT_MODIFIED, null, null))
        assertEquals("304 之后", listOf("good", "bundled"), store.versions())
        assertEquals("重开后", listOf("good", "bundled"), store().also { it.loadLocal() }.versions())
    }

    @Test
    fun anUnusableTableAlreadyInTheFileIsNotUsed() {
        store(usable = { true }).receive(body("empty", 0))
        assertEquals(listOf("bundled"), store().also { it.loadLocal() }.versions())
    }

    @Test
    fun withoutAnyUsableTableNothingIsGiven() {
        val store = store(bundled = body("bundled", 0))
        store.receive(body("empty", 0))
        assertEquals(emptyList<String>(), store.versions())
        assertNull(store.linkPatterns())
    }

    private companion object {
        fun body(
            version: String,
            rules: Int,
        ) = """{"link_patterns":{"version":"$version","rules":[${List(rules) { "{}" }.joinToString(",")}]}}"""
    }
}
