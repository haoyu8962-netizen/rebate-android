package com.couli.app.trade

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TB-APP-AUTH-AND 评审 r3 R3-2 / Z1（D10-3946）：`app/src/baichuanSdk` 只在启用了 SDK 的 staging 编译，debug 单测编不到，按源码整段钉
 * （写法同 AuthOverlayTimelineTest s04 / s05，不按子串：往段里加一句、挪次序、加条件都对不上）。
 * - s07–s11：中转页 BaichuanAuthActivity 的 onWindowFocusChanged、showOverlay、onWatchdog、onStop 与 revoked；
 * - s12：中转页只覆写这几个生命周期方法（s04 / s05 钉住 onCreate / onPause / onDestroy），没有别的入口能动请求；
 * - p01：AlibcSdkPort 的 logout 失败分支只能交回失败（关系到订单归属：当成功就会在上一个人的淘宝登录态上拉起浮层）；
 * - p02–p05：AlibcSdkPort 的 logout、authCallback、showAuth（含 host 判空与许可接线）整段。
 */
class AuthOverlaySourcePinTest {
    private val trampoline = compact(read("$SDK_DIR/BaichuanAuthActivity.kt"))
    private val port = compact(read("$SDK_DIR/AlibcSdkPort.kt"))

    @Test
    fun s07_everyFocusChangeGoesToTheTimeline() {
        assertEquals(FOCUS, block(trampoline, "overridefunonWindowFocusChanged(hasFocus:Boolean){"))
    }

    @Test
    fun s08_theOverlayIsShownOnlyWhenPermittedAndAThrowEndsTheTrampoline() {
        assertEquals(SHOW_OVERLAY, block(trampoline, "privatefunshowOverlay(pending:AuthOverlayRequest){"))
    }

    @Test
    fun s09_aRevokedOverlayIsReportedOnceThenTheTrampolineEnds() {
        assertEquals(
            "先报许可作废，当场报「浮层已消失」、摘看门狗，再结束",
            "pending.onNotPermitted()taken?.overlayGone()taken?.release()finish()",
            block(trampoline, "privatefunrevoked(pending:AuthOverlayRequest){"),
        )
    }

    @Test
    fun s10_theWatchdogOnlyFollowsTheTimeline() {
        assertEquals(WATCHDOG, block(trampoline, "privatefunonWatchdog(){"))
    }

    @Test
    fun s11_stoppingBeforeTheOverlayRevokesButAConfigurationChangeDoesNot() {
        assertEquals(STOP, block(trampoline, "overridefunonStop(){"))
    }

    @Test
    fun s12_theTrampolineOverridesNothingElse() {
        assertEquals(
            listOf("onCreate", "onWindowFocusChanged", "onPause", "onStop", "onDestroy"),
            Regex("""overridefun(\w+)\(""").findAll(trampoline).map { it.groupValues[1] }.toList(),
        )
    }

    /** logout 失败分支的去向（D10-3946 点名）：onFailure 只记诊断、交回 false。适配层据此不拉起、下一次仍先 logout（SdkBaichuanAdapterFixR3Test r32_01）。 */
    @Test
    fun p01_aFailedLogoutIsHandedBackAsAFailure() {
        val logout = block(port, LOGOUT_HEAD)
        assertEquals(
            "onFailure 的整段",
            "diagnostics(\"logoutfailurecode=\$code\")done(false)",
            block(logout, "overridefunonFailure(code:Int,msg:String?,){"),
        )
    }

    @Test
    fun p02_theWholeLogoutBinding() {
        assertEquals(LOGOUT, block(port, LOGOUT_HEAD))
    }

    @Test
    fun p03_theSdkCallbackAlwaysEndsTheTrampolineBeforeItIsHandedBack() {
        assertEquals(CALLBACK, block(port, CALLBACK_HEAD))
        assertTrue(
            "切到主线程收掉中转页",
            port.contains("privatefunActivity.finishOnMain()=runOnUiThread{if(!isFinishing)finish()}"),
        )
    }

    @Test
    fun p04_showAuthReportsANonActivityAndWiresTheWholeRequest() {
        assertEquals(SHOW_AUTH, block(port, "overridefunshowAuth(activity:Any,appKey:String,permitted:()->Boolean,$CALLBACK_PARAMS){"))
    }

    @Test
    fun p05_theOverloadWithoutAPermitOnlyForwards() {
        val forward = "=showAuth(activity,appKey,permitted={true},onSuccess=onSuccess,onError=onError)"
        assertTrue(port.contains("overridefunshowAuth(activity:Any,appKey:String,$CALLBACK_PARAMS)$forward" + "overridefunshowAuth("))
        assertEquals("只有这两个", 2, Regex("""overridefunshowAuth\(""").findAll(port).count())
    }

