package com.couli.app.web

import android.app.Application
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.clipboard.ClipboardReviewLogin0724Wire
import com.couli.app.web.ExternalPageHarness.Companion.OTHER_PRODUCT
import com.couli.app.web.ExternalPageHarness.Companion.PRODUCT
import com.couli.feature.web.CLOSE_TAG
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 网页要去平台商品页的那一刻，到真正交识别、打开详情之间，用户可能已经换号、退出、离开这一页（BR-ATTR-29 ②(a)）：
 * 只按那一刻的人和那一刻的页面办，对不上就当没发生；一次只进一层商品详情。
 */
@RunWith(AndroidJUnit4::class)
@Config(
    application = Application::class,
    sdk = [36],
    shadows = [ExternalPageWire::class, ExternalPageIsolation::class, ClipboardReviewCipher0724::class],
)
class ExternalPageStaleHitTest {
    @get:Rule
    val composeRule = createComposeRule()

    // ---------------------------------------------------------------- 排队期间身份变了

    @Test
    fun switchingToAnotherMemberBeforeItsTurnSendsNothing() =
        queued(ClipboardReviewLogin0724Wire.PHONE_A) {
            storeSession("account-B")
            assertDiscarded()
        }

    @Test
    fun loggingOutBeforeItsTurnSendsNothingAnonymously() =
        queued(ClipboardReviewLogin0724Wire.PHONE_A) {
            graph.tokens.clear()
            assertDiscarded()
        }

    /** 命中之后先写抽样埋点，写的时候会话失效：还是算点的那个会员的，不能变成游客去识别。 */
    @Test
    fun loggingOutWhileTheHitIsBeingReportedSendsNothingAnonymously() =
        page(ClipboardReviewLogin0724Wire.PHONE_A) {
            var cleared = 0
            onReported = {
                onReported = {}
                cleared += 1
                graph.tokens.clear()
            }
            requestDocument(PRODUCT)
            assertEquals("前提：上报期间退出了登录", 1, cleared)
            assertDiscarded()
        }

    /** 主线程上点的链接也一样。 */
    @Test
    fun loggingOutWhileATapIsBeingReportedSendsNothingAnonymously() =
        page(ClipboardReviewLogin0724Wire.PHONE_A) {
            onReported = {
                onReported = {}
                graph.tokens.clear()
            }
            tapLink(PRODUCT)
            assertDiscarded()
        }

    @Test
    fun aGuestLoggingInBeforeItsTurnSendsNothingAsTheMember() =
        queued {
            storeSession("account-A")
            assertDiscarded()
        }

    @Test
    fun theSameMemberLoggingInAgainIsAnotherSession() =
        queued(ClipboardReviewLogin0724Wire.PHONE_A) {
            graph.tokens.clear()
            storeSession("account-A")
            assertDiscarded()
        }

    @Test
    fun aRefreshedTokenIsStillTheSameMember() =
        queued(ClipboardReviewLogin0724Wire.PHONE_A) {
            assertTrue(graph.tokens.replaceIf(graph.tokens.generation, "sample-access-renewed", "sample-refresh-renewed", "full"))
            assertRequests(1)
            assertEquals("Bearer sample-access-renewed", requests().single().authorization)
            assertTrue("识别成功要进商品详情", reached { details().size == 1 })
        }

    @Test
    fun aNewWindowLinkAlsoBelongsToWhoeverTappedIt() =
        page(ClipboardReviewLogin0724Wire.PHONE_A) {
            tapNewWindowLink(PRODUCT)
            storeSession("account-B")
            assertDiscarded()
        }

    @Test
    fun aSessionWhoseAccountCannotBeReadSendsNothing() =
        page {
            storeSession(null)
            tapLink(PRODUCT)
            linger()
            assertEquals("不知道是谁时不发识别请求", 0, requests().size)
            assertEquals(0, opened.size)
            assertPageUntouched()
        }

    @Test
    fun withdrawingConsentBeforeItsTurnSendsNothing() =
        queued {
            withdrawConsent()
            assertDiscarded()
        }

    @Test
    fun aResultForTheFormerMemberOpensNothing() =
        page(ClipboardReviewLogin0724Wire.PHONE_A) {
            val held = card(held = true)
            tapLink(PRODUCT)
            assertRequests(1)
            storeSession("account-B")
            held.release()
            linger()
            assertEquals("换了人，不打开详情", 0, opened.size)
            assertNoPrompt()
        }

    // ---------------------------------------------------------------- 排队期间页面没了

    @Test
    fun closingThePageBeforeItsTurnSendsNothing() =
        page {
            val close = clickOf(hasTestTag(CLOSE_TAG))
            requestDocument(PRODUCT)
            close()
            assertEquals("前提：页面已关", 1, closes)
            assertDiscarded()
        }

    @Test
    fun leavingTheStackBeforeItsTurnSendsNothing() =
        shell {
            beforeRedraw {
                requestDocument(PRODUCT)
                popTop()
                turnUntil { requests().isNotEmpty() }
            }
            assertDiscarded()
            assertEquals("停在首页", emptyList<String>(), stack())
        }

