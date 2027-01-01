package com.couli.feature.product

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ErrorActionMapper
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.PageApi
import com.couli.core.network.ReplayMode
import com.couli.generated.DefaultTexts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProductFeedbackControllerTest {
    private val api = FeedbackApi()
    private var privacy = "consented"
    private var enabled = true
    private var guest = false
    private var login = 1L
    private lateinit var detail: ProductDetailController
    private lateinit var feedback: ProductFeedbackController
    private val state get() = feedback.state.value
    private val calls get() = api.calls
    private val offline = ApiResult.TransportFailure("offline", null, null, false)

    private fun TestScope.start(
        product: JsonObject = card(),
        ref: String? = "v1.a/b+c=",
    ) {
        val config =
            ProductPageConfig(
                api,
                FeedbackTexts,
                "taobao",
                "tb:1",
                ref,
                context = {
                    buildJsonObject {
                        put("loggedIn", !guest)
                        put("privacy", privacy)
                    }
                },
                clock = { testScheduler.currentTime },
                feedbackEnabled = { enabled },
                loginEpoch = { login },
            )
        detail = ProductDetailController(api, config.context, backgroundScope, clock = config.clock)
        detail.loadSeeded(config.platform, config.productKey, ref, product)
        feedback = ProductFeedbackController(detail, backgroundScope) { config }
        feedback.open()
    }

    @Test
    fun requiresAReasonLimitsByCodePointAndDiscardsOnDismiss() =
        runTest {
            start()
            assertFalse(state.canSubmit)
            feedback.submit()
            assertTrue(calls.isEmpty())
            val prefix = "字".repeat(99)
            feedback.edit(prefix + "e\u0301")
            assertEquals(prefix, state.note)
            val full = prefix + "😀"
            feedback.edit(full + "补")
            assertEquals(full, state.note)
            assertEquals(100, state.note.noteLength())
            FeedbackReason.entries.forEach {
                feedback.edit(reason = it)
                assertEquals(it, state.reason)
                assertTrue(state.canSubmit)
            }
            feedback.dismiss()
            feedback.open()
            assertNull(state.reason)
            assertEquals("", state.note)
        }

    @Test
    fun frozenRequestContainsOnlyContractFieldsAndRepeatTapDoesNothing() =
        runTest {
            start()
            detail.updateProduct { card("later", 3456, 150) }
            feedback.edit(reason = FeedbackReason.REBATE)
            feedback.edit("  说明  ")
            feedback.submit()
            feedback.submit()
            feedback.dismiss()
            assertTrue(state.open && state.sending)
            runCurrent()
            val call = calls.single()
            assertEquals("submitProductFeedback", call.operationId)
            assertEquals(mapOf("product_key" to "tb:1"), call.pathParams)
            assertNotNull(call.idempotencyKey)
            assertEquals("", call.summary)
            assertEquals(
                Json.parseToJsonElement(
                    """{"platform":"taobao","item_ref":"v1.a/b+c=","link_id":"first","shown_final_price_fen":2990,
                "shown_rebate_fen":120,"quoted_at":"2026-10-02T09:30:00+08:00","reason":"rebate","note":"说明"}""",
                ),
                call.payload(),
            )
            assertFalse(state.open)
            assertEquals("feedback.sent", feedback.notices.first())
        }

    @Test
    fun guestMaySendWithoutItemRefAndHiddenRebateIsExplicitlyNull() =
        runTest {
            guest = true
            start(ref = null)
            feedback.edit(reason = FeedbackReason.OTHER)
            feedback.edit("  \n")
            feedback.submit()
            runCurrent()
            val call = calls.single()
            assertFalse(call.requiresSession)
            val body = call.payload()
            assertFalse("item_ref" in body)
            assertEquals(JsonNull, body["shown_rebate_fen"])
            assertEquals(JsonNull, body["note"])
            assertEquals("other", body.textOf("reason"))
        }

    @Test
    fun nonNumericAndRangeRebatesAreNotReportedAsSingleAmounts() =
        runTest {
            val changes =
                listOf(
                    "rebate_basis" to JsonPrimitive("login_required"),
                    "availability" to JsonPrimitive("price_unavailable"),
                    "rebate_max_fen" to JsonPrimitive(300),
                )
            changes.forEach {
                start(JsonObject(card() + it))
                feedback.edit(reason = FeedbackReason.INFO)
                feedback.submit()
                runCurrent()
                assertEquals(JsonNull, calls.last().payload()["shown_rebate_fen"])
            }
        }

    @Test
    fun offlineRetriesReuseTheKeyUntilContentChangesAnd20001KeepsDraft() =
        runTest {
            start()
            api.answer = offline
            feedback.edit(reason = FeedbackReason.INFO)
            feedback.edit("说明")
            repeat(3) {
                feedback.submit()
                runCurrent()
                assertDraft("state.timeout")
            }
            assertEquals(3, calls.size)
            assertEquals(1, calls.map { it.idempotencyKey }.distinct().size)
            api.answer = failure(20001)
            feedback.edit("新说明")
            feedback.submit()
            runCurrent()
            assertDraft("error.20001", "新说明")
            assertNotEquals(calls.first().idempotencyKey, calls.last().idempotencyKey)
            feedback.edit(reason = FeedbackReason.PRICE)
            feedback.submit()
            runCurrent()
            assertNotEquals(calls[3].idempotencyKey, calls.last().idempotencyKey)
        }

    @Test
    fun dailyLimitUsesTheWholeRetryAfterEvenAcrossClosingAndReopening() =
        runTest {
            start()
            val wait = ErrorActionMapper.retryAfterMillis(mapOf("Retry-After" to "84600"))
            assertEquals(84_600_000L, wait)
            api.answer = failure(42901, wait)
            feedback.edit(reason = FeedbackReason.INFO)
            feedback.edit("说明")
            feedback.submit()
            runCurrent()
            assertDraft("error.42901")
            assertFalse(state.canSubmit)
            feedback.dismiss()
            feedback.open()
            feedback.edit(reason = FeedbackReason.PRICE)
            advanceTimeBy(wait - 1)
            feedback.submit()
            assertFalse(state.canSubmit)
            assertEquals(1, calls.size)
            advanceTimeBy(1)
            runCurrent()
            assertTrue(state.canSubmit)
            assertNull(state.error)
        }

    @Test
    fun disabledByServerClosesAndStaysHiddenAfterConfigNotification() =
        runTest {
            start()
            api.answer = failure(30145)
            feedback.edit(reason = FeedbackReason.PRICE)
            feedback.submit()
            runCurrent()
            feedback.syncAccess()
            feedback.open()
            assertFalse(state.available || state.open)
            assertEquals("error.30145", feedback.notices.first())
        }

    @Test
    fun expiredLinkRefreshesOnceRetainsDraftAndFreezesReplacementBeforeRetry() =
        runTest {
            start()
            api.answer = failure(30144)
            api.fresh = success(card("next", 3456, 150))
            feedback.edit(reason = FeedbackReason.INFO)
            feedback.edit("说明")
            val card = CompletableDeferred<Unit>()
            api.hold = card
            feedback.submit()
            runCurrent()
            assertDraft("error.30144")
            assertFalse("重新获取时不能提交", state.canSubmit)
            card.complete(Unit)
            runCurrent()
            assertDraft(null)
            assertEquals(listOf("submitProductFeedback", "getProduct"), calls.map { it.operationId })
            assertEquals("item_ref=v1.a%2Fb%2Bc%3D", calls.last().query)
            assertTrue(state.canSubmit)
            detail.updateProduct { card("even-later") }
            api.answer = success()
            feedback.submit()
            runCurrent()
            val body = calls.last().payload()
            assertEquals("next", body.textOf("link_id"))
            assertEquals(JsonPrimitive(3456), body["shown_final_price_fen"])
            assertEquals(JsonPrimitive(150), body["shown_rebate_fen"])
            assertEquals("2026-10-02T10:30:00+08:00", body.textOf("quoted_at"))
            assertNotEquals(calls.first().idempotencyKey, calls.last().idempotencyKey)
        }

    @Test
    fun failedRefreshNeverPostsTheExpiredLinkAgain() =
        runTest {
            start()
            api.answer = failure(30144)
            api.fresh = offline
            feedback.edit(reason = FeedbackReason.INFO)
            feedback.edit("说明")
            feedback.submit()
            runCurrent()
            assertDraft("state.timeout")
            api.fresh = success(card("next"))
            feedback.submit()
            runCurrent()
            assertEquals(listOf("submitProductFeedback", "getProduct", "getProduct"), calls.map { it.operationId })
            assertTrue(state.canSubmit)
        }

    @Test
    fun missingFieldsOffShelfBasicModeAndDisabledFlagHaveNoEntry() =
        runTest {
            for (key in listOf("platform", "link_id", "quoted_at", "final_price_fen")) {
                start(JsonObject(card() - key))
                assertFalse(key, state.available || state.open)
            }
            start(JsonObject(card() + ("availability" to JsonPrimitive("off_shelf"))))
            assertFalse(state.available)
            enabled = false
            start()
            assertFalse(state.available)
            enabled = true
            privacy = "basic"
            start()
            assertFalse(state.available)
            assertTrue(calls.isEmpty())
        }

    @Test
    fun withdrawalClosesDiscardsAndCancelsEvenForGuest() =
        runTest {
            guest = true
            start()
            feedback.edit(reason = FeedbackReason.REBATE)
            feedback.edit("说明")
            feedback.submit()
            privacy = "basic"
            feedback.syncAccess()
            runCurrent()
            assertFalse(state.open || state.available)
            assertEquals("", state.note)
            assertNull(state.reason)
            assertEquals(1, api.cancelled)
            assertTrue(calls.isEmpty())
        }

    /** 填到一半会话失效、换了人登录，回到同一个详情页：上一个人的草稿不留给他，也不会以他的名义发出。 */
    @Test
    fun anotherLoginDiscardsTheDraftAndNeverSendsIt() =
        runTest {
            start()
            feedback.edit(reason = FeedbackReason.INFO)
            feedback.edit("说明")
            login += 1
            feedback.submit()
            runCurrent()
            assertTrue(calls.isEmpty())
            assertFalse(state.open)
            assertEquals("", state.note)
            assertTrue("新登录的人可以重新打开", state.available)
            feedback.open()
            assertNull(state.reason)
        }

    /** 回到详情页的第一帧就不画上一个人的草稿（清理要等页面重新挂上），接着打字也不写进去。 */
    @Test
    fun theOldDraftIsNeitherDrawnNorEditedAfterAnotherLogin() =
        runTest {
            start()
            feedback.edit("说明")
            assertTrue(feedback.showable)
            login += 1
            assertTrue("还没人通知它", state.open)
            assertFalse(feedback.showable)
            feedback.edit("接着写")
            assertFalse(state.open)
            assertEquals("", state.note)
        }

    /** 点了提交、还没写出就换了人：这一条作废，不带新会话的令牌发。 */
    @Test
    fun aSubmissionStillWaitingToBeSentIsVoidedByAnotherLogin() =
        runTest {
            start()
            api.answer = offline
            feedback.edit(reason = FeedbackReason.INFO)
            feedback.submit()
            runCurrent()
            val ownership = checkNotNull(calls.single().ownership)
            assertTrue(ownership.stillOwned())
            login += 1
            assertFalse(ownership.stillOwned())
        }

    private fun assertDraft(
        error: String?,
        note: String = "说明",
    ) {
        assertTrue(state.open)
        assertEquals(FeedbackReason.INFO, state.reason)
        assertEquals(note, state.note)
        assertEquals(error, state.error)
    }
}

