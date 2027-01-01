package com.couli.core.designsystem

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText as textMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 浅橙按钮两种用法：默认是列表里的小胶囊；standardShape 时左右内边距与同尺寸的其他按钮一样，高都不小于 48。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TonalButtonShapeTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun standardShapeUsesTheSamePaddingAsOtherButtonsAndTheDefaultStaysSmall() {
        rule.setContent {
            CouliTheme {
                Column {
                    Sample("small", CouliButtonVariant.TONAL)
                    Sample("standard", CouliButtonVariant.TONAL, standardShape = true)
                    Sample("compact", CouliButtonVariant.TONAL, CouliButtonSize.COMPACT, standardShape = true)
                    Sample("primary", CouliButtonVariant.PRIMARY)
                }
            }
        }
        assertEquals("默认小胶囊", CouliSpacing.space2.value, sidePadding("small"), TOLERANCE)
        assertEquals("标准尺寸", CouliSpacing.space5.value, sidePadding("standard"), TOLERANCE)
        assertEquals("与主按钮相同", sidePadding("primary"), sidePadding("standard"), TOLERANCE)
        assertEquals("紧凑尺寸", CouliSpacing.space4.value, sidePadding("compact"), TOLERANCE)
        val height =
            rule
                .onNodeWithTag("compact")
                .fetchSemanticsNode()
                .boundsInRoot.height / density()
        assertEquals("紧凑尺寸由最小高定高", CouliSizes.touchTarget.value, height, TOLERANCE)
    }

    @androidx.compose.runtime.Composable
    private fun Sample(
        tag: String,
        variant: CouliButtonVariant,
        size: CouliButtonSize = CouliButtonSize.STANDARD,
        standardShape: Boolean = false,
    ) = CouliButton(
        text = LABEL,
        onClick = {},
        modifier = Modifier.testTag(tag),
        variant = variant,
        size = size,
        standardShape = standardShape,
    )

    private fun density() =
        rule
            .onNodeWithTag("small")
            .fetchSemanticsNode()
            .layoutInfo.density.density

    private fun sidePadding(tag: String): Float {
        val button = rule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        val text: Rect =
            rule
                .onNode(textMatcher(LABEL) and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot
        return (text.left - button.left) / density()
    }

    private companion object {
        const val LABEL = "退出登录并返回首页"
        const val TOLERANCE = 1f
    }
}
