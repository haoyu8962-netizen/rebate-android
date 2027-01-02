// 执行器的每个入口逐项核对身份、版本、禁用期与结果类别（APP-09 第 52、63、65 条）
@file:Suppress("CyclomaticComplexMethod", "ComplexCondition")

package com.couli.feature.me

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliDialog
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextField
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.couliCard
import com.couli.core.designsystem.rememberSkeletonVisible
import com.couli.core.me.AppealCopy
import com.couli.core.me.AppealForm
import com.couli.core.me.AppealOutcome
import com.couli.core.me.AppealView
import com.couli.core.me.Me
import com.couli.core.me.MeJson
import com.couli.core.me.MeTexts
import com.couli.core.me.OrderAppeal
import com.couli.core.me.RiskPenalty
import com.couli.core.me.RiskReasonText
import com.couli.core.me.RiskStanding
import com.couli.core.me.WriteOutcome
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.LocalRejectReason
import com.couli.core.network.percentEncode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 申诉页的状态。[override] 为 submit 时显示提交页（维持后点【再次申诉】）。 */
data class AppealState(
    val phase: String = LOADING,
    val risk: JsonObject? = null,
    val appeals: List<JsonObject> = emptyList(),
    val override: String? = null,
    /** 本次 getMe 里淘宝绑定已失效（解封结果页要不要提重新授权）。 */
    val taobaoInvalid: Boolean = false,
    /** 处理中的那条申诉针对哪种处罚（处理中时读到的）：解除后服务端不再返回原处罚，结果页按它写。 */
    val handled: RiskPenalty? = null,
    val input: String = "",
    val submitting: Boolean = false,
    /** 正在重读账号状态与申诉记录：读完核对够格之前不能提交，写好的说明留着。 */
    val checking: Boolean = false,
    val fieldError: Boolean = false,
    val error: MeNotice? = null,
    val loadError: MeLoadFailure? = null,
    /** 退出确认框的一次性编号（R1-02）；null = 没有显示。 */
    val logoutDialog: Long? = null,
    val version: Long = 0,
) {
    companion object {
        const val LOADING = "loading"
        const val CONTENT = "content"
        const val ERROR = "error"
    }
}

/**
 * 账户申诉执行器（Appeal 路由；brief §2.11，§0 第 4 条；G10–G15；BR-ID-36、BR-TEXT-23）。构造时固定身份；只做账户申诉（G12）：
 * - 进入取 listAppeals 与 GET /v1/me：列表里 target_type=account 的最新一条 → 提交 / 进度 / 结果版式（G15）；申诉记录只作历史结论，当前是否受限一律按本次
 *   risk.state（[AppealCopy]，鸿蒙 R1-04 / R2-01）；列表读取失败或坏数据时清掉摘要、显示错误态（鸿蒙 R1-12），不按上一轮结论显示；
 * - 提交：说明去首尾空白后非空才可用；body {target_type: account, content}（不带 target_id，G11）；每次点击生成新的 Idempotency-Key（G14）；结果未知不自动
 *   重发；成功 → 本页切到进度态（不新开页）；20001 字段旁提示；42901 申诉提交禁用期（执行层 + 页面）；表外码走统一错误消息函数（G13）；
 * - 不显示处理时限或截止时刻。离开页面：输入与进度清空；已发出的提交不取消，响应不改已出栈的页面。
 */
