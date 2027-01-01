package com.couli.feature.trade

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiClientPageApi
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
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * 购买请求实际带的身份与点击那一刻确认的身份一致（03 §4.2「可选登录接口的发送口径」「固定账号的核对」，BR-ID-10 细则「1xxxx 沿用原键」）。真实
 * [ApiClient] → MockWebServer，页面与网络层读同一份会话：
 * - 点击时确认是游客，网络层读会话之前登录完成：这次照游客不带令牌发出；服务端要登录时以登录的会员、用原键和原请求体重发一次，不再打开登录页；
 * - 对照：一直是游客的去登录、登录回来重放一次；会员的照带他的令牌。
 */
class OpenPurchaseGuestSignInRaceTest {
    private class Received(
        val path: String,
        val authorization: String?,
        val key: String?,
        val device: String?,
        val body: String,
    )

    private lateinit var server: MockWebServer
    private val received: MutableList<Received> = Collections.synchronizedList(mutableListOf())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))

    /** 这条 link 不登录也能打开（别人的分享 link）；否则不带令牌的一律 10001。 */
    @Volatile
    private var opensAnonymously = false

    @Before
    fun start() {
        server = MockWebServer()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val authorization = request.getHeader(HeaderNames.AUTHORIZATION)
                    received +=
                        Received(
                            request.path.orEmpty(),
                            authorization,
                            request.getHeader(HeaderNames.IDEMPOTENCY_KEY),
                            request.getHeader(HeaderNames.DEVICE_ID),
                            request.body.readUtf8(),
                        )
                    val login = authorization == null && !opensAnonymously
                    val answer = if (login) """"code":10001,"msg":"","data":{}""" else """"code":0,"msg":"","data":$OPENED"""
                    return MockResponse()
                        .setHeader("Content-Type", "application/json")
                        .setBody("""{$answer,"trace_id":"trace-000654"}""")
                }
            }
        server.start()
    }

    @After
    fun stop() {
        scope.cancel()
        server.shutdown()
    }

    @Test
    fun aGuestsPurchaseIsSentWithoutATokenWhenSigningInFinishesFirst() =
        runBlocking {
            opensAnonymously = true
            val page = Page(MemorySessionTokens())
            page.beforeFirstOpen = { page.signIn() }
            page.buy()
            page.waitForJump()

            val open = received.single()
            assertNull("游客发起的不带令牌", open.authorization)
            assertEquals("设备标识照带", FixtureDevice.deviceId, open.device)
            assertEquals("只外跳一次", 1, page.ports.launched.size)
        }

    @Test
    fun theMemberWhoSignedInFirstContinuesTheGuestsPurchaseWithoutAnotherLogin() =
        runBlocking {
            val page = Page(MemorySessionTokens())
            // 登录完成的通知也在这时到：购买还在途
            page.beforeFirstOpen = {
                page.signIn()
                page.controller.resumeAfterLogin()
            }
            page.buy()
            page.waitForJump()
            page.onPage { controller.resumeAfterLogin() }
            delay(SETTLE_MS)

            assertEquals("先匿名，再以登录的会员重发一次", listOf(null, BEARER_A), received.map { it.authorization })
            assertSameRequest()
            assertEquals("不打开登录页", emptyList<String>(), page.routes())
            assertNull("不留待办", page.pending.peek())
            assertEquals("只外跳一次", 1, page.ports.launched.size)
        }

    @Test
    fun aGuestIsSentToLoginOnceAndThePurchaseIsReplayedOnceAfterwards() =
        runBlocking {
            val page = Page(MemorySessionTokens())
            page.buy()
            page.waitUntil { page.routes().isNotEmpty() }
            delay(SETTLE_MS)
            assertEquals("登录之前只发一次", listOf<String?>(null), received.map { it.authorization })
            assertEquals("登录页只打开一次", listOf(OpenPurchaseController.LOGIN_ROUTE), page.routes())
            assertEquals("待办留着原键", JsonPrimitive(received.single().key), page.pending.peek()?.get("idempotency_key"))

            page.onPage {
                controller.onBackground()
                signIn()
                controller.resumeAfterLogin()
                controller.onForeground()
            }
            page.waitForJump()
            page.onPage { controller.resumeAfterLogin() }
            delay(SETTLE_MS)

            assertEquals("以登录的会员重放一次", listOf(null, BEARER_A), received.map { it.authorization })
            assertSameRequest()
            assertEquals("不再打开登录页", 1, page.routes().size)
            assertNull("待办已消费", page.pending.peek())
            assertEquals("只外跳一次", 1, page.ports.launched.size)
        }

    @Test
    fun aMembersPurchaseStillCarriesTheMembersToken() =
        runBlocking {
            val page = Page(MemorySessionTokens(ACCESS_A, REFRESH_A, SessionScopeRaw.FULL, ACCOUNT_A))
            page.buy()
            page.waitForJump()

            assertEquals(listOf(BEARER_A), received.map { it.authorization })
            assertEquals("固定这个账号", ACCOUNT_A, page.opens.single().expectedAccount)
            assertEquals("按有会话发", false, page.opens.single().withoutSession)
        }

    /** 两次请求是同一个：同一个 link、同一个键、同一份请求体。 */
    private fun assertSameRequest() {
        val (first, second) = received
        assertEquals("/v1/links/link-1/open", first.path)
        assertEquals("同一个 link", first.path, second.path)
        assertNotNull("带幂等键", first.key)
        assertEquals("原键", first.key, second.key)
        assertEquals("原请求体", first.body, second.body)
    }

    // ---------------------------------------------------------------- 假件

    /** 一个购买页：页面环境与网络层读同一份会话。 */
    private inner class Page(
        private val tokens: MemorySessionTokens,
    ) {
        private val client = client(tokens)
        private val env = FakeEnv().also { it.card = TradeFixtures.card() }
        val ports = FakePorts(appLaunches = true)
        val pending = MemoryPurchasePending()
        val opens: MutableList<ApiCall> = Collections.synchronizedList(mutableListOf())

        /** 第一次 open 已经取定身份、还没交给网络层的这一刻执行。 */
        var beforeFirstOpen: () -> Unit = {}

        private val api =
            object : PageApi {
                private val inner = ApiClientPageApi(client)

                override suspend fun send(call: ApiCall) =
                    if (call.operationId == TradeOperations.OPEN_LINK) {
                        opens += call
                        if (opens.size == 1) beforeFirstOpen()
                        inner.send(call)
                    } else {
                        inner.send(call)
                    }

                override fun cancelOwned(owner: CallOwnership) = inner.cancelOwned(owner)

                override fun epochs(): CallEpochs = inner.epochs()
            }

        val controller =
            OpenPurchaseController(
                api = api,
                executor = TradeJumpExecutor(ports, FakeBaichuan(), {}, now = { TradeFixtures.NOW }),
                ports = ports,
                env = SessionEnv(env, client),
                pending = pending,
                counter = AuthSheetCounter(),
                tips = JumpTipService(api) { null },
                webCode = FakeWebCode(),
                baichuan = FakeBaichuan(),
                scope = scope,
                browserNoticeMillis = 0L,
            )

        fun routes(): List<String> = env.opened.map { it.first }

        fun signIn() = tokens.save(ACCESS_A, REFRESH_A, SessionScopeRaw.FULL, ACCOUNT_A)

        suspend fun onPage(block: Page.() -> Unit) = withContext(scope.coroutineContext) { block() }

        suspend fun buy() = onPage { controller.buy(TradeFixtures.card(), SPM) }

        suspend fun waitUntil(condition: () -> Boolean) =
            withTimeout(WAIT_MS) {
                while (!condition()) delay(POLL_MS)
            }

        /** 等这次购买有结果：外跳了，或去了登录页。 */
        suspend fun waitForJump() {
            val before = routes().size
            waitUntil { ports.launched.isNotEmpty() || routes().size > before }
            delay(SETTLE_MS)
        }
    }

    private class SessionEnv(
        base: FakeEnv,
        private val client: ApiClient,
    ) : PurchaseEnv by base {
        override fun loggedIn(): Boolean = account() != null

        override fun account(): String? = identity().account

        override fun identity(): SessionIdentity = client.sessionIdentity()
    }

    private fun client(tokens: MemorySessionTokens) =
        ApiClient(
            identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.0.0", build = "1", channel = "official"),
            baseUrl = { server.url("/").toString() },
            context = { NetworkContext(PrivacyRaw.FULL, environmentSettled = true, credentialsReadable = true, UpdateRaw.SUPPORTED) },
            device = FixtureDevice,
            tokens = tokens,
            pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
            sleeper = {},
        )

    private object FixtureDevice : DeviceCredentials {
        override val deviceId: String = "device-fixture"
        override val installSecret: String = "install-fixture"
    }

    private companion object {
        const val ACCOUNT_A = "account-A"
        const val ACCESS_A = "access-A"
        const val REFRESH_A = "refresh-A"
        const val BEARER_A = "Bearer $ACCESS_A"
        const val SPM = "search.result_list.2"
        const val WAIT_MS = 10_000L
        const val POLL_MS = 20L
        const val SETTLE_MS = 200L
        val OPENED = TradeFixtures.openResult(attempt = "attempt-1")
    }
}
