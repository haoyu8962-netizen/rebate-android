package com.couli.feature.product

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.ImageZoomTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * APP-13s 设备验收第 1 轮：A1 点格子（含正中）打开大图、不碰选择；只有右上角选择圈本体与它外扩到格子间隙的命中区才勾选；A2 选择圈读屏名带勾选状态与分享序号；
 * A3 大图【关闭】的命中区与读屏框都不小于 48dp。网格按 360dp 手机的卡片内宽摆（一行 3 张）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-xxhdpi")
class ShareComponentsTest {
    @get:Rule
    val rule = createComposeRule()

    private val toggled = mutableListOf<Int>()
    private val opened = mutableListOf<Int>()
    private val closed = mutableListOf<Unit>()
    private val tiles = listOf(ShareTile("商品图 1", ShareTileState.READY), ShareTile("商品图 2", ShareTileState.READY))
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

    /** 没加载好、没加载出来的不能勾，读屏读得到原因；没加载出来的点一下只重取那一张，不开大图。 */
    @Test
    fun tilesThatAreNotLoadedCannotBeTickedAndAFailedOneRetries() {
        val retried = mutableListOf<Int>()
        val states = listOf(ShareTileState.LOADING, ShareTileState.FAILED, ShareTileState.FAILED)
        rule.setContent {
            CouliTheme {
                Box(Modifier.width(GRID_WIDTH.dp)) {
                    ShareImageGrid(
                        tiles = states.mapIndexed { i, state -> ShareTile("商品图 ${i + 1}", state) },
                        order = listOf(2),
                        onToggle = { toggled += it },
                        onOpen = { opened += it },
                        texts = tileTexts.copy(checkLabel = { tile, _ -> "${tile.label}，${tile.state}" }, failed = "加载失败", retry = "点一下重试"),
                        onRetry = { retried += it },
                    )
                }
            }
        }
        rule.waitForIdle()
        listOf(0, 1).forEach { rule.onNodeWithTag(ShareComponentTags.check(it)).assertIsNotEnabled().performClick() }
        assertTrue(toggled.isEmpty())
        // 已经勾上的可以取消
        rule.onNodeWithTag(ShareComponentTags.check(2)).assertIsEnabled().performClick()
        assertEquals(listOf(2), toggled)
        rule.onNodeWithTag(ShareComponentTags.tile(1)).assertTextContains("点一下重试").performClick()
        assertEquals(listOf(1), retried)
        assertTrue(opened.isEmpty())
        rule.onNodeWithTag(ShareComponentTags.tile(0)).performClick()
        assertEquals("还在加载的可以先看大图", listOf(0), opened)
    }

    /** 一行三张；第四张换行，从左边开始。 */
    @Test
    fun threeTilesPerRowWithTheirNamesBelow() {
        rule.setContent {
            CouliTheme {
                Box(Modifier.width(GRID_WIDTH.dp)) {
                    ShareImageGrid(
                        tiles = List(4) { ShareTile("商品图 ${it + 1}", ShareTileState.READY, name = "图名$it") },
                        order = emptyList(),
                        onToggle = {},
                        onOpen = {},
                        texts = tileTexts,
                    )
                }
            }
        }
        rule.waitForIdle()
        val boxes = (0..3).map { bounds(ShareComponentTags.tile(it)) }
        assertEquals(boxes[0].top, boxes[2].top, 1f)
        assertTrue(boxes[3].top >= boxes[0].bottom)
        assertEquals(boxes[0].left, boxes[3].left, 1f)
        rule.onNodeWithText("图名3").assertExists()
    }

