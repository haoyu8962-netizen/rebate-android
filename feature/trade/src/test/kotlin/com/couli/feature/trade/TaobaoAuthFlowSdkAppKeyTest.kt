package com.couli.feature.trade

import com.couli.core.network.CallOwnership
import com.couli.core.tradejump.BaichuanAuthResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TB-APP-AUTH-AND 计划 §4.6、§7 第 2 行；D10-3711 定一（字段名 sdk_app_key）、D10-3717 Q4 / Q11。
 *
 * - 选方式：sdk_token 算「本端能执行」要同时有 supportsSdkToken、state、**非空字符串的 sdk_app_key**（与 web_code 要有 auth_url 同一写法）；
 *   没有、为空、空白、不是字符串时退到下发列表里的下一种（web_code），列表里没有别的就不能执行；
 * - 执行：把 sdk_app_key 原样交给 BaichuanAdapter.authorize(appKey)；30104 恢复后用刷新回来的 data 里的 key；
 * - 结局：SDK 取消 → Cancelled、SDK 失败 → Failed，都不发 bindings；
 * - Q4（B6）：SDK 报错之后，同一个发起页（控制器实例，[TaobaoAuthSession]）的下一次授权先排除 sdk_token；用户取消不排除；
 *   换一个页面（新的控制器实例）即新会话，sdk_token 照常可选。购买页与授权管理页各钉一条。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TaobaoAuthFlowSdkAppKeyTest {
    private val api = FakeTradeApi()
    private val web = FakeWebCode()
    private val baichuan = FakeBaichuan(available = true, sdkToken = true, auth = BaichuanAuthResult.Token("fixture-sdk-token", 7200))
    private val env = FakeEnv()
    private var keySeq = 0

    private fun flow(session: TaobaoAuthSession = TaobaoAuthSession()): TaobaoAuthFlow =
        TaobaoAuthFlow(
            api = api,
            webCode = web,
            baichuan = baichuan,
            keyGenerator = {
                keySeq += 1
                "bind-key-$keySeq"
            },
            owner = { CallOwnership(api.epochs()) { true } },
            alive = { true },
            installed = { "unknown" },
            session = session,
        )

    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    /** 授权上下文；[keyJson] 是 sdk_app_key 的 JSON 值原文（null 为不带这个字段）。 */
    private fun context(
        keyJson: String? = "\"$APP_KEY\"",
        methods: String = """["sdk_token","web_code"]""",
        state: String = "st_01",
    ): JsonObject {
        val key = keyJson?.let { ""","sdk_app_key":$it""" }.orEmpty()
        return obj("""{"auth_url":"$AUTH_URL","state":"$state","auth_methods":$methods$key}""")
    }

    private fun binds() = api.calls.filter { it.call.operationId == TradeOperations.BIND_UNION }

    private fun bodyOf(pending: FakeTradeApi.Pending): JsonObject = obj(pending.call.body!!)

    private fun JsonObject.str(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun TestScope.launchFlow(
        f: TaobaoAuthFlow,
        data: JsonObject,
    ) = backgroundScope.async { f.run("taobao", data) }.also { runCurrent() }

    // ---------------------------------------------------------------- 选方式

    @Test
    fun p01_withAnAppKeySdkTokenIsPickedAndTheKeyIsPassedVerbatim() =
        runTest {
            val data = context(keyJson = "\"  key-01  \"")
            assertEquals(AuthMethodPicker.SDK_TOKEN, flow().pick("taobao", data))
            launchFlow(flow(), data)
            assertEquals("sdk_app_key 原样交给 authorize（不 trim）", listOf("  key-01  "), baichuan.appKeys)
            assertEquals("sdk_token", bodyOf(binds().single()).str("auth_method"))
            assertTrue("没走 web_code", web.urls.isEmpty())
        }

    @Test
    fun p02_withoutAUsableAppKeySdkTokenIsNotExecutableAndFallsBackToWebCode() =
        runTest {
            for (keyJson in listOf(null, "\"\"", "\"   \"", "123", "true", "null", "{}", "[\"k\"]")) {
                assertEquals(
                    "sdk_app_key=$keyJson：sdk_token 不能执行，退到下一种",
                    AuthMethodPicker.WEB_CODE,
                    flow().pick("taobao", context(keyJson = keyJson)),
                )
                assertNull(
                    "sdk_app_key=$keyJson 且只下发 sdk_token：本端没有能执行的方式",
                    flow().pick("taobao", context(keyJson = keyJson, methods = """["sdk_token"]""")),
                )
            }
        }

    @Test
    fun p03_runningWithoutAnAppKeyNeverCallsTheSdk() =
        runTest {
            launchFlow(flow(), context(keyJson = null))
            assertEquals("没有 key：不调 SDK", 0, baichuan.authorizations)
            assertEquals("改走 web_code", listOf(AUTH_URL), web.urls)
            assertEquals("web_code", bodyOf(binds().single()).str("auth_method"))
        }

    @Test
    fun p04_after30104TheKeyFromTheRefreshedDataIsUsed() =
        runTest {
            val running = launchFlow(flow(), context(keyJson = "\"key-01\""))
            api.fail(binds().single(), 30104, "{}")
            runCurrent()
            api.succeed(api.last(TradeOperations.GET_UNION_AUTH_URL), context(keyJson = "\"key-02\"", state = "st_02").toString())
            runCurrent()
            assertEquals("30104 之后用新 data 里的 key", listOf("key-01", "key-02"), baichuan.appKeys)
            assertEquals("st_02", bodyOf(binds().last()).str("state"))
            api.succeed(binds().last(), """{"platform":"taobao","status":"active"}""")
            runCurrent()
            assertEquals(TaobaoAuthOutcome.Bound, running.getCompleted())
        }

    @Test
    fun p05_after30104WithoutAKeyInTheRefreshedDataItFallsBackToWebCode() =
        runTest {
            launchFlow(flow(), context(keyJson = "\"key-01\""))
            api.fail(binds().single(), 30104, "{}")
            runCurrent()
            api.succeed(api.last(TradeOperations.GET_UNION_AUTH_URL), context(keyJson = null, state = "st_02").toString())
            runCurrent()
            assertEquals("刷新回来没有 key：不再调 SDK", 1, baichuan.authorizations)
            assertEquals(listOf(AUTH_URL), web.urls)
            assertEquals("web_code", bodyOf(binds().last()).str("auth_method"))
        }

    @Test
    fun p06_sdkCancelAndFailEndLocallyWithoutBindings() =
        runTest {
            baichuan.auth = BaichuanAuthResult.Cancelled
            val cancelled = launchFlow(flow(), context())
            assertEquals(TaobaoAuthOutcome.Cancelled, cancelled.getCompleted())
            baichuan.auth = BaichuanAuthResult.Failed
            val failed = launchFlow(flow(), context())
            assertEquals(TaobaoAuthOutcome.Failed, failed.getCompleted())
            assertEquals("两次都真的走了 SDK、带着 key", listOf(APP_KEY, APP_KEY), baichuan.appKeys)
            assertTrue("取消、失败都不发 bindings", binds().isEmpty())
        }

    // ---------------------------------------------------------------- Q4：B6 重试排除 sdk_token

    @Test
    fun q01_afterAnSdkFailureTheSameSessionPicksTheNextMethod() =
        runTest {
            val session = TaobaoAuthSession()
            baichuan.auth = BaichuanAuthResult.Failed
            assertEquals(TaobaoAuthOutcome.Failed, launchFlow(flow(session), context()).getCompleted())
            assertEquals("SDK 报错：本会话排除 sdk_token", setOf(AuthMethodPicker.SDK_TOKEN), session.excluded)
            baichuan.auth = BaichuanAuthResult.Token("fixture-sdk-token", 7200)
            assertEquals("同一会话的下一次授权先排除 sdk_token", AuthMethodPicker.WEB_CODE, flow(session).pick("taobao", context()))
            launchFlow(flow(session), context())
            assertEquals("没有再调 SDK", 1, baichuan.authorizations)
            assertEquals(listOf(AUTH_URL), web.urls)
            assertNull(
                "本会话只下发 sdk_token：没有能执行的方式",
                flow(session).pick("taobao", context(methods = """["sdk_token"]""")),
            )
        }

    @Test
    fun q02_aUserCancelDoesNotExcludeSdkToken() =
        runTest {
            val session = TaobaoAuthSession()
            baichuan.auth = BaichuanAuthResult.Cancelled
            launchFlow(flow(session), context())
            assertTrue("取消不排除", session.excluded.isEmpty())
            assertEquals(AuthMethodPicker.SDK_TOKEN, flow(session).pick("taobao", context()))
        }

    @Test
    fun q03_aNewSessionStartsWithSdkTokenAgain() =
        runTest {
            baichuan.auth = BaichuanAuthResult.Failed
            launchFlow(flow(TaobaoAuthSession()), context())
            assertEquals("新会话（新页面）不受上一页影响", AuthMethodPicker.SDK_TOKEN, flow(TaobaoAuthSession()).pick("taobao", context()))
        }

    private fun TestScope.purchaseController(): OpenPurchaseController {
        val executor = TradeJumpExecutor(FakePorts(), baichuan, { }, { testScheduler.currentTime }, { TradeFixtures.NOW })
        return OpenPurchaseController(
            api = api,
            executor = executor,
            ports = FakePorts(),
            env = env,
            pending = MemoryPurchasePending(),
            counter = AuthSheetCounter(),
            tips = JumpTipService(api) { "session" },
            webCode = web,
            baichuan = baichuan,
            scope = backgroundScope,
            clock = { testScheduler.currentTime },
            keyGenerator = {
                keySeq += 1
                "key-$keySeq"
            },
            browserNoticeMillis = 0L,
        )
    }

    private fun opens() = api.calls.filter { it.call.operationId == TradeOperations.OPEN_LINK }

    @Test
    fun q04_purchasePageRetryAfterAnSdkFailureUsesWebCodeOnTheSameControllerOnly() =
        runTest {
            baichuan.auth = BaichuanAuthResult.Failed
            val c = purchaseController()
            env.card = TradeFixtures.card()
            c.buy(env.card!!, null)
            runCurrent()
            api.fail(opens().last(), 30101, context().toString())
            runCurrent()
            assertEquals(PurchaseDialog.AuthSheet("taobao"), c.state.value.dialog)
            c.authorize()
            runCurrent()
            assertEquals("先走 sdk_token", 1, baichuan.authorizations)
            assertEquals("SDK 报错：授权失败二选一", PurchaseDialog.AuthDeclined("taobao", failed = true), c.state.value.dialog)
            // 【重试】：同一个控制器实例
            c.retryPurchase()
            runCurrent()
            api.fail(opens().last(), 30101, context(state = "st_02").toString())
            runCurrent()
            assertEquals(PurchaseDialog.AuthSheet("taobao"), c.state.value.dialog)
            c.authorize()
            runCurrent()
            assertEquals("同一页的重试不再走 sdk_token", 1, baichuan.authorizations)
            assertEquals("改走 web_code", listOf(AUTH_URL), web.urls)

            // 新页面（新的控制器实例）：sdk_token 照常可选
            baichuan.auth = BaichuanAuthResult.Token("fixture-sdk-token", 7200)
            val other = purchaseController()
            other.buy(env.card!!, null)
            runCurrent()
            api.fail(opens().last(), 30101, context(state = "st_03").toString())
            runCurrent()
            other.authorize()
            runCurrent()
            assertEquals("新页面先走 sdk_token", 2, baichuan.authorizations)
        }

    private fun TestScope.authManageController(): AuthManageController {
        val executor = TradeJumpExecutor(FakePorts(), baichuan, { }, { 0L }, { TradeFixtures.NOW })
        return AuthManageController(
            api,
            executor,
            FakePorts(),
            web,
            baichuan,
            backgroundScope,
            {
                keySeq += 1
                "bind-key-$keySeq"
            },
            { testScheduler.currentTime },
        )
    }

    @Test
    fun q05_authManageRetryAfterAnSdkFailureUsesWebCodeOnTheSameControllerOnly() =
        runTest {
            baichuan.auth = BaichuanAuthResult.Failed
            val c = authManageController()
            c.load()
            runCurrent()
            api.succeed(api.calls.last(), """{"items":[{"platform":"taobao","status":"unbound"}]}""")
            runCurrent()
            c.authorize("taobao")
            runCurrent()
            api.succeed(api.last(TradeOperations.GET_UNION_AUTH_URL), context().toString())
            runCurrent()
            assertEquals("先走 sdk_token", 1, baichuan.authorizations)
            assertEquals(
                AuthManageController.AUTH_FAILED_KEY,
                c.state.value.toast
                    ?.key,
            )
            assertNull(c.state.value.busyPlatform)
            c.authorize("taobao")
            runCurrent()
            api.succeed(api.last(TradeOperations.GET_UNION_AUTH_URL), context(state = "st_02").toString())
            runCurrent()
            assertEquals("同一页再点【去授权】不再走 sdk_token", 1, baichuan.authorizations)
            assertEquals("改走 web_code", listOf(AUTH_URL), web.urls)
        }

    private companion object {
        const val APP_KEY = "fixture-sdk-app-key"
        const val AUTH_URL = "https://oauth.example.test/a"
    }
}
