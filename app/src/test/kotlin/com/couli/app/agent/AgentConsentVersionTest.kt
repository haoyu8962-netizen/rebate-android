package com.couli.app.agent

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.CallSiteIdentityPin
import com.couli.app.CallSiteServer
import com.couli.app.me.IdentityGapsConsentSupport
import com.couli.core.agent.AgentController
import com.couli.core.agent.AgentPhase
import com.couli.core.agent.ApiAgentContractPort
import com.couli.core.clientcore.BundledConfig
import com.couli.core.clientcore.ConfigReply
import com.couli.core.clientcore.ConfigStore
import com.couli.core.me.shanghaiIso
import com.couli.generated.DefaultTexts
import java.io.File
import java.util.Collections
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * BR-AI-13 细则「当前版本的取值」④：同意 AI 服务时提交的 version 用上一次成功的 /v1/config 里的 legal.ai_third_party.version；没有或不合法先重新拉取
 * 一次，仍没有就不提交、按配置加载失败提示；包内默认配置（里面也写着 1）不算。拉取期间换账号、离开页面、撤回隐私都不提交。撤回与【暂不使用】
 * （accepted=false）不等版本，照发。真实 ConfigStore → AppAgent → ApiClient → MockWebServer，配置拉取由测试控制。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class AgentConsentVersionTest {
    private lateinit var server: MockWebServer
    private lateinit var world: IdentityGapsConsentSupport
    private lateinit var agent: AppAgent
    private lateinit var store: ConfigStore
    private val service = CallSiteServer { "null" }
    private val fetches = mutableListOf<(ConfigReply) -> Unit>()
    private val logs: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private var env = "test"

    /** 服务端记下同意或撤回、结果回到主线程的那一刻。 */
    private var recorded: () -> Unit = {}
    private var now = IdentityGapsConsentSupport.NOW
    private val loadFailed get() = DefaultTexts.text("state.load_failed.desc")

    @Before
    fun start() {
        server = MockWebServer()
        server.dispatcher = service
        server.start()
    }

    @After
    fun stop() = server.shutdown()

    // ---------------------------------------------------------------- 同意

    @Test
    fun versionTwoIsSubmittedAndClearsTheLapse() {
        launch(ok("2"))
        agree()
        CallSiteIdentityPin.idleUntil { controller().currentPhase == AgentPhase.READY }
        assertEquals(listOf(consent("2", accepted = true)), sent())
        assertFalse("服务端升到 2 后同意能成功", agent.consentLapse.blocks(agent.identity().ownerKey))
        assertEquals("配置里有版本：不另拉", 0, fetches.size)
    }

    @Test
    fun theSavedConfigOfTheLastRunCounts() {
        launch(saved = """{"format":1,"saved_at":1,"data":{"legal":{"ai_third_party":{"version":3}}}}""")
        agree()
        CallSiteIdentityPin.idleUntil { sent().isNotEmpty() }
        assertEquals(listOf(consent("3", accepted = true)), sent())
    }

    /** 没有时：结果回来之前 0 个请求（包内默认的 1 不用），连点只拉一次、只提交一次；client_at 是点击那一刻。 */
    @Test
    fun missingVersionRefetchesOnceThenSubmitsOnce() {
        launch()
        val ticket = askAgain()
        val tappedAt = now
        repeat(3) { controller().consentAgree(ticket) }
        now += 7_000
        CallSiteIdentityPin.settle()
        assertEquals("只拉一次", 1, fetches.size)
        assertTrue("拉回来之前不提交", sent().isEmpty())

        answer(ok("2"))
        CallSiteIdentityPin.idleUntil { controller().currentPhase == AgentPhase.READY }
        controller().consentAgree(ticket)
        CallSiteIdentityPin.settle()
        assertEquals(listOf(consent("2", accepted = true)), sent())
        assertEquals(JsonPrimitive(shanghaiIso(tappedAt)), bodies().single()["client_at"])
        assertEquals(1, fetches.size)
    }

    /** 重新拉取失败、拉回来仍没有、不合法：不提交，提示加载失败，留在【重新同意】；之后再点能成功。 */
    @Test
    fun stillMissingAfterTheRefetchSendsNothingAndSaysSo() {
        val replies = listOf(ConfigReply(ConfigReply.FAILURE, null, null), ConfigReply(ConfigReply.OK, "{}", null), ok("0"), ok("\"2\""))
        launch()
        for (reply in replies) {
            agent.toast.value?.let { agent.consumeToast(it.id) }
            agree()
            answer(reply)
            CallSiteIdentityPin.settle()
            val label = "${reply.kindRaw} ${reply.bodyJson}"
            assertTrue(label, sent().isEmpty())
            assertEquals(label, loadFailed, agent.toast.value?.text)
            assertEquals(label, AgentPhase.CONSENT_DECLINED, controller().currentPhase)
            assertTrue(label, agent.consentLapse.blocks(agent.identity().ownerKey))
        }
        agree()
        answer(ok("2"))
        CallSiteIdentityPin.idleUntil { controller().currentPhase == AgentPhase.READY }
        assertEquals(listOf(consent("2", accepted = true)), sent())
    }

    /** 用着的时候服务端升了版：刚提交过的那一版又被要求重新同意，先拉一次最新配置，按新版本提交，不再重复提交旧的。 */
    @Test
    fun askedAgainAfterSubmittingTheSameVersionRefetchesFirst() {
        launch(ok("1"))
        agreeOnce(1)
        lapseAgain()
        agree()
        CallSiteIdentityPin.settle()
        assertEquals("先拉一次", 1, fetches.size)
        assertEquals("拉回来之前不提交", listOf(consent("1", accepted = true)), sent())

        answer(ok("2"))
        CallSiteIdentityPin.idleUntil { controller().currentPhase == AgentPhase.READY }
        assertEquals(listOf(consent("1", accepted = true), consent("2", accepted = true)), sent())
    }

    /** 拉不到就提示加载失败、不重复提交旧版本；拉到了但版本没变（例如在别的设备上撤回过）照常提交。 */
    @Test
    fun askedAgainWithTheSameVersionNeedsASuccessfulRefetch() {
        launch(ok("1"))
        agreeOnce(1)
        lapseAgain()
        agree()
        answer(ConfigReply(ConfigReply.FAILURE, null, null))
        CallSiteIdentityPin.settle()
        assertEquals("旧版本不再提交", 1, sent().size)
        assertEquals(loadFailed, agent.toast.value?.text)
        assertEquals(AgentPhase.CONSENT_DECLINED, controller().currentPhase)

        agree()
        answer(ok("1"))
        CallSiteIdentityPin.idleUntil { controller().currentPhase == AgentPhase.READY }
        assertEquals(List(2) { consent("1", accepted = true) }, sent())
    }

    /** 另一个归属（这里是另一个环境）的撤回落定时已经换回来了：此刻这个人同意过哪一版照旧记着，再被要求同意仍先拉最新配置。 */
    @Test
    fun someoneElsesWithdrawalDoesNotForgetTheVersionAgreedHere() {
        launch(ok("1"))
        agreeOnce(1)
        env = "other"
        agent.sync()
        recorded = {
            env = "test"
            agent.sync()
        }
        agent.withdrawConsent(agent.openWithdrawConfirm { true }!!, { true }) {}
        CallSiteIdentityPin.idleUntil { logs.any { it.startsWith("agent consent withdraw ok=true") } }
        recorded = {}
        CallSiteIdentityPin.settle()

        lapseAgain()
        agree()
        CallSiteIdentityPin.settle()
        assertEquals("先拉一次", 1, fetches.size)
        assertEquals("拉回来之前不提交", listOf(consent("1", accepted = true), consent("1", accepted = false)), sent())
    }

    @Test
    fun leavingThePageWhileRefetchingSubmitsNothing() {
        val ways =
            mapOf<String, () -> Unit>(
                "切走" to { agent.onTab("Home") },
                "切走又回来" to {
                    agent.onTab("Home")
                    agent.onTab(AppAgent.AGENT_ROUTE)
                },
                "进后台又回来" to {
                    agent.onForeground(false)
                    agent.onForeground(true)
                },
            )
        for ((label, leave) in ways) {
            start(label)
            leave()
            assertNothingSubmitted(label)
            stop()
        }
    }

    @Test
    fun changingTheAccountOrWithdrawingPrivacyWhileRefetchingSubmitsNothing() {
        start("换账号")
        world.tokens.inner.save(CallSiteIdentityPin.ACCESS_B, CallSiteIdentityPin.REFRESH_B, "full", CallSiteIdentityPin.ACCOUNT_B)
        assertNothingSubmitted("换账号")
        stop()

        start("撤回隐私")
        world.privacy.withdraw()
        assertNothingSubmitted("撤回隐私")
    }

    // ---------------------------------------------------------------- 撤回与【暂不使用】

    /** 撤回不能被版本挡住：没有版本也立刻发、不先拉配置；服务端判撤回不看版本。有版本时照用。 */
    @Test
    fun withdrawingNeverWaitsForAVersion() {
        for ((config, version) in listOf(null to "1", ok("2") to "2")) {
            launch(config)
            val before = sent().size
            agent.withdrawConsent(agent.openWithdrawConfirm { true }!!, { true }) {}
            CallSiteIdentityPin.idleUntil { logs.any { it.startsWith("agent consent withdraw ok=true") } }
            assertEquals(listOf(consent(version, accepted = false)), sent().drop(before))
            assertEquals("不先拉配置", 0, fetches.size)
            logs.clear()
        }
    }

    @Test
    fun decliningTheSheetIsRecordedWithoutAVersion() {
        launch()
        controller().consentDecline(askAgain())
        CallSiteIdentityPin.idleUntil { sent().isNotEmpty() }
        assertEquals(listOf(consent("1", accepted = false)), sent())
        assertEquals(0, fetches.size)
    }

    // ---------------------------------------------------------------- 接线

    /** 装配在 AppModule：不接的话同意永远提交不了；接成生效配置（configData）就会用到包内默认的 1。 */
    @Test
    fun theAppReadsTheVersionFromTheLastSuccessfulConfig() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
        val module = File(root, "app/src/main/kotlin/com/couli/app/AppModule.kt").readText().filterNot(Char::isWhitespace)
        assertTrue(module.contains("consentVersion={config.store.aiConsentVersion},refreshConfig=config.store::refresh,"))
    }

    // ---------------------------------------------------------------- 装配

    /** 会员 A 在 Agent 页、「AI 同意失效」（点【重新同意】即弹框）；[config] 为已成功拉到的配置，[saved] 为 LKG 文件。 */
    private fun launch(
        config: ConfigReply? = null,
        saved: String? = null,
    ) {
        fetches.clear()
        store =
            ConfigStore(
                readFile = { saved },
                writeFile = {},
                fetcher = { _, done -> fetches += done },
                clock = { 0L },
                bundled = BundledConfig.dataJson,
            )
        store.loadLocal()
        config?.let {
            store.onForeground()
            fetches.removeAt(0)(it)
        }
        world = IdentityGapsConsentSupport(server)
        val main = Handler(Looper.getMainLooper())
        val port = ApiAgentContractPort(world.client, { runnable -> main.post(runnable) }, allowed = { agent.requestsAllowed() })
        agent =
            AppAgent(
                client = world.client,
                tokens = world.tokens,
                routing = world.routing,
                privacy = world.privacy,
                port = { port },
                envKey = { env },
                configData = { store.snapshots.value.data },
                mask = MutableStateFlow(false),
                track = {},
                serverForced = {},
                trade = null,
                consentRecorded = { recorded() },
                consentVersion = { store.aiConsentVersion },
                refreshConfig = store::refresh,
                clock = { now },
                log = { logs += it },
            ).also { it.connect() }
        agent.onTab(AppAgent.AGENT_ROUTE)
        val owner = agent.identity().ownerKey
        assertTrue(agent.consentLapse.lapse(owner, owner, null))
        agent.ensure()
        CallSiteIdentityPin.settle()
    }

    private fun controller(): AgentController = agent.controller.value!!

    private fun askAgain() =
        controller().let { page ->
            page.consentReopen(page.snapshot.value.page)
            checkNotNull(page.snapshot.value.consent)
        }

    private fun agree() = controller().consentAgree(askAgain())

    private fun agreeOnce(version: Int) {
        agree()
        CallSiteIdentityPin.idleUntil { controller().currentPhase == AgentPhase.READY }
        assertEquals(listOf(consent("$version", accepted = true)), sent())
        assertEquals(0, fetches.size)
    }

    /** 服务端又回 AI 10004：同一归属的控制器同步停下，等【重新同意】。 */
    private fun lapseAgain() {
        val owner = agent.identity().ownerKey
        assertTrue(agent.consentLapse.lapse(owner, owner, controller()))
        CallSiteIdentityPin.settle()
        assertEquals(AgentPhase.CONSENT_DECLINED, controller().currentPhase)
    }

    /** 点了【同意并使用】、配置还在拉。 */
    private fun start(label: String) {
        if (!::world.isInitialized) launch() else relaunch()
        agree()
        CallSiteIdentityPin.settle()
        assertEquals(label, 1, fetches.size)
    }

    private fun relaunch() {
        server = MockWebServer()
        server.dispatcher = service
        server.start()
        launch()
    }

    private fun assertNothingSubmitted(label: String) {
        answer(ok("2"))
        CallSiteIdentityPin.settle()
        assertNotNull("$label：配置确实拉到了", store.aiConsentVersion)
        assertTrue("$label：不提交", sent().isEmpty())
        assertNull("$label：不提示", agent.toast.value)
    }

    private fun answer(reply: ConfigReply) = fetches.last()(reply)

    private fun ok(version: String) = ConfigReply(ConfigReply.OK, """{"legal":{"ai_third_party":{"version":$version}}}""", null)

    private fun bodies(): List<JsonObject> =
        service.to("/v1/consents").map { Json.parseToJsonElement(checkNotNull(service.bodies[it])) as JsonObject }

    private data class Sent(
        val type: String,
        val version: String,
        val accepted: String,
    )

    private fun consent(
        version: String,
        accepted: Boolean,
    ) = Sent("\"ai_third_party\"", version, accepted.toString())

    private fun sent(): List<Sent> = bodies().map { Sent("${it["type"]}", "${it["version"]}", "${it["accepted"]}") }
}
