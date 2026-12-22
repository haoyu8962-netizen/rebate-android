package com.couli.app.me

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.push.PushTokenSource
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 运行中拒绝补同意之后「我的」只停不清（BR-ID-11 细则 ②）：推送令牌来源停下、客服半屏收起，凭据一样不动。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class StopAfterRenewalDeclinedTest {
    private val calls = mutableListOf<String>()
    private val source =
        object : PushTokenSource {
            override fun start() = Unit

            override fun stop() {
                calls += "stop"
            }

            override fun current(): String? = null

            override fun subscribe(listener: () -> Unit): () -> Unit = {}
        }

    @Test
    fun thePushSourceStopsAndNothingIsCleared() =
        MockWebServer().use { server ->
            server.start()
            val support = IdentityGapsConsentSupport(server)
            val me = support.me(source)
            me.cs.open("Me")
            assertNotNull(me.cs.sheet.value)
            support.privacy.declineRenewal()
            me.stopAfterRenewalDeclined()

            assertEquals(listOf("stop"), calls)
            assertNull(me.cs.sheet.value)
            assertEquals("不跑撤回清理", emptyList<String>(), support.events.toList())
            assertNotNull(support.tokens.accessToken)
            assertNotNull(support.device.deviceId)
        }
}
