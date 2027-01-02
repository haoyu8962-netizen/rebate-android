package com.couli.core.home

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 首页契约（contracts/home-schema.json 快照）与本端对得上：包内首页、三端共用的页面用例都拿它核对，写错的字段查得出来。 */
class HomeSchemaTest {
    private val root =
        generateSequence(File(System.getProperty("user.dir") ?: ".").canonicalFile) { it.parentFile }
            .first { File(it, "contract.lock").isFile }

    private fun read(path: String): JsonObject = Json.parseToJsonElement(File(root, path).readText()).jsonObject

    private val schema = SchemaCheck(read("contracts/snapshot/contracts/home-schema.json"))

    /** `ttl_sec` 是服务端下发时才加上的；包内首页与用例写的是配置本身，核对时补上。`sectionItems` 是用例自带的商品数据，不是页面的一部分。 */
    private fun delivered(page: JsonObject) = JsonObject(page - "sectionItems" + ("ttl_sec" to JsonPrimitive(60)))

    private val bundled get() = delivered(read("core/generated/src/main/resources/default_home.json"))

    @Test
    fun theBundledHomeFollowsTheContract() = assertEquals(emptyList<String>(), schema.errors(bundled))

    @Test
    fun theSharedPagesFollowTheContractExceptTheListedOnes() {
        val off =
            read("specs/home-sdui-vectors.json")
                .getValue("goldenPages")
                .jsonObject
                .filterValues { schema.errors(delivered(it.jsonObject)).isNotEmpty() }
                .keys
        assertEquals(OFF_CONTRACT, off)
    }

    @Test
    fun aMisspeltOrWrongFieldIsCaught() {
        val text = bundled.toString()
        listOf(
            "\"columns\":" to "\"column\":",
            "\"version\":" to "\"versions\":",
            "\"sections\":" to "\"section\":",
            "\"page_key\":\"home\"" to "\"page_key\":1",
        ).forEach { (right, wrong) ->
            assertTrue("包内首页里有 $right", right in text)
            val broken = Json.parseToJsonElement(text.replaceFirst(right, wrong))
            assertTrue("$wrong 应当查得出来", schema.errors(broken).isNotEmpty())
        }
    }

    private companion object {
        /** 有意写坏的（mixed_bad、with_condition），和比契约早、字段还没跟上的（main_v3、guest_v3、feed_infinite）。 */
        val OFF_CONTRACT = setOf("main_v3", "guest_v3", "feed_infinite", "mixed_bad", "with_condition")
    }
}
