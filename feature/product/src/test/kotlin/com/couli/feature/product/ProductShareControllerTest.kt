package com.couli.feature.product

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.PageApi
import com.couli.core.network.ReplayMode
import com.couli.feature.product.ProductShareLogicTest.Companion.with
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * APP-13s F2 / F4 / F6 的执行器测试（本地假服务 [FakeApi]，不连网）：幂等键（同页重试复用、3xxxx 与授权后换新键、重进换新键）、只接受当前账号 /
 * 页面实例的回包（迟到旧回包丢弃）、预览开关前后选择与已编辑文案不变、交接载荷（图片按勾选先后、文字为当前文案、无图只交文字、取消不改状态）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("TooManyFunctions", "LargeClass") // 一个执行器的全部行为
class ProductShareControllerTest {
    private val api = FakeApi()
    private var account: String? = "u1"

    /** 第几次登录。 */
    private var login = 1L
    private var keys = 0

    /** 每次生成的结果（埋点用）。 */
    private val generated = mutableListOf<Boolean>()

    /** 服务端对这个平台返利的明确答复：停用为 true，成功为 false。 */
    private val rebate = mutableListOf<Boolean>()

    /** 加载好的图；为 null 时都算加载好。 */
    private var loaded: Set<String>? = null

    /** 页面存着的幂等键；删掉之后为 null。 */
    private var savedKey: String? = null

    private fun TestScope.controller(
        restored: String? = null,
        platform: String = "taobao",
        authorizer: ShareAuthorizer? = null,
    ): ProductShareController =
        ProductShareController(
            api = api,
            scope = backgroundScope,
            request = ShareRequest(platform, "tb:milk", itemRef = "v1.ref"),
            account = { account },
            session = { login },
            keyGenerator = { "key-${++keys}" },
            restoredKey = restored,
            onKey = { savedKey = it },
            onGenerated = { generated += it },
            authorizer = { authorizer },
            imageReady = { url -> loaded?.contains(url) ?: true },
            onRebate = { rebate += it },
        ) { testScheduler.currentTime }

    @Test
    fun entersWithOneKeyAndSendsCreateShareWithTheBodyAndCurrentAccount() =
        runTest {
            val c = controller()
            c.start()
            c.start()
            runCurrent()
            val call = api.calls.single().call
            assertEquals(ProductShareController.CREATE_SHARE, call.operationId)
            assertEquals("key-1", call.idempotencyKey)
            assertEquals("u1", call.expectedAccount)
            assertEquals("""{"platform":"taobao","product_key":"tb:milk","item_ref":"v1.ref"}""", call.body)
            assertEquals(SharePhase.GENERATING, c.state.value.phase)
            api.succeed(0)
            runCurrent()
            val s = c.state.value
            assertEquals(SharePhase.READY, s.phase)
            assertEquals("link-1", s.materials?.linkId)
            assertEquals(listOf(0), s.selection)
        }

    @Test
    fun retryOnTheSamePageAfterALostResponseReusesTheKeyAndTheSameBodyBytes() =
        runTest {
            val c = controller()
            c.start()
            runCurrent()
            api.transportFailure(0)
            runCurrent()
            assertEquals(SharePhase.FAILED, c.state.value.phase)
            assertEquals(
                ShareFailureKind.RETRY,
                c.state.value.failure
                    ?.kind,
            )
            assertEquals(
                ProductShareController.GENERATE_FAILED_KEY,
                c.state.value.failure
                    ?.textKey,
            )
            assertTrue(c.retry())
            // 合并：已在生成中，再点不再发
            assertFalse(c.retry())
            runCurrent()
            assertEquals(2, api.calls.size)
            assertEquals(api.calls[0].call.idempotencyKey, api.calls[1].call.idempotencyKey)
            assertEquals(api.calls[0].call.body, api.calls[1].call.body)
            // 40901（同键仍在途）、5xxxx 同样复用原键
            api.fail(1, 40901)
            runCurrent()
            assertEquals(
                "error.40901",
                c.state.value.failure
                    ?.textKey,
            )
            c.retry()
            runCurrent()
            api.fail(2, 50303)
            runCurrent()
            c.retry()
            runCurrent()
            assertEquals(setOf("key-1"), api.calls.map { it.call.idempotencyKey }.toSet())
            api.succeed(3)
            runCurrent()
            assertEquals(SharePhase.READY, c.state.value.phase)
        }

    @Test
    fun authorizationContinuesWithAFreshKeyAndFinalCodesCannotRetry() =
        runTest {
            val c = controller(authorizer = { _, _ -> ShareAuthOutcome.Authorized })
            c.start()
            runCurrent()
            api.fail(0, 30101)
            runCurrent()
            val auth = checkNotNull(c.state.value.failure)
            assertEquals(ShareFailureKind.AUTH, auth.kind)
            assertEquals("error.30101", auth.textKey)
            assertFalse("还没授权时没有【重试】", c.retry())
            assertTrue("【去授权】要发起授权", c.authorize())
            runCurrent()
            assertEquals("key-2", api.calls[1].call.idempotencyKey)
            api.fail(1, 30141)
            runCurrent()
            assertEquals(
                ShareFailureKind.FINAL,
                c.state.value.failure
                    ?.kind,
            )
            assertEquals(
                "error.30141",
                c.state.value.failure
                    ?.textKey,
            )
            assertFalse(c.retry())
            assertEquals(2, api.calls.size)
        }

