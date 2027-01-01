@file:Suppress("MatchingDeclarationName") // ViewModel 与页面放在一起

package com.couli.feature.wallet

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliDivider
import com.couli.core.designsystem.CouliRadio
import com.couli.core.designsystem.CouliRadioGroup
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.KeyValueRow
import com.couli.core.designsystem.PriceTerms
import com.couli.core.designsystem.Skeleton
import com.couli.core.designsystem.WholeNumberText
import com.couli.core.designsystem.couliCard
import com.couli.core.designsystem.couliFocusTarget
import com.couli.core.wallet.PayoutAccountDisplay
import com.couli.core.wallet.PayoutAccountForm
import com.couli.core.wallet.WalletJson
import com.couli.core.wallet.WalletTexts
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class PayoutAccountViewModel(
    config: WalletPageConfig,
) : ViewModel() {
    val resume = ResumeTracker()

    val controller = PayoutAccountController(config.deps, viewModelScope, config.entryId)

    init {
        config.hooks.bindLeave(controller::leave)
        config.hooks.bindSession(controller::onSessionChanged)
        // 统一的页面恢复入口（FU-AND-0717 第 3 轮，R2-04）
        config.hooks.bindIdentity(controller::onIdentity)
        controller.start()
    }

    override fun onCleared() {
        controller.leave()
        super.onCleared()
    }
}

/**
 * 收款账号（PayoutAccount 路由，不接受参数；设计稿 PayoutAccount、PayoutAccountBank、PayoutAccountBound、PayoutAccountBoundBank、PayoutAccountBlocked、
 * PayoutAccountPending*、改进稿 cashForm.payee）：待确认卡 → 已绑定（方式与脱敏账号、收款人、本月还能变更 n 次；卡外【更换收款账号】）或表单（支付宝 / 本人借记卡单选、
 * 字段与提示）→ 底部【保存】（随键盘上移）。不显示微信零钱（排除）。
 */
