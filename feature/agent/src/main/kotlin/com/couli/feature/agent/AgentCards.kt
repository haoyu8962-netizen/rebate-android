package com.couli.feature.agent

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.couli.core.agent.AgentCardType
import com.couli.core.agent.AgentCardView
import com.couli.core.agent.AgentController
import com.couli.core.agent.AgentDraftTexts
import com.couli.core.agent.AgentErrorView
import com.couli.core.agent.AgentJson
import com.couli.core.agent.AgentMatchMark
import com.couli.core.agent.AgentProductView
import com.couli.core.agent.AgentReplyTicket
import com.couli.core.agent.AgentRetryMode
import com.couli.core.agent.AgentSnapshot
import com.couli.core.agent.AgentStatus
import com.couli.core.agent.AgentTap
import com.couli.core.agent.AgentText
import com.couli.core.agent.AgentTextBlock
import com.couli.core.agent.AgentTextBlockKind
import com.couli.core.agent.AgentTool
import com.couli.core.agent.AgentTurnPhase
import com.couli.core.agent.AgentTurnView
import com.couli.core.agent.EarningsShape
import com.couli.core.agent.EarningsView
import com.couli.core.designsystem.AiLabel
import com.couli.core.designsystem.BadgedTitle
import com.couli.core.designsystem.BenefitTag
import com.couli.core.designsystem.BuyButtonState
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTagTone
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.DisclaimerFooter
import com.couli.core.designsystem.DisclaimerKeys
import com.couli.core.designsystem.DisclaimerLine
import com.couli.core.designsystem.DisclaimerNoteDialog
import com.couli.core.designsystem.EndWrapRow
import com.couli.core.designsystem.KeyValueRow
import com.couli.core.designsystem.MappedProductCard
import com.couli.core.designsystem.ProductCardList
import com.couli.core.designsystem.ProductCardVariant
import com.couli.core.designsystem.WholeNumberText
import com.couli.core.designsystem.couliCard
import com.couli.core.designsystem.offersQuoteButton

/**
 * 一轮对话：用户这一条（右侧气泡）+ assistant 回复（工具状态折叠行、受限文本、卡片、错误区、追问胶囊、AiLabel）。读屏顺序 = 源码顺序 = 时间顺序。
 * 所有按钮的回调只把这一次渲染里取出的票据交给 [controller]（APP-09 第 63 条）。
 */
@Composable
internal fun AgentTurnItem(
    turn: AgentTurnView,
    s: AgentSnapshot,
    controller: AgentController,
    ui: AgentPageUi,
) {
    val texts = ui.texts
    Column(
        modifier = Modifier.fillMaxWidth().testTag(AgentTags.turn(turn.key)),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        // 历史里页首没有用户消息的回复（G06）：不画空的用户气泡
        if (turn.userText.isNotEmpty()) UserBubble(turn)
        // 回复区没有任何内容（如发送即失败）时不放空容器（否则外层 spacedBy 多出一道间距）
        if (hasReplyBody(turn)) ReplyBody(turn, s, controller, ui)
        turn.error?.let { ErrorBlock(turn.key, it, s, controller, ui) }
        if (turn.chips.isNotEmpty()) ChipRow(turn.chips, enabled = s.canCompose, scope = "suggest_${turn.key}", onChip = controller::chip)
        val actions = turn.actions
        if (actions != null) {
            FeedbackBar(turn.key, turn.aiLabel, actions, controller, texts)
        } else {
            turn.aiLabel?.let { AiLabel(text = it, modifier = Modifier.testTag(AgentTags.AI_LABEL)) }
        }
    }
}

private fun hasReplyBody(turn: AgentTurnView): Boolean =
    turn.tools.isNotEmpty() || turn.blocks.isNotEmpty() || turn.cards.isNotEmpty() || turn.streaming || turn.statusText.isNotEmpty() ||
        (turn.phase == AgentTurnPhase.ENDED && turn.status == AgentStatus.CANCELLED)

/** 用户这一条（右侧气泡；历史里的用户原文原样纯文本显示、不可点，G41）。 */
@Composable
private fun UserBubble(turn: AgentTurnView) {
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Text(
            text = turn.userText,
            style = CouliTypography.body,
            color = CouliColors.textPrimary,
            modifier =
                Modifier
                    .widthIn(max = USER_BUBBLE_MAX.dp)
                    .background(CouliColors.brandSubtle, RoundedCornerShape(CouliRadius.card))
                    .padding(horizontal = CouliSpacing.space3, vertical = CouliSpacing.space2)
                    .semantics {
                        contentDescription =
                            AgentDraftTexts.format("agent.draft.a11y.user_said", mapOf("text" to turn.userText))
                    },
        )
    }
}

