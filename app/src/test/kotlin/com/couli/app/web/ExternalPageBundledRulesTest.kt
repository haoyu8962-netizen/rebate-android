package com.couli.app.web

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.web.ExternalPageHarness.Companion.BRAND
import com.couli.app.web.ExternalPageHarness.Companion.GO_SEARCH
import com.couli.app.web.ExternalPageHarness.Companion.OPEN_IN_BROWSER
import com.couli.app.web.ExternalPageHarness.Companion.UNION_BLOCKED
import com.couli.app.web.ExternalPageHarness.Companion.assertCancelled
import com.couli.core.clientcore.BundledConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 从没拿到过链接规则表的用户打开第三方页（BR-ATTR-29 细则「平台链接形态表」）：普通网页打得开，平台的链接照样交识别或拦下。 */
@RunWith(AndroidJUnit4::class)
@Config(
    application = Application::class,
    sdk = [36],
    shadows = [ExternalPageWire::class, ExternalPageIsolation::class, ClipboardReviewCipher0724::class],
)
class ExternalPageBundledRulesTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun anOrdinaryPageOpensAndCanGoToTheBrowser() =
        page {
            assertNoPrompt()
            assertEquals("普通网页可以交给浏览器", 1, count(OPEN_IN_BROWSER))
        }

    @Test
    fun aProductLinkOnThePageOpensTheNativeDetail() =
        page {
            ExternalPageWire.reply = ExternalPageWire.results(row(TAOBAO))
            assertCancelled(tapLink(TAOBAO))
            assertRequests(1)
            assertEquals(
                TAOBAO,
                requests()
                    .single()
                    .body
                    .getValue("text")
                    .jsonPrimitive.content,
            )
            assertTrue("识别成功要进商品详情", reached { details().isNotEmpty() })
            assertPageUntouched()
        }

    @Test
    fun anotherPlatformPageIsBlockedWithSearchAsTheOnlyWayOut() =
        page {
            assertCancelled(tapLink("https://cart.jd.com/"))
            assertShown(UNION_BLOCKED)
            assertEquals("要有【去搜索】", 1, buttons(GO_SEARCH))
            assertPageUntouched()
            assertEquals("平台页面不交识别", 0, requests().size)
        }

    @Test
    fun aProductAsTheFirstAddressIsRecognizedAndNeverLoaded() =
        harness {
            ExternalPageWire.reply = ExternalPageWire.results(row(TAOBAO))
            open(TAOBAO, loaded = false)
            assertRequests(1)
            assertTrue("识别成功要进商品详情", reached { details().isNotEmpty() })
            assertNeverLoaded()
        }

    /** 粘贴、搜索框的识别不因为规则表来自包里还是下发而不同。 */
    @Test
    fun pastingGivesTheSameResultWithTheBundledTableAndWithTheSameTableDelivered() {
        val table =
            Json
                .parseToJsonElement(BundledConfig.dataJson)
                .jsonObject
                .getValue("link_patterns")
                .toString()
        val bundled = recognized(null)
        assertEquals("认得出的是平台商品与分享链接", PASTED, bundled.mapValues { it.value != null })
        assertEquals(bundled, recognized(table))
    }

    /** 每段文字要上传去识别的内容；不当商品识别的为 null。 */
    private fun recognized(linkPatterns: String?): Map<String, String?> =
        ExternalPageHarness(composeRule, linkPatterns = linkPatterns).use { app ->
            PASTED.mapValues { (text, _) ->
                app.graph.board
                    .searchSubmitCandidate(text)
                    ?.upload
            }
        }

    private fun harness(block: ExternalPageHarness.() -> Unit) = ExternalPageHarness(composeRule, linkPatterns = null).use(block)

    /** 第三方页里已经开着 [BRAND]。 */
    private fun page(block: ExternalPageHarness.() -> Unit) =
        harness {
            open(loaded = false)
            assertEquals("普通网页要打得开", listOf(BRAND), webViews().map { shadowOf(it).lastLoadedUrl })
            pageStarted()
            block()
        }

    private fun row(raw: String): String = """{"hit":${hit(raw)},"card":{"product_key":"tb:1","platform":"taobao"}}"""

    private fun hit(raw: String): JsonObject = Json.parseToJsonElement("""{"platform":"taobao","kind":"url","raw":"$raw"}""").jsonObject

    private companion object {
        const val TAOBAO = "https://item.taobao.com/item.htm?id=1"

        /** 粘贴的文字 → 是不是平台商品。 */
        val PASTED =
            mapOf(
                TAOBAO to true,
                "https://detail.tmall.com/item.htm?id=1" to true,
                "https://m.tb.cn/h.abc123" to true,
                "https://item.jd.com/100012043978.html" to true,
                "https://mobile.yangkeduo.com/goods.html?goods_id=1" to true,
                "https://www.example.com/item.htm?id=1" to false,
            )
    }
}