@Suppress("CyclomaticComplexMethod", "ComplexCondition") // 页面、面板、弹窗按状态逐项组合
@Composable
fun PayoutAccountScreen(config: WalletPageConfig) {
    val model: PayoutAccountViewModel = viewModel { PayoutAccountViewModel(config) }
    val controller = model.controller
    val state = controller.state.liveValue()
    // 渲染时取出的普通快照（APP-09 共性第 63 条）：保存、放弃确认等回调只捕获它与其中的表单身份，回调执行时不读委托 State
    val flow =
        controller.flow.state
            .collectAsStateWithLifecycle()
            .value
    val formOwner = flow.owner
    val stepUp =
        controller.flow.stepUp.state
            .collectAsStateWithLifecycle()
            .value
    val blocked =
        config.deps.gates.payout.blocked
            .collectAsStateWithLifecycle()
            .value
    val readBlocked =
        config.deps.gates.read.blocked
            .collectAsStateWithLifecycle()
            .value
    val smsBlocked =
        config.deps.gates.sms.blocked
            .collectAsStateWithLifecycle()
            .value
    val verifyBlocked =
        config.deps.gates.verify.blocked
            .collectAsStateWithLifecycle()
            .value
    val texts = config.deps.texts
    val saveFocus = remember { FocusRequester() }
    OnReturn(model.resume) { controller.onResume() }
    OnVisibility(controller::onVisibility)
    WalletPage(
        tag = WalletTags.PAYOUT_PAGE,
        title = texts.text("payout.title"),
        texts = texts,
        onBack = config.onBack,
        overlay = {
            flow.toast?.let {
                // W62：「已经处理完成」用次文字色信息图标（同提现页），其余提示不变
                WalletToast(it.message(texts), it.id, error = false, info = it.isCompletedNotice()) {
                    controller.flow.consumeToast(it.id)
                }
            }
        },
    ) {
        when (state.phase) {
            PayoutSnapshot.CONTENT -> {
                Column(
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            // W69：上 8、左右 16、下 16，块间 12
                            .padding(
                                start = CouliSpacing.space4,
                                top = CouliSpacing.space2,
                                end = CouliSpacing.space4,
                                bottom = CouliSpacing.space4,
                            ),
                    verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
                ) {
                    PayoutPending(controller, flow, texts, blocked)
                    state.loadError?.let {
                        RetryErrorBar(it, texts, WalletTags.PAYOUT_REFRESH_ERROR, retryEnabled = !readBlocked) { controller.retry() }
                    }
                    state.guideRoute?.let { route -> GuideEntry(route, texts, WalletTags.PAYOUT_GUIDE) { controller.openGuide() } }
                    val account = state.account
                    val boundShown = account != null && account.bound && (!state.editing || flow.pending != null)
                    // G-W13：表单在页上时，30307 / 30308 挪到姓名 / 账号字段下显示（只读错误键，不改分类），页顶不再重复
                    val placedField = flow.error?.takeIf { !boundShown }?.let { payoutErrorField(it.key, state.form.method) }
                    // W79 / W81：只按错误键换展示语气（30303 次数类 → 警告、40901 → 中性），分类、键、播报不变
                    PayoutFlowNotices(controller, flow, texts, error = flow.error?.takeIf { placedField == null })
                    if (account != null && boundShown) {
                        // 构建时捕获渲染版本与这张卡的账号身份（APP-09 共性第 4、25 条），回调不在点击时读最新状态
                        val shownVersion = state.version
                        BoundCard(account, texts)
                        if (account.known) {
                            ChangePayoutButton(
                                account,
                                texts,
                                enabled = flow.pending == null && state.loadError == null,
                            ) { controller.change(shownVersion, account) }
                        }
                        // W77：「不能解绑…」在卡外，INFO 提示条
                        InfoNote(texts.text("payout.bound_note"))
                    } else {
                        PayoutFormCard(controller, state, flow, texts, placedField)
                    }
                }
                if ((state.editing && flow.pending == null) || state.account?.bound != true) {
                    // W76：底栏无底色（透出页面画布色），仍随键盘上移
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                                .imePadding()
                                .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space3),
                    ) {
                        val saving = flow.phase == FlowState.SUBMITTING
                        CouliButton(
                            text = texts.text(if (saving) "payout.saving" else "payout.save"),
                            onClick = { controller.save(formOwner) }.tapped(WalletTags.PAYOUT_SAVE),
                            enabled = flow.canSubmit && !blocked,
                            loading = saving,
                            loadingDescription = texts.text("payout.saving"),
                            modifier = Modifier.fillMaxWidth().couliFocusTarget(saveFocus).testTag(WalletTags.PAYOUT_SAVE),
                        )
                    }
                }
            }

            PayoutSnapshot.ERROR -> {
                // 待确认卡独立于收款账号的读取状态（APP-09 共性第 2 条）；内容可能超过一屏，整块可滚动
                Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
                    Column(
                        modifier = Modifier.padding(CouliSpacing.space4),
                        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
                    ) {
                        PayoutPending(controller, flow, texts, blocked)
                        PayoutFlowNotices(controller, flow, texts)
                    }
                    LoadFailed(state.loadError, texts, WalletTags.PAYOUT_LOAD_ERROR, retryEnabled = !readBlocked) { controller.retry() }
                }
            }

            else -> {
                Column(
                    // 位置同已绑定态：上 8、左右 16、下 16，块间 12；内容可能超过一屏，整块可滚动
                    modifier =
                        Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .navigationBarsPadding()
                            .padding(
                                start = CouliSpacing.space4,
                                top = CouliSpacing.space2,
                                end = CouliSpacing.space4,
                                bottom = CouliSpacing.space4,
                            ),
                    verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
                ) {
                    PayoutPending(controller, flow, texts, blocked)
                    PayoutFlowNotices(controller, flow, texts)
                    PayoutSkeleton(texts)
                }
            }
        }
    }
    stepUp?.let { StepUpSheet(controller.flow.stepUp, it, texts, smsBlocked, verifyBlocked, saveFocus) }
    flow.riskDialog?.let { dialog ->
        RiskBlockedDialog(
            texts,
            dialog,
            "payout_account.risk_blocked.desc",
            saveFocus,
            onOk = controller.flow::dismissRisk,
            onAppeal = controller::appeal,
        )
    }
    val abandoning = flow.pending
    if (flow.abandonConfirm && abandoning != null) {
        val key = abandoning.key
        val (method, account, payee) = PayoutAccountController.pendingSummary(abandoning.summary)
        AbandonDialog(
            texts = texts,
            title = texts.text("pending_confirm.abandon"),
            details = pendingDetails(texts, method, account, payee, flow.pending?.createdAtMillis),
            extra = texts.text("pending_confirm.payout_account.abandon_note"),
            onOk = { controller.flow.abandon(key, formOwner) },
            onCancel = controller.flow::cancelAbandon,
        )
    }
}

