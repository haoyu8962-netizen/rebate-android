package com.couli.app.clipboard

import android.view.View
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.app.home.ClipboardSheet
import com.couli.core.clipboard.ClipboardClassifier
import com.couli.core.clipboard.ClipboardPromptBar
import com.couli.core.clipboard.ClipboardPromptInfo
import com.couli.core.clipboard.ManualPasteAction
import com.couli.core.clipboard.ParseNotice
import com.couli.core.clipboard.ParseNoticeAction
import com.couli.core.clipboard.PasteEntry
import com.couli.core.designsystem.CouliAnnouncer
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSnackbar
import com.couli.core.designsystem.CouliSnackbarHost
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.EndWrapRow
import com.couli.core.designsystem.LocalCouliAnnouncer
import com.couli.core.designsystem.SnackbarAnchor
import com.couli.core.designsystem.couliCard
import kotlinx.coroutines.delay

/** 剪贴板界面的测试标记（App 层）。 */
object ClipboardScreens {
    const val HOME_AREA = "clipboard_home_area"
    const val UNRECOGNIZED = "clipboard_unrecognized"
    const val SEARCH_BY_NAME = "clipboard_search_by_name"
    const val NOTICE = "clipboard_notice"
    const val CARD_LIST = "clipboard_card_list"
    const val CARD_PREFIX = "clipboard_card_"

    /** 手动粘贴到只有邀请内容时的邀请确认条（游客，A-R3-01）。 */
    const val INVITE_CONFIRM = "clipboard_invite_confirm"

    /** 识别半屏的骨架。 */
    const val LOADING = "clipboard_loading"

    /** 搜索页、识别半屏里没出卡的那一件与它的按钮（半屏里后接行号）。 */
    const val REFUSED = "clipboard_refused"
    const val REFUSED_ACTION = "clipboard_refused_action"
    const val SETTINGS_ROW = "clipboard_settings_row"
}

/**
 * 首页的提示条（邀请、系统分享）与手动粘贴的邀请确认条（BR-INV-04）：浮在底栏上方，不推动首页内容；没有内容时不占高度。商品直接出识别半屏，不出提示条。
 * 42901 限流中按钮置灰。
 */
@Composable
@Suppress("CyclomaticComplexMethod") // 剪贴板、邀请、分享三种提示条的文案逐项选择
fun HomeClipboardTop(
    clipboard: AppClipboard,
    modifier: Modifier = Modifier,
) {
    val prompt by clipboard.prompt.collectAsStateWithLifecycle()
    val blocked by clipboard.blocked.collectAsStateWithLifecycle()
    // 共享 busy（R1-05）：商品 parse 在途时提示条按钮与粘贴入口一起置灰
    val busy by clipboard.busy.collectAsStateWithLifecycle()
    val texts = ClipboardDraftTexts
    // 首页也是白底：浮着的条要有投影才和下面的内容分得开
    val floating =
        Modifier
            .padding(bottom = CouliSpacing.space3)
            .shadow(
                CouliSpacing.space1,
                RoundedCornerShape(CouliRadius.card),
                ambientColor = CouliColors.textPrimary,
                spotColor = CouliColors.textPrimary,
            )
    Column(
        modifier =
            modifier
                .widthIn(max = promptMaxWidth)
                .fillMaxWidth()
                .padding(horizontal = CouliSpacing.space4)
                .testTag(ClipboardScreens.HOME_AREA),
    ) {
        prompt?.let { current ->
            // 每条提示一个独立节点（按编号 key）：换成新提示时旧节点整体丢弃，旧节点上已捕获的点击 / 关闭回调只带旧编号，执行时与当前提示比较后
            // 无效果，不会转调新提示的回调（FU-CLIP 共性第 3 条、APP-09 第 63 条）
            key(current.id) {
                val invite = current.kind == ClipboardClassifier.KIND_INVITE
                val platform = current.display?.let { PromptPlatformTexts.of(it, current.share) }
                val id = current.id
                Box(modifier = floating) {
                    ClipboardPromptBar(
                        message =
                            when {
                                invite -> texts.format(INVITE_PROMPT_KEY, mapOf("invite_code" to current.inviteCode.orEmpty()))
                                platform != null && current.share -> platform.title
                                else -> texts.text(PROMPT_KEY)
                            },
                        actionText =
                            texts.text(
                                when {
                                    invite -> "clipboard.invite_prompt.action"
                                    current.share -> "clipboard.share_prompt.action"
                                    else -> "clipboard.prompt.action"
                                },
                            ),
                        // 分享条按钮读屏名与可见字一致「查返利」（分享不是粘贴）；剪贴板与邀请条的读屏名不变
                        actionLabel =
                            texts.text(
                                when {
                                    invite -> "clipboard.invite_prompt.action_label"
                                    current.share -> "clipboard.share_prompt.action"
                                    else -> "clipboard.prompt.action_label"
                                },
                            ),
                        closeLabel = texts.text("clipboard.prompt.close"),
                        // 回调绑定渲染时这条提示的编号（APP-07 共性第 18 条）
                        onAction = { clipboard.onPromptAction(id) },
                        onClose = { clipboard.onPromptClose(id) },
                        enabled = !blocked && (current.busy || !busy),
                        busy = current.busy,
                        detail = platform?.detail,
                        badge = platform?.badge,
                        messageLabel = platform?.label,
                        keepLastClause = invite,
                    )
                }
            }
        }
        InviteConfirmInline(clipboard, origin = AppClipboard::isHomeOrigin, enabled = !blocked, modifier = floating)
    }
}

