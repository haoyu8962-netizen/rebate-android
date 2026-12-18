package com.couli.feature.search

import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliTheme
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.generated.DefaultTexts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 第 4 批搜索双列的独立验收：双列下离开再回来（配置重建、进程被系统回收）仍是双列，并回到同一件商品（app-search 规格 §2、03 §10.4）。
 * 进程回收按 [SearchScreenReviewR2Test] 的写法模拟：同一份 SavedStateHandle 新建 ViewModel；界面状态经 [StateRestorationTester] 保存再恢复。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "w411dp-h914dp-xxhdpi")
class SearchGridRestoreTest {
    @get:Rule
    val rule = createComposeRule()

    private val calls = mutableListOf<String>()

    @Test
    fun rebuildingTheScreenKeepsTheGridAndTheProduct() = assertComesBack(killProcess = false)

    @Test
    fun aKilledProcessComesBackToTheGridAndTheProduct() = assertComesBack(killProcess = true)

    private fun assertComesBack(killProcess: Boolean) {
        val config = SearchPageConfig(api = TwoPages(), config = OnlyTaobao, texts = Texts, history = SearchHistory(), query = "milk")
        val saved = SavedStateHandle()
        var model = SearchViewModel(config, saved)
        val tester = StateRestorationTester(rule)
        tester.setContent { remember { model }.let { CouliTheme { SearchScreen(it, config) } } }
        rule.waitForIdle()
        rule.onNodeWithContentDescription(TO_GRID).performClick()
        rule.waitForIdle()
        // 滚进第二页：目标商品在右列
        rule.onNodeWithTag(SearchTags.RESULTS).performScrollToIndex(PAGE_SIZE / 2)
        rule.waitForIdle()
        rule.onNodeWithTag(SearchTags.RESULTS).performScrollToIndex(TARGET / 2 + 1)
        rule.waitForIdle()
        val card = SearchTags.CARD_PREFIX + "tb:$TARGET"
        rule.onNodeWithTag(card).assertIsDisplayed()
        val before = rule.onNodeWithTag(card).getBoundsInRoot()
        assertEquals("前提：两页", 2, calls.size)

        if (killProcess) model = SearchViewModel(config, saved)
        tester.emulateSavedInstanceStateRestore()
        rule.waitForIdle()

        rule.onNodeWithContentDescription(TO_LIST).assertExists("仍是双列")
        val after = rule.onNodeWithTag(card).assertIsDisplayed().getBoundsInRoot()
        assertEquals("同一列", before.left, after.left)
        assertEquals("同一高度", before.top, after.top)
        if (killProcess) {
            assertEquals("按保存的条件重取两页，不多不少", 4, calls.size)
        } else {
            assertEquals("配置重建不重查", 2, calls.size)
        }
        assertTrue(calls.all { it.contains("q=milk") })
    }

    /** 第一页 tb:0..19，第二页 tb:20..39（到底）。 */
    private inner class TwoPages : PageApi {
        override suspend fun send(call: ApiCall): ApiResult {
            val query = call.query.orEmpty()
            calls += query
            val second = query.contains("cursor=c2")
            val items =
                (if (second) PAGE_SIZE until 2 * PAGE_SIZE else 0 until PAGE_SIZE).joinToString(",") { i ->
                    """{"product_key":"tb:$i","platform":"taobao","title":"item $i","price_fen":3990,"coupon_fen":1000,""" +
                        """"final_price_fen":2990,"rebate_min_fen":269,"rebate_max_fen":269,"rebate_basis":"normal",""" +
                        """"disclaimer_keys":["price_basis","rebate_estimate"],"est_net_price_fen":2721,"age_sec":12,""" +
                        """"cta":{"text_key":"btn.buy.rebate"},"availability":"ok"}"""
                }
            val next = if (second) "null" else "\"c2\""
            val body = """{"items":[$items],"next_cursor":$next,"has_more":${!second},"fallback_items":[]}"""
            return ApiResult.Success(Json.parseToJsonElement(body), "0199a3b4-5c6d-7e8f-9a0b-1c2d3e000123", null)
        }

        override fun cancelOwned(owner: CallOwnership) = Unit

        override fun epochs(): CallEpochs = CallEpochs(0, 0)
    }

    private object OnlyTaobao : SearchConfigPort {
        override fun statusLayers(): JsonObject = Json.parseToJsonElement("""{"current":{"taobao":"on"}}""").jsonObject

        override fun refresh() = Unit

        override fun issuedMark(): Long = 0

        override fun appliedMark(): Long = 0

        override fun subscribe(listener: () -> Unit): () -> Unit = {}
    }

    private object Texts : SearchTexts {
        private val drafts = mapOf("platform.taobao" to "淘宝", "search.layout.grid" to TO_GRID, "search.layout.list" to TO_LIST)

        override fun text(key: String): String = DefaultTexts.text(key) ?: drafts[key] ?: DefaultTexts.fallback(key) ?: ""

        override fun format(
            key: String,
            vars: Map<String, String>,
        ): String {
            var text = text(key)
            vars.forEach { (name, value) -> if (value.isNotEmpty()) text = text.replace("{$name}", value) }
            return text
        }
    }

    private companion object {
        const val PAGE_SIZE = 20
        const val TARGET = 25
        const val TO_GRID = "切换到双列"
        const val TO_LIST = "切换到单列"
    }
}
