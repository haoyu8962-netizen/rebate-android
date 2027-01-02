@file:Suppress("MagicNumber")

package com.couli.app.trade

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.trade.AuthManageVisualHost.Companion.AUTHORIZED_KEY
import com.couli.app.trade.AuthManageVisualHost.Companion.BIND
import com.couli.app.trade.AuthManageVisualHost.Companion.BLOCKED_KEY
import com.couli.app.trade.AuthManageVisualHost.Companion.GRANT
import com.couli.app.trade.AuthManageVisualHost.Companion.LIST
import com.couli.app.trade.AuthManageVisualHost.Companion.LOADING_KEY
import com.couli.app.trade.AuthManageVisualHost.Companion.RETRY_KEY
import com.couli.core.designsystem.ErrorStateFocus
import com.couli.core.designsystem.SKELETON_DELAY_MILLIS
import com.couli.core.network.ApiResult
import com.couli.feature.trade.AuthManageTags
import com.couli.feature.trade.AuthStepResult
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 授权管理页的用途说明、加载 / 失败 / 断网、授权回来的焦点与播报（页面规格 app-auth-manage §1、§2、§6；08 BR-TEXT-14 表 C 通用状态）。
 * 正式路由页面 + 真 AppTrade，只看屏幕上的字、焦点、播报与发出的请求。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions")
class AuthManageStatesTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { AuthManageVisualHost(rule) }

    @After fun tearDown() = host.close()

    // ---------------------------------------------------------------- 用途说明

    @Test fun purposeIsShownOnlyOnRowsThatCanBeAuthorized() {
        assertEquals("授权后，才能识别你在淘宝下的订单并计算返利", host.purpose("taobao"))
        mapOf(
            "both_unbound" to listOf("taobao", "pdd"),
            "normal" to listOf("pdd"),
            "all_active" to emptyList(),
            "both_blocked" to emptyList(),
        ).forEach { (bindings, shown) ->
            host.launch(bindings)
            listOf("taobao", "pdd").forEach { p ->
                assertEquals("$bindings：$p 的用途说明", if (p in shown) 1 else 0, host.countInRow(p, host.purpose(p)))
            }
            host.pop()
        }
    }

    /** 授权成功：用途说明跟着【去授权】一起消失；结果没到之前还在。 */
    @Test fun purposeStaysWhileConfirmingAndLeavesWithTheButton() {
        startBinding()
        assertEquals("等结果：说明还在", 1, host.countInRow("taobao", host.purpose("taobao")))
        host.nextList("all_active")
        host.complete(BIND, AuthManageVisualFixtures.bound())
        assertEquals("已授权：说明消失", 0, host.countInRow("taobao", host.purpose("taobao")))
    }

    // ---------------------------------------------------------------- 加载、失败、断网

    @Test fun loadingIsASkeletonNamedForScreenReaders() {
        rule.mainClock.autoAdvance = false
        host.launch(bindings = null, wait = false)
        assertEquals("刚进来不闪骨架", 0, skeletons())
        host.advance(SKELETON_DELAY_MILLIS + 100)
        assertEquals("读屏读「加载中」", 1, skeletons())
        assertFalse("加载中没有行", host.has(host.row("taobao")))
    }

    private fun skeletons(): Int =
        rule.onAllNodes(hasContentDescription(host.text(LOADING_KEY)), useUnmergedTree = true).fetchSemanticsNodes().size

    @Test fun aDisconnectedListSaysTheNetworkIsUnavailableAndRetryReadsAgain() {
        host.launchListError(transport("disconnect"))
        assertError("net.unavailable", "net.unavailable.desc")
        host.nextList("normal")
        host.tap(AuthManageTags.RETRY)
        host.settle("重试后显示列表") { host.has(host.row("taobao")) }
        assertEquals("【重试】只读一次", 2, host.api.count(LIST))
        assertEquals("断网提示消失", 0, host.countText(host.text("net.unavailable")))
    }

    @Test fun aTimedOutListSaysTheNetworkIsUnstable() {
        host.launchListError(transport("timeout"))
        assertError("state.load_failed.title", "state.timeout")
    }

    @Test fun aListWithoutAnErrorCodeUsesTheGeneralSentence() {
        host.launchListError(transport("http5xx"))
        assertError("state.load_failed.title", "state.load_failed.desc")
    }

    @Test fun aRateLimitedListKeepsTheTitleAndDisablesRetry() {
        host.launchListError(AuthManageVisualFixtures.failure("c42901"))
        assertError("state.load_failed.title", "error.42901")
        val retry = host.node(AuthManageTags.RETRY).fetchSemanticsNode()
        assertNotNull("【重试】置灰", retry.config.getOrNull(SemanticsProperties.Disabled))
    }

    private fun transport(kind: String): ApiResult = ApiResult.TransportFailure(kind, null, null, false)

    private fun assertError(
        title: String,
        message: String,
    ) {
        assertEquals("标题 $title", 1, host.countText(host.text(title)))
        assertEquals("说明 $message", 1, host.countText(host.text(message)))
        assertEquals("【重试】", 1, host.countText(host.text(RETRY_KEY)))
        assertEquals("读不到列表不当成未授权", 0, host.countText(host.text(AuthManageVisualHost.UNAUTHORIZED_KEY)))
    }

    // ---------------------------------------------------------------- 焦点与播报

    @Test fun cancellingReturnsTheFocusToTheSameButtonWithoutAnyMessage() {
        host.api.sticky[GRANT] = AuthManageVisualFixtures.grant("taobao_web_code")
        host.ports.step = AuthStepResult.Cancelled
        host.launch("both_unbound")
        host.spoken.clear()
        host.tap(host.grantTag("taobao"))
        host.advance(ErrorStateFocus.MAX_MILLIS)
        assertTrue("取消：焦点回到淘宝的【去授权】", focusedIn(host.grantTag("taobao")))
        assertEquals("取消：不提示、不播报", emptyList<String>(), host.spoken.filterNot { it.isBlank() })
    }

    @Test fun aFailureIsToldFirstAndThenTheFocusReturnsToTheButton() {
        startBinding()
        host.toastAfter(host.text("error.30151.auth_manage")) { host.complete(BIND, AuthManageVisualFixtures.failure("c30151")) }
        host.advance(100)
        assertFalse("提示还没读完，先不挪焦点", focusedIn(host.grantTag("taobao")))
        host.advance(ErrorStateFocus.MAX_MILLIS)
        assertTrue("绑不上：焦点回到淘宝的【去授权】", focusedIn(host.grantTag("taobao")))
    }

    @Test fun aSuccessIsReadOnceAndTheFocusStaysOnTheRow() {
        startBinding()
        host.spoken.clear()
        host.nextList("all_active")
        host.complete(BIND, AuthManageVisualFixtures.bound())
        host.advance(ErrorStateFocus.MAX_MILLIS)
        val result = ErrorStateFocus.announcement(host.name("taobao"), host.text(AUTHORIZED_KEY))
        assertEquals("读出「$result」一次：${host.spoken}", 1, host.spoken.count { it == result })
        assertTrue("焦点停在淘宝这一行的状态上", focusedIn(host.row("taobao")))
        assertFalse("不跳到拼多多", focusedIn(host.row("pdd")))
    }

    @Test fun theFocusIsLeftAloneWhenTheUserHasMovedOn() {
        startBinding()
        // 外接键盘：返回键也能拿焦点
        host.useKeyboard()
        host.back().performSemanticsAction(SemanticsActions.RequestFocus)
        host.idle()
        val moved = focusedIn(host.row("taobao"))
        host.complete(BIND, AuthManageVisualFixtures.failure("c30151"))
        host.advance(ErrorStateFocus.MAX_MILLIS)
        assertFalse("前提：焦点已经离开淘宝行", moved)
        assertFalse("不把焦点拉回来", focusedIn(host.row("taobao")))
    }

    /** 淘宝正在授权时点了拼多多：没有开始第二次授权，焦点也不挪过去；淘宝取消后回到淘宝的【去授权】。 */
    @Test fun aTapThatStartsNothingDoesNotTakeTheFocusAway() {
        host.api.sticky[GRANT] = AuthManageVisualFixtures.grant("taobao_web_code")
        val step = CompletableDeferred<AuthStepResult>()
        host.ports.hold = step
        host.launch("both_unbound")
        host.tap(host.grantTag("taobao"))
        assertTrue("前提：焦点在淘宝这一行", focusedIn(host.row("taobao")))
        host.tap(host.grantTag("pdd"))
        assertEquals("没有第二次授权", 1, host.api.count(GRANT))
        assertTrue("焦点还在淘宝这一行", focusedIn(host.row("taobao")))
        assertFalse("焦点不在拼多多", focusedIn(host.row("pdd")))
        rule.runOnUiThread { step.complete(AuthStepResult.Cancelled) }
        host.idle()
        host.advance(ErrorStateFocus.MAX_MILLIS)
        assertTrue("取消：焦点回到淘宝的【去授权】", focusedIn(host.grantTag("taobao")))
    }

    @Test fun aStoppedAccountIsReadWithItsReason() {
        startBinding()
        host.spoken.clear()
        host.complete(BIND, AuthManageVisualFixtures.failure("c30153"))
        host.advance(ErrorStateFocus.MAX_MILLIS)
        assertEquals("读出停用说明一次", 1, host.spoken.count { it == host.text(BLOCKED_KEY) })
        assertEquals("停用行没有用途说明", 0, host.countInRow("taobao", host.purpose("taobao")))
    }

    /** 页面重新打开时还在确认：不抢焦点。 */
    @Test fun reopeningWhileConfirmingDoesNotTakeTheFocus() {
        startBinding()
        host.pop()
        host.launch("both_unbound")
        host.complete(BIND, AuthManageVisualFixtures.failure("c30151"))
        host.advance(ErrorStateFocus.MAX_MILLIS)
        assertFalse("这一页没点过【去授权】：焦点不动", focusedIn(host.row("taobao")))
    }

    // ---------------------------------------------------------------- 一个平台在确认，另一个先不能发起

    @Test fun theOtherPlatformWaitsUntilTheResultArrives() {
        startBinding()
        assertFalse("淘宝在确认：拼多多【去授权】置灰", enabled("pdd"))
        host.tap(host.grantTag("pdd"))
        assertEquals("点不出第二次授权", 1, host.api.count(GRANT))
        host.complete(BIND, AuthManageVisualFixtures.failure("c30151"))
        assertTrue("结果到了就恢复", enabled("pdd"))
    }

    private fun enabled(platform: String): Boolean =
        host
            .node(host.grantTag(platform))
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.Disabled) == null

    private fun focusedIn(tag: String): Boolean =
        rule
            .onAllNodes(isFocused() and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag))), true)
            .fetchSemanticsNodes()
            .any { it.config.getOrNull(SemanticsProperties.Focused) == true }

    private fun startBinding() {
        host.api.sticky[GRANT] = AuthManageVisualFixtures.grant("taobao_web_code")
        host.launch("both_unbound")
        host.tap(host.grantTag("taobao"))
        assertEquals("前提：绑定已提交", 1, host.api.count(BIND))
    }
}
