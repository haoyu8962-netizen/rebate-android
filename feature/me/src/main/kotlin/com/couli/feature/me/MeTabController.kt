// 执行器的每个入口逐项核对身份、版本、禁用期与结果类别（APP-09 第 52、63、65 条）
@file:Suppress("TooManyFunctions", "ComplexCondition", "ReturnCount")

package com.couli.feature.me

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliIconButton
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.EntryGrid
import com.couli.core.designsystem.EntryItem
import com.couli.core.designsystem.ErrorState
import com.couli.core.designsystem.PageTitleBar
import com.couli.core.designsystem.Skeleton
import com.couli.core.designsystem.StateAction
import com.couli.core.designsystem.WalletHeroCard
import com.couli.core.designsystem.WalletHeroTexts
import com.couli.core.designsystem.couliCard
import com.couli.core.designsystem.memberCanvas
import com.couli.core.me.GridCell
import com.couli.core.me.MeDraftTexts
import com.couli.core.me.MePromotionCells
import com.couli.core.me.MeRecordsCell
import com.couli.core.me.MeView
import com.couli.core.me.MeViewModel
import com.couli.core.me.NotifyGuideBar
import com.couli.core.me.promotionEntries
import com.couli.core.wallet.WalletRoutes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 「我的」Tab 的执行器（brief §2.2；G04、G05、G06、G28、G31、G36）。构造时固定身份（[identity]，APP-09 第 65 条）；身份变了页面重建本执行器，旧执行器的
 * 回调一律被拒。按钮回调都带渲染时的快照版本与身份，执行前核对。
 */
