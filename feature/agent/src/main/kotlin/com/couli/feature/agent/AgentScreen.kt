package com.couli.feature.agent

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.agent.AgentChipTap
import com.couli.core.agent.AgentConsentGate
import com.couli.core.agent.AgentController
import com.couli.core.agent.AgentDisclaimers
import com.couli.core.agent.AgentFeedItem
import com.couli.core.agent.AgentPageTicket
import com.couli.core.agent.AgentPhase
import com.couli.core.agent.AgentRunTicket
import com.couli.core.agent.AgentSnapshot
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliToast
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.EmptyState
import com.couli.core.designsystem.ErrorState
import com.couli.core.designsystem.LocalCouliAnnouncer
import com.couli.core.designsystem.PageTitleBar
import com.couli.core.designsystem.StateAction
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * 底部 Tab「AgentChat」（APP-10，03 §7.5）：顶部保留标题、【新对话】与非空公示。空对话显示欢迎横幅与示例列表卡，有消息后按时间顺序展示和读屏。
 * 底部快捷胶囊可横滑（让 AI 查返利、查订单、订单帮助、查余额），输入框旁的发送图标在发送中换成【停止】。读屏开启时只播报文字，用户可点「回到底部」。
 * 「未开放」态（G01）不显示输入框、不弹同意框、不发请求。数据、票据与文字由 Core 的 [AgentController] 和页面注入的 [AgentPageUi] 提供。
 *
 * 回调捕获**渲染时取出的普通不可变值**（APP-09 第 63 条）：票据从这一次的快照里取出再交给 [controller]；[controller] 是这个页面实例构造时那一个（App 按控制器编号
 * 整块重建），旧回调只会打到已作废的旧控制器、被它拒绝，不会转交新控制器（APP-11 第 1 条）。大屏内容区限宽 600dp 居中（03 §10.4）。
 */
@Suppress("CyclomaticComplexMethod", "ComplexCondition") // 页面骨架按阶段逐项组合
@Composable
fun AgentScreen(
    controller: AgentController,
    ui: AgentPageUi,
) {
    val s by controller.snapshot.collectAsStateWithLifecycle()
    val visible by ui.visible.collectAsStateWithLifecycle()
    val blocked by ui.blocked.collectAsStateWithLifecycle()
    val texts = ui.texts
    Box(modifier = Modifier.fillMaxSize().background(CouliColors.backgroundCanvas), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier =
                Modifier
                    .widthIn(max = CONTENT_MAX_WIDTH.dp)
                    .fillMaxSize()
                    .statusBarsPadding()
                    .imePadding()
                    .testTag(AgentTags.PAGE),
        ) {
            val ready = s.phase == AgentPhase.READY && !ui.readonly
            Header(s, ready, controller, ui)
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    // 只读打开、基本模式、还没取到会话：留空（不发请求）
                    ui.readonly || s.phase == AgentPhase.BLOCKED || s.phase == AgentPhase.IDLE -> {}

                    s.phase == AgentPhase.UNAVAILABLE -> {
                        EmptyState(
                            title = texts.text(UNAVAILABLE_KEY),
                            message = texts.text("agent.unavailable_hint"),
                            icon = CouliIcons.chat,
                            action = ui.openSearch?.let { open -> StateAction(texts.text(SEARCH_KEY), onClick = open) },
                            modifier = Modifier.fillMaxSize().testTag(AgentTags.UNAVAILABLE),
                        )
                    }

                    s.phase == AgentPhase.LOADING -> {
                        Box(modifier = Modifier.fillMaxSize().testTag(AgentTags.LOADING), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = CouliColors.textSecondary, modifier = Modifier.size(CouliSpacing.space8))
                        }
                    }

                    s.phase == AgentPhase.LOAD_FAILED -> {
                        val page = s.page
                        // 整页加载失败的【重试】受读取闸门控制（G24、鸿蒙 R2-06）
                        ErrorState(
                            title = s.loadErrorText,
                            retry = StateAction(texts.text(RETRY_KEY), enabled = !s.readLimited) { controller.retryLoad(page) },
                            modifier = Modifier.fillMaxSize().testTag(AgentTags.LOAD_FAILED),
                        )
                    }

                    s.phase == AgentPhase.CONSENT_DECLINED -> {
                        ConsentDeclined(s, controller, ui)
                    }

                    s.feed.isEmpty() -> {
                        Welcome(s, controller, ui)
                    }

                    else -> {
                        MessageList(s, controller, ui)
                    }
                }
            }
            ui.purchaseBanner()
            // 会话已结束 / 已过期（G09、历史 30504）：error.30504 +【新对话】
            if (ready) SessionEndedBanner(s, controller, texts)
            if (ready) Composer(s, controller, ui)
        }
        // 举报半屏（G29，AgentReport 稿）：页面可见才组合；离开（切 Tab、被覆盖）时 Core 已关闭本实例
        ReportSheetHost(s, controller, texts, visible)
        ToastHost(ui)
        // 同意弹窗（共性第 5 条，APP-11 第 3、18、21 条）：只在「票据仍是此刻那一张、页面可见、没有阻挡层」时组合；不满足时不组合（不提交、不算拒绝），
        // 条件恢复后按同一张票据再显示。系统模态：系统返回先关它、读屏只读弹窗内容
        val consent = s.consent
        if (consent != null && visible && !blocked && controller.consentShowable(consent, blocked)) {
            AgentConsentDialog(consent, controller, texts)
        }
        ui.purchaseOverlay()
    }
}

