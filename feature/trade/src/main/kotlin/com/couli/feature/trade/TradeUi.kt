package com.couli.feature.trade

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.BuyButtonOverride
import com.couli.core.designsystem.BuyButtonState
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliDialog
import com.couli.core.designsystem.CouliDialogScrim
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSheet
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSnackbar
import com.couli.core.designsystem.CouliSnackbarHost
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.HoldSheetBack
import com.couli.core.designsystem.KeyValueRow
import com.couli.core.designsystem.PlatformIcon
import com.couli.core.designsystem.PlatformIconSize
import com.couli.core.designsystem.PriceTagModel
import com.couli.core.designsystem.ProductCardTexts
import com.couli.core.designsystem.SnackbarAnchor
import com.couli.core.designsystem.WholeNumberText
import com.couli.core.network.ResultSignals
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject

/** 购买流程与授权管理的文案（App 给：契约字典 → 草稿表）。 */
interface TradeTexts : ProductCardTexts {
    override fun format(
        key: String,
        vars: Map<String, String>,
    ): String
}

/** 文案键（契约有的读契约；没有的在 App 的草稿表 TradeDraftTexts，三端同名，TODO(N-28)）。 */
object TradeKeys {
    const val OPENING = "buy.opening"
    const val OPENING_CANCEL = "buy.opening.cancel"
    const val TIMEOUT = "buy.timeout"
    const val RETRY = "external_page.retry"
    const val BROWSER_NOTICE = "trade.browser_notice"

    /** 没装拼多多：「将打开拼多多网页版下单」。 */
    const val WEB_NOTICE = "trade.web_notice"
    const val PRICE_TITLE = "trade.price_changed.title"

    /** 有一个价格不知道，或者价格没变（只是券没了）时，标题不写数字。 */
    const val PRICE_TITLE_PLAIN = "trade.price_changed.title_plain"
    const val PRICE_BEFORE = "trade.price_changed.before"
    const val PRICE_NOW = "trade.price_changed.now"

    /** 新价口径未补齐时「现在」一行不带口径词（三端同名，共性第 30、37、45 条）。 */
    const val PRICE_NOW_PLAIN = "trade.price_changed.now_plain"

    /** 原价口径未知时「之前」一行不带口径词（共性第 47 条）。 */
    const val PRICE_BEFORE_PLAIN = "trade.price_changed.before_plain"
    const val PRICE_ASK = "trade.price_changed.ask"
    const val COUPON_TITLE = "trade.coupon_gone.title"
    const val COUPON_TITLE_PLAIN = "trade.coupon_gone.title_plain"
    const val CANCEL = "trade.cancel"
    const val CONTINUE = "trade.continue"
    const val BUY_NO_REBATE = "trade.buy_no_rebate"
    const val SIMILAR = "btn.search_similar"

    /** 授权没完成、返利停用、查不到授权结果的框里的第三个出口「先不买了」（BR-TEXT-14 表 C）。 */
    const val NOT_NOW = "buy.not_now"
    const val CLOSE = "trade.close"
    const val AUTH_REASON = "trade.auth.reason"
    const val AUTH_PRIVACY = "trade.auth.privacy"
    const val REBIND_NOTE = "auth_manage.rebind_note"
    const val AUTHORIZE = "auth_manage.action.authorize"
    const val DECLINED_TITLE = "trade.auth_declined.title"
    const val DECLINED_BODY = "trade.auth_declined.body"
    const val FAILED_TITLE = "error.30104.credential_invalid"
    const val FAILED_BODY = "trade.auth_failed.body"
    const val CHECK_FAILED_TITLE = "trade.auth_check.title"
    const val CHECK_FAILED_BODY = "trade.auth_check.body"
    const val CHECK_AGAIN = "trade.auth_check.again"
    const val UNAVAILABLE_BODY = "trade.auth_unavailable.body"

