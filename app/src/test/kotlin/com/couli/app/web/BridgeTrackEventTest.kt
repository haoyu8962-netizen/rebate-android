package com.couli.app.web

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.bridge.BridgeProtocol
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * 桥 track.event 的参数约束（规划/04 §9）：名字必须在事件表（specs/events.yaml）里，属性只收该事件声明过的标量字段，整条不超过 4 KiB；不满足回 90002、
 * 记 bridge_call，事件本身不采集。字符串属性只收短标识与注册域，链接、口令、
 * 文案不进埋点（事件表各字段的 note）。bridge_version、config_version 由原生补，h5_release、schema_version 由 H5 自己填（03 §4.7「诊断字段」）。
 * 期望值直接读契约快照里的事件表，不从生成代码反推。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
@LooperMode(LooperMode.Mode.PAUSED)
class BridgeTrackEventTest {
    private val fixture = Fx24BridgeFixture(page = "Help")

    @Before
    fun start() = fixture.start()

    @After
    fun close() = fixture.close()

    @Test
    fun aBrokenCardIsRecordedWithEverythingThePageSentAndTheNativeVersions() {
        val props =
            json(
                """{"type":"goods_grid","version":3,"page_version":12,"reason":"decode_failed",
                "schema_version":"3","h5_release":"h5-2026.12.31"}""",
            )
        assertEquals(0, track("sdui_card_error", props))
        assertEquals("采集一条", 1, collected().size)
        val event = collected().single()
        for ((key, value) in props) assertEquals(key, value, event[key])
        assertEquals(BridgeProtocol.contractVersion.toString(), event.text("bridge_version"))
        assertEquals("线上配置还没拉到时没有版本", "unknown", event.text("config_version"))
        assertEquals("能分清是哪个 H5 页", "Help", event.text("page"))
    }

    @Test
    fun everyEventInTheTableCanBeReportedWithItsRequiredFields() {
        val results = EVENTS.keys.associateWith { track(it, valid(it)) }
        assertEquals(EVENTS.keys.associateWith { 0 }, results)
        val events = fixture.trackedEvents().associateBy { it.text("name") }
        assertEquals("每个事件都采集到", EVENTS.keys, events.keys)
        for (name in EVENTS.keys) {
            for ((key, value) in valid(name)) assertEquals("$name.$key", value, events.getValue(name)[key])
        }
    }

    @Test
    fun namesOutsideTheTableAreRefused() {
        val names =
            listOf(
                "conformance_probe",
                "Click",
                "click ",
                "page-view",
                "funnel_first_order",
                "funnel_first_order.paid",
                "event_id",
                "user_id",
            )
        for (name in names) assertRefused(name, JsonObject(emptyMap()))
    }

    @Test
    fun undeclaredFieldsAreRefused() {
        assertRefused("click", json("""{"foo":"bar"}"""))
        assertRefused("page_view", json("""{"title":"x"}"""))
        assertRefused("sdui_card_error", JsonObject(valid("sdui_card_error") + ("url" to JsonPrimitive("https://example.com/"))))
        // 公共字段由原生补，不能由网页改写
        for (common in listOf("page", "user_id", "device_id", "name", "channel")) {
            assertRefused("click", JsonObject(mapOf(common to JsonPrimitive("forged"))))
        }
    }

    @Test
    fun valuesOfTheWrongTypeAreRefused() {
        val wrong =
            listOf(
                Triple("sdui_card_error", "type", JsonPrimitive(5)),
                Triple("sdui_card_error", "reason", JsonPrimitive(true)),
                Triple("sdui_card_error", "version", JsonPrimitive("3")),
                Triple("sdui_card_error", "version", JsonPrimitive(1.5)),
                Triple("sdui_card_error", "reason", JsonNull),
                Triple("sdui_card_error", "reason", JsonArray(listOf(JsonPrimitive("a")))),
                Triple("sdui_card_error", "reason", json("""{"a":1}""")),
                Triple("share_save_images", "total", JsonPrimitive("2")),
                Triple("share_copy", "kind", JsonPrimitive("everything")),
                Triple("share_copy", "kind", JsonPrimitive("LINK_ONLY")),
                Triple("external_page_nav_host", "hit", JsonPrimitive("true")),
                Triple("external_page_nav_host", "hit", JsonPrimitive(1)),
            )
        for ((name, field, value) in wrong) assertRefused(name, JsonObject(valid(name) + (field to value)), "$name.$field = $value")
    }

