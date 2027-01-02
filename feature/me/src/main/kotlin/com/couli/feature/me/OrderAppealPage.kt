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
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextField
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.EmptyState
import com.couli.core.designsystem.couliCard
import com.couli.core.designsystem.rememberSkeletonVisible
import com.couli.core.me.AppealOutcome
import com.couli.core.me.AppealView
import com.couli.core.me.MeJson
import com.couli.core.me.MeTexts
import com.couli.core.me.OrderAppeal
import com.couli.core.me.OrderAppealTarget
import com.couli.core.me.WriteOutcome
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.LocalRejectReason
import com.couli.core.network.percentEncode
import com.couli.core.wallet.SendProbe
import com.couli.core.wallet.WalletError
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 订单页那一套文案里申诉页要用的几句（App 层给：本模块不依赖订单模块）。为空的不显示那一行。 */
data class OrderAppealLabels(
    val orderNo: String = "",
    val status: String = "",
    val reason: String = "",
    val statusIcon: OrderAppealStatusIcon = OrderAppealStatusIcon.INFO,
)

/** 「当前状态」胶囊的图标种类：由 App 层按订单页同一份状态映射给，本页只画。 */
enum class OrderAppealStatusIcon {
    CLOCK,
    INFO,
    WARNING,
    CHECK,
}

/** 订单申诉页的状态。 */
data class OrderAppealState(
    val phase: String = AppealState.LOADING,
    val target: OrderAppealTarget? = null,
    /** 这笔订单最新的一条申诉；没找到为 null。 */
    val appeal: JsonObject? = null,
    /** 订单标着申诉中，或刚提交成功：没有记录也按处理中显示，不放出提交表单。 */
    val pending: Boolean = false,
    /** 维持后点了【再次申诉】。 */
    val again: Boolean = false,
    /** 提交被拒且再点也不会成功（30418、30701）：本页不再给提交与再次申诉。 */
    val closed: Boolean = false,
    val input: String = "",
    val submitting: Boolean = false,
    val fieldError: Boolean = false,
    val error: MeNotice? = null,
    val loadError: MeLoadFailure? = null,
    /** 读取时订单就不存在或不是本人的（30701）：不给【重试】。 */
    val notFound: Boolean = false,
    val version: Long = 0,
) {
    val canResubmit: Boolean get() = !closed && OrderAppeal.canResubmit(appeal)

    val layout: String
        get() {
            val base = OrderAppeal.layout(appeal, pending)
            return if (base == AppealView.RESULT_UPHELD && again && canResubmit) AppealView.SUBMIT else base
        }

    /** 提交表单正显示着。 */
    val form: Boolean get() = phase == AppealState.CONTENT && layout == AppealView.SUBMIT && !closed
}

/**
 * 订单申诉执行器（Appeal 路由带 order_id；BR-ID-36）。身份在构造时固定，与账户申诉的 [AppealController] 各管各的：
 * - 读取 getOrder + listAppeals，不看 getMe 的风险状态（订单申诉与账户受限无关）；这笔订单的申诉可能在后面几页，任何一页失败都按整页加载失败，
 *   不能当成「没有申诉」把提交表单放出来；
 * - 提交、限流、强更与离开页面的处理同账户申诉：每次点击新的幂等键，结果未知不自动重发，离开页面不取消已发出的提交、也不再改页面。
 */
