package com.couli.app.discovery

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.percentEncode
import com.couli.feature.product.FavoriteNotice as DetailNotice
import com.couli.feature.product.ProductFavoriteControl
import com.couli.feature.product.ProductFavoriteState
import com.couli.feature.product.ProductPhase
import com.couli.feature.product.ProductSnapshot
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 只在 getProduct 首次返回时采用该次请求所属账号的 favorited。
 * 购买复核、重组、登录弹窗返回都不能用旧卡覆盖之后的收藏操作。 */
internal class DetailFavoritePage(
    private val service: AppProductFavorites,
    val key: FavoriteKey,
    private val itemRef: String?,
) : ProductFavoriteControl {
    private val access = service.access
    private val mutable = MutableStateFlow(ProductFavoriteState())
    private val messages = Channel<DetailNotice>(Channel.BUFFERED)
    override val state = mutable.asStateFlow()
    override val notices = messages.receiveAsFlow()

    // 在详情请求发出前固定归属。配置与登录通知可能在同一次 LOADING 期间多次到来。
    private val loadedBy = access.owner()
    private var owner: FavoriteOwner? = null
    private var resultSeen = false
    private var closed = false
    private var saved: Boolean? = null
    private var readFailed = false

    @Volatile private var read: CallOwnership? = null

    var available = false
        private set

    var retry: Mutation? = null
        private set

    override fun sync(snapshot: ProductSnapshot) {
        if (closed) return
        val product = snapshot.product
        val visible = snapshot.phase == ProductPhase.CONTENT && product?.detailFavoriteKey() == key
        available = visible && product["availability"] != JsonPrimitive("off_shelf")
        if (!available) {
            cancelRead()
        } else if (!resultSeen) {
            resultSeen = true
            val who = access.owner()
            if (who != null && who == loadedBy) {
                owner = who
                saved = product?.savedStatus()
            }
        }
        refresh()
    }

    private val unlocked: Boolean get() = available && !service.busy(key) && !access.router.pendingHeld

    fun refresh() {
        if (closed) return
        val who = access.owner()
        if (owner != who) reset(who)
        val waiting = who != null && service.pending(key)
        val needStatus = unlocked && !waiting && saved == null && !readFailed
        if (needStatus && who != null) readStatus(who)
        val authorized = if (who == null) access.canLogin else read == null && !waiting
        mutable.value = ProductFavoriteState(available && saved == true, unlocked && authorized)
    }

    override fun toggle() {
        val before = owner
        refresh()
        if (closed || !state.value.enabled || before != owner) return
        val who = owner
        when {
            who == null -> if (!access.login(key)) notify(DetailNotice(FAVORITE_ERROR))
            saved == null -> readStatus(who)
            else -> service.submit(who, key, !state.value.saved, this)
        }
    }

    fun begin(who: FavoriteOwner) {
        resultSeen = true
        if (owner != who) reset(who)
        cancelRead()
        mutable.value = ProductFavoriteState(saved == true, enabled = false)
    }

    fun finish(
        who: FavoriteOwner,
        confirmed: Boolean?,
        pending: Mutation? = null,
    ) {
        if (owner != who) reset(who)
        cancelRead()
        // 比这次写更早发出的详情响应即使稍后到达，也不能覆盖已确认的收藏。
        resultSeen = true
        if (confirmed != null) saved = confirmed
        retry = pending
        refresh()
    }

    fun notify(message: DetailNotice) {
        if (available) messages.trySend(message)
    }

    override fun leave() {
        closed = true
        available = false
        reset(null)
        service.detach(this)
        messages.close()
    }

    private fun reset(who: FavoriteOwner?) {
        cancelRead()
        owner = who
        saved = null
        readFailed = false
        retry = null
        mutable.value = ProductFavoriteState()
        while (messages.tryReceive().isSuccess) {
            // 丢弃本页旧账号尚未展示的反馈。
        }
    }

    private fun cancelRead() {
        val old = read
        read = null
        old?.let(access.api::cancelOwned)
    }

    /** 剪贴板种子没有用户字段，或从其它登录入口回来时，只取当前用户的收藏态。
     * 不能把该读请求返回的 link_id、价格写回购买卡，也不在读失败时猜测已收藏。 */
    private fun readStatus(who: FavoriteOwner) {
        if (read != null) return
        lateinit var ticket: CallOwnership
        ticket = CallOwnership(who.epochs) { read === ticket && access.owns(who) }
        read = ticket
        mutable.value = ProductFavoriteState(enabled = false)
        service.scope.launch {
            val response =
                access.api.send(
                    ApiCall(
                        operationId = "getProduct",
                        pathParams = mapOf("product_key" to key.productKey),
                        query = itemRef?.let { "item_ref=" + percentEncode(it) },
                        expectedAccount = who.account,
                        ownership = ticket,
                    ),
                )
            if (ticket !== read) return@launch
            read = null
            if (access.owner() != who) {
                refresh()
                return@launch
            }
            val card = (response as? ApiResult.Success)?.data as? JsonObject
            saved = card?.takeIf { it.detailFavoriteKey() == key }?.savedStatus()
            readFailed = saved == null
            if (readFailed) {
                service.limit(response)
                notify(detailFavoriteError(response))
            }
            mutable.value = ProductFavoriteState(saved == true, enabled = !service.busy(key))
        }
    }
}
