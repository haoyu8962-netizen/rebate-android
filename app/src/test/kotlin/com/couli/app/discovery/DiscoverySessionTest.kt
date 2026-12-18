package com.couli.app.discovery

import com.couli.app.home.HomeVisualApi
import com.couli.app.me.MeVisualEnv
import com.couli.app.me.MeVisualFixtures
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeGates
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverySessionTest {
    private val api = HomeVisualApi()
    private val env = MeVisualEnv().apply { routes += setOf(HOT_RANK, FAVORITES) }
    private val source = DiscoverySource.Hot("jd")

    private fun body(raw: String) = Json.parseToJsonElement(raw).jsonObject

    @Test
    fun onlyListedOpenPlatformsAndNoFallback() {
        val data = body("""{"features":{"rank_platforms":["jd","taobao","jd","abc",3]}}""")
        assertEquals(listOf("jd"), availableRanks(data) { if (it == "taobao") "maintenance" else "on" })
        assertTrue(availableRanks(null) { "on" }.isEmpty())
        assertTrue(availableRanks(data) { null }.isEmpty())
    }

    @Test
    fun noRankChannelsNoRequest() =
        runTest {
            val deps = MeDeps(api, env, MeGates(this), service = this)
            val session = DiscoverySession(deps, env.identity(), emptyList(), source)
            session.fetch()
            assertEquals(DiscoveryPhase.UNAVAILABLE, session.state.phase)
            assertTrue(api.calls.isEmpty())
        }

    @Test
    fun revokedOrChangedAccountCannotReuseFavorites() =
        runTest {
            val deps = MeDeps(api, env, MeGates(this), service = this)
            val session = DiscoverySession(deps, env.identity(), emptyList(), DiscoverySource.Favorites)
            api.reply = {
                env.identityFlow.value = env.identity().copy(epoch = 2)
                MeVisualFixtures.ok(body("""{"items":[{"invalid":true,"product_card":{"title":"old"}}],"next_cursor":"more"}"""))
            }
            session.fetch()
            assertTrue(session.state.items.isEmpty())
            assertEquals("listFavorites", api.calls.single().operationId)
            session.load(DiscoveryState(DiscoverySource.Favorites))
            session.fetch()
            assertEquals(1, api.calls.size)
        }

    @Test
    fun rateLimitIsSharedAcrossFavoritePickerAndList() =
        runTest {
            val deps = MeDeps(api, env, MeGates(backgroundScope), service = this)
            api.reply = { MeVisualFixtures.failure(42901) }
            val session = DiscoverySession(deps, env.identity(), emptyList(), DiscoverySource.Favorites)
            session.fetch()
            assertTrue(deps.gates.discovery.active)
            val picker = DiscoveryReader(api, emptySet(), env.identity().account, deps.gates.discovery)
            val owner =
                com.couli.core.network
                    .CallOwnership(api.epochs()) { true }
            picker.read(DiscoveryState(DiscoverySource.Favorites), owner)
            assertEquals(1, api.calls.size)
            deps.gates.discovery.reset()
        }

    @Test
    fun earlierResultCannotReplaceNewFilter() =
        runTest {
            val deps = MeDeps(api, env, MeGates(this), service = this)
            val session = DiscoverySession(deps, env.identity(), listOf("jd", "taobao"), source)
            api.reply = {
                session.load(DiscoveryState(DiscoverySource.Hot("taobao")))
                MeVisualFixtures.ok(
                    body("""{"categories":[],"channel":"sales","notice_key":"rank.notice","items":[],"next_cursor":null}"""),
                )
            }
            session.fetch()
            assertEquals(DiscoverySource.Hot("taobao"), session.state.source)
            assertEquals(DiscoveryPhase.LOADING, session.state.phase)
            assertEquals("platform=jd", api.calls.single().query)
            session.close()
            session.fetch()
            assertEquals(1, api.calls.size)
        }
}
