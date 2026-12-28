package com.couli.app.discovery

import com.couli.app.routing.AppRouting
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiResult
import com.couli.core.network.PageApi
import com.couli.core.network.ResultSignals
import com.couli.core.network.RetryAfterGate
import com.couli.core.router.PendingAction
import com.couli.feature.product.FavoriteNotice as DetailNotice
import com.couli.feature.product.ProductFavoriteControl
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/** 会话级写请求不依赖登录页和详情页谁先出栈。只有经核对的同一登录世代可以收到写结果。 */
internal class AppProductFavorites(
    client: ApiClient,
    routing: AppRouting,
    loginEpoch: () -> Long,
    api: PageApi,
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    clock: () -> Long = System::currentTimeMillis,
) {
    val access = DetailFavoriteAccess(client, routing, loginEpoch, api)
    private val pages = mutableSetOf<DetailFavoritePage>()
    private val writes = mutableMapOf<FavoriteKey, Mutation>()
    private val gate = RetryAfterGate(clock)
    private var wakeup: Job? = null
    private val changes = MutableStateFlow(0L)
    val revision = changes.asStateFlow()

    init {
        access.router.onLoginAction(
            ADD_FAVORITE_ACTION,
            // 启动队列可能自己等到超时，实时版本状态没变也要解除页面等待。
            onDiscard = { pending ->
                pending.params.pendingFavoriteKey()?.let { key -> forKey(key) { it.refresh() } }
            },
            handler = ::resume,
        )
    }

    fun page(
        key: FavoriteKey,
        itemRef: String?,
    ): ProductFavoriteControl = DetailFavoritePage(this, key, itemRef).also { pages.add(it) }

    fun detach(page: DetailFavoritePage) {
        pages.remove(page)
    }

    fun busy(key: FavoriteKey): Boolean = gate.active || writes[key]?.let { access.owns(it.owner) } == true

    fun pending(key: FavoriteKey): Boolean = access.router.pendingAction(ADD_FAVORITE_ACTION)?.params == key.params()

    private fun resume(pending: PendingAction) {
        val key = pending.params.pendingFavoriteKey()
        if (key == null) {
            access.router.consumeAction(pending)
            return
        }
        val owner = access.owner() ?: return
        if (access.router.consumeAction(pending)) {
            val page = pages.lastOrNull { it.key == key && it.available }
            if (gate.active) {
                page?.notify(DetailNotice("error.42901"))
            } else {
                submit(owner, key, add = true, page)
            }
        }
    }

    fun submit(
        owner: FavoriteOwner,
        key: FavoriteKey,
        add: Boolean,
        source: DetailFavoritePage?,
    ) {
        if (busy(key) || access.router.pendingHeld || owner != access.owner()) return
        val retry = source?.retry?.takeIf { it.owner == owner && it.add == add }
        val write = retry ?: Mutation(key, owner, add)
        writes[key] = write
        forKey(key) { it.begin(owner) }
        scope.launch {
            val result = access.api.send(write.request(access))
            if (writes[key] !== write) return@launch
            writes.remove(key)
            if (access.owner() == owner) {
                complete(write, result, source)
            } else {
                forKey(key) { it.refresh() }
            }
        }
    }

    private fun complete(
        write: Mutation,
        result: ApiResult,
        source: DetailFavoritePage?,
    ) {
        limit(result)
        val ok = write.accepted(result)
        if (ok) changes.value++
        val retry = write.takeIf { result is ApiResult.TransportFailure }
        forKey(write.key) { it.finish(write.owner, write.add.takeIf { ok }, retry) }
        val target = source?.takeIf { it in pages && it.available }
        if (ok) {
            target?.notify(DetailNotice(if (write.add) access.savedMessage else "favorite.removed", success = true))
        } else {
            target?.notify(detailFavoriteError(result))
        }
    }

    /** 收藏夹确认批量删除成功后，回退栈内其它详情也同步为空星。 */
    fun removed(keys: Set<FavoriteKey>) {
        val owner = access.owner() ?: return
        keys.forEach { key -> forKey(key) { it.finish(owner, false) } }
    }

    private fun forKey(
        key: FavoriteKey,
        visit: (DetailFavoritePage) -> Unit,
    ) {
        pages.filter { it.key == key }.forEach(visit)
    }

    fun limit(result: ApiResult) {
        val millis = ResultSignals.disableMillis(result)
        if (millis <= 0L) return
        gate.start(millis)
        pages.forEach { it.refresh() }
        wakeup?.cancel()
        wakeup =
            scope.launch {
                while (gate.active) delay(gate.remainingMillis())
                pages.forEach { it.refresh() }
            }
    }
}

internal class Mutation(
    val key: FavoriteKey,
    val owner: FavoriteOwner,
    val add: Boolean,
) {
    private val idempotencyKey = UUID.randomUUID().toString()

    fun request(access: DetailFavoriteAccess): ApiCall =
        ApiCall(
            operationId = if (add) "addFavorite" else "removeFavorite",
            pathParams = mapOf("platform" to key.platform, "product_key" to key.productKey),
            idempotencyKey = idempotencyKey,
            expectedAccount = owner.account,
            ownership = access.ticket(owner),
        )

    fun accepted(result: ApiResult): Boolean =
        result is ApiResult.Success && (!add || (result.data as? JsonObject)?.detailFavoriteKey() == key)
}
