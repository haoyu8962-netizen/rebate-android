package com.couli.feature.trade

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonPair
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSheet
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography

// 购买浮层的视觉小件（APP-06v-b）：点购买之前的去向说明、「已回到凑狸」、带按钮错误提示的主次选择、轻提示图标分类。

/**
 * 这件商品此刻要说明的去向（文案键，带 {platform_name}）；没有为 null。[missing]：本机明确没装平台 App（查不出来不算，A-R1-13）。
 * 没装京东交给浏览器、没装拼多多打开网页版、没装淘宝先装（BR-ATTR-27）；点了购买、每条路都没走通时说先装 App。
 */
fun purchaseDirection(
    state: PurchaseState,
    platform: String,
    missing: Boolean,
): String? =
    when {
        state.notInstalled -> TradeKeys.NOT_INSTALLED
        !missing -> null
        platform == "jd" -> TradeKeys.BROWSER_NOTICE
        platform == "pdd" -> TradeKeys.WEB_NOTICE
        platform == "taobao" -> TradeKeys.NOT_INSTALLED
        else -> null
    }

/**
 * 本机没装平台 App：进页就查到（[missing]）；淘宝另算点了购买才查到、每条路都没走通的（[PurchaseState.notInstalled]，BR-ATTR-27 ②）。
 * 京东、拼多多还有浏览器可走，只看 [missing]。
 */
fun purchaseAppMissing(
    state: PurchaseState,
    platform: String,
    missing: Boolean,
): Boolean = missing || (platform == "taobao" && state.notInstalled)

/** 没装淘宝、手上又没有淘口令：只留说明，没有购买按钮（BR-ATTR-27 淘宝行）。 */
fun purchaseHidden(
    state: PurchaseState,
    platform: String,
    missing: Boolean,
): Boolean = platform == "taobao" && purchaseAppMissing(state, platform, missing) && !state.notInstalledTpwd

/**
 * 底栏上方的去向说明（ProductJumpNotInstalled-v2、ProductJumpBrowser-v2，08 BR-TEXT-14 表 C）：info 图标 + 一句 [direction]，不是按钮；
 * 点购买之前就在。与底栏同一块白底：底色和顶部分隔线铺满整宽，文字在 600 列内、避开左右安全区；调用方给整宽，不要再限宽。
 */
