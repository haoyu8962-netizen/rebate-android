package com.couli.feature.web

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.couli.core.bridge.BridgeHost
import com.couli.core.bridge.BridgeUi
import com.couli.core.bridge.ExternalNavDecision
import com.couli.core.bridge.ExternalNavPolicy
import com.couli.core.bridge.TrustedAuthSync
import com.couli.core.clientcore.ClientEvent
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIconButton
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTypography
import com.couli.generated.DefaultTexts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 页面标记（UI 测试用）。 */
const val TRUSTED_WEB_TAG = "trusted_web_page"
const val EXTERNAL_WEB_TAG = "external_web_page"
const val EXTERNAL_SEARCH_TAG = "external_web_search"
const val TITLE_BAR_TAG = "web_title_bar"
const val CLOSE_TAG = "web_close"
const val FULLSCREEN_TAG = "external_web_fullscreen"
const val BACK_TAG = "web_back"
private const val TRUSTED_HOLDER_KEY = "couli_trusted_web"
private const val EXTERNAL_HOLDER_KEY = "couli_external_web"
private const val BACK_LABEL_KEY = "external_page.back"
private const val TRUSTED_BACK_LABEL_KEY = "web_page.back"
private const val MAX_TITLE_LINES = 3

private fun text(key: String): String = DefaultTexts.text(key).orEmpty()

/** 可信容器一个路由实例保留的状态（[WebContainerHolder]）。 */
@Suppress("TooManyFunctions") // 加载、失败、返回、切号、重建与维护各一个入口
internal class TrustedWebHolder : WebContainerHolder() {
    /** ui.setNavBar 的全部参数（第 23 条）；H5 设过标题后不再用页面 <title> 覆盖。 */
    val navBar = NavBarState()
    var pageTitle by mutableStateOf("")

    /** H5 经 ui.showLoading 显示的加载层（文字可空）与主文档自己的加载提示：分开记，互不清掉。 */
    var h5Loading by mutableStateOf<String?>(null)
    var documentLoading by mutableStateOf(false)
    var controller by mutableStateOf<TrustedWebViewController?>(null)

    /** 设备此刻有没有网络（最新一次组合给的）；只用来决定失败态说哪一句。 */
    var isOffline: () -> Boolean = { false }

    /** 失败时设备没有网络：显示断网，而不是页面加载失败。 */
    var offline by mutableStateOf(false)
        private set

    /** 页面级维护开关已关掉这个页面：显示维护页，不加载 H5。 */
    var maintenance by mutableStateOf(false)
        private set

    /** 失败态此刻是否显示：退回上一页、上一页已在加载时让给骨架。 */
    val showsFailure: Boolean get() = failed && !(leavingFailed && documentLoading)
    val showsSkeleton: Boolean get() = documentLoading && !showsFailure
    val h5LoadingText: String? get() = h5Loading.takeUnless { showsFailure }
    var onOpenExternal: (String) -> Unit = {}

    /** 网页经 media.previewImage 打开的大图；null 为没有在看。 */
    var preview by mutableStateOf<WebImagePreview?>(null)

    /** 网页区域内底部还要让开的高度（dp）；读的时候按当前布局现算（app.getEnv 的 safe_area.bottom）。 */
    var bottomSafeArea: () -> Int = { 0 }

    /** 当前这份目标的可信页面槽位（F-X-25 v2：切号时槽位不变，里面的 WebView 与控制器换新）。 */
    var page: TrustedWebPage? = null

    /** 正在第一次建页面（组合里）：这时交来的 WebView 直接由 AndroidView 取走，不必再推进代次。 */
    private var creating = false

    /** 当前这份 WebView 用的地址与可信配置（第一次进入组合时取；首次没加载成、重试时换成重新生成的一份，R3-03）。 */
    var target: TrustedWebTarget? = null

    /** 当前 WebView 是否已按可信源开始加载过（没有的话重试要换新地址与配置重建，而不是 reload 空页）。 */
    var loaded = false

    /**
     * WebView 的代次：重试时换新地址与配置要重建页面；切号时页面槽位拆掉旧 WebView、在新存储上新建（被盖住时在后台建好）。代次一变
     * AndroidView 随之重建，挂上槽位此刻的那份 WebView（拆后到建前是空白占位）。
     */
    var generation by mutableIntStateOf(0)

    /** 取这个实例的页面槽位（第一次时用 [create] 建）。 */
    fun obtainPage(
        context: Context,
        create: (Context) -> TrustedWebPage,
    ): TrustedWebPage {
        val wrapped = contextFor(context)
        page?.let { return it }
        creating = true
        try {
            return create(wrapped).also { page = it }
        } finally {
            creating = false
        }
    }

    /** 槽位此刻要显示的视图：当前 WebView（先从上一次组合的位置摘下），没有时是空白占位。 */
    fun currentView(context: Context): View = page?.webView?.also { it.detach() } ?: View(context)

    /** 从失败的页面退回上一页，正等上一页提交。 */
    private var leavingFailed by mutableStateOf(false)

    /**
     * 返回（标题栏左侧与系统返回共用）：页内有历史先后退，没有再关闭容器。失败态等上一页真的提交了才收起（[onDocumentStarted]）：
     * 后退若只是同一文档里的历史切换，不会有新文档，先收起就会露出服务器的错误正文、也没有【重试】。
     */
    fun back() {
        val current = controller?.takeIf { it.canGoBack() && !maintenance } ?: return close()
        leavingFailed = failed
        current.goBack()
    }