@Suppress("TooManyFunctions")
class AppealController(
    private val deps: MeDeps,
    val identity: MeIdentity,
    private val enteredBy10006: Boolean = deps.env.enteredBy10006(identity),
) {
    private var left = false
    private var seq = 0L
    private var ids = 0L
    private var dialogIds = 0L
    private val owners = mutableListOf<CallOwnership>()
    private val mutable = MutableStateFlow(AppealState())
    val state: StateFlow<AppealState> = mutable.asStateFlow()

    fun alive(): Boolean = !left && identity.current(deps.env)

    /** 本次 risk.state（取不到为 null）。 */
    fun riskState(): String? = (mutable.value.risk?.get("state") as? JsonPrimitive)?.content

    /** G10 的文案组：现在受限的按 [RiskStanding]；已恢复正常的看本页处理中时读到的原处罚，没有再看本次运行是否因 10006 进入，都没有就是不明。 */
    fun penalty(): RiskPenalty {
        val now = mutable.value.risk?.let { RiskStanding.penalty(it, enteredBy10006) } ?: RiskPenalty.NONE
        if (now != RiskPenalty.NONE) return now
        return mutable.value.handled ?: if (enteredBy10006) RiskPenalty.BANNED else RiskPenalty.UNKNOWN
    }

    /** 现在能不能提交（表单、再次提交的入口与提交共用；BR-ID-36）。 */
    fun canSubmit(): Boolean =
        mutable.value.phase == AppealState.CONTENT &&
            deps.gates.appealUsedUp.of(identity) == null &&
            AppealView.canSubmit(latest(), riskState())

    /** 提交版式不等于能提交（[canSubmit]）；账号已在申诉处理中而列表还没带上那一条，也按处理中。 */
    fun layout(): String {
        val override = mutable.value.override
        val base = AppealView.layout(mutable.value.appeals)
        return when {
            override == AppealView.PROGRESS || (override == AppealView.SUBMIT && canSubmit()) -> override
            base == AppealView.SUBMIT && riskState() == APPEALING -> AppealView.PROGRESS
            else -> base
        }
    }

    /** 结果页给不给再次提交的入口。 */
    fun canAgain(): Boolean = layout() in RESULTS && canSubmit()

    fun latest(): JsonObject? = AppealView.latestAccount(mutable.value.appeals)

    @Suppress("ReturnCount")
    fun load() {
        if (!alive() || !identity.member) return
        if (deps.gates.read.active) {
            update {
                it.copy(
                    phase = AppealState.ERROR,
                    loadError = MeErrors.loadFailure(MeNotice(RATE_KEY, ++ids)),
                    appeals = emptyList(),
                    checking = false,
                    version =
                        it.version + 1,
                )
            }
            return
        }
        val request = ++seq
        cancelAll()
        update { it.copy(checking = true) }
        if (mutable.value.phase != AppealState.CONTENT) update { it.copy(phase = AppealState.LOADING, loadError = null) }
        val gate = deps.gates.read
        val mark = deps.gates.appealUsedUp.mark()
        deps.service.launch {
            // 每个响应到达即先处理它自己的限流与统一副作用，再决定是否续发（R1-05，共性第 22 条）：getMe 失败就不再发 listAppeals；
            // 续发的 listAppeals 另取发送前闸门，getMe 刚启动的禁用期在执行层同样拦住它
            val meProbe = gate.probe()
            val meOwner = owner(request, meProbe::allowed)
            val meResult = deps.api.send(ApiCall(GET_ME, ownership = meOwner, expectedAccount = identity.account))
            owners -= meOwner
            if (!current(request)) return@launch
            val me = (meResult as? ApiResult.Success)?.let { MeJson.me(it.data) }
            if (me == null) {
                val failure = MeReadFailure.load(meResult, meProbe, gate, deps.env) { ++ids }
                failed(failure ?: MeErrors.loadFailure(MeNotice(MeNotice.UNFINISHED_KEY, ++ids)))
                return@launch
            }
            closeIfIneligible(me)
            val found =
                findAccountAppeal(deps, identity, { owner(request, it) }, { owners -= it }, { current(request) }) { ++ids } ?: return@launch
            if (found.failure != null) {
                failed(found.failure)
                return@launch
            }
            loaded(me, found.latest, mark)
        }
    }

    /** 账号状态先到：正给着提交入口而现在已不够格的，当场收起表单，不等申诉记录；仍够格的等都读完再定（[loaded]）。 */
    private fun closeIfIneligible(me: Me) {
        if (!canSubmit() || AppealView.canSubmit(null, me.riskState)) return
        update { it.withAccount(me).withoutForm() }
    }

    private fun AppealState.withAccount(me: Me) =
        copy(
            risk = me.risk,
            taobaoInvalid = AppealCopy.taobaoInvalid(me.raw["union_bindings"]),
            handled = if (me.riskState == APPEALING) RiskStanding.penalty(me.risk, enteredBy10006) else handled,
            version = version + 1,
        )

    /** 读完：按最新状态重新核对能不能提交，不能就收起表单并清掉写了一半的说明。 */
    private fun loaded(
        me: Me,
        latest: JsonObject?,
        mark: Long,
    ) {
        deps.gates.appealUsedUp.observe(mark, identity, RiskStanding.penalty(me.risk, enteredBy10006), latest)
        update {
            it.withAccount(me).copy(phase = AppealState.CONTENT, appeals = listOfNotNull(latest), checking = false, loadError = null)
        }
        if (!canSubmit()) update { it.withoutForm() }
    }

    private fun AppealState.withoutForm() = copy(override = override.takeIf { it == AppealView.PROGRESS }).withoutDraft()

    private fun AppealState.withoutDraft() = copy(input = "", fieldError = false, error = null)

    /** 读取失败：申诉摘要清空并重新发布（鸿蒙 R1-12），不把上一轮结论继续当最近一次结果；写好的说明留着，重试读完仍够格就回到表单。 */
    private fun failed(failure: MeLoadFailure) =
        update {
            it.copy(
                phase = AppealState.ERROR,
                appeals = emptyList(),
                risk = null,
                checking = false,
                loadError = failure,
                version = it.version + 1,
            )
        }

    private fun owner(
        request: Long,
        allowed: () -> Boolean,
    ): CallOwnership =
        CallOwnership(deps.api.epochs(), sendAllowed = allowed) { !left && seq == request && identity.current(deps.env) }.also {
            owners +=
                it
        }

    private fun current(request: Long): Boolean = !left && seq == request && identity.current(deps.env)

    fun onInput(text: String) {
        if (alive()) update { it.copy(input = text, fieldError = false, error = null) }
    }

    /** 【提交申诉】（渲染时的执行器与版本）。 */
    @Suppress("ReturnCount")
    fun submit(version: Long): Boolean {
        val s = mutable.value
        if (!alive() || s.submitting || s.checking || s.version != version || layout() != AppealView.SUBMIT || !canSubmit()) return false
        val gate = deps.gates.appeal
        if (gate.active) {
            update { it.copy(error = MeNotice(RATE_KEY, ++ids)) }
            return false
        }
        val body = AppealForm.body(s.input) ?: return false
        // 每次用户点击生成新键；同一次点击的传输重试沿用原键（网络层，G14）
        val key = deps.newKey()
        val probe = gate.probe()
        val owner = CallOwnership(deps.api.epochs(), sendAllowed = probe::allowed) { identity.current(deps.env) }
        val penalty = penalty()
        update { it.copy(submitting = true, error = null, fieldError = false) }
        deps.service.launch {
            val result =
                deps.api.send(
                    ApiCall(SUBMIT, body = body.toString(), idempotencyKey = key, ownership = owner, expectedAccount = identity.account),
                )
            if (!identity.current(deps.env)) return@launch
            val rejected = result is ApiResult.LocalReject && result.reason == LocalRejectReason.CALL_CANCELLED
            val outcome =
                if (rejected) {
                    if (probe.rejected) WriteOutcome(WriteOutcome.RETRY_AFTER, RATE_KEY, keepInput = true) else null
                } else {
                    AppealOutcome.model(MeResultInput.of(result))
                }
            if (outcome?.actionRaw == WriteOutcome.RETRY_AFTER && !rejected) gate.start(outcome.disableMs ?: DEFAULT_DISABLE)
            if (outcome?.actionRaw == WriteOutcome.FORCE_UPDATE) deps.env.forceUpdate()
            val failure = result as? ApiResult.Failure
            val usedUp = outcome != null && AppealView.usedUp(failure?.code)
            if (usedUp) {
                // 离开页面后才到也要记：账号状态页同样不再给提交入口
                val notice = MeNotice(outcome?.textKey.orEmpty(), ++ids, serverMsg = failure?.msg)
                deps.gates.appealUsedUp.record(AppealUsedUp.Entry(identity, penalty, notice))
            }
            // 写请求离开页面不取消，但响应回来不得改动已出栈的页面
            if (left) return@launch
            if (usedUp) close() else settle(outcome, result, penalty)
        }
        return true
    }

    private fun settle(
        outcome: WriteOutcome?,
        result: ApiResult,
        penalty: RiskPenalty,
    ) {
        update { it.copy(submitting = false) }
        when (outcome?.actionRaw) {
            null, WriteOutcome.FORCE_UPDATE, WriteOutcome.RISK_NOTICE -> {
                Unit
            }

            WriteOutcome.PROGRESS -> {
                // 成功：先推进读取世代并取消提交之前发起的读取（Android R2-02，共性第 29 条）——晚到的旧列表 / 旧 getMe 不再覆盖进度、不恢复旧结论；
                // 之后的刷新（回前台、重试）绑定新世代
                invalidateReads()
                // 本页切到进度态（处理中再次提交服务端返回原单，同样进度态）
                val appeal = MeJson.appeal((result as? ApiResult.Success)?.data)
                update {
                    val list =
                        if (appeal !=
                            null
                        ) {
                            listOf(appeal) + it.appeals.filter { a -> a["appeal_id"] != appeal["appeal_id"] }
                        } else {
                            it.appeals
                        }
                    // 一次性恢复页面（Android R3-03，共性第 35 条）：提交成功先于 / 晚于一次失败的刷新都切到 CONTENT 并清掉旧的加载错误，同时应用返回的申诉单；
                    // 当前风险状态不从申诉单推算，仍只取新的 getMe（risk 保持原值）
                    it.copy(
                        phase = AppealState.CONTENT,
                        checking = false,
                        loadError = null,
                        appeals = list,
                        handled = penalty,
                        override =
                            if (appeal !=
                                null
                            ) {
                                null
                            } else {
                                AppealView.PROGRESS
                            },
                        input = "",
                        version = it.version + 1,
                    )
                }
            }

            WriteOutcome.FIELD_ERROR -> {
                update { it.copy(fieldError = true, error = MeNotice(outcome.textKey.orEmpty(), ++ids)) }
            }

            WriteOutcome.ERROR_TRACE6 -> {
                update {
                    it.copy(
                        error = MeNotice(outcome.textKey.orEmpty(), ++ids, (result as? ApiResult.Failure)?.traceId, showTrace6 = true),
                    )
                }
            }

            else -> {
                update { it.copy(error = MeNotice(outcome.textKey.orEmpty(), ++ids, serverMsg = (result as? ApiResult.Failure)?.msg)) }
            }
        }
    }

    /** 次数已用完：收起表单，有结果的回到结果页，只留记录里的那句提示。 */
    private fun close() = update { it.copy(submitting = false, override = null, version = it.version + 1).withoutDraft() }

    /** 结果页的【再次申诉】/【提交申诉】：回到提交页（能不能再提交只看服务端给的值，客户端不计次数，G13）。 */
    fun again(version: Long) {
        if (alive() && mutable.value.version == version && canAgain()) {
            update { it.copy(override = AppealView.SUBMIT, version = it.version + 1).withoutDraft() }
        }
    }

    /** 结果页按钮：go_wallet / start / view_messages / contact_cs。 */
    fun action(
        raw: String,
        version: Long,
    ) {
        if (!alive() || mutable.value.version != version) return
        when (raw) {
            "go_wallet" -> deps.env.open(WALLET)
            "start" -> deps.env.open(HOME)
            "view_messages" -> deps.env.open(MESSAGES)
            "contact_cs" -> deps.env.customerService(ROUTE)
        }
    }

    fun contactCs() {
        if (alive()) deps.env.customerService(ROUTE)
    }

    fun askLogout() {
        if (alive()) update { it.copy(logoutDialog = ++dialogIds) }
    }

    /** 【取消】、系统返回（同一编号才生效，R1-02）。 */
    fun cancelLogout(dialog: Long) {
        if (mutable.value.logoutDialog == dialog) update { it.copy(logoutDialog = null) }
    }

    /** 【退出登录】确认（确认框生成时的编号）：只认正显示的这一个，用过即作废；再核对身份与页面（R1-02）。 */
    fun confirmLogout(dialog: Long) {
        if (mutable.value.logoutDialog != dialog) return
        update { it.copy(logoutDialog = null) }
        if (alive()) deps.env.logout(identity) { !left }
    }

    /** 出栈、换代：作废读请求，清空输入与进度（申诉草稿不残留）。 */
    fun leave() {
        if (left) return
        left = true
        invalidateReads()
        mutable.value = AppealState()
    }

    /** 推进读取世代并取消在途读取：之前发起的读取（含已交给传输层的）结果一律不再结算。 */
    private fun invalidateReads() {
        seq += 1
        cancelAll()
    }

    private fun cancelAll() {
        val cancelled = owners.toList()
        owners.clear()
        cancelled.forEach(deps.api::cancelOwned)
    }

    private inline fun update(change: (AppealState) -> AppealState) {
        mutable.value = change(mutable.value)
    }

    companion object {
        const val ROUTE = "Appeal"
        const val GET_ME = "getMe"
        const val LIST_APPEALS = "listAppeals"
        const val SUBMIT = "submitAppeal"
        const val WALLET = "Wallet"
        const val HOME = "Home"
        const val MESSAGES = "Messages"
        const val RATE_KEY = "error.42901"
        private const val APPEALING = "appealing"
        private const val DEFAULT_DISABLE = 5_000L
        private val RESULTS = setOf(AppealView.RESULT_UPHELD, AppealView.RESULT_LIFTED)
    }
}

