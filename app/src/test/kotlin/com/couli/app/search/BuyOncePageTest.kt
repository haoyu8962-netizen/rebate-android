package com.couli.app.search

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.purchase.settle
import com.couli.app.search.BuyRulesApi.Companion.fail
import com.couli.app.search.BuyRulesHost.Companion.item
import com.couli.core.network.ApiResult
import com.couli.core.router.PrivacyState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 同一件商品不重复买、不替别人买（BR-ID-10、BR-ID-17）：淘宝授权冷启动回来等着接着买的那一次，和用户自己点的购买只发生一次；点购买时读不出是谁的，
 * 换了登录就不接着买。真实页面、导航、购买执行器、回跳处理与本地待办。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
class BuyOncePageTest {
    @get:Rule val rule = createComposeRule()
    private var privacy = PrivacyState.CONSENTED
    private val host by lazy { BuyRulesHost(rule, privacy) }
    private val item = item("taobao:1", "第一件", "taobao")

    @After fun close() = host.close()

    private fun assertBought(
        why: String,
        opens: Int,
        jumps: Int,
    ) {
        assertEquals("$why：open", opens, host.opens())
        assertEquals("$why：外跳 ${host.ports.jumps}", jumps, host.ports.jumps.size)
    }

    private fun comeBack() {
        host.leaveAndReturn()
        rule.settle()
    }

    /** 授权回来时打开了详情，那一刻读不出是谁，没有接着买；之后读得出了。 */
    private fun detailWithAKeptPurchase() {
        host.api.items = listOf(item)
        host.authorisedAfterRestart(item)
        host.identityKnown = false
        host.detail(item)
        rule.settle()
        assertBought("读不出是谁", 0, 0)
        assertNotNull("前提：还等着接着买", host.trade.coldResume.peek())
        host.identityKnown = true
    }

    private fun buy() {
        host.buyInDetail()
        rule.settle()
    }

    /** 用户自己没点：读得出之后回到前台，接着买一次。 */
    @Test fun theKeptPurchaseGoesOnOnce() {
        detailWithAKeptPurchase()
        comeBack()
        assertBought("接着买", 1, 1)
        comeBack()
        assertBought("只一次", 1, 1)
    }

    @Test fun buyingItYourselfHappensOnce() {
        detailWithAKeptPurchase()
        buy()
        assertBought("用户点的这一次", 1, 1)
        comeBack()
        assertBought("回来不再买", 1, 1)
        comeBack()
        assertBought("再回来也不买", 1, 1)
    }

    private fun aFailedPurchaseStaysFailed(result: ApiResult) {
        detailWithAKeptPurchase()
        host.api.open = { result }
        buy()
        assertBought("用户点的这一次没成", 1, 0)
        comeBack()
        assertBought("回来不自动再买", 1, 0)
    }

    @Test fun aPurchaseThatFailedIsNotStartedAgain() = aFailedPurchaseStaysFailed(fail(50001))

    @Test fun aPurchaseWithoutAnAnswerIsNotStartedAgain() =
        aFailedPurchaseStaysFailed(ApiResult.TransportFailure("disconnect", null, null, false))

    /** 在搜索列表上已经买过：再打开这件商品的详情，不会自己又买一次。 */
    @Test fun buyingFromTheListThenOpeningTheDetailHappensOnce() {
        host.api.items = listOf(item)
        host.authorisedAfterRestart(item)
        assertNotNull("前提：等着接着买", host.trade.coldResume.peek())
        host.search("taobao")
        host.buy("taobao:1")
        rule.settle()
        assertBought("列表上点的这一次", 1, 1)
        comeBack()
        host.openDetail(item)
        rule.settle()
        assertBought("打开详情不再买", 1, 1)
    }

    private fun askedForConsentWithoutAnIdentity() {
        privacy = PrivacyState.BASIC_MODE
        host.api.items = listOf(item)
        host.identityKnown = false
        host.detail(item)
        buy()
        assertNotNull("前提：等补同意", host.trade.pending.peek())
        host.identityKnown = true
    }

    /** 点购买时读不出是谁，同意之前换成了另一个会员：不替他买，他自己点才买。 */
    @Test fun aPurchaseOfSomeoneUnreadableIsNotMadeForTheNextMember() {
        askedForConsentWithoutAnIdentity()
        host.switchTo("member-b")
        host.consent()
        rule.settle()
        comeBack()
        assertBought("不替现在的人买", 0, 0)
        buy()
        assertBought("自己点才买", 1, 1)
    }

    @Test fun aPurchaseOfSomeoneUnreadableGoesOnForTheSameLogin() {
        askedForConsentWithoutAnIdentity()
        host.consent()
        rule.settle()
        comeBack()
        assertBought("同一次登录接着买一次", 1, 1)
    }
}
