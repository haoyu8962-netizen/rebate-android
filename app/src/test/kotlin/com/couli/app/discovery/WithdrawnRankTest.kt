package com.couli.app.discovery

import com.couli.app.home.HomeVisualApi
import com.couli.app.me.MeVisualEnv
import com.couli.app.me.MeVisualFixtures
import com.couli.core.network.ApiResult
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeGates
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WithdrawnRankTest {
    private val api = HomeVisualApi()
    private val env = MeVisualEnv().apply { routes += HOT_RANK }

    private fun revoked(platform: String): ApiResult =
        (MeVisualFixtures.failure(50304) as ApiResult.Failure).copy(
            data = Json.parseToJsonElement("""{"platform":"$platform","reason":"rank_unavailable"}""").jsonObject,
        )

    @Test fun removalSelectsTheRemainingChannelAtAllCategoriesAndDoesNotRetryTheOldOne() =
        runTest {
            val deps = MeDeps(api, env, MeGates(backgroundScope), service = this)
            val source = DiscoverySource.Hot("taobao", "food")
            val session = DiscoverySession(deps, env.identity(), listOf("taobao", "jd"), source)
            api.reply = { revoked("taobao") }
            session.fetch()
            assertEquals(DiscoverySource.Hot("jd"), session.state.source)
            assertEquals(DiscoveryPhase.LOADING, session.state.phase)
            assertEquals(setOf("taobao"), session.state.withdrawnRanks)
            assertTrue(session.state.categories.isEmpty())
            assertTrue(session.state.items.isEmpty())
            assertEquals(1, session.generation)
            session.load(DiscoveryState(source))
            api.reply = { revoked("jd") }
            session.fetch()
            assertEquals(DiscoveryPhase.UNAVAILABLE, session.state.phase)
            assertEquals(setOf("taobao", "jd"), session.state.withdrawnRanks)
            session.load(DiscoveryState(source))
            session.load(DiscoveryState(DiscoverySource.Hot("jd")))
            assertEquals(1, session.generation)
            assertEquals(listOf("platform=taobao&category=food", "platform=jd"), api.calls.map { it.query })
        }

    @Test fun aLateLimitAfterTheRankRouteClosesCannotBlockFavorites() =
        runTest {
            val deps = MeDeps(api, env, MeGates(backgroundScope), service = this)
            val session = DiscoverySession(deps, env.identity(), listOf("jd"), DiscoverySource.Hot("jd"))
            api.reply = {
                env.routes -= HOT_RANK
                MeVisualFixtures.failure(42901)
            }
            session.fetch()
            assertEquals(DiscoveryPhase.UNAVAILABLE, session.state.phase)
            assertFalse(deps.gates.discovery.active)
        }

    @Test fun aDifferentPlatformInAnErrorCannotWithdrawTheSelectedSource() =
        runTest {
            val deps = MeDeps(api, env, MeGates(backgroundScope), service = this)
            val source = DiscoverySource.Hot("taobao")
            val session = DiscoverySession(deps, env.identity(), listOf("taobao", "jd"), source)
            api.reply = { revoked("jd") }
            session.fetch()
            assertEquals(source, session.state.source)
            assertTrue(session.state.withdrawnRanks.isEmpty())
            assertEquals(DiscoveryPhase.ERROR, session.state.phase)
        }
}
