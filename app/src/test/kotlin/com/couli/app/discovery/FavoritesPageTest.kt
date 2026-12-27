package com.couli.app.discovery

import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.share.PromotionFixture.Companion.card
import com.couli.app.share.PromotionFixture.Companion.json
import com.couli.core.designsystem.CouliTheme
import com.couli.generated.DefaultTexts
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 收藏夹与热销榜（design/specs/app-favorites.md、app-hot-rank-list.md）：浏览时点卡进详情，不在列表里下单。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
class FavoritesPageTest {
    @get:Rule val rule = createComposeRule()
    private val loads = mutableListOf<DiscoveryState>()
    private val details = mutableListOf<JsonObject>()

    private fun actions(
        hidden: Boolean = false,
        status: String = "on",
    ) = DiscoveryActions({}, { loads += it }, { details += it }, { status }, hidden)

    private fun product(
        key: String,
        title: String,
        basis: String = "normal",
    ) = DiscoveryItem.Product(json(card(key, title, basis)))

    private fun favorites(
        vararg items: DiscoveryItem,
        cursor: String? = null,
    ) = DiscoveryState(DiscoverySource.Favorites, DiscoveryPhase.READY, items = items.toList(), nextCursor = cursor)

    private fun show(
        state: DiscoveryState,
        actions: DiscoveryActions = actions(),
    ) = rule.setContent { CouliTheme { FavoritesPage(state, actions) } }

    /** 金额只出现一次，读作返利而不是「购买」；整张卡和金额都打开详情。 */
    @Test fun theCardOpensDetailsAndShowsTheAmountOnce() {
        val item = product("jd:7", "复古蓝牙音箱")
        show(favorites(item))
        rule.onAllNodesWithText("¥2.34", substring = true).assertCountEquals(1)
        rule.onNodeWithText("购买", substring = true).assertDoesNotExist()
        rule.onNodeWithText("复古蓝牙音箱", substring = true).performClick()
        rule.onNodeWithText("¥2.34", substring = true).performClick()
        assertEquals(listOf(item.card, item.card), details)
    }

    @Test fun aHiddenAmountStaysHidden() {
        show(favorites(product("jd:7", "复古蓝牙音箱")), actions(hidden = true))
        rule.onAllNodesWithText("2.34", substring = true).assertCountEquals(0)
    }

    /** 查不到的商品和无返利的商品合计一次，不出卡片、空态或原因（D-32）。 */
    @Test fun invalidRowsHaveNoPriceAndNoAction() {
        show(favorites(DiscoveryItem.Invalid(FavoriteKey("jd", "jd:1")), product("jd:2", "台灯", "no_rebate")))
        rule.onAllNodesWithText("有 2 件收藏的商品暂时看不到").assertCountEquals(1)
        rule.onNodeWithText(DefaultTexts.text("favorite.invalid_desc").orEmpty()).assertDoesNotExist()
        rule.onNodeWithText("台灯", substring = true).assertDoesNotExist()
        rule.onNodeWithText("管理").assertDoesNotExist()
        rule.onNodeWithText(DefaultTexts.text("favorites.empty").orEmpty()).assertDoesNotExist()
        rule.onAllNodesWithText("¥", substring = true).assertCountEquals(0)
        rule.onNodeWithText(DefaultTexts.text("price_basis.general").orEmpty()).assertDoesNotExist()
    }

    @Test fun aPlatformUnderMaintenanceDoesNotOpen() {
        show(favorites(product("jd:7", "复古蓝牙音箱")), actions(status = "maintenance"))
        rule.onNodeWithText("复古蓝牙音箱", substring = true).performClick()
        assertTrue(details.isEmpty())
    }

    /** 无返利不出卡，汇总成一条；全是无返利时也不说「到底了」。口径句每屏一次（BR-PRICE-03、BR-PRICE-08）。 */
    @Test fun productsWithoutARebateBecomeOneNotice() {
        show(favorites(product("jd:7", "复古蓝牙音箱"), product("jd:8", "没有返利的杯子", "no_rebate")))
        rule.onNodeWithText("没有返利的杯子", substring = true).assertDoesNotExist()
        rule.onNodeWithText("有 1 件收藏的商品暂时看不到").assertExists()
        rule.onAllNodesWithText(DefaultTexts.text("rebate_estimate").orEmpty()).assertCountEquals(1)
        rule.onAllNodesWithText(DefaultTexts.text("price_basis.general").orEmpty()).assertCountEquals(1)
    }

    @Test fun shortPageAutomaticallyContinuesWithTheServerCursor() {
        show(favorites(product("jd:7", "复古蓝牙音箱"), cursor = "next"))
        rule.onNodeWithText("加载更多").assertDoesNotExist()
        rule.onNodeWithText(DefaultTexts.text("rebate_estimate").orEmpty()).assertExists()
        assertEquals("next", loads.single().nextCursor)
    }

