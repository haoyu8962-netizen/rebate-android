package com.couli.app.search

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.purchase.pageTexts
import com.couli.app.purchase.settle
import com.couli.app.search.BuyRulesApi.Companion.fail
import com.couli.app.search.BuyRulesApi.Companion.jump
import com.couli.app.search.BuyRulesHost.Companion.item
import com.couli.feature.product.ProductTags
import com.couli.feature.search.SearchTags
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

/** 买不了的商品在边界上的样子（BR-PRICE-14、BR-PRICE-08）：真实页面、导航与购买执行器。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h956dp-xhdpi")
class BuyRulesEdgeTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { BuyRulesHost(rule) }

    @After fun close() = host.close()

    private val first = item("jd:1", "第一件")
    private val second = item("jd:2", "第二件")

    private fun JsonObject.offShelf() = JsonObject(this + ("availability" to JsonPrimitive("off_shelf")))

    private fun list(vararg items: JsonObject) {
        host.api.items = items.toList()
        host.search()
    }

    private fun refuse(
        key: String,
        code: Int = 30141,
    ) {
        host.api.open = { fail(code) }
        host.buy(key)
        rule.settle()
    }

    @Test fun offShelfProductsGiveNoCard() {
        list(first, second.offShelf())
        assertTrue(host.hasCard("jd:1"))
        assertFalse("结果里下架的不出卡", host.hasCard("jd:2"))
    }

    @Test fun theLastCardLeavingShowsTheEmptyResult() {
        list(first)
        refuse("jd:1")
        assertFalse(host.hasCard("jd:1"))
        rule.onNodeWithTag(SearchTags.EMPTY).assertIsDisplayed()
    }

    /** 没有 product_key 的卡记不进这次运行的记录，但这一次照样移走。 */
    @Test fun aCardWithoutAProductKeyStillLeaves() {
        list(first, JsonObject(second - "product_key"))
        refuse("link-jd:2", 30121)
        assertFalse(host.hasCard("link-jd:2"))
        assertTrue(host.hasCard("jd:1"))
    }

    /** 列表还当它能买、打开详情才知道下架：回到列表它已经不在。 */
    @Test fun aDetailThatTurnsOutOffShelfLeavesTheListToo() {
        list(first, second)
        host.api.items = listOf(first.offShelf(), second)
        host.openDetail(first)
        rule.onNodeWithTag(ProductTags.SEARCH_SIMILAR).assertIsDisplayed()
        host.back()
        rule.settle()
        assertFalse(host.hasCard("jd:1"))
        assertTrue(host.hasCard("jd:2"))
        assertEquals("没有发 open", 0, host.opens())
    }

    /** 提示到时间就收，离开再回来也不补。 */
    @Test fun theNoticeGoesAwayAndDoesNotComeBack() {
        list(first, second)
        host.api.open = { fail(30141) }
        host.buy("jd:1")
        assertTrue("${rule.pageTexts()}", host.waitFor(OFF_SHELF))
        host.openDetail(second)
        host.back()
        assertFalse("离开过就不再出", host.shows(OFF_SHELF))
        refuse("jd:2")
        rule.settle(8_000)
        assertFalse("到时间收起", host.shows(OFF_SHELF))
    }

    /** 列表上的购买说过一次原因之后，再打开同一件商品就是普通的详情。 */
    @Test fun theReasonIsGivenOnce() {
        host.ports.installation = "false"
        host.ports.launches = false
        list(first, second)
        host.api.open = { jump("scheme", "FIXTURE-VALUE") }
        host.buy("jd:1")
        rule.settle()
        assertTrue("前提：${rule.pageTexts()}", host.shows(INSTALL))
        host.back()
        host.openDetail(first)
        rule.settle()
        assertFalse("${rule.pageTexts()}", host.shows(INSTALL))
        rule.onNodeWithTag(ProductTags.BUY).assertIsDisplayed()
    }

    /** 双列：右边的卡补到左边，那一行同样先不接点击。 */
    @Test fun theFreedRowInTwoColumnsIgnoresTapsToo() {
        list(first, second, item("jd:3", "第三件"))
        rule.onNodeWithTag("search_layout_toggle").performClick()
        rule.waitForIdle()
        val place =
            host
                .buyButton("jd:1")
                .fetchSemanticsNode()
                .boundsInRoot.center
        host.api.open = { fail(30141) }
        host.buy("jd:1")
        host.api.open = { jump("scheme", "fixture-shop://item") }
        rule.settle(500)
        val origin =
            rule
                .onRoot()
                .fetchSemanticsNode()
                .boundsInRoot.topLeft
        rule.onRoot().performTouchInput { click(place - origin) }
        rule.settle()
        assertEquals("误点不发请求", 1, host.opens())
        assertEquals("误点不进详情", 0, host.opened.size)
        host.buy("jd:2")
        rule.settle()
        assertEquals("过后照常能买", 2, host.opens())
    }

    private companion object {
        const val OFF_SHELF = "商品已下架"
        const val INSTALL = "安装京东后下单才有返利"
    }
}