/**
 * assistant 回复（工具状态、受限文本、卡片、状态说明）。长按回复文字打开举报半屏（AgentReport 稿）；读屏另有等价入口——无障碍「更多操作」里的「举报」
 * （G29、G54：不占视觉空间，长按不可达时可用）。只对 Core 给了 [AgentTurnView.actions] 且没举报过的回复提供。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReplyBody(
    turn: AgentTurnView,
    s: AgentSnapshot,
    controller: AgentController,
    ui: AgentPageUi,
) {
    val texts = ui.texts
    val report = turn.actions?.takeIf { !it.reported }?.ticket
    val reportLabel = reportActionLabel(texts)
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(AgentTags.reply(turn.key)),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        turn.tools.forEach { ToolRow(it) }
        // 举报的操作宿主（长按 + 读屏「更多操作 → 举报」）挂在可聚焦的节点上（只挂在不可聚焦的外层容器上 TalkBack 拿不到，截图读屏顺序时发现）：
        // 有文字挂在正文上；只有卡片的回复（A18 算有正文）另有一个铺在卡片区下层的宿主（Android R2-06，见下）
        val hostModifier = Modifier.reportHost(turn.key, reportLabel, report?.let { r -> { controller.openReport(r) } })
        // 没有正文时不放空容器（否则外层 spacedBy 多出一道间距）
        if (turn.blocks.isNotEmpty()) {
            Column(modifier = hostModifier, verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                turn.blocks.forEach { TextBlock(it) }
            }
        }
        if (turn.streaming && turn.blocks.isEmpty() && turn.cards.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                CircularProgressIndicator(
                    color = CouliColors.textSecondary,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(CouliSizes.iconSmall),
                )
                Text(text = texts.text("agent.draft.a11y.thinking"), style = CouliTypography.footnote, color = CouliColors.textSecondary)
            }
        }
        ReplyCards(turn, s, controller, ui, report, reportLabel)
        // 状态说明：正在停止（G26）/ 回复内容过长（limited）/ 不完整（缺号，G36）/ 已停止（历史）；否则停止后显示「已停止生成」
        val status =
            turn.statusText.ifEmpty {
                if (turn.phase == AgentTurnPhase.ENDED && turn.status == AgentStatus.CANCELLED) texts.text("agent.cancelled") else ""
            }
        if (status.isNotEmpty()) {
            Text(
                text = status,
                style = CouliTypography.footnote,
                color = CouliColors.textSecondary,
                modifier = Modifier.testTag(AgentTags.status(turn.key)),
            )
        }
    }
}

/** 回复里的卡片：只有卡片、可举报的回复另带举报宿主（R2-06），其余照常逐张渲染。 */
@Composable
private fun ReplyCards(
    turn: AgentTurnView,
    s: AgentSnapshot,
    controller: AgentController,
    ui: AgentPageUi,
    report: AgentReplyTicket?,
    reportLabel: String,
) {
    if (turn.blocks.isEmpty() && turn.cards.isNotEmpty() && report != null) {
        CardOnlyReportHost(turn, s, controller, ui, reportLabel) { controller.openReport(report) }
    } else {
        turn.cards.forEach { card -> AgentCard(card, s, controller, ui) }
    }
}

/**
 * 只有卡片的回复（R2-06）：卡片区整块长按打开举报（在 Initial 阶段先于卡片按钮判定，短按照常交给卡片）；读屏宿主是铺满卡片区、排在卡片之前的兄弟叶节点
 * （「AI 回复的卡片」+ 长按动作 + 更多操作 → 举报）。卡片与卡片按钮不并进宿主，仍是各自的节点与可点按钮。
 */
@Composable
private fun CardOnlyReportHost(
    turn: AgentTurnView,
    s: AgentSnapshot,
    controller: AgentController,
    ui: AgentPageUi,
    reportLabel: String,
    open: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxWidth().pointerInput(turn.key) { longPressBeforeChildren(open) }) {
        Box(
            modifier =
                Modifier
                    .matchParentSize()
                    .testTag(AgentTags.reportHost(turn.key))
                    .semantics {
                        contentDescription = ui.texts.text(CARD_REPLY_KEY)
                        onLongClick(reportLabel) { open().let { true } }
                        customActions = listOf(CustomAccessibilityAction(reportLabel) { open().let { true } })
                    },
        )
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            turn.cards.forEach { card -> AgentCard(card, s, controller, ui) }
        }
    }
}

