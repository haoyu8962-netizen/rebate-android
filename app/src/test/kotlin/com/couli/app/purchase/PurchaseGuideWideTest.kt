package com.couli.app.purchase

import android.app.Application
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.product.productPixels
import com.couli.feature.product.ProductTags
import com.couli.feature.trade.TradeTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 宽屏（800dp）上的去向说明：白底和顶部分隔线与底栏一样铺满整宽，文字留在中间 600dp 里。看屏幕上画出来的颜色。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w800dp-h1280dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PurchaseGuideWideTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PurchaseVisualAppHost(rule) }

    @After fun close() = host.close()

    /** 说明那一行铺满整宽；交回文字的位置。 */
    private fun assertSpansTheWindow(
        card: String,
        sentence: String,
        dark: Boolean = false,
    ): Rect {
        host.launch(card, dark)
        val text =
            rule
                .onNodeWithText(sentence)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val top =
            rule
                .onNodeWithTag(TradeTags.DIRECTION)
                .fetchSemanticsNode()
                .boundsInRoot.top
                .toInt()
        val pixels = rule.productPixels()
        assertEquals("前提：窗口宽 800dp", WINDOW_WIDTH, pixels.width)
        assertTrue("文字在中间 600dp 里：$text", text.left >= COLUMN_LEFT && text.right <= COLUMN_RIGHT)

        val middle = text.center.y.toInt()
        // 文字右边、仍在中间一列里：说明自己的底色
        val surface = pixels.getPixel(text.right.toInt() + BESIDE_TEXT, middle)
        val line = pixels.getPixel(WINDOW_WIDTH / 2, top)
        assertNotEquals("前提：顶部有分隔线", surface, line)
        for (x in listOf(EDGE, COLUMN_LEFT - EDGE, COLUMN_RIGHT + EDGE, WINDOW_WIDTH - 1 - EDGE)) {
            assertEquals("x=$x：底色铺满", surface, pixels.getPixel(x, middle))
            assertEquals("x=$x：分隔线铺满", line, pixels.getPixel(x, top))
        }
        return text
    }

    @Test fun theBackgroundMatchesTheBottomBar() {
        val text = assertSpansTheWindow("jd_no_coupon_single", "将通过浏览器打开京东")
        val buy = rule.onNodeWithTag(ProductTags.BUY).fetchSemanticsNode().boundsInRoot
        assertTrue("说明在购买按钮上方", text.bottom <= buy.top)
        val pixels = rule.productPixels()
        for (x in listOf(EDGE, WINDOW_WIDTH - 1 - EDGE)) {
            assertEquals("与底栏同一个底色", pixels.getPixel(x, buy.center.y.toInt()), pixels.getPixel(x, text.center.y.toInt()))
        }
    }

    @Test fun darkToo() {
        assertSpansTheWindow("jd_no_coupon_single", "将通过浏览器打开京东", dark = true)
    }

    /** 没装淘宝时没有购买按钮，说明照样铺满。 */
    @Test fun theSentenceWithoutABuyButtonSpansTheWindow() {
        assertSpansTheWindow("tb_coupon_range", "安装淘宝后下单才有返利")
        rule.onNodeWithTag(ProductTags.BUY).assertDoesNotExist()
    }

    private companion object {
        /** xhdpi：1dp = 2px。 */
        const val WINDOW_WIDTH = 1_600
        const val COLUMN_LEFT = 200
        const val COLUMN_RIGHT = 1_400
        const val EDGE = 4
        const val BESIDE_TEXT = 20
    }
}
