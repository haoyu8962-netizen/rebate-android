package com.couli.app.web

import android.app.Application
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText as textMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.clipboard.ClipboardReviewLogin0724Wire
import com.couli.app.web.ExternalPageHarness.Companion.PRODUCT
import com.couli.app.web.ExternalPageHarness.Companion.UNION_BLOCKED
import com.couli.app.web.ExternalPageHarness.Companion.UNRESOLVED
import com.couli.app.web.ExternalPageHarness.Companion.assertCancelled
import com.couli.feature.web.CLOSE_TAG
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 第三方页里点到平台商品（BR-ATTR-29 细则 ②(a)）：先交服务端识别，识别成功才进原生详情，识别不了留在原页面。 */
@RunWith(AndroidJUnit4::class)
@Config(
    application = Application::class,
    sdk = [36],
    shadows = [ExternalPageWire::class, ExternalPageIsolation::class, ClipboardReviewCipher0724::class],
)
@Suppress("TooManyFunctions") // 识别的每种结局与每种作废各一条
class ExternalPageProductLinkTest {
    @get:Rule
    val composeRule = createComposeRule()

    // ---------------------------------------------------------------- 识别成功

    @Test
    fun aRecognizedProductOpensTheNativeDetailOverThePageAndTheUserComesBackToIt() =
        page {
            ExternalPageWire.reply = ExternalPageWire.results(row(CARD))
            val before = webView()
            assertCancelled(tapLink("$PRODUCT#sku"))
            assertRequests(1)
            assertEquals(
                "只交去掉片段的网址和来源，不拼归属参数",
                json("""{"text":"$PRODUCT","scene":"clipboard"}"""),
                requests().single().body,
            )
            assertTrue("识别成功要进商品详情", reached { details().isNotEmpty() })
            assertEquals(
                "商品编号等只用服务端给的",
                listOf(json("""{"platform":"taobao","product_key":"tb:external","item_ref":"v1.ref.sig"}""")),
                details(),
            )
            assertPageUntouched()
            cover()
            uncover()
            linger()
            assertSame("返回后还是原来的网页", before, webView())
            assertPageUntouched()
            assertNoPrompt()
            assertEquals("返回后不再自己打开", 1, opened.size)
        }

    @Test
    fun aCardWithoutAnItemRefStillOpensWithoutInventingOne() =
        page {
            ExternalPageWire.reply = ExternalPageWire.results(row("""{"product_key":"tb:external","platform":"taobao"}"""))
            tapLink(PRODUCT)
            assertTrue("识别成功要进商品详情", reached { details().isNotEmpty() })
            assertEquals(listOf(json("""{"platform":"taobao","product_key":"tb:external"}""")), details())
        }

    @Test
    fun aProductAsTheFirstAddressIsRecognizedAndNeverLoaded() =
        harness {
            ExternalPageWire.reply = ExternalPageWire.results(row(CARD))
            open(PRODUCT, loaded = false)
            assertRequests(1)
            assertTrue("识别成功要进商品详情", reached { details().isNotEmpty() })
            assertNeverLoaded()
        }

    @Test
    fun aMemberIsRecognizedAsThatMemberAndAGuestAnonymously() =
        page {
            ExternalPageWire.reply = ExternalPageWire.error(UNRECOGNIZED, UNPROCESSABLE)
            tapLink(PRODUCT)
            assertRequests(1)
            assertNull("游客不带令牌", requests().single().authorization)
            assertTrue(reached { count(UNRESOLVED) == 1 })
            loginAs(ClipboardReviewLogin0724Wire.PHONE_A)
            tapLink(PRODUCT)
            assertRequests(2)
            assertEquals("Bearer sample-access-account-A", requests().last().authorization)
        }

    // ---------------------------------------------------------------- 不重复请求