/** 正文的举报操作宿主：长按打开举报半屏，读屏「更多操作 → 举报」（G29、G54）；[open] 为 null（不可举报）时只占满宽度。 */
@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.reportHost(
    key: String,
    label: String,
    open: (() -> Unit)?,
): Modifier =
    if (open == null) {
        fillMaxWidth()
    } else {
        fillMaxWidth()
            .testTag(AgentTags.reportHost(key))
            .combinedClickable(onClickLabel = null, onLongClickLabel = label, onLongClick = open, onClick = {})
            .semantics { customActions = listOf(CustomAccessibilityAction(label) { open().let { true } }) }
    }

/**
 * 卡片区的长按（R2-06）：在 Initial 阶段先于卡片按钮看到按下；按住超过长按时长、没有移出触摸范围 → 打开举报并吃掉这次手势剩下的事件（松手不再当成卡片按钮的点击）。
 * 提前松手或移动的照常交给卡片。
 */
private suspend fun PointerInputScope.longPressBeforeChildren(open: () -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val ended =
            withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                var gone = false
                while (!gone) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                    gone =
                        change == null || !change.pressed || (change.position - down.position).getDistance() > viewConfiguration.touchSlop
                }
                true
            }
        if (ended == null) {
            open()
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
}

/** 工具状态（03 §7.2）：进行中带转圈；结束 / 失败折叠为一行，只显示 display_text。 */
@Composable
private fun ToolRow(tool: AgentTool) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        when {
            tool.running -> {
                CircularProgressIndicator(
                    color = CouliColors.textSecondary,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(CouliSizes.iconTiny),
                )
            }

            tool.phase == AgentTool.PHASE_FAILED -> {
                Icon(
                    CouliIcons.alert,
                    contentDescription = null,
                    tint = CouliColors.statusWarningText,
                    modifier = Modifier.size(CouliSizes.iconTiny),
                )
            }

            else -> {
                Icon(
                    CouliIcons.check,
                    contentDescription = null,
                    tint = CouliColors.textSecondary,
                    modifier = Modifier.size(CouliSizes.iconTiny),
                )
            }
        }
        Text(text = tool.displayText, style = CouliTypography.footnote, color = CouliColors.textSecondary)
    }
}

/** 受限文本（03 §7.3，G23）：段落、加粗、无序列表；不渲染链接、图片、HTML，文字一律不可点（Core 已剥离 URL 与口令）。 */
@Composable
private fun TextBlock(block: AgentTextBlock) {
    val text = annotated(block)
    if (block.kind == AgentTextBlockKind.LIST_ITEM) {
        Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            Text(text = BULLET, style = CouliTypography.body, color = CouliColors.textPrimary, modifier = Modifier.clearAndSetSemantics { })
            Text(text = text, style = CouliTypography.body, color = CouliColors.textPrimary)
        }
    } else {
        Text(text = text, style = CouliTypography.body, color = CouliColors.textPrimary)
    }
}

private fun annotated(block: AgentTextBlock): AnnotatedString =
    buildAnnotatedString {
        block.spans.forEach { span ->
            if (span.bold) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(span.text) } else append(span.text)
        }
    }

