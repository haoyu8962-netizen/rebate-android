package com.couli.feature.login

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.couli.core.designsystem.AgreementCheckRow
import com.couli.core.designsystem.CodeCellRow
import com.couli.core.designsystem.CouliAlertDialog
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliComponentTokens
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliLoading
import com.couli.core.designsystem.CouliLogo
import com.couli.core.designsystem.CouliLogoVariant
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSnackbar
import com.couli.core.designsystem.CouliSnackbarHost
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.LoadingSize
import com.couli.core.designsystem.NavBar
import com.couli.core.designsystem.NoticeBar
import com.couli.core.designsystem.NoticeTone
import com.couli.core.designsystem.PhoneField
import com.couli.core.designsystem.WholeNumberText
import com.couli.core.designsystem.couliFocusTarget
import kotlinx.coroutines.delay

/** UI 测试与冒烟用的标记。 */
object LoginTags {
    const val PAGE = "login_page"
    const val CONTENT = "login_content"
    const val RESTRICTED = "login_restricted"
    const val PHONE = "login_phone"
    const val PENDING_INVITE = "login_pending_invite"
    const val REMOVE_PENDING_INVITE = "login_remove_pending_invite"
    const val PHONE_CLEAR = "login_phone_clear"
    const val AGREE = "login_agree"
    const val GET_CODE = "login_get_code"
    const val CONTINUE_CODE = "login_continue_code"
    const val CODE = "login_code"
    const val CODE_CELL = "login_code_cell_"
    const val RESEND = "login_resend"

    /** 限流时框下（格子下）的常驻红字。 */
    const val RATE_LIMITED = "login_rate_limited"

    /** 登录失效后手机号页顶部的常驻提示条。 */
    const val SESSION_EXPIRED = "login_session_expired"
    const val INVITE_REWARD_RULES = "login_invite_reward_rules"

    /** 提交中代替求助与重发的那一行。 */
    const val CHECKING = "login_checking"

    /** 注册被安全校验拦下之后格子下的「验证码需要重新获取」。 */
    const val RESEND_NEEDED = "login_resend_needed"

    /** 求助入口（手机号页 login.help_entry、验证码页 login.code.help_entry；一页只有一个）。 */
    const val HELP = "login_help"
    const val CLOSE = "login_close"
    const val BACK = "login_back"

    /** 协议确认框主按钮（同意并获取验证码 / 同意并登录，按动作取键）。 */
    const val CONFIRM_PRIMARY = "login_confirm_primary"
    const val THIRD_PARTY = "login_third_party"

    /** 第三方登录按钮：`login_oauth_<provider>`。 */
    const val OAUTH_PREFIX = "login_oauth_"
    const val OAUTH_BLOCKED_APPEAL = "login_oauth_blocked_appeal"
}

/** 协议类型（Agreement 路由参数 type）。 */
object LoginAgreementType {
    const val AGREEMENT = "agreement"
    const val PRIVACY = "privacy"
}

/**
 * 登录页（Login / LoginCode / LoginAgreeConfirm / LoginCodeBlocked / LoginDeletionProcessing / LoginSessionExpired；design/specs/app-login.md）。
 * 读屏顺序：关闭 → 标题 → 手机号 → 协议勾选（整句）→《用户协议》→《隐私政策》→ 获取验证码 → 其他登录方式 → 登录遇到问题；品牌图标对读屏隐藏。
 *
 * 协议闸、确认框按动作取键、验证码满 6 位自动提交、倒计时与限流都来自 [LoginViewModel]，这里只画。
 */
