package com.couli.app.me

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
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

    /** 装配在 AppModule：按源码核对，拆掉就退回「等撤回请求返回才作废」。 */
    @Test
    fun theAppClearsTheMarkerThere() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
        val module = File(root, "app/src/main/kotlin/com/couli/app/AppModule.kt").readText().filterNot(Char::isWhitespace)
        assertTrue(module.contains("privacy.onWithdrawConfirmed{FirstLaunchConsentStore(context).withdrawConfirmed()}"))
    }
}
