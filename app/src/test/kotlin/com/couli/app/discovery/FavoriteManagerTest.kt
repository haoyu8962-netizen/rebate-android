package com.couli.app.discovery

import com.couli.app.home.HomeVisualApi
import com.couli.app.me.MeVisualEnv
import com.couli.app.me.MeVisualFixtures
import com.couli.app.share.PromotionFixture.Companion.favorite
import com.couli.app.share.PromotionFixture.Companion.favorites
import com.couli.app.share.PromotionFixture.Companion.json
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeGates
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FavoriteManagerTest {
    private val api = HomeVisualApi()
    private val env = MeVisualEnv().apply { routes += FAVORITES }
    private val first = FavoriteKey("jd", "jd:1")
    private val second = FavoriteKey("jd", "jd:2")
    private var serial = 0
    private lateinit var session: DiscoverySession
    private lateinit var manager: FavoriteManager
    private lateinit var gates: MeGates

    private fun mixed() =
        favorites(
            favorite("jd:1"),
            favorite("jd:2"),
            favorite("jd:3", invalid = true),
            favorite("jd:4", basis = "no_rebate"),
            favorite("jd:3", invalid = true),
        )

    private suspend fun TestScope.open(data: JsonObject = mixed()) {
        gates = MeGates(backgroundScope)
        val deps = MeDeps(api, env, gates, newKey = { "request-${++serial}" }, service = this)
        session = DiscoverySession(deps, env.identity(), emptyList(), DiscoverySource.Favorites)
        manager = checkNotNull(session.favorites)
        api.reply = { MeVisualFixtures.ok(data) }
        session.fetch()
        assertEquals(listOf("listFavorites"), api.calls.map { it.operationId })
        api.reply = { MeVisualFixtures.ok(json("{}")) }
    }

    private fun ApiCall.keys(): List<FavoriteKey> {
        assertEquals("batchDeleteFavorites", operationId)
        assertEquals("me-visual-a", expectedAccount)
        assertFalse(idempotencyKey.isNullOrBlank())
        val data = json(requireNotNull(body))
        assertEquals(setOf("items"), data.keys)
        return data.getValue("items").jsonArray.map { item ->
            val ref = item.jsonObject
            assertEquals(setOf("platform", "product_key"), ref.keys)
            FavoriteKey(requireNotNull(ref.value("platform")), requireNotNull(ref.value("product_key")))
        }
    }

    @Test fun managementOnlyTargetsVisibleItemsAndLocksBeforeDispatch() =
        runTest {
            open()
            manager.manage(true)
            manager.toggle(FavoriteKey("jd", "jd:3"))
            manager.ask()
            assertEquals(emptySet<FavoriteKey>(), manager.edit.value.confirming)
            manager.selectAll()
            assertEquals(setOf(first, second), manager.edit.value.selected)
            manager.selectAll()
            assertEquals(emptySet<FavoriteKey>(), manager.edit.value.selected)
            manager.toggle(first)
            manager.ask()
            manager.dismiss()
            manager.confirm()
            assertEquals(setOf(first), manager.edit.value.selected)
            assertEquals(1, api.calls.size)
            manager.ask()
            manager.confirm()
            manager.confirm()
            manager.manage(false)
            manager.selectAll()
            session.load(DiscoveryState(DiscoverySource.Favorites))
            assertTrue(manager.edit.value.deleting)
            assertEquals(setOf(first), manager.edit.value.selected)
            runCurrent()
            assertEquals(listOf(first), api.calls.single { it.operationId == "batchDeleteFavorites" }.keys())
            assertEquals(listOf(second), session.state.products.map { it.favoriteKey })
            assertEquals(2, session.state.unavailable.size)
            assertEquals(FavoriteEdit(), manager.edit.value)
            assertEquals("favorite.removed", manager.notices.first().key)
        }

    @Test fun summaryClearOnlyRemovesTheConfirmedDistinctUnavailableRows() =
        runTest {
            open()
            manager.ask(clearUnavailable = true)
            assertEquals(2, manager.edit.value.confirming.size)
            manager.dismiss()
            manager.confirm()
            runCurrent()
            assertEquals(1, api.calls.size)
            manager.ask(clearUnavailable = true)
            manager.confirm()
            runCurrent()
            val call = api.calls.last()
            assertEquals(listOf(FavoriteKey("jd", "jd:3"), FavoriteKey("jd", "jd:4")), call.keys())
            assertEquals(listOf(first, second), session.state.products.map { it.favoriteKey })
            assertTrue(session.state.unavailable.isEmpty())
        }

    @Test fun timeoutKeepsSelectionAndRetryUsesTheSameKeyAndBody() =
        runTest {
            open()
            api.reply = { ApiResult.TransportFailure("timeout", null, it.idempotencyKey, false) }
            manager.manage(true)
            manager.toggle(second)
            manager.ask()
            manager.confirm()
            runCurrent()
            assertEquals(FavoriteEdit(managing = true, selected = setOf(second)), manager.edit.value)
            assertEquals("state.timeout", manager.notices.first().key)
            assertEquals(2, session.state.products.size)
            api.reply = { MeVisualFixtures.ok(json("{}")) }
            manager.ask()
            manager.confirm()
            runCurrent()
            val (failed, retry) = api.calls.drop(1)
            assertEquals(listOf(second), failed.keys())
            assertEquals(failed.body, retry.body)
            assertEquals(failed.idempotencyKey, retry.idempotencyKey)
            assertEquals(listOf(first), session.state.products.map { it.favoriteKey })
        }

    @Test fun changingTheSelectionAfterTimeoutUsesAnotherKey() =
        runTest {
            open()
            manager.manage(true)
            api.reply = { MeVisualFixtures.offline() }
            manager.toggle(first)
            manager.ask()
            manager.confirm()
            runCurrent()
            manager.toggle(second)
            manager.ask()
            manager.confirm()
            runCurrent()
            val (failed, next) = api.calls.drop(1)
            assertNotEquals(failed.idempotencyKey, next.idempotencyKey)
            assertEquals(listOf(first, second), next.keys())
        }

    @Test fun largeSelectionOnlyRetriesTheFailedBatch() =
        runTest {
            open(favorites(*(1..102).map { favorite("jd:$it") }.toTypedArray()))
            api.reply = { if (api.calls.size == 3) MeVisualFixtures.offline() else MeVisualFixtures.ok(json("{}")) }
            manager.manage(true)
            manager.selectAll()
            manager.ask()
            manager.confirm()
            runCurrent()
            val (sent, failed) = api.calls.drop(1)
            assertEquals(100, sent.keys().size)
            assertEquals(2, failed.keys().size)
            assertNotEquals(sent.idempotencyKey, failed.idempotencyKey)
            assertEquals(failed.keys().toSet(), manager.edit.value.selected)
            assertEquals(2, session.state.items.size)
            manager.ask()
            manager.confirm()
            runCurrent()
            val retry = api.calls.last()
            assertEquals(failed.body, retry.body)
            assertEquals(failed.idempotencyKey, retry.idempotencyKey)
            assertTrue(session.state.items.isEmpty())
            assertEquals(FavoriteEdit(), manager.edit.value)
        }

    @Test fun changingAccountAfterConfirmationButBeforeDispatchBlocksTheWrite() =
        runTest {
            open()
            manager.ask(clearUnavailable = true)
            manager.confirm()
            env.identityFlow.value = env.identity().copy(epoch = 2)
            runCurrent()
            assertEquals(1, api.calls.size)
            assertFalse(manager.edit.value.deleting)
        }

    @Test fun aRevokedRouteOrRestrictedSessionCannotConfirmOrApplyAResponse() =
        runTest {
            open()
            manager.manage(true)
            manager.selectAll()
            manager.ask()
            env.scope = "deletion_only"
            manager.confirm()
            runCurrent()
            assertEquals(1, api.calls.size)
            env.scope = "full"
            api.reply = {
                env.routes -= FAVORITES
                MeVisualFixtures.ok(json("{}"))
            }
            manager.ask()
            manager.confirm()
            runCurrent()
            assertEquals(2, api.calls.size)
            assertEquals(2, session.state.products.size)
            assertFalse(manager.edit.value.deleting)
        }

    @Test fun rateLimitOnDeleteAlsoBlocksPaginationAndConsecutiveTaps() =
        runTest {
            open()
            api.reply = { MeVisualFixtures.failure(42901) }
            manager.manage(true)
            manager.toggle(first)
            manager.ask()
            manager.confirm()
            runCurrent()
            assertTrue(gates.discovery.active)
            manager.ask()
            manager.confirm()
            runCurrent()
            assertEquals(2, api.calls.size)
            assertEquals(setOf(first), manager.edit.value.selected)
            gates.discovery.reset()
        }

    @Test fun revokedRouteDuringAnInvisiblePageStopsPrefetchAndDropsTheOldCards() =
        runTest {
            open(JsonObject(favorites(favorite("jd:1")) + ("next_cursor" to JsonPrimitive("page-2"))))
            manager.manage(true)
            manager.selectAll()
            session.load(session.state)
            api.reply = {
                env.routes -= FAVORITES
                MeVisualFixtures.ok(JsonObject(favorites(favorite("jd:2", invalid = true)) + ("next_cursor" to JsonPrimitive("page-3"))))
            }
            session.fetch()
            assertEquals(listOf(null, "cursor=page-2"), api.calls.map { it.query })
            assertEquals(DiscoveryPhase.UNAVAILABLE, session.state.phase)
            assertTrue(session.state.items.isEmpty())
            assertEquals(FavoriteEdit(), manager.edit.value)
        }

    @Test fun deletingTheLastVisibleProductAdvancesToTheNextCursor() =
        runTest {
            val page = JsonObject(favorites(favorite("jd:1")) + ("next_cursor" to JsonPrimitive("more")))
            open(page)
            manager.manage(true)
            manager.selectAll()
            manager.ask()
            manager.confirm()
            runCurrent()
            assertEquals(DiscoveryPhase.LOADING, session.state.phase)
            assertEquals(1, session.generation)
            api.reply = { MeVisualFixtures.ok(favorites(favorite("jd:2"))) }
            session.fetch()
            assertEquals("cursor=more", api.calls.last().query)
            assertEquals(listOf(second), session.state.products.map { it.favoriteKey })
        }
}