    // ---------------------------------------------------------------- 失败归类（BR-TEXT-14 表 A / B、BR-ATTR-10、BR-ID-24）

    @Test
    fun anExpiredTaobaoAuthorizationAlsoNeedsAuthorizing() = failsAs(30102, null, ShareFailureKind.AUTH, "error.30102")

    @Test
    fun aPinduoduoAuthorizationIsNeeded() = failsAs(30111, null, ShareFailureKind.AUTH, "error.30111")

    /** 不认识的 reason 按没有 reason 处理。 */
    @Test
    fun anUnknownReasonStillNeedsAuthorizing() = failsAs(30101, "something_new", ShareFailureKind.AUTH, "error.30101")

    @Test
    fun anUnavailableAuthorizationServiceIsItsOwnFailure() {
        failsAs(30101, "auth_unavailable", ShareFailureKind.UNAVAILABLE, "error.30101.auth_unavailable")
    }

    @Test
    fun anUnavailableServiceForAnExpiredAuthorizationIsTheSameFailure() {
        failsAs(30102, "auth_unavailable", ShareFailureKind.UNAVAILABLE, "error.30102.auth_unavailable")
    }

    @Test
    fun aBlockedPlatformIsItsOwnFailure() = failsAs(30153, null, ShareFailureKind.BLOCKED, "error.30153")

    /** 这几类都不能在本页重试，也不能去授权（需要授权的那一类除外）。 */
    private fun failsAs(
        code: Int,
        reason: String?,
        kind: ShareFailureKind,
        textKey: String,
    ) = runTest {
        var asked = 0
        val c =
            controller(authorizer = { _, _ ->
                asked += 1
                ShareAuthOutcome.Authorized
            })
        c.start()
        runCurrent()
        api.fail(0, code, reason = reason)
        runCurrent()
        val failure = checkNotNull(c.state.value.failure)
        assertEquals(kind, failure.kind)
        assertEquals(textKey, failure.textKey)
        assertNull("没有物料", c.state.value.materials)
        assertFalse("没有【重试】", c.retry())
        if (kind != ShareFailureKind.AUTH) assertFalse("不是没授权，不去授权", c.authorize())
        runCurrent()
        assertEquals(0, asked)
        assertEquals(1, api.calls.size)
    }

    // ---------------------------------------------------------------- 授权后接着生成（BR-ID-10、BR-ID-17、BR-ID-18 细则）

    @Test
    fun authorizedContinuesExactlyOnceWithTheSameBody() =
        runTest {
            val platforms = mutableListOf<String>()
            val c =
                needsAuthorization { platform, _ ->
                    platforms += platform
                    ShareAuthOutcome.Authorized
                }
            assertTrue("【去授权】要发起授权", c.authorize())
            runCurrent()
            assertEquals(listOf("taobao"), platforms)
            assertEquals(2, api.calls.size)
            assertEquals("key-2", api.calls[1].call.idempotencyKey)
            assertEquals(api.calls[0].call.body, api.calls[1].call.body)
            api.succeed(1)
            runCurrent()
            assertEquals(SharePhase.READY, c.state.value.phase)
            assertFalse("已经生成好了，没有可授权的", c.authorize())
            assertEquals(2, api.calls.size)
        }

    /** 取消、失败、查不到都停在原处，不生成，可以再来一次。 */
    @Test
    fun anythingButAuthorizedStaysAndCanBeTriedAgain() =
        runTest {
            val outcomes = ArrayDeque(listOf(ShareAuthOutcome.Cancelled, ShareAuthOutcome.Failed, ShareAuthOutcome.Unknown))
            val c = needsAuthorization { _, _ -> outcomes.removeFirst() }
            repeat(3) {
                assertTrue("【去授权】要发起授权", c.authorize())
                runCurrent()
                assertEquals(SharePhase.FAILED, c.state.value.phase)
                assertEquals(
                    ShareFailureKind.AUTH,
                    c.state.value.failure
                        ?.kind,
                )
                assertEquals(1, api.calls.size)
            }
            assertTrue(outcomes.isEmpty())
        }

    /** 再授权也没用的：换成它自己的说明，不再能点【去授权】，不生成、不换键，也不算一次生成结果。 */
    @Test
    fun aRefusedAuthorizationShowsItsOwnReasonAndStops() =
        runTest {
            val down = "auth_unavailable"
            val refusals =
                listOf(
                    Triple(ShareAuthOutcome.Refused(30101, down), ShareFailureKind.UNAVAILABLE, "error.30101.auth_unavailable"),
                    Triple(ShareAuthOutcome.Refused(30102, down), ShareFailureKind.UNAVAILABLE, "error.30102.auth_unavailable"),
                    Triple(ShareAuthOutcome.Refused(30153), ShareFailureKind.BLOCKED, "error.30153"),
                    Triple(ShareAuthOutcome.Refused(30103), ShareFailureKind.ACCOUNT_REFUSED, "error.30103"),
                    Triple(ShareAuthOutcome.Refused(30151), ShareFailureKind.ACCOUNT_REFUSED, "error.30151.auth_manage"),
                )
            for ((outcome, kind, textKey) in refusals) {
                val sent = api.calls.size
                val c = controller(authorizer = { _, _ -> outcome })
                c.start()
                runCurrent()
                api.fail(sent, 30101)
                runCurrent()
                val key = c.idempotencyKey
                generated.clear()
                assertTrue("【去授权】要发起授权", c.authorize())
                runCurrent()
                val failure = checkNotNull(c.state.value.failure)
                assertEquals(kind, failure.kind)
                assertEquals(textKey, failure.textKey)
                assertFalse(c.authorize())
                assertFalse(c.retry())
                assertEquals("不再生成", sent + 1, api.calls.size)
                assertEquals("不换键", key, c.idempotencyKey)
                assertTrue("授权被拒不算一次生成失败", generated.isEmpty())
            }
        }

