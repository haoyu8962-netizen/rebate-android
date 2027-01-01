package com.couli.core.designsystem

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 标题可省略，标题前的平台名不可被行内占位截掉：实底标签（拼多多）与带图标的描边标签（唯品会）都要量够宽度。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w320dp-h914dp-xxhdpi", fontScale = 2f)
class Fx05aPlatformInlineTitleTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun solidTagKeepsItsFullNameAtTwoHundredPercentFontScale() = keepsFullName("拼多多")

    @Test
    fun outlinedBadgeKeepsItsFullNameAtTwoHundredPercentFontScale() = keepsFullName("唯品会")

    private fun keepsFullName(name: String) {
        rule.setContent {
            CouliTheme {
                BadgedTitle(platformName = name, title = "全脂纯牛奶 250ml × 24 盒 整箱装", modifier = Modifier)
            }
        }
        val nodes = rule.onAllNodes(hasText(name, substring = false), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("必须检查徽标里的真实文字", 1, nodes.size)
        val node = nodes.single()
        val results = mutableListOf<TextLayoutResult>()
        assertTrue(requireNotNull(node.config[SemanticsActions.GetTextLayoutResult].action).invoke(results))
        assertEquals(1, results.size)
        val result = results.single()
        assertEquals(1, result.lineCount)
        assertFalse(result.isLineEllipsized(0))
        assertFalse(result.didOverflowHeight)
        val textWidth = result.getLineRight(0) - result.getLineLeft(0)
        assertTrue("行内占位不能压缩中文名", textWidth <= node.boundsInRoot.width + 1)
    }
}