    /** 「正在确认授权结果」（AuthSheet 确认中、冷启动回跳的浮层；D10-3680，契约补键前走 App 的草稿，TODO(N-28)）。 */
    const val CONFIRMING = WebCodeOrphanHandler.CONFIRMING_KEY
    const val OK = "trade.ok"
    const val TIP_TITLE = "trade.jump_tip.title"
    const val TIP_LINE_1 = "trade.jump_tip.line1"
    const val TIP_LINE_2 = "trade.jump_tip.line2"
    const val TIP_GO = "trade.jump_tip.go"
    const val SDK_FAILED_TITLE = "jump.taobao_sdk_unavailable"
    const val SDK_FAILED_BODY = "trade.sdk_failed.body"
    const val NOT_INSTALLED = "trade.not_installed"

    /** 手上有淘口令时的按钮文字「复制淘口令」（G-D11，三端同名，CT-16f）。 */
    const val NOT_INSTALLED_COPY_TPWD = "trade.not_installed.copy_tpwd"
    const val CONTACT = "trade.contact"

    /** 「已回到凑狸」半屏。 */
    const val RETURN_TITLE = "trade.return.title"
    const val RETURN_BODY = "trade.return.body"
    const val RETURN_ORDERS = "trade.return.orders"
    const val RETURN_STAY = "trade.return.stay"
    const val RETRY_LATER = "card.retry_later"
    const val NOT_LAUNCHED = "error.50301.not_launched"

    fun platform(platform: String): String = "platform.$platform"

    /** AuthSheet 标题：30101 / 30102（[expired]）/ 30111 的提示原文（ProductAuthSheet）。 */
    fun authTitle(
        platform: String,
        expired: Boolean = false,
    ): String =
        when {
            platform == "pdd" -> "error.30111"
            expired -> "error.30102"
            else -> "error.30101"
        }
}

/** 测试与冒烟用的标记。 */
object TradeTags {
    const val LOADING = "trade_loading"
    const val LOADING_CANCEL = "trade_loading_cancel"
    const val TIMEOUT = "trade_timeout"
    const val TIMEOUT_RETRY = "trade_timeout_retry"
    const val AUTH_SHEET = "trade_auth_sheet"
    const val AUTHORIZE = "trade_authorize"

    /** 冷启动 / 晚到回跳「正在确认授权结果」的阻断层（FU-AND-TB-WEBCODE-B）。 */
    const val CONFIRMING = "trade_webcode_confirming"
    const val JUMP_TIP = "trade_jump_tip"
    const val TOAST = "trade_toast"
    const val DIRECTION = "trade_direction"
    const val RETURNED = "trade_returned"
}

/**
 * 购买流程 → 按钮覆盖（加载、限流、【复制淘口令】）；没有覆盖为 null。点击结果的禁用不在这里：下架写进那张卡、平台停用按平台进卡片映射
 * （A-R1-05 / 06），由卡片自己的按钮状态表达。没装平台 App 的说明不写在按钮上，在底栏上方（[PurchaseDirectionBanner]）。[onCopy]：点了
 * 【复制淘口令】，带着画这个按钮时给出的那一份（[OpenPurchaseController.copyTpwd]）；购买的点击不走它。
 */
fun purchaseButton(
    state: PurchaseState,
    texts: TradeTexts,
    onCopy: (offered: Long) -> Unit,
): BuyButtonOverride? =
    when {
        state.phase == PurchasePhase.LOADING -> {
            BuyButtonOverride(BuyButtonState.LOADING, null)
        }

        state.rateLimited -> {
            BuyButtonOverride(BuyButtonState.DISABLED, null)
        }

        state.notInstalled && state.notInstalledTpwd -> {
            BuyButtonOverride(BuyButtonState.NORMAL, texts.text(TradeKeys.NOT_INSTALLED_COPY_TPWD)) { state.tpwdOffer?.let(onCopy) }
        }

        else -> {
            null
        }
    }

/**
 * 商品卡的购买按钮覆盖（[card] 是页面上的这张卡，[current] 是本页购买流程正在处理的卡）：42901 限流按 Retry-After 置灰本页每一张卡
 * （执行层同样拦下，与详情一致，APP-06b 共性第 36 条）；加载、未安装提示只给正在购买的那张卡。卡片旁边没有说明行：说不进详情的安装说明
 * 写在这张卡的按钮上。[onCopy] 同 [purchaseButton]。
 */
