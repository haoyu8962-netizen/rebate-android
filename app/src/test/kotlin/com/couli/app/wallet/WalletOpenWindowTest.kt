package com.couli.app.wallet

import android.app.Application
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.clientcore.AmountMaskStore
import com.couli.core.designsystem.CouliTheme
import com.couli.core.wallet.StepUpTokenCache
import com.couli.core.wallet.WalletGates
import com.couli.feature.wallet.WalletDeps
import com.couli.feature.wallet.WalletPageConfig
import com.couli.feature.wallet.WalletScreen
import com.couli.feature.wallet.WalletTags
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 点【提现】进了提现页之后的那一秒（APP-09 共性：同一次点击不重复打开）；这里的时间由用例推进。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WalletOpenWindowTest {
    @get:Rule val rule = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val api = WalletVisualApi().apply { answer = WalletVisualFixtures.ok(WalletVisualFixtures.summary("normal")) }
    private val env = WalletVisualEnv()
    private var now = WalletVisualFixtures.now

    @After fun close() = rule.runOnIdle { scope.cancel() }

    /** 打开之后人还停在本页（没有离开过，也没有收到回来的通知）：满 1 秒【提现】又能点，不满时不受理。 */
    @Test fun withdrawCanBeTappedAgainOneSecondAfterOpeningWithoutLeaving() {
        launch()
        tap()
        assertEquals(listOf("Withdraw"), env.opened.map { it.first })
        rule.runOnIdle { now += 999 }
        tap()
        assertEquals("不满 1 秒：还是同一次", 1, env.opened.size)
        assertEquals("也不再问一次", 1, api.rulesReads())
        rule.runOnIdle { now += 1 }
        rule.walletTag(WalletTags.WALLET_WITHDRAW).assertIsEnabled()
        tap()
        assertEquals("满 1 秒：重新受理", listOf("Withdraw", "Withdraw"), env.opened.map { it.first })
        assertEquals("重新问一次", 2, api.rulesReads())
    }

    private fun tap() {
        rule.walletTag(WalletTags.WALLET_WITHDRAW).performClick()
        rule.waitForIdle()
    }

    private fun launch() {
        val deps =
            WalletDeps(
                api,
                env,
                WalletGates(scope) { now },
                StepUpTokenCache(),
                null,
                AmountMaskStore(ApplicationProvider.getApplicationContext<Application>()),
                null,
                null,
                clock = { now },
                service = scope,
            )
        val config = WalletPageConfig(deps, onBack = {})
        rule.setContent {
            CouliTheme {
                WalletScreen(config)
            }
        }
        rule.waitForIdle()
    }
}
