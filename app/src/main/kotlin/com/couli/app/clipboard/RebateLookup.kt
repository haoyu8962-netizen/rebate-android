package com.couli.app.clipboard

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.couli.core.clipboard.ClipboardCandidate
import com.couli.core.clipboard.ClipboardCandidates
import com.couli.core.clipboard.ClipboardRules
import com.couli.core.clipboard.ParseAction
import com.couli.core.clipboard.ParseInputService
import com.couli.core.clipboard.ParseResultAction
import com.couli.core.clipboard.ParseRow
import com.couli.core.designsystem.ProductCardMapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal enum class RebatePage { LOOKUP, LESSON, GUIDE }

/** 原文不进路由、磁盘、日志或 SavedState。详情覆盖首页时只留本次已完成的查询。 */
@Suppress("LongParameterList", "TooManyFunctions") // 位置检查、限流与两种下一步动作由剪贴板模块注入；页面的每个动作一个入口。
internal class RebateLookup(
    private val board: AppClipboard,
    private val scope: CoroutineScope,
    private val parser: ParseInputService,
    private val ready: () -> Boolean,
    private val limit: (Long?) -> Unit,
    private val open: (JsonObject) -> Boolean,
    private val similar: (JsonObject) -> Boolean,
    private val atSource: () -> Boolean = board::homeRoot,
) {
    var position = 0
    var page by mutableStateOf<RebatePage?>(null)
        private set
    var platform by mutableStateOf<String?>(null)
        private set
    var input by mutableStateOf("")
        private set
    var loading by mutableStateOf(false)
        private set
    var response by mutableStateOf<ParseAction?>(null)
        private set
    var messageKey by mutableStateOf<String?>(null)
        private set
    var duplicateCount by mutableStateOf(0)
        private set
    var submittedCount by mutableStateOf(0)
        private set

    /** 这次输入的链接超过一次能查的条数，只查了前几条。 */
    var truncated by mutableStateOf(false)
        private set

    private var ticket: Long? = null
    private var work: Job? = null
    private var currentIdentity: (() -> Boolean)? = null
    private var accepted: List<ClipboardCandidate> = emptyList()
    private val trail = mutableListOf<Pair<RebatePage, String?>>()

    fun platforms(): List<String> =
        board.rules().platforms.filter { code ->
            code in SUPPORTED && board.purchaseStatus(code) == ProductCardMapper.PURCHASE_ON
        }

    fun show(
        target: RebatePage,
        shop: String? = null,
    ) {
        if (!atSource() || !board.searchSubmitIdentity().invoke()) return
        if (target == RebatePage.LESSON && shop !in platforms()) return
        page?.takeUnless { it == target }?.let { trail.add(it to platform) }
        if (target == RebatePage.LESSON || page == null) platform = shop
        page = target
    }

    fun back() {
        edit("")
        val target = trail.removeLastOrNull()
        page = target?.first
        platform = target?.second
    }

    fun reset() {
        edit("")
        trail.clear()
        page = null
        platform = null
    }

    fun edit(value: String) {
        ticket?.let(board::dropSearchSubmit)
        ticket = null
        work?.cancel()
        work = null
        loading = false
        position = 0
        input = value
        response = null
        messageKey = null
        duplicateCount = 0
        submittedCount = 0
        truncated = false
        accepted = emptyList()
        currentIdentity = null
    }

    /** 进后台：在途查询与结果作废，页面和输入留着（用户多半是去购物 App 复制链接，回来接着查）。 */
    fun pause() = edit(input)

    fun rulesChanged(updated: ClipboardRules) {
        if (accepted.any { !it.stillAllowed(updated) }) edit(input)
    }

    fun submit() {
        if (page != RebatePage.LOOKUP || loading || !ready()) return
        edit(input)
        val activeRules = board.rules()
        val shares = board.shareDomains()
        val candidate = board.searchSubmitCandidate(input)
        val batch = ClipboardCandidates.batch(input, activeRules, shares)
        val unique = batch.items
        val upload = ClipboardCandidates.uploadOf(unique, input, activeRules, shares)
        if (candidate == null || upload == null || candidate.blocked) {
            messageKey = message(candidate?.blocked == true)
            return
        }
        accepted = unique
        duplicateCount = batch.duplicates
        submittedCount = unique.size
        truncated = batch.tooMany
        val id = board.beginSearchSubmit(board.currentOrigin())
        ticket = id
        currentIdentity = board.searchSubmitIdentity()
        val owner = board.searchSubmitOwnership(id)
        val account = board.searchSubmitAccount()
        loading = true
        work =
            scope.launch {
                try {
                    val result = parser.parse(upload, owner, candidate.title, scene = "search", expectedAccount = account)
                    val owned = !result.dropped && ticket == id && board.stillOwned(id)
                    if (owned && accepted.all { it.stillAllowed(board.rules()) }) {
                        publish(result.action)
                    }
                } finally {
                    if (ticket == id) {
                        board.dropSearchSubmit(id)
                        ticket = null
                        loading = false
                    }
                }
            }
    }

    private fun publish(action: ParseAction?) {
        val failures = action?.rows.orEmpty().mapNotNull { it.errorCode }
        if (action?.actionRaw == ParseResultAction.FORCE_UPDATE || ParseResultAction.FORCE_UPDATE_CODE in failures) {
            board.onForceUpdate()
            return
        }
        if (action?.actionRaw == ParseResultAction.RETRY_AFTER || ParseResultAction.RATE_LIMITED in failures) limit(action?.disableMs)
        response = action
        if (action == null) messageKey = ParseInputService.NETWORK_TEXT_KEY
    }

    fun rows(): List<ParseRow> {
        val result = response ?: return emptyList()
        return result.card?.let { listOf(ParseRow(it, null, null)) } ?: result.rows
    }

    fun viewCard(card: JsonObject): Boolean = current(card) && board.canViewProduct(card) && open(card)

    /** 无返利的商品不出卡，只给【搜相似商品】（BR-PRICE-08 细则「无返利不出卡」）：同平台、原样标题。 */
    fun searchSimilar(card: JsonObject): Boolean = current(card) && similar(card)

    /** [card] 是本次查询的结果，账号、规则与所在页面都没变。看详情、搜相似不发识别请求，不受限流影响。 */
    private fun current(card: JsonObject): Boolean {
        val active = page == RebatePage.LOOKUP && !loading && atSource()
        if (!active || currentIdentity?.invoke() != true) return false
        val allowed = accepted.isNotEmpty() && accepted.all { it.stillAllowed(board.rules()) }
        return allowed && rows().any { it.card === card && it.errorCode == null }
    }

    private companion object {
        val SUPPORTED = setOf("taobao", "jd", "pdd")
    }
}

// 详情浏览与购买分开校验。浏览无须购买按钮，过期或下架的卡不可继续。
internal fun AppClipboard.canViewProduct(card: JsonObject): Boolean {
    val status = purchaseStatusOf(card)
    val available = (card["availability"] as? JsonPrimitive)?.content == "ok"
    val hasIdentity = listOf("product_key", "platform").all { !(card[it] as? JsonPrimitive)?.content.isNullOrBlank() }
    val live = status != ProductCardMapper.PURCHASE_NOT_LAUNCHED && status != ProductCardMapper.PURCHASE_MAINTENANCE
    return live && available && hasIdentity
}

private fun message(blocked: Boolean) = if (blocked) "error.42901" else "error.30132"