    @Test
    fun aSecondTapWhileAuthorizingDoesNothing() =
        runTest {
            val gate = CompletableDeferred<ShareAuthOutcome>()
            var asked = 0
            val c =
                needsAuthorization { _, _ ->
                    asked += 1
                    gate.await()
                }
            assertTrue("【去授权】要发起授权", c.authorize())
            runCurrent()
            assertFalse(c.authorize())
            runCurrent()
            gate.complete(ShareAuthOutcome.Authorized)
            runCurrent()
            assertEquals(1, asked)
            assertEquals(2, api.calls.size)
        }

    /** 授权途中换了账号：结果属于上一个人，不替现在的人生成。 */
    @Test
    fun anAuthorizationForThePreviousAccountIsDropped() = droppedWhen { account = "u2" }

    /** 同一个人退出又登录：授权器仍说已授权，也不替这一次登录生成。 */
    @Test
    fun anAuthorizationForThePreviousSignInIsDropped() = droppedWhen { login += 1 }

    @Test
    fun anAuthorizationAfterLeavingIsDropped() = droppedWhen { it.leave() }

    private fun droppedWhen(change: (ProductShareController) -> Unit) =
        runTest {
            val gate = CompletableDeferred<ShareAuthOutcome>()
            val c = needsAuthorization { _, _ -> gate.await() }
            assertTrue("【去授权】要发起授权", c.authorize())
            runCurrent()
            change(c)
            gate.complete(ShareAuthOutcome.Authorized)
            runCurrent()
            assertEquals(1, api.calls.size)
            assertNull(c.state.value.materials)
        }

    /** 授权过了服务端还说没授权：停下，等用户再点，不自己循环。 */
    @Test
    fun beingRefusedAgainAfterAuthorizingWaitsForTheUser() =
        runTest {
            var asked = 0
            val c =
                needsAuthorization { _, _ ->
                    asked += 1
                    ShareAuthOutcome.Authorized
                }
            assertTrue("【去授权】要发起授权", c.authorize())
            runCurrent()
            api.fail(1, 30101)
            runCurrent()
            assertEquals(1, asked)
            assertEquals(2, api.calls.size)
            assertTrue("【去授权】要发起授权", c.authorize())
            runCurrent()
            assertEquals("再授权一次又是一次新的请求", "key-3", api.calls[2].call.idempotencyKey)
        }

    /** 接着生成的那一次断网：重试沿用那一次的键。 */
    @Test
    fun aLostContinuedRequestIsRetriedWithItsOwnKey() =
        runTest {
            val c = needsAuthorization { _, _ -> ShareAuthOutcome.Authorized }
            assertTrue("【去授权】要发起授权", c.authorize())
            runCurrent()
            api.transportFailure(1)
            runCurrent()
            assertTrue(c.retry())
            runCurrent()
            assertEquals(listOf("key-1", "key-2", "key-2"), api.calls.map { it.call.idempotencyKey })
        }

    /** 授权被限流（42901）：等待期【去授权】点不动，到时间自己恢复；不生成、不换键，也不算一次生成失败。 */
    @Test
    fun aRateLimitedAuthorizationWaitsBeforeItCanBeTriedAgain() =
        runTest {
            val outcomes = ArrayDeque(listOf(ShareAuthOutcome.RateLimited(WAIT_MILLIS), ShareAuthOutcome.Authorized))
            val c = needsAuthorization { _, _ -> outcomes.removeFirst() }
            generated.clear()
            assertTrue("【去授权】要发起授权", c.authorize())
            runCurrent()
            val waiting = checkNotNull(c.state.value.failure)
            assertEquals(ShareFailureKind.AUTH, waiting.kind)
            assertTrue("等待期按钮置灰", waiting.retryBlocked)
            assertFalse("等待期点了不算", c.authorize())
            testScheduler.advanceTimeBy(WAIT_MILLIS - 1)
            runCurrent()
            assertFalse("还差一点也不行", c.authorize())
            assertEquals("没有再授权", 1, outcomes.size)
            assertEquals("没有生成", 1, api.calls.size)
            assertNull("没授权的那把已经不用，也没有换新的", c.idempotencyKey)
            assertTrue("不算一次生成失败", generated.isEmpty())

            testScheduler.advanceTimeBy(1)
            runCurrent()
            assertEquals(
                false,
                c.state.value.failure
                    ?.retryBlocked,
            )
            assertTrue("到时间可以再来", c.authorize())
            runCurrent()
            assertEquals("key-2", api.calls[1].call.idempotencyKey)
        }

    private fun TestScope.needsAuthorization(authorizer: ShareAuthorizer): ProductShareController {
        val c = controller(authorizer = authorizer)
        c.start()
        runCurrent()
        api.fail(0, 30101)
        runCurrent()
        assertEquals(SharePhase.FAILED, c.state.value.phase)
        return c
    }

