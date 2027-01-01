package com.couli.app.web

import android.app.Application
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText as textMatcher
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.clipboard.RebatePage
import com.couli.app.web.ExternalPageHarness.Companion.PRODUCT
import com.couli.app.web.ExternalPageHarness.Companion.RETRY
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 第一个地址就是商品、识别被限流（BR-TEXT-14 error.42901）：禁用期内整页的【重试】置灰，到期自动恢复。 */
@RunWith(AndroidJUnit4::class)
@Config(
    application = Application::class,
    sdk = [36],
    shadows = [ExternalPageWire::class, ExternalPageIsolation::class, ClipboardReviewCipher0724::class],
)
class ExternalPageRetryLimitTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val disabledRetry = textMatcher(ExternalPageHarness.text(RETRY)) and isNotEnabled()
    private val enabledRetry = textMatcher(ExternalPageHarness.text(RETRY)) and hasClickAction() and isEnabled()

    @Test
    fun retryIsDisabledForTheGivenTimeAndThenComesBack() =
        harness {
            limited(seconds = "3")
            open(PRODUCT, loaded = false)
            assertRetryDisabled()
            press(textMatcher(ExternalPageHarness.text(RETRY)))
            linger()
            assertEquals("禁用期内不再识别", 1, requests().size)
            val row = """{"hit":{"platform":"taobao","kind":"url","raw":"$PRODUCT"},"card":{"product_key":"tb:1","platform":"taobao"}}"""
            ExternalPageWire.reply = ExternalPageWire.results(row)
            waitOut(LIMIT_MS)
            assertEquals("到期自动恢复可点", 1, count(enabledRetry))
            assertEquals("到期不自己重试", 1, requests().size)
            press(RETRY)
            assertRequests(2)
            assertTrue("重试成功要进商品详情", reached { details().size == 1 })
            assertNeverLoaded()
        }

    @Test
    fun retryIsDisabledEvenWithoutAGivenTime() =
        harness {
            limited(seconds = null)
            open(PRODUCT, loaded = false)
            assertRetryDisabled()
        }

    @Test
    fun openingThePageAgainWithinTheWaitKeepsRetryDisabled() =
        harness {
            limited(seconds = "60")
            openInShell(PRODUCT, loaded = false)
            assertRequests(1)
            popTop()
            settle()
            reopenInShell(PRODUCT, loaded = false)
            linger()
            assertEquals("禁用期内不再识别", 1, requests().size)
            assertRetryDisabled()
        }

    @Test
    fun retryFollowsTheWaitStartedByAnotherEntryOfTheApp() =
        harness {
            open(PRODUCT, loaded = false)
            assertTrue("识别不了，可以重试", reached { count(enabledRetry) == 1 })
            limited(seconds = "3")
            graph.board.rebateLookup.run {
                show(RebatePage.LOOKUP)
                edit("https://item.taobao.com/item.htm?id=1")
                submit()
            }
            assertTrue("首页查返利被限流，这里的【重试】一起置灰", reached { count(disabledRetry) == 1 })
            waitOut(LIMIT_MS)
            assertEquals("到期自动恢复可点", 1, count(enabledRetry))
            val scenes = requests().map { it.body.getValue("scene").jsonPrimitive }
            assertEquals("这一页没有再识别", listOf("clipboard", "search"), scenes.map { it.content })
        }

    private fun harness(block: ExternalPageHarness.() -> Unit) = ExternalPageHarness(composeRule).use(block)

    private fun limited(seconds: String?) {
        ExternalPageWire.reply = ExternalPageWire.error(RATE_LIMITED, TOO_MANY, retryAfter = seconds)
    }

    private fun ExternalPageHarness.assertRetryDisabled() {
        assertRequests(1)
        assertTrue("要说明操作太频繁", reached { count("error.42901") == 1 })
        assertEquals("【重试】置灰", 1, count(disabledRetry))
    }

    private companion object {
        const val RATE_LIMITED = 42901
        const val TOO_MANY = 429

        /** 比下发的 3 秒稍长。 */
        const val LIMIT_MS = 3_300L
    }
}