class MeTabController(
    private val deps: MeDeps,
    val identity: MeIdentity,
) : MeReader {
    internal val moreServices = MoreServicesFeed(deps, identity)
    internal val messageBadge = MessageBadgeFeed(deps, identity)
    private var left = false
    private var toastIds = 0L
    private val mutableToast = MutableStateFlow<MeNotice?>(null)

    /** 一次性的本页轻提示（polite 播报一次）：复制结果；本页发起的打开动作前置查询失败（[openFailed]）。 */
    val toast: StateFlow<MeNotice?> = mutableToast.asStateFlow()

    /** 本执行器仍有效：没离开、身份仍是当前身份。 */
    fun alive(): Boolean = !left && identity.current(deps.env)

    /** 本执行器（这一次进入）仍可读取（R1-03）：离开 Tab 或身份变了即停。 */
    override fun reading(): Boolean = alive()

    /** 进入 Tab、下拉、回前台、从子页返回（G36）：读取许可绑定本执行器（这一次进入）。 */
    fun refresh(pull: Boolean = false): Boolean {
        if (!alive()) return false
        val sent = deps.repo.refresh(identity, this, pull)
        if (pull) messageBadge.load()
        return sent
    }

    /**
     * 自动同步（进入 Tab、回前台、从子页返回、身份变了重建执行器后的那一次读取；F-X-14，FU-AND-0717，鸿蒙 FU-HM-0721 R1-01 同法）：会话是受限登录
     * （deletion_only）时不读——不发 getMe、不动快照；其余照常 [refresh]。下拉与【重试】是页面主动读取，仍走 [refresh]。
     */
    fun autoRefresh(): Boolean {
        if (!alive()) return false
        val sent = deps.env.sessionScope() != DELETION_ONLY && refresh()
        messageBadge.load()
        // 其余条件都满足、只差开关时才去读
        if (guideBarVisible(servicePush = true)) deps.servicePush.load(identity)
        return sent
    }

    /** 页面显示的规则（MeView）。 */
    fun view(
        snapshot: MeSnapshot,
        masked: Boolean,
    ): MeViewModel {
        val me = snapshot.me?.takeIf { snapshot.identity == identity }
        val routes = deps.env.availableRoutes()
        val view = MeView.model(identity.level, me?.raw, masked, routes, deps.env.earningsFlag())
        if (!identity.member) return view
        val records = listOf(MeRecordsCell.cell).filter { it.route in routes }
        val saved = listOf(MePromotionCells.favorites).filter { it.route in routes }
        // 余额卡显示时，宫格依次保留我的订单、提现记录和余额流水；否则保留钱包格
        val (first, others) = view.grid.partition { it.route == "OrderList" || it.route == MeView.WALLET }
        val (promo, rest) = others.partition { it.group == MeView.GROUP_PROMO }
        val (orders, more) = rest.partition { it.group == MeView.GROUP_ORDERS }
        // 资料没取到时保留原来的推广入口，取到后按本人资格重算（BR-INV-07、BR-INV-19）
        val promotions = me?.promotionEntries(routes, deps.env.earningsFlag()) ?: promo
        // 30413 时不显示本人邀请码；邀请人「已绑定 / 未绑定」照常显示（BR-INV-18）
        return view.copy(
            grid = first + records + orders + promotions + saved + more,
            inviteCode = view.inviteCode.takeUnless { me?.hidePromotion == true },
        )
    }

    /** 引导条是否显示（G28）：已登录 && 系统通知未开启（拒绝过）&& 被拒满 48 小时 && 关闭满 7 天 && 服务类推送开着（没读到不出）。 */
    fun guideBarVisible(servicePush: Boolean? = deps.servicePush.of(identity)): Boolean =
        NotifyGuideBar.visible(
            loggedIn = identity.member,
            systemRaw = deps.env.notificationStatus(),
            lastDeniedMs = deps.env.notificationDeniedAt(),
            lastClosedMs = deps.local?.guideClosedAt(),
            nowMs = deps.clock(),
            servicePush = servicePush,
        )

    /** 【复制】邀请码（G19）：捕获渲染时的码与版本，执行时核对仍是当前快照里的同一个码；只走统一写入口。 */
    fun copyInviteCode(
        version: Long,
        code: String,
    ) {
        if (!alive()) return
        val snapshot = deps.repo.state.value
        val current = snapshot.version == version && snapshot.identity == identity && snapshot.me?.hidePromotion == false
        if (!current || snapshot.me?.inviteCode != code) return
        val ok = deps.env.copy(code)
        mutableToast.value = MeNotice(if (ok) COPIED else COPY_FAILED, ++toastIds, assertive = false)
    }

    fun consumeToast(id: Long) {
        if (mutableToast.value?.id == id) mutableToast.value = null
    }

    /**
     * 本页发起的打开动作没走成（FU-AND-WITHDRAW-DIRECT，D10-2714 ①：【提现】经 App 的资金页打开路径先查实名，查询失败时不导航）：在本页轻提示一次
     * （统一错误文案，5xxxx 带 trace6），不静默；执行器已失效（离开、身份变了）时丢弃。
     */
    fun openFailed(notice: MeNotice) {
        if (alive()) mutableToast.value = notice.copy(id = ++toastIds)
    }

    /** 宫格一格（G31）：渲染时的格；执行时核对身份与格仍在当前规则里。 */
    fun tap(cell: GridCell) {
        if (!alive()) return
        if (cell.cs) {
            deps.env.customerService(ROUTE)
            return
        }
        val route = cell.route ?: return
        // 推广入口点击时按最新资格再判一次，渲染后资格变了不打开
        if (cell.group == MeView.GROUP_PROMO && cell !in view(deps.repo.state.value, true).grid) return
        deps.env.open(route)
    }

    /**
     * 【提现】→ Withdraw（G06 按 D10-2714 ① 更正：「我的」【提现】直达提现申请页，宫格「钱包」仍进 Wallet）：只在渲染时的快照仍是当前快照时打开。
     * 拦截照钱包【提现】（G11），以 Me 快照实有的字段为准：负余额（balance.available_fen < 0，对应钱包摘要 negative_fen > 0）不动作；余额为 0、冻结
     * 照常打开，能不能提由提现页 rules 决定。App 侧与钱包【提现】同一条打开路径（实名预取 + Router），这里不另写前置判断。
     */
    fun withdraw(version: Long) {
        val snapshot = deps.repo.state.value
        val me = snapshot.me
        if (!alive() || snapshot.version != version || snapshot.identity != identity || me == null || negative(me)) return
        deps.env.open(WalletRoutes.WITHDRAW)
    }

    /** 点开消息中心不代表已经读完，回来后按服务端的未读数更新。 */
    fun bell() {
        if (alive() && identity.member) deps.env.open(MeView.MESSAGES)
    }

    /** 游客【登录 / 注册】。 */
    fun login() {
        if (alive() && !identity.member) deps.env.open(LOGIN)
    }

    /** 引导条点击：只跳系统里本 App 的通知设置，不经 PermissionRequester 申请（G28）。 */
    fun openGuide() {
        if (alive()) deps.env.openNotificationSettings()
    }

    /** 引导条关闭：记下关闭时刻（设备级，G28）。返回是否已收起（写不进也收起，本次运行内不再显示）。 */
    fun closeGuide(): Boolean {
        if (!alive()) return false
        deps.local?.markGuideClosed(deps.clock())
        return true
    }

    fun toggleMask(mask: com.couli.core.clientcore.AmountMaskStore?) {
        if (alive()) mask?.toggle()
    }

    /** 离开（切到其他 Tab、进入下一页、身份变了）的同步出口：撤销并取消本次进入发起的 Me 读取（R1-03）。 */
    fun leave() {
        if (left) return
        left = true
        messageBadge.cancel()
        moreServices.close()
        deps.repo.release(this)
    }

    companion object {
        const val ROUTE = "Me"
        const val LOGIN = "Login"
        const val COPIED = "invite.copy_code.done"
        const val COPY_FAILED = "me.copy_failed"
        const val DELETION_ONLY = "deletion_only"
        private const val BALANCE = "balance"
        private const val AVAILABLE_FEN = "available_fen"

        /** 负余额（D10-2714 ①）：Me 强类型视图没有 available_fen，从已校验的 raw 取（MeJson 已保证是整数分）。 */
        private fun negative(me: com.couli.core.me.Me): Boolean {
            val available = ((me.raw[BALANCE] as? JsonObject)?.get(AVAILABLE_FEN) as? JsonPrimitive)?.longOrNull
            return available != null && available < 0L
        }
    }
}

