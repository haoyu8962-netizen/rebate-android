package com.couli.app.web

import android.app.Application
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.web.ExternalPageHarness.Companion.BRAND
import com.couli.app.web.ExternalPageHarness.Companion.LOAD_FAILED
import com.couli.app.web.ExternalPageHarness.Companion.OPEN_IN_BROWSER
import com.couli.app.web.ExternalPageHarness.Companion.PLATFORM_PAGE
import com.couli.app.web.ExternalPageHarness.Companion.RETRY
import com.couli.app.web.ExternalPageHarness.Companion.UNION_BLOCKED
import com.couli.app.web.ExternalPageHarness.Companion.assertCancelled
import com.couli.feature.web.BACK_TAG
import com.couli.feature.web.CLOSE_TAG
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 第三方页的加载与后退：等的时候有提示、随时能走；打不开的页面退一次就回到上一页；超时给【重试】【关闭】，迟到的网页照常显示。 */
@RunWith(AndroidJUnit4::class)
@Config(
    application = Application::class,
    sdk = [36],
    shadows = [ExternalPageWire::class, ExternalPageIsolation::class, ClipboardReviewCipher0724::class],
)
class ExternalPageLoadingTest {
    @get:Rule
    val composeRule = createComposeRule()

    // ---------------------------------------------------------------- 加载中

    @Test
    fun theFirstPageShowsLoadingUntilItIsVisible() =
        opening {
            assertEquals("等第一页时有提示", 1, loadingHints())
            pageStarted(visible = false)
            assertEquals("网页到了但还没画出来，继续提示", 1, loadingHints())
            pageStarted()
            assertEquals(0, loadingHints())
            assertEquals(0, count(LOAD_FAILED))
        }

    @Test
    fun theTitleBarWorksWhileLoading() {
        opening {
            press(hasTestTag(BACK_TAG))
            assertEquals("第一页还没来，返回就是离开", 1, closes)
        }
    }

    @Test
    fun closingWorksWhileLoading() {
        opening {
            press(hasTestTag(CLOSE_TAG))
            assertEquals(1, closes)
        }
    }

    @Test
    fun theNextPageShowsProgressOverTheCurrentOne() =
        page {
            assertEquals(0, loadingHints())
            follow(NEXT)
            assertEquals(1, loadingHints())
            assertEquals("当前网页还在，照样能交给浏览器", 1, buttons(OPEN_IN_BROWSER))
            pageStarted(NEXT)
            assertEquals(0, loadingHints())
        }

    /** 下载、服务器不给新网页：加载被取消，留在当前网页，不一直转。 */
    @Test
    fun aCancelledLoadStopsTheProgressAndStaysOnThePage() =
        page {
            follow(NEXT)
            pageFinished(NEXT)
            assertEquals(0, loadingHints())
            timePasses(LIMIT_MS)
            assertEquals(0, count(LOAD_FAILED))
            assertEquals(1, buttons(OPEN_IN_BROWSER))
        }

    @Test
    fun aRedirectToAPlatformPageEndsTheProgressWithTheUsualNotice() =
        page {
            follow(NEXT)
            assertCancelled(redirected(PLATFORM_PAGE))
            assertShown(UNION_BLOCKED)
            assertEquals(0, loadingHints())
            timePasses(LIMIT_MS)
            assertEquals(0, count(LOAD_FAILED))
        }

    // ---------------------------------------------------------------- 打不开之后后退

    @Test
    fun oneStepBackFromAFailedPageShowsThePreviousPage() =
        page {
            history(BRAND, NEXT)
            follow(NEXT)
            pageFailed(NEXT)
            pageStarted(NEXT, visible = false)
            pageFinished(NEXT)
            assertShown(LOAD_FAILED)
            assertEquals("打不开时没有【在浏览器打开】", 0, count(OPEN_IN_BROWSER))
            press(hasTestTag(BACK_TAG))
            assertEquals("一按就离开打不开的页面", 0, count(LOAD_FAILED))
            assertEquals("上一页在重新加载", 1, loadingHints())
            pageStarted(BRAND)
            assertEquals(0, count(LOAD_FAILED))
            assertEquals(0, loadingHints())
            assertEquals("【在浏览器打开】恢复", 1, buttons(OPEN_IN_BROWSER))
            assertEquals("容器没关", 0, closes)
            press(hasTestTag(BACK_TAG))
            assertEquals("再退就是离开", 1, closes)
        }

    @Test
    fun aPreviousPageThatFailsTooSaysSo() =
        page {
            history(BRAND, NEXT)
            follow(NEXT)
            pageFailed(NEXT)
            press(hasTestTag(BACK_TAG))
            pageFailed(BRAND)
            assertShown(LOAD_FAILED)
            assertEquals(0, loadingHints())
        }

