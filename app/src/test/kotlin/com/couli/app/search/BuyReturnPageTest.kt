package com.couli.app.search

import android.app.Application
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.purchase.pageTexts
import com.couli.app.purchase.settle
import com.couli.app.search.BuyRulesApi.Companion.fail
import com.couli.app.search.BuyRulesApi.Companion.jump
import com.couli.app.search.BuyRulesHost.Companion.item
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 「已回到凑狸」什么时候出（app-product-buy「回到凑狸」、BR-ATTR-21）：真的从详情跳出去、再回来，出一次。真实页面、导航与购买执行器。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
class BuyReturnPageTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { BuyRulesHost(rule) }

    @After fun close() = host.close()

    private val first = item("jd:1", "第一件")
    private val second = item("jd:2", "第二件")

    private fun open() {
        host.api.items = listOf(first, second)
        host.detail(first)
    }

    private fun buy() {
        host.buyInDetail()
        rule.settle()
    }

    private fun comeBack() {
        host.leaveAndReturn()
        rule.settle()
    }

    private fun shown() = rule.pageTexts().count { it == TITLE }

    private fun tap(text: String) {
        rule.onNode(hasText(text) and hasClickAction()).performClick()
        rule.settle()
    }

    private fun assertShown() = assertEquals("${rule.pageTexts()}", 1, shown())

    private fun assertNotShown(why: String) = assertEquals(why, 0, shown())

    @Test fun itShowsOnceAfterReallyLeaving() {
        open()
        buy()
        assertEquals("前提：外跳一次", 1, host.ports.jumps.size)
        assertNotShown("还没离开")
        comeBack()
        assertShown()
        assertTrue(host.shows("已付款的订单同步后会显示在「我的订单」。"))
        // 客户端不知道下没下单、付没付款：除了上面那一句，不提
        val claims = rule.pageTexts().filter { "已下单" in it || "下单成功" in it || "付款成功" in it || it.startsWith("你已") }
        assertEquals(emptyList<String>(), claims)
        tap("继续浏览")
        assertNotShown("关掉了")
        assertTrue("还在这件商品", host.shows("第一件"))
        comeBack()
        assertNotShown("同一次外跳只出一次")
    }

    @Test fun theBrowserCountsToo() {
        open()
        host.api.open = { jump("h5", "https://item.example.test/1") }
        buy()
        comeBack()
        assertShown()
    }

    /** 没关就又切出去一趟：还是这一个，不叠第二个。 */
    @Test fun leavingAgainDoesNotStackAnother() {
        open()
        buy()
        comeBack()
        comeBack()
        assertShown()
    }

    @Test fun theFirstButtonOpensTheOrders() {
        open()
        buy()
        comeBack()
        assertShown()
        tap("查看已同步订单")
        assertEquals("OrderList", host.opened.last().first)
    }

    /** 没跳成功就没有「回来」；之后真的跳出去了照常出。 */
    @Test fun aFailedJumpIsNotAReturn() {
        open()
        host.ports.launches = false
        buy()
        comeBack()
        assertNotShown("没跳成功")
        host.ports.launches = true
        buy()
        comeBack()
        assertShown()
    }

    /** 普通地切出去再回来，没有购买。 */
    @Test fun justSwitchingAppsIsNotAReturn() {
        open()
        comeBack()
        assertNotShown("没有购买")
        buy()
        comeBack()
        assertShown()
    }

    /** 搜索列表上不加提示；从列表外跳之后打开详情也不补出。 */
    @Test fun theListNeverShowsIt() {
        host.api.items = listOf(first, second)
        host.search()
        host.buy("jd:2")
        rule.settle()
        assertEquals("前提：外跳一次", 1, host.ports.jumps.size)
        comeBack()
        assertNotShown("列表不提示")
        host.openDetail(first)
        assertNotShown("别的商品的详情不补")
        buy()
        comeBack()
        assertShown()
    }

    /** 无返利购买回来先不出。 */
    @Test fun aPurchaseWithoutRebateDoesNotShowIt() {
        open()
        host.api.open = { fail(30153) }
        buy()
        host.api.open = { jump("scheme", "fixture-shop://item", rebate = 0) }
        tap("仍去购买（无返利）")
        assertEquals("前提：外跳一次", 1, host.ports.jumps.size)
        comeBack()
        assertNotShown("无返利购买")
        buy()
        comeBack()
        assertShown()
    }

    private fun notForSomeoneElse(change: () -> Unit) {
        open()
        buy()
        change()
        comeBack()
        assertNotShown("不是这次登录跳出去的")
        assertFalse(host.shows("查看已同步订单"))
        buy()
        comeBack()
        assertShown()
    }

    @Test fun anotherAccountDoesNotSeeIt() = notForSomeoneElse { host.switchTo("member-b") }

    @Test fun signingInAgainDoesNotBringItBack() = notForSomeoneElse { host.signInAgain() }

    private companion object {
        const val TITLE = "已回到凑狸"
    }
}