@Composable
fun PurchaseDirectionBanner(
    direction: String,
    platform: String,
    texts: TradeTexts,
) {
    val vars = mapOf("platform_name" to texts.text(TradeKeys.platform(platform)))
    Column(modifier = Modifier.fillMaxWidth().background(CouliColors.backgroundSurface).testTag(TradeTags.DIRECTION)) {
        Box(Modifier.fillMaxWidth().height(CouliSizes.hairline).background(CouliColors.borderSubtle))
        Row(
            modifier =
                Modifier
                    .align(Alignment.CenterHorizontally)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .widthIn(max = DIRECTION_MAX_WIDTH.dp)
                    .fillMaxWidth()
                    .padding(
                        start = CouliSpacing.space4,
                        end = CouliSpacing.space4,
                        top = CouliSpacing.space3,
                        bottom = CouliSpacing.space1,
                    ),
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                CouliIcons.info,
                contentDescription = null,
                tint = CouliColors.textSecondary,
                modifier = Modifier.size(CouliSizes.iconMedium),
            )
            Text(
                text = texts.format(direction, vars),
                style = CouliTypography.footnote,
                color = CouliColors.textPrimary,
                // 点了购买才换成的说明要读出来
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

/**
 * 「已回到凑狸」半屏（purchase.return，BR-ATTR-21）：外跳成功、离开过又回来时在详情出一次。客户端不知道下没下单，只说已付款的订单会同步。
 */
@Composable
fun PurchaseReturnSheet(
    controller: OpenPurchaseController,
    texts: TradeTexts,
    buyFocus: FocusRequester?,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    if (!state.returned || state.dialog != null) return
    CouliSheet(
        title = texts.text(TradeKeys.RETURN_TITLE),
        onDismissRequest = controller::dismissReturn,
        modifier = Modifier.testTag(TradeTags.RETURNED),
        restoreFocusTo = buyFocus,
        titleStyle = CouliTextStyles.sheetTitle,
        actions = {
            CouliButtonPair(
                primary = {
                    CouliButton(
                        text = texts.text(TradeKeys.RETURN_ORDERS),
                        onClick = controller::openOrders,
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
                secondary = {
                    CouliButton(
                        text = texts.text(TradeKeys.RETURN_STAY),
                        onClick = controller::dismissReturn,
                        variant = CouliButtonVariant.SECONDARY,
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
            )
        },
    ) {
        Text(text = texts.text(TradeKeys.RETURN_BODY), style = CouliTypography.footnote, color = CouliColors.textPrimary)
    }
}

/** 带按钮错误提示的一个按钮：文案键 + 控制器回调。 */
internal typealias NoticeAction = Pair<String, (OpenPurchaseController) -> Unit>

/** 30103 / 30151 / 30153 同时给【联系客服】与【仍去购买（无返利）】时按画板换主次（G-D08）。 */
internal fun PurchaseDialog.Notice.contactFirst(): Boolean = contact && noRebate && !retry

/** 主按钮：50303 →【稍后再试】只关弹窗（G-D09）；客服类 →【联系客服】；只能无返利购买 →【仍去购买（无返利）】；30121 →【搜相似商品】；其余【知道了】。 */
internal fun noticePrimary(dialog: PurchaseDialog.Notice): NoticeAction =
    when {
        dialog.similar -> TradeKeys.SIMILAR to { it.similar(it.currentCard) }
        dialog.retry -> TradeKeys.RETRY_LATER to OpenPurchaseController::dismissDialog
        dialog.contactFirst() -> TradeKeys.CONTACT to OpenPurchaseController::contactService
        dialog.noRebate -> TradeKeys.BUY_NO_REBATE to OpenPurchaseController::buyWithoutRebate
        else -> TradeKeys.OK to OpenPurchaseController::dismissDialog
    }

/** 次按钮（没有为 null）：50303 / 客服类 →【仍去购买（无返利）】；只给客服时 →【联系客服】。 */
internal fun noticeSecondary(dialog: PurchaseDialog.Notice): NoticeAction? =
    when {
        dialog.retry && dialog.noRebate -> TradeKeys.BUY_NO_REBATE to OpenPurchaseController::buyWithoutRebate
        dialog.contactFirst() -> TradeKeys.BUY_NO_REBATE to OpenPurchaseController::buyWithoutRebate
        dialog.contact -> TradeKeys.CONTACT to OpenPurchaseController::contactService
        dialog.similar -> TradeKeys.OK to OpenPurchaseController::dismissDialog
        else -> null
    }

/** 轻提示类别（B4）：取消 / 复核缓存 → 提示；平台维护 → 警告；口令已复制 → 复制。其余不带图标。 */
internal enum class ToastKind { INFO, WARNING, COPY }

internal fun toastKind(key: String): ToastKind? =
    when {
        key.startsWith(CANCELLED_PREFIX) || key == OpenPurchaseController.REQUOTE_KEY -> ToastKind.INFO
        key.startsWith(MAINTENANCE_PREFIX) -> ToastKind.WARNING
        key in COPIED_KEYS -> ToastKind.COPY
        else -> null
    }

/** 轻提示左侧图标（纯函数，视图层按键分类；不改提示时机与文案）。 */
internal fun toastIcon(key: String): ImageVector? =
    when (toastKind(key)) {
        ToastKind.INFO -> CouliIcons.info
        ToastKind.WARNING -> CouliIcons.alert
        ToastKind.COPY -> CouliIcons.copy
        null -> null
    }

/** 去向说明的文字列宽（dp），与底栏的控件列相同。 */
private const val DIRECTION_MAX_WIDTH = 600
private const val CANCELLED_PREFIX = "buy.cancelled."
private const val MAINTENANCE_PREFIX = "error.50301"
private val COPIED_KEYS =
    setOf(
        OpenPurchaseController.COPIED_KEY,
        OpenPurchaseController.NOT_INSTALLED_COPIED_KEY,
        OpenPurchaseController.NOT_INSTALLED_TPWD_COPIED_KEY,
    )
