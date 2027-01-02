package com.couli.core.tradejump

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 百川 SDK 端口（TB-APP-AUTH-AND 计划 §4.2）：逻辑层只经它和 SDK 打交道，不引用 SDK 的任何类。绑定层（`app/src/baichuanSdk` 的
 * AlibcSdkPort）实现它，只在启用了 SDK 的 staging 编译。三个回调都可能在任意线程到达。
 */
interface BaichuanSdkPort {
    /** `AlibcTradeSDK.init`：异步，结果经 [onSuccess] / [onFailure] 回来。 */
    fun init(
        onSuccess: () -> Unit,
        onFailure: (code: Int, msg: String?) -> Unit,
    )

    /**
     * `TopAuth.showAuthDialog`：在前台 [activity] 上拉起授权浮层。[activity] 由 [SdkBaichuanAdapter] 的 activity 来源给出，逻辑层不碰 Android
     * 类型，绑定层自己转型。[onSuccess] 的 expire 原样交回（格式等实验定）。
     */
    fun showAuth(
        activity: Any,
        appKey: String,
        onSuccess: (token: String, expire: String?) -> Unit,
        onError: (code: Int, msg: String?) -> Unit,
    )

    /**
     * 同上，另带发起页的许可（D10-3946 Z1）：绑定层在浮层真正弹出之前（中转页拿到焦点那一刻）再问一次 [permitted]，已作废就不弹、按
     * [CODE_NOT_PERMITTED] 交回。[SdkBaichuanAdapter] 只调这一个；绑定层必须覆写它，缺省不核、直接转给上面那个。
     */
    fun showAuth(
        activity: Any,
        appKey: String,
        permitted: () -> Boolean,
        onSuccess: (token: String, expire: String?) -> Unit,
        onError: (code: Int, msg: String?) -> Unit,
    ) = showAuth(activity, appKey, onSuccess, onError)

    /**
     * `AlibcTrade.openByUrl` / `openByCode`：从前台 [activity] 直接打开淘宝 App。绑定层必须覆写它，缺省按没调起交回。
     * 没拉起时 SDK 不保证回调，由 [SdkBaichuanAdapter] 计时。
     */
    fun open(
        activity: Any,
        target: BaichuanOpenTarget,
        onSuccess: (code: Int) -> Unit,
        onFailure: (code: Int) -> Unit,
    ) = onFailure(CODE_NOT_LAUNCHED)

    /** `AlibcLogin.logout`：清掉 SDK 里的淘宝登录态；[onDone] 带是否成功（SDK 对同一次回调多次的，适配层只认第一次）。 */
    fun logout(onDone: (succeeded: Boolean) -> Unit)

    companion object {
        /**
         * [showAuth] 的 onError 用这个码表示「本端原因没调起浮层」（中转页看门狗到时、传进来的不是 Activity；D10-3889 F6 / F9）：
         * 适配层按 [BaichuanAuthResult.NotLaunched] 交回，不算 SDK 报错。SDK 自己的错误码不会是它。
         */
        const val CODE_NOT_LAUNCHED = -106

        /**
         * [showAuth] 的 onError 用这个码表示「浮层弹出之前许可已作废」（中转页还没弹浮层就进了后台，或弹之前问许可已不在；D10-3946 Z1，共性
         * 第 31 条）：适配层按 [BaichuanAuthResult.NotPermitted] 交回，不算 SDK 报错，也不算没调起。SDK 自己的错误码不会是它。
         */
        const val CODE_NOT_PERMITTED = -107
    }
}

/**
 * 发起页的晚到令牌去向（D10-3738 Q1 乙、D10-3745）：发起页在跑授权流程的协程上下文里带上它，[SdkBaichuanAdapter.authorize] 发起时记下，
 * 这一次授权判了取消之后才到的令牌只交给它（只交给发起这次授权的那个页面，不会交到别的页面）。[accept] 在主线程调，返回 true 表示已接手
 * 提交，false 就丢弃（不存、不提交）。没带时用适配层构造时给的缺省去向。
 */
class BaichuanLateTokenSink(
    val accept: (BaichuanAuthResult.Token) -> Boolean,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<BaichuanLateTokenSink>
}

/**
 * 发起页此刻还允许拉起授权（D10-3917 / D10-3929）：发起页在跑授权流程的协程上下文里带上它，[SdkBaichuanAdapter] 每次真正拉起之前（含等到
 * onResume、换人先 logout 回来）再问一次，不允许就按 [BaichuanAuthResult.NotPermitted] 结束；
 * 浮层弹出之前绑定层也问一次（[BaichuanSdkPort.showAuth]，D10-3946 Z1）。用户点【去授权】发出的许可进过后台就作废（共性第 31 条）、页面可能已离开，这两样只有发起页知道。在主线程调；没带时按允许。
 */
