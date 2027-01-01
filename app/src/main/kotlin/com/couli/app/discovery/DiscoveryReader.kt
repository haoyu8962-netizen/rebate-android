package com.couli.app.discovery

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.core.network.ResultSignals
import com.couli.core.network.percentEncode
import com.couli.core.wallet.WalletRateGate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

internal data class RankCategory(
    val id: String,
    val name: String,
)

internal sealed interface DiscoverySource {
    data class Hot(
        val platform: String,
        val category: String? = null,
    ) : DiscoverySource

    data object Favorites : DiscoverySource
}

internal sealed interface DiscoveryItem {
    val favoriteKey: FavoriteKey?

    data class Product(
        val card: JsonObject,
        val rank: Int? = null,
        val sales: String? = null,
    ) : DiscoveryItem {
        override val favoriteKey = card.favoriteKey()
    }

    // D-32：查不到的收藏只留下汇总、清除所需的标识，不保留旧卡内容。
    data class Invalid(
        override val favoriteKey: FavoriteKey,
    ) : DiscoveryItem
}

internal data class FavoriteKey(
    val platform: String,
    val productKey: String,
)

private fun JsonObject.favoriteKey(): FavoriteKey? {
    val platform = value("platform")
    val key = value("product_key")
    return if (platform.isNullOrBlank() || key.isNullOrBlank()) null else FavoriteKey(platform, key)
}

/** BR-PRICE-08：收藏里汇总为数量，榜单略过且不改后续名次。 */
private fun DiscoveryItem.Product.hidden(): Boolean = card.value("rebate_basis") == "no_rebate" || card.value("availability") == "off_shelf"

internal enum class DiscoveryPhase { LOADING, READY, ERROR, EXPIRED, UNAVAILABLE }

internal enum class DiscoveryProblem { OFFLINE, RANK_UNAVAILABLE }

internal data class DiscoveryState(
    val source: DiscoverySource,
    val phase: DiscoveryPhase = DiscoveryPhase.LOADING,
    val categories: List<RankCategory> = emptyList(),
    val items: List<DiscoveryItem> = emptyList(),
    val nextCursor: String? = null,
    val channel: String? = null,
    val usedCursors: Set<String> = emptySet(),
    val problem: DiscoveryProblem? = null,
    val withdrawnRanks: Set<String> = emptySet(),
    /** 这次使用里已经知道买不了的商品（BR-PRICE-14）：只收起它的卡，名次不变；不计进查不到的收藏，也不随【清除】删掉。 */
    val collapsed: Set<FavoriteKey> = emptySet(),
) {
    val products = items.filterIsInstance<DiscoveryItem.Product>().filterNot { it.hidden() || it.favoriteKey in collapsed }
    val unavailable =
        items
            .filter { it is DiscoveryItem.Invalid || (it is DiscoveryItem.Product && it.hidden()) }
            .mapNotNullTo(linkedSetOf()) { it.favoriteKey }

    /** 顶部那条汇总里的件数；一张卡都不剩时连收起的也说一声，不留空白页。 */
    val unseen: Int
        get() = if (unavailable.isEmpty() && products.isEmpty() && nextCursor == null) collapsed.size else unavailable.size

    /** 按此刻的记录重新收起；没有变化就还是原来这一份。 */
    fun collapse(unbuyable: (FavoriteKey) -> Boolean): DiscoveryState {
        val keys = items.filterIsInstance<DiscoveryItem.Product>().mapNotNull { it.favoriteKey }
        val next = keys.filterTo(linkedSetOf()) { it !in unavailable && unbuyable(it) }
        return if (next == collapsed) this else copy(collapsed = next)
    }

    fun expired() = DiscoveryState(source, DiscoveryPhase.EXPIRED, withdrawnRanks = withdrawnRanks)

    fun failed(problem: DiscoveryProblem? = null) = copy(phase = DiscoveryPhase.ERROR, problem = problem)
}

