package com.couli.app.clipboard

import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import com.couli.app.login.AppLogin
import com.couli.app.privacy.AppPrivacy
import com.couli.app.routing.AppRouting
import com.couli.app.trade.AppTrade
import com.couli.app.trade.UnbuyableProducts
import com.couli.app.update.AppUpdate
import com.couli.core.clientcore.ConfigStore
import com.couli.core.clipboard.AndroidClipboardAdapter
import com.couli.core.clipboard.CandidateExtractor
import com.couli.core.clipboard.ClipRead
import com.couli.core.clipboard.ClipboardBridgeRead
import com.couli.core.clipboard.ClipboardCandidate
import com.couli.core.clipboard.ClipboardCandidates
import com.couli.core.clipboard.ClipboardClassifier
import com.couli.core.clipboard.ClipboardConsentRaw
import com.couli.core.clipboard.ClipboardFingerprint
import com.couli.core.clipboard.ClipboardLimits
import com.couli.core.clipboard.ClipboardPromptInfo
import com.couli.core.clipboard.ClipboardRecords
import com.couli.core.clipboard.ClipboardRules
import com.couli.core.clipboard.ClipboardSelfWriteLedger
import com.couli.core.clipboard.ClipboardSensitive
import com.couli.core.clipboard.ClipboardText
import com.couli.core.clipboard.ClipboardTitlePolicy
import com.couli.core.clipboard.ClipboardWriter
import com.couli.core.clipboard.ImportCandidateResult
import com.couli.core.clipboard.ImportCoordinator
import com.couli.core.clipboard.ImportCoordinatorPorts
import com.couli.core.clipboard.ImportEnvironment
import com.couli.core.clipboard.ImportGates
import com.couli.core.clipboard.ImportLifecycleEvent
import com.couli.core.clipboard.ImportPageScope
import com.couli.core.clipboard.ImportPreferenceStore
import com.couli.core.clipboard.ImportReadResult
import com.couli.core.clipboard.ImportTask
import com.couli.core.clipboard.InviteCodeExtractor
import com.couli.core.clipboard.InviteConfirmAction
import com.couli.core.clipboard.InviteDedupPolicy
import com.couli.core.clipboard.ManualPasteAction
import com.couli.core.clipboard.ParseAction
import com.couli.core.clipboard.ParseFailure
import com.couli.core.clipboard.ParseInputService
import com.couli.core.clipboard.ParseNoticeAction
import com.couli.core.clipboard.ParseNotices
import com.couli.core.clipboard.ParseOutcome
import com.couli.core.clipboard.ParseResultAction
import com.couli.core.clipboard.ParseRow
import com.couli.core.clipboard.ShareImportAction
import com.couli.core.clipboard.ShareImportDecision
import com.couli.core.clipboard.SystemClipboard
import com.couli.core.config.EnvironmentSwitchCleanerRegistry
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.core.network.ResultSignals
import com.couli.core.network.RetryAfterGate
import com.couli.core.router.PrivacyState
import com.couli.core.router.RouteNames
import com.couli.core.router.RouteRequest
import com.couli.core.router.RouteSource
import com.couli.core.router.SessionState
import com.couli.core.router.UpdateCheck
import com.couli.feature.login.PendingInviteCode
import com.couli.feature.trade.OpenPurchaseController
import java.security.SecureRandom
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 首页提示条（界面状态；不含剪贴板原文，只有抽出的邀请码与缩略候选）。FU-AND-0724 起商品不再出提示条（命中候选直接 parse 出卡，G-20 作废），
 * 提示条只剩两种：自动识别到的好友邀请码（[kind] invite，R25）与系统分享（[share]，G19：分享流程保留确认提示条，从剪贴板流程剥离）。
 * [display]：分享提示条上显示的平台与缩略候选（FU-CLIP C7，K26；点击上传的就是同一编号下的那一份候选）。
 */
data class ClipboardPrompt(
    val id: Long,
    val kind: String,
    val inviteCode: String? = null,
    val busy: Boolean = false,
    val display: ClipboardPromptInfo? = null,
    val share: Boolean = false,
)

/**
 * parse 或手动粘贴之后要在发起页上显示的东西（只在发起页仍是当前页时显示）。
 * [id]：每次发布自增的唯一编号（APP-07 共性第 26 条）。内容相同的两次结果编号不同，StateFlow 不会把它们合并；界面回调带渲染时的
 * 结果，执行层按编号核对是不是当前结果，不靠对象身份或 equals。
 */
sealed interface ClipboardResult {
    val origin: String
    val id: Long

    /** 底部轻提示：搜索框提交的 30131、42901 等；[done] 是刚办成一件事（游客记下邀请码），前面带勾。 */
    data class Notice(
        override val origin: String,
        val text: String,
        override val id: Long,
        val done: Boolean = false,
    ) : ClipboardResult

    /** 搜索框提交的 30132：error.30132 加【用商品名搜索】，预填「」内或首行（G10、BR-TEXT-14），在搜索页内联显示。 */
    data class Unrecognized(
        override val origin: String,
        val text: String,
        val prefill: String?,
        override val id: Long,
    ) : ClipboardResult

    /**
     * 识别半屏（app-home §2「剪贴板识别」）：自动识别、手动粘贴与系统分享的每一种结果都在这一个半屏里，出卡的一件件列出，点卡才进详情。
     * 行内 10405 进强更、42901 启动共享禁用期（A-R1-05）；[traceId] 是本次响应的 trace_id。
     */
    data class CardList(
        override val origin: String,
        /** 每一行的 hitRaw 是它对应的那条上传（[ApprovedUpload.sources]）；说不清是哪一条时为 null，这一行不能单独重试。 */
        val rows: List<ParseRow>,
        val traceId: String? = null,
        override val id: Long,
        /** 第几行（从 0 数）→ 不出卡：说一句、最多给一个按钮（BR-PRICE-08 细则「无返利不出卡」、BR-PRICE-14、BR-TEXT-14 表 A）。 */
        val refused: Map<Int, LookupItem> = emptyMap(),
        /** 标题里的件数：几件都出卡时是卡的张数，有不出卡的按本机数出的件数（BR-TEXT-14 表 C `clipboard.sheet.title_multi`）；之后收起、恢复哪张都不变。 */
        val count: Int = rows.size,
        /** 用户复制来的；从别的 App 分享来的、搜索框里提交的为 false，标题不说「你复制的」。 */
        val copied: Boolean = false,
        /** 【重试】【稍后再试】重发的那一份；没有就不给这两个按钮。 */
        internal val approved: ApprovedUpload? = null,
    ) : ClipboardResult

    /**
     * 游客在商品粘贴入口粘到的只有邀请内容（A-R3-01，BR-ID-16）：本地抽出的码（[code]），在发起页内联出邀请确认条；点确认才记为待绑定码
     * （APP-17c，G19：不打开登录页），不发任何请求、不持久化。
     */
    data class InviteConfirm(
        override val origin: String,
        val code: String,
        override val id: Long,
    ) : ClipboardResult

    /**
     * 搜索框提交识别到一件买不了的商品（FU-AND-SEARCH-LINK-SUBMIT，D10-651 ①；BR-PRICE-14、BR-PRICE-08 细则）：不出卡、不进详情，[item] 的那一句加
     * 【搜相似商品】，取不到标题时是【用商品名搜索】；与 30132 提示同一卡式、在发起页内联显示（不按 2 秒轻提示消失）。
     */
    data class Refused(
        override val origin: String,
        val item: LookupItem,
        override val id: Long,
    ) : ClipboardResult
}

/**
 * 搜索框提交的识别上传（[AppClipboard.searchSubmitCandidate]）：[upload] 是本地抽出的最小候选，[title] 是唯一上传的那一条的最小化标题（30132 预填用）。
 * [blocked]：此刻在 42901 共享禁用期中——输入是候选，但这次提交应停止（不发识别、不改走关键词，评审 S1-3），与「不是候选」（null）区分。
 */
data class SearchSubmitCandidate(
    val upload: String,
    val title: String?,
    val blocked: Boolean = false,
    /** 每件商品各自的链接与商品名，按上传的顺序；不出卡的那一条用。 */
    val sources: List<LookupSource> = emptyList(),
)

/**
 * 正在识别、结果要出在识别半屏里的那一次（对话页的加载在对话里，不算）。[over] 是在哪个结果上重试，[row] 是其中哪一行（整次重试为 null）；
 * 两个都为 null 是新的一次识别，[count] 与 [copied] 同 [ClipboardResult.CardList]。
 */
data class ClipboardRecognizing(
    val count: Int,
    val copied: Boolean,
    val over: Long? = null,
    val row: Int? = null,
)

/**
 * 已批准上传的东西（R23、G24）：本地抽出的候选与上传内容、最小化后的「」标题；自动任务另带候选摘要（G07）。不含原文。显式重试复用同一份（R24）。
 */
@Suppress("LongParameterList") // 一次上传的内容与来历逐项
class ApprovedUpload(
    val upload: String,
    val title: String?,
    val candidates: List<ClipboardCandidate>,
    val rulesRev: Long,
    val fingerprint: ClipboardFingerprint? = null,
    val summary: String? = null,
    /** 结果用：上传的每一条各自的链接或口令与商品名（[LookupSource]），按上传的顺序，重复的也各占一条。 */
    val sources: List<LookupSource> = emptyList(),
    /** 在 AI 助手页发起时，是哪一段对话（[ClipboardConversation.current]）；结果只进这一段。 */
    val conversation: Any? = null,
    val scene: String = ParseInputService.SCENE_CLIPBOARD,
    /** 取定之后平台的识别被关过的那几条（原文）：再开也不重发（R2-05）。从同一次识别分出来的几份共用。 */
    private val revoked: MutableSet<String> = mutableSetOf(),
) {
    /** 本机数出的件数（BR-PRICE-08 细则「无返利不出卡」、[ClipboardCandidates.productCount]）；不看服务端回了几条。 */
    val count: Int get() = ClipboardCandidates.productCount(candidates)

    /** [rules] 不再允许的那几条作废；别的平台的照旧能重发。 */
    fun revoke(rules: ClipboardRules) {
        candidates.filterNot { it.stillAllowed(rules) }.mapTo(revoked) { it.raw }
    }

    /** 已经作废的那几条。 */
    fun closed(): List<LookupSource> = sources.filter { it.raw in revoked }.distinct()

    /** 还能重发的一份：给了 [source] 就只含那一条，去掉作废的；一条都不剩时为 null。 */
    @Suppress("ReturnCount") // 一条都不剩、原样重发两个出口
    fun again(source: LookupSource?): ApprovedUpload? {
        val sent = candidates.filter { source == null || it.raw == source.raw }.distinctBy { it.raw }
        val left = sent.filterNot { it.raw in revoked }
        if (left.isEmpty()) return null
        if (left.size == candidates.distinctBy { it.raw }.size) return this
        val kept = sources.filter { one -> left.any { it.raw == one.raw } }
        return ApprovedUpload(
            left.joinToString("\n") { it.raw },
            kept.distinct().singleOrNull()?.title,
            left,
            rulesRev,
            sources = kept,
            scene = scene,
            revoked = revoked,
        )
    }
}

/** 搜索框提交的识别已按粘贴出口呈现（[AppClipboard.presentSearchSubmit]）；[prefill] 非空时搜索页把它预填进输入框、不自动搜（30131）。 */
data class SearchSubmitShown(
    val prefill: String?,
)

/**
 * 剪贴板普通互斥模态的生产来源（FU-AND-0724 G10 / G28 / G29）：任一为 true 时自动识别等待（不读），全部回到 false 后同一轮
 * 重新尝试。[current] 给出此刻的模态取值（[ImportGates] 的 MODAL_*），没有为 null。生产里支付与回跳确认两路 Android 还没有对应状态，恒为
 * false（F-AND-55）；登录任务、外跳进行中、更新提示三路接真实服务（[AppClipboard.connectModalSources]）。
 */
class ClipboardModalSources(
    private val payment: StateFlow<Boolean>,
    private val loginTask: StateFlow<Boolean>,
    private val tradeJump: StateFlow<Boolean>,
    private val tradeReturnConfirmation: StateFlow<Boolean>,
    private val updatePrompt: StateFlow<Boolean>,
) {
    fun current(): String? =
        when {
            payment.value -> ImportGates.MODAL_PAYMENT
            loginTask.value -> ImportGates.MODAL_LOGIN
            tradeJump.value -> ImportGates.MODAL_TRADE_JUMP
            tradeReturnConfirmation.value -> ImportGates.MODAL_TRADE_RETURN_CONFIRMATION
            updatePrompt.value -> ImportGates.MODAL_UPDATE_PROMPT
            else -> null
        }

    internal val flows: List<StateFlow<Boolean>> get() = listOf(payment, loginTask, tradeJump, tradeReturnConfirmation, updatePrompt)
}

/**
 * 剪贴板识别的 App 接线（APP-07；FU-AND-0722～0724；BR-ID-16、BR-INV-04；03 §4.6；10 AC-S1-03）：
 * - 统一入口是进程单例的 [importCoordinator]（FU-AND-0723 的 ImportCoordinator）：前台轮次由进程级生命周期（[bindProcessLifecycle]，
 *   ProcessLifecycleOwner 的 ON_START / ON_STOP，在观察者回调里同步转发）决定；Activity resumed、窗口获焦、外壳的 Tab 与回退栈、弹窗与普通模态
 *   关闭、H5 恢复只通知它「可以再试」（onPageReady），不建新轮。门槛现取自 [importEnvironment]；
 * - 端口：读取经 [AndroidClipboardAdapter]（只读主剪贴项文本、有上限）；提取经 [CandidateExtractor]；自动任务另做自写排除（最近 10 次）与
 *   24 小时候选摘要去重（持久盐 HMAC，G07 / G14）；命中候选直接 POST /v1/inputs/parse（scene=clipboard，只带候选与最小化标题，G24 不上送
 *   requestId），发出前记摘要（G08）；结果在当前有效页弹卡 1 次（G09：单卡也先在当前页弹卡，点卡才进详情）；网络异常可显式重试，复用已批准的
 *   候选（R24）。没有商品时走邀请分支（R25：独立 24 小时提示去重，自动与手动共用；商品优先；邀请码不送 parse）；
 * - AI 助手页（[conversation]）：走同一条读取、提取、上传、核对，只是结果显示在对话里，不弹卡；
 * - 手动粘贴（[paste]、[pasteInviteCode]）：点击就读（2026-10-30 起没有用途弹层）；不查开关与轮次、不读写商品去重、不做自写排除（G14）；
 * - 原文只在内存里过一遍，不进存储、日志、导航参数与请求（R26）；识别前后都不写系统剪贴板，写只经 [writer]（先记自写 hash）；
 * - 系统分享（G19）：保留确认提示条与 scene=share_ext，分享在本轮处理时本轮跳过自动读剪贴板（协调器 markSkipped）。
 * 只在主线程使用；唯一的例外是交给网络层的归属核对（CallOwnership.stillOwned，可能在网络线程上调）：它只读原子标记或主线程发布的不可变快照。
 */
