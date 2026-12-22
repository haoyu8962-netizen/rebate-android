package com.couli.core.privacy

import org.junit.Assert.assertEquals
import org.junit.Test

/** 当前版本由外面给（App 按包内与线上取高，BR-ID-12）：冷启动取一次并固定，隐私政策与用户协议任一升级都重弹。 */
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
            current = ShownPolicyVersions(99, 99)
            gate.agree()
            assertEquals("记展示的那一版", upgraded, ShownPolicyVersions(store.consentedVersion!!.toInt(), store.consentedAgreementVersion))
            current = upgraded
            assertEquals(PromptStage.NONE, stageAfterColdStart())
        }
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
