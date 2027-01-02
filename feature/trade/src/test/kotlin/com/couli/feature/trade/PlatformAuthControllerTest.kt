package com.couli.feature.trade

import com.couli.core.network.SessionIdentity
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 不经购买的平台授权（BR-ID-17 细则、BR-ID-18）：先出说明，用户同意才发起；有没有授权只看服务端；换了人、离开页面就作废；不打开任何购买链接。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("TooManyFunctions") // 每种结局一条
class PlatformAuthControllerTest {
    private val api = FakeTradeApi()
    private val ports = FakePorts(appLaunches = true)
    private val web = FakeWebCode()
    private var who = SessionIdentity(known = true, account = "u1", loginEpoch = 1, partition = null)
    private var overlays = 0
    private var keys = 0

    private fun TestScope.controller(): PlatformAuthController {
        val executor = TradeJumpExecutor(ports, FakeBaichuan(), {}, { 0L }, { TradeFixtures.NOW })
        return PlatformAuthController(api, executor, ports, web, FakeBaichuan(), { who }, { overlays += 1 }) { "bind-${++keys}" }
            .also { it.onForeground() }
    }

    private fun TestScope.start(
        controller: PlatformAuthController,
        platform: String = "taobao",
    ): Deferred<PlatformAuthResult> = backgroundScope.async { controller.authorize(platform) }.also { runCurrent() }

    private fun TestScope.answer(
        operation: String,
        data: String,
    ) {
        api.succeed(api.last(operation), data)
        runCurrent()
    }

    private fun TestScope.agree(controller: PlatformAuthController) {
        controller.agree()
        runCurrent()
    }

    @Test
    fun nothingIsSentUntilTheUserAgreesAndOnlyTheServerDecides() =
        runTest {
            val c = controller()
            val result = start(c)
            assertEquals("taobao", c.sheet.value?.platform)
            assertEquals(OpenPurchaseController.OVERLAY_AUTH_SHEET, c.overlay)
            assertEquals(1, overlays)
            assertTrue(api.calls.isEmpty())

            agree(c)
            c.agree()
            runCurrent()
            assertEquals("进行中再点不重复取地址", 1, api.calls.size)
            assertEquals(OpenPurchaseController.OVERLAY_AUTH_JUMP, c.overlay)
            answer(TradeOperations.GET_UNION_AUTH_URL, TAOBAO)
            val bind = api.last(TradeOperations.BIND_UNION).call
            assertEquals("bind-1", bind.idempotencyKey)
            assertEquals("u1", bind.expectedAccount)
            assertFalse("绑定没回来就没有结局", result.isCompleted)
            answer(TradeOperations.BIND_UNION, """{"platform":"taobao","status":"active"}""")
            assertEquals(PlatformAuthResult.Authorized, result.await())
            assertNull(c.sheet.value)
            assertNull(c.overlay)
            assertTrue(api.ops().none { it == TradeOperations.OPEN_LINK })
        }

    @Test
    fun closingTheExplanationCancelsButNotWhileWorking() =
        runTest {
            val c = controller()
            val first = start(c)
            c.dismiss()
            assertEquals(PlatformAuthResult.Cancelled, first.await())
            assertTrue(api.calls.isEmpty())

            val second = start(c)
            agree(c)
            c.dismiss()
            runCurrent()
            assertFalse("授权进行中不能关", second.isCompleted)
        }

    @Test
    fun cancellingInTheAuthorizationPageIsNotAFailure() =
        runTest {
            web.result = AuthStepResult.Cancelled
            val c = controller()
            val result = start(c)
            agree(c)
            answer(TradeOperations.GET_UNION_AUTH_URL, TAOBAO)
            assertEquals(PlatformAuthResult.Cancelled, result.await())
            assertTrue(api.ops().none { it == TradeOperations.BIND_UNION })
        }

    /** 服务端说明了原因、再授权也没用的带上业务码；取授权地址和提交绑定两处一样。其余业务码是没成功，限流要等，服务出错是查不到。 */
    @Test
    fun refusalsKeepTheirCodeWhereverTheyComeFrom() =
        runTest {
            val answers =
                listOf(
                    Triple(30101, UNAVAILABLE, PlatformAuthResult.Refused(30101, "auth_unavailable")),
                    Triple(30102, UNAVAILABLE, PlatformAuthResult.Refused(30102, "auth_unavailable")),
                    Triple(30103, "{}", PlatformAuthResult.Refused(30103)),
                    Triple(30151, "{}", PlatformAuthResult.Refused(30151)),
                    Triple(30153, "{}", PlatformAuthResult.Refused(30153)),
                    Triple(30101, "{}", PlatformAuthResult.Failed),
                    Triple(20001, "{}", PlatformAuthResult.Failed),
                    Triple(42901, "{}", PlatformAuthResult.RateLimited(DEFAULT_WAIT_MILLIS)),
                    Triple(50303, "{}", PlatformAuthResult.Unknown),
                )
            for (binding in listOf(false, true)) {
                for ((code, data, expected) in answers) {
                    val c = controller()
                    val result = start(c)
                    agree(c)
                    if (binding) answer(TradeOperations.GET_UNION_AUTH_URL, TAOBAO)
                    api.fail(api.last(if (binding) TradeOperations.BIND_UNION else TradeOperations.GET_UNION_AUTH_URL), code, data)
                    runCurrent()
                    assertEquals("$code $data 绑定=$binding", expected, result.await())
                    assertNull("说明已经关掉", c.sheet.value)
                }
            }
        }