fun searchPurchaseButton(
    state: PurchaseState,
    texts: TradeTexts,
    card: JsonObject,
    current: JsonObject,
    onCopy: (offered: Long) -> Unit,
): BuyButtonOverride? =
    when {
        state.rateLimited -> BuyButtonOverride(BuyButtonState.DISABLED, null)
        CardPatch.sameCard(card, current) -> purchaseButton(state, texts, onCopy) ?: installOnButton(state, texts)
        else -> null
    }

private fun installOnButton(
    state: PurchaseState,
    texts: TradeTexts,
): BuyButtonOverride? {
    if (!state.notInstalled) return null
    val vars = mapOf("platform_name" to texts.text(TradeKeys.platform(state.platform)))
    return BuyButtonOverride(BuyButtonState.NORMAL, texts.format(TradeKeys.NOT_INSTALLED, vars))
}

/**
 * 超时提示条（ProductBuyTimeout）：底栏上方「网络不稳定，请重试」+【重试】（沿用原键，TRADE-22）。出现时播报一次（03 §10.5）。
 */
@Composable
fun PurchaseTimeoutBanner(
    controller: OpenPurchaseController,
    texts: TradeTexts,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    if (state.phase != PurchasePhase.TIMEOUT) return
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2)
                .background(CouliColors.statusErrorBackground, RoundedCornerShape(CouliRadius.button))
                .padding(start = CouliSpacing.space3)
                .semantics { liveRegion = LiveRegionMode.Assertive }
                .testTag(TradeTags.TIMEOUT),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        Icon(
            CouliIcons.alert,
            contentDescription = null,
            tint = CouliColors.statusErrorText,
            modifier = Modifier.size(CouliSizes.iconMedium),
        )
        Text(
            text = texts.text(TradeKeys.TIMEOUT),
            style = CouliTypography.footnote,
            color = CouliColors.statusErrorText,
            modifier = Modifier.weight(1f).padding(vertical = CouliSpacing.space3),
        )
        CouliButton(
            text = texts.text(TradeKeys.RETRY),
            onClick = controller::retryAfterTimeout,
            variant = CouliButtonVariant.TEXT,
            size = CouliButtonSize.COMPACT,
            modifier = Modifier.testTag(TradeTags.TIMEOUT_RETRY),
        )
    }
}

/**
 * 购买浮层：加载层（ProductBuyOpening，可取消）、各确认框与半屏、轻提示。
 * [buyFocus] 是购买按钮的焦点：弹层关闭后焦点回到它（A11yFocusAuthSheet「返回」）。
 * [toastAnchor]：轻提示放在页面底部，让开挂了这个标记的底栏或提示条。
 */
@Composable
fun PurchaseOverlay(
    controller: OpenPurchaseController,
    texts: TradeTexts,
    buyFocus: FocusRequester?,
    toastAnchor: SnackbarAnchor? = null,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val vars = mapOf("platform_name" to texts.text(TradeKeys.platform(state.platform)))
    if (state.phase == PurchasePhase.LOADING) {
        BlockingLayer(
            texts.format(TradeKeys.OPENING, vars),
            texts.text(TradeKeys.OPENING_CANCEL),
            controller::cancelLoading,
            TradeTags.LOADING,
        )
    }
    state.dialog?.let { PurchaseDialogs(it, controller, texts, vars, buyFocus) }
    state.toast?.let { toast -> TradeToast(toast, texts.format(toast.key, vars), controller::consumeToast, anchor = toastAnchor) }
}

/**
 * 冷启动 / 晚到回跳的前台浮层（FU-AND-TB-WEBCODE-B，设计稿 §6.4 第 4 步）：提交 bindings 期间不可关闭的轻量阻断层「正在确认授权结果」
 * （auth.confirming，没有【取消】，返回键与点外部都不关），结果提示走同一个轻提示（文案只经键取）。App 在根部挂一份。
 */
@Composable
fun WebCodeOrphanOverlayHost(
    overlay: StateFlow<WebCodeOrphanOverlay>,
    texts: TradeTexts,
    onToastShown: () -> Unit,
) {
    val state by overlay.collectAsStateWithLifecycle()
    if (state.confirming) BlockingLayer(texts.text(TradeKeys.CONFIRMING), cancel = null, onCancel = {}, tag = TradeTags.CONFIRMING)
    // 挂在 App 根部，不知道下面是哪一页：留出一条底栏的高度
    val aboveBottomBar = Modifier.padding(bottom = CouliSpacing.space16 + CouliSpacing.space4)
    state.toast?.let { toast -> TradeToast(toast, texts.format(toast.key, emptyMap()), onToastShown, aboveBottomBar) }
}

