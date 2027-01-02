package com.couli.core.network

import java.util.Collections
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue

/** 本机未决记录存储的三种故障：读不出（含列出）、写不进、删不掉。 */
internal enum class StorageFault { READ, WRITE, DELETE }

/** 可以随时坏掉、随时恢复的未决记录存储；记录本身留在 [inner]，故障期间的操作抛错、不改记录。 */
internal class FaultyPendingKeyBackend(
    val inner: MemoryPendingKeyBackend = MemoryPendingKeyBackend(),
) : PendingKeyBackend {
    private var fault: StorageFault? = null
    private var left = 0
    private var failure: (StorageFault) -> Throwable = ::ordinaryFailure

    /** 从现在起 [fault] 这类操作抛出 [failure]（缺省是存储的普通异常），共 [times] 次（缺省一直抛到 [recover]）。 */
    @Synchronized
    fun breakNow(
        fault: StorageFault,
        times: Int = Int.MAX_VALUE,
        failure: (StorageFault) -> Throwable = ::ordinaryFailure,
    ) {
        this.fault = fault
        this.failure = failure
        left = times
    }

    @Synchronized
    fun recover() {
        fault = null
    }

    @Synchronized
    private fun guard(operation: StorageFault) {
        if (fault != operation || left <= 0) return
        left -= 1
        throw failure(operation)
    }

    override fun read(
        account: String,
        key: String,
    ): PendingKeyRecord? {
        guard(StorageFault.READ)
        return inner.read(account, key)
    }

    override fun list(account: String): List<PendingKeyRecord> {
        guard(StorageFault.READ)
        return inner.list(account)
    }

    override fun write(record: PendingKeyRecord) {
        guard(StorageFault.WRITE)
        inner.write(record)
    }

    override fun delete(
        account: String,
        key: String,
    ) {
        guard(StorageFault.DELETE)
        inner.delete(account, key)
    }

    companion object {
        fun ordinaryFailure(operation: StorageFault): Throwable =
            when (operation) {
                StorageFault.READ -> UnreadableRecordException("测试：记录读不出")
                StorageFault.WRITE -> IllegalStateException("测试：记录写不进")
                StorageFault.DELETE -> IllegalStateException("测试：记录删不掉")
            }
    }
}

/** 假服务收到的一次请求。 */
internal data class SentRequest(
    val path: String,
    val key: String?,
    val body: String,
)

/**
 * 「提交在途时本机未决记录的存储出错」的共用夹具：真实 [ApiClient] 与 [PendingKeyStore]，只换传输层（MockWebServer）和记录后端
 * （[FaultyPendingKeyBackend]）。[onArrival] 在假服务收到请求、还没回答时执行——存储就在请求在途时坏掉。
 */
internal class PendingStorageFaultFixture {
    val storage = FaultyPendingKeyBackend()
    val tokens = MemorySessionTokens("access-A", "refresh-A", SessionScopeRaw.FULL, userId = ACCOUNT)
    private val log = Collections.synchronizedList(mutableListOf<SentRequest>())

    @Volatile
    var onArrival: (SentRequest) -> Unit = {}

    @Volatile
    var answer: (SentRequest) -> MockResponse = { envelope(0, "{}") }

