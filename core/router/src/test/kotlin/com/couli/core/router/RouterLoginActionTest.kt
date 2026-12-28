package com.couli.core.router

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 业务待办沿用路由待办的单槽、前置、计时和会话清理。删除失败时不能先执行再补删。 */
class RouterLoginActionTest {
    private val params = JsonObject(mapOf("product_key" to JsonPrimitive("tb:example")))
    private val backend = FailSafeBackend()
    private var now = 0L
    private val store = PendingActionStore(backend) { now }
    private var session = SessionState.GUEST
    private var privacy = PrivacyState.CONSENTED
    private val calls = mutableListOf<String>()
    private val taken = mutableListOf<PendingAction>()

    private val nav =
        object : RouteNavigator {
            override fun open(
                route: String,
                params: JsonObject,
                readonly: Boolean,
            ) {
                assertTrue(params.isEmpty())
                calls += route
            }

            override fun requestConsent(request: RouteRequest) {
                calls += "consent"
            }

            override fun showUpgradePrompt(request: RouteRequest) = Unit

            override fun blocked(
                request: RouteRequest,
                decision: GuardDecision,
            ) = Unit
        }

    private fun router(): Router {
        val router =
            Router(
                state = { GuardState(privacy, UpdateState.OK, session, true, "1.0.0", false) },
                pendingStore = store,
                navigator = nav,
            )
        router.onLoginAction(ACTION) { if (router.consumeAction(it)) taken += it }
        return router
    }

    @Test
    fun survivesProcessRecreationOnlyUntilExpiryAndOnlyForThisAction() {
        assertTrue(router().loginForAction(ACTION, params))
        val restarted = router()
        restarted.resumePending(enterPrerequisite = false)
        assertEquals(listOf("Login"), calls)
        session = SessionState.LOGGED_IN
        now = PendingActionStore.TTL_MILLIS
        restarted.resumePending()
        restarted.resumePending()
        assertEquals(params, taken.single().params)
        assertNull(store.load())
        assertTrue(restarted.registerAction("open_link", params))
        restarted.resumePending()
        assertNotNull(restarted.pendingAction("open_link"))
    }

    @Test
    fun expiredOrSupersededActionCannotBeClaimed() {
        val router = router()
        router.loginForAction(ACTION, params)
        val old = requireNotNull(store.load())
        now++
        router.registerAction("open_link", params)
        assertFalse(router.consumeAction(old))
        assertNotNull(router.pendingAction("open_link"))
        router.loginForAction(ACTION, params)
        now += PendingActionStore.TTL_MILLIS + 1L
        session = SessionState.PHONE_BOUND
        router.onPrerequisiteCompleted()
        assertTrue(taken.isEmpty())
        assertFalse(router.hasPendingAction)
    }

    @Test
    fun basicConsentSurvivesRefreshButNeverRestartsWithoutAUserDecision() {
        privacy = PrivacyState.BASIC_MODE
        val router = router()
        router.loginForAction(ACTION, params)
        router.resumePending()
        assertEquals(listOf("consent"), calls)
        assertNotNull(store.load())
        router().resumePending(enterPrerequisite = false)
        assertNull(store.load())
        privacy = PrivacyState.CONSENTED
        router.onPrerequisiteCompleted()
        assertEquals(listOf("consent"), calls)
        assertTrue(taken.isEmpty())
    }

    @Test
    fun noDispatchOrExecutionOnFailedPersistenceAndNoDoubleClaimAfterRecovery() {
        val router = router()
        backend.fail = true
        assertFalse(router.loginForAction(ACTION, params))
        assertTrue(calls.isEmpty())
        backend.fail = false
        assertTrue(router.loginForAction(ACTION, params))
        backend.fail = true
        session = SessionState.LOGGED_IN
        router.resumePending()
        assertTrue(taken.isEmpty())
        backend.fail = false
        router.resumePending()
        router.resumePending()
        assertEquals(1, taken.size)
    }

    @Test
    fun holdsAndEnvironmentOrSessionChangesOverrideAutomaticRecovery() {
        val router = router()
        router.loginForAction(ACTION, params)
        router.holdPending()
        session = SessionState.PHONE_BOUND
        router.resumePending()
        assertFalse(router.consumeAction(requireNotNull(store.load())))
        router.onSessionEnded()
        assertFalse(router.hasPendingAction)
        session = SessionState.GUEST
        router.loginForAction(ACTION, params)
        router.onEnvironmentChanged()
        session = SessionState.LOGGED_IN
        router.onPrerequisiteCompleted()
        assertTrue(taken.isEmpty())
    }

    @Test
    fun sensitiveOrForeignActionIsNeverRun() {
        val router = router()
        assertFalse(router.loginForAction(ACTION, JsonObject(mapOf("access_token" to JsonPrimitive("sample")))))
        assertFalse(router.loginForAction("another", params))
        router.registerAction(ACTION, params, origin = RouteSource.BRIDGE.raw)
        session = SessionState.LOGGED_IN
        router.resumePending()
        assertFalse(router.hasPendingAction)
        assertTrue(taken.isEmpty())
    }

    private class FailSafeBackend : PendingBackend {
        private val memory = MemoryPendingBackend()
        var fail = false

        override fun read(): String? = memory.read()

        override fun write(value: String): Boolean = !fail && memory.write(value)

        override fun delete(): Boolean = !fail && memory.delete()
    }

    private companion object {
        const val ACTION = "add_favorite"
    }
}
