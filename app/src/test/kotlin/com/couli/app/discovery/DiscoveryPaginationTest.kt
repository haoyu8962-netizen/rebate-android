package com.couli.app.discovery

import com.couli.app.home.HomeVisualApi
import com.couli.app.me.MeVisualFixtures
import com.couli.app.share.PromotionFixture.Companion.favorite
import com.couli.app.share.PromotionFixture.Companion.favorites
import com.couli.app.share.PromotionFixture.Companion.json
import com.couli.core.network.CallOwnership
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryPaginationTest {
    private val api = HomeVisualApi()
    private val reader = DiscoveryReader(api, setOf("jd"), "user")
    private val saved = DiscoveryState(DiscoverySource.Favorites)
    private var live = true
    private val owner = CallOwnership(api.epochs()) { live }

    private fun hidden(
        key: String,
        next: String,
    ) = JsonObject(favorites(favorite(key, invalid = true)) + ("next_cursor" to JsonPrimitive(next)))

    @Test fun hiddenPagesAreDeduplicatedAndSkippedUntilAUsableItemArrives() =
        runTest {
            api.reply = {
                when (it.query) {
                    null -> MeVisualFixtures.ok(hidden("jd:1", "a"))
                    "cursor=a" -> MeVisualFixtures.ok(hidden("jd:1", "b"))
                    "cursor=b" -> MeVisualFixtures.ok(favorites(favorite("jd:2", basis = "no_rebate"), favorite("jd:3")))
                    else -> error("unexpected cursor")
                }
            }
            val page = reader.read(saved, owner)
            assertEquals(DiscoveryPhase.READY, page.phase)
            assertEquals(listOf(null, "cursor=a", "cursor=b"), api.calls.map { it.query })
            assertEquals(setOf(FavoriteKey("jd", "jd:1"), FavoriteKey("jd", "jd:2")), page.unavailable)
            assertEquals(listOf("jd:3"), page.products.map { it.card.value("product_key") })
        }

    @Test fun failureStopsAndExplicitRetryResumesAtTheFailedCursor() =
        runTest {
            api.reply = {
                if (it.query == null) MeVisualFixtures.ok(hidden("jd:1", "second")) else MeVisualFixtures.offline()
            }
            val failed = reader.read(saved, owner)
            assertEquals(DiscoveryPhase.ERROR, failed.phase)
            assertEquals(DiscoveryProblem.OFFLINE, failed.problem)
            assertTrue(failed.products.isEmpty())
            assertEquals(1, failed.unavailable.size)
            assertEquals(2, api.calls.size)
            api.reply = { MeVisualFixtures.ok(favorites(favorite("jd:2"))) }
            val result = reader.read(failed, owner)
            assertEquals(listOf(null, "cursor=second", "cursor=second"), api.calls.map { it.query })
            assertEquals(DiscoveryPhase.READY, result.phase)
            assertEquals(1, result.unavailable.size)
            assertEquals(null, result.problem)
            assertEquals(1, result.products.size)
        }

    @Test fun unavailableRankDuringPaginationRetainsTheSameRankAndCursor() {
        val first = DiscoveryItem.Product(json("""{"platform":"jd","product_key":"jd:1"}"""), rank = 7)
        val previous = DiscoveryState(DiscoverySource.Hot("jd"), DiscoveryPhase.LOADING, items = listOf(first), nextCursor = "next")
        val failed = DiscoveryMapper.failure(previous, 50304, json("""{"reason":"rank_unavailable"}"""))
        assertEquals(DiscoveryPhase.ERROR, failed.phase)
        assertEquals(7, failed.products.single().rank)
        assertEquals("next", failed.nextCursor)
    }

    @Test fun repeatedCursorCannotCreateAnInfiniteReadLoop() =
        runTest {
            api.reply = {
                check(api.calls.size <= 3)
                MeVisualFixtures.ok(hidden("jd:1", if (it.query == "cursor=a") "b" else "a"))
            }
            val result = reader.read(saved, owner)
            assertEquals(3, api.calls.size)
            assertEquals(saved.expired(), result)
        }

    @Test fun losingOwnershipStopsFurtherReads() =
        runTest {
            api.reply = {
                live = false
                MeVisualFixtures.ok(hidden("jd:1", "a"))
            }
            assertEquals(saved.expired(), reader.read(saved, owner))
            assertEquals(1, api.calls.size)
        }

    /** 这次使用里已经知道买不了的商品（BR-PRICE-14）：只收起它的卡；整页都收起就接着读下一页，不算进查不到的收藏。 */
    @Test fun knownUnbuyableProductsAreCollapsedButNotCountedAsMissing() =
        runTest {
            val known = setOf(FavoriteKey("jd", "jd:1"), FavoriteKey("jd", "jd:3"))
            val knowing = DiscoveryReader(api, setOf("jd"), "user") { it in known }
            api.reply = {
                val page =
                    if (it.query == null) {
                        JsonObject(favorites(favorite("jd:1")) + ("next_cursor" to JsonPrimitive("a")))
                    } else {
                        favorites(favorite("jd:2"), favorite("jd:3"), favorite("jd:4", invalid = true))
                    }
                MeVisualFixtures.ok(page)
            }
            val page = knowing.read(saved, owner)
            assertEquals(listOf(null, "cursor=a"), api.calls.map { it.query })
            assertEquals(listOf("jd:2"), page.products.map { it.card.value("product_key") })
            assertEquals(known, page.collapsed)
            assertEquals("【清除】删不到收起的商品", setOf(FavoriteKey("jd", "jd:4")), page.unavailable)
            assertEquals(1, page.unseen)
        }

    @Test fun rankWithOnlyHiddenProductsResumesWithoutRenumberingTheNextPage() =
        runTest {
            api.reply = {
                val rank = if (it.query == "platform=jd") 1 else 2
                val basis = if (rank == 1) "no_rebate" else "normal"
                val cursor = if (rank == 1) "\"next\"" else "null"
                MeVisualFixtures.ok(
                    json(
                        """{"channel":"sales","categories":[],"notice_key":"rank.notice","next_cursor":$cursor,
                           "items":[{"rank":$rank,"product_card":{"platform":"jd","rebate_basis":"$basis"}}]}""",
                    ),
                )
            }
            val result = reader.read(DiscoveryState(DiscoverySource.Hot("jd")), owner)
            assertEquals(listOf(2), result.products.map { it.rank })
            assertEquals(listOf("platform=jd", "platform=jd&cursor=next"), api.calls.map { it.query })
        }
}