    @Test
    fun beingCoveredBeforeItsTurnSendsNothingAndThePageStillWorksLater() =
        shell {
            beforeRedraw {
                requestDocument(PRODUCT)
                navigate("Search")
                turnUntil { requests().isNotEmpty() }
            }
            assertDiscarded()
            popTop()
            settle()
            assertDiscarded()
            assertEquals(listOf("ExternalPage"), stack())
            tapLink(PRODUCT)
            assertRequests(1)
            assertTrue("回来后再点照常进详情", reached { stack() == ONE_DETAIL })
        }

    /** 页面移出组合后网页还活着：这时它自己去商品页，当场不识别，回来也不补。 */
    @Test
    fun aHitWhileThePageIsOutOfSightSendsNothingEvenAfterComingBack() =
        page {
            val hidden = webView()
            cover()
            requestDocument(PRODUCT, hidden)
            assertDiscarded()
            requestDocument(PRODUCT, hidden)
            uncover()
            assertDiscarded()
            tapLink(PRODUCT)
            assertRequests(1)
            assertTrue("回来后再点照常进详情", reached { details().size == 1 })
        }

    /** 新窗口的地址是看不见的时候取到的：轮到它时页面已经回来，也不能改算回来之后的。 */
    @Test
    fun aNewWindowAskedForOutOfSightStaysVoidWhenThePageIsBackBeforeItsTurn() =
        page {
            val hidden = webView()
            cover()
            newWindowThenUncover(PRODUCT, hidden)
            assertDiscarded()
        }

    // ---------------------------------------------------------------- 只进一层详情

    @Test
    fun hitsWhileTheDetailIsSlidingInDoNotOpenAnotherOne() =
        shell {
            val original = webView()
            beforeRedraw {
                requestDocument(PRODUCT)
                assertTrue("前提：详情已入栈", turnUntil { stack() == ONE_DETAIL })
                assertTrue("前提：原页面还没撤下", original in webViews())
                requestDocument(PRODUCT)
                requestDocument(OTHER_PRODUCT)
                turnUntil { requests().size > 1 }
            }
            linger()
            assertEquals("只有一层详情", ONE_DETAIL, stack())
            assertEquals("详情入栈后不再识别", 1, requests().size)
        }

    @Test
    fun twoTapsWhoseRepliesBothArriveOpenOneDetail() =
        shell {
            val first = card(held = true)
            tapLink(PRODUCT)
            assertRequests(1)
            val second = card(held = true)
            tapLink(OTHER_PRODUCT)
            assertRequests(2)
            beforeRedraw {
                first.release()
                second.release()
                assertTrue("识别成功要进商品详情", turnUntil { stack().size > 1 })
            }
            linger()
            assertEquals("只有一层详情", ONE_DETAIL, stack())
        }

    @Test
    fun twoHitsWaitingTogetherOpenOneDetail() =
        shell {
            requestDocument(PRODUCT)
            requestDocument(OTHER_PRODUCT)
            assertTrue("识别成功要进商品详情", reached { stack().size > 1 })
            linger()
            assertEquals("只有一层详情", ONE_DETAIL, stack())
        }

    @Test
    fun comingBackFromTheDetailLetsTheUserOpenAnotherProduct() =
        shell {
            tapLink(PRODUCT)
            assertTrue("识别成功要进商品详情", reached { stack() == ONE_DETAIL })
            popTop()
            settle()
            assertEquals(listOf("ExternalPage"), stack())
            tapLink(OTHER_PRODUCT)
            assertRequests(2)
            assertTrue("返回后再点另一个商品照常打开", reached { stack() == ONE_DETAIL })
        }

    // ---------------------------------------------------------------- 装配

    /** 已经打开一个品牌页；识别默认会成功。 */
    private fun page(
        account: String? = null,
        block: ExternalPageHarness.() -> Unit,
    ) = ExternalPageHarness(composeRule).use {
        account?.let(it::loginAs)
        card()
        it.open()
        it.block()
    }

    /** 网页刚要去商品页，主线程还没轮到处理。 */
    private fun queued(
        account: String? = null,
        block: ExternalPageHarness.() -> Unit,
    ) = page(account) {
        account?.let { assertNotNull("前提：已登录", graph.tokens.userId) }
        requestDocument(PRODUCT)
        block()
    }

    private fun shell(block: ExternalPageHarness.() -> Unit) =
        ExternalPageHarness(composeRule).use {
            card()
            it.openInShell()
            it.block()
        }

    private fun card(held: Boolean = false): ExternalPageWire.Reply {
        val row = """{"hit":{"platform":"taobao","kind":"url","raw":"$PRODUCT"},"card":{"product_key":"tb:1","platform":"taobao"}}"""
        return ExternalPageWire.results(row, held).also { ExternalPageWire.reply = it }
    }

    private companion object {
        val ONE_DETAIL = listOf("ExternalPage", "ProductDetail")
    }
}