@Suppress("TooManyFunctions") // 页面每个入口一个函数
class OrderAppealController(
    private val deps: MeDeps,
    val identity: MeIdentity,
    val orderId: String,
) {
    private var left = false
    private var seq = 0L
    private var ids = 0L
    private val owners = mutableListOf<CallOwnership>()
    private val mutable = MutableStateFlow(OrderAppealState())
    val state: StateFlow<OrderAppealState> = mutable.asStateFlow()

    fun alive(): Boolean = !left && identity.current(deps.env)

    private fun current(request: Long): Boolean = alive() && seq == request

    // ---------------------------------------------------------------- 读取

    /** 进页、回前台、【重试】。 */
    fun load() {
        if (!alive() || !identity.member) return
        if (deps.gates.read.active) {
            loadFailed(MeErrors.loadFailure(MeNotice(AppealController.RATE_KEY, ++ids)))
            return
        }
        invalidateReads()
        val request = seq
        if (mutable.value.phase != AppealState.CONTENT) update { it.copy(phase = AppealState.LOADING, loadError = null, notFound = false) }
        deps.service.launch {
            val path = mapOf("order_id" to orderId)
            val target = read(request, ApiCall(GET_ORDER, pathParams = path)) { OrderAppeal.target(it, orderId) } ?: return@launch
            val found = find(request) ?: return@launch
            update {
                it.copy(
                    phase = AppealState.CONTENT,
                    target = target,
                    appeal = found.appeal,
                    pending = target.appealPending,
                    loadError = null,
                    notFound = false,
                    version = it.version + 1,
                )
            }
        }
    }

    /** 列表读完的结论（[appeal] 为 null = 翻到底或到上限都没找到）；读取失败时整个为 null。 */
    private class Found(
        val appeal: JsonObject?,
    )

    @Suppress("ReturnCount") // 失败、找到、没有下一页三个出口
    private suspend fun find(request: Long): Found? {
        var cursor: String? = null
        repeat(OrderAppeal.MAX_PAGES) {
            val query = cursor?.let { "cursor=${percentEncode(it)}" }
            val page = read(request, ApiCall(AppealController.LIST_APPEALS, query = query), OrderAppeal::page) ?: return null
            OrderAppeal.latest(page.items, orderId)?.let { return Found(it) }
            cursor = page.nextCursor ?: return Found(null)
        }
        return Found(null)
    }

    /** 发一个读请求；失败（含坏数据）时处理它自己的限流与强更、换成加载失败，返回 null。已作废的响应什么都不改。 */
    private suspend fun <T : Any> read(
        request: Long,
        call: ApiCall,
        parse: (JsonElement?) -> T?,
    ): T? {
        val gate = deps.gates.read
        val probe = gate.probe()
        val owner = CallOwnership(deps.api.epochs(), sendAllowed = probe::allowed) { current(request) }
        owners += owner
        val result = deps.api.send(call.copy(ownership = owner, expectedAccount = identity.account))
        owners -= owner
        if (!current(request)) return null
        val value = (result as? ApiResult.Success)?.let { parse(it.data) }
        if (value == null) {
            val notFound = MeErrors.of(result).kind == WalletError.NOT_FOUND
            // 页面还在、请求却被静默作废：按没读完处理，能重试
            val failure =
                MeReadFailure.load(result, probe, gate, deps.env) { ++ids }
                    ?: MeErrors.loadFailure(MeNotice(MeNotice.UNFINISHED_KEY, ++ids))
            loadFailed(failure, notFound)
        }
        return value
    }

    /** 读取失败：上一轮的结论不留着当最新的；写了一半的说明保留，重试成功后接着写。 */
    private fun loadFailed(
        failure: MeLoadFailure,
        notFound: Boolean = false,
    ) = update {
        it.copy(
            phase = AppealState.ERROR,
            target = null,
            appeal = null,
            pending = false,
            loadError = failure,
            notFound = notFound,
            version = it.version + 1,
        )
    }

    // ---------------------------------------------------------------- 提交

    fun onInput(text: String) {
        if (alive() && mutable.value.form) update { it.copy(input = text, fieldError = false, error = null) }
    }

    /** 【提交申诉】（渲染时的版本）。 */
    @Suppress("ReturnCount") // 状态不符、限流、说明为空逐项
    fun submit(version: Long): Boolean {
        val s = shown(version)?.takeIf { it.form && !it.submitting } ?: return false
        val gate = deps.gates.appeal
        if (gate.active) {
            update { it.copy(error = MeNotice(AppealController.RATE_KEY, ++ids)) }
            return false
        }
        val body = OrderAppeal.body(orderId, s.input) ?: return false
        val probe = gate.probe()
        val call =
            ApiCall(
                AppealController.SUBMIT,
                body = body.toString(),
                // 每次点击新的键；同一次点击的传输重试由网络层沿用原键
                idempotencyKey = deps.newKey(),
                // 归属不看页面在不在：离开页面不取消已发出的提交
                ownership = CallOwnership(deps.api.epochs(), sendAllowed = probe::allowed) { identity.current(deps.env) },
                expectedAccount = identity.account,
            )
        update { it.copy(submitting = true, error = null, fieldError = false) }
        deps.service.launch {
            val result = deps.api.send(call)
            if (!identity.current(deps.env)) return@launch
            val outcome = outcomeOf(result, probe)
            if (!left) settle(outcome, result)
        }
        return true
    }

    /** 结果的结论，并处理它自己的限流与强更（离开页面后也照做）；写出前就被作废的为 null。 */
    private fun outcomeOf(
        result: ApiResult,
        probe: SendProbe,
    ): WriteOutcome? {
        if (result is ApiResult.LocalReject && result.reason == LocalRejectReason.CALL_CANCELLED) {
            return if (probe.rejected) WriteOutcome(WriteOutcome.RETRY_AFTER, AppealController.RATE_KEY) else null
        }
        val outcome = AppealOutcome.model(MeResultInput.of(result))
        if (outcome.actionRaw == WriteOutcome.RETRY_AFTER) deps.gates.appeal.start(outcome.disableMs ?: DEFAULT_DISABLE)
        if (outcome.actionRaw == WriteOutcome.FORCE_UPDATE) deps.env.forceUpdate()
        return outcome
    }

    /** 页面仍有效、渲染时的版本仍是当前，才给出状态（旧画面上的回调不执行）。 */
    private fun shown(version: Long): OrderAppealState? = mutable.value.takeIf { alive() && it.version == version }

    private fun settle(
        outcome: WriteOutcome?,
        result: ApiResult,
    ) {
        update { it.copy(submitting = false) }
        val failure = result as? ApiResult.Failure
        when (outcome?.actionRaw) {
            null, WriteOutcome.FORCE_UPDATE, WriteOutcome.RISK_NOTICE -> {
                Unit
            }

            WriteOutcome.PROGRESS -> {
                submitted((result as? ApiResult.Success)?.data)
            }

            else -> {
                val closes = OrderAppeal.closes(failure?.code)
                val trace = outcome.actionRaw == WriteOutcome.ERROR_TRACE6
                update {
                    it.copy(
                        error = MeNotice(outcome.textKey.orEmpty(), ++ids, failure?.traceId, showTrace6 = trace, serverMsg = failure?.msg),
                        fieldError = outcome.actionRaw == WriteOutcome.FIELD_ERROR,
                        closed = it.closed || closes,
                        input = if (closes) "" else it.input,
                    )
                }
            }
        }
    }

    /** 提交成功（处理中再次提交时服务端返回原来那条，同样进处理中）。 */
    private fun submitted(data: JsonElement?) {
        // 提交之前发起的读取作废：晚到的旧列表不能把页面退回提交表单
        invalidateReads()
        // 回包读不出时记录留空，按处理中显示；旧的「维持」不留着
        val appeal = MeJson.appeal(data)?.let { OrderAppeal.latest(listOf(it), orderId) }
        update {
            it.copy(
                phase = AppealState.CONTENT,
                appeal = appeal,
                pending = true,
                again = false,
                input = "",
                loadError = null,
                notFound = false,
                version = it.version + 1,
            )
        }
    }

    /** 【再次申诉】：回到提交表单。 */
    fun again(version: Long) {
        val s = shown(version) ?: return
        if (s.layout == AppealView.RESULT_UPHELD && s.canResubmit) {
            update { it.copy(again = true, input = "", error = null, version = it.version + 1) }
        }
    }

    fun contactCs() {
        if (alive()) deps.env.customerService(AppealController.ROUTE)
    }

    // ---------------------------------------------------------------- 离开

    /** 出栈、换账号、会话失效：作废读取，清空草稿与订单信息。 */
    fun leave() {
        if (left) return
        left = true
        invalidateReads()
        mutable.value = OrderAppealState()
    }

    private fun invalidateReads() {
        seq += 1
        val cancelled = owners.toList()
        owners.clear()
        cancelled.forEach(deps.api::cancelOwned)
    }

    private inline fun update(change: (OrderAppealState) -> OrderAppealState) {
        mutable.value = change(mutable.value)
    }

    companion object {
        const val GET_ORDER = "getOrder"
        private const val DEFAULT_DISABLE = 5_000L
    }
}

