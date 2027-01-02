package com.couli.app.product

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.DETAIL_TITLE_TAG
import com.couli.core.network.ApiResult
import com.couli.feature.product.ProductTags
import com.couli.feature.trade.OpenPurchaseController
import com.couli.generated.DefaultTexts
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 进页就没有返利：只有「这件商品暂无返利」与搜索按钮（BR-PRICE-08 细则「无返利不出卡」「搜相似商品」）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1800dp-xhdpi")
class ProductEntryNoRebateTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductVisualTestHost(rule) }
    private val notice = DefaultTexts.text("no_rebate.notice").orEmpty()
    private val similar = DefaultTexts.text("btn.search_similar").orEmpty()

    @After fun close() = host.close()

    @Test fun showsOnlyTheNoticeAndOneActionAndIsAnnouncedOnce() {
        host.launch("tb_rebate_gone")
        rule.onNodeWithText(notice).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        assertEquals("读屏念的就是画面上那一句", listOf(notice), host.spoken)
        rule.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag(ProductTags.NO_REBATE))).assertCountEquals(1)
        val title = ProductVisualFixtures.card("tb_rebate_gone").text("title")
        listOf("¥", title, "有券", "去购买").forEach {
            rule.onNodeWithText(it, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
        rule.onNodeWithContentDescription(title, substring = true, useUnmergedTree = true).assertDoesNotExist()
        listOf(DETAIL_TITLE_TAG, ProductTags.BUY, ProductTags.ASK_AI, ProductTags.SHARE).forEach {
            rule.onNodeWithTag(it).assertDoesNotExist()
        }
    }

    @Test fun similarSearchKeepsTitleAndPlatformAndNeverStartsAPurchase() {
        host.launch("tb_rebate_gone")
        rule.onNodeWithText(similar).assertIsEnabled().performClick()
        val card = ProductVisualFixtures.card("tb_rebate_gone")
        assertEquals(listOf(card), host.similar)
        val params = OpenPurchaseController.similarParams(host.similar.single())
        assertEquals(card.text("title"), params.text("q"))
        assertEquals("taobao", params.text("platform"))
        assertTrue(host.buys.isEmpty())
        assertEquals("只有进页那次取详情", 1, host.api.calls.size)
    }

    @Test fun missingTitleOffersSearchByNameWithPlatformOnly() {
        val untitled = JsonObject(ProductVisualFixtures.card("tb_rebate_gone") - "title")
        host.api.answer = ApiResult.Success(untitled, ProductVisualApi.TRACE, null)
        host.launch("tb_rebate_gone")
        rule.onNodeWithText(similar).assertDoesNotExist()
        rule.onNodeWithText("用商品名搜索").assertIsEnabled().performClick()
        assertEquals(setOf("platform"), OpenPurchaseController.similarParams(host.similar.single()).keys)
    }

    /** 进页时服务端答不可推广（30148）：同一屏，没有标题就用商品名搜索；没有【重试】与购买按钮。 */
    @Test fun aRefusalOnEntryIsTheSameScreenWithoutRetry() {
        host.api.fail(30148)
        host.launch()
        rule.onNodeWithTag(ProductTags.NO_REBATE).assertExists()
        rule.onNodeWithText(notice).assertExists()
        assertEquals("不带追踪编号", listOf(notice), host.spoken)
        listOf(ProductTags.ERROR, ProductTags.RETRY, ProductTags.BUY).forEach { rule.onNodeWithTag(it).assertDoesNotExist() }
        rule.onNodeWithText("用商品名搜索").assertIsEnabled().performClick()
        val origin = host.similar.single()
        assertEquals(setOf("platform"), OpenPurchaseController.similarParams(origin).keys)
        assertEquals("搜索结果里要去掉它自己", ProductVisualFixtures.card().text("product_key"), origin.text("product_key"))
        assertEquals(1, host.api.calls.size)
    }

    /** 本页取到过标题（剪贴板的卡、重新加载）：还是【搜相似商品】。 */
    @Test fun aRefusalAfterTheTitleWasKnownStillSearchesSimilar() {
        host.launch()
        val title = ProductVisualFixtures.card().text("title")
        host.api.fail(30148)
        rule.runOnIdle { host.controller.reload() }
        rule.waitForIdle()
        rule.onNodeWithText(title, substring = true, useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText(similar).assertIsEnabled().performClick()
        assertEquals(title, OpenPurchaseController.similarParams(host.similar.single()).text("q"))
    }

    @Test fun otherRefusalsStayOnTheirOwnErrorPages() {
        host.api.fail(50303)
        host.launch()
        rule.onNodeWithTag(ProductTags.RETRY).assertIsEnabled()
        listOf(30143 to ProductTags.RESEARCH, 30141 to ProductTags.ERROR, 30121 to ProductTags.RETRY).forEach { (code, tag) ->
            host.api.fail(code)
            rule.runOnIdle { host.controller.reload() }
            rule.waitForIdle()
            rule.onNodeWithTag(tag).assertExists()
            rule.onNodeWithTag(ProductTags.NO_REBATE).assertDoesNotExist()
        }
    }

    @Test fun rebateLostWhileBuyingKeepsTheCardAndItsBuyButton() {
        host.launch()
        host.updateTo("tb_rebate_gone")
        rule.onNodeWithTag(DETAIL_TITLE_TAG).assertExists()
        rule.onNodeWithTag(ProductTags.BUY).assertIsEnabled()
        rule.onNodeWithText("去购买（无返利）", useUnmergedTree = true).assertExists()
        rule.onNodeWithText(notice).assertDoesNotExist()
        rule.onNodeWithText(similar).assertDoesNotExist()
    }

    private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content
}