/** 保存 / 确认 / 放弃被拦下的错误条与手动入口。账号没读到时也要说，不吞掉。 */
@Composable
private fun PayoutFlowNotices(
    controller: PayoutAccountController,
    flow: FlowState,
    texts: WalletTexts,
    error: Notice? = flow.error,
) {
    error?.let { ErrorBar(it, texts, WalletTags.PAYOUT_ERROR, tone = payoutErrorTone(it.key)) }
    flow.guideRoute?.let { route -> GuideEntry(route, texts, WalletTags.FLOW_GUIDE) { controller.flow.openGuide() } }
}

@Composable
private fun PayoutPending(
    controller: PayoutAccountController,
    flow: FlowState,
    texts: WalletTexts,
    blocked: Boolean,
) {
    val pending = flow.pending ?: return
    // 回调捕获渲染时的未决键与表单身份（共性第 4、63 条）
    val key = pending.key
    val owner = flow.owner
    val (method, account, payee) = PayoutAccountController.pendingSummary(pending.summary)
    val line = account?.let { methodName(texts, method) + " " + it }
    val desc =
        if (line != null) {
            texts.format("pending_confirm.payout_account.desc", mapOf("payout_account" to line))
        } else {
            texts.text("pending_confirm.payout_account.desc")
        }
    PendingCard(
        texts = texts,
        desc = desc,
        abandonLabel = texts.text("pending_confirm.abandon"),
        confirmLabel = texts.text("pending_confirm.payout_account.action"),
        flow = flow,
        blocked = blocked,
        onAbandon = { controller.flow.askAbandon(key, owner) },
        onConfirm = { controller.flow.confirm(key, owner) },
        note = texts.text("pending_confirm.payout_account.note"),
        details = pendingDetails(texts, method, account, payee, pending.createdAtMillis),
    )
}

private fun pendingDetails(
    texts: WalletTexts,
    method: String?,
    account: String?,
    payee: String?,
    createdAt: Long?,
): List<Pair<String, String>> =
    listOfNotNull(
        account?.let { texts.text("pending_confirm.payout_account.account_label") to methodName(texts, method) + " " + it },
        payee?.let { texts.text("pending_confirm.payout_account.payee_label") to it },
        createdAt?.takeIf { it > 0 }?.let {
            texts.text("pending_confirm.payout_account.time_label") to
                Instant.ofEpochMilli(it).atZone(ZoneId.of("Asia/Shanghai")).format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
        },
    )

private fun methodName(
    texts: WalletTexts,
    method: String?,
): String =
    when (method) {
        WalletJson.ALIPAY -> texts.text("payout.channel.alipay")
        WalletJson.BANK_CARD -> ""
        else -> ""
    }.trim()

/** 30303 次数类（收款账号）→ 警告；40901 核验中 → 中性（G-W22）；其余仍是错误语气。只读错误键，不改错误分类。 */
private fun payoutErrorTone(key: String): WalletBarTone =
    when {
        key.startsWith(PAYOUT_LIMIT_KEY_PREFIX) -> WalletBarTone.WARNING
        key == BUSY_KEY -> WalletBarTone.NEUTRAL
        else -> WalletBarTone.ERROR
    }

private const val PAYOUT_LIMIT_KEY_PREFIX = "error.30303.payout_account_"
private const val BUSY_KEY = "error.40901"

/**
 * 已绑定（改进稿 cashForm.payee）：标题「当前收款账号」→ 三行明细（标签左、值右）：方式与脱敏账号、收款人、本月还能变更 n 次。
 * 只显示服务端返回的脱敏字段；不认识的方式标签写「收款账号」。【更换收款账号】在卡外（[ChangePayoutButton]）。
 */
