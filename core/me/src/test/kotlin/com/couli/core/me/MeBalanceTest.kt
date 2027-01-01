package com.couli.core.me

import com.couli.core.wallet.WalletJson
import com.couli.core.wallet.WalletSummary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 余额卡的数据读法与结论（BR-TEXT-10 细则「金额缺失」、BR-TEXT-01；规格 app-me §1、§3）。 */
class MeBalanceTest {
    private val profile = Json.parseToJsonElement(PROFILE).jsonObject
    private val summary = Json.parseToJsonElement(SUMMARY).jsonObject

    private fun JsonObject.with(
        field: String,
        value: JsonElement?,
    ): JsonObject = JsonObject(if (value == null) this - field else this + (field to value))

    private fun profile(
        field: String,
        value: JsonElement?,
    ): JsonObject = profile.with("balance", profile.getValue("balance").jsonObject.with(field, value))

    private fun me(
        field: String = "available_fen",
        value: JsonElement? = JsonPrimitive(1_234),
    ): Me = checkNotNull(MeJson.page(profile(field, value)))

    private fun summary(vararg changes: Pair<String, JsonElement?>): WalletSummary =
        checkNotNull(WalletJson.summary(changes.fold(summary) { all, (field, value) -> all.with(field, value) }))

    private fun show(
        me: Me = me(),
        summary: WalletSummary? = null,
        answered: Boolean = true,
        outdated: Boolean = false,
    ) = MeBalance.of(me, summary, answered, outdated, masked = false, nowMs = NOW)

    // ---------------------------------------------------------------- 读资料

    @Test fun aMissingAmountIsNullOnlyForThePage() {
        FIELDS.forEach { field ->
            listOf(null, JsonNull).forEach { gap ->
                val data = profile(field, gap)
                assertNull("其他页面仍是坏数据：$field", MeJson.me(data))
                assertNull(MeJson.parse(data))
                val me = checkNotNull(MeJson.page(data)) { field }
                val amounts = mapOf(FIELDS[0] to me.availableFen, FIELDS[1] to me.withdrawableFen, FIELDS[2] to me.estimatedTotalFen)
                assertEquals("只有这一项取不到", setOf(field), amounts.filterValues { it == null }.keys)
            }
        }
    }

    @Test fun anythingElseWrongIsStillBadData() {
        FIELDS.forEach { field ->
            listOf(JsonPrimitive("12"), JsonPrimitive(1.5), JsonPrimitive(true), JsonObject(emptyMap())).forEach { bad ->
                assertNull("$field=$bad", MeJson.page(profile(field, bad)))
            }
        }
        listOf(null, JsonNull).forEach { assertNull("没有余额这一组", MeJson.page(profile.with("balance", it))) }
        assertNull(MeJson.page(profile.with("nickname", null)))
        assertNotNull("对照", MeJson.page(profile))
        assertEquals("完整的资料两种读法一样", MeJson.me(profile), MeJson.page(profile))
    }

    // ---------------------------------------------------------------- 结论

    @Test fun withoutASummaryTheProfileIsShownAndReceivedIsUnknown() {
        val shown = show()
        assertEquals(listOf(1_234L, 5_678L), listOf(shown.withdrawable.fen, shown.estimated.fen))
        assertNotNull("这一行在", shown.received)
        assertNull("但取不到", shown.received?.fen)
        assertNull("还没取过时先不画", show(answered = false).received)
        assertTrue(shown.withdrawEnabled)
    }

    @Test fun aSummaryIsUsedWholeAndNeverFilledFromTheProfile() {
        val shown = show(summary = summary("withdrawable_fen" to null, "estimated_total_fen" to JsonNull))
        assertNull(shown.withdrawable.fen)
        assertNull(shown.estimated.fen)
        assertEquals(3_400L, shown.received?.fen)
        assertTrue(shown.balanceFailed)
        assertFalse("还有一项在，不算整块取不到", shown.estimateFailed)
        assertFalse(shown.withdrawEnabled)
    }

