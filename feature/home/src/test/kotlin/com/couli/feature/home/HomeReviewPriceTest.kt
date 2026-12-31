package com.couli.feature.home

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** r1 S1-1 / S1-2：真实首页卡：残缺卡不画、大字号金额排版。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h2400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeReviewPriceTest {
    @get:Rule
    val rule = createComposeRule()
    private val driver by lazy { HomeVisualTestDriver(rule) }

    @After
    fun close() = driver.close()

    @Test
    fun scrollProductWithoutRebateIsNotDrawn() = assertNotDrawn("scroll")

    @Test
    fun gridProductWithoutRebateIsNotDrawn() = assertNotDrawn("grid")

    @Test
    fun feedProductWithoutRebateIsNotDrawn() = assertNotDrawn("feed")

    @Test
    fun scrollLongAmountsAtFont200Width390AreNotClipped() = assertLongAmounts()

    @Test
    @Config(qualifiers = "w320dp-h2400dp-xhdpi")
    fun scrollLongAmountsAtFont200Width320AreNotClipped() = assertLongAmounts()

    /** BR-PRICE-08 细则「残缺卡不出」：没有返利金额的商品不画；整块没有别的商品就一起收起。 */
    private fun assertNotDrawn(section: String) {
        driver.show(section, fixture = HomeReviewFixtures.product(section, noRebate = true))
        assertTrue(
            driver.controller.state.value.cards
                .isEmpty(),
        )
        rule.onNodeWithTag(HomeTags.tap(section, 1)).assertDoesNotExist()
        rule.onNodeWithTag(HomeTags.CARD_PREFIX + section).assertDoesNotExist()
    }

    private fun assertLongAmounts() {
        driver.show("scroll", scale = 2f, fixture = HomeReviewFixtures.product("scroll", longAmounts = true))
        val data = HomeReviewFixtures.firstProduct(driver.controller).data
        val subLine = checkNotNull(data.price?.subLine)
        assertTrue(subLine.contains("199999.98") && subLine.contains("99999.99"))
        rule.onNodeWithTag(HomeTags.tap("scroll", 1)).assertExists()
        val nodes =
            rule.onAllNodes(
                SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and
                    hasAnyAncestor(hasTestTag(HomeTags.tap("scroll", 1))),
                useUnmergedTree = true,
            )
        val layouts = mutableListOf<TextLayoutResult>()
        repeat(nodes.fetchSemanticsNodes().size) { index ->
            nodes[index].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action -> assertTrue(action(layouts)) }
        }
        val expected = setOf("¥99999.99", "¥88888.88", "–¥99999.99", subLine)
        val selected = layouts.filter { it.layoutInput.text.text in expected }
        assertEquals("不能靠删掉金额或副行通过", expected, selected.map { it.layoutInput.text.text }.toSet())
        selected.forEach { layout ->
            val text = layout.layoutInput.text.text
            assertFalse("$text 宽度裁切", layout.didOverflowWidth)
            assertFalse("$text 高度裁切", layout.didOverflowHeight)
            assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1))
            if (text != subLine) assertEquals("金额段不能拆数字", 1, layout.lineCount)
            repeat(layout.lineCount) { assertFalse("$text 不能省略", layout.isLineEllipsized(it)) }
        }
    }
}