    /** 主文档加载失败（错误正文随后仍会提交，不收回失败态）。 */
    fun onLoadFailed() {
        // 切号没换成（旧文档已隔离）：标题栏不能留着上一个账号的标题
        if (page?.authBlocked == true) forgetDocument()
        leavingFailed = false
        offline = isOffline()
        failed = true
    }

    /** 换了要加载的地址：可信就收起失败态，不可信直接显示失败。 */
    fun onTargetChecked(trusted: Boolean) = if (trusted) failed = false else onLoadFailed()

    /** 新文档已提交：叫出加载层、大图的那份文档已不在（新文档的桥调用都在这之后才放行）。 */
    fun onDocumentStarted() {
        h5Loading = null
        preview = null
        if (leavingFailed) failed = false
        leavingFailed = false
    }

    /** 失败时不收标题：那是服务器错误页自带的（如「502 Bad Gateway」）。 */
    fun onTitle(title: String) {
        if (!failed) pageTitle = title
    }

    /** 旧文档已不在：它叫出的加载层与大图、设过的标题栏和网页标题都不留给下一份（切号后不能还显示上一个账号的标题）。 */
    private fun forgetDocument() {
        h5Loading = null
        preview = null
        pageTitle = ""
        navBar.reset()
    }

    /** 页面在维护（第一次进入与【重试】时各判一次）：拆掉已建的页面并注销登记，切号时不会在后台又加载它。 */
    fun checkMaintenance(now: Boolean): Boolean {
        if (now && !maintenance) {
            maintenance = true
            documentLoading = false
            if (page != null) dropPage()
        }
        return maintenance
    }

    /** 槽位换了 WebView（切号新建、拆除）：控制器跟着换，界面按新代次重挂；旧文档留下的东西随它消失。 */
    fun onPageChanged(current: TrustedWebPage) {
        if (page !== current) return
        forgetDocument()
        controller = current.controller
        if (!creating) generation += 1
    }

    /** 换一份 [fresh] 目标重建页面（拆掉旧的；不是出栈拆除，容器实例仍在）。 */
    fun rebuild(fresh: TrustedWebTarget) {
        target = fresh
        dropPage()
    }

    private fun dropPage() {
        forgetDocument()
        controller = null
        loaded = false
        replaceWebView()
        page = null
        generation += 1
    }
}

/** 可信容器一次加载的目标：地址与可信配置（H5 路由的地址由生效配置拼出，重试时重新生成，R3-03）。 */
data class TrustedWebTarget(
    val url: String,
    val config: TrustedWebConfig,
)

/**
 * WebPage：可信容器页面（原生标题栏，H5 可经 ui.setNavBar 改标题与显隐）。[hostFactory] 用容器的 [BridgeUi] 和容器实例自己的协程
 * 作用域（随路由出栈取消，被盖住时不取消）建宿主；返回 null 时不注入桥。地址不在可信源里时不加载，直接显示错误页。
 *
 * WebView 始终在同一个组合位置（R1-04、共性第 36 条）：immersive 只改内容区的上边距（标题栏浮在页面上或占位），错误页与加载提示
 * 都是盖在 WebView 上的覆盖层，切换时不重建 WebView、不丢地址、历史与表单。页面槽位（[TrustedWebPage]）与其 WebView、控制器归
 * [TrustedWebHolder]，出栈时拆除。
 *
 * 四种状态画面（app-web-page §1）：主文档加载时是骨架，断网、加载失败带【重试】，维护带【返回】。它们都盖满内容区，触摸落不到下面的
 * 网页。标题依次取 H5 发来的标题、[defaultTitle]（H5 路由的页面名）、网页自己的标题。
 */
