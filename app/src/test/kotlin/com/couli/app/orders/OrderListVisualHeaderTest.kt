package com.couli.app.orders

import android.app.Application
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.product.assertNoTextOverflow
import com.couli.app.product.outerBounds
import com.couli.app.product.readableText
import com.couli.app.product.textLayout
import com.couli.feature.orders.OrderTags
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** O1/O4–O8：视觉高度、命中扩展、相邻区域和真实查询分别检查。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OrderListVisualHeaderTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { OrderListVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun titleIs22SemiboldAndTopRightFindEntryUsesDictionary() {
        host.launch(OrderListVisualFixtures.one())
        val title = rule.onNodeWithText("我的订单", useUnmergedTree = true)
        val style = title.textLayout().layoutInput.style
        assertEquals(22f, style.fontSize.value, .01f)
        assertEquals(600, style.fontWeight?.weight)
        assertTrue(title.fetchSemanticsNode().config.contains(SemanticsProperties.Heading))
        val entry = rule.onNodeWithTag(OrderTags.FIND_ENTRY).fetchSemanticsNode()
        assertTrue(entry.boundsInRoot.left >= title.fetchSemanticsNode().boundsInRoot.right)
        entry.assertTouch48()
    }

    @Test fun titleRowIs48AndEyeSitsBesideTheHelpEntryOutsideTheFilters() {
        host.launch(OrderListVisualFixtures.one())
        val page = rule.onNodeWithTag(OrderTags.LIST_PAGE).fetchSemanticsNode()
        val tabs = rule.onNodeWithTag(OrderTags.TABS).fetchSemanticsNode()
        val eye = rule.onNodeWithTag(OrderTags.MASK).fetchSemanticsNode()
        val entry = rule.onNodeWithTag(OrderTags.FIND_ENTRY).fetchSemanticsNode()
        val d = page.layoutInfo.density.density
        assertEquals("标题行 48dp，不被图标按钮撑高", 48f, (tabs.boundsInRoot.top - page.boundsInRoot.top) / d, 1f)
        eye.assertTouch48()
        entry.assertTouch48()
        assertTrue("眼睛在标题行里", eye.boundsInRoot.bottom <= tabs.boundsInRoot.top + 1)
        assertTrue("眼睛在帮助入口左边", eye.boundsInRoot.right <= entry.boundsInRoot.left + 1)
    }

    /** 分享子 Tab 右上是「分享订单说明」，自购是「订单帮助」，互不同时出现；眼睛两边都有。 */
    @Test fun shareTabShowsTheShareHelpIconInsteadOfOrderHelp() {
        host.launch(OrderListVisualFixtures.one("E"), scope = "share")
        rule.onNodeWithTag(OrderTags.FIND_ENTRY).assertDoesNotExist()
        rule.onNodeWithTag(OrderTags.MASK).assertExists()
        val info = rule.onNodeWithTag(OrderTags.SHARE_HELP).fetchSemanticsNode()
        info.assertTouch48()
        assertEquals("分享订单说明", info.readableText().trim())
        rule.scopeTab("自购订单").performClick()
        rule.onNodeWithTag(OrderTags.SHARE_HELP).assertDoesNotExist()
        rule.onNodeWithTag(OrderTags.FIND_ENTRY).assertExists()
    }

    @Test
    @Config(qualifiers = "w320dp-h1000dp-xhdpi")
    fun movingHelpOutOfTitleAtDoubleFontDoesNotShiftHeading() {
        host.launch(OrderListVisualFixtures.one(), fontScale = 2f)
        val heading = rule.onNodeWithText("我的订单", useUnmergedTree = true)
        val before = heading.fetchSemanticsNode().boundsInRoot
        // 标题、眼睛、四个字一行放不下：只留图标，读屏名称不变
        val entry = rule.onNodeWithTag(OrderTags.FIND_ENTRY).fetchSemanticsNode()
        entry.assertTouch48()
        assertEquals("订单帮助", entry.readableText().trim())
        host.refresh(OrderListVisualFixtures.pinned(OrderListVisualFixtures.one(), true))
        rule.onNodeWithTag(OrderTags.FIND_ENTRY).assertDoesNotExist()
        rule.onNodeWithText("订单帮助", useUnmergedTree = true).assertNoTextOverflow()
        val after = heading.fetchSemanticsNode().boundsInRoot
        assertEquals(before.top, after.top, 1f)
        assertEquals(before.bottom, after.bottom, 1f)
    }

    @Test fun findTargetHas48HitWithoutOverlapAndBothVerticalEdgesNavigate() {
        // 留出真实顶部外壳空隙，不能让根节点裁掉向上扩展的命中区。
        host.launch(OrderListVisualFixtures.one(), shell = true)
        val entry = rule.onNodeWithTag(OrderTags.FIND_ENTRY).fetchSemanticsNode()
        entry.assertTouch48()
        val touch = entry.touchBoundsInRoot
        rule.onAllNodes(hasClickAction()).fetchSemanticsNodes().filter { it.id != entry.id }.forEach {
            assertFalse("标题入口扩展区不能覆盖其他控件", touch.overlaps(it.touchBoundsInRoot))
        }
        val d = entry.layoutInfo.density.density
        val origin =
            rule
                .onRoot()
                .fetchSemanticsNode()
                .boundsInRoot.topLeft
        listOf(touch.top + d, touch.bottom - d).forEach { y ->
            rule.onRoot().performTouchInput { click(Offset(touch.center.x, y) - origin) }
        }
        rule.waitForIdle()
        assertEquals(List(2) { "Help" to JsonObject(emptyMap()) }, host.opened)
        assertEquals("标题入口不能新增请求", 1, host.api.calls.size)
    }

    @Test fun scopeTabHas48HitAndSelectedRoleWithoutExtraFetch() {
        host.launch(OrderListVisualFixtures.one())
        val tab = rule.scopeTab("自购订单").assertIsSelected().fetchSemanticsNode()
        assertEquals(Role.Tab, tab.config[SemanticsProperties.Role])
        tab.assertTouch48()
        rule.scopeTab("自购订单").performClick()
        assertEquals(1, host.api.calls.size)
        rule.scopeTab("分享订单").performClick()
        rule.scopeTab("分享订单").assertIsSelected()
        assertEquals("share", host.model.controller.state.value.scope)
        assertEquals(2, host.api.calls.size)
    }

    @Test fun searchVisual52And17SpPlaceholderDoesNotSearchEachKeystroke() {
        host.launch(OrderListVisualFixtures.one())
        val placeholder = rule.onNodeWithText("搜订单号或商品名", useUnmergedTree = true)
        assertEquals(
            17f,
            placeholder
                .textLayout()
                .layoutInput.style.fontSize.value,
            .01f,
        )
        val node = placeholder.fetchSemanticsNode()
        val d = node.layoutInfo.density.density
        val box = generateSequence(node.layoutInfo) { it.parentInfo }.map(::outerBounds).first { it.width >= 358 * d - 1 }
        assertEquals("共用输入框视觉高", 52f, box.height / d, 2f)
        rule.searchInput().performTextInput("纯牛奶")
        assertEquals(1, host.api.calls.size)
        rule.searchInput().performImeAction()
        assertEquals(2, host.api.calls.size)
        assertEquals("纯牛奶", host.model.controller.state.value.conditions.q)
    }

    @Test fun statusChipIsNeutralUntilAGroupIsChosenThenShowsItsNameHighlighted() {
        host.launch(OrderListVisualFixtures.one())
        val idle = rule.onNodeWithTag(OrderTags.FILTER_STATUS).fetchSemanticsNode()
        assertTrue(idle.readableText().contains("全部状态"))
        assertFalse(idle.config[SemanticsProperties.Selected])
        rule.chooseStatus("estimating")
        assertEquals("estimating", host.model.controller.state.value.conditions.group)
        assertEquals("选一次只查一次", 2, host.api.calls.size)
        val chosen = rule.onNodeWithTag(OrderTags.FILTER_STATUS).fetchSemanticsNode()
        assertTrue(chosen.readableText().contains("预估中"))
        assertTrue(chosen.config[SemanticsProperties.Selected])
        val d = chosen.layoutInfo.density.density
        rule.withOrderPixels(chosen) { bitmap ->
            assertTrue("选中的筛选有浅强调底", bitmap.colorCount(chosen.boundsInRoot, host.subtle.toArgb()) > 200 * d)
        }
    }

    @Test fun threeFiltersShareOneRowWithBorderAnd48Hit() {
        host.launch(OrderListVisualFixtures.one())
        val chips = FILTERS.map { rule.onNodeWithTag(it).fetchSemanticsNode() }
        val d =
            chips
                .first()
                .layoutInfo.density.density
        assertEquals("三个筛选同一行", 1, chips.map { it.boundsInRoot.center.y }.distinct().size)
        chips.forEach { chip ->
            chip.assertTouch48()
            assertEquals(Role.DropdownList, chip.config[SemanticsProperties.Role])
            rule.withOrderPixels(chip) { bitmap ->
                assertTrue("未选的筛选是描边胶囊", bitmap.colorCount(chip.boundsInRoot, host.border.toArgb()) > 30 * d)
            }
        }
    }

    @Test fun headerTargetsNeverOverlapAndBothVerticalEdgesOpenTheSameFilter() {
        host.launch(OrderListVisualFixtures.one())
        val tags = FILTERS + listOf(OrderTags.MASK, OrderTags.FIND_ENTRY)
        val nodes = tags.map { rule.onNodeWithTag(it).fetchSemanticsNode() } + rule.searchInput().fetchSemanticsNode()
        nodes.forEachIndexed { i, first ->
            nodes.drop(i + 1).forEach { second ->
                assertFalse("第 $i 个控件的命中区与其他控件重叠", first.touchBoundsInRoot.overlaps(second.touchBoundsInRoot))
            }
        }
        val status = rule.onNodeWithTag(OrderTags.FILTER_STATUS).fetchSemanticsNode()
        val bounds = status.touchBoundsInRoot
        val d = status.layoutInfo.density.density
        listOf(bounds.top + d to "estimating", bounds.bottom - d to "credited").forEach { (y, group) ->
            rule.touch(Offset(bounds.center.x, y))
            rule.onNodeWithTag(OrderTags.GROUP_PREFIX + group).performScrollTo().performClick()
            rule.waitForIdle()
            assertEquals(group, host.model.controller.state.value.conditions.group)
        }
        assertEquals(3, host.api.calls.size)
    }

    private companion object {
        val FILTERS = listOf(OrderTags.FILTER_STATUS, OrderTags.FILTER_PLATFORM, OrderTags.FILTER_MONTH)
    }
}
