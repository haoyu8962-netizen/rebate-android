package com.couli.feature.product

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * APP-13s 设备验收第 1 轮：A1 点格子（含正中）打开大图、不碰选择；只有右上角选择圈本体与它外扩到格子间隙的命中区才勾选；A2 选择圈读屏名带勾选状态与分享序号；
 * A3 大图【关闭】的命中区与读屏框都不小于 48dp。网格按最窄的手机（4 列、每格约 62dp）摆，最容易压到格子中心。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-xxhdpi")
class ShareComponentsTest {
    @get:Rule
    val rule = createComposeRule()

    private val toggled = mutableListOf<Int>()
    private val opened = mutableListOf<Int>()
    private val closed = mutableListOf<Unit>()
    private val tiles = listOf(ShareTile("商品图 1", ShareTileState.FAILED), ShareTile("商品图 2", ShareTileState.FAILED))
    private val tileTexts =
        ShareTileTexts(
            checkLabel = { tile, n -> if (n != null) "${tile.label}，已选，第 $n 张分享" else "${tile.label}，未选" },
            openLabel = "查看大图",
        )

    private fun grid(order: List<Int>) {
        rule.setContent {
            CouliTheme {
                Box(Modifier.width(GRID_WIDTH.dp)) {
                    ShareImageGrid(tiles = tiles, order = order, onToggle = { toggled += it }, onOpen = { opened += it }, texts = tileTexts)
                }
            }
        }
        rule.waitForIdle()
    }

    private fun bounds(tag: String): Rect = rule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    @Test
    fun tapAtTheTileCenterOpensThePreviewAndDoesNotToggle() {
        grid(order = listOf(0, 1))
        val tile = bounds(ShareComponentTags.tile(1))
        rule.onNodeWithTag(ShareComponentTags.GRID).performTouchInput { click(tile.center - bounds(ShareComponentTags.GRID).topLeft) }
        assertEquals(listOf(1), opened)
        assertTrue("格子正中不改选择", toggled.isEmpty())
    }

    @Test
    fun everyPointOfTheTileOutsideTheTopRightCornerOpensThePreview() {
        grid(order = emptyList())
        val grid = bounds(ShareComponentTags.GRID).topLeft
        val tile = bounds(ShareComponentTags.tile(0))
        val inset = with(rule.density) { 6.dp.toPx() }
        val points =
            listOf(
                tile.center,
                Offset(tile.left + inset, tile.top + inset),
                Offset(tile.left + inset, tile.bottom - inset),
                Offset(tile.right - inset, tile.bottom - inset),
                Offset(tile.center.x, tile.top + inset),
                Offset(tile.right - inset, tile.center.y),
            )
        points.forEach { p -> rule.onNodeWithTag(ShareComponentTags.GRID).performTouchInput { click(p - grid) } }
        assertEquals(List(points.size) { 0 }, opened)
        assertTrue(toggled.isEmpty())
    }

    @Test
    fun theCornerCircleAndTheGapBesideItToggleWithoutOpening() {
        grid(order = emptyList())
        val grid = bounds(ShareComponentTags.GRID).topLeft
        val check = bounds(ShareComponentTags.check(0))
        val tile = bounds(ShareComponentTags.tile(0))
        // 选择圈本体贴在右上角，且远离格子中心
        assertEquals(tile.right, check.right, 1f)
        assertEquals(tile.top, check.top, 1f)
        assertTrue("圈不盖住格子中心", !check.contains(tile.center))
        rule.onNodeWithTag(ShareComponentTags.GRID).performTouchInput { click(check.center - grid) }
        // 格子右边、两格之间的间隙里（圈的 48 命中区向外扩出的部分）
        val gap = Offset(tile.right + with(rule.density) { 3.dp.toPx() }, check.center.y)
        rule.onNodeWithTag(ShareComponentTags.GRID).performTouchInput { click(gap - grid) }
        assertEquals(listOf(0, 0), toggled)
        assertTrue(opened.isEmpty())
    }

    @Test
    fun checkSpokenNameCarriesTheStateAndTheShareOrdinal() {
        grid(order = listOf(1))
        val selected = rule.onNodeWithTag(ShareComponentTags.check(1)).fetchSemanticsNode().config
        assertEquals(listOf("商品图 2，已选，第 1 张分享"), selected.getOrNull(SemanticsProperties.ContentDescription))
        assertEquals(Role.Checkbox, selected.getOrNull(SemanticsProperties.Role))
        assertEquals(ToggleableState.On, selected.getOrNull(SemanticsProperties.ToggleableState))
        val unselected = rule.onNodeWithTag(ShareComponentTags.check(0)).fetchSemanticsNode().config
        assertEquals(listOf("商品图 1，未选"), unselected.getOrNull(SemanticsProperties.ContentDescription))
        assertEquals(ToggleableState.Off, unselected.getOrNull(SemanticsProperties.ToggleableState))
    }

    @Test
    fun viewerCloseIsAFullTouchTargetAndTheCheckReadsItsOrdinal() {
        rule.setContent {
            CouliTheme {
                ShareImageViewer(
                    tiles = tiles,
                    initialIndex = 1,
                    order = listOf(1),
                    onToggle = { toggled += it },
                    onRetry = {},
                    onClose = { closed += Unit },
                    texts =
                        ShareViewerTexts(
                            close = "关闭",
                            position = { k, n -> "$k / $n" },
                            failed = "图片没有加载出来",
                            retry = "重试",
                            loading = "加载中",
                            tiles = tileTexts,
                        ),
                )
            }
        }
        rule.waitForIdle()
        val min = with(rule.density) { 48.dp.toPx() } - 1f
        val close = rule.onNodeWithContentDescription("关闭").assertHasClickAction().fetchSemanticsNode()
        assertTrue("关闭的读屏框宽 ≥ 48dp：${close.size}", close.size.width >= min)
        assertTrue("关闭的读屏框高 ≥ 48dp：${close.size}", close.size.height >= min)
        val check = rule.onNodeWithTag(ShareComponentTags.VIEWER_CHECK).fetchSemanticsNode()
        assertEquals(listOf("商品图 2，已选，第 1 张分享"), check.config.getOrNull(SemanticsProperties.ContentDescription))
        assertTrue(check.size.width >= min && check.size.height >= min)
        rule.onNodeWithContentDescription("关闭").performClick()
        assertEquals(1, closed.size)
    }

    private companion object {
        /** 360dp 手机：页面左右 16、卡片内边距 16 之后的网格宽。 */
        const val GRID_WIDTH = 264
    }
}
