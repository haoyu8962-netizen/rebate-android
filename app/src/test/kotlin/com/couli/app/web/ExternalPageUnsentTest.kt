package com.couli.app.web

import android.app.Application
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText as textMatcher
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.clipboard.ClipboardReviewLogin0724Wire
import com.couli.app.web.ExternalPageHarness.Companion.PRODUCT
import com.couli.app.web.ExternalPageHarness.Companion.RETRY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 识别请求在本机就被拒绝、没有发出去（此刻的登录只能办注销）：当没发生，不提示、不算识别失败，之后还能再试。 */
@RunWith(AndroidJUnit4::class)
@Config(
    application = Application::class,
    sdk = [36],
    shadows = [ExternalPageWire::class, ExternalPageIsolation::class, ClipboardReviewCipher0724::class],
)
class ExternalPageUnsentTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aTapThatIsNeverSentSaysNothingAndTheNextOneWorks() =
        member {
            open()
            limitSession()
            tapLink(PRODUCT)
            assertDiscarded()
            assertPageUntouched()
            restoreSession()
            tapLink(PRODUCT)
            assertRequests(1)
            assertTrue("恢复后再点照常进详情", reached { details().size == 1 })
        }

    @Test
    fun aFirstAddressThatIsNeverSentCanBeRetried() =
        member {
            limitSession()
            open(PRODUCT, loaded = false)
            assertRetryOffered()
            restoreSession()
            press(RETRY)
            assertRequests(1)
            assertTrue("重试成功要进商品详情", reached { details().size == 1 })
            assertNeverLoaded()
        }

    @Test
    fun aFirstAddressThatIsNeverSentCanBeClosed() =
        member {
            limitSession()
            open(PRODUCT, loaded = false)
            assertRetryOffered()
            press(contentClose)
            assertEquals(1, closes)
        }

    // ---------------------------------------------------------------- 装配

    private fun member(block: ExternalPageHarness.() -> Unit) =
        ExternalPageHarness(composeRule).use {
            val row = """{"hit":{"platform":"taobao","kind":"url","raw":"$PRODUCT"},"card":{"product_key":"tb:1","platform":"taobao"}}"""
            ExternalPageWire.reply = ExternalPageWire.results(row)
            it.loginAs(ClipboardReviewLogin0724Wire.PHONE_A)
            it.block()
        }

    private fun ExternalPageHarness.assertRetryOffered() {
        linger()
        assertEquals("没有发出识别请求", 0, requests().size)
        assertEquals("不停在识别中", 0, count(ExternalPageHarness.LOADING))
        assertEquals("【重试】可点", 1, count(textMatcher(ExternalPageHarness.text(RETRY)) and hasClickAction() and isEnabled()))
        assertEquals("不记成识别过", emptyList<List<String>>(), hitOutcomes())
        assertEquals(0, opened.size)
    }

    /** 还是同一个人、同一次登录，只是令牌换成只能办注销的。 */
    private fun ExternalPageHarness.limitSession() = renew("deletion_only")

    private fun ExternalPageHarness.restoreSession() = renew("full")

    private fun ExternalPageHarness.renew(scope: String) {
        val epoch = graph.tokens.loginEpoch
        assertTrue(graph.tokens.replaceIf(graph.tokens.generation, "sample-access-$scope", "sample-refresh-$scope", scope))
        assertEquals("前提：没有换人", epoch, graph.tokens.loginEpoch)
    }
}