@Suppress("TooManyFunctions", "LongParameterList", "LargeClass") // 生命周期、页面、粘贴入口、端口与作废出口各一个入口；各状态源逐项注入
class AppClipboard(
    private val system: SystemClipboard,
    private val api: PageApi,
    private val routing: AppRouting,
    private val privacy: () -> PrivacyState,
    private val promptShowing: () -> Boolean,
    private val configData: () -> JsonObject,
    private val prefs: ClipboardPreferences,
    val seeds: ProductSeeds = ProductSeeds(),
    /**
     * 待绑定邀请码（APP-17c，G21）：AppModule 的 Hilt 单例，与 AppLogin / LoginService 同一个实例；必填、没有缺省值（不得另建第二份）。
     * 游客确认邀请时只写入（G19），本组件不清它：隐私、环境的清理由容器的提供函数自己登记，会话变化、进出后台都不清。
     */
    val pendingInvite: PendingInviteCode,
    private val sessionEpoch: () -> Long = { 0L },
    /** 当前会员账号（与网络层同一次会话读取；游客、读不出为 null）：parse 发起时据此固定账号（03 §4.2、D10-1709 ④）。 */
    private val sessionAccount: () -> String? = { null },
    private val clock: () -> Long = System::currentTimeMillis,
    /** 本机盐的随机源（FU-CLIP C3：生产为系统 CSPRNG；测试注入样例字节）。 */
    randomSalt: () -> ByteArray = ::secureSalt,
    /** 开关的本机状态（设备级，与 [prefs] 同一偏好文件）。 */
    private val importPreferences: ImportPreferenceStore = prefs.importPreferences(clock),
    /** 开关关闭的同步通知（G20：立即生效）：本机已置关、[autoSwitch] 已更新、协调器已撤销自动任务之后调。 */
    private val onAutoReadDisabled: () -> Unit = {},
    /** 撤回隐私同意的同步通知（R16）：协调器已撤销之后调（开关值不动，C7）；首启拒绝、隐私政策升级、运行中复核都不调。 */
    private val onImportConsentWithdrawn: () -> Unit = {},
    /** 本组件的有限工作（协调器的排队尝试与回调、parse、限流计时）与普通模态来源的订阅都跑在这里。 */
    workScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    private val scope = workScope

    /** 去重与自写记录（FU-CLIP C3）：只存本机盐的 HMAC 指纹与时间（盐经 Keystore 包裹存在 [ClipboardPreferences.salt]）。 */
    val records = ClipboardRecords(prefs.hashes, prefs.salt, clock, randomSalt)

    /** 加盐的自写记录（观察用）。 */
    val ledger get() = records.ledger

    /** 加盐的 24 小时邀请提示记录（观察用）。 */
    val history get() = records.history

    /**
     * 自写记录的写入口：已同意时记加盐指纹（记不上 → 不写系统剪贴板，APP-07 第 23、25 条）；未同意（基本模式）不生成盐、不记、照常写
     * （识别在未同意时整体关闭，撤回 / 再同意时记录本就清空；规则空白 AS03，同鸿蒙 HS02）。
     */
    private val selfWrites =
        object : ClipboardSelfWriteLedger {
            override fun record(text: String): Boolean = privacy() != PrivacyState.CONSENTED || records.recordSelfWritten(text)

            override fun contains(text: String): Boolean = records.isSelfWritten(text)
        }

    /** App 写剪贴板的唯一入口（桥 clipboard.write、复制口令 copy_tpwd、各原生复制按钮）。 */
    val writer = ClipboardWriter(system, selfWrites)
    private val parser = ParseInputService(api)

    // 主动输入复用现有解析、请求归属、限流和详情种子，不申请系统剪贴板读取。
    internal val rebateLookup =
        RebateLookup(
            this,
            scope,
            parser,
            ready = { homeRoot() && pasteAllowed() },
            limit = ::onRateLimited,
            open = ::openDetail,
            similar = ::openSimilar,
        )

    /** 不出卡的那一条的【搜相似商品】：同平台、按标题搜；卡上没有标题时用分享文案里的。 */
    private fun openSimilar(item: LookupItem): Boolean {
        val fields = listOfNotNull(item.title?.let { "title" to it }, item.platform?.let { "platform" to it })
        return openSimilar(JsonObject(item.card.orEmpty() + fields.associate { (name, value) -> name to JsonPrimitive(value) }))
    }

    /** 买不了、又取不到标题的那一条的【用商品名搜索】：词照 30132 的规则预填，平台还是原商品的（BR-PRICE-08 细则「搜相似商品」）。 */
    internal fun openByName(item: LookupItem): Boolean {
        val params = searchParams(item.prefill, item.platform)
        routing.similarOrigins.put(item.card ?: EMPTY, params)
        return open(SEARCH_ROUTE, params)
    }

    private fun openSimilar(card: JsonObject): Boolean {
        val params = OpenPurchaseController.similarParams(card)
        routing.similarOrigins.put(card, params)
        return open(SEARCH_ROUTE, params)
    }

    /** 分享赚选品页的识别：与首页查返利同一套请求、限流和归属，只在 ShareHub 停留时有效。 */
    internal fun shareLookup(
        owner: CoroutineScope,
        open: (JsonObject) -> Boolean,
    ) = RebateLookup(
        this,
        owner,
        parser,
        ready = { currentRoute() == "ShareHub" && pasteAllowed() },
        limit = ::onRateLimited,
        open = open,
        similar = ::openSimilar,
        atSource = { currentRoute() == "ShareHub" },
    )

    /** 读取适配器（R18）：自动与手动共用，每次只读一次主剪贴项文本。 */
    private val adapter = AndroidClipboardAdapter(system)

    /** 升级迁移（FU-CLIP §2.2 第 6 条）：旧版未加盐记录还没确认删掉（失败时下一次回前台重试）。 */
    private var legacyPending = true

    private fun dropLegacy() {
        if (legacyPending) legacyPending = !records.dropLegacy()
    }

    /** 商品去重摘要按会话世代清（G07）：记下最近一次见到的世代，变了就清。 */
    private var productSession = sessionEpoch()

    /** 已按会话变化处理过的登录世代（[onSessionStored] 只在它变了时作废）。 */
    private var notifiedSession = productSession

    init {
        // 升级后第一次运行（已同意或未同意都做）主动删掉旧版未加盐的记录
        dropLegacy()
    }

    /** 进入强更分流（APP-03a 的同一个入口 AppUpdate.on10405；App 接线时给，APP-07 共性第 20 条）。 */
    var onForceUpdate: () -> Unit = {}

    /** 浮层来源（AuthSheet、auth_jump 执行中、第三方登录进行中等，G12）；App 接线时给。 */
    var overlay: () -> String? = { null }

    /**
     * 此刻的平台购买状态（features.platform_status + 点击确认的 50301 覆盖，与搜索卡同一来源，APP-07 共性第 32 条）：商品卡按它映射
     * （not_launched 隐藏金额与读屏金额、maintenance 禁用购买）。App 接线见 [connectPurchaseStatus]。
     */
    var purchaseStatus: (platform: String) -> String? = { null }

    /** 这次运行里已经知道买不了的商品，和搜索、详情共用一份（[connectPurchaseStatus] 接上）；没有接购买时不记。 */
    internal var unbuyable: UnbuyableProducts? = null

    private val mutableStatusVersion = MutableStateFlow(0L)

    /** 平台购买状态可能变了（配置快照换了、50301 覆盖变了）就加 1：商品卡按它重新映射（结果编号不变、不重复播报）。 */
    val purchaseStatusVersion: StateFlow<Long> = mutableStatusVersion.asStateFlow()

    /** 平台购买状态的来源变了（主线程）。 */
    fun onPurchaseStatusChanged() {
        mutableStatusVersion.value += 1
    }

    /** 一张结果卡此刻的平台购买状态（卡上的 platform）；没有平台为 null。 */
    fun purchaseStatusOf(card: JsonObject): String? = card.text("platform")?.let(purchaseStatus)

    // ---------------------------------------------------------------- 当前前台界面

    private var topRoute: String? = null
    private var topEntryId: String? = null
    private var homeOnTop = true
    private var tab: String = RouteNames.HOME
    private var basicShell = false
    private var homeGen = 0L
    private var windowFocused = false

    /** 界面世代：当前前台界面（[currentOrigin]）每变一次、敏感浮层每出现一次都加 1，不会回退（A-R1-02、A-R1-04）。 */
    private var screenGen = 0L
    private var lastOrigin: String? = null
    private val suppressedWeb = mutableSetOf<String>()
    private val fills = mutableMapOf<String, (String, String?) -> Unit>()

    private val mutablePrompt = MutableStateFlow<ClipboardPrompt?>(null)
    val prompt: StateFlow<ClipboardPrompt?> = mutablePrompt.asStateFlow()
    private var ticket: Ticket? = null
    private var counter = 0L

    private val mutableResult = MutableStateFlow<ClipboardResult?>(null)
    val result: StateFlow<ClipboardResult?> = mutableResult.asStateFlow()

    private val gate = RetryAfterGate(clock)
    private var gateTimer: Job? = null
    private val mutableBlocked = MutableStateFlow(false)

    /** 42901 限流中：所有粘贴入口与提示条按钮置灰（执行层另在 [paste] / [onPromptAction] 拦，自动识别这期间不发 parse）。 */
    val blocked: StateFlow<Boolean> = mutableBlocked.asStateFlow()

    /** 分享提示条发起的 parse 在途（null = 空闲）。 */
    private var shareBusy: Long? = null
    private var busySerial = 0L
    private val mutableBusy = MutableStateFlow(false)

    /**
     * 商品 parse 在途（APP-07 共性第 31 条共享 busy；FU-AND-0710 R1-05）：当前页上的自动 / 手动 / 重试 parse 或分享提示条的 parse 还没结束。
     * 粘贴入口与提示条按钮同步置灰，执行层（[paste]、[onPromptAction]）这期间不读剪贴板、不发 parse。离开发起页时那一页的任务随之撤销
     * （F-AND-54：别的页面实例上的有效点击不受旧页阻挡）；作废（进后台、撤回、换会话、切环境）时随之结束（旧结果丢弃）。
     */
    val busy: StateFlow<Boolean> = mutableBusy.asStateFlow()

    private val mutableRecognizing = MutableStateFlow<ClipboardRecognizing?>(null)

    /** 识别半屏此刻在等的那一次；没有为 null。作废、离开页面、换账号时当场变回 null。 */
    val recognizing: StateFlow<ClipboardRecognizing?> = mutableRecognizing.asStateFlow()

    private fun refreshBusy() {
        val waiting = flights.values.filter { it.live.get() }
        mutableBusy.value = shareBusy != null || waiting.isNotEmpty()
        mutableRecognizing.value =
            waiting.lastOrNull { conversationOf(it.origin) == null }?.let {
                ClipboardRecognizing(it.approved.count, copied = true, it.over?.id, it.over?.row)
            }
    }

    private fun takeShareBusy(): Long {
        busySerial += 1
        shareBusy = busySerial
        refreshBusy()
        return busySerial
    }

    private fun releaseShareBusy(token: Long) {
        if (shareBusy != token) return
        shareBusy = null
        refreshBusy()
    }

    private val mutableAutoSwitch = MutableStateFlow(importPreferences.isAutoSwitchOn())

    /** 设备级开关「打开 App 自动识别剪贴板」此刻是否为开（BR-ID-16 2026-10-30 版：默认开启，从未选择也算开）。 */
    val autoSwitch: StateFlow<Boolean> = mutableAutoSwitch.asStateFlow()

    private val mutableAutoReadAllowed = MutableStateFlow(ImportGates.autoReadEnabled(configData()))

    /** 后台此刻没有停用本端自动读取（[ImportGates.autoReadEnabled]），随配置快照更新；只供设置项决定显不显示，不改用户的开关。 */
    val autoReadAllowed: StateFlow<Boolean> = mutableAutoReadAllowed.asStateFlow()

    /**
     * 外壳此刻有别的弹窗（可关闭的更新提示等，G22）：外壳接线时给。自动识别排在它之后——它在时等待（本轮不读），它关掉后同一轮接着尝试（G31 修正）。
     * 它的显示状态一变，外壳就调 [onDialogsChanged]。
     */
    var otherDialogShowing: () -> Boolean = { false }

    /** 邀请码框（fill_input）这次点击的填入回调，按发起页登记（同页同目的只有一个，F-AND-54）。 */
    private val fillCallbacks = mutableMapOf<String, (String?) -> Unit>()

    /** 测试与诊断：parse 请求发出的次数（不含内容）。 */
    var parseCount: Int = 0
        private set

    private val owners = mutableListOf<CallOwnership>()

    private data class Ticket(
        val id: Long,
        val round: Long,
        val homeGen: Long,
        val screen: Long,
        val session: Long,
        val epochs: CallEpochs,
        val kind: String,
        val upload: String?,
        val inviteCode: String?,
        /** 请求前本地抽出、已最小化的「」标题片段（整体 30132 预填用，APP-07 共性第 30 条、FU-CLIP 共性第 8 条）；不是原文。 */
        val title: String? = null,
        /** 分享提示条显示与点击上传的同一份候选（FU-CLIP C7）；规则表变化时据此作废（§2.1 第 5 条）。 */
        val candidates: List<ClipboardCandidate> = emptyList(),
        /** parse 的 scene：系统分享 share_ext（K16）。 */
        val scene: String = ParseInputService.SCENE_CLIPBOARD,
        /** 取定 [candidates] 之前的规则修订号（R2-05）：之后发布的每一份规则快照都要逐份复核它。 */
        val rulesRev: Long = 0L,
    )

    /**
     * 归属快照（A-R2-04，三端共性第 12 条）：页面世代、界面标识、前台轮次、提示条与敏感浮层，由主线程在每个变化出口（导航、切 Tab、
     * 浮层出现、前后台、作废、提示条出现与消失、发请求前）同步发布；网络线程的归属核对只读它（原子引用，整体替换，不可变）。
     */
    private data class OwnerSnapshot(
        val screen: Long = 0L,
        val home: Long = 0L,
        val origin: String = "",
        val foreground: Boolean = false,
        val round: Long = 0L,
        val ticket: Long? = null,
        val overlayClear: Boolean = true,
        /** 在途的搜索框识别提交（FU-AND-SEARCH-LINK-OWNER，D10-768）：只由 [beginSearchSubmit] 发号、[clearSearchSubmit] 清空。 */
        val searchSubmit: SearchSubmitSlot? = null,
    )

    /**
     * 一次搜索框识别提交的槽（不可变）：剪贴板发的号 [id]，与发号时的发起页 [origin]、界面世代 [screen]、登录世代 [session]、隐私 / 环境世代
     * [epochs]。随 [OwnerSnapshot] 原子发布，网络线程上的 [stillOwned] 只读它。
     */
    private class SearchSubmitSlot(
        val id: Long,
        val origin: String,
        val screen: Long,
        val session: Long,
        val epochs: CallEpochs,
    )

    private val published = AtomicReference(OwnerSnapshot())

    /** 主线程：按当前状态整体替换归属快照（同步出口里调）。 */
    private fun publish() {
        published.set(
            OwnerSnapshot(
                screen = screenGen,
                home = homeGen,
                origin = currentOrigin(),
                foreground = importCoordinator.inForeground,
                round = currentEpoch(),
                ticket = ticket?.id,
                overlayClear = overlayClear(),
                searchSubmit = searchSubmitSlot,
            ),
        )
    }

    // ---------------------------------------------------------------- 自动识别：协调器与端口

    /**
     * 一次在途的商品 parse（按 requestId；显式重试用自己的编号）：[live] 是网络线程也能读的归属标记，任何作废出口（离开发起页、进后台、撤回、
     * 换会话、切环境、规则收紧、敏感浮层）都把它置 false。结果回来后交给协调器核对（自动 / 手动）或直接按发起页核对（重试）。
     */
    private class Flight(
        val origin: String,
        val approved: ApprovedUpload,
        /** 用户自己点的粘贴或重试。 */
        val manual: Boolean,
        /** 对话页里占着显示加载的那一块。 */
        var block: Long? = null,
        /** 在哪个结果上重试，结果回来只换它。 */
        val over: RetrySpot? = null,
    ) {
        val live = AtomicBoolean(true)
        var owner: CallOwnership? = null

        /** 发请求那一刻的登录（[UnbuyableProducts.session]）。 */
        var session: Any? = null
        var outcome: ParseOutcome? = null
    }

    /** 识别半屏的结果 [id] 里的第 [row] 行；整次重试时为 null。 */
    private class RetrySpot(
        val id: Long,
        val row: Int?,
    )

    private val flights = LinkedHashMap<String, Flight>()
    private val approvals = mutableMapOf<String, ApprovedUpload>()
    private var retrySerial = 0L

    private val ports =
        object : ImportCoordinatorPorts {
            override fun read(task: ImportTask) = importCoordinator.onRead(task, adapter.read())

            override fun extract(
                task: ImportTask,
                text: String,
            ) = importCoordinator.onCandidates(task, extractCandidates(task, text))

            override fun parse(
                task: ImportTask,
                candidates: List<String>,
            ) = sendApproved(task)

            override fun present(
                task: ImportTask,
                result: JsonObject,
            ) = presentFlight(task)

            // 读不到时的粘贴入口本来就常驻（首页「粘贴链接，先查返利」卡；开关没开时另有自绘按钮），不另出
            override fun showFallback(pageInstanceId: String) = Unit

            override fun finished(
                task: ImportTask,
                terminalRaw: String,
            ) = finishTask(task, terminalRaw)

            override fun deliver(
                task: ImportTask,
                text: String,
            ) = deliverText(task, text)
        }

    /** AI 助手页：本页的识别结果交给它显示（AppAgent 接；没接时按别的页面一样处理）。 */
    internal var conversation: ClipboardConversation? = null

    /** 在 AI 助手页发起、结果显示在对话里的任务用的页面；不是时为 null。 */
    private fun conversationOf(origin: String): ClipboardConversation? = conversation?.takeIf { origin == AGENT_ORIGIN }

    /** 剪贴板识别的统一协调器（进程内一个；AppModule 的单例 AppClipboard 持有，测试与生产用同一个）。 */
    val importCoordinator: ImportCoordinator =
        ImportCoordinator(
            prefs = importPreferences,
            environment = ::importEnvironment,
            ports = ports,
            workScope = scope,
            clock = clock,
            requestIdGen = { UUID.randomUUID().toString() },
        )

    private fun currentEpoch(): Long = importCoordinator.snapshot().epoch ?: 0L

    /** 协调器每次判定时现取的外部状态（R11）：隐私、配置、当前页面实例与就绪 / 获焦、模态、H5 暂停。 */
    private fun importEnvironment(): ImportEnvironment =
        ImportEnvironment(
            privacyAgreed = privacy() == PrivacyState.CONSENTED,
            configData = configData(),
            page =
                ImportPageScope(
                    pageInstanceId = currentOrigin(),
                    route = currentRoute(),
                    // 查返利页开着时不做自动识别：这一页只在用户点【粘贴】时读，回前台自动弹卡会盖住它并多占一次识别
                    homeRoot = homeRoot() && rebateLookup.page != RebatePage.LOOKUP,
                    ready = tabSynced && stackSynced,
                    // 对话此刻显示不了结果（未开放、还在加载、只读）：不读取，等它就绪再判定（[onConversationReady]）
                    interactive = conversationOf(currentOrigin())?.accepts() != false,
                    focused = windowFocused,
                ),
            modal = currentModal(),
            webSuppressed = !homeOnTop && topEntryId in suppressedWeb,
            autoReadStops = autoReadStops.get(),
        )

    private fun currentRoute(): String = if (homeOnTop) tab else topRoute.orEmpty()

    /**
     * 此刻的模态（0723 接线说明第 4 条）：敏感浮层（首启隐私、强更、AuthSheet、授权跳转、第三方登录进行中）→ 普通互斥模态的生产来源
     * （[connectModalSources]）→ 外壳的其他弹窗 → 本轮的系统分享 → none。
     */
    private fun currentModal(): String {
        val overlay = currentOverlay()
        return when {
            overlay in ClipboardSensitive.overlays -> overlay
            else -> modalSources?.current() ?: plainModal()
        }
    }

    private fun plainModal(): String =
        when {
            otherDialogShowing() -> ImportGates.MODAL_OTHER_DIALOG
            shareInRound() -> ImportGates.MODAL_SHARE_IMPORT
            else -> ImportGates.MODAL_NONE
        }

    // ---------------------------------------------------------------- 进程生命周期与界面事件

    private var boundLifecycle: Lifecycle? = null

    private val processObserver =
        LifecycleEventObserver { _, event ->
            // 观察者回调里同步转发（不经 workScope / Handler 二次排队）：轮次在这里建立或撤销，读取再由协调器异步排队
            when (event) {
                Lifecycle.Event.ON_START -> enterForeground()
                Lifecycle.Event.ON_STOP -> enterBackground()
                else -> Unit
            }
        }

    /**
     * 绑定进程级生命周期（R12、G13；AppModule 的单例 provider 以 ProcessLifecycleOwner 调用）：ON_START → 前台轮次，ON_STOP → 进后台
     * （ProcessLifecycleOwner 的 stop 有延迟：旋转、快速的 Activity 替换不会进后台）。重复绑定同一个 [lifecycle] 幂等；换一个时先解绑旧的。
     */
    fun bindProcessLifecycle(lifecycle: Lifecycle = ProcessLifecycleOwner.get().lifecycle) {
        if (boundLifecycle === lifecycle) return
        boundLifecycle?.removeObserver(processObserver)
        boundLifecycle = lifecycle
        lifecycle.addObserver(processObserver)
    }

    /** 兼容入口（旧的 Activity onStart；测试夹具沿用）：转给同一个协调器，等同进程 ON_START。[cold] 不再使用；[hasFocus] 是此刻的窗口焦点。 */
    @Suppress("UnusedParameter") // 保留旧签名，冷启动与否由协调器按「此前是否进过后台」判定
    fun onForeground(
        cold: Boolean,
        hasFocus: Boolean,
    ) {
        windowFocused = hasFocus
        enterForeground()
    }

    /** 兼容入口（旧的 Activity onStop）：等同进程 ON_STOP。 */
    fun onBackground() = enterBackground()

    private fun enterForeground() {
        // G42：回前台立即补试还没落盘的关闭 / 撤回 / 入队（只写此刻最新的意图），不等退避；在判定读取之前，失败也不影响本轮
        importPreferences.flushPendingWrites()
        dropLegacy()
        importCoordinator.onLifecycle(ImportLifecycleEvent.PROCESS_FOREGROUND)
        publish()
        // 不在前台时到达的系统分享：前台与外壳都就绪后处理一次（FU-CLIP 共性第 2、7 条）；分享在本轮处理时本轮跳过自动读（G19）
        processShare()
        importCoordinator.onPageReady()
    }

    /** 真正进后台：协调器撤销排队的尝试、自动与手动任务；作废提示条、在途 parse 与结果提示。 */
    private fun enterBackground() {
        importCoordinator.onLifecycle(ImportLifecycleEvent.PROCESS_BACKGROUND)
        invalidateAll(keepLookupPage = true)
    }

    /** Activity 恢复（MainActivity.onResume）：不建新轮，只通知协调器再试一次。 */
    fun onActivityResumed() {
        importCoordinator.onLifecycle(ImportLifecycleEvent.ACTIVITY_RESUMED)
        importCoordinator.onPageReady()
    }

    /** 窗口焦点（MainActivity.onWindowFocusChanged 原样转发）：获焦时再试一次；失焦只是系统界面的暂时变化，不撤销任务。 */
    fun onWindowFocus(hasFocus: Boolean) {
        windowFocused = hasFocus
        importCoordinator.onLifecycle(if (hasFocus) ImportLifecycleEvent.SYSTEM_UI_ACTIVE else ImportLifecycleEvent.SYSTEM_UI_INACTIVE)
        if (hasFocus) importCoordinator.onPageReady()
    }

    // ---------------------------------------------------------------- 当前前台界面（AppShell 同步告知）

    /**
     * 回退栈变了（主线程、回退栈一更新就调）：[top] 栈顶路由名（起点 = null）、[entryId] 栈顶条目、[ids] 栈里全部条目。离开首页根页即作废
     * 提示条（同步出口）；已出栈的网页容器的抑制随之失效（G06）。
     */
    fun onBackStack(
        top: String?,
        entryId: String?,
        ids: Set<String>,
    ) {
        suppressedWeb.retainAll(ids)
        fills.keys.retainAll(ids)
        seeds.retain(ids)
        asides.removeAll { it.popped(ids) }
        linkChecks.keys.retainAll(ids)
        inputClears.keys.retainAll(ids)
        topRoute = top
        topEntryId = entryId
        homeOnTop = top == null
        screenChanged()
        // 先同步回退栈、再宣布就绪（R1-01）：恢复后的栈顶已知，冷启动收到的分享才按真实界面处理
        stackSynced = true
        processShare()
        importCoordinator.onPageReady()
    }

    /**
     * 外壳选中的 Tab 与基本模式页（首页 Tab 的根在基本模式下是基本模式页，不显示提示条）。先同步恢复后的 Tab 与基本模式，再判断外壳是否就绪、
     * 处理冷启动收到的分享（R1-01：不能在 Tab 还是缺省首页时就出条，随后恢复成「我的」又被清掉）。
     */
    fun onShell(
        selectedTab: String,
        basicMode: Boolean,
    ) {
        if (selectedTab != tab || basicMode != basicShell) {
            if (basicMode || selectedTab != RouteNames.HOME) resetLookup()
            tab = selectedTab
            basicShell = basicMode
            screenChanged()
        }
        tabSynced = true
        processShare()
        importCoordinator.onPageReady()
    }

    /** 外壳（AppShell）进入组合：之后要重新收到 Tab 与回退栈的同步才算就绪（Activity 重建、进程恢复，R1-01）。 */
    fun onShellAttached() {
        tabSynced = false
        stackSynced = false
    }

    /** 外壳离开组合：Router 的结论落不到界面上，暂存的分享等下一次外壳就绪；自动识别等外壳重新就绪。 */
    fun onShellDetached() {
        tabSynced = false
        stackSynced = false
    }

    /** SearchTyping（回退栈条目 [entryId]）登记本页搜索框的填入（词、平台）：30132 的【用商品名搜索】直接填进本页，不另开一页。 */
    fun bindSearchFill(
        entryId: String?,
        fill: (query: String, platform: String?) -> Unit,
    ) {
        if (entryId != null) fills[entryId] = fill
    }

    /**
     * 网页容器（回退栈条目 [entryId]）经桥 clipboard.setAutoDetect：只对这个容器实例生效的临时抑制，容器出栈即失效；不改设置页开关（G06）。
     * 恢复（true）时通知协调器按当前页重新判定（R10）。
     */
    fun setWebAutoDetect(
        entryId: String?,
        enabled: Boolean,
    ) {
        val id = entryId ?: return
        if (enabled) {
            suppressedWeb -= id
            importCoordinator.onPageReady()
        } else {
            suppressedWeb += id
        }
    }

    /** 首页 Tab 根页在前台（不在基本模式页、没有推入的页面、首启弹窗没有显示）。 */
    fun homeRoot(): Boolean = homeOnTop && tab == RouteNames.HOME && !basicShell && !promptShowing()

    /** 当前页的标识（也是协调器的页面实例）：首页根页 = home:<世代>；推入的页面 = 回退栈条目 id；其余 Tab 根页 = tab:<路由名>。 */
    fun currentOrigin(): String =
        when {
            homeRoot() -> HOME_ORIGIN_PREFIX + homeGen
            !homeOnTop -> topEntryId ?: topRoute.orEmpty()
            else -> TAB_ORIGIN_PREFIX + tab
        }

    private var lastHomeRoot = true

    private fun screenChanged() {
        val nowHome = homeRoot()
        // 离开首页根页：首页世代换代（旧提示条、首页发起的在途 parse 一并失效），回来也不补出
        if (lastHomeRoot && !nowHome) homeGen += 1
        lastHomeRoot = nowHome
        if (!nowHome) clearPrompt()
        val origin = currentOrigin()
        val previous = lastOrigin
        val moved = origin != previous
        if (moved && !nowHome && currentRoute() != PRODUCT_DETAIL_ROUTE) resetLookup()
        if (moved) {
            // 发起页被覆盖、出栈或切走（同步出口）：界面世代加 1，离开前发起的识别任务与 parse 作废并取消；回到同一页面实例也不恢复（A-R1-02）
            lastOrigin = origin
            screenGen += 1
            pageMoved(nowHome)
            clearSearchSubmit()
        }
        // 先发布新快照、再取消：网络线程此后读到的已是作废后的归属（A-R2-04）
        publish()
        if (moved) {
            cancelOwned()
            previous?.let(::leavePage)
        }
        if (mutableResult.value?.origin != origin) clearResult()
        bringBack(origin)
        // 分享已经回首页：到达首页 Tab 根页时再出提示条，身份按此刻一次取定（共性第 7 条）
        presentShare()
    }

    /** 发起页 [origin] 已离开：协调器撤销它的排队尝试与任务（F-AND-54：别的页面实例不受影响）；它发起的重试 parse 作废。 */
    private fun leavePage(origin: String) {
        importCoordinator.onPageDestroyed(origin)
        flights.values.filter { it.origin == origin }.forEach(::drop)
        fillCallbacks.remove(origin)
        refreshBusy()
    }

    /**
     * 敏感浮层出现（AuthSheet、auth_jump、第三方授权等；AppTrade 在显示的同步出口调）：作废提示条、在途 parse 与结果提示；界面世代加 1，
     * 浮层关闭后旧请求也不恢复（A-R1-04）。
     */
    fun onSensitiveOverlay() {
        resetLookup()
        // 暂存与正回首页的系统分享同步作废（R1-02）
        pageGen += 1
        pendingShare = null
        awaitingShare = null
        homeGen += 1
        bumpScreen()
        clearPrompt()
        publish()
        cancelOwned()
        clearSearchSubmit()
        dropAllFlights()
        clearResult()
    }

    // ---------------------------------------------------------------- 作废出口

    /**
     * 隐私结论变化：不再是已同意（撤回、基本模式）时作废全部，协调器撤销任务（隐私已不是同意，手动任务一起撤），并清掉本机的自写记录与提示记录
     * （BR-ID-13 思路，brief §0）。[withdrawn]：这次变化是真实的「撤回隐私同意」（[connect] 认定）——只有它通知撤回钩子；
     * 首启或隐私政策升级后选【仍不同意】进入基本模式、政策升级转入未决定都不算撤回。开关值一律不动（C7：关闭态本机保留，重新同意后按存储值）。
     */
    fun onPrivacyChanged(
        state: PrivacyState,
        withdrawn: Boolean = false,
    ) {
        if (state == PrivacyState.CONSENTED) return
        invalidateAll()
        clearCheckedInputs()
        clearRecords()
        if (withdrawn) importPreferences.clearOnPrivacyWithdraw()
        importCoordinator.onConsentRevoked()
        if (withdrawn) onImportConsentWithdrawn()
    }

    /**
     * 撤回同意的本地清理：先删盐、再删全部记录（FU-CLIP §2.2 第 4 条）。这里是隐私结论通知里的即时清理；确认落盘与失败重试由
     * CredentialCleanerRegistry 登记的 [ClipboardPreferences.clearHashes] 负责（APP-07 第 14 条）。
     */
    fun clearRecords() {
        records.withdraw()
    }

    /**
     * 登录、退出、切换账号：作废提示条与在途 parse（请求绑定会话世代），并清商品去重摘要（G07：自写记录、邀请记录与盐保留）。还没处理的系统分享
     * 只在登录世代真的变了时作废（冷启动时会话状态恢复的通知不算换号，FU-CLIP 共性第 7 条）。
     */
    fun onSessionChanged() {
        val changed = notifiedSession != sessionEpoch()
        notifiedSession = sessionEpoch()
        val keep = listOfNotNull(pendingShare, awaitingShare).all { it.session == sessionEpoch() }
        val pending = pendingShare
        val awaiting = awaitingShare
        invalidateAll()
        if (changed) clearCheckedInputs()
        syncProductSession()
        if (keep) {
            pendingShare = pending
            awaitingShare = awaiting
        }
    }

    /**
     * 网络层的会话保存通知（AppLogin 转发 NetworkHooks.onSessionStored，主线程）：登录世代变了就按会话变化处理——同一身份状态下的 A 换 B
     * （都是 PHONE_BOUND）会话枚举不变、收不到 routing.session 的变化（代码复审 r1 S2-2）；同一世代的刷新只补清没清掉的摘要。
     */
    fun onSessionStored() {
        if (sessionEpoch() != notifiedSession) onSessionChanged() else syncProductSession()
    }

    /** 会话世代变了（退出、换号；同一会话状态下 A 换 B 也算）就清商品去重摘要（G07）。 */
    private fun syncProductSession() {
        val current = sessionEpoch()
        if (current == productSession) return
        if (records.clearProducts()) productSession = current
    }

    /** 切换环境：作废全部。 */
    fun onEnvironmentSwitched() {
        invalidateAll()
        clearCheckedInputs()
    }

    private fun invalidateAll(keepLookupPage: Boolean = false) {
        // 只是进后台：看着的识别半屏留着，多半是去购物 App 看一眼再回来
        val sheet = (mutableResult.value as? ClipboardResult.CardList)?.takeIf { keepLookupPage && it.origin == currentOrigin() }
        if (!keepLookupPage) {
            asides.clear()
            linkChecks.values.forEach { it.reset() }
            linkChecks.clear()
            resetLookup()
        } else if (!lookupAside()) {
            rebateLookup.pause()
        }
        // 系统分享的暂存与「回首页后出条」同步作废（FU-CLIP 共性第 2 条）
        pendingShare = null
        awaitingShare = null
        homeGen += 1
        bumpScreen()
        clearPrompt()
        publish()
        cancelOwned()
        clearSearchSubmit()
        dropAllFlights()
        shareBusy = null
        refreshBusy()
        clearResult()
        val origin = currentOrigin()
        // 首页刚换了世代，编号跟着换；结果还是那一份，不重新播报
        val here = sheet?.takeIf { it.origin == origin || (isHomeOrigin(it.origin) && isHomeOrigin(origin)) } ?: return
        mutableResult.value = here.copy(origin = origin)
    }

    /** 界面世代加 1（首页世代已先换代时，当前界面标识随之同步，之后的回退栈通知不再重复加）。 */
    private fun bumpScreen() {
        screenGen += 1
        lastOrigin = currentOrigin()
    }

    private fun clearPrompt() {
        ticket = null
        mutablePrompt.value = null
        publish()
    }

    private fun cancelOwned() {
        val cancelled = owners.toList()
        owners.clear()
        cancelled.forEach(api::cancelOwned)
    }

    /** 作废一次在途 parse：归属标记置 false（网络线程随即判失效）、取消传输；结果回来后只收尾，不出卡、不提示。 */
    private fun drop(flight: Flight) {
        if (!flight.live.getAndSet(false)) return
        flight.owner?.let(api::cancelOwned)
        releaseBlock(flight)
    }

    /** 这次查询不会再有结果：对话里的加载一并拿掉。 */
    private fun releaseBlock(flight: Flight) {
        flight.block?.let { conversation?.cancel(it) }
        flight.block = null
    }

    private fun dropAllFlights() {
        flights.values.forEach(::drop)
        refreshBusy()
    }

    // ---------------------------------------------------------------- 门槛的现取状态

    private fun consentRaw(): String =
        when (privacy()) {
            PrivacyState.CONSENTED -> ClipboardConsentRaw.AGREED
            PrivacyState.BASIC_MODE -> ClipboardConsentRaw.BASIC
            PrivacyState.NOT_DECIDED -> ClipboardConsentRaw.OUTDATED
        }

    /** 此刻有敏感浮层或外壳的其他弹窗（更新提示、补同意）盖着当前页。主线程用。 */
    internal fun covered(): Boolean = !overlayClear() || otherDialogShowing()

    /** 当前没有敏感浮层（首启弹窗、强更、AuthSheet、auth_jump、第三方授权等）。 */
    private fun overlayClear(): Boolean = currentOverlay() !in ClipboardSensitive.overlays

    private fun currentOverlay(): String =
        when {
            promptShowing() -> ClipboardSensitive.OVERLAY_PRIVACY_FIRST_LAUNCH
            routing.update.value == UpdateCheck.BELOW_MIN -> ClipboardSensitive.OVERLAY_FORCE_UPDATE
            else -> overlay() ?: ClipboardSensitive.OVERLAY_NONE
        }

    internal fun shareDomains(): List<String> =
        (configData()["share_domains"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content }
            .orEmpty()

    /**
     * 当前规则：包内默认（config.clipboard 键名未定，整体回落，G02 / K02）按 features.flags 的 clipboard.enabled.<电商平台>=false 收紧（K03，
     * F-CLIP-05「按平台一键关闭」，只收紧；R09 ①：只过滤、不停读取）。
     */
    internal fun rules(): ClipboardRules = rulesOf(configData())

    private fun rulesOf(data: JsonObject): ClipboardRules = baseRules(data).tightened(ClipboardLimits.fromConfigData(data))

    private fun baseRules(data: JsonObject): ClipboardRules = ClipboardRules.fromConfig(data["clipboard"] as? JsonElement)

    // ---------------------------------------------------------------- 普通互斥模态的来源（G28 / G29）

    private var modalSources: ClipboardModalSources? = null
    private var modalJob: Job? = null
    private var modalServices: List<Any?>? = null

    /**
     * 绑定普通互斥模态的来源快照：初始同步一次（不触发重试），之后任一来源变化就重新核对；模态从有到无（关闭）时通知协调器在同一轮再试
     * （onPageReady）。同一个 [sources] 重复绑定幂等；换一份时释放旧订阅。订阅跑在注入的 workScope。
     */
    fun bindModalSources(sources: ClipboardModalSources) {
        if (modalSources === sources) return
        modalJob?.cancel()
        modalSources = sources
        var last = sources.current()
        modalJob =
            scope.launch {
                sources.flows.merge().collect {
                    val now = sources.current()
                    val closed = last != null && now == null
                    last = now
                    if (closed) importCoordinator.onPageReady()
                }
            }
    }

    /**
     * 普通互斥模态的生产装配（FU-AND-0724 G28 / G29；AppModule 在服务构造完成后调用）：登录任务 = [AppLogin.taskActive]，外跳进行中 =
     * [AppTrade.jumpInProgress]，更新提示 = [AppUpdate.promptShowing]；支付与回跳确认 Android 还没有对应状态，恒为 false（F-AND-55）。缺的服务
     * 按 false，实例到达后再以完整快照绑定；同一组服务重复调用不重复订阅。
     */
    fun connectModalSources(
        trade: AppTrade? = null,
        login: AppLogin? = null,
        update: AppUpdate? = null,
    ) {
        val services = listOf(trade, login, update)
        val current = modalServices
        if (current != null && current.size == services.size && current.indices.all { current[it] === services[it] }) return
        modalServices = services
        bindModalSources(
            ClipboardModalSources(
                payment = NO_MODAL,
                loginTask = login?.taskActive ?: NO_MODAL,
                tradeJump = trade?.jumpInProgress ?: NO_MODAL,
                tradeReturnConfirmation = NO_MODAL,
                updatePrompt = update?.promptShowing ?: NO_MODAL,
            ),
        )
    }

    /**
     * 外壳的弹窗显示状态变了（可关闭的更新提示出现 / 关闭、强更结论到达、敏感浮层关闭，AppShell 接线）：通知协调器同一轮再试（G31：等待中的回前台判定继续）。
     */
    fun onDialogsChanged() {
        importCoordinator.onPageReady()
    }

    /**
     * AI 助手页换了一段对话，或这一段不能再显示结果了：在里面发起的识别取消，【粘贴】随即恢复；已经用掉的这一轮自动识别不重来。还没读剪贴板的
     * 那次尝试不属于哪一段对话，照常排队。
     */
    internal fun onConversationChanged() {
        if (flights.values.none { it.live.get() && !inItsConversation(it) }) return
        leavePage(AGENT_ORIGIN)
        importCoordinator.onPageReady()
    }

    /** AI 助手页能显示结果了（对话加载完）：同一轮再试一次。 */
    internal fun onConversationReady() {
        importCoordinator.onPageReady()
    }

    // ---------------------------------------------------------------- 端口实现：提取、去重、邀请分支

    /**
     * 提取端口（R21、R22、R25）：product_lookup 与自动任务共用候选提取；自动任务另做自写排除与候选摘要去重（只对自动，G14）。盐不可用时判断
     * 不了自写与去重：自动不上传（按去重收束），手动照常。没有商品时走邀请分支；手动命中被关闭的平台说 30131 那一句（R09 ①）。
     */
    @Suppress("ReturnCount") // 限流、自写、去重、商品、邀请逐项短路
    private fun extractCandidates(
        task: ImportTask,
        text: String,
    ): ImportCandidateResult {
        val auto = task.kind == ImportTask.KIND_AUTO
        // 读取期间对话变得显示不了结果：不上传
        if (conversationOf(task.pageInstanceId)?.accepts() == false) return ImportCandidateResult(ImportCandidateResult.KIND_NO_CANDIDATES)
        // 先应用还没处理的规则快照，再记下取定候选之前的修订号（R2-05）
        applyRuleHistory()
        val rulesRev = rulesRevision.get()
        val data = configData()
        val rules = rulesOf(data)
        val domains = shareDomains()
        val view =
            if (auto) {
                syncProductSession()
                records.view() ?: return ImportCandidateResult(ImportCandidateResult.KIND_DEDUP)
            } else {
                null
            }
        // App 自写的内容（最近 10 次）：自动任务不识别（商品与邀请都不，R22）；手动照常（G14），手动的邀请条仍受 24 小时邀请去重（BR-INV-04 ④）
        if (view != null && view.fingerprint.hash(text) in view.selfWritten) return ImportCandidateResult(ImportCandidateResult.KIND_DEDUP)
        val product = CandidateExtractor.extract(text, rules, domains)
        if (product.kindRaw != ClipboardClassifier.KIND_PRODUCT || product.candidates.isEmpty()) {
            withoutProduct(task, text, data, domains)
            return ImportCandidateResult(ImportCandidateResult.KIND_NO_CANDIDATES)
        }
        // 42901 共享禁用期：自动识别不发 parse（手动入口执行层已拦）
        if (gate.active) return ImportCandidateResult(ImportCandidateResult.KIND_NO_CANDIDATES)
        val title = ClipboardCandidates.titleOf(product.candidates, text, rules, domains)
        val upload = product.uploadText ?: return ImportCandidateResult(ImportCandidateResult.KIND_NO_CANDIDATES)
        val sources = sourcesFor(text, product.candidates, title, rules, domains)
        val name = onlyName(product.candidates, sources)
        val talk = conversationOf(task.pageInstanceId)?.current()
        val approved =
            if (view == null) {
                ApprovedUpload(upload, name, product.candidates, rulesRev, sources = sources, conversation = talk)
            } else {
                // G07：候选摘要（按提取顺序去重、换行连接，不含标题与包装）的持久盐 HMAC；24 小时内同一摘要只自动识别一次
                val summary = view.fingerprint.hash(CandidateExtractor.summaryInput(product.candidates))
                if (records.productSeenWithin24h(view.fingerprint, summary)) return ImportCandidateResult(ImportCandidateResult.KIND_DEDUP)
                ApprovedUpload(upload, name, product.candidates, rulesRev, view.fingerprint, summary, sources, talk)
            }
        approvals[task.requestId] = approved
        return ImportCandidateResult(ImportCandidateResult.KIND_CANDIDATES, product.candidates.map { it.raw })
    }

    /** 内容里没有能上传的商品时怎么收：平台已关闭的说明、认不出的说明或邀请分支。都不上传。 */
    private fun withoutProduct(
        task: ImportTask,
        text: String,
        data: JsonObject,
        domains: List<String>,
    ) {
        val auto = task.kind == ImportTask.KIND_AUTO
        val rules = rulesOf(data)
        // 只因平台被服务端关闭而没有候选：自动安静结束（只过滤、不停读取），手动说不支持（R09 ①，G18）；否则走邀请分支
        val closed = !auto && CandidateExtractor.extract(text, baseRules(data), domains).kindRaw == ClipboardClassifier.KIND_PRODUCT
        when {
            closed -> {
                tellClosed(task.pageInstanceId, text, copied = true)
            }

            // 手动粘贴什么都没认出来：说一声，搜索框留空，不上传（BR-ID-16 细则）；邀请内容归邀请分支
            !auto && !inviteText(text, domains, rules) -> {
                tell(task.pageInstanceId, ParseResultAction.UNRECOGNIZED, null)
            }

            else -> {
                inviteBranch(task, text, rules, domains)
            }
        }
    }

    /** [text] 里只有识别关着的平台的商品：说不支持；原文总共只有一件时，可以用它的商品名搜。 */
    internal fun tellClosed(
        origin: String,
        text: String,
        copied: Boolean,
    ) {
        val domains = shareDomains()
        val name = ClipboardTitlePolicy.minimize(ClipboardText.quotedTitle(text), rules(), domains)
        tell(origin, ParseResultAction.UNSUPPORTED, name.takeIf { singleProduct(text, domains) }, copied)
    }

    /**
     * 这次上传的每一条（[sent]，重复的也各占一条）各自的链接与商品名。原文总共只有一件时，商品名用整段文字里的那个（可能写在
     * 链接的另一行）；还有没上传的别的商品时，那个名字可能是别人的，不用。
     */
    private fun sourcesFor(
        text: String,
        sent: List<ClipboardCandidate>,
        title: String?,
        rules: ClipboardRules,
        domains: List<String>,
    ): List<LookupSource> {
        val entries = ClipboardCandidates.batch(text, rules, domains).entries
        val sources = sent.mapNotNull { one -> entries.firstOrNull { it.candidate?.raw == one.raw }?.let(::sourceOf) }
        val name = title.takeIf { singleProduct(text, domains) }
        return sources.map { it.copy(title = it.title ?: name, prefill = it.prefill ?: name) }
    }

    /** 整批都没认出来时【用商品名搜索】带过去的名字：只取这次唯一上传的那一条自己的，上传了几件或取不到时为 null（BR-TEXT-14 表 A 30132）。 */
    private fun onlyName(
        sent: List<ClipboardCandidate>,
        sources: List<LookupSource>,
    ): String? = if (sent.distinctBy { it.raw }.size == 1) sources.distinct().singleOrNull()?.title else null

    /** 原文里总共只有一件商品：重复的算一件；没轮到上传的、平台关着的、认不出的链接也各算一件。 */
    private fun singleProduct(
        text: String,
        domains: List<String>,
    ): Boolean {
        // 用包内默认规则数：平台关着的那几条也取得到链接，才分得清是不是同一条
        val entries = ClipboardCandidates.batch(text, ClipboardRules.defaults, domains).entries
        return entries.distinctBy { it.candidate?.raw ?: it.text }.size == 1
    }

    /** 好友邀请的内容（落地页或「邀请码」字样，且抽得出码）。 */
    private fun inviteText(
        text: String,
        domains: List<String>,
        rules: ClipboardRules,
    ): Boolean = InviteCodeExtractor.extract(text) != null && ClipboardClassifier.inviteTriggered(text, domains, rules)

    /**
     * 邀请分支（R25、BR-INV-04）：抽到码、满足触发前提（落地页或「邀请码」字样）、游客（G23：已登录不出）→ 自动在首页根页出邀请提示条，
     * 手动与 AI 助手页的自动识别在发起页出确认条；确认才保存待绑定码。邀请码不送 parse。
     * 同一内容 24 小时只提示一次是 BR-INV-04 的独立去重（正文 ④、细则「手动粘贴的邀请提示去重」；BR-ID-16 细则「本地过滤与去重默认值」），
     * 自动读取与手动粘贴都适用、共用 fp.prompted（与商品摘要 fp.products 分开存），判定都走 [InviteDedupPolicy]：
     * - 自动：盐不可用不提示；先写记录，写成功才出提示条；
     * - 手动：不读自写台账（D10-593 J1）；出确认条的同时写记录（写失败不影响这次出条）；盐不可用照常出条、不写（J3，不回退到不加盐 hash）；
     *   被挡下静默结束（J4：不出条、不上传、不落 30132、不预填），调用方照旧回 KIND_NO_CANDIDATES。
     * 退出登录 / 换号不清 fp.prompted（J2，见 [syncProductSession]）。
     */
    @Suppress("ReturnCount", "CyclomaticComplexMethod") // 抽码、触发、会话、首页、去重逐项短路
    private fun inviteBranch(
        task: ImportTask,
        text: String,
        rules: ClipboardRules,
        domains: List<String>,
    ) {
        val code = InviteCodeExtractor.extract(text) ?: return
        if (!ClipboardClassifier.inviteTriggered(text, domains, rules) || !guest()) return
        val auto = task.kind == ImportTask.KIND_AUTO
        val inConversation = conversationOf(task.pageInstanceId) != null
        if (auto && !inConversation && !homeRoot()) return
        val view = records.view()
        val decision =
            InviteDedupPolicy.decide(
                if (auto) ImportTask.KIND_AUTO else ImportTask.KIND_MANUAL,
                if (auto) null else inviteEntry(task),
                text,
                view?.selfWritten.orEmpty(),
                view?.prompted.orEmpty(),
                view != null,
                clock(),
            ) { checkNotNull(view).fingerprint.hash(it) }
        if (!decision.show) return
        val recorded = decision.record && view != null && records.recordPromptedHash(view.fingerprint, view.fingerprint.hash(text))
        when {
            auto && !recorded -> Unit
            auto && !inConversation -> showInvitePrompt(code)
            else -> publishResult(ClipboardResult.InviteConfirm(task.pageInstanceId, code, nextResultId()))
        }
    }

    /** 手动任务的入口（[InviteDedupPolicy] 用）：进得了邀请分支的只有 product_lookup（首页与 SearchTyping 同一目的，G25，去重不分入口）。 */
    private fun inviteEntry(task: ImportTask): String =
        if (task.purpose == ImportTask.PURPOSE_FILL_INPUT) ManualPasteAction.ENTRY_LOGIN_INVITE else ManualPasteAction.ENTRY_HOME

    private fun showInvitePrompt(code: String) {
        if (!homeRoot() || privacy() != PrivacyState.CONSENTED) return
        counter += 1
        val next =
            Ticket(counter, currentEpoch(), homeGen, screenGen, sessionEpoch(), api.epochs(), ClipboardClassifier.KIND_INVITE, null, code)
        ticket = next
        mutablePrompt.value = ClipboardPrompt(next.id, ClipboardClassifier.KIND_INVITE, code)
        publish()
    }

    /** fill_input 的成功文本（R20）：只在发起页仍是当前页时按 BR-INV-04 抽码交给那次点击的输入框；bridge_read 的交付在 FU-AND-0725 接桥。 */
    @Suppress("ReturnCount") // 目的、回调、发起页逐项短路
    private fun deliverText(
        task: ImportTask,
        text: String,
    ) {
        if (task.purpose != ImportTask.PURPOSE_FILL_INPUT) return
        val fill = fillCallbacks.remove(task.pageInstanceId) ?: return
        if (task.pageInstanceId != currentOrigin()) return
        fill(ManualPasteAction.decide(ManualPasteAction.ENTRY_LOGIN_INVITE, text, rules()).code)
    }

    // ---------------------------------------------------------------- 端口实现：parse 与呈现

    /**
     * parse 端口：发出之前先记候选摘要（G08：发出前记、网络失败也记；只对自动任务），再发 1 次 parse。摘要没能确认落盘（commit 失败、盐已换）时
     * 这次自动任务不上传、按本轮终态结束（不出卡）：否则重启后 24 小时内会再识别、再上传同一候选（代码复审 r1 S1-1）；手动粘贴仍可再试。
     */
    private fun sendApproved(task: ImportTask) {
        val approved = approvals.remove(task.requestId)
        val fingerprint = approved?.fingerprint
        val summary = approved?.summary
        val unrecorded = fingerprint != null && summary != null && !records.recordProduct(fingerprint, summary)
        if (approved == null || unrecorded) {
            importCoordinator.onParsed(task, EMPTY)
            return
        }
        val manual = task.kind == ImportTask.KIND_MANUAL
        // 只有用户自己点的粘贴先显示加载；自动识别有结果才出现
        val block = if (manual) conversationOf(task.pageInstanceId)?.begin() else null
        launchParse(task.requestId, Flight(task.pageInstanceId, approved, manual, block)) { importCoordinator.onParsed(task, EMPTY) }
    }

    private fun launchParse(
        key: String,
        flight: Flight,
        done: () -> Unit,
    ) {
        val approved = flight.approved
        val owner = CallOwnership(api.epochs()) { flight.live.get() }
        // 会员发起的 parse 固定发起这一刻的账号（03 §4.2）；游客为 null，匿名照发
        val account = sessionAccount()
        flight.owner = owner
        flight.session = unbuyable?.session()
        flights[key] = flight
        refreshBusy()
        parseCount += 1
        scope.launch {
            val outcome = parser.parse(approved.upload, owner, approved.title, approved.scene, expectedAccount = account)
            // 已经收尾（撤销、过期）的任务：迟到的结果只丢弃
            if (flights[key] !== flight) return@launch
            flight.outcome = outcome
            refreshBusy()
            done()
        }
    }

    /** 呈现端口（协调器已核对归属）：在发起页出识别半屏 1 次（G09）；在途期间被作废的、规则已收紧的只丢弃。 */
    private fun presentFlight(task: ImportTask) {
        takeFlight(task.requestId)?.let(::present)
    }

    /**
     * 取出在途识别 [key]：先按发布顺序应用期间记下的全部规则快照、再移出（代码复审 r1 S2-1）——移出之后的复核遍历不到它，
     * 「关闭后又开启」的中间快照会被漏掉。
     */
    private fun takeFlight(key: String): Flight? {
        applyRuleHistory()
        val flight = flights.remove(key) ?: return null
        refreshBusy()
        return flight
    }

    private fun present(flight: Flight) {
        val outcome = flight.outcome?.takeIf { presentable(flight, it) }
        val page = conversationOf(flight.origin)
        when {
            outcome == null -> {
                releaseBlock(flight)
            }

            page != null -> {
                presentInConversation(flight, outcome, page)
            }

            else -> {
                presentInSheet(flight, outcome)
            }
        }
    }

    // ---------------------------------------------------------------- 识别半屏（app-home §2「剪贴板识别」）

    private fun presentInSheet(
        flight: Flight,
        outcome: ParseOutcome,
    ) {
        val spot = flight.over
        val shown = (mutableResult.value as? ClipboardResult.CardList)?.takeIf { it.id == spot?.id }
        // 重试的那个结果已经关掉
        if (spot != null && shown == null) return
        val answered = read(outcome, flight.approved.sources, flight.session)
        // 整次重试说得清是哪一条了：没有发出去的那几条（平台的识别关过）也各占一行；几条又都没查成的仍只有一句，还能再试
        val traced = answered.orEmpty().any { it.first.card != null || it.first.hitRaw != null }
        val found = if (spot != null && spot.row == null && traced) answered?.plus(closedRows(shown?.approved)) else answered
        // 自动识别到的全是不支持的平台：不打扰；同一次里还有别的商品时照样各说一句，标题里的件数才对得上
        if (found.isNullOrEmpty() || (!flight.manual && found.all { it.second.unsupported })) return
        val sheet = sheetOf(flight.origin, found, flight.approved, copied = true, outcome.action?.traceId)
        val row = spot?.row
        publishResult(
            when {
                shown == null -> sheet

                // 整次重发：来历和能重发的那一份不变，这次都出了卡时件数按卡算
                row == null -> sheet.copy(count = countOf(found, shown.count), copied = shown.copied, approved = shown.approved)

                else -> shown.withRow(row, sheet)
            },
        )
    }

    /** 只换第 [row] 行，别的商品、件数都不动。 */
    private fun ClipboardResult.CardList.withRow(
        row: Int,
        fresh: ClipboardResult.CardList,
    ): ClipboardResult.CardList =
        copy(
            id = fresh.id,
            rows = rows.mapIndexed { index, old -> if (index == row) fresh.rows.first() else old },
            refused = refused - row + listOfNotNull(fresh.refused[0]?.let { row to it }),
        )

    /** 平台的识别关过、不再重发的那几条：每条说一句不支持。 */
    private fun closedRows(approved: ApprovedUpload?): List<Pair<ParseRow, LookupItem>> =
        approved?.closed().orEmpty().map { ParseRow(null, ParseResultAction.UNSUPPORTED, it.raw) to closedItem(it) }

    private fun closedItem(source: LookupSource?): LookupItem =
        localNotice(ParseResultAction.UNSUPPORTED, source?.prefill).copy(title = source?.title)

    private fun sheetOf(
        origin: String,
        found: List<Pair<ParseRow, LookupItem>>,
        approved: ApprovedUpload,
        copied: Boolean,
        traceId: String?,
    ) = ClipboardResult.CardList(
        origin,
        found.map { it.first },
        traceId,
        nextResultId(),
        found.map { it.second }.silent(),
        countOf(found, approved.count),
        copied,
        approved,
    )

    /** 标题里的件数：都出卡、或只认出一件商品时就是回来的条数（服务端把同一件合并成一条），否则是本机数出的 [local]。 */
    private fun countOf(
        found: List<Pair<ParseRow, LookupItem>>,
        local: Int,
    ): Int {
        val recognised = found.all { it.second.notice == null } || found.singleOrNull()?.first?.card != null
        return if (recognised) found.size else local
    }

    /** 不出卡的那几行。 */
    private fun List<LookupItem>.silent(): Map<Int, LookupItem> =
        withIndex().filter { it.value.notice != null }.associate { it.index to it.value }

    /** 不支持的链接或平台：自动识别时不打扰（BR-ID-16 细则「服务端开关」）。 */
    private val LookupItem.unsupported get() = notice?.textKey == UNSUPPORTED_KEY

    /** 没有发请求就有结论：半屏里只有一句（AI 助手页说在对话里）。 */
    private fun tell(
        origin: String,
        code: Int,
        prefill: String?,
        copied: Boolean = true,
    ) {
        if (conversationOf(origin) != null) {
            tellConversation(null, code, prefill)
            return
        }
        val item = localNotice(code, prefill?.take(SEARCH_Q_MAX))
        val rows = listOf(ParseRow(null, code, null))
        publishResult(ClipboardResult.CardList(origin, rows, null, nextResultId(), mapOf(0 to item), copied = copied))
    }

    /** 用户关掉半屏：看着的 [shown] 收起；又在识别的那一次一并作废，骨架和结果都不再弹出来。 */
    internal fun closeSheet(shown: ClipboardResult.CardList?) {
        if (shown != null && !current(shown)) return
        shown?.let(::consumeResult)
        dismissRecognizing()
    }

    /** 识别中用户关掉：这一次作废，回来的结果不再弹（已经用掉的这一轮自动识别不重来）。 */
    fun dismissRecognizing() {
        if (mutableRecognizing.value?.over != null) return
        flights.values
            .filter { conversationOf(it.origin) == null }
            .map { it.origin }
            .distinct()
            .forEach(::leavePage)
    }

    /**
     * 第 [index] 行的【重试】或查不到价格时的【稍后再试】：复用已批准的同一份候选与标题，不读此刻的剪贴板（R24）；几件里只重发这一件，别的不动。
     * 期间平台的识别关过的不再上传，这一行改说不支持。
     */
    @Suppress("ReturnCount") // 没有这个按钮、此刻不能点、规则收紧逐项短路
    fun retry(
        result: ClipboardResult.CardList,
        index: Int,
    ) {
        if (!canRetry(result, index) || !actionable(result) || !stillOnPage(result.origin)) return
        applyRuleHistory()
        val all = result.approved ?: return
        all.revoke(rules())
        // 整次没查成、说不清是哪一条时 [source] 为 null，整批再发；只有这一行、交的就是同一件（链接和口令一起）时也一起再发；
        // 否则只发这一行自己的那一条（[canRetry] 已保证说得清）。与逐条核对同一口径（[RebateLookup.retry]）
        val source = sourceOf(result.rows, index, all.sources)
        val again = all.again(source.takeUnless { result.rows.size == 1 && all.count == 1 })
        if (again == null) {
            val closed = ParseRow(null, ParseResultAction.UNSUPPORTED, result.rows[index].hitRaw)
            val rows = result.rows.mapIndexed { at, row -> if (at == index) closed else row }
            publishResult(result.copy(id = nextResultId(), rows = rows, refused = result.refused + (index to closedItem(source))))
            return
        }
        retrySerial += 1
        val key = RETRY_KEY_PREFIX + retrySerial
        val spot = RetrySpot(result.id, index.takeIf { result.rows.size > 1 })
        launchParse(key, Flight(result.origin, again, manual = true, over = spot)) { takeFlight(key)?.let(::present) }
    }

    /** 第 [index] 行有【重试】或【稍后再试】可点：说得清它是上传的哪一条，或者整次都没查成。 */
    @Suppress("ReturnCount") // 没有可重发的、说不清是哪一条、出了卡的逐项短路
    internal fun canRetry(
        result: ClipboardResult.CardList,
        index: Int,
    ): Boolean {
        val row = result.rows.getOrNull(index)
        val sources = result.approved?.sources
        if (row == null || sources == null) return false
        val whole = result.rows.size == 1 && row.card == null
        if (!whole && sourceOf(result.rows, index, sources) == null) return false
        val notice = silentRows(result)[index]?.notice ?: return row.card?.let(::priceUnknown) == true
        return notice.action == ParseNoticeAction.RETRY
    }

    /** 查不到价格的商品：不进详情，只能稍后再试（BR-PRICE-01）。 */
    private fun priceUnknown(card: JsonObject): Boolean = card.text("availability") == PRICE_UNAVAILABLE

    /** 不是在 AI 助手页发起的，或者还在发起时的那一段对话里、那一段也还能显示结果。 */
    private fun inItsConversation(flight: Flight): Boolean =
        conversationOf(flight.origin)?.let { it.accepts() && it.current() == flight.approved.conversation } != false

    @Suppress("ReturnCount") // 作废、本地拒绝、换了对话、规则逐项短路
    private fun presentable(
        flight: Flight,
        outcome: ParseOutcome,
    ): Boolean {
        if (!flight.live.get() || outcome.dropped || !inItsConversation(flight)) return false
        // 期间发布过的规则快照逐份复核（R2-05 / FU-CLIP §2.1 第 5 条）：在途候选已不被允许的结果不呈现
        applyRuleHistory()
        if (!flight.live.get() || flight.approved.candidates.any { !it.stillAllowed(rules()) }) return false
        return stillOnPage(flight.origin) && importCoordinator.inForeground
    }

    // ---------------------------------------------------------------- AI 助手页：结果显示在对话里（BR-ID-16、BR-AI-15 细则）

    private fun presentInConversation(
        flight: Flight,
        outcome: ParseOutcome,
        page: ClipboardConversation,
    ) {
        val approved = flight.approved
        val found = read(outcome, approved.sources, flight.session)
        if (found == null) {
            releaseBlock(flight)
            return
        }
        val shown = found.map { it.second }.filter { flight.manual || !it.unsupported }
        if (shown.isEmpty()) return
        val block = flight.block
        flight.block = null
        showInConversation(page, block, shown, approved.count, flight.manual, approved)
    }

    /**
     * 一次识别的每一条和它说什么；整次没查成时只有一条。每一行的 hitRaw 换成它对应的那条上传，说不清的为 null（[ClipboardResult.CardList.rows]）。
     * 行内或整次的 10405 进已有的强更分流（APP-07 共性第 20 条），为 null；42901 启动共享禁用期。
     * [session]：发请求那一刻的登录（[rememberUnbuyable]）。
     */
    private fun read(
        outcome: ParseOutcome,
        sources: List<LookupSource>,
        session: Any?,
    ): List<Pair<ParseRow, LookupItem>>? {
        val action = outcome.action
        val rows = action?.let(::cardsOf).orEmpty()
        val codes = rows.mapNotNull { it.errorCode } + listOfNotNull(action?.errorCode)
        if (ParseResultAction.FORCE_UPDATE_CODE in codes) {
            onForceUpdate()
            return null
        }
        if (ParseResultAction.RATE_LIMITED in codes) block(action?.disableMs ?: DEFAULT_BLOCK_MS)
        // 没有一条条的结果：整次没查成，或只有一条的错误码
        val listed = rows.ifEmpty { listOf(ParseRow(null, action?.errorCode ?: GENERIC_ERROR, action?.hitRaw)) }
        val coded = listed.map { it.copy(errorCode = codeOf(it.card, it.errorCode)) }
        val items = itemsOf(coded, sources, outcome.failure, action?.traceId)
        rememberUnbuyable(items, session)
        return coded.mapIndexed { at, row -> row.copy(hitRaw = sourceOf(coded, at, sources)?.raw) }.zip(items)
    }

    /** 没有发请求就有结论：对话里只出一句。 */
    private fun tellConversation(
        block: Long?,
        code: Int,
        prefill: String?,
        count: Int = 1,
    ) {
        val item = localNotice(code, prefill?.take(SEARCH_Q_MAX))
        conversation?.let { showInConversation(it, block, listOf(item), count, manual = true, null) }
    }

    /** [block] 为 null 时先占一块（自动识别、没有发请求的结论没有加载这一步）。 */
    @Suppress("LongParameterList") // 一次结果的内容与来历逐项
    private fun showInConversation(
        page: ClipboardConversation,
        block: Long?,
        items: List<LookupItem>,
        count: Int,
        manual: Boolean,
        approved: ApprovedUpload?,
    ) {
        val id = block ?: page.begin() ?: return
        val shown =
            items.map { item ->
                val viewable = item.card != null && item.notice == null && canViewProduct(item.card)
                ConversationItem(item, if (viewable) ::viewInConversation else null) { runNotice(item, id, approved) }
            }
        page.show(id, ConversationResult(shown, count, manual))
    }

    /** 点对话里的卡看详情：点的这一刻平台仍开着、商品仍可看才打开。 */
    private fun viewInConversation(card: JsonObject) {
        if (stillOnPage(AGENT_ORIGIN) && canViewProduct(card)) openDetail(card)
    }

    private fun runNotice(
        item: LookupItem,
        block: Long,
        approved: ApprovedUpload?,
    ) {
        if (!stillOnPage(AGENT_ORIGIN)) return
        when (item.notice?.action) {
            ParseNoticeAction.SEARCH_BY_NAME -> {
                if (item.unbuyable) openByName(item) else searchByName(AGENT_ORIGIN, item.prefill)
            }

            ParseNoticeAction.SEARCH_SIMILAR -> {
                openSimilar(item)
            }

            ParseNoticeAction.RETRY -> {
                if (approved != null) retryInConversation(block, approved)
            }

            null -> {
                Unit
            }
        }
    }

    /**
     * 对话里的【重试】：复用已批准的同一份候选与标题，不读此刻的剪贴板（R24）。规则期间收紧、平台已关掉识别的不再上传，按不支持说。
     */
    @Suppress("ReturnCount") // 限流与在途、页面、规则逐项短路
    private fun retryInConversation(
        block: Long,
        approved: ApprovedUpload,
    ) {
        val page = conversation ?: return
        if (!pasteAllowed() || !importCoordinator.inForeground || !page.accepts()) return
        applyRuleHistory()
        if (!page.resume(block)) return
        if (approved.candidates.any { !it.stillAllowed(rules()) }) {
            // 只说一句：查的只有一件时才带它的名字
            val only = approved.sources.distinct().singleOrNull()
            tellConversation(block, ParseResultAction.UNSUPPORTED, only?.prefill, approved.count)
            return
        }
        retrySerial += 1
        val key = RETRY_KEY_PREFIX + retrySerial
        launchParse(key, Flight(AGENT_ORIGIN, approved, manual = true, block)) { takeFlight(key)?.let(::present) }
    }

    /** 发起页 [origin] 仍是当前页、仍已同意隐私、没有敏感浮层。 */
    private fun stillOnPage(origin: String): Boolean = origin == currentOrigin() && privacy() == PrivacyState.CONSENTED && overlayClear()

    /** 收尾端口：释放这一任务的已批准上传、在途 parse 与填入回调（撤销、过期时取消传输）。 */
    private fun finishTask(
        task: ImportTask,
        terminalRaw: String,
    ) {
        approvals.remove(task.requestId)
        flights.remove(task.requestId)?.let(::drop)
        refreshBusy()
        if (task.purpose == ImportTask.PURPOSE_FILL_INPUT && terminalRaw != ImportTask.TERMINAL_SUCCESS) {
            val fill = fillCallbacks.remove(task.pageInstanceId)
            // 读不到（空、不可用）按「未识别到邀请码」交回；撤销、过期不填
            if (terminalRaw == ImportTask.TERMINAL_UNAVAILABLE && task.pageInstanceId == currentOrigin()) fill?.invoke(null)
        }
        // 剪贴板是空的或读不出：和认不出说同一句（BR-ID-16 细则 ①）
        val unread = task.purpose == ImportTask.PURPOSE_PRODUCT_LOOKUP && terminalRaw == ImportTask.TERMINAL_UNAVAILABLE
        if (unread && stillOnPage(task.pageInstanceId)) tell(task.pageInstanceId, ParseResultAction.UNRECOGNIZED, null)
    }

    // ---------------------------------------------------------------- 提示条（邀请、系统分享）

    /** 网络线程的提示条归属核对：只读主线程发布的快照（A-R2-04）；会话、隐私 / 环境世代本身线程安全。主线程上等待之后另用 [valid] 全量复核。 */
    private fun validInBackground(t: Ticket): Boolean {
        val snap = published.get()
        return snap.ticket == t.id &&
            snap.foreground &&
            snap.round == t.round &&
            snap.home == t.homeGen &&
            snap.screen == t.screen &&
            snap.overlayClear &&
            sessionEpoch() == t.session &&
            api.epochs() == t.epochs
    }

    private fun valid(t: Ticket): Boolean =
        ticket?.id == t.id &&
            importCoordinator.inForeground &&
            currentEpoch() == t.round &&
            homeGen == t.homeGen &&
            screenGen == t.screen &&
            homeRoot() &&
            overlayClear() &&
            privacy() == PrivacyState.CONSENTED &&
            sessionEpoch() == t.session &&
            api.epochs() == t.epochs

    /**
     * 提示条的按钮：系统分享 → 这时才上传分享里抽出的片段（G19）；邀请（游客）→ 记为待绑定码，不打开登录页、不发请求（APP-17c）。[id] 是渲染时这条提示的编号（APP-07 共性
     * 第 18 条）：已不是当前提示（被新提示替换）的旧回调直接返回，不执行新提示；缺省（null）只给测试直接调用。
     */
    @Suppress("ReturnCount") // 归属失效、限流、邀请、没有片段逐项短路
    fun onPromptAction(id: Long? = null) {
        // 先逐份应用还没处理的规则快照（R2-05：期间曾收紧过的候选在这里作废，不看合并后的最新状态）
        applyRuleHistory()
        val t = ticket ?: return
        if (id != null && id != t.id) return
        if (!valid(t)) {
            clearPrompt()
            return
        }
        // 共享限流与共享 busy 在所有分支（邀请、分享）之前（FU-CLIP R1-03）：已有商品 parse 在途时，重组前到达的确认点击、排队的旧回调都不执行
        if (gate.active || mutableBusy.value) return
        if (t.kind == ClipboardClassifier.KIND_INVITE) {
            confirmInvite(t)
            return
        }
        val upload = t.upload ?: return
        val busy = takeShareBusy()
        mutablePrompt.value = mutablePrompt.value?.copy(busy = true)
        publish()
        val owner = CallOwnership(api.epochs()) { validInBackground(t) }
        // 会员点击时固定账号（03 §4.2）；游客为 null
        val account = sessionAccount()
        val session = unbuyable?.session()
        owners += owner
        parseCount += 1
        scope.launch {
            val outcome =
                try {
                    parser.parse(upload, owner, t.title, t.scene, expectedAccount = account)
                } finally {
                    releaseShareBusy(busy)
                }
            owners -= owner
            // 等待之后复核：已进后台、离开首页、撤回同意、换账号、换环境的迟到响应只丢弃
            if (!valid(t)) return@launch
            if (outcome.dropped) {
                // 本地拒绝等（提示条仍有效）：按钮恢复可点，不出卡、不提示
                mutablePrompt.value = mutablePrompt.value?.copy(busy = false)
                return@launch
            }
            val origin = currentOrigin()
            clearPrompt()
            presentShared(t, upload, outcome, session, origin)
        }
    }

    /** 系统分享的结果：单件仍以种子打开详情（G19 不改分享流程），买不了的由详情页说同一句；其余出在识别半屏里。 */
    private fun presentShared(
        t: Ticket,
        upload: String,
        outcome: ParseOutcome,
        session: Any?,
        origin: String,
    ) {
        // 每件各记各的链接；整段文字里的那个商品名只有一件时才知道是谁的
        val name = t.title.takeIf { t.candidates.size == 1 }
        val sources = t.candidates.map { LookupSource(it.raw, it.platform, name, name) }
        val found = read(outcome, sources, session) ?: return
        val card = outcome.action?.takeIf { it.actionRaw == ParseResultAction.OPEN_DETAIL }?.card
        if (card != null && openDetail(card)) return
        val approved = ApprovedUpload(upload, t.title, t.candidates, t.rulesRev, sources = sources, scene = t.scene)
        publishResult(sheetOf(origin, found, approved, copied = false, outcome.action?.traceId))
    }

    private fun confirmInvite(t: Ticket) {
        val code = t.inviteCode ?: return
        val session = if (guest()) InviteConfirmAction.SESSION_GUEST else InviteConfirmAction.SESSION_PHONE
        val decision = InviteConfirmAction.decide(session, me = null)
        clearPrompt()
        // APP-17c（G19、AC-S1-63 ①）：游客只记待绑定码，留在当前页；登录页以小字行显示，短信登录提交时带上。共享判定值 prefill_login 不改
        if (decision.actionRaw == InviteConfirmAction.PREFILL_LOGIN) saveInvite(code, currentOrigin())
        // TODO(N-30) G01：已登录用户的补填绑定等契约补 POST /v1/me/inviter 与 InviteBackfill 路由
    }

    /** 提示条的【关闭】：放弃，同一内容 24 小时内不再提示（出提示条时已记录）。[id] 不是当前提示时不动（旧关闭回调不清掉新提示，共性第 18 条）。 */
    fun onPromptClose(id: Long? = null) {
        if (id != null && ticket?.id != id) return
        clearPrompt()
    }

    // ---------------------------------------------------------------- 用户主动粘贴

    /**
     * 用户点商品粘贴入口（[entry]：首页卡与开关关闭时首页的自绘按钮 home、SearchTyping 与 AI 助手页的「粘贴查返利」search_typing，
     * 都是 product_lookup，G25）。
     * 已同意隐私、不在 42901 禁用期、本页没有商品 parse 在途、没有敏感浮层时受理。读取、提取、上传、出卡经协调器的
     * 手动任务（R19：不查开关与轮次、不读写去重、不做自写排除），结果绑定发起页。
     */
    @Suppress("UnusedParameter") // 两个商品入口同一个目的（G25）；保留入口参数供诊断与旧调用方
    fun paste(entry: String) {
        if (!pasteAllowed()) return
        importCoordinator.onPasteTap(ImportTask.PURPOSE_PRODUCT_LOOKUP)
    }

    /**
     * 手动粘贴的邀请确认条点确认（游客）：发起页仍是当前页才记为待绑定码（APP-17c，G19：不打开登录页）；不发请求。执行层先核对共享限流与「该结果仍是当前结果」
     * （APP-07 共性第 16 条，F-AND-22）。
     */
    fun confirmManualInvite(result: ClipboardResult.InviteConfirm) {
        if (!actionable(result)) return
        consumeResult(result)
        if (result.origin != currentOrigin() || privacy() != PrivacyState.CONSENTED || !overlayClear()) return
        val session = if (guest()) InviteConfirmAction.SESSION_GUEST else InviteConfirmAction.SESSION_PHONE
        val decision = InviteConfirmAction.decide(session, me = null)
        if (decision.actionRaw == InviteConfirmAction.PREFILL_LOGIN) saveInvite(result.code, result.origin)
    }

    /** 游客记下待绑定码，只说记下了，不说已绑定（BR-INV-04）。 */
    private fun saveInvite(
        code: String,
        origin: String,
    ) {
        pendingInvite.set(code)
        val said = ClipboardDraftTexts.format(INVITE_SAVED_KEY, mapOf("invite_code" to code))
        publishResult(ClipboardResult.Notice(origin, said, nextResultId(), done = true))
    }

    private fun guest(): Boolean = routing.session.value == SessionState.GUEST

    /** 粘贴入口此刻能用：已同意、不在 42901 禁用期、本页没有商品 parse 在途（共享 busy）、没有敏感浮层。 */
    private fun pasteAllowed(): Boolean = privacy() == PrivacyState.CONSENTED && !gate.active && !mutableBusy.value && overlayClear()

    /**
     * 邀请码框【粘贴】（fill_input，R20）：只抽码，不上传；抽不到返回 null（页面轻提示「未识别到邀请码」，不清空已有输入）。42901 禁用期内执行层
     * 也拦（不读剪贴板，A-R1-06）。传了 [onFilled]：经协调器的手动任务读一次，抽码交给它一次、返回 null（发起页离开则不填）；没传：立即读一次并返回码。
     * 基本模式不读。
     */
    @Suppress("ReturnCount") // 未同意 / 限流、经协调器、立即读三个出口
    fun pasteInviteCode(onFilled: ((String?) -> Unit)? = null): String? {
        if (privacy() != PrivacyState.CONSENTED || gate.active) return null
        if (onFilled != null) {
            fillCallbacks[currentOrigin()] = onFilled
            importCoordinator.onPasteTap(ImportTask.PURPOSE_FILL_INPUT)
            return null
        }
        val read = adapter.read()
        val text = read.text.takeIf { read.kindRaw == ImportReadResult.KIND_TEXT }
        return ManualPasteAction.decide(ManualPasteAction.ENTRY_LOGIN_INVITE, text, rules()).code
    }

    /** 仅在分享选品页用户点按时填入文本。识别、生成都需要用户另行确认。 */
    internal fun pasteForShare(): String? = if (currentRoute() == "ShareHub") pasteIntoField() else null

    /** 填写邀请码页的【粘贴】（BR-ID-16：只在用户点击时读）。 */
    internal fun pasteForInvite(): String? = if (currentRoute() == "InviteBackfill") pasteIntoField() else null

    /** 只响应查询页的粘贴按钮。填入后由用户另行确认查询。 */
    internal fun pasteForRebate(): String? =
        if (homeRoot() && rebateLookup.page == RebatePage.LOOKUP && !rebateLookup.loading) pasteIntoField() else null

    private fun pasteIntoField(): String? {
        if (!pasteAllowed()) return null
        return (system.read() as? ClipRead.Text)?.value?.takeIf(String::isNotBlank)
    }

    // ---------------------------------------------------------------- 桥 clipboard.read（FU-CLIP C4）

    /**
     * H5 经桥 clipboard.read（L2：白名单来源、主框架、已登录、1 秒内手势由 BridgeHost 先判）：读之前再核对隐私已同意当前版本（K12：不满足不读、
     * 回 ""）；读到的原文只在这一次调用里做候选拼接（白名单链接 / 口令最多 3 个 + 最小化标题），抽不到回 ""；邀请内容、非白名单链接与其余文字
     * 都不回；不套自写排除与 24 小时去重（K13）。原文不进日志与桥事件。TODO(FU-AND-0725) bridge_read 目的与 90004 / 90500 错误码。
     */
    fun bridgeRead(): String =
        ClipboardBridgeRead.respond(
            consentRaw = consentRaw(),
            read = { (system.read() as? ClipRead.Text)?.value },
            rules = rules(),
            shareDomains = shareDomains(),
        )

    // ---------------------------------------------------------------- 规则表变化（FU-CLIP §2.1 第 5 条）

    /**
     * 配置快照换了：已显示但未点击的提示条、暂存的分享、在途的识别 parse，若候选已不被允许就同步作废。先逐份应用期间发布过的每一份规则快照
     * （[applyRuleHistory]），再按此刻的规则复核。
     */
    fun onRulesChanged() {
        applyRuleHistory()
        dropDisallowed(rules(), Long.MAX_VALUE)
    }

    /** 规则修订号（R2-05）：[watchRules] 每记下一份发布的配置快照加 1。提示条、暂存分享与识别任务记下取定候选之前的修订号。 */
    private val rulesRevision = AtomicLong()

    /** 后台停用本端自动读取的次数：在发布线程上同步加，自动识别拿它核对出发之后有没有停用过。 */
    private val autoReadStops = AtomicLong()

    /** 发布过的一份配置快照：修订号、当时的规则；停用了本端自动读取的那一份带第几次停用，其余为 null。 */
    private class RuleSnapshot(
        val revision: Long,
        val rules: ClipboardRules,
        val autoReadStop: Long?,
    )

    /** 已发布、还没在主线程应用的快照，按发布顺序；逐份应用，不合并（R2-05）。 */
    private val ruleHistory = ConcurrentLinkedQueue<RuleSnapshot>()

    private val watchedStores: MutableSet<ConfigStore> = Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap()))

    /**
     * 规则收紧的通知链（FU-AND-0714 第 2 轮评审 R2-05）：不依赖可合并的 [ConfigStore.snapshots]（界面线程来不及收时「关 → 开」只剩「开」）。
     * 在 ConfigStore 发布每一份快照的同一处（[ConfigStore.onEachSnapshot]，发布线程、发布顺序）同步记下那一刻的规则与修订号，再切到主线程逐份应用；
     * 主线程上任何按规则放行的入口（出分享提示条、处理暂存分享、点提示条、取定识别候选、呈现识别结果）也先逐份应用。同一个 store 只接一次。
     */
    internal fun watchRules(store: ConfigStore) {
        if (!watchedStores.add(store)) return
        store.onEachSnapshot { snapshot ->
            val stop = if (ImportGates.autoReadEnabled(snapshot.data)) null else autoReadStops.incrementAndGet()
            ruleHistory.add(RuleSnapshot(rulesRevision.incrementAndGet(), rulesOf(snapshot.data), stop))
            scope.launch { applyRuleHistory() }
        }
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            store.snapshots.collect { mutableAutoReadAllowed.value = ImportGates.autoReadEnabled(it.data) }
        }
    }

    /**
     * 主线程：按发布顺序逐份应用还没处理的规则快照——每一份只作废它发布之前就已取定候选（修订号更小）且在它之下不被允许的东西。
     * 停用自动读取的那一份撤掉在它之前出发的自动任务，之后又恢复也不续上；手动任务与用户的开关不动。
     */
    internal fun applyRuleHistory() {
        while (true) {
            val snapshot = ruleHistory.poll() ?: return
            snapshot.autoReadStop?.let(importCoordinator::onAutoReadStopped)
            dropDisallowed(snapshot.rules, snapshot.revision)
        }
    }

    /** 候选在 [rules] 下已不被允许、且是在修订号 [revision] 之前取定的提示条（无在途 parse）、暂存分享、在途识别与可重试结果：同步作废。 */
    private fun dropDisallowed(
        rules: ClipboardRules,
        revision: Long,
    ) {
        rebateLookup.rulesChanged(rules)
        linkChecks.values.forEach { it.rulesChanged(rules) }

        fun stale(candidates: List<ClipboardCandidate>) = candidates.any { !it.stillAllowed(rules) }
        if (ticket?.let { it.rulesRev < revision && it.busyFree() && stale(it.candidates) } == true) clearPrompt()
        if (pendingShare?.let { it.rulesRev < revision && stale(it.decision.candidates) } == true) pendingShare = null
        if (awaitingShare?.let { it.rulesRev < revision && stale(it.decision.candidates) } == true) awaitingShare = null
        dropDisallowedImports(rules, revision, ::stale)
    }

    /** 在途识别、已批准未发出的上传、可重试结果：在修订号 [revision] 之前取定且已不被允许的作废。 */
    private fun dropDisallowedImports(
        rules: ClipboardRules,
        revision: Long,
        stale: (List<ClipboardCandidate>) -> Boolean,
    ) {
        fun disallowed(approved: ApprovedUpload) = approved.rulesRev < revision && stale(approved.candidates)
        flights.values.filter { disallowed(it.approved) }.forEach(::drop)
        approvals.values.removeAll(::disallowed)
        // 正显示着的、等着从别的页面返回的识别半屏：里面被关掉的那几条不再重发
        (asides.map { it.result } + mutableResult.value)
            .mapNotNull { (it as? ClipboardResult.CardList)?.approved }
            .filter(::disallowed)
            .forEach { it.revoke(rules) }
        refreshBusy()
    }

    /** 提示条没有在途 parse（在途的不追回）。 */
    private fun Ticket.busyFree(): Boolean = mutablePrompt.value?.let { it.id != id || !it.busy } ?: true

    // ---------------------------------------------------------------- 系统分享导入（FU-CLIP C6）

    /**
     * 收到的一次分享（不含原文）：[serial] 递增接收编号；身份在到达时一次取定（隐私 / 环境世代 [epochs]、登录世代 [session]、前台轮次 [round]
     * 与此刻是否在前台 [foreground]，共性第 1、2 条）；之后只拿它们与当前状态比较。
     */
    @Suppress("LongParameterList") // 到达时一次取定的身份逐项
    private class PendingShare(
        val serial: Long,
        val decision: ShareImportDecision,
        val epochs: CallEpochs,
        val session: Long,
        val round: Long,
        val foreground: Boolean,
        /**
         * 到达时的页面票据（[pageGen]，R1-02）：外壳已就绪时取定，之后页面每变一次（入站路由、待办恢复、切 Tab、敏感浮层）都同步作废这次分享；
         * 外壳还没就绪（冷启动、进程恢复）时为 null——此时还没有可确定的页面实例，恢复过程中的 Tab / 回退栈同步不算页面变化（R1-01）。
         */
        val page: Long?,
        /** 取定 [decision] 的候选之前的规则修订号（R2-05）。 */
        val rulesRev: Long,
    )

    private var shareSerial = 0L

    /** 已收到、还没处理（等前台与外壳就绪）的分享。 */
    private var pendingShare: PendingShare? = null

    /** 已经经 Router 回首页、等到达首页 Tab 根页再出条的分享。 */
    private var awaitingShare: PendingShare? = null

    /** 外壳已同步过当前的 Tab 与基本模式（[onShell]）、回退栈（[onBackStack]）；外壳重新进入组合时清零（[onShellAttached]）。 */
    private var tabSynced = false
    private var stackSynced = false

    /**
     * 页面世代（系统分享用，R1-02）：当前前台界面每变一次（[screenChanged] 判定为移动）、敏感浮层每出现一次加 1。不随作废出口（进后台、会话恢复
     * 通知等）变化，所以只反映「页面换了」。
     */
    private var pageGen = 0L

    /** 正在执行本次分享主动回首页的受控交接（[processShare] 里 Router 打开首页的同步调用期间）。 */
    private var shareHandoff = false

    /** 外壳就绪：Tab、基本模式与回退栈都已按恢复后的状态同步，且 NavHost 接着 Router（R1-01：确认导航器已接好）。 */
    private fun shellReady(): Boolean = tabSynced && stackSynced && routing.navigatorAttached

    /** 用户刚从别的 App 分享过来（暂存、正回首页或分享提示条显示中）：这一轮前台不读剪贴板（AS04、G19）。 */
    private fun shareInRound(): Boolean = pendingShare != null || awaitingShare != null || ticket?.scene == ShareImportAction.SCENE_SHARE

    /**
     * 页面换了（同步出口）：暂存的分享若已有页面票据就作废（R1-02）；正回首页的分享只在本次受控交接的导航中、或这次变化正好到达首页 Tab 根页
     * （交接的回退栈通知稍后才到）时保留，其余一律作废，不给失效的分享重新绑定当前页面。
     */
    private fun pageMoved(nowHome: Boolean) {
        pageGen += 1
        if (pendingShare?.page != null) pendingShare = null
        if (awaitingShare != null && !shareHandoff && !nowHome) awaitingShare = null
    }

    /**
     * 系统分享到达（专用接收 Activity 的 onCreate 当场调，FU-CLIP §2.5）：[text] 是 EXTRA_TEXT，当场抽候选后即丢弃，不保存、不进日志。
     * 到达这一刻就过闸门（隐私、首启弹窗、敏感页与敏感浮层、parse 在途，K18、K19、K22）并固定身份与递增接收编号（共性第 1 条）；
     * 每次到达都替代之前未处理的分享（HS15 同口径）。返回是否留下待处理的分享（测试与诊断用；不含内容）。
     */
    fun receiveShare(
        mime: String?,
        text: String?,
    ): Boolean {
        shareSerial += 1
        pendingShare = null
        awaitingShare = null
        applyRuleHistory()
        val rulesRev = rulesRevision.get()
        val decision = ShareImportAction.decideWith(shareState(), ShareImportAction.payload(mime, text, rules(), shareDomains()))
        if (decision.actionRaw !in HANDLED_SHARES) return false
        val page = if (shellReady()) pageGen else null
        val foreground = importCoordinator.inForeground
        pendingShare = PendingShare(shareSerial, decision, api.epochs(), sessionEpoch(), currentEpoch(), foreground, page, rulesRev)
        processShare()
        return true
    }

    /** 分享接收 Activity 拉起 MainActivity 之后（onNewIntent）：已在前台时立即处理暂存的分享。 */
    fun onShareDelivered() = processShare()

    /** 是否有还没处理完的分享（测试与诊断用；不含内容）。 */
    val sharePending: Boolean get() = pendingShare != null || awaitingShare != null

    private fun shareState(): JsonObject =
        buildJsonObject {
            put("consent", consentRaw())
            put("route", if (homeOnTop) tab else topRoute)
            put("overlay", currentOverlay())
            put("parseInFlight", mutableBusy.value)
        }

    /** 分享到达时取定的归属仍成立：隐私仍已同意、隐私 / 环境世代与登录世代都没变（真实撤回、切环境、换号立即作废，共性第 7 条）。 */
    private fun shareOwned(p: PendingShare): Boolean =
        privacy() == PrivacyState.CONSENTED && api.epochs() == p.epochs && sessionEpoch() == p.session

    /**
     * 处理暂存的分享：前台与外壳都就绪后才处理（冷启动等环境、首屏与前台，共性第 7 条）；只消费正好这一轮前台（到达时在前台）或紧接着的下一次
     * 回前台（到达时在后台、冷启动）的交接（共性第 2 条）；这一轮随之跳过自动读剪贴板（G19，协调器 markSkipped）；再过一次闸门，经 Router 回到
     * 首页 Tab 根页，到达后出条。
     */
    @Suppress("ReturnCount") // 未就绪、归属失效、闸门逐项短路
    private fun processShare() {
        applyRuleHistory()
        val p = pendingShare ?: return
        if (!importCoordinator.inForeground || !shellReady()) return
        pendingShare = null
        if (!shareStillCurrent(p)) return
        importCoordinator.markSkipped(currentEpoch())
        // 等待之后复核：此刻停在敏感页 / 敏感浮层、parse 在途 → 丢弃，不跳走（K19、K22）
        if (ClipboardSensitive.sensitive(if (homeOnTop) tab else topRoute, currentOverlay()) || mutableBusy.value) return
        awaitingShare = p
        if (!homeRoot()) handOffHome(p)
        presentShare()
    }

    /**
     * 暂存的分享仍属于这次交接：正好这一轮前台（到达时在前台）或紧接着的下一次回前台（到达时在后台、冷启动），归属未变，且到达后页面没换过
     * （页面票据，R1-02；页面变化的同步出口已作废，这里再核对一次）。
     */
    private fun shareStillCurrent(p: PendingShare): Boolean {
        val expectedRound = if (p.foreground) p.round else p.round + 1
        val samePage = p.page == null || p.page == pageGen
        return currentEpoch() == expectedRound && shareOwned(p) && samePage
    }

    /** 本次分享主动回首页的受控交接（R1-02）：只有这次导航引起的页面变化不作废它。 */
    private fun handOffHome(p: PendingShare) {
        shareHandoff = true
        try {
            open(RouteNames.HOME, JsonObject(emptyMap()))
        } finally {
            shareHandoff = false
        }
        // 没有切到首页 Tab（Router 拦下、导航器不在）：不留着等以后碰巧回到首页再出旧分享
        if (awaitingShare === p && tab != RouteNames.HOME) awaitingShare = null
    }

    /** 回到首页 Tab 根页之后出分享提示条或本地 30132（身份按此刻一次取定，之后只比较，共性第 7 条、APP-09 第 65 条）。 */
    @Suppress("ReturnCount") // 未到首页、归属失效、规则失效逐项短路
    private fun presentShare() {
        // 发布前复核也要看到期间曾经的收紧（R2-05）：先逐份应用还没处理的规则快照，再按此刻的规则复核
        applyRuleHistory()
        val p = awaitingShare ?: return
        if (!homeRoot() || !importCoordinator.inForeground) return
        awaitingShare = null
        if (!shareOwned(p) || !overlayClear() || mutableBusy.value) return
        val decision = p.decision
        // 发布前按此刻的规则再校验全部候选（FU-CLIP 共性第 9 条）：配置收紧后已不被允许 → 丢弃（不改用当前身份重新判定）
        val rules = rules()
        if (decision.candidates.any { !it.stillAllowed(rules) }) return
        when (decision.actionRaw) {
            ShareImportAction.PROMPT -> {
                // 新分享替换未点击的提示条（邀请或分享，K22）与首页的结果提示；不记提示历史、不查自写（K21）
                clearResult()
                counter += 1
                val next =
                    Ticket(
                        counter,
                        currentEpoch(),
                        homeGen,
                        screenGen,
                        sessionEpoch(),
                        api.epochs(),
                        ClipboardClassifier.KIND_PRODUCT,
                        decision.uploadText,
                        null,
                        decision.prefill,
                        decision.candidates,
                        ShareImportAction.SCENE_SHARE,
                        rulesRev = p.rulesRev,
                    )
                ticket = next
                mutablePrompt.value =
                    ClipboardPrompt(next.id, ClipboardClassifier.KIND_PRODUCT, display = decision.display, share = true)
                publish()
            }

            ShareImportAction.SEARCH_PREFILL -> {
                // 非商品：本地 30132 同款提示，预填只取最小化后的「」标题（没有就留空，不拿原文首行），不上传
                clearPrompt()
                tell(currentOrigin(), ParseResultAction.UNRECOGNIZED, decision.prefill, copied = false)
            }

            else -> {
                Unit
            }
        }
    }

    // ---------------------------------------------------------------- 结果

    private var serial = 0L

    /**
     * 搜索框提交的 parse 动作 → 结果：单卡以种子打开详情，打不开时与多条一样出识别半屏；30132 与轻提示留在搜索页。[session]：发请求那一刻的
     * 登录（[rememberUnbuyable]）。
     */
    @Suppress("CyclomaticComplexMethod") // parse 动作逐项
    private fun act(
        action: ParseAction,
        origin: String,
        sources: List<LookupSource>,
        session: Any?,
    ) {
        dropAsideResult()
        when (action.actionRaw) {
            ParseResultAction.OPEN_DETAIL, ParseResultAction.CARD_LIST -> {
                val found = read(ParseOutcome(action), sources, session) ?: return
                val card = action.card
                if (card != null && openDetail(card)) return
                val refused = found.map { it.second }.silent()
                publishResult(ClipboardResult.CardList(origin, found.map { it.first }, action.traceId, nextResultId(), refused))
            }

            ParseResultAction.SEARCH_PREFILL -> {
                val said = ClipboardDraftTexts.text(UNRECOGNIZED_KEY)
                publishResult(ClipboardResult.Unrecognized(origin, said, action.prefill, nextResultId()))
            }

            ParseResultAction.RETRY_AFTER -> {
                block(action.disableMs ?: DEFAULT_BLOCK_MS)
                notice(origin, action.textKey, null)
            }

            ParseResultAction.NOTICE, ParseResultAction.ERROR -> {
                notice(origin, action.textKey, action.traceId.takeIf { action.showTrace6 != false })
            }

            // 单条结果 error_code=10405（外层成功，网络层看到的是成功外壳）：主动进入已有的强更分流（APP-07 共性第 20 条）；整体 10405
            // 网络层已分流，这里再调一次也只是同一个结论
            ParseResultAction.FORCE_UPDATE -> {
                onForceUpdate()
            }

            else -> {
                Unit
            }
        }
    }

    /** 出了卡的每一条，或多条时的每一条；整次只有一个错误码时为空。 */
    private fun cardsOf(action: ParseAction): List<ParseRow> = action.card?.let { listOf(ParseRow(it, null, action.hitRaw)) } ?: action.rows

    private fun rowsOf(action: ParseAction): List<ParseRow> =
        cardsOf(action).ifEmpty { listOfNotNull(action.errorCode?.let { ParseRow(null, it, action.hitRaw) }) }

    /** 每一条结果说什么（[sourceOf] 是它的链接与商品名）。 */
    private fun itemsOf(
        rows: List<ParseRow>,
        sources: List<LookupSource>,
        failure: ParseFailure? = null,
        traceId: String? = null,
    ): List<LookupItem> =
        rows.mapIndexed { i, row ->
            lookupItem(row.card, row.errorCode, sourceOf(rows, i, sources), failure = failure, traceId = traceId)
        }

    /**
     * 第 [index] 行是哪一条：带了原链接的先按链接对；只查了一件、也只回一条的就是它；条数对得上时按顺序，但那一条已经有了自己的一行就不算；
     * 其余（同款合并过、又对不上链接）不猜。
     */
    private fun sourceOf(
        rows: List<ParseRow>,
        index: Int,
        sources: List<LookupSource>,
    ): LookupSource? =
        sources.firstOrNull { it.raw == rows[index].hitRaw }
            ?: sources.distinct().singleOrNull().takeIf { rows.size == 1 || rows[index].hitRaw == null }
            ?: sources.getOrNull(index).takeIf { one -> sources.size == rows.size && rows.none { it.hitRaw == one?.raw } }

    private fun notice(
        origin: String,
        key: String?,
        traceId: String?,
    ) {
        val text = textOrGeneric(key ?: GENERIC_ERROR_KEY)
        publishResult(ClipboardResult.Notice(origin, ResultSignals.withTrace6(text, traceId), nextResultId()))
    }

    /** 发布新结果：替换之前的结果（含留着等返回的那一份）。 */
    private fun publishResult(next: ClipboardResult) {
        dropAsideResult()
        mutableResult.value = next
    }

    private fun clearResult() {
        mutableResult.value = null
    }

    /** 每次发布结果的新编号（APP-07 共性第 26 条）。 */
    private fun nextResultId(): Long {
        serial += 1
        return serial
    }

    /** 结果提示被关掉或显示完：只消费渲染时的那一条（按编号认，APP-07 共性第 18、26 条：旧关闭回调不清掉内容相同的新结果）。 */
    fun consumeResult(result: ClipboardResult) {
        if (!current(result)) return
        clearResult()
        // 正在它上面重试的也不用等了
        flights.values.filter { it.over?.id == result.id }.forEach(::drop)
        refreshBusy()
    }

    /** [result] 仍是当前结果（渲染时绑定的那一条，按发布编号核对；旧回调不读最新状态去执行，APP-07 共性第 16、18、26 条）。 */
    private fun current(result: ClipboardResult): Boolean = mutableResult.value?.id == result.id

    /**
     * 结果按钮（打开卡片、用商品名搜索、邀请确认、重试）在执行层的统一核对（APP-07 共性第 16 条，F1-04）：共享限流（42901 禁用期）中不执行，
     * 且必须仍是当前结果（F1-05）。界面同步置灰（[blocked]）。
     */
    private fun actionable(result: ClipboardResult): Boolean = !gate.active && !mutableBusy.value && current(result)

    /**
     * 文案键的正文；键不存在或正文为空（未收录的 5xxxx 等）回落到 error.50001 的通用正文（A-R2-01，规划 03 §4.2、BR-TEXT-14）。
     * trace6 由调用方附加。
     */
    private fun textOrGeneric(key: String): String = ClipboardDraftTexts.text(key).ifEmpty { ClipboardDraftTexts.text(GENERIC_ERROR_KEY) }

    /** 30132 的【用商品名搜索】：[fill] 是 SearchTyping 本页的搜索框；没有时经 Router 打开 Search（q 预填，提取不到就留空）。 */
    fun searchByName(result: ClipboardResult.Unrecognized) {
        if (!actionable(result)) return
        consumeResult(result)
        searchByName(result.origin, result.prefill)
    }

    private fun searchByName(
        origin: String,
        prefill: String?,
    ) {
        val fill = fills[origin]
        if (fill != null) {
            fill(prefill?.take(SEARCH_Q_MAX).orEmpty(), null)
            return
        }
        open(SEARCH_ROUTE, searchParams(prefill, null))
    }

    /** 打开搜索页的参数；没有词、没有平台的那一项不带。 */
    private fun searchParams(
        query: String?,
        platform: String?,
    ): JsonObject {
        val fields = listOf("q" to query?.take(SEARCH_Q_MAX), "platform" to platform)
        return JsonObject(fields.filterNot { it.second.isNullOrEmpty() }.associate { (name, value) -> name to JsonPrimitive(value) })
    }

    /**
     * 识别半屏点一张卡（G09：单卡也是点了才进详情）：以这张卡为种子打开详情，详情与购买沿用 parse 卡的 link_id，不重取商品。看完返回，半屏原样
     * 还在；查不到价格的那一张不能点。
     */
    fun openCard(
        result: ClipboardResult.CardList,
        card: JsonObject,
    ) {
        val silent = silentRows(result)
        val shown = result.rows.withIndex().any { (index, row) -> row.card === card && index !in silent }
        if (!actionable(result) || !shown || priceUnknown(card)) return
        leaveWith(result) { openDetail(card) }
    }

    @Suppress("ReturnCount") // 缺平台、缺 product_key、打开三个出口
    internal fun openDetail(card: JsonObject): Boolean {
        val platform = card.text("platform") ?: return false
        val key = card.text("product_key") ?: return false
        seeds.put(key, card)
        val params = linkedMapOf<String, JsonElement>("platform" to JsonPrimitive(platform), "product_key" to JsonPrimitive(key))
        card.text("item_ref")?.let { params["item_ref"] = JsonPrimitive(it) }
        return open(PRODUCT_DETAIL_ROUTE, JsonObject(params))
    }

    private fun open(
        route: String,
        params: JsonObject,
    ): Boolean = routing.router.open(RouteRequest(route, params, RouteSource.IN_APP)).opensPage

    // ---------------------------------------------------------------- 搜索框提交（FU-AND-SEARCH-LINK-SUBMIT，D10-640）

    /**
     * 搜索框提交要上传的识别候选：与手动粘贴同一份规则（含平台收紧）与分享域名、同一个最小化标题。输入框里的文字是用户自己输入后主动提交的，
     * 不读剪贴板、不看导入同意与首次用途说明、不做去重与邀请分支（D10-640 ②）。不是商品候选返回 null（调用方按关键词搜）；是候选但在 42901 共享
     * 禁用期中（与粘贴同一个 [gate]，时长与计时不变）带 [SearchSubmitCandidate.blocked]，调用方停止本次提交（评审 S1-3），到期后照常识别。
     */
    @Suppress("ReturnCount") // 不是候选、没有上传片段
    fun searchSubmitCandidate(text: String): SearchSubmitCandidate? {
        val rules = rules()
        val domains = shareDomains()
        val product = CandidateExtractor.extract(text, rules, domains)
        if (product.kindRaw != ClipboardClassifier.KIND_PRODUCT || product.candidates.isEmpty()) return null
        val upload = product.uploadText ?: return null
        val title = ClipboardCandidates.titleOf(product.candidates, text, rules, domains)
        val sources = sourcesFor(text, product.candidates, title, rules, domains)
        return SearchSubmitCandidate(upload, onlyName(product.candidates, sources), blocked = gate.active, sources = sources)
    }

    // ---------------------------------------------------------------- 搜索框识别提交的归属（FU-AND-SEARCH-LINK-OWNER，D10-768）

    /** 在途的搜索框识别提交（主线程）：只由 [beginSearchSubmit] 写、[clearSearchSubmit] 清；[publish] 把它拷进 [OwnerSnapshot]。 */
    private var searchSubmitSlot: SearchSubmitSlot? = null

    /** 识别提交的发号器（主线程，只增不减）。 */
    private var submitSerial = 0L

    /** 当前识别提交名下的请求归属（识别、回落、续搜；主线程）：清槽时一并 cancelOwned。 */
    private val submitOwners = mutableListOf<CallOwnership>()

    /**
     * 搜索框提交一次识别（主线程）：先顶掉旧槽（旧提交即刻失效、名下请求取消），再发号，记下发起页 [origin] 与此刻的界面世代、登录世代、隐私 /
     * 环境世代，写槽并 [publish]。返回这次提交的 id——之后识别、回落、配置驱动的续搜、呈现、预填、历史记账都只问 [stillOwned]。
     */
    fun beginSearchSubmit(origin: String): Long {
        clearSearchSubmit()
        submitSerial += 1
        searchSubmitSlot = SearchSubmitSlot(submitSerial, origin, screenGen, sessionEpoch(), api.epochs())
        publish()
        return submitSerial
    }

    /**
     * 单一谓词（任意线程）：识别提交 [id] 仍被持有 = 原子快照里的槽仍是它，且界面世代、登录世代、隐私 / 环境世代都没变、隐私仍是已同意。
     * 只读 [published] 与 final 的世代来源（评审 r2 S1-2）；世代比对兜住「世代已变、作废通知还没到」的窗口（评审 r2 S2-4）。
     */
    fun stillOwned(id: Long): Boolean {
        val held = published.get()
        val slot = held.searchSubmit ?: return false
        return slot.id == id &&
            held.screen == slot.screen &&
            sessionEpoch() == slot.session &&
            api.epochs() == slot.epochs &&
            privacy() == PrivacyState.CONSENTED
    }

    /**
     * 识别提交 [id] 的持有判定，交给搜索侧（v6 起的入口名，评审 r2 S1-2）：闭包只委托 [stillOwned]，在网络线程上求值也只读原子快照。
     * 保持块体：v6 的结构断言按「fun searchSubmitTicket( 之后的块体、第一个 return 之后」定位闭包。
     */
    @Suppress("ktlint:standard:function-expression-body")
    fun searchSubmitTicket(id: Long): () -> Boolean {
        return { stillOwned(id) }
    }

    /**
     * 此刻的登录 / 隐私 / 环境身份（评审 r1 S0-3）：在发号的同一主线程回合取定，之后登录世代、隐私 / 环境世代任一变了或隐私不再是已同意即为
     * false。只比世代、不看槽（单纯离页清了槽仍为 true）：搜索历史在主线程真正记下之前用它区分「身份类作废不记」与「离页照记」。
     */
    fun searchSubmitIdentity(): () -> Boolean {
        val session = sessionEpoch()
        val epochs = api.epochs()
        return { sessionEpoch() == session && api.epochs() == epochs && privacy() == PrivacyState.CONSENTED }
    }

    /** 提交这一刻的会员账号（与 [searchSubmitIdentity] 同一主线程回合取定；游客、读不出为 null）：搜索框识别的 parse 固定它（03 §4.2）。 */
    fun searchSubmitAccount(): String? = sessionAccount()

    /**
     * 识别提交 [id] 名下的一个请求归属（识别、回落、续搜）：归属 = [stillOwned] 且 [live]（搜索页这个请求自身的序号仍是当前、页面没离开）。
     * 槽仍是 [id] 时登记在它名下，[clearSearchSubmit] 时一并 cancelOwned；槽已不是它时归属生来就失效（写出前守卫拒绝）。
     */
    fun searchSubmitOwnership(
        id: Long,
        live: () -> Boolean = { true },
        onWritten: ((Boolean) -> Unit)? = null,
    ): CallOwnership {
        val owner = CallOwnership(api.epochs(), onWritten = onWritten) { stillOwned(id) && live() }
        if (searchSubmitSlot?.id == id) submitOwners += owner
        return owner
    }

    /** 搜索侧的作废出口（再提交、新关键词、离页、放弃）：槽仍是 [id] 时经唯一的清槽入口清掉；已被顶掉或清过的什么都不做。 */
    fun dropSearchSubmit(id: Long) {
        if (searchSubmitSlot?.id == id) clearSearchSubmit()
    }

    /**
     * 唯一的清槽入口（主线程）：槽置空 + [publish]（网络线程此后读到的已是作废后的快照）+ cancelOwned 该提交名下的全部请求。剪贴板的既有作废出口
     * （界面移动、[invalidateAll]——切号 / 切环境 / 撤回隐私都经它、敏感浮层）与搜索侧出口（[dropSearchSubmit]）都只调它。
     */
    private fun clearSearchSubmit() {
        searchSubmitSlot = null
        publish()
        val cancelled = submitOwners.toList()
        submitOwners.clear()
        cancelled.forEach { owner -> api.cancelOwned(owner) }
    }

    /**
     * 搜索框提交的识别结果（D10-640 ①、D10-651、D10-656），在发起页 [origin] 照粘贴的现有出口呈现：单卡直进详情（与点卡同一个 [openDetail]：路由参数
     * 与商品种子）；多卡出 [ClipboardResult.CardList]（点卡走 [openCard]）；30132（整体 / 行内、不分口令链接）出 [ClipboardResult.Unrecognized]
     * 与【用商品名搜索】；30131 等提示码出 [ClipboardResult.Notice]，30131 另把 [title] 交搜索页预填；只有一件而它买不了（已下架、暂无返利、转不了链，
     * 含之前已经知道的）时不进详情，出 [ClipboardResult.Refused]；强更、42901 照粘贴。以上返回呈现结果；识别失败（5xxxx、网络异常）返回 null，
     * 由搜索页回落关键词搜。[title] 是请求前从原文抽出的「」标题（BR-TEXT-14），不读契约外字段；[sources] 见 [SearchSubmitCandidate.sources]，
     * [session] 是发请求那一刻的登录（[rememberUnbuyable]）。
     */
    @Suppress("ReturnCount") // 没查成、买不了逐项短路
    fun presentSearchSubmit(
        origin: String,
        action: ParseAction,
        title: String?,
        sources: List<LookupSource> = emptyList(),
        session: Any? = null,
    ): SearchSubmitShown? {
        if (action.actionRaw == ParseResultAction.ERROR) return null
        val only = itemsOf(rowsOf(action), sources, traceId = action.traceId).singleOrNull()
        if (only != null && refuses(only)) {
            rememberUnbuyable(listOf(only), session)
            publishResult(ClipboardResult.Refused(origin, only, nextResultId()))
            return SearchSubmitShown(prefill = null)
        }
        act(action, origin, sources, session)
        return SearchSubmitShown(prefill = title.takeIf { action.errorCode == ParseResultAction.UNSUPPORTED })
    }

    /**
     * 搜索页那一句上的按钮（BR-PRICE-08 细则「搜相似商品」）。有卡能搜相似的另开一页，回来还是这一句；没有卡或只能按商品名搜的填进本页，
     * 平台换成原商品的，这一句随之收起。
     */
    fun followRefused(result: ClipboardResult.Refused) {
        if (!actionable(result)) return
        val item = result.item
        val fill = fills[result.origin]
        val similar = item.notice?.action == ParseNoticeAction.SEARCH_SIMILAR
        if (fill == null || (similar && item.card != null)) {
            leaveFor(result, item)
            return
        }
        consumeResult(result)
        fill((if (similar) item.title else item.prefill)?.take(SEARCH_Q_MAX).orEmpty(), item.platform)
    }

    /**
     * 识别半屏里第 [index] 行那一句上的按钮。【重试】只重发这一条；去搜索的另开搜索页，回来整个半屏都还在，别的商品不丢。整个半屏只有「认不出」
     * 这一句时，去搜了就不再摆回来。
     */
    fun followRefused(
        result: ClipboardResult.CardList,
        index: Int,
    ) {
        val item = silentRows(result)[index] ?: return
        val action = item.notice?.action ?: return
        when {
            action == ParseNoticeAction.RETRY -> {
                retry(result, index)
            }

            !actionable(result) -> {
                Unit
            }

            item.unbuyable || action == ParseNoticeAction.SEARCH_SIMILAR -> {
                leaveFor(result, item)
            }

            result.rows.size > 1 -> {
                leaveWith(result) { open(SEARCH_ROUTE, searchParams(item.prefill, null)) }
            }

            else -> {
                consumeResult(result)
                searchByName(result.origin, item.prefill)
            }
        }
    }

    /** 从买不了的 [item] 那一句去搜索页。 */
    private fun leaveFor(
        result: ClipboardResult,
        item: LookupItem,
    ) = leaveWith(result) {
        if (item.notice?.action == ParseNoticeAction.SEARCH_SIMILAR) openSimilar(item) else openByName(item)
    }

    /** 从 [result] 去别的页面：先收起，返回发起页时照原样显示；没打开就当没点过。 */
    private fun leaveWith(
        result: ClipboardResult,
        go: () -> Boolean,
    ) {
        clearResult()
        if (!setAside(Aside(result.origin, searchSubmitIdentity(), result = result), go)) mutableResult.value = result
    }

    // ---------------------------------------------------------------- 去搜相似时留下的结果

    /**
     * 点卡看详情、点【搜相似商品】离开的那一页留下的东西，回来照原样显示，不重新识别、不读剪贴板（BR-PRICE-08 细则「不动原卡」）。只在内存里；
     * 换账号、退出登录、撤回同意、切换环境时立刻清（[invalidateAll]），[owned] 在回来时再核对一次。用户关掉、发起页出栈也清。
     * 识别半屏的结果在别处有了新结果时以新的为准；查返利页、分享中心留的是那一页自己的查询，不因别的页面识别过什么而变。
     */
    private class Aside(
        /** 发起页（[currentOrigin]）；首页每离开一次换一个编号，按「是不是首页」认。 */
        val origin: String,
        val owned: () -> Boolean,
        val result: ClipboardResult? = null,
        /** 结果在查返利页或分享中心自己手里时是它那一份。 */
        val lookup: RebateLookup? = null,
        val answer: RebateLookup.Answer? = null,
    ) {
        /** 搜索页真的盖上来过；打开之前发起页还是当前页，不算回来。 */
        var left = false

        fun startedOn(page: String): Boolean = page == origin || (isHomeOrigin(page) && isHomeOrigin(origin))

        /** 发起页是推入的页面，已经不在回退栈 [ids] 里。 */
        fun popped(ids: Set<String>): Boolean = origin !in ids && !isHomeOrigin(origin) && !origin.startsWith(TAB_ORIGIN_PREFIX)
    }

    /** 每一页各留各的：去搜相似的路上又从别的页面去搜，逐层返回时都还在。 */
    private val asides = mutableListOf<Aside>()

    private fun setAside(
        kept: Aside,
        go: () -> Boolean,
    ): Boolean {
        asides.removeAll { (it.result == null) == (kept.result == null) && it.startedOn(kept.origin) }
        asides += kept
        return go().also { if (!it) asides -= kept }
    }

    /** 查返利页、分享中心（[lookup]）从买不了的那一句去搜索页：这次查询留着，回来接着看。 */
    internal fun leaveLookup(
        lookup: RebateLookup,
        go: () -> Boolean,
    ): Boolean {
        // 搜索页的逐条核对自己一直留着（[linkChecks]），不用另存一份
        if (lookup in linkChecks.values) return go()
        return setAside(Aside(currentOrigin(), searchSubmitIdentity(), lookup = lookup, answer = lookup.answer()), go)
    }

    /** 查返利页正等着从搜索页返回：页面和结果不随离开首页清掉。 */
    private fun lookupAside(): Boolean = asides.any { it.lookup === rebateLookup && it.owned() }

    /** 离开查返利页就清掉它；去搜相似的那一次留着等返回。 */
    private fun resetLookup() {
        if (!lookupAside()) rebateLookup.reset()
    }

    /** 分享中心重新打开时取回自己那次查询；不是它留下的、登录或同意变了都没有。 */
    internal fun takeAnswer(): RebateLookup.Answer? {
        val page = currentOrigin()
        val kept = asides.firstOrNull { it.left && it.answer != null && it.lookup !== rebateLookup && it.startedOn(page) } ?: return null
        asides -= kept
        return kept.answer.takeIf { kept.owned() }
    }

    private fun dropAsideResult() {
        asides.removeAll { it.result != null }
    }

    /** 到了 [origin]：是留下结果的那一页就照原样摆回去。分享中心的那一份等它自己来取（[takeAnswer]）。 */
    private fun bringBack(origin: String) {
        val (here, away) = asides.partition { it.startedOn(origin) }
        away.forEach { it.left = true }
        val back = here.filter { it.left && (it.lookup == null || it.lookup === rebateLookup) }
        asides -= back.toSet()
        back.forEach { kept ->
            val shown = kept.result
            when {
                !kept.owned() -> {
                    if (kept.lookup != null) rebateLookup.reset()
                }

                shown is ClipboardResult.CardList -> {
                    mutableResult.value = shown.copy(origin = origin, id = nextResultId(), refused = silentRows(shown))
                }

                shown is ClipboardResult.Refused -> {
                    mutableResult.value = shown.copy(origin = origin, id = nextResultId())
                }
            }
        }
    }

    /**
     * 此刻不出卡的每一行：出结果以后又知道买不了的（BR-PRICE-14）、平台转为暂不支持返利的，也不再出卡；平台恢复了，那张卡就回来。商品自己买不了、
     * 没有卡的不变。
     */
    internal fun silentRows(shown: ClipboardResult.CardList): Map<Int, LookupItem> {
        val settled =
            shown.refused.filter { (index, item) ->
                val row = shown.rows[index]
                row.card == null || row.errorCode != null || item.notice?.let(ParseNotices::productCode) != null
            }
        val more = mutableMapOf<Int, LookupItem>()
        shown.rows.forEachIndexed { index, row ->
            val card = row.card?.takeIf { index !in settled } ?: return@forEachIndexed
            lookupItem(card, null, null).takeIf { it.notice != null }?.let { more[index] = it }
        }
        return settled + more
    }

    // ---------------------------------------------------------------- 搜索框里的多条链接：逐条核对

    /**
     * 搜索页（回退栈条目）→ 那一页正在逐条核对的多条链接。与首页查返利同一套识别、限流和归属，各页各一份；搜索页出栈、换账号、撤回同意、
     * 切换环境就清。原文只在内存里。
     */
    private val linkChecks = mutableStateMapOf<String, RebateLookup>()

    /** [text] 里有两条及以上的链接或口令（重复的、平台关着的也算）。淘宝分享文案里的链接和口令说的是同一件，不算两条。 */
    internal fun severalLinks(text: String): Boolean {
        // 用包内默认规则数：平台关着的口令也算一条，才有它自己的那一句
        val entries = ClipboardCandidates.batch(text, ClipboardRules.defaults, shareDomains()).entries
        val links = entries.filter { it.candidate != null || ClipboardText.linkSpans(it.text).isNotEmpty() }
        val different = links.mapNotNull { it.candidate }.distinctBy { it.raw }
        val shared = different.size == links.size && ClipboardCandidates.productCount(different) == 1
        return links.size > 1 && !shared
    }

    /**
     * 所有平台都开着时，[text] 里有没有商品链接或口令。有、却没有能上传的（[searchSubmitCandidate] 为 null），就是平台的识别关着，不能当关键词
     * 发出去（BR-ID-16 细则「服务端开关」）。
     */
    internal fun namesProduct(text: String): Boolean =
        CandidateExtractor.extract(text, ClipboardRules.defaults, shareDomains()).kindRaw == ClipboardClassifier.KIND_PRODUCT

    /** 搜索页（回退栈条目）→ 搜索框里的文字符合条件就清掉，连同它的保存状态。 */
    private val inputClears = mutableMapOf<String, ((String) -> Boolean) -> Unit>()

    internal fun bindInputClear(
        entryId: String?,
        clear: (matches: (String) -> Boolean) -> Unit,
    ) {
        if (entryId != null) inputClears[entryId] = clear
    }

    /** 换了人、撤回同意、切了环境：拿去逐条核对的那段原文不留在搜索框里；自己返回的不清。 */
    private fun clearCheckedInputs() = inputClears.values.forEach { it(::severalLinks) }

    /** 搜索页 [entryId] 正在逐条核对的那一份；没有为 null。 */
    internal fun linkCheck(entryId: String?): RebateLookup? = entryId?.let(linkChecks::get)?.takeIf { it.page != null }

    /** 搜索页 [origin] 的搜索框提交了多条链接：打开逐条核对，带着原文自动查一次。 */
    internal fun openLinkCheck(
        origin: String,
        text: String,
    ) {
        if (origin != currentOrigin()) return
        val here = { currentOrigin() == origin }
        val desk =
            RebateLookup(
                this,
                scope,
                parser,
                ready = { here() && pasteAllowed() },
                limit = ::onRateLimited,
                open = ::openDetail,
                similar = ::openSimilar,
                atSource = here,
            )
        desk.show(RebatePage.LOOKUP)
        if (desk.page == null) return
        linkChecks[origin] = desk
        desk.edit(text)
        desk.submit()
    }

    /** 逐条核对里的【用商品名搜索】：另开一页，回来还是这次的结果。 */
    internal fun openSearch(query: String?) {
        open(SEARCH_ROUTE, searchParams(query, null))
    }

    /** 从逐条核对返回搜索输入页；搜索框里还是原文。 */
    internal fun closeLinkCheck(entryId: String?) {
        linkChecks.remove(entryId)?.reset()
    }

    /** 自己发 parse 的识别入口（首页查返利、分享选品、第三方页）收到 42901：进入共享禁用期；没给时长的按默认。 */
    internal fun onRateLimited(disableMs: Long?) = block(disableMs ?: DEFAULT_BLOCK_MS)

    private fun block(millis: Long) {
        gate.start(millis)
        mutableBlocked.value = true
        gateTimer?.cancel()
        gateTimer =
            scope.launch {
                while (gate.active) delay(gate.remainingMillis())
                mutableBlocked.value = false
            }
    }

    // ---------------------------------------------------------------- 设置

    /**
     * 设置页开关（设备级，存本机；登录、退出、换账号、撤回隐私同意都不改它）。打开：直接生效，不出弹层、不写同意（C2、C3、C8）；写盘失败时 store 已回滚，
     * 开关保持原样，用户可再点（G35）。重新打开不通知协调器再试（G29：只改开关状态，下一次真实页面就绪或下一轮再判定）。关闭：立即置关，协调器同步撤销
     * 排队的尝试与在途自动任务（R16，已读未提交的候选随之丢弃，C5），再通知 [onAutoReadDisabled]（G20）；只改本机，不写撤回记录。
     */
    fun setAutoSwitch(enabled: Boolean) {
        if (enabled) {
            mutableAutoSwitch.value = importPreferences.setOn() || importPreferences.isAutoSwitchOn()
            return
        }
        // 写盘失败也立即按关闭生效（不读），store 自动重试落盘（G35）
        importPreferences.setOff()
        mutableAutoSwitch.value = false
        importCoordinator.onSwitchOff()
        onAutoReadDisabled()
    }

    internal fun JsonObject.text(name: String): String? =
        (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(String::isNotEmpty)

    companion object {
        /** 结果的发起页是首页根页（[currentOrigin] 的首页形态）。 */
        fun isHomeOrigin(origin: String): Boolean = origin.startsWith(HOME_ORIGIN_PREFIX)

        /** 分享判定里需要继续处理（回首页）的几种。 */
        private val HANDLED_SHARES =
            setOf(ShareImportAction.PROMPT, ShareImportAction.SEARCH_PREFILL, ShareImportAction.HOME_ONLY)

        /** 系统 CSPRNG 生成 32 字节盐（FU-CLIP §2.2 第 2 条）。 */
        fun secureSalt(): ByteArray = ByteArray(ClipboardFingerprint.SALT_BYTES).also { SecureRandom().nextBytes(it) }

        const val SEARCH_ROUTE = "Search"
        const val PRODUCT_DETAIL_ROUTE = "ProductDetail"
        private const val HOME_ORIGIN_PREFIX = "home:"
        private const val TAB_ORIGIN_PREFIX = "tab:"

        /** AI 助手页（Tab 根页）的页面标识（[currentOrigin]）。 */
        const val AGENT_ORIGIN = TAB_ORIGIN_PREFIX + ImportGates.ROUTE_AGENT_CHAT
        private const val UNRECOGNIZED_KEY = "error.30132"
        private const val UNSUPPORTED_KEY = "error.30131"
        private const val INVITE_SAVED_KEY = "clipboard.invite_saved"
        private const val PRICE_UNAVAILABLE = "price_unavailable"
        private const val RETRY_KEY_PREFIX = "retry-"

        /** 通用错误正文（未收录的 5xxxx、网络失败）。 */
        private const val GENERIC_ERROR_KEY = ParseInputService.NETWORK_TEXT_KEY
        private const val DEFAULT_BLOCK_MS = 5_000L
        private const val GENERIC_ERROR = 50_001

        /** routes.json Search.q 的 maxLength。 */
        private const val SEARCH_Q_MAX = 100

        private val EMPTY = JsonObject(emptyMap())

        /** 本端没有对应状态的普通模态来源（支付、回跳确认，F-AND-55）与暂缺的服务：恒为 false。 */
        private val NO_MODAL: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()
    }
}