/**
 * 订单申诉（设计稿 AppealOrder、AppealProgressOrder-v2；design/specs/app-appeal-order.md）：提交、处理中、结果同一页切换。
 * 只影响这一笔订单，所以不出账户申诉的去钱包、开始使用、注销、退出；不显示处理时限（BR-TEXT-23 细则）。
 */
@Composable
internal fun OrderAppealScreen(
    config: AppealConfig,
    orderId: String,
) {
    val deps = config.deps
    val identity by deps.env.identityFlow.collectAsStateWithLifecycle()
    // 键带订单号：两笔订单不共用执行器（草稿、结论不串）
    val key = "${AppealController.ROUTE}_$orderId"
    val controller = rememberPageController(key, identity, { OrderAppealController(deps, identity, orderId) }) { it.leave() }
    DisposableEffect(controller) {
        config.bindLeave(controller::leave)
        onDispose { }
    }
    OnResumed(controller) { controller.load() }
    val state by controller.state.collectAsStateWithLifecycle()
    val submitBlocked by deps.gates.appeal.blocked
        .collectAsStateWithLifecycle()
    val texts = deps.texts
    val content = state.phase == AppealState.CONTENT
    val skeleton = rememberSkeletonVisible(state.phase == AppealState.LOADING)
    val labels = state.target?.let { config.orderLabels(it.raw) } ?: OrderAppealLabels()
    MeSubPage(
        tag = MeTags.APPEAL_PAGE,
        title = texts.text(if (content && state.layout != AppealView.SUBMIT) "appeal.progress.title" else "appeal.title"),
        texts = texts,
        onBack = config.onBack,
        contentPadding = SETTINGS_CONTENT_PADDING,
        bottomSurface = true,
        bottom = if (skeleton) null else bottomBar(texts, controller, state, submitBlocked),
    ) {
        when {
            skeleton -> NoticeCardSkeleton(texts.text(LOADING_KEY), MeTags.APPEAL_LOADING)
            !content -> WaitingOrError(deps, controller, state)
            state.layout == AppealView.SUBMIT -> SubmitBody(texts, controller, state, labels)
            state.layout == AppealView.PROGRESS -> ProgressBody(texts, controller, state, labels)
            else -> ResultBody(texts, controller, state, labels)
        }
    }
}