/**
 * 「我的」Tab 根（设计稿 Me、MeGuest、MeHidden、MeMinor；AdaptBackRestore）：
 * - 已登录：标题「我的」+ 铃铛 → 通知引导条 → 身份卡（默认头像、昵称、我的邀请码【复制】、邀请人：已绑定 / 未绑定）→ 余额卡（可提现余额 + 眼睛 +【提现】、预估收益）
 *   → 宫格三组；资料加载失败显示错误态与【重试】（不回落游客）；下拉刷新；
 * - 游客：还没有登录 +【登录 / 注册】→ 宫格只有「帮助中心」「设置」（没有铃铛、余额卡与其他宫格）。
 * 返回本页、切 Tab 往返都保持滚动位置（滚动状态放在会话级的 [MeDeps.tabScroll]，按身份分开，R1-11）。大屏限宽 600 居中。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeTabScreen(
    deps: MeDeps,
    mask: com.couli.core.clientcore.AmountMaskStore? = null,
) {
    val identity by deps.env.identityFlow.collectAsStateWithLifecycle()
    // 每一次进入一个执行器（R1-03）：身份变了、或外壳在同步出口已让上一次进入离开（R2-01，[MeTabEntry.entry]）都重建
    val entry by deps.tab.entry.collectAsStateWithLifecycle()
    val controller = remember(identity, entry) { MeTabController(deps, identity) }
    DisposableEffect(controller) {
        deps.tab.bind(controller)
        onDispose {
            // 兜底：同步出口没有经过（如身份变了重建）时，离开组合也撤销读取
            deps.tab.unbind(controller)
            controller.leave()
        }
    }
    val snapshot by deps.repo.state.collectAsStateWithLifecycle()
    val noMask = remember { MutableStateFlow(false) }
    val masked by (mask?.hidden ?: noMask).collectAsStateWithLifecycle()
    val blocked by deps.gates.read.blocked
        .collectAsStateWithLifecycle()
    var resumes by remember { mutableLongStateOf(0L) }
    OnResumed(controller) {
        resumes += 1
        controller.autoRefresh()
    }
    val texts = deps.texts
    val view = controller.view(snapshot, masked)
    val scroll = remember(identity) { deps.tabScroll.of(identity) }
    val eye = rememberMeEyeSpeaker(controller)
    val pullState = rememberPullToRefreshState()
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .memberCanvas()
                .statusBarsPadding()
                .testTag(MeTags.ME_PAGE),
    ) {
        Box(
            modifier =
                Modifier.fillMaxSize().pullToRefresh(
                    isRefreshing = snapshot.refreshing,
                    state = pullState,
                    enabled = identity.member && !blocked,
                    onRefresh = { controller.refresh(pull = true) },
                ),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier =
                    Modifier
                        .widthIn(max = ME_MAX_WIDTH)
                        .fillMaxWidth()
                        .verticalScroll(scroll)
                        .testTag(MeTags.ME_SCROLL),
            ) {
                val settings = view.grid.firstOrNull { it.route == "Settings" && !view.loginPrompt }
                PageTitleBar(
                    title = texts.text("me.title"),
                    trailing = {
                        Row {
                            if (view.bell) MessageBell(deps, controller)
                            if (settings != null) {
                                CouliIconButton(
                                    CouliIcons.settings,
                                    texts.text("me.grid.settings"),
                                    { controller.tap(settings) },
                                    modifier = Modifier.testTag("me.settings"),
                                )
                            }
                        }
                    },
                )
                Column(
                    // 标题栏到首卡 8（M1）；左右 16、底 16、块间 12
                    modifier =
                        Modifier.padding(
                            start = CouliSpacing.space4,
                            top = CouliSpacing.space2,
                            end = CouliSpacing.space4,
                            bottom = CouliSpacing.space4,
                        ),
                    verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
                ) {
                    if (view.loginPrompt) {
                        GuestCard(deps, controller)
                    } else {
                        MemberBody(deps, controller, snapshot, view, mask, blocked, resumes, eye)
                    }
                    MeGrid(deps, controller, view, snapshot)
                }
            }
            PullToRefreshDefaults.Indicator(
                state = pullState,
                isRefreshing = snapshot.refreshing,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
        val error = snapshot.error?.takeIf { snapshot.me != null && snapshot.identity == identity }
        // 复制结果与刷新失败一次只显示一条、刷新失败优先（G-M14）；整个提示宿主按执行器（身份）隔离（评审 r1 S1）
        MeNotices(texts, controller, error, deps.repo::consumeError)
        // 眼睛切换播报节点在滚动容器外、页面最上层（评审 r2 S2）：卡顶滚出视口时也在可见语义树里
        MeEyeLiveRegion(eye)
    }
}

@Composable
private fun MessageBell(
    deps: MeDeps,
    controller: MeTabController,
) {
    val unreadFor by deps.repo.unreadFor.collectAsStateWithLifecycle()
    val unread = unreadFor == controller.identity
    val name = deps.texts.text("me.bell")
    Box {
        CouliIconButton(
            icon = CouliIcons.bell,
            label = if (unread) name + " " + deps.texts.text("messages.unread") else name,
            onClick = controller::bell,
            modifier = Modifier.testTag(MeTags.ME_BELL),
        )
        if (unread) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = CouliSpacing.space3, end = CouliSpacing.space3)
                    .size(CouliSpacing.space2)
                    .background(CouliColors.statusErrorText, CircleShape),
            )
        }
    }
}

/** 游客只展示登录引导，设置与帮助仍走原有访客路由。 */
@Composable
private fun GuestCard(
    deps: MeDeps,
    controller: MeTabController,
) {
    val texts = deps.texts
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .couliCard()
                .padding(horizontal = CouliSpacing.space5, vertical = CouliSpacing.space6)
                .testTag(MeTags.ME_GUEST),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space4),
    ) {
        MeAvatar()
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
        ) {
            Text(
                text = texts.text("me.guest.title"),
                style = CouliTextStyles.sheetTitle,
                color = CouliColors.textPrimary,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Text(
                text = texts.text("me.guest.desc"),
                style = CouliTypography.footnote,
                color = CouliColors.textSecondary,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
        CouliButton(
            text = texts.text("me.guest.login"),
            onClick = controller::login,
            modifier = Modifier.widthIn(max = GUEST_LOGIN_MAX_WIDTH).fillMaxWidth().testTag(MeTags.ME_LOGIN),
            pill = true,
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun MemberBody(
    deps: MeDeps,
    controller: MeTabController,
    snapshot: MeSnapshot,
    view: MeViewModel,
    mask: com.couli.core.clientcore.AmountMaskStore?,
    blocked: Boolean,
    resumes: Long,
    eye: MeEyeSpeaker,
) {
    val texts = deps.texts
    var closedAt by remember(controller) { mutableLongStateOf(-1L) }
    val servicePush by deps.servicePush.state.collectAsStateWithLifecycle()
    // 回到本页（resumes 变化）时重新判断系统通知状态（从系统设置回来）；开关读到或改了也重新判断
    val guide = remember(controller, resumes, closedAt, servicePush) { closedAt < 0 && controller.guideBarVisible() }
    if (guide) {
        GuideBar(texts, onOpen = controller::openGuide) { if (controller.closeGuide()) closedAt = deps.clock() }
    }
    val me = snapshot.me?.takeIf { snapshot.identity == controller.identity }
    when {
        me != null -> {
            val version = snapshot.version
            IdentityCard(deps, controller, me.nickname, meAvatarUrl(me), view, version)
            view.backfillEntry()?.let { entry ->
                BackfillShortcut(
                    texts.text("me.backfill.hint"),
                    texts.text("me.backfill.go"),
                    Modifier.testTag("me.backfill"),
                ) { controller.tap(entry) }
            }
            HeroCard(texts, controller, view, mask, version, eye)
        }

        snapshot.phase == MeSnapshot.ERROR && snapshot.identity == controller.identity -> {
            Box(modifier = Modifier.fillMaxWidth().testTag(MeTags.ME_ERROR)) {
                ErrorState(
                    title = texts.text("me.load_failed"),
                    message = snapshot.error?.message(texts),
                    retry = StateAction(texts.text("me.retry"), enabled = !blocked) { controller.refresh() },
                    actionModifier = Modifier.testTag(MeTags.ME_RETRY),
                )
            }
        }

        else -> {
            MeSkeleton(texts)
        }
    }
}

/**
 * 余额主卡（M9–M12）：首行紧凑，眼睛保持 48 命中区，【提现】至少 96 宽。预估收益放在分隔线下，金额整段换行。
 * 眼睛切换后 polite 播报一次「金额已隐藏 / 金额已显示」（G-M13）：只在用户点眼睛、且开关确实变了时播，进入页面不播。
 */
@Composable
private fun HeroCard(
    texts: com.couli.core.me.MeTexts,
    controller: MeTabController,
    view: MeViewModel,
    mask: com.couli.core.clientcore.AmountMaskStore?,
    version: Long,
    eye: MeEyeSpeaker,
) {
    // 播报经页面宿主上的常驻 polite liveRegion 单一出口（评审 r1 / r2 S2），不主动播报
    HeroCardBody(texts, controller, view, mask, version, eye::announce)
}

@Composable
private fun HeroCardBody(
    texts: com.couli.core.me.MeTexts,
    controller: MeTabController,
    view: MeViewModel,
    mask: com.couli.core.clientcore.AmountMaskStore?,
    version: Long,
    announce: (String) -> Unit,
) {
    val withdrawable = view.withdrawableFen ?: return
    val hidden = texts.text("me.amount_hidden")
    WalletHeroCard(
        texts =
            WalletHeroTexts(
                label = texts.text("me.withdrawable"),
                amount = CouliFormat.money(withdrawable),
                amountSpoken = texts.text("me.withdrawable") + " " + CouliFormat.moneySpoken(withdrawable),
                withdraw = texts.text("me.withdraw"),
                records = view.walletEntry()?.let { texts.text("me.balance.wallet_entry") },
                hideLabel = texts.text("amount_mask.hide"),
                showLabel = texts.text("amount_mask.show"),
                hiddenSpoken = texts.text("me.withdrawable") + " " + hidden,
            ),
        onWithdraw = { controller.withdraw(version) },
        onRecords = view.walletEntry()?.let { entry -> { controller.tap(entry) } },
        amountHidden = view.masked,
        hiddenMask = MeView.MASK,
        onToggleHidden =
            if (mask != null) {
                {
                    val before = mask.hidden.value
                    controller.toggleMask(mask)
                    val after = mask.hidden.value
                    if (after != before) announce(texts.text(if (after) "me.amount_hidden" else AMOUNT_SHOWN))
                }
            } else {
                null
            },
        modifier = Modifier.testTag(MeTags.ME_BALANCE),
        withdrawModifier = Modifier.widthIn(min = WITHDRAW_MIN_WIDTH).testTag(MeTags.ME_WITHDRAW),
        compactHeader = true,
        decorated = true,
        bottom = { Estimated(texts, view, hidden) },
    )
}

@Composable
private fun Estimated(
    texts: com.couli.core.me.MeTexts,
    view: MeViewModel,
    hidden: String,
) {
    val estimated = view.estimatedFen ?: return
    val label = texts.text("me.estimated")
    androidx.compose.foundation.layout.FlowRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {
                    contentDescription = label + " " + if (view.masked) hidden else CouliFormat.moneySpoken(estimated)
                }.testTag(MeTags.ME_ESTIMATED),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = CouliTypography.footnote, color = CouliColors.rebateSolidText)
        // 大字下金额优先独占一行，整行仍放不下时使用设计系统的框内横滑。
        com.couli.core.designsystem.WholeNumberText(
            text = if (view.masked) MeView.MASK else CouliFormat.money(estimated),
            style = CouliTextStyles.amountBody,
            color = CouliColors.rebateSolidText,
        )
    }
}

/** 加载骨架（M17，无稿）：按新结构——身份卡块（56 圆 + 两条横块）→ 主卡块 → 一组宫格块；整块合并读屏「加载中」。 */
@Composable
private fun MeSkeleton(texts: com.couli.core.me.MeTexts) {
    val card = RoundedCornerShape(CouliRadius.card)
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) { contentDescription = texts.text("me.loading") }
                .testTag(MeTags.ME_LOADING),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space4),
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(AVATAR).background(CouliColors.backgroundMuted, CircleShape).testTag(MeTags.ME_SKELETON_AVATAR))
            Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                Skeleton(Modifier.size(SKELETON_NAME_WIDTH, CouliSpacing.space4).testTag(MeTags.ME_SKELETON_NAME))
                Skeleton(Modifier.size(SKELETON_INVITE_WIDTH, CouliSpacing.space3).testTag(MeTags.ME_SKELETON_INVITE))
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = SKELETON_BALANCE_HEIGHT)
                .background(CouliColors.backgroundMuted, card)
                .testTag(MeTags.ME_SKELETON_BALANCE),
        )
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = SKELETON_GRID_HEIGHT)
                .background(CouliColors.backgroundMuted, card)
                .testTag(MeTags.ME_SKELETON_GRID),
        )
    }
}

