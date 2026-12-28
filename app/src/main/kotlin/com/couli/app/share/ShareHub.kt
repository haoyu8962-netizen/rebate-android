package com.couli.app.share

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.couli.app.clipboard.AppClipboard
import com.couli.app.clipboard.RebatePage
import com.couli.app.clipboard.canViewProduct
import com.couli.app.discovery.DiscoveryPhase
import com.couli.app.discovery.DiscoveryReader
import com.couli.app.discovery.DiscoverySource
import com.couli.app.discovery.DiscoveryState
import com.couli.app.discovery.value
import com.couli.core.designsystem.ProductCardMapper
import com.couli.core.network.CallOwnership
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/** 选品本身不会转链。只在确认时把一张仍可用的原卡交给 ProductShare。 */
internal class ShareHub(
    private val board: AppClipboard,
    private val access: PromotionAccess,
    private val scope: CoroutineScope,
    private val share: AppShare,
) {
    private val origin = board.currentOrigin()
    val lookup = board.shareLookup(scope, ::open)
    val picker = FavoritePicker()
    var tab by mutableStateOf(0)
        private set
    var selected by mutableStateOf<JsonObject?>(null)
        private set
    var rejected by mutableStateOf(false)
        private set

    var emptyClip by mutableStateOf(false)
        private set

    fun paste() {
        if (tab != 0 || lookup.loading) return
        if (board.currentOrigin() != origin || !access.allows(HUB)) return
        val value = board.pasteForShare()
        if (value == null) emptyClip = true else edit(value)
    }

    fun edit(value: String) {
        select(null)
        lookup.edit(value)
    }

    fun select(card: JsonObject?) {
        selected = card
        emptyClip = false
        rejected = false
    }

    fun switch(index: Int) {
        if (index == tab) return
        select(null)
        tab = index
        if (index == 1 && picker.page == null) picker.more()
    }

    fun submit() {
        select(null)
        lookup.show(RebatePage.LOOKUP)
        lookup.submit()
    }

    fun close() {
        lookup.reset()
        picker.close()
    }

    fun allowed(card: JsonObject): Boolean =
        card.shareCandidate() && board.canViewProduct(card) && board.purchaseStatusOf(card) == ProductCardMapper.PURCHASE_ON &&
            card.value("platform") in board.rules().platforms

    fun generate() {
        val card = selected ?: return
        val valid =
            if (tab == 0) {
                lookup.viewCard(card)
            } else {
                picker.contains(card) && open(card)
            }
        rejected = !valid
    }

    private fun open(card: JsonObject): Boolean {
        val live = board.currentOrigin() == origin && access.allows(HUB) && allowed(card)
        return live && share.openFromDetail(card.value("platform").orEmpty(), card.value("product_key").orEmpty(), card)
    }

    /** 选品与进详情都不生成分享物料。只有当前页实际加载的可见卡可用于下一步。 */
    inner class FavoritePicker {
        private val api = access.deps.api
        private val reader = DiscoveryReader(api, emptySet(), access.user.account, access.deps.gates.discovery)
        private var owner: CallOwnership? = null
        var page by mutableStateOf<DiscoveryState?>(null)
            private set

        private fun current() = tab == 1 && board.currentOrigin() == origin && access.allows(HUB)

        fun contains(card: JsonObject) = page?.products.orEmpty().any { it.card === card }

        fun view(card: JsonObject) {
            if (current() && contains(card) && board.canViewProduct(card)) board.openDetail(card)
        }

        fun browse() {
            val saved = page ?: return
            if (saved.phase == DiscoveryPhase.READY && saved.items.isEmpty() && current()) access.deps.env.open("Home")
        }

        fun more(refresh: Boolean = false) {
            if (owner != null || !current() || access.deps.gates.discovery.active) return
            val reset = refresh || page?.phase == DiscoveryPhase.EXPIRED
            val before = page?.takeUnless { reset } ?: DiscoveryState(DiscoverySource.Favorites)
            if (reset) select(null)
            val call = CallOwnership(api.epochs()) { access.reading() && board.currentOrigin() == origin }
            owner = call
            page = before.copy(phase = DiscoveryPhase.LOADING)
            scope.launch {
                val result = reader.read(before, call) { owner === call && access.allows(HUB) }
                if (owner === call) {
                    owner = null
                    page = result.takeIf { call.stillOwned() && access.allows(HUB) }
                    if (tab == 1 && (page == null || page?.phase == DiscoveryPhase.EXPIRED)) select(null)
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
