package com.couli.app.me

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.AppModule
import com.couli.app.clientcore.AppConfig
import com.couli.app.meLocalStore
import com.couli.app.web.BridgeHostRegistry
import com.couli.core.clientcore.ConfigStore
import com.couli.core.clientcore.TrackerQueue
import com.couli.core.config.AppEnvironment
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.config.EnvironmentSwitchCleanerRegistry
import com.couli.core.me.MeLocalStore
import com.couli.core.network.CallEpochs
import com.couli.core.network.DeviceRegistry
import com.couli.core.network.InFlightCalls
import com.couli.core.network.MemoryDeviceCredentialStore
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.SecretCipher
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.SharedPreferencesPrivacyStore
import javax.inject.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 「更多服务」的本机缓存属于旧环境：切换环境时删掉，不依赖「我的」页有没有打开过；设备级偏好留着。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class MeServicesSwitchTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun switchingTheEnvironmentDropsTheCachedServices() {
        val local = meLocalStore(context)
        local.markGuideClosed(7L)
        local.saveServices("test|user-one", "page")
        assertEquals("page", local.services("test|user-one"))
        environmentCleaners().switching(AppEnvironment.TEST, AppEnvironment.STAGING) {}
        assertNull(local.services("test|user-one"))
        assertEquals(7L, local.guideClosedAt())
    }

    /** 旧环境的内容没删掉就不算切完：报失败、环境不变，旧内容也不再读；能写之后再切一次就好。 */
    @Test
    fun aCacheThatCannotBeDeletedFailsTheSwitch() {
        val prefs = FlakyPrefs(context.getSharedPreferences(MeLocalStore.NAMESPACE, Context.MODE_PRIVATE))
        val local = MeLocalStore(prefs, context.getSharedPreferences(MeLocalStore.PENDING_NAMESPACE, Context.MODE_PRIVATE))
        withSharedStore(local) {
            local.markGuideClosed(7L)
            local.saveServices("test|user-one", "page")
            prefs.failing = true
            var committed = false
            val cleaners = environmentCleaners()
            val failure = runCatching { cleaners.switching(AppEnvironment.TEST, AppEnvironment.STAGING) { committed = true } }
            assertTrue("清理登记器知道没清掉", failure.isFailure)
            assertFalse(committed)
            assertNull(local.services("test|user-one"))

            prefs.failing = false
            cleaners.switching(AppEnvironment.TEST, AppEnvironment.STAGING) { committed = true }
            assertTrue(committed)
            assertFalse("磁盘上的旧内容已删", "page" in prefs.all.values)
            assertEquals("设备级偏好还在", 7L, local.guideClosedAt())
        }
    }

    /** AppModule 的「我的」本机存储全进程一份，临时换成 [store]。 */
    private fun withSharedStore(
        store: MeLocalStore,
        block: () -> Unit,
    ) {
        val holder = Class.forName("com.couli.app.MeLocalStores").getDeclaredField("instance").apply { isAccessible = true }
        val before = holder.get(null)
        holder.set(null, store)
        try {
            block()
        } finally {
            holder.set(null, before)
        }
    }

    private fun environmentCleaners(): EnvironmentSwitchCleanerRegistry {
        val gate = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() }
        val device =
            DeviceRegistry(
                "android",
                { null },
                MemoryDeviceCredentialStore(),
                { "consented" },
                { error("不联网") },
                { CallEpochs(0, 0) },
            )
        val tracker =
            TrackerQueue(
                readFile = { null },
                writeFile = {},
                sink = { false },
                privacy = "consented",
                userId = { null },
                deviceId = "device-1",
                platform = "android",
                appVersion = "1.0.0",
                sessionId = "session",
                clock = { 0L },
                canUpload = { false },
            )
        val config = AppConfig(ConfigStore({ null }, {}, { _, _ -> }, { 0L }, "{}"), { false })
        val privacy = PrivacyGate(SharedPreferencesPrivacyStore(context), { 0L }, "1")
        return AppModule.environmentSwitchCleaners(
            context,
            MemorySessionTokens(),
            PlainCipher,
            InFlightCalls(),
            Provider { device },
            Provider { config },
            Provider { tracker },
            Provider { gate },
            Provider { privacy },
            BridgeHostRegistry(),
        )
    }

    private object PlainCipher : SecretCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain

        override fun decrypt(sealed: ByteArray): ByteArray = sealed
    }
}
