// 错误码是契约取值（contracts/error-codes.yaml），按码直接写
@file:Suppress("MagicNumber")

package com.couli.feature.trade

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSnackbar
import com.couli.core.designsystem.CouliSnackbarHost
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.ErrorAnnouncement
import com.couli.core.designsystem.ErrorState
import com.couli.core.designsystem.ErrorStateFocus
import com.couli.core.designsystem.NavBar
import com.couli.core.designsystem.StateAction
import com.couli.core.designsystem.couliCard
import com.couli.core.designsystem.couliFocusRing
import com.couli.core.designsystem.focusRingVisible
import com.couli.core.designsystem.rememberSkeletonVisible
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.IdentityVerdict
import com.couli.core.network.PageApi
import com.couli.core.network.ResultSignals
import com.couli.core.network.RetryAfterGate
import com.couli.core.network.SessionIdentity
import com.couli.core.network.percentEncode
import com.couli.core.tradejump.BaichuanAdapter
import com.couli.core.tradejump.BaichuanAuthResult
import com.couli.core.tradejump.BaichuanLateTokenSink
import com.couli.feature.trade.AuthConfirmations.Companion.failure
import com.couli.feature.trade.AuthConfirmations.Companion.isSame
import com.couli.generated.DefaultTexts
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** 授权管理的一行（BR-ID-17 细则「授权管理页」）。 */
data class AuthManageRow(
    val platform: String,
    /** 只有两种文案：active 已授权，其余未授权（失效不另写「已失效」）。 */
    val authorized: Boolean,
    /** blocked 且用户未被封禁：不给【去授权】，行下方 error.30153 +【联系客服】（AuthManageBlocked）。 */
    val blocked: Boolean,
) {
    /** 【去授权】只给未授权、未停用的行。 */
    val canAuthorize: Boolean get() = !authorized && !blocked
}

/** 一次授权有了结局：焦点该回 [platform] 那一行。[announce]：没有轻提示，要读出这一行此刻的状态（取消不读，BR-ID-18）。 */
data class AuthManageReturn(
    val platform: String,
    val announce: Boolean,
    val id: Long,
)

/** 授权管理页状态。 */
data class AuthManageState(
    val phase: String = PHASE_LOADING,
    val rows: List<AuthManageRow> = emptyList(),
    val busyPlatform: String? = null,
    /** 列表加载失败的文案键（按实际错误映射，A-R3-04）：42901 → error.42901，5xxxx → 对应错误，传输失败 → 网络错误。 */
    val errorKey: String? = null,
    /** 列表加载失败要展示的 trace（只有 5xxxx 带 trace6；其余为 null）。 */
    val errorTraceId: String? = null,
    val toast: PurchaseToast? = null,
    /** 42901 限时禁用（Retry-After，缺省 5 秒）：列表【重试】与【去授权】都不可点，到期自动恢复（03 §4.2，A-R1-11）。 */
    val rateLimited: Boolean = false,
    /** 正在确认授权结果的平台（[AuthConfirmations]）：【去授权】的位置换成这一句，期间不能再发起授权。 */
    val confirming: Set<String> = emptySet(),
    /** 别的授权管理页正在拉起授权、凭证没回来：本页的【去授权】看得见、点不了，那一次有了结局就恢复。 */
    val launchingElsewhere: Boolean = false,
    val returned: AuthManageReturn? = null,
) {
    companion object {
        const val PHASE_LOADING = "loading"
        const val PHASE_CONTENT = "content"
        const val PHASE_ERROR = "error"
    }
}

/**
 * 授权管理执行器（APP-06b；BR-ID-17 细则「授权管理页」、BR-ID-22，routes.json AuthManage）：
 * - 只列淘宝、拼多多（京东不需要用户授权，不列）；listUnionBindings 的 active → 已授权；unbound / pending_auth / invalid / released → 未授权
 *   +【去授权】；blocked → 未授权、不给【去授权】，显示 error.30153 +【联系客服】；
 * - 【去授权】只能由用户在 App 内点击发起：getUnionAuthUrl → 淘宝按 auth_methods 取本端能执行的第一种（bindings 每次新键；30104 按 reason
 *   重新取授权上下文并换方式，[TaobaoAuthFlow]，A-R2-05），拼多多执行 auth_jump（不上报 link_jump），回到前台后刷新本页（查询失败进错误态、
 *   带 trace6 与 42901 禁用，不当成未授权）；本页发起的授权不重放任何 open；
 * - 一次授权只算点的那一下：账号、登录世代、隐私与环境世代都在点击时取定，换了任何一样，之后回来的授权地址、凭证都不再用；几个页面
 *   同时只有一次在进行（[confirmations]），取消、失败、离开都让出来；限流、停用也记在点的那次登录名下；
 * - 凭证提交之后、结果到之前是「正在确认授权结果」（拼多多是回来查询期间），记在 [confirmations]：离开本页也照常等，结果交给当时最上面的那一页；
 *   为授权离开、结局（凭证交没交都算）先于回到前台到的，回来核对仍是那次登录、那个环境才说，只说一次；用户自己离开的不补；
 * - 列表只给查它的那次登录、那个环境看：换了人就撤下、为此刻的会话重新查；暂时不知道是谁时不用它，停在可重试的「稍后再试」；
 * - 换掉列表时，还显示着的轻提示、没读完的结果、「正在授权」与限流置灰一起重算，不留给下一次登录（[clearList]）；限流各记在收到它的那次登录名下；
 * - 该刷新而此刻查不了（不在前台、不知道是谁、限流没到期）就欠着，回到前台或限流到期时查一次；
 * - auth-url 返回 30153 → 该行改为停用（只给联系客服）；30101 / 30102 auth_unavailable → 只提示；
 * - 不提供改绑、解绑；不显示任何账号名、昵称、头像或授权时间。
 */