    // ---------------------------------------------------------------- 必选项（BR-TEXT-14 表 C share.include.*、BR-TEXT-20 细则）

    /** 淘宝的口令不能取消，链接勾不勾都一样；链接随意。 */
    @Test
    fun theTaobaoTokenCanNeverBeUnticked() = keepsTicked("taobao", SharePart.TPWD_LINE, free = SharePart.LINK_LINE)

    @Test
    fun theJdLinkCanNeverBeUnticked() = keepsTicked("jd", SharePart.LINK_LINE, free = SharePart.TPWD_LINE)

    @Test
    fun thePinduoduoLinkCanNeverBeUnticked() = keepsTicked("pdd", SharePart.LINK_LINE, free = SharePart.TPWD_LINE)

    private fun keepsTicked(
        platform: String,
        required: SharePart,
        free: SharePart,
    ) = runTest {
        val c = controller(platform = platform)
        c.start()
        runCurrent()
        api.succeed(0, link = true)
        runCurrent()
        assertTrue("$required 一进来就勾着", required in ticked(c))
        if (free !in ticked(c)) c.toggleCopy(free)
        assertEquals("两项都勾着", setOf(required, free), ticked(c).intersect(setOf(required, free)))
        c.toggleCopy(required)
        assertTrue("另一项勾着时也取消不了", required in ticked(c))
        c.toggleCopy(free)
        assertFalse("另一项可以取消", free in ticked(c))
        c.toggleCopy(required)
        assertTrue(required in ticked(c))
        c.toggleCopy(free)
        // 编辑过之后点必选项：不问「会重新生成文案」，编辑也还在
        c.startEdit()
        c.updateDraft("我的话")
        c.commitEdit()
        c.toggleCopy(required)
        assertNull(
            c.state.value.copyState
                ?.pendingToggle,
        )
        assertEquals(
            "我的话",
            c.state.value.copyState
                ?.edited,
        )
        assertTrue(required in ticked(c))
    }

    /** 服务端说成功、却缺这个平台下单要用的那一段：整份不用，没有能复制、能分享的东西；重试回来完整的才用。 */
    @Test
    fun aSuccessWithoutTheOrderingPartIsAFailure() =
        runTest {
            for (platform in ProductShareLogicTest.PLATFORMS) {
                val first = api.calls.size
                generated.clear()
                val c = controller(platform = platform)
                c.start()
                runCurrent()
                val whole = ProductShareLogicTest.reply(platform)
                val part = if (platform == "taobao") "tpwd_line" else "link_line"
                api.reply(first, whole.with(part, null))
                runCurrent()
                assertEquals(platform, SharePhase.FAILED, c.state.value.phase)
                val failure = checkNotNull(c.state.value.failure)
                assertEquals(ProductShareController.MALFORMED, failure.code)
                assertEquals(ShareFailureKind.RETRY, failure.kind)
                assertEquals(ProductShareController.GENERATE_FAILED_KEY, failure.textKey)
                assertNull(c.state.value.materials)
                assertNull("没有能复制的", c.fullText("basis"))
                assertNull("没有能分享的", c.handoffPlan("basis"))
                assertEquals("算一次生成失败", listOf(false), generated)
                assertTrue(c.retry())
                runCurrent()
                api.reply(first + 1, whole)
                runCurrent()
                assertEquals(platform, SharePhase.READY, c.state.value.phase)
            }
        }

    // ---------------------------------------------------------------- 失败之后还留不留幂等键（契约 createShare、BR-ID-10 细则）

    /** 服务端按键存下了的 3xxxx：页面存着的和执行器手里的一起清掉。 */
    @Test
    fun aStoredRefusalClearsTheKeyEverywhere() =
        runTest {
            val kept =
                listOf(30101, 30102, 30103, 30111, 30121, 30141, 30151, 30153).filter { code ->
                    val (stored, held) = keysAfter { api.fail(it, code) }
                    stored != null || held != null
                }
            assertEquals("还留着键的", emptyList<Int>(), kept)
        }

    /** 回包缺必填字段、等回包时换了账号或重新登录：下次是新的请求，键也一起清掉。 */
    @Test
    fun aFailureThatNeedsANewRequestClearsTheKeyEverywhere() =
        runTest {
            val incomplete = keysAfter { api.reply(it, ProductShareLogicTest.reply("taobao").with("tpwd", null)) }
            assertEquals("缺口令", null to null, incomplete)
            val otherAccount =
                keysAfter {
                    account = "u2"
                    api.succeed(it)
                }
            assertEquals("换了账号", null to null, otherAccount)
            val otherLogin =
                keysAfter {
                    login += 1
                    api.succeed(it)
                }
            assertEquals("重新登录", null to null, otherLogin)
        }

    /** 结果不明：两处都留着这一次的键，重试还是它。 */
    @Test
    fun anUnknownResultKeepsTheKeyEverywhere() =
        runTest {
            val unknown =
                listOf<(Int) -> Unit>(api::transportFailure) +
                    listOf(40901, 42901, 50001, 50303).map { code -> { index: Int -> api.fail(index, code) } }
            unknown.forEach { answer ->
                val kept = keysAfter(answer)
                val sent = sentKeys().last()
                assertEquals(sent to sent, kept)
            }
        }

