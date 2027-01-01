package com.couli.core.me

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「这个人现在按封禁算吗」（契约 RiskInfo.state、prev_risk_state；BR-ID-36 细则「申诉中的展示取值」）。 */
class RiskStandingTest {
    private fun risk(
        state: String,
        prev: JsonElement? = JsonNull,
    ): JsonObject =
        JsonObject(
            buildMap {
                put("state", JsonPrimitive(state))
                put("reason_category", JsonNull)
                put("frozen_until", JsonNull)
                prev?.let { put("prev_risk_state", it) }
            },
        )

    @Test
    fun bannedCountsAsBannedWithoutHavingSeen10006() {
        assertTrue(RiskStanding.banned(risk("banned"), enteredBy10006 = false))
        assertTrue(RiskStanding.banned(risk("banned"), enteredBy10006 = true))
    }

    @Test
    fun frozenNeverCountsAsBanned() {
        assertFalse(RiskStanding.banned(risk("frozen"), enteredBy10006 = false))
        assertFalse(RiskStanding.banned(risk("frozen"), enteredBy10006 = true))
    }

    @Test
    fun normalNeverCountsAsBanned() {
        assertFalse(RiskStanding.banned(risk("normal"), enteredBy10006 = false))
        assertFalse(RiskStanding.banned(risk("normal"), enteredBy10006 = true))
    }

    @Test
    fun appealingAfterABanCountsAsBanned() {
        val risk = risk("appealing", JsonPrimitive("banned"))
        assertTrue(RiskStanding.banned(risk, enteredBy10006 = false))
        assertTrue(RiskStanding.banned(risk, enteredBy10006 = true))
    }

    @Test
    fun appealingAfterAFreezeDoesNotCountAsBanned() {
        val risk = risk("appealing", JsonPrimitive("frozen"))
        assertFalse(RiskStanding.banned(risk, enteredBy10006 = false))
        assertFalse(RiskStanding.banned(risk, enteredBy10006 = true))
    }

    /** 10006 只来自封禁（BR-ID-31），本次运行遇到过就能认出来；没遇到过时说不出是哪种，不能当成冻结。 */
    @Test
    fun appealingWithoutAUsablePreviousStateIsBannedAfter10006AndOtherwiseUnknown() {
        val unusable = listOf(null, JsonNull, JsonPrimitive("future_state"), JsonPrimitive(1))
        unusable.forEach { prev ->
            val risk = risk("appealing", prev)
            assertEquals("prev_risk_state=$prev", RiskPenalty.BANNED, RiskStanding.penalty(risk, enteredBy10006 = true))
            assertEquals("prev_risk_state=$prev", RiskPenalty.UNKNOWN, RiskStanding.penalty(risk, enteredBy10006 = false))
        }
    }

    @Test
    fun theServersStateDecidesThePenaltyWheneverItIsClear() {
        listOf(true, false).forEach { entered ->
            assertEquals(RiskPenalty.NONE, RiskStanding.penalty(risk("normal"), entered))
            assertEquals(RiskPenalty.FROZEN, RiskStanding.penalty(risk("frozen"), entered))
            assertEquals(RiskPenalty.BANNED, RiskStanding.penalty(risk("banned"), entered))
            assertEquals(RiskPenalty.FROZEN, RiskStanding.penalty(risk("appealing", JsonPrimitive("frozen")), entered))
            assertEquals(RiskPenalty.BANNED, RiskStanding.penalty(risk("appealing", JsonPrimitive("banned")), entered))
        }
    }

    @Test
    fun previousStateOnlyMattersWhileAppealing() {
        assertFalse(RiskStanding.banned(risk("frozen", JsonPrimitive("banned")), enteredBy10006 = false))
        assertFalse(RiskStanding.banned(risk("normal", JsonPrimitive("banned")), enteredBy10006 = false))
        assertTrue(RiskStanding.banned(risk("banned", JsonPrimitive("frozen")), enteredBy10006 = false))
    }
}
