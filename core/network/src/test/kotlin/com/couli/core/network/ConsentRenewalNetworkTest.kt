package com.couli.core.network

import com.couli.core.generated.ApiOperations
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 10004（consent_type=privacy）在网络层的接入（BR-ID-10、BR-ID-11 细则 ②、08 §13.11）：什么时候问用户、同意后重放什么、什么情形不重放。
 * 真实 [ApiClient] 对 MockWebServer；补同意入口用替身，弹窗本身的规则见 app 的 ConsentRenewalCoordinatorTest。
 */
class ConsentRenewalNetworkTest {
    private class Sent(
        val path: String,
        val key: String?,
        val token: String?,
        val body: String,
    )

    private class Gate(
        override var enabled: Boolean = true,
    ) : ConsentRenewalGate {
        val waited = CopyOnWriteArrayList<ConsentDemand>()
        val prompted = CopyOnWriteArrayList<ConsentDemand>()

        @Volatile var answer = CompletableDeferred<Boolean>()

        override suspend fun awaitConsent(demand: ConsentDemand): Boolean {
            waited += demand
            return answer.await()
        }

        override fun prompt(demand: ConsentDemand) {
            prompted += demand
        }
    }

    private lateinit var server: MockWebServer
    private val sent = CopyOnWriteArrayList<Sent>()
    private val effects = CopyOnWriteArrayList<ErrorEffect>()
    private val tokens = MemorySessionTokens("access-A", "refresh-A", SessionScopeRaw.FULL, "account-A")
    private val pending = PendingKeyStore(MemoryPendingKeyBackend()) { 0L }
    private val inFlight = InFlightCalls()
    private val gate = Gate()

    @Volatile private var now = 1_000_000L

    /** 第几个请求（从 0 数）→ 响应；缺省第一次 10004、之后成功。 */
    @Volatile private var reply: (Int, Sent) -> MockResponse = { index, _ -> if (index == 0) blocked() else ok() }

