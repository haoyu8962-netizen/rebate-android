package com.couli.feature.product

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.ErrorActionMapper
import com.couli.core.network.ResultSignals
import com.couli.core.network.RetryAfterGate
import com.couli.core.network.percentEncode
import com.couli.generated.DefaultTexts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/** 基本模式的匿名白名单不含价格走势。由外壳提供现有的补同意入口。 */
class TrendAccess(
    val consented: () -> Boolean,
    val requestConsent: () -> Unit,
)

internal data class TrendState(
    val expanded: Boolean = false,
    val content: TrendContent = TrendContent.Loading,
    val blocked: Boolean = false,
    /** 图上选中的那条记录；null 为最近一条。收起再展开保留，重新加载后回到最近一条。 */
    val selected: Int? = null,
)

internal class PriceTrendController(
    private val scope: CoroutineScope,
    private val config: ProductPageConfig,
    private val access: TrendAccess,
) {
    private val api = config.api
    private val gate = RetryAfterGate(config.clock)
    private val mutable = MutableStateFlow(TrendState())
    val state = mutable.asStateFlow()
    private var timer: Job? = null
    private var epochs = api.epochs()
    private var available = false
    private var closed = false

    /** 正在限流的那次失败。换了身份、刚补同意后展开走势也照它显示，到期给【重试】，不停在加载中。 */
    private var limited: TrendContent.Failed? = null

    @Volatile private var owner: CallOwnership? = null

    fun sync(snapshot: ProductSnapshot) {
        if (closed) return
        available = snapshot.phase == ProductPhase.CONTENT && snapshot.product?.textOf("availability") != "off_shelf"
        val now = api.epochs()
        if (!available || now != epochs) {
            cancel()
            epochs = now
            mutable.value = TrendState(blocked = gate.active)
        }
        if (!available || !state.value.expanded) return
        if (!access.consented()) {
            cancel()
            mutable.value = state.value.copy(content = TrendContent.Consent)
        } else if (state.value.content == TrendContent.Consent) {
            fetch()
        }
    }

    fun toggle() {
        if (closed || !available) return
        val previous = state.value
        mutable.value = previous.copy(expanded = !previous.expanded)
        when {
            previous.expanded -> cancel()
            !access.consented() -> mutable.value = state.value.copy(content = TrendContent.Consent)
            previous.content !is TrendContent.Ready && previous.content != TrendContent.Empty -> fetch()
        }
    }

    fun retry() {
        if (state.value.expanded && state.value.content is TrendContent.Failed) fetch()
    }

    fun select(index: Int) {
        val trend = (state.value.content as? TrendContent.Ready)?.trend ?: return
        mutable.value = state.value.copy(selected = index.coerceIn(trend.points.indices))
    }

    fun leave() {
        closed = true
        cancel()
        timer?.cancel()
    }

    private fun cancel() {
        val previous = owner
        owner = null
        previous?.let(api::cancelOwned)
    }

    /** 限流的禁用期里展开时的样子：给出失败和点不了的【重试】，不停在加载中。 */
    private val limitedState: TrendState
        get() =
            TrendState(
                expanded = true,
                content = state.value.content as? TrendContent.Failed ?: limited ?: TrendContent.Failed(),
                blocked = true,
            )

    private fun fetch() {
        val allowed = !closed && access.consented() && epochs == api.epochs()
        if (!allowed || owner != null) return
        if (gate.active) {
            mutable.value = limitedState
            return
        }
        lateinit var ticket: CallOwnership
        ticket = CallOwnership(epochs) { owner === ticket }
        owner = ticket
        mutable.value = TrendState(expanded = true)
        scope.launch {
            val result =
                api.send(
                    ApiCall(
                        operationId = "getProductPriceTrend",
                        pathParams = mapOf("product_key" to config.productKey),
                        query = "platform=" + percentEncode(config.platform),
                        ownership = ticket,
                    ),
                )
            if (owner !== ticket) return@launch
            val history = content(result)
            val (answer, timeout) =
                if (history is TrendContent.Ready && config.seed != null) {
                    forSeed(history, ticket)
                } else {
                    history to ResultSignals.disableMillis(result)
                }
            if (owner !== ticket) return@launch
            owner = null
            if (epochs != api.epochs() || !access.consented()) {
                mutable.value = TrendState()
                return@launch
            }
            mutable.value = TrendState(expanded = true, content = answer, blocked = timeout > 0L)
            if (timeout > 0L) {
                limited = (answer as? TrendContent.Failed)?.copy(traceId = null)
                block(timeout)
            }
        }
    }

    /** 剪贴板或列表卡的报价不能当作走势里的「当前」。用户展开且确有曲线时才取详情价。
     * 只取分值，不替换商品页的卡片、link_id 或购买上下文。 */
    private suspend fun forSeed(
        history: TrendContent.Ready,
        ticket: CallOwnership,
    ): Pair<TrendContent, Long> {
        if (epochs != api.epochs() || !access.consented()) return TrendContent.Failed() to 0L
        val result =
            api.send(
                ApiCall(
                    operationId = "getProduct",
                    pathParams = mapOf("product_key" to config.productKey),
                    query = config.itemRef?.let { "item_ref=" + percentEncode(it) },
                    ownership = ticket,
                ),
            )
        val answer =
            if (result is ApiResult.Success) {
                val product = result.data as? JsonObject
                val amount = product?.takeIf(config::matches)?.amountFen("final_price_fen")
                if (amount != null) history.copy(detailFen = amount) else TrendContent.Failed(traceId = result.traceId)
            } else {
                content(result)
            }
        return answer to ResultSignals.disableMillis(result)
    }

    private fun block(timeout: Long) {
        gate.start(timeout)
        timer?.cancel()
        timer =
            scope.launch {
                while (gate.active) delay(gate.remainingMillis())
                mutable.value = state.value.copy(blocked = false)
            }
    }

    private fun content(result: ApiResult): TrendContent =
        when (result) {
            is ApiResult.Success -> {
                (result.data as? JsonObject)?.let(::decodeTrend) ?: TrendContent.Failed(traceId = result.traceId)
            }

            is ApiResult.TransportFailure -> {
                TrendContent.Failed(transportKind = result.kind)
            }

            is ApiResult.Failure -> {
                val key =
                    ErrorActionMapper
                        .resolveTextKey(result.code, result.data.textOf("reason")) { DefaultTexts.text(it) != null }
                        ?.takeUnless { ResultSignals.nonForcedUpdate(result) }
                TrendContent.Failed(key ?: ProductDetailController.GENERIC_ERROR_KEY, result.traceId)
            }

            else -> {
                TrendContent.Failed()
            }
        }
}

private fun ProductPageConfig.matches(product: JsonObject): Boolean =
    product.textOf("platform") == platform &&
        product.textOf("product_key") == productKey &&
        product.textOf("availability") != "off_shelf"