/** 找最近一条账户申诉的结果：都为空 = 读完了、确实没有；[capped] = 翻到页数上限仍没找到（同时给 [failure]）。 */
internal class AccountAppealLookup(
    val latest: JsonObject? = null,
    val failure: MeLoadFailure? = null,
    val capped: Boolean = false,
)

/**
 * 最近一条账户申诉（账号状态页与申诉页共用）：listAppeals 里账户与订单混排、新的在前，按游标往后读，找到就停。每一页各取发送前闸门，响应到达先处理它自己的限流与强更；
 * 页面已作废（[current]）时为 null，什么都不改；页面还在、结果却被静默作废的，按没读完处理，能重试。
 */
@Suppress("LongParameterList", "ReturnCount") // 归属与编号由各页面的执行器给；失败、找到、没有下一页、作废各一个出口
internal suspend fun findAccountAppeal(
    deps: MeDeps,
    identity: MeIdentity,
    own: (() -> Boolean) -> CallOwnership,
    release: (CallOwnership) -> Unit,
    current: () -> Boolean,
    nextId: () -> Long,
): AccountAppealLookup? {
    val gate = deps.gates.read
    var cursor: String? = null
    repeat(AppealView.MAX_PAGES) {
        val probe = gate.probe()
        val owner = own(probe::allowed)
        val query = cursor?.let { "cursor=${percentEncode(it)}" }
        val call = ApiCall(AppealController.LIST_APPEALS, query = query, ownership = owner, expectedAccount = identity.account)
        val result = deps.api.send(call)
        release(owner)
        if (!current()) return null
        val page =
            (result as? ApiResult.Success)?.let { OrderAppeal.page(it.data) }
                ?: return AccountAppealLookup(
                    failure =
                        MeReadFailure.load(result, probe, gate, deps.env, nextId)
                            ?: MeErrors.loadFailure(MeNotice(MeNotice.UNFINISHED_KEY, nextId())),
                )
        AppealView.latestAccount(page.items)?.let { return AccountAppealLookup(latest = it) }
        cursor = page.nextCursor ?: return AccountAppealLookup()
    }
    return AccountAppealLookup(failure = MeErrors.loadFailure(MeNotice(MeNotice.UNFINISHED_KEY, nextId())), capped = true)
}

