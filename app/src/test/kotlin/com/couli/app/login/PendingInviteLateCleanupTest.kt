package com.couli.app.login

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.AppModule
import com.couli.app.privacy.AppPrivacy
import com.couli.core.config.EnvironmentSwitchCleanerRegistry
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.PrivacyStore
import com.couli.core.privacy.RetryScheduler
import com.couli.core.router.PrivacyState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 撤回清理没做完、重新同意之后又补跑：撤回前的码当时就清掉且不复活，重新同意后才确认的码留着（BR-INV-04）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class PendingInviteLateCleanupTest {
    @Test
    fun cleanupRerunAfterConsentingAgainKeepsTheNewCode() {
        var failing = true
        var runs = 0
        val privacy =
            AppPrivacy(
                PrivacyGate(LateCleanupStore(), { 1_700_000_000_000L }, "2").apply {
                    withdrawalCleanup = {
                        runs += 1
                        check(!failing) { "测试：清理失败" }
                    }
                    retryScheduler = RetryScheduler { _, _ -> }
                },
                { true },
            ).also { it.coldStart() }
        val pending = AppModule.pendingInviteCode(privacy, EnvironmentSwitchCleanerRegistry())
        pending.set("K7M2QX")

        assertTrue("清理失败要抛给调用方", runCatching { privacy.withdraw() }.isFailure)
        assertNull("清理没做完，旧码也当场清掉", pending.peek())
        assertTrue(privacy.credentialAccess.cleanupPending)

        privacy.requestFullFunction()
        privacy.agree()
        assertEquals(PrivacyState.CONSENTED, privacy.conclusion)
        assertTrue("重新同意时补跑过但仍失败", privacy.credentialAccess.cleanupPending)
        assertNull("旧码不复活", pending.peek())
        pending.set("P8N3RY")

        // 读凭据前与【重试】
        val before = runs
        assertFalse(privacy.credentialAccess.readable())
        assertEquals(before + 1, runs)
        assertEquals("补跑失败", "P8N3RY", pending.peek())
        failing = false
        // 环境【重试】之后与重新同意之后的初始化
        privacy.initializeIfReady()
        assertEquals(before + 2, runs)
        assertFalse(privacy.credentialAccess.cleanupPending)
        assertEquals("补跑成功", "P8N3RY", pending.peek())
    }
}

private class LateCleanupStore : PrivacyStore {
    override var decisionRaw = "consented"
    override var consentedVersion: String? = "2"
    override var consentedAtMillis: Long? = 1_700_000_000_000L
    override var basicMode = false
}
