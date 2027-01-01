package com.couli.app.web

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.me.CustomerServiceEntry
import com.couli.core.me.CustomerServicePorts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** 撤回同意后帮助页不再显示联系客服（规划/03 §5.2「基本模式」）：真实的隐私状态变了，开着的页面马上拿到新的方法列表。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
@LooperMode(LooperMode.Mode.PAUSED)
class BridgeCustomerServiceConsentTest {
    private object NeverOpened : CustomerServicePorts {
        override fun kfUrl(): String = "https://work.weixin.example.test/kfid/kfc1234567"

        override fun wechatInstalled(): String = "unknown"

        override fun openExternal(url: String): Boolean = error("撤回同意后不打开客服")

        override fun copy(text: String): Boolean = error("桥不复制")

        override fun openHelp() = error("桥不打开帮助中心")
    }

    @Test
    fun withdrawingAndGivingConsentUpdatesTheOpenPageAtOnce() =
        Fx24BridgeFixture(CustomerServiceEntry(NeverOpened)).use { bridge ->
            bridge.start()
            val pushed = mutableListOf<List<String>>()
            bridge.host.watchDeclaredMethods { pushed += it }
            bridge.pump()
            assertTrue("前提：已同意时有客服", CS_OPEN in pushed.last())

            bridge.withdrawConsent()
            assertFalse("页面不用重新打开", CS_OPEN in pushed.last())
            assertFalse(CS_OPEN in bridge.host.declaredMethods)
            val reply = bridge.call(CS_OPEN, Json.parseToJsonElement("""{"entry":"help"}""").jsonObject)
            assertEquals("直接发消息的页面仍被拒绝", 90403, reply.getValue("code").jsonPrimitive.int)

            bridge.consentAgain()
            assertTrue("重新同意后恢复", CS_OPEN in pushed.last())
        }

    private companion object {
        const val CS_OPEN = "cs.open"
    }
}
