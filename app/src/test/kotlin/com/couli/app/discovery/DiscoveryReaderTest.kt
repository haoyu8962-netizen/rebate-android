package com.couli.app.discovery

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiscoveryReaderTest {
    private val hot = DiscoveryState(DiscoverySource.Hot("jd"))
    private val favorites = DiscoveryState(DiscoverySource.Favorites)
    private val api =
        object : PageApi {
            override suspend fun send(call: ApiCall): ApiResult = error("unexpected network call")

            override fun cancelOwned(owner: CallOwnership) = Unit

            override fun epochs() = CallEpochs(1L, 1L)
        }
    private val owner = CallOwnership(api.epochs()) { true }
    private val reader = DiscoveryReader(api, setOf("jd"), "test")

    private fun data(json: String) = Json.parseToJsonElement(json).jsonObject

    private fun rank(
        number: Int,
        cursor: String,
    ) = data(
        """{"categories":[{"name":"Books","category_id":"a/b"}],"channel":"sales","notice_key":"rank.notice",
            "items":[{"rank":$number,"sales_text":null,"product_card":{"platform":"jd"}}],"next_cursor":$cursor}""",
    )

    @Test
    fun rankAppendsPagesWithoutRenumberingOrInventingSales() {
        val first = DiscoveryMapper.page(hot, rank(1, "\"x\""))
        val second = DiscoveryMapper.page(first, rank(2, "null"))
        assertEquals(DiscoveryPhase.READY, second.phase)
        assertEquals(listOf(1, 2), second.items.map { (it as DiscoveryItem.Product).rank })
        assertNull((second.items.first() as DiscoveryItem.Product).sales)
        assertEquals("a/b", second.categories.single().id)
        assertNull(reader.request(second, owner))
    }

    @Test
    fun queryEscapesCategoryAndCursorAndBindsIdentity() {
        val state = DiscoveryState(DiscoverySource.Hot("jd", "a/b"), nextCursor = "+&")
        val call = requireNotNull(reader.request(state, owner))
        assertEquals("getHotRank", call.operationId)
        assertEquals("platform=jd&category=a%2Fb&cursor=%2B%26", call.query)
        assertNull(call.body)
        val saved = requireNotNull(reader.request(favorites, owner))
        assertEquals("listFavorites", saved.operationId)
        assertEquals("test", saved.expectedAccount)
        assertNull(saved.query)
    }

    @Test
    fun blockedPlatformLoggedOutOrRevokedOwnerCannotRead() {
        val guest = DiscoveryReader(api, emptySet(), null)
        assertNull(guest.request(hot, owner))
        assertNull(guest.request(favorites, owner))
        assertNull(reader.request(favorites, CallOwnership(api.epochs()) { false }))
    }

    @Test
    fun expiredCursorDropsStaleListButTransientErrorsKeepIt() {
        val first = DiscoveryMapper.page(hot, rank(1, "\"x\""))
        val expired = DiscoveryMapper.failure(first, 20001, data("""{"fields":["cursor"]}"""))
        assertEquals(hot.expired(), expired)
        assertEquals(expired, DiscoveryMapper.page(first, rank(2, "\"x\"")))
        assertEquals(first.failed(), DiscoveryMapper.failure(first, 50304, data("{}")))
    }

    @Test
    fun unavailableRankCannotFallBackToProductFeed() {
        val hidden = DiscoveryMapper.failure(hot, 50304, data("""{"reason":"rank_unavailable"}"""))
        assertEquals(DiscoveryPhase.UNAVAILABLE, hidden.phase)
        assertEquals(emptyList<DiscoveryItem>(), hidden.items)
    }

    @Test
    fun invalidFavoriteRetainsNoPriceOrAction() {
        val payload =
            data(
                """{"items":[{"platform":"jd","product_key":"jd:1","invalid":true,
                    "product_card":{"title":"old","image":null,"price_fen":500,"link_id":"unsafe"}}],
                    "next_cursor":null}""",
            )
        val page = DiscoveryMapper.page(favorites, payload)
        assertEquals(DiscoveryItem.Invalid(FavoriteKey("jd", "jd:1")), page.items.single())
        assertEquals(emptyList<DiscoveryItem.Product>(), page.products)
    }

    @Test
    fun missingOrContradictoryDeletionReferencesCannotProduceAnAction() {
        val malformed = data("""{"items":[{"invalid":true,"product_card":{"title":"old"}}],"next_cursor":null}""")
        val mismatch =
            data(
                """{"items":[{"platform":"jd","product_key":"jd:1","invalid":false,
                    "product_card":{"platform":"jd","product_key":"jd:2"}}],"next_cursor":null}""",
            )
        for (payload in listOf(malformed, mismatch)) {
            val page = DiscoveryMapper.page(favorites, payload)
            assertEquals(DiscoveryPhase.ERROR, page.phase)
            assertEquals(emptyList<DiscoveryItem>(), page.items)
        }
    }

    @Test
    fun emptyFavoritesAreDistinctFromMalformedData() {
        assertEquals(DiscoveryPhase.READY, DiscoveryMapper.page(favorites, data("""{"items":[],"next_cursor":null}""")).phase)
        assertEquals(DiscoveryPhase.ERROR, DiscoveryMapper.page(favorites, data("{}")).phase)
    }
}
