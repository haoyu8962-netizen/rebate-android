package com.couli.app.agent

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.app.clipboard.AppClipboard
import com.couli.app.clipboard.InviteConfirmInline
import com.couli.app.search.SearchDraftTexts
import com.couli.app.shell.LocalTabAgain
import com.couli.app.shell.ShellTab
import com.couli.app.trade.TradeDraftTexts
import com.couli.core.agent.AgentDraftTexts
import com.couli.core.agent.AgentJson
import com.couli.core.clipboard.ParseNotices
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.ProductCardMapper
import com.couli.core.designsystem.SnackbarAnchor
import com.couli.core.designsystem.snackbarAnchor
import com.couli.feature.agent.AgentPageUi
import com.couli.feature.agent.AgentScreen
import com.couli.feature.agent.AgentWithdrawRow
import com.couli.feature.me.SettingsNotice
import com.couli.feature.trade.PurchaseOverlay
import com.couli.feature.trade.PurchaseTimeoutBanner
import com.couli.feature.trade.TradeTexts
import com.couli.feature.trade.searchPurchaseButton
import com.couli.generated.DefaultTexts
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map

/**
 * AgentChat Tab 根（APP-10）：按此刻的身份取（没有就建）Agent 控制器并渲染。控制器按身份重建时整块按控制器编号重建，旧回调随旧节点销毁（打到的是已作废的
 * 旧控制器，被它拒绝）。商品卡与搜索列表同一个映射（SearchDraftTexts + 此刻的平台购买状态，F-AGENT-11）；购买按钮与弹层来自本页的购买执行器（feature:trade，
 * feature 之间不互相依赖，所以在这里注入）。[readonly]：只读打开（强更未知 / 基本模式）时不发起任何请求。
 */
@Composable
fun AgentRoute(
    agent: AppAgent,
    readonly: Boolean,
) {
    val observed by agent.controller.collectAsStateWithLifecycle()
    val controller = observed ?: agent.ensure()
    // 本页购买执行器（绑定控制器与卡片动作世代，被释放时为 null：弹层、超时条随之消失，Android R1-02）
    val purchaseNow by agent.purchaseState.collectAsStateWithLifecycle()
    // 渲染时取出的普通不可变值（APP-09 第 63 条）：按钮、弹层、超时条只操作这一份执行器
    val purchase = purchaseNow
    val trade = agent.trade
    val texts = remember(trade) { AgentTradeTexts(trade?.texts ?: TradeDraftTexts) }
    val again = LocalTabAgain.current
    val ui =
        remember(agent, purchase, readonly, again) {
            // 购买提示放在输入区上方
            val toastAnchor = SnackbarAnchor()
            AgentPageUi(
                texts = AgentDraftTexts,
                mapCard = { card ->
                    ProductCardMapper.map(
                        card,
                        SearchDraftTexts,
                        nowMillis = System.currentTimeMillis(),
                        purchaseStatus = AgentJson.stringOf(card["platform"])?.let { trade?.platformStatus(it) },
                    )
                },
                buyButton = { view ->
                    purchase?.let { c ->
                        val state by c.state.collectAsStateWithLifecycle()
                        // 42901 置灰本页每一张卡；加载、未安装提示只给正在购买的那张卡（与搜索结果同一规则）。按购买票据认逻辑卡片，
                        // 不按 card_id：跨轮重复的 card_id 不会让别的轮次的卡也显示加载（Android R2-01）
                        searchPurchaseButton(state, texts, agent.purchaseCardOf(c, view), c.currentCard) { c.copyTpwd(it) }
                    }
                },
                purchaseOverlay = { purchase?.let { PurchaseOverlay(it, texts, buyFocus = null, toastAnchor = toastAnchor) } },
                // open 超过 8 秒：输入区上方的超时提示条，【重试】走同一执行器的 retryAfterTimeout（原尝试、原幂等键，BR-PRICE-13，Android R1-03）
                purchaseBanner = {
                    Column {
                        InviteBanner(agent)
                        Box(Modifier.snackbarAnchor(toastAnchor)) { purchase?.let { PurchaseTimeoutBanner(it, texts) } }
                    }
                },
                paste = agent::paste,
                pasteReady = agent.pasteReady,
                visible = agent.visible,
                blocked = agent.blocked,
                screenReader = agent.screenReader,
                toast = agent.toast,
                consumeToast = agent::consumeToast,
                memory = agent.memory,
                readonly = readonly,
                openOrderHelp = agent::openOrderHelp,
                openSearch = agent::openSearch,
                scrollToTop = again.filter { it == ShellTab.AGENT }.map { },
            )
        }
    key(controller.serial) { AgentScreen(controller, ui) }
}

/** 购买弹层在本页的文字：这里还会收到不在推广（30148，BR-TEXT-14 表 A），契约字典还没有这个键时用同一句话的 no_rebate.notice。 */
private class AgentTradeTexts(
    private val base: TradeTexts,
) : TradeTexts {
    override fun text(key: String): String = base.text(said(key))

    override fun format(
        key: String,
        vars: Map<String, String>,
    ): String = base.format(said(key), vars)

    private fun said(key: String): String =
        if (key == "error.${ParseNotices.NOT_PROMOTED}" && DefaultTexts.text(key) == null) "no_rebate.notice" else key
}

