package com.couli.core.clientcore

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 配置过期（02 §10、03 §4.3；04 §10.1 lkg_max_age_sec）：过期或只有包内默认时购买按维护中、AI 入口关，其余照常，拉到一次就恢复；
 * 判出过期以后只有拉到才恢复。
 */
class ConfigStoreExpiryTest {
    private var file: String? = null
    private var now = 1_000_000_000_000L
    private val replies = ArrayDeque<(ConfigReply) -> Unit>()

    private fun store() =
        ConfigStore(
            readFile = { file },
            writeFile = { file = it },
            fetcher = { _, done -> replies.addLast(done) },
            clock = { now },
            bundled = BundledConfig.dataJson,
            enforceMaxAge = true,
        )

    private fun ok(body: String = body()) = replies.removeFirst()(ConfigReply(ConfigReply.OK, body, "\"1\""))

    private fun unchanged() = replies.removeFirst()(ConfigReply(ConfigReply.NOT_MODIFIED, null, null))

    private fun fail() = replies.removeFirst()(ConfigReply(ConfigReply.FAILURE, null, null))

    private fun body(
        maxAge: String? = null,
        texts: String = "{}",
    ): String {
        val limit = maxAge?.let { ""","lkg_max_age_sec":$it""" }.orEmpty()
        return """{"dict_version":"7","features":{"flags":{"agent.entry.visible":true,"clipboard.enabled.taobao":true},""" +
            """"platform_status":{"taobao":"on","jd":"on","pdd":"not_launched"},"search_status":{"taobao":"on"}},""" +
            """"agent":{"enabled":true,"filing_text":"备案"},"texts":$texts,"help_links":{"a":1}$limit}"""
    }

    /** 上一次打开时拉到过 [body]，过了 [later] 毫秒再冷启动（拉取还没有结果）。 */
    private fun reopened(
        body: String = body(),
        later: Long,
    ): ConfigStore {
        store().onColdStart()
        ok(body)
        now += later
        return store().also { it.onColdStart() }
    }

    private fun ConfigStore.assertClosed() {
        assertTrue(expired)
        assertEquals("maintenance", purchaseStatus("taobao"))
        assertEquals("maintenance", purchaseStatus("jd"))
        assertEquals("还没开放的平台照旧说没开放", "not_launched", purchaseStatus("pdd"))
        assertEquals("配置里没列出的平台也不能买", "maintenance", purchaseStatus("vip"))
        assertEquals(JsonPrimitive(false), flag("agent.entry.visible"))
        assertEquals(JsonPrimitive(false), (snapshots.value.data["agent"] as JsonObject)["enabled"])
    }

    private fun ConfigStore.assertOpen() {
        assertFalse(expired)
        assertEquals("on", purchaseStatus("taobao"))
        assertEquals(JsonPrimitive(true), flag("agent.entry.visible"))
        assertEquals(JsonPrimitive(true), (snapshots.value.data["agent"] as JsonObject)["enabled"])
    }

    private fun ConfigStore.flag(name: String) = ((snapshots.value.data["features"] as JsonObject)["flags"] as JsonObject)[name]

    @Test
    fun theFirstOpeningIsClosedUntilAFetchSucceeds() {
        val store = store()
        store.assertClosed()
        store.onColdStart()
        store.assertClosed()
        fail()
        store.assertClosed()
        store.onForeground()
        ok()
        store.assertOpen()
    }

    @Test
    fun aSavedConfigIsUsedForSevenDaysAndNotLonger() {
        reopened(later = WEEK).assertOpen()
        reopened(later = WEEK + 1).assertClosed()
    }

    @Test
    fun theDeliveredLimitWinsAndABrokenOneMeansSevenDays() {
        reopened(body(maxAge = "60"), later = 60_001).assertClosed()
        reopened(body(maxAge = "60"), later = 60_000).assertOpen()
        listOf("0", "-5", "1.5", "\"60\"", "null", "99999999999").forEach { broken ->
            reopened(body(maxAge = broken), later = WEEK).assertOpen()
            reopened(body(maxAge = broken), later = WEEK + 1).assertClosed()
        }
    }

    @Test
    fun aFetchTimeInTheFutureOrMissingCountsAsExpired() {
        reopened(later = -1).assertClosed()
        file = file!!.replace(Regex("\"saved_at\":\\d+"), "\"saved_at\":null")
        store().also { it.loadLocal() }.assertClosed()
        file = file!!.replace(",\"saved_at\":null", "")
        store().also { it.loadLocal() }.assertClosed()
    }

