package com.couli.app.product

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.ProductImageLoader
import com.couli.feature.product.ProductTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 商品详情看大图（app-product-detail「主图与大图」，本批单张图）：点开只看，关掉回到原来的详情，不触发购买。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProductImageViewerTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductVisualTestHost(rule) }

    @After fun close() = host.close()

    private fun open() {
        rule.onNodeWithTag(HERO).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(VIEWER).assertIsDisplayed()
    }

    @Test fun theImageOpensAndBothWaysOutReturnToTheSameDetail() {
        host.launch()
        val loads = host.api.calls.size
        open()
        rule.onNodeWithTag(CLOSE).performClick()
        rule.onNodeWithTag(VIEWER).assertDoesNotExist()
        rule.onNodeWithTag(ProductTags.PAGE).assertIsDisplayed()
        rule.onNodeWithTag(ProductTags.BUY).assertIsDisplayed()
        assertEquals("看图不重取商品", loads, host.api.calls.size)
        assertEquals(0, host.backs)
        assertTrue(host.buys.isEmpty())
    }

    /** 系统返回键只关大图，不把详情页也退掉。 */
    @Test fun theSystemBackKeyOnlyClosesTheViewer() {
        host.launch()
        open()
        androidx.test.espresso.Espresso
            .pressBack()
        rule.waitForIdle()
        rule.onNodeWithTag(VIEWER).assertDoesNotExist()
        rule.onNodeWithTag(ProductTags.PAGE).assertIsDisplayed()
        assertEquals("详情页没有被退掉", 0, host.backs)
    }

    @Test fun tappingThePictureZoomsAndTapsBack() {
        host.launch()
        open()
        val picture = hasClickAction() and hasContentDescription("商品图片", substring = true) and hasAnyAncestor(hasTestTag(VIEWER))
        assertEquals("放大商品图片", label(picture))
        rule.onNode(picture).performClick()
        assertEquals("还原商品图片", label(picture))
        rule.onNode(picture).performClick()
        assertEquals("放大商品图片", label(picture))
    }

    @Test fun theHeroTellsScreenReadersWhatATapDoes() {
        host.launch()
        assertEquals("查看大图", label(hasTestTag(HERO)))
    }

    @Test fun withoutAPictureThereIsNothingToOpen() {
        host.imageLoader = ProductImageLoader { null }
        host.launch()
        rule.onNode(hasTestTag(HERO) and hasClickAction()).assertDoesNotExist()
        rule.onNodeWithTag(HERO).assertIsDisplayed()
    }

    /** 下架后详情不显示图（BR-PRICE-08 细则「搜相似商品」的「按钮」），也就没有大图可看；正开着的大图一起收起。 */
    @Test fun anOffShelfProductHasNoImageToOpen() {
        host.launch()
        open()
        host.updateTo("tb_off_shelf")
        rule.onNodeWithTag(VIEWER).assertDoesNotExist()
        rule.onNodeWithTag(HERO).assertDoesNotExist()
        rule.onNodeWithTag(ProductTags.PAGE).assertIsDisplayed()
        assertTrue(host.buys.isEmpty())
    }

    private fun label(matcher: androidx.compose.ui.test.SemanticsMatcher) =
        rule
            .onNode(matcher)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsActions.OnClick)
            ?.label

    private companion object {
        const val HERO = "product_hero"
        const val VIEWER = "product_image_viewer"
        const val CLOSE = "product_image_close"
    }
}
