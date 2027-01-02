package com.couli.app.purchase

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.feature.trade.TradeOperations
import com.couli.feature.trade.TradeTags
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 点购买之前的去向说明、查不到授权结果、三个出口竖着排、「已回到凑狸」。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h956dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PurchaseGuideSnapshotTest {
    @get:Rule val rule = createComposeRule()
    private val page = lazy { PurchaseVisualAppHost(rule) }
    private val parts = lazy { PurchaseVisualTestHost(rule) }

    @After fun close() {
        if (page.isInitialized()) page.value.close()
        if (parts.isInitialized()) parts.value.close()
    }

    @Test fun web() = direction("pdd_coupon", "将打开拼多多网页版下单", "web-light")

    @Test fun webDark() = direction("pdd_coupon", "将打开拼多多网页版下单", "web-dark", dark = true)

    @Test
    @Config(qualifiers = "w320dp-h956dp-xhdpi")
    fun webFont200() = direction("pdd_coupon", "将打开拼多多网页版下单", "web-font200-w320-light", fontScale = 2f)

    @Test fun install() = direction("tb_coupon_range", "安装淘宝后下单才有返利", "install-light")

    private fun direction(
        card: String,
        sentence: String,
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        page.value.launch(card, dark, fontScale)
        rule.onNodeWithText(sentence).assertIsDisplayed()
        shot("direction-$name")
    }

    @Test fun unknown() = checkFailed("auth-check-light")

    @Test fun unknownDark() = checkFailed("auth-check-dark", dark = true)

    @Test
    @Config(qualifiers = "w320dp-h956dp-xhdpi")
    fun unknownFont200() = checkFailed("auth-check-font200-w320-light", fontScale = 2f)

    /** 限流期间：再查、无返利购买都置灰，只能先不买。 */
    @Test fun limited() = checkFailed("auth-check-limited-light", code = 42901)

    @Test fun limitedDark() = checkFailed("auth-check-limited-dark", dark = true, code = 42901)

    private fun checkFailed(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
        code: Int = 50001,
    ) {
        val host = parts.value
        host.launch("pdd_coupon", dark, fontScale, shell = true)
        host.buy()
        host.fail(30111, JsonObject(mapOf("auth_jump" to PurchaseVisualFixtures.plan("h5", "https://auth.example.test/pdd"))))
        rule.onNodeWithTag(TradeTags.AUTHORIZE).performClick()
        rule.waitForIdle()
        rule.runOnIdle {
            host.controller.onBackground()
            host.controller.onForeground()
        }
        rule.waitForIdle()
        rule.runOnIdle { host.api.fail(code, op = TradeOperations.LIST_UNION_BINDINGS) }
        rule.waitForIdle()
        inDialog("重新查询").assertIsDisplayed()
        shot(name)
    }

    @Test
    @Config(qualifiers = "w320dp-h956dp-xhdpi")
    fun declinedFont200() {
        parts.value.launch(fontScale = 2f, shell = true)
        parts.value.prepare("declined", rule)
        inDialog("先不买了").assertIsDisplayed()
        shot("declined-font200-w320-light")
    }

    @Test fun returned() = returnSheet("returned-light")

    @Test fun returnedDark() = returnSheet("returned-dark", dark = true)

    @Test
    @Config(qualifiers = "w320dp-h956dp-xhdpi")
    fun returnedFont200() = returnSheet("returned-font200-w320-light", fontScale = 2f)

    private fun returnSheet(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        val host = page.value
        host.ports.installation = "true"
        host.ports.launches = true
        host.launch("jd_no_coupon_single", dark, fontScale)
        host.buy()
        host.answer("scheme")
        rule.runOnIdle {
            host.controller.onBackground()
            host.controller.onForeground()
        }
        rule.waitForIdle()
        inDialog("已回到凑狸").assertIsDisplayed()
        shot(name)
    }

    private fun inDialog(text: String) = rule.onNode(hasText(text) and hasAnyAncestor(isDialog()), useUnmergedTree = true)

    private fun shot(name: String) {
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(300)
        captureScreenRoboImage("src/test/snapshots/product-v/purchase-guide/$name.png")
    }
}
