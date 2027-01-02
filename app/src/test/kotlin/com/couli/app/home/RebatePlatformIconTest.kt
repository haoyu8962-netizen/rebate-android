package com.couli.app.home

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.RebatePage
import com.couli.app.product.productPixels
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 首页平台栏和平台教程上的平台图标：后台发布的图照原样显示，四角不裁（BR-TEXT-24）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RebatePlatformIconTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { HomeVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun aReplacementIconKeepsItsCorners() {
        host.platformIcons = mapOf("taobao" to square())
        host.launch()
        rule.runOnUiThread {
            host.clipboard.purchaseStatus = { if (it == "taobao") "on" else "maintenance" }
            host.clipboard.onPurchaseStatusChanged()
        }
        rule.waitForIdle()
        assertWholeSquare("首页平台栏")
        rule.onNodeWithTag("rebate.shop.taobao").performClick()
        rule.waitForIdle()
        assertEquals(RebatePage.LESSON, host.clipboard.rebateLookup.page)
        assertWholeSquare("平台教程")
    }

    /** 54dp 见方的实心图要整块都在；裁成圆只剩不到八成。 */
    private fun assertWholeSquare(where: String) {
        val page = rule.productPixels()
        val line = IntArray(page.width * page.height)
        page.getPixels(line, 0, page.width, 0, 0, page.width, page.height)
        val painted = line.count { it == MARK }
        assertTrue("$where 只画出 $painted 个像素", painted >= ICON_PIXELS * 98 / 100)
    }

    /** 测试用的图：一整块纯色，不是任何平台的标识。 */
    private fun square() =
        Bitmap
            .createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
            .apply { eraseColor(MARK) }
            .asImageBitmap()

    private companion object {
        const val EDGE = 224
        const val MARK = Color.MAGENTA

        /** xhdpi 下 54dp 是 108 像素。 */
        const val ICON_PIXELS = 108 * 108
    }
}