/** 底部轻提示：显示 [TOAST_MILLIS] 后调 [onShown]（消费）。[message] 已按键取好；5xxxx 带 trace6。 */
@Composable
private fun TradeToast(
    toast: PurchaseToast,
    message: String,
    onShown: () -> Unit,
    modifier: Modifier = Modifier,
    anchor: SnackbarAnchor? = null,
) {
    LaunchedEffect(toast.id) {
        delay(TOAST_MILLIS)
        onShown()
    }
    CouliSnackbarHost(modifier, anchor) {
        val kind = toastKind(toast.key)
        CouliSnackbar(
            message = ResultSignals.withTrace6(message, toast.traceId),
            modifier = Modifier.testTag(TradeTags.TOAST),
            icon = toastIcon(toast.key),
            announcementId = toast.id,
            iconTint = if (kind == ToastKind.WARNING) CouliColors.statusWarningText else CouliColors.textSecondary,
        )
    }
}

/**
 * 居中的阻断层：转圈 + 一句 +【取消】（返回键 = 取消；点外部不关）。只写平台名，不显示任何金额（03 §4.5）。[cancel] 为 null 时没有【取消】、
 * 返回键也不关（冷启动回跳的「正在确认」）。
 */
@Composable
private fun BlockingLayer(
    message: String,
    cancel: String?,
    onCancel: () -> Unit,
    tag: String,
) {
    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(dismissOnBackPress = cancel != null, dismissOnClickOutside = false, usePlatformDefaultWidth = false),
    ) {
        // 遮罩用令牌 overlay.scrim（关系统 dim，ProductBuyOpening-v2）
        CouliDialogScrim(CouliColors.overlayScrim)
        Column(
            modifier =
                Modifier
                    .safeDrawingPadding()
                    .padding(CouliSpacing.space6)
                    .widthIn(min = LAYER_MIN_WIDTH.dp, max = LAYER_MAX_WIDTH.dp)
                    .background(CouliColors.backgroundSurface, RoundedCornerShape(CouliRadius.panel))
                    .padding(CouliSpacing.space5)
                    .semantics { paneTitle = message }
                    .testTag(tag),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        ) {
            CircularProgressIndicator(
                color = CouliColors.textSecondary,
                strokeWidth = SPINNER_STROKE.dp,
                modifier = Modifier.size(CouliSizes.iconLarge),
            )
            Text(
                text = message,
                style = CouliTextStyles.bodySemibold,
                color = CouliColors.textPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (cancel != null) {
                CouliButton(
                    text = cancel,
                    onClick = onCancel,
                    variant = CouliButtonVariant.TEXT,
                    size = CouliButtonSize.COMPACT,
                    modifier = Modifier.testTag(TradeTags.LOADING_CANCEL),
                )
            }
        }
    }
}