/**
 * 通知引导条（MeHidden，M3 / M4，G-M10）：muted 底、圆角 12、内边距 4/4/4/12；铃铛 20 次文字色；正文 14，最后一句「去开启」600 下划线链接色
 * （[guideSpans] 切分失败整句普通）。正文区一个按钮（合并读屏整句一次），只跳系统通知设置；关闭按钮视觉 20、命中 48。
 */
@Composable
private fun GuideBar(
    texts: com.couli.core.me.MeTexts,
    onOpen: () -> Unit,
    onClose: () -> Unit,
) {
    val sentence = texts.text("perm.push.guide_bar")
    val link = CouliColors.textLink
    val styled = remember(sentence, link) { guideSpans(sentence, link) }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(CouliColors.backgroundMuted, RoundedCornerShape(CouliRadius.button))
                .padding(CouliSpacing.space1)
                .testTag(MeTags.ME_GUIDE_BAR),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier =
                Modifier
                    .weight(1f)
                    .heightIn(min = CouliSizes.touchTarget)
                    .clickable(role = Role.Button, onClick = onOpen)
                    .padding(start = CouliSpacing.space2, top = CouliSpacing.space2, bottom = CouliSpacing.space2),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        ) {
            Icon(
                CouliIcons.bell,
                contentDescription = null,
                tint = CouliColors.textSecondary,
                modifier = Modifier.size(CouliSizes.iconMedium),
            )
            Text(text = styled, style = CouliTypography.footnote, color = CouliColors.textPrimary)
        }
        CouliIconButton(
            icon = CouliIcons.close,
            label = texts.text("me.guide_bar.close"),
            onClick = onClose,
            tint = CouliColors.textSecondary,
            iconSize = CouliSizes.iconMedium,
            modifier = Modifier.testTag(MeTags.ME_GUIDE_CLOSE),
        )
    }
}