class AppealConfig(
    val deps: MeDeps,
    val onBack: () -> Unit,
    val bindLeave: (() -> Unit) -> Unit = {},
    /** 路由参数 order_id：有就是这笔订单的申诉（[OrderAppealScreen]），没有是账户申诉。 */
    val orderId: String? = null,
    /** 订单的状态与原因文案（入参是 getOrder 的 data；App 层按订单页同一套给）。 */
    val orderLabels: (JsonObject) -> OrderAppealLabels = { OrderAppealLabels() },
)

/**
 * 账户申诉（设计稿 Appeal、AppealFrozen、AppealProgress、AppealProgressFrozen、AppealResultLifted(Frozen)、AppealResultUpheld(Frozen)）：同一页按 G15 切版式。
 * 时间线与处理时间用 BR-TEXT-11「YYYY-MM-DD HH:mm」（H11）；不显示任何处理时限。
 */
@Suppress("LongMethod")
@Composable
fun AppealScreen(config: AppealConfig) {
    if (config.orderId != null) {
        OrderAppealScreen(config, config.orderId)
        return
    }
    val deps = config.deps
    val identity by deps.env.identityFlow.collectAsStateWithLifecycle()
    // 执行器保存在回退栈条目的 ViewModel（R1-08）：配置重建不清申诉输入；出栈、换身份才作废
    val controller = rememberPageController(AppealController.ROUTE, identity, { AppealController(deps, identity) }) { it.leave() }
    DisposableEffect(controller) {
        config.bindLeave(controller::leave)
        onDispose { }
    }
    OnResumed(controller) { controller.load() }
    val state by controller.state.collectAsStateWithLifecycle()
    val readBlocked by deps.gates.read.blocked
        .collectAsStateWithLifecycle()
    val submitBlocked by deps.gates.appeal.blocked
        .collectAsStateWithLifecycle()
    val usedUp by deps.gates.appealUsedUp.entry
        .collectAsStateWithLifecycle()
    val texts = deps.texts
    // 次数已用完的提示；另一页或晚到的答复也会改它，本页跟着收起入口
    val closed = usedUp?.takeIf { it.identity == identity }?.notice
    val canSubmit = controller.canSubmit()
    val layout = controller.layout()
    val content = state.phase == AppealState.CONTENT
    val skeleton = rememberSkeletonVisible(state.phase == AppealState.LOADING)
    MeSubPage(
        tag = MeTags.APPEAL_PAGE,
        // G-R12：提交版式「申诉」，处理中 / 结果版式都是「申诉进度」（键已有）；返回在所有版式保留
        title = texts.text(if (content && layout != AppealView.SUBMIT) "appeal.progress.title" else "appeal.title"),
        texts = texts,
        onBack = config.onBack,
        // R11：上 8、左右 16、底 16
        contentPadding = SETTINGS_CONTENT_PADDING,
        // R15 / R27：【提交申诉】与维持结果的【再次申诉】+ 出口行在白底固定栏（键盘弹起贴在键盘上，G-R22）
        bottomSurface = true,
        bottom =
            if (skeleton) {
                null
            } else if (layout == AppealView.SUBMIT && canSubmit) {
                {
                    val version = state.version
                    CouliButton(
                        text = texts.text("appeal.submit"),
                        onClick = { controller.submit(version) },
                        enabled = AppealForm.body(state.input) != null && !submitBlocked && !state.checking,
                        loading = state.submitting,
                        modifier = Modifier.fillMaxWidth().testTag(MeTags.APPEAL_SUBMIT),
                    )
                }
            } else if (content && layout == AppealView.RESULT_UPHELD) {
                { AppealUpheldBar(texts, controller, state, canSubmit) }
            } else if (content && layout == AppealView.RESULT_LIFTED && canSubmit) {
                // 上一次处罚的申诉已通过，现在是新的处罚：可以重新提交
                { AgainButton(texts.text("appeal.submit_entry"), controller, state) }
            } else {
                null
            },
    ) {
        when {
            skeleton -> {
                NoticeCardSkeleton(texts.text(LOADING_KEY), MeTags.APPEAL_LOADING)
            }

            content && layout == AppealView.SUBMIT -> {
                AppealSubmitBody(deps, controller, state, canSubmit, closed)
            }

            content && layout == AppealView.PROGRESS -> {
                AppealProgressBody(deps, controller)
            }

            content -> {
                AppealResultBody(deps, controller, state, layout, canSubmit, closed)
            }

            state.phase == AppealState.ERROR -> {
                MeLoadError(state.loadError, texts, MeTags.APPEAL_LOAD_ERROR, enabled = !readBlocked) { controller.load() }
            }

            else -> {
                Box(Modifier.testTag(MeTags.APPEAL_LOADING))
            }
        }
    }
    val dialog = state.logoutDialog
    if (dialog != null) {
        // 回调捕获这一个确认框的编号（R1-02）
        CouliDialog(
            title = texts.text("settings.logout.confirm"),
            confirmText = texts.text("settings.logout.confirm_ok"),
            onConfirm = { controller.confirmLogout(dialog) },
            dismissText = texts.text("settings.logout.confirm_cancel"),
            onDismissRequest = { controller.cancelLogout(dialog) },
            dismissOnClickOutside = false,
            confirmTag = MeTags.APPEAL_LOGOUT_DIALOG,
            titleAlign = TextAlign.Center,
            scrim = CouliColors.overlayScrim,
        )
    }
}