@Suppress("LongMethod", "CyclomaticComplexMethod") // 每种弹层对应一个画板
@Composable
private fun PurchaseDialogs(
    dialog: PurchaseDialog,
    controller: OpenPurchaseController,
    texts: TradeTexts,
    vars: Map<String, String>,
    buyFocus: FocusRequester?,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    when (dialog) {
        is PurchaseDialog.ConfirmPrice -> {
            CouliDialog(
                title = priceTitle(dialog, texts),
                confirmText = texts.text(TradeKeys.CONTINUE),
                onConfirm = controller::confirm,
                onDismissRequest = controller::dismissDialog,
                dismissText = texts.text(TradeKeys.CANCEL),
                restoreFocusTo = buyFocus,
                scrim = CouliColors.overlayScrim,
                body = {
                    Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
                        PriceCompareBox(
                            dialog.oldFen,
                            dialog.newFen,
                            beforeLine(controller.cardBeforeResponse, texts),
                            nowLine(state.latest ?: controller.currentCard, dialog.newFen, texts),
                        )
                        Text(text = texts.text(TradeKeys.PRICE_ASK), style = CouliTypography.footnote, color = CouliColors.textPrimary)
                    }
                },
            )
        }

        is PurchaseDialog.AuthSheet -> {
            AuthSheet(dialog, AuthSheetActions(controller::dismissDialog, controller::authorize, controller.guide), texts, vars, buyFocus)
        }

        is PurchaseDialog.AuthDeclined -> {
            CouliDialog(
                title = texts.text(if (dialog.failed) TradeKeys.FAILED_TITLE else TradeKeys.DECLINED_TITLE),
                message = texts.format(if (dialog.failed) TradeKeys.FAILED_BODY else TradeKeys.DECLINED_BODY, vars),
                confirmText = texts.text(TradeKeys.RETRY),
                onConfirm = controller::retryPurchase,
                onDismissRequest = controller::dismissDialog,
                dismissText = texts.text(TradeKeys.BUY_NO_REBATE),
                onDismiss = controller::buyWithoutRebate,
                leaveText = texts.text(TradeKeys.NOT_NOW),
                restoreFocusTo = buyFocus,
                // 授权失败（ProductAuthFailed-v2）标题前错误色警告；用户拒绝（ProductAuthDeclined-v2）无图标
                titleIcon = CouliIcons.alert.takeIf { dialog.failed },
                titleIconTint = CouliColors.statusErrorText,
                scrim = CouliColors.overlayScrim,
            )
        }

        is PurchaseDialog.AuthCheckFailed -> {
            // 授权结果查不到（A-R2-06，purchase.check）：不说没授权，也不说已授权；5xxxx 带 trace6，42901 期间【重新查询】【仍去购买（无返利）】都置灰，
            // 正文下另起一行说明原因（error.42901），到期一起恢复
            val body = ResultSignals.withTrace6(texts.format(TradeKeys.CHECK_FAILED_BODY, vars), dialog.traceId)
            val limited = dialog.textKey?.takeIf { state.rateLimited && it == OpenPurchaseController.RATE_LIMITED_KEY }
            CouliDialog(
                title = texts.text(TradeKeys.CHECK_FAILED_TITLE),
                message = listOfNotNull(body, limited?.let { texts.text(it) }).joinToString("\n"),
                confirmText = texts.text(TradeKeys.CHECK_AGAIN),
                onConfirm = controller::recheckAuth,
                confirmEnabled = !state.rateLimited,
                onDismissRequest = controller::dismissDialog,
                dismissText = texts.text(TradeKeys.BUY_NO_REBATE),
                onDismiss = controller::buyWithoutRebate,
                dismissEnabled = !state.rateLimited,
                leaveText = texts.text(TradeKeys.NOT_NOW),
                restoreFocusTo = buyFocus,
                scrim = CouliColors.overlayScrim,
            )
        }

        is PurchaseDialog.AuthUnavailable -> {
            CouliDialog(
                title = texts.format(dialog.textKey ?: TradeKeys.SDK_FAILED_TITLE, vars),
                message = texts.text(TradeKeys.UNAVAILABLE_BODY),
                confirmText = texts.text(TradeKeys.OK),
                onConfirm = controller::dismissDialog,
                onDismissRequest = controller::dismissDialog,
                restoreFocusTo = buyFocus,
                // ProductAuthUnavailable-v2：标题前次文字色 info
                titleIcon = CouliIcons.info,
                titleIconTint = CouliColors.textSecondary,
                scrim = CouliColors.overlayScrim,
            )
        }

        is PurchaseDialog.JumpTip -> {
            CouliSheet(
                title = texts.text(TradeKeys.TIP_TITLE),
                onDismissRequest = controller::dismissDialog,
                restoreFocusTo = buyFocus,
                // 只是关掉不算看过，下次点购买还会出现
                closeLabel = texts.text(TradeKeys.CLOSE),
                // 容器保持半屏（定稿画板 ProductJumpTip-v2，G-D15），标题 20/700
                titleStyle = CouliTextStyles.sheetTitle,
                actions = {
                    CouliButton(
                        text = texts.format(TradeKeys.TIP_GO, vars),
                        onClick = controller::confirm,
                        modifier = Modifier.fillMaxWidth().testTag(TradeTags.JUMP_TIP),
                    )
                },
            ) {
                // 丢单提醒要先验证过才写，按平台的开关，默认不写（BR-TEXT-12）
                val claims = controller.guide.claimsEnabled(dialog.platform)
                // 下单须知正文 17 / 25.5（ProductJumpTip-v2）；授权说明仍 14 原档
                BulletLines(
                    listOfNotNull(texts.text(TradeKeys.TIP_LINE_1), texts.text(TradeKeys.TIP_LINE_2).takeIf { claims }),
                    boxed = false,
                    style = CouliTypography.body,
                    bulletTop = CouliSpacing.space2 + CouliSpacing.space1 / 2,
                )
            }
        }

        PurchaseDialog.SdkFailed -> {
            CouliDialog(
                title = texts.text(TradeKeys.SDK_FAILED_TITLE),
                message = texts.text(TradeKeys.SDK_FAILED_BODY),
                confirmText = texts.text(TradeKeys.OK),
                onConfirm = controller::dismissDialog,
                onDismissRequest = controller::dismissDialog,
                restoreFocusTo = buyFocus,
                // ProductJumpSdkFailed-v2：标题前错误色警告
                titleIcon = CouliIcons.alert,
                titleIconTint = CouliColors.statusErrorText,
                scrim = CouliColors.overlayScrim,
            )
        }

        is PurchaseDialog.Notice -> {
            NoticeDialog(dialog, controller, texts, vars, buyFocus)
        }
    }
}

