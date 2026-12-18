package com.couli.app.home

import android.app.Application
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.Clipboard0724Fixture
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.LINK
import com.couli.app.clipboard.RebatePage
import com.couli.core.network.ApiResult
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 首页、查返利、新手指南和平台教程的整页截图（B4-03～B4-05）：浅色、深色、200% 字号。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RebateVisualSnapshotTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { HomeVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun homeLight() = home("Home-light")

    @Test fun homeDark() = home("Home-dark", dark = true)

    @Test
    @Config(qualifiers = "w390dp-h2400dp-xhdpi")
    fun homeFont200() = home("Home-font200-w390", fontScale = 2f)

    @Test fun lookupLight() = lookup("Lookup-light")

    @Test fun lookupDark() = lookup("Lookup-dark", dark = true)

    @Test
    @Config(qualifiers = "w390dp-h2400dp-xhdpi")
    fun lookupFont200() = lookup("Lookup-font200-w390", fontScale = 2f)

    @Test fun guideLight() = guide("Guide-light")

    @Test fun guideDark() = guide("Guide-dark", dark = true)

    @Test
    @Config(qualifiers = "w390dp-h3000dp-xhdpi")
    fun guideFont200() = guide("Guide-font200-w390", fontScale = 2f)

    @Test fun lessonLight() {
        launch()
        rule.onNodeWithTag("rebate.shop.taobao").performClick()
        capture("Lesson-light")
    }

    private fun launch(
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        host.launch(dark = dark, fontScale = fontScale, statusBar = true)
        rule.runOnUiThread {
            host.clipboard.purchaseStatus = { "on" }
            host.clipboard.onPurchaseStatusChanged()
        }
        host.idle()
    }

    private fun home(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        launch(dark, fontScale)
        capture(name)
    }

    /** 一次查三条：有返利、无返利、识别不了。 */
    private fun lookup(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        launch(dark, fontScale)
        host.api.reply = { ApiResult.Success(Clipboard0724Fixture.json(RESULTS), "trace-b4", null) }
        rule.onNodeWithTag("home_rebate_action").performClick()
        rule.onNode(hasSetTextAction()).performTextReplacement("$LINK\nhttps://e.tb.cn/h.Other1\nhttps://e.tb.cn/h.Other2")
        rule.onNodeWithTag("rebate.submit").performClick()
        host.idle()
        capture(name)
    }

    private fun guide(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        launch(dark, fontScale)
        rule.runOnUiThread { host.clipboard.rebateLookup.show(RebatePage.GUIDE) }
        rule.onNodeWithText(RebateCopy.START).performClick()
        host.idle()
        capture(name)
    }

    private fun capture(name: String) = rule.onRoot().captureRoboImage("src/test/snapshots/rebate-v/$name.png")

    private companion object {
        const val RESULTS =
            """{"results":[{"card":{"product_key":"tb:1","item_ref":"v1.a.b","platform":"taobao","title":"维达抽纸 3 层 100 抽 24 包 整箱",
            "price_fen":5990,"final_price_fen":4990,"coupon_fen":1000,"rebate_min_fen":312,"rebate_max_fen":312,"rebate_basis":"normal",
            "availability":"ok"}},{"card":{"product_key":"tb:2","platform":"taobao","title":"没有返利的商品","final_price_fen":2990,
            "rebate_basis":"no_rebate","rebate_min_fen":0,"rebate_max_fen":0,"availability":"ok"}},{"error_code":30141}]}"""
    }
}
