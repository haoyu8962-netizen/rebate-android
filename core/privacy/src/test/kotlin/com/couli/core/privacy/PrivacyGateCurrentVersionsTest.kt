package com.couli.core.privacy

import org.junit.Assert.assertEquals
import org.junit.Test

/** 当前版本由外面给（App 按包内与线上取高，BR-ID-12）：隐私政策与用户协议任一升级，下次冷启动重弹；展示的版本第一次点开时取定。 */
class PrivacyGateCurrentVersionsTest {
    private class MemoryStore : PrivacyStore {
        override var decisionRaw: String = PrivacyDecision.CONSENTED.raw
        override var consentedVersion: String? = "9"
        override var consentedAgreementVersion: Int? = 9
        override var consentedAtMillis: Long? = 1L
        override var basicMode: Boolean = false
    }

    private val store = MemoryStore()
    private var current = ShownPolicyVersions(privacy = 9, agreement = 9)
    private val gate = PrivacyGate(store, { 2L }, bundledPolicyVersion = "1", currentVersions = { current })

    private fun stageAfterColdStart(): PromptStage {
        gate.coldStart()
        return gate.state().promptStage
    }

    @Test
    fun eitherUpgradePromptsOnlyOnAColdStartAndTheShownVersionsAreRecorded() {
        assertEquals("已是当前版本", PromptStage.NONE, stageAfterColdStart())
        for (upgraded in listOf(ShownPolicyVersions(10, 9), ShownPolicyVersions(10, 10))) {
            current = upgraded
            assertEquals("当次不打断", PromptStage.NONE, gate.state().promptStage)
            assertEquals("$upgraded", PromptStage.FIRST, stageAfterColdStart())
            assertEquals("点开看的", upgraded, gate.fixShownVersions())
            current = ShownPolicyVersions(99, 99)
            assertEquals("再点开还是那一版", upgraded, gate.fixShownVersions())
            gate.agree()
            assertEquals("记看过的那一版", upgraded, ShownPolicyVersions(store.consentedVersion!!.toInt(), store.consentedAgreementVersion))
            current = upgraded
            assertEquals(PromptStage.NONE, stageAfterColdStart())
        }
    }

    /** 没点开过协议：弹窗开着时升级，记点【同意】那一刻的版本。 */
    @Test
    fun anUpgradeBeforeAnythingIsOpenedIsTheOneRecorded() {
        store.decisionRaw = PrivacyDecision.NOT_DECIDED.raw
        assertEquals(PromptStage.FIRST, stageAfterColdStart())
        current = ShownPolicyVersions(10, 11)
        gate.agree()
        assertEquals(current, ShownPolicyVersions(store.consentedVersion!!.toInt(), store.consentedAgreementVersion))
    }

    /** 上一次弹窗看过的版本不带到下一次；弹窗还开着时再次要求补同意不换版本。 */
    @Test
    fun aNewPromptTakesTheVersionsAgain() {
        store.decisionRaw = PrivacyDecision.NOT_DECIDED.raw
        gate.coldStart()
        gate.fixShownVersions()
        current = ShownPolicyVersions(10, 11)
        gate.disagree()
        gate.requestFullFunction()
        assertEquals("同一次弹窗", ShownPolicyVersions(9, 9), gate.fixShownVersions())
        gate.disagree()
        gate.stillDisagree()
        gate.requestFullFunction()
        assertEquals("新的一次", current, gate.fixShownVersions())
    }

    @Test
    fun aMissingAgreementVersionPromptsAndAWithdrawalClearsIt() {
        store.consentedAgreementVersion = null
        assertEquals(PromptStage.FIRST, stageAfterColdStart())
        gate.agree()
        assertEquals(9, store.consentedAgreementVersion)
        gate.withdrawalCleanup = {}
        gate.withdraw()
        assertEquals(null, store.consentedAgreementVersion)
        current = ShownPolicyVersions(10, 10)
        assertEquals("基本模式不弹", PromptStage.NONE, stageAfterColdStart())
    }
}