/** 结果页再次提交的次按钮（白底固定栏里）。 */
@Composable
private fun AgainButton(
    text: String,
    controller: AppealController,
    state: AppealState,
) {
    val version = state.version
    CouliButton(
        text = text,
        onClick = { controller.again(version) },
        variant = CouliButtonVariant.SECONDARY,
        modifier = Modifier.fillMaxWidth().testTag(MeTags.APPEAL_AGAIN),
    )
}

/**
 * 维持结果的白底固定栏（R27）：次按钮【再次申诉】（不能再申诉时没有）+ 出口行（客服 | 注销 | 退出；冻结组与已恢复正常的只有客服，原处罚不明的没有注销）。
 * 回调与去向不变：again(version) / contactCs / askLogout / DeleteAccountLink。
 */
@Composable
private fun AppealUpheldBar(
    texts: MeTexts,
    controller: AppealController,
    state: AppealState,
    canSubmit: Boolean,
) {
    val penalty = controller.penalty()
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        if (canSubmit) AgainButton(texts.text("appeal.again"), controller, state)
        RiskExitRow {
            LinkText(
                texts.text("appeal.contact_cs"),
                MeTags.APPEAL_CS,
                CouliTypography.footnote,
                CouliColors.textLink,
                controller::contactCs,
            )
            if (offersExits(controller)) {
                // 「| 注销账号」「| 退出登录」各自成组（折行时分隔符随链接换行，F-AND-75 ②）
                if (penalty == RiskPenalty.BANNED && deletionAvailable()) {
                    ExitLinkGroup {
                        DeleteAccountLink(
                            AccountTags.APPEAL_DELETE,
                            linkStyle = CouliTypography.footnote,
                            linkColor = CouliColors.textLink,
                            separatorColor = CouliColors.borderSubtle,
                            separatorSilent = true,
                        )
                    }
                }
                ExitLinkGroup {
                    ExitSeparator()
                    LinkText(
                        texts.text("risk.logout"),
                        MeTags.APPEAL_LOGOUT,
                        CouliTypography.footnote,
                        CouliColors.textLink,
                        controller::askLogout,
                    )
                }
            }
        }
    }
}

