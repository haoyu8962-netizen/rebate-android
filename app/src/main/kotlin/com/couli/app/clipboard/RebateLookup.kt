package com.couli.app.clipboard

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.couli.core.clipboard.CandidateExtractor
import com.couli.core.clipboard.ClipboardCandidate
import com.couli.core.clipboard.ClipboardCandidates
import com.couli.core.clipboard.ClipboardClassifier
import com.couli.core.clipboard.ClipboardRules
import com.couli.core.clipboard.ParseAction
import com.couli.core.clipboard.ParseFailure
import com.couli.core.clipboard.ParseInputService
import com.couli.core.clipboard.ParseNotice
import com.couli.core.clipboard.ParseNotices
import com.couli.core.clipboard.ParseResultAction
import com.couli.core.clipboard.ParseRow
import com.couli.core.designsystem.ProductCardMapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal enum class RebatePage { LOOKUP, LESSON, GUIDE, CHAPTER }

/** 新手指南的进度：只在本次运行的内存里，不存本机、不上传；换账号或退出登录就清空，游客登录后保留。 */
internal class GuideProgress(
    private val account: () -> String?,
) {
    var read by mutableStateOf(emptySet<Int>())
        private set

    /** 最近打开、还没标已读的一课。 */
    var recent by mutableStateOf<Int?>(null)
        private set
    private var owner: String? = null

    fun open(chapter: Int) {
        sync()
        recent = chapter.takeUnless { it in read }
    }

    fun finish(chapter: Int) {
        sync()
        read = read + chapter
        if (recent == chapter) recent = null
    }

    fun sync() {
        val current = account()
        if (owner != null && owner != current) {
            read = emptySet()
            recent = null
        }
        owner = current
    }
}

