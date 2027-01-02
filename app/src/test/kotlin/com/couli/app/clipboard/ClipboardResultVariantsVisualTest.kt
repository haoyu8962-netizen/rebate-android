package com.couli.app.clipboard

import android.app.Application
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClipboardResultVariantsVisualTest {
    @get:Rule val rule = createComposeRule()
    private val driver by lazy { ClipboardVisualDriver(rule) }

    @After fun close() = driver.close()

    @Test fun priceUnavailableHidesEveryAmountAndOffersAnOutlinedRetryBelowTheCard() {
        driver.launch()
        // 故意保留旧金额：availability 优先，不能把服务端残留价格画出来。
        driver.parse(ClipboardVisualFixtures.cards(ClipboardVisualFixtures.card(availability = "price_unavailable")))
        val card = rule.onNodeWithTag(ClipboardScreens.CARD_PREFIX + 0, useUnmergedTree = true).fetchSemanticsNode()
        val nodes = card.descendants()
        val allText = nodes.flatMap { it.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { text -> text.text } }
        val descriptions = nodes.flatMap { it.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() } }
        assertFalse("④ 可见金额和读屏金额均隐藏", (allText + descriptions).any { "¥" in it || "元" in it })
        val hint =
            rule
                .onNode(hasText("暂时查不到该商品价格") and hasAnyAncestor(isDialog()), useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val action = rule.onNode(hasText("稍后再试") and hasAnyAncestor(isDialog())).assertIsDisplayed().assertIsEnabled()
        val b = action.fetchSemanticsNode().boundsInRoot
        assertTrue("提示上、操作下", hint.bottom <= b.top)
        assertTrue("操作在卡内、通宽", card.boundsInRoot.contains(b.center) && b.width >= card.boundsInRoot.width * 0.8f)
        assertFalse("整卡点不动", SemanticsActions.OnClick in card.config)
        OverlayVisualProbe(rule).assertOutline(action.fetchSemanticsNode(), driver.host.surface.toArgb(), driver.host.border.toArgb())
    }

    /** 已下架、暂无返利不出卡（BR-PRICE-08 细则「无返利不出卡」、BR-PRICE-14）：整块只有一句话和【搜相似商品】，没有标题、价格和购买。 */
    @Test fun anOffShelfProductIsOneSentenceWithSimilarSearch() =
        oneSentence(
            ClipboardVisualFixtures.card(availability = "off_shelf"),
            "商品已下架",
        )

    @Test fun aProductWithoutRebateIsOneSentenceWithSimilarSearch() = oneSentence(ClipboardVisualFixtures.noRebate(), "这件商品暂无返利")

    private fun oneSentence(
        source: JsonObject,
        sentence: String,
    ) {
        driver.launch()
        driver.parse(ClipboardVisualFixtures.cards(source))
        rule.onNode(hasText(sentence) and hasAnyAncestor(isDialog()), useUnmergedTree = true).assertIsDisplayed()
        rule.onNode(hasText("搜相似商品") and hasAnyAncestor(isDialog())).assertIsDisplayed().assertIsEnabled()
        for (gone in listOf("购买", "¥", ClipboardVisualFixtures.TITLE)) {
            rule
                .onAllNodes(hasText(gone, substring = true) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
                .assertCountEquals(0)
        }
    }
}