@Composable
fun LoginScreen(
    config: LoginPageConfig,
    modifier: Modifier = Modifier,
) {
    val model: LoginViewModel = viewModel { LoginViewModel(config) }
    model.bind(config)
    val state by model.state.collectAsStateWithLifecycle()
    val texts = config.texts
    // 手机号页不拦系统返回：登录页离开回退栈时 App 自己作废请求，系统的返回预览也看得到
    BackHandler(enabled = state.step == LoginStep.CODE, onBack = model::onBackToPhone)
    // 共性第 20 条：页面重新出现（回前台、从协议页等返回）时立即按当前时钟重算倒计时与限流
    LifecycleResumeEffect(model) {
        model.onPageVisible()
        onPauseOrDispose { }
    }
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(CouliColors.backgroundCanvas)
                .safeDrawingPadding()
                .testTag(LoginTags.PAGE),
    ) {
        // 大屏（最小宽度 ≥ 600dp 的平板、折叠屏内屏）：内容限定最大宽度并水平居中，照常可滚动（共性第 17 条，03 §10.4）；
        // 手机宽度下等同铺满。输入状态在 ViewModel 里，折叠 / 展开、窗口大小变化不丢
        Column(
            modifier =
                Modifier
                    .align(Alignment.TopCenter)
                    .widthIn(max = CONTENT_MAX_WIDTH.dp)
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .testTag(LoginTags.CONTENT),
        ) {
            TopBar(model, state, texts)
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .imePadding()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = CouliSpacing.space4)
                        .padding(vertical = CouliSpacing.space4)
                        .then(if (config.restricted) Modifier.testTag(LoginTags.RESTRICTED) else Modifier),
                verticalArrangement = Arrangement.spacedBy(CouliSpacing.space6),
            ) {
                // 只在第一次进页时自动弹键盘；从协议页、验证码页回来不再弹
                var phoneFocused by rememberSaveable { mutableStateOf(false) }
                if (state.step == LoginStep.PHONE) {
                    PhoneStep(model, state, config, autoFocus = !phoneFocused) { phoneFocused = true }
                } else {
                    CodeStep(model, state, config)
                }
            }
        }
        state.toast?.let { message ->
            val id = state.toastId
            LaunchedEffect(id) {
                delay(TOAST_MILLIS)
                model.onToastShown(id)
            }
            CouliSnackbarHost { CouliSnackbar(message = message, icon = null, announcementId = id) }
        }
    }
    LoginDialogs(model, state, texts)
    val view = androidx.compose.ui.platform.LocalView.current
    LaunchedEffect(state.announceId) {
        @Suppress("DEPRECATION") // 与 CouliSnackbar 同：需要立即读出
        state.announce?.let(view::announceForAccessibility)
    }
}

/** 顶栏只有一个按钮：手机号页【关闭】、验证码页【返回】；标题写在内容区。系统返回由页面自己处理。 */
@Composable
private fun TopBar(
    model: LoginViewModel,
    state: LoginUiState,
    texts: LoginTexts,
) {
    val onCode = state.step == LoginStep.CODE
    NavBar(
        title = "",
        backLabel = texts.text(if (onCode) "login.back" else "login.close"),
        onBack = if (onCode) model::onBackToPhone else model::onClose,
        handleSystemBack = false,
        navigationIcon = if (onCode) CouliIcons.systemBack else CouliIcons.close,
        navigationModifier = Modifier.testTag(if (onCode) LoginTags.BACK else LoginTags.CLOSE),
    )
}

@Composable
private fun PhoneStep(
    model: LoginViewModel,
    state: LoginUiState,
    config: LoginPageConfig,
    autoFocus: Boolean,
    onAutoFocused: () -> Unit,
) {
    val texts = config.texts
    val pendingCode by model.pendingInviteChanges.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val phoneFocus = remember { FocusRequester() }
    var focusAfterRemoval by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!autoFocus) return@LaunchedEffect
        onAutoFocused()
        // 号码已经填好就不挡着按钮；读屏开着时输入焦点会把朗读位置带离标题，留给用户自己点
        if (!PhoneNumber.isFilled(state.phone) && !context.touchExploration()) runCatching { phoneFocus.requestFocus() }
    }
    LaunchedEffect(pendingCode, focusAfterRemoval) {
        // 码的变化可能晚一帧到：没清掉之前保留标记，等清掉再移焦。
        if (!focusAfterRemoval || pendingCode != null) return@LaunchedEffect
        focusAfterRemoval = false
        // 跟随消失的按钮移焦，同一帧收住输入框自动唤起的键盘。
        if (runCatching { phoneFocus.requestFocus() }.getOrDefault(false)) keyboard?.hide()
    }
    if (state.sessionExpired) {
        NoticeBar(
            text = texts.text(LoginService.SESSION_EXPIRED_KEY),
            tone = NoticeTone.WARNING,
            modifier = Modifier.testTag(LoginTags.SESSION_EXPIRED),
        )
    }
    if (pendingCode != null) {
        model.pendingInviteRow?.let { row ->
            PendingInviteCard(row, currentReward(config), texts) {
                focusAfterRemoval = context.touchExploration()
                model.removePendingInvite()
            }
        }
    }
    BrandHeader(texts, config.restricted)
    Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
        PhoneInput(model, state, texts, phoneFocus)
        AgreementRow(model, state, texts)
    }
    GetCodeActions(model, state, texts)
    // 共性第 28 条：受限登录保留第三方入口（只隐藏帮助等业务入口）
    if (model.thirdParty.isNotEmpty()) ThirdPartySlot(model, state, texts)
    if (!config.restricted) {
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            CouliButton(
                text = texts.text("login.help_entry"),
                onClick = model::help,
                variant = CouliButtonVariant.TEXT,
                size = CouliButtonSize.COMPACT,
                modifier = Modifier.testTag(LoginTags.HELP),
            )
        }
    }
}