@Composable
private fun Header(
    s: AgentSnapshot,
    ready: Boolean,
    controller: AgentController,
    ui: AgentPageUi,
) {
    val texts = ui.texts
    Column(
        modifier = Modifier.fillMaxWidth().background(CouliColors.backgroundCanvas).padding(vertical = CouliSpacing.space1),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        // 【新对话】放在标题栏旁边：标题栏按自己分到的宽度量标题，大字号换行时栏高才够
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = CouliSpacing.space1),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PageTitleBar(title = texts.text(NAME_KEY), modifier = Modifier.weight(1f))
            if (ready) {
                val page = s.page
                CouliButton(
                    text = texts.text(NEW_CHAT_KEY),
                    onClick = { controller.newChat(page) },
                    variant = CouliButtonVariant.TEXT,
                    size = CouliButtonSize.COMPACT,
                    leadingIcon = CouliIcons.chat,
                    modifier = Modifier.testTag(AgentTags.NEW_CHAT),
                )
            }
        }
        if (s.filingText.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = CouliSpacing.space4).testTag(AgentTags.FILING),
                horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
            ) {
                s.filingText.lines().forEach { line ->
                    Text(text = line, style = CouliTypography.caption, color = CouliColors.textSecondary)
                }
            }
        }
        // 佣金披露常驻页面顶部（BR-AI-10 ①），放不下就换行
        if (ready) {
            Text(
                text = texts.text(AgentDisclaimers.COMMISSION),
                style = CouliTypography.caption,
                color = CouliColors.textSecondary,
                modifier = Modifier.padding(horizontal = CouliSpacing.space4).testTag(AgentTags.COMMISSION),
            )
        }
    }
}

/** 【暂不使用】、同意记录失败、迟到的 AI 10004 之后：说明 +【重新同意】（G17，BR-ID-14：App 其他功能不受影响，不切 Tab、不出栈）。 */
@Composable
private fun ConsentDeclined(
    s: AgentSnapshot,
    controller: AgentController,
    ui: AgentPageUi,
) {
    val texts = ui.texts
    val page = s.page
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(
                    rememberScrollState(),
                ).padding(CouliSpacing.space6)
                .testTag(AgentTags.CONSENT_DECLINED),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space4, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = texts.text(if (s.consentFailed) "agent.draft.consent.failed" else "agent.draft.consent.declined"),
            style = CouliTypography.body,
            color = CouliColors.textPrimary,
        )
        CouliButton(
            text = texts.text("agent.draft.consent.reagree"),
            onClick = { controller.consentReopen(page) },
            enabled = s.consentGate == AgentConsentGate.REFUSED,
            modifier = Modifier.fillMaxWidth().testTag(AgentTags.REAGREE),
        )
    }
}

/**
 * 消息列表（03 §7.5，G30）：用户没有上滑时跟随新内容（离底部超过一屏 1/4 视为已上滑，代拟），上滑后显示「回到底部」；读屏开启时一律不自动滚动，新内容只播报
 * 文字（不播报卡片与金额，APP-11 第 14、20 条）。滚动位置只在内存里保留（[AgentPageMemory]）。
 */
