package com.couli.app.discovery

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.ResultSignals
import com.couli.core.wallet.WalletError
import com.couli.core.wallet.WalletErrors
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeIdentity
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

internal data class FavoriteEdit(
    val managing: Boolean = false,
    val selected: Set<FavoriteKey> = emptySet(),
    val confirming: Set<FavoriteKey> = emptySet(),
    val deleting: Boolean = false,
) {
    val locked: Boolean get() = deleting || confirming.isNotEmpty()
}

internal data class FavoriteNotice(
    val key: String,
    val traceId: String? = null,
) {
    fun message(): String {
        val text = DiscoveryDraftTexts.text(key).ifBlank { DiscoveryDraftTexts.text("discovery.error") }
        return if (traceId != null) ResultSignals.withTrace6(text, traceId) else text
    }
}

/** 选择只在这次进入收藏夹期间有效。确认和实际提交都重新核对本页、账号和要删除的商品。 */
internal class FavoriteManager(
    private val deps: MeDeps,
    private val identity: MeIdentity,
    private val page: () -> DiscoveryState?,
    private val removed: (Set<FavoriteKey>) -> Unit,
    private val finished: () -> Unit,
) {
    private val mutable = MutableStateFlow(FavoriteEdit())
    val edit = mutable.asStateFlow()
    private val messages = Channel<FavoriteNotice>(Channel.BUFFERED)
    val notices = messages.receiveAsFlow()
    private val gate = deps.gates.discovery
    private var pending: Batch? = null

    private data class Batch(
        val keys: List<FavoriteKey>,
        val idempotencyKey: String,
    ) {
        val body =
            buildJsonObject {
                putJsonArray("items") {
                    keys.forEach { key ->
                        addJsonObject {
                            put("platform", key.platform)
                            put("product_key", key.productKey)
                        }
                    }
                }
            }.toString()
    }

    private val visible: Set<FavoriteKey>
        get() = page()?.products.orEmpty().mapNotNullTo(linkedSetOf()) { it.favoriteKey }

    fun manage(enabled: Boolean) {
        if (edit.value.locked || (enabled && visible.isEmpty())) return
        mutable.value = FavoriteEdit(managing = enabled)
    }

    fun toggle(key: FavoriteKey) {
        val before = edit.value
        if (before.locked || !before.managing || key !in visible) return
        val selected = if (key in before.selected) before.selected - key else before.selected + key
        mutable.value = before.copy(selected = selected)
    }

    fun selectAll() {
        val before = edit.value
        if (before.locked || !before.managing) return
        val keys = visible
        mutable.value = before.copy(selected = if (keys == before.selected) emptySet() else keys)
    }

    // 管理态只有选中的可见商品；浏览态的【清除】只针对汇总条。
    private val targets: Set<FavoriteKey>
        get() {
            val before = edit.value
            return if (before.managing) visible.intersect(before.selected) else page()?.unavailable.orEmpty()
        }

    fun ask(clearUnavailable: Boolean = false) {
        val before = edit.value
        if (before.locked || gate.active || clearUnavailable == before.managing) return
        val phase = page()?.phase
        if (phase == DiscoveryPhase.READY || phase == DiscoveryPhase.ERROR) {
            mutable.value = before.copy(confirming = targets)
        }
    }

    fun dismiss() {
        if (!edit.value.deleting) mutable.value = edit.value.copy(confirming = emptySet())
    }

    fun confirm() {
        val before = edit.value
        val keys = before.confirming
        if (keys.isEmpty() || before.deleting) return
        if (gate.active || keys != targets || !eligible()) {
            dismiss()
            return
        }
        // 先锁定再派发，即使连续点击确认也只发一次。
        mutable.value = before.copy(confirming = emptySet(), deleting = true)
        deps.service.launch {
            try {
                submit(keys)
            } finally {
                mutable.value = edit.value.copy(deleting = false)
            }
        }
    }

    private fun eligible() =
        page() != null && identity.member && identity.current(deps.env) &&
            identity.epochs == deps.api.epochs() && deps.env.sessionScope() != "deletion_only"

    private suspend fun submit(keys: Set<FavoriteKey>) {
        val owner = CallOwnership(identity.epochs) { identity.current(deps.env) }
        for (chunk in keys.chunked(BATCH_LIMIT)) {
            if (!eligible() || gate.active) return
            val batch = pending?.takeIf { it.keys == chunk } ?: Batch(chunk, deps.newKey())
            val result = send(batch, owner)
            val current = eligible()
            if (!current || result !is ApiResult.Success) {
                if (current) {
                    pending = batch.takeIf { result is ApiResult.TransportFailure }
                    failure(result)
                }
                return
            }
            pending = null
            val completed = chunk.toSet()
            removed(completed)
            mutable.value = edit.value.copy(selected = edit.value.selected - completed)
        }
        mutable.value = FavoriteEdit()
        messages.trySend(FavoriteNotice("favorite.removed"))
        finished()
    }

    private suspend fun send(
        batch: Batch,
        owner: CallOwnership,
    ) = deps.api.send(
        ApiCall(
            operationId = "batchDeleteFavorites",
            body = batch.body,
            idempotencyKey = batch.idempotencyKey,
            expectedAccount = identity.account,
            ownership = owner,
        ),
    )

    private fun failure(result: ApiResult) {
        val error = WalletErrors.of(result)
        when (error.kind) {
            WalletError.CANCELLED -> return
            WalletError.RETRY_AFTER -> gate.start(error.disableMillis)
            WalletError.FORCE_UPDATE -> deps.env.forceUpdate()
        }
        val key = if (error.kind == WalletError.TRANSPORT) "state.timeout" else error.textKey
        messages.trySend(FavoriteNotice(key, error.traceId.takeIf { error.showTrace6 }))
    }

    private companion object {
        const val BATCH_LIMIT = 100 // BatchDeleteFavoritesRequest.items.maxItems
    }
}