    @Test
    fun theSameLinkIsNotSentAgainUntilThatRecognitionFinishes() =
        page {
            val held = ExternalPageWire.error(UNRECOGNIZED, UNPROCESSABLE, held = true)
            ExternalPageWire.reply = held
            tapLink(PRODUCT)
            assertRequests(1)
            assertNoPrompt()
            assertCancelled(tapLink(PRODUCT))
            assertCancelled(tapLink("$PRODUCT#again"))
            linger()
            assertRequests(1)
            held.release()
            assertTrue("识别不了要提示", reached { count(UNRESOLVED) == 1 })
            ExternalPageWire.reply = ExternalPageWire.results(row(CARD))
            tapLink(PRODUCT)
            assertRequests(2)
            assertTrue("完成之后可以再试", reached { details().size == 1 })
            assertNoPrompt()
        }

    @Test
    fun aRateLimitedLinkIsNotSentAgainWhileWaiting() =
        page {
            ExternalPageWire.reply = ExternalPageWire.error(RATE_LIMITED, TOO_MANY, retryAfter = "30")
            tapLink(PRODUCT)
            assertRequests(1)
            assertStaysWithPrompt("error.42901", UNRESOLVED)
            tapLink(PRODUCT)
            linger()
            assertRequests(1)
            assertPageUntouched()
        }

    // ---------------------------------------------------------------- 识别不了、断网

    @Test
    fun aLinkTheServerCannotRecognizeStaysOnThePageAndSaysSo() =
        page {
            ExternalPageWire.reply = ExternalPageWire.error(UNRECOGNIZED, UNPROCESSABLE)
            assertCancelled(tapLink(PRODUCT))
            assertRequests(1)
            assertStaysWithPrompt(UNRESOLVED)
        }

    @Test
    fun anUnrecognizedRowInASuccessfulReplyIsTheSame() =
        page {
            ExternalPageWire.reply = ExternalPageWire.results(errorRow(UNRECOGNIZED))
            tapLink(PRODUCT)
            assertRequests(1)
            assertStaysWithPrompt(UNRESOLVED)
        }

    @Test
    fun anUnsupportedLinkUsesTheSamePrompt() = assertUnusable(errorRow(UNSUPPORTED))

    @Test
    fun aDelistedProductUsesTheSamePrompt() = assertUnusable(errorRow(OFF_SHELF))

    @Test
    fun aServerFaultUsesTheSamePrompt() =
        page {
            ExternalPageWire.reply = ExternalPageWire.error(SERVER_FAULT, INTERNAL)
            tapLink(PRODUCT)
            assertRequests(1)
            assertStaysWithPrompt(UNRESOLVED)
        }

    @Test
    fun aCardWithoutAProductKeyDoesNotOpenADetail() = assertUnusable(row("""{"platform":"taobao","item_ref":"v1.ref.sig"}"""))

    @Test
    fun aCardWithoutAPlatformDoesNotOpenADetail() = assertUnusable(row("""{"product_key":"tb:external"}"""))

    @Test
    fun aCardOfAnUnknownPlatformDoesNotOpenADetail() = assertUnusable(row("""{"product_key":"xx:external","platform":"brand_new_mall"}"""))

    @Test
    fun severalProductsForOneLinkAreNotGuessedBetween() =
        assertUnusable(row(CARD) + "," + row("""{"product_key":"tb:another","platform":"taobao"}"""))

    @Test
    fun aBrokenConnectionStaysOnThePageAndTheNextTapTriesAgain() =
        page {
            assertCancelled(tapLink(PRODUCT))
            assertRequests(1)
            assertStaysWithPrompt(UNRESOLVED, "error.50001", "net.unavailable", "state.timeout")
            ExternalPageWire.reply = ExternalPageWire.results(row(CARD))
            tapLink(PRODUCT)
            assertRequests(2)
            assertTrue("网络恢复后再点就能进详情", reached { details().size == 1 })
            assertNoPrompt()
        }

    // ---------------------------------------------------------------- 识别中作废

    @Test
    fun closingThePageDropsTheLateResult() =
        whileRecognizing { held ->
            press(hasTestTag(CLOSE_TAG))
            assertEquals(1, closes)
            held.release()
            linger()
            assertEquals("页面已关，不再打开详情", 0, opened.size)
        }