/** 错误区（G24、G26）：统一文案（5xxxx 带 trace6）+【重试】/【新对话】/【去搜索】/【登录】【绑定手机号】；按钮受限流与同意闸门控制。 */
@Composable
private fun ErrorBlock(
    key: String,
    error: AgentErrorView,
    s: AgentSnapshot,
    controller: AgentController,
    ui: AgentPageUi,
) {
    val texts = ui.texts
    Column(
        modifier = Modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        if (error.text.isNotEmpty()) Text(text = error.text, style = CouliTypography.body, color = CouliColors.textPrimary)
        if (error.quotaHint.isNotEmpty()) Text(text = error.quotaHint, style = CouliTypography.footnote, color = CouliColors.textSecondary)
        if (error.searchHint.isNotEmpty()) {
            Text(
                text = error.searchHint,
                style = CouliTypography.footnote,
                color = CouliColors.textSecondary,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
        ) {
            error.retry?.let { retry ->
                // APP-10b G24、鸿蒙 R2-06：断线重载与【刷新】受读取闸门控制，同键重发 / 新消息受发送闸门控制
                val reading = retry.mode == AgentRetryMode.RELOAD || retry.mode == AgentRetryMode.REFRESH
                CouliButton(
                    text = texts.text(if (retry.mode == AgentRetryMode.REFRESH) "agent.refresh" else "state.retry"),
                    onClick = { controller.retry(retry) },
                    enabled =
                        !(if (reading) s.readLimited else s.limited) && !s.sending &&
                            s.consentGate == com.couli.core.agent.AgentConsentGate.CLEAR,
                    variant = CouliButtonVariant.SECONDARY,
                    size = CouliButtonSize.COMPACT,
                    modifier = Modifier.testTag(AgentTags.retry(key)),
                )
            }
            error.newChat?.let { page ->
                CouliButton(
                    text = texts.text("agent.new_chat"),
                    onClick = { controller.newChat(page) },
                    variant = CouliButtonVariant.SECONDARY,
                    size = CouliButtonSize.COMPACT,
                    modifier = Modifier.testTag(AgentTags.newChatError(key)),
                )
            }
            error.search?.let { tap ->
                CouliButton(
                    text = tap.label,
                    onClick = { controller.tap(tap) },
                    variant = CouliButtonVariant.SECONDARY,
                    size = CouliButtonSize.COMPACT,
                    modifier = Modifier.testTag(AgentTags.search(key)),
                )
            }
            error.upgrade?.let { tap ->
                CouliButton(
                    text = tap.label,
                    onClick = { controller.tap(tap) },
                    size = CouliButtonSize.COMPACT,
                    modifier = Modifier.testTag(AgentTags.upgrade(key)),
                )
            }
        }
        // AgentDisconnected 稿：「已生成的内容保留在上面，点「重试」继续查询」
        if (error.hint.isNotEmpty()) Text(text = error.hint, style = CouliTypography.footnote, color = CouliColors.textSecondary)
    }
}

/** 一张卡（03 §7.4）：已注册且合 schema 的按类型画；未知 / 不合 schema / 版本过高只显示 fallback_text（纯文字、不可点，G09）。 */
@Composable
private fun AgentCard(
    v: AgentCardView,
    s: AgentSnapshot,
    controller: AgentController,
    ui: AgentPageUi,
) {
    val tag = Modifier.testTag(AgentTags.card(v.card.cardId))
    if (!v.card.known) {
        // 所有 fallback_text 一律经受限渲染器（03 §7.2、§7.3，BR-AI-06，Android R1-06）：先剥 URL / scheme / 口令再分块；纯文字、不可点、不附按钮
        Column(
            modifier = tag.fillMaxWidth().couliCard().padding(CouliSpacing.space3),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        ) {
            AgentText.render(v.card.fallbackText).forEach { TextBlock(it) }
        }
        return
    }
    when (v.card.type) {
        AgentCardType.PRODUCT_LIST, AgentCardType.REBATE_QUOTE -> ProductsCard(v, s, controller, ui, tag)
        AgentCardType.PAGE_GUIDE -> GuideCard(v, controller, tag)
        AgentCardType.EARNINGS_SUMMARY -> v.earnings?.let { EarningsCard(v, it, controller, ui, tag) }
        AgentCardType.ORDER_STATUS -> OrderCard(v, s, controller, ui, tag)
        AgentCardType.AUTH_REQUIRED, AgentCardType.HANDOFF -> AccessCard(v, controller, tag)
        else -> InfoCard(v, s, controller, tag)
    }
}

/**
 * 页面引导卡（D31）：左侧图标（与「我的」宫格同名入口同一个）+ 说明句 + 通栏按钮。按钮只在用户点击时经 Router 打开（agent_card 来源、空参数，brief §0 第 1 条）；
 * 按钮上显示「去看看」，读屏读完整名称「去看看，提现记录」。没有按钮票据时只有说明句。
 */
@Composable
private fun GuideCard(
    v: AgentCardView,
    controller: AgentController,
    modifier: Modifier,
) {
    ActionCard(
        icon = guideIcon(AgentJson.stringOf(v.card.data["route"])),
        title = "",
        body = v.guideText,
        tap = v.guide,
        buttonTag = AgentTags.guide(v.card.cardId),
        controller = controller,
        modifier = modifier,
    )
}

/** 引导卡的图标：六个可引导的页面各一个，取「我的」宫格同名入口的图标与颜色；名单外的不画图标。 */
@Composable
private fun guideIcon(route: String?): CardIcon? =
    when (route) {
        "Wallet" -> CardIcon(CouliIcons.wallet)
        "WithdrawRecords" -> CardIcon(AgentIcons.bank, CouliColors.brandPrimary)
        "AuthManage" -> CardIcon(CouliIcons.shieldCheck)
        "OrderList" -> CardIcon(AgentIcons.receipt)
        "InviteShare" -> CardIcon(CouliIcons.gift, CouliColors.brandPrimary)
        "Messages" -> CardIcon(CouliIcons.bell)
        else -> null
    }

/** 卡片左侧的图标与颜色（装饰，读屏跳过）；[tint] 为 null 时用主文字色。 */
private data class CardIcon(
    val image: ImageVector,
    val tint: Color? = null,
)

/** 引导、登录、绑手机、联系客服共用的版式：圆角方块图标 + 标题（可以没有）+ 正文 + 通栏按钮。 */
@Suppress("LongParameterList") // 一张卡的各部分逐项给
@Composable
private fun ActionCard(
    icon: CardIcon?,
    title: String,
    body: String,
    tap: AgentTap?,
    buttonTag: String,
    controller: AgentController,
    modifier: Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
            icon?.let {
                Box(
                    modifier =
                        Modifier
                            .size(CouliSpacing.space10)
                            .background(CouliColors.backgroundMuted, RoundedCornerShape(CouliRadius.small)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        it.image,
                        contentDescription = null,
                        tint = it.tint ?: CouliColors.textPrimary,
                        modifier = Modifier.size(CouliSizes.iconMedium),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                if (title.isNotEmpty()) Text(text = title, style = CouliTextStyles.bodySemibold, color = CouliColors.textPrimary)
                if (body.isNotEmpty()) {
                    val style = if (title.isEmpty()) CouliTypography.body else CouliTypography.footnote
                    Text(text = body, style = style, color = if (title.isEmpty()) CouliColors.textPrimary else CouliColors.textSecondary)
                }
            }
        }
        tap?.let {
            CouliButton(
                text = it.text,
                onClick = { controller.tap(it) },
                variant = CouliButtonVariant.SECONDARY,
                accessibilityLabel = it.label,
                modifier = Modifier.fillMaxWidth().testTag(buttonTag),
            )
        }
    }
}

/**
 * 收益卡（D32，G31 无高保真稿：钱包汇总的字号与颜色——两列金额 + 一行提现摘要 + 两个按钮）。实时形状：可提现余额、预估收益 +「最早预计 X 月结算」（逾期附
 * 「入账核对中」）、最近一笔提现的主状态标题 + 申请金额、「更新于 HH:mm」；历史形状：agent.earnings.history + 两个按钮，没有任何金额（G13）。金额隐藏时三处
 * 「****」，读屏读「金额已隐藏」不读数字（G14）。不显示净额、税费、原因、时效（R-06）。
 */
@Composable
private fun EarningsCard(
    v: AgentCardView,
    e: EarningsView,
    controller: AgentController,
    ui: AgentPageUi,
    modifier: Modifier,
) {
    val texts = ui.texts
    val hidden = texts.text("agent.draft.amount_hidden")

    fun spoken(value: String?) = if (e.masked) hidden else value.orEmpty()
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .couliCard()
                .padding(CouliSpacing.space3)
                .testTag(AgentTags.earnings(v.card.cardId)),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        if (e.shape == EarningsShape.LIVE) {
            Text(text = texts.text("agent.draft.earnings.title"), style = CouliTypography.footnote, color = CouliColors.textSecondary)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space6),
                verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
            ) {
                AmountColumn(texts.text("agent.draft.earnings.withdrawable"), e.withdrawable.orEmpty(), spoken(e.withdrawable), null)
                AmountColumn(
                    texts.text("agent.draft.earnings.estimated"),
                    e.estimatedTotal.orEmpty(),
                    spoken(e.estimatedTotal),
                    AgentDraftTexts.earningsCredit(e.creditPeriod, e.creditOverdue).takeIf(String::isNotEmpty),
                )
            }
            if (e.latestWithdrawalShown) {
                val applied = texts.text("agent.earnings.applied_amount")
                val line =
                    listOfNotNull(
                        texts.text("agent.earnings.last_withdrawal"),
                        e.latestTitle,
                        "$applied ${e.appliedAmount.orEmpty()}",
                    ).joinToString(AgentDraftTexts.LINE_SEPARATOR)
                val spokenLine =
                    listOfNotNull(
                        texts.text("agent.earnings.last_withdrawal"),
                        e.latestTitle,
                        "$applied ${spoken(e.appliedAmount)}",
                    ).joinToString(AgentDraftTexts.SPOKEN_SEPARATOR)
                // 判据 1：最近一笔提现摘要里的金额经共用整段数字件，整段不断
                WholeNumberText(
                    text = line,
                    style = CouliTypography.footnote,
                    color = CouliColors.textPrimary,
                    textModifier = Modifier.semantics { contentDescription = spokenLine },
                )
            }
            e.updatedAt?.let {
                Text(
                    text = AgentDraftTexts.format("agent.earnings.updated_at", mapOf("time" to it)),
                    style = CouliTypography.caption,
                    color = CouliColors.textSecondary,
                )
            }
        } else {
            Text(text = texts.text(e.historyTextKey.orEmpty()), style = CouliTypography.body, color = CouliColors.textPrimary)
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
        ) {
            v.earningsTaps.forEach { tap ->
                CouliButton(
                    text = tap.label,
                    onClick = { controller.tap(tap) },
                    variant = CouliButtonVariant.SECONDARY,
                    size = CouliButtonSize.COMPACT,
                    modifier = Modifier.testTag(AgentTags.earningsButton(v.card.cardId, tap.route)),
                )
            }
        }
    }
}

