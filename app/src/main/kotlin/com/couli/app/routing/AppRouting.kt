package com.couli.app.routing

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.couli.app.BuildConfig
import com.couli.app.login.AfterLoginFill
import com.couli.app.privacy.ConsentEvent
import com.couli.app.variantDeepLinkConfig
import com.couli.core.config.EnvironmentGate
import com.couli.core.router.DeepLinkConfig
import com.couli.core.router.DeepLinkParser
import com.couli.core.router.GuardDecision
import com.couli.core.router.GuardState
import com.couli.core.router.PendingActionStore
import com.couli.core.router.PrivacyState
import com.couli.core.router.PushLanding
import com.couli.core.router.PushLookupResult
import com.couli.core.router.RouteAvailability
import com.couli.core.router.RouteNavigator
import com.couli.core.router.RouteRequest
import com.couli.core.router.RouteSource
import com.couli.core.router.Router
import com.couli.core.router.SessionState
import com.couli.core.router.SharedPreferencesPendingBackend
import com.couli.core.router.StartupIntent
import com.couli.core.router.StartupIntentQueue
import com.couli.core.router.StartupReadiness
import com.couli.core.router.UpdateCheck
import com.couli.core.router.UpdateState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * AppRouting 需要的两个隐私状态源（APP-02b；生产由 AppModule 接 AppPrivacy）：
 * @property promptShowing 首启弹窗 / 二次说明正在显示（含基本模式补同意，R1-05）；
 * @property credentialsReadable 会话凭据可以读（撤回同意的本地清理已完成，R1-01）；每次判定会话前调用，未完成时它会先重试清理。
 */
class RoutingPrivacyHooks(
    val promptShowing: () -> Boolean = { false },
    val credentialsReadable: () -> Boolean = { true },
)

/** Router 的目标网页白名单（03 §4.4「WebPage」「ExternalPage」）。 */
data class WebTargets(
    val externalHosts: List<String> = emptyList(),
    val bridgeOrigins: List<String> = emptyList(),
)

/** 最近一次入站请求的处理结果（调试首屏显示，冒烟截图用）。 */
data class RoutingTrace(
    val source: String,
    val route: String?,
    val kind: String,
    val reason: String,
)

/**
 * App 的路由接线（APP-02a 最小外壳）：启动意图排队 → 统一入口守卫 → Navigation Compose。
 *
 * 隐私闸门已接真实的 PrivacyGate（APP-02b，经 AppPrivacy）；强更检查接 UpdateGate（APP-02c，经 AppUpdate 写 [update]）；
 * 其余状态源先用占位值：会话 TODO(APP-05)。推送回查见 [pushLookup]。环境闸门用真实的 [EnvironmentGate]。
 *
 * 强更（APP-02c）：检查进行中（CHECKING）时，实时判定（App 内操作、前置完成后的恢复）把「检查中」交给守卫：外部与自动来源
 * defer（update_checking），App 内操作不等（F-ALL-03）；启动意图与冷启动恢复由排队器等满 5 秒按 unknown 交出。
 * 进入 below_min 时排一条恢复（F-AND-07：不套热启动丢弃规则），守卫给出 ForceUpdate 并删除持久化的待办。
 *
 * 状态源变化时（环境闸门、隐私、强更）重新 [drain]；隐私变化同时让 Router 删除 Agent 卡片的 pending_action（R1-05）；
 * 会话由已登录变为游客时调 [Router.onSessionEnded]（清 pending_action、作废进行中的推送回查，R1-03）。
 * 定时器只在「闸门已通过、强更仍在检查」时按 5 秒到点安排；闸门未就绪时不空转（R1-07）。
 *
 * 冷启动恢复 pending_action（BR-ID-10，R2-02）：构造时（每个进程一次，Hilt 单例）排一条 [StartupIntent.ResumePending]，
 * 会话、隐私、强更、环境变化后再排一条（队里最多一条），与深链、推送同一套就绪判定（环境 settled、隐私有结论、
 * 强更有结果或等满 5 秒按 unknown、外壳就绪）；交出时调 [Router.resumePending]（enterPrerequisite = false）：
 * 未过期且前置满足 → 打开一次并删除；过期 → 删除不执行；前置未满足 → 保留，不自动拉起前置页。
 * 外壳重组、重复 attach 只会 drain，不会再排恢复，记录打开后即删除，不会重复执行。
 *
 * APP-02b 修复轮：
 * - [RoutingPrivacyHooks.promptShowing]：首启弹窗 / 二次说明正在显示（含基本模式补同意）时，运行中收到的深链与推送丢弃
 *   （03 §4.4，R1-05）；[RoutingPrivacyHooks.credentialsReadable]：撤回同意的本地清理没完成时不读会话凭据，按游客（R1-01）；
 * - [onConsentEvent]：主动同意 = 完成一个前置步骤：续时，并在启动闸门允许时以 enterPrerequisite = true 恢复一次
 *   （进入仍缺的前置页，R1-03）；明确【仍不同意】→ 丢弃本次登记的待办（R1-04）。
 */