/** 查到的一条：[notice] 为 null 时照 [card] 出卡，否则不出卡、只说这一句。 */
data class LookupItem(
    /** 是用户提交的第几条，从 1 数；对不上原文时为 null。 */
    val number: Int?,
    val card: JsonObject?,
    val notice: ParseNotice?,
    val title: String?,
    val platform: String?,
    /** 【用商品名搜索】带过去的词；原文里没有商品名时为 null。 */
    val prefill: String?,
) {
    /** 说的是这件商品买不了（已下架、暂无返利、转不了链），不是没认出来或没查成。 */
    internal val unbuyable: Boolean get() = notice?.let(ParseNotices::productCode) != null
}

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
    private val account: () -> String? = board::searchSubmitAccount,
) {
    var position = 0
    var page by mutableStateOf<RebatePage?>(null)
        private set
    var platform by mutableStateOf<String?>(null)
        private set

    /** 正在看（或刚看过）第几课，从 0 数。回到目录后留着，用来把焦点还给那一行。 */
    var chapter by mutableStateOf<Int?>(null)
        private set
    var guidePosition = 0

    /** 刚从课时页回到目录：焦点要还给那一课。从别处回到目录时不动，免得把页面拉走。 */
    private var landing = false
    val progress = GuideProgress(account)
    var input by mutableStateOf("")
        private set
    var loading by mutableStateOf(false)
        private set
    var response by mutableStateOf<ParseAction?>(null)
        private set

    /** 没发请求就有结论的错误码（认不出、平台关着、限流中）。 */
    private var localCode by mutableStateOf<Int?>(null)
    val messageKey: String? get() = localCode?.let { "error.$it" }

    /** 有结果时点了粘贴、剪贴板里没有文字：结果上方只多那一句。 */
    var pastedNothing by mutableStateOf(false)
        private set

    /** 请求没拿到结果：断网还是超时。 */
    var failure by mutableStateOf<ParseFailure?>(null)
        private set
    var duplicateCount by mutableStateOf(0)
        private set
    var submittedCount by mutableStateOf(0)
        private set

    /** 这次输入的链接超过一次能查的条数，只查了前几条。 */
    var truncated by mutableStateOf(false)
        private set

    /** 这次提交的每一条，含重复的和认不出的。 */
    var entries by mutableStateOf<List<ClipboardCandidates.Entry>>(emptyList())
        private set

    private var ticket: Long? = null
    private var work: Job? = null
    private var currentIdentity: (() -> Boolean)? = null
    private var accepted: List<ClipboardCandidate> = emptyList()

    /** 从课程去练习时的身份；身份没变，练完回来还在这一课。 */
    private var practising: (() -> Boolean)? = null

    /** 这次练习是游客去的：去的页面会先要求登录，登录完回来还在这一课。 */
    private var guestPractice = false
    private val trail = mutableListOf<Pair<RebatePage, String?>>()

    /** 打开指南或教程时首页上已有的提示：用户看过了，不因为它们关掉课程。 */
    private var seenNotices: Set<Long> = emptySet()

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
        progress.sync()
        practising = null
        landing = false
        if (page == null) {
            forgetGuide()
            seenNotices = homeNotices(board.prompt.value, board.result.value)
        }
        page?.takeUnless { it == target }?.let { trail.add(it to platform) }
        if (target == RebatePage.LESSON || page == null) platform = shop
        page = target
    }

    fun openChapter(index: Int) {
        show(RebatePage.CHAPTER)
        if (page != RebatePage.CHAPTER) return
        chapter = index
        progress.open(index)
    }

    /** 读完当前这一课是否就该回目录：最后一课，或读完它五课就全读完。 */
    fun endsGuide(total: Int): Boolean {
        val current = chapter ?: return true
        return current >= total - 1 || (current !in progress.read && progress.read.size + 1 >= total)
    }

    /** 【标为已读】：接着看下一课，或回目录。 */
    fun advance(total: Int) {
        val current = chapter?.takeIf { page == RebatePage.CHAPTER } ?: return
        val done = endsGuide(total)
        progress.finish(current)
        if (done) back() else openChapter(current + 1)
    }

    /** 从课程或平台教程去别的页面练习。[go] 返回有没有打开；没打开就停在原处。 */
    fun practice(go: () -> Boolean): Boolean {
        if (!atSource()) return false
        practising = board.searchSubmitIdentity()
        guestPractice = account() == null
        return go().also { if (!it) practising = null }
    }

    /** 试搜：带着示例词打开搜索页，不带原商品。 */
    fun trySearch(
        query: String,
        shop: String?,
    ): Boolean {
        val fields = listOfNotNull("title" to query, shop?.let { "platform" to it })
        return practice { similar(JsonObject(fields.associate { (name, value) -> name to JsonPrimitive(value) })) }
    }

    /** 课程页重新在首页最前面：练习到此为止，之后再去别的页面就照常关掉。 */
    fun returned() {
        if (atSource()) practising = null
    }

    /** 目录显示时问一次：焦点要不要落到刚才那一课。 */
    fun takeLanding(): Boolean = landing.also { landing = false }

    private fun forgetGuide() {
        chapter = null
        landing = false
        guidePosition = 0
    }

    fun back() {
        edit("")
        practising = null
        val target = trail.removeLastOrNull()
        landing = page == RebatePage.CHAPTER && target?.first == RebatePage.GUIDE
        page = target?.first
        platform = target?.second
    }

    fun reset() {
        edit("")
        progress.sync()
        // 练习去的页面盖在课程上面，回来接着看；换了账号或撤回同意照常关掉
        if (practising?.invoke() == true || signedInWhilePractising()) return
        close()
    }

    /** 游客练习途中登录了：改认新账号，之后退出或换号照常关掉。 */
    private fun signedInWhilePractising(): Boolean {
        if (practising == null || !guestPractice || account() == null) return false
        guestPractice = false
        val member = board.searchSubmitIdentity()
        practising = member
        return member()
    }

    /** 首页有了新提示（分享进来的商品、认不出的分享、邀请码）：课程和教程让开，露出提示。已读进度和最近看的一课留着。 */
    fun makeWay(
        prompt: ClipboardPrompt?,
        result: ClipboardResult?,
    ) {
        if (page == null || page == RebatePage.LOOKUP) return
        if ((homeNotices(prompt, result) - seenNotices).isNotEmpty()) close()
    }

    /** 只在首页内容里显示、会被课程页盖住的提示。两类编号各自计数，用正负号分开。 */
    private fun homeNotices(
        prompt: ClipboardPrompt?,
        result: ClipboardResult?,
    ): Set<Long> {
        val unrecognized = (result as? ClipboardResult.Unrecognized)?.takeIf { AppClipboard.isHomeOrigin(it.origin) }
        return setOfNotNull(prompt?.id, unrecognized?.let { -it.id })
    }

    private fun close() {
        practising = null
        forgetGuide()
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
        localCode = null
        pastedNothing = false
        failure = null
        entries = emptyList()
        duplicateCount = 0
        submittedCount = 0
        truncated = false
        accepted = emptyList()
        currentIdentity = null
    }

    /** 一次查询的输入、结果与它属于谁。页面会被搜索页盖掉重建的（分享中心），离开前留一份，回来摆上。 */
    @Suppress("LongParameterList") // 一次查询的状态逐项
    class Answer internal constructor(
        internal val input: String,
        internal val response: ParseAction?,
        internal val localCode: Int?,
        internal val failure: ParseFailure?,
        internal val entries: List<ClipboardCandidates.Entry>,
        internal val counts: Pair<Int, Int>,
        internal val truncated: Boolean,
        internal val accepted: List<ClipboardCandidate>,
        internal val identity: (() -> Boolean)?,
    )

    fun answer() =
        Answer(input, response, localCode, failure, entries, duplicateCount to submittedCount, truncated, accepted, currentIdentity)

    /** 摆回 [saved]，不重新识别。期间平台的识别被关掉的不摆。 */
    fun resume(saved: Answer) {
        edit(saved.input)
        page = RebatePage.LOOKUP
        if (saved.accepted.any { !it.stillAllowed(board.rules()) }) return
        response = saved.response
        localCode = saved.localCode
        failure = saved.failure
        entries = saved.entries
        duplicateCount = saved.counts.first
        submittedCount = saved.counts.second
        truncated = saved.truncated
        accepted = saved.accepted
        currentIdentity = saved.identity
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
            localCode = refusal(candidate?.blocked == true, shares)
            // 平台的识别关着：链接不上传，标题仍可带去搜索
            if (localCode == ParseResultAction.UNSUPPORTED) entries = batch.entries
            return
        }
        accepted = unique
        duplicateCount = batch.duplicates
        submittedCount = unique.size
        truncated = batch.tooMany
        entries = batch.entries
        val id = board.beginSearchSubmit(board.currentOrigin())
        ticket = id
        currentIdentity = board.searchSubmitIdentity()
        val owner = board.searchSubmitOwnership(id)
        val account = board.searchSubmitAccount()
        val session = board.unbuyable?.session()
        loading = true
        work =
            scope.launch {
                try {
                    val result = parser.parse(upload, owner, candidate.title, scene = "search", expectedAccount = account)
                    val owned = !result.dropped && ticket == id && board.stillOwned(id)
                    if (owned && accepted.all { it.stillAllowed(board.rules()) }) {
                        publish(result.action, result.failure)
                        board.rememberUnbuyable(items(), session)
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

    /** 没有上传时说哪一句。输入里有商品，只是这个平台的识别被后台关着，说不支持（BR-ID-16 细则「服务端开关」）。 */
    private fun refusal(
        blocked: Boolean,
        shares: List<String>,
    ): Int {
        val product = CandidateExtractor.extract(input, ClipboardRules.defaults, shares).kindRaw == ClipboardClassifier.KIND_PRODUCT
        return when {
            blocked -> ParseResultAction.RATE_LIMITED
            product -> ParseResultAction.UNSUPPORTED
            else -> ParseResultAction.UNRECOGNIZED
        }
    }

    private fun publish(
        action: ParseAction?,
        cause: ParseFailure?,
    ) {
        val failures = action?.rows.orEmpty().mapNotNull { it.errorCode }
        if (action?.actionRaw == ParseResultAction.FORCE_UPDATE || ParseResultAction.FORCE_UPDATE_CODE in failures) {
            board.onForceUpdate()
            return
        }
        if (action?.actionRaw == ParseResultAction.RETRY_AFTER || ParseResultAction.RATE_LIMITED in failures) limit(action?.disableMs)
        response = action
        failure = cause
        if (action == null) localCode = GENERIC_ERROR
    }

    /** 点了粘贴、剪贴板里没有文字：和认不出说同一句（BR-ID-16 细则 ①）。商品已经有结论时，结果和输入都留着。 */
    fun nothingToPaste() {
        if (concluded()) {
            pastedNothing = true
            return
        }
        edit(input)
        localCode = ParseResultAction.UNRECOGNIZED
    }

    /** 至少一件有了结论：出了卡，或没有卡但说清了这件商品怎么了。单条失败的错误码在 [response] 上，多条的在各行上。 */
    private fun concluded(): Boolean =
        response?.errorCode in ParseNotices.PRODUCT_CODES || rows().any { it.card != null || it.errorCode in ParseNotices.PRODUCT_CODES }

    /** 只换原文里的这一条，别的一字不动；换完要用户再点一次查询。 */
    fun replace(
        entry: ClipboardCandidates.Entry,
        value: String,
    ): Boolean {
        if (loading || value.isBlank() || entry !in entries) return false
        edit(input.replaceRange(entry.start, entry.end, value.trim()))
        return true
    }

    /** 页面上要列出的每一条；整次没查成时只有一条。没查过为空。 */
    fun items(): List<LookupItem> {
        val rows = rows()
        if (rows.isEmpty()) return listOfNotNull(wholeFailure())
        return rows.mapIndexed { index, row -> item(row.card, row.errorCode, entryOf(row.hitRaw, index, rows.size)) }
    }

    /** 整次没查成的那一条；提交了多条又对不上是哪条时，没有条号和标题，也不预填。 */
    private fun wholeFailure(): LookupItem? {
        val code = localCode ?: response?.let { it.errorCode ?: GENERIC_ERROR } ?: return null
        return item(null, code, entryOf(response?.hitRaw, index = 0, size = 1) ?: closedOne())
    }

    /** 什么都没上传、平台关着的正好只有一条时，就是它。 */
    private fun closedOne() =
        entries
            .singleOrNull {
                it.state == ClipboardCandidates.EntryState.UNSUPPORTED
            }.takeIf { localCode == ParseResultAction.UNSUPPORTED }

    private fun queried() = entries.filter { it.state == ClipboardCandidates.EntryState.READY }

    /** 结果按提交的顺序返回；带了原链接的先按链接对；条数对不上（同款合并过）又没有原链接时不猜。 */
    private fun entryOf(
        raw: String?,
        index: Int,
        size: Int,
    ): ClipboardCandidates.Entry? {
        val sent = queried()
        return sent.firstOrNull { it.candidate?.raw == raw } ?: sent.getOrNull(index).takeIf { sent.size == size }
    }

    private fun item(
        card: JsonObject?,
        code: Int?,
        entry: ClipboardCandidates.Entry?,
    ): LookupItem {
        val number = entry?.let { entries.indexOf(it) + 1 }
        return board.lookupItem(card, code, entry?.let(board::sourceOf), number, failure, response?.traceId)
    }

    /** 这一条里的商品名（[AppClipboard.nameIn]）。 */
    fun nameIn(entry: ClipboardCandidates.Entry): String? = board.nameIn(entry)

    fun rows(): List<ParseRow> {
        val result = response ?: return emptyList()
        return result.card?.let { listOf(ParseRow(it, null, result.hitRaw)) } ?: result.rows
    }

    /** 只打开页面上出了卡的那一件；改成一句话的（无返利、平台暂不支持返利等）不打开。 */
    fun viewCard(card: JsonObject): Boolean =
        current(card) && items().any { it.card === card && it.notice == null } && board.canViewProduct(card) && open(card)

    /** 无返利的商品不出卡，只给【搜相似商品】（BR-PRICE-08 细则「无返利不出卡」）：同平台、原样标题。 */
    fun searchSimilar(card: JsonObject): Boolean = current(card) && leave { similar(card) }

    /** 买不了的那一条：同平台、按标题搜；卡上没有（或没有卡，如 30141）的标题和平台，用分享文案与链接里的。 */
    fun searchSimilar(item: LookupItem): Boolean {
        val fields = listOfNotNull(item.title?.let { "title" to it }, item.platform?.let { "platform" to it })
        val product = JsonObject(item.card.orEmpty() + fields.associate { (name, value) -> name to JsonPrimitive(value) })
        return live() && item in items() && leave { similar(product) }
    }

    /** 买不了、又取不到标题的那一条：【用商品名搜索】也带原商品的平台。 */
    fun searchByName(item: LookupItem): Boolean = live() && item in items() && leave { board.openByName(item) }

    /** 从买不了的那一句去搜索页：回来仍是这次的结果（BR-PRICE-08 细则「不动原卡」）。 */
    fun leave(go: () -> Boolean): Boolean = board.leaveLookup(this, go)

    /** [card] 是本次查询的结果，账号、规则与所在页面都没变。看详情、搜相似不发识别请求，不受限流影响。 */
    private fun current(card: JsonObject): Boolean = live() && rows().any { it.card === card && it.errorCode == null }

    private fun live(): Boolean {
        val active = page == RebatePage.LOOKUP && !loading && atSource()
        if (!active || currentIdentity?.invoke() != true) return false
        return accepted.isNotEmpty() && accepted.all { it.stillAllowed(board.rules()) }
    }

    private companion object {
        val SUPPORTED = setOf("taobao", "jd", "pdd")
        const val GENERIC_ERROR = 50001
    }
}

/** 能不能看详情：认得出商品、没有过期或下架就能看。平台暂停转链不影响，进去后由详情页降级（BR-PROD-10）。 */
internal fun AppClipboard.canViewProduct(card: JsonObject): Boolean {
    val available = (card["availability"] as? JsonPrimitive)?.content == "ok"
    val hasIdentity = listOf("product_key", "platform").all { !(card[it] as? JsonPrimitive)?.content.isNullOrBlank() }
    return available && hasIdentity
}

/** 能不能买：除了能看，平台还不能是未开放或维护中。 */
internal fun AppClipboard.canBuyProduct(card: JsonObject): Boolean {
    val status = purchaseStatusOf(card)
    val paused = status == ProductCardMapper.PURCHASE_NOT_LAUNCHED || status == ProductCardMapper.PURCHASE_MAINTENANCE
    return canViewProduct(card) && !paused
}

/** [name] 的文字；缺字段、null、不是字符串、空白都算没有。 */
internal fun JsonObject.words(name: String): String? =
    (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(String::isNotBlank)
