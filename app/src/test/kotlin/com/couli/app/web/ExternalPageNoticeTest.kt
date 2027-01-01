package com.couli.app.web

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.web.ExternalPageHarness.Companion.GO_SEARCH
import com.couli.app.web.ExternalPageHarness.Companion.PLATFORM_PAGE
import com.couli.app.web.ExternalPageHarness.Companion.PRODUCT
import com.couli.app.web.ExternalPageHarness.Companion.UNION_BLOCKED
import com.couli.app.web.ExternalPageHarness.Companion.UNRESOLVED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 拦下平台页面的提示（BR-TEXT-14 表 C external_page.union_host_blocked）：按钮只有【去搜索】；内嵌框架被拦，同一页面只提示一次。 */
@RunWith(AndroidJUnit4::class)
@Config(
    application = Application::class,
    sdk = [36],
    shadows = [ExternalPageWire::class, ExternalPageIsolation::class, ClipboardReviewCipher0724::class],
)
class ExternalPageNoticeTest {
    @get:Rule
    val composeRule = createComposeRule()

    // ---------------------------------------------------------------- 按钮只有【去搜索】

    @Test
    fun aBlockedLinkOffersOnlySearch() =
        page {
            tapLink(PLATFORM_PAGE)
            assertOnlySearch()
        }

    @Test
    fun aBlockedFrameOffersOnlySearch() =
        page {
            loadFrame(PLATFORM_PAGE)
            assertOnlySearch()
            assertPageUntouched()
        }

    @Test
    fun aBlockedFirstAddressOffersOnlySearch() =
        ExternalPageHarness(composeRule).use {
            it.open(PLATFORM_PAGE, loaded = false)
            it.assertOnlySearch()
        }

    // ---------------------------------------------------------------- 内嵌框架：同一页面只提示一次

    @Test
    fun framesInTheSamePageAreAnnouncedOnce() =
        page {
            loadFrame(PLATFORM_PAGE)
            assertShown(UNION_BLOCKED)
            clearNotice()
            loadFrame(PLATFORM_PAGE)
            loadFrame(PRODUCT)
            linger()
            assertNoPrompt()
            assertEquals("框架里的商品不交识别", 1, requests().size)
            val frames = hitOutcomes().filter { it[2] == "subframe" }
            assertEquals(
                "每次拦下照旧上报",
                listOf("union_host", "union_host", "product").map { listOf("taobao", it, "subframe", "block") },
                frames,
            )
        }

    @Test
    fun anAddressChangeWithinThePageIsStillTheSamePage() =
        page {
            loadFrame(PLATFORM_PAGE)
            clearNotice()
            addressChanged("${ExternalPageHarness.BRAND}#more")
            addressChanged("https://www.brand.test/list")
            loadFrame(PLATFORM_PAGE)
            linger()
            assertNoPrompt()
        }

    @Test
    fun aNewPageAnnouncesItsBlockedFrameAgain() =
        page {
            loadFrame(PLATFORM_PAGE)
            clearNotice()
            pageStarted(NEXT)
            assertNoPrompt()
            loadFrame(PLATFORM_PAGE)
            assertShown(UNION_BLOCKED)
        }

    @Test
    fun linksTheUserTapsAreAnnouncedEveryTime() =
        page {
            tapLink(PLATFORM_PAGE)
            assertShown(UNION_BLOCKED)
            clearNotice()
            loadFrame(PLATFORM_PAGE)
            assertShown(UNION_BLOCKED)
            clearNotice()
            repeat(2) {
                tapLink(PLATFORM_PAGE)
                assertShown(UNION_BLOCKED)
                clearNotice()
            }
        }

    // ---------------------------------------------------------------- 什么时候收起

    @Test
    fun theNoticeGoesAwayWhenAnotherPageStarts() =
        page {
            tapLink(PLATFORM_PAGE)
            assertShown(UNION_BLOCKED)
            pageStarted(NEXT)
            assertNoPrompt()
        }

    @Test
    fun theNoticeGoesAwayWhenTheUserCarriesOnWithThePage() =
        page {
            tapLink(PLATFORM_PAGE)
            assertShown(UNION_BLOCKED)
            touchPage()
            assertNoPrompt()
            assertPageUntouched()
            assertEquals(0, opened.size)
        }

    // ---------------------------------------------------------------- 装配

    private fun page(block: ExternalPageHarness.() -> Unit) =
        ExternalPageHarness(composeRule).use {
            it.open()
            it.block()
        }

    private fun ExternalPageHarness.assertOnlySearch() {
        assertShown(UNION_BLOCKED)
        assertEquals("要有【去搜索】", 1, buttons(GO_SEARCH))
        assertEquals("除了标题栏，没有第二个【关闭】", 0, count(contentClose))
        press(GO_SEARCH)
        assertEquals(listOf("Search"), opened.map { it.first })
    }

    /** 网页没换，页面上的提示都收掉：换成「识别不了」那句再关掉它。 */
    private fun ExternalPageHarness.clearNotice() {
        tapLink(PRODUCT)
        assertTrue("识别不了要提示", reached { count(UNRESOLVED) == 1 })
        press(contentClose)
        assertNoPrompt()
    }

    private companion object {
        const val NEXT = "https://www.brand.test/news"
    }
}