/** 【获取验证码】；已经发过码的，下面多一个【继续输入】入口。 */
@Composable
private fun GetCodeActions(
    model: LoginViewModel,
    state: LoginUiState,
    texts: LoginTexts,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        // 发码限流只禁用「获取验证码」（重新发码）；继续输入已收到的码是独立入口，不受限流与倒计时影响（共性第 11、12、16 条）
        val limited = state.sendLimitedSec > 0
        CouliButton(
            text = if (limited) WaitLabel.of(WaitLabel.GET_CODE, state.sendLimitedSec).text(texts) else texts.text("login.get_code"),
            onClick = model::onGetCode,
            enabled = !limited && PhoneNumber.isFilled(state.phone),
            loading = state.sending,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(LoginTags.GET_CODE),
        )
        if (state.issuedCodeSec > 0) {
            CouliButton(
                text = texts.text("login.code.continue"),
                onClick = model::onContinueCode,
                variant = CouliButtonVariant.TEXT,
                size = CouliButtonSize.COMPACT,
                modifier = Modifier.testTag(LoginTags.CONTINUE_CODE),
            )
        }
    }
}

private fun Context.touchExploration(): Boolean = getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true

/** App 图标、标题和一句用途。图标不随字号放大，键盘弹起时缩小让出位置；受限登录没有用途句（从强更页进来只为处理账号）。 */
@Composable
private fun BrandHeader(
    texts: LoginTexts,
    restricted: Boolean,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        val size by animateDpAsState(if (imeOpen()) CouliSpacing.space10 else CouliSpacing.space16, label = "brand")
        Box(
            modifier = Modifier.size(size).background(CouliColors.brandPrimary, RoundedCornerShape(CouliRadius.card)),
            contentAlignment = Alignment.Center,
        ) {
            CouliLogo(
                CouliLogoVariant.MARK,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(BRAND_MARK_FRACTION),
                inverse = true,
            )
        }
        Text(
            text = texts.text(if (restricted) "login.title.restricted" else "login.title"),
            // 大字号下按词换行，不把「注册」拆开
            style = CouliTypography.title.copy(lineBreak = LineBreak.Heading),
            color = CouliColors.textPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = CouliSpacing.space2).semantics { heading() },
        )
        if (!restricted) {
            Text(
                text = texts.text("login.subtitle"),
                style = CouliTypography.footnote,
                color = CouliColors.textSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** 待绑定码卡片，受限登录由 ViewModel 隐藏。[reward] 为 null（活动没开）时没有任何奖励文字。 */
@Composable
private fun PendingInviteCard(
    row: PendingInviteRow,
    reward: InviteReward?,
    texts: LoginTexts,
    onRemove: () -> Unit,
) {
    val message = texts.format(row.textKey, mapOf("code" to row.code))
    val remove = texts.text(row.removeKey)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(CouliColors.backgroundMuted, RoundedCornerShape(CouliRadius.button))
                .testTag(LoginTags.PENDING_INVITE)
                .padding(start = CouliSpacing.space3),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        Icon(
            CouliIcons.info,
            contentDescription = null,
            tint = CouliColors.textSecondary,
            modifier = Modifier.padding(top = CouliSpacing.space3).size(CouliSizes.iconMedium),
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.weight(1f).padding(vertical = CouliSpacing.space2)) {
                    WholeNumberText(text = message, style = CouliTypography.footnote, color = CouliColors.textPrimary)
                }
                CouliButton(
                    text = remove,
                    onClick = onRemove,
                    variant = CouliButtonVariant.TEXT,
                    size = CouliButtonSize.COMPACT,
                    modifier = Modifier.testTag(LoginTags.REMOVE_PENDING_INVITE),
                    accessibilityLabel = "$remove $message",
                )
            }
            if (reward != null) InviteRewardLine(reward, texts)
        }
    }
}