@Suppress("CyclomaticComplexMethod", "ComplexCondition") // 跟随、读屏、回到底部逐项
@Composable
private fun MessageList(
    s: AgentSnapshot,
    controller: AgentController,
    ui: AgentPageUi,
) {
    val reader by ui.screenReader.collectAsStateWithLifecycle()
    val page = s.page
    val (index, offset) = remember(page) { ui.memory.scrollFor(page) }
    val list = rememberLazyListState(index, offset)
    // 跟随状态随阅读位置一起保存恢复（Android R1-08、APP-12 第 27 条）：恢复到上滑过的位置时不重新开启跟随
    var follow by remember(page) { mutableStateOf(ui.memory.followFor(page)) }
    DisposableEffect(list, page) {
        onDispose { ui.memory.saveScroll(page, list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset, follow) }
    }
    // 是否在底部：还没布局（没有可见条目）时为未知（null），不据此改跟随状态
    val atBottomOrNull by remember(list) {
        derivedStateOf {
            val info = list.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            val slack = (info.viewportEndOffset - info.viewportStartOffset) / BOTTOM_SLACK_DIVISOR
            when {
                last == null -> if (info.totalItemsCount == 0) true else null
                else -> last.index >= info.totalItemsCount - 1 && last.offset + last.size - info.viewportEndOffset <= slack
            }
        }
    }
    val atBottom = atBottomOrNull != false
    // 只有用户拖动才算「上滑」（程序滚动不改跟随状态）；回到底部（不论怎么回去的）恢复跟随
    val dragged by list.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(atBottomOrNull, dragged) {
        val bottom = atBottomOrNull ?: return@LaunchedEffect
        if (dragged || bottom) follow = bottom
    }
    var announcedText by remember(page) { mutableStateOf("") }
    val announcer = LocalCouliAnnouncer.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    // 最后一条长高（流式文字、字号变化、图片就绪）时跟随中的列表也要到底
    val lastSize by remember(list) {
        derivedStateOf {
            list.layoutInfo.visibleItemsInfo
                .lastOrNull()
                ?.size ?: 0
        }
    }
    // 唯一的自动滚动路径（Android R1-07，A10）：读屏开启时一律不自动滚动，只播报文字；「回到底部」按钮是用户主动滚动，单独在点击里发起
    val newest = s.clips.lastOrNull()
    LaunchedEffect(s.revision, reader, lastSize) {
        // 用户自己点出来的一块要看得见：上滑着也滚到底
        if (newest != null && ui.memory.clipArrived(newest.id) && newest.manual) follow = true
        val finished = ui.memory.newlyFinished(s.clips)
        // 刚点了购买却买不了：那一条在末尾，要带到眼前
        val gone = ui.memory.newlyGone(s.gone)
        if (gone.isNotEmpty()) follow = true
        if (reader) {
            (finished.map(::clipAnnouncement) + gone.map(::goneAnnouncement)).forEach {
                announcer?.announce(it)
                    ?: view.announceForAccessibility(it)
            }
            if (s.announcement.isNotEmpty() && s.announcement != announcedText) {
                announcedText = s.announcement
                announcer?.announce(s.announcement) ?: view.announceForAccessibility(s.announcement)
            }
            return@LaunchedEffect
        }
        if (follow && s.feed.isNotEmpty()) list.scrollToBottom(s.feed.lastIndex, animated = false)
    }
    // 再点一次底栏的 AI：和用户自己上滑一样停止跟随，之后的新内容不把页面拉回底部
    LaunchedEffect(list, ui.scrollToTop) {
        ui.scrollToTop.collectLatest {
            if (!list.canScrollBackward) return@collectLatest
            follow = false
            list.animateScrollToItem(0)
        }
    }
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize().testTag(AgentTags.LIST),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space4),
            contentPadding =
                PaddingValues(CouliSpacing.space4),
        ) {
            // 向上翻页（G08）：顶端一行「加载更早的消息」/「没有更早的消息」
            if (s.hasEarlier || s.earlierLoading || s.historyExhausted) item(key = EARLIER_ITEM_KEY) { EarlierRow(s, controller, ui.texts) }
            items(s.feed, key = { it.key }) { item ->
                when (item) {
                    is AgentFeedItem.Turn -> AgentTurnItem(item.turn, s, controller, ui)
                    is AgentFeedItem.Clip -> ClipBlock(item.clip, s, controller, ui)
                    is AgentFeedItem.Gone -> GoneBlock(item.gone, s, controller, ui)
                }
            }
        }
        // 第一条消息进入可见区（滚到顶部）：取更早一页（一次只在途一页；读取闸门期间不取，G08）
        val atTop by remember(list) { derivedStateOf { list.firstVisibleItemIndex == 0 && list.layoutInfo.totalItemsCount > 0 } }
        LaunchedEffect(atTop, s.hasEarlier, s.earlierLoading, s.readLimited, s.earlierError) {
            if (atTop && s.hasEarlier && !s.earlierLoading && !s.readLimited && s.earlierError.isEmpty() && list.isScrollInProgress) {
                controller.loadEarlier(page)
            }
        }
        if (!atBottom) {
            SmallFloatingActionButton(
                onClick = {
                    // 用户主动回到底部：在点击里直接发起滚动（不经自动跟随的 Effect），之后恢复跟随
                    follow = true
                    val last = s.feed.lastIndex
                    if (last >= 0) scope.launch { list.scrollToBottom(last, animated = true) }
                },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = CouliSpacing.space2).testTag(AgentTags.BACK_TO_BOTTOM),
                shape = CircleShape,
                containerColor = CouliColors.backgroundSurface,
                contentColor = CouliColors.textPrimary,
            ) {
                Icon(
                    CouliIcons.chevronDown,
                    contentDescription = ui.texts.text(BACK_KEY),
                    modifier = Modifier.size(CouliSizes.iconMedium),
                )
            }
        }
    }
}

