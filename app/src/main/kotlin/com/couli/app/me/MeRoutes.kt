package com.couli.app.me

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import com.couli.app.routing.PlaceholderRoutePage
import com.couli.app.routing.RouteDestination
import com.couli.app.shell.ShellTab
import com.couli.app.shell.rememberTabAgain
import com.couli.core.designsystem.CouliDialog
import com.couli.core.orders.OrderDraftTexts
import com.couli.core.orders.OrderJson
import com.couli.core.orders.OrderStatusMark
import com.couli.core.orders.OrderStatusText
import com.couli.core.orders.WhyNoRebate
import com.couli.feature.me.AboutScreen
import com.couli.feature.me.AppealConfig
import com.couli.feature.me.AppealScreen
import com.couli.feature.me.CsSheetHost
import com.couli.feature.me.DeleteAccountConfig
import com.couli.feature.me.DeleteAccountScreen
import com.couli.feature.me.LocalAccountDeps
import com.couli.feature.me.MeTabScreen
import com.couli.feature.me.OrderAppealLabels
import com.couli.feature.me.OrderAppealStatusIcon
import com.couli.feature.me.PrivacyCenterConfig
import com.couli.feature.me.PrivacyCenterScreen
import com.couli.feature.me.RiskNoticeConfig
import com.couli.feature.me.RiskNoticeScreen
import com.couli.feature.me.SettingsConfig
import com.couli.feature.me.SettingsNotice
import com.couli.feature.me.SettingsScreen
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 本模块接管的路由名（Me 是 Tab 根，在 TabRoot 里渲染）。 */
val ME_ROUTES: Set<String> = setOf("Settings", "PrivacyCenter", "About", "RiskNotice", "Appeal", "DeleteAccount")

/**
 * 「我的」类路由的页面（AppShell 注册）：设置、隐私中心、关于、封禁说明、申诉。每页登记出栈的同步出口（[AppMe.followBackStack]）。没有接线（只测外壳的单测）时是占位页。
 * [clipboardRow]：Android 设置页「通用」组的剪贴板开关一行（APP-07 原样挪进来）；[clipboardRowShown] 为 false 时整行不进分组，不留分隔线。
 * [agentRow]：【撤回 AI 服务同意】一行此刻该不该出（BR-AI-13 细则）；为 null 时整组不画，不留空卡片。[settingsNotice]：它的结果提示，
 * 交给设置页已有的页面级提示。
 */
@Suppress("LongParameterList") // 页面入口逐项给
fun meRoutePages(
    me: AppMe?,
    onBack: () -> Unit,
    clipboardRow: (@Composable () -> Unit)?,
    clipboardRowShown: @Composable () -> Boolean = { true },
    agentRow: @Composable () -> (@Composable () -> Unit)? = { null },
    settingsNotice: @Composable () -> SettingsNotice? = { null },
): Map<String, @Composable (RouteDestination) -> Unit> =
    ME_ROUTES.associateWith { _ ->
        { page: RouteDestination ->
            if (me == null) {
                PlaceholderRoutePage(page)
            } else {
                val entryId = (LocalLifecycleOwner.current as? NavBackStackEntry)?.id
                val bind: (() -> Unit) -> Unit = { leave -> me.bindLeave(entryId, leave) }
                val account = me.account?.deps
                // 注销与换号（APP-13a）：封禁说明、申诉维持结果的「注销账号」与设置页的手机号行、注销行都经它；没接时沿用 APP-12
                CompositionLocalProvider(LocalAccountDeps provides account) {
                    when (page.name) {
                        "Settings" -> {
                            val row = if (clipboardRowShown()) clipboardRow else null
                            SettingsScreen(SettingsConfig(me.deps, entryId, onBack, row, bind, agentRow(), account, settingsNotice))
                        }

                        "PrivacyCenter" -> {
                            PrivacyCenterScreen(PrivacyCenterConfig(me.deps, onBack, bind))
                        }

                        "About" -> {
                            AboutScreen(me.deps, onBack, bind)
                        }

                        "RiskNotice" -> {
                            RiskNoticeScreen(RiskNoticeConfig(me.deps, onBack, bind))
                        }

                        // DeleteAccount 正式页（APP-13a）：页面不读路由参数（G21，Router 已丢弃）；没接账号模块时是占位页
                        "DeleteAccount" -> {
                            account?.let { DeleteAccountScreen(DeleteAccountConfig(it, entryId, onBack, bind)) }
                                ?: PlaceholderRoutePage(page)
                        }

                        else -> {
                            AppealScreen(AppealConfig(me.deps, onBack, bind, appealOrderId(page), ::orderAppealLabels))
                        }
                    }
                }
            }
        }
    }

/** Appeal 的可选参数 order_id（routes.json）：带了是这笔订单的申诉，没带、不是字符串或为空是账户申诉。 */
internal fun appealOrderId(page: RouteDestination): String? {
    val params = runCatching { Json.parseToJsonElement(page.paramsJson) }.getOrNull() as? JsonObject
    val orderId = params?.get("order_id") as? JsonPrimitive ?: return null
    return orderId.content.takeIf { orderId.isString && it.isNotEmpty() }
}

/** 申诉页显示的订单状态与原因：和订单详情取同一份规则与文案（core:orders）；feature:me 不依赖订单模块，由这里转交。 */
internal fun orderAppealLabels(order: JsonObject): OrderAppealLabels {
    val texts = OrderDraftTexts
    val detail = OrderJson.lenientDetail(order)
    val reasonKey = WhyNoRebate.of(detail).titleKey
    return OrderAppealLabels(
        // 订单页这一条是「订单号 」加号码，去掉空格就是行标签
        orderNo = texts.text("order_list.order_no").trim(),
        status = texts.text(OrderStatusText.of(detail.summary.displayStatus).labelKey),
        reason = reasonKey?.let(texts::text).orEmpty(),
        statusIcon = statusIcon(OrderStatusMark.of(detail.summary.displayStatus)),
    )
}

private fun statusIcon(mark: OrderStatusMark): OrderAppealStatusIcon =
    when (mark) {
        OrderStatusMark.CLOCK -> OrderAppealStatusIcon.CLOCK
        OrderStatusMark.INFO -> OrderAppealStatusIcon.INFO
        OrderStatusMark.WARNING -> OrderAppealStatusIcon.WARNING
        OrderStatusMark.CHECK -> OrderAppealStatusIcon.CHECK
    }

/** 「我的」Tab 根。 */
@Composable
fun MeTabRoute(me: AppMe) {
    MeTabScreen(me.deps, me.mask, rememberTabAgain(ShellTab.ME))
}

/** 外壳上的全局界面：统一客服出口的半屏、撤回同意落盘失败的提示（鸿蒙 R2-04：在当前可见界面明确提示并可重试）。 */
@Composable
fun MeOverlayHost(me: AppMe) {
    CsSheetHost(me.cs, me.deps.texts)
    val failed by me.withdrawFailed.collectAsStateWithLifecycle()
    val id = failed
    if (id != null) {
        val texts = me.deps.texts
        // 回调捕获这一次提示的编号（R1-02）：关闭或重试之后旧回调不再生效
        CouliDialog(
            title = texts.text("privacy_center.withdraw_failed"),
            confirmText = texts.text("me.retry"),
            onConfirm = { me.retryWithdrawCleanup(id) },
            dismissText = texts.text("me.close"),
            onDismissRequest = { me.dismissWithdrawFailed(id) },
        )
    }
}
