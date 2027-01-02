package com.couli.app.shell

import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import com.couli.app.agent.AgentWithdrawSettingsRow
import com.couli.app.agent.AppAgent
import com.couli.app.agent.agentWithdrawNotice
import com.couli.app.agent.agentWithdrawRowShown
import com.couli.app.clipboard.AppClipboard
import com.couli.app.discovery.DiscoveryRoute
import com.couli.app.discovery.FAVORITES
import com.couli.app.discovery.HOT_RANK
import com.couli.app.home.AppHome
import com.couli.app.home.variantHomePreviewPages
import com.couli.app.login.AfterLoginFill
import com.couli.app.login.AppLogin
import com.couli.app.login.BindPhoneRoute
import com.couli.app.login.LoginRoute
import com.couli.app.login.PostLoginInvite
import com.couli.app.login.SettingsRoute
import com.couli.app.me.AppMe
import com.couli.app.me.meRoutePages
import com.couli.app.orders.AppOrders
import com.couli.app.orders.OrderDetailRoute
import com.couli.app.orders.OrderListRoute
import com.couli.app.privacy.AppPrivacy
import com.couli.app.routing.AppRouting
import com.couli.app.routing.PlaceholderRoutePage
import com.couli.app.routing.RouteDestination
import com.couli.app.search.AppSearch
import com.couli.app.search.ProductDetailRoute
import com.couli.app.search.SearchRoute
import com.couli.app.share.AppShare
import com.couli.app.share.BACKFILL
import com.couli.app.share.HUB
import com.couli.app.share.InviteBackfillRoute
import com.couli.app.share.ProductShareRoute
import com.couli.app.share.PromotionPage
import com.couli.app.share.ShareHubRoute
import com.couli.app.share.leaveOnReturn
import com.couli.app.trade.AuthManageRoute
import com.couli.app.update.AppUpdate
import com.couli.app.wallet.AppWallet
import com.couli.app.wallet.WALLET_ROUTES
import com.couli.app.wallet.WalletRoute
import com.couli.app.web.AppWeb
import com.couli.app.web.ExternalPageRoute
import com.couli.app.web.H5RoutePage
import com.couli.app.web.WebPageRoute
import com.couli.core.router.RouteNames
import com.couli.core.router.UpdateCheck

/**
 * 外壳登记的全部推入页面（路由名 → 页面；「我的」类页面只在接了 [me] 时登记，AgentChat、Me 两个 Tab 根在 [TabRoot] 里渲染，不在这里）。
 * 单独成函数，让「契约已放行的路由要么有页面、要么在不可用名单里」可以核对（AppRouting.UNHOSTED_ROUTES）。
 */