/** 底部固定栏：提交表单的【提交申诉】、维持结果的【再次申诉】（服务端说还能申诉才有）；其余没有。 */
private fun bottomBar(
    texts: MeTexts,
    controller: OrderAppealController,
    state: OrderAppealState,
    submitBlocked: Boolean,
): (@Composable () -> Unit)? {
    // 渲染时的版本（普通值）：回调只拿它比较
    val version = state.version
    return when {
        state.form -> {
            {
                CouliButton(
                    text = texts.text("appeal.form.submit"),
                    onClick = { controller.submit(version) },
                    enabled = state.input.isNotBlank() && !submitBlocked,
                    loading = state.submitting,
                    modifier = Modifier.fillMaxWidth().testTag(MeTags.APPEAL_SUBMIT),
                )
            }
        }

        state.phase == AppealState.CONTENT && state.layout == AppealView.RESULT_UPHELD && state.canResubmit -> {
            {
                CouliButton(
                    text = texts.text("appeal.resubmit"),
                    onClick = { controller.again(version) },
                    variant = CouliButtonVariant.SECONDARY,
                    modifier = Modifier.fillMaxWidth().testTag(MeTags.APPEAL_AGAIN),
                )
            }
        }

        else -> {
            null
        }
    }
}

/** 刚开始等先留空（够久了才出骨架）；没读到按原因说（BR-TEXT-14 表 C）。 */
@Composable
private fun WaitingOrError(
    deps: MeDeps,
    controller: OrderAppealController,
    state: OrderAppealState,
) {
    val texts = deps.texts
    val readBlocked by deps.gates.read.blocked
        .collectAsStateWithLifecycle()
    when {
        state.phase != AppealState.ERROR -> {
            Box(Modifier.testTag(MeTags.APPEAL_LOADING))
        }

        state.notFound -> {
            Box(modifier = Modifier.fillMaxWidth().testTag(MeTags.APPEAL_LOAD_ERROR)) {
                val message = state.loadError?.notice?.message(texts)
                EmptyState(title = message.orEmpty(), icon = CouliIcons.orders)
            }
        }

        else -> {
            MeLoadError(state.loadError, texts, MeTags.APPEAL_LOAD_ERROR, enabled = !readBlocked) { controller.load() }
        }
    }
}

