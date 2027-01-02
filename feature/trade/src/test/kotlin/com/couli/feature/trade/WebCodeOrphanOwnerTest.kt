package com.couli.feature.trade

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiClientPageApi
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ClientIdentity
import com.couli.core.network.DeviceCredentials
import com.couli.core.network.HeaderNames
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.PageApi
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.SessionIdentity
import com.couli.core.network.SessionScopeRaw
import com.couli.core.network.UpdateRaw
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 没有页面等着的淘宝授权回跳归哪一次登录（BR-ID-10「切换账号时清除」、BR-ID-17；03 §4.2「固定账号核对」「身份未知默认不发」、§4.5）：
 * 绑定只以核对过的那个会员发出；结果只告诉同一次登录；购买待办只给登记它的那次登录。断言只看请求、提示、恢复槽、待办与「授权变了」的通知。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WebCodeOrphanOwnerTest {
    private val attempts = TaggedMemoryAttempts()
    private val ui = RecordingOrphanUi()
    private var changed = 0
    private val changes = BindingChanges().also { it.subscribe { changed += 1 } }
    private val pending = MemoryPurchasePending { 0L }
    private val resume = ColdAuthResume { 0L }

    private fun handler(
        api: PageApi,
        scope: CoroutineScope,
        identity: () -> SessionIdentity,
    ) = WebCodeOrphanHandler(
        flow = { account ->
            TaobaoAuthFlow(
                api = api,
                webCode = FakeWebCode(available = false),
                baichuan = FakeBaichuan(),
                keyGenerator = { "orphan-key" },
                owner = { CallOwnership(api.epochs()) { true } },
                alive = { true },
                installed = { "unknown" },
                account = account,
            )
        },
        attempts = attempts,
        pending = pending,
        gate = FakeOrphanGate(),
        resume = resume,
        bindingChanges = changes,
        ui = ui,
        scope = scope,
        processStartedAtMillis = PROCESS_START,
        clock = { 0L },
        identity = identity,
    )

    /** [account] 发起的授权；此刻有等着的待办就是它发起的。 */
    private fun attemptOf(account: String) =
        attempts.record(STATE, PROCESS_START - 1, orphanSha(account), pending.peek()?.let(PurchasePendingOwner::purchaseOf))

    private fun pendingOf(who: SessionIdentity) = pending.register(PurchasePendingOwner.stamp(AUTH_PENDING, who))

    private fun TestScope.deliver(
        api: PageApi,
        callback: WebCodeCallback = WebCodeCallback.Code(CODE, STATE),
        identity: () -> SessionIdentity,
    ) {
        val handler = handler(api, backgroundScope, identity)
        backgroundScope.launch { handler.handle(callback) }
        runCurrent()
    }

    private fun FakeTradeApi.binds() = calls.filter { it.call.operationId == TradeOperations.BIND_UNION }

    private fun assertNothingSaid(name: String) {
        assertEquals("$name：不提示", emptyList<String>(), ui.toasts)
        assertEquals("$name：不通知授权变化", 0, changed)
        assertNull("$name：不留恢复票", resume.peek())
        assertFalse("$name：浮层已收起", ui.confirming)
    }

    // ---------------------------------------------------------------- 绑定固定给核对过的那个会员

    @Test
    fun theBindingIsPinnedToTheMemberWhoStartedTheAuthorisation() =
        runTest {
            val api = FakeTradeApi()
            attemptOf(MEMBER_A)
            deliver(api) { A }
            val call = api.binds().single().call
            assertEquals("固定账号", MEMBER_A, call.expectedAccount)
            val body = Json.parseToJsonElement(checkNotNull(call.body)).jsonObject
            assertEquals("请求体不变", setOf("state", "auth_method", "code"), body.keys)
        }

    /** 核对标签时是 A，下一次（或再下一次）读到的已经是别人、或读不出：凭证仍只以 A 的身份交出。 */
    @Test
    fun aSessionThatChangesDuringTheCheckNeverReceivesTheCredential() {
        for (readsOfA in 1..3) {
            for ((name, next) in listOf("换成 B" to B, "读不出" to UNKNOWN, "变成游客" to GUEST)) {
                runTest {
                    val api = FakeTradeApi()
                    attemptOf(MEMBER_A)
                    var reads = 0
                    deliver(api) { if (++reads <= readsOfA) A else next }
                    val accounts = api.binds().map { it.call.expectedAccount }
                    assertEquals("第 $readsOfA 次读之后$name：不以别的身份发", emptyList<String?>(), accounts - MEMBER_A)
                }
            }
        }
    }

    /** 核对的时候读不出是谁：不发请求、不提示，待办不动。 */
    @Test
    fun nothingIsSubmittedWhileTheIdentityIsUnknown() =
        runTest {
            for (callback in listOf(WebCodeCallback.Code(CODE, STATE), WebCodeCallback.Incomplete(STATE))) {
                val api = FakeTradeApi()
                pendingOf(A)
                attemptOf(MEMBER_A)
                val waiting = pending.peek()
                deliver(api, callback) { UNKNOWN }
                assertEquals("不发请求", emptyList<String>(), api.ops())
                assertEquals("没有浮层和提示", emptyList<String>(), ui.events)
                assertEquals("待办不动", waiting, pending.peek())
            }
        }

    /** 真实网络层：请求已经交给网络层、还没取凭据的那一刻换成了 B，A 的凭证不带着 B 的令牌出去。 */
    @Test
    fun aSwitchRightBeforeTheRequestLeavesSendsNothing() {
        val (requests, _) = submitOverNetwork { it.save(ACCESS_B, REFRESH_B, SessionScopeRaw.FULL, MEMBER_B) }
        assertEquals("绑定请求没有发出", emptyList<String?>(), requests)
        assertNothingSaid("换成 B")
    }

    /** 同上，同一刻没有换人：以 A 的令牌发一次。 */
    @Test
    fun withoutASwitchTheRequestLeavesOnceWithTheMembersToken() {
        val (requests, client) = submitOverNetwork { }
        assertEquals("以 A 的令牌发一次", listOf("Bearer $ACCESS_A"), requests)
        assertEquals("前提：还是 A", MEMBER_A, client.sessionIdentity().account)
        assertEquals("告诉 A 授权完成了", listOf(WebCodeOrphanHandler.COMPLETED_TAP_AGAIN_KEY), ui.toasts)
        assertEquals(1, changed)
    }

    /** 跑一次回跳；[beforeCredentials] 在请求交给网络层之后、取凭据之前执行。返回服务器收到的令牌与客户端。 */
    private fun submitOverNetwork(beforeCredentials: (MemorySessionTokens) -> Unit): Pair<List<String?>, ApiClient> {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody("""{"code":0,"msg":"","data":$ACTIVE,"trace_id":"trace-000654"}"""),
        )
        server.start()
        try {
            val tokens = MemorySessionTokens(ACCESS_A, REFRESH_A, SessionScopeRaw.FULL, MEMBER_A)
            val client = client(server, tokens)
            val real = ApiClientPageApi(client)
            val api =
                object : PageApi by real {
                    override suspend fun send(call: ApiCall): ApiResult {
                        beforeCredentials(tokens)
                        return real.send(call)
                    }

                    override fun epochs(): CallEpochs = real.epochs()
                }
            attemptOf(MEMBER_A)
            runTest {
                handler(api, backgroundScope, client::sessionIdentity).handle(WebCodeCallback.Code(CODE, STATE))
            }
            val sent = List(server.requestCount) { server.takeRequest().getHeader(HeaderNames.AUTHORIZATION) }
            return sent to client
        } finally {
            server.shutdown()
        }
    }

    private fun client(
        server: MockWebServer,
        tokens: MemorySessionTokens,
    ) = ApiClient(
        identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.0.0", build = "1", channel = "official"),
        baseUrl = { server.url("/").toString() },
        context = { NetworkContext(PrivacyRaw.FULL, environmentSettled = true, credentialsReadable = true, UpdateRaw.SUPPORTED) },
        device = FixtureDevice,
        tokens = tokens,
        pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
        sleeper = {},
    )

    // ---------------------------------------------------------------- 结果只告诉同一次登录

    /** 绑定的几种结果。 */
    private val results =
        listOf<Pair<String, (FakeTradeApi) -> Unit>>(
            "已授权" to { it.succeed(it.binds().single(), ACTIVE) },
            "没授权成" to { it.succeed(it.binds().single(), """{"platform":"taobao","status":"invalid"}""") },
            "30104" to { it.fail(it.binds().single(), 30104) },
            "30151" to { it.fail(it.binds().single(), 30151) },
            "授权不可用" to { it.fail(it.binds().single(), 30101, """{"reason":"auth_unavailable"}""") },
            "限流" to { it.fail(it.binds().single(), 42901, disableMillis = 5_000L) },
            "服务端故障" to { it.fail(it.binds().single(), 50001) },
            "断网" to {
                it
                    .binds()
                    .single()
                    .result
                    .complete(ApiResult.TransportFailure("disconnect", null, null, false))
            },
        )

    private fun aResultArrivingFor(next: SessionIdentity) {
        for ((name, answer) in results) {
            runTest {
                val api = FakeTradeApi()
                pendingOf(A)
                attemptOf(MEMBER_A)
                val waiting = pending.peek()
                var now = A
                deliver(api) { now }
                assertTrue("前提：正在确认", ui.confirming)
                now = next
                answer(api)
                runCurrent()
                assertNothingSaid(name)
                assertEquals("$name：待办不动", waiting, pending.peek())
            }
        }
    }

    @Test
    fun aResultArrivingWhileTheIdentityIsUnknownIsNotAnnounced() = aResultArrivingFor(UNKNOWN)

    @Test
    fun aResultArrivingForAnotherMemberIsNotAnnounced() = aResultArrivingFor(B)

    @Test
    fun aResultArrivingAfterSigningInAgainIsNotAnnounced() = aResultArrivingFor(A_AGAIN)

    @Test
    fun aResultArrivingAfterSigningOutIsNotAnnounced() = aResultArrivingFor(GUEST)

    // ---------------------------------------------------------------- 待办只给登记它的那次登录

    /** 待办不是此刻这次登录登记的；最后一种是没有归属的（旧版本留下的）。进程重启后本进程的登录序号可能恰好相同。 */
    private val foreignPendings =
        listOf<Pair<String, () -> Unit>>(
            "另一个会员的" to { pendingOf(B.copy(loginEpoch = A.loginEpoch)) },
            "同一个会员上一次登录的" to { pendingOf(A_AGAIN.copy(loginEpoch = A.loginEpoch)) },
            "没有归属的" to { pending.register(AUTH_PENDING) },
        )

    /** A 自己的授权成了：更新授权状态、告诉 A 再点一次；别的登录留下的购买不接着买，丢弃。 */
    @Test
    fun anAuthorisationDoesNotResumeThePurchaseOfAnotherLogin() {
        for ((name, register) in foreignPendings) {
            runTest {
                ui.events.clear()
                changed = 0
                val api = FakeTradeApi()
                register()
                attemptOf(MEMBER_A)
                assertNotNull("前提：有待办", pending.peek())
                deliver(api) { A }
                api.succeed(api.binds().single(), ACTIVE)
                runCurrent()
                assertNull("$name：不留恢复票", resume.peek())
                assertNull("$name：待办丢弃", pending.peek())
                assertEquals("$name：只提示再点一次", listOf(WebCodeOrphanHandler.COMPLETED_TAP_AGAIN_KEY), ui.toasts)
                assertEquals("$name：授权状态照常更新", 1, changed)
                assertEquals("$name：没有别的请求", listOf(TradeOperations.BIND_UNION), api.ops())
            }
        }
    }

    /** A 没授权完就回来了：别的登录留下的购买丢弃，不当成 A 的购买说「没完成授权」。 */
    @Test
    fun anIncompleteAuthorisationSaysNothingAboutThePurchaseOfAnotherLogin() {
        for ((name, register) in foreignPendings) {
            runTest {
                register()
                attemptOf(MEMBER_A)
                assertNotNull("前提：有待办", pending.peek())
                deliver(FakeTradeApi(), WebCodeCallback.Incomplete(STATE)) { A }
                assertNothingSaid(name)
                assertNull("$name：待办丢弃", pending.peek())
            }
        }
    }

    /** 进程重启：还是那一次登录（持久化的登录世代没变，本进程的登录序号从头数），照常接着买。 */
    @Test
    fun theSameLoginInANewProcessStillResumes() =
        runTest {
            val api = FakeTradeApi()
            pendingOf(A.copy(loginEpoch = A.loginEpoch + 4))
            attemptOf(MEMBER_A)
            deliver(api) { A }
            api.succeed(api.binds().single(), ACTIVE)
            runCurrent()
            val ticket = resume.peek()
            assertEquals("待办里的 link", AUTH_PENDING.string("link_id"), ticket?.linkId)
            assertTrue("票给此刻这次登录", ticket?.isFor(A) == true)
            assertEquals("交给页面接着买，不提示", emptyList<String>(), ui.toasts)
            assertNotNull("待办留给页面用", pending.peek())
        }

    private object FixtureDevice : DeviceCredentials {
        override val deviceId: String = "device-fixture"
        override val installSecret: String = "install-fixture"
    }

    private companion object {
        const val STATE = "st_cold_1"
        const val CODE = "c0de_cold_1"
        const val PROCESS_START = 10_000L
        const val ACTIVE = """{"platform":"taobao","status":"active"}"""
        const val MEMBER_A = "fixture-member-a"
        const val MEMBER_B = "fixture-member-b"
        const val ACCESS_A = "access-A"
        const val REFRESH_A = "refresh-A"
        const val ACCESS_B = "access-B"
        const val REFRESH_B = "refresh-B"
        val A = SessionIdentity(known = true, account = MEMBER_A, loginEpoch = 3L, partition = "fixture-login-3")
        val A_AGAIN = A.copy(loginEpoch = 4L, partition = "fixture-login-4")
        val B = SessionIdentity(known = true, account = MEMBER_B, loginEpoch = 4L, partition = "fixture-login-4")
        val GUEST = SessionIdentity(known = true, account = null, loginEpoch = 4L, partition = null)
        val UNKNOWN = SessionIdentity(known = false, account = null, loginEpoch = 3L, partition = null)
        val AUTH_PENDING: JsonObject =
            Json
                .parseToJsonElement(
                    """{"kind":"auth","link_id":"link-old","platform":"taobao","client_owner":"page-9#1","product_key":"tb:c1"}""",
                ).jsonObject

        fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    }
}