/**
 * 快捷胶囊与输入框（G29、G30）：粘贴查返利直接识别、不动草稿（BR-ID-16），查订单和查余额按普通消息发送，订单帮助只跳页。输入只写进渲染时的对话票据（APP-09 第 59 条）。
 * 发送中、42901 禁用期、AI 同意没记录成功、额度用完或会话只读时，会发消息的胶囊和发送键置灰，【订单帮助】不受影响。
 * 超过 500 字不允许发送，Core 会再拦一次。
 */
@Composable
private fun Composer(
    s: AgentSnapshot,
    controller: AgentController,
    ui: AgentPageUi,
) {
    val texts = ui.texts
    val page = s.page
    val stop: AgentRunTicket? = s.stop
    val enabled = s.canCompose
    var draft by remember(page) { mutableStateOf(ui.memory.draftFor(page)) }

    fun write(text: String) {
        draft = text
        ui.memory.setDraft(page, text)
    }

    fun submit() {
        if (controller.send(page, draft)) write("")
    }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(CouliColors.backgroundCanvas)
                .padding(vertical = CouliSpacing.space2),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        s.contextLabelKey?.let { key ->
            Text(
                text = texts.text(key),
                style = CouliTypography.caption,
                color = CouliColors.textSecondary,
                modifier =
                    Modifier
                        .padding(horizontal = CouliSpacing.space4)
                        .background(CouliColors.backgroundMuted, RoundedCornerShape(CouliRadius.pill))
                        .padding(horizontal = CouliSpacing.space2, vertical = CouliSpacing.space1)
                        .testTag(AgentTags.CONTEXT),
            )
        }
        ComposerTools(s, controller, ui)
        Row(
            modifier = Modifier.padding(horizontal = CouliSpacing.space4),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        ) {
            val placeholder = texts.text(if (s.quotaExhausted) "agent.quota.input_disabled" else "agent.input_placeholder")
            MessageField(
                value = draft,
                onValueChange = ::write,
                // 只读会话（G09）同样禁用
                enabled = !s.quotaExhausted && s.consentGate == AgentConsentGate.CLEAR && !s.readOnly,
                placeholder = placeholder,
                onSend = ::submit,
                modifier = Modifier.weight(1f),
            )
            if (stop != null) {
                CouliButton(
                    text = texts.text("agent.stop"),
                    onClick = { controller.stop(stop) },
                    variant = CouliButtonVariant.SECONDARY,
                    size = CouliButtonSize.COMPACT,
                    modifier = Modifier.testTag(AgentTags.STOP),
                )
            } else {
                SendButton(label = texts.text("agent.send"), enabled = enabled && draft.isNotBlank(), onClick = ::submit)
            }
        }
    }
}

