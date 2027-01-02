package com.couli.feature.login

import com.couli.core.network.ApiClient
import com.couli.core.network.ClientIdentity
import com.couli.core.network.DeviceCredentials
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.PendingKeyBackend
import com.couli.core.network.PendingKeyRecord
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.SessionScopeRaw
import com.couli.core.network.UnreadableRecordException
import com.couli.core.network.UpdateRaw
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * BR-ID-10 细则「敏感操作的幂等键」：绑定手机号提交时本机未决记录读不出，就不能确认有没有上一笔——不发出，给出错误提示；存储恢复后可以照常提交。
 */
class BindPhonePendingUnreadableTest {
    private val server = MockWebServer()
    private val backend = UnreadableBackend()

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.shutdown()

    @Test
    fun bindReportsAnErrorAndSendsNothingUntilTheRecordIsReadable() =
        runBlocking {
            val bind = service()
            backend.failure = UnreadableRecordException("测试：记录读不出")

            val outcome = bind.bind(PHONE, CODE)

            assertEquals(BindPhoneAction.ERROR, outcome.actionRaw)
            assertEquals(LoginService.GENERIC_KEY, outcome.textKey)
            assertEquals("没有发出", 0, server.requestCount)

            backend.failure = null
            server.enqueue(answer("{}"))
            server.enqueue(answer("""{"phone_bound":true}"""))
            assertEquals("恢复后可以照常绑定", BindPhoneAction.DONE, bind.bind(PHONE, CODE).actionRaw)
        }

    /** 读取时抛出取消：不是存储故障，调用方照常被取消；没有发出，之后可以照常绑定。 */
    @Test
    fun cancellationWhileReadingTheRecordReachesTheCaller() =
        runBlocking {
            val bind = service()
            backend.failure = CancellationException("测试：取消")

            val job = launch(Dispatchers.Default) { bind.bind(PHONE, CODE) }
            job.join()

            assertTrue("调用方被取消", job.isCancelled)
            assertEquals("没有发出", 0, server.requestCount)

            backend.failure = null
            server.enqueue(answer("{}"))
            server.enqueue(answer("""{"phone_bound":true}"""))
            assertEquals(BindPhoneAction.DONE, bind.bind(PHONE, CODE).actionRaw)
        }

    @Test
    fun anErrorWhileReadingTheRecordIsNotSwallowed() =
        runBlocking {
            val bind = service()
            backend.failure = StorageCrash()

            val thrown = runCatching { bind.bind(PHONE, CODE) }.exceptionOrNull()

            assertTrue("$thrown", thrown is StorageCrash)
            assertEquals("没有发出", 0, server.requestCount)
        }

    private class StorageCrash : Error("测试：存储崩溃")

    private fun answer(data: String) =
        MockResponse()
            .setHeader("Content-Type", "application/json")
            .setBody("""{"code":0,"msg":"","data":$data,"trace_id":"trace-000001"}""")

    private fun service(): BindPhoneService {
        val tokens = MemorySessionTokens("access-A", "refresh-A", SessionScopeRaw.FULL, "account-A")
        val api =
            ApiClient(
                identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.0.0", build = "1", channel = "official"),
                baseUrl = { server.url("/").toString() },
                context = { NetworkContext(PrivacyRaw.FULL, environmentSettled = true, credentialsReadable = true, UpdateRaw.SUPPORTED) },
                device = FixtureDevice,
                tokens = tokens,
                pendingKeys = PendingKeyStore(backend) { 0L },
                sleeper = {},
            )
        val login = LoginService(api, tokens, NoHost, LegalVersions(1, 1), pendingInvite = PendingInviteCode()) { NOW }
        return BindPhoneService(api, tokens, login, PhoneBindingState(), NoHost) { NOW }
    }

    /** 读（含列出）可以临时抛错的未决记录存储。 */
    private class UnreadableBackend(
        private val inner: MemoryPendingKeyBackend = MemoryPendingKeyBackend(),
    ) : PendingKeyBackend by inner {
        @Volatile var failure: Throwable? = null

        private fun check() {
            failure?.let { throw it }
        }

        override fun read(
            account: String,
            key: String,
        ): PendingKeyRecord? {
            check()
            return inner.read(account, key)
        }

        override fun list(account: String): List<PendingKeyRecord> {
            check()
            return inner.list(account)
        }
    }

    private object NoHost : LoginHost, BindPhoneHost {
        override fun phoneBound(owner: BindPhoneOwner) = Unit

        override fun updateState() = AfterLoginUpdate.SUPPORTED

        override fun hasPendingAction() = false

        override fun closeLogin() = Unit

        override fun resumePending() = Unit

        override fun discardPending() = Unit

        override fun enterForceUpdate() = Unit

        override fun sessionChanged() = Unit

        override fun sessionSynced() = Unit

        override fun sessionEnded() = Unit
    }

    private object FixtureDevice : DeviceCredentials {
        override val deviceId: String = "device-fixture"
        override val installSecret: String = "install-fixture"
    }

    private companion object {
        const val PHONE = "13800138000"
        const val CODE = "123456"
        const val NOW = 1_700_000_000_000L
    }
}
