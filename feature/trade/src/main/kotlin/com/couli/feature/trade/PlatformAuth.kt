// 错误码是契约取值（contracts/error-codes.yaml），按码直接写
@file:Suppress("MagicNumber")

package com.couli.feature.trade

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.focus.FocusRequester
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.core.network.ResultSignals
import com.couli.core.network.SessionIdentity
import com.couli.core.tradejump.BaichuanAdapter
import com.couli.core.tradejump.BaichuanLateTokenSink
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** 一次单独的平台授权的结局。有没有授权只看服务端的绑定结果（BR-ID-17 细则「授权结果只以服务端响应为准」）。 */
sealed interface PlatformAuthResult {
    data object Authorized : PlatformAuthResult

    /** 关掉说明、在授权页取消、没完成就回来，或者换了人。 */
    data object Cancelled : PlatformAuthResult

    /** 授权没有成功，可以再来一次。 */
    data object Failed : PlatformAuthResult

    /** 查不到结果（断网、服务出错）。 */
    data object Unknown : PlatformAuthResult

    /** 被限流（42901），[waitMillis] 毫秒后才能再来一次。 */
    data class RateLimited(
        val waitMillis: Long,
    ) : PlatformAuthResult

    /**
     * 服务端说明了为什么不行，再授权一次也没用，由发起的页面按码给说明和出路：站长授权不可用（30101 / 30102 的 auth_unavailable，
     * BR-ID-24）、返利已停用（30153，BR-ID-17）、这个淘宝账号不能用（30103、30151，BR-ID-18、BR-ID-19）。
     */
    data class Refused(
        val code: Int,
        val reason: String? = null,
    ) : PlatformAuthResult
}

/**
 * 不经购买、由用户自己点【去授权】发起的平台授权（分享商品页）：出和购买同一张授权说明，用户同意后取授权地址，淘宝走 [TaobaoAuthFlow]，
 * 拼多多执行 auth_jump、回到前台后查一次绑定状态。不计入自动弹出次数（BR-ID-18），不登记、不执行任何购买待办。
 * 授权外跳许可、前后台与换人的口径同授权管理页（[AuthManageController]）：许可只认用户那一下，进后台即作废；结果只给发起时的那一次登录。
 * 同一时刻只有一次；[authorize] 所在的协程取消（页面离开）就整个作废。只在主线程使用。
 */