@Composable
private fun currentReward(config: LoginPageConfig): InviteReward? {
    val seen by config.inviteRewardChanges.collectAsStateWithLifecycle(initialValue = null)
    return remember(config, seen) { config.inviteReward() }
}

@Composable
private fun InviteRewardLine(
    reward: InviteReward,
    texts: LoginTexts,
) = FlowRow(
    modifier = Modifier.fillMaxWidth().padding(end = CouliSpacing.space3),
    horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    itemVerticalAlignment = Alignment.CenterVertically,
) {
    WholeNumberText(
        text = texts.format("invite.reward.tip", mapOf("amount" to reward.amount)),
        style = CouliTypography.footnote,
        color = CouliColors.textSecondary,
    )
    reward.onRules?.let { open ->
        InlineAction(texts.text("invite.share.reward_rules"), onClick = open, modifier = Modifier.testTag(LoginTags.INVITE_REWARD_RULES))
    }
}

/** 与旁边文字对齐的文字操作：左右没有内边距，命中区高 48。 */
@Composable
private fun InlineAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) = Box(
    modifier =
        Modifier
            .heightIn(min = CouliSizes.touchTarget)
            .clickable(role = Role.Button, onClick = onClick)
            .then(modifier),
    contentAlignment = Alignment.CenterStart,
) {
    Text(text = text, style = CouliTypography.footnote, color = CouliColors.textLink)
}

@Composable
private fun CodeStep(
    model: LoginViewModel,
    state: LoginUiState,
    config: LoginPageConfig,
) {
    val texts = config.texts
    Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
        Text(
            text = texts.text("login.code.title"),
            style = CouliTypography.title,
            color = CouliColors.textPrimary,
            modifier = Modifier.semantics { heading() },
        )
        WholeNumberText(
            text = texts.format("login.code.sent_to", mapOf("phone" to state.maskedPhone)),
            style = CouliTypography.footnote,
            color = CouliColors.textSecondary,
        )
    }
    // 停在这一步时又从邀请链接收到新码：满 6 位就会带着它登录，先让人看到、能移除。进这一步之前就有的码在手机号步已经提示过
    val pendingCode by model.pendingInviteChanges.collectAsStateWithLifecycle()
    val known = rememberSaveable { pendingCode.orEmpty() }
    if (pendingCode != null && pendingCode != known) {
        model.pendingInviteRow?.let { row -> PendingInviteCard(row, currentReward(config), texts, model::removePendingInvite) }
    }
    // 满 6 位自动提交（没有【登录】按钮、没有勾选行）；失败清格时输入框不卸载，焦点与键盘留在格子上（坑 23）
    Column(modifier = Modifier.padding(top = CouliSpacing.space2)) {
        CodeCells(model, state, texts)
        val limited = state.sendLimitedSec > 0 || state.loginLimitedSec > 0
        Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
            val hint = Modifier.padding(top = CouliSpacing.space2)
            state.codeError?.let { message -> CodeHint(message, isError = !state.codeExpired, modifier = hint) }
            if (state.resendNeeded && state.codeError == null) {
                CodeHint(texts.text("login.code.resend_needed"), isError = false, modifier = hint.testTag(LoginTags.RESEND_NEEDED))
            }
            if (limited) Box(hint) { RateLimitedText(texts) }
        }
        CodeActions(model, state, config)
    }
}

/** 格子下的一句说明：输错了用红字加警示图标；失效、需要重新获取不是输错，用次要色加说明图标。 */
@Composable
private fun CodeHint(
    text: String,
    isError: Boolean,
    modifier: Modifier = Modifier,
) {
    val color = if (isError) CouliColors.statusErrorText else CouliColors.textSecondary
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
        Icon(
            imageVector = if (isError) CouliIcons.alert else CouliIcons.info,
            contentDescription = null,
            tint = color,
            modifier = Modifier.padding(top = CouliSpacing.space1 / 2).size(CouliSizes.iconSmall),
        )
        Text(text = text, style = CouliTypography.footnote, color = color)
    }
}

/**
 * 格子下面一行：求助在左，倒计时或【重新获取】在右，放不下时上下排。提交中换成「正在登录…」，高度不变，下面的内容不跳。
 * 求助是验证码页唯一的业务入口（坑 18、25），受限登录不显示。
 */
