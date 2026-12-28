package com.couli.app.discovery

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.share.PromotionFixture.Companion.card
import com.couli.app.share.PromotionFixture.Companion.json
import com.couli.core.designsystem.CouliTheme
import com.couli.generated.DefaultTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 同一榜单从占位或错误变成真列表，先看榜单说明和第一名。只有用户滚动到底才读下一页。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h780dp-xhdpi")
class RankInitialPositionTest {
    @get:Rule val rule = createComposeRule()
    private val loading = DiscoveryState(DiscoverySource.Hot("jd"))
    private val state = mutableStateOf(loading)
    private val loads = mutableListOf<DiscoveryState>()
    private val first =
        loading.copy(
            phase = DiscoveryPhase.READY,
            channel = "sales",
            categories = listOf(RankCategory("books", "图书")),
            items = products(1..12),
            nextCursor = "second",
        )

    private fun products(ranks: IntRange) =
        ranks.map { rank ->
            DiscoveryItem.Product(json(card("jd:$rank", "第 $rank 件商品")), rank = rank, sales = "$rank 万+")
        }

    private fun show(initial: DiscoveryState = loading) {
        state.value = initial
        val actions = DiscoveryActions({}, { loads += it }, {}, { "on" }, false)
        rule.setContent { CouliTheme { HotRankPage(state.value, listOf("jd", "taobao"), actions) } }
        rule.waitForIdle()
    }

    private fun publish(page: DiscoveryState) {
        rule.runOnIdle { state.value = page }
        rule.waitForIdle()
    }

    private fun assertFullyVisible(text: String) {
        val node = rule.onNodeWithText(text).assertIsDisplayed().fetchSemanticsNode()
        assertEquals("首屏裁掉了 $text", node.size.height.toFloat(), node.boundsInRoot.height, 1f)
    }

    private fun assertAtTop(expectedLoads: Int) {
        assertEquals("榜单还没滚动就请求了下一页", expectedLoads, loads.size)
        assertFullyVisible(checkNotNull(DefaultTexts.text("rank.notice")))
        assertFullyVisible("1")
        rule.onNodeWithText("第 1 件商品", substring = true).assertIsDisplayed()
    }

    @Test fun aRankIsSpokenAsAPositionAndItsSalesLineFollowsTheTitle() {
        show(first)
        rule.onNodeWithContentDescription("第 1 名", useUnmergedTree = true).assertIsDisplayed()
        val title = rule.onNodeWithText("第 1 件商品", substring = true, useUnmergedTree = true).fetchSemanticsNode()
        val sales = rule.onNodeWithText("1 万+", substring = true, useUnmergedTree = true).fetchSemanticsNode()
        assertTrue("销量须在标题下方", sales.boundsInRoot.top >= title.boundsInRoot.bottom)
    }

    @Test fun firstResultStartsAtTheNoticeWithoutRequestingPageTwo() {
        show()
        publish(first)
        assertAtTop(expectedLoads = 0)
    }

    @Test fun retryAlsoStartsAtTheNoticeAndDoesNotContinuePastTheFirstPage() {
        show()
        publish(DiscoveryMapper.failure(loading, 50304, json("""{"platform":"jd"}""")))
        rule.onNodeWithText("重试").performClick()
        assertNull(loads.single().nextCursor)
        publish(loading)
        publish(first)
        assertAtTop(expectedLoads = 1)
    }

    @Test fun appendingAfterScrollingToTheBottomKeepsTheVisibleRankAndWaitsForAnotherScroll() {
        show(first)
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(first.items.size)
        rule.waitForIdle()
        assertEquals("second", loads.single().nextCursor)
        val anchor = rule.onNodeWithText("第 12 件商品", substring = true)
        val before =
            anchor
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot.top
        publish(first.copy(phase = DiscoveryPhase.LOADING))
        publish(first.copy(items = first.items + products(13..24), nextCursor = "third"))
        assertEquals(
            before,
            anchor
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot.top,
            1f,
        )
        assertEquals("追加后未滚动，不应立刻请求第三页", 1, loads.size)
    }
}
