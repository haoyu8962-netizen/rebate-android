package com.couli.feature.trade

import com.couli.core.tradejump.BaichuanAuthResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

// TB-APP-AUTH-AND，D10-3745 ④：授权管理页上 SDK 判了取消（超时）之后晚到的令牌（AuthManageController.onLateSdkToken）。
// - 授权管理页没有二选一：判了取消就直接丢弃，返回 false（与 SdkBaichuanAdapter 的 lateToken 同口径：false 是丢弃）；
// - 不发 bindings、不刷新本页、不提示；用户再点一次【去授权】是新的一次授权：重新调 SDK，提交的是新令牌和新 state，旧令牌没有被存下来用。
// 购买页那一侧见 OpenPurchaseSdkLateTokenTest。
@OptIn(ExperimentalCoroutinesApi::class)
class AuthManageSdkLateTokenTest {
    private val api = FakeTradeApi()
    private val ports = FakePorts()
    private val web = FakeWebCode()
    private val baichuan = FakeBaichuan(available = true, sdkToken = true, auth = BaichuanAuthResult.Cancelled)
    private var keySeq = 0
    private var member: String? = MEMBER_A

    private fun TestScope.controller(): AuthManageController {
        val executor = TradeJumpExecutor(ports, baichuan, { }, { 0L }, { TradeFixtures.NOW })
        return AuthManageController(
            api,
            executor,
            ports,
            web,
            baichuan,
            backgroundScope,
            {
                keySeq += 1
                "bind-key-$keySeq"
            },
            { testScheduler.currentTime },
            account = { member },
        )
    }

    private fun binds() = api.calls.filter { it.call.operationId == TradeOperations.BIND_UNION }

    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun JsonObject.raw(key: String): String? = (get(key) as? JsonPrimitive)?.content

    // auth-url 的授权上下文：先 sdk_token 后 web_code，带下发的联盟 appkey（sdk_token 要有它才算本端能执行）。
    private fun authContext(state: String): String =
        """{"auth_url":"$AUTH_URL","state":"$state","auth_methods":["sdk_token","web_code"],"sdk_app_key":"$APP_KEY"}"""

    // 点淘宝【去授权】→ auth-url → SDK（判取消或给令牌）。
    private fun TestScope.tapAuthorize(
        c: AuthManageController,
        state: String,
    ) {
        c.authorize("taobao")
        runCurrent()
        api.succeed(api.last(TradeOperations.GET_UNION_AUTH_URL), authContext(state))
        runCurrent()
    }

    @Test
    fun m01_aLateTokenAfterTheAuthManagePageJudgedCancelIsDroppedAndNotKept() =
        runTest {
            val c = controller()
            c.load()
            runCurrent()
            api.succeed(api.calls.single(), """{"items":[{"platform":"taobao","status":"unbound"}]}""")
            runCurrent()
            tapAuthorize(c, state = "st_01")
            assertEquals("先走 sdk_token", 1, baichuan.authorizations)
            assertEquals("判取消不发 bindings", 0, binds().size)
            assertNull("判取消：【去授权】复原", c.state.value.busyPlatform)
            val calls = api.calls.size
            val before = c.state.value
            assertFalse("判了取消之后晚到的令牌：直接丢弃", c.onLateSdkToken(BaichuanAuthResult.Token(LATE_TOKEN, 7200)))
            runCurrent()
            assertEquals("不发 bindings", 0, binds().size)
            assertEquals("不刷新本页、没有别的请求", calls, api.calls.size)
            assertEquals("页面状态不变（没有提示，仍是未授权、可再点）", before, c.state.value)
            // 用户再点一次【去授权】：新的一次授权，重新调 SDK，提交的是新令牌和新 state
            baichuan.auth = BaichuanAuthResult.Token(NEW_TOKEN, 3600)
            tapAuthorize(c, state = "st_02")
            assertEquals("重新调 SDK", 2, baichuan.authorizations)
            assertEquals(1, binds().size)
            val body = obj(binds().single().call.body!!)
            assertEquals("sdk_token", body.raw("auth_method"))
            assertEquals(NEW_TOKEN, body.raw("access_token"))
            assertEquals("st_02", body.raw("state"))
        }

    /** 点【去授权】之后换了账号：取授权地址固定在点的人身上，之后不再往下走到绑定，新账号也看不到提示。 */
    @Test
    fun m02_anAuthorizationStopsBeforeBindingAfterTheAccountChanged() =
        runTest {
            val c = controller()
            c.load()
            runCurrent()
            api.succeed(api.calls.single(), """{"items":[{"platform":"taobao","status":"unbound"}]}""")
            runCurrent()
            baichuan.auth = BaichuanAuthResult.Token(NEW_TOKEN, 3600)
            c.authorize("taobao")
            runCurrent()
            val url = api.last(TradeOperations.GET_UNION_AUTH_URL)
            assertEquals(MEMBER_A, url.call.expectedAccount)
            member = MEMBER_B
            api.succeed(url, authContext("st_03"))
            runCurrent()
            assertEquals("换了账号：没有 bindings 请求", 0, binds().size)
            assertEquals("不替新账号拉起授权", 0, baichuan.authorizations)
            assertNull("【去授权】复原", c.state.value.busyPlatform)
            assertNull("不提示", c.state.value.toast)
        }

    private companion object {
        const val MEMBER_A = "fixture-member-a"
        const val MEMBER_B = "fixture-member-b"
        const val APP_KEY = "fixture-sdk-app-key"
        const val AUTH_URL = "https://oauth.example.test/a"
        const val LATE_TOKEN = "fixture-late-sdk-token"
        const val NEW_TOKEN = "fixture-new-sdk-token"
    }
}
