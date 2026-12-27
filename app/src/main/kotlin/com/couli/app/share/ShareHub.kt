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
    private val api = access.deps.api
    private val source = DiscoverySource.Favorites
    private val reader = DiscoveryReader(api, emptySet(), access.user.account, access.deps.gates.discovery)
    private val origin = board.currentOrigin()
    private var owner: CallOwnership? = null
    val lookup = board.shareLookup(scope, ::open)
    var favorites by mutableStateOf<DiscoveryState?>(null)
        private set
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
        if (index == 1 && favorites == null) more()
    }

    fun submit() {
        select(null)
        lookup.show(RebatePage.LOOKUP)
        lookup.submit()
    }

    fun more(refresh: Boolean = false) {
        if (owner != null || !access.allows(HUB) || tab != 1) return
        val reset = refresh || favorites?.phase == DiscoveryPhase.EXPIRED
        val before = favorites?.takeUnless { reset } ?: DiscoveryState(source)
        if (reset) select(null)
        val call = CallOwnership(api.epochs()) { access.reading() && board.currentOrigin() == origin }
        owner = call
        favorites = before.copy(phase = DiscoveryPhase.LOADING)
        scope.launch {
            val result = reader.read(before, call) { owner === call && access.allows(HUB) }
            if (owner === call) {
                owner = null
                favorites = result.takeIf { call.stillOwned() && access.allows(HUB) }
                if (tab == 1 && (favorites == null || favorites?.phase == DiscoveryPhase.EXPIRED)) select(null)
            }
        }
    }

    fun close() {
        lookup.reset()
        owner?.let(api::cancelOwned)
        owner = null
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
                favorites?.products.orEmpty().any { it.card === card } && open(card)
            }
        rejected = !valid
    }

    private fun open(card: JsonObject): Boolean {
        val live = board.currentOrigin() == origin && access.allows(HUB) && allowed(card)
        return live && share.openFromDetail(card.value("platform").orEmpty(), card.value("product_key").orEmpty(), card)
    }
}

internal fun JsonObject.shareCandidate(): Boolean = value("rebate_basis") != "no_rebate" && !ProductCardMapper.stale(this)
