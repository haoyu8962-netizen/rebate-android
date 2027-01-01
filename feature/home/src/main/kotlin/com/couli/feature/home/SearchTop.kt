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
import com.couli.core.home.HomeJson
import com.couli.core.home.HomePage
import com.couli.core.home.HomeSourceKind
import com.couli.core.home.RouteTarget
import com.couli.core.router.RouteAvailability
import com.couli.core.router.RouteParams
import com.couli.generated.Routes
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal const val SEARCH_PAGE_KEY = "search"
private const val SEARCH_TOP = "search_top"

/** 搜索只读一个独立运营位。不接受首页兜底、外链、交易或账户动作。剩余目标仍交 Router 复核。 */
internal fun searchTopPage(
    raw: JsonObject,
    platform: String,
    version: String,
): HomePage? {
    val section = (raw["sections"] as? JsonArray)?.singleOrNull() as? JsonObject
    val page = HomeJson.parse(raw, platform, version)
    val card = page.kept.singleOrNull()?.takeIf { section != null && page.pageKey == SEARCH_PAGE_KEY && it.id == SEARCH_TOP } ?: return null
    val safe =
        when (card) {
            is HomeCard.Banner -> {
                card.copy(items = card.items.filter { it.action.accepted(version) }).takeIf { it.items.isNotEmpty() }
            }

            is HomeCard.ProductScroll -> {
                val source = section?.get("data_source") as? JsonObject
                val pool = source?.get("pool_id") as? JsonPrimitive
                card
                    .copy(moreAction = card.moreAction?.takeIf { it.accepted(version) })
                    .takeIf { it.source.kind == HomeSourceKind.PRODUCT_POOL && pool?.isString == true && pool.content.isNotBlank() }
            }

            else -> {
                null
            }
        }
    return safe?.let { page.copy(kept = listOf(it)) }
}

private fun RouteTarget.accepted(version: String): Boolean {
    val spec = Routes.spec(route) ?: return false
    return route in setOf("Help", "Notice", "Search", "ProductDetail") &&
        RouteAvailability.available(route, version) && RouteParams.isValid(spec, routeParams)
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