    /** 生成以 [answer] 收场之后，页面存着的键和执行器手里的键。 */
    private fun TestScope.keysAfter(answer: (Int) -> Unit): Pair<String?, String?> {
        val index = api.calls.size
        val c = controller()
        c.start()
        runCurrent()
        assertEquals("前提：发出时存下了", sentKeys().last(), savedKey)
        answer(index)
        runCurrent()
        assertEquals("前提：没有生成成功", SharePhase.FAILED, c.state.value.phase)
        return savedKey to c.idempotencyKey
    }

    // ---------------------------------------------------------------- 返利停用（BR-ID-17、BR-ATTR-10）

    /** 生成成功、确认已授权、30153 才算明确答复；断网、出错、缺口令的回包不算。 */
    @Test
    fun onlyAClearAnswerSaysWhetherTheRebateIsStopped() =
        runTest {
            val c = controller(authorizer = { _, _ -> ShareAuthOutcome.Authorized })
            c.start()
            runCurrent()
            api.transportFailure(0)
            runCurrent()
            c.retry()
            runCurrent()
            api.fail(1, 50303)
            runCurrent()
            c.retry()
            runCurrent()
            api.reply(2, ProductShareLogicTest.reply("taobao").with("tpwd", null))
            runCurrent()
            c.retry()
            runCurrent()
            api.fail(3, ProductShareController.AUTH_EXPIRED)
            runCurrent()
            assertEquals(emptyList<Boolean>(), rebate)
            c.authorize()
            runCurrent()
            assertEquals("确认已授权", listOf(false), rebate)
            api.succeed(4)
            runCurrent()
            assertEquals("生成成功", listOf(false, false), rebate)
            val other = controller()
            other.start()
            runCurrent()
            api.fail(5, ProductShareController.REBATE_BLOCKED)
            runCurrent()
            assertEquals(listOf(false, false, true), rebate)
        }

    /** 停用之前发出、停用之后才回来的成功：物料不用，也不算解除。 */
    @Test
    fun aSuccessAskedForBeforeTheStopIsNotUsed() =
        runTest {
            val c = controller()
            c.start()
            runCurrent()
            c.stop()
            assertEquals("还在等自己的结果", SharePhase.GENERATING, c.state.value.phase)
            api.succeed(0)
            runCurrent()
            assertStopped(c)
            assertEquals(emptyList<Boolean>(), rebate)
            assertEquals(listOf(false), generated)
        }

    /** 授权途中得知停用：这次授权成功不算解除，接着问服务端，由它的答复决定。 */
    @Test
    fun anAuthorizationBegunBeforeTheStopLeavesItToTheServer() =
        runTest {
            val gate = CompletableDeferred<ShareAuthOutcome>()
            val c = controller(authorizer = { _, _ -> gate.await() })
            c.start()
            runCurrent()
            api.fail(0, ProductShareController.AUTH_TAOBAO)
            runCurrent()
            c.authorize()
            runCurrent()
            c.stop()
            gate.complete(ShareAuthOutcome.Authorized)
            runCurrent()
            assertEquals(emptyList<Boolean>(), rebate)
            api.succeed(1)
            runCurrent()
            assertEquals(SharePhase.READY, c.state.value.phase)
            assertEquals(listOf(false), rebate)
        }

    /** 已经生成好的：编辑中的草稿、打开的大图、选择都一起没了；失败的页照旧可以再问。 */
    @Test
    fun stoppingDropsTheMaterialsButNotARetry() =
        runTest {
            val c = ready()
            c.startEdit()
            c.openPreview(0)
            c.stop()
            assertStopped(c)
            assertFalse(c.retry())
            val failed = controller()
            failed.start()
            runCurrent()
            api.transportFailure(1)
            runCurrent()
            failed.stop()
            assertTrue(failed.retry())
            runCurrent()
            assertEquals("停用之前的键不再用", "key-3", api.calls[2].call.idempotencyKey)
            api.fail(2, ProductShareController.REBATE_BLOCKED)
            runCurrent()
            assertStopped(failed)
        }

    /** 回包丢了、得知停用、再点【重试】：服务端对停用之前的键只会重放当时的成功，那不算数；新键问来的停用才是现在的答复。 */
    @Test
    fun aReplayedSuccessFromBeforeTheStopNeitherShowsNorLifts() =
        runTest {
            val c = lostThenStopped { api.transportFailure(0) }
            assertTrue(c.retry())
            assertFalse("连点只算一次", c.retry())
            runCurrent()
            answer(1) { api.fail(it, ProductShareController.REBATE_BLOCKED) }
            assertStopped(c)
            assertEquals("没有解除，只有停用", listOf(true), rebate)
            assertEquals(listOf("key-1", "key-2"), sentKeys())
            assertEquals("还是同一份请求", api.calls[0].call.body, api.calls[1].call.body)
            assertFalse("停用页没有【重试】", c.retry())
        }

    /** 新键生成成功：才解除，才有物料，用的是这一次的链接。 */
    @Test
    fun onlyTheSuccessOfANewKeyIsUsedAfterTheStop() =
        runTest {
            val c = lostThenStopped { api.transportFailure(0) }
            assertTrue(c.retry())
            runCurrent()
            assertEquals("问到之前不算解除", emptyList<Boolean>(), rebate)
            answer(1) { api.succeed(it) }
            assertEquals(SharePhase.READY, c.state.value.phase)
            assertEquals(
                "link-2",
                c.state.value.materials
                    ?.linkId,
            )
            assertEquals(listOf(false), rebate)
            assertEquals(listOf("key-1", "key-2"), sentKeys())
        }

