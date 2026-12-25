package com.couli.feature.product

import com.couli.core.designsystem.ProductCardMapper
import com.couli.core.designsystem.ProductDetailState
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.ErrorActionMapper
import com.couli.core.network.ResultSignals
import com.couli.core.network.RetryAfterGate
import com.couli.generated.DefaultTexts
import java.text.BreakIterator
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal enum class FeedbackReason(
    val raw: String,
) {
    PRICE("price"),
    REBATE("rebate"),
    INFO("info"),
    OTHER("other"),
}

internal data class FeedbackState(
    val available: Boolean = false,
    val open: Boolean = false,
    val reason: FeedbackReason? = null,
    val note: String = "",
    val sending: Boolean = false,
    val refreshing: Boolean = false,
    val blocked: Boolean = false,
    val error: String? = null,
) {
    val canSubmit get() = open && reason != null && !sending && !refreshing && !blocked
}

private const val NOTE_LIMIT = 100
private const val LINK_EXPIRED = 30144
private const val UNAVAILABLE = 30145
private const val RATE_ERROR = "error.42901"

internal fun String.noteLength(): Int = codePointCount(0, length)

private fun String.limitedNote(): String {
    if (noteLength() <= NOTE_LIMIT) return this
    val end = offsetByCodePoints(0, NOTE_LIMIT)
    // 接口按码点计数，但截断点落在组合表情中间时要退到整个表情前。
    val boundaries = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(this@limitedNote) }
    return substring(0, if (boundaries.isBoundary(end)) end else boundaries.preceding(end))
}

private fun JsonObject.fen(key: String): Long? = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull

private fun ProductSnapshot.feedbackProduct(): JsonObject? =
    product?.takeIf {
        phase == ProductPhase.CONTENT && it.textOf("availability") != "off_shelf" &&
            !it.textOf("platform").isNullOrBlank() && !it.textOf("link_id").isNullOrBlank() &&
            !it.textOf("quoted_at").isNullOrBlank() && it.fen("final_price_fen") != null
    }

/** 只取页面显示的单一金额。区间不能任选一端当成用户看到的返利。 */
private fun ProductSnapshot.quote(page: ProductPageConfig): JsonObject? {
    val product = feedbackProduct()
    val detail = view
    if (product == null || detail == null) return null
    val card = ProductCardMapper.map(product, page.texts, page.displayClock(), detail.buyEnabled, detail.purchaseStatus) {}.data
    val shown =
        !detail.publicMode && !card.priceUnavailable && card.displayedRebate.singleAmount != null &&
            product.textOf("no_rebate_cause") != "price_compare"
    return buildJsonObject {
        put("platform", product.getValue("platform"))
        page.itemRef?.takeIf(String::isNotBlank)?.let { put("item_ref", it) }
        put("link_id", product.getValue("link_id"))
        put("shown_final_price_fen", product.getValue("final_price_fen"))
        put("shown_rebate_fen", if (shown) product.getValue("rebate_min_fen") else JsonNull)
        put("quoted_at", product.getValue("quoted_at"))
    }
}

