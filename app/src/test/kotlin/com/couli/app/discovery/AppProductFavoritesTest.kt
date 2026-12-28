package com.couli.app.discovery

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.routing.AppRouting
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ClientIdentity
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.PageApi
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.ReplayMode
import com.couli.core.network.UnregisteredDevice
import com.couli.core.network.UpdateRaw
import com.couli.core.router.PrivacyState
import com.couli.core.router.SessionState
import com.couli.feature.product.ProductPhase
import com.couli.feature.product.ProductSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class AppProductFavoritesTest {
    private val api = FavoriteProbe()
    private val tokens = MemorySessionTokens()
    private val routing =
        AppRouting(
            ApplicationProvider.getApplicationContext<Context>(),
            EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() },
        )
    private val client =
        ApiClient(
            identity = ClientIdentity("couli", "android", "1.0.0", "1", "official"),
            baseUrl = { "http://127.0.0.1:1/" },
            context = { NetworkContext(PrivacyRaw.FULL, true, true, UpdateRaw.SUPPORTED) },
            device = UnregisteredDevice,
            tokens = tokens,
            pendingKeys = PendingKeyStore(MemoryPendingKeyBackend(), System::currentTimeMillis),
            clock = System::currentTimeMillis,
            sleeper = {},
        )
    private val key = FavoriteKey("taobao", "tb:trial")

    private fun TestScope.service(): AppProductFavorites {
        signIn()
        return AppProductFavorites(client, routing, { tokens.loginEpoch }, api, this, { testScheduler.currentTime })
    }

    private fun signIn(
        id: String = "one",
        scope: String = "full",
    ) {
        tokens.save("local-a", "local-r", scope, id)
        routing.session.value = SessionState.LOGGED_IN
    }

    private fun card(
        saved: Boolean? = false,
        item: FavoriteKey = key,
    ): ProductSnapshot {
        val status = if (saved == null) emptyMap() else mapOf("favorited" to JsonPrimitive(saved))
        return ProductSnapshot(ProductPhase.CONTENT, JsonObject(item.params() + status))
    }

    @Test fun doubleTapAcrossTwoDetailsIsOneConfirmedWriteAndAStaleRecompositionCannotUndoIt() =
        runTest {
            val service = service()
            val first = service.page(key, "do-not-send")
            val second = service.page(key, null)
            first.sync(card())
            second.sync(card())
            first.toggle()
            second.toggle()
            first.toggle()
            runCurrent()
            val request = api.requests.single()
            assertEquals("addFavorite", request.operationId)
            assertEquals("one", request.expectedAccount)
            assertEquals(mapOf("platform" to "taobao", "product_key" to "tb:trial"), request.pathParams)
            assertNotNull(request.idempotencyKey)
            assertNull(request.body)
            assertNull(request.query)
            assertFalse(first.state.value.enabled)
            assertFalse(second.state.value.saved)
            api.accept(key.params())
            runCurrent()
            first.sync(card())
            second.sync(card())
            assertTrue(first.state.value.saved)
            assertTrue(second.state.value.saved)
            assertEquals(1L, service.revision.value)
            service.removed(setOf(key))
            assertFalse(first.state.value.saved)
            assertFalse(second.state.value.saved)
            first.leave()
            second.leave()
        }

    @Test fun knownFavoriteRemovesAndNotifiesTheListEvenIfTheSourceHasLeft() =
        runTest {
            val service = service()
            val page = service.page(key, null)
            page.sync(card(true))
            assertTrue(page.state.value.saved)
            page.toggle()
            runCurrent()
            assertEquals("removeFavorite", api.requests.single().operationId)
            page.leave()
            api.accept(JsonObject(emptyMap()))
            runCurrent()
            assertEquals(1L, service.revision.value)
            assertFalse(page.state.value.enabled)
        }

    @Test fun transportRetryReusesOnlyTheUnresolvedIntentAndNotTheOppositeOperation() =
        runTest {
            val service = service()
            val page = service.page(key, null)
            page.sync(card())
            page.toggle()
            runCurrent()
            api.respond(ApiResult.TransportFailure("timeout", null, null, false))
            runCurrent()
            assertEquals("state.timeout", page.notices.first().key)
            assertFalse(page.state.value.saved)
            page.toggle()
            runCurrent()
            assertEquals(api.requests[0].idempotencyKey, api.requests[1].idempotencyKey)
            api.accept(key.params())
            runCurrent()
            assertTrue(page.state.value.saved)
            page.toggle()
            runCurrent()
            assertNotEquals(api.requests[0].idempotencyKey, api.requests[2].idempotencyKey)
            api.accept(JsonObject(emptyMap()))
            runCurrent()
            assertFalse(page.state.value.saved)
        }

    @Test fun fullFolderAndWrongSuccessPayloadNeverMarkSavedOrInvalidateTheList() =
        runTest {
            val service = service()
            val page = service.page(key, null)
            page.sync(card())
            page.toggle()
            runCurrent()
            api.failure(20001, reason = "favorites_full")
            runCurrent()
            val notice = page.notices.first()
            assertEquals("error.20001.favorites_full", notice.key)
            assertFalse(notice.success)
            assertFalse(page.state.value.saved)
            page.toggle()
            runCurrent()
            api.accept(FavoriteKey("jd", "jd:other").params())
            runCurrent()
            assertFalse(page.notices.first().success)
            assertFalse(page.state.value.saved)
            assertEquals(0L, service.revision.value)
        }

    @Test fun rateLimitAppliesAcrossPagesAndEndsAtTheServerDeadline() =
        runTest {
            val service = service()
            val page = service.page(key, null)
            page.sync(card())
            page.toggle()
            runCurrent()
            api.failure(42901, timeout = 8000L)
            runCurrent()
            val other = service.page(key, null)
            other.sync(card())
            advanceTimeBy(7999L)
            assertFalse(page.state.value.enabled)
            assertFalse(other.state.value.enabled)
            other.toggle()
            runCurrent()
            assertEquals(1, api.requests.size)
            advanceTimeBy(1L)
            runCurrent()
            assertTrue(page.state.value.enabled)
            assertTrue(other.state.value.enabled)
        }

    @Test fun membershipReadRateLimitRequiresExplicitRetryAfterTheDeadline() =
        runTest {
            val page = service().page(key, null)
            page.sync(card(null))
            runCurrent()
            api.failure(42901, timeout = 3000L)
            runCurrent()
            assertFalse(page.state.value.enabled)
            page.sync(card(null))
            advanceTimeBy(2999L)
            page.toggle()
            assertEquals(1, api.requests.size)
            advanceTimeBy(1L)
            runCurrent()
            page.sync(card(null))
            runCurrent()
            assertTrue(page.state.value.enabled)
            assertEquals(1, api.requests.size)
            page.toggle()
            runCurrent()
            assertEquals(listOf("getProduct", "getProduct"), api.requests.map { it.operationId })
            api.accept(requireNotNull(card(true).product))
            runCurrent()
            assertTrue(page.state.value.saved)
        }

    @Test fun loadingSyncAfterAccountChangeNeverAdoptsPreviousMembersStar() =
        runTest {
            val page = service().page(key, null)
            page.sync(ProductSnapshot())
            signIn("two")
            // 配置或会话的通知可能在原账号 getProduct 仍在途时到达。
            page.sync(ProductSnapshot())
            page.sync(card(true))
            runCurrent()
            assertFalse(page.state.value.saved)
            assertFalse(page.state.value.enabled)
            assertEquals("two", api.requests.single().expectedAccount)
            api.accept(requireNotNull(card(false).product))
            runCurrent()
            page.toggle()
            runCurrent()
            assertEquals("addFavorite", api.requests.last().operationId)
            api.accept(key.params())
            runCurrent()
            assertTrue(page.state.value.saved)
        }

    @Test fun loadingSyncAfterColdResumeCannotUndoAnAlreadyConfirmedFavorite() =
        runTest {
            val service = service()
            val page = service.page(key, null)
            page.sync(ProductSnapshot())
            assertTrue(routing.router.registerAction(ADD_FAVORITE_ACTION, key.params()))
            routing.router.resumePending()
            runCurrent()
            assertEquals("addFavorite", api.requests.single().operationId)
            api.accept(key.params())
            runCurrent()
            page.sync(ProductSnapshot())
            page.sync(card(false))
            assertTrue(page.state.value.saved)
            page.toggle()
            runCurrent()
            assertEquals("removeFavorite", api.requests.last().operationId)
            api.accept(JsonObject(emptyMap()))
            runCurrent()
        }

    @Test fun lateWriteAndOldDetailCardCannotCarrySavedStateAcrossAccounts() =
        runTest {
            val service = service()
            val page = service.page(key, null)
            page.sync(card())
            page.toggle()
            runCurrent()
            val old = api.requests.single().ownership!!
            assertTrue(old.stillOwned())
            signIn("two")
            assertFalse(old.stillOwned())
            api.accept(key.params())
            runCurrent()
            assertEquals("getProduct", api.requests.last().operationId)
            assertEquals("two", api.requests.last().expectedAccount)
            assertEquals(0L, service.revision.value)
            api.accept(requireNotNull(card(false).product))
            runCurrent()
            page.sync(card(true))
            assertFalse(page.state.value.saved)
            page.toggle()
            runCurrent()
            assertEquals("two", api.requests.last().expectedAccount)
            api.accept(key.params())
            runCurrent()
            assertTrue(page.state.value.saved)
        }

    @Test fun clipboardSeedUsesOnlyTheMembershipResultAndNeverRegistersAnotherAction() =
        runTest {
            val service = service()
            val page = service.page(key, "opaque & ref")
            page.sync(card(null))
            page.sync(card(null))
            page.toggle()
            runCurrent()
            val request = api.requests.single()
            assertEquals("getProduct", request.operationId)
            assertEquals("item_ref=opaque%20%26%20ref", request.query)
            assertFalse(routing.router.hasPendingAction)
            api.accept(requireNotNull(card(true).product))
            runCurrent()
            assertTrue(page.state.value.saved)
            page.leave()
            page.toggle()
            assertEquals(1, api.requests.size)
        }

    @Test fun unavailableGuestDataAndAnUntrustedPendingShapeAreNotWriteAuthority() =
        runTest {
            val service = service()
            val page = service.page(key, null)
            page.sync(card(true, FavoriteKey("jd", "jd:other")))
            page.toggle()
            signIn("restricted", "deletion_only")
            page.sync(card(true))
            page.toggle()
            assertFalse(page.state.value.saved)
            assertFalse(page.state.value.enabled)
            signIn()
            val forged = JsonObject(key.params() + ("item_ref" to JsonPrimitive("untrusted")))
            routing.router.registerAction(ADD_FAVORITE_ACTION, forged)
            routing.router.resumePending()
            routing.privacy.value = PrivacyState.BASIC_MODE
            runCurrent()
            assertFalse(routing.router.hasPendingAction)
            assertTrue(api.requests.isEmpty())
        }
}

private class FavoriteProbe : PageApi {
    val requests = mutableListOf<ApiCall>()
    private val results = mutableListOf<CompletableDeferred<ApiResult>>()

    override fun epochs() = CallEpochs(0L, 0L)

    override fun cancelOwned(owner: CallOwnership) = Unit

    override suspend fun send(call: ApiCall): ApiResult {
        requests += call
        return CompletableDeferred<ApiResult>().also { results += it }.await()
    }

    fun respond(result: ApiResult) {
        check(results.last().complete(result))
    }

    fun accept(data: JsonObject) = respond(ApiResult.Success(data, "trace-id", null))

    fun failure(
        code: Int,
        reason: String = "busy",
        timeout: Long? = null,
    ) {
        val kind = if (timeout == null) ErrorEffectKind.PAGE_ACTION else ErrorEffectKind.DISABLE_BUTTON
        val effect = ErrorEffect(code, kind, ReplayMode.NONE, registerPending = false, disableMillis = timeout)
        val body = JsonObject(mapOf("reason" to JsonPrimitive(reason)))
        respond(ApiResult.Failure(code, "", body, "trace-id", effect, null))
    }
}
