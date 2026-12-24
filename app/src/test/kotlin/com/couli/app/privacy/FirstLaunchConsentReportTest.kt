package com.couli.app.privacy

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.AppModule
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.clipboard.ClipboardReviewLogin0724Graph
import com.couli.app.clipboard.ClipboardReviewLogin0724Wire
import com.couli.app.web.BridgeHostRegistry
import com.couli.core.clientcore.BundledConfig
import com.couli.core.clientcore.ClientPlatformRaw
import com.couli.core.clientcore.PrivacyStateRaw
import com.couli.core.clientcore.TrackerQueue
import com.couli.core.config.CouliPreferenceNamespaces
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ClientIdentity
import com.couli.core.network.CredentialReadBarrier
import com.couli.core.network.DeviceRegistry
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.HeaderNames
import com.couli.core.network.InFlightCalls
import com.couli.core.network.LocalRejectReason
import com.couli.core.network.MemoryDeviceCredentialStore
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.PageApi
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.ReplayMode
import com.couli.core.network.RetryPolicy
import com.couli.core.network.SessionIdentity
import com.couli.core.network.SessionScopeRaw
import com.couli.core.network.StoredDevice
import com.couli.core.network.UpdateRaw
import com.couli.core.privacy.PrivacyDecision
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.PrivacyStore
import com.couli.core.privacy.PromptStage
import com.couli.core.privacy.SharedPreferencesPrivacyStore
import com.couli.core.privacy.ShownPolicyVersions
import com.couli.core.router.PrivacyState
import com.couli.feature.login.LegalVersions
import com.couli.feature.trade.webCodeAccountTag
import java.time.Duration
import java.time.OffsetDateTime
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Provider
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 首启同意上报（BR-ID-11、BR-ID-12）：点【同意】时把协议版本、点击时间与待上报标记一起落盘，设备注册成功后各发一条，失败退避重试、
 * 进程重启续报，撤回同意即作废。装配全部取自真实的 AppModule（隐私闸门、撤回清理、上报），本机假服务收请求；[Process] 是一次进程，
 * 落盘的东西（偏好、设备凭据、会话）跨进程保留。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