/** SearchTyping「粘贴查返利」（自绘按钮 + 说明文字）；42901 禁用期置灰（执行层另在 [AppClipboard.paste] 拦）。结果绑定当前页（发起页）。 */
@Composable
fun SearchTypingPasteEntry(clipboard: AppClipboard) {
    val blocked by clipboard.blocked.collectAsStateWithLifecycle()
    val busy by clipboard.busy.collectAsStateWithLifecycle()
    PasteEntry(
        text = ClipboardDraftTexts.text("clipboard.paste_entry"),
        hint = ClipboardDraftTexts.text("clipboard.paste_entry.hint"),
        onClick = { clipboard.paste(ManualPasteAction.ENTRY_SEARCH_TYPING) },
        enabled = !blocked && !busy,
    )
}

/**
 * SearchTyping 的粘贴结果（30132 提示 +【用商品名搜索】）：挂在搜索栏下面、不随搜索阶段隐藏（A-R2-02、AC-S1-08）；只显示本页（[entryId]）
 * 发起的结果。【用商品名搜索】填进本页搜索框并搜索（[fill]），登记不依赖粘贴入口是否在显示。
 */
@Composable
fun SearchTypingPasteResult(
    clipboard: AppClipboard,
    entryId: String?,
    fill: (query: String, platform: String?) -> Unit,
) {
    LaunchedEffect(entryId, fill) { clipboard.bindSearchFill(entryId, fill) }
    val blocked by clipboard.blocked.collectAsStateWithLifecycle()
    val inset = Modifier.padding(start = CouliSpacing.space4, end = CouliSpacing.space4, top = CouliSpacing.space2)
    UnrecognizedInline(clipboard, origin = { it == entryId }, modifier = inset)
    RefusedInline(clipboard, origin = { it == entryId }, modifier = inset)
    InviteConfirmInline(clipboard, origin = { it == entryId }, enabled = !blocked, modifier = inset)
}

/**
 * 手动粘贴到只有邀请内容（游客，A-R3-01）：在发起页内联出与首页邀请提示条同一样式的确认条（文案同 clipboard.invite_prompt）；点确认记为
 * 待绑定码（APP-17c，不打开登录页），关闭即放弃。只在发起页仍是当前页时显示。
 */
@Composable
fun InviteConfirmInline(
    clipboard: AppClipboard,
    origin: (String) -> Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val result by clipboard.result.collectAsStateWithLifecycle()
    val current = result as? ClipboardResult.InviteConfirm ?: return
    if (!origin(current.origin)) return
    val texts = ClipboardDraftTexts
    val message = texts.format(INVITE_PROMPT_KEY, mapOf("invite_code" to current.code))
    // 提示条自带礼貌型实时区域（文字变了会读）；连续两次同一邀请码时文字不变，按结果编号补读一次（APP-07 共性第 33 条）
    AnnounceResult(current.id, message, surfaceAnnouncesChanges = true)
    // 共享 busy：读取或 parse 在途时确认按钮同步置灰（FU-CLIP 共性第 4 条）；按结果编号独立节点（共性第 3 条）
    val busy by clipboard.busy.collectAsStateWithLifecycle()
    key(current.id) {
        InviteConfirmBar(clipboard, current, message, enabled && !busy, modifier)
    }
}