/** 注销、退出登录与提到它们的那一句：只给现在仍受限、又不是冻结的人。 */
private fun offersExits(controller: AppealController): Boolean =
    controller.penalty() != RiskPenalty.FROZEN && AppealCopy.restricted(controller.riskState())

/** 本次 getMe 的原因键（表外类别与 null 为 null，不显示原始编码）。 */
private fun riskReasonKey(state: AppealState): String? =
    RiskReasonText.key((state.risk?.get("reason_category") as? JsonPrimitive)?.takeIf { it.isString }?.content)

/** 本次 getMe 的 frozen_until（只取服务端字段，不推算）。 */
private fun frozenUntil(state: AppealState) =
    (state.risk?.get("frozen_until") as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(MeJson::instant)

/** 当前状态胶囊（G-R11）：色调只按本次 risk.state——banned = error + 三角、frozen = warning + 三角、其余 = pending 无图标。 */
@Composable
private fun RiskStatePill(
    text: String,
    riskState: String?,
) {
    when (riskState) {
        "banned" -> StatusPill(text, PillTone.ERROR, CouliIcons.alert)
        "frozen" -> StatusPill(text, PillTone.WARNING, CouliIcons.alert)
        else -> StatusPill(text, PillTone.PENDING)
    }
}

/** 申诉对象（类型、当前状态、原因、预计恢复）：当前状态只按本次 risk.state。 */
@Composable
private fun TargetCard(
    deps: MeDeps,
    controller: AppealController,
    state: AppealState,
) {
    val texts = deps.texts
    val rows = mutableListOf<@Composable () -> Unit>()
    rows += { InlineRow(texts.text("appeal.type"), texts.text("appeal.type.account")) }
    AppealCopy.currentStateKey(controller.riskState())?.let { key ->
        val text = texts.text(key)
        rows += { InlineRow(texts.text("appeal.current_state"), text) { RiskStatePill(text, controller.riskState()) } }
    }
    riskReasonKey(state)?.let { key -> rows += { InlineRow(texts.text("appeal.reason"), texts.text(key)) } }
    val until = frozenUntil(state)
    if (until != null && controller.riskState() == "frozen") {
        rows += { InlineRow(texts.text("appeal.frozen_until"), CouliFormat.timeListFuture(until, deps.clock())) }
    }
    AppealInfoCard(texts.text("appeal.target")) { rows.forEach { it() } }
}

/** 提交版式。不能提交时没有表单，只留申诉对象（含当前状态）与次数已用完的提示。 */
@Composable
private fun AppealSubmitBody(
    deps: MeDeps,
    controller: AppealController,
    state: AppealState,
    canSubmit: Boolean,
    closed: MeNotice?,
) {
    val texts = deps.texts
    TargetCard(deps, controller, state)
    if (!canSubmit) {
        ClosedNotice(texts, closed)
        return
    }
    val error = state.error?.message(texts)
    val errorFocus = remember { FocusRequester() }
    AppealInfoCard(texts.text("appeal.content_label")) {
        // R13 / G-R14：组件库多行输入（占位草稿键、读屏名称「申诉说明」）；错误语义由组件 error 承担（与改前 semantics { error } 同条件），
        // 错误文字仍由下方 ErrorFocusText 显示（showErrorText = false 不重复）；最小高 160 用 leading 槽里 0 宽占位撑高（组件库不改）
        CouliTextField(
            value = state.input,
            onValueChange = controller::onInput,
            singleLine = false,
            placeholder = texts.text("appeal.placeholder"),
            accessibilityLabel = texts.text("appeal.content_label"),
            error = if (state.fieldError) error else null,
            showErrorText = false,
            leading = { Spacer(Modifier.height(APPEAL_INPUT_MIN_HEIGHT)) },
            modifier = Modifier.fillMaxWidth().testTag(MeTags.APPEAL_INPUT),
        )
        if (error != null) {
            // 提交失败 assertive 播报一次，焦点移到错误提示（真正可聚焦的目标，布局完成后移焦，R1-09；保留输入）
            ErrorFocusText(error, state.error?.id, errorFocus, MeTags.APPEAL_ERROR)
        }
    }
    NoteStrip(text = texts.text(AppealCopy.submitNote(controller.penalty())))
}

/** 次数已用完的提示（播报一次并移焦）。 */
@Composable
private fun ClosedNotice(
    texts: MeTexts,
    closed: MeNotice?,
) {
    val focus = remember { FocusRequester() }
    closed?.let { error ->
        AppealInfoCard(title = null) { ErrorFocusText(error.message(texts), error.id, focus, MeTags.APPEAL_ERROR) }
    }
}

/** 申诉内容卡（R18 / R26）：类型 + 说明原文；「原因」行不加（申诉记录不带原因，G-R11）。 */
@Composable
private fun AppealContentCard(
    texts: MeTexts,
    content: String,
) {
    AppealInfoCard(texts.text("appeal.content_section")) {
        InlineRow(texts.text("appeal.type"), texts.text("appeal.type.account"))
        InlineRow(texts.text("appeal.content"), content)
    }
}

@Composable
private fun AppealProgressBody(
    deps: MeDeps,
    controller: AppealController,
) {
    val texts = deps.texts
    val penalty = controller.penalty()
    // 原处罚不明时用封禁组的两句：只说在本页和「账号状态」页看结果，两种处罚都成立，不承诺站内信
    val frozen = penalty == RiskPenalty.FROZEN
    val latest = controller.latest()
    // R16：状态卡（胶囊 pending + 时钟 → 标题 22/600 → 说明 14）
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(MeTags.APPEAL_PROGRESS)
                .couliCard()
                .padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        StatusPill(texts.text("appeal.progress.badge"), PillTone.PENDING, CouliIcons.clock)
        Text(
            text = texts.text("appeal.progress.heading"),
            style = CouliTypography.title,
            color = CouliColors.textPrimary,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = texts.text(if (frozen) "appeal.progress.desc.frozen" else "appeal.progress.desc.banned"),
            style = CouliTypography.footnote,
            color = CouliColors.textSecondary,
        )
    }
    // R17：步骤内容与时间取值原样，步态由版式决定（已提交 ✓ / 处理中 当前 / 处理结果 未到）
    val created = (latest?.get("created_at") as? JsonPrimitive)?.content?.let(MeJson::instant)
    AppealTimeline(
        listOf(
            TimelineStep(texts.text("appeal.timeline.submitted"), created?.let(CouliFormat::timeMinute), StepState.DONE),
            TimelineStep(
                texts.text("appeal.timeline.processing"),
                AppealCopy.processingDesc(penalty, controller.riskState())?.let(texts::text),
                StepState.CURRENT,
            ),
            TimelineStep(
                texts.text("appeal.timeline.result"),
                texts.text(if (frozen) "appeal.timeline.result_pending.frozen" else "appeal.timeline.result_pending.banned"),
                StepState.PENDING,
            ),
        ),
    )
    (latest?.get("content") as? JsonPrimitive)?.content?.let { text -> AppealContentCard(texts, text) }
    // R19：底部句居中、14 次文字 + 链接 14/500 text.link（句子左侧补 8 与链接内边距对称，整句居中）
    RiskExitRow {
        Text(
            text = texts.text("appeal.footer"),
            style = CouliTypography.footnote,
            color = CouliColors.textSecondary,
            modifier = Modifier.padding(start = CouliSpacing.space2),
        )
        LinkText(
            texts.text("appeal.contact_cs"),
            MeTags.APPEAL_CS,
            CouliTextStyles.footnoteMedium,
            CouliColors.textLink,
            controller::contactCs,
        )
    }
}