@Composable
private fun CodeActions(
    model: LoginViewModel,
    state: LoginUiState,
    config: LoginPageConfig,
) {
    val texts = config.texts
    var height by remember { mutableIntStateOf(0) }
    if (state.loggingIn) {
        Row(
            modifier =
                Modifier
                    .heightIn(min = maxOf(CouliSizes.touchTarget, with(LocalDensity.current) { height.toDp() }))
                    .testTag(LoginTags.CHECKING)
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CouliLoading(description = "", size = LoadingSize.SMALL)
            Text(text = texts.text("login.code.checking"), style = CouliTypography.footnote, color = CouliColors.textSecondary)
        }
        return
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth().onSizeChanged { height = it.height },
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (!config.restricted) {
            InlineAction(texts.text("login.code.help_entry"), onClick = model::help, modifier = Modifier.testTag(LoginTags.HELP))
        }
        // 发码后的倒计时与限流共用一处等待文字；从手机号步【继续输入验证码】进来时，限流的剩余秒数先到
        val waitSec = maxOf(state.resendSec, state.sendLimitedSec)
        Box(modifier = Modifier.weight(1f)) {
            BindCodeSendRow(
                text = if (waitSec > 0) WaitLabel.of(WaitLabel.RESEND, waitSec).text(texts) else texts.text("login.code.resend"),
                enabled = waitSec == 0 && !state.sending,
                tag = LoginTags.RESEND,
                onClick = model::onResend,
            )
        }
    }
}

@Composable
private fun PhoneInput(
    model: LoginViewModel,
    state: LoginUiState,
    texts: LoginTexts,
    focus: FocusRequester,
) {
    val label = texts.text("login.phone.label")
    Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        Text(text = label, style = CouliTypography.footnote, color = CouliColors.textSecondary, modifier = Modifier.clearAndSetSemantics {})
        PhoneField(
            value = state.phone,
            onValueChange = model::onPhoneChange,
            placeholder = texts.text("login.phone.placeholder"),
            clearLabel = texts.text("login.phone.clear"),
            prefix = null,
            error = state.phoneError,
            accessibilityLabel = label,
            imeAction = ImeAction.Done,
            clearButtonModifier = Modifier.testTag(LoginTags.PHONE_CLEAR),
            inputModifier = Modifier.couliFocusTarget(focus).testTag(LoginTags.PHONE),
        )
        if (state.sendLimitedSec > 0) RateLimitedText(texts)
    }
}

/** 协议行：一段话，两个协议链接在句子里；整行读成一个复选框，协议另可单独打开（03 §10.2）。文字来自整句 login.agree.text。 */
@Composable
private fun AgreementRow(
    model: LoginViewModel,
    state: LoginUiState,
    texts: LoginTexts,
) {
    val checkedText = texts.text(if (state.agreed) "login.agree.checked" else "login.agree.unchecked")
    AgreementCheckRow(
        checked = state.agreed,
        onCheckedChange = { model.onToggleAgreement() },
        text = agreementText(texts, AGREE_TEXT_KEY, model::openAgreement),
        systemCheckbox = true,
        modifier =
            Modifier.testTag(LoginTags.AGREE).semantics {
                contentDescription = texts.text(AGREE_TEXT_KEY)
                stateDescription = checkedText
            },
    )
}

/** 协议整句（[key]），链接按《…》原文在句中定位（[AgreementSentence.of]）；没能定位到的协议接在句尾，不让入口因文案调整而消失。 */
@Composable
private fun agreementText(
    texts: LoginTexts,
    key: String,
    onOpen: (type: String) -> Unit,
): AnnotatedString {
    val open by rememberUpdatedState(onOpen)
    val color = CouliColors.textLink
    val sentence = texts.text(key)
    val links = AGREEMENT_TYPES.associateWith { texts.text("login.agree.$it") }
    return remember(sentence, links, color) {
        val missing = links.filterValues { it !in sentence }.values
        val spans = AgreementSentence.of(sentence + missing.joinToString(""), links)
        buildAnnotatedString {
            append(spans.text)
            spans.spans.forEach { span ->
                addLink(
                    LinkAnnotation.Clickable(span.type, TextLinkStyles(SpanStyle(color = color))) { open(span.type) },
                    span.start,
                    span.end,
                )
            }
        }
    }
}

