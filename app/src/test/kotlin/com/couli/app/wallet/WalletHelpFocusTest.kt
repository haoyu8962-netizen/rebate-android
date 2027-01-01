package com.couli.app.wallet

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.ModalFocus
import com.couli.core.wallet.WalletDraftTexts
import com.couli.feature.wallet.WalletTags
import java.time.Duration
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 三个金额说明半屏（规格 app-wallet §6 V-3）：关闭后焦点回到点开它的那个问号。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1200dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WalletHelpFocusTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WalletVisualTestHost(rule) }

    @After fun close() = host.close()

    private fun help(key: String) = rule.onNodeWithContentDescription(WalletDraftTexts.text("wallet.help.${key}_label"))

    private fun settle() {
        rule.mainClock.advanceTimeBy(WAIT)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(WAIT))
        rule.waitForIdle()
    }

    private fun openAndClose(
        key: String,
        close: () -> Unit = { rule.walletTag(WalletTags.HELP_OK).performClick() },
    ) {
        help(key).performClick()
        settle()
        rule.walletTag(WalletTags.HELP_SHEET).assertExists()
        close()
        settle()
        rule.walletTag(WalletTags.HELP_SHEET).assertDoesNotExist()
        KEYS.forEach { if (it == key) help(it).assertIsFocused() else help(it).assertIsNotFocused() }
    }

    @Test fun frozenHelpReturnsToItsOwnButton() {
        host.launch()
        openAndClose("frozen")
    }

    @Test fun estimatedHelpReturnsToItsOwnButton() {
        host.launch()
        openAndClose("estimated")
    }

    @Test fun pausedHelpReturnsToItsOwnButton() {
        host.launch()
        openAndClose("pending_paused")
    }

    /** 右上角关闭与【知道了】一样；接连打开不同的说明，每次都回到这一次的那个。 */
    @Test fun eachSheetReturnsToTheButtonThatOpenedItThisTime() {
        host.launch()
        val corner = { rule.onNodeWithContentDescription(WalletDraftTexts.text("wallet.help.close")).performClick() }
        openAndClose("pending_paused") { corner() }
        openAndClose("frozen")
        openAndClose("estimated") { corner() }
        host.assertSummaryReads(1)
    }

    private companion object {
        val KEYS = listOf("frozen", "estimated", "pending_paused")
        const val WAIT = ModalFocus.RESTORE_DELAY_MILLIS + 500
    }
}