@Composable
private fun InviteConfirmBar(
    clipboard: AppClipboard,
    current: ClipboardResult.InviteConfirm,
    message: String,
    enabled: Boolean,
    modifier: Modifier,
) {
    val texts = ClipboardDraftTexts
    Box(modifier = modifier.fillMaxWidth().testTag(ClipboardScreens.INVITE_CONFIRM)) {
        ClipboardPromptBar(
            message = message,
            actionText = texts.text("clipboard.invite_prompt.action"),
            actionLabel = texts.text("clipboard.invite_prompt.action_label"),
            closeLabel = texts.text("clipboard.prompt.close"),
            onAction = { clipboard.confirmManualInvite(current) },
            onClose = { clipboard.consumeResult(current) },
            enabled = enabled,
            keepLastClause = true,
        )
    }
}

/**
 * 识别的结果与轻提示（显示在外壳上，只在发起页仍是当前页时出现）：识别半屏，以及底部 2 秒的轻提示（[anchor] 上方，不挡底栏与邀请条）。搜索页与邀请
 * 确认条在发起页内联显示（[SearchTypingPasteResult]、[InviteConfirmInline]）。[behind]：外壳上另有弹窗，识别半屏先让到后面。
 */
@Composable
fun ClipboardResultHost(
    clipboard: AppClipboard,
    anchor: SnackbarAnchor? = null,
    behind: Boolean = false,
) {
    val result by clipboard.result.collectAsStateWithLifecycle()
    (result as? ClipboardResult.Notice)?.let { current ->
        LaunchedEffect(current) {
            delay(NOTICE_MILLIS)
            clipboard.consumeResult(current)
        }
        CouliSnackbarHost(anchor = anchor) {
            CouliSnackbar(
                message = current.text,
                icon = if (current.done) CouliIcons.check else CouliIcons.info,
                iconTint = if (current.done) CouliColors.statusSuccessText else CouliColors.textSecondary,
                announcementId = current.id,
                modifier = Modifier.testTag(ClipboardScreens.NOTICE),
            )
        }
    }
    ClipboardSheet(clipboard, behind)
}

/**
 * 30132 的提示（HomeClipboardResults-v3 ①，APP-11v A18）：白卡（圆角 16、内边距 16），左 20 信息图标 + 「这个口令暂时识别不了」+ 右侧描边次按钮【用商品名搜索】；
 * 放不下时按钮整体换到下一行靠右。只在发起页仍是当前页时显示（[origin] 与结果的发起页相同）。出现时读屏播报一次。
 */
@Composable
fun UnrecognizedInline(
    clipboard: AppClipboard,
    origin: (String) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val result by clipboard.result.collectAsStateWithLifecycle()
    // 42901 共享禁用期：【用商品名搜索】置灰（执行层另在 AppClipboard.searchByName 拦，APP-07 共性第 16 条）
    val blocked by clipboard.blocked.collectAsStateWithLifecycle()
    val current = result as? ClipboardResult.Unrecognized ?: return
    if (!origin(current.origin)) return
    // 每个新结果读一次（按结果编号，APP-07 共性第 33 条）：连续两次 30132 文字相同、视图不重建，实时区域不会再读
    AnnounceResult(current.id, current.text, surfaceAnnouncesChanges = false)
    // 按结果编号独立节点：旧节点的点击回调只带旧结果（FU-CLIP 共性第 3 条）
    key(current.id) {
        val busy by clipboard.busy.collectAsStateWithLifecycle()
        InlineResultCard(
            icon = CouliIcons.info,
            text = current.text,
            actionText = ClipboardDraftTexts.text("clipboard.search_by_name"),
            enabled = !blocked && !busy,
            onAction = { clipboard.searchByName(current) },
            modifier = modifier.testTag(ClipboardScreens.UNRECOGNIZED),
            actionModifier = Modifier.testTag(ClipboardScreens.SEARCH_BY_NAME),
        )
    }
}

/**
 * 搜索框提交识别到一件买不了的商品（FU-AND-SEARCH-LINK-SUBMIT，D10-651 ①；BR-PRICE-14、BR-PRICE-08）：与 30132 提示同一卡式，左 20 信息图标 + 那一句
 * + 右侧描边次按钮。只在发起页仍是当前页时显示；42901 禁用期与 parse 在途时置灰（执行层另在 [AppClipboard.followRefused] 拦）。出现时读屏播报一次。
 */