@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod") // 一个路由一行登记；接线逐项可选
internal fun shellRoutePages(
    routing: AppRouting,
    privacy: AppPrivacy,
    navController: NavHostController,
    homeContent: @Composable () -> Unit,
    update: AppUpdate? = null,
    web: AppWeb? = null,
    login: AppLogin? = null,
    search: AppSearch? = null,
    clipboard: AppClipboard? = null,
    orders: AppOrders? = null,
    wallet: AppWallet? = null,
    me: AppMe? = null,
    home: AppHome? = null,
    agent: AppAgent? = null,
): Map<String, @Composable (RouteDestination) -> Unit> =
    mapOf<String, @Composable (RouteDestination) -> Unit>(
        // 两类 WebView 容器（APP-04）；没有接线（只测外壳的单测）时是占位页
        RouteNames.WEB_PAGE to { page ->
            web?.let { WebPageRoute(page, it, routing) { navController.popBackStack() } } ?: PlaceholderRoutePage(page)
        },
        RouteNames.EXTERNAL_PAGE to { page ->
            web?.let { ExternalPageRoute(page, it) { navController.popBackStack() } } ?: PlaceholderRoutePage(page)
        },
        ShellTab.HOME.route to { _ -> homeContent() },
        RouteNames.FORCE_UPDATE to { _ -> update?.let { ForceUpdateRoute(it, routing, me?.account) } },
        // 强更状态下能到登录页只有一条路：从强更页进入（受限登录，BR-ID-01「受限会话」）
        RouteNames.LOGIN to { page ->
            val restricted = routing.update.value == UpdateCheck.BELOW_MIN
            login?.let { LoginRoute(it, restricted) } ?: PlaceholderRoutePage(page, restrictedLogin = restricted)
        },
        // 绑手机（APP-05b）：第三方登录未绑手机时由守卫或绑手机引导打开
        RouteNames.BIND_PHONE to { page ->
            login?.let { BindPhoneRoute(it) } ?: PlaceholderRoutePage(page)
        },
        // 设置页：接了「我的」（APP-12）时由下面的 meRoutePages 替换；没接时（只测外壳与更早任务的单测）保留 APP-05a 的退出登录与 APP-07 的剪贴板开关
        SETTINGS_ROUTE to { page ->
            login?.let {
                SettingsRoute(it, routing, onBack = { navController.popBackStack() }) {
                    clipboard?.let { board -> ClipboardSettingsSlot(board, privacy) }
                }
            } ?: PlaceholderRoutePage(page)
        },
        // 搜索与商品详情（APP-06a）；没有接线（只测外壳的单测）时是占位页
        SEARCH_ROUTE to { page ->
            search?.let { SearchRoute(it, page, home) { navController.popBackStack() } } ?: PlaceholderRoutePage(page)
        },
        PRODUCT_DETAIL_ROUTE to { page ->
            search?.let { ProductDetailRoute(it, page, me) { navController.popBackStack() } } ?: PlaceholderRoutePage(page)
        },
        // 分享商品页（APP-13s）：契约 since 仍为 null，Router 只在 Debug / Staging 的路由可用性覆盖打开时放行；没接线时是占位页
        HOT_RANK to { page ->
            if (me != null && clipboard != null) {
                DiscoveryRoute(page, me, clipboard) { navController.popBackStack() }
            } else {
                PlaceholderRoutePage(page)
            }
        },
        FAVORITES to { page ->
            if (me != null && clipboard != null) {
                DiscoveryRoute(page, me, clipboard, search?.favorites) { navController.popBackStack() }
            } else {
                PlaceholderRoutePage(page)
            }
        },
        HUB to { page ->
            val share = search?.share
            if (me != null && clipboard != null && share != null) {
                val back = {
                    navController.popBackStack()
                    Unit
                }
                PromotionPage(me, HUB, back) { ShareHubRoute(it, clipboard, share, back) }
            } else {
                PlaceholderRoutePage(page)
            }
        },
        BACKFILL to { page ->
            if (me != null && clipboard != null) {
                val entryId = (LocalLifecycleOwner.current as? NavBackStackEntry)?.id
                val onTop = { entryId != null && navController.currentBackStackEntry?.id == entryId }
                // 只退这一页：已经离开、上面还有别的页、或说不准自己是哪一页时不动
                val back: () -> Unit = { if (onTop()) navController.popBackStack() }
                val onBound = leaveOnReturn(onTop, back)
                val afterLogin = { epoch: Long ->
                    if (PostLoginInvite.opened(page)) routing.loginFill.claim(entryId, epoch) ?: AfterLoginFill() else null
                }
                PromotionPage(me, BACKFILL, back, afterLogin) { access ->
                    val prefill = { routing.invitePrefill.claim(entryId, access.user.epoch) }
                    InviteBackfillRoute(access, clipboard::pasteForInvite, prefill, { afterLogin(access.user.epoch) }, onBound, back)
                }
            } else {
                PlaceholderRoutePage(page)
            }
        },
        AppShare.PRODUCT_SHARE_ROUTE to { page ->
            val share = search?.share
            val back: () -> Unit = { navController.popBackStack() }
            if (me != null && share != null) {
                PromotionPage(me, AppShare.PRODUCT_SHARE_ROUTE, back) { access ->
                    ProductShareRoute(share, page, back, access)
                }
            } else {
                PlaceholderRoutePage(page)
            }
        },
        // 订单（APP-08）：订单 Tab 根与订单详情；没有接线（只测外壳的单测）时是占位页
        ShellTab.ORDERS.route to { page ->
            orders?.let { OrderListRoute(it, page) } ?: PlaceholderRoutePage(page)
        },
        ORDER_DETAIL_ROUTE to { page ->
            orders?.let { OrderDetailRoute(it, page) { navController.popBackStack() } } ?: PlaceholderRoutePage(page)
        },
        // 授权管理（APP-06b，BR-ID-17 细则「授权管理页」）：从「我的」与设置进入（需要登录，守卫负责）
        AUTH_MANAGE_ROUTE to { page ->
            search?.trade?.let { AuthManageRoute(it, search) { navController.popBackStack() } } ?: PlaceholderRoutePage(page)
        },
        // 按路由名打开的授权说明（AI 的去授权卡、首页弹窗）没有购买上下文，弹不出半屏：进授权管理，由用户自己点【去授权】，不自动发起
        AUTH_SHEET_ROUTE to { page ->
            search?.trade?.let { AuthManageRoute(it, search) { navController.popBackStack() } } ?: PlaceholderRoutePage(page)
        },
        // 隐私中心：接了「我的」（APP-12）时由下面的 meRoutePages 替换（强更受限上下文只给协议、清单与撤回）；没接时保留占位与强更标记（R1-05）
        PRIVACY_CENTER_ROUTE to { page ->
            PlaceholderRoutePage(page, fromForceUpdate = routing.update.value == UpdateCheck.BELOW_MIN)
        },
    ) + h5RoutePages(web, routing) { navController.popBackStack() } +
        // 钱包、提现、提现记录、收款账号、实名、劳务协议（APP-09）；没有接线（只测外壳的单测）时是占位页
        walletRoutePages(wallet) { navController.popBackStack() } +
        // 设置、隐私中心、关于、封禁说明、申诉（APP-12）：接线后替换更早任务的占位
        (
            if (me != null) {
                meRoutePages(
                    me,
                    { navController.popBackStack() },
                    clipboard?.let { board ->
                        { ClipboardSettingsSlot(board, privacy) }
                    },
                    clipboardRowShown = { clipboard != null && clipboardSettingsShown(clipboard, privacy) },
                    // 【撤回 AI 服务同意】（APP-10 G18）：什么时候出只按 BR-AI-13 细则
                    agentRow = {
                        if (agent != null && agentWithdrawRowShown(agent)) {
                            { AgentWithdrawSettingsRow(agent) }
                        } else {
                            null
                        }
                    },
                    settingsNotice = { agent?.let { agentWithdrawNotice(it) } },
                )
            } else {
                emptyMap()
            }
        ) +
        // HomePreview（APP-11，debug / staging；Release 为空表）：【退出预览】只关发起的这一个回退栈条目（APP-09 第 50 条）
        variantHomePreviewPages(home, routing) { entryId ->
            if (entryId == null || navController.currentBackStackEntry?.id == entryId) navController.popBackStack()
        }

