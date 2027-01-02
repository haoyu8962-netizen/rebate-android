package com.couli.core.clipboard

import com.couli.core.clipboard.ParseNoticeAction.RETRY
import com.couli.core.clipboard.ParseNoticeAction.SEARCH_BY_NAME
import com.couli.core.clipboard.ParseNoticeAction.SEARCH_SIMILAR
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 一条识别结果说哪句话、给哪个按钮（BR-PRICE-08 细则「无返利不出卡」、BR-TEXT-14 表 A 与表 C）。 */
class ParseNoticeTest {
    private fun said(subject: ParseSubject) = checkNotNull(ParseNotices.of(subject)).let { it.textKey to it.action }

    private val card = JsonObject(mapOf("availability" to JsonPrimitive("ok")))
    private val gone = JsonObject(mapOf("availability" to JsonPrimitive("off_shelf")))

    @Test fun aNormalCardSaysNothing() = assertNull(ParseNotices.of(ParseSubject(card = card, platform = "jd")))

    @Test fun everyCodeHasItsSentenceAndButton() {
        assertEquals("error.30131" to SEARCH_BY_NAME, said(ParseSubject(errorCode = 30131, title = "甲")))
        assertEquals("error.30132" to SEARCH_BY_NAME, said(ParseSubject(errorCode = 30132, title = "甲")))
        assertEquals("error.30141" to SEARCH_SIMILAR, said(ParseSubject(errorCode = 30141, title = "甲")))
        assertEquals("error.30141" to SEARCH_BY_NAME, said(ParseSubject(errorCode = 30141)))
        assertEquals("no_rebate.notice" to SEARCH_SIMILAR, said(ParseSubject(errorCode = 30148, title = "甲")))
        assertEquals("error.42901" to RETRY, said(ParseSubject(errorCode = 42901)))
        assertEquals("error.50001" to RETRY, said(ParseSubject(errorCode = 50001)))
        assertEquals("字典没有的码用通用句", "error.50001" to RETRY, said(ParseSubject(errorCode = 59999)))
    }

    /** 京东转不了链（BR-PRICE-08 细则「搜相似商品」第 4 种）：只有【搜相似商品】，没有标题也是它。 */
    @Test fun aJdProductThatCannotBeLinkedOffersSimilarOnes() {
        val subject = ParseSubject(errorCode = 30121, platform = "jd", title = "甲")
        assertEquals("error.30121" to SEARCH_SIMILAR, said(subject))
        assertEquals("error.30121" to SEARCH_SIMILAR, said(subject.copy(title = null)))
        assertEquals("京东这个商品暂不支持返利", ParseNotices.of(subject)?.text)
    }

    @Test fun offShelfComesBeforeNoRebate() =
        assertEquals("error.30141" to SEARCH_SIMILAR, said(ParseSubject(card = gone, noRebate = true, title = "甲")))

    /** 查不到价格不是「无返利」：照常出卡，由卡说查不到价格（BR-PRICE-01、BR-PRICE-21）。 */
    @Test fun aProductWithoutAPriceIsNotCalledRebateFree() {
        val priceless = JsonObject(mapOf("availability" to JsonPrimitive("price_unavailable")))
        assertNull(ParseNotices.of(ParseSubject(card = priceless, noRebate = true, title = "甲")))
        assertEquals("no_rebate.notice" to SEARCH_SIMILAR, said(ParseSubject(card = card, noRebate = true, title = "甲")))
    }

    /** 说的是这件商品买不了，才有可记的错误码（BR-PRICE-14）；平台、没认出来、没查成都不算在商品头上。 */
    @Test fun onlyAProductRefusalHasAProductCode() {
        fun code(subject: ParseSubject) = ParseNotices.productCode(checkNotNull(ParseNotices.of(subject)))
        assertEquals(30148, code(ParseSubject(card = card, noRebate = true)))
        assertEquals(30141, code(ParseSubject(card = gone)))
        for (known in listOf(30121, 30141, 30148)) assertEquals(known, code(ParseSubject(errorCode = known)))
        for (other in listOf(30131, 30132, 42901, 50001)) assertNull("$other", code(ParseSubject(errorCode = other)))
        assertNull(code(ParseSubject(card = card, noRebate = true, platform = "pdd", platformUnsupported = true)))
    }

    @Test fun aPlatformWithoutRebateHasNoButton() {
        val notice = checkNotNull(ParseNotices.of(ParseSubject(card = card, platform = "pdd", platformUnsupported = true, title = "甲")))
        assertEquals("拼多多暂不支持返利", notice.text)
        assertNull(notice.action)
    }

    /** 链接里抽不出商品编号才说拼多多那一句；带着编号仍识别不了，照 30132。 */
    @Test fun pinduoduoLinksWithoutAnIdHaveTheirOwnSentence() {
        val short = ParseSubject(errorCode = 30132, platform = "pdd", link = "https://p.pinduoduo.com/AbC123")
        assertEquals("pdd.parse_failed" to SEARCH_BY_NAME, said(short))
        assertEquals("error.30132" to SEARCH_BY_NAME, said(short.copy(link = "https://mobile.yangkeduo.com/goods.html?goods_id=123")))
        assertEquals("error.30132" to SEARCH_BY_NAME, said(short.copy(platform = "jd")))
    }

    @Test fun sentencesAreFilledIn() {
        assertEquals("出了点问题，请稍后再试（345678）", ParseNotices.of(ParseSubject(errorCode = 50001, traceId = "012345678"))?.text)
        assertEquals("京东维护中，请稍后再试", ParseNotices.of(ParseSubject(errorCode = 50301, platform = "jd"))?.text)
        assertEquals("该平台维护中，请稍后再试", ParseNotices.of(ParseSubject(errorCode = 50301))?.text)
    }

    @Test fun offlineAndTimeoutAreDifferentFailures() =
        runTest {
            for ((kind, failure) in listOf(
                "disconnect" to ParseFailure.OFFLINE,
                "timeout" to ParseFailure.TIMEOUT,
                "no_envelope" to ParseFailure.NO_RESPONSE,
            )) {
                val api =
                    object : PageApi {
                        override suspend fun send(call: ApiCall): ApiResult = ApiResult.TransportFailure(kind, null, null, false)

                        override fun epochs() = CallEpochs(0, 0)

                        override fun cancelOwned(owner: CallOwnership) = Unit
                    }
                assertEquals(kind, failure, ParseInputService(api).parse("x", CallOwnership(CallEpochs(0, 0)) { true }).failure)
            }
            assertEquals("net.unavailable" to RETRY, said(ParseSubject(failure = ParseFailure.OFFLINE)))
            assertEquals("state.timeout" to RETRY, said(ParseSubject(failure = ParseFailure.TIMEOUT)))
            assertEquals("state.load_failed.desc" to RETRY, said(ParseSubject(failure = ParseFailure.NO_RESPONSE)))
        }
}