@Suppress("LongMethod")
@Composable
private fun AppealResultBody(
    deps: MeDeps,
    controller: AppealController,
    state: AppealState,
    layout: String,
    canSubmit: Boolean,
    closed: MeNotice?,
) {
    val texts = deps.texts
    val penalty = controller.penalty()
    val risk = controller.riskState()
    val latest = controller.latest()
    val closedAt = (latest?.get("closed_at") as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(MeJson::instant)
    val version = state.version
    Column(
        modifier = Modifier.fillMaxWidth().testTag(MeTags.APPEAL_RESULT),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        ClosedNotice(texts, closed)
        if (layout == AppealView.RESULT_LIFTED) {
            // R20：头部图标块（success + 圆勾）；卡（结论胶囊 / 处理时间 / 账号状态，行键与条件原样）；提示条原样（G-R10）
            RiskHeader(
                icon = CouliIcons.check,
                title = texts.text(AppealCopy.liftedTitle(penalty, risk)),
                desc = texts.text(AppealCopy.liftedDesc(risk)),
                blockColor = CouliColors.statusSuccessBackground,
                iconTint = CouliColors.statusSuccessText,
            )
            val rows = mutableListOf<@Composable () -> Unit>()
            val passed = texts.text("appeal.passed")
            rows += { RiskInfoRow(texts.text("appeal.conclusion"), passed) { StatusPill(passed, PillTone.SUCCESS, CouliIcons.check) } }
            closedAt?.let { at -> rows += { RiskInfoRow(texts.text("appeal.closed_at"), CouliFormat.timeMinute(at)) } }
            AppealCopy.currentStateKey(risk)?.let { key -> rows += { RiskInfoRow(texts.text("appeal.account_state"), texts.text(key)) } }
            RiskInfoCard(rows)
            val notes = AppealCopy.liftedNotes(penalty, risk, state.taobaoInvalid)
            if (notes.isNotEmpty()) NoteStrip(text = notes.joinToString("", transform = texts::text))
            // G-R13：第一个动作是主按钮，其余是居中文字链接；去向与回调不变（同一个 action(raw, version)）
            AppealCopy.liftedActions(penalty, risk).forEachIndexed { index, raw ->
                val key =
                    when (raw) {
                        "go_wallet" -> "appeal.go_wallet"
                        "start" -> "appeal.start"
                        "view_messages" -> "appeal.view_messages"
                        else -> "appeal.contact_cs"
                    }
                val onAction = { controller.action(raw, version) }
                if (index == 0) {
                    CouliButton(
                        text = texts.text(key),
                        onClick = onAction,
                        variant = CouliButtonVariant.PRIMARY,
                        modifier = Modifier.fillMaxWidth().testTag(MeTags.APPEAL_ACTION_PREFIX + raw),
                    )
                } else {
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        LinkText(
                            texts.text(key),
                            MeTags.APPEAL_ACTION_PREFIX + raw,
                            CouliTypography.footnote,
                            CouliColors.textLink,
                            onAction,
                        )
                    }
                }
            }
        } else {
            // R22：状态卡（warning 胶囊 + 标题 + 说明 + 处理时间）
            Column(
                modifier = Modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space4),
                verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
            ) {
                StatusPill(texts.text("appeal.upheld.badge"), PillTone.WARNING, CouliIcons.alert)
                Text(
                    text = texts.text("appeal.upheld.title"),
                    style = CouliTypography.title,
                    color = CouliColors.textPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                Text(text = texts.text("appeal.upheld.desc"), style = CouliTypography.footnote, color = CouliColors.textSecondary)
                closedAt?.let { at -> InlineRow(texts.text("appeal.closed_at"), CouliFormat.timeMinute(at)) }
            }
            // R23：已提交 ✓（created_at，与处理中版式同取法）→ 处理中 ✓ → 处理结果 ⚠（600，说明「维持原处理结果 · 时间」）
            val created = (latest?.get("created_at") as? JsonPrimitive)?.content?.let(MeJson::instant)
            AppealTimeline(
                listOf(
                    TimelineStep(texts.text("appeal.timeline.submitted"), created?.let(CouliFormat::timeMinute), StepState.DONE),
                    TimelineStep(
                        texts.text("appeal.timeline.processing"),
                        AppealCopy.processingDesc(penalty, risk)?.let(texts::text),
                        StepState.DONE,
                    ),
                    TimelineStep(
                        texts.text("appeal.timeline.result"),
                        closedAt?.let { at -> texts.format("appeal.upheld.result_line", mapOf("time" to CouliFormat.timeMinute(at))) },
                        StepState.WARNING,
                    ),
                ),
            )
            CurrentStateCard(deps, state, penalty == RiskPenalty.FROZEN, risk)
            // R25：接下来可以（逐条成行；条目与显隐条件原样，冻结组那句按画板放首位）
            BulletCard(texts.text("appeal.next"), nextSteps(texts, controller, state, canSubmit, deletionAvailable()))
            (latest?.get("content") as? JsonPrimitive)?.content?.let { text -> AppealContentCard(texts, text) }
        }
    }
}

