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
import com.couli.core.clipboard.ParseOutcome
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

    /** 正在单独重新查的是第几行，从 0 数。 */
    var retrying by mutableStateOf<Int?>(null)
        private set

    /** 单独重新查过的行（从 0 数）→ 这次的结果；别的行还是 [response] 里的。 */
    private var redone by mutableStateOf<Map<Int, Redone>>(emptyMap())

    internal class Redone(
        val row: ParseRow,
        val failure: ParseFailure?,
        val traceId: String?,
    )

    /**
     * 画出一行时认下的身份：第几版结果（[version]）里的哪一条；整次只有一句、说不清是哪一条时 [candidate] 为 null。
     * 按钮带着它回来，画面没来得及重画时按它认，不按第几行认。
     */
    internal data class RowId(
        val candidate: ClipboardCandidate?,
        val version: Int,
    )

    /** 结果换过几次：输入变了、重新查了、某一行单独查完了都算。只是去掉关着的那几行不算，留下的行还是原来那一条。 */
    private var version by mutableStateOf(0)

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

    /** 这次发出去几条；之后有的平台关了也不变。 */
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

    /** 打开指南或教程时首页上已有的提示条：用户看过了，不因为它关掉课程。 */
    private var seenPrompt: Long? = null

    /**
     * 首页平台栏、教程与搜索示例列出的平台（BR-PROD-10）：已开放的和维护中的都在（配置过期按维护中），只有「即将开放」与没有状态的不列。
     * 能不能买由各处的购买按钮按平台状态另判。
     */
    fun platforms(): List<String> = board.rules().platforms.filter { code -> code in SUPPORTED && board.purchaseStatus(code) in LISTED }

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
            seenPrompt = board.prompt.value?.id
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

    /** 首页有了新提示条（分享进来的商品、邀请码）：课程和教程让开，露出提示。已读进度和最近看的一课留着。识别半屏盖在课程上面，不用让。 */
    fun makeWay(prompt: ClipboardPrompt?) {
        if (page == null || page == RebatePage.LOOKUP) return
        if (prompt != null && prompt.id != seenPrompt) close()
    }

    private fun close() {
        practising = null
        forgetGuide()
        trail.clear()
        page = null
        platform = null
    }

    fun edit(value: String) {
        stop()
        version += 1
        position = 0
        input = value
        response = null
        redone = emptyMap()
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

    /** 在途的那一次作废。 */
    private fun stop() {
        ticket?.let(board::dropSearchSubmit)
        ticket = null
        work?.cancel()
        work = null
        loading = false
        retrying = null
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
        internal val redone: Map<Int, Redone>,
    )

    fun answer() =
        Answer(input, response, localCode, failure, entries, duplicateCount to submittedCount, truncated, accepted, currentIdentity, redone)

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
        redone = saved.redone
    }

    /** 进后台：在途查询与结果作废，页面和输入留着（用户多半是去购物 App 复制链接，回来接着查）。 */
    fun pause() = edit(input)

    /**
     * 平台的识别关了（BR-ID-16 细则「服务端开关」）：和识别半屏一样按条作废——关着的那几条改说不支持，别的结果和能重试的行都留着；
     * 之后再开也不自动重发。整批还在查时，里面有关着的就整次作废。
     */
    fun rulesChanged(updated: ClipboardRules) {
        val closed = accepted.filterNot { it.stillAllowed(updated) }
        if (closed.isEmpty()) return
        if (loading) return edit(input)
        if (retrying?.let(::entryAt)?.candidate in closed) stop()
        val open = accepted - closed.toSet()
        if (open.isEmpty()) conclude(ParseResultAction.UNSUPPORTED) else dropRows(closed)
        accepted = open
        entries =
            entries.map { entry ->
                val off = entry.candidate?.stillAllowed(updated) == false
                if (off) entry.copy(state = ClipboardCandidates.EntryState.UNSUPPORTED, candidate = null) else entry
            }
    }

    /** 没有逐行的结果了，整次只说 [code] 那一句。 */
    private fun conclude(code: Int) {
        response = null
        failure = null
        redone = emptyMap()
        localCode = code
    }

    /** 去掉 [closed] 那几条的结果。留下的行记住自己是哪一条：少了几行以后不能再按顺序对。一行都不剩时，没关的那几条算没查成。 */
    private fun dropRows(closed: List<ClipboardCandidate>) {
        val rows = rows()
        val owners = rows.indices.map { entryOf(rows, it)?.candidate }
        val kept =
            rows.indices.filterNot { at ->
                val owner = owners[at]
                if (owner != null) owner in closed else rows[at].card?.words("platform") in closed.map { it.platform }
            }
        if (kept.isNotEmpty()) {
            val left = kept.map { rows[it].copy(hitRaw = owners[it]?.raw ?: rows[it].hitRaw) }
            response = response?.copy(card = null, rows = left, hitRaw = null)
            redone = kept.mapIndexedNotNull { at, old -> redone[old]?.let { at to it } }.toMap()
            retrying = retrying?.let { kept.indexOf(it) }
            return
        }
        // 整次只有一句，说的不是关着的那几条：留着
        if (rows.isEmpty() && closed.none { it.raw == response?.hitRaw }) return
        conclude(GENERIC_ERROR)
    }

    /** 期间发布过的每一份规则都算数：关了又开，中间关过的那几条也不再发、不再出结果。 */
    private fun settleRules() {
        board.applyRuleHistory()
        rulesChanged(board.rules())
    }

    fun submit() {
        if (page != RebatePage.LOOKUP || loading || !ready()) return
        settleRules()
        edit(input)
        val shares = board.shareDomains()
        val candidate = board.searchSubmitCandidate(input)
        val batch = ClipboardCandidates.batch(input, board.rules(), shares)
        if (candidate == null || batch.items.isEmpty() || candidate.blocked) {
            localCode = refusal(candidate?.blocked == true, shares)
            // 平台的识别关着：链接不上传，标题仍可带去搜索
            if (localCode == ParseResultAction.UNSUPPORTED) entries = batch.entries
            return
        }
        accepted = batch.items
        duplicateCount = batch.duplicates
        truncated = batch.tooMany
        entries = batch.entries
        query()
    }

    /** 把 [accepted] 一起发去识别，换掉上一次的结果。 */
    private fun query() {
        val rules = board.rules()
        val shares = board.shareDomains()
        // 因为平台关着没有发的那几条，平台再开这次也还是不发，它们的标题同样不带
        val withheld = entries.any { it.state == ClipboardCandidates.EntryState.UNSUPPORTED }
        val upload = ClipboardCandidates.uploadOf(accepted, input, rules, shares, withheld) ?: return
        version += 1
        response = null
        redone = emptyMap()
        localCode = null
        pastedNothing = false
        failure = null
        submittedCount = accepted.size
        currentIdentity = board.searchSubmitIdentity()
        loading = true
        send(upload, ClipboardCandidates.titleOf(accepted, input, rules, shares, withheld)) { result ->
            publish(result.action, result.failure)
            items()
        }
    }

    /** 发一次识别。回来时还是这一次、还归这个账号和页面，才交给 [receive]；它返回这次有了结论的那几条。 */
    private fun send(
        upload: String,
        title: String?,
        receive: (ParseOutcome) -> List<LookupItem>,
    ) {
        val id = board.beginSearchSubmit(board.currentOrigin())
        ticket = id
        val owner = board.searchSubmitOwnership(id)
        val account = board.searchSubmitAccount()
        val session = board.unbuyable?.session()
        work =
            scope.launch {
                try {
                    val result = parser.parse(upload, owner, title, scene = "search", expectedAccount = account)
                    settleRules()
                    if (!result.dropped && ticket == id && board.stillOwned(id)) board.rememberUnbuyable(receive(result), session)
                } finally {
                    if (ticket == id) {
                        board.dropSearchSubmit(id)
                        ticket = null
                        loading = false
                        retrying = null
                    }
                }
            }
    }

    /** 画第 [index] 行时取，给【重试】带着；说不清它是提交的哪一条、又不是整次只有这一句的，不能重试，为 null。 */
    fun rowAt(index: Int): RowId? {
        val candidate = entryAt(index)?.candidate
        return RowId(candidate, version).takeIf { candidate != null || rows().size <= 1 }
    }

    /**
     * [row] 那一行的【重试】：只重新查这一条、只换这一行。整次只有这一句、又说不清是哪一条，或者提交的就是同一件（链接和口令一起），
     * 才把没关的几条一起再查（[query]）。与识别半屏同一口径（[AppClipboard.retry]）。结果换过、这一条已经去掉的不执行。
     */
    @Suppress("ReturnCount") // 此刻不能点、这一条的平台刚关、整批再查逐项短路
    fun retry(row: RowId) {
        val idle = page == RebatePage.LOOKUP && !loading && retrying == null
        if (!idle || row.version != version || !ready()) return
        settleRules()
        val one = row.candidate
        if (one != null && one !in accepted) return
        if (one == null || oneProduct()) return query()
        // 刚去掉了关着的那几行时，这一行会往上挪
        val at = (0..maxOf(rows().lastIndex, 0)).firstOrNull { entryAt(it)?.candidate == one } ?: return
        retrying = at
        send(one.raw, entryAt(at)?.let(board::sourceOf)?.title) { result ->
            val now = retrying ?: at
            replaceRow(now, one.raw, result)
            listOfNotNull(items().getOrNull(now))
        }
    }

    private fun oneProduct(): Boolean = rows().size <= 1 && ClipboardCandidates.productCount(accepted) == 1

    private fun replaceRow(
        index: Int,
        raw: String,
        result: ParseOutcome,
    ) {
        val action = result.action
        if (redirected(action)) return
        version += 1
        val row = action?.card?.let { ParseRow(it, null, raw) } ?: action?.rows?.firstOrNull()
        val code = row?.errorCode ?: action?.errorCode ?: GENERIC_ERROR.takeIf { row?.card == null }
        // 之前整次只有一句、没有逐行的结果：这一条就是第一行
        if (rows().isEmpty()) response = ParseAction(ParseResultAction.CARD_LIST, rows = listOf(ParseRow(null, code, raw)))
        redone = redone + (index to Redone(ParseRow(row?.card, code, raw), result.failure, action?.traceId))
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

    /** 强制更新的已经去更新了，返回 true；限流的开始等待。 */
    private fun redirected(action: ParseAction?): Boolean {
        val failures = action?.rows.orEmpty().mapNotNull { it.errorCode }
        if (action?.actionRaw == ParseResultAction.FORCE_UPDATE || ParseResultAction.FORCE_UPDATE_CODE in failures) {
            board.onForceUpdate()
            return true
        }
        if (action?.actionRaw == ParseResultAction.RETRY_AFTER || ParseResultAction.RATE_LIMITED in failures) limit(action?.disableMs)
        return false
    }

    private fun publish(
        action: ParseAction?,
        cause: ParseFailure?,
    ) {
        if (redirected(action)) return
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
        return rows.mapIndexed { index, row -> item(row.card, row.errorCode, entryOf(rows, index), redone[index]) }
    }

    /** 整次没查成的那一条；提交了多条又对不上是哪条时，没有条号和标题，也不预填。 */
    private fun wholeFailure(): LookupItem? {
        val code = localCode ?: response?.let { it.errorCode ?: GENERIC_ERROR } ?: return null
        return item(null, code, entryOf(listOf(ParseRow(null, code, response?.hitRaw)), 0) ?: closedOne())
    }

    /** 什么都没上传、平台关着的正好只有一条时，就是它。 */
    private fun closedOne() =
        entries
            .singleOrNull {
                it.state == ClipboardCandidates.EntryState.UNSUPPORTED
            }.takeIf { localCode == ParseResultAction.UNSUPPORTED }

    /** 提交了几条、这次有了结论：逐条说清。平台关着、没有发出去的也要说，不等别的条目查成。 */
    val listed: Boolean
        get() {
            val told = response != null || entries.any { it.state == ClipboardCandidates.EntryState.UNSUPPORTED }
            return entries.size > 1 && !loading && told
        }

    /** 一条都没有发出去：[listed] 时每一条已经各说各的，不再另出一句。 */
    val unsent: Boolean get() = queried().isEmpty()

    private fun queried() = entries.filter { it.state == ClipboardCandidates.EntryState.READY }

    /** 第 [index] 行是提交的哪一条；整次只有一句时看那一句说的是哪一条。 */
    private fun entryAt(index: Int): ClipboardCandidates.Entry? =
        entryOf(rows().ifEmpty { listOf(ParseRow(null, null, response?.hitRaw)) }, index)

    /** 结果按提交的顺序返回；带了原链接的先按链接对；条数对不上（同款合并过、有的平台关了）、或那一条已经有了自己的一行时不猜。 */
    private fun entryOf(
        rows: List<ParseRow>,
        index: Int,
    ): ClipboardCandidates.Entry? {
        val sent = queried()
        val raw = rows.getOrNull(index)?.hitRaw
        return sent.firstOrNull { it.candidate?.raw == raw }
            ?: sent.getOrNull(index).takeIf { one -> submittedCount == rows.size && rows.none { it.hitRaw == one?.candidate?.raw } }
    }

    private fun item(
        card: JsonObject?,
        code: Int?,
        entry: ClipboardCandidates.Entry?,
        again: Redone? = null,
    ): LookupItem {
        val number = entry?.let { entries.indexOf(it) + 1 }
        val (cause, trace) = if (again == null) failure to response?.traceId else again.failure to again.traceId
        return board.lookupItem(card, code, entry?.let(board::sourceOf), number, cause, trace)
    }

    /** 这一条里的商品名（[AppClipboard.nameIn]）。 */
    fun nameIn(entry: ClipboardCandidates.Entry): String? = board.nameIn(entry)

    fun rows(): List<ParseRow> {
        val result = response ?: return emptyList()
        val rows = result.card?.let { listOf(ParseRow(it, null, result.hitRaw)) } ?: result.rows
        return rows.mapIndexed { index, row -> redone[index]?.row ?: row }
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

    /** 点按那一刻先按最新的规则去掉关着的那几条，再看。 */
    private fun live(): Boolean {
        val active = page == RebatePage.LOOKUP && !loading && atSource()
        if (!active || currentIdentity?.invoke() != true) return false
        settleRules()
        return accepted.isNotEmpty()
    }

    private companion object {
        val SUPPORTED = setOf("taobao", "jd", "pdd")
        val LISTED = setOf(ProductCardMapper.PURCHASE_ON, ProductCardMapper.PURCHASE_MAINTENANCE)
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
