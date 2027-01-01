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

    /** 这次使用里知道买不了的商品。 */
    private val gone = mutableSetOf<FavoriteKey>()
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
        session = DiscoverySession(deps, env.identity(), emptyList(), DiscoverySource.Favorites) { it in gone }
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

    /** 管理时又知道一件买不了：它的卡收起，也不再算选中；已经打开的确认框和进行中的删除照旧核对自己的商品。 */
    @Test fun aCollapsedProductIsNoLongerSelected() =
        runTest {
            open()
            manager.manage(true)
            manager.selectAll()
            gone += first
            session.collapseUnbuyable()
            assertEquals(setOf(second), manager.edit.value.selected)
            assertTrue(manager.edit.value.managing)
            manager.ask()
            assertEquals(setOf(second), dialog().keys)
            manager.confirm(dialog())
            assertTrue(manager.edit.value.deleting)
            session.collapseUnbuyable()
            assertTrue(manager.edit.value.deleting)
            runCurrent()
            assertEquals(listOf(second), api.calls.last().keys())
        }

    @Test fun aDialogAboutACollapsedProductDeletesNothing() =
        runTest {
            open()
            manager.manage(true)
            manager.selectAll()
            manager.ask()
            gone += first
            session.collapseUnbuyable()
            val open = dialog()
            assertEquals(setOf(first, second), open.keys)
            manager.confirm(open)
            runCurrent()
            assertFalse(manager.edit.value.locked)
            assertEquals(1, api.calls.size)
            assertEquals(setOf(second), manager.edit.value.selected)
        }

    private fun dialog() = checkNotNull(manager.edit.value.confirmation)

    @Test fun cancelledDialogCannotDismissOrConfirmTheNextSelection() =
        runTest {
            open()
            manager.manage(true)
            manager.toggle(first)
            manager.ask()
            val cancelled = dialog()
            manager.dismiss(cancelled)
            manager.toggle(first)
            manager.toggle(second)
            manager.ask()
            val current = dialog()
            manager.confirm(cancelled)
            manager.dismiss(cancelled)
            runCurrent()
            assertEquals(1, api.calls.size)
            assertEquals(current, dialog())
            assertEquals(setOf(second), current.keys)
            manager.confirm(current)
            runCurrent()
            assertEquals(listOf(second), api.calls.last().keys())
        }

    @Test fun lateDetailChangeWaitsForConfirmationAndDeletionWithoutReplacingTheManager() =
        runTest {
            open()
            manager.manage(true)
            manager.toggle(second)
            manager.ask()
            session.refreshFavorites(1L)
            assertTrue(manager.edit.value.locked)
            assertEquals(0L, session.listRevision)
            manager.confirm(dialog())
            session.refreshFavorites(1L)
            assertTrue(session.favorites === manager)
            assertTrue(manager.edit.value.deleting)
            assertEquals(DiscoveryPhase.READY, session.state.phase)
            assertEquals(0L, session.listRevision)
            runCurrent()
            assertEquals(listOf(second), api.calls.last().keys())
            assertFalse(manager.edit.value.locked)
            assertFalse(session.state.products.any { it.favoriteKey == second })
            session.refreshFavorites(1L)
            assertEquals(1L, session.listRevision)
            assertEquals(DiscoveryPhase.LOADING, session.state.phase)
            val generation = session.generation
            session.refreshFavorites(1L)
            assertEquals(generation, session.generation)
        }

    @Test fun managementOnlyTargetsVisibleItemsAndLocksBeforeDispatch() =
        runTest {
            open()
            manager.manage(true)
            manager.toggle(FavoriteKey("jd", "jd:3"))
            manager.ask()
            assertEquals(null, manager.edit.value.confirmation)
            manager.selectAll()
            assertEquals(setOf(first, second), manager.edit.value.selected)
            manager.selectAll()
            assertEquals(emptySet<FavoriteKey>(), manager.edit.value.selected)
            manager.toggle(first)
            manager.ask()
            val firstDialog = dialog()
            manager.dismiss(firstDialog)
            manager.confirm(firstDialog)
            assertEquals(setOf(first), manager.edit.value.selected)
            assertEquals(1, api.calls.size)
            manager.ask()
            val secondDialog = dialog()
            manager.confirm(firstDialog)
            assertEquals(secondDialog, dialog())
            manager.confirm(secondDialog)
            manager.confirm(secondDialog)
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
            val cancelled = dialog()
            assertEquals(2, cancelled.keys.size)
            manager.dismiss(cancelled)
            manager.confirm(cancelled)
            runCurrent()
            assertEquals(1, api.calls.size)
            manager.ask(clearUnavailable = true)
            manager.confirm(dialog())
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
            manager.confirm(dialog())
            runCurrent()
            assertEquals(FavoriteEdit(managing = true, selected = setOf(second)), manager.edit.value)
            assertEquals("state.timeout", manager.notices.first().key)
            assertEquals(2, session.state.products.size)
            api.reply = { MeVisualFixtures.ok(json("{}")) }
            manager.ask()
            manager.confirm(dialog())
            runCurrent()
            val (failed, retry) = api.calls.drop(1)
            assertEquals(listOf(second), failed.keys())
            assertEquals(failed.body, retry.body)
            assertEquals(failed.idempotencyKey, retry.idempotencyKey)
            assertEquals(listOf(first), session.state.products.map { it.favoriteKey })
        }

    @Test fun leavingManagementEndsAnUncertainRemovalEvenIfTheSameProductIsSelectedLater() =
        runTest {
            open()
            api.reply = { MeVisualFixtures.offline() }
            repeat(2) {
                manager.manage(true)
                manager.toggle(first)
                manager.ask()
                manager.confirm(dialog())
                runCurrent()
                manager.manage(false)
            }
            assertEquals(api.calls[1].body, api.calls[2].body)
            assertNotEquals(api.calls[1].idempotencyKey, api.calls[2].idempotencyKey)
        }

    @Test fun aNewListAfterRefreshDoesNotReuseThePreviousClearKey() =
        runTest {
            open()
            api.reply = { if (it.operationId == "listFavorites") MeVisualFixtures.ok(mixed()) else MeVisualFixtures.offline() }
            repeat(2) {
                manager.ask(clearUnavailable = true)
                manager.confirm(dialog())
                runCurrent()
                session.load(DiscoveryState(DiscoverySource.Favorites))
                session.fetch()
            }
            val writes = api.calls.filter { it.operationId == "batchDeleteFavorites" }
            assertEquals(2, writes.size)
            assertEquals(writes.first().body, writes.last().body)
            assertNotEquals(writes.first().idempotencyKey, writes.last().idempotencyKey)
        }

    @Test fun changingTheSelectionAfterTimeoutUsesAnotherKey() =
        runTest {
            open()
            manager.manage(true)
            api.reply = { MeVisualFixtures.offline() }
            manager.toggle(first)
            manager.ask()
            manager.confirm(dialog())
            runCurrent()
            manager.toggle(second)
            manager.ask()
            manager.confirm(dialog())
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
            manager.confirm(dialog())
            runCurrent()
            val (sent, failed) = api.calls.drop(1)
            assertEquals(100, sent.keys().size)
            assertEquals(2, failed.keys().size)
            assertNotEquals(sent.idempotencyKey, failed.idempotencyKey)
            assertEquals(failed.keys().toSet(), manager.edit.value.selected)
            assertEquals(2, session.state.items.size)
            manager.ask()
            manager.confirm(dialog())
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
            manager.confirm(dialog())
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
            manager.confirm(dialog())
            runCurrent()
            assertEquals(1, api.calls.size)
            env.scope = "full"
            api.reply = {
                env.routes -= FAVORITES
                MeVisualFixtures.ok(json("{}"))
            }
            manager.ask()
            manager.confirm(dialog())
            runCurrent()
            assertEquals(2, api.calls.size)
            assertEquals(2, session.state.products.size)
            assertFalse(manager.edit.value.deleting)
        }

    @Test fun aRateLimitRaisedWhileQueuedStopsTheWriteEvenIfItExpiresBeforeTheResponse() =
        runTest {
            open()
            manager.manage(true)
            manager.toggle(first)
            manager.ask()
            api.reply = { request ->
                val allowed = checkNotNull(request.ownership?.sendAllowed)
                assertTrue(allowed())
                gates.discovery.start(60_000L)
                assertFalse(allowed())
                gates.discovery.reset()
                ApiResult.LocalReject("call_cancelled")
            }
            manager.confirm(dialog())
            runCurrent()
            assertEquals("error.42901", manager.notices.first().key)
            assertEquals(setOf(first), manager.edit.value.selected)
            assertEquals(2, session.state.products.size)
            assertFalse(manager.edit.value.locked)
        }

    @Test fun rateLimitOnDeleteAlsoBlocksPaginationAndConsecutiveTaps() =
        runTest {
            open()
            api.reply = { MeVisualFixtures.failure(42901) }
            manager.manage(true)
            manager.toggle(first)
            manager.ask()
            manager.confirm(dialog())
            runCurrent()
            assertTrue(gates.discovery.active)
            manager.ask()
            assertEquals(null, manager.edit.value.confirmation)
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
            manager.confirm(dialog())
            runCurrent()
            assertEquals(DiscoveryPhase.LOADING, session.state.phase)
            assertEquals(1, session.generation)
            api.reply = { MeVisualFixtures.ok(favorites(favorite("jd:2"))) }
            session.fetch()
            assertEquals("cursor=more", api.calls.last().query)
            assertEquals(listOf(second), session.state.products.map { it.favoriteKey })
        }
}
