package com.couli.app.me

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.CallSiteIdentityPin
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiClientPageApi
import com.couli.core.network.ApiResult
import com.couli.core.network.PageApi
import com.couli.core.router.PrivacyState
import java.io.File
import kotlinx.coroutines.CancellationException
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 撤回同意以确认那一刻为准：首启同意的待上报标记当场作废，不等撤回请求的结果（等待中被杀，重启后也不会在撤回之后补报，BR-ID-12）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class WithdrawConfirmVoidsConsentReportTest {
    @Test
    fun confirmingWithdrawalVoidsTheUnsentReportBeforeAnyRequest() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(500))
            server.start()
            val support = IdentityGapsConsentSupport(server)
            val me = support.me()
            val cleared = mutableListOf<Pair<Int, List<String>>>()
            support.privacy.onWithdrawConfirmed { cleared += server.requestCount to support.events.toList() }

            me.withdrawConsent(me.identity.value)

            assertEquals("调用返回时已经作废：早于请求与本地清理", listOf(0 to emptyList<String>()), cleared)
        }
    }

    /** 撤回请求抛错、等待被取消都不影响本地撤回（BR-ID-13）：照样清凭据进基本模式，不停在「已确认、没撤回」的半路上。 */
    @Test
    fun theLocalWithdrawalStillHappensWhenTheRequestBlowsUp() {
        for (error in listOf(IllegalStateException("boom"), CancellationException("cancelled"))) {
            MockWebServer().use { server ->
                server.start()
                val support = IdentityGapsConsentSupport(server)
                val broken =
                    object : PageApi by ApiClientPageApi(support.client) {
                        override suspend fun send(call: ApiCall): ApiResult = throw error
                    }
                val me = support.me(api = broken)

                me.withdrawConsent(me.identity.value)
                CallSiteIdentityPin.settle()

                assertEquals("$error", PrivacyState.BASIC_MODE, support.privacy.conclusion)
                assertEquals("$error", listOf("clear_tokens", "clear_device_id", "clear_install_secret"), support.events.toList())
            }
        }
    }

    /** 装配在 AppModule：按源码核对，拆掉就退回「等撤回请求返回才作废」。 */
    @Test
    fun theAppClearsTheMarkerThere() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
        val module = File(root, "app/src/main/kotlin/com/couli/app/AppModule.kt").readText().filterNot(Char::isWhitespace)
        assertTrue(module.contains("privacy.onWithdrawConfirmed{FirstLaunchConsentStore(context).withdrawConfirmed()}"))
    }
}
