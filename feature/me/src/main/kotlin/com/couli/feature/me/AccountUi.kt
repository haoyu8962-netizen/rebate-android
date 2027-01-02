package com.couli.feature.me

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.LocalCouliAnnouncer
import com.couli.core.designsystem.couliFocusTarget
import kotlinx.coroutines.delay

/**
 * 字段错误提示（R1-15，照 APP-09 FieldErrorText 的做法，brief §0「字段错误即时播报一次，焦点移到错误提示」）：每次错误事件（[event]，一次性编号）出现后，
 * 等布局完成先把提示滚到可见区域，再把焦点（读屏随之）移到提示上，并播报一次；同一事件重组不重复。输入框另以 error 语义关联同一句。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AccountFieldError(
    text: String,
    event: Long?,
    tag: String,
) {
    val bring = remember { BringIntoViewRequester() }
    val focus = remember { FocusRequester() }
    val injected = LocalCouliAnnouncer.current
    val view = LocalView.current
    LaunchedEffect(event) {
        if (event == null) return@LaunchedEffect
        // 等错误提示挂上布局与无障碍树
        delay(FIELD_ERROR_FOCUS_DELAY_MILLIS)
        bring.bringIntoView()
        runCatching { focus.requestFocus() }
        @Suppress("DEPRECATION") // 一次性播报（与 DesignSystem 的 ViewAnnouncer 同一做法）
        injected?.announce(text) ?: view.announceForAccessibility(text)
    }
    Text(
        text = text,
        style = CouliTypography.footnote,
        color = CouliColors.statusErrorText,
        modifier =
            Modifier
                .bringIntoViewRequester(bring)
                .couliFocusTarget(focus)
                .focusable()
                .testTag(tag),
    )
}

private const val FIELD_ERROR_FOCUS_DELAY_MILLIS = 100L

/** 页内错误提示（assertive，一次）。 */
@Composable
internal fun AccountError(
    text: String,
    tag: String,
) {
    Text(
        text = text,
        style = CouliTypography.footnote,
        color = CouliColors.statusErrorText,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }.testTag(tag),
    )
}

/** 注销与换号依赖（App 在「我的」类路由页外层提供；没接时为 null）：封禁说明页、申诉维持结果页的「注销账号」入口用。 */
val LocalAccountDeps: androidx.compose.runtime.ProvidableCompositionLocal<AccountDeps?> =
    androidx.compose.runtime.staticCompositionLocalOf { null }

/**
 * 「| 注销账号」链接（RiskNotice 封禁态底部、AppealResultUpheld；G01：按路由可用性显示，since=null 时隐藏；经 Router 打开 DeleteAccount，来源 risk_notice）。
 */
@Composable
internal fun DeleteAccountLink(
    tag: String,
    linkStyle: TextStyle = CouliTypography.body,
    linkColor: Color = CouliColors.brandPrimary,
    separatorColor: Color = CouliColors.borderControl,
    separatorSilent: Boolean = false,
) {
    val account = LocalAccountDeps.current ?: return
    if (!deletionAvailable()) return
    Text(
        text = "|",
        style = CouliTypography.footnote,
        color = separatorColor,
        modifier = if (separatorSilent) Modifier.clearAndSetSemantics {} else Modifier,
    )
    LinkText(account.texts.text("settings.delete_account"), tag, linkStyle, linkColor) {
        account.env.openDeletion(com.couli.core.me.account.AccountRaw.RISK_NOTICE)
    }
}

/**
 * 注销入口是否可用（G01 / G-R17）：宿主提供了注销依赖且路由表含 DeleteAccount。[DeleteAccountLink] 的显隐与封禁说明句 / 「接下来可以」第 3 条
 * 用的是同一判据（APP-12w-c：句子提到注销 ⇔ 页面有注销入口）。只读，不发请求。
 */
@Composable
internal fun deletionAvailable(): Boolean {
    val account = LocalAccountDeps.current ?: return false
    return DeleteAccountController.ROUTE in account.env.availableRoutes()
}