    @Test
    fun missingRequiredFieldsAreRefused() {
        for (field in listOf("type", "reason")) assertRefused("sdui_card_error", JsonObject(valid("sdui_card_error") - field), field)
        assertRefused("share_copy", JsonObject(emptyMap()))
        // 只在某种取值下必填的字段（events.yaml required_when）
        val startup = mapOf("phase" to "startup", "union_platform" to "taobao", "step" to "sdk")
        val failed = JsonObject((startup + ("result" to "failed")).mapValues { JsonPrimitive(it.value) })
        assertRefused("link_jump", failed, "失败要带原因")
        assertEquals(0, track("link_jump", JsonObject(failed + ("failure_reason" to JsonPrimitive("sdk_init_failed")))))
    }

    @Test
    fun anOversizedEventIsRefusedByBytesNotCharacters() {
        val base = valid("sdui_card_error")

        fun reason(text: String) = JsonObject(base + ("reason" to JsonPrimitive(text)))
        assertRefused("sdui_card_error", reason("a".repeat(LIMIT + 1)), "超过 4 KiB")
        assertRefused("sdui_card_error", reason("错".repeat(LIMIT / 3 + 1)), "字数没到、字节超过")
        // 网页带的原生版本号不采用，但照样算进整条的大小
        val notAdopted = JsonObject(base + ("config_version" to JsonPrimitive("a".repeat(LIMIT + 1))))
        assertEquals("不采用的也算", 90002, track("sdui_card_error", notAdopted))
        assertEquals("不采集", emptyList<JsonObject>(), collected())
        assertEquals("没超过的照收", 0, track("sdui_card_error", reason("a".repeat(ID_MAX))))
    }

    /** 整条拒绝：不采集，被拒的记录里也没有网页传来的内容。 */
    @Test
    fun linksTokensAndCopyNeverEnterTheQueue() {
        val slipped =
            listOf(
                Triple("external_page_nav_host", "registered_domain", "https://example.com/p/1?t=7f3a"),
                Triple("external_page_nav_host", "registered_domain", "shop.example.com"),
                Triple("share_generate", "result", "https://example.com/s/7f3a"),
                Triple("share_cancel", "stage", "￥AbC123xyz￥"),
                Triple("sdui_card_error", "reason", "卡片打不开"),
                Triple("sdui_card_error", "h5_release", "h5 release"),
                Triple("agent_stream_unknown_event", "type", "text delta"),
                Triple("agent_stream_seq_gap", "run_id", "run/1"),
                Triple("route_entry_blocked", "route", "ProductDetail?id=7f3a"),
                Triple("bridge_call", "method", "share.open?url=7f3a"),
            )
        val codes = slipped.map { (name, field, value) -> track(name, JsonObject(valid(name) + (field to JsonPrimitive(value)))) }
        assertEquals(slipped.map { it to 90002 }, slipped.zip(codes))
        assertEquals("不采集", emptyList<JsonObject>(), collected())
        assertEquals(
            "每次被拒记一条",
            List(slipped.size) { METHOD to "90002" },
            fixture.bridgeEvents().map { it.text("method") to it.text("code") },
        )
        val queued = fixture.trackedEvents().flatMap { event -> event.keys.mapNotNull { event[it].toString().trim('"') } }
        assertEquals("队列里没有这些内容", emptyList<String>(), slipped.map { it.third }.filter { it in queued })
    }

    @Test
    fun aRegisteredDomainIsQueuedAsGiven() {
        for (domain in listOf("example.test", "shop.com.cn")) {
            assertEquals(
                domain,
                0,
                track(
                    "external_page_nav_host",
                    JsonObject(valid("external_page_nav_host") + ("registered_domain" to JsonPrimitive(domain))),
                ),
            )
        }
        assertEquals(listOf("example.test", "shop.com.cn"), collected().map { it.text("registered_domain") })
    }