/** 类型、订单号两行（申诉对象卡与申诉内容卡都有）。 */
@Composable
private fun OrderRows(
    texts: MeTexts,
    state: OrderAppealState,
    labels: OrderAppealLabels,
) {
    InlineRow(texts.text("appeal.form.type"), texts.text("appeal.form.type.order"))
    state.target?.let { InlineRow(labels.orderNo, it.orderNo) }
}

@Composable
private fun ReasonRow(
    texts: MeTexts,
    labels: OrderAppealLabels,
) {
    if (labels.reason.isNotEmpty()) InlineRow(texts.text("appeal.reason"), labels.reason)
}

private fun statusIcon(kind: OrderAppealStatusIcon): ImageVector =
    when (kind) {
        OrderAppealStatusIcon.CLOCK -> CouliIcons.clock
        OrderAppealStatusIcon.INFO -> CouliIcons.info
        OrderAppealStatusIcon.WARNING -> CouliIcons.alert
        OrderAppealStatusIcon.CHECK -> CouliIcons.check
    }

@Composable
private fun SubmitBody(
    texts: MeTexts,
    controller: OrderAppealController,
    state: OrderAppealState,
    labels: OrderAppealLabels,
) {
    AppealInfoCard(texts.text("appeal.form.target")) {
        OrderRows(texts, state, labels)
        if (labels.status.isNotEmpty()) {
            InlineRow(texts.text("appeal.form.current_status"), labels.status) {
                StatusPill(labels.status, PillTone.PENDING, statusIcon(labels.statusIcon))
            }
        }
        ReasonRow(texts, labels)
    }
    if (state.closed) {
        AppealInfoCard(title = null) { ErrorLine(texts, state) }
        return
    }
    val note = texts.text("appeal.form.note_title")
    AppealInfoCard(note) {
        CouliTextField(
            value = state.input,
            onValueChange = controller::onInput,
            singleLine = false,
            placeholder = texts.text("appeal.placeholder"),
            accessibilityLabel = note,
            // 20001 关联到输入框；可见的那句在下面，不重复显示
            error = if (state.fieldError) state.error?.message(texts) else null,
            showErrorText = false,
            leading = { Spacer(Modifier.height(APPEAL_INPUT_MIN_HEIGHT)) },
            modifier = Modifier.fillMaxWidth().testTag(MeTags.APPEAL_INPUT),
        )
        ErrorLine(texts, state)
    }
    NoteStrip(text = texts.text("appeal.form.desc.order"))
}

/** 提交失败的一句（播报一次并移焦）。 */
@Composable
private fun ErrorLine(
    texts: MeTexts,
    state: OrderAppealState,
) {
    val focus = remember { FocusRequester() }
    state.error?.let { ErrorFocusText(it.message(texts), it.id, focus, MeTags.APPEAL_ERROR) }
}

