package com.couli.core.me

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 统一客服出口要的系统能力（App 给；都在主线程调用）。 */
interface CustomerServicePorts {
    /** /v1/config.kf.url（生效配置：当前 → LKG → 包内）；没有为 null。 */
    fun kfUrl(): String?

    /** 微信是否已装：yes / no / unknown（只查生成物登记的查询项；Android 现为 unknown，rule-gaps A 段）。 */
    fun wechatInstalled(): String

    /** 经系统打开外部链接（不在 App 内 WebView 加载）；拉不起返回 false。 */
    fun openExternal(url: String): Boolean

    /** 经 APP-07 统一写入口写剪贴板（先记自写 hash 并确认落盘）；返回是否写入。 */
    fun copy(text: String): Boolean

    /** 经 Router 打开帮助中心（Help，h5）。 */
    fun openHelp()

    /** 帮助中心现在打不开：封禁期间、强制更新时（BR-TEXT-14 表 C「客服入口」）。 */
    fun helpBlocked(): Boolean = false
}

/** 正在显示的客服半屏（[serial] 每次打开或换版式都加 1；按钮回调捕获它，过期的点击不生效）。 */
data class CsSheet(
    val serial: Long,
    val decision: CsDecision,
    val fromRoute: String,
    /** 本机没装微信；没有链接时说明句按它二选一。 */
    val wechatMissing: Boolean,
    /** 复制客服链接连续失败的次数；大于 0 时半屏里一直显示链接原文，给人长按复制。 */
    val copyFailures: Int = 0,
)

/** 半屏上的一次性提示（复制成功）：[key] 文案键，[serial] 用于只播报一次。 */
data class CsToast(
    val key: String,
    val serial: Long,
)

/**
 * 统一客服出口（BR-ID-04 细则「未安装微信时」、BR-ID-33 细则、AC-S1-88 ④ / AC-S1-134 ④）。App 里每个「联系客服」和桥 cs.open 都走 [open]：
 * - 已装微信或不知道装没装 → 当场经系统打开 kf.url，不先出确认半屏；链接原样（[CsLink]），不拼任何账号标识与发起页路由名；
 * - 打不开 → CsOpenFailed；没装微信 → CsWechatMissing（不直接打开链接）；kf 缺失或不是 https → 说明不提链接、也不给复制；
 * - 从帮助中心打开的、封禁期间、强制更新时不给【去帮助中心】；
 * - 复制客服链接只走统一写入口；写不进去时半屏里留下链接原文，复制成功或关掉半屏才收起。
 * 只在主线程使用。
 */
class CustomerServiceEntry(
    private val ports: CustomerServicePorts,
    /** 只用来认出连点；不要求是墙上时间。 */
    private val now: () -> Long = { System.nanoTime() / NANOS_PER_MS },
) {
    private var serials = 0L
    private var openedAt: Long? = null

    /** 半屏原本该有的按钮（没按「帮助中心能不能开」筛过）。 */
    private var offered: List<String> = emptyList()
    private val mutable = MutableStateFlow<CsSheet?>(null)
    private val mutableToast = MutableStateFlow<CsToast?>(null)

    val sheet: StateFlow<CsSheet?> = mutable.asStateFlow()
    val toast: StateFlow<CsToast?> = mutableToast.asStateFlow()

    /** 打开客服，[fromRoute] 是发起页的路由名。已交给系统打开返回 true；没装微信、打不开、没有链接时显示对应半屏并返回 false。 */
    fun open(fromRoute: String): Boolean {
        mutableToast.value = null
        val url = ports.kfUrl()?.let { CsLink.build(it, fromRoute, EMPTY) }
        val decision = CsEntryDecision.model(url, ports.wechatInstalled(), null)
        val target = decision.openUrl
        val opened = target != null && launch(target)
        if (opened) {
            mutable.value = null
        } else {
            show(if (target == null) decision else CsEntryDecision.model(target, ports.wechatInstalled(), FAILED), fromRoute)
        }
        return opened
    }

    /** 经系统打开；刚打开过的连点不再打开第二次。 */
    private fun launch(url: String): Boolean {
        val at = now()
        val repeated = openedAt?.let { at - it in 0 until REPEAT_TAP_MS } == true
        val opened = repeated || ports.openExternal(url)
        if (opened && !repeated) openedAt = at
        return opened
    }

    private fun show(
        decision: CsDecision,
        fromRoute: String,
        copyFailures: Int = 0,
    ) {
        offered = decision.buttons
        mutable.value =
            CsSheet(
                serial = ++serials,
                decision = decision,
                fromRoute = fromRoute,
                wechatMissing = ports.wechatInstalled() == WECHAT_NO,
                copyFailures = copyFailures,
            )
        recheck()
    }

    /** 封禁、强制更新的结论变了：还开着的半屏按现在的情况给不给【去帮助中心】。 */
    fun recheck() {
        val sheet = mutable.value ?: return
        val helpless = sheet.fromRoute == HELP_ROUTE || ports.helpBlocked()
        val buttons = offered.filterNot { helpless && it == CsEntryDecision.GO_HELP }
        mutable.value = sheet.copy(decision = sheet.decision.copy(buttons = buttons))
    }

    /** 【重试】：拉起成功关闭半屏，仍拉不起留在半屏。 */
    fun openWechat(serial: Long) {
        val sheet = mutable.value.ifStill(serial) ?: return
        val url = sheet.decision.openUrl ?: return
        if (launch(url)) {
            mutable.value = null
        } else {
            show(CsEntryDecision.model(url, ports.wechatInstalled(), FAILED), sheet.fromRoute, sheet.copyFailures)
        }
    }

    /** 【复制客服链接】：复制的是 kf.url 原串；成功提示 cs.copy_link.done，写不进去改为留下链接原文。 */
    fun copyLink(serial: Long) {
        val sheet = mutable.value.ifStill(serial) ?: return
        val text = sheet.decision.copyText ?: return
        if (ports.copy(text)) {
            mutable.value = sheet.copy(copyFailures = 0)
            mutableToast.value = CsToast(COPIED, ++serials)
        } else {
            mutable.value = sheet.copy(copyFailures = sheet.copyFailures + 1)
            mutableToast.value = null
        }
    }

    /** 【去帮助中心】：关闭半屏后经 Router 打开 Help；点下去时已经打不开了，留在半屏、收掉这个按钮。 */
    fun goHelp(serial: Long) {
        recheck()
        val sheet = mutable.value.ifStill(serial) ?: return
        if (CsEntryDecision.GO_HELP !in sheet.decision.buttons) return
        mutable.value = null
        ports.openHelp()
    }

    fun dismiss(serial: Long) {
        if (mutable.value.ifStill(serial) != null) mutable.value = null
    }

    fun consumeToast(serial: Long) {
        if (mutableToast.value?.serial == serial) mutableToast.value = null
    }

    /** 撤回同意、切换环境、换账号或退出：收起半屏与提示。 */
    fun invalidate() {
        mutable.value = null
        mutableToast.value = null
    }

    companion object {
        const val COPIED = "cs.copy_link.done"
        private const val FAILED = "failed"
        private const val WECHAT_NO = "no"
        private const val HELP_ROUTE = "Help"
        private const val REPEAT_TAP_MS = 1_000L
        private const val NANOS_PER_MS = 1_000_000L
        private val EMPTY = kotlinx.serialization.json.JsonObject(emptyMap())
    }
}

/** 还是 [serial] 那一张半屏才算；已经关掉或换了的为 null。 */
private fun CsSheet?.ifStill(serial: Long): CsSheet? = this?.takeIf { it.serial == serial }
