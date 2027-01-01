package com.couli.app.web

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.web.ExternalPageHarness.Companion.LOAD_FAILED
import com.couli.app.web.ExternalPageHarness.Companion.PLATFORM_PAGE
import com.couli.app.web.ExternalPageHarness.Companion.PRODUCT
import com.couli.app.web.ExternalPageHarness.Companion.RETRY
import com.couli.app.web.ExternalPageHarness.Companion.UNION_BLOCKED
import com.couli.app.web.ExternalPageHarness.Companion.UNRESOLVED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 网页打不开时整页只有错误说明和【重试】【关闭】（BR-TEXT-14 external_page.load_failed）：之前的提示收掉，不叠在上面，重试后也不再出来。 */
@RunWith(AndroidJUnit4::class)
@Config(
    application = Application::class,
    sdk = [36],
    shadows = [ExternalPageWire::class, ExternalPageIsolation::class, ClipboardReviewCipher0724::class],
)
class ExternalPageLoadFailureTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun theBlockedNoticeGivesWayToTheErrorPage() =
        page {
            tapLink(PLATFORM_PAGE)
            assertShown(UNION_BLOCKED)
            assertErrorPageAlone()
            assertRetryBringsNothingBack()
        }

    @Test
    fun theUnresolvedNoticeGivesWayToTheErrorPage() =
        page {
            tapLink(PRODUCT)
            assertTrue("前提：识别不了的提示", reached { count(UNRESOLVED) == 1 })
            assertErrorPageAlone()
            assertRetryBringsNothingBack()
        }

    @Test
    fun aRecognitionContinuesQuietlyBehindTheErrorPageAndOpensTheDetail() =
        page {
            val held = ExternalPageWire.results(CARD, held = true)
            ExternalPageWire.reply = held
            tapLink(PRODUCT)
            assertRequests(1)
            assertShown(ExternalPageHarness.LOADING)
            assertErrorPageAlone()
            held.release()
            assertTrue("用户点的商品照常打开", reached { details().size == 1 })
            reached { hitOutcomes().isNotEmpty() }
            assertEquals(listOf(listOf("taobao", "product", "main", "parse_ok")), hitOutcomes())
            assertEquals("没有重复识别", 1, requests().size)
        }

    @Test
    fun aRecognitionThatFailsBehindTheErrorPageAddsNoPrompt() =
        page {
            val held = ExternalPageWire.offline(held = true)
            ExternalPageWire.reply = held
            tapLink(PRODUCT)
            assertRequests(1)
            pageFailed()
            held.release()
            reached { hitOutcomes().isNotEmpty() }
            linger()
            assertEquals("这次识别照常记下", listOf(listOf("taobao", "product", "main", "parse_failed")), hitOutcomes())
            assertEquals(0, opened.size)
            assertAlone()
            assertRetryBringsNothingBack()
        }

    @Test
    fun aLimitMetBehindTheErrorPageAddsNoPrompt() =
        page {
            val held = ExternalPageWire.error(RATE_LIMITED, TOO_MANY, retryAfter = "30", held = true)
            ExternalPageWire.reply = held
            tapLink(PRODUCT)
            assertRequests(1)
            pageFailed()
            held.release()
            linger()
            assertAlone()
            assertRetryBringsNothingBack()
        }

    @Test
    fun noticesWorkAgainOnceThePageIsBack() =
        page {
            tapLink(PLATFORM_PAGE)
            pageFailed()
            press(RETRY)
            pageStarted()
            tapLink(PLATFORM_PAGE)
            assertShown(UNION_BLOCKED)
        }

    // ---------------------------------------------------------------- 装配

    private fun page(block: ExternalPageHarness.() -> Unit) =
        ExternalPageHarness(composeRule).use {
            it.open()
            it.block()
        }

    private fun ExternalPageHarness.assertErrorPageAlone() {
        pageFailed()
        assertAlone()
    }

    /** 整页错误在，上面没有提示，也没有识别中。 */
    private fun ExternalPageHarness.assertAlone() {
        assertShown(LOAD_FAILED)
        assertNoPrompt()
        assertEquals("不叠识别中", 0, count(ExternalPageHarness.LOADING))
        assertEquals(1, buttons(RETRY))
        assertEquals("只有错误页自己的【关闭】", 1, count(contentClose))
    }

    private fun ExternalPageHarness.assertRetryBringsNothingBack() {
        press(RETRY)
        assertNoPrompt()
        pageStarted()
        linger()
        assertEquals(0, count(LOAD_FAILED))
        assertNoPrompt()
        assertEquals(0, closes)
    }

    private companion object {
        const val RATE_LIMITED = 42901
        const val TOO_MANY = 429
        const val CARD = """{"hit":{"platform":"taobao","kind":"url","raw":"$PRODUCT"},"card":{"product_key":"tb:1","platform":"taobao"}}"""
    }
}
