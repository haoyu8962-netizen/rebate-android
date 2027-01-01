package com.couli.core.bridge

import com.couli.core.clientcore.ClientEvents
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 网页可报的事件与事件表（contracts/snapshot 的 events）逐个对得上：表里加了事件、字段或取值而 [BridgeEvents] 没跟上，这里报红。字符串属性只收
 * 短标识与注册域，链接、口令、文案进不来（事件表各字段的 note；规划/03 §4.7）。
 */
class BridgeEventsTest {
    @Test
    fun everyDeclaredFieldOfEveryEventIsTaken() {
        assertEquals("前提：生成的事件名与事件表一致", TABLE.keys, ClientEvents.names.toSet())
        for ((name, fields) in TABLE) {
            val props = JsonObject(fields.mapValues { sample(it.key, it.value) })
            val event = checkNotNull(of(name, props)) { "$name 带齐声明过的字段应该收下" }
            assertEquals(name, event.name)
            assertEquals("$name 的字段", fields.keys, event.fields.keys)
            for ((key, value) in props - NATIVE.keys) assertEquals("$name.$key", value, event.fields[key])
        }
    }

    @Test
    fun everyValueOfEveryChoiceIsTaken() {
        for ((name, fields) in TABLE) {
            val props = fields.mapValues { sample(it.key, it.value) }
            for ((key, spec) in fields) {
                val values = spec["values"]?.jsonArray ?: continue
                for (value in values) assertNotNull("$name.$key = $value", of(name, JsonObject(props + (key to value))))
            }
        }
    }

    @Test
    fun leavingOutAnyRequiredFieldIsRefusedExceptTheTwoNativeOnes() {
        for ((name, fields) in TABLE) {
            val props = JsonObject(fields.mapValues { sample(it.key, it.value) })
            for (key in fields.filterValues { it["required"] == JsonPrimitive(true) }.keys) {
                val event = of(name, JsonObject(props - key))
                if (key in
                    NATIVE
                ) {
                    assertEquals("$name.$key", NATIVE[key], event?.fields?.get(key)?.content)
                } else {
                    assertNull("$name.$key", event)
                }
            }
        }
    }

    /** 这两项的值在原生手里（03 §4.7）：网页带了也不采用；类型不对照样拒绝。 */
    @Test
    fun thePageCannotChooseTheNativeVersions() {
        for (key in NATIVE.keys) {
            val props = TABLE.getValue(CARD_ERROR).mapValues { sample(it.key, it.value) }
            val event = of(CARD_ERROR, JsonObject(props + (key to JsonPrimitive("forged"))))
            assertEquals(NATIVE[key], event?.fields?.get(key)?.content)
            assertNull(of(CARD_ERROR, JsonObject(props + (key to JsonPrimitive(1)))))
        }
    }

    /** 每个自由字符串字段都登记过真实取值；事件表加了新的，先定它怎么校验、补进 [LEGAL]。 */
    @Test
    fun everyFreeTextFieldHasItsRealValuesListed() {
        assertEquals(LEGAL.keys, TEXT_FIELDS.map { it.second }.toSet())
    }

    @Test
    fun theValuesReallyUsedAreTaken() {
        val refused =
            TEXT_FIELDS.flatMap { (event, field) ->
                LEGAL.getValue(field).filter { with(event, field, it) == null }.map { "$event.$field=$it" }
            }
        assertEquals("不误拒", emptyList<String>(), refused)
    }

    @Test
    fun everyRouteAndBridgeMethodInTheContractIsTaken() {
        val routes = contract("routes.json").getValue("routes").jsonObject.keys
        val methods = contract("bridge.schema.json").getValue("methods").jsonObject.keys
        assertEquals(emptyList<String>(), routes.filter { with("route_entry_blocked", "route", it) == null })
        assertEquals(emptyList<String>(), methods.filter { with("bridge_call", "method", it) == null })
    }