@Suppress("LongParameterList", "TooManyFunctions") // 依赖逐项注入；说明、发起、回流与前后台各一个入口
class PlatformAuthController(
    private val api: PageApi,
    private val executor: TradeJumpExecutor,
    private val ports: JumpPorts,
    private val webCode: WebCodeAuthorizer,
    private val baichuan: BaichuanAdapter,
    private val identity: () -> SessionIdentity,
    /** 授权说明出现时同步调（剪贴板的作废出口）。 */
    private val onOverlay: () -> Unit = {},
    /** 后台配置的授权说明，和购买时那一张同一份。 */
    internal val guide: PurchaseGuide = PurchaseGuide.NONE,
    private val keyGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    private class Attempt(
        val platform: String,
        val expired: Boolean,
        val who: SessionIdentity,
        val scope: CoroutineScope,
    ) {
        val result = CompletableDeferred<PlatformAuthResult>()
        val session = TaobaoAuthSession()

        /** 授权外跳许可：每次同意发一张新的，进后台作废。 */
        var permit = 0
        var valid = false

        /** 授权跳转已发起、拉起结果还没回来；之后等回到前台再查。 */
        var jumping = false
        var awaiting = false
        var leftApp = false
    }

    private var current: Attempt? = null

    /** 此刻在前台的授权说明半屏（[PlatformAuthSheet]，每个发起授权的页面各有一个）。 */
    private val fronts = mutableSetOf<Any>()
    private val foreground get() = fronts.isNotEmpty()
    private val mutableSheet = MutableStateFlow<PurchaseDialog.AuthSheet?>(null)
    val sheet: StateFlow<PurchaseDialog.AuthSheet?> = mutableSheet.asStateFlow()

    /** 授权进行中的敏感浮层，口径同 [OpenPurchaseController.authOverlay]。 */
    val overlay: String?
        get() {
            val shown = mutableSheet.value
            return when {
                current?.awaiting == true || shown?.busy == true -> OpenPurchaseController.OVERLAY_AUTH_JUMP
                shown != null -> OpenPurchaseController.OVERLAY_AUTH_SHEET
                else -> null
            }
        }

    /** 出授权说明，等到这一次有了结局才返回。暂时不知道是谁时不开始。[expired]：原来的授权已失效（30102），说明的标题照这个码。 */
    suspend fun authorize(
        platform: String,
        expired: Boolean = false,
    ): PlatformAuthResult {
        val who = identity()
        return when {
            current != null -> PlatformAuthResult.Cancelled
            !who.known || who.account == null -> PlatformAuthResult.Unknown
            else -> coroutineScope { attempt(Attempt(platform, expired, who, this)) }
        }
    }

    private suspend fun attempt(mine: Attempt): PlatformAuthResult {
        current = mine
        mutableSheet.value = PurchaseDialog.AuthSheet(mine.platform, expired = mine.expired)
        onOverlay()
        try {
            return mine.result.await()
        } finally {
            mine.scope.coroutineContext.cancelChildren()
            current = null
            mutableSheet.value = null
        }
    }

    /** 说明里的【去授权】。 */
    fun agree() {
        val mine = current?.takeIf { foreground && mutableSheet.value?.busy == false } ?: return
        if (!isCurrent(mine)) return end(mine, PlatformAuthResult.Cancelled)
        show(mine, busy = true)
        mine.permit += 1
        mine.valid = true
        mine.awaiting = false
        mine.leftApp = false
        val permit = mine.permit
        // 判了取消之后晚到的令牌一律丢弃，用户再点一次【去授权】
        mine.scope.launch(BaichuanLateTokenSink { false }) { run(mine) { jumpAllowed(mine, permit) } }
    }

    /** 关掉说明；授权进行中不能关。 */
    fun dismiss() {
        if (mutableSheet.value?.busy == false) current?.result?.complete(PlatformAuthResult.Cancelled)
    }

    /** [front]：哪一个半屏到了前台。页面切换时新页先到前台、旧页后离开，各记各的。 */
    fun onForeground(front: Any = this) {
        fronts += front
        current?.takeIf { it.awaiting }?.let(::query)
    }

    /** [front] 离开前台；不管还有没有别的半屏在前台，已经发出的许可都作废。 */
    fun onBackground(front: Any = this) {
        fronts -= front
        val mine = current ?: return
        mine.valid = false
        if (mine.jumping || mine.awaiting) mine.leftApp = true
    }

    @Suppress("ReturnCount") // 取授权地址之后逐项短路
    private suspend fun run(
        mine: Attempt,
        canJump: () -> Boolean,
    ) {
        val flow = flow(mine, canJump)
        val answer = flow.authUrl(mine.platform)
        if (!alive(mine)) return end(mine, PlatformAuthResult.Cancelled)
        if (answer !is ApiResult.Success) return end(mine, resultOf(answer))
        val data = answer.data as? JsonObject ?: return end(mine, PlatformAuthResult.Failed)
        // 取授权地址期间进了后台：不从后台拉起，说明回到可点，用户在前台再点
        if (!canJump()) return show(mine, busy = false)
        val jump = data["auth_jump"] as? JsonObject
        if (jump != null) jump(mine, jump, canJump) else bind(mine, flow, data)
    }

    private suspend fun jump(
        mine: Attempt,
        plan: JsonObject,
        canJump: () -> Boolean,
    ) {
        // 发起前就登记「外跳在途」：拉起的回调可能晚于回前台通知
        mine.jumping = true
        val outcome =
            executor.execute(
                plan,
                mine.platform,
                ports.installed(mine.platform),
                identity = null,
                allowed = canJump,
            )
        mine.jumping = false
        val launched = outcome.run.final == JumpTypes.FINAL_OPENED || outcome.run.final == JumpTypes.FINAL_BROWSER
        when {
            !alive(mine) -> end(mine, PlatformAuthResult.Cancelled)
            launched || outcome.stopped -> awaitReturn(mine, returned = !launched || mine.leftApp)
            else -> end(mine, PlatformAuthResult.Failed)
        }
    }

    private suspend fun bind(
        mine: Attempt,
        flow: TaobaoAuthFlow,
        data: JsonObject,
    ) {
        if (flow.pick(mine.platform, data) == null) return end(mine, PlatformAuthResult.Failed)
        when (val outcome = flow.run(mine.platform, data)) {
            TaobaoAuthOutcome.Bound -> end(mine, PlatformAuthResult.Authorized)

            TaobaoAuthOutcome.Cancelled -> end(mine, PlatformAuthResult.Cancelled)

            TaobaoAuthOutcome.Failed -> end(mine, PlatformAuthResult.Failed)

            is TaobaoAuthOutcome.RequestFailed -> end(mine, resultOf(outcome.result))

            // 30104 恢复后要再次拉起时进过后台：不再自动拉起，回到前台查一次
            TaobaoAuthOutcome.Interrupted -> awaitReturn(mine, returned = true)

            // 还没拉起过就不在前台：说明回到可点；离开、换了人就结束
            TaobaoAuthOutcome.Abandoned -> if (alive(mine)) show(mine, busy = false) else end(mine, PlatformAuthResult.Cancelled)
        }
    }

    /** 授权外跳之后等回流：已经回来了就立即查，否则等 [onForeground]。等的时候说明还开着、可以再点或关掉。 */
    private fun awaitReturn(
        mine: Attempt,
        returned: Boolean,
    ) {
        show(mine, busy = false)
        mine.awaiting = true
        if (returned && foreground) query(mine)
    }

    /** 向服务端确认有没有授权：只有 active 算已授权。 */
    private fun query(mine: Attempt) {
        mine.awaiting = false
        mine.leftApp = false
        show(mine, busy = true, confirming = true)
        mine.scope.launch {
            val answer =
                api.send(ApiCall(TradeOperations.LIST_UNION_BINDINGS, ownership = owner(mine), expectedAccount = mine.who.account))
            val items = ((answer as? ApiResult.Success)?.data as? JsonObject)?.get("items") as? JsonArray
            val status = items?.mapNotNull { it as? JsonObject }?.firstOrNull { it.text("platform") == mine.platform }?.text("status")
            val result =
                when {
                    !alive(mine) -> PlatformAuthResult.Cancelled
                    answer !is ApiResult.Success -> resultOf(answer)
                    items == null -> PlatformAuthResult.Unknown
                    status == ACTIVE -> PlatformAuthResult.Authorized
                    status == BLOCKED -> PlatformAuthResult.Refused(REBATE_BLOCKED)
                    else -> PlatformAuthResult.Cancelled
                }
            end(mine, result)
        }
    }

    private fun flow(
        mine: Attempt,
        canJump: () -> Boolean,
    ) = TaobaoAuthFlow(
        api,
        webCode,
        baichuan,
        keyGenerator,
        owner = { owner(mine) },
        // 每一步等待之后、提交 bindings 与重新取授权地址之前：还是发起授权的那一次登录
        alive = { alive(mine) },
        installed = ports::installed,
        canJump = canJump,
        onCredential = { show(mine, busy = true, confirming = true) },
        onRecovery = { show(mine, busy = true) },
        session = mine.session,
        account = mine.who.account,
    )

    private fun show(
        mine: Attempt,
        busy: Boolean,
        confirming: Boolean = false,
    ) {
        if (current === mine) mutableSheet.value = PurchaseDialog.AuthSheet(mine.platform, busy, confirming, mine.expired)
    }

    private fun end(
        mine: Attempt,
        result: PlatformAuthResult,
    ) {
        mine.result.complete(result)
    }

    private fun owner(mine: Attempt) = CallOwnership(api.epochs()) { current === mine }

    private fun alive(mine: Attempt): Boolean = current === mine && isCurrent(mine)

    private fun isCurrent(mine: Attempt): Boolean =
        identity().let { it.known && it.account == mine.who.account && it.loginEpoch == mine.who.loginEpoch }

    private fun jumpAllowed(
        mine: Attempt,
        permit: Int,
    ): Boolean = mine.valid && mine.permit == permit && foreground && alive(mine)

    /** 请求没有给出授权结果：限流带上还要等多久；服务出错、断网是查不到；再授权也没用的带上业务码；其余业务码是授权没有成功。 */
    private fun resultOf(answer: ApiResult): PlatformAuthResult {
        val failure = answer as? ApiResult.Failure ?: return PlatformAuthResult.Unknown
        val code = failure.code
        val reason = failure.data.text("reason")
        return when {
            code == ResultSignals.RATE_LIMITED -> PlatformAuthResult.RateLimited(ResultSignals.disableMillis(failure))
            code in 50_000..59_999 -> PlatformAuthResult.Unknown
            code in REFUSALS -> PlatformAuthResult.Refused(code, reason)
            (code == 30101 || code == 30102) && reason == AUTH_UNAVAILABLE -> PlatformAuthResult.Refused(code, reason)
            else -> PlatformAuthResult.Failed
        }
    }

    private companion object {
        const val ACTIVE = "active"
        const val BLOCKED = "blocked"
        const val AUTH_UNAVAILABLE = "auth_unavailable"
        const val REBATE_BLOCKED = 30153
        val REFUSALS = setOf(30103, 30151, REBATE_BLOCKED)
    }
}

/**
 * [PlatformAuthController] 的授权说明半屏：和购买同一张（同一个组件），放在发起授权的那一页里。关闭后焦点回到 [restoreFocusTo]。
 */
@Composable
fun PlatformAuthSheet(
    controller: PlatformAuthController,
    texts: TradeTexts,
    restoreFocusTo: FocusRequester? = null,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, controller) {
        val front = Any()
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> controller.onForeground(front)
                    Lifecycle.Event.ON_STOP -> controller.onBackground(front)
                    else -> Unit
                }
            }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            controller.onBackground(front)
        }
    }
    val sheet by controller.sheet.collectAsStateWithLifecycle()
    sheet?.let {
        val vars = mapOf("platform_name" to texts.text(TradeKeys.platform(it.platform)))
        AuthSheet(it, AuthSheetActions(controller::dismiss, controller::agree, controller.guide), texts, vars, restoreFocusTo)
    }
}
