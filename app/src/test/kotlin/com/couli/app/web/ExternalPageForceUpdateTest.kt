package com.couli.app.web

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.web.ExternalPageHarness.Companion.PRODUCT
import com.couli.app.web.ExternalPageHarness.Companion.RETRY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 第三方页识别商品时服务端说版本过低（10405）：直接进强制更新，不提示，也不算识别失败（03 §4.2）；其中一条被限流则提示并等待（BR-TEXT-14）。 */
@RunWith(AndroidJUnit4::class)
@Config(
    application = Application::class,
    sdk = [36],
    shadows = [ExternalPageWire::class, ExternalPageIsolation::class, ClipboardReviewCipher0724::class],
)
class ExternalPageForceUpdateTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var updates = 0

    // ---------------------------------------------------------------- 版本过低

    @Test
    fun aProductNeedingANewerVersionGoesToTheUpdate() =
        page {
            ExternalPageWire.reply = ExternalPageWire.results(failed(TOO_OLD))
            tapLink(PRODUCT)
            assertOnlyUpdate()
        }

    @Test
    fun oneOfSeveralResultsNeedingANewerVersionGoesToTheUpdate() =
        page {
            ExternalPageWire.reply = ExternalPageWire.results("$CARD,${failed(RATE_LIMITED)},${failed(TOO_OLD)}")
            tapLink(PRODUCT)
            assertOnlyUpdate()
        }

    @Test
    fun aRefusalOfTheWholeRequestGoesToTheUpdate() =
        page {
            ExternalPageWire.reply = ExternalPageWire.error(TOO_OLD, FORBIDDEN)
            tapLink(PRODUCT)
            assertOnlyUpdate()
        }

    @Test
    fun aFirstAddressNeedingANewerVersionGoesToTheUpdateAndCanStillBeLeft() =
        harness {
            ExternalPageWire.reply = ExternalPageWire.results(failed(TOO_OLD))
            open(PRODUCT, loaded = false)
            assertUpdateAsked()
            assertEquals("不停在识别中", 0, count(ExternalPageHarness.LOADING))
            assertEquals("还能重试", 1, buttons(RETRY))
            press(contentClose)
            assertEquals("还能关闭", 1, closes)
        }

    @Test
    fun aLateAnswerAfterLeavingDoesNotInterruptWithTheUpdate() =
        page {
            val held = ExternalPageWire.results(failed(TOO_OLD), held = true)
            ExternalPageWire.reply = held
            tapLink(PRODUCT)
            assertRequests(1)
            cover()
            held.release()
            linger()
            assertEquals(0, updates)
        }

    // ---------------------------------------------------------------- 其中一条被限流

    @Test
    fun aRateLimitedResultAmongSeveralStartsTheWait() =
        page {
            ExternalPageWire.reply = ExternalPageWire.results("$CARD,${failed(RATE_LIMITED)}")
            tapLink(PRODUCT)
            assertRequests(1)
            assertTrue("要说明操作太频繁", reached { count("error.42901") == 1 })
            assertTrue("其他识别入口一起等", graph.board.blocked.value)
            assertEquals(0, opened.size)
            tapLink(ExternalPageHarness.OTHER_PRODUCT)
            linger()
            assertEquals("等待期间不再识别", 1, requests().size)
            assertPageUntouched()
        }

    // ---------------------------------------------------------------- 装配

    private fun harness(block: ExternalPageHarness.() -> Unit) =
        ExternalPageHarness(composeRule).use {
            it.graph.board.onForceUpdate = { updates += 1 }
            it.block()
        }

    private fun page(block: ExternalPageHarness.() -> Unit) =
        harness {
            open()
            block()
        }

    private fun ExternalPageHarness.assertOnlyUpdate() {
        assertUpdateAsked()
        assertNoPrompt()
        assertEquals("不停在识别中", 0, count(ExternalPageHarness.LOADING))
        assertPageUntouched()
    }

    private fun ExternalPageHarness.assertUpdateAsked() {
        assertRequests(1)
        reached { updates > 0 }
        linger()
        assertEquals("进强制更新", 1, updates)
        assertEquals("不打开任何页面", 0, opened.size)
        assertEquals("不记成识别过", emptyList<List<String>>(), hitOutcomes())
    }

    private fun failed(code: Int) = """{"hit":$HIT,"error_code":$code}"""

    private companion object {
        const val TOO_OLD = 10405
        const val FORBIDDEN = 403
        const val RATE_LIMITED = 42901
        const val HIT = """{"platform":"taobao","kind":"url","raw":"$PRODUCT"}"""
        const val CARD = """{"hit":$HIT,"card":{"product_key":"tb:1","platform":"taobao"}}"""
    }
}