/** 昵称与邀请人状态同行，长昵称和大字下状态标签整体换行。复制按钮保留 48 的实际点击区。 */
@Composable
private fun IdentityCard(
    deps: MeDeps,
    controller: MeTabController,
    nickname: String,
    avatarUrl: String?,
    view: MeViewModel,
    version: Long,
) {
    val texts = deps.texts
    Row(
        modifier = Modifier.fillMaxWidth().padding(CouliSpacing.space1),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MeAvatar(avatarUrl, controller.identity)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(COPY_CLEARANCE)) {
            IdentityTitle(nickname, view.inviterTextKey?.let { texts.text(it) })
            view.inviteCode?.let { code ->
                InviteFlow { onCodeLayout ->
                    Text(
                        text = inviteCodeText(texts.text("me.invite_code"), code, CouliColors.textPrimary),
                        style = CouliTypography.caption,
                        color = CouliColors.textSecondary,
                        onTextLayout = onCodeLayout,
                        modifier = Modifier.testTag(MeTags.ME_INVITE_CODE),
                    )
                    CouliIconButton(
                        icon = CouliIcons.copy,
                        label = texts.text("me.copy") + texts.text("me.invite_code"),
                        onClick = { controller.copyInviteCode(version, code) },
                        tint = CouliColors.textLink,
                        iconSize = CouliSizes.iconSmall,
                        modifier = Modifier.meCompactHit().testTag(MeTags.ME_COPY),
                    )
                }
            }
        }
    }
}