/** 宿主按身份和配置创建，切换身份、筛选或离页时先撤销 owner 再 cancelOwned。不会主动发起请求。 */
internal class DiscoveryReader(
    private val api: PageApi,
    private val rankPlatforms: Set<String>,
    private val account: String?,
    private val gate: WalletRateGate? = null,
    /** 这次使用里已经知道买不了的商品（BR-PRICE-14）。 */
    private val unbuyable: (FavoriteKey) -> Boolean = { false },
) {
    suspend fun read(
        state: DiscoveryState,
        owner: CallOwnership,
        canRead: () -> Boolean = { true },
    ): DiscoveryState {
        // 没有新增可见商品时接着补页。错误只在用户点重试后续读，不能在这里自动重发。
        var page = state
        do {
            // 自动翻页也必须重新确认当前入口仍可用。不要在网络线程的 ownership 回调中读界面状态。
            val call = request(page, owner)?.takeIf { canRead() } ?: return page.expired()
            page = if (gate?.active == true) page.failed() else fetch(page, owner, call, canRead).collapse(unbuyable)
        } while (page.phase == DiscoveryPhase.READY && page.nextCursor != null && page.products.size == state.products.size)
        return page
    }

    private suspend fun fetch(
        state: DiscoveryState,
        owner: CallOwnership,
        call: ApiCall,
        canRead: () -> Boolean,
    ): DiscoveryState {
        val result = api.send(call)
        return when {
            !owner.stillOwned() || owner.epochs != api.epochs() || !canRead() -> {
                state.expired()
            }

            result is ApiResult.Success -> {
                DiscoveryMapper.page(state, result.data as? JsonObject)
            }

            result is ApiResult.Failure -> {
                if (result.code == LIMITED) gate?.start(ResultSignals.disableMillis(result))
                DiscoveryMapper.failure(state, result.code, result.data)
            }

            result is ApiResult.TransportFailure && result.kind == "disconnect" -> {
                state.failed(DiscoveryProblem.OFFLINE)
            }

            else -> {
                state.failed()
            }
        }
    }

    internal fun request(
        state: DiscoveryState,
        owner: CallOwnership,
    ): ApiCall? {
        val current = owner.stillOwned() && owner.epochs == api.epochs()
        val more = state.items.isEmpty() || state.nextCursor != null
        val permitted =
            when (val source = state.source) {
                is DiscoverySource.Hot -> source.platform in rankPlatforms && source.platform !in state.withdrawnRanks
                DiscoverySource.Favorites -> !account.isNullOrBlank()
            }
        if (!current || !more || !permitted) return null
        val query = mutableListOf<String>()
        val operation =
            when (val source = state.source) {
                is DiscoverySource.Hot -> {
                    query += "platform=" + percentEncode(source.platform)
                    source.category?.let { query += "category=" + percentEncode(it) }
                    "getHotRank"
                }

                DiscoverySource.Favorites -> {
                    "listFavorites"
                }
            }
        state.nextCursor?.let { query += "cursor=" + percentEncode(it) }
        return ApiCall(
            operationId = operation,
            query = query.takeIf { it.isNotEmpty() }?.joinToString("&"),
            ownership = owner,
            expectedAccount = account,
        )
    }
}

private const val LIMITED = 42901

internal object DiscoveryMapper {
    private const val BAD_QUERY = 20001
    private const val RANK_FAILURE = 50304

    fun failure(
        state: DiscoveryState,
        code: Int,
        data: JsonObject,
    ): DiscoveryState {
        val fields = data["fields"] as? JsonArray
        return when {
            code == BAD_QUERY && fields?.contains(JsonPrimitive("cursor")) == true -> {
                state.expired()
            }

            code == BAD_QUERY && fields?.contains(JsonPrimitive("category")) == true -> {
                state.expired().copy(source = (state.source as? DiscoverySource.Hot)?.copy(category = null) ?: state.source)
            }

            code == RANK_FAILURE && state.source is DiscoverySource.Hot -> {
                rankFailure(state, state.source, data)
            }

            else -> {
                state.failed()
            }
        }
    }

