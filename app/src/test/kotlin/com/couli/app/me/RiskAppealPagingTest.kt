package com.couli.app.me

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.me.RiskAppealKit.Companion.appeal
import com.couli.app.me.RiskAppealKit.Companion.appealing
import com.couli.app.me.RiskAppealKit.Companion.page
import com.couli.app.me.RiskAppealKit.Companion.risk
import com.couli.app.me.RiskVisualTestHost.Companion.APPEAL
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.feature.me.MeTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** listAppeals 是账户与订单混排、新的在前、按 next_cursor 分页（契约）：最近一条账户申诉可能在后面几页，没读到之前不能当成没有。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1600dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions")
class RiskAppealPagingTest {
    @get:Rule val rule = createComposeRule()
    private val kit by lazy { RiskAppealKit(rule) }
    private val host get() = kit.host

    @After fun tearDown() = kit.close()

    // ---------------------------------------------------------------- 往后找

    @Test fun theAppealPageFindsTheAccountAppealOnALaterPage() {
        kit.server(appealing("banned"))
        pages(page(ORDER, next = "c 2"), page(next = "c3"), page(appeal("processing")))
        kit.openAppeal()
        assertTrue("显示申诉进度", host.has(MeTags.APPEAL_PROGRESS))
        kit.assertNoWayToAppeal("后面的页里有处理中的申诉")
        assertEquals(listOf(null, "c%202", "c3"), cursors())
        kit.lists().forEach {
            assertEquals("每一页都绑定账号", RiskVisualEnv.ACCOUNT, it.expectedAccount)
            assertNotNull("每一页都能取消", it.ownership)
        }
    }

    @Test fun theRiskPageFindsTheAccountAppealOnALaterPage() {
        kit.server(risk("banned"))
        pages(page(ORDER, next = "c 2"), page(appeal("upheld", can = false)))
        kit.openRisk()
        assertTrue("最近一次申诉", host.has(MeTags.RISK_UPHELD))
        kit.assertRiskOffersNoSubmit("不能再申诉")
        assertEquals(listOf(null, "c%202"), cursors())
    }

    @Test fun readingStopsAtTheFirstAccountAppeal() {
        kit.server(appealing("banned"))
        pages(page(ORDER, appeal("processing"), next = "c2"))
        kit.openAppeal()
        assertTrue(host.has(MeTags.APPEAL_PROGRESS))
        assertEquals("找到就不再往后读", listOf<String?>(null), cursors())
    }

    @Test fun theFormIsOfferedOnlyAfterTheLastPage() {
        kit.server(risk("banned"))
        pages(page(ORDER, next = "c2"), page(ORDER))
        kit.openAppeal()
        assertTrue("确实没有账户申诉", host.has(MeTags.APPEAL_INPUT))
        assertEquals(listOf(null, "c2"), cursors())
    }

    // ---------------------------------------------------------------- 上限

    @Test fun theAppealPageTreatsAnEndlessListAsAFailedRead() {
        kit.server(risk("banned"))
        pages(*endless())
        kit.openAppeal()
        assertTrue("读取失败", host.has(MeTags.APPEAL_LOAD_ERROR))
        kit.assertNoWayToAppeal("没读到底")
        assertBounded()
    }

    @Test fun theRiskPageTreatsAnEndlessListAsAFailedRead() {
        kit.server(risk("banned"))
        pages(*endless())
        kit.openRisk()
        kit.eventually("申诉记录这一节读取失败") { host.has(MeTags.RISK_APPEALS_ERROR) }
        kit.assertRiskOffersNoSubmit("没读到底")
        assertTrue("联系客服、退出登录照常", host.has(MeTags.RISK_CS) && host.has(MeTags.RISK_LOGOUT))
        assertBounded()
    }

    @Test fun theAppealPageUsesAnAccountAppealFoundOnTheTenthPage() {
        kit.server(risk("banned"))
        pages(*pagesBeforeTheLast(), page(appeal("processing"), next = "c11"))
        kit.openAppeal()
        assertTrue("显示申诉进度", host.has(MeTags.APPEAL_PROGRESS))
        assertReadTenPages()
    }

    @Test fun theRiskPageUsesAnAccountAppealFoundOnTheTenthPage() {
        kit.server(risk("banned"))
        pages(*pagesBeforeTheLast(), page(appeal("upheld", can = false), next = "c11"))
        kit.openRisk()
        assertTrue("最近一次申诉", host.has(MeTags.RISK_UPHELD))
        assertFalse("不是读取失败", host.has(MeTags.RISK_APPEALS_ERROR))
        kit.assertRiskOffersNoSubmit("不能再申诉")
        assertReadTenPages()
    }

    @Test fun aListThatEndsOnTheTenthPageHasNoAccountAppeal() {
        kit.server(risk("banned"))
        pages(*pagesBeforeTheLast(), page(ORDER))
        kit.openAppeal()
        assertTrue("确实没有账户申诉", host.has(MeTags.APPEAL_INPUT))
        assertReadTenPages()
    }

    // ---------------------------------------------------------------- 某一页失败

    @Test fun aServerErrorOnALaterPageIsAFailedRead() = laterPageFails(RiskVisualFixtures.failure())

    @Test fun losingTheNetworkOnALaterPageIsAFailedRead() = laterPageFails(ApiResult.TransportFailure("disconnect", null, null, false))

    @Test fun aMalformedLaterPageIsAFailedRead() = laterPageFails(RiskVisualFixtures.ok(null))

