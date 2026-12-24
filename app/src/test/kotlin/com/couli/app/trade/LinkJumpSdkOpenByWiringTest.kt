package com.couli.app.trade

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.routing.AppRouting
import com.couli.core.clientcore.ClientPlatformRaw
import com.couli.core.clientcore.PrivacyStateRaw
import com.couli.core.clientcore.TrackerQueue
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.core.tradejump.UnavailableBaichuan
import com.couli.feature.trade.UnavailableWebCodeAuthorizer
import javax.inject.Provider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** link_jump.sdk_open_by 经 AppTrade 上报口进入队列里的事件：契约取值原样带，其余取值不带。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class LinkJumpSdkOpenByWiringTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val events = mutableListOf<String>()
    private val queue =
        TrackerQueue(
            readFile = { null },
            writeFile = {},
            sink = {
                events += it
                true
            },
            privacy = PrivacyStateRaw.CONSENTED,
            userId = { null },
            deviceId = "device-fixture",
            platform = ClientPlatformRaw.ANDROID,
            appVersion = "1.0.0",
            sessionId = "session-test",
            clock = { 0L },
            canUpload = { true },
        )

    private val api =
        object : PageApi {
            override suspend fun send(call: ApiCall): ApiResult = error("not used")

            override fun cancelOwned(owner: CallOwnership) = Unit

            override fun epochs(): CallEpochs = CallEpochs(0, 0)
        }

    private fun reported(openBy: String): String? {
        val gate = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() }
        val trade =
            AppTrade(
                api = api,
                store = null,
                routing = AppRouting(context, gate),
                tracker = Provider { queue },
                baichuan = UnavailableBaichuan(),
                webCode = UnavailableWebCodeAuthorizer,
                ports = AndroidJumpPorts(context),
                browserNoticeMillis = 0L,
            )
        trade.sink.report(
            Json
                .parseToJsonElement(
                    """{"phase":"purchase","attempt_id":"attempt-1","link_id":"link-1","union_platform":"taobao","step":"sdk",""" +
                        """"result":"launched","sdk_open_by":"$openBy","duration_ms":1,"installed":"true"}""",
                ).jsonObject,
        )
        queue.flush()
        return Json
            .parseToJsonElement(events.last())
            .jsonObject["sdk_open_by"]
            ?.jsonPrimitive
            ?.content
    }

    @Test
    fun contractValuesAreKeptAndOthersLeftOut() {
        assertEquals("url", reported("url"))
        assertEquals("code", reported("code"))
        assertNull(reported("something_else"))
    }
}
