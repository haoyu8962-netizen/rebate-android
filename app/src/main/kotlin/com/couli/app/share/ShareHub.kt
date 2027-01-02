package com.couli.app.share

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.couli.app.clipboard.AppClipboard
import com.couli.app.clipboard.LookupItem
import com.couli.app.clipboard.RebatePage
import com.couli.app.clipboard.canViewProduct
import com.couli.app.clipboard.unbuyableCode
import com.couli.app.discovery.DiscoveryPhase
import com.couli.app.discovery.DiscoveryReader
import com.couli.app.discovery.DiscoverySource
import com.couli.app.discovery.DiscoveryState
import com.couli.app.discovery.FAVORITES
import com.couli.app.discovery.value
import com.couli.app.search.SearchDraftTexts
import com.couli.core.clipboard.ClipboardCandidates
import com.couli.core.clipboard.ClipboardRules
import com.couli.core.clipboard.ParseNoticeAction
import com.couli.core.designsystem.MappedProductCard
import com.couli.core.designsystem.ProductCardMapper
import com.couli.core.network.CallOwnership
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 选品本身不会转链。只在点了某一行的【去分享】时把那张仍可用的原卡交给 ProductShare。 */
@Suppress("TooManyFunctions") // 页面的每个动作一个入口
internal class ShareHub(
    private val board: AppClipboard,
    private val access: PromotionAccess,
    private val scope: CoroutineScope,
    private val share: AppShare,
) {
    private val origin = board.currentOrigin()
    val lookup = board.shareLookup(scope, ::open)
    val picker = FavoritePicker()

    /** 点了【去分享】没能打开的那一件，只在它自己那一行说明。 */
    var rejected by mutableStateOf<JsonObject?>(null)
        private set
    var emptyClip by mutableStateOf(false)
        private set

    /** 正在改第几条，从 0 数。 */
    var fixing by mutableStateOf<Int?>(null)

    init {
        // 去搜相似时这一页被盖掉重建：刚才的识别结果照原样摆回来
        board.takeAnswer()?.let(lookup::resume)
    }

    /** 识别结果；已经知道买不了的商品不再出卡，还是那一句（[AppClipboard.unbuyable]）。 */
    fun items(): List<LookupItem> = lookup.items()

    /** 分享不了的商品：没有返利、已下架、转不了链的，不管是这一批刚说的还是之前记下的。收藏里不再出现，也打不开分享页（BR-PRICE-08、BR-PRICE-14）。 */
    private fun unshareable(): (JsonObject) -> Boolean {
        val said = items().filter { it.notice?.action != null }.mapNotNull { it.card?.goods() }
        return { card -> card.goods() in said || board.unbuyableCode(card) != null }
    }

    private fun JsonObject.goods() = value("platform") to value("product_key")

    private fun live() = board.currentOrigin() == origin && access.allows(HUB)

    /** 换一批或另点了一行：上一次点击的说明撤下。 */
    private fun clearHints() {
        rejected = null
        emptyClip = false
    }

    fun paste() {
        if (lookup.loading || !live()) return
        val value = board.pasteForShare()
        if (value == null) emptyClip = true else edit(value)
    }

    fun edit(value: String) {
        clearHints()
        lookup.edit(value)
    }

    fun submit() {
        clearHints()
        lookup.show(RebatePage.LOOKUP)
        lookup.submit()
    }

    /** 只换原文里的这一条；旧结果一起撤下，要用户再点一次识别。 */
    fun replace(
        entry: ClipboardCandidates.Entry,
        value: String,
    ) {
        clearHints()
        lookup.replace(entry, value)
    }

    /** 分享不了的那一条接下来去哪。只打开搜索或重新识别，不生成分享链接。 */
    fun follow(item: LookupItem) {
        if (!live() || lookup.loading || item !in items()) return
        when (item.notice?.action) {
            ParseNoticeAction.SEARCH_SIMILAR -> {
                lookup.searchSimilar(item)
            }

            ParseNoticeAction.SEARCH_BY_NAME -> {
                val go = { search(item.prefill, item.platform ?: entryOf(item)?.let(::platformOf)) }
                if (item.unbuyable) lookup.leave(go) else go()
            }

            ParseNoticeAction.RETRY -> {
                submit()
            }

            null -> {
                Unit
            }
        }
    }

    fun searchFor(entry: ClipboardCandidates.Entry) {
        if (live() && !lookup.loading && entry in lookup.entries) search(lookup.nameIn(entry), platformOf(entry))
    }

    private fun search(
        name: String?,
        platform: String?,
    ): Boolean = share.openSearch(JsonObject(words(name, platform)))

    private fun words(
        name: String?,
        platform: String?,
    ): Map<String, JsonElement> =
        listOfNotNull(name?.let { "title" to it }, platform?.let { "platform" to it }).associate { (key, value) ->
            key to
                JsonPrimitive(value)
        }

    fun entryOf(item: LookupItem): ClipboardCandidates.Entry? = item.number?.let { lookup.entries.getOrNull(it - 1) }

    /** 平台的识别关着时条目上没有平台，从它自己的链接认。 */
    private fun platformOf(entry: ClipboardCandidates.Entry): String? =
        entry.candidate?.platform ?: ClipboardCandidates.extract(entry.text, ClipboardRules.defaults, emptyList()).firstOrNull()?.platform

    fun close() {
        lookup.reset()
        picker.close()
    }

    fun allowed(card: JsonObject): Boolean =
        card.shareCandidate() && !unshareable()(card) && board.canViewProduct(card) &&
            board.purchaseStatusOf(card) == ProductCardMapper.PURCHASE_ON &&
            card.value("platform") in board.rules().platforms

    fun mapped(card: JsonObject): MappedProductCard =
        ProductCardMapper.map(card, SearchDraftTexts, purchaseStatus = board.purchaseStatusOf(card))

    /** 这件商品的平台现在还认不认。 */
    fun supported(card: JsonObject): Boolean = card.value("platform") in board.rules().platforms

    /** 某一行的【去分享】：打开的就是这一行的这张卡。 */
    fun share(card: JsonObject) {
        clearHints()
        val opened = if (picker.contains(card)) open(card) else lookup.viewCard(card)
        if (!opened) rejected = card
    }

    /** 【管理收藏】；收藏夹没放行时为 null。 */
    fun manage(): (() -> Unit)? {
        val env = access.deps.env
        if (FAVORITES !in env.availableRoutes()) return null
        return { if (live() && FAVORITES in env.availableRoutes()) env.open(FAVORITES) }
    }

    private fun open(card: JsonObject): Boolean {
        val live = board.currentOrigin() == origin && access.allows(HUB) && allowed(card)
        return live && share.openFromDetail(card.value("platform").orEmpty(), card.value("product_key").orEmpty(), card, fromHub = true)
    }

    /** 选品与进详情都不生成分享物料。只有当前页实际加载的可见卡可用于下一步。 */
    inner class FavoritePicker {
        private val api = access.deps.api
        private val reader =
            DiscoveryReader(api, emptySet(), access.user.account, access.deps.gates.discovery) {
                board.unbuyableCode(it.platform, it.productKey) != null
            }
        private var owner: CallOwnership? = null
        var page by mutableStateOf<DiscoveryState?>(null)
            private set

        /** 只看哪个平台的收藏；null 是全部。 */
        var platform by mutableStateOf<String?>(null)

        /** 已加载的收藏里，现在要列出的几件。 */
        fun shown(): List<JsonObject> = loaded().filter { platform == null || it.value("platform") == platform }

        /** 已加载、还能列出来的收藏。 */
        fun loaded(): List<JsonObject> {
            val gone = unshareable()
            return page
                ?.products
                .orEmpty()
                .map { it.card }
                .filterNot(gone)
        }

        /** 一件都列不出来时，有几件是暂时看不到的。 */
        fun hidden(): Int = page?.takeIf { loaded().isEmpty() }?.let { it.unavailable.size + it.collapsed.size + it.products.size } ?: 0

        /** 进页读第一页；已经读过就不再读。 */
        fun start() {
            if (page == null) more()
        }

        fun contains(card: JsonObject) = page?.products.orEmpty().any { it.card === card }

        fun view(card: JsonObject) {
            if (live() && contains(card) && board.canViewProduct(card)) board.openDetail(card)
        }

        fun browse() {
            val saved = page ?: return
            if (saved.phase == DiscoveryPhase.READY && saved.items.isEmpty() && live()) access.deps.env.open("Home")
        }

        fun more(refresh: Boolean = false) {
            if (owner != null || !live() || access.deps.gates.discovery.active) return
            val reset = refresh || page?.phase == DiscoveryPhase.EXPIRED
            val before = page?.takeUnless { reset } ?: DiscoveryState(DiscoverySource.Favorites)
            val call = CallOwnership(api.epochs()) { access.reading() && board.currentOrigin() == origin }
            owner = call
            page = before.copy(phase = DiscoveryPhase.LOADING)
            scope.launch {
                val result = reader.read(before, call) { owner === call && access.allows(HUB) }
                if (owner === call) {
                    owner = null
                    page = result.takeIf { call.stillOwned() && access.allows(HUB) }
                }
            }
        }

        fun close() {
            val previous = owner
            owner = null
            previous?.let(api::cancelOwned)
        }
    }
}

internal fun JsonObject.shareCandidate(): Boolean = value("rebate_basis") != "no_rebate" && !ProductCardMapper.stale(this)