@Composable
private fun BoundCard(
    account: PayoutAccountDisplay,
    texts: WalletTexts,
) {
    WalletCard(modifier = Modifier.testTag(WalletTags.PAYOUT_BOUND), spacing = CouliSpacing.space2) {
        Text(
            text = texts.text("payout.current"),
            style = CouliTextStyles.bodySemibold,
            color = CouliColors.textPrimary,
            modifier = Modifier.semantics { heading() },
        )
        Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
            val method =
                when (account.methodRaw) {
                    WalletJson.ALIPAY -> texts.text("payout.channel.alipay")
                    WalletJson.BANK_CARD -> texts.text("payout.channel.bank_card")
                    else -> texts.text("payout.title")
                }
            val value = listOfNotNull(account.bankName?.takeIf { it.isNotBlank() }, account.maskedAccount).joinToString(" ")
            // 不含数字的账号（脱敏邮箱等）按普通文字换行，不横滑（见 [accountHasDigit]）
            LabelValue(method, value, spoken = spokenMask(texts, value), whole = accountHasDigit(value))
            account.maskedPayee?.let { payee ->
                LabelValue(texts.text("payout.payee_label"), payee, spoken = spokenMask(texts, payee))
            }
            account.changeRemaining?.let { n ->
                LabelValue(texts.text("payout.remaining_label"), texts.format("payout.remaining", mapOf("n" to n.toString())))
            }
        }
    }
}

/**
 * 【更换收款账号】（改进稿 cashForm.payee）：卡外整行浅品牌色按钮。G-W21：本月更换次数为 0 时置灰并读出原因（只加拒绝；次数为 null 时不置灰，
 * 服务端 30303 兜底不变）。
 */
@Composable
private fun ChangePayoutButton(
    account: PayoutAccountDisplay,
    texts: WalletTexts,
    enabled: Boolean,
    onChange: () -> Unit,
) {
    val exhausted = account.changeRemaining == 0L
    val label = texts.text("payout.change")
    val reason =
        texts.text("payout.remaining_label") + texts.format("payout.remaining", mapOf("n" to "0"))
    FilledTonalButton(
        onClick = onChange,
        enabled = enabled && !exhausted,
        shape = RoundedCornerShape(CouliRadius.button),
        colors =
            ButtonDefaults.filledTonalButtonColors(
                containerColor = CouliColors.brandSubtle,
                contentColor = CouliColors.brandEmphasis,
                disabledContainerColor = CouliColors.buttonPrimaryDisabledBackground,
                disabledContentColor = CouliColors.buttonPrimaryDisabledText,
            ),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = CouliSizes.touchTarget)
                .semantics { if (exhausted) contentDescription = label + PriceTerms.SPOKEN_PAUSE + reason }
                .testTag(WalletTags.PAYOUT_CHANGE),
    ) {
        Text(text = label, style = CouliTextStyles.bodySemibold, textAlign = TextAlign.Center)
    }
}

/** 首次加载骨架（BR-TEXT-14 表 C state.loading）：按已绑定卡与卡外按钮的形状排，读屏只读一次「加载中」。 */
@Composable
private fun PayoutSkeleton(texts: WalletTexts) {
    val loading = texts.text("state.loading")
    Column(
        modifier = Modifier.testTag(PAYOUT_LOADING_TAG).clearAndSetSemantics { contentDescription = loading },
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        WalletCard(spacing = CouliSpacing.space4) {
            Skeleton(Modifier.fillMaxWidth(SKELETON_TITLE).height(CouliSpacing.space6))
            repeat(SKELETON_ROWS) { Skeleton(Modifier.fillMaxWidth().height(CouliSpacing.space4)) }
        }
        Skeleton(Modifier.fillMaxWidth().height(CouliSizes.touchTarget))
    }
}

private const val SKELETON_TITLE = 0.4f
private const val SKELETON_ROWS = 3

/** 明细行（W77）：标签左（14 次文字）、值右（14 主文字等宽）；整行合并成一个读屏项，值按逐字读。 */
@Composable
private fun LabelValue(
    label: String,
    value: String,
    spoken: String? = null,
    whole: Boolean = true,
) {
    // 判据 1：值经共用整段数字件；右列放不下时整行改上下排
    KeyValueRow(
        modifier =
            Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
                contentDescription =
                    label + PriceTerms.SPOKEN_PAUSE + (spoken ?: value)
            },
        centerVertically = true,
    ) {
        Text(text = label, style = CouliTypography.footnote, color = CouliColors.textSecondary)
        if (whole) {
            WholeNumberText(
                text = value,
                style = TABULAR_FOOTNOTE,
                color = CouliColors.textPrimary,
                textAlign = TextAlign.End,
            )
        } else {
            Text(text = value, style = TABULAR_FOOTNOTE, color = CouliColors.textPrimary, textAlign = TextAlign.End)
        }
    }
}

