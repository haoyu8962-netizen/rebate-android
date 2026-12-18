package com.couli.app.share

import com.couli.app.DebugFakeMe
import com.couli.app.DebugFakeSearch
import com.couli.app.discovery.DiscoveryItem
import com.couli.app.discovery.DiscoveryMapper
import com.couli.app.discovery.DiscoverySource
import com.couli.app.discovery.DiscoveryState
import com.couli.core.me.MeJson
import com.couli.core.me.canBackfill
import com.couli.core.me.promotionEntries
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PromoFixtureTest {
    @get:Rule val dir = TemporaryFolder()

    @Test
    fun minorAndUnboundAreDistinctAndOnlyOneMockBindingCanSucceed() {
        val state = dir.newFile()
        val fake = DebugFakeMe(state)
        val body = Json.parseToJsonElement("""{"invite_code":"K7M2QX"}""").jsonObject

        fun me(): com.couli.core.me.Me {
            val data = checkNotNull(fake.answer("GET", "/v1/me", body, "none", true)).second
            return checkNotNull(MeJson.me(Json.parseToJsonElement(data)))
        }

        fun bind() = checkNotNull(fake.answer("POST", "/v1/me/inviter", body, "none", true)).first
        state.writeText("me=minor")
        assertTrue(me().promotionEntries(setOf("InviteShare"), true).isEmpty())
        state.writeText("me=unbound")
        assertTrue(me().canBackfill())
        assertEquals(0, bind())
        assertFalse(me().canBackfill())
        assertEquals(30402, bind())
    }

    @Test
    fun favoriteFixtureIncludesAnExpiredItemAndTwoReadyCards() {
        val response = checkNotNull(DebugFakeSearch.answer("/v1/me/favorites", null) { false })
        val page = DiscoveryMapper.page(DiscoveryState(DiscoverySource.Favorites), Json.parseToJsonElement(response.second).jsonObject)
        assertEquals(2, page.items.filterIsInstance<DiscoveryItem.Product>().size)
        assertEquals(1, page.items.filterIsInstance<DiscoveryItem.Invalid>().size)
    }
}
