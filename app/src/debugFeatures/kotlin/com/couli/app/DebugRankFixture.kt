// Debug / staging 的榜单数据只通过本机 interceptor 交付，不写配置、缓存或路由覆盖文件。
@file:Suppress("MagicNumber")

package com.couli.app

import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.HttpUrl

internal enum class RankScene(
    val label: String,
) {
    NORMAL("Rank gaps + missing sales"),
    EMPTY("Empty list"),
    NO_SOURCES("No eligible platform"),
    TIMEOUT("50304 timeout once"),
    WITHDRAWN("50304 channel withdrawn"),
    PAGE_ERROR("Page 2 fails once"),
    EXPIRED("Expired cursor once"),
    LIMITED("42901 rate limit once"),
    OFFLINE("Offline"),
    MALFORMED("Malformed data once"),
}

internal data class RankReply(
    val code: Int,
    val data: JsonObject,
    val retryAfterSeconds: Int? = null,
)

/** 每次从面板打开独立计一次故障。翻页重试只能使用当前平台和类目的游标。 */
internal class DebugRankFixture(
    val scene: RankScene,
) {
    val platforms = if (scene == RankScene.NO_SOURCES) emptyList() else listOf("taobao", "jd", "pdd")
    private val pending = AtomicBoolean(true)

    fun answer(url: HttpUrl): RankReply {
        val platform = url.queryParameter("platform")
        val category = url.queryParameter("category")
        val cursor = url.queryParameter("cursor")
        return when {
            platform == null || platform !in platforms -> invalid("platform")
            category != null && category !in CATEGORIES -> invalid("category")
            cursor != null && (category != null || cursor != next(platform)) -> invalid("cursor")
            else -> failure(platform, cursor != null) ?: page(platform, category, cursor != null)
        }
    }

    private fun failure(
        platform: String,
        more: Boolean,
    ): RankReply? =
        when (scene) {
            RankScene.OFFLINE -> throw UnknownHostException("Local rank preview")
            RankScene.WITHDRAWN -> if (platform == platforms.first()) unavailable(platform, withdrawn = true) else null
            RankScene.TIMEOUT -> once { unavailable(platform) }
            RankScene.PAGE_ERROR -> if (more) once { unavailable(platform) } else null
            RankScene.EXPIRED -> if (more) once { invalid("cursor") } else null
            RankScene.LIMITED -> once { RankReply(42901, JsonObject(emptyMap()), 5) }
            RankScene.MALFORMED -> once { RankReply(0, JsonObject(emptyMap())) }
            RankScene.NORMAL, RankScene.EMPTY, RankScene.NO_SOURCES -> null
        }

    private inline fun once(reply: () -> RankReply): RankReply? = if (pending.getAndSet(false)) reply() else null

    private fun unavailable(
        platform: String,
        withdrawn: Boolean = false,
    ) = RankReply(
        50304,
        buildJsonObject {
            put("platform", platform)
            if (withdrawn) put("reason", "rank_unavailable")
        },
    )

    private fun invalid(field: String) = RankReply(20001, buildJsonObject { putJsonArray("fields") { add(JsonPrimitive(field)) } })

    private fun next(platform: String) = "preview:$platform/+2"

    private fun page(
        platform: String,
        category: String?,
        more: Boolean,
    ): RankReply {
        val rows =
            when {
                scene == RankScene.EMPTY || category == "empty" -> emptyList()
                category == "breakfast" -> listOf(Row(1, "fb2", "320"), Row(2, "fb1"))
                more -> listOf(Row(5, "p2a", "260"), Row(6, "p2b"))
                else -> listOf(Row(1, "milk", "1.2万"), Row(2, "milk2"), Row(4, "milk3", "530"))
            }
        val data =
            buildJsonObject {
                put("channel", "demo-$platform")
                put("notice_key", "rank.notice")
                putJsonArray("categories") {
                    for ((id, label) in CATEGORIES) {
                        addJsonObject {
                            put("category_id", id)
                            put("name", label)
                        }
                    }
                }
                putJsonArray("items") {
                    rows.forEach { row -> add(row.item(platform)) }
                }
                if (category == null && !more && rows.isNotEmpty()) put("next_cursor", next(platform)) else put("next_cursor", JsonNull)
            }
        return RankReply(0, data)
    }

    private data class Row(
        val rank: Int,
        val id: String,
        val sales: String? = null,
    ) {
        fun item(platform: String) =
            buildJsonObject {
                put("rank", rank)
                put("sales_text", sales)
                put("product_card", DebugFakeSearch.rankCard(platform, id))
            }
    }

    private companion object {
        val CATEGORIES = mapOf("breakfast" to "早餐饮品", "empty" to "休闲零食")
    }
}
