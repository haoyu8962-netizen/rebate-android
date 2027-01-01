package com.couli.app.web

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.clipboard.RebatePage
import com.couli.app.web.ExternalPageHarness.Companion.PRODUCT
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 识别被限流（BR-TEXT-14 error.42901）时全 App 一起等：在第三方页触发的，搜索、首页查返利、粘贴也不能再发；到期一起恢复。 */
@RunWith(AndroidJUnit4::class)
@Config(
    application = Application::class,
    sdk = [36],
    shadows = [ExternalPageWire::class, ExternalPageIsolation::class, ClipboardReviewCipher0724::class],
)
class ExternalPageSharedLimitTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aLimitMetOnThePageAlsoStopsTheOtherEntries() =
        page {
            limited(seconds = "3")
            assertLimitedByTap()
            assertOthersWait()
            ExternalPageWire.reply = ExternalPageWire.results(CARD)
            waitOut(LIMIT_MS)
            assertEquals("到期粘贴入口恢复", false, graph.board.blocked.value)
            assertEquals("到期搜索框恢复", false, graph.board.searchSubmitCandidate(LINK)?.blocked)
            lookUpOnHome()
            assertRequests(2)
            assertEquals("到期后由首页发出", listOf("clipboard", "search"), scenes())
        }

    @Test
    fun withoutAGivenTimeEveryEntryWaitsTheDefaultFiveSeconds() =
        page {
            limited(seconds = null)
            assertLimitedByTap()
            waitOut(WITHIN_DEFAULT_MS)
            assertOthersWait()
            waitOut(REST_OF_DEFAULT_MS)
            assertEquals("到期恢复", false, graph.board.blocked.value)
            tapLink(PRODUCT)
            assertRequests(2)
        }

    @Test
    fun aLimitMetOnTheHomePageAlsoStopsThePage() =
        page {
            limited(seconds = "3")
            lookUpOnHome()
            assertRequests(1)
            assertTrue("前提：已限流", reached { graph.board.blocked.value })
            tapLink(PRODUCT)
            assertTrue("要说明操作太频繁", reached { count("error.42901") == 1 })
            assertEquals("等待期间不再识别", 1, requests().size)
            ExternalPageWire.reply = ExternalPageWire.results(CARD)
            waitOut(LIMIT_MS)
            tapLink(PRODUCT)
            assertRequests(2)
            assertTrue("到期后再点照常进详情", reached { details().size == 1 })
        }

    // ---------------------------------------------------------------- 装配

    private fun page(block: ExternalPageHarness.() -> Unit) =
        ExternalPageHarness(composeRule).use {
            it.open()
            it.block()
        }

    private fun limited(seconds: String?) {
        ExternalPageWire.reply = ExternalPageWire.error(RATE_LIMITED, TOO_MANY, retryAfter = seconds)
    }

    private fun ExternalPageHarness.assertLimitedByTap() {
        tapLink(PRODUCT)
        assertRequests(1)
        assertTrue("要说明操作太频繁", reached { count("error.42901") == 1 })
    }

    /** 粘贴置灰、搜索框不发、首页查返利不发。 */
    private fun ExternalPageHarness.assertOthersWait() {
        val before = requests().size
        assertEquals("粘贴入口置灰", true, graph.board.blocked.value)
        assertEquals("搜索框停止本次提交", true, graph.board.searchSubmitCandidate(LINK)?.blocked)
        lookUpOnHome()
        linger()
        assertEquals("首页查返利不发请求", before, requests().size)
    }

    private fun ExternalPageHarness.lookUpOnHome() {
        graph.board.rebateLookup.run {
            show(RebatePage.LOOKUP)
            edit(LINK)
            submit()
        }
    }

    private fun ExternalPageHarness.scenes() =
        requests().map {
            it.body
                .getValue("scene")
                .jsonPrimitive.content
        }

    private companion object {
        const val RATE_LIMITED = 42901
        const val TOO_MANY = 429
        const val LINK = "https://item.taobao.com/item.htm?id=1"
        const val CARD = """{"hit":{"platform":"taobao","kind":"url","raw":"$PRODUCT"},"card":{"product_key":"tb:1","platform":"taobao"}}"""

        /** 比下发的 3 秒稍长。 */
        const val LIMIT_MS = 3_300L

        /** 合起来比默认的 5 秒稍长。 */
        const val WITHIN_DEFAULT_MS = 1_500L
        const val REST_OF_DEFAULT_MS = 4_000L
    }
}