    /** 限流带上还要等多久（BR-TEXT-14：按 Retry-After，没有就是 5 秒）；取地址、提交绑定、回来查状态三处一样。 */
    @Test
    fun rateLimitingSaysHowLongToWaitWhereverItComesFrom() =
        runTest {
            val steps =
                listOf(
                    "taobao" to TradeOperations.GET_UNION_AUTH_URL,
                    "taobao" to TradeOperations.BIND_UNION,
                    "pdd" to TradeOperations.LIST_UNION_BINDINGS,
                )
            for ((platform, limited) in steps) {
                for ((header, expected) in listOf(3_000L to 3_000L, null to DEFAULT_WAIT_MILLIS)) {
                    val c = controller()
                    val result = start(c, platform)
                    agree(c)
                    if (limited != TradeOperations.GET_UNION_AUTH_URL) {
                        answer(TradeOperations.GET_UNION_AUTH_URL, if (platform == "pdd") PDD else TAOBAO)
                    }
                    if (platform == "pdd") {
                        c.onBackground()
                        c.onForeground()
                        runCurrent()
                    }
                    api.fail(api.last(limited), 42901, disableMillis = header)
                    runCurrent()
                    assertEquals("$limited 等待=$header", PlatformAuthResult.RateLimited(expected), result.await())
                    assertNull("说明已经关掉", c.sheet.value)
                }
            }
        }

    /** 拼多多：去授权后回到前台查一次绑定状态，只有 active 算授权了。 */
    @Test
    fun pinduoduoAsksTheServerAfterComingBack() =
        runTest {
            mapOf(
                "active" to PlatformAuthResult.Authorized,
                "unbound" to PlatformAuthResult.Cancelled,
                "blocked" to PlatformAuthResult.Refused(30153),
            ).forEach { (status, expected) ->
                val c = controller()
                val result = start(c, "pdd")
                agree(c)
                answer(TradeOperations.GET_UNION_AUTH_URL, PDD)
                assertTrue(
                    "还没回来不查",
                    api.calls
                        .last()
                        .call.operationId != TradeOperations.LIST_UNION_BINDINGS,
                )
                c.onBackground()
                c.onForeground()
                runCurrent()
                answer(TradeOperations.LIST_UNION_BINDINGS, """{"items":[{"platform":"pdd","status":"$status"}]}""")
                assertEquals(status, expected, result.await())
                assertTrue("不替用户绑定", api.ops().none { it == TradeOperations.BIND_UNION })
            }
        }

    /** 取授权地址时进了后台：不从后台拉起，说明回到可点。 */
    @Test
    fun nothingIsLaunchedFromTheBackground() =
        runTest {
            val c = controller()
            start(c, "pdd")
            agree(c)
            c.onBackground()
            answer(TradeOperations.GET_UNION_AUTH_URL, PDD)
            assertTrue(ports.launched.isEmpty())
            assertEquals(false, c.sheet.value?.busy)
        }

    /** 两个页面各有一个半屏：新页先到前台、旧页后离开，或者旧页露了一下又收回去，新页照样能发起；都离开了才算后台。 */
    @Test
    fun eachPageOnlyAnswersForItself() =
        runTest {
            val c = controller()
            c.onBackground()
            c.onForeground("below")
            c.onForeground("above")
            c.onBackground("below")
            start(c)
            agree(c)
            assertEquals(1, api.calls.size)
            c.onForeground("below")
            c.onBackground("below")
            answer(TradeOperations.GET_UNION_AUTH_URL, TAOBAO)
            assertTrue("页面动过，这次的许可作废", web.urls.isEmpty())
            c.onBackground("above")
            agree(c)
            assertEquals("都不在前台，不发起", 1, api.calls.size)
            c.onForeground("above")
            agree(c)
            assertEquals("再点一次照常发起", 2, api.calls.size)
            answer(TradeOperations.GET_UNION_AUTH_URL, TAOBAO)
            assertEquals(1, web.urls.size)
        }

    @Test
    fun anotherLoginEndsTheAttempt() =
        runTest {
            val c = controller()
            val before = start(c)
            who = who.copy(loginEpoch = 2)
            agree(c)
            assertEquals(PlatformAuthResult.Cancelled, before.await())
            assertTrue("换了人就不发起", api.calls.isEmpty())

            val during = start(c)
            agree(c)
            who = who.copy(loginEpoch = 3)
            answer(TradeOperations.GET_UNION_AUTH_URL, TAOBAO)
            assertEquals(PlatformAuthResult.Cancelled, during.await())
            assertTrue(web.urls.isEmpty())
        }

    @Test
    fun leavingThePageClosesItAndAllowsTheNextOne() =
        runTest {
            val c = controller()
            val first = start(c)
            assertEquals("同一时刻只有一次", PlatformAuthResult.Cancelled, c.authorize("taobao"))
            first.cancel()
            runCurrent()
            assertNull(c.sheet.value)
            start(c)
            assertEquals("taobao", c.sheet.value?.platform)
        }

    @Test
    fun withoutAKnownMemberItDoesNotStart() =
        runTest {
            who = SessionIdentity(known = false, account = null, loginEpoch = 1, partition = null)
            val c = controller()
            assertEquals(PlatformAuthResult.Unknown, c.authorize("taobao"))
            assertNull(c.sheet.value)
            assertEquals(0, overlays)
        }

    private companion object {
        const val DEFAULT_WAIT_MILLIS = 5_000L
        const val UNAVAILABLE = """{"reason":"auth_unavailable"}"""
        const val TAOBAO = """{"auth_url":"https://oauth.example.test/a","state":"st_9","auth_methods":["web_code"]}"""
        const val PDD =
            """{"auth_jump":{"primary":{"type":"scheme","value":"demo-app://auth"},"fallbacks":[],
            "expire_at":"2099-01-01T00:00:00+08:00"}}"""
    }
}