    private val server =
        MockWebServer().apply {
            dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val sent =
                            SentRequest(
                                request.path.orEmpty(),
                                request.getHeader(HeaderNames.IDEMPOTENCY_KEY),
                                request.body.readUtf8(),
                            )
                        log += sent
                        onArrival(sent)
                        return answer(sent)
                    }
                }
            start()
        }

    val api: ApiClient = newProcess()

    /** 同一份本机记录、新的进程内状态：冷启动之后的网络层。 */
    fun newProcess(
        http: OkHttpClient = OkHttpClient(),
        clock: () -> Long = System::currentTimeMillis,
    ): ApiClient =
        ApiClient(
            identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.2.0", build = "1", channel = "official"),
            baseUrl = { server.url("/").toString() },
            context = { NetworkContext(PrivacyRaw.FULL, environmentSettled = true, credentialsReadable = true, UpdateRaw.SUPPORTED) },
            device = Device,
            tokens = tokens,
            pendingKeys = PendingKeyStore(storage) { 0L },
            http = http,
            clock = clock,
            sleeper = {},
            retryPolicy = { RetryPolicy.forOperation(it).copy(timeoutMillis = TIMEOUT_MILLIS) },
        )

    fun close() = server.shutdown()

    fun sent(path: String): List<SentRequest> = synchronized(log) { log.filter { it.path == path } }

    /** 一条结果未知的上一笔（待确认），键 [KEY]、请求体 [Operation.body]。 */
    fun seedUnknown(operation: Operation) = seed(operation, ACCOUNT, PendingKeyStore.UNKNOWN)

    /** [account] 名下的一条本机记录，键 [KEY]。 */
    fun seed(
        operation: Operation,
        account: String,
        stateRaw: String,
    ) = storage.inner.write(
        PendingKeyRecord(
            key = KEY,
            operationId = operation.id,
            body = operation.body,
            account = account,
            stateRaw = stateRaw,
            everUnknown = stateRaw == PendingKeyStore.UNKNOWN,
        ),
    )

    fun submit(
        operation: Operation,
        key: String = KEY,
        ownership: CallOwnership? = null,
    ): ApiResult = returned { api.execute(ApiCall(operation.id, body = operation.body, idempotencyKey = key, ownership = ownership)) }

    fun confirm(
        operation: Operation,
        by: ApiClient = api,
        ownership: CallOwnership? = null,
    ): ApiResult = returned { by.confirmPending(operation.id, target = PendingTarget(ACCOUNT, KEY, ownership)) }

    fun abandon(
        operation: Operation,
        by: ApiClient = api,
        ownership: CallOwnership? = null,
    ): ApiResult = returned { by.abandonPending(operation.id, PendingTarget(ACCOUNT, KEY, ownership)) }

    /** 存储恢复之后下一次进页：按当前账号恢复未决记录，再读这个操作的那一条。 */
    fun nextEntry(
        operation: Operation,
        by: ApiClient = api,
    ): PendingKeyRecord? {
        storage.recover()
        by.restorePending()
        return by.pendingFor(operation.id)
    }

    /** 下一次进页是待确认：还是原键、原请求体。 */
    fun assertPendingAtNextEntry(
        operation: Operation,
        by: ApiClient = api,
    ) = assertPending(operation, nextEntry(operation, by))

    /** 存储恢复后留在原页面（没有切后台、没有冷启动，不做恢复）：已经是待确认，还是原键、原请求体。 */
    fun assertPendingWithoutRestore(operation: Operation) {
        storage.recover()
        assertPending(operation, api.pendingFor(operation.id))
    }

    private fun assertPending(
        operation: Operation,
        record: PendingKeyRecord?,
    ) {
        assertNotNull("记录还在", record)
        assertEquals("待确认", PendingKeyStore.UNKNOWN, record?.stateRaw)
        assertEquals("还是原键", KEY, record?.key)
        assertEquals("还是原请求体", operation.body, record?.body)
    }

    /** 【确认】用原键、原请求体只发一次，服务端给出成功后记录结束。 */
    fun assertConfirmResendsTheOriginal(
        operation: Operation,
        by: ApiClient = api,
    ) {
        val before = sent(operation.path).size
        onArrival = {}
        answer = { envelope(0, "{}") }
        assertTrue("确认得到成功", confirm(operation, by) is ApiResult.Success)
        val after = sent(operation.path)
        assertEquals("确认只发一次", before + 1, after.size)
        assertEquals("原键", KEY, after.last().key)
        assertEquals("原请求体", operation.body, after.last().body)
        assertEquals("键已结束", null, by.pendingFor(operation.id))
    }

    /** 【放弃】对原键调一次作废接口，不重发原操作；作废成功后记录结束。 */
    fun assertAbandonVoidsTheOriginal(operation: Operation) {
        val submits = sent(operation.path).size
        val abandons = sent(ABANDON_PATH).size
        onArrival = {}
        answer = { envelope(0, ABANDONED) }
        assertTrue("放弃得到已作废", abandon(operation) is ApiResult.Abandoned)
        assertEquals("作废接口调一次", abandons + 1, sent(ABANDON_PATH).size)
        assertTrue("作废的是原键", sent(ABANDON_PATH).last().body.contains("\"$KEY\""))
        assertEquals("不重发原操作", submits, sent(operation.path).size)
        assertEquals("键已结束", null, api.pendingFor(operation.id))
    }

    /** 存储坏着的时候再点一次【提交】：不带新键发出。 */
    fun assertNewSubmissionIsNotSent(operation: Operation) {
        val before = sent(operation.path).size
        assertTrue("新的提交在本地拒绝", submit(operation, key = "key-new") is ApiResult.LocalReject)
        assertEquals("没有带新键发出", before, sent(operation.path).size)
    }

    /** 记录登记之后、写出之前被发送前闸门拦下，同时存储出错（抛出 [failure]）。 */
    fun blockedBeforeSending(
        fault: StorageFault,
        failure: (StorageFault) -> Throwable = FaultyPendingKeyBackend::ordinaryFailure,
    ) = CallOwnership(
        api.inFlight.epochs(),
        sendAllowed = {
            val registered = storage.inner.list(ACCOUNT).any { it.stateRaw == PendingKeyStore.IN_FLIGHT }
            if (registered) storage.breakNow(fault, failure = failure)
            !registered
        },
    ) { true }

    private object Device : DeviceCredentials {
        override val deviceId: String? = "device-fixture"
        override val installSecret: String? = "test-only.install.device-a"
    }

    /** 敏感操作与它的业务拒绝码（3xxxx，写入幂等记录）。 */
    enum class Operation(
        val id: String,
        val path: String,
        val body: String,
        val rejectedCode: Int,
    ) {
        WITHDRAW("createWithdrawal", "/v1/withdrawals", """{"amount_fen":1000}""", 30303),
        PAYOUT("savePayoutAccount", "/v1/me/payout-account", """{"payout_method":"alipay","account":"fixture-account"}""", 30308),
        DELETION("requestDeletion", "/v1/me/deletion", "{}", 30412),
        PHONE("bindPhone", "/v1/me/phone", """{"phone":"fixture-phone","code":"fixture-code"}""", 30414),
    }

    companion object {
        const val ACCOUNT = "account-A"
        const val OTHER_ACCOUNT = "account-B"
        const val KEY = "key-original"
        const val ABANDON_PATH = "/v1/idempotency-keys/abandon"
        const val ABANDONED = """{"outcome":"abandoned","original":null}"""
        private const val TIMEOUT_MILLIS = 5_000L

        fun envelope(
            code: Int,
            data: String = "null",
        ): MockResponse =
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody("""{"code":$code,"msg":"","data":$data,"trace_id":"trace-0123456789"}""")

        fun completed(
            code: Int,
            data: String = "null",
        ): MockResponse = envelope(0, """{"outcome":"completed","original":{"code":$code,"msg":"","data":$data}}""")

        /** 服务端收到了请求，回答没有送达。 */
        fun noResponse(): MockResponse = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)

        /** 页面一定拿得到结果：存储出错不从这次调用里抛出去。 */
        @Suppress("TooGenericExceptionCaught") // 任何异常都算没有把结果交回
        fun returned(call: () -> ApiResult): ApiResult =
            try {
                call()
            } catch (error: Exception) {
                throw AssertionError("这次调用没有把结果交回页面，抛出了 $error", error)
            }

        /** 结果标明「原键结果未知」：页面据此进待确认或提示暂时无法确认，不换新键。 */
        fun assertHandedBackAsUnknown(
            message: String,
            result: ApiResult,
        ) {
            val unknown =
                when (result) {
                    is ApiResult.TransportFailure -> result.pendingKeyUnknown
                    is ApiResult.Failure -> result.effect.pendingKeyUnknown
                    else -> false
                }
            assertTrue("$message：要按结果未知交回，实际 $result", unknown)
        }
    }
}
