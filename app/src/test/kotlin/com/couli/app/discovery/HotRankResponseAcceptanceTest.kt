package com.couli.app.discovery

import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.share.PromotionFixture.Companion.card
import com.couli.app.share.PromotionFixture.Companion.json
import com.couli.core.designsystem.CouliTheme
import com.couli.generated.DefaultTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** AC-S1-140。平台 hot-rank.ts 的联盟故障只带 platform，频道不合规则另带 rank_unavailable。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
class HotRankResponseAcceptanceTest {
    @get:Rule val rule = createComposeRule()
    private val loads = mutableListOf<DiscoveryState>()
    private val initial = DiscoveryState(DiscoverySource.Hot("jd", "books"), categories = listOf(RankCategory("books", "图书")))
    private val timeout = json("""{"platform":"jd"}""")

    private fun show(page: DiscoveryState) {
        val actions = DiscoveryActions({}, { loads += it }, { error("未点击商品") }, { "on" }, false)
        rule.setContent { CouliTheme { HotRankPage(page, listOf("jd", "taobao"), actions) } }
        rule.waitForIdle()
    }

    @Test fun temporaryUnionOutageKeepsTheCategoryAndOffersARankSpecificRetry() {
        show(DiscoveryMapper.failure(initial, 50304, timeout))
        rule.onNodeWithText("京东热销榜暂不可用").assertExists()
        rule.onNodeWithText("搜索暂不可用", substring = true).assertDoesNotExist()
        rule.onNodeWithText("图书").assertExists()
        assertTrue(loads.isEmpty())
        rule.onNodeWithText("重试").performClick()
        assertEquals(initial.source, loads.single().source)
    }

    @Test fun aWithdrawnChannelCannotBeRetriedFromTheStalePlatformList() {
        val error = json("""{"platform":"jd","reason":"rank_unavailable"}""")
        show(DiscoveryMapper.failure(initial, 50304, error))
        rule.onNodeWithText("京东").assertDoesNotExist()
        rule.onNodeWithText("图书").assertDoesNotExist()
        rule.onNodeWithText("重试").assertDoesNotExist()
        rule.onNodeWithText("淘宝").assertExists()
        assertTrue(loads.none { it.source == initial.source || it.source == DiscoverySource.Hot("jd") })
    }

    @Test fun pageTimeoutKeepsTheVisibleRankAndResumesAtTheFailedCursorOnlyOnClick() {
        val first = DiscoveryItem.Product(json(card("jd:8", "建筑图鉴")), rank = 8, sales = "1.2万+")
        val page = initial.copy(items = listOf(first), channel = "sales", nextCursor = "next")
        show(DiscoveryMapper.failure(page, 50304, timeout))
        rule.onNodeWithText("建筑图鉴", substring = true).assertExists()
        rule.onNodeWithText("8").assertExists()
        rule.onNodeWithText("销量（以平台返回为准）1.2万+").assertExists()
        rule.onNodeWithText(DefaultTexts.text("state.load_failed.title").orEmpty()).assertExists()
        rule.onNodeWithText(DefaultTexts.text("price_basis.general").orEmpty()).assertExists()
        assertTrue(loads.isEmpty())
        rule.onNodeWithText("重试").performClick()
        val retry = loads.single()
        assertEquals(page.source, retry.source)
        assertEquals(page.nextCursor, retry.nextCursor)
        assertEquals(page.products, retry.products)
    }

    @Test fun gapsSurvivePaginationAndMissingSalesHaveNoRowOrDefaultNumber() {
        val first =
            json(
                """{"channel":"sales","categories":[],"notice_key":"rank.notice","next_cursor":"next","items":[
                    {"rank":2,"product_card":${card("jd:2", "建筑图鉴")}},
                    {"rank":3,"sales_text":"82","product_card":${card("jd:3", "不可展示", "no_rebate")}},
                    {"rank":4,"sales_text":null,"product_card":${card("jd:4", "园艺图鉴")}}]}""",
            )
        val second =
            json(
                """{"channel":"sales","categories":[],"notice_key":"rank.notice","next_cursor":null,"items":[
                    {"rank":23,"sales_text":"1万+","product_card":${card("jd:23", "鸟类图鉴")}}]}""",
            )
        val page = DiscoveryMapper.page(DiscoveryMapper.page(DiscoveryState(DiscoverySource.Hot("jd")), first), second)
        assertEquals(listOf(2, 4, 23), page.products.map { it.rank })
        show(page)
        rule.onNodeWithText("名次与销量来自平台，按平台返回的顺序排列").assertExists()
        rule.onNodeWithText("不可展示", substring = true).assertDoesNotExist()
        rule.onNodeWithText("3").assertDoesNotExist()
        listOf("2", "4", "23").forEach { rule.onNodeWithText(it).assertExists() }
        rule.onAllNodesWithText("销量（以平台返回为准）", substring = true).assertCountEquals(1)
        rule.onNodeWithText("销量（以平台返回为准）1万+").assertExists()
        rule.onNodeWithText("近 30 天销量", substring = true).assertDoesNotExist()
    }
}
