package com.couli.app.web

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.me.CsEntryDecision
import com.couli.core.me.CustomerServiceEntry
import com.couli.core.me.CustomerServicePorts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 桥 cs.open、ext.openBrowser 从真实 BridgeHost 走到 App 的真实出口（AppWeb.Services）：
 * - cs.open 走统一客服出口（BR-ID-33 细则）：打开的就是 kf.url 原串，页面传来的 entry、context 不进链接；打不开、没装微信时 opened=false 并出对应半屏；
 * - ext.openBrowser 只交给系统浏览器（[BrowserExit]，不按 App Links 交给别的 App）；命中链接形态表 90403；没有浏览器 90500，什么都不打开。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class BridgeExternalExitsTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    private class Ports(
        private val wechat: String = "unknown",
        private val opens: Boolean = true,
    ) : CustomerServicePorts {
        val opened = mutableListOf<String>()

        override fun kfUrl(): String = KF_URL

        override fun wechatInstalled(): String = wechat

        override fun openExternal(url: String): Boolean {
            opened += url
            return opens
        }

        override fun copy(text: String): Boolean = error("桥不复制")

        override fun openHelp() = error("桥不打开帮助中心")
    }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun JsonObject.code(): Int = getValue("code").jsonPrimitive.int

    private fun JsonObject.opened(): String =
        getValue("data")
            .jsonObject
            .getValue("opened")
            .jsonPrimitive.content

    private fun <T> bridge(
        cs: CustomerServiceEntry? = null,
        page: String? = null,
        block: Fx24BridgeFixture.() -> T,
    ): T =
        Fx24BridgeFixture(cs, json(LINK_PATTERNS), page = page).use {
            it.start()
            it.block()
        }

    private fun registerBrowser() {
        val packages = shadowOf(context.packageManager)
        val component = ComponentName(BROWSER, "$BROWSER.Main")
        packages.addActivityIfNotPresent(component)
        packages.addIntentFilterForActivity(
            component,
            IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_APP_BROWSER)
                addCategory(Intent.CATEGORY_DEFAULT)
            },
        )
        packages.addIntentFilterForActivity(
            component,
            IntentFilter(Intent.ACTION_VIEW).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addCategory(Intent.CATEGORY_BROWSABLE)
                addDataScheme("https")
            },
        )
    }

    @Test
    fun csOpenGoesThroughTheAppsCustomerServiceEntryWithTheBareLink() {
        val ports = Ports()
        val cs = CustomerServiceEntry(ports)
        bridge(cs) {
            val reply = call("cs.open", json("""{"entry":"InviteShare","context":{"order_no":"FX24-ORDER-1"}}"""))
            assertEquals(0, reply.code())
            assertEquals("true", reply.opened())
        }
        assertEquals("链接原样，不带 entry 与 context", listOf(KF_URL), ports.opened)
        assertNull("已交给系统打开，不再弹半屏", cs.sheet.value)
    }

    @Test
    fun csOpenThatCannotOpenAnswersFalseAndShowsTheFallbackSheet() {
        val failing = CustomerServiceEntry(Ports(opens = false))
        bridge(failing) { assertEquals("false", call("cs.open", json("""{"entry":"Help"}""")).opened()) }
        assertEquals(
            CsEntryDecision.OPEN_FAILED,
            failing.sheet.value
                ?.decision
                ?.sheetRaw,
        )

        val ports = Ports(wechat = "no")
        val missing = CustomerServiceEntry(ports)
        bridge(missing) { assertEquals("false", call("cs.open", json("""{"entry":"Help"}""")).opened()) }
        assertTrue("没装微信：不打开链接", ports.opened.isEmpty())
        assertNotNull(missing.sheet.value)
    }

    /** 帮助中心里点联系客服，不再给【去帮助中心】。是不是帮助中心只看容器自己打开的路由，网页报什么 entry 都不算。 */
    @Test
    fun goHelpDependsOnTheRouteOfTheContainerNotOnTheEntryThePageSends() {
        fun offersHelp(
            page: String?,
            entry: String,
        ): Boolean {
            val cs = CustomerServiceEntry(Ports(opens = false))
            bridge(cs, page) { call("cs.open", json("""{"entry":"$entry"}""")) }
            val sheet = checkNotNull(cs.sheet.value)
            return CsEntryDecision.GO_HELP in sheet.decision.buttons
        }
        assertFalse(offersHelp(page = "Help", entry = "Rules"))
        assertTrue(offersHelp(page = "Rules", entry = "Help"))
        assertTrue(offersHelp(page = null, entry = "help"))
    }

    @Test
    fun openBrowserHandsTheLinkToTheSystemBrowserOnly() {
        registerBrowser()
        bridge { assertEquals(0, call("ext.openBrowser", json("""{"url":"$PAGE"}""")).code()) }
        val started = checkNotNull(shadowOf(context).nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals(PAGE, started.dataString)
        assertEquals(BROWSER, started.`package`)
        assertTrue("从应用级 Context 打开要新任务", started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun openBrowserRefusesPlatformLinksHttpAndMissingBrowser() {
        registerBrowser()
        bridge {
            assertEquals(90403, call("ext.openBrowser", json("""{"url":"https://taobao.example.test/"}""")).code())
            assertEquals(90002, call("ext.openBrowser", json("""{"url":"http://example.com/"}""")).code())
        }
        assertNull(shadowOf(context).nextStartedActivity)
    }

    @Test
    fun openBrowserWithoutABrowserFailsInsteadOfPretending() {
        bridge { assertEquals(90500, call("ext.openBrowser", json("""{"url":"$PAGE"}""")).code()) }
        assertNull(shadowOf(context).nextStartedActivity)
    }

    /** 系统或工作资料策略不让启动这个浏览器时抛的是 SecurityException：按没打开处理，不闪退；别的异常照抛，不吞掉。 */
    @Test
    fun aBrowserTheSystemRefusesToStartCountsAsNotOpened() {
        registerBrowser()

        fun refusing(error: RuntimeException) =
            object : ContextWrapper(context) {
                override fun startActivity(intent: Intent?): Unit = throw error
            }
        assertFalse(openInBrowser(refusing(SecurityException("denied")), PAGE))
        assertFalse(openInBrowser(refusing(ActivityNotFoundException()), PAGE))
        assertThrows(IllegalStateException::class.java) { openInBrowser(refusing(IllegalStateException()), PAGE) }
    }

    private companion object {
        const val KF_URL = "https://work.weixin.example.test/kfid/kfc1234567"
        const val PAGE = "https://example.com/article?id=1"
        const val BROWSER = "com.example.browser"
        const val LINK_PATTERNS =
            """{"link_patterns":{"version":"t","rules":[{"platform":"taobao","category":"union_host",""" +
                """"hosts":["taobao.example.test"],"path_patterns":[]}]}}"""
    }
}