    @Test
    fun expiryKeepsEverythingElse() {
        val store = reopened(later = WEEK + 1)
        assertEquals("on", store.searchStatus("taobao"))
        assertEquals(JsonPrimitive(true), store.flag("clipboard.enabled.taobao"))
        assertEquals(JsonPrimitive("备案"), (store.snapshots.value.data["agent"] as JsonObject)["filing_text"])
        assertTrue("help_links" in store.snapshots.value.data)
        assertEquals("7", store.dictVersion)
    }

    @Test
    fun anUnchangedReplyRenewsTheTimeWithoutRestarting() {
        val store = store()
        store.onColdStart()
        ok()
        now += WEEK + 1
        store.onForeground()
        store.assertClosed()
        unchanged()
        store.assertOpen()
        now += WEEK
        store().also { it.loadLocal() }.assertOpen()
    }

    /** 判过过期以后把设备时间拨回有效期内、重开 App（同一份文件、新的进程）：还是算过期，只读的内容都在，拉到才恢复。 */
    @Test
    fun puttingTheClockBackAndReopeningTheAppDoesNotReopen() {
        val start = now
        val store = store()
        store.onColdStart()
        ok()
        now += WEEK + 1
        store.onForeground()
        fail()
        store.assertClosed()
        now = start + 1
        val next = store()
        next.onColdStart()
        next.assertClosed()
        assertEquals("on", next.searchStatus("taobao"))
        assertEquals("7", next.dictVersion)
        fail()
        next.assertClosed()
        store().also { it.loadLocal() }.assertClosed()
        next.onForeground()
        ok()
        next.assertOpen()
        store().also { it.loadLocal() }.assertOpen()
    }

    /** 重开时就判出过期的也一样：再拨回时间、再重开，不放开。 */
    @Test
    fun anExpiryFoundWhileOpeningIsRememberedToo() {
        val start = now
        reopened(later = WEEK + 1).assertClosed()
        now = start + 1
        store().also { it.loadLocal() }.assertClosed()
    }

    /** 设备时间拨到取回时刻之前，判出过期；时间改回来、请求又一直失败，都不恢复。 */
    @Test
    fun puttingTheClockRightDoesNotReopenWithoutAFetch() {
        val store = store()
        store.onColdStart()
        ok()
        now -= 1
        store.onForeground()
        store.assertClosed()
        now += 1
        fail()
        store.assertClosed()
        store.onForeground()
        store.assertClosed()
        fail()
        store.assertClosed()
        store.onForeground()
        ok()
        store.assertOpen()
    }

    @Test
    fun puttingTheClockBackDoesNotReopenAnExpiredConfig() {
        val store = reopened(later = WEEK + 1)
        store.assertClosed()
        now -= WEEK
        fail()
        store.assertClosed()
        store.onForeground()
        store.assertClosed()
        fail()
        store.loadLocal()
        store.assertClosed()
    }

    /** 启动时先读一次本机、稍后冷启动再读一次：第一次判出的过期，第二次不解除。 */
    @Test
    fun readingTheSavedConfigAgainDoesNotReopenIt() {
        store().onColdStart()
        ok()
        now -= 1
        val store = store().also { it.loadLocal() }
        store.assertClosed()
        now += 1
        store.onColdStart()
        store.assertClosed()
        ok()
        store.assertOpen()
    }

    @Test
    fun anUnchangedReplyReopensAndPublishes() {
        val store = store()
        store.onColdStart()
        ok()
        now -= 1
        store.onForeground()
        val seen = mutableListOf<JsonObject>()
        store.onEachSnapshot { seen += it.data }
        unchanged()
        store.assertOpen()
        assertEquals("恢复时发布一份", listOf(JsonPrimitive(true)), seen.map { (it["agent"] as JsonObject)["enabled"] })
        store.onForeground()
        unchanged()
        assertEquals("本来就有效，不重复发布", 1, seen.size)
        now += WEEK
        store.onForeground()
        store.assertOpen()
    }