    private fun rankFailure(
        state: DiscoveryState,
        source: DiscoverySource.Hot,
        data: JsonObject,
    ): DiscoveryState {
        val platform = data.value("platform")
        val withdrawn = data.value("reason") == "rank_unavailable"
        return when {
            // 仅按服务端明确指明的当前平台撤下频道。清掉其旧页和类目，当前会话不再请求。
            withdrawn && platform == source.platform -> {
                DiscoveryState(source, DiscoveryPhase.UNAVAILABLE, withdrawnRanks = state.withdrawnRanks + source.platform)
            }

            state.nextCursor != null || (platform != null && platform != source.platform) -> {
                state.failed()
            }

            // 旧响应缺少平台，不能据此撤下某一频道。
            withdrawn -> {
                state.copy(phase = DiscoveryPhase.UNAVAILABLE, problem = DiscoveryProblem.RANK_UNAVAILABLE)
            }

            else -> {
                state.failed(DiscoveryProblem.RANK_UNAVAILABLE)
            }
        }
    }

    fun page(
        state: DiscoveryState,
        data: JsonObject?,
    ): DiscoveryState {
        val raw = data?.get("items") as? JsonArray
        val items = raw.orEmpty().mapNotNull { item(state.source, it as? JsonObject) }
        val cursor = data?.value("next_cursor")
        val hasCursor = cursor != null || data?.get("next_cursor") == JsonNull
        return when {
            raw == null || items.size != raw.size || !hasCursor -> {
                state.failed()
            }

            cursor != null && (cursor.isBlank() || cursor == state.nextCursor || cursor in state.usedCursors) -> {
                state.expired()
            }

            else -> {
                val next =
                    state.copy(
                        items = state.items + items,
                        nextCursor = cursor,
                        phase = DiscoveryPhase.READY,
                        problem = null,
                        usedCursors = state.usedCursors + listOfNotNull(state.nextCursor),
                    )
                if (next.source == DiscoverySource.Favorites) uniqueFavorites(next) else rankPage(state, next, data)
            }
        }
    }

    private fun uniqueFavorites(state: DiscoveryState) = state.copy(items = state.items.distinctBy { it.favoriteKey })

    private fun rankPage(
        state: DiscoveryState,
        next: DiscoveryState,
        data: JsonObject,
    ): DiscoveryState {
        val channel = data.value("channel")
        val categories = data["categories"] as? JsonArray
        val filters = categories.orEmpty().filterIsInstance<JsonObject>().mapNotNull(::category)
        return when {
            data.value("notice_key") != "rank.notice" || channel.isNullOrBlank() -> state.failed()
            state.channel != null && channel != state.channel -> state.expired()
            categories == null || filters.size != categories.size -> state.failed()
            else -> next.copy(channel = channel, categories = filters)
        }
    }

    private fun category(entry: JsonObject): RankCategory? {
        val id = entry.value("category_id")
        val name = entry.value("name")
        return if (id.isNullOrBlank() || name.isNullOrBlank()) null else RankCategory(id, name)
    }

    private fun item(
        source: DiscoverySource,
        raw: JsonObject?,
    ): DiscoveryItem? {
        val card = raw?.get("product_card") as? JsonObject ?: return null
        return when (source) {
            is DiscoverySource.Hot -> {
                val rank = (raw["rank"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                val valid = card.value("platform") == source.platform && rank != null && rank > 0
                if (valid) DiscoveryItem.Product(card, rank, raw.value("sales_text")) else null
            }

            DiscoverySource.Favorites -> {
                favorite(raw, card)
            }
        }
    }

    private fun favorite(
        raw: JsonObject,
        card: JsonObject,
    ): DiscoveryItem? {
        val key = raw.favoriteKey() ?: return null
        return when ((raw["invalid"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull) {
            true -> {
                DiscoveryItem.Invalid(key)
            }

            false -> {
                when {
                    card.favoriteKey() != key -> null
                    card.value("availability") == "off_shelf" -> DiscoveryItem.Invalid(key)
                    else -> DiscoveryItem.Product(card)
                }
            }

            null -> {
                null
            }
        }
    }
}

internal fun JsonObject.value(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