@Composable
private fun NoticeDialog(
    dialog: PurchaseDialog.Notice,
    controller: OpenPurchaseController,
    texts: TradeTexts,
    vars: Map<String, String>,
    buyFocus: FocusRequester?,
) {
    val title = ResultSignals.withTrace6(texts.format(dialog.textKey ?: OpenPurchaseController.GENERIC_KEY, vars), dialog.traceId)
    // 50303（ProductPriceUnconfirmed，G-D09）：主【稍后再试】只关弹窗、留在本页（用户再点购买才发新一次 open），次【仍去购买（无返利）】；
    // 30103 / 30151 / 30153（ProductAuthBlocked，G-D08）：主【联系客服】、次【仍去购买（无返利）】（只换位置与样式，回调不变）、标题前警告图标；
    // 30121（对话里）：主【搜相似商品】、次【知道了】
    val primary = noticePrimary(dialog)
    val secondary = noticeSecondary(dialog)
    CouliDialog(
        title = title,
        confirmText = texts.text(primary.first),
        onConfirm = { primary.second(controller) },
        onDismissRequest = controller::dismissDialog,
        dismissText = secondary?.let { texts.text(it.first) },
        onDismiss = { (secondary?.second ?: OpenPurchaseController::dismissDialog)(controller) },
        leaveText = texts.text(TradeKeys.NOT_NOW).takeIf { dialog.contactFirst() },
        restoreFocusTo = buyFocus,
        titleIcon =
            when {
                dialog.contact -> CouliIcons.alert
                dialog.retry -> CouliIcons.info
                else -> null
            },
        titleIconTint = if (dialog.contact) CouliColors.statusWarningText else CouliColors.textSecondary,
        scrim = CouliColors.overlayScrim,
    )
}

/** 授权说明半屏的两个出口：关闭（按钮、遮罩、返回）与【去授权】；[guide] 给后台配置的说明。 */
internal class AuthSheetActions(
    private val dismiss: () -> Unit,
    private val agree: () -> Unit,
    val guide: PurchaseGuide,
) {
    fun dismissDialog() = dismiss()

    fun authorize() = agree()
}

/**
 * 平台授权说明半屏（ProductAuthSheet、AdaptShortAuthSheet、A11yFocusAuthSheet）：标题 → 关闭 → 正文（说明框，内部滚动）→【去授权】
 * （固定在底部）。读屏焦点打开时进标题、只在半屏内循环；关闭（按钮、遮罩、返回）= 用户拒绝授权，焦点回到购买按钮。正在确认授权结果时关不掉，
 * 【去授权】也点不了。正文先用后台配置的说明，没有配置用包内的几句。
 */