@Composable
fun RefusedInline(
    clipboard: AppClipboard,
    origin: (String) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val result by clipboard.result.collectAsStateWithLifecycle()
    val blocked by clipboard.blocked.collectAsStateWithLifecycle()
    val busy by clipboard.busy.collectAsStateWithLifecycle()
    val current = (result as? ClipboardResult.Refused)?.takeIf { origin(it.origin) } ?: return
    val notice = current.item.notice ?: return
    AnnounceResult(current.id, notice.text, surfaceAnnouncesChanges = false)
    key(current.id) { RefusedCard(notice, !blocked && !busy, modifier) { clipboard.followRefused(current) } }
}

/** 买不了的那一件：一句话、一个按钮，没有卡、没有价格（BR-PRICE-08 细则「无返利不出卡」）。 */
@Composable
private fun RefusedCard(
    notice: ParseNotice,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onAction: () -> Unit,
) {
    InlineResultCard(
        icon = CouliIcons.info,
        text = notice.text,
        actionText =
            when (notice.action) {
                ParseNoticeAction.SEARCH_SIMILAR -> ClipboardDraftTexts.text(SEARCH_SIMILAR_KEY)
                ParseNoticeAction.SEARCH_BY_NAME -> ClipboardDraftTexts.text("clipboard.search_by_name")
                ParseNoticeAction.RETRY, null -> null
            },
        enabled = enabled,
        onAction = onAction,
        modifier = modifier.testTag(ClipboardScreens.REFUSED),
        actionModifier = Modifier.testTag(ClipboardScreens.REFUSED_ACTION),
    )
}

/** 搜索页那一句的卡：白卡 + 左图标（装饰，读屏跳过）+ 14 主文字 + 右描边次按钮（组件库 SECONDARY 紧凑，命中区 48）；放不下时按钮换行靠右。 */
@Composable
private fun InlineResultCard(
    icon: ImageVector,
    text: String,
    actionText: String?,
    enabled: Boolean,
    onAction: () -> Unit,
    modifier: Modifier,
    actionModifier: Modifier,
) {
    EndWrapRow(
        modifier =
            modifier
                .fillMaxWidth()
                .couliCard()
                .padding(start = CouliSpacing.space4, end = CouliSpacing.space4, top = CouliSpacing.space3, bottom = CouliSpacing.space3),
        horizontalGap = CouliSpacing.space3,
        verticalGap = CouliSpacing.space2,
        start = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                Icon(icon, contentDescription = null, tint = CouliColors.textPrimary, modifier = Modifier.size(CouliSizes.iconMedium))
                Text(text = text, style = CouliTypography.footnote, color = CouliColors.textPrimary)
            }
        },
        end = {
            if (actionText != null) {
                CouliButton(
                    text = actionText,
                    onClick = onAction,
                    variant = CouliButtonVariant.SECONDARY,
                    size = CouliButtonSize.COMPACT,
                    enabled = enabled,
                    modifier = actionModifier,
                )
            }
        },
    )
}

/**
 * 按结果编号读屏播报（APP-07 共性第 33 条，iOS R3-02）：[id] 每换一次读出 [text] 一次，普通重组不重复读。
 * [surfaceAnnouncesChanges]：界面自己会读第一次出现或文字变化（弹层打开移焦到标题、礼貌型实时区域），这时只在结果被替换而文字没变时补读。
 */
@Composable
internal fun AnnounceResult(
    id: Long,
    text: String,
    surfaceAnnouncesChanges: Boolean,
) {
    val injected = LocalCouliAnnouncer.current
    val view = LocalView.current
    val last = remember { arrayOfNulls<Pair<Long, String>>(1) }
    LaunchedEffect(id) {
        val previous = last[0]
        last[0] = id to text
        val replacedSameText = previous != null && previous.first != id && previous.second == text
        if (text.isNotEmpty() && (!surfaceAnnouncesChanges || replacedSameText)) announce(injected, view, text)
    }
}