/** 一格金额（钱包汇总口径：标签 caption 灰、数值 amountTitle 墨棕；放不下换行，不截断）。 */
@Composable
private fun AmountColumn(
    label: String,
    value: String,
    spoken: String,
    note: String?,
) {
    Column(
        modifier =
            Modifier.semantics(mergeDescendants = true) {
                contentDescription =
                    listOfNotNull(label, spoken, note).joinToString(AgentDraftTexts.SPOKEN_SEPARATOR)
            },
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        Text(text = label, style = CouliTypography.caption, color = CouliColors.textSecondary)
        WholeNumberText(text = value, style = CouliTextStyles.amountTitle, color = CouliColors.textPrimary)
        note?.let { Text(text = it, style = CouliTypography.caption, color = CouliColors.textSecondary) }
    }
}

/** 登录、绑手机、平台授权、联系客服（规格 app-agent-chat-orders §2「同一图标 + 标题 + 按钮版式」）；平台授权卡没有起草标题与图标。 */
@Composable
private fun AccessCard(
    v: AgentCardView,
    controller: AgentController,
    modifier: Modifier,
) {
    val handoff = v.card.type == AgentCardType.HANDOFF
    val icon =
        when {
            handoff -> {
                CardIcon(CouliIcons.headset)
            }

            else -> {
                when (AgentJson.stringOf(v.card.data["reason"])) {
                    "login" -> CardIcon(CouliIcons.user)
                    "bind_phone" -> CardIcon(AgentIcons.phone)
                    else -> null
                }
            }
        }
    ActionCard(
        icon = icon,
        title = v.title,
        body = v.lines.joinToString("\n"),
        tap = if (handoff) v.handoff else v.auth,
        buttonTag = if (handoff) AgentTags.handoff(v.card.cardId) else AgentTags.auth(v.card.cardId),
        controller = controller,
        modifier = modifier,
    )
}