    /** 新地址一直没到：网页其实还停在上一页，退一次就露出来，不再往前退。 */
    @Test
    fun oneStepBackFromATimedOutPageShowsThePageUnderneath() =
        page {
            follow(NEXT)
            timePasses(LIMIT_MS)
            assertShown(LOAD_FAILED)
            press(hasTestTag(BACK_TAG))
            assertEquals(0, count(LOAD_FAILED))
            assertEquals(1, buttons(OPEN_IN_BROWSER))
            assertEquals(0, closes)
        }

    @Test
    fun aRejectedCertificateOnTheNextPageLeavesThePreviousOneReachable() =
        page {
            follow(NEXT)
            certificateRejected(NEXT)
            pageFinished(NEXT)
            assertShown(LOAD_FAILED)
            press(hasTestTag(BACK_TAG))
            assertEquals(0, count(LOAD_FAILED))
            assertEquals(0, closes)
        }

    /** 取消之后系统又报同一地址开始、完成（原来的网页还在）：错误说明不收起，退一次露出上一页，标题栏也是上一页的。 */
    @Test
    fun aRejectedCertificateStaysAFailureWhenTheSameAddressIsReportedAgain() =
        page {
            history(BRAND)
            assertEquals(1, count(hasText(BRAND_HOST)))
            follow(ELSEWHERE)
            certificateRejected(ELSEWHERE)
            pageStarted(ELSEWHERE, visible = false)
            pageFinished(ELSEWHERE)
            assertShown(LOAD_FAILED)
            assertEquals(0, loadingHints())
            press(hasTestTag(BACK_TAG))
            assertEquals(0, count(LOAD_FAILED))
            assertEquals(0, closes)
            assertEquals("标题栏是露出来的这一页的主机名", 1, count(hasText(BRAND_HOST)))
            press(OPEN_IN_BROWSER)
            val sent = shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity
            assertEquals("交给浏览器的也是这一页", BRAND, sent?.dataString)
        }

    /** 取消之后留下一份空白网页、占了历史里的一格：退一次要退回上一页，不是露出那份空白。 */
    @Test
    fun aRejectedCertificateThatLeavesABlankPageStillGoesBackInOneStep() =
        page {
            history(BRAND)
            follow(NEXT)
            certificateRejected(NEXT)
            history(NEXT)
            pageStarted(NEXT, visible = false)
            pageFinished(NEXT)
            assertShown(LOAD_FAILED)
            press(hasTestTag(BACK_TAG))
            assertEquals(0, count(LOAD_FAILED))
            assertEquals("上一页在重新加载", 1, loadingHints())
            pageStarted(BRAND)
            assertEquals(0, loadingHints())
            assertEquals(0, count(LOAD_FAILED))
            assertEquals("容器没关", 0, closes)
            press(hasTestTag(BACK_TAG))
            assertEquals("再退就是离开", 1, closes)
        }

    /** 等下一页时，出错的是当前网页里一张图的证书：下一页照常到了就照常显示。 */
    @Test
    fun aRejectedPictureOnTheCurrentPageDoesNotHideTheNextOne() =
        page {
            follow(NEXT)
            certificateRejected(PICTURE)
            assertEquals("下一页还在等，不算它打不开", 0, count(LOAD_FAILED))
            assertEquals(1, loadingHints())
            pageStarted(NEXT)
            assertEquals(0, count(LOAD_FAILED))
            assertEquals(1, buttons(OPEN_IN_BROWSER))
        }

    /** 当前网页的图和下一页自己的证书先后被拒，谁先谁后都一样：说打不开，迟到的「开始」不收起它，【重试】打开的是下一页。 */
    @Test
    fun aRejectedPictureThenTheNextPagesCertificateIsAFailure() = rejectedInOrder(PICTURE, NEXT)

    @Test
    fun theNextPagesCertificateThenARejectedPictureIsAFailure() = rejectedInOrder(NEXT, PICTURE)

    @Test
    fun theNextPagesCertificateReportedTwiceIsAFailure() = rejectedInOrder(NEXT, NEXT)

    private fun rejectedInOrder(vararg urls: String) =
        page {
            history(BRAND)
            follow(NEXT)
            urls.forEach(::certificateRejected)
            pageStarted(NEXT, visible = false)
            pageFinished(NEXT)
            assertShown(LOAD_FAILED)
            assertEquals(0, loadingHints())
            press(RETRY)
            assertEquals(NEXT, shadowOf(webView()).lastLoadedUrl)
            pageStarted(NEXT)
            assertEquals("重试成功", 0, count(LOAD_FAILED))
        }

