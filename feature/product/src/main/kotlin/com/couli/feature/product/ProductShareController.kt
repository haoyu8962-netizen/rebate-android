package com.couli.feature.product

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.ErrorActionMapper
import com.couli.core.network.PageApi
import com.couli.core.network.ResultSignals
import com.couli.core.network.RetryAfterGate
import com.couli.generated.DefaultTexts
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 分享页的阶段。 */
object SharePhase {
    const val GENERATING = "generating"
    const val READY = "ready"
    const val FAILED = "failed"
}

/** 生成失败的处理方式。 */
enum class ShareFailureKind {
    /** 可以在本页重试（断网、超时、5xxxx、40901、42901…）。 */
    RETRY,

    /** 需要先完成平台授权（30101 / 30111）：【去授权】，回来后【重试】用新键。 */
    AUTH,

    /** 不可重试（下架、失效、平台不支持、绑定受限、未成年…）：只有【知道了】。 */
    FINAL,
}

/**
 * 一次生成失败：[textKey] 由页面取字典（{platform_name}、{trace6} 由页面填）；[retryBlocked] 为 42901 限时禁用中；[freshKey] 为下次请求要换新幂等键
 * （服务端已存下这次的 3xxxx 结果、同键会原样重放，或授权后重新请求，契约 createShare）；[authVisited] 为已经点过【去授权】。
 */
data class ShareFailure(
    val kind: ShareFailureKind,
    val code: Int,
    val textKey: String,
    val traceId: String? = null,
    val retryBlocked: Boolean = false,
    val freshKey: Boolean = false,
    val authVisited: Boolean = false,
)

/** 分享页的一次状态快照（不可变）。[preview] 为打开中的大图下标（null = 没开）。 */
data class ShareSnapshot(
    val phase: String = SharePhase.GENERATING,
    val materials: ShareMaterialsModel? = null,
    val selection: List<Int> = emptyList(),
    val copyState: ShareCopyState? = null,
    val preview: Int? = null,
    val failure: ShareFailure? = null,
)

/** 交给系统分享的计划：图片地址按分享顺序（F5）、文字为当前文案（含编辑）。 */
data class ShareHandoffPlan(
    val urls: List<String>,
    val text: String,
)

/**
 * 分享页执行器（APP-13s F2 / F3 / F5；契约 createShare，BR-ATTR-10 细则「分享页与分享赚入口页」，shopping-flow §3「同一分享页」）：
 * - 一个页面实例一个执行器、持有一个幂等键：进页即生成；本页重试（含回包丢失、40901、5xxxx）复用原键、原请求体字节；服务端已存下的 3xxxx 结果
 *   （同键会原样重放）与授权后重新请求换新键；退出后再进入是新的执行器、新的键。
 * - 只接受当前账号（[ApiCall.expectedAccount] + 回包时复核）、当前页面实例（未离开、仍是本次请求，[CallOwnership]）与本页商品的回包；
 *   迟到的旧回包只丢弃。
 * - 物料到手后：选择与序号（[ShareSelection]）、文案勾选与编辑（[ShareCopy]）、大图预览开关都只在本机，不发请求。
 * 只在主线程使用。
 */
