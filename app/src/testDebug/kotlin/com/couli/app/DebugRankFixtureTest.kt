package com.couli.app

import com.couli.app.discovery.DiscoveryMapper
import com.couli.app.discovery.DiscoveryPhase
import com.couli.app.discovery.DiscoverySource
import com.couli.app.discovery.DiscoveryState
import com.couli.app.discovery.value
import java.net.UnknownHostException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 用页面真实的解析器消费调试响应，场景与 rank/hot 请求保持一致。 */
class DebugRankFixtureTest {
    private fun request(
        platform: String,
        category: String? = null,
        cursor: String? = null,
    ) = "https://api.test.couli.invalid/v1/rank/hot"
        .toHttpUrl()
        .newBuilder()
        .addQueryParameter("platform", platform)
        .apply {
            if (category != null) addQueryParameter("category", category)
            if (cursor != null) addQueryParameter("cursor", cursor)
        }.build()

    @Test fun channelsDoNotCrossPlatformsOrInventSalesOrRenumberTheNextPage() {
        for (platform in listOf("taobao", "jd", "pdd")) {
            val demo = DebugRankFixture(RankScene.NORMAL)
            val initial = DiscoveryState(DiscoverySource.Hot(platform))
            val first = DiscoveryMapper.page(initial, demo.answer(request(platform)).data)
            assertEquals(DiscoveryPhase.READY, first.phase)
            assertEquals(listOf(1, 2, 4), first.products.map { it.rank })
            assertTrue(first.products.any { it.sales == null })
            assertTrue(first.products.all { it.card.value("platform") == platform })
            assertTrue(first.products.all { it.favoriteKey != null })
            val cursor = requireNotNull(first.nextCursor)
            val more = demo.answer(request(platform, cursor = cursor))
            val last = DiscoveryMapper.page(first, more.data)
            assertEquals(listOf(1, 2, 4, 5, 6), last.products.map { it.rank })
            assertEquals(
                last.products.size,
                last.products
                    .map { it.favoriteKey }
                    .toSet()
                    .size,
            )
            assertNull(last.nextCursor)
            assertEquals(20001, demo.answer(request(platform, first.categories.first().id, cursor)).code)
            val category = demo.answer(request(platform, first.categories.first().id))
            assertEquals(0, category.code)
            assertEquals(
                1,
                DiscoveryMapper
                    .page(initial, category.data)
                    .products
                    .first()
                    .rank,
            )
            assertNull(category.data.value("next_cursor"))
        }
    }

    @Test fun anEmptyCategoryCanReturnToAllAndARevokedSourceDoesNotDisableOtherSources() {
        val demo = DebugRankFixture(RankScene.NORMAL)
        val all = demo.answer(request("jd"))
        val cat = (all.data.getValue("categories") as JsonArray).last() as JsonObject
        val empty = demo.answer(request("jd", cat.getValue("category_id").jsonPrimitive.content))
        assertEquals(JsonArray(emptyList()), empty.data["items"])
        assertTrue((all.data.getValue("items") as JsonArray).isNotEmpty())
        assertEquals(20001, demo.answer(request("jd", "gone")).code)
        val withdrawn = DebugRankFixture(RankScene.WITHDRAWN)
        val error = withdrawn.answer(request("taobao"))
        assertEquals(50304, error.code)
        assertEquals("rank_unavailable", error.data.value("reason"))
        assertEquals("taobao", error.data.value("platform"))
        assertEquals(0, withdrawn.answer(request("jd")).code)
        assertTrue(DebugRankFixture(RankScene.NO_SOURCES).platforms.isEmpty())
    }

    @Test fun outageAndPaginationFailuresAreReproducibleAndRetryUsesTheSameCursor() {
        val first = request("jd")
        val outage = DebugRankFixture(RankScene.TIMEOUT)
        val down = outage.answer(first)
        assertEquals(50304, down.code)
        assertNull(down.data.value("reason"))
        assertEquals("jd", down.data.value("platform"))
        assertEquals(0, outage.answer(first).code)
        val page = DebugRankFixture(RankScene.PAGE_ERROR)
        val ready = page.answer(first)
        assertEquals(0, ready.code)
        val next = request("jd", cursor = requireNotNull(ready.data.value("next_cursor")))
        assertEquals(50304, page.answer(next).code)
        assertEquals(0, page.answer(next).code)
    }

    @Test fun anEmptyFeedHasNoCursorAndOfflineNeverReturnsAnEmptySuccess() {
        val url = request("jd")
        val initial = DiscoveryState(DiscoverySource.Hot("jd"))
        val answer = DebugRankFixture(RankScene.EMPTY).answer(url)
        val empty = DiscoveryMapper.page(initial, answer.data)
        assertEquals(DiscoveryPhase.READY, empty.phase)
        assertNull(empty.nextCursor)
        assertTrue(empty.items.isEmpty())
        assertTrue(empty.categories.isNotEmpty())
        val offline = DebugRankFixture(RankScene.OFFLINE)
        repeat(2) { assertThrows(UnknownHostException::class.java) { offline.answer(url) } }
    }

    @Test fun anExpiredCursorDropsTheWholePageAndARefreshStartsOver() {
        val demo = DebugRankFixture(RankScene.EXPIRED)
        val firstUrl = request("taobao")
        val initial = DiscoveryState(DiscoverySource.Hot("taobao"))
        val first = DiscoveryMapper.page(initial, demo.answer(firstUrl).data)
        val cursor = requireNotNull(first.nextCursor)
        val bad = demo.answer(request("taobao", cursor = cursor))
        val rejected = DiscoveryMapper.failure(first, bad.code, bad.data)
        assertEquals(DiscoveryPhase.EXPIRED, rejected.phase)
        assertTrue(rejected.items.isEmpty())
        assertNull(rejected.nextCursor)
        val fresh = DiscoveryMapper.page(initial, demo.answer(firstUrl).data)
        assertEquals(first, fresh)
        val end = demo.answer(request("taobao", cursor = fresh.nextCursor))
        assertEquals(DiscoveryPhase.READY, DiscoveryMapper.page(fresh, end.data).phase)
        assertNull(DiscoveryMapper.page(fresh, end.data).nextCursor)
    }

    @Test fun badPayloadAndRateLimitExerciseTheRealErrorsInsteadOfFallingBackToProducts() {
        val url = request("taobao")
        val initial = DiscoveryState(DiscoverySource.Hot("taobao"))
        val malformed = DebugRankFixture(RankScene.MALFORMED)
        val parsed = DiscoveryMapper.page(initial, malformed.answer(url).data)
        assertEquals(DiscoveryPhase.ERROR, parsed.phase)
        assertTrue(parsed.items.isEmpty())
        val limited = DebugRankFixture(RankScene.LIMITED)
        val denied = limited.answer(url)
        assertEquals(42901, denied.code)
        assertTrue(requireNotNull(denied.retryAfterSeconds) > 0)
        assertEquals(0, limited.answer(url).code)
    }
}
