package com.couli.app.login

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.app.routing.AppRouting
import com.couli.app.trade.AuthManageEntry
import com.couli.app.trade.openAuthManage
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliDialog
import com.couli.core.designsystem.CouliIconButton
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSnackbar
import com.couli.core.designsystem.CouliSnackbarHost
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.SnackbarAnchor
import com.couli.core.me.MeDraftTexts
import com.couli.core.router.SessionState
import com.couli.feature.login.BindPhoneGuideDialog
import com.couli.feature.login.BindPhoneScreen
import com.couli.feature.login.LoginScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 设置页标记（UI 测试、冒烟用）。 */
const val SETTINGS_PAGE_TAG = "settings_page"
const val SETTINGS_LOGOUT_TAG = "settings_logout"
const val SETTINGS_LOGOUT_CONFIRM_TAG = "settings_logout_confirm"

/** Login 路由：真实登录页（APP-05a）。[restricted]：从强更页进入的受限登录（APP-02c 已有标记）。 */
@Composable
fun LoginRoute(
    login: AppLogin,
    restricted: Boolean,
) {
    val config = remember(restricted) { login.pageConfig(restricted) }
    LoginScreen(config)
}

/** BindPhone 路由：绑手机页（APP-05b；BindPhone / BindPhoneMerge）。 */
@Composable
fun BindPhoneRoute(login: AppLogin) {
    // 这一个绑手机页的回退栈条目：完成后只出栈它（APP-13a R1-05）
    val entryId = (androidx.lifecycle.compose.LocalLifecycleOwner.current as? androidx.navigation.NavBackStackEntry)?.id
    val config = remember(entryId) { login.bindPageConfig(entryId) }
    BindPhoneScreen(config)
}

/**
 * 设置页的早期占位（APP-05a 只放【退出登录】、APP-07 挂剪贴板开关）：生产已由 APP-12 的正式设置页（feature:me SettingsScreen，AppShell 接 AppMe 时）取代；
 * 这里只留给没有接「我的」的外壳单测（更早任务的测试不改）。
 */
@Composable
fun SettingsRoute(
    login: AppLogin,
    routing: AppRouting,
    onBack: () -> Unit,
    extra: @Composable () -> Unit = {},
) {
    val texts = LoginDraftTexts
    val session by routing.session.collectAsStateWithLifecycle()
    var confirming by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(CouliColors.backgroundCanvas)
                .safeDrawingPadding()
                .testTag(SETTINGS_PAGE_TAG),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = CouliSpacing.space1)) {
            CouliIconButton(icon = CouliIcons.back, label = texts.text("login.back"), onClick = onBack)
            Text(
                text = MeDraftTexts.text(SETTINGS_TITLE_KEY),
                style = CouliTypography.title,
                color = CouliColors.textPrimary,
                modifier = Modifier.semantics { heading() },
            )
        }
        // 授权管理的正式入口（BR-ID-17 细则，A-R1-14）：经 Router 打开，登录 / 隐私守卫照常
        AuthManageEntry(onOpen = { openAuthManage(routing) })
        // 其余设置项（APP-07：Android「打开 App 自动识别剪贴板」一行）；正式设置整页见 APP-12 SettingsScreen
        extra()
        if (session != SessionState.GUEST) {
            CouliButton(
                text = texts.text("settings.logout"),
                onClick = { confirming = true },
                variant = CouliButtonVariant.SECONDARY,
                loading = busy,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(CouliSpacing.space4)
                        .testTag(SETTINGS_LOGOUT_TAG),
            )
        }
    }
    if (confirming) {
        CouliDialog(
            title = texts.text("settings.logout.confirm"),
            confirmText = texts.text("settings.logout.confirm_ok"),
            onConfirm = {
                confirming = false
                busy = true
                scope.launch {
                    val done = login.logout()
                    busy = false
                    if (done) onBack()
                }
            },
            onDismissRequest = { confirming = false },
            dismissText = texts.text("settings.logout.confirm_cancel"),
        )
    }
}

/**
 * 登录成功后的提示（BR-INV-06 细则）：邀请码 bound、failed 都是自动消失的轻提示，ignored_existing_user 不提示；另有第三方新号的绑手机引导。
 * 不改变登录后的路由计划（AFTER-03）。显示在外壳上（登录页已关闭）。
 */
@Composable
fun LoginNoticeHost(
    login: AppLogin,
    anchor: SnackbarAnchor? = null,
) {
    val notice by login.notice.collectAsStateWithLifecycle()
    val texts = LoginDraftTexts
    val current = notice
    when {
        current == LoginNotice.InviteBound || current is LoginNotice.Message -> {
            LaunchedEffect(current) {
                delay(TOAST_MILLIS)
                login.consumeNotice()
            }
            val message = (current as? LoginNotice.Message)?.text ?: texts.text("invite.bound_toast")
            // 挂在 App 根部，不知道下面是哪一页：留出一条底栏的高度；给了 [anchor] 时也不压住浮在底栏上的提示条
            CouliSnackbarHost(Modifier.padding(bottom = CouliSpacing.space16 + CouliSpacing.space4), anchor) {
                CouliSnackbar(message = message, icon = if (current is LoginNotice.Message) null else CouliIcons.check)
            }
        }

        // 第三方新号绑手机引导（LoginBindPhoneGuide）：【暂不】、遮罩、返回 → 只恢复待办；【去绑定】→ BindPhone
        current is LoginNotice.BindPhoneGuide -> {
            BindPhoneGuideDialog(texts = texts, onSkip = login::guideSkipped, onGo = login::guideGo)
        }
    }
}

private const val TOAST_MILLIS = 2_000L

/** 设置页标题（「我的」草稿表 settings.title；登录页的设置入口与 login.settings 已在 APP-17a 删除）。 */
private const val SETTINGS_TITLE_KEY = "settings.title"
