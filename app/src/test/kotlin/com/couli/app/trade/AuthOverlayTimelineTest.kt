package com.couli.app.trade

import com.couli.app.trade.AuthOverlayTimeline.Step
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TB-APP-AUTH-AND 评审 r1 F9 / F1（D10-3889）：透明中转页 BaichuanAuthActivity 的时序。
 * - t01–t05：[AuthOverlayTimeline] 纯逻辑：拿到焦点调起 → 失焦（盖上）→ 焦点回来结束；看门狗只在浮层没盖上来时放弃，盖上之后、已结束、调起抛异常
 *   之后都不管；看门狗 10 秒；
 * - s01–s03：中转页只在启用了 SDK 的 staging 编译，CI 编不到 `app/src/baichuanSdk`，接线按源码核对（同 BaichuanVariantSourcesTest）：中转页照
 *   时序表做、取走请求时交出看门狗处理、onDestroy 摘看门狗并报「浮层已消失」；绑定层把 onGone 接到 AuthActivityHolder.overlayGone、
 *   看门狗放弃时按 BaichuanSdkPort.CODE_NOT_LAUNCHED 交回；SDK 版装配把「浮层已消失」与 onPause / onResume 接到适配层，不再接窗口焦点；
 * - s04–s06（评审 r2 N1 / N2 / N4）：onPause / onDestroy / onCreate / launch 与 companion 的交接按整段钉：「浮层已消失」在决定结束时报、
 *   onDestroy 兜底；看门狗在 launch 时挂（交接逻辑本身见 AuthOverlayHandoffTest）。
 */
class AuthOverlayTimelineTest {
    @Test
    fun t01_focusShowsTheOverlayCoverWaitsAndTheFocusComingBackFinishes() {
        val t = AuthOverlayTimeline()
        assertEquals("失焦（还没调起）不动作", Step.NONE, t.onFocus(false))
        assertEquals("第一次拿到焦点：调起浮层", Step.SHOW, t.onFocus(true))
        assertEquals("调起之后焦点又来（浮层还没盖上）：不重复调起", Step.NONE, t.onFocus(true))
        assertEquals("浮层盖上、本页失焦", Step.NONE, t.onFocus(false))
        assertEquals("浮层消失、焦点回来：结束", Step.FINISH, t.onFocus(true))
        assertEquals("结束之后不再动作", Step.NONE, t.onFocus(false))
        assertEquals(Step.NONE, t.onFocus(true))
    }

    @Test
    fun t02_theWatchdogGivesUpWhenTheOverlayNeverGotFocus() {
        val t = AuthOverlayTimeline()
        assertEquals("一直没拿到焦点：放弃（回报本端没调起并结束）", Step.GIVE_UP, t.onWatchdog())
        assertEquals("放弃之后焦点才来：不再调起", Step.NONE, t.onFocus(true))
        assertEquals("只放弃一次", Step.NONE, t.onWatchdog())
    }

    @Test
    fun t03_theWatchdogGivesUpWhenShowWasCalledButTheOverlayNeverCovered() {
        val t = AuthOverlayTimeline()
        assertEquals(Step.SHOW, t.onFocus(true))
        assertEquals("调了 show、浮层却没盖上来（SDK 内部提前 return）：放弃", Step.GIVE_UP, t.onWatchdog())
    }

    @Test
    fun t04_theWatchdogLeavesACoveredOrEndedOverlayAlone() {
        val covered = AuthOverlayTimeline()
        covered.onFocus(true)
        covered.onFocus(false)
        assertEquals("浮层已盖上（用户可能在看）：看门狗不管", Step.NONE, covered.onWatchdog())
        assertEquals("之后照常：焦点回来结束", Step.FINISH, covered.onFocus(true))
        val failed = AuthOverlayTimeline()
        failed.onFocus(true)
        failed.onShowFailed()
        assertEquals("调起抛了异常（已按 -104 交回）：看门狗不再报", Step.NONE, failed.onWatchdog())
        assertEquals(Step.NONE, failed.onFocus(false))
        assertEquals(Step.NONE, failed.onFocus(true))
    }

    @Test
    fun t05_theWatchdogIsTenSeconds() {
        assertEquals("D10-3889 F9：10 秒没调起浮层就结束", 10_000L, AuthOverlayTimeline.WATCHDOG_MILLIS)
    }