    @Before
    fun start() {
        server = MockWebServer()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val one =
                        Sent(
                            request.path.orEmpty(),
                            request.getHeader(HeaderNames.IDEMPOTENCY_KEY),
                            request.getHeader(HeaderNames.AUTHORIZATION),
                            request.body.readUtf8(),
                        )
                    val index = synchronized(sent) { sent.size.also { sent += one } }
                    return reply(index, one)
                }
            }
        server.start()
    }

    @After
    fun stop() = server.shutdown()

    private fun client(
        renewal: () -> ConsentRenewalGate? = { gate },
        session: SessionTokens = tokens,
    ) = ApiClient(
        identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.0.0", build = "1", channel = "official"),
        baseUrl = { server.url("/").toString() },
        context = { NetworkContext(PrivacyRaw.FULL, environmentSettled = true, credentialsReadable = true, UpdateRaw.SUPPORTED) },
        device =
            object : DeviceCredentials {
                override val deviceId = "device-fixture"
                override val installSecret = "test-only.install.device-a"
            },
        tokens = session,
        pendingKeys = pending,
        hooks = NetworkHooks(onEffect = { effects += it }, consentRenewal = renewal),
        clock = { now },
        sleeper = {},
        inFlight = inFlight,
    )

    // ---------------------------------------------------------------- 普通操作

    @Test
    fun aBlockedReadWaitsForConsentAndIsReplayedOnce() =
        runBlocking {
            val result = async { client().send(ApiCall(ORDERS, query = "status=all&limit=20")) }
            until { gate.waited.size == 1 }
            delay(SETTLE_MILLIS)
            assertFalse("同意之前不交结果", result.isCompleted)
            assertEquals("同意之前不重发", 1, sent.size)
            assertEquals(ConsentDemand("account-A", tokens.loginEpoch, inFlight.epochs(), now), gate.waited.single())

            gate.answer.complete(true)
            assertTrue(result.await() is ApiResult.Success)
            assertEquals(List(2) { "/v1/orders?status=all&limit=20" }, sent.map { it.path })
            assertEquals("只问一次", 1, gate.waited.size)
            assertTrue(gate.prompted.isEmpty())
        }

    @Test
    fun aBlockedWriteIsReplayedWithTheSameKeyAndBody() =
        runBlocking {
            gate.answer.complete(true)
            val result = client().send(ApiCall(APPEAL, body = APPEAL_BODY)) as ApiResult.Success
            assertEquals(listOf(APPEAL_BODY, APPEAL_BODY), sent.map { it.body })
            assertNotNull(sent.first().key)
            assertEquals("沿用原键", 1, sent.map { it.key }.toSet().size)
            assertEquals(sent.first().key, result.idempotencyKey)
        }

    @Test
    fun decliningReturnsTheOriginalErrorAndSendsNothing() =
        runBlocking {
            gate.answer.complete(false)
            val failure = client().send(ApiCall(ORDERS)) as ApiResult.Failure
            assertEquals(10004, failure.code)
            assertEquals(ErrorEffectKind.CONSENT, failure.effect.kind)
            assertEquals(1, sent.size)
        }

    @Test
    fun aReplayThatIsBlockedAgainEndsAsAnOrdinaryError() =
        runBlocking {
            reply = { _, _ -> blocked() }
            gate.answer.complete(true)
            val failure = client().send(ApiCall(ORDERS)) as ApiResult.Failure
            assertEquals(10004, failure.code)
            assertEquals(ErrorEffectKind.GENERIC_ERROR, failure.effect.kind)
            assertFalse(failure.effect.registerPending)
            assertEquals("重放一次为止", 2, sent.size)
            assertEquals("不再问", 1, gate.waited.size)
            assertTrue(gate.prompted.isEmpty())
        }

    /** 重放里的 10002 照常刷新：读协议的时间里令牌可能已过期。 */
    @Test
    fun theReplayStillRefreshesAnExpiredToken() =
        runBlocking {
            reply = { index, one ->
                when {
                    index == 0 -> blocked()
                    one.path == REFRESH_PATH -> refreshed()
                    one.token == "Bearer access-A" -> envelope(10002)
                    else -> ok()
                }
            }
            gate.answer.complete(true)
            assertTrue(client().send(ApiCall(ORDERS)) is ApiResult.Success)
            assertEquals("Bearer access-A2", sent.last().token)
            assertEquals(1, gate.waited.size)
        }

    /** 等待期间别的请求刷新过令牌：还是同一次登录，照常重放、带新令牌。 */
    @Test
    fun aTokenRefreshedWhileWaitingDoesNotEndTheCall() =
        runBlocking {
            reply = { index, one ->
                when {
                    index == 0 -> blocked()
                    one.path == REFRESH_PATH -> refreshed()
                    one.token == "Bearer access-A" -> envelope(10002)
                    else -> ok()
                }
            }
            val api = client()
            val result = async { api.send(ApiCall(ORDERS)) }
            until { gate.waited.size == 1 }
            assertTrue(api.send(ApiCall("getMe")) is ApiResult.Success)
            gate.answer.complete(true)
            assertTrue(result.await() is ApiResult.Success)
            assertEquals("/v1/orders" to "Bearer access-A2", sent.last().path to sent.last().token)
        }

    // ---------------------------------------------------------------- 重放前的核对

    @Test
    fun nothingIsReplayedOnceTheSessionPageOrWorldChanged() {
        val pageGone = booleanArrayOf(false)
        val changes =
            mapOf<String, () -> Unit>(
                "退出" to { tokens.clear() },
                "换账号" to { tokens.save("access-B", "refresh-B", SessionScopeRaw.FULL, "account-B") },
                "同一账号重新登录" to { tokens.save("access-A9", "refresh-A9", SessionScopeRaw.FULL, "account-A") },
                "撤回同意" to inFlight::onPrivacyRevoked,
                "切换环境" to inFlight::onEnvironmentSwitching,
                "页面离开" to { pageGone[0] = true },
            )
        changes.forEach { (label, change) ->
            tokens.save("access-A", "refresh-A", SessionScopeRaw.FULL, "account-A")
            sent.clear()
            gate.waited.clear()
            gate.answer = CompletableDeferred()
            pageGone[0] = false
            val call = ApiCall(ORDERS, ownership = CallOwnership(inFlight.epochs()) { !pageGone[0] })
            val result =
                runBlocking {
                    val running = async { client().send(call) }
                    until { gate.waited.size == 1 }
                    change()
                    gate.answer.complete(true)
                    running.await()
                }
            assertTrue("$label：$result", result is ApiResult.LocalReject)
            assertEquals("$label 不重放", 1, sent.size)
        }
    }

    @Test
    fun aCallOlderThanTenMinutesIsNotReplayed() {
        mapOf(600_000L to 2, 600_001L to 1, -1L to 1).forEach { (waited, requests) ->
            sent.clear()
            gate.waited.clear()
            gate.answer = CompletableDeferred()
            now = 1_000_000L
            runBlocking {
                val running = async { client().send(ApiCall(ORDERS)) }
                until { gate.waited.size == 1 }
                now += waited
                gate.answer.complete(true)
                val result = running.await()
                assertEquals("$waited", requests == 2, result is ApiResult.Success)
                if (requests == 1) assertEquals(10004, (result as ApiResult.Failure).code)
            }
            assertEquals("$waited 毫秒", requests, sent.size)
        }
    }

    /** 桥调用 10 / 15 秒到期：这次调用被取消、不重放；弹窗归补同意入口管，网络层不去关它。 */
    @Test
    fun aCancelledCallerIsNotReplayed() =
        runBlocking {
            val call = ApiCall("issueH5Token", body = "{}", ownership = CallOwnership(inFlight.epochs()) { true })
            val running = async { client().send(call) }
            until { gate.waited.size == 1 }
            running.cancelAndJoin()
            assertTrue(running.isCancelled)
            gate.answer.complete(true)
            delay(SETTLE_MILLIS)
            assertEquals(1, sent.size)
        }

    // ---------------------------------------------------------------- 只提示、不重放

    @Test
    fun theFourSensitiveOperationsOnlyPromptAndUseANewKeyNextTime() {
        val sensitive = listOf("createWithdrawal", "savePayoutAccount", "bindPhone", "requestDeletion")
        sensitive.forEach { id ->
            assertTrue(id, ApiOperations.byId(id)!!.sensitiveOperation)
            sent.clear()
            gate.prompted.clear()
            gate.answer = CompletableDeferred(true)
            val api = client()
            val failure = runBlocking { withTimeout(WAIT_MILLIS) { api.send(ApiCall(id, body = "{}")) } } as ApiResult.Failure
            assertEquals(id, ErrorEffectKind.GUIDE_ONLY, failure.effect.kind)
            assertEquals("$id 弹窗", 1, gate.prompted.size)
            assertEquals("$id 不自动重发", 1, sent.size)
            assertTrue("$id 不等、不重放", gate.waited.isEmpty())

            assertTrue(id, runBlocking { api.send(ApiCall(id, body = "{}")) } is ApiResult.Success)
            assertNotEquals("$id 用户重新提交用新键", sent[0].key, sent[1].key)
        }
    }

    /** 敏感操作的前置步骤（BR-ID-10 细则「不适用的动作」）：不是敏感操作本身，同样不等、不重放，也不留未决键。 */
    @Test
    fun theStepsBeforeASensitiveOperationOnlyPromptToo() {
        listOf(
            "submitRealname",
            "signLaborAgreement",
            "stepUp",
            "sendSmsCode",
            "createOauthAttempt",
            "reverifyByIdNumber",
            "reverifyByOauth",
            "mergeAccount",
        ).forEach { id ->
            assertFalse(id, ApiOperations.byId(id)!!.sensitiveOperation)
            sent.clear()
            gate.prompted.clear()
            gate.answer = CompletableDeferred(true)
            val failure = runBlocking { withTimeout(WAIT_MILLIS) { client().send(ApiCall(id, body = "{}")) } } as ApiResult.Failure
            assertEquals("$id 原错误交回页面", 10004, failure.code)
            assertEquals(id, "privacy", failure.effect.consentType)
            assertEquals(id, ReplayMode.NONE, failure.effect.replay)
            assertFalse("$id 不登记 pending_action", failure.effect.registerPending)
            assertEquals("$id 弹窗", 1, gate.prompted.size)
            assertTrue("$id 不等", gate.waited.isEmpty())
            assertEquals("$id 同意后不重发", 1, sent.size)
            assertNull("$id 不登记未决键", pending.pendingFor(id, "account-A"))
        }
    }

    @Test
    fun aKeyWithAnUnknownResultIsKept() {
        val key = unknownWithdrawal()
        val record = pending.pendingFor("createWithdrawal", "account-A")!!
        reply = { _, _ -> blocked() }
        val failure = client().confirmPending("createWithdrawal") as ApiResult.Failure
        assertTrue(failure.effect.pendingKeyUnknown)
        assertEquals(1, gate.prompted.size)
        assertEquals("确认上一笔用的是原键", listOf(key, key), sent.map { it.key })
        assertEquals(record.key, pending.pendingFor("createWithdrawal", "account-A")?.key)
        assertEquals(PendingKeyStore.UNKNOWN, pending.state(key, "account-A").stateRaw)
    }

    @Test
    fun abandoningOnlyPrompts() {
        val key = unknownWithdrawal()
        reply = { _, _ -> blocked() }
        val failure = client().abandonPending("createWithdrawal") as ApiResult.Failure
        assertEquals(ErrorEffectKind.GUIDE_ONLY, failure.effect.kind)
        assertEquals(1, gate.prompted.size)
        assertTrue(gate.waited.isEmpty())
        assertEquals("作废请求不重放", 1, sent.count { it.path == "/v1/idempotency-keys/abandon" })
        assertEquals(PendingKeyStore.UNKNOWN, pending.state(key, "account-A").stateRaw)
    }

    @Test
    fun aStreamedMessageOnlyPrompts() {
        val done = CountDownLatch(1)
        val sink =
            object : ApiStreamSink {
                override fun onHeaders(
                    status: Int,
                    headers: Map<String, String>,
                ) = Unit

                override fun onBytes(chunk: ByteArray) = Unit

                override fun onEnd() = Unit

                override fun onFailure(kind: String) = Unit

                override fun onEnvelope(result: ApiResult) = done.countDown()
            }
        client().stream(ApiStreamRequest("sendAgentMessage", mapOf("id" to "s-1"), "{}"), sink)
        assertTrue("照旧把结果交回会话页", done.await(WAIT_MILLIS, TimeUnit.MILLISECONDS))
        assertEquals(1, gate.prompted.size)
        assertTrue(gate.waited.isEmpty())
        assertEquals("不自动重发", 1, sent.size)
    }

    // ---------------------------------------------------------------- 不触发

    @Test
    fun withoutAnEnabledGateNothingChanges() {
        val off = Gate(enabled = false)
        listOf<() -> ConsentRenewalGate?>({ null }, { off }).forEach { renewal ->
            sent.clear()
            effects.clear()
            val failure = runBlocking { withTimeout(WAIT_MILLIS) { client(renewal).send(ApiCall(ORDERS)) } } as ApiResult.Failure
            assertEquals(ErrorEffectKind.CONSENT, failure.effect.kind)
            assertEquals(ReplayMode.SAME_KEY, failure.effect.replay)
            assertEquals("privacy", failure.effect.consentType)
            assertEquals(listOf(failure.effect), effects.toList())
            assertEquals(1, sent.size)
        }
        assertTrue(off.waited.isEmpty() && off.prompted.isEmpty())
    }

    /** 没启用时不为补同意多读一次会话：与同一请求被别的 consent_type 拦下时读得一样多。 */
    @Test
    fun withoutAnEnabledGateNoExtraCredentialIsRead() {
        val reads = AtomicInteger()
        val counted =
            object : SessionTokens by tokens {
                override val accessToken: String?
                    get() = tokens.accessToken.also { reads.incrementAndGet() }
                override val loginEpoch: Long
                    get() = tokens.loginEpoch.also { reads.incrementAndGet() }

                override fun snapshot(): SessionSnapshot = tokens.snapshot().also { reads.incrementAndGet() }
            }

        fun readsFor(
            type: String,
            renewal: ConsentRenewalGate?,
        ): Int {
            val api = client({ renewal }, counted)
            sent.clear()
            reply = { _, _ -> blocked(type) }
            reads.set(0)
            runBlocking { withTimeout(WAIT_MILLIS) { api.send(ApiCall(ORDERS)) } }
            return reads.get()
        }
        val usual = readsFor("agreement", null)
        assertTrue(usual > 0)
        assertEquals(usual, readsFor("privacy", null))
        assertEquals(usual, readsFor("privacy", Gate(enabled = false)))
        assertTrue("计数确实看得到", readsFor("privacy", Gate().also { it.answer.complete(false) }) > usual)
    }

    @Test
    fun theOtherConsentTypesKeepTheirOwnFlows() {
        listOf("ai_third_party", "id_verification", "labor_agreement", "agreement").forEach { type ->
            sent.clear()
            reply = { _, _ -> blocked(type) }
            val failure = runBlocking { withTimeout(WAIT_MILLIS) { client().send(ApiCall(ORDERS)) } } as ApiResult.Failure
            assertEquals(type, failure.effect.consentType)
            assertEquals(ErrorEffectKind.CONSENT, failure.effect.kind)
            assertEquals(1, sent.size)
        }
        assertNobodyAsked()
    }

    @Test
    fun callsWithoutATokenAreNotAsked() {
        reply = { _, _ -> blocked() }
        val guest = client(session = MemorySessionTokens())
        runBlocking {
            withTimeout(WAIT_MILLIS) {
                guest.send(ApiCall("createAgentSession", body = "{}"))
                client().send(ApiCall("ingestEvents", body = "{}", withoutSession = true))
            }
        }
        assertEquals(listOf(null, null), sent.map { it.token })
        assertNobodyAsked()
    }

    /** 同步入口（取配置、埋点）、单次发送、补同意自己用的三个接口：都不问，最后三个问了会自己等自己。 */
    @Test
    fun backgroundCallsAndTheReportItselfAreNotAsked() {
        reply = { _, _ -> blocked() }
        client().execute(ApiCall(ORDERS))
        runBlocking {
            withTimeout(WAIT_MILLIS) {
                client().send(ApiCall(ORDERS, singleShot = true))
                client().send(ApiCall("recordConsent", body = "{}"))
                client().send(ApiCall("getAgreementVersion", mapOf("type" to "privacy")))
                client().send(ApiCall("getArticle", mapOf("article_id" to "article-1")))
            }
        }
        assertEquals(5, sent.size)
        assertNobodyAsked()
    }

    /** 请求发出之后、响应到达之前换了账号：旧会话的 10004 不替新账号弹窗，也不替旧账号弹。 */
    @Test
    fun aLateResultOfAnOldSessionIsNotAsked() {
        val changes =
            mapOf<String, () -> Unit>(
                "退出" to { tokens.clear() },
                "换账号" to { tokens.save("access-B", "refresh-B", SessionScopeRaw.FULL, "account-B") },
                "同一账号重新登录" to { tokens.save("access-A9", "refresh-A9", SessionScopeRaw.FULL, "account-A") },
            )
        changes.forEach { (label, change) ->
            listOf(ORDERS to null, "createWithdrawal" to "{}").forEach { (id, body) ->
                tokens.save("access-A", "refresh-A", SessionScopeRaw.FULL, "account-A")
                reply = { _, _ ->
                    change()
                    blocked()
                }
                val result = runBlocking { withTimeout(WAIT_MILLIS) { client().send(ApiCall(id, body = body)) } } as ApiResult.Failure
                assertEquals("$label $id", ErrorEffectKind.GENERIC_ERROR, result.effect.kind)
                assertEquals("判定不能只看 consentType：它没有清掉", "privacy", result.effect.consentType)
            }
        }
        assertNobodyAsked()
    }

    // ---------------------------------------------------------------- 工具

    private fun assertNobodyAsked() {
        assertEquals(emptyList<ConsentDemand>(), gate.waited.toList())
        assertEquals(emptyList<ConsentDemand>(), gate.prompted.toList())
    }

    /** 造一条「结果未知」的提现记录，返回它的键（此时 [sent] 里只有这一个请求）。 */
    private fun unknownWithdrawal(): String {
        reply = { _, _ -> MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        val failure = client().execute(ApiCall("createWithdrawal", body = "{}")) as ApiResult.TransportFailure
        assertTrue(failure.pendingKeyUnknown)
        return checkNotNull(failure.idempotencyKey)
    }

    private suspend fun until(done: () -> Boolean) =
        withTimeout(WAIT_MILLIS) {
            while (!done()) delay(POLL_MILLIS)
        }

    private fun envelope(
        code: Int,
        data: String = "{}",
    ) = MockResponse()
        .setHeader("Content-Type", "application/json")
        .setBody("""{"code":$code,"msg":"","data":$data,"trace_id":"trace-000777"}""")

    private fun ok() = envelope(0)

    private fun blocked(type: String = "privacy") = envelope(10004, """{"consent_type":"$type"}""")

    private fun refreshed() = envelope(0, """{"access_token":"access-A2","refresh_token":"refresh-A2","session_scope":"full"}""")

    private companion object {
        const val ORDERS = "listOrders"
        const val APPEAL = "submitAppeal"
        const val APPEAL_BODY = """{"content":"fixture appeal"}"""
        const val REFRESH_PATH = "/v1/auth/refresh"
        const val WAIT_MILLIS = 20_000L
        const val POLL_MILLIS = 5L
        const val SETTLE_MILLIS = 200L
    }
}