/**
 * 平台购买状态的接线（AppModule 与集成测试共用，APP-07 共性第 32 条）：取值与搜索卡同一来源（[AppTrade.platformStatus]：50301 覆盖优先，
 * 其次生效配置的 features.platform_status）；买不了的商品的记录也在这里接上；配置快照或 50301 覆盖变化时通知商品卡弹层重新映射。没有接购买时只看配置。
 */
fun AppClipboard.connectPurchaseStatus(
    trade: AppTrade?,
    store: ConfigStore?,
) {
    unbuyable = trade?.unbuyable
    purchaseStatus = { platform -> trade?.platformStatus(platform) ?: AppTrade.platformStatusIn(store, platform) }
    trade?.subscribeStatus(::onPurchaseStatusChanged)
    if (store != null) {
        // 规则表（features.flags 的电商平台开关）的收紧：逐份快照同步记下，不经可合并的状态流（R2-05，见 [AppClipboard.watchRules]）
        watchRules(store)
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            store.snapshots.drop(1).collect {
                // 购买状态按此刻取值重新映射（只看最新，合并无妨）
                onPurchaseStatusChanged()
                // 已显示的提示条、在途识别若候选不再被允许就作废（FU-CLIP §2.1 第 5 条）；期间每份快照已由 watchRules 逐份应用
                onRulesChanged()
            }
        }
    }
}