    @Test
    fun s01_theTrampolineFollowsTheTimelineArmsTheWatchdogAndReportsGoneOnDestroy() {
        val code = compact(read("$SDK_DIR/BaichuanAuthActivity.kt"))
        assertTrue("请求带 onNotLaunched、onGone", code.contains("valonNotLaunched:()->Unit,valonGone:()->Unit"))
        assertTrue("时序照 AuthOverlayTimeline", code.contains("privatevaltimeline=AuthOverlayTimeline()"))
        assertTrue("焦点交给时序表", code.contains("when(timeline.onFocus(hasFocus)){AuthOverlayTimeline.Step.SHOW->showOverlay(pending)"))
        assertTrue("时序表说结束就结束", code.contains("AuthOverlayTimeline.Step.FINISH->finish()"))
        assertTrue("取走请求时交出看门狗处理（拉起时已挂，s05）", code.contains("handoff.take(onWatchdog=::onWatchdog)"))
        assertTrue(
            "看门狗放弃：报本端没调起并结束",
            code.contains("if(timeline.onWatchdog()==AuthOverlayTimeline.Step.GIVE_UP){pending.onNotLaunched()finish()}"),
        )
        val destroy = code.substringAfter("overridefunonDestroy(){", "").substringBefore("super.onDestroy()")
        assertTrue("onDestroy 摘看门狗：$destroy", destroy.contains("taken?.release()"))
        assertTrue("onDestroy 报浮层已消失（F1：由它开始计时）：$destroy", destroy.contains("taken?.overlayGone()"))
        assertTrue("调起抛异常时告诉时序表", code.contains("timeline.onShowFailed()pending.onShowFailed(error)"))
    }

    @Test
    fun s02_theBindingRoutesGoneToTheHolderAndTheWatchdogAsNotLaunched() {
        val code = compact(read("$SDK_DIR/AlibcSdkPort.kt"))
        assertTrue("绑定层构造时收「浮层已消失」的去向", code.contains("privatevalonOverlayGone:()->Unit,"))
        assertTrue("中转页的 onGone 接它", code.contains("onGone=onOverlayGone,"))
        assertTrue(
            "看门狗放弃按 CODE_NOT_LAUNCHED 交回（适配层按 NotLaunched，不排除 sdk_token）",
            Regex("""onNotLaunched=\{[^}]*onError\(BaichuanSdkPort\.CODE_NOT_LAUNCHED,null\)\}""").containsMatchIn(code),
        )
        val variant = compact(read("$SDK_DIR/VariantBaichuan.kt"))
        assertTrue("SDK 版把 holder 的 overlayGone 交给绑定层", variant.contains("onOverlayGone=activity::overlayGone"))
        assertTrue(
            "SDK 版把三件事接到适配层",
            variant.contains(
                "activity.listen(onOverlayGone=adapter::onOverlayGone,onPaused=adapter::onActivityPaused," +
                    "onResumed=adapter::onActivityResumed,)",
            ),
        )
    }

    @Test
    fun s03_nothingListensToWindowFocusForTheCountdownAnyMore() {
        // F1：计时不再依赖主窗口焦点（AuthSheet 的 Dialog 窗口会拿走它）
        val holder = compact(read("app/src/main/kotlin/com/couli/app/trade/AuthActivityHolder.kt"))
        assertTrue("AuthActivityHolder 不听窗口焦点", !holder.contains("OnWindowFocusChangeListener") && !holder.contains("ViewTreeObserver"))
        val adapter = compact(read("core/tradejump/src/main/kotlin/com/couli/core/tradejump/SdkBaichuanAdapter.kt"))
        assertTrue("适配层没有窗口焦点入口", !adapter.contains("funonWindowFocusChanged("))
    }

    /**
     * 评审 r2 N2 / N4：中转页到适配层这根线（「浮层已消失」）按整段钉，不按子串：把置空挪到报之前、在报之前加条件，都会让整段对不上。
     * onPause 时已 finishing 就报（不等 onDestroy，系统要等凑狸页面主线程空闲才派发它）；onDestroy 兜底再报一次（同一次拉起只交回一次由
     * AuthOverlayHandoffTest g01 钉住），然后摘看门狗。
     */
    @Test
    fun s04_theTrampolineReportsGoneWhenItDecidesToFinishAndOnDestroyAsAFallback() {
        val code = compact(read("$SDK_DIR/BaichuanAuthActivity.kt"))
        assertEquals("onPause 的整段", "super.onPause()if(isFinishing)taken?.overlayGone()", block(code, "overridefunonPause(){"))
        assertEquals(
            "onDestroy 的整段",
            "taken?.overlayGone()taken?.release()taken=nullrequest=nullsuper.onDestroy()",
            block(code, "overridefunonDestroy(){"),
        )
    }

