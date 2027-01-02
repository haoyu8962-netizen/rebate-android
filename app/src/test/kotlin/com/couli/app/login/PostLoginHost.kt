package com.couli.app.login

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.test.core.app.ApplicationProvider
import com.couli.app.account.AppAccount
import com.couli.app.clipboard.AppClipboard
import com.couli.app.clipboard.ClipboardPreferences
import com.couli.app.clipboard.SAMPLE_SALT
import com.couli.app.clipboard.SampleCipher
import com.couli.app.me.AppMe
import com.couli.app.me.MeBalanceFixtures
import com.couli.app.me.MeSystemPorts
import com.couli.app.privacy.AppPrivacy
import com.couli.app.routing.AppRouting
import com.couli.app.routing.RouteDestination
import com.couli.app.routing.RoutingPrivacyHooks
import com.couli.app.routing.UpgradeDestination
import com.couli.app.shell.AppShell
import com.couli.app.shell.shellRoutePages
import com.couli.app.wallet.walletRenderedText
import com.couli.core.clientcore.AmountMaskStore
import com.couli.core.clientcore.ConfigReply
import com.couli.core.clientcore.ConfigStore
import com.couli.core.clipboard.ClipRead
import com.couli.core.clipboard.SystemClipboard
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.me.MeLocalStore
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiClientPageApi
import com.couli.core.network.ClientIdentity
import com.couli.core.network.DeviceCredentials
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.NetworkHooks
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.UpdateRaw
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.PrivacyStore
import com.couli.core.privacy.RetryScheduler
import com.couli.core.push.PushTokenSource
import com.couli.core.router.RouteNames
import com.couli.core.router.RouteRequest
import com.couli.core.router.RouteSource
import com.couli.core.router.SharedPreferencesPendingBackend
import com.couli.core.router.UpdateCheck
import com.couli.core.wallet.WalletRateGate
import com.couli.feature.login.LegalVersions
import com.couli.feature.login.LoginOutcome
import com.couli.feature.login.PendingInviteCode
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.robolectric.Shadows.shadowOf

/**
 * 短信登录成功之后去哪的测试宿主：真实 AppShell + NavHost + AppRouting + AppLogin + AppMe + AppClipboard + ApiClient（接线与 AppModule 相同），只有传输层是
 * 本机假服务。时钟停着、由 [pump] 一帧一帧拨，每帧记下屏幕上出现过的提示（[seen]），两秒就收起的轻提示不会漏看。账号、令牌、号码都是测试值。
 */
