package com.couli.core.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 运行中补同意被两次拒绝 → 基本模式（BR-ID-11 细则「包内协议副本」②）：不是撤回，只经凭据屏障改决定并保存。 */
class PrivacyGateDeclineRenewalTest {
    private class Store(
        decision: PrivacyDecision = PrivacyDecision.CONSENTED,
    ) : PrivacyStore {
        var broken = false
        override var decisionRaw: String = decision.raw
            set(value) {
                field = value
                check(!broken) { "写不进" }
            }
        override var consentedVersion: String? = "1"
        override var consentedAgreementVersion: Int? = 1
        override var consentedAtMillis: Long? = 5L
        override var basicMode: Boolean = decision == PrivacyDecision.BASIC_MODE
        override var withdrawalCleanupPending: Boolean = false
    }

    private val steps = mutableListOf<String>()
    private val retries = mutableListOf<() -> Unit>()
    private var registered = true

    private fun gate(store: Store) =
        PrivacyGate(store, clock = { 1_000L }, bundledPolicyVersion = "1").apply {
            withdrawalCleanup = { steps += "cleanup" }
            retryScheduler = RetryScheduler { _, action -> retries += action }
            registerDeviceStep { onResult ->
                steps += PrivacyGate.DEVICE_REGISTER
                onResult(registered)
            }
            registerInitStep(PrivacyGate.PUSH) { steps += PrivacyGate.PUSH }
            coldStart()
            onConsented()
        }

    @Test
    fun itSavesBasicModeInsideTheBarrierAndPublishesBeforeTheBarrierOpens() {
        val store = Store()
        val gate = gate(store)
        steps.clear()
        gate.credentialBarrier = { publish ->
            steps += "closed ${store.decisionRaw}"
            publish()
            steps += "open"
        }
        gate.declineRenewal { steps += "publish ${gate.state().decisionRaw} saved=${store.basicMode}" }

        assertEquals(listOf("closed consented", "publish basic_mode saved=true", "open"), steps)
        assertEquals("同意版本留着", "1" to 1, store.consentedVersion to store.consentedAgreementVersion)
        assertEquals("同意时间留着", 5L, store.consentedAtMillis)
        assertFalse("不是撤回，没有待清理", gate.credentialAccess.cleanupPending)
        val next = PrivacyGate(store, clock = { 1_000L }, bundledPolicyVersion = "9").apply { coldStart() }
        assertEquals("重启仍是基本模式、不自动弹", PrivacyGateState(PrivacyDecision.BASIC_MODE, false, PromptStage.NONE), next.state())
    }

    /** 落盘抛错时决定可能已经改了：结论照样要在屏障里发布，不能停在「已同意」。 */
    @Test
    fun aFailedSaveStillPublishesInsideTheBarrier() {
        val store = Store()
        val gate = gate(store)
        store.broken = true
        steps.clear()
        assertThrows(IllegalStateException::class.java) { gate.declineRenewal { steps += "publish ${gate.state().decisionRaw}" } }
        assertEquals(listOf("publish basic_mode"), steps)
    }

    @Test
    fun consentingAgainRunsTheInitStepsAgain() {
        val gate = gate(Store())
        steps.clear()
        gate.declineRenewal()
        gate.onConsented()
        assertTrue("基本模式不初始化", steps.isEmpty())

        gate.requestFullFunction()
        gate.agree()
        gate.onConsented()
        gate.onConsented()
        assertEquals("恰好一次", listOf(PrivacyGate.DEVICE_REGISTER, PrivacyGate.PUSH), steps)
    }

    @Test
    fun aQueuedDeviceRegistrationRetryIsDropped() {
        registered = false
        val gate = gate(Store())
        assertEquals(1, retries.size)
        gate.declineRenewal()
        gate.requestFullFunction()
        registered = true
        gate.agree()
        gate.onConsented()
        steps.clear()
        retries.first()()
        assertTrue("旧周期的重试不能在新周期里再跑一遍", steps.isEmpty())
    }

    @Test
    fun itDoesNothingUnlessConsentedWithNoPromptOpen() {
        val outdated = Store().apply { consentedVersion = "0" }
        listOf(Store(PrivacyDecision.NOT_DECIDED), Store(PrivacyDecision.BASIC_MODE), outdated).forEach { store ->
            val gate = gate(store)
            val before = gate.state()
            gate.credentialBarrier = { error("不该竖屏障") }
            gate.declineRenewal { error("不该发布") }
            assertEquals(before, gate.state())
        }
    }
}