@Suppress("TooManyFunctions", "LongParameterList") // 生成、重试、选择、文案、预览、交接各一个入口；依赖逐项注入
class ProductShareController(
    private val api: PageApi,
    private val scope: CoroutineScope,
    val request: ShareRequest,
    /** 此刻的会员账号（会话 user_id；游客为 null）。 */
    private val account: () -> String?,
    private val keyGenerator: () -> String = { UUID.randomUUID().toString() },
    /** 进程被回收后恢复本页时沿用的键（同一页面实例；保存在回退栈条目的状态里）。 */
    restoredKey: String? = null,
    /** 新键生成时交给页面保存（进程恢复后沿用）。 */
    private val onKey: (String) -> Unit = {},
    /** 每次生成有了结果（成功或失败）调一次；离开后迟到的回包不算。 */
    private val onGenerated: (Boolean) -> Unit = {},
    clock: () -> Long = System::currentTimeMillis,
) {
    private var key: String? = restoredKey
    private val body = request.body()
    private var seq = 0L
    private var current: Long? = null
    private var owner: CallOwnership? = null
    private var left = false
    private val gate = RetryAfterGate(clock)
    private var gateTimer: Job? = null

    private val mutableState = MutableStateFlow(ShareSnapshot())
    val state: StateFlow<ShareSnapshot> = mutableState.asStateFlow()

    /** 当前幂等键（单测与恢复用）。 */
    val idempotencyKey: String? get() = key

    /** 实际发出的次数（单测观察）。 */
    var sends: Int = 0
        private set

    /** 进页生成（只第一次有效）。 */
    fun start() {
        if (left || seq > 0L) return
        send(fresh = key == null)
    }

    /** 失败弹窗的【重试】：只在失败态、且不在 42901 禁用期时发；返回是否发出。 */
    fun retry(): Boolean {
        val snap = mutableState.value
        val failure =
            snap.failure?.takeIf {
                !left && snap.phase == SharePhase.FAILED && !gate.active && it.kind != ShareFailureKind.FINAL
            }
        failure?.let { send(fresh = it.freshKey || key == null) }
        return failure != null
    }

    /** 已点【去授权】（之后弹窗给【重试】，重试用新键）。 */
    fun markAuthVisited() {
        val now = mutableState.value
        val failure = now.failure ?: return
        if (failure.kind == ShareFailureKind.AUTH) mutableState.value = now.copy(failure = failure.copy(authVisited = true))
    }

    /** 页面出栈（同步出口）：作废在途请求并取消传输；之后迟到的回包一律丢弃。 */
    fun leave() {
        left = true
        current = null
        owner?.let(api::cancelOwned)
        owner = null
        gateTimer?.cancel()
        gateTimer = null
    }

    // ---------------------------------------------------------------- 选择与预览（F4 / F5）

    fun toggleImage(index: Int) =
        updateReady { snap, m ->
            snap.copy(selection = ShareSelection.toggle(snap.selection, index, m.tiles.size))
        }

    fun moveImage(
        index: Int,
        direction: Int,
    ) = updateReady { snap, _ ->
        snap.copy(selection = ShareSelection.move(snap.selection, index, direction))
    }

    fun selectAll() = updateReady { snap, m -> snap.copy(selection = ShareSelection.selectAll(snap.selection, m.tiles.size)) }

    /** 打开第 [index] 格的大图（只改本机状态，不发请求、不新建分享）。 */
    fun openPreview(index: Int) =
        updateReady { snap, m ->
            if (index in m.tiles.indices) snap.copy(preview = index) else snap
        }

    fun closePreview() = updateReady { snap, _ -> snap.copy(preview = null) }

    // ---------------------------------------------------------------- 文案（F3）

    fun toggleCopy(part: SharePart) = updateCopy { m, c -> ShareCopy.toggle(m, c, part) }

    fun confirmOverwrite() = updateCopy { _, c -> ShareCopy.confirmOverwrite(c) }

    fun cancelOverwrite() = updateCopy { _, c -> ShareCopy.cancelOverwrite(c) }

    fun startEdit() = updateCopy(ShareCopy::startEdit)

    fun updateDraft(text: String) = updateCopy { _, c -> ShareCopy.updateDraft(c, text) }

    fun commitEdit() = updateCopy(ShareCopy::commitEdit)

    fun cancelEdit() = updateCopy { _, c -> ShareCopy.cancelEdit(c) }

    /** 复制 / 分享用的完整文案（就绪、不在编辑中、口令或链接至少勾了一项）；[basis] 为页面按有券 / 无券取的口径句。 */
    fun fullText(basis: String): String? {
        val snap = mutableState.value.takeIf { it.phase == SharePhase.READY }
        val m = snap?.materials
        val copy = snap?.copyState
        return if (m != null && copy != null && ShareCopy.canUse(m, copy)) ShareCopy.fullText(m, copy, basis) else null
    }

    /** 勾选的图片地址，按勾选先后（保存图片用）。 */
    fun selectedUrls(): List<String> {
        val snap = mutableState.value
        val tiles = snap.materials?.tiles.orEmpty()
        return snap.selection.mapNotNull { tiles.getOrNull(it)?.url }
    }

    /** 系统分享的计划（F5 / F6）：图片按勾选先后，文字为当前文案；没有选图时只有文字。 */
    fun handoffPlan(basis: String): ShareHandoffPlan? = fullText(basis)?.let { ShareHandoffPlan(urls = selectedUrls(), text = it) }

    // ---------------------------------------------------------------- 生成（F2）

    private fun send(fresh: Boolean) {
        if (left) return
        val useKey = if (fresh) keyGenerator().also { onKey(it) } else checkNotNull(key)
        key = useKey
        seq += 1
        val attempt = seq
        current = attempt
        owner?.let(api::cancelOwned)
        mutableState.value = ShareSnapshot(phase = SharePhase.GENERATING)
        val started = account()
        val callOwner = CallOwnership(api.epochs()) { !left && current == attempt }
        owner = callOwner
        sends += 1
        scope.launch {
            val result =
                api.send(
                    ApiCall(
                        operationId = CREATE_SHARE,
                        body = body,
                        idempotencyKey = useKey,
                        ownership = callOwner,
                        expectedAccount = started,
                    ),
                )
            // 等待之后复核归属：已离开、已重新发起的旧回包只丢弃
            if (left || current != attempt) return@launch
            owner = null
            // 只接受发起时的账号：中途换了账号，这份物料不属于当前账号，丢弃，下次用新键重新生成
            if (account() != started) {
                settleFailure(ShareFailure(ShareFailureKind.RETRY, ACCOUNT_CHANGED, GENERATE_FAILED_KEY, freshKey = true))
                return@launch
            }
            settle(result)
        }
    }

    private fun settle(result: ApiResult) {
        when (result) {
            is ApiResult.Success -> {
                val materials = (result.data as? JsonObject)?.let { ShareMaterialsModel.parse(it) }
                if (materials == null) {
                    // 回包缺必填字段：不展示半份物料（BR-ATTR-10「不出半份结果」），重试换新键
                    settleFailure(ShareFailure(ShareFailureKind.RETRY, MALFORMED, GENERATE_FAILED_KEY, freshKey = true))
                } else {
                    mutableState.value =
                        ShareSnapshot(
                            phase = SharePhase.READY,
                            materials = materials,
                            selection = ShareSelection.initial(materials.tiles.size, materials.posterUrl != null),
                            copyState = ShareCopy.initial(materials),
                        )
                    onGenerated(true)
                }
            }

            is ApiResult.Failure -> {
                val millis = ResultSignals.disableMillis(result)
                settleFailure(classify(result).copy(traceId = result.traceId, retryBlocked = millis > 0))
                if (millis > 0) startBlock(millis)
            }

            // 断网、超时、没有外壳、本地拒绝（没发出）、会话已结束：同一请求同一个键重试（回包丢失时服务端按原键重放原结果）
            else -> {
                settleFailure(ShareFailure(ShareFailureKind.RETRY, TRANSPORT, GENERATE_FAILED_KEY))
            }
        }
    }

    private fun settleFailure(failure: ShareFailure) {
        mutableState.value = ShareSnapshot(phase = SharePhase.FAILED, failure = failure)
        onGenerated(false)
    }

    @Suppress("CyclomaticComplexMethod") // 错误码逐类
    private fun classify(result: ApiResult.Failure): ShareFailure {
        val code = result.code
        val reason = (result.data["reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        // 服务端存下 0 与 3xxxx 的结果，同键原样重放（createShare 的幂等口径）：3xxxx 之后的请求一律换新键
        val stored = ErrorActionMapper.isBusinessCode(code)
        val key = textKey(code, reason)
        return when {
            (code == AUTH_TAOBAO || code == AUTH_PDD) && reason == AUTH_UNAVAILABLE -> {
                ShareFailure(ShareFailureKind.RETRY, code, key, freshKey = true)
            }

            code == AUTH_TAOBAO || code == AUTH_PDD -> {
                ShareFailure(ShareFailureKind.AUTH, code, key, freshKey = true)
            }

            code in FINAL_CODES || stored -> {
                ShareFailure(ShareFailureKind.FINAL, code, key)
            }

            code == MAINTENANCE || code == IN_FLIGHT || code == ResultSignals.RATE_LIMITED -> {
                ShareFailure(ShareFailureKind.RETRY, code, key)
            }

            else -> {
                ShareFailure(ShareFailureKind.RETRY, code, GENERATE_FAILED_KEY)
            }
        }
    }

    /** error.<code>.<reason> → error.<code>；字典里都没有时用「分享链接生成失败」。 */
    private fun textKey(
        code: Int,
        reason: String?,
    ): String = ErrorActionMapper.resolveTextKey(code, reason) { DefaultTexts.text(it) != null } ?: GENERATE_FAILED_KEY

    private fun startBlock(millis: Long) {
        gate.start(millis)
        gateTimer?.cancel()
        gateTimer =
            scope.launch {
                while (gate.active) delay(gate.remainingMillis())
                val now = mutableState.value
                val failure = now.failure
                if (!left && failure != null) mutableState.value = now.copy(failure = failure.copy(retryBlocked = false))
            }
    }

    private fun updateReady(transform: (ShareSnapshot, ShareMaterialsModel) -> ShareSnapshot) {
        val snap = mutableState.value
        val m = snap.materials ?: return
        if (left || snap.phase != SharePhase.READY) return
        mutableState.value = transform(snap, m)
    }

    private fun updateCopy(transform: (ShareMaterialsModel, ShareCopyState) -> ShareCopyState) =
        updateReady { snap, m ->
            val current = snap.copyState ?: return@updateReady snap
            snap.copy(copyState = transform(m, current))
        }

    companion object {
        const val CREATE_SHARE = "createShare"
        const val GENERATE_FAILED_KEY = "share.generate_failed"

        /** 没有业务码的失败（断网、超时、没有外壳、本地拒绝）。 */
        const val TRANSPORT = -1

        /** 回包到达时账号已换。 */
        const val ACCOUNT_CHANGED = -2

        /** 回包缺必填字段。 */
        const val MALFORMED = -3

        const val AUTH_TAOBAO = 30101
        const val AUTH_PDD = 30111
        const val MAINTENANCE = 50301
        const val IN_FLIGHT = 40901
        private const val AUTH_UNAVAILABLE = "auth_unavailable"

        /** 不可重试：需绑手机、平台拒绝转链、不支持的平台、下架、失效、绑定受限、未成年。 */
        private val FINAL_CODES = setOf(10005, 30121, 30131, 30141, 30143, 30153, 30413)
    }
}