/** 订单卡（规格 app-agent-chat-orders §2）：平台标签 + 标题 + 状态、原因、预估返、预计月份 +【查看订单】。整张卡不可点，读屏只有一个入口。 */
@Composable
private fun OrderCard(
    v: AgentCardView,
    s: AgentSnapshot,
    controller: AgentController,
    ui: AgentPageUi,
    modifier: Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        BadgedTitle(
            platformName = v.platformName,
            title = v.title,
            style = CouliTextStyles.bodySemibold,
            platformCode = v.platformCode,
        )
        InfoLines(v)
        AmountLine(v, s, ui)
        v.order?.let { tap ->
            CouliButton(
                text = tap.text,
                onClick = { controller.tap(tap) },
                variant = CouliButtonVariant.TEXT,
                size = CouliButtonSize.COMPACT,
                accessibilityLabel = tap.label,
                modifier = Modifier.align(Alignment.End).testTag(AgentTags.order(v.card.cardId)),
            )
        }
    }
}

/** 判据 1（D10-1249）：正文行（含旧订单草稿卡「订单号 {号码}」）经共用整段数字件，号码整段不断。 */
@Composable
private fun InfoLines(v: AgentCardView) {
    v.lines.forEach { WholeNumberText(text = it, style = CouliTypography.footnote, color = CouliColors.textPrimary) }
}

