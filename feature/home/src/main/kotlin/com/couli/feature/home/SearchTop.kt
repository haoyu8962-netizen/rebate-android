package com.couli.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.home.HomeCard
import com.couli.core.home.HomeDropReason
import com.couli.core.home.HomeDropped
import com.couli.core.home.HomeJson
import com.couli.core.home.HomePage
import com.couli.core.home.HomeSourceKind
import com.couli.core.home.RouteTarget
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal const val SEARCH_PAGE_KEY = "search"
private const val SEARCH_TOP = "search_top"

/**
 * 搜索只读一个独立运营位，不拿首页内容兜底。条目能不能放由 [opens] 定（BR-TEXT-30）：不合的只去掉那一条，原因记进 [HomePage.dropped]；
 * 一条不剩、位置不对或内容不合时 [HomePage.kept] 为空。
 */
internal fun searchTopPage(
    raw: JsonObject,
    platform: String,
    version: String,
    opens: (RouteTarget) -> Boolean,
): HomePage {
    val section = (raw["sections"] as? JsonArray)?.singleOrNull() as? JsonObject
    val page = HomeJson.parse(raw, platform, version)
    if (section == null || page.pageKey != SEARCH_PAGE_KEY) return page.copy(kept = emptyList(), dropped = emptyList())
    val card = page.kept.singleOrNull()?.takeIf { it.id == SEARCH_TOP }
    val dropped = page.dropped.toMutableList()

    fun refuse(source: HomeCard) {
        dropped += HomeDropped(source.id, source.type, source.version, HomeDropReason.BAD_ACTION)
    }

    val safe =
        when (card) {
            is HomeCard.Banner -> {
                val items = card.items.filter { opens(it.action) }
                if (items.size < card.items.size) refuse(card)
                card.copy(items = items).takeIf { items.isNotEmpty() }
            }

            is HomeCard.ProductScroll -> {
                val source = section["data_source"] as? JsonObject
                val pool = source?.get("pool_id") as? JsonPrimitive
                val more = card.moreAction?.takeIf(opens)
                if (more != card.moreAction) refuse(card)
                card
                    .copy(moreAction = more)
                    .takeIf { it.source.kind == HomeSourceKind.PRODUCT_POOL && pool?.isString == true && pool.content.isNotBlank() }
            }

            else -> {
                null
            }
        }
    return page.copy(kept = listOfNotNull(safe), dropped = dropped)
}

/** 横幅由用户手动翻页，不干扰结果列表的滚动与读屏。 */
@Composable
fun SearchTopContent(controller: HomeController) {
    val state by controller.state.collectAsStateWithLifecycle()
    val card = state.cards.singleOrNull() ?: return
    if (!controller.owned()) return
    Column(Modifier.testTag(SEARCH_TOP), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        when (card) {
            is HomeCardUi.Banner -> {
                BannerCard(card, controller, active = false)
            }

            is HomeCardUi.ProductScroll -> {
                ProductScrollCard(card, controller, inset = CouliSpacing.space0)
                if (state.disclaimers.isNotEmpty()) HomeDisclaimerFooter(state.disclaimers)
            }

            else -> {
                Unit
            }
        }
    }
}
