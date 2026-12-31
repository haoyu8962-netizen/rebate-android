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
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.ProductImageLoader
import com.couli.core.network.ApiResult
import com.couli.feature.product.ProductTags
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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
        val picture = hasClickAction() and hasContentDescription("商品主图") and hasAnyAncestor(hasTestTag(VIEWER))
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

    /** 只重取失败的那一张，商品不重取；大图里同样能重试（app-product-detail「主图」）。 */
    @Test fun aFailedPictureIsRetriedOnItsOwnInTheHeroAndInTheViewer() {
        val loaded = mutableListOf<String>()
        var broken = setOf("1", "2")

        fun url(name: String) = "https://img.example.test/product-v/$name.png"
        host.imageLoader =
            ProductImageLoader { url ->
                loaded += url
                if (broken.any { url == url(it) }) null else ProductVisualFixtures.images.load(url)
            }
        val images = buildJsonArray { listOf("1", "2").forEach { name -> add(buildJsonObject { put("url", url(name)) }) } }
        host.api.answer = ApiResult.Success(JsonObject(ProductVisualFixtures.card() + ("images" to images)), ProductVisualApi.TRACE, null)
        host.launch()
        val retry = hasTestTag("product_image_retry")
        rule.onNodeWithText("图片加载失败", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("点一下重试", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag(ProductTags.BUY).assertIsDisplayed()
        broken = setOf("2")
        rule.onNode(retry and hasContentDescription("商品主图，图片加载失败")).performClick()
        rule.waitForIdle()
        rule.onNode(retry).assertDoesNotExist()
        assertEquals("第二张没有跟着重取", listOf(url("1"), url("2"), url("1")), loaded)
        open()
        rule.onNodeWithTag(VIEWER).performTouchInput { swipeLeft() }
        rule.waitForIdle()
        val failed = retry and hasContentDescription("商品图 2，图片加载失败") and hasAnyAncestor(hasTestTag(VIEWER))
        rule.onNode(failed).assertIsDisplayed()
        broken = emptySet()
        rule.onNode(failed).performClick()
        rule.waitForIdle()
        rule.onNode(hasContentDescription("商品图 2") and hasAnyAncestor(hasTestTag(VIEWER))).assertIsDisplayed()
        assertEquals("商品只取过一次", 1, host.api.calls.size)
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
