package com.couli.app.agent

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.privacy.AppPrivacy
import com.couli.app.routing.AppRouting
import com.couli.app.routing.RoutingPrivacyHooks
import com.couli.core.agent.ApiAgentContractPort
import com.couli.core.clientcore.ConfigReply
import com.couli.core.clientcore.ConfigStore
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.network.ApiClient
import com.couli.core.network.ClientIdentity
import com.couli.core.network.DeviceCredentials
import com.couli.core.network.InFlightCalls
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.UpdateRaw
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.PrivacyStore
import com.couli.core.privacy.RetryScheduler
import com.couli.core.router.SessionState
import com.couli.core.router.UpdateCheck
import com.couli.feature.login.PhoneBindingState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/** Exercise the production subscription, including unchanged snapshots, without making any network requests. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class AgentEntryWiringTest {
    private val responses = ArrayDeque<(ConfigReply) -> Unit>()
    private val granted = """{"features":{"flags":{"agent.entry.visible":true}},"agent":{"enabled":true}}"""
    private val store = ConfigStore({ null }, {}, { _, done -> responses.addLast(done) }, { 1L }, granted)
    private val tokens = MemorySessionTokens("access-fixture", "refresh-fixture", "full", "member")
    private val privacy =
        AppPrivacy(
            PrivacyGate(Choice(), clock = { 1L }, bundledPolicyVersion = "3").apply { retryScheduler = RetryScheduler { _, _ -> } },
            environmentSettled = { true },
            clock = { 1L },
        ).also { it.coldStart() }
    private val routing =
        AppRouting(
            ApplicationProvider.getApplicationContext(),
            EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() },
            clock = { 1L },
            initialPrivacy = privacy.conclusion,
            privacyHooks = RoutingPrivacyHooks(promptShowing = { false }, credentialsReadable = { true }),
            initialUpdate = UpdateCheck.OK,
        )
    private val client =
        ApiClient(
            identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.0.0", build = "1", channel = "official"),
            baseUrl = { error("No network in this test") },
            context = { NetworkContext(PrivacyRaw.FULL, environmentSettled = true, credentialsReadable = true, UpdateRaw.SUPPORTED) },
            device = Device,
            tokens = tokens,
            pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 1L },
            inFlight = InFlightCalls(),
            sleeper = {},
        )
    private val port = ApiAgentContractPort(client, { it.run() })
    private val agent =
        AppAgent(
            client,
            tokens,
            routing,
            privacy,
            { port },
            { "test" },
            { store.snapshots.value.data },
            MutableStateFlow(false),
            {},
            {},
            null,
            clock = { 1L },
        )

    private fun checkEntry(expected: Boolean) {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(expected, agent.entryVisibleState.value)
        assertEquals(expected, agent.askVisibleState.value)
        assertEquals(expected, agent.requestsAllowed())
    }

    @Test
    fun resolvingAnExistingBindingDoesNotRemoveTheTabOrMakeAnotherRequest() {
        routing.updateSession(SessionState.LOGGED_IN, resumePending = false)
        val binding = PhoneBindingState()
        agent.connect(store, binding::generation)
        checkEntry(false)
        store.onColdStart()
        responses.removeFirst()(ConfigReply(ConfigReply.OK, granted, "v"))
        checkEntry(true)
        binding.set(tokens.loginEpoch, true)
        routing.updateSession(SessionState.PHONE_BOUND, resumePending = false)
        checkEntry(true)
        assertEquals(1L, store.issuedFetchId)
        binding.bindSucceeded(tokens.loginEpoch)
        agent.sync()
        checkEntry(false)
        assertEquals(2L, store.issuedFetchId)
        responses.removeFirst()(ConfigReply(ConfigReply.NOT_MODIFIED, null, null))
        checkEntry(true)
        store.onForeground()
        tokens.clear()
        routing.updateSession(SessionState.GUEST, resumePending = false)
        checkEntry(false)
        responses.removeFirst()(ConfigReply(ConfigReply.OK, granted, "v"))
        checkEntry(false)
        responses.removeFirst()(ConfigReply(ConfigReply.FAILURE, null, null))
        checkEntry(false)
        store.onForeground()
        responses.removeFirst()(ConfigReply(ConfigReply.NOT_MODIFIED, null, null))
        checkEntry(true)
    }

    @Test
    fun sessionClearedBeforeAgentIsCreatedCannotReuseColdFetch() {
        val initial = tokens.loginEpoch
        store.onColdStart()
        tokens.clear()
        routing.updateSession(SessionState.GUEST, resumePending = false)
        agent.connect(store, configLoginEpoch = initial)
        responses.removeFirst()(ConfigReply(ConfigReply.OK, granted, "v"))
        checkEntry(false)
        responses.removeFirst()(ConfigReply(ConfigReply.OK, granted, "v"))
        checkEntry(true)
    }

    private class Choice : PrivacyStore {
        override var decisionRaw: String = "consented"
        override var consentedVersion: String? = "3"
        override var consentedAtMillis: Long? = 0L
        override var basicMode: Boolean = false
        override var withdrawalCleanupPending: Boolean = false
    }

    private object Device : DeviceCredentials {
        override val deviceId: String = "device-fixture-ABC123"
        override val installSecret: String = "install-fixture"
    }
}