/** 设置页此刻出不出【撤回 AI 服务同意】（[AppAgent.withdrawRow]，BR-AI-13 细则）；为 false 时整组不画。页面在时登记，进来时查一次。 */
@Composable
fun agentWithdrawRowShown(agent: AppAgent): Boolean {
    DisposableEffect(agent) {
        agent.withdrawRow.enter()
        onDispose { agent.withdrawRow.leave() }
    }
    val shown by agent.withdrawRow.shown.collectAsStateWithLifecycle()
    return shown
}

/** 粘贴或自动识别到的是好友邀请（游客）：输入区上方出确认条，与首页、搜索页同一个。 */
@Composable
private fun InviteBanner(agent: AppAgent) {
    val clipboard = agent.clipboard ?: return
    val limited by clipboard.blocked.collectAsStateWithLifecycle()
    InviteConfirmInline(
        clipboard,
        origin = { it == AppClipboard.AGENT_ORIGIN },
        enabled = !limited,
        modifier = Modifier.padding(horizontal = CouliSpacing.space4),
    )
}

/**
 * 撤回结果交给设置页的页面级提示（这一行收起后照常显示）。只在设置主页面组合：进内部子页、离开设置页时许可作废、提示清掉，之后到的结果不补提示。
 */
@Composable
fun agentWithdrawNotice(agent: AppAgent): SettingsNotice? {
    DisposableEffect(agent) {
        val page = AtomicBoolean(true)
        agent.withdrawRow.page = page
        onDispose {
            page.set(false)
            agent.consumeWithdrawNotice()
        }
    }
    val notice by agent.withdrawNotice.collectAsStateWithLifecycle()
    return notice?.let { (id, text) -> SettingsNotice(id, text) { agent.consumeWithdrawNotice(id) } }
}

/**
 * 设置页【撤回 AI 服务同意】一行（G18）；什么时候出见 [agentWithdrawRowShown]，撤回结果的提示见 [agentWithdrawNotice]。
 * 确认框实例由 [AppAgent] 持有：打开时固定身份、本行的页面许可与一次性编号（Android R1-01，共性第 25 条），确认时把这一个实例交给
 * [AppAgent.withdrawConsent]，提交前只比较；身份变化时 App 销毁它。
 * 撤回结果的前置路由打开前核对确认时固定的导航许可（发起页仍在且没被覆盖、内部子页没有切换过，共性第 23、24 条）；离页后到达的结果照常结算（作废 Agent
 * 控制器、42901 禁用期），只是不导航、不提示。
 */
@Composable
fun AgentWithdrawSettingsRow(agent: AppAgent) {
    if (!agentWithdrawRowShown(agent)) return
    val busy by agent.withdrawing.collectAsStateWithLifecycle()
    val limited by agent.withdrawGate.blocked.collectAsStateWithLifecycle()
    val confirm by agent.withdrawConfirm.collectAsStateWithLifecycle()
    // 打开确认框的许可（鸿蒙 RC-01，共性第 24 条）：本行收起、进入设置内部子页（昵称、通知设置）时本行离开组合，许可立即作废、本行打开的确认框一并销毁
    val permit = remember { AtomicBoolean(true) }
    DisposableEffect(permit) {
        onDispose {
            permit.set(false)
            agent.dropWithdrawConfirm()
        }
    }
    // 渲染时取出的普通不可变值（APP-09 第 63 条）：回调只提交这一个确认实例
    val shown = confirm
    AgentWithdrawRow(
        confirmId = shown?.id,
        onOpen = { agent.openWithdrawConfirm { permit.get() } },
        onConfirm = { id ->
            if (shown != null && shown.id == id) {
                // 确认时固定这一次的设置主页面：撤回途中本行收起（查到没同意）不影响结果的去处
                val page = agent.withdrawRow.page
                val here = { page?.get() == true }
                // 确认时固定导航票据（经 Router 的导航次数、栈顶、Tab、进后台次数，APP-12 第 8、14 条）：结果到达时仍是这一张才打开前置页
                val ticket = agent.navTicket()
                agent.withdrawConsent(shown, { here() && ticket != null && agent.navTicket() == ticket }) { text ->
                    if (here()) agent.showWithdrawNotice(text)
                }
            }
        },
        onCancel = { id -> if (shown != null && shown.id == id) agent.cancelWithdrawConfirm(shown) },
        enabled = !busy && !limited,
    )
}

/** 读屏状态（触摸浏览）：进程级注册一次，页面持续订阅 [AppAgent.screenReader]（APP-11 第 20 条）。 */
internal fun connectAgentScreenReader(
    context: Context,
    agent: AppAgent,
) {
    val manager = context.applicationContext.getSystemService(AccessibilityManager::class.java) ?: return
    agent.setScreenReader(manager.isTouchExplorationEnabled)
    manager.addTouchExplorationStateChangeListener { enabled -> agent.setScreenReader(enabled) }
}