@Composable
private fun MeGrid(
    deps: MeDeps,
    controller: MeTabController,
    view: MeViewModel,
    snapshot: MeSnapshot,
) {
    val texts = deps.texts
    val labels = view.grid.mapNotNull { MeDraftTexts.gridKey(it.item)?.let { key -> texts.text(key) } }.toSet()
    val extra = moreServiceItems(controller.moreServices, snapshot, labels)
    val wallet = view.walletEntry()
    val saved = view.grid.firstOrNull { it.route == FAVORITES }
    val single = listOfNotNull(wallet, saved, view.backfillEntry())
    val visible = view.grid.filterNot { it in single || (it.route == "Settings" && !view.loginPrompt) }
    visible.groupBy { it.group }.forEach { (group, cells) ->
        if (group == MeView.GROUP_MORE && saved != null) {
            FavoritesShortcut(texts.text("me.grid.favorites"), Modifier.testTag("me.favorites")) { controller.tap(saved) }
        }
        val items = cells.mapNotNull { meGridEntry(it, texts, controller) }
        val entries = if (group == MeView.GROUP_MORE) items + extra else items
        if (entries.isNotEmpty()) {
            EntryGrid(
                items = entries,
                title = texts.text("me.group.$group"),
                columns = entries.size.coerceIn(1, MAX_GRID_COLUMNS),
                topPadding = CouliSpacing.space2,
                modifier = Modifier.testTag(MeTags.ME_GRID_PREFIX + group),
            )
        }
    }
}