@Suppress("TooManyFunctions") // 启动意图、状态源与会话（APP-05a updateSession）的入口集中在一处
class AppRouting
    @Suppress("LongParameterList") // 环境闸门、深链配置、时钟与三组状态源初值逐项注入（单测替身）
    constructor(
        context: Context,
        private val environmentGate: EnvironmentGate,
        private val deepLinkConfig: DeepLinkConfig = variantDeepLinkConfig(),
        private val clock: () -> Long = System::currentTimeMillis,
        initialPrivacy: PrivacyState = PrivacyState.CONSENTED,
        private val privacyHooks: RoutingPrivacyHooks = RoutingPrivacyHooks(),
        initialUpdate: UpdateCheck = UpdateCheck.OK,
    ) {
        /**
         * 隐私闸门的结论（APP-02b）：生产由 AppModule 用 AppPrivacy 的当前结论构造，并在每次结论变化时写入（AppPrivacy.onConclusionChanged）；
         * 变化即触发 [Router.onPrivacyChanged]、重排 pending_action 恢复并 drain。缺省值只给单测用。
         */
        val privacy = MutableStateFlow(initialPrivacy)

        /**
         * 强更检查的结论（APP-02c）：生产由 AppModule 用 AppUpdate 的当前结论构造，并在每次变化时写入；变化即重排
         * pending_action 恢复并 drain。缺省值只给单测用。
         */
        val update = MutableStateFlow(initialUpdate)

        /**
         * 守卫的会话状态（APP-05a：生产由 AppLogin 按 ApiClient 的有效会话现算并经 [updateSession] 写入；单测可直接写）。
         * 由已登录变为游客时调 [Router.onSessionEnded]。
         */
        val session = MutableStateFlow(SessionState.GUEST)

        /** 导航票据（APP-12 G09：10006 统一落点核对发起之后有没有再导航）。 */
        val navTickets = NavTickets()

        /** 搜相似打开的搜索页要去掉的原商品（进程内交接，不进路由参数）。 */
        val similarOrigins = SimilarOrigins()

        /** 邀请链接带来的码，交给它打开的那一页「填写邀请码」（进程内交接，不进路由参数）。 */
        val invitePrefill = PageHandoff<String>()

        /** 登录成功后打开「填写邀请码」时要另外显示的（进程内交接，不进路由参数）。 */
        internal val loginFill = PageHandoff<AfterLoginFill>()

        /**
         * 邀请链接的分流（BR-INV-04 细则「邀请链接拉起 App」）：InviteLink 不是页面，守卫放行后把链接里的原始码交给它（AppLogin 接 InviteLinkEntry），
         * 不推页面。
         */
        var inviteLink: (rawCode: String) -> Unit = {}

        /**
         * 路由可用性覆盖（APP-13a G01）：本地发布闸里的路由（[RELEASE_GATED_ROUTES]，DeleteAccount 和 InviteBackfill）在 Debug / Staging 由状态文件打开，
         * 只给冒烟、截图与集成测试；Release 恒为空集（变体源码集，release-scan 不得命中开关标记）。守卫与页面入口都按 [availableRoutes] 判定，不写死。
         */
        var availabilityOverrides: () -> Set<String> = variantRouteOverrides(context)

        /**
         * 本端可用的路由（since 满足或被 Debug 覆盖，再去掉本端没有页面的、只分流不是页面的与本地发布闸关着的）：设置、封禁、申诉、强更页的注销入口与 10007 落点的
         * 唯一判定（G01）。
         */
        fun availableRoutes(): Set<String> {
            val overrides = availabilityOverrides()
            return RouteAvailability.all(BuildConfig.VERSION_NAME, overrides) - UNHOSTED_ROUTES - INVITE_LINK - closedGatedRoutes(overrides)
        }

        /**
         * 10007 cooling 想打开 DeleteAccount、而它在本端不可用（since=null 且没有覆盖，G01 ③）：不进升级提示、不导航，只提示 error.10007；值为提示的编号
         * （外壳显示轻提示）。
         */
        private val mutableDeletionPrompt = MutableStateFlow(0L)
        val deletionPrompt: StateFlow<Long> = mutableDeletionPrompt.asStateFlow()

        /** 守卫的实名状态来源（APP-09 AppWallet 接上；没接时按未实名）。 */
        var realnameSource: () -> Boolean = { false }

        /** 已处理过的会话状态（[updateSession] 同步处理过的变化，收集器不再重复处理）。只在主线程读写。 */
        private var handledSession: SessionState = session.value

        /**
         * 目标网页白名单的来源（APP-04）：ExternalPage 的 external_hosts、WebPage 的可信 H5 源，生产由 AppModule 接到生效配置
         * （current → LKG → 包内）。缺省空 = 全拒。
         */
        var webTargets: () -> WebTargets = { WebTargets() }

        private val mutableTrace = MutableStateFlow<RoutingTrace?>(null)
        val lastTrace: StateFlow<RoutingTrace?> = mutableTrace.asStateFlow()

        private val queue = StartupIntentQueue()

        /** 下一次交出 ResumePending 时是否进入仍缺的前置页：用户刚主动完成一个前置步骤（同意）时为 true（R1-03）。 */
        private var enterPrerequisiteOnResume = false
        private val handler = Handler(Looper.getMainLooper())
        private val drainRunnable = Runnable { drain() }

        /** [drain] 被调用的次数（测试观察是否空转用）。 */
        var drainCount: Int = 0
            private set
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        /** 按消息编号回查推送落点（AppModule 接 [PushMessageLookup]）；没接时按回查失败，落到 Messages。 */
        var pushLookup: suspend (messageId: String) -> PushLookupResult = { PushLookupResult.Failed }
        private val pushLanding = PushLanding(lookup = { pushLookup(it) })
        private var navigator: RouteNavigator? = null

        val router: Router =
            Router(
                state = { guardState() },
                pendingStore = PendingActionStore(SharedPreferencesPendingBackend(context), clock),
                navigator = TracingNavigator(),
            )

        init {
            // 前置条件变化后再排一次 pending_action 恢复（队里已有则不重复）
            fun scheduleResume() = queue.offer(StartupIntent.ResumePending, coldStart = false, readiness, clock())

            // 冷启动：隐私不是已同意时先删 Agent 卡片登记的记录（BR-ID-10 Agent 卡片 ②），再排一次恢复
            router.onPrivacyChanged()
            queue.offer(StartupIntent.ResumePending, coldStart = true, readiness, clock())
            scope.launch {
                privacy.drop(1).collect {
                    router.onPrivacyChanged()
                    scheduleResume()
                    drain()
                }
            }
            scope.launch {
                session.drop(1).collect { current ->
                    if (current == handledSession) return@collect
                    val ended = handledSession != SessionState.GUEST && current == SessionState.GUEST
                    handledSession = current
                    if (ended) router.onSessionEnded()
                    scheduleResume()
                    drain()
                }
            }
            scope.launch {
                merge(update.drop(1), environmentGate.state.drop(1)).collect {
                    scheduleResume()
                    drain()
                }
            }
        }

        /**
         * 首启弹窗 / 二次说明里的明确决定：
         * - [ConsentEvent.AGREED]（R1-03）：完成了一个前置步骤——立即为未过期的待办续时（BR-ID-10），再排一次恢复；
         *   启动闸门（环境、强更、外壳、没有弹窗）允许时交出，以 enterPrerequisite = true 恢复：能打开就打开，仍缺登录等前置
         *   就进入那个前置页。冷启动、状态变化触发的自动恢复仍是 enterPrerequisite = false；
         * - [ConsentEvent.DECLINED]（R1-04）：丢弃本次补同意登记的待办；弹窗已关，排着的意图可以交出。
         */
        fun onConsentEvent(event: ConsentEvent) {
            when (event) {
                ConsentEvent.AGREED -> {
                    router.onPrerequisiteCompleted(resume = false)
                    enterPrerequisiteOnResume = true
                    queue.offer(StartupIntent.ResumePending, coldStart = false, readiness, clock())
                }

                ConsentEvent.DECLINED -> {
                    router.onConsentDeclined()
                    enterPrerequisiteOnResume = false
                }
            }
            drain()
        }

        /**
         * 会话变化（APP-05a，主线程，同步处理）：写入守卫的会话状态；由已登录变为游客时 [Router.onSessionEnded]。
         * [resumePending] = true 时按当前状态排一次 pending_action 自动恢复（enterPrerequisite = false）；false 时只同步状态
         * （APP-05a 共性第 10 条：已作废的登录尝试只能通知会话变了，不能顺带恢复待办）。两种都 drain。
         */
        fun updateSession(
            state: SessionState,
            resumePending: Boolean,
        ) {
            val ended = handledSession != SessionState.GUEST && state == SessionState.GUEST
            handledSession = state
            session.value = state
            if (ended) router.onSessionEnded()
            if (resumePending) queue.offer(StartupIntent.ResumePending, coldStart = false, readiness, clock())
            drain()
        }

        /** 切换账号（不经过游客态）：TODO(APP-05b) 会话层切换账号时调用。 */
        fun onAccountSwitched() = router.onSessionEnded()

        /** 切换环境：由环境切换清理入口调用（AppModule 登记）。 */
        fun onEnvironmentSwitched() = router.onEnvironmentChanged()

        fun guardState(updateState: UpdateState = update.value.toLiveUpdateState()): GuardState {
            val overrides = availabilityOverrides()
            return GuardState(
                privacy = privacy.value,
                update = updateState,
                // 撤回同意的本地清理没完成：不读任何会话凭据，按游客（R1-01）
                session = if (privacyHooks.credentialsReadable()) session.value else SessionState.GUEST,
                environmentSettled = environmentGate.isSettled,
                appVersion = BuildConfig.VERSION_NAME,
                isDebugBuild = BuildConfig.DEBUG_FEATURES,
                // 实名状态：APP-09 由 AppWallet 按当前会话取 GET /v1/me 的 realname_status（[realnameSource]，没查清按未实名）。
                // external_hosts、可信 H5 源来自生效配置（APP-04，[webTargets]）。
                realnameVerified = realnameSource(),
                externalHosts = webTargets().externalHosts,
                bridgeOrigins = webTargets().bridgeOrigins,
                availabilityOverrides = overrides,
                // 本地发布闸关着的路由与本端没有页面的同样处理：守卫给 UPGRADE / UNKNOWN_ROUTE（先于覆盖与 since 判断）
                unhostedRoutes = UNHOSTED_ROUTES + closedGatedRoutes(overrides),
            )
        }

        /** Activity 收到的 Intent：只认 data 里的深链（启动参数里的任何 route 都按深链校验，03 §4.4）。 */
        fun onLaunchIntent(
            data: String?,
            coldStart: Boolean,
        ) {
            if (data == null) return
            val request = DeepLinkParser.parse(data, deepLinkConfig)
            if (request == null) {
                mutableTrace.value = RoutingTrace(source = "deeplink", route = null, kind = "invalid", reason = "parse_failed")
                return
            }
            queue.offer(StartupIntent.Link(request), coldStart, readiness, clock())
            drain()
        }

        /** 推送点击（只带消息编号）。TODO(APP-03): 推送 SDK 接入后由点击回调调用。 */
        fun onPushClicked(
            messageId: String,
            coldStart: Boolean,
        ) {
            queue.offer(StartupIntent.Push(messageId), coldStart, readiness, clock())
            drain()
        }

        /** 导航外壳就绪（NavHost 已组合）。 */
        fun attach(navigator: RouteNavigator) {
            this.navigator = navigator
            drain()
        }

        fun detach(navigator: RouteNavigator) {
            if (this.navigator === navigator) this.navigator = null
        }

        /** 当前有 NavHost 接着（Router 的结论能落到界面上）；剪贴板的系统分享据此判断外壳是否就绪（FU-CLIP R1-01）。 */
        val navigatorAttached: Boolean get() = navigator != null

        /** 状态变化（环境闸门、隐私、强更）或等待到点时调用：把满足条件的启动意图交给 Router。 */
        fun drain() {
            drainCount++
            handler.removeCallbacks(drainRunnable)
            queue.drain(readiness, clock()).forEach { released ->
                when (val intent = released.intent) {
                    is StartupIntent.Link -> {
                        router.open(intent.request, guardState(released.update))
                    }

                    is StartupIntent.Push -> {
                        openPush(intent.messageId, released.update)
                    }

                    StartupIntent.ResumePending -> {
                        val enter = enterPrerequisiteOnResume
                        enterPrerequisiteOnResume = false
                        router.resumePending(guardState(released.update), enterPrerequisite = enter)
                    }
                }
            }
            // 只有等强更超时才需要定时器；到点前至少等 1 毫秒，不会零延迟反复调度
            queue.nextDeadline(readiness)?.let { deadline ->
                handler.postDelayed(drainRunnable, (deadline - clock()).coerceAtLeast(1L))
            }
        }

        /**
         * 回查结果回来时由 Router 按当时最新的状态重新判定（不沿用点击时的状态）；最新状态仍在检查时用交出时的状态
         * （等满 5 秒 → unknown），不再按 update_checking 等。
         */
        private fun openPush(
            messageId: String,
            updateState: UpdateState,
        ) {
            scope.launch { router.openPush(messageId, pushLanding, releasedUpdate = updateState) }
        }

        private val readiness: StartupReadiness
            get() =
                StartupReadiness(
                    environmentSettled = environmentGate.isSettled,
                    privacy = privacy.value,
                    update = update.value,
                    shellReady = navigator != null,
                    consentPromptShowing = privacyHooks.promptShowing(),
                )

        /** 把 Router 的结论转给当前的 NavHost，并记一条调试轨迹。 */
        private inner class TracingNavigator : RouteNavigator {
            override fun open(
                route: String,
                params: JsonObject,
                readonly: Boolean,
            ) {
                trace()
                if (route == INVITE_LINK) {
                    (params["code"] as? JsonPrimitive)?.let { inviteLink(it.content) }
                    return
                }
                navTickets.onNavigate()
                navigator?.open(route, params, readonly)
            }

            override fun showUpgradePrompt(request: RouteRequest) {
                trace()
                // G01 ③：App 内（10007 cooling 的落点）打开不可用的 DeleteAccount → 只提示 error.10007，不进升级页、不导航
                if (request.route == DELETE_ACCOUNT && request.sourceKind == RouteSource.IN_APP) {
                    mutableDeletionPrompt.value += 1
                    return
                }
                navTickets.onNavigate()
                navigator?.showUpgradePrompt(request)
            }

            override fun requestConsent(request: RouteRequest) {
                trace()
                navigator?.requestConsent(request)
            }

            override fun blocked(
                request: RouteRequest,
                decision: GuardDecision,
            ) {
                trace()
                navigator?.blocked(request, decision)
            }

            private fun trace() {
                router.lastOutcome.value?.let { outcome ->
                    mutableTrace.value =
                        RoutingTrace(
                            source = outcome.request.source,
                            route = outcome.request.route,
                            kind = outcome.decision.kindRaw,
                            reason = outcome.decision.reason,
                        )
                }
            }
        }

        private companion object {
            const val DELETE_ACCOUNT = "DeleteAccount"

            /** 邀请链接的分流入口：只从深链进入，不是页面（BR-ID-10 细则「路由入口矩阵」）。 */
            const val INVITE_LINK = "InviteLink"

            /**
             * 本地发布闸（FU-AND-DELETION-ENTRY-GATE，D10-2913 ①、D10-2914、D10-2967）：契约 since.android 已是 1.0.0，RouteAvailability 会自动判可用，
             * 本地闸让入口保持关门——不在 [availabilityOverrides] 里时从 [availableRoutes] 去掉，守卫按本端未发布处理（升级提示；App 内的
             * DeleteAccount 走 [TracingNavigator.showUpgradePrompt] 的 10007 只提示分支）；在覆盖里（只可能是 Debug / Staging 状态文件）照常可用。
             * 与 iOS DeleteAccountEntry.sinceIOS = nil 同口径（D10-2903 ②(b)）。开门归 APP-13a-OPEN-android：前置见 NATIVE/followups.md 同名一节
             * （FU-AND-DELETION-10010-REVERIFY、-COOLING-LOCKED-TEXT、-TEXT-KEYS、FU-AND-DELETION-REAPPLY-STALE-KEY 修完 + 注销须知法务定稿）。
             *
             * InviteBackfill（填写邀请码，BR-INV-03、BR-INV-07）和注销账号各开各的门。它写邀请关系、影响分佣归谁，下面几条都满足、负责人同意放行后，才从这里去掉：
             * - 在 staging 用真实服务端走通规划/10 AC-S1-182 里安卓的短信登录各步：新号选填、跳过、带码没生效、购买触发的登录不出、邀请链接预填，
             *   并核对服务端记下的邀请关系；
             * - 服务端的绑定开关（BR-INV-21）关着时，这一页、「我的」补填入口和登录后的提示都按规则收起或说明原因；
             * - 第三方登录还没开放，或者它的新号已按 BR-INV-03 细则先整页绑手机、再进这一页。
             * 开门后「我的」补填入口、邀请链接、新号登录后的一步会一起出现（都看 [availableRoutes]），不用另外改。
             */
            val RELEASE_GATED_ROUTES: Set<String> = setOf(DELETE_ACCOUNT, "InviteBackfill")

            /** 本地发布闸里、当前没有被覆盖打开的路由。 */
            fun closedGatedRoutes(overrides: Set<String>): Set<String> = RELEASE_GATED_ROUTES - overrides

            /**
             * 契约已登记（since.android 有值）、本端没有按路由名打开的承载页的原生路由：守卫按不可用给升级提示、可用路由集合里去掉，不进占位页（Release 也编入，
             * 屏上只有英文路由名；FU-X-NO-PLACEHOLDER-RELEASE）。
             * - Launch、BasicMode：启动底图与基本模式首页是外壳的状态，不是能推入的页面；
             * - JumpTip、AgentConsent：是购买与 Agent 流程里的半屏 / 对话框，由各自的控制器带着上下文弹出，没有独立页面。
             * 漏登记由 ReleasedRoutesHaveAPageTest 拦下；哪一条接上了页面就从这里去掉。
             */
            val UNHOSTED_ROUTES: Set<String> = setOf("Launch", "BasicMode", "JumpTip", "AgentConsent")
        }
    }