    /** 每一种能重试的失败都一样，42901 等到时间再点也一样。 */
    @Test
    fun everyRetryableFailureFromBeforeTheStopIsAskedAgainWithANewKey() =
        runTest {
            val failures =
                listOf<Pair<String, (Int) -> Unit>>(
                    "40901" to { api.fail(it, 40901) },
                    "50303" to { api.fail(it, 50303) },
                    "42901" to { api.fail(it, 42901, disableMillis = WAIT_MILLIS) },
                    "不认识的码" to { api.fail(it, 59999) },
                )
            for ((name, fail) in failures) {
                val first = api.calls.size
                val c = lostThenStopped(fail)
                testScheduler.advanceTimeBy(WAIT_MILLIS + 1)
                runCurrent()
                assertTrue(name, c.retry())
                runCurrent()
                assertNotEquals(name, api.calls[first].call.idempotencyKey, api.calls[first + 1].call.idempotencyKey)
                c.leave()
            }
        }

    /** 请求还在途中就得知停用，随后断网：这个键也是停用之前发出的。 */
    @Test
    fun aRequestInFlightAtTheStopIsNotRetriedWithItsKey() =
        runTest {
            val c = controller()
            c.start()
            runCurrent()
            c.stop()
            api.transportFailure(0)
            runCurrent()
            assertTrue(c.retry())
            runCurrent()
            answer(1) { api.fail(it, ProductShareController.REBATE_BLOCKED) }
            assertStopped(c)
            assertEquals(listOf(true), rebate)
            assertEquals(listOf("key-1", "key-2"), sentKeys())
        }

    /** 停用之后才发的键断网了，重试照旧沿用它；又得知一次停用，才再换。 */
    @Test
    fun aKeySentAfterTheStopIsKeptForItsOwnRetries() =
        runTest {
            val c = lostThenStopped { api.transportFailure(0) }
            c.retry()
            runCurrent()
            api.transportFailure(1)
            runCurrent()
            c.retry()
            runCurrent()
            assertEquals(listOf("key-1", "key-2", "key-2"), sentKeys())
            api.transportFailure(2)
            runCurrent()
            c.stop()
            c.retry()
            runCurrent()
            assertEquals(listOf("key-1", "key-2", "key-2", "key-3"), sentKeys())
            assertEquals("断网不算答复", emptyList<Boolean>(), rebate)
        }

    /** 授权途中得知停用：授权后接着生成用的就是新键，它断网后的重试沿用它。 */
    @Test
    fun theKeyOfAContinuedRequestIsKeptWhenTheStopCameWhileAuthorizing() =
        runTest {
            val gate = CompletableDeferred<ShareAuthOutcome>()
            val c = needsAuthorization { _, _ -> gate.await() }
            c.authorize()
            runCurrent()
            c.stop()
            gate.complete(ShareAuthOutcome.Authorized)
            runCurrent()
            api.transportFailure(1)
            runCurrent()
            assertTrue(c.retry())
            runCurrent()
            assertEquals(listOf("key-1", "key-2", "key-2"), sentKeys())
        }

    /** 生成以 [lose] 收场，停在可以重试的失败；这时别的页问出了停用，这一页不动。 */
    private fun TestScope.lostThenStopped(lose: (Int) -> Unit): ProductShareController {
        val index = api.calls.size
        val c = controller()
        c.start()
        runCurrent()
        lose(index)
        runCurrent()
        val before = c.state.value
        assertEquals(ShareFailureKind.RETRY, before.failure?.kind)
        c.stop()
        assertEquals("失败的页照旧", before, c.state.value)
        return c
    }

    /** 服务端按幂等键答（BR-ATTR-10、契约 createShare）：第一次其实生成成功了，同一个键再来原样重放；别的键才是新的请求，由 [fresh] 答。 */
    private fun TestScope.answer(
        index: Int,
        fresh: (Int) -> Unit,
    ) {
        val replay = api.calls[index].call.idempotencyKey == api.calls[0].call.idempotencyKey
        if (replay) api.reply(index, ProductShareLogicTest.materials(linkId = "link-1")) else fresh(index)
        runCurrent()
    }

    private fun sentKeys(): List<String?> = api.calls.map { it.call.idempotencyKey }

    private fun assertStopped(c: ProductShareController) {
        val snap = c.state.value
        assertEquals(SharePhase.FAILED, snap.phase)
        assertEquals(ShareFailureKind.BLOCKED, snap.failure?.kind)
        assertEquals("error.30153", snap.failure?.textKey)
        assertNull(snap.materials)
        assertNull(snap.preview)
        assertNull(c.handoffPlan("basis"))
        assertTrue(c.selectedUrls().isEmpty())
    }

    // ---------------------------------------------------------------- 默认选中的图

    /** 默认图第一次没加载出来就不算选中；用户没动过选择时，重新取到了再算。 */
    @Test
    fun aDefaultImageCountsOnceItLoadsEvenAfterAFailure() =
        runTest {
            loaded = emptySet()
            val c = ready()
            assertEquals(emptyList<Int>(), c.state.value.selection)
            loaded = setOf(ProductShareLogicTest.IMG2)
            c.imagesChanged()
            assertEquals("第二张不是默认的", emptyList<Int>(), c.state.value.selection)
            loaded = setOf(ProductShareLogicTest.IMG1, ProductShareLogicTest.IMG2)
            c.imagesChanged()
            assertEquals(listOf(0), c.state.value.selection)
        }