    /** 下一页转到别的地址，那个地址的证书被拒：马上说打不开，迟到的「开始」不收起它，【重试】打开的是转到的地址。 */
    @Test
    fun aRejectedCertificateAfterARedirectIsThatPagesFailure() =
        page {
            history(BRAND)
            follow(NEXT)
            assertFalse("前提：普通网页照常转过去", redirected(ELSEWHERE))
            certificateRejected(ELSEWHERE)
            assertShown(LOAD_FAILED)
            pageStarted(ELSEWHERE, visible = false)
            pageFinished(ELSEWHERE)
            assertShown(LOAD_FAILED)
            press(RETRY)
            assertEquals(ELSEWHERE, shadowOf(webView()).lastLoadedUrl)
        }

    /** 连着点开两页，前一页证书被拒后才补报「开始」：它不算网页，接着等后一页；后一页没来就说打不开，【重试】打开的是后一页。 */
    @Test
    fun aRejectedCertificateOfAnAbandonedPageDoesNotEndTheWaitForTheNewerOne() =
        page {
            history(BRAND)
            follow(NEXT)
            follow(ELSEWHERE)
            certificateRejected(NEXT)
            pageStarted(NEXT, visible = false)
            pageFinished(NEXT)
            assertEquals("还在等后一页", 1, loadingHints())
            assertEquals(1, count(hasText(BRAND_HOST)))
            timePasses(LIMIT_MS)
            assertShown(LOAD_FAILED)
            press(RETRY)
            assertEquals(ELSEWHERE, shadowOf(webView()).lastLoadedUrl)
        }

    /** 上面的情形里后一页到了：照常显示；之后再打开前一页、证书好了也照常。 */
    @Test
    fun thePageAfterAnAbandonedRejectedOneShowsNormally() =
        page {
            follow(NEXT)
            follow(ELSEWHERE)
            certificateRejected(NEXT)
            pageStarted(NEXT, visible = false)
            pageStarted(ELSEWHERE)
            assertEquals(0, count(LOAD_FAILED))
            assertEquals(1, count(hasText("shop.other.test")))
            follow(NEXT)
            pageStarted(NEXT)
            assertEquals(0, count(LOAD_FAILED))
            assertEquals(0, loadingHints())
            assertEquals(1, count(hasText(BRAND_HOST)))
        }

    /** 证书被拒、正显示打不开时又去开别的页，前一页才补报「开始」：不算网页。 */
    @Test
    fun aLateStartOfARejectedPageDoesNotEndTheNextAttempt() =
        page {
            history(BRAND)
            follow(NEXT)
            certificateRejected(NEXT)
            assertShown(LOAD_FAILED)
            follow(ELSEWHERE)
            pageStarted(NEXT, visible = false)
            timePasses(LIMIT_MS)
            assertShown(LOAD_FAILED)
            press(RETRY)
            assertEquals(ELSEWHERE, shadowOf(webView()).lastLoadedUrl)
        }

    /** 当前网页的图被拒过，下一页又没来（下载、服务器不给新网页）：当前网页不再给看。 */
    @Test
    fun aPageWithARejectedPictureIsNotShownWhenTheNextOneNeverComes() =
        page {
            follow(NEXT)
            certificateRejected(PICTURE)
            pageFinished(NEXT)
            assertShown(LOAD_FAILED)
            press(hasTestTag(BACK_TAG))
            assertEquals("没有更早的网页，返回就是离开", 1, closes)
        }

    /** 等下一页时又点了一个被拦下的平台链接，加载提示收了；下一页的证书随后被拒，仍是下一页打不开，当前网页还在。 */
    @Test
    fun aRejectedCertificateAfterTheProgressEndedIsStillTheNextPagesFailure() =
        page {
            history(BRAND)
            follow(NEXT)
            tapNewWindowLink(PLATFORM_PAGE)
            settle()
            assertEquals("前提：加载提示已收起", 0, loadingHints())
            certificateRejected(NEXT)
            pageStarted(NEXT, visible = false)
            pageFinished(NEXT)
            assertShown(LOAD_FAILED)
            press(hasTestTag(BACK_TAG))
            assertEquals(0, count(LOAD_FAILED))
            assertEquals("露出原来的网页", 0, closes)
        }

    /** 等到时限才报证书被拒，再报「开始」：还是打不开。 */
    @Test
    fun aRejectedCertificateAfterTheLimitStaysAFailure() =
        page {
            history(BRAND)
            follow(NEXT)
            timePasses(LIMIT_MS)
            certificateRejected(NEXT)
            pageStarted(NEXT, visible = false)
            pageFinished(NEXT)
            assertShown(LOAD_FAILED)
        }

