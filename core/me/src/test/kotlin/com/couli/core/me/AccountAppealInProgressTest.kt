package com.couli.core.me

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** 有处理中的账户申诉时，账号状态页给【查看申诉进度】、申诉页给进度，两页都不给提交（BR-ID-36「同一时刻最多 1 条处理中」）。 */
class AccountAppealInProgressTest {
    private val processing = JsonObject(mapOf("target_type" to JsonPrimitive("account"), "status" to JsonPrimitive("processing")))

    private fun risk(state: String) =
        JsonObject(
            mapOf(
                "state" to JsonPrimitive(state),
                "reason_category" to JsonNull,
                "frozen_until" to JsonNull,
                "prev_risk_state" to if (state == "appealing") JsonPrimitive("banned") else JsonNull,
            ),
        )

    @Test
    fun theRiskPageAndTheAppealPageAgree() {
        listOf("banned", "frozen", "appealing").forEach { state ->
            val model = RiskNoticeView.model(risk(state), enteredBy10006 = false, latestAccountAppeal = processing, nowMs = 0)
            assertEquals("账号状态页：$state", RiskNoticeView.VIEW_PROGRESS, model.primaryRaw)
            assertFalse("账号状态页：$state", model.canSubmit)
            assertEquals("申诉页：$state", AppealView.PROGRESS, AppealView.layout(listOf(processing)))
            assertFalse("申诉页：$state", AppealView.canSubmit(processing, state))
        }
    }
}
