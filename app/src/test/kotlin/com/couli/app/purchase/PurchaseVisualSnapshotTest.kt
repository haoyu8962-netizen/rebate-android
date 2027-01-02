package com.couli.app.purchase

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.product.ProductVisualFixtures
import com.couli.feature.product.ProductTags
import com.couli.feature.trade.TradeOperations
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** B1–B15。只提供截图入口；作者不运行此类、不录基准。含 Dialog/Sheet 必须整屏捕获所有窗口。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h956dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PurchaseVisualSnapshotTest {
    @get:Rule val rule = createComposeRule()
    private val standard = lazy { PurchaseVisualTestHost(rule) }
    private val actualApp = lazy { PurchaseVisualAppHost(rule) }
    private val host get() = standard.value

    @After fun close() {
        if (standard.isInitialized()) host.close()
        if (actualApp.isInitialized()) actualApp.value.close()
    }

    @Test fun opening() = capture("opening", "ProductBuyOpening-v2-light")

    @Test fun timeout() = capture("timeout", "ProductBuyTimeout-v2-light")

    @Test fun auth() = capture("auth", "ProductAuthSheet-v2-light")

    @Test fun declined() = capture("declined", "ProductAuthDeclined-v2-light")

    @Test fun failed() = capture("failed", "ProductAuthFailed-v2-light")

    @Test fun unavailable() = capture("unavailable", "ProductAuthUnavailable-v2-light")

    @Test fun blocked() = capture("blocked", "ProductAuthBlocked-light")

    @Test fun blocked30103() = capture("blocked30103", "state-30103-light")

    @Test fun blocked30151() = capture("blocked30151", "state-30151-light")

    @Test fun unconfirmed() = capture("unconfirmed", "ProductPriceUnconfirmed-light")

    @Test fun cannotBuy() = capture("cannot_buy", "state-30121-light")

    @Test fun cannotBuyDark() = capture("cannot_buy", "state-30121-dark", dark = true)

    @Test
    @Config(qualifiers = "w320dp-h956dp-xhdpi")
    fun cannotBuyFont200() = capture("cannot_buy", "state-30121-font200-w320-light", fontScale = 2f)

    @Test fun maintenance() = capture("maintenance", "ProductConvertPaused-v2-light")

    /** 去浏览器的说明在点购买之前就有。 */
    @Test fun browser() {
        val app = actualApp.value
        app.launch("jd_no_coupon_single")
        rule.onNodeWithText("将通过浏览器打开京东").assertIsDisplayed()
        assertEquals("还没点购买", 0, app.api.calls(TradeOperations.OPEN_LINK).size)
        shot("ProductJumpBrowser-v2-light")
    }

    @Test fun sdk() = capture("sdk", "ProductJumpSdkFailed-v2-light")

    @Test fun tip() = capture("tip", "ProductJumpTip-v2-light")

    @Test fun price() = capture("price", "ProductPriceChanged-v2-light")

    @Test fun coupon() = capture("coupon", "ProductCouponGone-light")

    @Test fun price_rebate() = capture("price_rebate", "ProductPriceChangedRebateGone-v2-light")

    @Test fun cached() = capture("cached", "ProductRequoteCached-light")

    @Test fun cancel_price() = capture("cancel_price", "ProductPriceChangedCancelled-v2-light")

    @Test fun cancel_price_rebate() = capture("cancel_price_rebate", "ProductPriceChangedRebateGoneCancelled-v2-light")

    @Test fun authDark() = capture("auth", "ProductAuthSheetDark-dark", dark = true)

    @Test fun tipDark() = capture("tip", "ProductJumpTipDark-dark", dark = true)

    @Test fun priceDark() = capture("price", "ProductPriceChangedDark-dark", dark = true)

    @Test fun blockedDark() = capture("blocked", "ProductAuthBlocked-dark", dark = true)

    @Test fun openingDark() = capture("opening", "ProductBuyOpening-v2-dark", dark = true)

    @Test fun cancel_priceDark() = capture("cancel_price", "ProductPriceChangedCancelled-v2-dark", dark = true)

    @Test
    @Config(qualifiers = "w390dp-h667dp-xhdpi")
    fun authFont200() = capture("auth", "state-auth-font200-h667-light", fontScale = 2f)

    @Test
    @Config(qualifiers = "w390dp-h667dp-xhdpi")
    fun tipFont200() = capture("tip", "state-tip-font200-h667-light", fontScale = 2f)

    @Test
    @Config(qualifiers = "w390dp-h956dp-xhdpi")
    fun unconfirmedFont200() = capture("unconfirmed", "state-unconfirmed-font200-h956-light", fontScale = 2f)

    /** 标题带两个价格：320 宽加两倍字也不截断。 */
    @Test
    @Config(qualifiers = "w320dp-h956dp-xhdpi")
    fun priceFont200() = capture("price", "state-price-font200-w320-light", fontScale = 2f)

    @Test
    @Config(qualifiers = "w390dp-h1000dp-xhdpi")
    fun notInstalled() = installed(false)

    @Test
    @Config(qualifiers = "w390dp-h1000dp-xhdpi")
    fun notInstalledDark() = installed(true)

    @Test
    @Config(qualifiers = "w390dp-h1130dp-xhdpi")
    fun pendingNotify() = pending("ProductPendingTrack-v2-light", claim = false, decided = false)

    @Test
    @Config(qualifiers = "w390dp-h1130dp-xhdpi")
    fun pendingNotifyDark() = pending("ProductPendingTrack-dark", claim = false, decided = false, dark = true)

    /** 320 宽加两倍字：按钮换到说明下一行，不截断。 */
    @Test
    @Config(qualifiers = "w320dp-h1600dp-xhdpi")
    fun pendingNotifyLargeText() = pending("ProductPendingTrack-font200-w320-light", claim = false, decided = false, fontScale = 2f)

    @Test
    @Config(qualifiers = "w390dp-h1050dp-xhdpi")
    fun pendingDecided() = pending("ProductPendingTrackDecided-v2-light", claim = false, decided = true)

    @Test
    @Config(qualifiers = "w390dp-h1082dp-xhdpi")
    fun pendingClaim() = pending("ProductPendingTrackClaim-light", claim = true, decided = true)

    @Test
    @Config(qualifiers = "w390dp-h1082dp-xhdpi")
    fun pendingDark() = pending("ProductPendingTrackClaim-dark", claim = true, decided = true, dark = true)

    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun offShelfAfterOpen() = capture("off_shelf", "ProductOffShelf-v3-light")

    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun offShelfAfterOpenDark() = capture("off_shelf", "ProductOffShelfDark-dark", dark = true)

    private fun capture(
        scenario: String,
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        host.fillQuote =
            when (scenario.removePrefix("cancel_")) {
                "price" -> ProductVisualFixtures.card("tb_price_changed")
                "price_rebate" -> ProductVisualFixtures.card("tb_price_changed_rebate_gone")
                else -> null
            }
        host.showTip = scenario == "tip"
        host.launch("tb_coupon_range", dark, fontScale, shell = true)
        host.prepare(scenario, rule)
        host.assertScenarioReady(scenario)
        if (scenario == "off_shelf") rule.onNodeWithTag(ProductTags.SEARCH_SIMILAR).assertExists()
        host.counts(open = 1, jumps = if (scenario == "cached") 1 else 0, auth = (if (scenario == "failed") 1 else 0) to 0)
        shot(name)
    }

    private fun installed(dark: Boolean) {
        val app = actualApp.value
        app.ports.installation = "unknown"
        app.launch(dark = dark)
        app.buy()
        app.answer()
        assertEquals("给出【复制淘口令】，还没点", 0, app.ports.copies.size)
        rule.onNodeWithText("复制淘口令").assertIsDisplayed()
        shot("ProductJumpNotInstalled-v2-${if (dark) "dark" else "light"}")
    }

    private fun pending(
        name: String,
        claim: Boolean,
        decided: Boolean,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        val pending = PurchaseVisualPending(host, rule)
        pending.permission = if (decided) "granted" else "not_determined"
        host.extraBanner = { PurchaseVisualPendingSlot(pending) }
        host.launch(dark = dark, fontScale = fontScale, shell = true)
        pending.show(claim)
        rule.assertPurchasePendingSlot()
        host.counts(open = 1, jumps = 1)
        shot(name)
    }

    private fun shot(name: String) {
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(300)
        captureScreenRoboImage("src/test/snapshots/product-v/purchase/$name.png")
    }
}