/** 当前账号状态卡（R24）：只读本次 getMe，与账号状态页同条件——状态胶囊、原因（有才显示）、限制期限（banned）/ 预计恢复（frozen 且有值）。 */
@Composable
private fun CurrentStateCard(
    deps: MeDeps,
    state: AppealState,
    frozen: Boolean,
    risk: String?,
) {
    val texts = deps.texts
    val rows = mutableListOf<@Composable () -> Unit>()
    AppealCopy.currentStateKey(risk)?.let { key ->
        val text = texts.text(key)
        rows += { InlineRow(texts.text("appeal.state"), text) { RiskStatePill(text, risk) } }
    }
    riskReasonKey(state)?.let { key -> rows += { InlineRow(texts.text("appeal.reason"), texts.text(key)) } }
    if (risk == "banned") rows += { InlineRow(texts.text("risk.limit"), texts.text("risk.limit.long")) }
    val until = frozenUntil(state)
    if (until != null && risk == "frozen") {
        rows += { InlineRow(texts.text("appeal.frozen_until"), CouliFormat.timeListFuture(until, deps.clock())) }
    }
    if (rows.isEmpty()) return
    AppealInfoCard(texts.text(if (frozen) "appeal.current_frozen_state" else "appeal.current_account_state")) { rows.forEach { it() } }
}

/** 「接下来可以」各条：能再申诉才提再次提交；提到注销 ⇔ 有注销入口（与 DeleteAccountLink 同判据，G-R17）。 */
private fun nextSteps(
    texts: MeTexts,
    controller: AppealController,
    state: AppealState,
    canSubmit: Boolean,
    withDeletion: Boolean,
): List<String> {
    val penalty = controller.penalty()
    val keys = mutableListOf<String>()
    if (AppealCopy.upheldFrozenNext(penalty, controller.riskState(), frozenUntil(state) != null)) keys += "appeal.next.frozen"
    if (canSubmit) keys += "appeal.next.again"
    keys += "appeal.next.cs"
    val deletion = withDeletion && penalty == RiskPenalty.BANNED
    if (offersExits(controller)) keys += if (deletion) "appeal.next.logout.with_deletion" else "appeal.result.next.leave_beta"
    return keys.map(texts::text)
}