/** 限流的常驻红字：输入本身没有错，不给输入框标红。出现时的播报由各页的 ViewModel 发一次（绑手机页共用）。 */
@Composable
internal fun RateLimitedText(texts: LoginTexts) =
    Text(
        text = texts.text(LoginService.RATE_LIMITED_KEY),
        style = CouliTypography.footnote,
        color = CouliColors.statusErrorText,
        modifier = Modifier.testTag(LoginTags.RATE_LIMITED),
    )

/**
 * 6 个验证码格：格子用组件库的，透明输入框盖在上面接收输入（[CodeTextField]），读屏把整组当作一个「验证码」输入框。格高随字号增高；
 * 提交中内容改不动，样子和键盘都不变。
 */
@Composable
private fun CodeCells(
    model: LoginViewModel,
    state: LoginUiState,
    texts: LoginTexts,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val digitLine = with(LocalDensity.current) { CouliTypography.heading.lineHeight.toDp() }
    Box(modifier = Modifier.fillMaxWidth()) {
        CodeCellRow(
            value = state.code,
            focused = focused,
            error = state.codeError != null && !state.codeExpired,
            cellMinHeight = maxOf(CouliComponentTokens.codeCellHeight, digitLine + CouliSpacing.space5),
            cellModifier = { Modifier.testTag(LoginTags.CODE_CELL + it) },
            modifier = Modifier.clearAndSetSemantics {},
        )
        CodeTextField(
            source = model.state,
            code = LoginUiState::code,
            onEdit = model::onCodeChange,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            modifier =
                Modifier
                    .matchParentSize()
                    .focusRequester(focus)
                    .testTag(LoginTags.CODE)
                    .semantics {
                        contentDescription = texts.text("login.code.label")
                        contentType = ContentType.SmsOtpCode
                        state.codeError?.let { error(it) }
                    },
            interactionSource = interaction,
            locked = LoginUiState::loggingIn,
        )
    }
}

/**
 * 第三方登录（APP-05b，设计稿 Login「其他登录方式」）：分隔线 + 圆形描边图标按钮（48dp，图形不随字号放大）与下方名称。Android 只有微信
 * 候选；没有可显示的按钮时整块不出现（正式包微信适配器不可用，BR-ID-04 / 任务书 §2.2）。读屏名称「微信登录」，按钮角色；42901 期间与
 * 登录进行中禁用。
 */
@Composable
private fun ThirdPartySlot(
    model: LoginViewModel,
    state: LoginUiState,
    texts: LoginTexts,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(LoginTags.THIRD_PARTY),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        ) {
            Box(
                Modifier
                    .weight(1f)
                    .height(CouliSizes.hairline)
                    .background(CouliColors.borderSubtle),
            )
            Text(text = texts.text("login.other_methods"), style = CouliTypography.caption, color = CouliColors.textSecondary)
            Box(
                Modifier
                    .weight(1f)
                    .height(CouliSizes.hairline)
                    .background(CouliColors.borderSubtle),
            )
        }
        // 「上次登录」只挂在实际显示的那个按钮上（[LoginPageEntries]，C08）：闸前只进读屏说明，可视标签（DS-02 LastLoginTag）在视觉闸后
        val entries = model.entries
        FlowRow(horizontalArrangement = Arrangement.spacedBy(OAUTH_GAP.dp, Alignment.CenterHorizontally)) {
            entries.providers.forEach { provider ->
                val enabled = state.oauthBusy == null && state.oauthLimitedSec == 0 && !state.sending && !state.loggingIn
                val lastTag = if (entries.lastMethod == provider) texts.text("login.last_method_tag") else null
                Column(
                    modifier =
                        Modifier
                            .widthIn(min = OAUTH_MIN_WIDTH.dp)
                            .clip(RoundedCornerShape(CouliRadius.button))
                            .clickable(
                                enabled = enabled,
                                role = Role.Button,
                                onClick = { model.onThirdParty(provider) },
                            ).semantics(mergeDescendants = true) {
                                // 读屏名称「微信登录」（下方的「微信」标签不再重复朗读）；点击动作由 clickable 提供
                                contentDescription = texts.text("login.$provider")
                                lastTag?.let { stateDescription = it }
                            }.testTag(LoginTags.OAUTH_PREFIX + provider),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(CouliSizes.touchTarget)
                                .background(CouliColors.backgroundSurface, CircleShape)
                                .border(CouliSizes.hairline, CouliColors.borderSubtle, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = CouliIcons.chat,
                            contentDescription = null,
                            tint = if (enabled) CouliColors.textSecondary else CouliColors.borderControl,
                            modifier = Modifier.size(CouliSizes.iconMedium),
                        )
                    }
                    Text(
                        text = texts.text("login.$provider.short"),
                        style = CouliTypography.caption,
                        color = CouliColors.textSecondary,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
            }
        }
    }
}