/**
 * 输入框：Material 3 描边输入框的外框与占位，颜色、圆角和高度取本应用的（48 起，最多 4 行）。共用的 CouliTextField 限不了行数，
 * 外部修饰符也挂不到真正的输入框上，所以这里直接用 Material 3 的装饰。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MessageField(
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    placeholder: String,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val colors =
        OutlinedTextFieldDefaults.colors(
            focusedContainerColor = CouliColors.backgroundSurface,
            unfocusedContainerColor = CouliColors.backgroundSurface,
            disabledContainerColor = CouliColors.backgroundMuted,
            focusedBorderColor = CouliColors.borderActive,
            unfocusedBorderColor = CouliColors.borderControl,
            disabledBorderColor = CouliColors.borderSubtle,
            focusedPlaceholderColor = CouliColors.textSecondary,
            unfocusedPlaceholderColor = CouliColors.textSecondary,
            disabledPlaceholderColor = CouliColors.textSecondary,
        )
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
        textStyle = CouliTypography.body.copy(color = if (enabled) CouliColors.textPrimary else CouliColors.textSecondary),
        cursorBrush = SolidColor(CouliColors.brandPrimary),
        maxLines = INPUT_MAX_LINES,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { onSend() }),
        interactionSource = interaction,
        modifier =
            modifier
                .heightIn(min = CouliSizes.touchTarget)
                .testTag(AgentTags.INPUT)
                .semantics { contentDescription = placeholder },
        decorationBox = { inner ->
            OutlinedTextFieldDefaults.DecorationBox(
                value = value,
                innerTextField = inner,
                enabled = enabled,
                singleLine = false,
                visualTransformation = VisualTransformation.None,
                interactionSource = interaction,
                placeholder = { Text(text = placeholder, style = CouliTypography.body) },
                colors = colors,
                contentPadding = PaddingValues(horizontal = CouliSpacing.space3, vertical = CouliSpacing.space3),
                container = {
                    OutlinedTextFieldDefaults.Container(
                        enabled = enabled,
                        isError = false,
                        interactionSource = interaction,
                        colors = colors,
                        shape = RoundedCornerShape(CouliRadius.button),
                    )
                },
            )
        },
    )
}

@Composable
private fun ComposerTools(
    s: AgentSnapshot,
    controller: AgentController,
    ui: AgentPageUi,
) {
    val pasteReady by ui.pasteReady.collectAsStateWithLifecycle()
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(AgentTags.TOOLS)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = CouliSpacing.space4),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToolChip(
            text = ui.texts.text("clipboard.paste_hint.agent"),
            icon = CouliIcons.link,
            enabled = s.canPaste && pasteReady,
            onClick = ui.paste,
            modifier = Modifier.testTag(AgentTags.PASTE),
            emphasis = true,
        )
        s.ordersChip?.let { chip ->
            ToolChip(
                text = chip.text,
                icon = CouliIcons.orders,
                enabled = s.canCompose,
                onClick = { controller.chip(chip) },
                modifier = Modifier.testTag(AgentTags.ORDERS_CHIP),
            )
        }
        ui.openOrderHelp?.let { openHelp ->
            ToolChip(
                text = ui.texts.text("agent.chip.help"),
                icon = CouliIcons.info,
                enabled = true,
                onClick = openHelp,
                modifier = Modifier.testTag(AgentTags.HELP_CHIP),
            )
        }
        s.balanceChip?.let { chip ->
            ToolChip(
                text = chip.text,
                icon = CouliIcons.trend,
                enabled = s.canCompose,
                onClick = { controller.chip(chip) },
                modifier = Modifier.testTag(AgentTags.BALANCE_CHIP),
            )
        }
    }
}

/** 外层保留完整命中区，内层用同一交互源把涟漪画在胶囊内。 */
@Composable
private fun ToolChip(
    text: String,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    emphasis: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(CouliRadius.pill)
    val color =
        when {
            !enabled -> CouliColors.textSecondary
            emphasis -> CouliColors.brandEmphasis
            else -> CouliColors.textPrimary
        }
    Box(
        modifier =
            modifier
                .heightIn(min = CouliSizes.touchTarget)
                .widthIn(min = CouliSizes.touchTarget)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier =
                Modifier
                    .heightIn(min = CouliSizes.visualTarget)
                    .clip(shape)
                    .background(CouliColors.backgroundSurface)
                    .border(CouliSizes.hairline, CouliColors.borderControl, shape)
                    .indication(interaction, LocalIndication.current)
                    .padding(horizontal = CouliSpacing.space3, vertical = CouliSpacing.space1),
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(CouliSizes.iconSmall))
            Text(text = text, style = CouliTypography.footnote, color = color)
        }
    }
}