@Composable
private fun ProgressBody(
    texts: MeTexts,
    controller: OrderAppealController,
    state: OrderAppealState,
    labels: OrderAppealLabels,
) {
    StatusCard(
        tag = MeTags.APPEAL_PROGRESS,
        title = texts.text("appeal.progress.processing"),
        pill = { StatusPill(texts.text("appeal.progress.step.processing"), PillTone.PENDING, CouliIcons.clock) },
    ) {
        Text(
            text = texts.text("appeal.progress.desc.order"),
            style = CouliTypography.footnote,
            color = CouliColors.textSecondary,
        )
    }
    Timeline(texts, state, StepState.CURRENT, texts.text("appeal.progress.result_pending.order"), StepState.PENDING)
    ContentCard(texts, state, labels)
    RiskExitRow {
        Text(
            text = texts.text("appeal.progress.no_repeat"),
            style = CouliTypography.footnote,
            color = CouliColors.textSecondary,
            modifier = Modifier.padding(start = CouliSpacing.space2),
        )
        ContactLink(texts, controller)
    }
}

@Composable
private fun ResultBody(
    texts: MeTexts,
    controller: OrderAppealController,
    state: OrderAppealState,
    labels: OrderAppealLabels,
) {
    val upheld = state.layout == AppealView.RESULT_UPHELD
    val handledAt = timeOf(state.appeal, "closed_at")
    StatusCard(
        tag = MeTags.APPEAL_RESULT,
        title = texts.text(if (upheld) "appeal.result.upheld" else "appeal.result.passed"),
        pill = {
            val handled = texts.text("appeal.result.handled")
            if (upheld) StatusPill(handled, PillTone.WARNING, CouliIcons.alert) else StatusPill(handled, PillTone.SUCCESS, CouliIcons.check)
        },
    ) {
        handledAt?.let { InlineRow(texts.text("appeal.result.handled_at"), it) }
        // 再次申诉被拒、收起表单之后回到这里，说明为什么不能再提交
        if (upheld && state.closed) ErrorLine(texts, state)
    }
    Timeline(texts, state, StepState.DONE, handledAt, if (upheld) StepState.WARNING else StepState.DONE)
    ContentCard(texts, state, labels)
    if (upheld) {
        val next = listOfNotNull("appeal.result.next.resubmit".takeIf { state.canResubmit }, "appeal.result.next.ask_cs")
        BulletCard(texts.text("appeal.result.next.title"), next.map(texts::text))
    }
    RiskExitRow { ContactLink(texts, controller) }
}

/** 状态卡：胶囊、标题与下面的说明。 */
@Composable
private fun StatusCard(
    tag: String,
    title: String,
    pill: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(tag)
                .couliCard()
                .padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        pill()
        Text(
            text = title,
            style = CouliTypography.title,
            color = CouliColors.textPrimary,
            modifier = Modifier.semantics { heading() },
        )
        content()
    }
}

/** 已提交 → 处理中 → 处理结果；提交时间读不到时只留步骤名，不推算。 */
@Composable
private fun Timeline(
    texts: MeTexts,
    state: OrderAppealState,
    processing: StepState,
    resultDesc: String?,
    result: StepState,
) {
    AppealTimeline(
        listOf(
            TimelineStep(texts.text("appeal.progress.step.submitted"), timeOf(state.appeal, "created_at"), StepState.DONE),
            TimelineStep(texts.text("appeal.progress.step.processing"), texts.text("appeal.progress.scope.order"), processing),
            TimelineStep(texts.text("appeal.progress.step.result"), resultDesc, result),
        ),
    )
}

@Composable
private fun ContentCard(
    texts: MeTexts,
    state: OrderAppealState,
    labels: OrderAppealLabels,
) {
    AppealInfoCard(texts.text("appeal.progress.content_title")) {
        OrderRows(texts, state, labels)
        ReasonRow(texts, labels)
        textOf(state.appeal, "content")?.let { InlineRow(texts.text("appeal.content"), it) }
    }
}

@Composable
private fun ContactLink(
    texts: MeTexts,
    controller: OrderAppealController,
) = LinkText(
    texts.text("appeal.contact_cs"),
    MeTags.APPEAL_CS,
    CouliTextStyles.footnoteMedium,
    CouliColors.textLink,
    controller::contactCs,
)

private fun textOf(
    appeal: JsonObject?,
    key: String,
): String? = (appeal?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun timeOf(
    appeal: JsonObject?,
    key: String,
): String? = textOf(appeal, key)?.let(MeJson::instant)?.let(CouliFormat::timeMinute)