    @Test
    fun coveringThePageDropsTheLateResult() =
        whileRecognizing { held ->
            cover()
            held.release()
            linger()
            assertEquals("已经在别的页面，不再打开详情", 0, opened.size)
            uncover()
            linger()
            assertEquals("回来也不补开", 0, opened.size)
            assertNoPrompt()
        }

    @Test
    fun switchingTheAccountDropsTheOldResultAndTheNewAccountCanAskAgain() =
        whileRecognizing(ClipboardReviewLogin0724Wire.PHONE_A) { held ->
            loginAs(ClipboardReviewLogin0724Wire.PHONE_B)
            held.release()
            linger()
            assertEquals("上一个账号的结果不打开详情", 0, opened.size)
            assertNoPrompt()
            ExternalPageWire.reply = ExternalPageWire.results(row(CARD))
            tapLink(PRODUCT)
            assertRequests(2)
            assertEquals("Bearer sample-access-account-B", requests().last().authorization)
            assertTrue(reached { details().size == 1 })
        }

    @Test
    fun aFailureArrivingAfterLoggingOutSaysNothing() =
        whileRecognizing(
            ClipboardReviewLogin0724Wire.PHONE_A,
            ExternalPageWire.error(UNRECOGNIZED, UNPROCESSABLE, held = true),
        ) { held ->
            graph.logout()
            held.release()
            linger()
            assertEquals(0, opened.size)
            assertNoPrompt()
        }

    @Test
    fun withdrawingConsentDropsTheLateResult() =
        whileRecognizing { held ->
            withdrawConsent()
            held.release()
            linger()
            assertEquals("撤回同意后不再打开详情", 0, opened.size)
            assertNoPrompt()
        }

    // ---------------------------------------------------------------- 不能识别时只拦下

    @Test
    fun basicModeNeverAsksTheServerAndOffersSearch() =
        page(prepare = { withdrawConsent() }) {
            ExternalPageWire.reply = ExternalPageWire.results(row(CARD))
            assertCancelled(tapLink(PRODUCT))
            assertBlockedWithSearch()
        }

    @Test
    fun aProductAsTheFirstAddressInBasicModeIsOnlyBlocked() =
        harness {
            withdrawConsent()
            ExternalPageWire.reply = ExternalPageWire.results(row(CARD))
            open(PRODUCT, loaded = false)
            assertNeverLoaded()
            assertBlockedWithSearch()
        }

    @Test
    fun withRecognitionSwitchedOffProductsAreOnlyBlocked() =
        page(productIntercept = false) {
            ExternalPageWire.reply = ExternalPageWire.results(row(CARD))
            assertCancelled(tapLink(PRODUCT))
            assertBlockedWithSearch()
        }

    // ---------------------------------------------------------------- 上报

    @Test
    fun aRecognizedProductIsReportedAsParsed() =
        page {
            ExternalPageWire.reply = ExternalPageWire.results(row(CARD))
            tapLink(PRODUCT)
            assertRequests(1)
            reached { hitOutcomes().isNotEmpty() }
            assertEquals(listOf(listOf("taobao", "product", "main", "parse_ok")), hitOutcomes())
        }

    @Test
    fun anUnrecognizedProductIsReportedAsFailed() =
        page {
            ExternalPageWire.reply = ExternalPageWire.error(UNRECOGNIZED, UNPROCESSABLE)
            tapLink(PRODUCT)
            assertRequests(1)
            reached { hitOutcomes().isNotEmpty() }
            assertEquals(listOf(listOf("taobao", "product", "main", "parse_failed")), hitOutcomes())
        }

    @Test
    fun anAbandonedRecognitionIsNotReportedAsFailed() =
        whileRecognizing(reply = ExternalPageWire.error(UNRECOGNIZED, UNPROCESSABLE, held = true)) { held ->
            cover()
            held.release()
            linger()
            assertEquals("识别作废，不记结果", emptyList<List<String>>(), hitOutcomes())
        }