/** 判据 1：金额经共用整段数字件；标签旁放不下时金额换到标签下一行独占整行。金额隐藏时读屏读「金额已隐藏」。 */
@Composable
private fun AmountLine(
    v: AgentCardView,
    s: AgentSnapshot,
    ui: AgentPageUi,
) {
    val amount = v.amountText ?: return
    val spoken = if (s.amountMasked) ui.texts.text("agent.draft.amount_hidden") else amount
    KeyValueRow(
        modifier =
            Modifier.semantics(mergeDescendants = true) {
                contentDescription = v.amountLabel + AgentDraftTexts.SPOKEN_SEPARATOR + spoken
            },
        gap = CouliSpacing.space2,
    ) {
        Text(text = v.amountLabel, style = CouliTypography.footnote, color = CouliColors.textSecondary)
        WholeNumberText(text = amount, style = CouliTextStyles.amountBody, color = CouliColors.rebateText)
    }
}

/** 规则、旧订单草稿、提示卡：标题 + 正文行 + 一个按钮（旧订单草稿复用规则卡的帮助按钮）。 */
@Composable
private fun InfoCard(
    v: AgentCardView,
    s: AgentSnapshot,
    controller: AgentController,
    modifier: Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        if (v.title.isNotEmpty()) Text(text = v.title, style = CouliTextStyles.bodySemibold, color = CouliColors.textPrimary)
        InfoLines(v)
        v.rule?.let { tap ->
            CouliButton(
                text = tap.label,
                onClick = { controller.tap(tap) },
                variant = CouliButtonVariant.SECONDARY,
                size = CouliButtonSize.COMPACT,
                modifier = Modifier.testTag(AgentTags.rule(v.card.cardId)),
            )
        }
        if (v.chips.isNotEmpty()) ChipRow(v.chips, enabled = s.canCompose, scope = "card_${v.card.cardId}", onChip = controller::chip)
    }
}

/**
 * 商品卡（F-AGENT-11「与搜索结果相同的紧凑布局」）：不论几张都是单列列表卡，全部排下来（BR-AI-06）；rebate_quote 另有素材行（G22）。
 * 整组卡片下面写一次口径与披露（BR-AI-10、BR-PRICE-17），用哪几句由 Core 给。
 */
@Composable
private fun ProductsCard(
    v: AgentCardView,
    s: AgentSnapshot,
    controller: AgentController,
    ui: AgentPageUi,
    modifier: Modifier,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
        v.products.forEach { p ->
            ProductItem(v.card.cardId, p, s, controller, ui, onOpen = p.detail?.let { detail -> { controller.tap(detail) } })
        }
        if (v.lines.isNotEmpty()) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(
                            CouliColors.backgroundMuted,
                            RoundedCornerShape(CouliRadius.small),
                        ).padding(CouliSpacing.space2),
                verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
            ) {
                Text(text = v.title, style = CouliTypography.caption, color = CouliColors.textSecondary)
                v.lines.forEach { Text(text = it, style = CouliTypography.footnote, color = CouliColors.textPrimary) }
            }
        }
        if (v.footerKeys.isNotEmpty()) {
            DisclaimerFooter(
                lines = disclaimerTexts(v.footerKeys, ui).map { DisclaimerLine(it) },
                modifier = Modifier.testTag(AgentTags.disclaimer(v.card.cardId)),
            )
        }
    }
}

/**
 * 一件商品：共用列表卡的内容 + 卡内的推广标识、「这个券已领完」与【换一批】（G25）。条件标记放进共用卡的标签行，取价时间写在价格下面；
 * 点 ⓘ 打开共用说明弹窗，关闭后焦点回到 ⓘ（只存开没开，不存任何商品内容）。[onOpen]：点卡看详情，为 null 时卡片不可点。
 * [variant]：AI 推荐卡，或与搜索列表相同的普通列表卡。
 */
