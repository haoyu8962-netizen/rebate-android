package com.couli.app.privacy

import android.app.Application
import android.os.Looper
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.AppModule
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.update.SingleSettle10405Graph
import com.couli.app.update.SingleSettle10405ProcessState
import com.couli.app.update.SingleSettle10405Wire
import com.couli.app.web.BridgeHostRegistry
import com.couli.core.bridge.BridgeCallerState
import com.couli.core.bridge.BridgeHost
import com.couli.core.bridge.BridgePrivacy
import com.couli.core.bridge.BridgeProtocol
import com.couli.core.bridge.BridgeServices
import com.couli.core.bridge.BridgeUi
import com.couli.core.bridge.BridgeUpdateState
import com.couli.core.network.ConsentDemand
import com.couli.core.privacy.PrivacyStore
import com.couli.core.push.PushTokenSource
import com.couli.core.router.PrivacyState
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit
import javax.inject.Provider
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * 两次拒绝补同意之后 App 停下的那几样，从点【仍不同意】走到底：AppMe 与补同意协调器都由 AppModule 装配（[SingleSettle10405Graph]），这里只替换推送来源、
 * 隐私存储与网络出口。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], shadows = [SingleSettle10405Wire::class, ClipboardReviewCipher0724::class])
class RenewalDeclinedStopsTest {
    private class Push : PushTokenSource {
        var stops = 0

        override fun start() = Unit

        override fun stop() {
            stops += 1
        }

        override fun current(): String? = null

        override fun subscribe(listener: () -> Unit): () -> Unit = {}
    }

    /** 与 SharedPreferences 的 commit 失败一样：进程内已经是新值，盘上没写成。 */
    private class Store : PrivacyStore {
        var broken = false
        override var decisionRaw = "consented"
            set(value) {
                field = value
                check(!broken) { "写不进" }
            }
        override var consentedVersion: String? = "1"
        override var consentedAtMillis: Long? = 0L
        override var basicMode = false
    }

    private val push = Push()
    private val store = Store()
    private val scope = MainScope()
    private val replies = mutableListOf<String>()
    private val events = mutableListOf<ConsentEvent>()
    private lateinit var graph: SingleSettle10405Graph
    private lateinit var renewal: ConsentRenewalCoordinator

    @Before
    fun start() {
        SingleSettle10405ProcessState.reset()
        graph = SingleSettle10405Graph(push = push, privacyStore = store)
        until("冷启动的补查完成") { graph.phoneChecksSettled() }
        val report = AppModule.firstLaunchConsentReport(graph.context, Provider { graph.client }, Provider { graph.privacy })
        val bridges = BridgeHostRegistry()
        renewal = AppModule.consentRenewal(graph.context, graph.client, graph.privacy, Provider { report }, bridges)
        renewal.enable()
        graph.privacy.onConsentEvent { events += it }
        val host =
            BridgeHost(
                { BridgeProtocol(setOf(ORIGIN), JsonObject(emptyMap()), emptySet()) },
                { BridgeCallerState(BridgePrivacy.CONSENTED, accountKey = "fixture-user", update = BridgeUpdateState.CHECKING) },
                unused<BridgeServices>(),
                unused<BridgeUi>(),
                { awaitCancellation() },
                scope,
            )
        bridges.add(host)
        host.handle("""{"v":1,"id":"u-1","method":"auth.getUser","params":{}}""", ORIGIN, true, false) { replies += it }
        graph.me.cs.open("Me")
        renewal.prompt(ConsentDemand("fixture-user", graph.tokens.loginEpoch, graph.client.inFlight.epochs(), startedAtMillis = 0L))
        until("弹窗已开") { renewal.state.value is ConsentRenewalState.Failed }
        assertNotNull("客服半屏开着", graph.me.cs.sheet.value)
        assertEquals(0, push.stops)
        assertTrue("桥调用在途", replies.isEmpty())
    }

    @After
    fun stop() {
        renewal.disable()
        scope.cancel()
        graph.close()
        SingleSettle10405ProcessState.reset()
        SingleSettle10405Wire.reset()
    }

    private fun declineTwice() {
        renewal.decline()
        renewal.confirmDecline()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun assertEverythingStopped() {
        assertEquals("本次运行是基本模式", PrivacyState.BASIC_MODE, graph.privacy.conclusion)
        assertEquals("推送来源停了", 1, push.stops)
        assertNull("客服半屏收起", graph.me.cs.sheet.value)
        val reply = Json.parseToJsonElement(replies.single()).jsonObject
        assertEquals("桥调用当场结束", CANCELLED, reply.getValue("code").jsonPrimitive.int)
        assertEquals("待办按拒绝处理", listOf(ConsentEvent.DECLINED), events)
        assertEquals("令牌留着", "fixture-access", graph.tokens.accessToken)
    }

    @Test
    fun thePushSourceTheServiceSheetAndBridgeCallsAllStop() {
        declineTwice()
        assertEverythingStopped()
        assertTrue(store.basicMode)
    }

    /** 基本模式没能落盘：点击不崩溃，该停的照样停，留一条日志；盘上仍是已同意。 */
    @Test
    fun aFailedSaveNeitherCrashesTheTapNorSkipsTheStops() {
        store.broken = true
        declineTwice()
        assertEverythingStopped()
        assertFalse("没写成", store.basicMode)
        assertTrue("留下记录", ShadowLog.getLogs().any { it.type == Log.ERROR && it.throwable?.message == "写不进" })
    }

    /** AppModule 真的把补同意登记成了首页弹窗的阻挡项：开着就让位，关了就放开。 */
    @Test
    fun theHomePopupWaitsWhileTheDialogIsOpen() {
        val shown = graph.homeRenewal
        assertFalse(BLOCKER in graph.home.blockers())
        shown.enable()
        shown.prompt(ConsentDemand("fixture-user", graph.tokens.loginEpoch, graph.client.inFlight.epochs(), startedAtMillis = 0L))
        until("弹窗已开") { shown.state.value != ConsentRenewalState.Hidden }
        assertTrue(BLOCKER in graph.home.blockers())
        shown.disable()
        assertFalse(BLOCKER in graph.home.blockers())
    }

    private inline fun <reified T> unused(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> error("不该用到 ${method.name}") } as T

    private fun until(
        label: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!condition() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(2)
        }
        assertTrue(label, condition())
    }

    private companion object {
        const val ORIGIN = "https://h5.couli.example"
        const val CANCELLED = 90500
        const val BLOCKER = "consent_renewal"
    }
}