/** 钱包一组路由（APP-09）；没有接线（只测外壳的单测）时是占位页。 */
private fun walletRoutePages(
    wallet: AppWallet?,
    onBack: () -> Unit,
): Map<String, @Composable (RouteDestination) -> Unit> =
    WALLET_ROUTES.associateWith { _ ->
        { page: RouteDestination ->
            if (wallet != null) {
                val entryId = (LocalLifecycleOwner.current as? NavBackStackEntry)?.id
                WalletRoute(wallet, page, entryId, onBack)
            } else {
                PlaceholderRoutePage(page)
            }
        }
    }

/**
 * routes.json 里 kind=h5 的路由（FindOrder、Ledger、Help 等）→ 可信容器按 h5_base_url + h5_path 加载（[H5RoutePage]）；没有接线（只测外壳的单测）
 * 时是占位页。
 */
private fun h5RoutePages(
    web: AppWeb?,
    routing: AppRouting,
    onClose: () -> Unit,
): Map<String, @Composable (RouteDestination) -> Unit> =
    com.couli.generated.Routes.all.values
        .filter { it.kind == com.couli.generated.RouteKind.H5 }
        .associate { spec ->
            spec.name to { page: RouteDestination ->
                when {
                    web == null -> {
                        PlaceholderRoutePage(page)
                    }

                    // 协议有包内副本时先看包内（BR-ID-11 细则「包内协议副本」），其余情形还是同一个 H5 页
                    spec.name == AGREEMENT_ROUTE -> {
                        AgreementRoutePage(page, web, onClose) { H5RoutePage(page, spec, web, routing, onClose) }
                    }

                    else -> {
                        H5RoutePage(page, spec, web, routing, onClose)
                    }
                }
            }
        }

private const val PRODUCT_DETAIL_ROUTE = "ProductDetail"
private const val AUTH_MANAGE_ROUTE = "AuthManage"
private const val AUTH_SHEET_ROUTE = "AuthSheet"
private const val ORDER_DETAIL_ROUTE = "OrderDetail"