class BaichuanLaunchPermit(
    val allowed: () -> Boolean,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<BaichuanLaunchPermit>
}

/**
 * 百川适配层的逻辑实现（TB-APP-AUTH-AND 计划 §4.2；D10-3717 Q1 / Q5 / Q11，D10-3738）。纯 Kotlin，不引用 SDK，debug 单测全覆盖：
 * - [initialize] 只由隐私同意后的「联盟」步骤间接调用（硬规则 5）；SDK 初始化是异步的，发起即返回 true，[ready] 等成功回调才为 true；
 *   第一次初始化失败经 [onInitFailed] 报出（AppTrade 照旧在 phase=startup 报 sdk_init_failed）；[retryInitIfFailed] 只重试 1 次（BR-ATTR-27），
 *   重试是异步的，发起那一刻按「还不可用」返回 false，重试的失败由执行器在那一步自己报，不再经 [onInitFailed] 重复报 startup；
 * - [authorize]：appKey 为空白、没就绪（含撤回同意之后）、没有登录用户、已有一次授权在进行，都直接 [BaichuanAuthResult.NotLaunched]，
 *   不调 SDK；回调一律切回 [main] 再恢复协程、改状态；
 * - 没有前台（RESUMED）Activity（D10-3917）：不拉起，一次性等下一次 onResume（[onActivityResumed]），最多 [RESUME_WAIT_MILLIS]，过了按 NotLaunched；
 *   等待期间仍占着单飞、不碰 SDK。等到之后各道核对（就绪、同一会话与用户、发起页的 [BaichuanLaunchPermit]、前台 Activity）再走一遍才继续；
 *   会话结束、撤回同意、页面离开照在途的口径结束。一次授权只等一次（到达时，或换人先 logout 回来时）；
 * - 每次真正拉起之前都核发起页的许可（D10-3929，共性第 31 条）：已作废是 [BaichuanAuthResult.NotPermitted]（按钮回到可点），等满 2 秒没等到前台
 *   仍是 NotLaunched，两者不混；拉起之后、浮层弹出之前许可作废的（绑定层报 [BaichuanSdkPort.CODE_NOT_PERMITTED]）同口径（D10-3946 Z1）；
 * - 结局分两种失败（D10-3889 F6，同 D10-3888）：SDK 回来的 onError、有效期不合法、调起浮层抛异常是 [BaichuanAuthResult.Failed]（调用方本会话
 *   排除 sdk_token）；本端原因（上一条的前置拒绝、换人先 logout 失败或超时、绑定层报 [BaichuanSdkPort.CODE_NOT_LAUNCHED]、在途时会话结束
 *   或撤回同意）是 [BaichuanAuthResult.NotLaunched]，不排除；
 * - 换人先 logout（Q5 兜底）：授权前比对「上次百川授权时的凑狸用户 id」（只放内存）与当前用户，不同（含本进程还没授权过）就先 logout，
 *   等 logout 成功回来才拉起浮层；logout 失败、[LOGOUT_TIMEOUT_MILLIS] 内没回来都不拉起；同一次 logout 只认第一个结果（D10-3946）；
 * - 没有回调的取消（Q1；D10-3889 F1 修正 D10-3772 (i)）：不看任何窗口焦点（购买页的 AuthSheet 是独立的 Dialog 窗口，焦点回不到主窗口）。
 *   透明中转页结束（浮层已消失）时经 [onOverlayGone] 开始计时（凑狸页面那时还被别的页面盖着就等它 onResume），[cancelTimeoutMillis] 内既没有
 *   onPause、也没有回调就判 Cancelled；
 *   计时中前台 Activity 进 onPause（跳淘宝、登录页）就停表、继续等回调，它再 onResume 时重新计时（[onActivityPaused] / [onActivityResumed]）；
 * - 判了取消之后才到的 onSuccess：只认这一次授权的第一个回调，能解析出有效期才交给发起页的 [BaichuanLateTokenSink]（没带就交 [lateToken]），
 *   它返回 false 就丢弃；之后又发起了新的授权，旧那次的晚到回调一律丢弃。协程取消（页面离开）之后到的回调直接丢弃，不问任何去向；
 * - [onSessionReset]：清掉记下的用户 id，在途那次按 NotLaunched 结束、判了取消的那次不再交出晚到令牌（F5），SDK 仍可用；
 *   [onConsentWithdrawn]：同样收掉在途与晚到，之后本进程不再用 SDK（Q5）。两者只在本进程真的调起过 TopAuth 时才 logout（F3：没调起过就不碰
 *   SDK，免得退出登录、撤回同意反而第一次把 SDK 的 common 初始化拉起来；换人由「本进程第一次授权先 logout」兜住）。
 * 令牌不打日志、不进异常、不 toString；[diagnostics] 只收事件、长度、格式与耗时毫秒数，不收令牌、appKey、用户 id 与 msg 原文。
 * 耗时（D10-3815，实验 (f) 检查单第 6、7 项）：`auth show` 那一行带 `tap_to_show_ms`（[authorize] 被调用到调起浮层），logout 回调那几行带
 * `logout_ms`（发起到回调到达；换人先 logout 超时记 `logout_ms=timeout`，超时之后才回来的再记一行实际毫秒数）。时钟走 [nowMillis]。
 */
