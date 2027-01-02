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

    /** 没授权或授权失效（30101 / 30102 / 30111）：【去授权】，服务端确认已授权后用新键接着生成；没有【重试】。 */
    AUTH,

    /** 不可重试（下架、失效、平台不支持、未成年…）：只有【知道了】。 */
    FINAL,

    /** 授权服务暂时不可用（30101 / 30102 的 auth_unavailable，BR-ID-24）。 */
    UNAVAILABLE,

    /** 这个平台的返利已被停用（30153，BR-ATTR-10）。 */
    BLOCKED,

    /** 这个淘宝账号不能用来拿返利（30103、30151，BR-ID-18、BR-ID-19）：再授权也没用，找客服。 */
    ACCOUNT_REFUSED,
}

/**
 * 一次生成失败：[textKey] 由页面取字典（{platform_name} 由页面填）；[retryBlocked] 为 42901 限时禁用中；[freshKey] 为下次请求要换新幂等键
 * （服务端已存下这次的 3xxxx 结果、同键会原样重放，或授权后重新请求，契约 createShare）。
 */
data class ShareFailure(
    val kind: ShareFailureKind,
    val code: Int,
    val textKey: String,
    val retryBlocked: Boolean = false,
    val freshKey: Boolean = false,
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
 *   （同键会原样重放）与授权后重新请求换新键；得知返利停用之后，之前发过的键不再用；退出后再进入是新的执行器、新的键。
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
    /** 此刻是第几次登录（同一个人退出再登录也算另一次）；结果只给发起时的那一次登录。 */
    private val session: () -> Any? = { null },
    private val keyGenerator: () -> String = { UUID.randomUUID().toString() },
    /** 进程被回收后恢复本页时沿用的键（同一页面实例；保存在回退栈条目的状态里）。 */
    restoredKey: String? = null,
    /** 新键生成时交给页面保存（进程恢复后沿用）；null：存着的键不再用，页面删掉它。 */
    private val onKey: (String?) -> Unit = {},
    /** 每次生成有了结果（成功或失败）调一次；离开后迟到的回包不算。 */
    private val onGenerated: (Boolean) -> Unit = {},
    /** 【去授权】由谁执行；没有给时不能在本页授权。 */
    private val authorizer: () -> ShareAuthorizer? = { null },
    /** 授权没有完成时调一次（已经离开、换了人的不算）。 */
    private val onNotAuthorized: (ShareAuthOutcome) -> Unit = {},
    /** 这张图能不能勾选（已经加载好）；已经勾上的随时能取消。图片有了新结果时调 [imagesChanged]。 */
    private val imageReady: (String) -> Boolean = { true },
    /** 服务端对这个平台的返利有了明确答复：true 为停用（30153），false 为生成成功或确认已授权；断网、出错、别的失败都不算。 */
    private val onRebate: (stopped: Boolean) -> Unit = {},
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
    private var authorizing: Job? = null

    /** 用户自己动过选择；之后加载好的默认图不再自动勾上。 */
    private var picked = false

    /** 在途的这一步发出之后才得知返利停用：它再回来说成功，也不能当作停用之后的成功。 */
    private var overtaken = false

    private val mutableState = MutableStateFlow(ShareSnapshot())
    val state: StateFlow<ShareSnapshot> = mutableState.asStateFlow()

    /** 当前幂等键（单测与恢复用）；已经不再用、还没发新的为 null。 */
    val idempotencyKey: String? get() = key

    /** 实际发出的次数（单测观察）。 */
    var sends: Int = 0
        private set

    /** 进页生成（只第一次有效）。 */
    fun start() {
        if (left || seq > 0L) return
        send(fresh = key == null)
    }

    /** 【重试】：只给可以重试的失败，且不在 42901 禁用期时发；返回是否发出。 */
    fun retry(): Boolean {
        val snap = mutableState.value
        val failure =
            snap.failure?.takeIf {
                !left && snap.phase == SharePhase.FAILED && !gate.active && it.kind == ShareFailureKind.RETRY
            }
        failure?.let { send(fresh = it.freshKey || key == null) }
        return failure != null
    }

    /**
     * 【去授权】：返回这一下是否发起了授权。服务端确认已授权、还在本页、还是同一次登录，才用新键接着生成一次；再授权也没用的
     * 换成它自己的说明和出路；其余结局停在原处，可以再点（被限流的等到时间才行）。进行中的重复点击不算。
     */
    fun authorize(): Boolean {
        val snap = mutableState.value
        val target = authorizer()
        val needed = snap.failure?.takeIf { snap.phase == SharePhase.FAILED && it.kind == ShareFailureKind.AUTH }
        val busy = left || gate.active || authorizing?.isActive == true
        if (busy || needed == null || target == null) return false
        val attempt = seq
        val who = account() to session()
        overtaken = false
        authorizing =
            scope.launch {
                val outcome = target.authorize(request.platform, expired = needed.code == AUTH_EXPIRED)
                authorizing = null
                if (left || seq != attempt || who != account() to session()) return@launch
                settleAuthorization(outcome, needed)
            }
        return true
    }

    private fun settleAuthorization(
        outcome: ShareAuthOutcome,
        needed: ShareFailure,
    ) {
        when (outcome) {
            ShareAuthOutcome.Authorized -> {
                if (!overtaken) onRebate(false)
                send(fresh = true)
            }

            // 没有再生成，不算一次生成结果
            is ShareAuthOutcome.Refused -> {
                fail(classify(outcome.code, outcome.reason))
                if (outcome.code == REBATE_BLOCKED) onRebate(true)
            }

            is ShareAuthOutcome.RateLimited -> {
                fail(needed.copy(retryBlocked = true))
                startBlock(outcome.waitMillis)
                onNotAuthorized(outcome)
            }

            else -> {
                onNotAuthorized(outcome)
            }
        }
    }

    /**
     * 得知这个平台的返利已停用（30153，不管是哪一页问出来的；BR-ID-17、BR-ATTR-10）：已经生成的物料作废，换成停用的说明和出路。
     * 没有物料的页不动：在途的等它自己的结果，失败的照旧可以再问服务端。停用之前的键不再用（同键只会重放当时的结果），再问就用新键。
     */
    fun stop() {
        overtaken = true
        dropKey()
        if (!left && mutableState.value.phase == SharePhase.READY) fail(classify(REBATE_BLOCKED, null))
    }

    /** 页面出栈（同步出口）：作废在途请求并取消传输；之后迟到的回包一律丢弃。 */
    fun leave() {
        left = true
        current = null
        owner?.let(api::cancelOwned)
        owner = null
        gateTimer?.cancel()
        gateTimer = null
        authorizing?.cancel()
        authorizing = null
    }

    // ---------------------------------------------------------------- 选择与预览（F4 / F5）

    /** 有图片加载好或加载失败了：用户还没动过选择时，默认那几张里加载好的才算选中。 */
    fun imagesChanged() = updateReady { snap, m -> if (picked) snap else snap.copy(selection = defaults(m)) }

    private fun defaults(materials: ShareMaterialsModel): List<Int> =
        ShareSelection.initial(materials.tiles.size, materials.posterUrl != null).filter(selectable(materials))

    fun toggleImage(index: Int) =
        updateReady { snap, m ->
            val allowed = index in snap.selection || selectable(m)(index)
            if (allowed) picked = true
            if (allowed) snap.copy(selection = ShareSelection.toggle(snap.selection, index, m.tiles.size)) else snap
        }

    fun moveImage(
        index: Int,
        direction: Int,
    ) = updateReady { snap, _ ->
        picked = true
        snap.copy(selection = ShareSelection.move(snap.selection, index, direction))
    }

    fun selectAll() =
        updateReady { snap, m ->
            picked = true
            snap.copy(selection = ShareSelection.selectAll(snap.selection, m.tiles.size, selectable(m)))
        }

    private fun selectable(materials: ShareMaterialsModel): (Int) -> Boolean =
        { index ->
            materials.tiles.getOrNull(index)?.let { imageReady(it.url) } == true
        }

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

    fun collapseEditor() = updateCopy(ShareCopy::collapseEditor)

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
        overtaken = false
        owner?.let(api::cancelOwned)
        mutableState.value = ShareSnapshot(phase = SharePhase.GENERATING)
        val started = account()
        val login = session()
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
            // 只接受发起时的那一次登录：中途换了账号或重新登录，这份结果不属于现在的人，丢弃，下次用新键重新生成
            if (account() != started || session() != login) {
                settleFailure(ShareFailure(ShareFailureKind.RETRY, ACCOUNT_CHANGED, GENERATE_FAILED_KEY, freshKey = true))
                return@launch
            }
            settle(result)
        }
    }

    private fun settle(result: ApiResult) {
        when (result) {
            is ApiResult.Success -> {
                val materials = (result.data as? JsonObject)?.let { ShareMaterialsModel.parse(it, request.platform) }
                if (materials == null) {
                    // 回包缺必填字段：不展示半份物料（BR-ATTR-10「不出半份结果」），重试换新键
                    settleFailure(ShareFailure(ShareFailureKind.RETRY, MALFORMED, GENERATE_FAILED_KEY, freshKey = true))
                } else if (overtaken) {
                    settleFailure(classify(REBATE_BLOCKED, null))
                } else {
                    mutableState.value =
                        ShareSnapshot(
                            phase = SharePhase.READY,
                            materials = materials,
                            selection = defaults(materials),
                            copyState = ShareCopy.initial(materials),
                        )
                    onRebate(false)
                    onGenerated(true)
                }
            }

            is ApiResult.Failure -> {
                val millis = ResultSignals.disableMillis(result)
                settleFailure(classify(result).copy(retryBlocked = millis > 0))
                if (millis > 0) startBlock(millis)
                if (result.code == REBATE_BLOCKED) onRebate(true)
            }

            // 断网、超时、没有外壳、本地拒绝（没发出）、会话已结束：同一请求同一个键重试（回包丢失时服务端按原键重放原结果）
            else -> {
                settleFailure(ShareFailure(ShareFailureKind.RETRY, TRANSPORT, GENERATE_FAILED_KEY))
            }
        }
    }

    /** 服务端按这把键存下了结果（3xxxx）、或者下次要换新键的：这把键不再用，进程重启后也是新的请求；结果不明的留着。 */
    private fun settleFailure(failure: ShareFailure) {
        if (failure.freshKey || ErrorActionMapper.isBusinessCode(failure.code)) dropKey()
        fail(failure)
        onGenerated(false)
    }

    /** 这把键不再用：手里的和页面存着的一起清掉，下次是新的请求。 */
    private fun dropKey() {
        key = null
        onKey(null)
    }

    private fun fail(failure: ShareFailure) {
        mutableState.value = ShareSnapshot(phase = SharePhase.FAILED, failure = failure)
    }

    private fun classify(result: ApiResult.Failure): ShareFailure =
        classify(result.code, (result.data["reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content)

    @Suppress("CyclomaticComplexMethod") // 错误码逐类
    private fun classify(
        code: Int,
        reason: String?,
    ): ShareFailure {
        // 服务端存下 0 与 3xxxx 的结果，同键原样重放（createShare 的幂等口径）：3xxxx 之后的请求一律换新键
        val stored = ErrorActionMapper.isBusinessCode(code)
        val key = textKey(code, reason)
        return when {
            (code == AUTH_TAOBAO || code == AUTH_EXPIRED) && reason == AUTH_UNAVAILABLE -> {
                ShareFailure(ShareFailureKind.UNAVAILABLE, code, key)
            }

            code == REBATE_BLOCKED -> {
                ShareFailure(ShareFailureKind.BLOCKED, code, key)
            }

            code == CHANNEL_RESTRICTED -> {
                ShareFailure(ShareFailureKind.ACCOUNT_REFUSED, code, key)
            }

            code == ACCOUNT_TAKEN -> {
                // 表 A 的原句说的是「本次购买」，这里用不提购买的那一句
                ShareFailure(ShareFailureKind.ACCOUNT_REFUSED, code, textKey(code, NOT_BUYING))
            }

            code == AUTH_TAOBAO || code == AUTH_EXPIRED || code == AUTH_PDD -> {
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
        const val AUTH_EXPIRED = 30102
        const val AUTH_PDD = 30111

        /** 这个平台的返利已被停用。 */
        const val REBATE_BLOCKED = 30153

        /** 这个淘宝账号的推广被限制、已经绑定在别的账号上。 */
        const val CHANNEL_RESTRICTED = 30103
        const val ACCOUNT_TAKEN = 30151
        const val MAINTENANCE = 50301
        const val IN_FLIGHT = 40901
        private const val AUTH_UNAVAILABLE = "auth_unavailable"

        /** 不在购买时用的那一句（BR-TEXT-14 表 B 的场景子键）。 */
        private const val NOT_BUYING = "auth_manage"

        /** 不可重试：需绑手机、平台拒绝转链、不支持的平台、下架、失效、未成年。 */
        private val FINAL_CODES = setOf(10005, 30121, 30131, 30141, 30143, 30413)
    }
}