@Composable
private fun meGridEntry(
    cell: GridCell,
    texts: com.couli.core.me.MeTexts,
    controller: MeTabController,
): EntryItem? {
    val key = MeDraftTexts.gridKey(cell.item) ?: return null
    val accent = key == "me.grid.withdraw_records" || key == "me.grid.invite"
    return EntryItem(
        icon = gridIcon(key),
        label = texts.text(key),
        iconTint = if (accent) CouliColors.brandPrimary else null,
    ) { controller.tap(cell) }
}

private const val MAX_GRID_COLUMNS = 4
private const val FAVORITES = MePromotionCells.FAVORITES
private const val BACKFILL = MePromotionCells.BACKFILL

/** 只有已加载余额卡才承接钱包入口。未加载、失败时继续在宫格打开钱包。 */
private fun MeViewModel.walletEntry(): GridCell? = grid.firstOrNull { it.route == MeView.WALLET && withdrawableFen != null }

/** 补填提示条与收藏一行单独显示，不再占宫格。 */
private fun MeViewModel.backfillEntry(): GridCell? = grid.firstOrNull { it.route == BACKFILL }

private fun gridIcon(key: String) =
    when (key) {
        "me.grid.orders" -> MePersonalIcons.receipt
        "me.grid.wallet" -> CouliIcons.wallet
        "me.grid.ledger" -> MePersonalIcons.ledger
        "me.grid.withdraw_records" -> MePersonalIcons.bank
        "me.grid.share" -> CouliIcons.share
        "me.grid.invite" -> CouliIcons.gift
        "me.grid.earnings" -> CouliIcons.trend
        "me.grid.help" -> CouliIcons.help
        "me.grid.cs" -> CouliIcons.headset
        "me.grid.auth" -> CouliIcons.shieldCheck
        else -> CouliIcons.settings
    }

private val AVATAR = CouliSpacing.space12 + CouliSpacing.space2
private val WITHDRAW_MIN_WIDTH = CouliSpacing.space16 + CouliSpacing.space8
private val COPY_CLEARANCE = (CouliSizes.touchTarget - CouliSizes.iconSmall) / 2
private const val GUEST_LOGIN_WIDTH_UNITS = 4
private val GUEST_LOGIN_MAX_WIDTH = CouliSpacing.space16 * GUEST_LOGIN_WIDTH_UNITS
private val SKELETON_NAME_WIDTH = CouliSpacing.space16 + CouliSpacing.space8
private val SKELETON_INVITE_WIDTH = CouliSpacing.space16 * 2 + CouliSpacing.space4
private val SKELETON_BALANCE_HEIGHT = CouliSpacing.space16 * 2 + CouliSpacing.space12
private val SKELETON_GRID_HEIGHT = CouliSpacing.space16 + CouliSpacing.space12 + CouliSpacing.space2
private const val AMOUNT_SHOWN = "me.amount_shown"