@Suppress("LargeClass") // 同一套装配，规则逐条一个用例
class FirstLaunchConsentReportTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val main get() = shadowOf(Looper.getMainLooper())
    private lateinit var server: MockWebServer
    private val consents = CopyOnWriteArrayList<RecordedConsent>()
    private var consentReply: (RecordedConsent) -> MockResponse = { ok("""{"consent_id":"c-1"}""") }
    private var now = TAPPED_AT
    private val deviceStore = MemoryDeviceCredentialStore()
    private val tokens = MemorySessionTokens()
    private val running = mutableListOf<Process>()

    private class RecordedConsent(
        val body: JsonObject,
        val authorization: String?,
        val deviceId: String?,
    ) {
        val type = text("type")
        val version = body.getValue("version").jsonPrimitive.int
        val clientAtMillis = OffsetDateTime.parse(text("client_at")).toInstant().toEpochMilli()

        fun text(key: String) = body.getValue(key).jsonPrimitive.content
    }

    /** 一次进程：真实的闸门、清理名单、设备注册、网络核心与上报。 */
    private inner class Process(
        legal: LegalVersions = AppModule.legalVersions(),
        online: () -> JsonObject? = { null },
    ) {
        @Volatile
        var alive = true
        private val inFlight = InFlightCalls()
        private val barrier = CredentialReadBarrier()
        lateinit var privacy: AppPrivacy
            private set
        private val device =
            DeviceRegistry(
                platform = ClientPlatformRaw.ANDROID,
                idReader = { "0123456789abcdef" },
                store = deviceStore,
                privacy = { if (consented()) PrivacyStateRaw.CONSENTED else PrivacyStateRaw.BASIC_MODE },
                client = { client },
                epochs = inFlight::epochs,
                readBarrier = barrier,
            )
        val client: ApiClient =
            ApiClient(
                identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.2.0", build = "1", channel = "official"),
                baseUrl = { if (alive) server.url("/").toString() else null },
                context = {
                    val conclusion =
                        when (privacy.conclusion) {
                            PrivacyState.CONSENTED -> PrivacyRaw.FULL
                            PrivacyState.BASIC_MODE -> PrivacyRaw.BASIC
                            PrivacyState.NOT_DECIDED -> PrivacyRaw.UNDECIDED
                        }
                    NetworkContext(conclusion, true, !privacy.credentialAccess.cleanupPending, UpdateRaw.SUPPORTED)
                },
                device = device,
                tokens = tokens,
                pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
                http = OkHttpClient(),
                sleeper = {},
                retryPolicy = { RetryPolicy.forOperation(it).copy(timeoutMillis = 5_000) },
                inFlight = inFlight,
                readBarrier = barrier,
            )
        val cleaners =
            AppModule.credentialCleaners(context, tokens, inFlight, Provider { device }, Provider { tracker() }, BridgeHostRegistry())
        private val report = AppModule.firstLaunchConsentReport(context, Provider { client }, Provider { privacy })
        private val gate =
            AppModule.privacyGate(
                context,
                cleaners,
                Provider { device },
                Provider { error("本用例不初始化联盟") },
                Provider { error("本用例不初始化推送") },
                legal,
                Provider { report },
                barrier,
                inFlight,
                CurrentLegalVersions(legal, online),
            )

        init {
            running += this
            privacy = AppPrivacy(gate, environmentSettled = { true }, clock = { now }).also { it.coldStart() }
        }

        private fun consented() = privacy.conclusion == PrivacyState.CONSENTED && !privacy.credentialAccess.cleanupPending
    }

    @Before
    fun start() {
        listOf(CouliPreferenceNamespaces.PRIVACY_DECISION, FirstLaunchConsentStore.NAME).forEach { name ->
            context.deleteSharedPreferences(name)
        }
        server = MockWebServer()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    when (request.path) {
                        "/v1/devices" -> {
                            ok("""{"device_id":"device-1","install_secret":"test-only.install.device-a"}""")
                        }

                        "/v1/consents" -> {
                            val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                            val token = request.getHeader(HeaderNames.AUTHORIZATION)
                            val consent = RecordedConsent(body, token, request.getHeader(HeaderNames.DEVICE_ID))
                            consents += consent
                            consentReply(consent)
                        }

                        else -> {
                            envelope(50000)
                        }
                    }
            }
        server.start()
    }

    @After
    fun stop() {
        running.forEach { it.alive = false }
        settle()
        server.shutdown()
    }

    // ---------------------------------------------------------------- 版本与内容

    @Test
    @Config(shadows = [ClipboardReviewLogin0724Wire::class, ClipboardReviewCipher0724::class])
    fun theVersionsRecordedAtFirstLaunchAreTheOnesLoginReports() {
        Process().privacy.agree()
        val recorded = FirstLaunchConsentStore(context).read()!!
        assertEquals("首启记下的", mapOf("privacy" to 1, "agreement" to 1), recorded.versions)
        assertEquals("1", SharedPreferencesPrivacyStore(context).consentedVersion)
        running.forEach { it.alive = false }

        ClipboardReviewLogin0724Graph().use { graph ->
            graph.loginAs(ClipboardReviewLogin0724Wire.PHONE_A)
            val body = ClipboardReviewLogin0724Wire.calls.single { it.first == "/v1/auth/login/sms" }.second
            val request = Json.parseToJsonElement(body).jsonObject
            val sent = request.getValue("legal_versions").jsonObject
            assertEquals("登录报的", recorded.versions, sent.mapValues { it.value.jsonPrimitive.int })
        }
        assertEquals("都是包内这一份", LegalVersions.parse(BundledConfig.dataJson), AppModule.legalVersions())
    }

    /** 闸门记下的、报上去的都是装配给它的那一份，不是另一个写死的数。 */
    @Test
    fun theReportCarriesTheVersionsGivenToTheGate() {
        Process(LegalVersions(privacy = 7, agreement = 5)).privacy.agree()
        until("两条都报上") { consents.size == 2 && pending() == null }
        assertEquals("7", SharedPreferencesPrivacyStore(context).consentedVersion)
        val sent = consents.associate { it.type to it.version }
        assertEquals(mapOf("privacy" to 7, "agreement" to 5), sent)
    }

    @Test
    fun onePrivacyAndOneAgreementRecordAreSentOnceTheDeviceIsRegistered() {
        Process().privacy.agree()
        until("两条都报上") { consents.size == 2 && pending() == null }

        assertEquals(listOf("privacy", "agreement"), consents.map { it.type })
        consents.forEach { consent ->
            assertEquals(setOf("type", "version", "accepted", "channel", "client_at"), consent.body.keys)
            assertEquals(1, consent.version)
            assertEquals("true", consent.text("accepted"))
            assertEquals("first_launch", consent.text("channel"))
            assertEquals("device-1", consent.deviceId)
            assertNull("设备级记录不带令牌", consent.authorization)
            assertEquals("client_at 是点击时间", TAPPED_AT, consent.clientAtMillis)
        }
        restart()
        assertNothingMoreIsSent("报成功之后，下次冷启动不再报")
    }

    @Test
    fun tappingAgreeAgainDoesNotSendAgain() {
        val app = Process()
        app.privacy.agree()
        now += 5_000
        app.privacy.agree()
        until("两条都报上") { consents.size == 2 && pending() == null }
        app.privacy.agree()
        app.privacy.initializeIfReady()
        assertNothingMoreIsSent("重复点【同意】不重复发")
        assertEquals("时间是第一次点的", listOf(TAPPED_AT, TAPPED_AT), consents.map { it.clientAtMillis })
    }

    // ---------------------------------------------------------------- 失败、重启

    @Test
    fun offlineRecordsAreSentAfterTheNetworkReturns() {
        consentReply = { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        Process().privacy.agree()
        until("断网时试过不止一轮") { consents.size >= 4 }
        now += 3_600_000
        consentReply = { ok("""{"consent_id":"c-1"}""") }
        until("恢复后补报") { pending() == null }
        assertEquals("时间仍是点击时间，不是重试时间", setOf(TAPPED_AT), consents.map { it.clientAtMillis }.toSet())
    }

    @Test
    fun aKilledProcessContinuesOnTheNextColdStart() {
        consentReply = { envelope(50000) }
        Process().privacy.agree()
        until("被杀之前没报成") { consents.size >= 2 }
        consentReply = { ok("""{"consent_id":"c-1"}""") }
        now += 86_400_000
        kill()
        consents.clear()

        Process()
        until("重启后续报") { pending() == null }
        assertEquals(listOf("privacy", "agreement"), consents.map { it.type })
        assertEquals(setOf(TAPPED_AT), consents.map { it.clientAtMillis }.toSet())
    }

    @Test
    fun onlyTheFailedOneIsSentAgain() {
        consentReply = { if (it.type == "privacy") ok("""{"consent_id":"c-1"}""") else envelope(50000) }
        Process().privacy.agree()
        until("协议那条重试过") { consents.count { it.type == "agreement" } >= 2 }
        assertEquals("成功的那条不再发", 1, consents.count { it.type == "privacy" })
        assertEquals(setOf("agreement"), pending()?.versions?.keys)
        kill()
        consents.clear()
        consentReply = { ok("""{"consent_id":"c-1"}""") }

        Process()
        until("重启后只补没成功的") { pending() == null }
        assertEquals(listOf("agreement"), consents.map { it.type })
    }

    /** 重试也不会成功的错误（20001 等）：本次进程不再试，标记留着，下次冷启动再试一次。 */
    @Test
    fun anErrorThatCannotSucceedWaitsForTheNextColdStart() {
        consentReply = { envelope(20001, """{"fields":["version"]}""") }
        Process().privacy.agree()
        until("各试过一次") { consents.size == 2 }
        assertNothingMoreIsSent("本次进程不再试")
        assertEquals(setOf("privacy", "agreement"), pending()?.versions?.keys)
        restart()
        until("下次冷启动各再试一次") { consents.size == 4 }
        assertNothingMoreIsSent("仍只试一次")
    }

    // ---------------------------------------------------------------- 登录态

    @Test
    fun aGuestsRecordStaysOnTheDeviceAfterSigningIn() {
        consentReply = { envelope(50000) }
        Process().privacy.agree()
        until("游客时没报成") { consents.size >= 2 }
        kill()
        consents.clear()
        consentReply = { ok("""{"consent_id":"c-1"}""") }
        signIn("account-A")

        Process()
        until("登录之后补报") { pending() == null }
        assertEquals(2, consents.size)
        consents.forEach {
            assertNull("带上令牌会被记成用户级", it.authorization)
            assertEquals("device-1", it.deviceId)
        }
    }

    /** 已登录的用户重新同意（政策升级）：契约带令牌记用户级，登录用户的同意只按用户级判断（BR-ID-12）。 */
    @Test
    fun aSignedInUsersOwnTapIsTheirRecord() {
        SharedPreferencesPrivacyStore(context).apply {
            consentedVersion = "0"
            consentedAtMillis = 1L
            decisionRaw = PrivacyDecision.CONSENTED.raw
        }
        deviceStore.stored = StoredDevice.Present("device-1", "test-only.install.device-a")
        signIn("account-A")
        consentReply = { envelope(50000) }
        Process().privacy.agree()
        until("本人在场时带令牌") { consents.size >= 2 }
        assertEquals(setOf("Bearer access-account-A"), consents.map { it.authorization }.toSet())
        kill()
        consents.clear()
        consentReply = { ok("""{"consent_id":"c-1"}""") }
        signIn("account-B")

        Process()
        assertNothingMoreIsSent("换了人：不带 B 的令牌，也不改记到设备（下次登录会被复制给 B）")
        assertEquals(setOf("privacy", "agreement"), pending()?.versions?.keys)
        kill()
        signIn("account-A")

        Process()
        until("本人回来再报") { pending() == null }
        assertEquals(setOf("Bearer access-account-A"), consents.map { it.authorization }.toSet())
    }

    /** 点完还一条都没发出去就换了人：归属在点的那一刻定下，不看补报时是谁。 */
    @Test
    fun theSubjectIsFixedAtTheTapNotAtTheFirstSend() {
        SharedPreferencesPrivacyStore(context).apply {
            consentedVersion = "0"
            consentedAtMillis = 1L
            decisionRaw = PrivacyDecision.CONSENTED.raw
        }
        deviceStore.stored = StoredDevice.Present("device-1", "test-only.install.device-a")
        signIn("account-A")
        Process().privacy.agree()
        // 同一个主线程任务里：注册结果还没回来，一条都没发
        assertEquals(0, consents.size)
        signIn("account-B")
        assertNothingMoreIsSent("B 登录着")
        assertEquals("记在 A 名下", webCodeAccountTag("account-A"), pending()?.subject)
    }

    /** 点的那一刻身份读不出：先不定、不发；登录世代没变时读出来是谁就记谁，换过登录就记设备。 */
    @Test
    fun anUnreadableIdentityAtTheTapIsSettledLaterWithinTheSameLogin() {
        val unknown = SessionIdentity.unknown(loginEpoch = 3)
        val cases =
            listOf(
                SessionIdentity(known = true, account = "A", loginEpoch = 3, partition = null) to "A",
                SessionIdentity(known = true, account = null, loginEpoch = 3, partition = null) to "",
                SessionIdentity(known = true, account = "B", loginEpoch = 4, partition = null) to "",
            )
        for ((later, subject) in cases) {
            val api = ScriptedApi { ApiResult.TransportFailure("disconnect", null, null, pendingKeyUnknown = false) }
            val fixture = ReportFixture(api, unknown)
            fixture.report.bindSubject()
            assertNull("先不定", fixture.store.read()?.subject)
            fixture.report.onDeviceRegistered()
            main.idleFor(Duration.ofSeconds(1))
            assertEquals("不知道是谁不发", 0, api.calls.size)

            fixture.who = later
            main.idleFor(Duration.ofSeconds(4))
            assertEquals(subject, fixture.store.read()?.subject)
            assertEquals("带谁的令牌", setOf(subject.ifEmpty { null }), api.calls.map { it.expectedAccount }.toSet())
            fixture.scope.cancel()
        }
    }

    /** 当场补同意取代首启那条：还没定记在谁名下的，只有点的那次登录就是现在这次才算本人的，否则一点不动。 */
    @Test
    fun aRenewedConsentReplacesOnlyTheOldRecordOfTheSamePerson() {
        val unknown = SessionIdentity.unknown(loginEpoch = 3)

        fun user(
            account: String,
            epoch: Long,
        ) = SessionIdentity(known = true, account = account, loginEpoch = epoch, partition = null)

        fun left(
            tapped: SessionIdentity?,
            now: SessionIdentity,
            version: Int = 3,
        ): Set<String>? {
            val api = ScriptedApi { error("不发") }
            val fixture = ReportFixture(api, tapped ?: now)
            if (tapped != null) fixture.report.bindSubject()
            fixture.who = now
            fixture.report.supersedePrivacy("A", version)
            fixture.scope.cancel()
            val rest = fixture.store.read()
            return rest?.versions?.keys
        }
        val both = setOf("privacy", "agreement")
        val agreementOnly = setOf("agreement")
        assertEquals("已定在本人名下", agreementOnly, left(user("A", 3), user("A", 3)))
        assertEquals("没定，还是那次登录", agreementOnly, left(unknown, user("A", 3)))
        assertEquals("没定，期间换过登录", both, left(unknown, user("A", 4)))
        assertEquals("没定，不知道点的时候是哪次登录", both, left(null, user("A", 3)))
        assertEquals("没定，此刻也读不出", both, left(unknown, unknown))
        assertEquals("别人的", both, left(user("B", 3), user("A", 4)))
        assertEquals("首启那条版本更高", both, left(user("A", 3), user("A", 3), version = 0))
    }

    /** 还在报的首启隐私同意只对本人算数：归属与 [aRenewedConsentReplacesOnlyTheOldRecordOfTheSamePerson] 同一个判断。 */
    @Test
    fun aPendingPrivacyConsentCountsOnlyForItsOwnAccount() {
        fun user(
            account: String?,
            epoch: Long,
        ) = SessionIdentity(known = true, account = account, loginEpoch = epoch, partition = null)

        fun pending(
            tapped: SessionIdentity?,
            now: SessionIdentity,
        ): Int? {
            val fixture = ReportFixture(ScriptedApi { error("不发") }, tapped ?: now)
            if (tapped != null) fixture.report.bindSubject()
            fixture.who = now
            fixture.scope.cancel()
            return fixture.report.pendingPrivacy("A")
        }
        val unknown = SessionIdentity.unknown(loginEpoch = 3)
        assertEquals("已定在本人名下", 1, pending(user("A", 3), user("A", 3)))
        assertEquals("没定，还是那次登录", 1, pending(unknown, user("A", 3)))
        assertNull("没定，期间换过登录", pending(unknown, user("A", 4)))
        assertNull("没定，不知道点的时候是哪次登录", pending(null, user("A", 3)))
        assertNull("没定，此刻也读不出", pending(unknown, unknown))
        assertNull("别人的", pending(user("B", 3), user("A", 4)))
        assertNull("游客点的记在设备名下", pending(user(null, 3), user("A", 4)))
    }

    /** 会接着重试的失败不通知；报成了、不再试了各通知一次，之后就不算还在报。 */
    @Test
    fun theOutcomeOfThePrivacyRecordIsToldOnceItIsFinal() {
        fun failure(code: Int): ApiResult {
            val effect = ErrorEffect(code, ErrorEffectKind.TOAST, ReplayMode.NONE, registerPending = false)
            return ApiResult.Failure(code, "", JsonObject(emptyMap()), null, effect, null)
        }
        for ((last, reported) in listOf(ApiResult.Success(null, null, null) to true, failure(20001) to false)) {
            var answer: ApiResult = failure(50000)
            val fixture =
                ReportFixture(ScriptedApi { answer }, SessionIdentity(known = true, account = "A", loginEpoch = 1, partition = null))
            val told = mutableListOf<Triple<String, Int, Boolean>>()
            fixture.report.onPrivacySettled = { account, version, ok -> told += Triple(account, version, ok) }
            fixture.report.bindSubject()
            fixture.report.onDeviceRegistered()
            main.idle()
            assertTrue(told.isEmpty())
            assertEquals("还会重试", 1, fixture.report.pendingPrivacy("A"))
            answer = last
            main.idleFor(Duration.ofSeconds(8))
            assertEquals(listOf(Triple("A", 1, reported)), told)
            assertNull(fixture.report.pendingPrivacy("A"))
            fixture.scope.cancel()
        }
    }

    /** 旧版隐私上报排队等写出时被补同意取代：归属随之失效，网络层写出前的核对会拦下；用户协议那条不受影响。 */
    @Test
    fun aReplacedRecordInFlightIsNoLongerWritten() {
        val api = ScriptedApi { ApiResult.TransportFailure("disconnect", null, null, pendingKeyUnknown = false) }
        val fixture = ReportFixture(api, SessionIdentity(known = true, account = "A", loginEpoch = 1, partition = null))
        fixture.report.bindSubject()
        fixture.report.onDeviceRegistered()
        main.idle()
        val (privacy, agreement) = api.calls.map { it.ownership!! }
        assertTrue(privacy.stillOwned() && agreement.stillOwned())
        fixture.report.supersedePrivacy("A", 3)
        assertFalse("旧版隐私不再写出", privacy.stillOwned())
        assertTrue(agreement.stillOwned())
        main.idleFor(Duration.ofSeconds(4))
        assertTrue("之后也只补用户协议", api.calls.drop(2).isNotEmpty() && api.calls.drop(2).all { "agreement" in it.body!! })
        fixture.scope.cancel()
    }

    /** 登录的不是点同意的人：这一轮就此结束，不再每分钟读一次会话；下次冷启动再看。 */
    @Test
    fun aRecordOfSomeoneElseStopsReadingTheSession() {
        val api = ScriptedApi { ApiResult.Success(null, null, null) }
        val fixture = ReportFixture(api, SessionIdentity(known = true, account = "B", loginEpoch = 1, partition = null))
        fixture.store.bind(fixture.store.read()!!.id, "A")
        fixture.report.onDeviceRegistered()
        main.idle()
        val reads = fixture.reads
        main.idleFor(Duration.ofMinutes(10))
        assertEquals(reads, fixture.reads)
        assertNull("这一轮已结束，本人回来也不算还在报", fixture.report.pendingPrivacy("A"))
        assertEquals(0, api.calls.size)

        fixture.who = SessionIdentity(known = true, account = "A", loginEpoch = 2, partition = null)
        fixture.report.onDeviceRegistered()
        main.idle()
        assertNull("再次触发时是本人就报", fixture.store.read())
        fixture.scope.cancel()
    }

    /** 网关直接回的 429（没有统一外壳）：同样不接着发下一条，固定等 60 秒。 */
    @Test
    fun aGatewayRateLimitEndsTheRoundForAMinute() {
        val api = ScriptedApi { ApiResult.TransportFailure("http", 429, null, pendingKeyUnknown = false) }
        val fixture = ReportFixture(api, SessionIdentity(known = true, account = null, loginEpoch = 1, partition = null))
        fixture.report.onDeviceRegistered()
        main.idleFor(Duration.ofSeconds(59))
        assertEquals("只发了第一条", 1, api.calls.size)
        main.idleFor(Duration.ofSeconds(2))
        assertEquals(2, api.calls.size)
        fixture.scope.cancel()
    }

    /** 限流：这一轮到此为止，不接着发下一条。 */
    @Test
    fun aRateLimitEndsTheRound() {
        consentReply = { envelope(42901).setHeader(HeaderNames.RETRY_AFTER, "30") }
        Process().privacy.agree()
        until("第一条被限流") { consents.size == 1 }
        main.idleFor(Duration.ofSeconds(1))
        settle()
        assertEquals(listOf("privacy"), consents.map { it.type })
    }

    /** 政策升级后重新同意，落盘到一半被杀：新版本不能先于待上报标记落盘，否则下次不再弹窗、也没有可报的。 */
    @Test
    fun aReconsentCutShortIsAskedAgain() {
        val disk =
            SharedPreferencesPrivacyStore(context).apply {
                consentedVersion = "1"
                consentedAtMillis = 1L
                decisionRaw = PrivacyDecision.CONSENTED.raw
            }
        val markers = FirstLaunchConsentStore(context)
        var markedBeforeVersion = false
        val killedAtVersion =
            object : PrivacyStore by disk {
                override var consentedVersion: String?
                    get() = disk.consentedVersion
                    set(value) {
                        markedBeforeVersion = markers.read()?.versions == mapOf("privacy" to 2, "agreement" to 2)
                        error("写 $value 时被杀")
                    }
            }
        val second = { ShownPolicyVersions(privacy = 2, agreement = 2) }
        val gate = PrivacyGate(ConsentRecordingStore(killedAtVersion, markers), { now }, "2", second)
        gate.coldStart()
        assertThrows(IllegalStateException::class.java) { gate.agree() }

        assertTrue("标记先于版本落盘", markedBeforeVersion)
        assertEquals("盘上仍是旧版本", "1", disk.consentedVersion)
        val next = PrivacyGate(ConsentRecordingStore(disk, markers), { now }, "2", second)
        next.coldStart()
        assertEquals("下次冷启动再问一次", PromptStage.FIRST, next.state(now).promptStage)
        next.agree()
        assertEquals("2", disk.consentedVersion)
        assertEquals(TAPPED_AT, disk.consentedAtMillis)
    }

    // ---------------------------------------------------------------- 协议升级（包内与线上取高）

    /** 线上升级：当次运行不打断，下次冷启动重弹；弹窗展示、本机记下、报上去的都是新版本。 */
    @Test
    fun anOnlineUpgradeAsksAgainOnTheNextColdStart() {
        var online: JsonObject? = null
        val app = Process(online = { online })
        app.privacy.agree()
        until("第一次的两条") { consents.size == 2 && pending() == null }
        for ((privacy, agreement) in listOf(2 to 1, 2 to 3)) {
            val before = running.last()
            online = legalConfig(privacy, agreement)
            before.privacy.initializeIfReady()
            assertEquals("当次不打断", PrivacyState.CONSENTED, before.privacy.conclusion)
            kill()
            consents.clear()

            val next = Process(online = { online })
            assertEquals("$privacy/$agreement 重弹", PromptStage.FIRST, next.privacy.state.value.promptStage)
            assertEquals(ShownPolicyVersions(privacy, agreement), next.privacy.fixShownVersions())
            // 点开看过之后线上又升级：记的仍是看过的那一版
            online = legalConfig(9, 9)
            next.privacy.agree()
            until("补报") { consents.size == 2 && pending() == null }
            assertEquals(mapOf("privacy" to privacy, "agreement" to agreement), consents.associate { it.type to it.version })
            online = legalConfig(privacy, agreement)
        }
        kill()
        assertEquals("已是当前版本", PrivacyState.CONSENTED, Process(online = { online }).privacy.conclusion)
    }

    /** 新装机：弹窗先出来、线上配置后到，点开的与记下的都是新版本，下次冷启动不再弹。 */
    @Test
    fun aNewInstallRecordsTheVersionThatArrivedWhileThePromptWasOpen() {
        var online: JsonObject? = null
        val app = Process(online = { online })
        assertTrue(app.privacy.promptShowing)
        online = legalConfig(2, 2)
        assertEquals("点开的", ShownPolicyVersions(2, 2), app.privacy.fixShownVersions())
        app.privacy.agree()
        until("上报") { consents.size == 2 && pending() == null }
        assertEquals("记下的", mapOf("privacy" to 2, "agreement" to 2), consents.associate { it.type to it.version })
        kill()
        assertFalse(Process(online = { online }).privacy.promptShowing)
    }

    /** 基本模式里线上升级不弹；点【开启完整功能】时用新版本。 */
    @Test
    fun anUpgradeInBasicModeIsUsedOnlyWhenTheFullFunctionIsRequested() {
        var online: JsonObject? = null
        Process().privacy.apply {
            disagree()
            stillDisagree()
        }
        kill()
        val app = Process(online = { online })
        online = legalConfig(5, 6)
        assertFalse(app.privacy.promptShowing)
        app.privacy.requestFullFunction()
        app.privacy.agree()
        assertEquals(mapOf("privacy" to 5, "agreement" to 6), pending()?.versions)
    }

    // ---------------------------------------------------------------- 撤回、基本模式、旧安装

    @Test
    fun withdrawingVoidsTheRecordAndALateResultIsNotWrittenBack() {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        consentReply = {
            arrived.countDown()
            release.await(10, TimeUnit.SECONDS)
            ok("""{"consent_id":"c-1"}""")
        }
        val app = Process()
        app.privacy.agree()
        until("第一条在途") { arrived.count == 0L }

        app.privacy.withdraw()
        assertNull("撤回立即作废", pending())
        assertEquals("撤回之后不再发第二条", 1, consents.size)

        // 又同意了：迟到的旧结果不能把新记录标成已报
        consentReply = { envelope(50000) }
        now += 60_000
        app.privacy.requestFullFunction()
        app.privacy.agree()
        release.countDown()
        until("新的一次在报") { consents.count { it.clientAtMillis == TAPPED_AT + 60_000 } >= 2 }
        assertEquals(setOf("privacy", "agreement"), pending()?.versions?.keys)
        assertEquals("旧的那次没有再发", 1, consents.count { it.clientAtMillis == TAPPED_AT })
    }

    /** 隐私中心的撤回请求还在途（本机还没清）：不发新的同意，免得服务端把同意排在撤回之后；同一次同意也不重复开一轮。 */
    @Test
    fun nothingIsWrittenWhileAWithdrawalRequestIsInFlight() {
        val store = FirstLaunchConsentStore(context)
        store.record(TAPPED_AT, privacy = 1, agreement = 1)
        val allowed = mutableListOf<Boolean>()
        var withdrawing = true
        val api =
            object : PageApi {
                override suspend fun send(call: ApiCall): ApiResult {
                    val open = call.ownership!!.sendAllowed!!.invoke()
                    allowed += open
                    return if (open) ApiResult.Success(null, null, null) else ApiResult.LocalReject(LocalRejectReason.CALL_CANCELLED)
                }

                override fun cancelOwned(owner: CallOwnership) = Unit

                override fun epochs() = CallEpochs(0, 0)
            }
        val scope = MainScope()
        val guest = SessionIdentity(known = true, account = null, loginEpoch = 0, partition = null)
        val report = FirstLaunchConsentReport(store, { api }, { guest }, { it }, { true }, { withdrawing }, scope)
        repeat(2) {
            report.onDeviceRegistered()
            main.idle()
        }
        assertEquals("两条各试一次、都没写出", listOf(false, false), allowed)
        withdrawing = false
        main.idleFor(Duration.ofSeconds(2))
        assertEquals("撤回没有成立（仍是已同意）就接着报", listOf(false, false, true, true), allowed)
        assertNull(store.read())
        scope.cancel()
    }

    /** 确认撤回后、本机还没撤回完就被杀：下次启动接着撤回做完，既不当作还同意着，也不补报。 */
    @Test
    fun aWithdrawalCutShortIsFinishedOnTheNextColdStart() {
        consentReply = { envelope(50000) }
        Process().privacy.agree()
        until("没报成") { consents.size >= 2 }
        FirstLaunchConsentStore(context).withdrawConfirmed()
        assertNull("当场作废", pending())
        kill()
        consents.clear()

        val app = Process()
        assertEquals(PrivacyState.BASIC_MODE, app.privacy.conclusion)
        assertNull("设备凭据清了", deviceStore.stored as? StoredDevice.Present)
        assertFalse("做完就去掉标记", FirstLaunchConsentStore(context).withdrawUnfinished)
        assertNothingMoreIsSent("不补报")
        // 之后还能重新同意
        consentReply = { ok("""{"consent_id":"c-1"}""") }
        app.privacy.requestFullFunction()
        app.privacy.agree()
        until("新的同意照常报") { consents.size == 2 && pending() == null }
        restart()
        assertEquals(PrivacyState.CONSENTED, running.last().privacy.conclusion)
    }

    /**
     * 撤回的事务与「清理完成」都没能落盘（盘满等；进程内的偏好已经改了，盘上还是已同意）：「撤回已确认」要留到隐私决定写成之后，
     * 下次启动才不会恢复成已同意。
     */
    @Test
    fun aWithdrawalThatNeverReachedTheDiskIsNotForgotten() {
        val disk = SharedPreferencesPrivacyStore(context)
        val consentedOnDisk = {
            disk.withdrawalCleanupPending = false
            disk.basicMode = false
            disk.consentedVersion = "1"
            disk.consentedAtMillis = 1L
            disk.decisionRaw = PrivacyDecision.CONSENTED.raw
        }
        consentedOnDisk()
        val markers = FirstLaunchConsentStore(context).also { it.record(TAPPED_AT, privacy = 1, agreement = 1) }
        val fullDisk =
            object : PrivacyStore by disk {
                override var withdrawalCleanupPending: Boolean
                    get() = disk.withdrawalCleanupPending
                    set(_) = error("写不进")

                override fun commitWithdrawal() {
                    disk.commitWithdrawal()
                    error("写不进")
                }
            }
        val gate = PrivacyGate(ConsentRecordingStore(fullDisk, markers), { now }, "1")
        gate.withdrawalCleanup = Process().cleaners::cleanAll
        markers.withdrawConfirmed()
        runCatching { gate.withdraw() }
        runCatching { gate.credentialAccess.readable() }

        // 进程没了，读回盘上的
        consentedOnDisk()
        val next = PrivacyGate(ConsentRecordingStore(disk, markers), { now }, "1")
        next.withdrawalCleanup = {}
        next.coldStart()
        assertEquals("下次启动把撤回做完", PrivacyDecision.BASIC_MODE, next.state(now).decision)
        assertFalse("做完才去掉", markers.withdrawUnfinished)
    }

    /** 上次撤回没清干净就又同意了：补做的清理不能抹掉新的同意记录。 */
    @Test
    fun aRetriedWithdrawalCleanupKeepsTheNewConsent() {
        val app = Process()
        var broken = true
        app.cleaners.register("broken_cleaner") { check(!broken) { "清不掉" } }
        consentReply = { envelope(50000) }
        app.privacy.agree()
        until("在报") { consents.isNotEmpty() }
        runCatching { app.privacy.withdraw() }
        assertNull(pending())
        app.privacy.requestFullFunction()
        app.privacy.agree()
        broken = false
        app.privacy.initializeIfReady()
        assertEquals(setOf("privacy", "agreement"), pending()?.versions?.keys)
    }

    @Test
    fun basicModeSendsNothing() {
        val app = Process()
        assertNothingMoreIsSent("还没点")
        app.privacy.disagree()
        app.privacy.stillDisagree()
        assertNothingMoreIsSent("不同意")
        assertNull(pending())
        restart()
        assertNothingMoreIsSent("基本模式冷启动")
        assertEquals("设备注册也没有", 0, server.requestCount)
    }

    /** 旧版同意过、还没报成，新版政策弹窗里选了【仍不同意】：进基本模式即作废。 */
    @Test
    fun enteringBasicModeVoidsAnUnsentRecord() {
        consentReply = { envelope(50000) }
        Process().privacy.agree()
        until("没报成") { consents.size >= 2 }
        kill()
        SharedPreferencesPrivacyStore(context).consentedVersion = "0"
        val app = Process()
        consents.clear()
        app.privacy.disagree()
        app.privacy.stillDisagree()
        assertNull(pending())
        assertNothingMoreIsSent("基本模式")
        assertEquals(0, consents.size)
    }

    /** 升级前就同意过的安装：本机没存用户协议版本，按第 1 版补记，不误弹；没有待上报标记，不上报。 */
    @Test
    fun anInstallThatConsentedBeforeTheUpgradeReportsNothing() {
        SharedPreferencesPrivacyStore(context).apply {
            consentedVersion = "1"
            consentedAtMillis = 1L
            decisionRaw = PrivacyDecision.CONSENTED.raw
        }
        assertEquals("不误弹", PrivacyState.CONSENTED, Process().privacy.conclusion)
        until("设备照常注册") { deviceStore.stored is StoredDevice.Present }
        assertNothingMoreIsSent("不补报")
        assertEquals(0, consents.size)
        assertEquals(1, SharedPreferencesPrivacyStore(context).consentedAgreementVersion)
        kill()
        assertTrue("之后用户协议升级照样重弹", Process(online = { legalConfig(1, 2) }).privacy.promptShowing)
    }

    /** 包内已是第 2 版：没存版本的老安装同意的仍是第 1 版，要弹。 */
    @Test
    fun anInstallWithoutAnAgreementVersionIsAskedWhenTheBundledOneIsNewer() {
        SharedPreferencesPrivacyStore(context).apply {
            consentedVersion = "1"
            consentedAtMillis = 1L
            decisionRaw = PrivacyDecision.CONSENTED.raw
        }
        assertTrue(Process(legal = LegalVersions(privacy = 1, agreement = 2)).privacy.promptShowing)
    }

    // ---------------------------------------------------------------- 工具

    /** 直接给结果的发送口，记下每次调用。 */
    private class ScriptedApi(
        private val answer: () -> ApiResult,
    ) : PageApi {
        val calls = mutableListOf<ApiCall>()

        override suspend fun send(call: ApiCall): ApiResult {
            calls += call
            return answer()
        }

        override fun cancelOwned(owner: CallOwnership) = Unit

        override fun epochs() = CallEpochs(0, 0)
    }

    /** 只有上报本身：身份由 [who] 给，读一次记一次；已有一份待上报的同意。 */
    private inner class ReportFixture(
        api: PageApi,
        var who: SessionIdentity,
    ) {
        var reads = 0
        val scope = MainScope()
        val store = FirstLaunchConsentStore(context).also { it.record(TAPPED_AT, privacy = 1, agreement = 1) }
        private val read = {
            reads += 1
            who
        }
        val report = FirstLaunchConsentReport(store, { api }, read, { it }, { true }, { false }, scope)
    }

    private fun legalConfig(
        privacy: Int,
        agreement: Int,
    ) = Json.parseToJsonElement("""{"legal":{"privacy":{"version":$privacy},"agreement":{"version":$agreement}}}""").jsonObject

    private fun pending(): FirstLaunchConsent? = FirstLaunchConsentStore(context).read()

    private fun signIn(account: String) {
        tokens.clear()
        tokens.save("access-$account", "refresh-$account", SessionScopeRaw.FULL, account)
    }

    private fun kill() {
        running.forEach { it.alive = false }
        settle()
    }

    private fun restart(): Process {
        kill()
        return Process()
    }

    private fun settle() {
        repeat(SETTLE_ROUNDS) {
            main.idle()
            Thread.sleep(SETTLE_SLEEP_MS)
        }
    }

    /** 推进主线程的虚拟时间（退避在主线程上等）并等真实 IO，直到成立。 */
    private fun until(
        label: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!condition() && System.nanoTime() < deadline) {
            main.idleFor(Duration.ofMillis(200))
            Thread.sleep(SETTLE_SLEEP_MS)
        }
        assertTrue(label, condition())
    }

    private fun assertNothingMoreIsSent(label: String) {
        val before = consents.size
        repeat(SETTLE_ROUNDS) {
            main.idleFor(Duration.ofMinutes(2))
            Thread.sleep(SETTLE_SLEEP_MS)
        }
        assertEquals(label, before, consents.size)
    }

    private fun tracker() =
        TrackerQueue(
            readFile = { null },
            writeFile = {},
            sink = { false },
            privacy = PrivacyStateRaw.CONSENTED,
            userId = { null },
            deviceId = "device-1",
            platform = ClientPlatformRaw.ANDROID,
            appVersion = "1.2.0",
            sessionId = "session-test",
            clock = { 0L },
            canUpload = { false },
        )

    private fun ok(data: String) = envelope(0, data)

    private fun envelope(
        code: Int,
        data: String = "{}",
    ): MockResponse =
        MockResponse()
            .setHeader("Content-Type", "application/json")
            .setBody("""{"code":$code,"msg":"","data":$data,"trace_id":"0199a3b4-5c6d-7e8f-9a0b-1c2d3e4f5a6b"}""")

    private companion object {
        /** 2026-12-22 10:00:00（上海）。 */
        const val TAPPED_AT = 1_797_904_800_000L
        const val SETTLE_ROUNDS = 12
        const val SETTLE_SLEEP_MS = 10L
    }
}