// API 36 起不推荐主动播报，但同文再提示需要立即读出（与 designsystem 的 ViewAnnouncer、iOS UIAccessibility.post 对齐）
@Suppress("DEPRECATION")
private fun announce(
    injected: CouliAnnouncer?,
    view: View,
    text: String,
) {
    if (injected != null) injected.announce(text) else view.announceForAccessibility(text)
}

/**
 * 设置页「打开 App 自动识别剪贴板」一行（Settings / SettingsGuest）：标题 17、副标题 12（纵向 2），上下内边距 8，
 * 右侧开关；读屏为开关角色，读作「名称，副标题，开关，已打开 / 已关闭」——状态由开关角色读出，副标题只作说明、
 * 不再覆盖状态描述（APP-12w-a G-S12）。设备级、默认开启（BR-ID-16 2026-10-30 版；打开、关闭都直接生效，不出弹层）；已同意隐私政策的游客也显示，基本模式与撤回同意后不显示（由调用方按隐私结论决定是否组合本行）。
 * APP-12：这一行原样挂进正式设置页的「通用」组（存储与键不变，基本模式不显示）。
 */
@Composable
fun ClipboardSettingsRow(clipboard: AppClipboard) {
    val enabled by clipboard.autoSwitch.collectAsStateWithLifecycle()
    val title = ClipboardDraftTexts.text("settings.clipboard_auto")
    val desc = ClipboardDraftTexts.text("settings.clipboard_auto.desc")
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = CouliSizes.touchTarget)
                .toggleable(value = enabled, role = Role.Switch, onValueChange = clipboard::setAutoSwitch)
                .semantics(mergeDescendants = true) {
                    toggleableState = if (enabled) ToggleableState.On else ToggleableState.Off
                }.padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2)
                .testTag(ClipboardScreens.SETTINGS_ROW),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1 / 2)) {
            Text(text = title, style = CouliTypography.body, color = CouliColors.textPrimary)
            Text(text = desc, style = CouliTypography.caption, color = CouliColors.textSecondary)
        }
        Switch(
            checked = enabled,
            onCheckedChange = null,
            colors =
                SwitchDefaults.colors(
                    checkedTrackColor = CouliColors.brandPrimary,
                    checkedThumbColor = CouliColors.backgroundSurface,
                    uncheckedTrackColor = CouliColors.backgroundMuted,
                    uncheckedThumbColor = CouliColors.backgroundSurface,
                    uncheckedBorderColor = CouliColors.borderControl,
                ),
        )
    }
}

private const val PROMPT_KEY = "clipboard.prompt"

/**
 * 提示条上的平台文字（FU-CLIP C7；K26、K28 草稿键，TODO(N-34)）：分享条标题 clipboard.share_prompt「收到分享的{平台}商品，查返利？」；第二行
 * clipboard.prompt.detail「{平台}商品链接 {缩略主机}」或 .tpwd「{平台}口令」，多个候选加 .more「等 {count} 个」；读屏整条读 clipboard.share_prompt.label
 * 「检测到{平台}商品链接，查返利」（口令为 label_tpwd）。只用缩略候选，不含路径与查询。
 */
internal class PromptPlatformTexts(
    val title: String,
    val detail: String,
    val badge: String,
    val label: String,
) {
    companion object {
        fun of(
            info: ClipboardPromptInfo,
            share: Boolean,
        ): PromptPlatformTexts {
            val texts = ClipboardDraftTexts
            val vars = mapOf("platform_name" to info.displayName, "display" to info.display.orEmpty(), "count" to info.count.toString())
            val tpwd = info.labelRaw == ClipboardPromptInfo.LABEL_TPWD || info.display == null
            var detail = texts.format(if (tpwd) "clipboard.prompt.detail.tpwd" else "clipboard.prompt.detail", vars)
            if (info.count > 1) detail += texts.format("clipboard.prompt.detail.more", vars)
            val title = if (share) texts.format("clipboard.share_prompt", vars) else texts.text(PROMPT_KEY)
            val label = texts.format(if (tpwd) "clipboard.share_prompt.label_tpwd" else "clipboard.share_prompt.label", vars)
            return PromptPlatformTexts(title, detail, info.displayName, label)
        }
    }
}

private const val INVITE_PROMPT_KEY = "clipboard.invite_prompt"
private const val NOTICE_MILLIS = 2_000L

/** 大屏上与首页内容列同宽。 */
private val promptMaxWidth = 600.dp
private const val SEARCH_SIMILAR_KEY = "btn.search_similar"