@Composable
internal fun AuthSheet(
    dialog: PurchaseDialog.AuthSheet,
    controller: AuthSheetActions,
    texts: TradeTexts,
    vars: Map<String, String>,
    buyFocus: FocusRequester?,
) {
    val taobao = dialog.platform == TAOBAO
    CouliSheet(
        title = texts.text(TradeKeys.authTitle(dialog.platform, dialog.expired)),
        onDismissRequest = controller::dismissDialog,
        restoreFocusTo = buyFocus,
        closeLabel = texts.text(TradeKeys.CLOSE).takeUnless { dialog.confirming },
        // 确认结果期间控制器不接受关闭（[OpenPurchaseController.dismissDialog]），返回、下滑、点外面都不收起半屏；等授权时关闭就是取消
        dismissOnSwipe = !dialog.confirming,
        dismissOnClickOutside = !dialog.confirming,
        // 标题 20/700 + 前置 32 平台官方图标（ProductAuthSheet-v2，G-D14；装饰，读屏只读标题）
        titleStyle = CouliTextStyles.sheetTitle,
        titleLeading = { PlatformIcon(platformCode = dialog.platform, size = PlatformIconSize.SHEET) },
        actions = {
            CouliButton(
                text = texts.text(TradeKeys.AUTHORIZE),
                onClick = controller::authorize,
                loading = dialog.busy,
                modifier = Modifier.fillMaxWidth().testTag(TradeTags.AUTHORIZE),
            )
        },
    ) {
        HoldSheetBack(active = dialog.confirming)
        val lines =
            controller.guide.authTips(dialog.platform).ifEmpty {
                listOfNotNull(
                    texts.format(TradeKeys.AUTH_REASON, vars),
                    texts.text(TradeKeys.AUTH_PRIVACY).takeIf { taobao },
                    texts.text(TradeKeys.REBIND_NOTE).takeIf { taobao },
                ).filter(String::isNotEmpty)
            }
        if (!dialog.confirming) {
            Box(Modifier.testTag(TradeTags.AUTH_SHEET)) { BulletLines(lines, boxed = true) }
        } else {
            // 拿到授权码、bindings 还没结果（设计稿 §6.1「确认中」）：半屏仍 busy（不可关闭、不可再点），说明框下提示正在确认
            Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
                Box(Modifier.testTag(TradeTags.AUTH_SHEET)) { BulletLines(lines, boxed = true) }
                Text(
                    text = texts.text(TradeKeys.CONFIRMING),
                    style = CouliTypography.footnote,
                    color = CouliColors.textSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

/** 圆点列表（说明框）。[style] 默认 14 档（授权说明）；[bulletTop] 让圆点与首行垂直居中。 */
@Composable
private fun BulletLines(
    lines: List<String>,
    boxed: Boolean,
    style: TextStyle = CouliTypography.footnote,
    bulletTop: Dp = CouliSpacing.space2,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .then(
                    if (boxed) {
                        Modifier
                            .background(
                                CouliColors.backgroundMuted,
                                RoundedCornerShape(CouliRadius.button),
                            ).padding(CouliSpacing.space3)
                    } else {
                        Modifier
                    },
                ),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        lines.forEach { line ->
            Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                Box(
                    Modifier
                        .padding(top = bulletTop)
                        .size(BULLET.dp)
                        .background(CouliColors.textSecondary, RoundedCornerShape(CouliRadius.pill)),
                )
                Text(text = line, style = style, color = CouliColors.textPrimary)
            }
        }
    }
}

/** 价格变动的对照框：之前（[beforeText]：原卡口径已知才带口径词）/ 现在（[nowText]：新价口径已补齐才带口径词）。 */
@Composable
private fun PriceCompareBox(
    oldFen: Long?,
    newFen: Long?,
    beforeText: String,
    nowText: String,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(CouliColors.backgroundMuted, RoundedCornerShape(CouliRadius.button))
                .padding(CouliSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        PriceRow(beforeText, oldFen, emphasized = false)
        PriceRow(nowText, newFen, emphasized = true)
    }
}

@Composable
private fun PriceRow(
    label: String,
    fen: Long?,
    emphasized: Boolean,
) {
    // 金额未知时不显示数字（不补 0）
    // 判据 1：价格经共用整段数字件，贴右；标签旁放不下时整行改上下排
    KeyValueRow(modifier = Modifier.fillMaxWidth(), gap = 0.dp, centerVertically = true, valueAtEnd = true) {
        Text(text = label, style = CouliTypography.footnote, color = CouliColors.textSecondary)
        fen?.let {
            WholeNumberText(
                text = CouliFormat.money(it),
                style = if (emphasized) CouliTextStyles.bodySemibold else CouliTypography.footnote,
                color = CouliColors.textPrimary,
            )
        }
    }
}

/**
 * 确认框「现在」一行的口径词（共性第 21、30、37 条）：新价格按当前可用的券重算（coupon_gone 可能换了新券，普通改价也可能新增或去掉了券），
 * 所以券额未定前不能沿用点击时的口径，也不能由 coupon_gone 推断「售价」：[latest]（同一次 open 写入、权威重取补齐后的卡）的券后价与弹窗
 * 新价一致、三个价格字段都已知时按它的券额给口径词；否则为 null（调用方只写「现在」，trade.price_changed.now_plain）。
 */
@Suppress("ReturnCount", "ComplexCondition") // 没有卡、价格构成不全或与新价不符两个出口
internal fun nowPriceLabel(
    latest: JsonObject?,
    newFen: Long?,
): String? {
    val card = latest ?: return null
    val price = card.fen("price_fen")
    val coupon = card.fen("coupon_fen")
    val final = card.fen("final_price_fen")
    if (price == null || coupon == null || final == null || newFen == null || final != newFen) return null
    return PriceTagModel.make(card.text("platform").orEmpty(), price, coupon, final, isPresale = false).mainLabel
}

/** 「现在（券后）」或口径未补齐时的「现在」。 */
internal fun nowLine(
    latest: JsonObject?,
    newFen: Long?,
    texts: TradeTexts,
): String =
    nowPriceLabel(latest, newFen)?.let { texts.format(TradeKeys.PRICE_NOW, mapOf("price_label" to it)) }
        ?: texts.text(TradeKeys.PRICE_NOW_PLAIN)

/** 确认框标题一句话说清两个价格（BR-PRICE-13 / 14）；有一个价格不知道（不补 0）、或者两个一样，就不写数字。 */
internal fun priceTitle(
    dialog: PurchaseDialog.ConfirmPrice,
    texts: TradeTexts,
): String {
    val old = dialog.oldFen
    val new = dialog.newFen
    if (old == null || new == null || old == new) {
        return texts.text(if (dialog.coupon) TradeKeys.COUPON_TITLE_PLAIN else TradeKeys.PRICE_TITLE_PLAIN)
    }
    return texts.format(
        if (dialog.coupon) TradeKeys.COUPON_TITLE else TradeKeys.PRICE_TITLE,
        mapOf("old_price" to CouliFormat.money(old), "new_price" to CouliFormat.money(new)),
    )
}

/** 「之前（券后）」或原价口径未知时的「之前」（共性第 47 条）。 */
internal fun beforeLine(
    before: JsonObject,
    texts: TradeTexts,
): String =
    priceLabel(before)?.let { texts.format(TradeKeys.PRICE_BEFORE, mapOf("price_label" to it)) }
        ?: texts.text(TradeKeys.PRICE_BEFORE_PLAIN)

/**
 * 卡片的价格口径词（券后 / 售价 / 拼单券后…，BR-PRICE-04 / 05）；价格字段不全（口径未知）时为 null，调用方用不带口径词的写法，
 * 不默认按有券写「券后」（共性第 47 条）。
 */
internal fun priceLabel(card: JsonObject): String? {
    val price = card.fen("price_fen")
    val coupon = card.fen("coupon_fen")
    val final = card.fen("final_price_fen")
    if (price == null || coupon == null || final == null) return null
    return PriceTagModel.make(card.text("platform").orEmpty(), price, coupon, final, isPresale = false).mainLabel
}

/** 页面级标题（读屏标题角色）。 */
internal fun Modifier.headingRole(): Modifier = semantics { heading() }

private const val TAOBAO = "taobao"
private const val TOAST_MILLIS = 2_500L
private const val LAYER_MIN_WIDTH = 200
private const val LAYER_MAX_WIDTH = 320
private const val SPINNER_STROKE = 2.5f
private const val BULLET = 5