private class FeedbackApi : PageApi {
    var answer: ApiResult = success()
    var fresh: ApiResult = success(card())
    var cancelled = 0

    /** 挂住 getProduct，直到放行。 */
    var hold: CompletableDeferred<Unit>? = null
    val calls = mutableListOf<ApiCall>()

    override suspend fun send(call: ApiCall): ApiResult {
        calls += call
        if (call.operationId != "getProduct") return answer
        hold?.await()
        return fresh
    }

    override fun cancelOwned(owner: CallOwnership) {
        cancelled++
    }

    override fun epochs() = CallEpochs(0, 0)
}

private object FeedbackTexts : ProductTexts {
    override fun text(key: String) = DefaultTexts.text(key).orEmpty()

    override fun format(
        key: String,
        vars: Map<String, String>,
    ) = text(key)
}

private fun ApiCall.payload() = Json.parseToJsonElement(checkNotNull(body)).jsonObject

private fun success(data: JsonObject = JsonObject(emptyMap())) = ApiResult.Success(data, "trace", null)

private fun failure(
    code: Int,
    wait: Long? = null,
): ApiResult.Failure {
    val kind = if (wait == null) ErrorEffectKind.GENERIC_ERROR else ErrorEffectKind.DISABLE_BUTTON
    val effect = ErrorEffect(code, kind, ReplayMode.NONE, false, null, disableMillis = wait)
    return ApiResult.Failure(code, "", JsonObject(emptyMap()), "trace", effect, null)
}

private fun card(
    link: String = "first",
    price: Long = 2990,
    rebate: Long = 120,
) = buildJsonObject {
    put("platform", "taobao")
    put("product_key", "tb:1")
    put("link_id", link)
    put("price_fen", price)
    put("coupon_fen", 0)
    put("final_price_fen", price)
    put("rebate_min_fen", rebate)
    put("rebate_max_fen", rebate)
    put("rebate_basis", "normal")
    put("quoted_at", if (link == "first") "2026-10-02T09:30:00+08:00" else "2026-10-02T10:30:00+08:00")
}