    /**
     * 评审 r2 N1：看门狗不在中转页 onCreate 里挂（中转页可能根本建不起来），而是 companion 的 launch 在 startActivity 之前经
     * [AuthOverlayHandoff] 挂；onCreate 只取走请求、把「到时怎么办」交过去；startActivity 抛异常时丢掉请求、摘看门狗。
     */
    @Test
    fun s05_theWatchdogIsArmedAtLaunchNotInOnCreate() {
        val code = compact(read("$SDK_DIR/BaichuanAuthActivity.kt"))
        assertEquals("onCreate 的整段（不再自己挂看门狗）", ON_CREATE, block(code, "overridefunonCreate(savedInstanceState:Bundle?){"))
        assertEquals("launch 的整段：先登记、挂看门狗，再拉起", LAUNCH, block(code, "internalfunlaunch(host:Activity,request:AuthOverlayRequest,){"))
        assertEquals("看门狗只有 companion 这一处 Handler 延时", 1, Regex("""handler\.postDelayed\(""").findAll(code).count())
    }

    /** 评审 r2 N1：companion 的交接用主线程 Handler 延时；放弃时经请求的 onNotLaunched 交回（绑定层按 CODE_NOT_LAUNCHED），gone 经 onGone。 */
    @Test
    fun s06_theCompanionWiresTheHandoffToTheMainHandlerAndTheRequest() {
        val code = compact(read("$SDK_DIR/BaichuanAuthActivity.kt"))
        assertTrue("主线程 Handler", code.contains("companionobject{privatevalhandler=Handler(Looper.getMainLooper())"))
        assertEquals("交接的构造（整段实参）", HANDOFF, block(code, "privatevalhandoff=AuthOverlayHandoff<AuthOverlayRequest>("))
        val variant = compact(read("$SDK_DIR/VariantBaichuan.kt"))
        assertTrue("前台 Activity 取自 holder 的 current（不到 RESUMED 给 null，不拉起）", variant.contains(",activity=activity::current,"))
    }

    /** [code] 里 [head]（以左括号或左花括号结尾，恰好一处）到与它配对的右括号之间的内容。 */
    private fun block(
        code: String,
        head: String,
    ): String {
        assertEquals("$head 恰好一处", 1, code.windowed(head.length).count { it == head })
        val open = head.last()
        val close = if (open == '{') '}' else ')'
        val start = code.indexOf(head) + head.length
        var depth = 1
        var i = start
        while (depth > 0) {
            if (code[i] == open) depth++
            if (code[i] == close) depth--
            i++
        }
        return code.substring(start, i - 1)
    }

    private fun root(): File =
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).canonicalFile) { it.parentFile }
            .first { File(it, "contract.lock").isFile }

    private fun read(path: String): String = File(root(), path).readText()

    /** 去掉块注释、行注释与全部空白。 */
    private fun compact(text: String) =
        text
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""(?m)^\s*//[^\n]*"""), "")
            .replace(Regex("""\s//[^\n]*"""), "")
            .replace(Regex("""\s+"""), "")

    private companion object {
        const val SDK_DIR = "app/src/baichuanSdk/kotlin/com/couli/app/trade/baichuan"
        const val ON_CREATE =
            "theme.applyStyle(androidx.appcompat.R.style.Theme_AppCompat_Light_NoActionBar,false)super.onCreate(savedInstanceState)" +
                "window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)enableEdgeToEdge()" +
                "taken=if(savedInstanceState==null)handoff.take(onWatchdog=::onWatchdog)elsenullrequest=taken?.request" +
                "if(request==null)finish()"
        const val LAUNCH =
            "handoff.launch(request)valintent=Intent(host,BaichuanAuthActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)" +
                "valstarted=runCatching{host.startActivity(intent)}if(started.isFailure)handoff.abort(request)started.getOrThrow()"
        const val HANDOFF =
            "postDelayed={delayMillis,action->valwatchdog=Runnable{action()}handler.postDelayed(watchdog,delayMillis)" +
                "valcancel:()->Unit={handler.removeCallbacks(watchdog)}cancel},notLaunched={it.onNotLaunched()},gone={it.onGone()},"
    }
}