@Composable
private fun LoginDialogs(
    model: LoginViewModel,
    state: LoginUiState,
    texts: LoginTexts,
) {
    when (state.dialog) {
        // G10：四个键按动作取（获取验证码 / 第三方 / 其余）；次按钮【不同意】、点遮罩、返回都只关弹窗、留在本页
        LoginDialog.AGREE_CONFIRM -> {
            val keys = state.confirmation ?: AgreementConfirmKeys.of(LoginAgreementAction.LOGIN)
            CouliAlertDialog(
                title = texts.text(keys.titleKey),
                confirmText = texts.text(keys.primaryKey),
                onConfirm = model::onConfirmAgree,
                onDismissRequest = model::onCancelConfirm,
                dismissText = texts.text(keys.secondaryKey),
                confirmTag = LoginTags.CONFIRM_PRIMARY,
                body = {
                    Text(
                        text = agreementText(texts, keys.bodyKey, model::onConfirmLink),
                        style = CouliTypography.footnote,
                        color = CouliColors.textPrimary,
                    )
                },
            )
        }

        LoginDialog.SEND_BLOCKED -> {
            RiskDialog(model, state, texts, texts.text("login.risk_blocked.desc_send"))
        }

        LoginDialog.BLOCKED -> {
            RiskDialog(model, state, texts, texts.text("login.risk_blocked.desc"))
        }

        // 第三方登录没有短信登录那样的专用说明句，不配说明（APP-05b 共性第 5 条，rule-gaps RISK-APPEAL）
        LoginDialog.OAUTH_BLOCKED -> {
            RiskDialog(model, state, texts, message = null)
        }

        LoginDialog.DELETION_PROCESSING -> {
            CouliAlertDialog(
                title = texts.text("error.10007"),
                message = texts.text("login.deletion.body"),
                confirmText = texts.text("login.deletion.ok"),
                onConfirm = model::onDismissDialog,
                onDismissRequest = model::onDismissDialog,
                dismissText = texts.text("login.deletion.cs"),
                onDismiss = model::customerService,
                ownWidth = true,
            )
        }

        null -> {
            Unit
        }
    }
}

/** 44001 弹窗：标题优先用服务端给的风险说明（[LoginUiState.riskTitleKey]），按钮【联系客服申诉】（统一客服出口）与【知道了】。 */
@Composable
private fun RiskDialog(
    model: LoginViewModel,
    state: LoginUiState,
    texts: LoginTexts,
    message: String?,
) = CouliAlertDialog(
    title = texts.text(state.riskTitleKey ?: RISK_TITLE_KEY),
    message = message,
    confirmText = texts.text("login.risk_blocked.ok"),
    onConfirm = model::onDismissDialog,
    onDismissRequest = model::onDismissDialog,
    dismissText = texts.text("cs.appeal_entry"),
    onDismiss = model::customerService,
    ownWidth = true,
)

private const val TOAST_MILLIS = 2_000L

/** 图标里标志占的比例（标志图四周自带留白）。 */
private const val BRAND_MARK_FRACTION = 0.9f

/** 第三方按钮：两个按钮间距 40、每个至少 64 宽（设计稿 Login）。 */
private const val OAUTH_GAP = 40
private const val OAUTH_MIN_WIDTH = 64

/** 大屏上登录内容的最大宽度（03 §10.4「内容区限制最大宽度并水平居中」；共性第 17 条示例值 480dp）。 */
private const val CONTENT_MAX_WIDTH = 480

/** 44001 没有带风险说明时的默认标题。 */
private const val RISK_TITLE_KEY = "error.44001"

/** 协议整句（BR-TEXT-14 表 C）。 */
private const val AGREE_TEXT_KEY = "login.agree.text"

private val AGREEMENT_TYPES = listOf(LoginAgreementType.AGREEMENT, LoginAgreementType.PRIVACY)