@Composable
private fun SendButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    FilledIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(CouliSizes.touchTarget).testTag(AgentTags.SEND).semantics { contentDescription = label },
        shape = RoundedCornerShape(CouliRadius.button),
        interactionSource = interaction,
        colors =
            IconButtonDefaults.filledIconButtonColors(
                containerColor = if (pressed) CouliColors.buttonPrimaryPressedBackground else CouliColors.buttonPrimaryDefaultBackground,
                contentColor = if (pressed) CouliColors.buttonPrimaryPressedText else CouliColors.buttonPrimaryDefaultText,
                disabledContainerColor = CouliColors.buttonPrimaryDisabledBackground,
                disabledContentColor = CouliColors.buttonPrimaryDisabledText,
            ),
    ) {
        Icon(AgentIcons.send, contentDescription = null, modifier = Modifier.size(CouliSizes.iconLarge))
    }
}

/** 卡片与追问使用的可换行胶囊（Core 比对话世代 / 卡片动作世代）。 */
@Composable
internal fun ChipRow(
    chips: List<AgentChipTap>,
    enabled: Boolean,
    scope: String,
    onChip: (AgentChipTap) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        chips.forEachIndexed { i, chip ->
            Chip(text = chip.text, enabled = enabled, onClick = { onChip(chip) }, modifier = Modifier.testTag(AgentTags.chip(scope, i)))
        }
    }
}

/** 胶囊按钮：最小命中区 48dp（Android），文字放不下换行。 */
@Composable
internal fun Chip(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(CouliRadius.pill)
    Box(
        modifier =
            modifier
                .heightIn(min = CouliSizes.touchTarget)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = CouliTypography.footnote,
            color = if (enabled) CouliColors.textPrimary else CouliColors.textSecondary,
            modifier =
                Modifier
                    .border(CouliSizes.hairline, CouliColors.borderControl, shape)
                    .background(CouliColors.backgroundSurface, shape)
                    .padding(horizontal = CouliSpacing.space3, vertical = CouliSpacing.space1),
        )
    }
}

/** 轻提示：显示 2 秒后消费（只认这一条的编号）。 */
@Composable
private fun ToastHost(ui: AgentPageUi) {
    val toast by ui.toast.collectAsStateWithLifecycle()
    val t = toast ?: return
    LaunchedEffect(t.id) {
        delay(TOAST_MILLIS)
        ui.consumeToast(t.id)
    }
    Box(modifier = Modifier.fillMaxSize().statusBarsPadding(), contentAlignment = Alignment.TopCenter) {
        CouliToast(
            message = t.text,
            icon = null,
            announcementId = t.id,
            modifier = Modifier.padding(top = CouliSpacing.space12).testTag(AgentTags.TOAST),
        )
    }
}

private const val CONTENT_MAX_WIDTH = 600
private const val BOTTOM_SLACK_DIVISOR = 4
private const val INPUT_MAX_LINES = 4

private const val TOAST_MILLIS = 2_000L
private const val NAME_KEY = "agent.name"
private const val NEW_CHAT_KEY = "agent.new_chat"
private const val UNAVAILABLE_KEY = "error.30501"
private const val RETRY_KEY = "state.retry"
private const val SEARCH_KEY = "agent.search"
private const val BACK_KEY = "agent.back_to_bottom"
private const val EARLIER_ITEM_KEY = "agent_earlier_row"

/** 页面票据（供卡片渲染器把对话级动作交回同一张票据）。 */
internal val AgentSnapshot.pageTicket: AgentPageTicket get() = page

/** 滚到最后一条的底部（最后一条比一屏高时也到底，G30）。 */
private suspend fun androidx.compose.foundation.lazy.LazyListState.scrollToBottom(
    lastIndex: Int,
    animated: Boolean,
) {
    if (animated) animateScrollToItem(lastIndex) else scrollToItem(lastIndex)
    scrollBy(BOTTOM_SCROLL_PX)
}

private const val BOTTOM_SCROLL_PX = 1_000_000f
