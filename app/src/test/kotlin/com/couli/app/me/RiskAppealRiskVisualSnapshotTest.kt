package com.couli.app.me

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.network.ApiResult
import com.couli.feature.me.MeTags
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 不能再申诉、解封后要重新授权淘宝这几种状态的基准图（都没有单独的画板；规则断言在 [RiskAppealRulesTest]）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RiskAppealRiskVisualSnapshotTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { RiskVisualTestHost(rule) }

    @After fun tearDown() = host.close()

    @Test fun bannedFinal() = risk("risk_banned", "appeals_upheld_banned", "risk-banned-final-light")

    @Test fun bannedFinalDark() = risk("risk_banned", "appeals_upheld_banned", "risk-banned-final-dark", dark = true)

    @Test fun frozenFinal() = risk("risk_frozen", "appeals_upheld_frozen", "risk-frozen-final-light")

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun frozenFinalLargeNarrow() = risk("risk_frozen", "appeals_upheld_frozen", "risk-frozen-final-font200-w320-light", fontScale = 2f)

    @Test
    @Config(qualifiers = "w390dp-h1180dp-xhdpi")
    fun upheldFinal() {
        final("appeals_upheld_banned")
        host.launchAppeal()
        shot("appeal-upheld-final-light")
    }

    @Test
    @Config(qualifiers = "w390dp-h1240dp-xhdpi")
    fun upheldFrozenWithoutAnEnd() {
        host.launchAppeal(risk = "risk_frozen_no_until", appeals = "appeals_upheld_frozen")
        shot("appeal-upheld-frozen-no-until-light")
    }

    @Test fun usedUp() = usedUp("appeal-used-up-30418-light")

    @Test fun usedUpDark() = usedUp("appeal-used-up-30418-dark", dark = true)

    @Test fun liftedNeedsTaobao() = lifted("appeal-lifted-taobao-invalid-light")

    @Test fun liftedNeedsTaobaoDark() = lifted("appeal-lifted-taobao-invalid-dark", dark = true)

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun liftedNeedsTaobaoLargeNarrow() = lifted("appeal-lifted-taobao-invalid-font200-w320-light", fontScale = 2f)

    @Test fun unknownPenaltyAppealing() = unknownPenalty("risk-appealing-unknown-light")

    @Test fun unknownPenaltyAppealingDark() = unknownPenalty("risk-appealing-unknown-dark", dark = true)

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun unknownPenaltyAppealingLargeNarrow() = unknownPenalty("risk-appealing-unknown-font200-w320-light", fontScale = 2f)

    @Test fun unknownPenaltyProgress() {
        host.api.answers[RiskVisualApi.GET_ME] = appealingWithoutPrev()
        host.launchAppeal(appeals = "appeals_processing_banned", entered10006 = false)
        shot("appeal-progress-unknown-light")
    }

    @Test fun unknownPenaltyLifted() {
        host.launchAppeal(risk = "risk_normal", appeals = "appeals_revoked_banned", entered10006 = false)
        shot("appeal-lifted-unknown-light")
    }

    private fun unknownPenalty(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        host.api.answers[RiskVisualApi.GET_ME] = appealingWithoutPrev()
        host.launchRisk(
            risk = "risk_appealing_banned",
            appeals = "appeals_processing_banned",
            withdrawals = "withdrawals_none",
            entered10006 = false,
            dark = dark,
            fontScale = fontScale,
        )
        shot(name)
    }

    /** 申诉处理中，报文里的原处罚为 null。 */
    private fun appealingWithoutPrev(): ApiResult {
        val risk = JsonObject(RiskVisualFixtures.risk("risk_appealing_banned") + ("prev_risk_state" to JsonNull))
        return RiskVisualFixtures.ok(JsonObject(RiskVisualFixtures.me("risk_appealing_banned") + ("risk" to risk)))
    }

    private fun risk(
        risk: String,
        appeals: String,
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        final(appeals)
        host.launchRisk(risk = risk, dark = dark, fontScale = fontScale, wait = false)
        host.settle("最近一次申诉已显示") { host.has(MeTags.RISK_UPHELD) }
        shot(name)
    }

    /** 样例里的申诉，标成同一次处罚不能再申诉。 */
    private fun final(appeals: String) {
        val items = RiskVisualFixtures.appealItems(appeals).map { JsonObject(it + ("can_resubmit" to JsonPrimitive(false))) }
        host.api.answers[RiskVisualApi.LIST_APPEALS] =
            RiskVisualFixtures.ok(JsonObject(mapOf("items" to JsonArray(items), "next_cursor" to JsonNull)))
    }

    private fun usedUp(
        name: String,
        dark: Boolean = false,
    ) {
        host.api.answers[RiskVisualApi.SUBMIT] = RiskVisualFixtures.failure(USED_UP)
        host.launchAppeal(dark = dark)
        host.input(RiskVisualFixtures.input)
        host.tap(MeTags.APPEAL_SUBMIT)
        host.settle("提交失败提示") { host.has(MeTags.APPEAL_ERROR) }
        shot(name)
    }

    private fun lifted(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        val taobao = JsonObject(mapOf("platform" to JsonPrimitive("taobao"), "status" to JsonPrimitive("invalid")))
        val me = JsonObject(RiskVisualFixtures.me("risk_normal") + ("union_bindings" to JsonArray(listOf(taobao))))
        host.api.answers[RiskVisualApi.GET_ME] = RiskVisualFixtures.ok(me)
        host.launchAppeal(appeals = "appeals_revoked_banned", entered10006 = true, dark = dark, fontScale = fontScale)
        shot(name)
    }

    private fun shot(name: String) {
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(FRAME_SETTLE_MS)
        rule.onRoot().captureRoboImage("src/test/snapshots/risk-v/$name.png")
    }

    private companion object {
        const val USED_UP = 30418
        const val FRAME_SETTLE_MS = 300L
    }
}