    /** [code] 里 [head]（以左花括号结尾，恰好一处）到与它配对的右花括号之间的内容。 */
    private fun block(
        code: String,
        head: String,
    ): String {
        assertEquals("$head 恰好一处", 1, code.windowed(head.length).count { it == head })
        val start = code.indexOf(head) + head.length
        var depth = 1
        var i = start
        while (depth > 0) {
            if (code[i] == '{') depth++
            if (code[i] == '}') depth--
            i++
        }
        return code.substring(start, i - 1)
    }

    private fun read(path: String): String =
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).canonicalFile) { it.parentFile }
            .first { File(it, "contract.lock").isFile }
            .let { File(it, path).readText() }

    /** 去掉块注释、行注释与全部空白。 */
    private fun compact(text: String) =
        text
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""(?m)^\s*//[^\n]*"""), "")
            .replace(Regex("""\s//[^\n]*"""), "")
            .replace(Regex("""\s+"""), "")

    private companion object {
        const val SDK_DIR = "app/src/baichuanSdk/kotlin/com/couli/app/trade/baichuan"
        const val FOCUS =
            "super.onWindowFocusChanged(hasFocus)valpending=request?:returnwhen(timeline.onFocus(hasFocus)){" +
                "AuthOverlayTimeline.Step.SHOW->showOverlay(pending)AuthOverlayTimeline.Step.FINISH->finish()else->Unit}"
        const val SHOW_OVERLAY =
            "if(timeline.beforeShow(pending.permitted())==AuthOverlayTimeline.Step.REVOKED)returnrevoked(pending)" +
                "runCatching{pending.show(this)}.onFailure{error->timeline.onShowFailed()pending.onShowFailed(error)finish()}"
        const val WATCHDOG =
            "valpending=request?:returnif(timeline.onWatchdog()==AuthOverlayTimeline.Step.GIVE_UP){pending.onNotLaunched()finish()}"
        const val STOP =
            "super.onStop()valpending=request?:return" +
                "if(!isChangingConfigurations&&timeline.onStop()==AuthOverlayTimeline.Step.REVOKED)revoked(pending)"
        const val LOGOUT_HEAD = "overridefunlogout(onDone:(succeeded:Boolean)->Unit){"
        const val LOGOUT =
            "valdone=onDoneAlibcLogin.getInstance().logout(object:AlibcLoginCallback{" +
                "overridefunonSuccess(first:String?,second:String?,)=done(true)" +
                "overridefunonFailure(code:Int,msg:String?,){diagnostics(\"logoutfailurecode=\$code\")done(false)}},)"
        const val CALLBACK_HEAD =
            "privatefunauthCallback(trampoline:Activity,succeeded:(token:String,expire:String?)->Unit," +
                "failed:(code:Int,msg:String?)->Unit,):AuthCallback=object:AuthCallback{"
        const val CALLBACK =
            "overridefunonSuccess(accessToken:String?,expireTime:String?,){trampoline.finishOnMain()" +
                "if(accessToken.isNullOrEmpty())failed(CODE_EMPTY_TOKEN,null)elsesucceeded(accessToken,expireTime)}" +
                "overridefunonError(code:String?,msg:String?,){trampoline.finishOnMain()valnumeric=code?.trim()?.toIntOrNull()" +
                "if(numeric==null)diagnostics(\"authonErrorraw_code=\${safeCode(code)}\")failed(numeric?:CODE_NOT_NUMERIC,msg)}"
        const val CALLBACK_PARAMS = "onSuccess:(token:String,expire:String?)->Unit,onError:(code:Int,msg:String?)->Unit,"
        const val SHOW_AUTH =
            "valhost=activityas?Activityif(host==null){diagnostics(\"authnotanactivity:notlaunched\")" +
                "onError(BaichuanSdkPort.CODE_NOT_LAUNCHED,null)return}BaichuanAuthActivity.launch(host,AuthOverlayRequest(" +
                "show={trampoline->showDialog(trampoline,appKey,authCallback(trampoline,onSuccess,onError))},permitted=permitted," +
                "onShowFailed={error->diagnostics(\"authoverlaythrew=\${error.javaClass.simpleName}\")onError(CODE_OVERLAY_FAILED,null)}," +
                "onNotPermitted={diagnostics(\"authoverlaynotshown:permitrevoked\")onError(BaichuanSdkPort.CODE_NOT_PERMITTED,null)}," +
                "onNotLaunched={diagnostics(\"authoverlaywatchdog:notshown,notlaunched\")" +
                "onError(BaichuanSdkPort.CODE_NOT_LAUNCHED,null)},onGone=onOverlayGone,),)"
    }
}