@Composable
@Suppress("CyclomaticComplexMethod", "LongMethod", "LongParameterList") // 标题栏的各个 setNavBar 参数、覆盖层与容器实例的保留
fun TrustedWebScreen(
    url: String,
    config: TrustedWebConfig,
    hostFactory: (BridgeUi, CoroutineScope) -> BridgeHost?,
    onOpenExternal: (String) -> Unit,
    onClose: () -> Unit,
    /**
     * 【重试】时重新读取生效配置、重新生成地址（R3-03、共性第 29 条）；null 为沿用 [url] 与 [config]。首次没加载成的，用新的一份重建
     * WebView 并明确加载新地址；已加载过的照旧 reload。https、白名单与桥的可信源仍按新配置校验。
     */
    retarget: (() -> TrustedWebTarget)? = null,
    /**
     * 切号协调器（F-X-25）：页面槽位建好即登记（被盖住、退出组合不注销，页面拆掉——出栈、重建、进入维护——才注销）。生产的可信会话容器必须传 App 的那一份；
     * 身份未比对或存在待清理时首次加载由它在存储就绪后发起，补清失败显示错误页，【重试】先补清再加载。
     */
    authSync: TrustedAuthSync? = null,
    /**
     * 可信 WebView 工厂（F-X-25 D10-310 (6)）：生产的可信会话容器必须传 App 的那一份（建好即挂在当前可信存储上）；null 为默认配置文件
     * （不涉及会话的独立容器、既有测试，WebView 由 [LocalWebViewFactory] 建）。
     */
    webViews: TrustedWebViewFactory? = null,
    /** H5 没发标题时显示的页面名；null 时用网页自己的标题。 */
    defaultTitle: String? = null,
    /** 这个页面是否在维护（03 §8.3）：进入时与【重试】时各查一次，为 true 时不建 WebView、不加载。已经打开的页面不中途打断。 */
    underMaintenance: () -> Boolean = { false },
    /** 设备此刻没有网络（失败时用来区分断网与加载失败）。 */
    isOffline: () -> Boolean = { false },
) {
    val holder: TrustedWebHolder = viewModel(key = TRUSTED_HOLDER_KEY)
    if (holder.target == null) {
        holder.target = TrustedWebTarget(url, config)
        holder.checkMaintenance(underMaintenance())
    }
    BindToBackStackEntry(holder)
    holder.onClose = onClose
    holder.isOffline = isOffline
    holder.onOpenExternal = onOpenExternal
    val navBar = holder.navBar
    val base = LocalWebViewFactory.current
    // 会话容器（交了协调器）必须同时交可信工厂，不静默落回默认配置文件（评审 v2 r1 S2-06）
    require((authSync == null) == (webViews == null)) { "TrustedWebScreen: authSync and webViews must be passed together" }
    val factory = webViews ?: remember(base) { TrustedWebViewFactory.defaultProfile(base) }
    BackHandler { holder.back() }
    LifecycleEvents(onResume = { holder.controller?.onResume() }, onPause = { holder.controller?.onPause() })
    StatusBarAppearance(navBar.statusBarStyle)
    LaunchedEffect(holder.controller, navBar.bounce) { navBar.bounce?.let { holder.controller?.setBounce(it) } }
    val fontScale = LocalDensity.current.fontScale
    LaunchedEffect(holder.controller, fontScale) { holder.controller?.setFontScale(fontScale) }
    val insets = trustedWebInsets(navBar.hideBottomSafeArea, WindowInsets.safeDrawing, WindowInsets.ime)
    val safeDrawing = WindowInsets.safeDrawing
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    holder.bottomSafeArea = { uncoveredBottom(safeDrawing, trustedWebInsets(navBar.hideBottomSafeArea, safeDrawing, ime), density) }
    var barHeight by remember { mutableStateOf(0.dp) }
    val contentTop = if (navBar.visible && !navBar.immersive) barHeight else 0.dp
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(CouliColors.backgroundCanvas)
                .windowInsetsPadding(insets)
                .testTag(TRUSTED_WEB_TAG),
    ) {
        Box(modifier = Modifier.fillMaxSize().padding(top = contentTop)) {
            if (!holder.tornDown && !holder.maintenance) {
                key(holder.generation) {
                    AndroidView(
                        // 还没加载过内容的 WebView 会把白底画到自己范围外，盖住标题栏：裁在自己的范围里
                        modifier = Modifier.fillMaxSize().clipToBounds(),
                        factory = { context ->
                            val target = holder.target ?: TrustedWebTarget(url, config)
                            holder.obtainPage(context) { wrapped ->
                                createTrustedPage(wrapped, holder, target, hostFactory, factory, authSync)
                            }
                            holder.currentView(context).fillParent()
                        },
                        update = { it.hideFromAccessibility(holder.showsFailure) },
                    )
                }
            }
            when {
                holder.maintenance -> {
                    MaintenanceCover(onBack = holder::back)
                }

                holder.showsFailure -> {
                    FailureCover(offline = holder.offline) {
                        if (!holder.checkMaintenance(underMaintenance())) retry(holder, retarget)
                    }
                }

                holder.showsSkeleton -> {
                    PageSkeleton()
                }
            }
            if (!holder.maintenance) holder.h5LoadingText?.let { LoadingOverlay(it) }
        }
        if (navBar.visible || holder.maintenance) {
            // 沉浸：页面铺到标题栏下面，标题栏浮在页面之上（缺省透明，H5 可经 bg_color / bg_gradient 着色）；非沉浸时内容区让出标题栏高度
            Box(modifier = Modifier.fillMaxWidth().onSizeChanged { barHeight = with(density) { it.height.toDp() } }) {
                TitleRow(
                    title = navBar.title ?: defaultTitle ?: holder.pageTitle,
                    subtitle = null,
                    onClose = holder::close.takeUnless { navBar.hideClose },
                    background = navBar.background.takeIf { it.isNotEmpty() } ?: if (navBar.immersive) emptyList() else DEFAULT_BAR,
                    textColor = navBar.textColor ?: CouliColors.textPrimary,
                    onBack = holder::back,
                    backLabelKey = TRUSTED_BACK_LABEL_KEY,
                    wrapTitle = true,
                )
            }
        }
    }
    holder.preview?.let { preview -> key(preview) { WebImagePreviewDialog(preview, onClose = { holder.preview = null }) } }
}

