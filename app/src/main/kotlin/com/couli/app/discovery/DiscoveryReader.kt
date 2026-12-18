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
    data class Product(
        val card: JsonObject,
        val rank: Int? = null,
        val sales: String? = null,
    ) : DiscoveryItem

    // 失效商品只保留标题与图片，不把旧报价或跳转参数交给卡片。
    data class Invalid(
        val title: String?,
        val image: String?,
    ) : DiscoveryItem
}

/** 无返利的商品不出卡（BR-PRICE-08 细则）：收藏里汇总成一条提示，榜单直接略过。 */
internal fun DiscoveryItem.hasNoRebate(): Boolean = this is DiscoveryItem.Product && card.value("rebate_basis") == "no_rebate"

internal enum class DiscoveryPhase { LOADING, READY, ERROR, EXPIRED, UNAVAILABLE }

internal data class DiscoveryState(
    val source: DiscoverySource,
    val phase: DiscoveryPhase = DiscoveryPhase.LOADING,
    val categories: List<RankCategory> = emptyList(),
    val items: List<DiscoveryItem> = emptyList(),
    val nextCursor: String? = null,
    val channel: String? = null,
) {
    fun expired() = DiscoveryState(source, DiscoveryPhase.EXPIRED)

    fun failed() = copy(phase = DiscoveryPhase.ERROR)
}

/** 宿主按身份和配置创建，切换身份、筛选或离页时先撤销 owner 再 cancelOwned。不会主动发起请求。 */
internal class DiscoveryReader(
    private val api: PageApi,
    private val rankPlatforms: Set<String>,
    private val account: String?,
    private val gate: WalletRateGate? = null,
) {
    suspend fun read(
        state: DiscoveryState,
        owner: CallOwnership,
    ): DiscoveryState {
        val call = request(state, owner) ?: return state.expired()
        return if (gate?.active == true) state.failed() else fetch(state, owner, call)
    }

    private suspend fun fetch(
        state: DiscoveryState,
        owner: CallOwnership,
        call: ApiCall,
    ): DiscoveryState {
        val result = api.send(call)
        return when {
            !owner.stillOwned() || owner.epochs != api.epochs() -> {
                state.expired()
            }

            result is ApiResult.Success -> {
                DiscoveryMapper.page(state, result.data as? JsonObject)
            }

            result is ApiResult.Failure -> {
                if (result.code == LIMITED) gate?.start(ResultSignals.disableMillis(result))
                DiscoveryMapper.failure(state, result.code, result.data)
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
                is DiscoverySource.Hot -> source.platform in rankPlatforms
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
                DiscoveryState((state.source as? DiscoverySource.Hot)?.copy(category = null) ?: state.source, DiscoveryPhase.EXPIRED)
            }

            code == RANK_FAILURE && data.value("reason") == "rank_unavailable" -> {
                DiscoveryState(state.source, DiscoveryPhase.UNAVAILABLE)
            }

            else -> {
                state.failed()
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

            cursor != null && (cursor.isBlank() || cursor == state.nextCursor) -> {
                state.expired()
            }

            else -> {
                val next = state.copy(items = state.items + items, nextCursor = cursor, phase = DiscoveryPhase.READY)
                if (next.source == DiscoverySource.Favorites) uniqueFavorites(next) else rankPage(state, next, data)
            }
        }
    }

    private fun uniqueFavorites(state: DiscoveryState): DiscoveryState {
        val seen = mutableSetOf<Pair<String?, String?>>()
        return state.copy(
            items =
                state.items.filter { item ->
                    item !is DiscoveryItem.Product || seen.add(item.card.value("platform") to item.card.value("product_key"))
                },
        )
    }

    private fun rankPage(
        state: DiscoveryState,
        next: DiscoveryState,
        data: JsonObject,
    ): DiscoveryState {
        val channel = data.value("channel")
        val categories = data["categories"] as? JsonArray
        val filters = categories.orEmpty().filterIsInstance<JsonObject>().mapNotNull(::category)
        return when {
            data.value("notice_key") != "rank.notice" || channel == null -> state.failed()
            state.channel != null && channel != state.channel -> state.expired()
            categories == null || filters.size != categories.size -> state.failed()
            else -> next.copy(channel = channel, categories = filters)
        }
    }

    private fun category(entry: JsonObject): RankCategory? {
        val id = entry.value("category_id")
        val name = entry.value("name")
        return if (id == null || name == null) null else RankCategory(id, name)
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
        val valid = listOf("platform", "product_key").all { !card.value(it).isNullOrBlank() && card.value(it) == raw.value(it) }
        return when ((raw["invalid"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull) {
            true -> DiscoveryItem.Invalid(card.value("title"), card.value("image"))
            false -> if (valid) DiscoveryItem.Product(card) else null
            null -> null
        }
    }
}

internal fun JsonObject.value(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