    @Test fun paginationWaitsUntilTheFooterIsVisible() {
        val products = Array(20) { product("jd:$it", "音箱 $it") }
        show(favorites(*products, cursor = "next"))
        rule.waitForIdle()
        assertTrue(loads.isEmpty())
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(products.size)
        rule.waitForIdle()
        assertEquals("next", loads.single().nextCursor)
    }

    @Test fun failedNextPageKeepsTheCardsAndWaitsForAnExplicitRetry() {
        val page = favorites(product("jd:7", "书桌"), cursor = "next").failed(DiscoveryProblem.OFFLINE)
        show(page)
        rule.onNodeWithText("书桌", substring = true).assertExists()
        rule.onNodeWithText(DefaultTexts.text("price_basis.general").orEmpty()).assertExists()
        rule.onNodeWithText("网络不可用").assertDoesNotExist()
        assertTrue(loads.isEmpty())
        rule.onNodeWithText("重试").performClick()
        assertEquals(page, loads.single())
    }

    @Test fun offlineFirstPageCanRetryWithoutBeingMistakenForAnEmptyList() {
        val page = favorites().failed(DiscoveryProblem.OFFLINE)
        show(page)
        rule.onNodeWithText("网络不可用").assertExists()
        rule.onNodeWithText("请检查网络后重试").assertExists()
        rule.onNodeWithText(DefaultTexts.text("favorites.empty").orEmpty()).assertDoesNotExist()
        rule.onNodeWithText("重试").performClick()
        assertEquals(page, loads.single())
    }

    @Test fun nothingSavedSaysSo() {
        var openedHome = false
        show(favorites(), actions().copy(onHome = { openedHome = true }))
        rule.onNodeWithText(DefaultTexts.text("favorites.empty").orEmpty()).assertExists()
        rule.onNodeWithText(DiscoveryDraftTexts.text("list.no_more")).assertDoesNotExist()
        rule.onNodeWithText("管理").assertDoesNotExist()
        rule.onNodeWithText("去首页逛逛").performClick()
        assertTrue(openedHome)
    }

    /** 没有榜源就说暂无，不拿搜索或首页商品凑数；换类目从第一页重读。 */
    @Test fun rankingNeverInventsProducts() {
        assertTrue(availableRanks(json("""{"features":{}}""")) { "on" }.isEmpty())
        assertEquals(listOf("jd"), availableRanks(json("""{"features":{"rank_platforms":["jd","vip","jd"]}}""")) { "on" })
        assertTrue(availableRanks(json("""{"features":{"rank_platforms":["jd"]}}""")) { "maintenance" }.isEmpty())
        rule.setContent { CouliTheme { HotRankPage(DiscoveryState(DiscoverySource.Hot("jd")), emptyList(), actions()) } }
        rule.onNodeWithText(DiscoveryDraftTexts.text("discovery.unavailable")).assertExists()
        assertTrue(details.isEmpty() && loads.isEmpty())
    }

    @Test fun aTemporaryRankFailurePreservesCategoryTabsAndCanRetryTheSameSource() {
        val state = DiscoveryState(DiscoverySource.Hot("jd", "books"), categories = listOf(RankCategory("books", "图书")))
        val failed = DiscoveryMapper.failure(state, 50304, json("""{"reason":"rank_unavailable"}"""))
        rule.setContent { CouliTheme { HotRankPage(failed, listOf("jd", "taobao"), actions()) } }
        rule.onNodeWithText("图书").assertExists()
        rule.onNodeWithText("京东热销榜暂不可用").assertExists()
        rule.onNodeWithText("重试").performClick()
        assertEquals(failed, loads.single())
    }

    @Test fun changingTheCategoryStartsFromTheFirstPage() {
        val state =
            DiscoveryState(
                DiscoverySource.Hot("jd"),
                DiscoveryPhase.READY,
                categories = listOf(RankCategory("books", "图书")),
                items = List(20) { product("jd:$it", "榜单商品 $it").copy(rank = it + 1) },
                nextCursor = "cursor",
            )
        rule.setContent { CouliTheme { HotRankPage(state, listOf("jd"), actions()) } }
        rule.runOnIdle { assertTrue("未到列表底部不应提前翻页", loads.isEmpty()) }
        rule.onNodeWithText("图书").performClick()
        assertEquals(DiscoverySource.Hot("jd", "books"), loads.single().source)
        assertEquals(null, loads.single().nextCursor)
    }

    @Test fun anEmptyCategoryCanReturnToAllCategoriesOnTheSamePlatform() {
        val source = DiscoverySource.Hot("jd", "books")
        val filters = listOf(RankCategory("books", "图书"))
        val state = DiscoveryState(source, DiscoveryPhase.READY, categories = filters)
        rule.setContent { CouliTheme { HotRankPage(state, listOf("jd"), actions()) } }
        rule.onNodeWithText("这个类目暂无榜单数据").assertExists()
        rule.onNodeWithText("看全部类目").performClick()
        assertEquals(DiscoveryState(DiscoverySource.Hot("jd"), categories = filters), loads.single())
    }
}
