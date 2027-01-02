package com.couli.app.purchase

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.trade.TradeDraftTexts
import com.couli.feature.product.ProductTags
import com.couli.feature.trade.TradeOperations
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1050dp-xhdpi")
class PurchaseVisualNotInstalledTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PurchaseVisualAppHost(rule) }

    @After fun close() = host.close()

    private fun counts(
        open: Int,
        copy: Int,
    ) {
        assertEquals(open, host.api.calls(TradeOperations.OPEN_LINK).size)
        assertEquals(copy, host.ports.copies.size)
        assertEquals(0, host.ports.webAuthorizations.size + host.ports.sdkAuthorizations)
        assertEquals(0, host.api.calls(TradeOperations.BIND_UNION).size)
        assertEquals(0, host.api.calls(TradeOperations.GET_UNION_AUTH_URL).size)
        assertEquals(0, host.api.calls(TradeOperations.LIST_UNION_BINDINGS).size)
    }

    @Test fun taobaoCopyPathShowsPersistentExplanationAndCopyButtonFromRealAppSlots() {
        offerCode()
        assertEquals(0, host.ports.jumps.size)
        rule.onNodeWithText("复制淘口令").assertIsDisplayed()
        val line = rule.onNodeWithText("安装淘宝后下单才有返利").assertIsDisplayed().fetchSemanticsNode()
        val button = rule.onNodeWithText("复制淘口令").fetchSemanticsNode()
        assertTrue("常驻说明在【复制淘口令】上方", line.boundsInWindow.bottom <= button.boundsInWindow.top)
        assertNull("还没复制，不说已复制", host.controller.state.value.toast)
        copy()
        counts(1, 1)
        assertEquals(
            "trade.not_installed.tpwd_copied",
            host.controller.state.value.toast
                ?.key,
        )
        rule.onNodeWithText("已复制淘口令").assertIsDisplayed()
        rule.runOnIdle { host.controller.consumeToast() }
        rule.waitForIdle()
        rule.onNodeWithText("安装淘宝后下单才有返利").assertIsDisplayed()
        counts(1, 1)
    }

    /** 方案还在有效期里：点一次复制一次，不重新要方案。 */
    @Test fun pressingCopyButtonCopiesTheOfferedCodeWithoutANewOpen() {
        offerCode()
        copy()
        counts(1, 1)
        assertEquals(listOf("FIXTURE-TPWD"), host.ports.copies)
    }

    /** 本机查不出装没装：走到复制口令这一步停下来，页面给出【复制淘口令】。 */
    private fun offerCode() {
        host.ports.installation = "unknown"
        host.launch()
        host.buy()
        host.answer()
        counts(1, 0)
    }

    private fun copy() {
        rule.onNode(hasText("复制淘口令") and hasClickAction()).performClick()
        rule.waitForIdle()
    }

    /** 明确没装淘宝、又没有口令：只有一行说明，没有能点的按钮，也没有【分享赚】。 */
    private fun onlyTheSentence() {
        rule.onNodeWithText("安装淘宝后下单才有返利").assertIsDisplayed()
        rule.onNode(hasText("安装淘宝后下单才有返利") and hasClickAction()).assertDoesNotExist()
        rule.onNodeWithTag(ProductTags.BUY).assertDoesNotExist()
        rule.onNodeWithText("复制淘口令").assertDoesNotExist()
    }

    @Test fun taobaoWithoutCopyStepDoesNotClaimCopyAvailable() {
        host.launch()
        onlyTheSentence()
        counts(0, 0)
    }

    /** 点购买之前不知道没装，发了请求才走到没有口令可给：[atTap] 是点下去那一刻查到的。 */
    private fun noCodeAfterTheRequest(atTap: String) {
        host.ports.installation = "unknown"
        host.launch()
        rule.onNodeWithTag(ProductTags.BUY).assertIsDisplayed()
        host.ports.installation = atTap
        host.buy()
        host.answer("scheme")
        counts(1, 0)
        rule.onNodeWithText("复制淘口令").assertDoesNotExist()
        rule.onNodeWithText("已复制淘口令").assertDoesNotExist()
        assertEquals(false, host.controller.state.value.notInstalledTpwd)
        assertNotEquals(
            "trade.not_installed.tpwd_copied",
            host.controller.state.value.toast
                ?.key,
        )
    }

    @Test fun taobaoFoundMissingAtTheTapDoesNotClaimCopyAvailable() {
        noCodeAfterTheRequest("false")
        assertEquals(true, host.controller.state.value.notInstalled)
        rule.onNodeWithText("安装淘宝后下单才有返利").assertIsDisplayed()
        rule.onNode(hasText("安装淘宝后下单才有返利") and hasClickAction()).assertDoesNotExist()
    }

    /** 查不出装没装、淘宝又打不开：只说没打开，不说没装，也不说已复制。 */
    @Test fun taobaoThatDoesNotOpenDoesNotClaimCopyAvailable() {
        noCodeAfterTheRequest("unknown")
        assertEquals(false, host.controller.state.value.notInstalled)
        rule.onNodeWithText("安装淘宝后下单才有返利").assertDoesNotExist()
    }

    @Test fun taobaoFailedCopyDoesNotClaimCopyAvailable() {
        host.ports.copySucceeds = false
        offerCode()
        copy()
        counts(1, 1)
        rule.onNodeWithText("安装淘宝后下单才有返利").assertIsDisplayed()
        rule.onNodeWithText("已复制淘口令").assertDoesNotExist()
        assertNotEquals(
            "trade.not_installed.tpwd_copied",
            host.controller.state.value.toast
                ?.key,
        )
    }

    @Test fun jdCopyStepDoesNotUseTaobaoCopyWording() = absent("jd_no_coupon_single", "copy_tpwd", true)

    @Test fun pddCopyStepDoesNotUseTaobaoCopyWording() = absent("pdd_coupon", "copy_tpwd", true)

    private fun absent(
        card: String,
        step: String,
        copySucceeds: Boolean,
    ) {
        host.ports.copySucceeds = copySucceeds
        host.launch(card)
        host.buy()
        host.answer(step)
        counts(1, 0)
        assertEquals(true, host.controller.state.value.notInstalled)
        val sentence = "安装${TradeDraftTexts.text("platform.${host.platform()}")}后下单才有返利"
        rule.onNodeWithText(sentence).assertIsDisplayed()
        rule.onNode(hasText(sentence) and hasClickAction()).assertDoesNotExist()
        rule.onNodeWithText("复制淘口令").assertDoesNotExist()
        rule.onNodeWithText("已复制淘口令").assertDoesNotExist()
        assertNotEquals(
            "trade.not_installed.tpwd_copied",
            host.controller.state.value.toast
                ?.key,
        )
    }

    @Test fun newDraftKeysHavePageOwnedText() {
        assertEquals("复制淘口令", TradeDraftTexts.text("trade.not_installed.copy_tpwd"))
        assertEquals("已复制淘口令", TradeDraftTexts.text("trade.not_installed.tpwd_copied"))
    }
}
