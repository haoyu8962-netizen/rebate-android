package com.couli.app.product

import android.app.Application
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.DETAIL_TITLE_TAG
import com.couli.feature.product.ProductTags
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** D1 / D5 / D6 / D8 / D10 / D11：位置、实际点击与读屏，而不只查文字存在。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProductVisualStructureTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun systemBackDeliversOneCallbackAndInvalidatesInFlightRequest() {
        val gate = CompletableDeferred<Unit>()
        host.api.hold = gate
        host.launch()
        assertEquals(1, host.api.calls.size)
        host.systemBack()
        assertEquals(1, host.backs)
        assertTrue(host.api.cancelled.isNotEmpty())
        rule.runOnIdle { gate.complete(Unit) }
        rule.waitForIdle()
        rule.onNodeWithTag(ProductTags.BUY).assertDoesNotExist()
    }

    @Test fun toolbarBackDeliversOneCallbackAndTitleKeepsHeading() {
        host.launch()
        rule.onNodeWithText("商品详情").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        rule.onNodeWithContentDescription("返回").performClick()
        assertEquals(1, host.backs)
    }

    @Test fun compareReasonReplacesRebateInsidePriceCardAndPassesOriginalProduct() {
        host.launchCompare()
        val reason = rule.onNodeWithTag(ProductTags.COMPARE_REASON).fetchSemanticsNode()
        val title = rule.onNodeWithTag(DETAIL_TITLE_TAG).fetchSemanticsNode()
        val price = rule.onNodeWithText("¥12.34", useUnmergedTree = true).fetchSemanticsNode()
        val priceCard = outerBounds(commonLayout(title.layoutInfo, price.layoutInfo))
        assertContainsRect(priceCard, reason.boundsInRoot)
        assertTrue(
            "原因行在价格之下、标题之上",
            reason.boundsInRoot.top >= price.boundsInRoot.bottom &&
                reason.boundsInRoot.bottom <= title.boundsInRoot.top,
        )
        rule.onNodeWithText("暂无返利", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("看看相似商品").performClick()
        assertEquals(listOf(ProductVisualFixtures.card("pdd_price_compare")), host.similar)
        assertEquals(0, host.buys.size)
    }

    /** 点购买时下架（BR-PRICE-14；排法见 BR-PRICE-08 细则「搜相似商品」的「按钮」）：只留标题与一句状态，原购买按钮的位置换成【搜相似商品】。 */
    @Test fun offShelfAfterUpdateHidesAllAmountsBenefitsAndDisclaimerAndReplacesBuyWithSimilar() {
        host.launch()
        rule.onNodeWithTag(ProductTags.COUPON).assertIsDisplayed()
        rule.runOnIdle { host.controller.updateProduct { JsonObject(it + ("availability" to JsonPrimitive("off_shelf"))) } }
        rule.waitForIdle()
        rule.onNodeWithTag(ProductTags.BUY).assertDoesNotExist()
        rule.onNodeWithTag(ProductTags.DISCLAIMER).assertDoesNotExist()
        listOf("¥", "预估返", "券后", "有券", "价格走势", "以结算为准", "购买", "乳品生活旗舰店").forEach { text ->
            rule.onNodeWithText(text, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
        rule.onAllNodesWithText("商品已下架", useUnmergedTree = true).assertCountEquals(1)
        val title =
            ProductVisualFixtures
                .card()
                .getValue("title")
                .jsonPrimitive.content
        rule
            .onNodeWithContentDescription("淘宝 $title")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        val status = rule.onNodeWithText("商品已下架").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "状态单独一句，在标题下面",
            status.top >=
                rule
                    .onNodeWithTag(DETAIL_TITLE_TAG)
                    .fetchSemanticsNode()
                    .boundsInRoot.bottom,
        )
        val ai = rule.onNodeWithTag(ProductTags.ASK_AI).fetchSemanticsNode().boundsInRoot
        val similar = rule.onNodeWithTag(ProductTags.SEARCH_SIMILAR).fetchSemanticsNode().boundsInRoot
        assertTrue("在底栏、【问问 AI】右边（原购买按钮的位置）", ai.right <= similar.left && ai.top < similar.bottom && similar.top < ai.bottom)
        rule.onNodeWithTag(ProductTags.SEARCH_SIMILAR).assertIsEnabled().performClick()
        assertEquals(1, host.similar.size)
        assertTrue(host.buys.isEmpty())
    }

    @Test fun loadingUsesLiveRegionAndShowsADisabledLoadingButtonWithoutAmounts() {
        host.api.hold = CompletableDeferred()
        host.launch()
        rule
            .onNodeWithTag(ProductTags.LOADING)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("加载中")))
        rule.onNode(hasText("加载中") and hasClickAction()).assertIsDisplayed().assertIsNotEnabled()
        rule.onNodeWithText("¥", substring = true, useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithTag(ProductTags.BUY).assertDoesNotExist()
    }

    /** 进页就已下架且取不到标题（BR-PRICE-08）：只有一句提示与【用商品名搜索】。 */
    @Test fun entryOffShelfIsAnnouncedOnceWithOnlySimilarSearchAndNoInventedCard() {
        host.api.fail(30141)
        host.launch()
        assertEquals(listOf("商品已下架"), host.spoken)
        rule
            .onNodeWithText("商品已下架")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        rule.onNode(hasClickAction() and hasAnyAncestor(hasTestTag(ProductTags.ERROR))).assert(hasText("用商品名搜索"))
        rule.onNodeWithTag(ProductTags.ASK_AI).assertDoesNotExist()
        rule.onNodeWithTag(DETAIL_TITLE_TAG).assertDoesNotExist()
        rule.onNodeWithTag(ProductTags.BUY).assertDoesNotExist()
    }

    @Test fun expiredKeepsResearchCallbackAndDoesNotRetryDetail() {
        host.api.fail(30143)
        host.launch()
        rule
            .onNodeWithTag(ProductTags.RESEARCH)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
        assertEquals(1, host.researches)
        assertEquals(1, host.api.calls.size)
        assertEquals(1, host.spoken.size)
        rule.onNodeWithTag(ProductTags.RETRY).assertDoesNotExist()
    }

    @Test fun genericErrorUsesHeadingAnnouncesOnceAndRetriesOnce() {
        host.api.fail(50401)
        host.launch()
        assertEquals(1, host.spoken.size)
        assertTrue(host.spoken.single().endsWith("（000123）"))
        assertEquals("加载失败，出了点问题，请稍后再试（000123）", host.spoken.single())
        rule.onNodeWithText("出了点问题，请稍后再试（000123）").assertIsDisplayed()
        rule.onNodeWithText("加载失败").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        rule.onNodeWithTag(ProductTags.RETRY).performClick()
        assertEquals(2, host.api.calls.size)
    }

    @Test fun priceCardIsTheLastBlockWithoutDisclaimerPanel() {
        host.launch()
        host.updateTo("tb_rebate_gone")
        rule.onNodeWithTag(DETAIL_TITLE_TAG).performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag(ProductTags.DISCLAIMER).assertDoesNotExist()
        rule.onNodeWithText("按单件计算", substring = true, useUnmergedTree = true).assertDoesNotExist()
        assertFalse(host.controller.state.value.product == null)
    }

    @Test fun outOfScopeFavoriteTrendAndShareStayAbsent() {
        host.launch()
        listOf("收藏", "分享赚", "近 30 天券后价", "近 30 天价格").forEach { rule.onNodeWithText(it).assertDoesNotExist() }
        assertEquals(1, host.api.calls.size)
    }
}
