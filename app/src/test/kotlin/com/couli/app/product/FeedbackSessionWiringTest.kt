package com.couli.app.product

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.routing.AppRouting
import com.couli.app.routing.RouteDestination
import com.couli.app.search.AppSearch
import com.couli.core.clientcore.ConfigStore
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.network.ApiClient
import com.couli.core.network.ClientIdentity
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.UnregisteredDevice
import com.couli.core.network.UpdateRaw
import com.couli.core.router.PrivacyState
import com.couli.core.router.SessionState
import com.couli.feature.product.ProductPageConfig
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 详情页的反馈草稿只属于打开它的那次登录：会话一变，详情页当场收到通知去核对，不等用户再点什么。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class FeedbackSessionWiringTest {
    /** 契约 /v1/config 的 flags：缺键或 false 都不显示，客户端没有默认打开。 */
    @Test
    fun missingOrFalseFlagsShowNothing() {
        fun config(flags: String): ProductPageConfig {
            val client =
                ApiClient(
                    identity = ClientIdentity("couli", "android", "1.0.0", "1", "official"),
                    baseUrl = { "http://127.0.0.1:1/" },
                    context = { NetworkContext(PrivacyRaw.FULL, true, true, UpdateRaw.SUPPORTED) },
                    device = UnregisteredDevice,
                    tokens = MemorySessionTokens(),
                    pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
                    sleeper = {},
                )
            val gate = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() }
            val routing = AppRouting(ApplicationProvider.getApplicationContext<Context>(), gate)
            val store = ConfigStore({ null }, {}, { _, _ -> }, { 0L }, """{"features":{"flags":$flags}}""")
            val search = AppSearch(client, store, routing, { PrivacyState.CONSENTED }, api = ProductVisualApi(), loginEpoch = { 1L })
            val route = RouteDestination("ProductDetail", """{"platform":"jd","product_key":"jd:1"}""", false)
            return checkNotNull(search.productConfig(route, "entry") {})
        }
        listOf("{}", """{"product_feedback":false,"jd_plus_note":false}""", """{"product_feedback":"true","jd_plus_note":1}""").forEach {
            assertFalse("反馈入口 $it", config(it).feedbackEnabled())
            assertFalse("PLUS 提示 $it", config(it).jdPlusNote())
        }
        val on = config("""{"product_feedback":true,"jd_plus_note":true}""")
        assertTrue(on.feedbackEnabled())
        assertTrue(on.jdPlusNote())
    }

    @Test
    fun aSessionChangeReachesTheOpenDetailPage() {
        val client =
            ApiClient(
                identity = ClientIdentity("couli", "android", "1.0.0", "1", "official"),
                baseUrl = { "http://127.0.0.1:1/" },
                context = { NetworkContext(PrivacyRaw.FULL, true, true, UpdateRaw.SUPPORTED) },
                device = UnregisteredDevice,
                tokens = MemorySessionTokens(),
                pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
                sleeper = {},
            )
        val gate = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() }
        val routing = AppRouting(ApplicationProvider.getApplicationContext<Context>(), gate)
        routing.updateSession(SessionState.PHONE_BOUND, resumePending = false)
        val store = ConfigStore({ null }, {}, { _, _ -> }, { 0L }, """{"features":{"flags":{}}}""")
        var login = 1L
        val search = AppSearch(client, store, routing, { PrivacyState.CONSENTED }, api = ProductVisualApi(), loginEpoch = { login })
        val route = RouteDestination("ProductDetail", """{"platform":"taobao","product_key":"tb:visual-milk"}""", false)
        val config = checkNotNull(search.productConfig(route, "entry") {})
        val seen = mutableListOf<Long>()
        val dispose = config.subscribeConfig { seen += config.loginEpoch() }
        shadowOf(Looper.getMainLooper()).idle()
        seen.clear()

        login = 2L
        routing.updateSession(SessionState.GUEST, resumePending = false)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("会话失效当场通知，页面读到的是新的登录世代", listOf(2L), seen)

        dispose()
        login = 3L
        routing.updateSession(SessionState.PHONE_BOUND, resumePending = false)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("离开页面后不再通知", listOf(2L), seen)
    }

    /** 装配在 AppModule：按源码核对，不接就恒为 0，换人也看不出来。 */
    @Test
    fun theAppGivesTheRealLoginEpoch() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
        val module = File(root, "app/src/main/kotlin/com/couli/app/AppModule.kt").readText()
        val search = module.substringAfter("        AppSearch(\n").substringBefore("\n        )\n")
        assertTrue(search.contains("            loginEpoch = { tokens.loginEpoch },"))
    }
}