@Suppress("LongParameterList", "TooManyFunctions") // 依赖逐项注入；加载、授权与生命周期各一个入口
class AuthManageController(
    private val api: PageApi,
    private val executor: TradeJumpExecutor,
    private val ports: JumpPorts,
    private val webCode: WebCodeAuthorizer,
    private val baichuan: BaichuanAdapter,
    private val scope: CoroutineScope,
    private val keyGenerator: () -> String = { UUID.randomUUID().toString() },
    private val clock: () -> Long = System::currentTimeMillis,
    /**
     * 「绑定变化」信号（FU-AND-TB-WEBCODE-B，设计稿 §6.5）：冷启动 / 晚到回跳绑定成功后，本页可见时再 load() 一次，不重放任何 open；
     * 不可见时记下，回到可见时刷新一次；离开时退订。
     */
    bindingChanges: BindingChanges? = null,
    /** 此刻的会员账号：只用来拼 [identity] 的缺省值。 */
    account: () -> String? = { null },
    /** 此刻的会话身份（确认游客、确认某个会员、暂时不知道）：点【去授权】时取定，绑定只以它的身份发出；缺省按 [account] 拼出「已知」。 */
    private val identity: () -> SessionIdentity = {
        SessionIdentity(known = true, account = account(), loginEpoch = 0, partition = null)
    },
    /** 正在确认的平台（App 进程里一份，AppTrade 给）；缺省只属于这个页面。 */
    private val confirmations: AuthConfirmations = AuthConfirmations(scope, identity, clock),
) {
    /** 欠着一次刷新：授权回来、绑定变化、结果到的时候不知道是谁；真的查了才算还上（[catchUp]）。 */
    private var refreshOwed = false
    private val unsubscribe: (() -> Unit)? = bindingChanges?.subscribe(::onBindingChanged)

    /** 本页的列表查询收到的限流，各记在发出它的那次登录、那个环境名下；授权请求的限流在 [confirmations]。 */
    private val listLimits = mutableMapOf<Session, RetryAfterGate>()
    private var gateTimer: Job? = null
    private val mutableState = MutableStateFlow(AuthManageState(confirming = confirmations.platforms))
    val state: StateFlow<AuthManageState> = mutableState.asStateFlow()

    /** 页面已离开。主线程写；网络线程写出请求前经 [CallOwnership.stillOwned] 读。 */
    @Volatile
    private var left = false
    private var generation = 0L
    private var awaitingReturn = false

    /** 已拉起的拼多多授权，还没查到结果：回来查询期间显示「正在确认授权结果」。 */
    private var launched: Permit? = null

    /** 授权还在进行、凭证没交的时候离开了凑狸：结局先于回到前台到的，回来说一次（[tellAway]）。 */
    private var awayFor: Permit? = null

    /** 本页发起的这次授权；凭证提交之前随页面离开取消。 */
    private var attempt: Job? = null

    /** 本页最近一次点【去授权】。 */
    private var tapped: Permit? = null

    /** 本页回来后的查询正在等结果。 */
    private var querying: AuthConfirmations.Ticket? = null

    /** 哪次登录、哪个环境。 */
    private data class Session(
        val who: SessionIdentity,
        val epochs: CallEpochs,
    )

    /** 眼前的列表（或在途的查询）是为谁查的；还没查过、结果不能用时为 null。 */
    private var query: Session? = null

    /** 正显示着的轻提示、没读完的结果是说给谁的。 */
    private var told: Session? = null
    private var toastSeq = 0L
    private val owners = mutableListOf<CallOwnership>()

    /** 页面在前台（ON_START 之后、ON_STOP 之前）。 */
    private var foreground = true

    /**
     * 授权外跳许可（APP-06b 共性第 25、31 条）：用户点【去授权】时发一张；进入后台、被覆盖、离开都作废，回到前台也不恢复。取到授权地址后、
     * 授权跳转每一步、30104 恢复后再次拉起授权之前都复核它与前台状态。
     */
    private var permit: Permit? = null

    /** 授权跳转已发起、拉起结果还没回来（拉起的回调可能晚于回前台通知，共性第 38 条）。 */
    private var jumpInFlight = false

    /** 授权跳转发起之后进过后台（已离开过 App）。 */
    private var leftApp = false

    /** 用户点的这一下。 */
    private class Permit(
        /** 占住的这一次授权，带着点的那一刻的会话身份：取授权地址和绑定都只以它发出。 */
        val ticket: AuthConfirmations.Ticket,
        /** 点的那一刻的隐私与环境世代。 */
        val epochs: CallEpochs,
    ) {
        var valid = true

        /** 用户回到前台之前就有了的结局：回来要说的话。 */
        var early: (() -> Unit)? = null
    }

    /** 本页的淘宝授权会话（plan B6，D10-3717 Q4）：本页 SDK 报过错，再点【去授权】先排除 sdk_token；新页面是新会话。 */
    private val taobaoSession = TaobaoAuthSession()

    private val page =
        object : AuthConfirmations.Page {
            override val visible: Boolean get() = foreground && !left

            override fun onProgressChanged() = syncProgress()

            override fun onBlocked(platform: String) {
                updateRow(platform) { it.copy(authorized = false, blocked = true) }
            }

            override fun onResult(
                ticket: AuthConfirmations.Ticket,
                outcome: TaobaoAuthOutcome,
            ) {
                when {
                    !foreground -> {
                        awayFor?.takeIf { it.ticket === ticket }?.early = { settle(ticket.platform, outcome) }
                    }

                    // 暂时不知道是谁：不说结果，提示稍后再试，回到可见时再查
                    !identity().known -> {
                        refreshOwed = true
                        done(ticket.platform, GENERIC_KEY)
                    }

                    else -> {
                        settle(ticket.platform, outcome)
                    }
                }
            }

            override fun onResultElsewhere() {
                refreshOwed = true
            }

            override fun onLimited() = holdButtons()

            override fun onCleared() {
                if (!left && isOutdated()) renew()
            }
        }

    init {
        confirmations.join(page)
        syncProgress()
        holdButtons()
    }

    /** 按此刻是谁重算本页显示的进度、限流与说过的话。[listGone]：眼前的列表正在撤下，暂时不知道是谁时说过的话也一起撤。 */
    private fun syncProgress(listGone: Boolean = false) {
        if (left) return
        val now = mutableState.value
        val keepsWords = told?.let { isStillTheirs(it, unsure = !listGone) } == true
        mutableState.value =
            now.copy(
                confirming = confirmations.platforms,
                launchingElsewhere = confirmations.launchingBeside(page),
                // 退出登录、切换环境把这一次清掉了：不等 SDK 的回音，按钮先复原
                busyPlatform = now.busyPlatform?.takeIf { tapped?.ticket?.let(confirmations::holds) == true },
                // 限流记在上一次登录名下：换了登录就不再算
                rateLimited = now.rateLimited && limitedMillis() > 0L,
                toast = now.toast.takeIf { keepsWords },
                returned = now.returned.takeIf { keepsWords },
            )
    }

    /** 说给 [session] 的话此刻还能不能留着：换了登录或环境不能；暂时不知道是谁看 [unsure]；当时不知道是谁的，按登录世代认。 */
    private fun isStillTheirs(
        session: Session,
        unsure: Boolean,
    ): Boolean =
        session.epochs == api.epochs() &&
            when (identity().verdictFor(session.who, trackPartition = false)) {
                IdentityVerdict.CHANGED -> false
                IdentityVerdict.UNKNOWN -> unsure
                else -> true
            }

    /** 打开页面、点【重试】。42901 禁用期间执行层直接拦下（不只靠按钮置灰）：眼前有列表就留着，什么都没有就说明原因。 */
    fun load() {
        if (left) return
        when {
            // 回来时不知道是谁，那次的结局还没说：先核对、再查
            foreground && awayFor?.early != null -> {
                refreshOwed = true
                catchUp()
            }

            limitedMillis() <= 0L -> {
                reload()
            }

            query == null -> {
                loadFailed(LIMITED_KEY)
            }
        }
    }

    /** 查一次。刚从拼多多授权回来的，查询期间显示「正在确认授权结果」。已有列表时原地刷新，不退回加载中。 */
    private fun reload() {
        refreshOwed = false
        showLoading()
        generation += 1
        val gen = generation
        endQuery()
        val returned = takeReturned()
        querying = returned?.ticket?.let { confirmations.begin(it.platform, it.owner) }
        val ownership = owner()
        val asked = Session(identity(), ownership.epochs)
        query = asked
        val blockMark = confirmations.blockMark()
        scope.launch {
            val result = api.send(ApiCall(TradeOperations.LIST_UNION_BINDINGS, ownership = ownership))
            if (left) return@launch
            // 这份结果用不用得上，限流都算在发出它的那次登录头上
            (result as? ApiResult.Failure)?.let { limited(asked, it) }
            if (gen != generation) return@launch
            endQuery()
            // 不是此刻这次登录、这个环境的（或暂时核对不了）：成功、失败都不用，重新查
            if (verdict(asked.who, asked.epochs) != IdentityVerdict.SAME) return@launch renew()
            if (launched === returned) launched = null
            when (result) {
                is ApiResult.Success -> {
                    val items = ((result.data as? JsonObject)?.get("items") as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
                    // 这次查询发出之后才知道停用的，它的结果盖不掉
                    val blocked = confirmations.blockedSince(blockMark)
                    val rows = rows(items).map { if (it.platform in blocked) it.copy(authorized = false, blocked = true) else it }
                    mutableState.value = mutableState.value.copy(phase = AuthManageState.PHASE_CONTENT, rows = rows)
                    // 查询期间又离开了：只更新这一行，回来不补读
                    if (returned != null && foreground) returnTo(returned.ticket.platform, announce = true)
                }

                is ApiResult.Failure -> {
                    // 按实际错误码选文案（A-R3-04）：42901 用 error.42901 并按 Retry-After 禁用；5xxxx 用对应文案并带 trace6
                    val key = OpenErrorAction.map(result.code, result.data).textKey ?: GENERIC_KEY
                    val trace = result.traceId.takeIf { result.code in SERVER_ERRORS }
                    loadFailed(key, trace)
                }

                else -> {
                    // 没有拿到错误码：断网、超时各用各的说明，不冒充服务端错误
                    loadFailed(loadFailedKey((result as? ApiResult.TransportFailure)?.kind))
                }
            }
        }
    }

    /**
     * [owner] 那次登录、[epochs] 那个环境的东西此刻还能不能用，本页只有这一个判定（BR-ID-17 细则；身份的比较用 [SessionIdentity.verdictFor]）：
     * SAME 是同一次登录、同一个环境；UNKNOWN 是暂时不知道是谁；其余都是 CHANGED——换了登录或环境，或者当时就不知道是谁、无从核对。
     */
    private fun verdict(
        owner: SessionIdentity,
        epochs: CallEpochs,
    ): IdentityVerdict {
        val now = identity()
        return when {
            api.epochs() != epochs -> IdentityVerdict.CHANGED
            !now.known -> IdentityVerdict.UNKNOWN
            owner.known && now.isSame(owner) -> IdentityVerdict.SAME
            else -> IdentityVerdict.CHANGED
        }
    }

    private fun verdict(granted: Permit): IdentityVerdict = verdict(granted.ticket.owner, granted.epochs)

    /** 眼前的列表不能再给此刻这个人看：没有能用的结果，是别的登录、别的环境的，或暂时不知道是谁、分不清是不是他的。 */
    private fun isOutdated(): Boolean {
        val asked = query ?: return true
        return when (verdict(asked.who, asked.epochs)) {
            IdentityVerdict.SAME -> false
            IdentityVerdict.UNKNOWN -> mutableState.value.phase == AuthManageState.PHASE_CONTENT
            else -> true
        }
    }

    /** 开始查询：眼前有还能用的列表就留着，没有就退回加载中。 */
    private fun showLoading() {
        if (mutableState.value.phase != AuthManageState.PHASE_CONTENT || isOutdated()) clearList()
    }

    /**
     * 撤下眼前的列表（在途的查询也不再用），为此刻的会话重新查。限流没到期、暂时不知道是谁时不查，停在可重试的错误态；不在前台等
     * [onForeground]。
     */
    private fun renew() {
        generation += 1
        endQuery()
        query = null
        clearList()
        when {
            limitedMillis() > 0L -> loadFailed(LIMITED_KEY)
            !identity().known -> loadFailed(GENERIC_KEY)
            foreground -> reload()
        }
    }

    /**
     * 页面在眼前时补上该做的刷新：列表不能再用就换掉；欠着刷新、限流又到期了，就查一次。此刻查不了的（限流、暂时不知道是谁）留着，
     * 等回到前台、限流到期或用户点【重试】。
     */
    private fun catchUp() {
        if (left || !foreground) return
        tellAway()
        when {
            isOutdated() || (refreshOwed && !identity().known) -> renew()
            refreshOwed && limitedMillis() <= 0L -> reload()
        }
    }

    /** 刚从哪次拼多多授权回来、还没查到结果；换了登录或环境就不再算。还没回来的不动。 */
    private fun takeReturned(): Permit? {
        if (awaitingReturn) return null
        launched = launched?.takeIf { verdict(it) != IdentityVerdict.CHANGED }
        return launched
    }

    /** 撤下列表，连同不该留给此刻这个人的一切（[syncProgress]）。 */
    private fun clearList() {
        mutableState.value = mutableState.value.copy(phase = AuthManageState.PHASE_LOADING, rows = emptyList())
        syncProgress(listGone = true)
    }

    private fun loadFailed(
        key: String,
        traceId: String? = null,
    ) {
        mutableState.value = mutableState.value.copy(phase = AuthManageState.PHASE_ERROR, errorKey = key, errorTraceId = traceId)
    }

    private fun endQuery() {
        querying?.let(confirmations::end)
        querying = null
    }

    /** 用户点【去授权】，返回有没有真的开始。不在前台不发起；这一下发授权外跳许可（共性第 25 条）。 */
    @Suppress("ReturnCount", "ComplexCondition", "CyclomaticComplexMethod") // 没有这一行、限流、不可授权（离开、后台、不可授权、忙）、不知道是谁逐项短路
    fun authorize(platform: String): Boolean {
        val row = mutableState.value.rows.firstOrNull { it.platform == platform } ?: return false
        // 42901 禁用期间执行层直接拦下
        if (limitedMillis() > 0L) return false
        if (left || !foreground || !row.canAuthorize || mutableState.value.busyPlatform != null) return false
        // 还有一次授权在进行（哪一页发起的都算，离开过本页也一样）：不发起第二次
        if (confirmations.busy) return false
        val who = identity()
        // 暂时不知道是谁（[SessionIdentity.known] 为 false）：授权要记在某一次登录名下，不开始，提示稍后再试（BR-ID-17）
        if (!who.known) {
            done(platform, GENERIC_KEY)
            return false
        }
        val granted = Permit(confirmations.claim(platform, who, page) ?: return false, api.epochs())
        permit?.valid = false
        permit = granted
        tapped = granted
        awayFor = null
        mutableState.value = mutableState.value.copy(busyPlatform = platform)
        jumpInFlight = false
        leftApp = false
        val installed = ports.installed(platform)
        // 晚到令牌的去向带在这个协程上：本页发起的授权判了取消之后到的令牌交到 [onLateSdkToken]（D10-3745 ④：丢弃）。
        // 不放在页面的作用域里：凭证提交之后离开页面也要等到结果；提交之前离开由 [leave] 取消
        attempt =
            confirmations.scope.launch(BaichuanLateTokenSink(::onLateSdkToken)) {
                try {
                    start(platform, installed, granted)
                } finally {
                    // 取消、失败、没拉起来、被取消的协程：都让出来
                    confirmations.end(granted.ticket)
                }
            }
        return true
    }

    private suspend fun start(
        platform: String,
        installed: String,
        granted: Permit,
    ) {
        val result =
            api.send(
                ApiCall(
                    TradeOperations.GET_UNION_AUTH_URL,
                    pathParams = mapOf("platform" to platform),
                    query = "installed=${percentEncode(installed)}",
                    ownership = owner(granted),
                    expectedAccount = granted.ticket.owner.account,
                ),
            )
        (result as? ApiResult.Failure)?.let { refused(granted, it) }
        if (result !is ApiResult.Success) return ended(granted, TaobaoAuthOutcome.RequestFailed(result))
        if (left || !stillFor(granted, hint = foreground)) return
        run(platform, result.data as? JsonObject ?: JsonObject(emptyMap()), granted)
    }

    @Suppress("ReturnCount", "CyclomaticComplexMethod", "ComplexCondition", "LongMethod") // 拼多多跳转、淘宝两种方式与本端能力逐项判定
    private suspend fun run(
        platform: String,
        data: JsonObject,
        granted: Permit,
    ) {
        // 取授权地址期间进入后台、被覆盖（许可已撤销）：不从后台拉起授权，按钮复原，等用户在前台再点（共性第 25 条）
        if (!jumpAllowed(granted)) return ended(granted, TaobaoAuthOutcome.Abandoned)
        val authJump = data["auth_jump"] as? JsonObject
        if (authJump != null) {
            // 发起前就登记「外跳在途」：拉起的回调可能晚于回前台通知（共性第 38 条）
            jumpInFlight = true
            val outcome =
                executor.execute(
                    authJump,
                    platform,
                    ports.installed(platform),
                    identity = null,
                    allowed = { jumpAllowed(granted) },
                    confirmBrowser = { true },
                )
            jumpInFlight = false
            if (left) return
            val opened = outcome.run.final == JumpTypes.FINAL_OPENED || outcome.run.final == JumpTypes.FINAL_BROWSER
            if (opened || outcome.stopped) {
                // 已拉起，或期间进入后台而停在半路：回到前台后刷新本页（服务端复查）；拉起结果晚于回前台通知时此刻就刷新
                release(granted)
                launched = granted.takeIf { opened }
                awaitReturn(returned = !opened || leftApp)
            } else {
                ended(granted, TaobaoAuthOutcome.Failed)
            }
            return
        }
        // 淘宝：含 30104 按 reason 的恢复（重新取授权上下文、换方式、新凭证与新幂等键，A-R2-05）；本页发起的授权不重放任何 open。
        // 每次拉起授权之前复核用户点击发出的许可与前台状态（共性第 25、31 条）
        val flow =
            TaobaoAuthFlow(
                api,
                webCode,
                baichuan,
                keyGenerator,
                owner = { owner(granted) },
                // 每一步等待之后、提交 bindings 与重新取授权地址之前：仍是点【去授权】的那次登录、那个环境，这一次也还占着
                alive = { (granted.ticket.confirming || !left) && isCurrent(granted) },
                installed = ports::installed,
                canJump = { jumpAllowed(granted) },
                onCredential = { confirmations.confirming(granted.ticket, true) },
                onRecovery = { confirmations.confirming(granted.ticket, false) },
                session = taobaoSession,
                account = granted.ticket.owner.account,
                // 已经不能替用户再拉起授权（离开过、被盖住、重新登录过）：30104 直接说给当时最上面的那一页，由用户再点
                canRecover = { jumpAllowed(granted) },
                // 暂时不知道是谁时到的失败也要拿到：限流、停用记在点的那次登录名下
                reportsLateFailure = true,
            )
        if (flow.pick(platform, data) == null) {
            // 本端执行不了下发的任何方式（TODO(N-28)：web_code 回跳未登记、百川不可用）
            ended(granted, TaobaoAuthOutcome.Failed)
            return
        }
        val outcome = flow.run(platform, data)
        outcome.failure?.let { refused(granted, it) }
        if (granted.ticket.confirming) {
            // 凭证提交过：结果交给当时最上面的那一页；换了登录、撤回过同意、切了环境就不算数，只让出来
            release(granted)
            val usable = verdict(granted) != IdentityVerdict.CHANGED
            if (confirmations.end(granted.ticket) && usable) confirmations.deliver(granted.ticket, outcome)
            return
        }
        ended(granted, outcome)
    }

    /** 凭证提交之前有了结局（提交之后的经 [AuthConfirmations.deliver]）。请求失败只说给眼前的页面，不在就只复原按钮，回来不补（app-auth-manage §2）。 */
    private fun ended(
        granted: Permit,
        outcome: TaobaoAuthOutcome,
    ) {
        val unsaid = !foreground && outcome is TaobaoAuthOutcome.RequestFailed
        if (left || !stillFor(granted, hint = !unsaid)) return
        if (unsaid) release(granted) else tell(granted) { settle(granted.ticket.platform, outcome) }
    }

    /** 说给点【去授权】的那次登录听：页面在眼前马上说；不在眼前先存着、按钮复原，回来核对过再说（[tellAway]）。 */
    private fun tell(
        granted: Permit,
        words: () -> Unit,
    ) {
        if (foreground) return words()
        release(granted)
        awayFor?.takeIf { it === granted }?.early = words
    }

    /** 页面在眼前：离开期间的结局，此刻仍是那次登录、那个环境才说，只说一次；换了就丢掉；暂时不知道是谁先留着，欠一次刷新。 */
    private fun tellAway() {
        val away = awayFor ?: return
        val words = away.early
        val verdict = verdict(away)
        if (words != null && verdict == IdentityVerdict.UNKNOWN) {
            refreshOwed = true
            return
        }
        awayFor = null
        if (verdict == IdentityVerdict.SAME) words?.invoke()
    }

    /** 一次授权的结局落到本页；只在页面在眼前时调。 */
    private fun settle(
        platform: String,
        outcome: TaobaoAuthOutcome,
    ) {
        when (outcome) {
            // 服务端确认绑定成功：本页显示已授权并刷新，不重放任何 open（BR-ID-17 细则）
            TaobaoAuthOutcome.Bound -> {
                updateRow(platform) { it.copy(authorized = true, blocked = false) }
                returnTo(platform, announce = true)
                refreshOwed = true
                catchUp()
            }

            TaobaoAuthOutcome.Cancelled, TaobaoAuthOutcome.Abandoned -> {
                returnTo(platform)
            }

            TaobaoAuthOutcome.Failed -> {
                done(platform, AUTH_FAILED_KEY)
            }

            is TaobaoAuthOutcome.RequestFailed -> {
                (outcome.result as? ApiResult.Failure)?.let { failed(platform, it) } ?: done(platform, NETWORK_KEY)
            }

            TaobaoAuthOutcome.Interrupted -> {
                // 30104 恢复后要再次拉起时许可已撤销（进过后台）：不再自动拉起；回到前台刷新本页，没授权由用户再点
                returnTo(platform)
                awaitReturn(returned = true)
            }
        }
    }

    private fun updateRow(
        platform: String,
        change: (AuthManageRow) -> AuthManageRow,
    ) {
        mutableState.value = mutableState.value.copy(rows = mutableState.value.rows.map { if (it.platform == platform) change(it) else it })
    }

    /** 授权有了结局、没有轻提示：按钮复原，焦点回那一行。 */
    private fun returnTo(
        platform: String,
        announce: Boolean = false,
    ) {
        toastSeq += 1
        told = Session(identity(), api.epochs())
        mutableState.value = mutableState.value.copy(busyPlatform = null, returned = AuthManageReturn(platform, announce, toastSeq))
    }

    /** 授权外跳此刻可以继续：许可仍有效、页面没离开且在前台，会话仍是点【去授权】的人。 */
    private fun jumpAllowed(granted: Permit): Boolean = granted.valid && permit === granted && !left && foreground && isCurrent(granted)

    /** 此刻确认是点【去授权】的那次登录、那个环境，这一次授权也没有被清掉；暂时不知道是谁也为 false。 */
    private fun isCurrent(granted: Permit): Boolean = verdict(granted) == IdentityVerdict.SAME && confirmations.holds(granted.ticket)

    /** 这次授权的请求被拒绝：限流、停用记在点【去授权】的那次登录名下，暂时不知道是谁也记；换了登录或环境的不记。 */
    private fun refused(
        granted: Permit,
        failure: ApiResult.Failure,
    ) {
        if (verdict(granted) != IdentityVerdict.CHANGED) confirmations.refused(granted.ticket, failure)
    }

    /**
     * 等待结果之后核对这次授权还算不算（[isCurrent]），算才返回 true。不算就停在这里、按钮复原：换了登录或环境什么都不说（不把上一次
     * 登录的结果给现在的人看）；暂时不知道是谁时提示稍后再试（[hint]），欠一次刷新。
     */
    private fun stillFor(
        granted: Permit,
        hint: Boolean,
    ): Boolean {
        if (isCurrent(granted)) return true
        val unknown = verdict(granted) == IdentityVerdict.UNKNOWN && confirmations.holds(granted.ticket)
        if (unknown) refreshOwed = true
        if (unknown && hint) tell(granted) { done(granted.ticket.platform, GENERIC_KEY) } else release(granted)
        return false
    }

    /** 按钮复原；之后又点过一次的，不动新的那一次。 */
    private fun release(granted: Permit) {
        if (tapped === granted) mutableState.value = mutableState.value.copy(busyPlatform = null)
    }

    /** 授权外跳之后等回流：[returned] 且此刻在前台就立即刷新，否则等 [onForeground]。 */
    private fun awaitReturn(returned: Boolean) {
        if (returned && foreground) {
            cameBack()
            catchUp()
        } else {
            awaitingReturn = true
        }
    }

    /** 用户从授权外跳回来了：欠一次刷新。 */
    private fun cameBack() {
        awaitingReturn = false
        leftApp = false
        refreshOwed = true
    }

    private fun failed(
        platform: String,
        failure: ApiResult.Failure,
    ) {
        val outcome = OpenErrorAction.map(failure.code, failure.data)
        if (failure.code == AuthConfirmations.BLOCKED_CODE) {
            // 授权管理页的 30153：这一行已经改成停用，只给联系客服（error-codes 30153）
            returnTo(platform, announce = true)
            return
        }
        done(platform, failureKey(failure.code, failure.data), failure.traceId.takeIf { outcome.showTrace6 })
    }

    // SDK 判了取消（超时）之后晚到的 sdk_token 令牌（D10-3745 ④；适配层的 lateToken 经它交到授权管理页，只在主线程调）。返回值与
    // SdkBaichuanAdapter 的 lateToken 同口径（true 接手、false 丢弃）。授权管理页没有二选一：判了取消就直接丢弃，不提交 bindings、不存、
    // 不刷新本页、不提示，返回 false，用户再点一次【去授权】。令牌本身不看、不存。
    @Suppress("UnusedParameter", "FunctionOnlyReturningConstant") // 授权管理页一律丢弃（D10-3745 ④）
    fun onLateSdkToken(token: BaichuanAuthResult.Token): Boolean = false

    /**
     * 回到前台：先说为授权离开期间到的结局（[tellAway]）；拼多多授权跳转之后、不可见期间收到过绑定变化、或眼前的列表不能
     * 再用，刷新本页一次（服务端按 authority.query 复查）。
     */
    fun onForeground() {
        if (left) return
        foreground = true
        syncProgress()
        if (awaitingReturn) cameBack()
        catchUp()
    }

    /** 绑定变化（冷启动 / 晚到回跳绑定成功，设计稿 §6.5）：可见就刷新一次，不重放任何 open；此刻查不了先记下。 */
    private fun onBindingChanged() {
        refreshOwed = true
        catchUp()
    }

    /** 被覆盖或进入后台（ON_STOP）：作废授权外跳许可（共性第 25、31 条）；授权跳转在途或等回流时记下「离开过 App」（共性第 38 条）。 */
    fun onBackground() {
        // 上次回来时还不知道是谁、没说的结局留着
        if (foreground && awayFor?.early == null) awayFor = tapped?.takeIf { !it.ticket.confirming && confirmations.holds(it.ticket) }
        foreground = false
        permit?.valid = false
        permit = null
        // 离开过本页：回来不再挪焦点、不补读结果
        mutableState.value = mutableState.value.copy(returned = null)
        if (jumpInFlight || awaitingReturn) leftApp = true
    }

    fun leave() {
        left = true
        unsubscribe?.invoke()
        confirmations.part(page)
        endQuery()
        // 还没提交凭证：不等协程收尾，立刻让出来
        tapped?.ticket?.takeUnless { it.confirming }?.let {
            attempt?.cancel()
            confirmations.end(it)
        }
        permit?.valid = false
        permit = null
        gateTimer?.cancel()
        val cancelled = owners.toList()
        owners.clear()
        cancelled.forEach(api::cancelOwned)
    }

    fun consumeToast() {
        mutableState.value = mutableState.value.copy(toast = null)
    }

    /** 界面已经放好焦点、读过结果。 */
    fun consumeReturn() {
        mutableState.value = mutableState.value.copy(returned = null)
    }

    private fun done(
        platform: String,
        key: String,
        traceId: String? = null,
    ) {
        returnTo(platform)
        mutableState.value = mutableState.value.copy(toast = PurchaseToast(key, traceId, toastSeq))
    }

    private fun owner(): CallOwnership = CallOwnership(api.epochs()) { !left }.also { owners += it }

    /** 这次授权的请求：换了登录或环境就不再写出；已提交的绑定不随页面离开作废，它的结果要等到。网络线程也会读。 */
    private fun owner(granted: Permit): CallOwnership {
        val submitted = granted.ticket.confirming
        return CallOwnership(granted.epochs) {
            (submitted || !left) && identity().verdictFor(granted.ticket.owner, trackPartition = false) != IdentityVerdict.CHANGED
        }.also { if (!submitted) owners += it }
    }

    /** [asked] 的列表查询收到 42901：按 Retry-After（缺省 5 秒）禁用加载与授权，到期自动恢复（A-R1-11）。 */
    private fun limited(
        asked: Session,
        failure: ApiResult.Failure,
    ) {
        val millis = ResultSignals.disableMillis(failure)
        if (millis <= 0) return
        listLimits.getOrPut(asked) { RetryAfterGate(clock) }.start(millis)
        holdButtons()
    }

    /** 此刻这个人被限流就置灰，到 Retry-After 到期；期间欠下的刷新，到期时页面在眼前就补查一次。 */
    private fun holdButtons() {
        if (left || limitedMillis() <= 0L) return
        mutableState.value = mutableState.value.copy(rateLimited = true)
        gateTimer?.cancel()
        gateTimer =
            scope.launch {
                while (limitedMillis() > 0L) delay(limitedMillis())
                mutableState.value = mutableState.value.copy(rateLimited = false)
                if (refreshOwed) catchUp()
            }
    }

    /**
     * 此刻这个人还要等多久：本页列表查询的限流，或任何一页授权请求的限流，取更晚到期的。确认换了登录、切了环境的不算；暂时不知道是谁照算，
     * 查的时候不知道是谁的按登录世代认。
     */
    private fun limitedMillis(): Long {
        val now = identity()
        val environment = api.epochs().environment
        val list =
            listLimits.filterKeys {
                it.epochs.environment == environment && now.verdictFor(it.who, trackPartition = false) != IdentityVerdict.CHANGED
            }
        return maxOf(list.values.maxOfOrNull { it.remainingMillis() } ?: 0L, confirmations.limitedMillis)
    }

    companion object {
        /** 授权管理页列出的平台（需要用户授权的：淘宝、拼多多；京东不列，BR-ID-22）。 */
        val PLATFORMS = listOf("taobao", "pdd")
        private const val ACTIVE = "active"
        private const val BLOCKED = "blocked"
        const val GENERIC_KEY = "error.50001"
        private const val LIMITED_KEY = "error.42901"
        const val AUTH_FAILED_KEY = "error.30104.credential_invalid"
        const val NETWORK_KEY = "state.timeout"
        private const val OFFLINE_KEY = "net.unavailable.desc"
        private const val LOAD_FAILED_KEY = "state.load_failed.desc"
        private const val PAGE_SCENE = ".auth_manage"
        private val SERVER_ERRORS = 50_000..59_999

        /** 列表没拿到错误码时的说明（BR-TEXT-14 表 C 通用状态）：断网说断网，超时说网络不稳定，其余说没加载出来。 */
        private fun loadFailedKey(kind: String?): String =
            when (kind) {
                "disconnect" -> OFFLINE_KEY
                "timeout" -> NETWORK_KEY
                else -> LOAD_FAILED_KEY
            }

        /** 列表错误态的标题：断网「网络不可用」，其余「加载失败」。 */
        internal fun errorTitleKey(state: AuthManageState): String =
            if (state.errorKey == OFFLINE_KEY) "net.unavailable" else "state.load_failed.title"

        /** 列表错误态的正文（A-R3-04）：按映射后的文案键（[AuthManageState.errorKey]）取字；只有 5xxxx 带 trace6。 */
        fun errorMessage(
            state: AuthManageState,
            texts: TradeTexts,
        ): String =
            ResultSignals.withTrace6(
                texts.format(state.errorKey ?: GENERIC_KEY, mapOf("trace6" to ResultSignals.trace6(state.errorTraceId))),
                state.errorTraceId,
            )

        /**
         * 点【去授权】之后业务错误的文案键（BR-TEXT-14 表 B）：先取授权管理页的场景子键，没有再取 data.reason 子键，都没有回落 error.<code>。
         * [hasText]：字典里有没有这个键。
         */
        internal fun failureKey(
            code: Int,
            data: JsonObject,
            hasText: (String) -> Boolean = { DefaultTexts.text(it) != null },
        ): String {
            val key = OpenErrorAction.map(code, data, hasText).textKey ?: return GENERIC_KEY
            return (key + PAGE_SCENE).takeIf(hasText) ?: key
        }

        /** listUnionBindings 的投影（向量 G11 未覆盖，本端单测覆盖）：没有返回的平台按未授权。 */
        fun rows(items: List<JsonObject>): List<AuthManageRow> =
            PLATFORMS.map { platform ->
                val status = items.firstOrNull { it.text("platform") == platform }?.text("status")
                AuthManageRow(platform, authorized = status == ACTIVE, blocked = status == BLOCKED)
            }
    }
}

/** 授权管理页配置（App 给）。 */
class AuthManageConfig(
    val controller: (scope: CoroutineScope) -> AuthManageController,
    val texts: TradeTexts,
    val onBack: () -> Unit,
    /** 【联系客服】：统一客服出口未接入前经 Router 打开帮助中心（TODO(N-28)）。 */
    val onContact: () -> Unit,
    val bindLeave: (leave: () -> Unit) -> Unit = {},
)

/** 授权管理 ViewModel：执行器随回退栈条目。 */
class AuthManageViewModel(
    config: AuthManageConfig,
) : ViewModel() {
    val controller = config.controller(viewModelScope)

    init {
        config.bindLeave(controller::leave)
        controller.load()
    }

    override fun onCleared() {
        controller.leave()
        super.onCleared()
    }
}

/** 测试与冒烟用的标记。 */
object AuthManageTags {
    const val PAGE = "auth_manage_page"
    const val ROW_PREFIX = "auth_manage_row_"
    const val AUTHORIZE_PREFIX = "auth_manage_authorize_"
    const val CONTACT = "auth_manage_contact"
    const val RETRY = "auth_manage_retry"
}

private object AuthManageKeys {
    const val TITLE = "auth_manage.title"
    const val AUTHORIZED = "auth_manage.status.authorized"
    const val UNAUTHORIZED = "auth_manage.status.unauthorized"
    const val AUTHORIZE = "auth_manage.action.authorize"
    const val REBIND = "auth_manage.rebind_note"
    const val BLOCKED = "error.30153"
    const val CONTACT = "trade.contact"
    const val BACK = "product.back"
    const val LOADING = "state.loading"
    const val RETRY = "state.retry"
    const val CONFIRMING = "auth.confirming"
    const val PURPOSE = "auth_manage.purpose"
}

/** 授权管理（设计稿 AuthManage、AuthManageBlocked）。 */
@Composable
fun AuthManageScreen(config: AuthManageConfig) {
    val model: AuthManageViewModel = viewModel { AuthManageViewModel(config) }
    val controller = model.controller
    val state by controller.state.collectAsStateWithLifecycle()
    val texts = config.texts
    val focus = remember { AuthManageFocus() }
    val skeleton = rememberSkeletonVisible(state.phase == AuthManageState.PHASE_LOADING)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, controller) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> controller.onForeground()
                    Lifecycle.Event.ON_STOP -> controller.onBackground()
                    else -> Unit
                }
            }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(CouliColors.backgroundCanvas)
                .safeDrawingPadding()
                .testTag(AuthManageTags.PAGE),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(modifier = Modifier.widthIn(max = CONTENT_MAX_WIDTH.dp).fillMaxWidth()) {
            NavBar(
                title = texts.text(AuthManageKeys.TITLE),
                backLabel = texts.text(AuthManageKeys.BACK),
                onBack = config.onBack,
                handleSystemBack = false,
            )
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(AuthManageContentPadding),
                verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
            ) {
                when {
                    skeleton -> {
                        AuthManageSkeleton(texts.text(AuthManageKeys.LOADING))
                    }

                    // 很快就回来的加载不闪骨架
                    state.phase == AuthManageState.PHASE_LOADING -> {
                        Unit
                    }

                    state.phase == AuthManageState.PHASE_ERROR -> {
                        ErrorBlock(state, controller, texts)
                    }

                    else -> {
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .couliCard()
                                    .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space1),
                        ) {
                            state.rows.forEachIndexed { index, row ->
                                if (index > 0) {
                                    Box(
                                        Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = CouliSizes.hairline)
                                            .background(CouliColors.borderSubtle),
                                    )
                                }
                                RowItem(row, state, focus, controller, config, texts)
                            }
                        }
                        Text(
                            text = texts.text(AuthManageKeys.REBIND),
                            style = CouliTypography.caption,
                            color = CouliColors.textSecondary,
                            modifier = Modifier.padding(horizontal = CouliSpacing.space1),
                        )
                    }
                }
            }
        }
    }
    state.returned?.let { returned ->
        AuthReturned(
            returned = returned,
            spoken = state.rows.firstOrNull { returned.announce && it.platform == returned.platform }?.let { rowSpoken(it, texts) },
            toast = state.toast?.let { texts.text(it.key) },
            focus = focus,
            onDone = controller::consumeReturn,
        )
    }
    state.toast?.let { toast ->
        LaunchedEffect(toast.id) {
            delay(TOAST_MILLIS)
            controller.consumeToast()
        }
        CouliSnackbarHost {
            CouliSnackbar(
                message = ResultSignals.withTrace6(texts.text(toast.key), toast.traceId),
                icon = authManageToastIcon(toast.key),
                announcementId = toast.id,
                iconTint = CouliColors.statusWarningText,
            )
        }
    }
}