/** 草稿、报价和幂等键只在本次半屏内存活，限频和服务端关闭则跟随详情页。 */
internal class ProductFeedbackController(
    private val detail: ProductDetailController,
    private val scope: CoroutineScope,
    private val config: () -> ProductPageConfig,
) {
    private val mutable = MutableStateFlow(FeedbackState())
    val state = mutable.asStateFlow()
    private val messages = Channel<String>(Channel.BUFFERED)
    val notices = messages.receiveAsFlow()
    private val gate = RetryAfterGate(config().clock)
    private var timer: Job? = null
    private var disabled = false
    private var left = false
    private var quote: JsonObject? = null
    private var previousBody: String? = null
    private var previousKey: String? = null
    private var owner: CallOwnership? = null

    @Volatile private var session = 0L

    /** 打开这张半屏时的登录世代：之后换了登录，草稿、报价与在途提交一起作废，不留给下一个人。 */
    private var openedBy = 0L

    fun syncAccess() {
        val allowed =
            !left && !disabled && config().feedbackEnabled() &&
                config().context().textOf("privacy") == ProductDetailState.PRIVACY_CONSENTED &&
                detail.state.value.feedbackProduct() != null
        if (mutable.value.open && (!allowed || !showable)) discard()
        mutable.value = mutable.value.copy(available = allowed)
    }

    /** 半屏此刻可以画：开着，而且还是打开它的那次登录。 */
    val showable: Boolean get() = mutable.value.open && config().loginEpoch() == openedBy

    fun open() {
        syncAccess()
        if (!mutable.value.available || mutable.value.open) return
        quote = detail.state.value.quote(config()) ?: return
        openedBy = config().loginEpoch()
        mutable.value = FeedbackState(available = true, open = true, blocked = gate.active, error = RATE_ERROR.takeIf { gate.active })
    }

    fun edit(
        note: String = mutable.value.note,
        reason: FeedbackReason? = mutable.value.reason,
    ) {
        if (!showable) return syncAccess()
        val now = mutable.value
        if (!now.sending) mutable.value = now.copy(reason = reason, note = note.limitedNote())
    }

    fun dismiss() {
        if (!mutable.value.sending) discard()
    }

    fun leave() {
        left = true
        timer?.cancel()
        discard()
    }

    private fun discard(notice: String? = null) {
        session++
        val pending = owner
        owner = null
        pending?.let(config().api::cancelOwned)
        quote = null
        previousBody = null
        previousKey = null
        mutable.value = FeedbackState(available = mutable.value.available && !disabled && !left)
        if (notice != null) messages.trySend(notice)
    }

    fun submit() {
        syncAccess()
        val now = mutable.value
        if (!now.canSubmit || gate.active) return
        val frozen = quote ?: return refresh()
        val note = now.note.trim().ifEmpty { null }
        val body =
            buildJsonObject {
                frozen.forEach { (key, value) -> put(key, value) }
                put("reason", checkNotNull(now.reason).raw)
                put("note", JsonPrimitive(note))
            }.toString()
        if (body != previousBody) {
            previousBody = body
            previousKey = UUID.randomUUID().toString()
        }
        val page = config()
        val attempt = session
        val login = openedBy
        val ownership = CallOwnership(page.api.epochs()) { session == attempt && page.loginEpoch() == login }
        owner = ownership
        val call =
            ApiCall(
                operationId = "submitProductFeedback",
                pathParams = mapOf("product_key" to page.productKey),
                body = body,
                idempotencyKey = previousKey,
                ownership = ownership,
            )
        mutable.value = now.copy(sending = true, error = null)
        scope.launch {
            if (owner !== ownership) return@launch
            val result = page.api.send(call)
            syncAccess()
            if (owner !== ownership) return@launch
            owner = null
            settle(result)
        }
    }

    private fun settle(result: ApiResult) {
        val code = (result as? ApiResult.Failure)?.code
        when {
            result is ApiResult.Success -> {
                discard("feedback.sent")
            }

            code == UNAVAILABLE -> {
                disabled = true
                discard("error.30145")
            }

            code == LINK_EXPIRED -> {
                refresh()
            }

            else -> {
                failed(result)
            }
        }
    }

    private fun failed(result: ApiResult?) {
        val millis = result?.let(ResultSignals::disableMillis) ?: 0L
        mutable.value = mutable.value.copy(sending = false, refreshing = false, error = feedbackError(result), blocked = millis > 0)
        if (millis <= 0) return
        gate.start(millis)
        timer?.cancel()
        timer =
            scope.launch {
                while (gate.active) delay(gate.remainingMillis())
                val now = mutable.value
                mutable.value = now.copy(blocked = false, error = now.error?.takeUnless { it == RATE_ERROR })
            }
    }

    /** 换链失败时保留草稿，下次点提交先重取，绝不重发失效链接。 */
    private fun refresh() {
        val attempt = session
        quote = null
        mutable.value = mutable.value.copy(sending = false, refreshing = true, error = "error.30144")
        detail.refreshCard({ _, fresh -> fresh }) { result ->
            if (session != attempt) return@refreshCard
            syncAccess()
            if (session != attempt) return@refreshCard
            if (result is ApiResult.Success) {
                quote = detail.state.value.quote(config())
                // 新链接已就绪，「正在重新获取」不能还留在可点的【提交】上方
                mutable.value = mutable.value.copy(refreshing = false, error = null)
            } else {
                failed(result)
            }
        }
    }
}

private fun feedbackError(result: ApiResult?): String {
    val generic = ProductDetailController.GENERIC_ERROR_KEY
    return when {
        result is ApiResult.TransportFailure -> "state.timeout"
        result !is ApiResult.Failure || ResultSignals.nonForcedUpdate(result) -> generic
        else -> ErrorActionMapper.resolveTextKey(result.code, result.data.textOf("reason")) { DefaultTexts.text(it) != null } ?: generic
    }
}