@Suppress("LongParameterList") // 一件商品的内容与动作逐项
@Composable
internal fun ProductItem(
    cardId: String,
    p: AgentProductView,
    s: AgentSnapshot,
    controller: AgentController,
    ui: AgentPageUi,
    onOpen: (() -> Unit)?,
    variant: ProductCardVariant = ProductCardVariant.AI,
) {
    val texts = ui.texts
    val mapped: MappedProductCard = ui.mapCard(p.json)
    val override = ui.buyButton(p)
    val state = override?.state ?: if (p.buy == null) BuyButtonState.DISABLED else mapped.buyState
    val itemId = p.itemCardId
    val notes = disclaimerTexts(p.infoKeys, ui)
    val infoFocus = remember(itemId) { FocusRequester() }
    var infoOpen by rememberSaveable(itemId) { mutableStateOf(false) }
    val open =
        onOpen?.let { Modifier.clickable(role = Role.Button, onClickLabel = AgentJson.stringOf(p.json["title"]), onClick = it) } ?: Modifier
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(AgentTags.product(cardId, itemId))
                .couliCard()
                .clip(RoundedCornerShape(CouliRadius.card))
                .then(open)
                .padding(CouliSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        val buy: () -> Unit = { p.buy?.let(controller::buy) }
        // 购买流程换了按钮的字（【复制淘口令】、安装说明）：照写，不拼金额；有自己动作的走它自己的
        val words = override?.text?.takeIf { state == BuyButtonState.NORMAL }
        val data = words?.let { mapped.data.copy(buyBase = it) } ?: mapped.data
        ProductCardList(
            data =
                data.copy(
                    benefitTags = data.benefitTags + listOfNotNull(p.mark?.let(::markTag)),
                    // 取价时间紧跟在价格下面，与规格说明同一处
                    specNote = listOfNotNull(p.quotedNote, data.specNote).joinToString(AgentDraftTexts.LINE_SEPARATOR).ifEmpty { null },
                    disclaimer = notes,
                ),
            onBuy = override?.onClick ?: buy,
            variant = variant,
            buyState = state,
            retryLaterText = override?.text ?: mapped.retryLaterText,
            modifier = Modifier.testTag(AgentTags.buy(cardId, itemId)),
            onInfo = { infoOpen = true },
            infoFocus = infoFocus,
            framed = false,
            searchRebateOnly = mapped.offersQuoteButton,
        )
        if (p.couponGone || p.refresh != null) {
            EndWrapRow(
                modifier = Modifier.fillMaxWidth(),
                start = {
                    if (p.couponGone) {
                        Text(
                            text = texts.text("agent.coupon_gone"),
                            style = CouliTypography.footnote,
                            color = CouliColors.statusWarningText,
                        )
                    }
                },
                end = {
                    p.refresh?.let { chip ->
                        CouliButton(
                            text = chip.text,
                            onClick = { controller.chip(chip) },
                            variant = CouliButtonVariant.TEXT,
                            size = CouliButtonSize.COMPACT,
                            enabled = s.canCompose,
                            modifier = Modifier.testTag(AgentTags.refresh(cardId, itemId)),
                        )
                    }
                },
            )
        }
    }
    if (infoOpen) {
        DisclaimerNoteDialog(
            title = texts.text("card.disclaimer_title"),
            lines = notes,
            closeText = texts.text("card.disclaimer_close"),
            onDismiss = { infoOpen = false },
            restoreFocusTo = infoFocus,
        )
    }
}

/** 口径句取字与商品卡同一处（设计系统的价格口径表），佣金披露等其余句子取字典。 */
internal fun disclaimerTexts(
    keys: List<String>,
    ui: AgentPageUi,
): List<String> = keys.map { DisclaimerKeys.text(it) ?: ui.texts.text(it) }.filter(String::isNotEmpty)

/** 条件标记（BR-AI-24）：文字说明情况，放宽与待确认另带图标，不只靠颜色。 */
private fun markTag(mark: AgentMatchMark): BenefitTag =
    when (mark.tag) {
        AgentMatchMark.MATCHED -> BenefitTag(mark.text, CouliTagTone.SUCCESS)
        AgentMatchMark.RELAXED -> BenefitTag(mark.text, CouliTagTone.NEUTRAL, withInfoIcon = true)
        else -> BenefitTag(mark.text, CouliTagTone.WARNING, withInfoIcon = true)
    }

private const val USER_BUBBLE_MAX = 320
private const val CARD_REPLY_KEY = "agent.draft.a11y.card_reply"
private const val BULLET = "•"