@Suppress("LongParameterList", "TooManyFunctions") // 依赖逐项注入；初始化、授权、焦点、登录态各自一个入口
class SdkBaichuanAdapter(
    private val port: BaichuanSdkPort,
    /** 当前前台 Activity（AuthActivityHolder.current，只持弱引用）；没有为 null。 */
    private val activity: () -> Any?,
    /** 当前凑狸用户 id（ApiClient.activeUserId）；游客为 null。 */
    private val currentUserId: () -> String?,
    /** SDK 第一次初始化异步失败：AppTrade 照旧在 phase=startup 报 sdk_init_failed。 */
    private val onInitFailed: () -> Unit = {},
    /**
     * 判了取消之后才到的令牌的缺省去向（Q1）：发起页没带 [BaichuanLateTokenSink] 时用它。返回 true 表示已接手提交（页面还在、二选一还没点），
     * false 就丢弃，不存、不提交。
     */
    private val lateToken: (BaichuanAuthResult.Token) -> Boolean = { false },
    /** 主线程：回调一律切到这里再恢复协程、改状态。 */
    private val main: CoroutineDispatcher = Dispatchers.Main,
    /** 取消判定的静默时长 T（Q1：默认 8 秒，实验定）。 */
    private val cancelTimeoutMillis: Long = CANCEL_TIMEOUT_MILLIS,
    /** 等打开淘宝的回调的上限。 */
    private val openTimeoutMillis: Long = OPEN_TIMEOUT_MILLIS,
    /** 诊断日志（绑定层以 TBAPPAUTH 标签输出）：只收事件、长度与格式，不收令牌和 msg 原文。 */
    private val diagnostics: (String) -> Unit = {},
    /** 耗时诊断用的时钟（毫秒，只取差值）：缺省单调时钟 [System.nanoTime]，单测注入虚拟时间。 */
    private val nowMillis: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
) : BaichuanAdapter {
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val lock = Any()

    private enum class InitState { NONE, RUNNING, READY, FAILED }

    @Volatile
    private var initState = InitState.NONE

    /** 已发起的初始化次数（同意后 1 次 + 至多 1 次重试）。 */
    @Volatile
    private var initAttempts = 0

    /** 本进程撤回过同意：之后不再用 SDK（Q5）。 */
    @Volatile
    private var withdrawn = false

    /** 上次拉起授权浮层时的凑狸用户 id（Q5 兜底，只在内存）；本进程还没授权过、退出登录、撤回同意之后为 null。 */
    @Volatile
    private var lastUserId: String? = null

    /** 本进程调起过 TopAuth（调过 [BaichuanSdkPort.showAuth]）：只有这时 SDK 里才可能有本 App 留下的淘宝登录态，退出登录、撤回同意才 logout（F3）。 */
    @Volatile
    private var sdkOpened = false

    /** 会话 reset 的次数：等 onResume 的那次授权继续之前核对还是同一个会话（D10-3917）。 */
    @Volatile
    private var sessionResets = 0

    // 以下只在主线程读写
    private var inFlight: Attempt? = null
    private var lateCandidate: Attempt? = null

    /** 一次授权。 */
    private class Attempt(
        val appKey: String,
        val userId: String,
        val sink: (BaichuanAuthResult.Token) -> Boolean,
        /** 发起页此刻还允许拉起（[BaichuanLaunchPermit]）。 */
        val allowed: () -> Boolean,
        val continuation: CancellableContinuation<BaichuanAuthResult>,
        /** [authorize] 被调用的时刻（[nowMillis] 口径）：`tap_to_show_ms` 从这里算。 */
        val tappedAtMillis: Long,
        /** 发起时的会话 reset 次数。 */
        val sessionResets: Int,
    ) {
        /** 已调起浮层（logout 之后）。 */
        var shown = false

        /** 已有结局（结果、超时取消、页面离开、会话结束、撤回同意）。 */
        var settled = false

        /** 中转页已结束（浮层已消失，[onOverlayGone]）：从这时起才计时。 */
        var overlayGone = false

        /** 前台 Activity 进过 onPause、还没 onResume：回来时重新计时。 */
        var paused = false
        var countdown: Job? = null
        var logoutWait: Job? = null

        /** 这一次的「换人先 logout」已经成功过：等到 onResume 之后不再 logout 一遍。 */
        var loggedOut = false

        /** 已用掉「等下一次 onResume」的那一次机会；[resumeWait] 非 null 表示正在等。 */
        var resumeAwaited = false
        var resumeWait: Job? = null
    }

    override val ready: Boolean get() = !withdrawn && initState == InitState.READY

    /** 已编进包（本类只在启用 SDK 的 staging 装配）、初始化成功、本进程没撤回过同意。 */
    override val supportsSdkToken: Boolean get() = ready

    @Suppress("ReturnCount") // 撤回、已发起两个出口
    override fun initialize(): Boolean {
        val attempt =
            synchronized(lock) {
                if (withdrawn) return false
                if (initState != InitState.NONE) return initState != InitState.FAILED
                beginInit()
            }
        startInit(attempt)
        return true
    }

    @Suppress("ReturnCount") // 撤回、不需要重试两个出口
    override fun retryInitIfFailed(): Boolean {
        val attempt =
            synchronized(lock) {
                if (withdrawn) return false
                if (initState != InitState.FAILED || initAttempts >= MAX_INIT_ATTEMPTS) return ready
                beginInit()
            }
        startInit(attempt)
        return false
    }

    /**
     * 打开淘宝（BR-ATTR-27 淘宝行）：没就绪（含撤回同意之后）是 [BaichuanOpenResult.INIT_FAILED]；没有前台页面、SDK 报错、抛异常、
     * [openTimeoutMillis] 内没有回调都是 [BaichuanOpenResult.FAILED]，由执行器走服务端给的下一步。只认第一个回调；到时、调用方取消之后到的只记日志。
     */
    override suspend fun open(target: BaichuanOpenTarget): BaichuanOpenResult =
        withContext(main) {
            val front = activity()
            when {
                !ready -> {
                    BaichuanOpenResult.INIT_FAILED
                }

                front == null -> {
                    diagnostics("open refused reason=no_activity")
                    BaichuanOpenResult.FAILED
                }

                else -> {
                    withTimeoutOrNull(openTimeoutMillis) { callOpen(front, target) } ?: run {
                        diagnostics("open timeout ms=$openTimeoutMillis")
                        BaichuanOpenResult.FAILED
                    }
                }
            }
        }

    private suspend fun callOpen(
        front: Any,
        target: BaichuanOpenTarget,
    ): BaichuanOpenResult =
        suspendCancellableCoroutine { continuation ->
            val by = if (target is BaichuanOpenTarget.Url) "url" else "code"
            val startedAt = nowMillis()
            val returned = AtomicBoolean(false)

            fun finish(
                result: BaichuanOpenResult,
                detail: String,
            ) {
                if (!returned.compareAndSet(false, true)) return
                val late = if (continuation.isActive) "" else " late"
                diagnostics("open by=$by$late result=$result $detail ms=${nowMillis() - startedAt}")
                continuation.resume(result)
            }
            runCatching {
                port.open(
                    front,
                    target,
                    onSuccess = { code -> finish(BaichuanOpenResult.LAUNCHED, "code=$code") },
                    onFailure = { code -> finish(BaichuanOpenResult.FAILED, "code=$code") },
                )
            }.onFailure { finish(BaichuanOpenResult.FAILED, "threw=${it.javaClass.simpleName}") }
        }

    override suspend fun authorize(appKey: String): BaichuanAuthResult {
        val tappedAt = nowMillis()
        val sink = currentCoroutineContext()[BaichuanLateTokenSink]?.accept ?: lateToken
        val allowed = currentCoroutineContext()[BaichuanLaunchPermit]?.allowed ?: { true }
        return withContext(main) { begin(appKey, sink, allowed, tappedAt) }
    }

    override fun onSessionReset() {
        sessionResets += 1
        lastUserId = null
        // F5：换人 / 退出登录之后，上一个人的在途授权和晚到令牌都不再交出
        onMain { dropAttempts("session reset") }
        // 撤回同意时已经 logout 过，本进程不再碰 SDK（Q5）：撤回之后转游客也会走到这里
        if (withdrawn) return
        if (!sdkOpened) {
            diagnostics("session reset: sdk never opened in this process, no logout")
            return
        }
        diagnostics("session reset: logout")
        logout { succeeded, millis -> onMain { diagnostics("session reset logout ${outcome(succeeded)} logout_ms=$millis") } }
    }

    override fun onConsentWithdrawn() {
        val repeated = synchronized(lock) { withdrawn.also { withdrawn = true } }
        lastUserId = null
        onMain { dropAttempts("consent withdrawn") }
        // 清理重试会再调一次：只有第一次 logout
        if (repeated) return
        if (!sdkOpened) {
            diagnostics("consent withdrawn: sdk never opened in this process, no logout; sdk off for this process")
            return
        }
        diagnostics("consent withdrawn: logout, sdk off for this process")
        logout { succeeded, millis -> onMain { diagnostics("withdrawal logout ${outcome(succeeded)} logout_ms=$millis") } }
    }

    /**
     * 透明中转页结束（浮层已消失：取消，或授权后 SDK 自己关掉；中转页决定结束时经 AuthActivityHolder 转来，主线程）：开始取消判定的计时
     * （D10-3889 F1）。不看前台 Activity 的窗口焦点：购买页 AuthSheet 开着时焦点回到它的 Dialog 窗口，主窗口拿不到。
     * 正常在中转页 onPause（已 finishing）时到，排在凑狸页面 onResume 之前（评审 r2 N4）；没经过它的由中转页 onDestroy 兜底。到这里时凑狸页面
     * 仍在 onPause 里的（上述正常顺序，或 SDK 又拉起了登录页等盖着它），先不计时，等它 onResume 再开始；已回到前台的立刻开始。
     */
    fun onOverlayGone() {
        val attempt = inFlight?.takeIf { it.shown && !it.settled } ?: return
        attempt.overlayGone = true
        if (attempt.paused) {
            diagnostics("auth overlay gone while covered: countdown on resume")
            return
        }
        diagnostics("auth overlay gone: countdown ms=$cancelTimeoutMillis")
        startCountdown(attempt)
    }

    /** 前台 Activity 进入 onPause（跳淘宝 App 或 SDK 登录页，主线程）：停止取消判定的计时，继续等回调；它再 onResume 时重新计时。 */
    fun onActivityPaused() {
        val attempt = inFlight?.takeIf { it.shown && !it.settled } ?: return
        attempt.paused = true
        if (attempt.countdown != null) diagnostics("auth paused: countdown stopped, waiting for callback")
        stopCountdown(attempt)
    }

    /**
     * 前台 Activity 回到 onResume（主线程）：在等它的那次授权继续拉起（D10-3917）；已调起的，浮层已消失、期间进过 onPause 的重新计时，浮层还在
     * （中转页没结束）不计，等 [onOverlayGone]。
     */
    fun onActivityResumed() {
        resumeArrived()
        val attempt = inFlight?.takeIf { it.shown && !it.settled } ?: return
        val wasPaused = attempt.paused
        attempt.paused = false
        if (!attempt.overlayGone || !wasPaused) return
        diagnostics("auth resumed: countdown ms=$cancelTimeoutMillis")
        startCountdown(attempt)
    }

    // ---------------------------------------------------------------- 初始化

    private fun beginInit(): Int {
        initState = InitState.RUNNING
        initAttempts += 1
        return initAttempts
    }

    private fun startInit(attempt: Int) {
        diagnostics("init start attempt=$attempt")
        runCatching {
            port.init(
                onSuccess = { onMain { initFinished(attempt, succeeded = true, detail = "") } },
                onFailure = { code, msg ->
                    val detail = " code=$code msg_len=${msg?.length ?: 0}"
                    onMain { initFinished(attempt, succeeded = false, detail = detail) }
                },
            )
        }.onFailure { error ->
            val detail = " threw=${error.javaClass.simpleName}"
            onMain { initFinished(attempt, succeeded = false, detail = detail) }
        }
    }

    private fun initFinished(
        attempt: Int,
        succeeded: Boolean,
        detail: String,
    ) {
        val report =
            synchronized(lock) {
                if (withdrawn || attempt != initAttempts || initState != InitState.RUNNING) return
                initState = if (succeeded) InitState.READY else InitState.FAILED
                !succeeded && attempt == 1
            }
        diagnostics("init ${if (succeeded) "success" else "failure"} attempt=$attempt$detail")
        if (report) onInitFailed()
    }

    // ---------------------------------------------------------------- 授权（以下都在主线程）

    @Suppress("ReturnCount") // 前置不满足一个出口
    private suspend fun begin(
        appKey: String,
        sink: (BaichuanAuthResult.Token) -> Boolean,
        allowed: () -> Boolean,
        tappedAt: Long,
    ): BaichuanAuthResult {
        val user = currentUserId()
        val refusal =
            when {
                appKey.isBlank() -> "blank_app_key"
                !ready -> "not_ready"
                user == null -> "guest"
                inFlight?.let { !it.settled && it.continuation.isActive } == true -> "busy"
                else -> null
            }
        if (refusal != null || user == null) {
            diagnostics("auth refused reason=$refusal")
            return BaichuanAuthResult.NotLaunched
        }
        // 新的一次授权开始：之前判了取消的那次不再交出晚到令牌
        lateCandidate = null
        return suspendCancellableCoroutine { continuation ->
            val attempt = Attempt(appKey, user, sink, allowed, continuation, tappedAt, sessionResets)
            inFlight = attempt
            continuation.invokeOnCancellation { onMain { abandoned(attempt) } }
            proceed(attempt)
        }
    }

    /** 往下走一步：没有前台 Activity 就等 onResume，换人（还没 logout 过）先 logout，否则拉起。 */
    private fun proceed(attempt: Attempt) {
        when {
            activity() == null -> awaitResume(attempt)
            attempt.loggedOut || lastUserId == attempt.userId -> show(attempt)
            else -> logoutFirst(attempt)
        }
    }

    /** 拉起请求到达时没有前台 Activity（D10-3917）：一次性等下一次 onResume，最多 [RESUME_WAIT_MILLIS]；已经等过一次的直接按 NotLaunched。 */
    private fun awaitResume(attempt: Attempt) {
        if (attempt.resumeAwaited) return notOpened(attempt, "no_activity")
        attempt.resumeAwaited = true
        diagnostics("auth waiting for resume ms=$RESUME_WAIT_MILLIS")
        attempt.resumeWait =
            scope.launch {
                delay(RESUME_WAIT_MILLIS)
                attempt.resumeWait = null
                if (attempt.settled || inFlight !== attempt) return@launch
                notOpened(attempt, "no_activity")
            }
    }

    /** 等的 onResume 到了：停掉等待，排到主线程队尾再继续（已排在前面的会话结束、撤回同意、页面离开先生效）。 */
    private fun resumeArrived() {
        val attempt = inFlight?.takeIf { it.resumeWait != null } ?: return
        stopResumeWait(attempt)
        onMain { resumed(attempt) }
    }

    /** 等到之后、继续之前：各道核对再走一遍（D10-3917）；协程已取消（abandoned 还排在后面）的不拉起（D10-3946 Z3）。 */
    private fun resumed(attempt: Attempt) {
        if (attempt.settled || inFlight !== attempt || !attempt.continuation.isActive) return
        val refusal = endedReason(attempt)
        when {
            refusal != null -> {
                notOpened(attempt, refusal)
            }

            !attempt.allowed() -> {
                notOpened(attempt, "not_allowed", BaichuanAuthResult.NotPermitted)
            }

            else -> {
                diagnostics("auth resumed: opening")
                proceed(attempt)
            }
        }
    }

    /**
     * 这次授权的前提已经不在了：撤回过同意、会话 reset 过、换了账号。回调都是排队到主线程的，可能排在会话结束、撤回同意的清理（[dropAttempts]）
     * 前面先跑，所以拉起、交令牌之前都要现查一遍（Q5、F5）。null 表示还作数。
     */
    private fun endedReason(attempt: Attempt): String? =
        when {
            !ready -> "not_ready"
            sessionResets != attempt.sessionResets -> "session_reset"
            currentUserId() != attempt.userId -> "user_changed"
            else -> null
        }

    /** 绑定层弹浮层之前那一刻的许可：除了发起页的许可，这次授权还得在途、前提还在、调用方没有取消。 */
    private fun mayShow(attempt: Attempt): Boolean =
        inFlight === attempt && !attempt.settled && attempt.continuation.isActive && endedReason(attempt) == null && attempt.allowed()

    private fun notOpened(
        attempt: Attempt,
        reason: String,
        result: BaichuanAuthResult = BaichuanAuthResult.NotLaunched,
    ) {
        diagnostics("auth not opened reason=$reason")
        settle(attempt, result)
    }

    /** 换人（含本进程第一次授权）：先 logout，等它成功回来再拉起浮层（Q5 兜底）。 */
    private fun logoutFirst(attempt: Attempt) {
        diagnostics("auth logout first (user unknown or changed)")
        attempt.logoutWait =
            scope.launch {
                delay(LOGOUT_TIMEOUT_MILLIS)
                attempt.logoutWait = null
                if (attempt.settled || attempt.shown) return@launch
                diagnostics("auth logout timeout: not opening logout_ms=timeout")
                settle(attempt, BaichuanAuthResult.NotLaunched)
            }
        logout { succeeded, millis -> onMain { logoutDone(attempt, succeeded, millis) } }
    }

    @Suppress("ReturnCount") // 已结束、logout 失败两个出口
    private fun logoutDone(
        attempt: Attempt,
        succeeded: Boolean,
        millis: Long,
    ) {
        attempt.logoutWait?.cancel()
        attempt.logoutWait = null
        if (attempt.settled || attempt.shown || inFlight !== attempt) {
            // 超时按 NotLaunched 结束（或页面已离开）之后才回来：只记实际耗时，不拉起（D10-3815 (i)：据此定 LOGOUT_TIMEOUT 放宽到多少）
            diagnostics("auth logout late ${outcome(succeeded)} logout_ms=$millis: not opening")
            return
        }
        if (!succeeded) {
            diagnostics("auth logout failed: not opening logout_ms=$millis")
            settle(attempt, BaichuanAuthResult.NotLaunched)
            return
        }
        diagnostics("auth logout ok logout_ms=$millis")
        attempt.loggedOut = true
        show(attempt)
    }

    @Suppress("ReturnCount") // 调用方已取消、前提已不在、没有前台 Activity、许可已作废四个出口
    private fun show(attempt: Attempt) {
        // 调用方已取消，abandoned 还排在后面：由它收尾，这里不拉起（同 resumed）
        if (!attempt.continuation.isActive) return
        endedReason(attempt)?.let { return notOpened(attempt, it) }
        val front = activity() ?: return awaitResume(attempt)
        // D10-3929：logout 那几秒里进过后台、又在 logout 回来之前回到前台的，许可已撤销（共性第 31 条），不再拉起
        if (!attempt.allowed()) return notOpened(attempt, "not_allowed", BaichuanAuthResult.NotPermitted)
        lastUserId = attempt.userId
        attempt.shown = true
        // F3：从这一刻起 SDK 里可能有本 App 留下的淘宝登录态（调起抛异常也算，宁可多 logout 一次）
        sdkOpened = true
        diagnostics("auth show app_key_len=${attempt.appKey.length} tap_to_show_ms=${nowMillis() - attempt.tappedAtMillis}")
        runCatching {
            port.showAuth(
                front,
                attempt.appKey,
                permitted = { mayShow(attempt) },
                onSuccess = { token, expire -> onMain { authSucceeded(attempt, token, expire) } },
                onError = { code, msg ->
                    val length = msg?.length ?: 0
                    onMain { authFailed(attempt, code, length) }
                },
            )
        }.onFailure { error ->
            diagnostics("auth show threw=${error.javaClass.simpleName}")
            settle(attempt, BaichuanAuthResult.Failed)
        }
    }

    /**
     * SDK 回调到了，但会话结束、撤回同意的清理还排在后面，或没经过会话 reset 就换了账号：令牌谁也不给，报错也不算 SDK 报错
     * （不让新会话排除 sdk_token），在途的按没拉起结束。
     */
    private fun dropEnded(
        attempt: Attempt,
        event: String,
        shape: String,
    ): Boolean {
        val reason = endedReason(attempt) ?: return false
        diagnostics("$event dropped ($reason) $shape")
        if (attempt === lateCandidate) lateCandidate = null
        if (attempt === inFlight) settle(attempt, BaichuanAuthResult.NotLaunched)
        return true
    }

    private fun authSucceeded(
        attempt: Attempt,
        token: String,
        expire: String?,
    ) {
        val seconds = expire?.toLongOrNull()?.takeIf { it > 0 }
        val shape = "token_len=${token.length} expire=${shapeOf(expire)}"
        if (dropEnded(attempt, "success", shape)) return
        when {
            attempt === inFlight && !attempt.settled -> {
                diagnostics("auth success $shape${if (seconds == null) " -> failed (expire)" else ""}")
                settle(attempt, if (seconds != null) BaichuanAuthResult.Token(token, seconds) else BaichuanAuthResult.Failed)
            }

            attempt === lateCandidate -> {
                lateCandidate = null
                if (seconds == null) {
                    diagnostics("late success $shape -> dropped (expire)")
                } else {
                    val taken = attempt.sink(BaichuanAuthResult.Token(token, seconds))
                    diagnostics("late success $shape -> ${if (taken) "taken" else "dropped"}")
                }
            }

            else -> {
                diagnostics("success dropped (no longer waiting) $shape")
            }
        }
    }

    private fun authFailed(
        attempt: Attempt,
        code: Int,
        msgLength: Int,
    ) {
        val shape = "code=$code msg_len=$msgLength"
        if (dropEnded(attempt, "error", shape)) return
        when {
            attempt === inFlight && !attempt.settled -> {
                // 绑定层自己判出的「没调起」（看门狗等，F6 / F9）、「弹出之前许可已作废」（Z1）不算 SDK 报错
                when (code) {
                    BaichuanSdkPort.CODE_NOT_LAUNCHED -> {
                        diagnostics("auth error $shape (not launched)")
                        settle(attempt, BaichuanAuthResult.NotLaunched)
                    }

                    BaichuanSdkPort.CODE_NOT_PERMITTED -> {
                        diagnostics("auth error $shape (not permitted)")
                        settle(attempt, BaichuanAuthResult.NotPermitted)
                    }

                    else -> {
                        diagnostics("auth error $shape")
                        settle(attempt, BaichuanAuthResult.Failed)
                    }
                }
            }

            attempt === lateCandidate -> {
                lateCandidate = null
                diagnostics("late error $shape -> dropped")
            }

            else -> {
                diagnostics("error dropped (no longer waiting) $shape")
            }
        }
    }

    /** 协程取消（页面离开）：这一次授权作废，之后到的回调一律丢弃，不问任何去向。 */
    private fun abandoned(attempt: Attempt) {
        if (attempt.settled) return
        diagnostics("auth abandoned (caller cancelled)")
        attempt.settled = true
        stopCountdown(attempt)
        stopResumeWait(attempt)
        attempt.logoutWait?.cancel()
        attempt.logoutWait = null
        if (inFlight === attempt) inFlight = null
    }

    /** 会话结束、撤回同意（F5 / F7）：判了取消的那次不再交出晚到令牌，在途那次按 NotLaunched 结束（本端原因，不排除 sdk_token）。 */
    private fun dropAttempts(reason: String) {
        lateCandidate = null
        val attempt = inFlight ?: return
        diagnostics("auth ended by $reason")
        settle(attempt, BaichuanAuthResult.NotLaunched)
    }

    private fun startCountdown(attempt: Attempt) {
        stopCountdown(attempt)
        attempt.countdown =
            scope.launch {
                delay(cancelTimeoutMillis)
                attempt.countdown = null
                // 调用方已取消，abandoned 还排在后面：由它收尾，不留晚到候选
                if (attempt.settled || inFlight !== attempt || !attempt.continuation.isActive) return@launch
                diagnostics("auth cancelled by silence ms=$cancelTimeoutMillis")
                settle(attempt, BaichuanAuthResult.Cancelled)
                // 判了取消：这一次的第一个晚到回调还交给发起页判断（Q1）
                lateCandidate = attempt
            }
    }

    private fun stopCountdown(attempt: Attempt) {
        attempt.countdown?.cancel()
        attempt.countdown = null
    }

    private fun stopResumeWait(attempt: Attempt) {
        attempt.resumeWait?.cancel()
        attempt.resumeWait = null
    }

    private fun settle(
        attempt: Attempt,
        result: BaichuanAuthResult,
    ) {
        if (attempt.settled) return
        attempt.settled = true
        stopCountdown(attempt)
        stopResumeWait(attempt)
        attempt.logoutWait?.cancel()
        attempt.logoutWait = null
        if (inFlight === attempt) inFlight = null
        if (attempt.continuation.isActive) attempt.continuation.resume(result)
    }

    // ---------------------------------------------------------------- 工具

    /**
     * 调 SDK logout；[onDone] 带上发起到回调到达的毫秒数（[nowMillis] 口径，在回调所在线程上量，不含切回主线程）。端口抛异常按失败。
     * 同一次 logout 只认第一个结果（D10-3946 R3-4）：SDK 重复回调、先同步回调再抛异常，后到的都不交给 [onDone]。换人先 logout、退出登录、
     * 撤回同意三处都经这里。回调可能在任意线程，用原子量。
     */
    private fun logout(onDone: (succeeded: Boolean, millis: Long) -> Unit) {
        val startedAt = nowMillis()
        val returned = AtomicBoolean(false)
        val done: (Boolean) -> Unit = { succeeded ->
            if (returned.compareAndSet(false, true)) onDone(succeeded, nowMillis() - startedAt)
        }
        runCatching { port.logout(done) }.onFailure { done(false) }
    }

    private fun onMain(block: () -> Unit) {
        scope.launch { block() }
    }

    private fun outcome(succeeded: Boolean) = if (succeeded) "ok" else "failed"

    /** expire 的格式（只记形状和长度，等实验定是秒数还是时刻）。 */
    private fun shapeOf(expire: String?): String =
        when {
            expire == null -> "null"
            expire.isEmpty() -> "empty"
            expire.all(Char::isDigit) -> "digits${expire.length}"
            else -> "other${expire.length}"
        }

    companion object {
        /** 取消判定的静默时长缺省值（D10-3717 Q1）。 */
        const val CANCEL_TIMEOUT_MILLIS = 8_000L

        /** 换人先 logout 时等 logout 回调的上限：过了按 NotLaunched，不拉起浮层。 */
        const val LOGOUT_TIMEOUT_MILLIS = 10_000L

        /** 拉起请求到达时没有前台 Activity：等下一次 onResume 的上限（D10-3917），过了按 NotLaunched。 */
        const val RESUME_WAIT_MILLIS = 2_000L

        /** 等打开淘宝的回调的上限：真机上成功回调在 0.4–1.2 秒内到（首次要拉 SDK 配置的较慢），不降级时失败可能根本不回调。 */
        const val OPEN_TIMEOUT_MILLIS = 5_000L

        /** 初始化最多发起的次数：同意后 1 次 + 重试 1 次（BR-ATTR-27）。 */
        private const val MAX_INIT_ATTEMPTS = 2

        private const val NANOS_PER_MILLI = 1_000_000L
    }
}
