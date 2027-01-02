package com.couli.app.search.visual

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText as textMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.product.textLayout
import com.couli.core.network.percentEncode
import com.couli.feature.search.SearchTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w320dp-h956dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SearchVisualR1ScrollTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { SearchVisualR1Host(rule) }

    @After fun close() = host.close()

    /** 放不下时整项换到下一行：不横滑、不截断，取值完整。 */
    @Test fun longPriceFiltersWrapWholeAt320And200Percent() {
        launchLongPrice()
        val nodes = listOf(SearchTags.SORT, SearchTags.COUPON, SearchTags.PRICE).map { rule.onNodeWithTag(it).fetchSemanticsNode() }
        val page =
            rule
                .onNodeWithTag(SearchTags.PAGE)
                .fetchSemanticsNode()
                .layoutInfo.coordinates
                .searchR1Rect()
        val rects = nodes.map { it.layoutInfo.coordinates.searchR1Rect() }
        rects.forEach { assertTrue("整项都在页面里：$it", it.left >= page.left && it.right <= page.right) }
        rects.forEachIndexed { i, a -> rects.drop(i + 1).forEach { b -> assertFalse("互不重叠", a.overlaps(b)) } }
        assertTrue("价格换到后面一行", rects[2].top >= rects[1].bottom - 1f)
        listOf("综合排序" to SearchTags.SORT, "只看有券" to SearchTags.COUPON, "¥12345.67–¥99999.99" to SearchTags.PRICE).forEach { (label, tag) ->
            val text = rule.onNode(textMatcher(label), useUnmergedTree = true)
            val layout = text.textLayout()
            val chip = rects[listOf(SearchTags.SORT, SearchTags.COUPON, SearchTags.PRICE).indexOf(tag)]
            val drawn =
                text
                    .fetchSemanticsNode()
                    .layoutInfo.coordinates
                    .searchR1Rect()
            // 两边各八位的价格在 320 宽、200% 字号下整行也放不下一行，在按钮里折成两行，仍要完整
            assertTrue("行数：$label", layout.lineCount <= if (tag == SearchTags.PRICE) 2 else 1)
            assertFalse(
                "没有截断：$label",
                (0 until layout.lineCount).any {
                    layout.isLineEllipsized(it) ||
                        layout.getLineRight(it) > layout.size.width + 1f
                },
            )
            assertTrue("整句画在按钮里：$label", drawn.top >= chip.top && drawn.bottom <= chip.bottom && drawn.right <= chip.right)
        }
        assertEquals(1, host.api.calls.size)
    }

    @Test fun longPriceKeeps48TargetsAndOriginalCallbacks() {
        launchLongPrice()
        rule.onNodeWithTag(SearchTags.COUPON).fetchSemanticsNode().assertSearchR1Touch48()
        rule.onNodeWithTag(SearchTags.COUPON).performClick()
        rule.onNodeWithTag(SearchTags.PRICE).fetchSemanticsNode().assertSearchR1Touch48()
        rule.onNodeWithTag(SearchTags.PRICE).performClick()
        rule.onNodeWithTag(SearchTags.PRICE_MIN).performTextReplacement("23456.78")
        rule.onNodeWithTag(SearchTags.PRICE_MAX).performTextReplacement("88888.88")
        assertEquals("打开面板和改草稿不请求", 2, host.api.calls.size)
        rule.onNodeWithTag(SearchTags.PRICE_CONFIRM).performClick()
        rule.waitForIdle()
        val base = "q=${percentEncode(SearchVisualFixtures.query("normal"))}&platform=taobao&sort=relevance"
        assertEquals(
            listOf(
                "$base&price_min_fen=1234567&price_max_fen=9999999",
                "$base&has_coupon=true&price_min_fen=1234567&price_max_fen=9999999",
                "$base&has_coupon=true&price_min_fen=2345678&price_max_fen=8888888",
            ),
            host.api.calls.map { it.query },
        )
        assertEquals(List(3) { "searchProducts" }, host.api.calls.map { it.operationId })
    }

    @Test fun initialPddIsFullyVisibleWithoutAnExtraRequest() {
        host.launch(platform = "pdd")
        assertEquals("pdd", host.model.state.value.platform)
        assertSelectedVisibleWithoutRequest(SearchTags.TAB_PREFIX + "pdd")
        assertTrue(
            host.api.calls
                .single()
                .query
                .orEmpty()
                .contains("platform=pdd"),
        )
    }

    @Test fun restoredLastSortIsFullyVisibleWithoutAnExtraRequest() {
        host.restore("rebate_desc")
        host.launch()
        assertTrue("走真实 SavedStateHandle 恢复分支", host.model.restored)
        assertEquals("rebate_desc", host.model.state.value.sort)
        assertSortVisibleWithoutRequest("返利从高到低")
        assertTrue(
            host.api.calls
                .single()
                .query
                .orEmpty()
                .contains("sort=rebate_desc"),
        )
    }

    @Test fun fontGrowthKeepsSelectedPlatformVisibleWithoutRequest() {
        host.launch(platform = "pdd", scale = 1f)
        assertSelectedVisibleWithoutRequest(SearchTags.TAB_PREFIX + "pdd")
        val model = host.model
        rule.runOnIdle { host.fontScale.floatValue = 2f }
        assertSelectedVisibleWithoutRequest(SearchTags.TAB_PREFIX + "pdd")
        assertTrue("字号变化保留原页面实例", model === host.model)
    }

    @Test fun fontGrowthKeepsRestoredLastSortVisibleWithoutRequest() {
        host.restore("rebate_desc")
        host.launch(scale = 1f)
        assertSortVisibleWithoutRequest("返利从高到低")
        rule.runOnIdle { host.fontScale.floatValue = 2f }
        assertSortVisibleWithoutRequest("返利从高到低")
        assertEquals("rebate_desc", host.model.state.value.sort)
    }

    private fun launchLongPrice() {
        host.restore()
        host.saved["search.price_min_fen"] = 1234567L
        host.saved["search.price_max_fen"] = 9999999L
        host.launch()
        assertEquals(1234567L, host.model.state.value.priceMinFen)
        assertEquals(9999999L, host.model.state.value.priceMaxFen)
        assertEquals(1, host.api.calls.size)
    }

    /** 排序是按钮，上面就是当前排序名：完整、在页面里。 */
    private fun assertSortVisibleWithoutRequest(name: String) {
        rule.waitForIdle()
        assertEquals("不能追加请求", listOf("searchProducts"), host.api.calls.map { it.operationId })
        val button = rule.onNodeWithTag(SearchTags.SORT).assertTextEquals(name).assertIsDisplayed()
        val item =
            button
                .fetchSemanticsNode()
                .layoutInfo.coordinates
                .searchR1Rect()
        val page =
            rule
                .onNodeWithTag(SearchTags.PAGE)
                .fetchSemanticsNode()
                .layoutInfo.coordinates
                .searchR1Rect()
        assertTrue("排序名完整落在页面里：item=$item page=$page", item.left >= page.left && item.right <= page.right)
    }

    private fun assertSelectedVisibleWithoutRequest(tag: String) {
        // 允许视图定位动画完成，但不对被测项调用 performScrollTo，防止测试替产品补滚动。
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        assertEquals("定位 / 重排不能追加请求", listOf("searchProducts"), host.api.calls.map { it.operationId })
        val node =
            rule
                .onNodeWithTag(tag)
                .assertIsSelected()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val item = node.layoutInfo.coordinates.searchR1Rect()
        val row =
            node
                .searchR1ScrollParent()
                .layoutInfo.coordinates
                .searchR1Rect()
        val page =
            rule
                .onNodeWithTag(SearchTags.PAGE)
                .fetchSemanticsNode()
                .layoutInfo.coordinates
                .searchR1Rect()
        val viewport = row.intersect(page)
        assertEquals("实际布局已采用目标字号", host.fontScale.floatValue, node.layoutInfo.density.fontScale, .01f)
        assertEquals("实际页面为320dp", 320f, page.width / node.layoutInfo.density.density, 1f)
        assertTrue("选中项完整落在横滑视口内：item=$item viewport=$viewport", item.left >= viewport.left - 1f && item.right <= viewport.right + 1f)
        assertTrue("选中项宽度未被压裁", item.width <= viewport.width + 1f)
        assertTrue("选中项纵向可见", item.top >= viewport.top - 1f && item.bottom <= viewport.bottom + 1f)
    }
}
