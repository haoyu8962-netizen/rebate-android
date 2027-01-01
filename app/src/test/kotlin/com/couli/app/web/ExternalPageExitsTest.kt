package com.couli.app.web

import android.app.Application
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText as textMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.web.ExternalPageHarness.Companion.CLOSE
import com.couli.app.web.ExternalPageHarness.Companion.GO_SEARCH
import com.couli.app.web.ExternalPageHarness.Companion.LOAD_FAILED
import com.couli.app.web.ExternalPageHarness.Companion.OPEN_IN_BROWSER
import com.couli.app.web.ExternalPageHarness.Companion.PLATFORM_PAGE
import com.couli.app.web.ExternalPageHarness.Companion.RETRY
import com.couli.app.web.ExternalPageHarness.Companion.UNION_BLOCKED
import com.couli.app.web.ExternalPageHarness.Companion.assertCancelled
import com.couli.feature.web.BACK_TAG
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 第三方页拦下平台页面后、页面打不开时，用户手里有哪些按钮（BR-TEXT-14 表 C external_page.*，03 §5.1）。 */
@RunWith(AndroidJUnit4::class)
@Config(
    application = Application::class,
    sdk = [36],
    shadows = [ExternalPageWire::class, ExternalPageIsolation::class, ClipboardReviewCipher0724::class],
)
class ExternalPageExitsTest {
    @get:Rule
    val composeRule = createComposeRule()

    // ---------------------------------------------------------------- 拦下平台页面

    @Test
    fun aBlockedPlatformPageExplainsAndOffersASeparateSearchButton() =
        page {
            assertCancelled(tapLink(PLATFORM_PAGE))
            assertShown(UNION_BLOCKED)
            assertEquals("说明只是说明，不是按钮", 0, buttons(UNION_BLOCKED))
            assertEquals("要有【去搜索】", 1, buttons(GO_SEARCH))
            assertPageUntouched()
            press(GO_SEARCH)
            assertEquals(listOf("Search"), opened.map { it.first })
            assertEquals("平台页面不交识别", 0, requests().size)
        }

    @Test
    fun aPlatformPageAsTheFirstAddressIsNeverLoaded() =
        blockedAtFirstAddress {
            assertShown(UNION_BLOCKED)
            assertNeverLoaded()
            assertEquals("不能交给浏览器", 0, count(OPEN_IN_BROWSER))
            assertEquals("不是加载失败", 0, count(LOAD_FAILED))
        }

    @Test
    fun aPlatformPageAsTheFirstAddressOffersSearch() =
        blockedAtFirstAddress {
            assertEquals("说明只是说明，不是按钮", 0, buttons(UNION_BLOCKED))
            assertEquals("要有【去搜索】", 1, buttons(GO_SEARCH))
            press(GO_SEARCH)
            assertEquals(listOf("Search"), opened.map { it.first })
        }

    @Test
    fun closingABlockedFirstAddressLeavesNoBlankPageBehind() =
        blockedAtFirstAddress {
            if (count(contentClose) > 0) press(contentClose) else press(textMatcher(text(CLOSE)) and hasClickAction())
            assertEquals("没有网页可留，关闭就是离开", 1, closes)
        }

    @Test
    fun goingBackFromABlockedFirstAddressLeavesTheContainer() =
        blockedAtFirstAddress {
            press(hasTestTag(BACK_TAG))
            assertEquals(1, closes)
        }

    // ---------------------------------------------------------------- 连不上

    @Test
    fun aPageThatCannotBeReachedHidesTheBrowserButton() =
        page {
            assertEquals("前提：正常打开时有这个按钮", 1, buttons(OPEN_IN_BROWSER))
            pageFailed()
            assertShown(LOAD_FAILED)
            assertEquals("连不上时没有【在浏览器打开】", 0, count(OPEN_IN_BROWSER))
        }

    @Test
    fun retryingReloadsThePageAndTheBrowserButtonComesBack() =
        page {
            pageFailed()
            assertEquals("连不上时没有【在浏览器打开】", 0, count(OPEN_IN_BROWSER))
            val reloads = shadowOf(webView()).reloadInvocations
            press(RETRY)
            assertEquals("重试要重新加载", reloads + 1, shadowOf(webView()).reloadInvocations)
            pageStarted()
            assertEquals(0, count(LOAD_FAILED))
            assertEquals(1, buttons(OPEN_IN_BROWSER))
            assertEquals(0, closes)
        }

    @Test
    fun theErrorPageHasItsOwnCloseButton() =
        page {
            pageFailed()
            assertEquals(1, buttons(RETRY))
            assertEquals("错误页要有【关闭】", 1, count(contentClose))
            press(contentClose)
            assertEquals(1, closes)
        }

    // ---------------------------------------------------------------- 装配

    private fun page(block: ExternalPageHarness.() -> Unit) =
        ExternalPageHarness(composeRule).use {
            it.open()
            it.block()
        }

    private fun blockedAtFirstAddress(block: ExternalPageHarness.() -> Unit) =
        ExternalPageHarness(composeRule).use {
            it.open(PLATFORM_PAGE, loaded = false)
            it.block()
        }

    private fun text(key: String): String = ExternalPageHarness.text(key)
}