/**
 * 收款账号串里有没有数字（按码点 `Character.isDigit`）。判据 1（D10-1230）只管数字串：有数字（脱敏手机号、尾号、卡号）时经整段数字件，
 * 数字段不从中间断开；没有数字（脱敏邮箱等）时不归判据 1 管，按普通文字换行、不横滑。D10-1513 / D10-1521 退路：口径只落在收款账号这一个
 * 绘制点，共用件 [WholeNumberText] 不动。
 */
private fun accountHasDigit(account: String): Boolean = account.codePoints().anyMatch(Character::isDigit)

private val TABULAR_FOOTNOTE: TextStyle = with(CouliTextStyles) { CouliTypography.footnote.tabular() }

/**
 * 表单（PayoutAccount / PayoutAccountBank）：卡外说明句 → 收款方式单选卡（G14 只两项，G-W29）→ 字段卡 → 卡外「保存时需要短信验证」INFO 条。
 * 开户行由用户填写（G12 / G-W23，不做卡 BIN 识别、不承诺三要素核验）。
 */
@Suppress("LongMethod")
@Composable
private fun PayoutFormCard(
    controller: PayoutAccountController,
    state: PayoutSnapshot,
    flow: FlowState,
    texts: WalletTexts,
    placedField: String?,
) {
    val form = state.form
    val editable = flow.canSubmit

    // 渲染这张表单时的身份（APP-09 共性第 59 条）：输入与选择回调都带上它，换代后到达的旧回调不写入新表单
    val owner = flow.owner
    val errors = state.localErrors + flow.fieldErrors
    val errorText = flow.fieldErrorKey?.let(texts::text) ?: texts.text("error.20001")

    // G-W13：30307 / 30308 的业务错误显示在对应字段下（errors 里的 20001 / 本地校验优先），事件 = 该错误条的编号，播报一次
    val placed = flow.error?.takeIf { placedField != null && placedField !in errors }

    fun errorOf(field: String): String? = errorText.takeIf { field in errors } ?: placed?.takeIf { field == placedField }?.message(texts)

    // 这次错误事件（本地校验或服务端 20001）只交给按显示顺序的第一个错误字段：滚到它、移焦点并播报一次（APP-09 共性第 24 条）
    // 按屏幕位置：收款方式组（错误提示紧跟在两个选项之后）→ 账号字段 → 姓名
    val shownOrder =
        listOf(PayoutAccountForm.PAYOUT_METHOD) +
            (
                if (form.method == WalletJson.BANK_CARD) {
                    listOf(PayoutAccountForm.CARD_NO, PayoutAccountForm.BANK_NAME)
                } else {
                    listOf(PayoutAccountForm.ALIPAY_LOGON_ID)
                }
            ) + PayoutAccountForm.PAYEE_NAME
    val first = shownOrder.firstOrNull { it in errors }
    val event = state.localErrorId to flow.fieldErrorId

    fun eventOf(field: String): Any? = event.takeIf { field == first } ?: placed?.id?.takeIf { field == placedField }

    fun tagOf(field: String): String = WalletTags.PAYOUT_FIELD_ERROR_PREFIX + field
    // W70：说明句在卡外，14 次文字，左缩进 4
    Text(
        text = texts.text("payout.intro"),
        style = CouliTypography.footnote,
        color = CouliColors.textSecondary,
        modifier = Modifier.padding(horizontal = CouliSpacing.space1),
    )
    // W71：收款方式独立成卡（左右内距 16；标题上 12；两项之间 1dp 分隔线）；单选用系统控件（design/ui-rules/android.md §1「单选」）
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .couliCard()
                .padding(horizontal = CouliSpacing.space4),
    ) {
        Text(
            text = texts.text("payout.method"),
            style = CouliTypography.footnote,
            color = CouliColors.textSecondary,
            modifier = Modifier.padding(top = CouliSpacing.space3),
        )
        CouliRadioGroup(modifier = Modifier.fillMaxWidth()) {
            CouliRadio(
                selected = form.method == WalletJson.ALIPAY,
                onClick = { controller.chooseMethod(WalletJson.ALIPAY, owner) }.tapped(WalletTags.PAYOUT_METHOD_ALIPAY),
                label = texts.text("payout.alipay"),
                modifier = Modifier.methodOption(WalletTags.PAYOUT_METHOD_ALIPAY, errorOf(PayoutAccountForm.PAYOUT_METHOD)),
                enabled = editable,
                supportingText = texts.text("payout.alipay_desc"),
            )
            CouliDivider()
            CouliRadio(
                selected = form.method == WalletJson.BANK_CARD,
                onClick = { controller.chooseMethod(WalletJson.BANK_CARD, owner) }.tapped(WalletTags.PAYOUT_METHOD_BANK),
                label = texts.text("payout.bank"),
                modifier = Modifier.methodOption(WalletTags.PAYOUT_METHOD_BANK, errorOf(PayoutAccountForm.PAYOUT_METHOD)),
                enabled = editable,
                supportingText = texts.text("payout.bank_desc"),
            )
        }
        if (PayoutAccountForm.PAYOUT_METHOD in errors) {
            Box(modifier = Modifier.padding(bottom = CouliSpacing.space3)) {
                FieldErrorText(errorText, tagOf(PayoutAccountForm.PAYOUT_METHOD), eventOf(PayoutAccountForm.PAYOUT_METHOD))
            }
        }
    }
    // W72：标签与框 8、字段间 16
    WalletCard(spacing = CouliSpacing.space4) {
        if (form.method == WalletJson.BANK_CARD) {
            WalletField(
                label = texts.text("payout.card_no"),
                value = form.cardNo,
                onValueChange = { controller.onCardChange(it, owner) },
                tag = WalletTags.PAYOUT_CARD,
                placeholder = texts.text("payout.card_no_placeholder"),
                error = errorOf(PayoutAccountForm.CARD_NO),
                errorEvent = eventOf(PayoutAccountForm.CARD_NO),
                errorTag = tagOf(PayoutAccountForm.CARD_NO),
                enabled = editable,
                keyboardType = KeyboardType.Number,
                labelGap = CouliSpacing.space2,
            )
            WalletField(
                label = texts.text("payout.bank_name"),
                value = form.bankName,
                onValueChange = { controller.onBankChange(it, owner) },
                tag = WalletTags.PAYOUT_BANK_NAME,
                placeholder = texts.text("payout.bank_name_placeholder"),
                error = errorOf(PayoutAccountForm.BANK_NAME),
                errorEvent = eventOf(PayoutAccountForm.BANK_NAME),
                errorTag = tagOf(PayoutAccountForm.BANK_NAME),
                enabled = editable,
                labelGap = CouliSpacing.space2,
            )
        } else {
            WalletField(
                label = texts.text("payout.alipay_account"),
                value = form.alipayLogonId,
                onValueChange = { controller.onLogonChange(it, owner) },
                tag = WalletTags.PAYOUT_LOGON,
                placeholder = texts.text("payout.alipay_placeholder"),
                error = errorOf(PayoutAccountForm.ALIPAY_LOGON_ID),
                errorEvent = eventOf(PayoutAccountForm.ALIPAY_LOGON_ID),
                errorTag = tagOf(PayoutAccountForm.ALIPAY_LOGON_ID),
                enabled = editable,
                keyboardType = KeyboardType.Email,
                labelGap = CouliSpacing.space2,
            )
        }
        // W73：姓名提示紧贴姓名框下 8（字段辅助位）
        Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            WalletField(
                label = texts.text("payout.payee"),
                value = form.payeeName,
                onValueChange = { controller.onPayeeChange(it, owner) },
                tag = WalletTags.PAYOUT_PAYEE,
                placeholder = texts.text("payout.payee_placeholder"),
                error = errorOf(PayoutAccountForm.PAYEE_NAME),
                errorEvent = eventOf(PayoutAccountForm.PAYEE_NAME),
                errorTag = tagOf(PayoutAccountForm.PAYEE_NAME),
                enabled = editable,
                labelGap = CouliSpacing.space2,
            )
            Text(text = texts.text("payout.payee_note"), style = CouliTypography.caption, color = CouliColors.textSecondary)
        }
    }
    // W74 / W75：卡外 INFO 条；银行卡也只说「保存时需要短信验证」（G-W23：不承诺三要素核验，开户行仍由用户填写）
    InfoNote(texts.text(if (form.method == WalletJson.BANK_CARD) "payout.bank_note" else "payout.step_up_note"))
}

/** 收款方式一项：整行可点；收款方式组的字段错误关联到每个选项的无障碍说明（共性第 36 条）。 */
private fun Modifier.methodOption(
    tag: String,
    error: String?,
): Modifier =
    fillMaxWidth()
        .semantics { if (error != null) error(error) }
        .testTag(tag)

/** 收款账号首次加载骨架的测试标记。 */
const val PAYOUT_LOADING_TAG = "payout_loading"
