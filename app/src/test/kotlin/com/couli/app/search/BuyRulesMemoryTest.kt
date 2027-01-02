package com.couli.app.search

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.purchase.pageTexts
import com.couli.app.purchase.settle
import com.couli.app.search.BuyRulesApi.Companion.PENDING_TRACKS
import com.couli.app.search.BuyRulesApi.Companion.fail
import com.couli.app.search.BuyRulesApi.Companion.jump
import com.couli.app.search.BuyRulesHost.Companion.item
import com.couli.core.network.ApiResult
import com.couli.feature.product.ProductTags
import com.couli.feature.search.SearchTags
import com.couli.feature.trade.TradeTags
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 同一件商品在这次运行里只有一份已知的样子（BR-PRICE-14、BR-PRICE-08、app-product-detail §6）：结论晚到、进页就没有返利、外跳登记都算。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h956dp-xhdpi")
class BuyRulesMemoryTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { BuyRulesHost(rule) }

    @After fun close() = host.close()

    private val first = item("jd:1", "第一件")
    private val second = item("jd:2", "第二件")
    private val refusals: List<Pair<String, ApiResult>> =
        listOf(
            OFF_SHELF to fail(30141),
            OFF_SHELF to jump("scheme", "fixture-shop://item", availability = "off_shelf"),
            UNSUPPORTED to fail(30121),
        )

    private fun list() {
        host.api.items = listOf(first, second)
        host.search()
        assertTrue("前提：能买 ${rule.pageTexts()}", host.canBuy("jd:1"))
    }

    private fun JsonObject.basis(value: String) = JsonObject(this + ("rebate_basis" to JsonPrimitive(value)))

    // ---------------------------------------------------------------- 晚到的结论

    private fun late(
        index: Int,
        meanwhile: () -> Unit,
    ): String {
        list()
        val (sentence, answer) = refusals[index]
        val open = CompletableDeferred<ApiResult>()
        host.api.hold = open
        host.buy("jd:1")
        meanwhile()
        rule.runOnIdle { open.complete(answer) }
        rule.settle(500)
        return sentence
    }

    private fun isGone() {
        rule.settle()
        assertFalse("卡片移走", host.hasCard("jd:1"))
        assertTrue(host.hasCard("jd:2"))
        assertEquals(0, rule.onAllNodes(isDialog()).fetchSemanticsNodes().size)
        host.openAnotherSearch()
        assertTrue(host.hasCard("jd:2"))
        assertFalse("这次运行里不再出现", host.hasCard("jd:1"))
        assertEquals("不再发 open", 1, host.opens())
    }

    private fun afterATimeout(index: Int) {
        val sentence =
            late(index) {
                rule.settle(8_500)
                rule.onNodeWithTag(TradeTags.TIMEOUT).assertIsDisplayed()
            }
        rule.onNodeWithTag(TradeTags.TIMEOUT).assertDoesNotExist()
        assertTrue("说清原因：${rule.pageTexts()}", host.shows(sentence))
        isGone()
    }

    private fun afterCancelling(index: Int) {
        val sentence = late(index) { rule.onNodeWithTag(TradeTags.LOADING_CANCEL).performClick() }
        assertFalse("已经取消的不提示", host.shows(sentence))
        rule.onNodeWithTag(SearchTags.REFUSED).assertDoesNotExist()
        isGone()
    }

    @Test fun anOffShelfErrorAfterTheTimeout() = afterATimeout(0)

    @Test fun anOffShelfAnswerAfterTheTimeout() = afterATimeout(1)

    @Test fun anUnsupportedProductAfterTheTimeout() = afterATimeout(2)

    @Test fun anOffShelfErrorAfterCancelling() = afterCancelling(0)

    @Test fun anOffShelfAnswerAfterCancelling() = afterCancelling(1)

    @Test fun anUnsupportedProductAfterCancelling() = afterCancelling(2)

    // ---------------------------------------------------------------- 进页就没有返利

    private fun onlyTheNoRebateNotice() {
        rule.onNodeWithTag(ProductTags.NO_REBATE).assertIsDisplayed()
        assertTrue("${rule.pageTexts()}", host.shows(NO_REBATE))
        rule.onNodeWithTag(ProductTags.BUY).assertDoesNotExist()
        assertFalse("不显示标题", host.shows("第一件"))
    }

    @Test fun aDetailWithoutRebateIsRememberedEverywhere() {
        list()
        host.api.items = listOf(first.basis("no_rebate"), second)
        host.openDetail(first)
        onlyTheNoRebateNotice()
        host.api.items = listOf(first, second)
        host.back()
        rule.settle()
        assertFalse("回到列表它已经不在", host.hasCard("jd:1"))
        assertTrue(host.hasCard("jd:2"))
        host.openAnotherSearch()
        assertFalse("别的词也搜不到它", host.hasCard("jd:1"))
        host.openDetail(first)
        onlyTheNoRebateNotice()
        host.switchTo("member-b")
        host.openAnotherSearch()
        assertTrue("换账号后重新按服务端返回显示", host.hasCard("jd:1"))
    }

    /** 进页时服务端答不可推广：列表也拿掉它，之后取到能买的样子也不恢复。 */
    @Test fun aDetailRefusedOnEntryIsRememberedToo() {
        list()
        host.api.holdProduct = CompletableDeferred(fail(30148))
        host.openDetail(first)
        onlyTheNoRebateNotice()
        host.api.holdProduct = null
        host.back()
        rule.settle()
        assertFalse("回到列表它已经不在", host.hasCard("jd:1"))
        assertTrue(host.hasCard("jd:2"))
        host.openDetail(first)
        onlyTheNoRebateNotice()
    }

    /** 同一件商品的另一张详情还留在后面：退回来也是那一屏。 */
    @Test fun aDetailLeftBehindShowsTheSameScreen() {
        list()
        host.openDetail(first)
        rule.onNodeWithTag(ProductTags.BUY).assertIsDisplayed()
        host.api.items = listOf(first.basis("no_rebate"), second)
        host.openDetail(first)
        onlyTheNoRebateNotice()
        host.back()
        onlyTheNoRebateNotice()
        assertEquals(0, host.opens())
    }

    /** 登录后才看得到、金额未知、没给口径：都不是没有返利。 */
    @Test fun anUnknownRebateIsNotNoRebate() {
        list()
        listOf(first.basis("login_required"), first.basis("amount_unknown"), JsonObject(first - "rebate_basis")).forEach {
            host.api.items = listOf(it, second)
            host.openDetail(first)
            rule.onNodeWithTag(ProductTags.NO_REBATE).assertDoesNotExist()
            host.back()
            rule.settle()
            assertTrue("${it["rebate_basis"]}", host.hasCard("jd:1"))
        }
    }

    // ---------------------------------------------------------------- 外跳登记

    private fun copied() {
        host.ports.installation = "false"
        host.ports.launches = false
        host.api.items = listOf(item("taobao:1", "第一件", "taobao"))
        host.search("taobao")
        host.api.open = { jump("copy_tpwd", "FIXTURE-VALUE") }
        host.buy("taobao:1")
        rule.settle()
        assertEquals("前提：在详情里说明", "ProductDetail", host.topRoute())
        rule.onNode(hasText("复制淘口令") and hasClickAction()).performClick()
        rule.waitForIdle()
    }

    /** 在别的页上去了平台再回来：登记还在，回到详情时拉一次。 */
    @Test fun leavingTheAppFromAnotherPageStillCounts() {
        copied()
        host.openAnotherSearch()
        host.leaveAndReturn()
        assertEquals("此刻不是登记外跳的页", 0, host.api.count(PENDING_TRACKS))
        host.back()
        assertEquals("ProductDetail", host.topRoute())
        assertEquals(1, host.api.count(PENDING_TRACKS))
        host.back()
        assertEquals("同一次外跳只拉一次", 1, host.api.count(PENDING_TRACKS))
    }

    /** 站内翻页不算离开，真正离开过才拉。 */
    @Test fun movingBetweenPagesDoesNotCountAsLeaving() {
        copied()
        host.openAnotherSearch()
        host.back()
        assertEquals(0, host.api.count(PENDING_TRACKS))
        host.leaveAndReturn()
        assertEquals(1, host.api.count(PENDING_TRACKS))
    }

    private companion object {
        const val OFF_SHELF = "商品已下架"
        const val UNSUPPORTED = "京东这个商品暂不支持返利"
        const val NO_REBATE = "这件商品暂无返利"
    }
}
