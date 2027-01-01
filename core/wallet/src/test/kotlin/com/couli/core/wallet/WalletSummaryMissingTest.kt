package com.couli.core.wallet

import java.nio.file.Files
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 钱包摘要的金额缺失（BR-TEXT-10 细则「金额缺失」）：null 与没有字段都是缺失，不当成 0、不影响其他字段；断网缓存照样存取，不补值。 */
class WalletSummaryMissingTest {
    private val full =
        Json
            .parseToJsonElement(
                """{"available_fen":1234,"withdrawable_fen":234,"negative_fen":7,"frozen_fen":1000,"estimated_total_fen":5678,""" +
                    """"estimated_fen":2222,"pending_credit_fen":3456,"pending_credit_paused_fen":456,"next_credit_period":"2026-10",""" +
                    """"credit_overdue":false,"withdrawn_fen":500,"risk_paused_reason":null,"withdraw_enabled":true}""",
            ).jsonObject
    private val amounts = full.keys.filter { it.endsWith("_fen") }

    private fun parse(data: JsonObject): WalletSummary {
        val summary = WalletJson.summary(data)
        assertNotNull("缺金额的摘要仍要读得出：$data", summary)
        return summary!!
    }

    /** 除 [fields] 外原样，[fields] 不带任何值。 */
    private fun assertOnlyMissing(
        summary: WalletSummary,
        fields: Set<String>,
    ) {
        val written = WalletJson.encode(summary)
        fields.forEach { assertTrue("$it 不补值：${written[it]}", (written[it] ?: JsonNull) == JsonNull) }
        assertEquals("$fields 之外照旧", JsonObject(full - fields), JsonObject(written - fields))
    }

    @Test
    fun eachMissingAmountLeavesTheOthersIntact() {
        amounts.forEach { field ->
            assertOnlyMissing(parse(JsonObject(full - field)), setOf(field))
            assertOnlyMissing(parse(JsonObject(full + (field to JsonNull))), setOf(field))
        }
        assertOnlyMissing(parse(JsonObject(full - amounts.toSet())), amounts.toSet())
    }

    @Test
    fun zeroIsAValueNotAMissingAmount() {
        val zero = JsonObject(full + amounts.associateWith { JsonPrimitive(0) })
        assertEquals(zero, WalletJson.encode(parse(zero)))
    }

    /** 只有金额可以缺；其余字段缺失或类型不对、金额不是整数，仍按坏数据。 */
    @Test
    fun otherBrokenFieldsStillRejectTheSummary() {
        (full.keys - amounts.toSet()).forEach { assertNull("没有 $it", WalletJson.summary(JsonObject(full - it))) }
        assertNull(WalletJson.summary(JsonObject(full + ("withdraw_enabled" to JsonNull))))
        amounts.forEach { field ->
            listOf(JsonPrimitive("0"), JsonPrimitive(1.5), JsonPrimitive(true), JsonObject(emptyMap())).forEach { bad ->
                assertNull("$field = $bad", WalletJson.summary(JsonObject(full + (field to bad))))
            }
        }
        assertNull(WalletJson.summary(JsonObject(emptyMap())))
    }

    @Test
    fun offlineCacheKeepsAMissingAmountMissing() {
        val root = Files.createTempDirectory("wallet-missing").toFile()
        val store = WalletStaleCache.Store(root)
        store.write("user-a", parse(full), 1L)
        val partial = parse(JsonObject(full - "withdrawable_fen" - "frozen_fen"))
        store.write("user-a", partial, 2L)
        val cached = store.read("user-a")
        assertNotNull("缺金额的摘要也能读回", cached)
        assertEquals(2L, cached!!.fetchedAt)
        assertOnlyMissing(cached.summary, setOf("withdrawable_fen", "frozen_fen"))
        root.deleteRecursively()
    }
}
