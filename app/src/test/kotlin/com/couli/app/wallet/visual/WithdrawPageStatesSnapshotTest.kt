package com.couli.app.wallet.visual

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.network.ApiResult
import com.couli.feature.wallet.WalletTags
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 提现页的断网、收款账号或余额读不到、换页被拒，加上待确认时的加载与失败（规格 app-withdraw §1）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WithdrawPageStatesSnapshotTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WithdrawVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun offline() = shot("offline-light") { host.api.rules = OFFLINE }

    @Test fun offlineDark() = shot("offline-dark", dark = true) { host.api.rules = OFFLINE }

    @Test fun payoutFailed() = shot("payout-failed-light", input = true) { host.api.payout = WithdrawVisualFixtures.failure() }

    @Test fun payoutFailedDark() =
        shot("payout-failed-dark", dark = true, input = true) {
            host.api.payout =
                WithdrawVisualFixtures.failure()
        }

    @Test fun payoutOffline() = shot("payout-offline-light", input = true) { host.api.payout = OFFLINE }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun payoutFailedFont200() =
        shot("payout-failed-font200-w320-light", fontScale = 2f) {
            host.api.payout =
                WithdrawVisualFixtures.failure()
        }

    @Test fun payoutLoading() = shot("payout-loading-light") { host.api.payoutHold = CompletableDeferred() }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun accountRowFont200() = shot("account-font200-w320-light", fontScale = 2f) {}

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun frozenFont200() =
        shot("frozen-font200-w320-light", fontScale = 2f) {
            host.api.rules = WithdrawVisualFixtures.ok(WithdrawVisualFixtures.rules("blocked_account_frozen"))
        }

    /** 没取到可提现余额：只有余额卡换成加载失败，其余置灰。 */
    @Test fun balanceMissing() = shot("balance-missing-light") { noBalance() }

    @Test fun balanceMissingDark() = shot("balance-missing-dark", dark = true) { noBalance() }

    @Test fun balanceMissingFont200() = shot("balance-missing-font200-w390-light", fontScale = 2f) { noBalance() }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun balanceMissingNarrowFont200() = shot("balance-missing-font200-w320-light", fontScale = 2f) { noBalance() }

    private fun noBalance() {
        host.api.rules = WithdrawVisualFixtures.ok(JsonObject(WithdrawVisualFixtures.rules() - "withdrawable_fen"))
    }

    @Test fun rejectedPageChange() =
        shot("submitted-stays-light", input = true) {
            host.env.acceptReplace = false
            host.api.write = WithdrawVisualFixtures.ok(WithdrawVisualFixtures.obj("""{"withdrawal_id":"W_VISUAL_C"}"""))
        }

    @Test fun pendingWhileLoading() =
        shot("pending-loading-light") {
            host.api.readHold = CompletableDeferred()
            host.api.pending = WithdrawVisualFixtures.pending()
        }

    @Test fun pendingWhileFailed() =
        shot("pending-failed-light") {
            host.api.rules = WithdrawVisualFixtures.failure()
            host.api.pending = WithdrawVisualFixtures.pending()
        }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun loadingFont200() = shot("loading-font200-w320-light", fontScale = 2f) { host.api.readHold = CompletableDeferred() }

    private fun shot(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
        input: Boolean = false,
        prepare: () -> Unit,
    ) {
        prepare()
        host.launch(dark = dark, fontScale = fontScale, shell = true)
        if (input) {
            host.input()
            host.settleEstimate()
        }
        if (name.startsWith("submitted")) {
            rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).performClick()
            rule.waitForIdle()
            rule.onNodeWithText("已提交").assertExists()
        }
        if (name.startsWith("payout-failed-font200")) rule.onNodeWithTag(WalletTags.WITHDRAW_PAYOUT_ERROR).performScrollTo()
        if (name.startsWith("account-font200")) rule.onNodeWithTag(WalletTags.WITHDRAW_PAYOUT).performScrollTo()
        rule.onRoot().captureRoboImage("src/test/snapshots/withdraw-v/WithdrawStates-$name.png")
    }

    private companion object {
        val OFFLINE = ApiResult.TransportFailure("disconnect", null, null, pendingKeyUnknown = false)
    }
}

/** 刚提交成功进提现记录时的「已提交」：放在下半屏，第一行的金额和状态字看得见（规格 app-withdraw-records）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WithdrawSubmittedToastSnapshotTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WithdrawRecordsVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun light() = shot("light", dark = false, fontScale = 1f)

    @Test fun dark() = shot("dark", dark = true, fontScale = 1f)

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun font200() = shot("font200-w320-light", dark = false, fontScale = 2f)

    private fun shot(
        name: String,
        dark: Boolean,
        fontScale: Float,
    ) {
        host.submitted.arm(
            com.couli.feature.wallet.FormOwner
                .of(host.env),
            null,
        )
        host.launch("list", dark = dark, fontScale = fontScale, shell = true)
        rule.onNodeWithTag(WalletTags.TOAST).assertExists()
        rule.onRoot().captureRoboImage("src/test/snapshots/records-v/WithdrawRecords-submitted-$name.png")
    }
}