    /** 请求发出时还有效，没成功、结算时已经到期：结算就改判，并通知监听方。 */
    @Test
    fun theLimitPassingDuringAFailedRequestClosesWhenItSettles() {
        val store = store()
        store.onColdStart()
        ok()
        now += WEEK
        store.onForeground()
        store.assertOpen()
        var heard = 0
        store.subscribe { heard += 1 }
        now += 1
        fail()
        store.assertClosed()
        assertEquals(1, heard)
    }

    /** 契约允许 platform_status 只列一部分平台：有效的配置缺哪个，就看包内原来写的。 */
    @Test
    fun aPlatformMissingFromAUsableConfigFallsBackToThePackage() {
        val partial = body().replace("\"jd\":\"on\",\"pdd\":\"not_launched\"", "\"vip\":\"on\"")
        val store = store()
        assertEquals("maintenance", store.purchaseStatus("jd"))
        store.onColdStart()
        ok(partial)
        assertEquals("on", store.purchaseStatus("jd"))
        assertEquals("not_launched", store.purchaseStatus("pdd"))
        assertEquals("on", store.purchaseStatus("vip"))
        assertEquals("包内也没有的不编", null, store.purchaseStatus("suning"))
        now += WEEK + 1
        store.onForeground()
        listOf("taobao", "jd", "vip", "suning").forEach { assertEquals(it, "maintenance", store.purchaseStatus(it)) }
        assertEquals("not_launched", store.purchaseStatus("pdd"))
    }

    /** AI 入口不逐项回落：有效的配置没写就是没写，不被保守值改成关，也不拿包内的补成开。 */
    @Test
    fun anAiSwitchMissingFromAUsableConfigIsLeftMissing() {
        val store = store()
        store.onColdStart()
        ok(body().replace("\"agent.entry.visible\":true,", ""))
        assertEquals(null, store.flag("agent.entry.visible"))
        now += WEEK + 1
        store.onForeground()
        assertEquals(JsonPrimitive(false), store.flag("agent.entry.visible"))
    }

    @Test
    fun aFailedOrBrokenReplyNeitherReopensNorOverwritesTheSavedConfig() {
        val store = reopened(later = WEEK + 1)
        val saved = file
        fail()
        listOf("[]", "不是 JSON", "\"x\"").forEach {
            store.onForeground()
            ok(it)
        }
        store.assertClosed()
        assertEquals(saved, file)
    }

    @Test
    fun listenersHearTheSwitchBothWays() {
        val store = store()
        store.onColdStart()
        ok()
        val seen = mutableListOf<String?>()
        store.subscribe { seen += store.purchaseStatus("taobao") }
        now += WEEK + 1
        store.onForeground()
        ok()
        assertEquals(listOf("maintenance", "on"), seen)
    }

    /** 已经点下的购买每一步都会再看一次平台状态：时间走过期限这一刻不打断它，回前台（重新拉取）时才改判。 */
    @Test
    fun theLimitPassingDoesNotFlipTheStateByItself() {
        val store = store()
        store.onColdStart()
        ok()
        now += WEEK + 1
        store.assertOpen()
        store.onForeground()
        store.assertClosed()
    }

    @Test
    fun switchingTheEnvironmentClosesUntilTheNewOneAnswers() {
        val store = store()
        store.onColdStart()
        ok()
        store.clearForEnvironmentSwitch()
        store.assertClosed()
        store.onColdStart()
        ok()
        store.assertOpen()
    }

    /** 每个环境各算各的：旧环境判过过期，不影响新环境存着的那份。 */
    @Test
    fun expiryInOneEnvironmentDoesNotCarryOverToAnother() {
        store().onColdStart()
        ok()
        val saved = file
        now -= 1
        val store = store().also { it.loadLocal() }
        store.assertClosed()
        store.clearForEnvironmentSwitch()
        store.assertClosed()
        now += 1
        file = saved
        store.onColdStart()
        store.assertOpen()
    }

    @Test
    fun onlyFetchedTextsCountAsDelivered() {
        val store = store()
        assertEquals("包内默认是接口示例，里面的文字不算下发", emptyMap<String, String>(), store.deliveredTexts)
        assertEquals(null, store.dictVersion)
        store.onColdStart()
        ok(body(texts = """{"a.b":"新的一句","bad":1}"""))
        assertEquals(mapOf("a.b" to "新的一句"), store.deliveredTexts)
    }

    private companion object {
        const val WEEK = 7 * 24 * 3600 * 1000L
    }
}