    /** 用户自己选过之后，默认图再加载好也不改他的选择。 */
    @Test
    fun aLateDefaultImageDoesNotChangeTheUsersChoice() =
        runTest {
            loaded = setOf(ProductShareLogicTest.IMG2)
            val c = ready()
            c.toggleImage(1)
            loaded = null
            c.imagesChanged()
            assertEquals(listOf(1), c.state.value.selection)
        }

    private fun ticked(c: ProductShareController): Set<SharePart> =
        c.state.value.copyState
            ?.ticked
            .orEmpty()

    @Test
    fun rateLimitBlocksRetryUntilTheWindowEnds() =
        runTest {
            val c = controller()
            c.start()
            runCurrent()
            api.fail(0, 42901, disableMillis = 3_000)
            runCurrent()
            assertTrue(
                c.state.value.failure!!
                    .retryBlocked,
            )
            assertFalse(c.retry())
            testScheduler.advanceTimeBy(3_001)
            runCurrent()
            assertFalse(
                c.state.value.failure!!
                    .retryBlocked,
            )
            assertTrue(c.retry())
            runCurrent()
            assertEquals("key-1", api.calls[1].call.idempotencyKey)
        }

    @Test
    fun reenteringIsANewPageInstanceWithANewKeyAndProcessRestoreKeepsTheSavedKey() =
        runTest {
            val first = controller()
            first.start()
            runCurrent()
            api.succeed(0)
            runCurrent()
            first.leave()
            val second = controller()
            second.start()
            runCurrent()
            assertNotEquals(api.calls[0].call.idempotencyKey, api.calls[1].call.idempotencyKey)
            val restored = controller(restored = "saved-key")
            restored.start()
            runCurrent()
            assertEquals("saved-key", api.calls[2].call.idempotencyKey)
        }

    @Test
    fun lateResponsesAfterLeavingOrFromAnotherAccountAreDropped() =
        runTest {
            val c = controller()
            c.start()
            runCurrent()
            c.leave()
            assertTrue(api.cancelled.isNotEmpty())
            assertFalse(api.calls[0].ownership.stillOwned())
            api.succeed(0)
            runCurrent()
            assertEquals(SharePhase.GENERATING, c.state.value.phase)
            assertNull(c.state.value.materials)

            val other = controller()
            other.start()
            runCurrent()
            account = "u2"
            api.succeed(1)
            runCurrent()
            assertEquals(SharePhase.FAILED, other.state.value.phase)
            assertNull(other.state.value.materials)
            assertTrue(
                other.state.value.failure!!
                    .freshKey,
            )
            other.retry()
            runCurrent()
            assertEquals("u2", api.calls[2].call.expectedAccount)
            assertNotEquals(api.calls[1].call.idempotencyKey, api.calls[2].call.idempotencyKey)
        }

    @Test
    fun previewOpenAndCloseKeepsSelectionOrderAndEditedCopy() =
        runTest {
            val c = ready()
            c.toggleImage(1)
            c.toggleImage(0)
            c.toggleImage(0)
            c.startEdit()
            c.updateDraft("我的话")
            c.commitEdit()
            val before = c.state.value
            assertEquals(listOf(1, 0), before.selection)
            c.openPreview(1)
            assertEquals(1, c.state.value.preview)
            // 在预览里勾选 / 取消同一份选择
            c.toggleImage(1)
            c.toggleImage(1)
            c.closePreview()
            val after = c.state.value
            assertNull(after.preview)
            assertEquals(listOf(0, 1), after.selection)
            assertEquals(before.copyState, after.copyState)
            assertEquals("我的话", after.copyState?.edited)
            assertEquals(1, api.calls.size)
            // 越界不开
            c.openPreview(7)
            assertNull(c.state.value.preview)
        }

    @Test
    fun handoffSendsImagesInTickOrderWithTheCurrentCopyAndTextOnlyWhenNoneSelected() =
        runTest {
            val c = ready()
            val store = ShareImageStore(FakeFetcher(), { it.decodeToString() }, backgroundScope)
            val handoff = RecordingHandoff()
            val runner = ShareHandoffRunner(c, store) { handoff }
            // 先选第 2 张再选第 1 张：交出去是 [2, 1]
            c.toggleImage(0)
            c.toggleImage(1)
            c.toggleImage(0)
            c.startEdit()
            c.updateDraft("编辑后的正文")
            c.commitEdit()
            val before = c.state.value
            assertEquals(ShareHandoffOutcome.HANDED_OFF, runner.run("basis"))
            val payload = handoff.payloads.single()
            assertEquals(listOf("img2", "img1"), payload.images.map { it.decodeToString() })
            assertEquals(c.fullText("basis"), payload.text)
            assertTrue(payload.text.startsWith("编辑后的正文\n"))
            // 用户取消系统面板：本页状态不变
            assertEquals(before, c.state.value)
            // 全不选：只交文字
            c.toggleImage(1)
            c.toggleImage(0)
            assertEquals(ShareHandoffOutcome.HANDED_OFF, runner.run("basis"))
            assertTrue(handoff.payloads[1].images.isEmpty())
            assertEquals(c.fullText("basis"), handoff.payloads[1].text)
        }