/** 建这个实例的页面槽位（只在第一次进入组合时）：WebView 与可信控制器由槽位经 [webViews] 建；拆除动作登记进 [holder]。 */
@Suppress("LongParameterList")
private fun createTrustedPage(
    context: Context,
    holder: TrustedWebHolder,
    target: TrustedWebTarget,
    hostFactory: (BridgeUi, CoroutineScope) -> BridgeHost?,
    webViews: TrustedWebViewFactory,
    authSync: TrustedAuthSync?,
): TrustedWebPage {
    val url = target.url
    val config = target.config
    val ui =
        ContainerUi(
            toast = { message, long -> Toast.makeText(context, message, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show() },
            loading = { holder.h5Loading = it },
            navBar = holder.navBar::apply,
            preview = { urls, index -> holder.preview = WebImagePreview(urls, index) },
            bottom = { holder.bottomSafeArea() },
            close = holder::close,
        )
    val callbacks =
        object : TrustedWebCallbacks {
            override fun onOpenExternal(url: String) = holder.onOpenExternal(url)

            override fun onLoadFailed() = holder.onLoadFailed()

            override fun onTitle(title: String) = holder.onTitle(title)

            override fun onPageStarted() = holder.onDocumentStarted()

            override fun onLoadingChanged(loading: Boolean) {
                holder.documentLoading = loading
            }

            override fun onAuthRecovered() {
                // 补清成功、已在新存储上建好新账号的文档：收起补清失败时的错误页
                holder.failed = false
                holder.loaded = true
            }
        }
    var created: TrustedWebPage? = null
    val page =
        TrustedWebPage(context, webViews, config, { hostFactory(ui, holder.viewModelScope) }, callbacks, authSync) {
            created?.let(holder::onPageChanged)
        }
    created = page
    page.onRetired = { holder.onPageChanged(page) }
    holder.page = page
    holder.controller = page.controller
    holder.onTeardown(
        invalidate = {
            page.webView?.let { web -> (web.parent as? android.view.ViewGroup)?.removeView(web) }
            page.invalidateCalls()
        },
        destroy = page::destroy,
    )
    holder.onTargetChecked(config.allows(url))
    holder.loaded = page.load(url)
    holder.controller = page.controller
    return page
}

/**
 * 【重试】（R3-03、F-AND-26）：每次都按重新读取的生效配置生成新的一份（[retarget]）并与当前这份比较——
 * - 首次没加载成的（地址拼不出、可信源还没下发），或已发起加载但新配置的地址 / 可信配置变了（如 LKG 的旧基址打不开、随后新配置换了基址），
 *   按新的一份校验后重建 WebView 与控制器并明确加载新地址（桥的可信源规则在建控制器时装上）；
 * - 地址与可信配置都没变的，按当前这份再判一次后 reload。
 * 新的一份不可信（不是 https、不在白名单）时继续显示加载失败，不加载。
 * 切号隔离中的（补清 / 身份比对失败，F-X-25 I3）：先交协调器补清，成功后由它新建并加载入口地址；不在这里直接加载或重建。
 */
private fun retry(
    holder: TrustedWebHolder,
    retarget: (() -> TrustedWebTarget)?,
) {
    val blocked = holder.page?.takeIf { it.authBlocked }
    if (blocked != null) {
        holder.failed = false
        blocked.retryAuth()
    } else {
        retryLoad(holder, retarget)
    }
}

private fun retryLoad(
    holder: TrustedWebHolder,
    retarget: (() -> TrustedWebTarget)?,
) {
    val current = holder.target ?: return
    val fresh = retarget?.invoke()
    if (fresh != null && (!holder.loaded || fresh != current)) {
        holder.onTargetChecked(fresh.config.allows(fresh.url))
        holder.rebuild(fresh)
        return
    }
    holder.onTargetChecked(current.config.allows(current.url))
    if (!holder.failed) holder.controller?.reload()
}

/** 页面交来的全屏视图（WebChromeClient.onShowCustomView）与退出回调。 */
internal class FullscreenView(
    val view: View,
    val exit: () -> Unit,
)

/** 全屏期间隐藏系统栏（可滑出），退出后恢复。 */
@Composable
private fun SystemBarsHidden(hidden: Boolean) {
    val view = LocalView.current
    DisposableEffect(hidden, view) {
        val window = view.context.findActivity()?.window
        if (!hidden || window == null) {
            onDispose { }
        } else {
            val insets = WindowCompat.getInsetsController(window, view)
            insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insets.hide(WindowInsetsCompat.Type.systemBars())
            onDispose { insets.show(WindowInsetsCompat.Type.systemBars()) }
        }
    }
}

/** 状态栏图标深浅（ui.setNavBar status_bar_style：light = 浅色图标、dark = 深色图标）；离开页面时恢复。 */
@Composable
private fun StatusBarAppearance(style: String?) {
    val view = LocalView.current
    DisposableEffect(style, view) {
        val window = view.context.findActivity()?.window
        if (style == null || window == null) {
            onDispose { }
        } else {
            val insets = WindowCompat.getInsetsController(window, view)
            val before = insets.isAppearanceLightStatusBars
            insets.isAppearanceLightStatusBars = style == STYLE_DARK
            onDispose { insets.isAppearanceLightStatusBars = before }
        }
    }
}

internal fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

private const val STYLE_DARK = "dark"
private const val DOWNLOAD_BLOCKED = "external_page.download_blocked"
private const val DOWNLOAD_UNSUPPORTED = "external_page.download_unsupported"
private const val PRODUCT_UNRESOLVED = "external_page.product_unresolved"
private val TOP_AND_SIDES = WindowInsetsSides.Top + WindowInsetsSides.Horizontal

/**
 * 可信容器的安全区留白：默认四边 safeDrawing（已含键盘）。页面声明 hide_bottom_safe_area 时，底部导航条区域交给页面自己画，
 * 但键盘仍要让开：MainActivity 是 adjustResize + edge-to-edge，系统不整体上推窗口，这里不留键盘那一段，页面底部的输入框会被键盘盖住。
 */
internal fun trustedWebInsets(
    hideBottomSafeArea: Boolean,
    safeDrawing: WindowInsets,
    ime: WindowInsets,
): WindowInsets = if (hideBottomSafeArea) safeDrawing.only(TOP_AND_SIDES).union(ime.only(WindowInsetsSides.Bottom)) else safeDrawing

private val DEFAULT_BAR: List<Color>
    @androidx.compose.runtime.Composable @androidx.compose.runtime.ReadOnlyComposable
    get() = listOf(CouliColors.backgroundCanvas)

/** 第三方页容器一个路由实例保留的状态（[WebContainerHolder]）。 */
@Suppress("TooManyFunctions") // 加载、失败、返回、识别、提示与重建各一个入口
internal class ExternalWebHolder : WebContainerHolder() {
    var host by mutableStateOf("")
    var browserExit by mutableStateOf(false)

    /** 平台页面被拦时的提示带【去搜索】（BR-ATTR-29 ②(b)、共性第 21、31 条）：主框架、子框架、新窗口、初始地址被拦都提供。 */
    var notice by mutableStateOf<ExternalNotice?>(null)

    /** 第一个地址就被拦下，没有加载任何网页：整页显示结果，不露出空白容器。 */
    var emptyPage by mutableStateOf(false)
        private set

    /** 在途的那次商品识别（null = 没有）。 */
    private var recognition by mutableStateOf<Any?>(null)
    val recognizing: Boolean get() = recognition != null

    /** 第一个地址是商品、详情已经打开：从详情返回时这个空容器跟着关掉。 */
    var emptyAfterDetail by mutableStateOf(false)
        private set
    var controller by mutableStateOf<ExternalWebViewController?>(null)

    /** 页面的全屏请求（第 25、42 条）：页面交来的全屏视图与退出回调；标题栏不因此隐藏。 */
    var fullscreen by mutableStateOf<FullscreenView?>(null)
    var onProductIntent: (ProductIntent) -> Unit = {}

    /** 识别入口：最新一次组合给的那个。 */
    val products = ProductsSlot()

    /** 页面离开过前台、还没回来：这期间的命中不识别。刚打开、还在进场的不算。 */
    private var away = false

    /** 主文档在加载。 */
    var loading by mutableStateOf(false)

    /** 容器里有看得见的网页：这时点开下一页只在顶上显示进度，原来的网页还在；没有就用骨架盖住空白。 */
    var pageVisible by mutableStateOf(false)
        private set

    /** 正从错误页离开（重试、后退）：等新文档期间不再显示「打不开」。 */
    private var leavingFailed by mutableStateOf(false)
    val showsFailure: Boolean get() = failed && !(leavingFailed && loading)
    val showsSkeleton: Boolean get() = loading && !pageVisible && !emptyPage && !showsFailure
    val showsProgress: Boolean get() = loading && pageVisible && !emptyPage && !showsFailure

    /** 当前主文档里的内嵌框架已经提示过。 */
    private var frameAnnounced = false
    var browserAvailable: Boolean = true

    /** 导航被拦下（[frame] 为初始地址时没有网页可留）。 */
    fun onIntercepted(frame: NavFrame) {
        if (frame != NavFrame.INITIAL) return
        emptyPage = true
        reveal()
    }

    /** 平台页面被拦下，提示并给【去搜索】：内嵌框架在同一份主文档里只提示一次（BR-TEXT-14 表 C），其余每次都提示。 */
    fun onBlocked(frame: NavFrame) {
        onIntercepted(frame)
        if (frame == NavFrame.SUBFRAME) {
            if (frameAnnounced) return
            frameAnnounced = true
        }
        notice = ExternalNotice(text("external_page.union_host_blocked"), search = true)
    }

    /** 主框架换了一份文档：上一页的拦截提示收起，内嵌框架重新计。 */
    fun onDocumentStarted() {
        frameAnnounced = false
        dismissBlocked()
    }

    /** 整页换成「打不开」，正在全屏的先退出；[pageKept] 为原来的网页还在下面。 */
    fun onFailed(pageKept: Boolean) {
        leavingFailed = false
        notice = null
        if (!pageKept) pageVisible = false
        leaveFullscreen()
    }

    /** 退出全屏并告诉系统（只说一次）；没在全屏时返回 false。 */
    fun leaveFullscreen(): Boolean {
        val current = fullscreen ?: return false
        fullscreen = null
        current.exit()
        return true
    }

    /** 网页请求全屏；「打不开」还没解除时拒绝。 */
    fun enterFullscreen(
        view: View,
        exit: () -> Unit,
    ) {
        if (failed) exit() else fullscreen = FullscreenView(view, exit)
    }

    /** 收起「打不开」，露出下面的网页。 */
    fun reveal() {
        failed = false
        leavingFailed = false
    }

    fun onDocumentVisible() {
        pageVisible = true
    }

    /** 收起拦截提示（它没有关闭按钮）：换了网页，或用户接着操作网页。 */
    fun dismissBlocked() {
        if (notice?.search == true) notice = null
    }

    /** 识别 [intent] 并打开详情；作废的什么都不改。 */
    suspend fun openProduct(intent: ProductIntent) {
        val products = intent.products
        if (products == null || tornDown || away) return
        val turn = Any()
        val started = {
            recognition = turn
            notice = null
        }
        try {
            when (val result = products.open(intent.url, started)) {
                ProductOpening.Opened -> {
                    emptyAfterDetail = emptyPage
                    intent.report(true)
                }

                is ProductOpening.Failed -> {
                    notice = ExternalNotice(text(result.textKey))
                    intent.report(false)
                }

                ProductOpening.Dropped -> {
                    Unit
                }
            }
        } finally {
            if (recognition === turn) recognition = null
        }
    }

    /** 页面暂停（进场途中就退到后台的，只有停止）。 */
    fun onAway() {
        away = true
        dropProduct()
    }

    /** 页面回到前台：离开期间的命中再作废一次；刚打开、第一次到前台的不动。 */
    fun onReturned() {
        if (away) dropProduct()
        away = false
        if (emptyAfterDetail) close()
    }

    /** 页面暂停或关闭：在途的识别和还没轮到的命中作废，回来也不补开。 */
    fun dropProduct() {
        products.current?.cancel()
        recognition = null
    }

    /** 错误页的【重试】。原来的网页还在时先露出它，顶上显示进度。 */
    fun retry(url: String) {
        emptyPage = false
        notice = null
        val current = controller ?: return
        if (current.pageKept) reveal() else leavingFailed = failed
        current.retry(url)
    }

    /**
     * 页内返回（标题栏左侧与系统返回共用）：新地址没打开、原来的网页还在时回到它；否则网页有历史先后退，没有再关闭容器（03 §5.1、共性第 11、38 条）。
     */
    fun back() {
        val current = controller
        when {
            current == null -> {
                close()
            }

            failed && current.pageKept -> {
                current.returnToPage()
                reveal()
            }

            current.cancelReopening() -> {
                Unit
            }

            !current.canGoBack() -> {
                close()
            }

            failed -> {
                leavingFailed = true
                current.goBackFromFailure()
            }

            else -> {
                current.goBack()
            }
        }
    }
}

/**
 * ExternalPage：第三方页容器页面。标题栏左侧【返回】（有网页历史先后退，没有就关闭容器），中间固定显示当前主框架的主机名
 * （[subtitle] 只作副标题），右侧【关闭】直接关闭整个容器（R1-08、共性第 38 条，03 §5.1）；【在浏览器打开】只在 can_open_in_browser
 * 且页面没有打不开时显示，点击时交出当前主框架地址（再判一次）。拦下、下载、商品识别失败的提示画在容器自己的提示层，不画进页面；
 * 第一个地址就被拦下时没有网页可留，整页显示同样的结果。拦截提示在换了网页或用户碰网页时收起；整页错误时不画提示。
 * 点到平台商品由 [products] 识别并打开详情：只按命中那一刻的人和页面办，页面暂停或离开组合即作废。
 * WebView 始终在同一个组合位置，错误页是覆盖层（R1-04）；WebView 与控制器归 [ExternalWebHolder]，出栈时拆除（共性第 28 条）。
 */
@Composable
@Suppress("LongParameterList", "CyclomaticComplexMethod", "LongMethod") // 判定、规则、开关、埋点逐项注入；提示、全屏、配色分支
fun ExternalWebScreen(
    url: String,
    subtitle: String?,
    navStyle: String?,
    policy: ExternalNavPolicy,
    linkPatterns: () -> JsonObject?,
    flags: () -> ExternalNavFlags,
    track: (ClientEvent) -> Unit,
    appVersion: String,
    products: ExternalProducts,
    onOpenBrowser: (String) -> Unit,
    onSearch: () -> Unit,
    onClose: () -> Unit,
    browserAvailable: Boolean = true,
) {
    val holder: ExternalWebHolder = viewModel(key = EXTERNAL_HOLDER_KEY)
    BindToBackStackEntry(holder)
    holder.onClose = onClose
    val scope = rememberCoroutineScope()
    holder.products.current = products
    // 立刻开始：第一个地址就是商品时，第一帧就是「识别中」，不先闪一下识别不了
    holder.onProductIntent = { intent ->
        if (scope.isActive) scope.launch(start = CoroutineStart.UNDISPATCHED) { holder.openProduct(intent) }
    }
    DisposableEffect(products) { onDispose { holder.products.release(products) } }
    LifecycleEvents(onResume = holder::onReturned, onPause = holder::onAway, onStop = holder::onAway)
    holder.browserAvailable = browserAvailable
    val factory = LocalWebViewFactory.current
    BackHandler {
        if (!holder.leaveFullscreen()) holder.back()
    }
    SystemBarsHidden(holder.fullscreen != null)
    val fontScale = LocalDensity.current.fontScale
    LaunchedEffect(holder.controller, fontScale) { holder.controller?.setFontScale(fontScale) }
    // nav_style（第 24 条，03 §5.1）：标题栏配色 light（缺省）/ dark；不能隐藏标题栏、主机名、返回与关闭
    val dark = navStyle == STYLE_DARK
    val barText = if (dark) CouliColors.textInverse else CouliColors.textPrimary
    Box(modifier = Modifier.fillMaxSize().background(CouliColors.backgroundCanvas).testTag(EXTERNAL_WEB_TAG)) {
        Column(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
            // 标题栏（主机名、返回、关闭）始终在（共性第 42 条）：onShowCustomView 分不出是视频全屏还是任意元素（canvas、div）的
            // 全屏请求，第三方页又不能注入脚本去关 Fullscreen API，所以保守地对任何全屏请求都不隐藏标题栏，全屏内容只铺在标题栏下方
            run {
                TitleRow(
                    title = holder.host,
                    subtitle = subtitle,
                    onClose = holder::close,
                    background = listOf(if (dark) CouliColors.textPrimary else CouliColors.backgroundCanvas),
                    textColor = barText,
                    secondaryColor = if (dark) CouliColors.textInverse else CouliColors.textSecondary,
                    onBack = holder::back,
                ) {
                    if (holder.browserExit && !holder.failed) {
                        TextButton(onClick = { holder.controller?.browserTarget()?.let(onOpenBrowser) }) {
                            Text(
                                text = text("external_page.open_in_browser"),
                                style = CouliTypography.footnote,
                                color = if (dark) CouliColors.textInverse else CouliColors.textLink,
                            )
                        }
                    }
                }
            }
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (!holder.tornDown) {
                    AndroidView(
                        // 只看不拦：触摸照常交给网页；裁剪的理由同可信容器
                        modifier =
                            Modifier.fillMaxSize().clipToBounds().pointerInput(holder) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                    holder.dismissBlocked()
                                }
                            },
                        factory = { context ->
                            holder
                                .obtain(context) { wrapped ->
                                    val deps = ExternalDeps(policy, linkPatterns, flags, track, appVersion)
                                    createExternalWebView(wrapped, holder, url, deps, factory)
                                }.fillParent()
                        },
                        update = { it.hideFromAccessibility(holder.showsFailure || holder.showsSkeleton || holder.emptyPage) },
                    )
                }
                val notice = holder.notice
                when {
                    holder.showsSkeleton -> {
                        PageSkeleton()
                    }

                    holder.showsFailure -> {
                        ExternalFailureCover(text("external_page.load_failed"), { holder.retry(url) }, holder::close)
                    }

                    !holder.emptyPage -> {
                        Unit
                    }

                    holder.recognizing || holder.emptyAfterDetail -> {
                        ExternalRecognizingCover()
                    }

                    notice?.search == true -> {
                        ExternalBlockedCover(notice.message, onSearch)
                    }

                    else -> {
                        // 识别不了；或识别中离开过、结果已作废，回来由用户自己决定要不要再试
                        val limited by remember(products, notice) { products.limited() }.collectAsState(initial = true)
                        ExternalFailureCover(
                            title = notice?.message ?: text(PRODUCT_UNRESOLVED),
                            onRetry = { holder.retry(url) },
                            onClose = holder::close,
                            retryEnabled = !limited,
                        )
                    }
                }
                holder.fullscreen?.let { current ->
                    AndroidView(
                        modifier = Modifier.fillMaxSize().background(Color.Black).testTag(FULLSCREEN_TAG),
                        factory = { current.view },
                    )
                }
                if (holder.showsProgress) PageProgress()
                when {
                    holder.showsFailure || holder.emptyPage -> Unit
                    notice != null -> NoticeLayer(notice, onSearch, onDismiss = { holder.notice = null })
                    holder.recognizing -> RecognizingLayer()
                }
            }
        }
    }
}

