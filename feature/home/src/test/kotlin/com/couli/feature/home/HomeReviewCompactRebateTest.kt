package com.couli.feature.home

import android.app.Application
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.ProductCardKeys
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 首页商品卡的返利一行写完；视觉对齐和实际触摸目标分别验收。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h2400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeReviewCompactRebateTest {
    @get:Rule
    val rule = createComposeRule()
    private val driver by lazy { HomeVisualTestDriver(rule) }

    @After
    fun close() = driver.close()

    @Test
    fun scrollRebateIsOneLine() = assertCompactHeader("scroll")

    @Test
    fun gridRebateIsOneLine() = assertCompactHeader("grid")

    @Test
    fun feedRebateIsOneLine() = assertCompactHeader("feed")

    @Test
    fun scrollInfoTargetIs48DpUsableAndDoesNotOverlapNeighbors() = assertTouchTarget("scroll")

    @Test
    fun gridInfoTargetIs48DpUsableAndDoesNotOverlapNeighbors() = assertTouchTarget("grid")

    @Test
    fun feedInfoTargetIs48DpUsableAndDoesNotOverlapNeighbors() = assertTouchTarget("feed")

    private fun assertCompactHeader(section: String) {
        driver.show(section)
        val data = HomeReviewFixtures.firstProduct(driver.controller).data
        val inTile = hasAnyAncestor(hasTestTag(HomeTags.tap(section, 1)))

        fun part(text: String) = rule.onNode(hasText(text) and inTile, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

        val label = part(data.rebate.label)
        val amount = part(data.rebate.amountSegments.first())
        val info = rule.onNode(hasContentDescription(data.infoLabel) and inTile, useUnmergedTree = true).fetchSemanticsNode()
        val density = info.layoutInfo.density.density
        assertEquals("「预估返」和金额在同一行", label.center.y, amount.center.y, 2f * density)
        assertTrue("金额紧跟在「预估返」后面", amount.left >= label.right && amount.left - label.right <= 8f * density)
        assertEquals("说明图标与文字垂直居中", amount.center.y, info.boundsInRoot.center.y, 2f * density)
        assertEquals("整行就是一个 48 高的按钮，不再另加高度", 48f, info.boundsInRoot.height / density, 1f)
    }

    private fun assertTouchTarget(section: String) {
        driver.show(section)
        val data = HomeReviewFixtures.firstProduct(driver.controller).data
        val info =
            rule
                .onNode(
                    hasContentDescription(data.infoLabel) and hasAnyAncestor(hasTestTag(HomeTags.tap(section, 1))),
                    useUnmergedTree = true,
                ).fetchSemanticsNode()
        val target = info.touchBoundsInRoot
        val density = info.layoutInfo.density.density
        assertTrue("口径说明触摸宽度 ≥48dp", target.width / density >= 48f)
        assertTrue("口径说明触摸高度 ≥48dp", target.height / density >= 48f)
        val ancestors = generateSequence(info) { it.parent }.map(SemanticsNode::id).toSet()
        rule.onAllNodes(hasClickAction(), useUnmergedTree = true).fetchSemanticsNodes().filter { it.id !in ancestors }.forEach {
            assertFalse("说明命中区与相邻可点区重叠：${it.config}", target.overlaps(it.touchBoundsInRoot))
        }
        // 四个方向距中心 23dp：不能用一个仅 20dp 可点击的 i 配上虚假的尺寸声明蒙混过关。
        val delta = 23f * density
        listOf(Offset(-delta, 0f), Offset(delta, 0f), Offset(0f, -delta), Offset(0f, delta)).forEach { offset ->
            rule.onRoot().performTouchInput { click(target.center + offset) }
            rule.onNodeWithText(driver.controller.cardTexts.text(ProductCardKeys.DISCLAIMER_TITLE)).assertIsDisplayed()
            rule.onNodeWithText(driver.controller.cardTexts.text(ProductCardKeys.DISCLAIMER_CLOSE)).performClick()
        }
    }
}