    /** 整条拒绝，不是去掉这一项再收。 */
    @Test
    fun linksTokensAndCopyAreRefusedInEveryFreeTextField() {
        val taken =
            TEXT_FIELDS.flatMap { (event, field) ->
                NOT_IDENTIFIERS.filter { with(event, field, it) != null }.map { "$event.$field=$it" }
            }
        assertEquals(emptyList<String>(), taken)
    }

    /** 编号最长 64（契约 Id），帧类型名超过 64 只取前 64（agent_stream_unknown_event.type）。 */
    @Test
    fun identifiersStopAtSixtyFourCharacters() {
        val fields = TEXT_FIELDS.filter { it.second != DOMAIN && it.second != RELEASE }
        assertEquals("64 个收", emptyList<Any>(), fields.filter { (event, field) -> with(event, field, "a".repeat(ID_MAX)) == null })
        assertEquals("65 个不收", emptyList<Any>(), fields.filter { (event, field) -> with(event, field, "a".repeat(ID_MAX + 1)) != null })
    }

    /** H5 版本号由发布方定（契约只要求非空）：带构建号的、比编号长的都收，最长 128。 */
    @Test
    fun releasesMayCarryABuildNumber() {
        val fields = TEXT_FIELDS.filter { it.second == RELEASE }
        assertEquals("前提：由网页填 h5_release 的事件数：$fields", RELEASE_EVENTS, fields.size)
        val longest = "1".repeat(RELEASE_MAX)
        for (taken in listOf(RELEASE_WITH_BUILD, "1.0.0-rc.1+5911ecb", longest)) {
            assertEquals("收 $taken", emptyList<Any>(), fields.filter { (event, field) -> with(event, field, taken) == null })
        }
        assertEquals("129 个不收", emptyList<Any>(), fields.filter { (event, field) -> with(event, field, longest + "1") != null })
    }

    /** 只收注册域本身：带协议、端口、路径、参数的，更深的子域，IP，大写都不收。 */
    @Test
    fun onlyTheRegisteredDomainItselfIsTaken() {
        for (domain in LEGAL.getValue(DOMAIN)) assertEquals("前提：$domain 是注册域", domain, NavHostSample.registeredDomain(domain))
        val others =
            listOf(
                "https://example.test",
                "https://example.test/p/1?t=7f3a",
                "//example.test",
                "example.test/",
                "example.test/p/1",
                "example.test?t=7f3a",
                "example.test#a",
                "example.test:443",
                "user@example.test",
                "www.example.test",
                "a.b.example.test",
                "m.shop.com.cn",
                "Example.test",
                "example.test.",
                ".example.test",
                ".test",
                "example..test",
                "*.example.test",
                "localhost",
                "success",
                "10.0.0.1",
                "127.1",
                "::1",
                "[::1]",
                "例子.test",
                "example。test",
                "${"a".repeat(LABEL_MAX + 1)}.test",
            )
        assertEquals(emptyList<String>(), others.filter { with("external_page_nav_host", DOMAIN, it) != null })
    }

    /** [event] 带齐合规的属性，只把 [field] 换成 [value]。 */
    private fun with(
        event: String,
        field: String,
        value: String,
    ) = of(event, JsonObject(TABLE.getValue(event).mapValues { sample(it.key, it.value) } + (field to JsonPrimitive(value))))

    private fun of(
        name: String,
        props: JsonObject,
    ) = BridgeEvents.of(name, props, PAGE, NATIVE.getValue("bridge_version"), NATIVE.getValue("config_version"))

    private fun sample(
        field: String,
        spec: JsonObject,
    ): JsonElement =
        when (val type = spec["type"]?.jsonPrimitive?.content) {
            "enum" -> spec.getValue("values").jsonArray.last()
            "integer" -> JsonPrimitive(7)
            "boolean" -> JsonPrimitive(false)
            "string" -> JsonPrimitive(NATIVE[field] ?: checkNotNull(LEGAL[field]) { "$field 是新的字符串字段：先定它怎么校验，补进 LEGAL" }.first())
            else -> error("事件表有没见过的类型：$type")
        }