/** ExternalWebViewController 的判定、规则、开关与埋点。 */
private class ExternalDeps(
    val policy: ExternalNavPolicy,
    val linkPatterns: () -> JsonObject?,
    val flags: () -> ExternalNavFlags,
    val track: (ClientEvent) -> Unit,
    val appVersion: String,
)

/** 建这个实例的 WebView 与第三方页控制器（只在第一次进入组合时）；拆除动作登记进 [holder]。 */
private fun createExternalWebView(
    context: Context,
    holder: ExternalWebHolder,
    url: String,
    deps: ExternalDeps,
    factory: (Context) -> WebView,
): WebView =
    factory(context).also { webView ->
        val callbacks =
            object : ExternalWebCallbacks {
                override fun onBlocked(
                    decision: ExternalNavDecision,
                    frame: NavFrame,
                ) {
                    // 主框架、子框架、新窗口被拦都给同一条提示与【去搜索】，原页面不动；重复的合并成一条（第 31 条）
                    holder.onBlocked(frame)
                }

                override fun onProductIntent(intent: ProductIntent) {
                    holder.onIntercepted(intent.frame)
                    holder.onProductIntent(intent)
                }

                override fun onMainFrameChanged(
                    host: String,
                    canOpenInBrowser: Boolean,
                ) {
                    holder.host = host
                    // 本机没有能确定是浏览器的 App 时不提供这个出口（APP-04 三端共性第 9 条）
                    holder.browserExit = canOpenInBrowser && holder.browserAvailable
                }

                override fun onDocumentStarted() = holder.onDocumentStarted()

                override fun onLoadingChanged(loading: Boolean) {
                    holder.loading = loading
                }

                override fun onLoadRecovered() = holder.reveal()

                override fun onDocumentVisible() = holder.onDocumentVisible()

                // 换成整页错误：之前的提示收掉；在途的识别照常，成功了仍打开详情
                override fun onLoadFailed() {
                    holder.failed = true
                    holder.onFailed(pageKept = holder.controller?.pageKept == true)
                }

                override fun onDownloadBlocked() {
                    holder.notice = ExternalNotice(text(if (holder.browserExit) DOWNLOAD_BLOCKED else DOWNLOAD_UNSUPPORTED))
                }

                override fun onUnavailable() {
                    holder.failed = true
                    holder.onFailed(pageKept = false)
                }

                override fun onEnterFullscreen(
                    view: View,
                    exit: () -> Unit,
                ) = holder.enterFullscreen(view, exit)

                override fun onExitFullscreen() {
                    holder.fullscreen = null
                }
            }
        val controller =
            ExternalWebViewController(webView, deps.policy, deps.linkPatterns, deps.flags, deps.track, callbacks, deps.appVersion) {
                holder.products.pin()
            }
        holder.controller = controller
        holder.onTeardown(
            invalidate = {
                webView.stopLoading()
                holder.dropProduct()
            },
            destroy = controller::destroy,
        )
        controller.open(url)
    }