    @Test
    fun anImageThatCannotBeDecodedIsDiscardedSoARetryDownloadsItAgain() =
        runTest {
            val fetcher = FakeFetcher(failing = setOf(ProductShareLogicTest.IMG2))
            var good = false
            val store = ShareImageStore(fetcher, { bytes -> bytes.decodeToString().takeIf { good } }, backgroundScope)
            store.request(listOf(ProductShareLogicTest.IMG1, ProductShareLogicTest.IMG2))
            runCurrent()
            assertEquals("没取到的不用丢", listOf(ProductShareLogicTest.IMG1), fetcher.discarded)
            assertEquals(ShareImageEntry.Failed, store.entries.value[ProductShareLogicTest.IMG1])
            good = true
            store.retry(ProductShareLogicTest.IMG1)
            runCurrent()
            assertTrue(store.entries.value[ProductShareLogicTest.IMG1] is ShareImageEntry.Ready)
            assertEquals("好图留着", 1, fetcher.discarded.size)
        }

    @Test
    fun handoffIsRefusedWhileEditingOrWhenASelectedImageCannotBeFetched() =
        runTest {
            val c = ready()
            val handoff = RecordingHandoff()
            val broken = ShareImageStore(FakeFetcher(failing = setOf(ProductShareLogicTest.IMG2)), { it.decodeToString() }, backgroundScope)
            val runner = ShareHandoffRunner(c, broken) { handoff }
            c.toggleImage(1)
            assertEquals(ShareHandoffOutcome.IMAGES_NOT_READY, runner.run("basis"))
            c.startEdit()
            assertEquals(ShareHandoffOutcome.NOT_READY, runner.run("basis"))
            assertTrue(handoff.payloads.isEmpty())
            val shown = ShareImageStore(FakeFetcher(), { it.decodeToString() }, backgroundScope)
            shown.request(listOf(ProductShareLogicTest.IMG1))
            runCurrent()
            val entry = shown.entries.value[ProductShareLogicTest.IMG1] as ShareImageEntry.Ready<String>
            // 显示与交接是同一份字节
            assertArrayEquals(entry.bytes, shown.bytes(ProductShareLogicTest.IMG1))
        }

    private fun TestScope.ready(): ProductShareController {
        val c = controller()
        c.start()
        runCurrent()
        api.succeed(api.calls.lastIndex)
        runCurrent()
        assertEquals(SharePhase.READY, c.state.value.phase)
        return c
    }

    private class FakeFetcher(
        private val failing: Set<String> = emptySet(),
    ) : ShareImageFetcher {
        val discarded = mutableListOf<String>()

        override suspend fun discard(url: String) {
            discarded += url
        }

        override suspend fun fetch(url: String): ByteArray? =
            when {
                url in failing -> null
                url == ProductShareLogicTest.IMG1 -> "img1".encodeToByteArray()
                url == ProductShareLogicTest.IMG2 -> "img2".encodeToByteArray()
                else -> null
            }
    }

    private class RecordingHandoff : ShareHandoff {
        val payloads = mutableListOf<SharePayload>()

        override suspend fun handOff(payload: SharePayload): Boolean {
            payloads += payload
            return true
        }
    }

    private class Pending(
        val call: ApiCall,
        val ownership: CallOwnership,
        val result: CompletableDeferred<ApiResult>,
    )

    private class FakeApi : PageApi {
        val calls = mutableListOf<Pending>()
        val cancelled = mutableListOf<CallOwnership>()

        override suspend fun send(call: ApiCall): ApiResult {
            val pending = Pending(call, call.ownership!!, CompletableDeferred())
            calls += pending
            return pending.result.await()
        }

        override fun cancelOwned(owner: CallOwnership) {
            cancelled += owner
        }

        override fun epochs(): CallEpochs = CallEpochs(0, 0)

        fun succeed(
            index: Int,
            link: Boolean = false,
        ) {
            val data = ProductShareLogicTest.materials(link = link, linkId = "link-${index + 1}")
            calls[index].result.complete(ApiResult.Success(data, TRACE, null))
        }

        fun reply(
            index: Int,
            data: JsonObject,
        ) {
            calls[index].result.complete(ApiResult.Success(data, TRACE, null))
        }

        fun transportFailure(index: Int) {
            calls[index].result.complete(ApiResult.TransportFailure("disconnect", null, calls[index].call.idempotencyKey, false))
        }

        fun fail(
            index: Int,
            code: Int,
            disableMillis: Long? = null,
            reason: String? = null,
        ) {
            val kind = if (disableMillis != null) ErrorEffectKind.DISABLE_BUTTON else ErrorEffectKind.PAGE_ACTION
            val effect = ErrorEffect(code, kind, ReplayMode.NONE, registerPending = false, disableMillis = disableMillis)
            val data =
                JsonObject(
                    listOfNotNull("platform" to "taobao", reason?.let { "reason" to it }).associate {
                        it.first to
                            JsonPrimitive(it.second)
                    },
                )
            calls[index].result.complete(ApiResult.Failure(code, "", data, TRACE, effect, calls[index].call.idempotencyKey))
        }
    }

    private companion object {
        const val TRACE = "trace-000789"
        const val WAIT_MILLIS = 3_000L
    }
}