    private companion object {
        const val PAGE = "Help"
        const val CARD_ERROR = "sdui_card_error"
        val NATIVE = mapOf("bridge_version" to "9", "config_version" to "c-1")

        const val DOMAIN = "registered_domain"
        const val ID_MAX = 64

        /** 主机名一段最长 63（RFC 1035）。 */
        const val LABEL_MAX = 63
        private const val UUID = "0199a3b4-5c6d-7e8f-9a0b-1c2d3e4f5a71"

        /** 自由字符串字段 → 各端、契约与契约用例里真实出现的取值。 */
        const val RELEASE = "h5_release"
        const val RELEASE_WITH_BUILD = "1.4.2+build.7"
        const val RELEASE_MAX = 128
        const val RELEASE_EVENTS = 6

        val LEGAL: Map<String, List<String>> =
            mapOf(
                "type" to listOf("goods_grid", "product_card", "text.delta", "unknown"),
                "reason" to listOf("missing_field", "type_mismatch", "block_missing", "decode_failed"),
                "schema_version" to listOf("1", "12", "unknown"),
                "h5_release" to listOf("h5-2026.11.13-1", "h5-2026.12.31", "stable-v1", "canary-v2", "unknown", RELEASE_WITH_BUILD),
                "result" to listOf("success", "failed"),
                "stage" to listOf("generate", "copy", "save_images", "handoff"),
                "run_id" to listOf(UUID, "run-1"),
                "message_id" to listOf(UUID, "msg_1"),
                "attempt_id" to listOf(UUID),
                "link_id" to listOf(UUID),
                // 百川的错误码是数字，可以是负数；也有字母写法
                "sdk_error_code" to listOf("10010", "-1", "-102", "synthetic"),
                "route" to listOf("ProductDetail"),
                "method" to listOf("share.open"),
                DOMAIN to
                    listOf(
                        "example.test",
                        "shop.com.cn",
                        "a-b.test",
                        "360.test",
                        "xn--fsqu00a.test",
                        "${"a".repeat(LABEL_MAX)}.test",
                    ),
            )

        /** 不是标识的内容：链接、带符号的口令、文案、空白与不可见字符。 */
        val NOT_IDENTIFIERS =
            listOf(
                "",
                " ",
                "two words",
                "success ",
                " success",
                "success\n",
                "a\tb",
                "https://example.com/p/1?t=7f3a",
                "couli://open",
                "//example.com",
                "example.com/p",
                "a?b",
                "a&b=c",
                "a#b",
                "a%2Fb",
                "分享成功",
                "复制这段话AbC123xyz",
                "￥AbC123xyz￥",
                "\$AbC123xyz\$",
                "(AbC123xyz)",
                "ｓｕｃｃｅｓｓ",
                "suc\u200Bcess",
            )

        /** 事件名 to 字段名：值由网页给的字符串字段。 */
        val TEXT_FIELDS: List<Pair<String, String>> by lazy {
            TABLE.flatMap { (event, fields) ->
                fields.filter { (field, spec) -> spec["type"] == JsonPrimitive("string") && field !in NATIVE }.keys.map { event to it }
            }
        }

        val REPO: File by lazy {
            val start = File(checkNotNull(System.getProperty("user.dir"))).canonicalFile
            checkNotNull(generateSequence(start) { it.parentFile }.firstOrNull { File(it, "contract.lock").isFile })
        }

        fun contract(name: String): JsonObject =
            Json.parseToJsonElement(File(REPO, "contracts/snapshot/contracts/$name").readText()).jsonObject

        val TABLE: Map<String, Map<String, JsonObject>> by lazy {
            val root = Json.parseToJsonElement(File(REPO, "contracts/snapshot/specs/events.json").readText()).jsonObject
            root.getValue("events").jsonObject.mapValues { (_, event) ->
                event.jsonObject
                    .getValue("fields")
                    .jsonObject
                    .mapValues { it.value.jsonObject }
            }
        }
    }
}