    /** 这些事件「字段待定」：不带属性照常收，带空对象也一样。 */
    @Test
    fun eventsWithoutFieldsStillWork() {
        for (name in listOf("page_view", "exposure", "click", "search", "convert", "h5_white_screen")) {
            assertEquals(name, 0, track(name, JsonObject(emptyMap())))
        }
        val withoutProps = fixture.call(METHOD, buildJsonObject { put("name", "click") })
        assertEquals(0, withoutProps.getValue("code").jsonPrimitive.int)
        assertEquals(7, collected().size)
        assertEquals(setOf("Help"), collected().map { it.text("page") }.toSet())
    }

    private fun track(
        name: String,
        props: JsonObject,
    ): Int {
        val params =
            buildJsonObject {
                put("name", name)
                put("props", props)
            }
        val reply = fixture.call(METHOD, params)
        return reply.getValue("code").jsonPrimitive.int
    }

    private fun assertRefused(
        name: String,
        props: JsonObject,
        label: String = name,
    ) {
        val collectedBefore = collected().size
        val rejectedBefore = fixture.bridgeEvents().size
        assertEquals(label, 90002, track(name, props))
        assertEquals("$label：不采集", collectedBefore, collected().size)
        val rejected = fixture.bridgeEvents().drop(rejectedBefore)
        assertEquals("$label：被拒记一条 bridge_call", listOf(METHOD to "90002"), rejected.map { it.text("method") to it.text("code") })
        assertFalse("$label：不带网页传来的内容", rejected.any { event -> props.keys.any { it !in BRIDGE_CALL_KEYS && it in event } })
    }

    /** 除 bridge_call 之外采集到的事件。 */
    private fun collected(): List<JsonObject> = fixture.trackedEvents().filter { it.text("name") != "bridge_call" }

    private fun JsonObject.text(key: String): String? = get(key)?.jsonPrimitive?.content

    /** 按事件表给 [event] 造一份合规属性：必填的都有，条件必填的满足条件时才带；原生补的两项不带。 */
    private fun valid(event: String): JsonObject {
        val fields = EVENTS.getValue(event)["fields"]?.jsonObject.orEmpty()
        val out = linkedMapOf<String, JsonElement>()
        for ((name, spec) in fields) {
            if (name !in NATIVE_FIELDS && spec.jsonObject["required"] == JsonPrimitive(true)) out[name] = sample(name, spec.jsonObject)
        }
        for ((name, spec) in fields) {
            val condition = spec.jsonObject["required_when"]?.jsonObject ?: continue
            if (condition.all { (key, value) -> out[key] == value }) out[name] = sample(name, spec.jsonObject)
        }
        return JsonObject(out)
    }

    private fun sample(
        field: String,
        spec: JsonObject,
    ): JsonElement =
        when (val type = spec.text("type")) {
            "enum" -> spec.getValue("values").jsonArray.first()
            "integer" -> JsonPrimitive(1)
            "boolean" -> JsonPrimitive(true)
            "string" -> JsonPrimitive(if (field == "registered_domain") "example.test" else "v")
            else -> error("事件表有没见过的类型：$type")
        }

    private companion object {
        const val METHOD = "track.event"
        const val LIMIT = 4 * 1024
        const val ID_MAX = 64
        val NATIVE_FIELDS = setOf("bridge_version", "config_version")
        val BRIDGE_CALL_KEYS = setOf("name", "page", "user_id", "device_id", "channel", "schema_version", "h5_release")

        fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

        val EVENTS: Map<String, JsonObject> by lazy {
            val start = File(checkNotNull(System.getProperty("user.dir"))).canonicalFile
            val repo = checkNotNull(generateSequence(start) { it.parentFile }.firstOrNull { File(it, "contract.lock").isFile })
            val table = json(File(repo, "contracts/snapshot/specs/events.json").readText()).getValue("events").jsonObject
            table.mapValues { it.value.jsonObject }.also { assertTrue(it.isNotEmpty()) }
        }
    }
}