@Composable
@Suppress("LongParameterList")
private fun TitleRow(
    title: String,
    subtitle: String?,
    onClose: (() -> Unit)?,
    background: List<Color>,
    textColor: Color,
    secondaryColor: Color = CouliColors.textSecondary,
    onBack: (() -> Unit)? = null,
    backLabelKey: String = BACK_LABEL_KEY,
    /** 标题最多换到 [MAX_TITLE_LINES] 行（最长的页面名在 320 宽、200% 字号下正好放下）；false 只占一行（第三方页的主机名）。 */
    wrapTitle: Boolean = false,
    trailing: @Composable () -> Unit = {},
) {
    val fill =
        when (background.size) {
            0 -> Modifier
            1 -> Modifier.background(background.first())
            else -> Modifier.background(Brush.horizontalGradient(background))
        }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .then(fill)
                .testTag(TITLE_BAR_TAG)
                .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        onBack?.let { back ->
            // TODO(N-22)：文案字典没有「返回」的读屏名称键；图标按钮本身有按钮角色
            CouliIconButton(
                icon = CouliIcons.systemBack,
                label = text(backLabelKey),
                onClick = back,
                modifier = Modifier.testTag(BACK_TAG),
                tint = textColor,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = CouliTypography.title,
                color = textColor,
                maxLines = if (wrapTitle) MAX_TITLE_LINES else 1,
                overflow = if (wrapTitle) TextOverflow.Ellipsis else TextOverflow.Clip,
                modifier = Modifier.semantics { heading() },
            )
            subtitle?.let { Text(text = it, style = CouliTypography.footnote, color = secondaryColor, maxLines = 1) }
        }
        trailing()
        onClose?.let { close ->
            TextButton(modifier = Modifier.testTag(CLOSE_TAG), onClick = close) {
                Text(text = text("external_page.close"), style = CouliTypography.footnote, color = textColor)
            }
        }
    }
}

