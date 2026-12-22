package com.couli.app.clientcore

import com.couli.app.CallSiteIdentityPin.ACCESS_A
import com.couli.app.CallSiteIdentityPin.ACCESS_B
import com.couli.app.CallSiteIdentityPin.ACCOUNT_A
import com.couli.app.CallSiteIdentityPin.ACCOUNT_B
import com.couli.app.CallSiteIdentityPin.DEVICE_ID
import com.couli.app.CallSiteIdentityPin.REFRESH_A
import com.couli.app.CallSiteIdentityPin.REFRESH_B
import com.couli.app.CallSiteTokens
import com.couli.core.clientcore.ClientEvents
import com.couli.core.clientcore.ClientPlatformRaw
import com.couli.core.clientcore.PrivacyStateRaw
import com.couli.core.clientcore.TrackerQueue
import com.couli.core.network.ApiClient
import com.couli.core.network.ClientIdentity
import com.couli.core.network.DeviceCredentials
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.HeaderNames
import com.couli.core.network.InFlightCalls
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.NetworkHooks
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.UpdateRaw
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 埋点真正上报：真实 [TrackerQueue] → [ApiEventsSink] → [ApiClient] → 本机假服务（POST /v1/events）。
 * 只有受理才删批；失败不影响登录；换账号不带错令牌；撤回时取消在途；并发不死锁。
 */
class ApiEventsSinkTest {
    private class Sent(
        val path: String,
        val authorization: String?,
        val deviceId: String?,
        val eventIds: List<String>,
        val userIds: List<String?>,
        val keys: Set<String>,
    )

    private lateinit var server: MockWebServer
    private val sent: MutableList<Sent> = Collections.synchronizedList(mutableListOf())

    @Volatile private var answer: () -> MockResponse = { envelope(0) }

    private var file: String? = null

    @Volatile private var now = 1_000L

    @Volatile private var deviceId: String? = DEVICE_ID

    @Volatile private var settled = true
    private val tokens = CallSiteTokens(MemorySessionTokens())
    private val inFlight = InFlightCalls()
    private val effects: MutableList<ErrorEffect> = Collections.synchronizedList(mutableListOf())
    private val deviceRecoveries: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val forced: MutableList<String?> = Collections.synchronizedList(mutableListOf())
    private val pool = Executors.newCachedThreadPool()

