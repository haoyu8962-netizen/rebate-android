package com.couli.app.product

import android.app.Application
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.DETAIL_TITLE_TAG
import com.couli.core.designsystem.ErrorStateFocus
import com.couli.feature.product.ProductTags
import com.couli.feature.trade.OpenPurchaseController
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w320dp-h844dp-xhdpi")
class ProductOffShelfScreenTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun entryOffShelfPassesTheOriginButRoutesWithOnlyThePlatform() {
        host.api.fail(30141)
        host.launch(dark = true, fontScale = 2f)
        rule.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag(ProductTags.ERROR))).assertCountEquals(1)
        rule.onNodeWithTag(DETAIL_TITLE_TAG).assertDoesNotExist()
        rule.onNodeWithTag(ProductTags.BUY).assertDoesNotExist()
        rule.onNodeWithText("用商品名搜索", useUnmergedTree = true).assertNoTextOverflow()
        rule.onNodeWithText("用商品名搜索").assertIsEnabled().performClick()

        val platformOnly = JsonObject(mapOf("platform" to JsonPrimitive("taobao")))
        val origin =
            JsonObject(
                platformOnly +
                    ("product_key" to ProductVisualFixtures.card().getValue("product_key")) +
                    ("availability" to JsonPrimitive("off_shelf")),
            )
        assertEquals(listOf(origin), host.similar)
        assertEquals(platformOnly, OpenPurchaseController.similarParams(host.similar.single()))
        assertEquals(listOf("商品已下架（000123）"), host.spoken)
        assertTrue(host.buys.isEmpty())
        assertEquals(1, host.api.calls.size)
    }

    @Test fun detailUpdateKeepsAiAndReplacesBuyWithSimilar() {
        host.launch()
        host.updateTo("tb_off_shelf")
        rule.onNodeWithTag(ProductTags.BUY).assertDoesNotExist()
        rule.onNodeWithTag(ProductTags.ASK_AI).assertIsDisplayed()
        rule.onNodeWithText("¥", substring = true, useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("商品已下架").assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        rule.onNodeWithTag(ProductTags.SEARCH_SIMILAR).assertIsEnabled().performClick()

        val card = ProductVisualFixtures.card("tb_off_shelf")
        assertEquals("原商品整张交出去，搜索页才能把它排除", listOf(card), host.similar)
        assertEquals(
            "搜索参数只有原样标题与同平台",
            JsonObject(mapOf("q" to card.getValue("title"), "platform" to JsonPrimitive("taobao"))),
            OpenPurchaseController.similarParams(host.similar.single()),
        )
        rule.onNodeWithTag(ProductTags.ASK_AI).assertIsEnabled().performClick()
        assertEquals("下架后【问问 AI】照常能用", 1, host.asks)
        assertEquals(1, host.similar.size)
        assertTrue(host.buys.isEmpty())
        assertEquals(1, host.api.calls.size)
    }

    @Test fun detailUpdateLeavesTimeForTheStatusBeforeFocusingSearch() {
        host.launch()
        rule.mainClock.autoAdvance = false
        rule.runOnIdle { host.controller.updateProduct { ProductVisualFixtures.card("tb_off_shelf") } }
        rule.mainClock.advanceTimeByFrame()

        val search = rule.onNodeWithTag(ProductTags.SEARCH_SIMILAR)
        search.assertIsNotFocused()
        rule.onNodeWithText("商品已下架").assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        rule.mainClock.advanceTimeBy(ErrorStateFocus.MAX_MILLIS)
        search.assertIsFocused()
        assertTrue(host.spoken.isEmpty())
    }

    /** AI 找货没开放时没有【问问 AI】，【搜相似商品】不受影响。 */
    @Test fun similarStaysWhenAiIsUnavailable() {
        host.launch("tb_off_shelf", askEnabled = false)
        rule.onNodeWithTag(ProductTags.ASK_AI).assertDoesNotExist()
        rule.onNodeWithTag(ProductTags.BUY).assertDoesNotExist()
        rule.onNodeWithTag(ProductTags.SEARCH_SIMILAR).assertIsEnabled().performClick()
        assertEquals(listOf(ProductVisualFixtures.card("tb_off_shelf")), host.similar)
    }

    /** 320dp 宽、200% 字号：标题、状态、按钮都不截断，按钮热区不小于 48dp。 */
    @Test fun narrowDoubleSizePageKeepsEveryWordAndTouchTarget() {
        host.launch("tb_off_shelf", dark = true, fontScale = 2f)
        val title =
            ProductVisualFixtures
                .card("tb_off_shelf")
                .getValue("title")
                .jsonPrimitive.content
        rule.onNodeWithText(title, substring = true, useUnmergedTree = true).performScrollTo().assertNoTextOverflow()
        rule.onNodeWithText("商品已下架", useUnmergedTree = true).performScrollTo().assertNoTextOverflow()
        rule.onNodeWithText("搜相似商品", useUnmergedTree = true).assertNoTextOverflow()
        listOf(ProductTags.ASK_AI, ProductTags.SEARCH_SIMILAR).forEach { tag ->
            val node = rule.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode()
            val target = 48 * node.layoutInfo.density.density
            assertTrue("$tag 热区", node.boundsInRoot.width >= target && node.boundsInRoot.height >= target)
        }
    }

    @Test fun otherDisabledPurchaseStatesHaveNoSimilarAction() {
        host.launch("price_unavailable")
        assertDisabledPurchaseWithoutSimilar()
        host.updateTo("tb_coupon_range")
        host.status = "maintenance"
        host.refresh()
        assertDisabledPurchaseWithoutSimilar()
        host.status = "on"
        rule.runOnIdle { host.controller.updateProduct { JsonObject(it - "cta") } }
        assertDisabledPurchaseWithoutSimilar()
    }

    private fun assertDisabledPurchaseWithoutSimilar() {
        rule.onNodeWithTag(ProductTags.SEARCH_SIMILAR).assertDoesNotExist()
        rule.onNodeWithTag(ProductTags.BUY).assertIsNotEnabled()
    }
}
