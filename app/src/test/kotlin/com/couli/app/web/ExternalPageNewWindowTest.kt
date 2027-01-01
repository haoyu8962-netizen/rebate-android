package com.couli.app.web

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.web.ExternalPageHarness.Companion.BRAND
import com.couli.app.web.ExternalPageHarness.Companion.GO_SEARCH
import com.couli.app.web.ExternalPageHarness.Companion.PLATFORM_PAGE
import com.couli.app.web.ExternalPageHarness.Companion.PRODUCT
import com.couli.app.web.ExternalPageHarness.Companion.UNION_BLOCKED
import com.couli.app.web.ExternalPageHarness.Companion.UNRESOLVED
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 网页里 target=_blank 的平台链接（BR-ATTR-29 ②）：不开新窗口；商品交识别进原生详情，其他平台页面拦下。 */
@RunWith(AndroidJUnit4::class)
@Config(
    application = Application::class,
    sdk = [36],
    shadows = [ExternalPageWire::class, ExternalPageIsolation::class, ClipboardReviewCipher0724::class],
)
class ExternalPageNewWindowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aProductLinkOpensTheNativeDetail() =
        page {
            val row = """{"hit":{"platform":"taobao","kind":"url","raw":"$PRODUCT"},"card":{"product_key":"tb:1","platform":"taobao"}}"""
            ExternalPageWire.reply = ExternalPageWire.results(row)
            tapNewWindowLink("$PRODUCT#sku")
            assertRequests(1)
            val sent = requests().single().body
            assertEquals("只交去掉片段的网址", PRODUCT, sent.getValue("text").jsonPrimitive.content)
            assertTrue("识别成功要进商品详情", reached { details().size == 1 })
            val detail = details().single()
            assertEquals("tb:1", detail.getValue("product_key").jsonPrimitive.content)
            assertPageUntouched()
            assertNoPrompt()
            reached { hitOutcomes().isNotEmpty() }
            assertEquals(listOf(listOf("taobao", "product", "new_window", "parse_ok")), hitOutcomes())
        }

    @Test
    fun aProductThatCannotBeRecognizedStaysOnThePage() =
        page {
            tapNewWindowLink(PRODUCT)
            assertRequests(1)
            assertTrue("识别不了要提示", reached { count(UNRESOLVED) == 1 })
            assertEquals(0, opened.size)
            assertPageUntouched()
        }

    @Test
    fun anotherPlatformPageIsBlocked() =
        page {
            tapNewWindowLink(PLATFORM_PAGE)
            linger()
            assertShown(UNION_BLOCKED)
            assertEquals("要有【去搜索】", 1, buttons(GO_SEARCH))
            assertEquals("不交识别", 0, requests().size)
            assertPageUntouched()
        }

    @Test
    fun anyOtherLinkLoadsInTheSamePage() =
        page {
            tapNewWindowLink(NEXT)
            settle()
            assertEquals("在当前容器里打开", NEXT, shadowOf(webView()).lastLoadedUrl)
            assertNoPrompt()
        }

    private fun page(block: ExternalPageHarness.() -> Unit) =
        ExternalPageHarness(composeRule).use {
            it.open(BRAND)
            it.block()
        }

    private companion object {
        const val NEXT = "https://www.brand.test/news"
    }
}