    @Before
    fun start() {
        server = MockWebServer()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                    val events = body.getValue("events").jsonArray.map { it.jsonObject }
                    sent +=
                        Sent(
                            path = "${request.method} ${request.path}",
                            authorization = request.getHeader(HeaderNames.AUTHORIZATION),
                            deviceId = request.getHeader(HeaderNames.DEVICE_ID),
                            eventIds = events.map { it.getValue("event_id").jsonPrimitive.content },
                            userIds = events.map { it["user_id"]?.jsonPrimitive?.content },
                            keys = body.keys,
                        )
                    return answer()
                }
            }
        server.start()
    }

    @After
    fun stop() {
        pool.shutdownNow()
        server.shutdown()
    }

    private fun envelope(
        code: Int,
        status: Int = 200,
        data: String = "{}",
    ) = MockResponse()
        .setResponseCode(status)
        .setHeader("Content-Type", "application/json")
        .setBody("""{"code":$code,"msg":"","data":$data,"trace_id":"trace-1"}""")

    private val client by lazy {
        ApiClient(
            identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.0.0", build = "1", channel = "official"),
            baseUrl = { server.url("/").toString() },
            context = { NetworkContext(PrivacyRaw.FULL, environmentSettled = settled, credentialsReadable = true, UpdateRaw.SUPPORTED) },
            device =
                object : DeviceCredentials {
                    override val deviceId: String? get() = this@ApiEventsSinkTest.deviceId
                    override val installSecret = "install-fixture"
                },
            tokens = tokens,
            pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
            hooks =
                NetworkHooks(
                    onForceUpdate = { forced += it },
                    onEffect = { effects += it },
                    reRegisterDevice = { _, _ -> deviceRecoveries.add("reRegister") },
                    quarantineDevice = { deviceRecoveries.add("quarantine") },
                    recoverDevice = { deviceRecoveries.add("recover") },
                ),
            inFlight = inFlight,
        )
    }

    private fun queue(sinkDevice: () -> String? = { deviceId }) =
        TrackerQueue(
            readFile = { file },
            writeFile = { file = it },
            sink = ApiEventsSink({ client }, sinkDevice, clock = { now }),
            privacy = PrivacyStateRaw.CONSENTED,
            userId = { client.activeUserId() },
            deviceId = { DEVICE_ID },
            platform = ClientPlatformRaw.ANDROID,
            appVersion = "1.0.0",
            sessionId = { "session-test" },
            clock = { 0L },
            canUpload = { true },
            epochs = inFlight::epochs,
        )

    private fun TrackerQueue.trackOnce() = assertTrue(track(ClientEvents.appLaunch(page = "Home")))

    private fun loginA() = tokens.inner.save(ACCESS_A, REFRESH_A, "full", ACCOUNT_A)

    private fun loginB() = tokens.inner.save(ACCESS_B, REFRESH_B, "full", ACCOUNT_B)

    // ---------------------------------------------------------------- 受理才删

    @Test
    fun anAcceptedBatchIsSentAsTheContractBodyAndRemoved() {
        loginA()
        val queue = queue()
        repeat(3) { queue.trackOnce() }

        queue.flush()

        val request = sent.single()
        assertEquals("POST /v1/events", request.path)
        assertEquals("Bearer $ACCESS_A", request.authorization)
        assertEquals(DEVICE_ID, request.deviceId)
        assertEquals(setOf("events"), request.keys)
        assertEquals(3, request.eventIds.toSet().size)
        assertEquals(0, queue.queueSize)
        assertNull(file)
    }

    @Test
    fun everyFailureKeepsTheBatchAndResendsTheSameEventIds() {
        val failures =
            mapOf<String, () -> MockResponse>(
                "断网" to { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) },
                "5xx 没有外壳" to { MockResponse().setResponseCode(502).setBody("bad gateway") },
                "50001" to { envelope(50001, status = 500) },
                "20001" to { envelope(20001, status = 400) },
                "42901" to { envelope(42901, status = 429) },
            )
        for ((label, failure) in failures) {
            sent.clear()
            val queue = queue()
            repeat(2) { queue.trackOnce() }
            answer = failure
            queue.flush()
            assertEquals("$label：只发 1 次", 1, sent.size)
            assertEquals("$label：保留", 2, queue.queueSize)

            answer = { envelope(0) }
            now += ApiEventsSink.RATE_LIMIT_PAUSE_MILLIS
            queue.flush()
            assertEquals("$label：沿用原 event_id", sent[0].eventIds, sent[1].eventIds)
            assertEquals("$label：受理后删除", 0, queue.queueSize)
        }
    }

    @Test
    fun nothingIsSentWithoutADeviceOrBeforeTheEnvironmentIsReady() {
        val queue = queue()
        queue.trackOnce()

        deviceId = null
        queue.flush()
        deviceId = DEVICE_ID
        settled = false
        queue.flush()

        assertTrue(sent.isEmpty())
        assertEquals(1, queue.queueSize)
        settled = true
        queue.flush()
        assertEquals("本地没发出的不用等", 1, sent.size)
    }

    // ---------------------------------------------------------------- 不影响登录

    @Test
    fun sessionAndDeviceErrorsNeverTouchTheLogin() {
        loginA()
        for (code in listOf(10001, 10002, 10402, 10404, 10006)) {
            sent.clear()
            val queue = queue()
            queue.trackOnce()
            answer = { envelope(code, status = 401) }
            queue.flush()
            now += ApiEventsSink.RATE_LIMIT_PAUSE_MILLIS

            assertEquals("$code：不刷新、不重放", listOf("POST /v1/events"), sent.map { it.path })
            assertEquals("$code：会话不动", ACCESS_A, tokens.accessToken)
            assertEquals("$code：保留", 1, queue.queueSize)
            queue.clear()
        }
        assertTrue("不跳登录、不清会话", effects.all { it.kind == ErrorEffectKind.GENERIC_ERROR && it.route == null })
        assertTrue("不隔离、不重新注册设备", deviceRecoveries.isEmpty())
    }

    @Test
    fun versionTooLowStillEntersForceUpdate() {
        val queue = queue()
        queue.trackOnce()
        answer = { envelope(10405, status = 426, data = """{"min_supported_version":"9.0.0"}""") }

        queue.flush()

        assertEquals(listOf<String?>("9.0.0"), forced)
        assertEquals(1, queue.queueSize)
    }

    // ---------------------------------------------------------------- 限流

    @Test
    fun rateLimitWaitsForRetryAfter() {
        val queue = queue()
        queue.trackOnce()
        answer = { envelope(42901, status = 429).setHeader(HeaderNames.RETRY_AFTER, "120") }
        queue.flush()

        now += 119_999L
        queue.flush()
        assertEquals("停够之前不发", 1, sent.size)
        now += 1L
        queue.flush()
        assertEquals(2, sent.size)
    }

    @Test
    fun rateLimitWithoutRetryAfterWaitsTheFixedInterval() {
        for (limited in listOf(envelope(42901, status = 429), MockResponse().setResponseCode(429).setBody("slow down"))) {
            sent.clear()
            val queue = queue()
            queue.trackOnce()
            answer = { limited }
            queue.flush()

            now += ApiEventsSink.RATE_LIMIT_PAUSE_MILLIS - 1
            queue.flush()
            assertEquals(1, sent.size)
            now += 1L
            queue.flush()
            assertEquals(2, sent.size)
        }
    }

    // ---------------------------------------------------------------- 账号

    @Test
    fun eventsOfAAreNeverSentWithTheTokenOfB() {
        loginA()
        val queue = queue()
        repeat(2) { queue.trackOnce() }
        tokens.inner.clear()
        queue.flush()
        assertTrue("退出后 A 的不降成匿名发", sent.isEmpty())

        loginB()
        queue.trackOnce()
        queue.flush()

        assertEquals(listOf<String?>(ACCOUNT_B), sent.single().userIds)
        assertEquals("Bearer $ACCESS_B", sent.single().authorization)
        assertEquals("A 的留着", 2, queue.queueSize)

        loginA()
        queue.flush()
        assertEquals("Bearer $ACCESS_A", sent.last().authorization)
        assertEquals(0, queue.queueSize)
    }

    @Test
    fun switchingAccountsAfterTheBatchIsTakenSendsNothing() {
        loginA()
        // sink 开始之后、请求组好之前换成 B
        val queue =
            queue(sinkDevice = {
                if (tokens.userId == ACCOUNT_A) loginB()
                DEVICE_ID
            })
        queue.trackOnce()

        queue.flush()

        assertTrue(sent.isEmpty())
        assertEquals(1, queue.queueSize)
    }

    @Test
    fun guestEventsGoOutWithoutTheTokenOfWhoeverLoggedInLater() {
        val queue = queue()
        queue.trackOnce()
        loginB()

        queue.flush()

        assertNull(sent.single().authorization)
        assertEquals(DEVICE_ID, sent.single().deviceId)
        assertEquals(0, queue.queueSize)
    }

    @Test
    fun guestEventsAreSentEvenWhenTheIdentityIsUnknown() {
        loginA()
        tokens.unreadable = true
        val queue = queue()
        queue.trackOnce()

        queue.flush()

        assertNull(sent.single().authorization)
        assertEquals(0, queue.queueSize)
    }

    // ---------------------------------------------------------------- 撤回与并发

    @Test
    fun withdrawalCancelsTheRequestInFlight() {
        val arrived = CountDownLatch(1)
        answer = {
            arrived.countDown()
            // 不取消就要等满超时（10 秒）
            envelope(0).setHeadersDelay(9, TimeUnit.SECONDS)
        }
        val queue = queue()
        queue.trackOnce()
        val task = pool.submit { queue.flush() }
        assertTrue(arrived.await(5, TimeUnit.SECONDS))
        val cancelledAt = System.nanoTime()

        // 只有队列这一条取消路径（不靠 InFlightCalls 的全局作废）
        queue.onPrivacyChanged(PrivacyStateRaw.BASIC_MODE)
        queue.onPrivacyChanged(PrivacyStateRaw.CONSENTED)
        queue.trackOnce()
        task.get(5, TimeUnit.SECONDS)

        assertTrue("立即取消，不等响应", TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - cancelledAt) < 5)
        assertEquals("旧批次的结果不写回、不碰重新同意后的事件", 1, queue.queueSize)
        assertEquals(0, inFlight.size)
    }

    @Test
    fun concurrentTrackingSwitchingAndWithdrawalNeverDeadlock() {
        val queue = queue()
        val running = AtomicBoolean(true)

        fun loop(action: () -> Unit) =
            pool.submit {
                while (running.get()) {
                    now += ApiEventsSink.RATE_LIMIT_PAUSE_MILLIS
                    action()
                }
            }
        val tasks =
            listOf(
                loop { queue.track(ClientEvents.appLaunch(page = "Home")) },
                loop { queue.track(ClientEvents.appLaunch(page = "Home")) },
                loop { queue.flush() },
                loop { queue.requestFlush() },
                loop {
                    loginA()
                    loginB()
                    tokens.inner.clear()
                },
                loop {
                    inFlight.onPrivacyRevoked()
                    queue.onPrivacyChanged(PrivacyStateRaw.BASIC_MODE)
                    queue.onPrivacyChanged(PrivacyStateRaw.CONSENTED)
                    Thread.sleep(5)
                },
            )
        Thread.sleep(2_000)
        // 机器忙时 2 秒里可能一批都没来得及发：继续跑到真的发出过
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (sent.isEmpty() && System.nanoTime() < deadline) Thread.sleep(20)
        running.set(false)
        tasks.forEach { it.get(15, TimeUnit.SECONDS) }

        assertTrue("期间确实在发", sent.isNotEmpty())
        for (request in sent.toList()) {
            val user = request.userIds.toSet().single()
            val expected =
                when (user) {
                    ACCOUNT_A -> "Bearer $ACCESS_A"
                    ACCOUNT_B -> "Bearer $ACCESS_B"
                    else -> null
                }
            assertEquals("令牌与批次的账号一致", expected, request.authorization)
        }
    }
}