/**
 * 作废出口的接线（AppModule 与集成测试共用）：隐私结论变化（撤回、基本模式）、登录 / 退出 / 切换账号、切换环境时作废提示条与在途 parse；
 * 隐私不再是已同意时清掉本机 hash 记录。
 */
fun AppClipboard.connect(
    privacy: AppPrivacy,
    routing: AppRouting,
    cleaners: EnvironmentSwitchCleanerRegistry?,
) {
    // 真实撤回 = 已同意 → 基本模式，且同意记录已清（PrivacyGate.withdraw，含冷启动补完被打断的撤回）；首启 / 政策升级后【仍不同意】是未决定 → 基本模式，
    // 运行中拒绝补同意（PrivacyGate.declineRenewal）留着同意记录，都不算撤回
    var last = privacy.conclusion
    privacy.onConclusionChanged { next ->
        val withdrawn = last == PrivacyState.CONSENTED && next == PrivacyState.BASIC_MODE && privacy.consentedVersion() == null
        last = next
        onPrivacyChanged(next, withdrawn)
    }
    // 撤回一确认就作废提示条与在途 parse，不等撤回请求返回；算作「真实撤回」的那次通知仍在上面、本地撤回之后
    privacy.onWithdrawConfirmed { onPrivacyChanged(PrivacyState.BASIC_MODE) }
    if (privacy.conclusion != PrivacyState.CONSENTED) clearRecords()
    // 切换环境：同步作废（在任何等待之前）
    cleaners?.register { _, _ -> onEnvironmentSwitched() }
    CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
        routing.session.drop(1).collect { onSessionChanged() }
    }
}

/**
 * 规则表的接线（AppModule）：配置快照每换一次，复核已显示的提示条、暂存分享与在途识别的候选（FU-CLIP §2.1 第 5 条）。收紧不靠可合并的状态流：
 * 每份快照在发布处同步记下、主线程逐份应用（[AppClipboard.watchRules]，FU-AND-0714 第 2 轮评审 R2-05）；状态流的收集只作为「按此刻规则复核」的补充。
 */
fun AppClipboard.connectRules(store: ConfigStore) {
    watchRules(store)
    CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
        store.snapshots.drop(1).collect { onRulesChanged() }
    }
}