    @Test fun unknownDebtNeverAllowsWithdraw() {
        val shown = listOf(show(me("available_fen", null)), show(summary = summary("negative_fen" to null)))
        shown.forEach {
            assertFalse(it.withdrawEnabled)
            assertTrue(it.balanceFailed)
            assertNull("不说成有待抵扣", it.reasonKey)
        }
    }

    @Test fun debtIsTheReasonBeforeAClosedWithdraw() {
        val closed = "withdraw_enabled" to JsonPrimitive(false)
        assertEquals("error.30306", show(summary = summary(closed)).reasonKey)
        val both = show(summary = summary(closed, "negative_fen" to JsonPrimitive(300)))
        assertEquals("error.30302", both.reasonKey)
        assertFalse(both.withdrawEnabled)
    }

    /** 资料比摘要新、已经有待抵扣：新摘要回来之前按资料置灰。摘要回来后按摘要。 */
    @Test fun newerDebtInTheProfileIsNotHiddenByAnOldSummary() {
        val debt = me("available_fen", JsonPrimitive(-300))
        val waiting = show(debt, summary(), outdated = true)
        assertFalse(waiting.withdrawEnabled)
        assertEquals("error.30302", waiting.reasonKey)
        assertEquals("整张卡都按资料", 5_678L, waiting.estimated.fen)
        assertTrue("摘要是后取的", show(debt, summary()).withdrawEnabled)
        val already = show(debt, summary("negative_fen" to JsonPrimitive(300)), outdated = true)
        assertEquals("两份都说有待抵扣：不来回换", 4_700L, already.estimated.fen)
        assertEquals("error.30302", already.reasonKey)
    }

    /** 比摘要新的资料没给余额：不拿摘要里上一次的数补，也不放行；旧摘要是什么状态都一样。 */
    @Test fun aNewerProfileWithoutTheBalanceIsNotFilledFromTheOldSummary() {
        val olds = listOf(summary(), summary("withdraw_enabled" to JsonPrimitive(false)))
        listOf("withdrawable_fen", "available_fen").forEach { field ->
            olds.forEach { old ->
                val waiting = show(me(field, null), old, outdated = true)
                assertTrue(field, waiting.balanceFailed)
                assertFalse(field, waiting.withdrawEnabled)
                assertNull(field, waiting.reasonKey)
                assertEquals("$field：整张卡都按资料", 5_678L, waiting.estimated.fen)
                assertEquals("摘要是后取的", 2_100L, show(me(field, null), old).withdrawable.fen)
            }
        }
        val estimate = show(me("estimated_total_fen", null), summary(), outdated = true)
        assertTrue("只缺预估不影响能不能提现", estimate.withdrawEnabled)
    }

    private companion object {
        val FIELDS = listOf("available_fen", "withdrawable_fen", "estimated_total_fen")
        const val NOW = 1_792_000_000_000L
        const val PROFILE =
            """{"user_id":"u","nickname":"n","avatar_url":"","invite_code":null,"inviter_bound":false,
            "invite_backfill":{"eligible":false,"deadline_at":null},"identity_level":"normal","phone_bound":true,
            "balance":{"available_fen":1234,"withdrawable_fen":1234,"estimated_total_fen":5678},"union_bindings":[],
            "realname_status":"none","need_reconsent":false,"risk":{"state":"normal","reason_category":null,"frozen_until":null}}"""
        const val SUMMARY =
            """{"available_fen":2100,"withdrawable_fen":2100,"negative_fen":0,"frozen_fen":0,"estimated_total_fen":4700,
            "estimated_fen":1300,"pending_credit_fen":3400,"pending_credit_paused_fen":0,"next_credit_period":"2026-11",
            "credit_overdue":false,"withdrawn_fen":0,"risk_paused_reason":null,"withdraw_enabled":true}"""
    }
}
