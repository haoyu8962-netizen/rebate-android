package com.couli.app.trade

import android.app.Application
import android.app.Dialog
import androidx.activity.ComponentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.purchase.PurchaseVisualApi
import com.couli.app.purchase.PurchaseVisualPorts
import com.couli.core.tradejump.BaichuanSdkPort
import com.couli.core.tradejump.SdkBaichuanAdapter
import com.couli.feature.trade.AuthSheetCounter
import com.couli.feature.trade.JumpTipService
import com.couli.feature.trade.MemoryPurchasePending
import com.couli.feature.trade.OpenPurchaseController
import com.couli.feature.trade.PurchaseDialog
import com.couli.feature.trade.PurchaseEnv
import com.couli.feature.trade.TradeJumpExecutor
import com.couli.feature.trade.TradeOperations
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * TB-APP-AUTH-AND 评审 r1 F1 / F7 (c)（D10-3889，修正 D10-3772 (i)）：[AuthActivityHolder] 在真实 Activity 生命周期上的转发，和购买页 AuthSheet
 * 开着时（M3 ModalBottomSheet 是 ComponentDialog，独立的 Dialog 窗口，这里用一个 [Dialog] 代替）取消判定照样能开始。
 * - h01：Activity 上开着 Dialog 窗口 →【去授权】→ 拉起中转页（Activity onPause）→ 中转页结束（Activity onResume，随后中转页的 onDestroy 调
 *   [AuthActivityHolder.overlayGone]）；全程不给主窗口焦点事件。8 秒后适配层判取消，购买页出二选一；
 * - h02：只有 onPause / onResume、中转页没结束（浮层还在）：不计时；
 * - h03：current / detach / 只转当前挂着的那个 Activity 的事件；已 finishing 的不算前台。
 * 真实适配层（SdkBaichuanAdapter）只换掉 SDK 端口；购买页用 app 测试里现成的替身（PurchaseVisualApi / PurchaseVisualPorts）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class AuthActivityHolderDialogTest {
    private class Port : BaichuanSdkPort {
        val inits = mutableListOf<() -> Unit>()
        val shownOn = mutableListOf<Any>()

        override fun init(
            onSuccess: () -> Unit,
            onFailure: (code: Int, msg: String?) -> Unit,
        ) {
            inits += onSuccess
        }

        override fun showAuth(
            activity: Any,
            appKey: String,
            onSuccess: (token: String, expire: String?) -> Unit,
            onError: (code: Int, msg: String?) -> Unit,
        ) {
            shownOn += activity
        }

        override fun logout(onDone: (succeeded: Boolean) -> Unit) = onDone(true)
    }

    private val port = Port()
    private val api = PurchaseVisualApi()
    private val ports = PurchaseVisualPorts()
    private var sequence = 0

    private val env =
        object : PurchaseEnv {
            override fun loggedIn(): Boolean = true

            override fun platformStatus(platform: String): String = "on"

            override fun updateCard(
                target: JsonObject,
                transform: (JsonObject) -> JsonObject,
            ) = Unit

            override fun open(
                route: String,
                params: JsonObject,
            ) = Unit

            override fun refetchCard(
                target: JsonObject,
                merge: (JsonObject, JsonObject) -> JsonObject,
            ) = Unit

            override fun helpLink(key: String): Pair<String, JsonObject>? = null
        }

    /** 已就绪的真实适配层，照 SDK 版 variantBaichuanAdapter 的写法接到 [holder]。 */
    private fun TestScope.adapter(holder: AuthActivityHolder): SdkBaichuanAdapter {
        val main = StandardTestDispatcher(testScheduler)
        val adapter = SdkBaichuanAdapter(port, activity = holder::current, currentUserId = { "u-1001" }, main = main)
        holder.listen(
            onOverlayGone = adapter::onOverlayGone,
            onPaused = adapter::onActivityPaused,
            onResumed = adapter::onActivityResumed,
        )
        adapter.initialize()
        port.inits.single()()
        runCurrent()
        assertTrue(adapter.ready)
        return adapter
    }

    private fun TestScope.purchase(adapter: SdkBaichuanAdapter): OpenPurchaseController =
        OpenPurchaseController(
            api = api,
            executor = TradeJumpExecutor(ports, adapter, { }, { 0L }, { NOW }),
            ports = ports,
            env = env,
            pending = MemoryPurchasePending { NOW },
            counter = AuthSheetCounter(),
            tips = JumpTipService(api) { null },
            webCode = ports,
            baichuan = adapter,
            scope = backgroundScope,
            clock = { testScheduler.currentTime },
            keyGenerator = { "holder-dialog-${++sequence}" },
            browserNoticeMillis = 0L,
        )

    private fun started(): ActivityController<ComponentActivity> = Robolectric.buildActivity(ComponentActivity::class.java).setup()

    /** 照 MainActivity 的写法：onCreate 里挂上（之后才 start / resume，Lifecycle 不会补发之前的事件）。 */
    private fun attachedOnCreate(holder: AuthActivityHolder): ActivityController<ComponentActivity> {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        holder.attach(controller.get())
        return controller.start().resume().visible()
    }

    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    /** 点购买 → 30101（先 sdk_token，带下发的联盟 appkey）→ AuthSheet。 */
    private fun TestScope.toAuthSheet(page: OpenPurchaseController) {
        page.buy(obj(CARD), null)
        runCurrent()
        api.fail(30101, obj(AUTH_CONTEXT))
        runCurrent()
        assertEquals(PurchaseDialog.AuthSheet("taobao"), page.state.value.dialog)
    }

    @Test
    fun h01_withADialogWindowOpenTheTrampolineEndStartsTheCountdownAndTheChoiceAppears() =
        runTest {
            val main = started()
            val activity = main.get()
            val holder = AuthActivityHolder().apply { attach(activity) }
            val page = purchase(adapter(holder))
            toAuthSheet(page)
            // AuthSheet 的窗口：M3 ModalBottomSheet 是 ComponentDialog，盖在 Activity 主窗口上
            val sheet = Dialog(activity).apply { show() }
            page.authorize()
            runCurrent()
            assertSame("浮层从挂着的 Activity 拉起", activity, port.shownOn.single())
            // 拉起中转页：Activity onPause；中转页结束：Activity onResume，随后中转页 onDestroy 经 holder 报「浮层已消失」。
            // 焦点回到 sheet 的 Dialog 窗口，主窗口全程没有焦点事件
            main.pause()
            main.resume()
            holder.overlayGone()
            assertTrue("AuthSheet 的 Dialog 窗口一直开着", sheet.isShowing)
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS - 1)
            runCurrent()
            assertEquals("不到 8 秒：AuthSheet 仍忙碌", PurchaseDialog.AuthSheet("taobao", busy = true), page.state.value.dialog)
            advanceTimeBy(1)
            runCurrent()
            val choice = PurchaseDialog.AuthDeclined("taobao", failed = false)
            assertEquals("8 秒静默判取消：二选一出现（不卡在关不掉的 AuthSheet 上）", choice, page.state.value.dialog)
            assertTrue("取消不发 bindings", api.calls(TradeOperations.BIND_UNION).isEmpty())
            sheet.dismiss()
        }

    @Test
    fun h02_pauseAndResumeWithoutTheTrampolineEndingDoNotStartTheCountdown() =
        runTest {
            val main = started()
            val holder = AuthActivityHolder().apply { attach(main.get()) }
            val page = purchase(adapter(holder))
            toAuthSheet(page)
            page.authorize()
            runCurrent()
            main.pause()
            main.resume()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS * 3)
            runCurrent()
            assertEquals("中转页没结束（浮层还在）：不计时", PurchaseDialog.AuthSheet("taobao", busy = true), page.state.value.dialog)
            holder.overlayGone()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS)
            runCurrent()
            assertEquals(PurchaseDialog.AuthDeclined("taobao", failed = false), page.state.value.dialog)
        }

    @Test
    fun h03_onlyTheAttachedActivityIsCurrentAndForwardsItsLifecycle() {
        val events = mutableListOf<String>()
        val holder = AuthActivityHolder()
        holder.listen(onOverlayGone = { events += "gone" }, onPaused = { events += "pause" }, onResumed = { events += "resume" })
        assertNull("没挂：没有前台 Activity", holder.current())
        val first = attachedOnCreate(holder)
        assertSame(first.get(), holder.current())
        assertEquals("onCreate 里挂上：第一次 onResume 也转（适配层没有在途授权时不动作）", listOf("resume"), events)
        events.clear()
        first.pause()
        first.resume()
        holder.overlayGone()
        assertEquals("挂着的 Activity：onPause / onResume 转出去；浮层已消失原样转", listOf("pause", "resume", "gone"), events)
        // 换了一个 Activity（重建）：旧的事件不再转
        val second = attachedOnCreate(holder)
        events.clear()
        first.pause()
        assertEquals("旧 Activity 的事件不转", emptyList<String>(), events)
        holder.detach(first.get())
        assertSame("摘旧的不影响新的", second.get(), holder.current())
        second.pause()
        second.resume()
        assertEquals(listOf("pause", "resume"), events)
        holder.detach(second.get())
        assertNull("摘下之后没有前台 Activity", holder.current())
        events.clear()
        second.pause()
        assertEquals("摘下之后不再转", emptyList<String>(), events)
        val third = attachedOnCreate(holder)
        third.get().finish()
        assertNull("已 finishing：不算前台", holder.current())
    }

    private companion object {
        const val NOW = 1_764_300_000_000L
        const val CARD =
            """{"card_id":"c1","product_key":"tb:c1","item_ref":"v1.r","platform":"taobao","title":"milk","price_fen":5678,""" +
                """"coupon_fen":1000,"final_price_fen":4678,"est_net_price_fen":4555,"rebate_min_fen":123,"rebate_max_fen":234,""" +
                """"rebate_basis":"normal","link_id":"link-1","cta":{"text_key":"btn.buy.coupon"},"benefit_tags":["coupon"],""" +
                """"disclaimer_keys":["price_basis","rebate_estimate"],"availability":"ok"}"""
        const val AUTH_CONTEXT =
            """{"auth_url":"https://oauth.example.test/a","state":"st_01","auth_methods":["sdk_token","web_code"],""" +
                """"sdk_app_key":"fixture-sdk-app-key"}"""
    }
}