    @Test fun aRateLimitOnALaterPageStartsTheReadCooldown() {
        laterPageFails(RiskVisualFixtures.failure(RiskVisualFixtures.code("rateCode")))
        kit.assertSays(AppMeTexts.text("error.42901"))
        assertTrue("读取禁用期已启动", host.deps.gates.read.active)
        host.resume()
        assertEquals("禁用期内不再读", 2, kit.lists().size)
    }

    @Test fun theRiskPageShowsTheSectionErrorWhenALaterPageFails() {
        kit.server(risk("banned"))
        pages(page(ORDER, next = "c2"), RiskVisualFixtures.failure())
        kit.openRisk()
        kit.eventually("申诉记录这一节读取失败") { host.has(MeTags.RISK_APPEALS_ERROR) }
        assertEquals(listOf(null, "c2"), cursors())
        assertFalse(host.has(MeTags.RISK_UPHELD))
    }

    // ---------------------------------------------------------------- 换号、离开

    @Test fun anotherAccountNeverContinuesThePreviousAccountsPages() {
        kit.server(risk("banned"))
        accountAHasTwoPages()
        kit.api.holdOp = RiskVisualApi.LIST_APPEALS
        kit.api.holdIf = { it.expectedAccount == RiskVisualEnv.ACCOUNT }
        val first = host.holdSubmit()
        host.launchStack(APPEAL)
        kit.switchTo(RiskVisualEnv.ACCOUNT_B, 2)
        host.release(first)
        assertFalse("账号 A 的下一页不再读", cursors().contains("a2"))
        assertTrue("账号 B 自己的结果", host.has(MeTags.APPEAL_INPUT))
    }

    @Test fun aLaterPageOfThePreviousAccountDoesNotDecideTheNextAccountsPage() {
        kit.server(risk("banned"))
        accountAHasTwoPages()
        kit.api.holdOp = RiskVisualApi.LIST_APPEALS
        kit.api.holdIf = { it.expectedAccount == RiskVisualEnv.ACCOUNT && it.isLaterPage() }
        val second = host.holdSubmit()
        host.launchStack(APPEAL)
        kit.eventually("账号 A 的第二页已发出") { cursors().contains("a2") }
        kit.switchTo(RiskVisualEnv.ACCOUNT_B, 2)
        assertTrue("账号 B 没有申诉，能提交", host.has(MeTags.APPEAL_INPUT))
        host.release(second)
        assertTrue("账号 A 的那一页不改账号 B 的页面", host.has(MeTags.APPEAL_INPUT))
        assertFalse(host.has(MeTags.APPEAL_PROGRESS))
    }

    @Test fun leavingThePageStopsReadingFurther() {
        kit.server(risk("banned"))
        pages(page(ORDER, next = "c2"))
        kit.api.holdOp = RiskVisualApi.LIST_APPEALS
        val first = host.holdSubmit()
        host.launchStack(APPEAL)
        assertEquals(1, kit.lists().size)
        host.pop()
        host.release(first)
        assertEquals("离开后不读下一页", 1, kit.lists().size)
    }

    // ---------------------------------------------------------------- 工具

    private fun pages(vararg pages: ApiResult) = pages.forEach { kit.api.once(RiskVisualApi.LIST_APPEALS, it) }

    /** 账号 A 的账户申诉在第二页；账号 B 没有申诉。 */
    private fun accountAHasTwoPages() {
        kit.api.respond = { call ->
            when {
                call.operationId != RiskVisualApi.LIST_APPEALS || call.expectedAccount != RiskVisualEnv.ACCOUNT -> null
                call.isLaterPage() -> page(appeal("processing"))
                else -> page(ORDER, next = "a2")
            }
        }
    }

    private fun ApiCall.isLaterPage(): Boolean = query.orEmpty().contains("cursor=")

    /** 每一页都只有订单申诉，而且总说还有下一页。 */
    private fun endless(): Array<ApiResult> = Array(ENDLESS) { page(ORDER, next = "c${it + 2}") }

    /** 第一页到第九页：都只有订单申诉，都还有下一页。 */
    private fun pagesBeforeTheLast(): Array<ApiResult> = Array(PAGE_LIMIT - 1) { page(ORDER, next = "c${it + 2}") }

    /** 第十页仍有下一页：停下，恰好十次请求，不自动重读。 */
    private fun assertBounded() {
        assertReadTenPages()
        host.idle()
        assertEquals("不自动重读", PAGE_LIMIT, kit.lists().size)
    }

    private fun assertReadTenPages() = assertEquals("恰好读十页", listOf(null) + (2..PAGE_LIMIT).map { "c$it" }, cursors())

    /** 各次请求带的游标（第一页没有）。 */
    private fun cursors(): List<String?> =
        kit.lists().map { call ->
            call.query
                ?.split("&")
                ?.firstOrNull { it.startsWith("cursor=") }
                ?.removePrefix("cursor=")
        }

    private fun laterPageFails(failure: ApiResult) {
        kit.server(risk("banned"))
        pages(page(ORDER, next = "c2"), failure)
        kit.openAppeal()
        assertTrue("整页读取失败", host.has(MeTags.APPEAL_LOAD_ERROR))
        kit.assertNoWayToAppeal("第二页没读到")
        assertEquals(listOf(null, "c2"), cursors())
    }

    private companion object {
        const val ENDLESS = 300

        /** 找最近一条账户申诉最多翻几页。 */
        const val PAGE_LIMIT = 10
        val ORDER = appeal("upheld", target = "order")
    }
}