/** H5 自己叫出的等待提示（ui.showLoading）。没给文字时用「加载中」作读屏名。 */
@Composable
private fun LoadingOverlay(message: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // 自带底色：下面是还没画出内容的 WebView（系统白底），深色模式下浅色文字直接压上去看不清
        Column(
            modifier =
                Modifier
                    .background(CouliColors.backgroundSurface, RoundedCornerShape(CouliRadius.card))
                    .padding(CouliSpacing.space4)
                    .semantics { if (message.isEmpty()) contentDescription = text("state.loading") },
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator(color = CouliColors.brandPrimary)
            if (message.isNotEmpty()) Text(text = message, style = CouliTypography.footnote, color = CouliColors.textSecondary)
        }
    }
}

@Composable
private fun LifecycleEvents(
    onResume: () -> Unit,
    onPause: () -> Unit,
    onStop: () -> Unit = {},
) {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> onResume()
                    Lifecycle.Event.ON_PAUSE -> onPause()
                    Lifecycle.Event.ON_STOP -> onStop()
                    else -> Unit
                }
            }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
}

/** 容器自身的界面能力（ui.toast、ui.showLoading / hideLoading、ui.setNavBar、media.previewImage、nav.close、safe_area.bottom）。 */
private class ContainerUi(
    private val toast: (String, Boolean) -> Unit,
    private val loading: (String?) -> Unit,
    private val navBar: (JsonObject) -> Boolean,
    private val preview: (List<String>, Int) -> Unit,
    private val bottom: () -> Int,
    private val close: () -> Unit,
) : BridgeUi {
    override fun toast(
        text: String,
        long: Boolean,
    ) = toast.invoke(text, long)

    override fun showLoading(text: String?) = loading(text.orEmpty())

    override fun hideLoading() = loading(null)

    override fun setNavBar(params: JsonObject) = navBar(params)

    override fun previewImages(
        urls: List<String>,
        index: Int,
    ) = preview(urls, index)

    override val bottomSafeArea: Int get() = bottom()

    override fun close() = close.invoke()
}