    @Test
    fun aReplacedRecognitionIsNotReportedAsFailed() =
        whileRecognizing(reply = ExternalPageWire.error(UNRECOGNIZED, UNPROCESSABLE, held = true)) { held ->
            ExternalPageWire.reply = ExternalPageWire.results(row(CARD))
            tapLink(ExternalPageHarness.OTHER_PRODUCT)
            assertRequests(2)
            assertTrue(reached { details().size == 1 })
            held.release()
            linger()
            assertEquals("只记后一次", listOf(listOf("taobao", "product", "main", "parse_ok")), hitOutcomes())
        }

    // ---------------------------------------------------------------- 装配

    private fun harness(
        productIntercept: Boolean = true,
        block: ExternalPageHarness.() -> Unit,
    ) = ExternalPageHarness(composeRule, productIntercept).use(block)

    /** 已经打开一个品牌页。 */
    private fun page(
        productIntercept: Boolean = true,
        prepare: ExternalPageHarness.() -> Unit = {},
        block: ExternalPageHarness.() -> Unit,
    ) = harness(productIntercept) {
        prepare()
        open()
        block()
    }

    /** 点了商品、识别请求已经发出、结果还没回来。 */
    private fun whileRecognizing(
        account: String? = null,
        reply: ExternalPageWire.Reply = ExternalPageWire.results(row(CARD), held = true),
        block: ExternalPageHarness.(ExternalPageWire.Reply) -> Unit,
    ) = page(prepare = { account?.let(::loginAs) }) {
        ExternalPageWire.reply = reply
        tapLink(PRODUCT)
        assertRequests(1)
        try {
            block(reply)
        } finally {
            reply.release()
        }
    }

    private fun assertUnusable(row: String) =
        page {
            ExternalPageWire.reply = ExternalPageWire.results(row)
            tapLink(PRODUCT)
            assertRequests(1)
            assertStaysWithPrompt(UNRESOLVED)
        }

    /** 留在原页面，并给出 [keys] 里的一句。 */
    private fun ExternalPageHarness.assertStaysWithPrompt(vararg keys: String) {
        val texts = keys.map { ExternalPageHarness.text(it).substringBefore('（') }
        val prompted = { texts.any { count(textMatcher(it, substring = true)) > 0 } }
        assertTrue("要有提示：$texts", reached(prompted))
        assertEquals("不打开任何页面", 0, opened.size)
        assertPageUntouched()
    }

    private fun ExternalPageHarness.assertBlockedWithSearch() {
        linger()
        assertEquals("不发识别请求", 0, requests().size)
        assertShown(UNION_BLOCKED)
        assertEquals("要有【去搜索】", 1, buttons(ExternalPageHarness.GO_SEARCH))
        press(ExternalPageHarness.GO_SEARCH)
        assertEquals(listOf("Search"), opened.map { it.first })
    }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun row(card: String) = """{"hit":$HIT,"card":$card}"""

    private fun errorRow(code: Int) = """{"hit":$HIT,"error_code":$code}"""

    private companion object {
        const val UNRECOGNIZED = 30132
        const val UNSUPPORTED = 30131
        const val OFF_SHELF = 30141
        const val SERVER_FAULT = 50001
        const val INTERNAL = 500
        const val RATE_LIMITED = 42901
        const val UNPROCESSABLE = 422
        const val TOO_MANY = 429
        const val HIT = """{"platform":"taobao","kind":"url","raw":"$PRODUCT"}"""
        const val CARD =
            """{"product_key":"tb:external","item_ref":"v1.ref.sig","platform":"taobao","title":"示例商品","price_fen":3990,""" +
                """"final_price_fen":2990,"coupon_fen":1000,"rebate_min_fen":269,"rebate_max_fen":269,"rebate_basis":"normal",""" +
                """"link_id":"0199a3b4-5c6d-7e8f-9a0b-1c2d3e4f5a70","availability":"ok"}"""
    }
}