    /** 回到原来的网页之后它自己出错：【重试】刷新的是它，不是之前没打开的那个地址。 */
    @Test
    fun retryAfterReturningReloadsThePageOnScreen() =
        page {
            follow(NEXT)
            timePasses(LIMIT_MS)
            press(hasTestTag(BACK_TAG))
            certificateRejected(PICTURE)
            assertShown(LOAD_FAILED)
            press(RETRY)
            assertEquals(1, shadowOf(webView()).reloadInvocations)
            assertEquals(BRAND, shadowOf(webView()).lastLoadedUrl)
        }

    /** 第一页就是证书有问题的网站首页：系统报的地址比打开时多一个「/」，仍是同一页。 */
    @Test
    fun aRejectedCertificateOnTheFirstPageStaysAFailure() =
        ExternalPageHarness(composeRule).use {
            it.open(SITE, loaded = false)
            it.certificateRejected("$SITE/")
            it.pageStarted("$SITE/", visible = false)
            it.pageFinished("$SITE/")
            it.assertShown(LOAD_FAILED)
            it.press(hasTestTag(BACK_TAG))
            assertEquals("没有更早的网页，返回就是离开", 1, it.closes)
        }

    /** 正在看的网页里出现证书错误：这一页不再给看，退一次不会又露出它。 */
    @Test
    fun aRejectedCertificateInsideTheShownPageDoesNotBringItBack() =
        page {
            certificateRejected(PICTURE)
            assertShown(LOAD_FAILED)
            press(hasTestTag(BACK_TAG))
            assertEquals("没有更早的网页，返回就是离开", 1, closes)
        }

    // ---------------------------------------------------------------- 超时与重试

    @Test
    fun waitingTooLongOffersRetryAndClose() =
        opening {
            timePasses(LIMIT_MS)
            assertShown(LOAD_FAILED)
            assertEquals(1, buttons(RETRY))
            assertEquals(1, count(contentClose))
            assertEquals(0, loadingHints())
            press(RETRY)
            assertEquals("没有打开过的网页不能刷新，要重新打开", 0, shadowOf(webView()).reloadInvocations)
            assertEquals(BRAND, shadowOf(webView()).lastLoadedUrl)
            assertEquals(0, count(LOAD_FAILED))
            assertEquals(1, loadingHints())
            pageStarted()
            assertEquals(0, loadingHints())
        }

    @Test
    fun aPageThatArrivesAfterTheLimitIsShown() =
        opening {
            timePasses(LIMIT_MS)
            assertShown(LOAD_FAILED)
            pageStarted()
            assertEquals("迟到的网页不被错误画面盖着", 0, count(LOAD_FAILED))
            assertEquals(0, loadingHints())
            assertEquals(1, buttons(OPEN_IN_BROWSER))
        }

    /** 重试的是没打开的那个地址，不是底下的上一页；等的时候反悔，退一次停在上一页。 */
    @Test
    fun retryingATimedOutPageOpensThatPageAndCanBeAbandoned() =
        page {
            follow(NEXT)
            timePasses(LIMIT_MS)
            press(RETRY)
            assertEquals(NEXT, shadowOf(webView()).lastLoadedUrl)
            assertEquals(0, count(LOAD_FAILED))
            assertEquals(1, loadingHints())
            press(hasTestTag(BACK_TAG))
            assertEquals(0, loadingHints())
            assertEquals(0, closes)
            assertEquals(1, buttons(OPEN_IN_BROWSER))
            timePasses(LIMIT_MS)
            assertEquals("放弃之后不再报打不开", 0, count(LOAD_FAILED))
        }

    /** 网页已经到了、内容迟迟画不完：到时收起提示，让人看已有的内容。 */
    @Test
    fun aSlowPageThatHasArrivedIsNotCalledAFailure() =
        opening {
            pageStarted(visible = false)
            timePasses(LIMIT_MS)
            assertEquals(0, loadingHints())
            assertEquals(0, count(LOAD_FAILED))
        }

    // ---------------------------------------------------------------- 装配

    private fun page(block: ExternalPageHarness.() -> Unit) =
        ExternalPageHarness(composeRule).use {
            it.open()
            it.block()
        }

    private fun opening(block: ExternalPageHarness.() -> Unit) =
        ExternalPageHarness(composeRule).use {
            it.open(loaded = false)
            it.block()
        }

    private companion object {
        const val NEXT = "https://www.brand.test/next"
        const val BRAND_HOST = "www.brand.test"
        const val ELSEWHERE = "https://shop.other.test/next"

        /** 当前网页里的一张图。 */
        const val PICTURE = "https://img.brand.test/a.png"
        const val SITE = "https://www.brand.test"

        /** 加载时限 21 秒再多一点。 */
        const val LIMIT_MS = 21_500L
    }
}