@Composable
private fun RowItem(
    row: AuthManageRow,
    state: AuthManageState,
    focus: AuthManageFocus,
    controller: AuthManageController,
    config: AuthManageConfig,
    texts: TradeTexts,
) {
    val name = texts.text(TradeKeys.platform(row.platform))
    val confirming = row.canAuthorize && row.platform in state.confirming
    val interactions = remember { MutableInteractionSource() }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = CouliSpacing.space3)
                .testTag(AuthManageTags.ROW_PREFIX + row.platform),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        AuthRowLayout(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .couliFocusRing(focusRingVisible(interactions), CouliRadius.small)
                    .statusFocus(focus, row.platform, interactions)
                    .semantics(mergeDescendants = true) {},
            leading = {
                AuthManagePlatformName(platformCode = row.platform, name = name)
            },
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
                    AuthManageStatus(
                        authorized = row.authorized,
                        text = texts.text(if (row.authorized) AuthManageKeys.AUTHORIZED else AuthManageKeys.UNAUTHORIZED),
                    )
                    if (confirming) {
                        val sentence = texts.text(AuthManageKeys.CONFIRMING)
                        ErrorAnnouncement(ErrorStateFocus.announcement(name, sentence), null)
                        Text(
                            text = sentence,
                            style = CouliTypography.footnote,
                            color = CouliColors.textSecondary,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    } else if (row.canAuthorize) {
                        CouliButton(
                            text = texts.text(AuthManageKeys.AUTHORIZE),
                            onClick = {
                                // 没有真的开始就不动焦点：正在授权的那一行还等着它回去
                                if (controller.authorize(row.platform)) focus.hold(row.platform)
                            },
                            variant = CouliButtonVariant.SECONDARY,
                            size = CouliButtonSize.COMPACT,
                            loading = state.busyPlatform == row.platform,
                            enabled = !state.rateLimited && state.confirming.isEmpty() && !state.launchingElsewhere,
                            modifier = Modifier.authorizeFocus(focus, row.platform).testTag(AuthManageTags.AUTHORIZE_PREFIX + row.platform),
                        )
                    }
                }
            },
        )
        if (row.canAuthorize) {
            Text(
                text = texts.format(AuthManageKeys.PURPOSE, mapOf("platform_name" to name)),
                style = CouliTypography.caption,
                color = CouliColors.textSecondary,
            )
        }
        if (row.blocked) {
            AuthManageBlockedNotice(message = texts.text(AuthManageKeys.BLOCKED)) {
                CouliButton(
                    text = texts.text(AuthManageKeys.CONTACT),
                    onClick = config.onContact,
                    variant = CouliButtonVariant.SECONDARY,
                    size = CouliButtonSize.COMPACT,
                    modifier = Modifier.testTag(AuthManageTags.CONTACT),
                )
            }
        }
    }
}

/** 授权结束、没有轻提示时读的一句：「淘宝，已授权」；变成停用的读停用说明。 */
private fun rowSpoken(
    row: AuthManageRow,
    texts: TradeTexts,
): String {
    if (row.blocked) return texts.text(AuthManageKeys.BLOCKED)
    val status = if (row.authorized) AuthManageKeys.AUTHORIZED else AuthManageKeys.UNAUTHORIZED
    return ErrorStateFocus.announcement(texts.text(TradeKeys.platform(row.platform)), texts.text(status))
}

/** 列表加载失败、断网：标题 + 说明 +【重试】；42901 期间【重试】置灰。 */
@Composable
private fun ErrorBlock(
    state: AuthManageState,
    controller: AuthManageController,
    texts: TradeTexts,
) {
    val message = AuthManageController.errorMessage(state, texts)
    ErrorState(
        title = texts.text(AuthManageController.errorTitleKey(state)),
        message = message,
        retry = StateAction(texts.text(AuthManageKeys.RETRY), enabled = !state.rateLimited, onClick = controller::load),
        actionModifier = Modifier.testTag(AuthManageTags.RETRY),
    )
}

private const val CONTENT_MAX_WIDTH = 600
private const val TOAST_MILLIS = 2_500L