@Suppress("TooManyFunctions") // 搭建、假服务与读屏幕集中在一处
internal class PostLoginHost(
    private val rule: ComposeContentTestRule,
) : AutoCloseable {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val server = MockWebServer()
    private val active = AtomicInteger(0)
    private val requests = mutableListOf<Pair<String, String>>()
    private val tokens = MemorySessionTokens()
    private val main = Handler(Looper.getMainLooper())

    /** 一个进程里的各个对象。 */
    private class Process(
        val privacy: AppPrivacy,
        val routing: AppRouting,
        val login: AppLogin,
        val clipboard: AppClipboard,
        val me: AppMe,
        val purchase: PostLoginPurchase,
    )

    private var process by mutableStateOf<Process?>(null)
    private var shown = false

    /** 第几次从头打开 App；界面重建、进程恢复不算。 */
    private var launches by mutableIntStateOf(0)

    /** 界面在不在屏上；重建时先收掉再放回来。 */
    private var composed by mutableStateOf(true)

    /** 系统替界面存下的状态（回退栈等），以及正在登记它的那一份。 */
    private var saved: Map<String, List<Any?>>? = null

    /** 盖在外壳上面、不在回退栈里的那一页，见 [showLoose]。 */
    private var loose by mutableStateOf<String?>(null)
    private var registry: SaveableStateRegistry? = null
    private lateinit var nav: NavHostController
    private val app: Process get() = checkNotNull(process)
    val routing: AppRouting get() = app.routing

    /** 来源页上的购买。 */
    val purchase: PostLoginPurchase get() = app.purchase

    /** 手机此刻的时间，由 [pass] 往前拨。 */
    private var now = NOW

    /** 「填写邀请码」放行了没有（Debug 状态文件的替身）；正式包是关着的。 */
    var released = true

    /** /v1/config.invite。 */
    var invite = """{"backfill_hours":168,"required":false,"bind_phone_guide":true}"""

    /** 「注销账号」也放行，并接上账号与安全（同 AppModule）；[start] 之前设。 */
    var deletionPage = false

    var update = UpdateCheck.OK

    /** 登录接口给的 data（不含 tokens、user_id）；登录的账号与会话作用域见 [signIn]。 */
    @Volatile var loginData = """"is_new_user":true"""

    @Volatile private var user = "one"

    @Volatile private var scope = "full"

    /** 账号 → 这个账号的 GET /v1/me 回什么；没登记的是可补填的新号。 */
    val profiles = ConcurrentHashMap<String, () -> MockResponse>()

    /** 账号 → GET /v1/me 等它放行才回。 */
    val holds = ConcurrentHashMap<String, CountDownLatch>()

    /** 账号 → 这个账号的钱包摘要回什么；没登记的取不到。 */
    val summaries = ConcurrentHashMap<String, () -> MockResponse>()

    /** POST /v1/me/inviter 回什么。 */
    @Volatile var bindReply: () -> MockResponse = { envelope("{}") }

    /** 每一帧都要看有没有出现的文字；用例按需要再加。 */
    val watched = mutableSetOf(FAILED, BOUND)
    val seen = mutableSetOf<String>()

    init {
        SharedPreferencesPendingBackend(context).delete()
        listOf(MeLocalStore.NAMESPACE, MeLocalStore.PENDING_NAMESPACE, "couli_amount_mask").forEach {
            context
                .getSharedPreferences(it, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
        }
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    active.incrementAndGet()
                    try {
                        return answer(request)
                    } finally {
                        active.decrementAndGet()
                    }
                }
            }
        server.start()
    }

    override fun close() {
        holds.values.forEach(CountDownLatch::countDown)
        server.shutdown()
    }

    private fun answer(request: RecordedRequest): MockResponse {
        val path = request.path.orEmpty().substringBefore('?')
        synchronized(requests) { requests += "${request.method} $path" to request.body.readUtf8() }
        val account = request.getHeader("Authorization")?.removePrefix("Bearer access-")
        return when (path) {
            "/v1/auth/login/sms" -> {
                envelope("""{"user_id":"$user",$loginData,"tokens":${session(user, scope)}}""")
            }

            "/v1/auth/refresh" -> {
                envelope(session(account ?: user, scope))
            }

            "/v1/me" -> {
                holds[account]?.await(HOLD_S, TimeUnit.SECONDS)
                profiles[account]?.invoke() ?: envelope(profile())
            }

            "/v1/wallet/summary" -> {
                summaries[account]?.invoke() ?: envelope("{}")
            }

            "/v1/me/inviter" -> {
                bindReply()
            }

            // 没有申请过注销
            "/v1/me/deletion" -> {
                envelope("null")
            }

            else -> {
                envelope("{}")
            }
        }
    }

    private fun session(
        user: String,
        scope: String,
    ) = """{"access_token":"access-$user","access_expires_at":"2099-01-01T00:00:00+08:00","refresh_token":"refresh-$user",""" +
        """"refresh_expires_at":"2099-01-01T00:00:00+08:00","session_scope":"$scope"}"""

    // ---------------------------------------------------------------- 进程

    /** 一次冷启动：除了会话和本机存储，所有对象都是新的。 */
    fun start() {
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread {
            saved = null
            process = newProcess()
            launches += 1
        }
        if (!shown) {
            shown = true
            rule.setContent {
                val current = app
                key(launches) {
                    if (composed) {
                        Restorable {
                            nav = rememberNavController()
                            AppShell(
                                routing = current.routing,
                                privacy = current.privacy,
                                homeContent = { Box(Modifier.fillMaxSize()) },
                                navController = nav,
                                login = current.login,
                                clipboard = current.clipboard,
                                me = current.me,
                            )
                            loose?.let { Loose(current, it) }
                        }
                    }
                }
            }
        }
        quiet()
    }

    /** 界面重建（旋转、改字号），回退栈等由系统存下再放回来。[recycled]：进程也被系统回收过，除了会话和本机存储，所有对象都是新的。 */
    fun rebuild(recycled: Boolean = false) {
        rule.runOnUiThread {
            saved = checkNotNull(registry).performSave()
            composed = false
        }
        settle()
        rule.runOnUiThread {
            if (recycled) process = newProcess()
            composed = true
        }
        settle()
    }

    @Composable
    private fun Restorable(content: @Composable () -> Unit) {
        val parent = checkNotNull(LocalSaveableStateRegistry.current)
        val own = remember { SaveableStateRegistry(saved, parent::canBeSaved).also { registry = it } }
        CompositionLocalProvider(LocalSaveableStateRegistry provides own, content = content)
    }

    @Composable
    private fun Loose(
        current: Process,
        route: String,
    ) {
        val pages =
            remember(current, nav) {
                shellRoutePages(
                    current.routing,
                    current.privacy,
                    nav,
                    {},
                    login = current.login,
                    clipboard = current.clipboard,
                    me = current.me,
                )
            }
        Box(Modifier.testTag(LOOSE)) { pages.getValue(route)(RouteDestination(route, "{}", false)) }
    }

    private fun newProcess(): Process {
        val gate =
            PrivacyGate(ConsentedStore(), clock = { now }, bundledPolicyVersion = "3").apply {
                withdrawalCleanup = {}
                retryScheduler = RetryScheduler { _, _ -> }
            }
        val privacy = AppPrivacy(gate, environmentSettled = { true }, clock = { now }).also { it.coldStart() }
        val routing =
            AppRouting(
                context,
                EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() },
                clock = { now },
                initialPrivacy = privacy.conclusion,
                privacyHooks = RoutingPrivacyHooks(promptShowing = { privacy.promptShowing }),
                initialUpdate = update,
            ).also { it.availabilityOverrides = ::overrides }
        return assemble(privacy, routing)
    }

    private fun overrides(): Set<String> = setOfNotNull(PAGE.takeIf { released }, DELETION.takeIf { deletionPage })

    private fun config(): JsonObject = Json.parseToJsonElement("""{"invite":$invite,"features":{"flags":{}}}""").jsonObject

    @Suppress("LongMethod") // 逐项接线
    private fun assemble(
        privacy: AppPrivacy,
        routing: AppRouting,
    ): Process {
        lateinit var mine: AppLogin
        lateinit var page: AppMe
        val client =
            ApiClient(
                identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.0.0", build = "1", channel = "official"),
                baseUrl = { server.url("/").toString() },
                context = { NetworkContext(PrivacyRaw.FULL, environmentSettled = true, credentialsReadable = true, UpdateRaw.SUPPORTED) },
                device = Device,
                tokens = tokens,
                pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { now },
                hooks =
                    NetworkHooks(
                        onSessionStored = { generation ->
                            main.post {
                                mine.onSessionStored(generation)
                                page.syncIdentity()
                            }
                        },
                        onSuccess = { operation, data, valid -> if (operation == "getMe") main.post { page.onMeRead(data, valid) } },
                    ),
                sleeper = {},
            )
        mine =
            AppLogin(
                client,
                tokens,
                routing,
                updateCheck = { update },
                markBelow = {},
                legal = LegalVersions(3, 2),
                pendingInvite = PendingInviteCode(),
                // 本人资料的限流与页面用同一个手机时间，[pass] 能拨过去
                meReadGate = WalletRateGate(CoroutineScope(Dispatchers.Main.immediate), { now }),
            ).also { it.inviteConfig = { config()["invite"] as? JsonObject } }
        val board =
            AppClipboard(
                system = NoClipboard,
                api = ApiClientPageApi(client),
                routing = routing,
                privacy = { privacy.conclusion },
                promptShowing = { privacy.promptShowing },
                configData = ::config,
                prefs = ClipboardPreferences(context, SampleCipher),
                sessionEpoch = { tokens.loginEpoch },
                clock = { now },
                randomSalt = { SAMPLE_SALT.copyOf() },
                pendingInvite = mine.pendingInvite,
            )
        val purchase = PostLoginPurchase(routing) { client.activeUserId() }
        mine.purchaseShowing = purchase.trade::purchaseShowing
        page =
            AppMe(
                client = client,
                tokens = tokens,
                routing = routing,
                privacy = privacy,
                store =
                    ConfigStore(
                        readFile = { null },
                        writeFile = {},
                        fetcher = { _, done -> done(ConfigReply(ConfigReply.OK, config().toString(), null)) },
                        clock = { now },
                        bundled = config().toString(),
                    ),
                login = { mine },
                updateCheck = { update },
                serverForced = {},
                writer = { false },
                local = MeLocalStore(context),
                mask = AmountMaskStore(context),
                system = NoSystem,
                pushSource = NoPush,
                nickname = null,
                notify = null,
                clock = { now },
            )
        if (deletionPage) page.account = account(client, routing, page, mine)
        return Process(privacy, routing, mine, board, page, purchase)
    }

    private fun account(
        client: ApiClient,
        routing: AppRouting,
        me: AppMe,
        login: AppLogin,
    ) = AppAccount(
        client = client,
        tokens = tokens,
        routing = routing,
        me = me,
        wallet = null,
        login = login,
        stepUpPhone = { null },
        phoneBound = login::phoneBound,
        updateCheck = { update },
        serverForced = {},
        clock = { now },
    ).also { it.sync() }

    // ---------------------------------------------------------------- 操作

    fun open(route: String) {
        rule.runOnUiThread { routing.router.open(RouteRequest(route, JsonObject(emptyMap()), RouteSource.IN_APP)) }
        settle()
    }

    /** 把 [route] 直接画在外壳上面、不进回退栈：这一页拿不到自己的回退栈条目。 */
    fun showLoose(route: String) {
        rule.runOnUiThread { loose = route }
        settle()
    }

    /**
     * 在登录页用短信登录成功一次，结果照 LoginViewModel 交给外壳。[code]：游客时期确认过的待绑定码，随登录请求带上；[beforeLeaving]：登录请求已经成功、
     * 结果还没交给外壳时发生的事。
     */
    fun signIn(
        account: String = "one",
        sessionScope: String = "full",
        code: String? = null,
        restricted: Boolean = false,
        beforeLeaving: () -> Unit = {},
    ) {
        user = account
        scope = sessionScope
        if (RouteNames.LOGIN !in stack()) open(RouteNames.LOGIN)
        seen.clear()
        rule.runOnUiThread {
            val login = app.login
            code?.let(login.pendingInvite::set)
            val actions = login.pageConfig(restricted).actions
            val outcome = runBlocking { login.service.login("13800138000", "123456", NOW, restricted) }
            assertEquals(LoginOutcome.LOGGED_IN, outcome.stateRaw)
            beforeLeaving()
            actions.onLoggedIn(outcome)
        }
        settle()
    }

    /** 本人资料刚被限流：会话已经同步完，接下来一分钟里哪里都不能再取（主线程调）。 */
    fun limitProfileReads() {
        shadowOf(Looper.getMainLooper()).idle()
        app.login.meReadGate.start(READS_LIMITED_MS)
    }

    /** 外壳上先有一条还没收起的提示（主线程调）。 */
    fun leaveNotice(text: String) = app.login.showMessage(text)

    /** 本机不再有本人资料，下次进页面要重新取。 */
    fun forgetProfile() {
        rule.runOnUiThread {
            val me = app.me
            me.deps.repo.reset(me.identity.value)
        }
        settle()
    }

    /** 会话没了（退出登录、被清掉）：网络层的通知同 AppModule。 */
    fun signOut() {
        rule.runOnUiThread {
            tokens.clear()
            app.login.syncSession()
            app.me.syncIdentity()
        }
        settle()
        seen.clear()
    }

    /** 系统返回一次；[then]：退场动画还没开始时用户又做的事。 */
    fun back(then: () -> Unit = {}) {
        rule.runOnUiThread {
            nav.popBackStack()
            then()
        }
        settle()
    }

    /** 过去 [millis] 毫秒：手机时间和到点要做的事一起往前走。 */
    fun pass(millis: Long) {
        now += millis
        shadowOf(Looper.getMainLooper()).idleFor(millis, TimeUnit.MILLISECONDS)
        settle()
    }

    /** 点一下界面上的东西之后拨几帧。 */
    fun settle() = repeat(SETTLE) { pump() }

    /** 等到 [condition] 成立或到时限；到时限也返回，由调用方断言看到的是什么。 */
    fun waitUntil(
        seconds: Long = WAIT_S,
        condition: () -> Boolean,
    ) {
        stopWhen(seconds, condition)
        settle()
    }

    /** 同 [waitUntil]，但停在 [condition] 成立的那一帧，不再往前走。 */
    fun stopWhen(
        seconds: Long = WAIT_S,
        condition: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (!condition() && System.nanoTime() < deadline) pump()
    }

    /** 同 [stopWhen]，但画面停着不走（转场停在半路），只处理送到主线程的消息。 */
    fun waitFrozen(
        seconds: Long = WAIT_S,
        condition: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(POLL_MS)
        } while (!condition() && System.nanoTime() < deadline)
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** 画面一帧一帧往前走 [millis] 毫秒，每帧之后看一次 [check]。 */
    fun play(
        millis: Long,
        check: () -> Unit = {},
    ) {
        val end = rule.mainClock.currentTime + millis
        while (rule.mainClock.currentTime < end) {
            pump()
            check()
        }
    }

    /** 等假服务没有在途请求、界面也安静下来（核对「没有发生什么」之前用）。 */
    fun quiet() {
        var calm = 0
        var seenRequests = -1
        while (calm < CALM) {
            pump()
            // 两次查看之间来过又答完的请求也算没安静
            val sent = synchronized(requests) { requests.size }
            calm = if (active.get() == 0 && sent == seenRequests) calm + 1 else 0
            seenRequests = sent
        }
    }

    private fun pump() {
        shadowOf(Looper.getMainLooper()).idle()
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
        watched.forEach { if (count(it) > 0) seen += it }
        Thread.sleep(POLL_MS)
    }

    /** 轻提示都收起之后还留在屏幕上的，才是页面自己的内容。 */
    fun afterToasts() {
        rule.mainClock.advanceTimeBy(TOAST_GONE_MS)
        settle()
    }

    // ---------------------------------------------------------------- 看到的

    fun count(text: String): Int = rule.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().size

    fun has(tag: String): Boolean = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** 屏幕上此刻的全部文字。 */
    fun texts(): List<String> =
        rule
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .flatMap { node -> node.config[SemanticsProperties.Text].map { it.text } }

    /** 转圈的进度（不说到了几成）此刻在不在屏上。 */
    fun spinning(): Boolean =
        rule
            .onAllNodes(
                SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate),
                useUnmergedTree = true,
            ).fetchSemanticsNodes()
            .isNotEmpty()

    /** 画出来的金额，按页面上的先后。 */
    fun amounts(): List<String> =
        rule
            .onAllNodes(SemanticsMatcher("金额") { it.walletRenderedText() != null }, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .flatMap { node -> AMOUNT.findAll(node.walletRenderedText().orEmpty()).map { it.value } }

    @SuppressLint("RestrictedApi")
    fun upgradePage(): Boolean = nav.currentBackStack.value.any { it.destination.hasRoute(UpgradeDestination::class) }

    @SuppressLint("RestrictedApi")
    fun stack(): List<String> =
        nav.currentBackStack.value
            .filter { it.destination.hasRoute(RouteDestination::class) }
            .map { it.toRoute<RouteDestination>().name }

    fun top(): String? = stack().lastOrNull()

    fun requested(line: String): List<String> = synchronized(requests) { requests.filter { it.first == line }.map { it.second } }

    /** 发出过的提交（GET 以外的请求）。 */
    fun submissions(): List<String> = synchronized(requests) { requests.map { it.first }.filterNot { it.startsWith("GET ") } }

    /** 客户端自己发出的绑定请求。 */
    fun binds(): List<String> = requested("POST /v1/me/inviter")

    // ---------------------------------------------------------------- 替身

    private class ConsentedStore : PrivacyStore {
        override var decisionRaw: String = "consented"
        override var consentedVersion: String? = "3"
        override var consentedAtMillis: Long? = 0L
        override var basicMode: Boolean = false
        override var withdrawalCleanupPending: Boolean = false
    }

    private object Device : DeviceCredentials {
        override val deviceId: String = "device-fixture"
        override val installSecret: String = "install-fixture"
    }

    private object NoClipboard : SystemClipboard {
        override fun read(): ClipRead = ClipRead.Unavailable

        override fun write(
            text: String,
            label: String,
        ): Boolean = false
    }

    private object NoPush : PushTokenSource {
        override fun start() = Unit

        override fun stop() = Unit

        override fun current(): String? = null

        override fun subscribe(listener: () -> Unit): () -> Unit = {}
    }

    private object NoSystem : MeSystemPorts {
        override fun pushStatus(): String = "not_asked"

        override fun pushDeniedAt(): Long? = null

        override fun openNotificationSettings() = Unit

        override fun openAppSettings() = Unit

        override fun openExternal(url: String): Boolean = false

        override fun wechatInstalled(): String = "unknown"

        override fun cacheBytes(): Long = 0L

        override fun clearCache(): Boolean = true

        override fun clearWebCache(): Boolean = true

        override fun deviceId(): String = "device-fixture"

        override fun osVersion(): String = "TEST_OS"

        override fun model(): String = "TEST_MODEL"
    }

    companion object {
        const val PAGE = "InviteBackfill"
        const val DELETION = "DeleteAccount"

        /** 「刚才的邀请码未生效：{原因}」的固定部分。 */
        const val FAILED = "刚才的邀请码未生效"
        const val BOUND = "已绑定邀请人"

        /** [showLoose] 的那一页。 */
        const val LOOSE = "loose"
        private val AMOUNT = Regex("-?¥[0-9.,]+")
        private const val NOW = 1_800_000_000_000L
        private const val WAIT_S = 5L
        private const val HOLD_S = 9L
        private const val POLL_MS = 10L
        private const val SETTLE = 12
        private const val CALM = 40
        private const val TOAST_GONE_MS = 5_000L
        private const val READS_LIMITED_MS = 60_000L

        fun envelope(
            data: String,
            code: Int = 0,
        ): MockResponse =
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody("""{"code":$code,"msg":"","data":$data,"trace_id":"trace-000123"}""")

        /** 本人资料；[backfill] 是 invite_backfill 的原始 JSON，null 表示服务端没给这一项。 */
        fun profile(
            backfill: String? = """{"eligible":true,"deadline_at":"2099-01-08T00:00:00+08:00"}""",
            inviterBound: Boolean = false,
        ): String =
            """{"user_id":"one","nickname":"凑狸用户","avatar_url":"","invite_code":"K7M3QX","inviter_bound":$inviterBound,""" +
                backfill?.let { """"invite_backfill":$it,""" }.orEmpty() +
                """"identity_level":"normal","phone_bound":true,""" +
                """"balance":{"available_fen":0,"withdrawable_fen":0,"estimated_total_fen":0},"union_bindings":[],""" +
                """"realname_status":"none","need_reconsent":false,""" +
                """"risk":{"state":"normal","reason_category":null,"frozen_until":null,"prev_risk_state":null}}"""

        /** 钱包摘要：可提现、预估收益、其中已收货（单位分），其余各项固定。 */
        fun summary(
            withdrawable: Long,
            estimated: Long,
            received: Long,
        ): MockResponse =
            envelope(
                MeBalanceFixtures
                    .summary(
                        "available_fen" to MeBalanceFixtures.fen(withdrawable),
                        "withdrawable_fen" to MeBalanceFixtures.fen(withdrawable),
                        "estimated_total_fen" to MeBalanceFixtures.fen(estimated),
                        "pending_credit_fen" to MeBalanceFixtures.fen(received),
                    ).toString(),
            )

        /** 登录接口的 data：新号，带了码、结果是 [result]（[code] 为失败原因）。 */
        fun newAccount(
            result: String? = null,
            code: Int? = null,
        ): String = """"is_new_user":true""" + result?.let { ""","invite_bind":{"result":"$it","code":$code}""" }.orEmpty()
    }
}