    /** 大图：没加载出来的不能勾也不能存；【保存这张】存的是眼前这张，保存中不能再点；【完成】关掉。 */
    @Test
    fun theViewerSavesTheShownImageAndFinishes() {
        val saved = mutableListOf<Int>()
        var saving by mutableStateOf(false)
        val bitmap = bitmap(20)
        val shown = listOf(ShareTile("商品图 1", ShareTileState.READY, bitmap), ShareTile("商品图 2", ShareTileState.FAILED))
        var first by mutableStateOf(0)
        rule.setContent {
            CouliTheme {
                key(first) {
                    ShareImageViewer(
                        tiles = shown,
                        initialIndex = first,
                        order = emptyList(),
                        onToggle = { toggled += it },
                        onRetry = {},
                        onClose = { closed += Unit },
                        texts = viewerTexts,
                        save = ShareViewerSave(saving) { saved += it },
                    )
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag(ShareComponentTags.VIEWER_CAPTION).assertTextEquals("图 1 · 商品图 1")
        rule.onNodeWithTag(ShareComponentTags.VIEWER_SAVE).performClick()
        assertEquals(listOf(0), saved)
        saving = true
        rule.onNodeWithTag(ShareComponentTags.VIEWER_SAVE).assertIsNotEnabled().assertTextEquals("保存中")
        saving = false
        first = 1
        rule.onNodeWithTag(ShareComponentTags.VIEWER_SAVE).assertIsNotEnabled()
        rule.onNodeWithTag(ShareComponentTags.VIEWER_CHECK).assertIsNotEnabled().performClick()
        assertTrue(toggled.isEmpty())
        rule.onNodeWithTag(ShareComponentTags.VIEWER_DONE).performClick()
        assertEquals(1, closed.size)
    }

    /** 双击放大、再双击还原；放大时左右滑不翻页，还原后照常翻。 */
    @Test
    fun aDoubleTapZoomsAndSwipingWaitsUntilItIsReset() {
        val bitmap = bitmap(200)
        rule.setContent {
            CouliTheme {
                ShareImageViewer(
                    tiles = List(2) { ShareTile("商品图 ${it + 1}", ShareTileState.READY, bitmap) },
                    initialIndex = 0,
                    order = emptyList(),
                    onToggle = {},
                    onRetry = {},
                    onClose = {},
                    texts = viewerTexts,
                )
            }
        }
        rule.waitForIdle()

        fun position(expected: String) = rule.onNodeWithTag(ShareComponentTags.VIEWER_POSITION).assertTextEquals(expected)
        rule.onNodeWithContentDescription("商品图 1").performTouchInput { doubleClick() }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("商品图 1").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        position("1 / 2")
        rule.onNodeWithContentDescription("商品图 1").performTouchInput { doubleClick() }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("商品图 1").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        position("2 / 2")
    }

    /** 又高又白的图也只在顶栏和底栏之间，放大了也不垫到它们下面。 */
    @Test
    fun aTallPictureStaysBetweenTheBars() {
        val tall = Bitmap.createBitmap(100, 900, Bitmap.Config.ARGB_8888).asImageBitmap()
        rule.setContent {
            CouliTheme {
                ShareImageViewer(
                    tiles = listOf(ShareTile("商品图 1", ShareTileState.READY, tall)),
                    initialIndex = 0,
                    order = emptyList(),
                    onToggle = {},
                    onRetry = {},
                    onClose = {},
                    texts = viewerTexts,
                )
            }
        }
        rule.waitForIdle()
        repeat(2) {
            val picture = rule.onNodeWithContentDescription("商品图 1").fetchSemanticsNode().boundsInRoot
            listOf(ShareComponentTags.VIEWER_CLOSE, ShareComponentTags.VIEWER_POSITION, ShareComponentTags.VIEWER_CHECK).forEach {
                assertTrue("$it 在图上面", bounds(it).bottom <= picture.top + 1f)
            }
            assertTrue("图名在图下面", bounds(ShareComponentTags.VIEWER_CAPTION).top >= picture.bottom - 1f)
            rule.onNodeWithContentDescription("商品图 1").performTouchInput { doubleClick() }
            rule.waitForIdle()
        }
    }

    /** 大字号下「保存这张」放不下并排、「保存中」放得下：存的时候两个按钮也不换位置。 */
    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi", fontScale = 1.7f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theViewerButtonsStayPutWhileSaving() {
        var saving by mutableStateOf(false)
        rule.setContent {
            CouliTheme {
                ShareImageViewer(
                    tiles = tiles,
                    initialIndex = 0,
                    order = emptyList(),
                    onToggle = {},
                    onRetry = {},
                    onClose = {},
                    texts = viewerTexts,
                    save = ShareViewerSave(saving) {},
                )
            }
        }
        rule.waitForIdle()
        val before = listOf(ShareComponentTags.VIEWER_DONE, ShareComponentTags.VIEWER_SAVE).map(::bounds)
        assertTrue("前提：上下排", before[0].bottom <= before[1].top)
        saving = true
        rule.waitForIdle()
        assertEquals(before, listOf(ShareComponentTags.VIEWER_DONE, ShareComponentTags.VIEWER_SAVE).map(::bounds))
    }

    private fun bitmap(size: Int) = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).asImageBitmap()

    private val viewerTexts =
        ShareViewerTexts(
            close = "关闭",
            position = { k, n -> "$k / $n" },
            failed = "图片加载失败",
            retry = "重试",
            loading = "加载中",
            tiles = tileTexts,
            caption = { index, tile, _ -> "图 ${index + 1} · ${tile.name}" },
            save = "保存这张",
            saving = "保存中",
            done = "完成",
            zoom = ImageZoomTexts("放大", "还原"),
        )

    private companion object {
        /** 360dp 手机：页面左右 16、卡片内边距 16 之后的网格宽。 */
        const val GRID_WIDTH = 264
    }
}
