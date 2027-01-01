package com.couli.app.me

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.wallet.WalletVisualFixtures
import com.couli.core.network.ApiResult
import com.couli.feature.me.MeTags
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 余额卡各状态的样子（规格 app-me §1、§3）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MeBalanceSnapshotTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { MeVisualTestHost(rule) }

    @After fun close() = host.close()

    private val both: Array<Pair<String, JsonElement?>> = arrayOf("credit_overdue" to JsonPrimitive(true))
    private val closed: Pair<String, JsonElement?> = "withdraw_enabled" to JsonPrimitive(false)
    private val noBalance: Pair<String, JsonElement?> = "withdrawable_fen" to JsonNull
    private val noEstimate: Array<Pair<String, JsonElement?>> = arrayOf("estimated_total_fen" to JsonNull, "pending_credit_fen" to JsonNull)
    private val big: Array<Pair<String, JsonElement?>> =
        arrayOf(
            "withdrawable_fen",
            "estimated_total_fen",
            "pending_credit_fen",
        ).map { it to MeBalanceFixtures.fen(123_456_789) }.toTypedArray()

    @Test fun monthAndChecking() = capture("balance-month-checking-light", *both)

    @Test fun monthAndCheckingDark() = capture("balance-month-checking-dark", *both, dark = true)

    @Test fun balanceMissing() = capture("balance-missing-light", *both, noBalance)

    @Test fun estimateMissing() = capture("balance-estimate-missing-light", *noEstimate)

    @Test fun bothMissingDark() = capture("balance-all-missing-dark", noBalance, *noEstimate, dark = true)

    @Test fun oneMissing() = capture("balance-one-missing-light", "estimated_total_fen" to JsonNull)

    @Test fun withdrawClosed() = capture("balance-closed-light", closed)

    @Test fun debtDark() = capture("balance-debt-dark", *MeBalanceFixtures.debt, dark = true)

    @Test fun summaryUnavailable() {
        host.api.summary = { MeVisualFixtures.failure() }
        show("balance-profile-only-light")
    }

    @Test fun frozenNotice() {
        host.api.rules = WalletVisualFixtures.frozenRules()
        host.launch("me_frozen", statusBar = true)
        rule.meTag(MeTags.ME_WITHDRAW).performClick()
        shot("balance-frozen-notice-light")
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun frozenNoticeNarrow200() {
        host.api.rules = WalletVisualFixtures.frozenRules()
        host.launch("me_frozen", dark = true, fontScale = 2f, statusBar = true)
        rule.runOnIdle { host.controller.withdraw(host.deps.repo.state.value.version) }
        shot("balance-frozen-notice-font200-w320-dark")
    }

    @Test
    @Config(qualifiers = "w320dp-h1200dp-xhdpi")
    fun bigAmountsNarrow() = capture("balance-big-w320-light", *both, *big)

    @Test
    @Config(qualifiers = "w320dp-h1400dp-xhdpi")
    fun bigAmountsNarrow200() = capture("balance-big-font200-w320-light", *both, *big, fontScale = 2f)

    @Test
    @Config(qualifiers = "w320dp-h1400dp-xhdpi")
    fun allMissingNarrow200() = capture("balance-all-missing-font200-w320-light", noBalance, *noEstimate, fontScale = 2f)

    @Test
    @Config(qualifiers = "w320dp-h1400dp-xhdpi")
    fun debtNarrow200() = capture("balance-debt-font200-w320-light", *MeBalanceFixtures.debt, fontScale = 2f)

    private fun capture(
        name: String,
        vararg changes: Pair<String, JsonElement?>,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        val summary: ApiResult = MeBalanceFixtures.ok(MeBalanceFixtures.summary(*changes))
        host.api.summary = { summary }
        show(name, dark, fontScale)
    }

    private fun show(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        host.launch(dark = dark, fontScale = fontScale, statusBar = true)
        rule.meTag(MeTags.ME_BALANCE).assertExists()
        shot(name)
    }

    private fun shot(name: String) {
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(300)
        rule.onRoot().captureRoboImage("src/test/snapshots/me-v/$name.png")
    }
}
