@file:Suppress("MagicNumber")

package com.couli.app.trade

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.trade.AuthManageVisualHost.Companion.AUTHORIZED_KEY
import com.couli.app.trade.AuthManageVisualHost.Companion.BIND
import com.couli.app.trade.AuthManageVisualHost.Companion.GRANT
import com.couli.app.trade.AuthManageVisualHost.Companion.LIST
import com.couli.app.trade.AuthManageVisualHost.Companion.OPEN
import com.couli.app.trade.AuthManageVisualHost.Companion.UNAUTHORIZED_KEY
import com.couli.core.designsystem.ErrorStateFocus
import com.couli.core.network.ApiResult
import com.couli.core.network.SessionIdentity
import com.couli.core.router.SessionState
import com.couli.feature.trade.AuthCredential
import com.couli.feature.trade.AuthManageTags
import com.couli.feature.trade.AuthStepResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 授权管理页「正在确认授权结果」（08 BR-ID-17 细则「授权结果只以服务端响应为准」、BR-TEXT-14 表 C auth.confirming；页面规格 app-auth-manage
 * §1「授权回来」、§2「授权回来的结果」）。正式路由页面 + 真 AppTrade，只看屏幕上的字、按钮、播报与发出的请求：
 * - 凭证交上去、结果没回来：【去授权】的位置是这一句，状态字仍是「未授权」；拼多多回来查询期间同样；
 * - 按平台记在全局：离开再进来仍在确认，发不出第二次授权或绑定；
 * - 结果到了只动当时最上面的那一页；人不在本页不出提示；换了账号、退出后重新登录，旧的确认与结果都不算数；
 * - 没拿到 active 就不是已授权；42901 按 Retry-After 停发。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions", "LargeClass")
class AuthManageConfirmingTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { AuthManageVisualHost(rule) }
    private val confirming get() = host.text(CONFIRMING_KEY)

    /** 另一页的作用域（同 ViewModel）。 */
    private val others = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After fun tearDown() {
        others.cancel()
        host.close()
    }

    // ---------------------------------------------------------------- 量具

    private fun confirmingIn(platform: String): Int = host.countInRow(platform, confirming)

    private fun assertConfirming(
        platform: String,
        what: String,
    ) {
        assertEquals("$what：$platform 显示「正在确认授权结果」", 1, confirmingIn(platform))
        assertFalse("$what：$platform 不露出【去授权】", host.has(host.grantTag(platform)))
        assertEquals("$what：$platform 状态字仍是「未授权」", 1, host.countInRow(platform, host.text(UNAUTHORIZED_KEY)))
        assertEquals("$what：$platform 不显示「已授权」", 0, host.countInRow(platform, host.text(AUTHORIZED_KEY)))
    }

    private fun assertCanAuthorize(
        platform: String,
        what: String,
    ) {
        assertEquals("$what：$platform 不再显示确认中", 0, confirmingIn(platform))
        assertEquals("$what：$platform 是「未授权」", 1, host.countInRow(platform, host.text(UNAUTHORIZED_KEY)))
        assertEquals("$what：$platform 不显示「已授权」", 0, host.countInRow(platform, host.text(AUTHORIZED_KEY)))
        assertTrue("$what：$platform 有【去授权】", host.has(host.grantTag(platform)))
        assertTrue("$what：$platform【去授权】可点", enabled(platform))
    }

    private fun assertAuthorized(
        platform: String,
        what: String,
    ) {
        assertEquals("$what：$platform 显示「已授权」", 1, host.countInRow(platform, host.text(AUTHORIZED_KEY)))
        assertEquals("$what：$platform 确认中消失", 0, confirmingIn(platform))
        assertFalse("$what：$platform 没有【去授权】", host.has(host.grantTag(platform)))
    }

    private fun enabled(platform: String): Boolean =
        host
            .node(host.grantTag(platform))
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.Disabled) == null

    private fun assertSent(
        grants: Int,
        binds: Int,
        what: String,
    ) {
        assertEquals("$what：取授权地址次数", grants, host.api.count(GRANT))
        assertEquals("$what：提交绑定次数", binds, host.api.count(BIND))
        assertEquals("$what：不重放购买", 0, host.api.count(OPEN))
    }

    private fun assertSilent(
        message: String,
        what: String,
    ) {
        assertEquals("$what：不播报「$message」", 0, host.spoken.count { it.contains(message) })
        assertEquals("$what：屏幕上没有「$message」", 0, host.countText(message, substring = true))
    }

    /** 进页、点淘宝【去授权】、授权页带凭证回来：绑定已提交、还没有结果。 */
    private fun startTaobaoBinding() {
        host.api.sticky[GRANT] = AuthManageVisualFixtures.grant("taobao_web_code")
        host.launch("both_unbound")
        host.tap(host.grantTag("taobao"))
        assertSent(grants = 1, binds = 1, what = "前提：绑定已提交")
    }

    /** 离开本页再进来：仍在确认。 */
    private fun leaveAndComeBackWhileConfirming() {
        host.pop()
        host.launch("both_unbound")
        assertConfirming("taobao", "离开再进来")
    }

    private fun complete(
        sent: AuthManageVisualApi.Sent,
        result: ApiResult,
    ) {
        rule.runOnUiThread { sent.result.complete(result) }
        host.idle()
    }

    private fun bind(index: Int): AuthManageVisualApi.Sent = host.api.calls.filter { it.call.operationId == BIND }[index]

    private fun bindAnswer(vararg fields: Pair<String, JsonElement>): ApiResult =
        ApiResult.Success(JsonObject(fields.toMap()), "amv-ok", null)

    private fun member(
        account: String?,
        epoch: Long,
    ) = SessionIdentity(known = true, account = account, loginEpoch = epoch, partition = null)

    /** 出现一次 [message] 的轻提示，随后交还自动时钟。 */
    private fun assertToldOnce(
        message: String,
        trigger: () -> Unit,
    ) {
        host.toastAfter(message, trigger = trigger)
        host.advance(500)
        assertEquals("「$message」只说一次", 1, host.spoken.count { it == message })
        rule.mainClock.autoAdvance = true
        host.idle()
    }

    /** [trigger] 之后播报 [message] 恰好一次，随后交还自动时钟。 */
    private fun assertSaidOnceAfter(
        message: String,
        trigger: () -> Unit,
    ) {
        host.spoken.clear()
        rule.mainClock.autoAdvance = false
        trigger()
        host.advance(500)
        assertEquals("「$message」说一次：${host.spoken}", 1, host.spoken.count { it == message })
        assertEquals("屏幕上有「$message」", 1, host.countText(message))
        rule.mainClock.autoAdvance = true
        host.idle()
    }

    // ---------------------------------------------------------------- 本页：凭证交上去之后

    @Test fun c01_theSentenceTakesTheButtonsPlaceOnlyAfterTheCredentialIsSubmitted() {
        host.api.sticky[GRANT] = AuthManageVisualFixtures.grant("taobao_web_code")
        val step = CompletableDeferred<AuthStepResult>()
        host.ports.hold = step
        host.launch("both_unbound")
        host.tap(host.grantTag("taobao"))
        assertEquals("还在授权页、凭证没交：不说在确认", 0, host.countText(confirming))
        rule.runOnUiThread { step.complete(AuthStepResult.Credential(AuthCredential.WebCode("fixture-code"))) }
        host.idle()
        assertSent(grants = 1, binds = 1, what = "凭证交上去")
        assertConfirming("taobao", "凭证交上去、没有结果")
        assertEquals("只有发起的那个平台在确认", 0, confirmingIn("pdd"))
        val taobao = host.name("taobao")
        val read = host.readOrder().map { host.spokenOf(it).joinToString("，") } + host.spoken
        assertTrue("读屏读得到平台名和确认进度：$read", read.any { it.contains(taobao) && it.contains(confirming) })
    }

    @Test fun c02_anActiveAnswerTurnsIntoAuthorized() {
        startTaobaoBinding()
        assertConfirming("taobao", "等结果")
        host.nextList("all_active")
        host.complete(BIND, AuthManageVisualFixtures.bound())
        host.settle("刷新成已授权") { host.countInRow("taobao", host.text(AUTHORIZED_KEY)) == 1 }
        assertAuthorized("taobao", "服务端确认后")
        assertSent(grants = 1, binds = 1, what = "成功")
    }

    /** 连接中断、超时：没有结果，不当成已授权；再点重新取授权信息，用新的幂等键。 */
    @Test fun c03_noAnswerIsNotAuthorizedAndCanBeStartedAgain() {
        startTaobaoBinding()
        assertConfirming("taobao", "等结果")
        assertToldOnce(host.text("state.timeout")) { host.complete(BIND, AuthManageVisualFixtures.offline()) }
        assertCanAuthorize("taobao", "没有结果")
        host.tap(host.grantTag("taobao"))
        assertSent(grants = 2, binds = 2, what = "再点一次")
        val keys = host.api.of(BIND).map { it.idempotencyKey }
        assertNotEquals("新的绑定尝试用新键", keys[0], keys[1])
        assertConfirming("taobao", "第二次等结果")
    }

    /** 绑定接口回了成功外壳，但没说 active（缺字段、空数据、别的取值）：都不是已授权。 */
    @Test fun c04_anAnswerWithoutActiveIsNotAuthorized() {
        val answers =
            listOf(
                "缺 status" to bindAnswer("platform" to JsonPrimitive("taobao")),
                "status 为 null" to bindAnswer("status" to JsonNull),
                "没有 data" to ApiResult.Success(null, "amv-ok", null),
                "pending_auth" to bindAnswer("status" to JsonPrimitive("pending_auth")),
                "不认识的取值" to bindAnswer("status" to JsonPrimitive("some_new_status")),
            )
        host.api.sticky[GRANT] = AuthManageVisualFixtures.grant("taobao_web_code")
        for ((what, answer) in answers) {
            host.launch("both_unbound")
            host.tap(host.grantTag("taobao"))
            assertConfirming("taobao", "$what：等结果")
            host.complete(BIND, answer)
            assertCanAuthorize("taobao", what)
            host.pop()
        }
    }

    /** 30104：这张凭证的结果已到，重新授权期间不说在确认；新凭证交上去才再确认。 */
    @Test fun c05_anExpiredCredentialStopsConfirmingUntilTheNextCredential() {
        startTaobaoBinding()
        assertConfirming("taobao", "第一张凭证")
        val second = CompletableDeferred<AuthStepResult>()
        host.ports.hold = second
        host.complete(BIND, AuthManageVisualFixtures.failure("c30104_once"))
        assertEquals("前提：重新拉起授权页", 2, host.ports.webGrants.size)
        assertEquals("重新授权期间不说在确认", 0, host.countText(confirming))
        rule.runOnUiThread { second.complete(AuthStepResult.Credential(AuthCredential.WebCode("fixture-code-2"))) }
        host.idle()
        assertSent(grants = 2, binds = 2, what = "第二张凭证")
        assertConfirming("taobao", "第二张凭证")
    }

    // ---------------------------------------------------------------- 离开再进来

    @Test fun c06_leavingAndComingBackStillConfirmsAndThenShowsTheResult() {
        startTaobaoBinding()
        leaveAndComeBackWhileConfirming()
        assertSent(grants = 1, binds = 1, what = "离开再进来")
        assertEquals("前提：两次进页各读一次", 2, host.api.count(LIST))
        host.nextList("all_active")
        host.complete(BIND, AuthManageVisualFixtures.bound())
        assertAuthorized("taobao", "结果到了")
        assertEquals("只刷新眼前这一页一次", 3, host.api.count(LIST))
        assertSent(grants = 1, binds = 1, what = "结果到了")
    }

    @Test fun c07_aRefusalArrivingAfterComingBackIsToldOnThePageInFront() {
        startTaobaoBinding()
        leaveAndComeBackWhileConfirming()
        assertToldOnce(UNBINDABLE) { host.complete(BIND, AuthManageVisualFixtures.failure("c30151")) }
        assertCanAuthorize("taobao", "绑不上")
        host.tap(host.grantTag("taobao"))
        assertSent(grants = 2, binds = 2, what = "可以再发起")
    }

    @Test fun c08_aSuccessWhileNobodyIsOnThePageIsSilentAndVisibleNextTime() {
        startTaobaoBinding()
        leaveAndComeBackWhileConfirming()
        host.pop()
        val lists = host.api.count(LIST)
        host.spoken.clear()
        complete(bind(0), AuthManageVisualFixtures.bound())
        assertEquals("没有页面：不刷新", lists, host.api.count(LIST))
        assertEquals("没有页面：不播报", emptyList<String>(), host.spoken.filterNot { it.isBlank() })
        host.launch("all_active")
        assertAuthorized("taobao", "再进来")
    }

    @Test fun c09_aFailureWhileNobodyIsOnThePageIsSilentAndReleasesTheButton() {
        startTaobaoBinding()
        leaveAndComeBackWhileConfirming()
        host.pop()
        host.spoken.clear()
        complete(bind(0), AuthManageVisualFixtures.failure("c30151"))
        host.launch("both_unbound")
        assertCanAuthorize("taobao", "再进来")
        assertSilent(UNBINDABLE, "再进来")
        assertSent(grants = 1, binds = 1, what = "再进来不自动发起")
    }

    /** 别的页盖在上面时结果到了：不出提示；回来显示结果后的样子。 */
    @Test fun c10_aFailureWhileThePageIsCoveredIsSilent() {
        startTaobaoBinding()
        assertConfirming("taobao", "被盖住之前")
        host.stop()
        host.complete(BIND, AuthManageVisualFixtures.failure("c30151"))
        host.start()
        assertSilent(UNBINDABLE, "被盖住期间到的结果")
        assertCanAuthorize("taobao", "回来")
        assertSent(grants = 1, binds = 1, what = "回来不自动发起")
    }

    // ---------------------------------------------------------------- 换账号、重新登录

    @Test fun c11_anotherAccountSeesNeitherTheOldConfirmationNorItsResult() {
        host.identity = member(MEMBER_A, 1)
        startTaobaoBinding()
        leaveAndComeBackWhileConfirming()
        host.pop()
        host.identity = member(MEMBER_B, 2)
        host.launch("both_unbound")
        assertCanAuthorize("taobao", "换了账号")
        assertOldResultIgnored(AuthManageVisualFixtures.bound())
    }

    @Test fun c12_theSamePersonAfterLoggingInAgainStartsClean() {
        host.identity = member(MEMBER_A, 1)
        startTaobaoBinding()
        leaveAndComeBackWhileConfirming()
        host.pop()
        logOutAndInAgain()
        host.launch("both_unbound")
        assertCanAuthorize("taobao", "同一个人重新登录")
        assertOldResultIgnored(AuthManageVisualFixtures.failure("c30151"))
    }

    private fun logOutAndInAgain() {
        rule.runOnUiThread {
            host.identity = member(null, 2)
            host.routing.session.value = SessionState.GUEST
        }
        host.idle()
        rule.runOnUiThread {
            host.identity = member(MEMBER_A, 3)
            host.routing.session.value = SessionState.PHONE_BOUND
        }
        host.idle()
    }

    /** 旧的那次结果迟到：不刷新、不提示、不改眼前这一页。 */
    private fun assertOldResultIgnored(result: ApiResult) {
        val lists = host.api.count(LIST)
        host.spoken.clear()
        complete(bind(0), result)
        assertEquals("旧结果不触发刷新", lists, host.api.count(LIST))
        assertSilent(UNBINDABLE, "旧结果")
        assertCanAuthorize("taobao", "旧结果到了之后")
        assertSent(grants = 1, binds = 1, what = "旧结果到了之后")
    }

    /** 新登录的人自己也在等结果时，上一次登录留下的结果不能把它结束掉。 */
    @Test fun c13_anOldResultDoesNotEndTheNewConfirmation() {
        host.identity = member(MEMBER_A, 1)
        startTaobaoBinding()
        assertConfirming("taobao", "第一次登录")
        host.pop()
        logOutAndInAgain()
        host.launch("both_unbound")
        host.tap(host.grantTag("taobao"))
        assertSent(grants = 2, binds = 2, what = "重新登录后自己发起")
        assertConfirming("taobao", "重新登录后自己的")
        complete(bind(0), AuthManageVisualFixtures.failure("c30151"))
        assertConfirming("taobao", "旧结果到了")
        assertSilent(UNBINDABLE, "旧结果")
        host.nextList("all_active")
        complete(bind(1), AuthManageVisualFixtures.bound())
        assertAuthorized("taobao", "自己的结果到了")
    }

    // ---------------------------------------------------------------- 42901

    @Test fun c14_aRateLimitedBindingStopsEverythingUntilRetryAfterEnds() {
        startTaobaoBinding()
        leaveAndComeBackWhileConfirming()
        val limited = AuthManageVisualFixtures.failure("c42901", retryAfterMillis = 3_000L)
        assertToldOnce(host.text("error.42901")) { host.complete(BIND, limited) }
        assertEquals("不再显示确认中", 0, host.countText(confirming))
        assertFalse("【去授权】置灰", enabled("taobao"))
        val sent = host.api.calls.size
        host.tap(host.grantTag("taobao"))
        host.stop()
        host.start()
        assertEquals("禁用期间什么都不发", sent, host.api.calls.size)
        host.waitRetryAfter("【去授权】") { enabled("taobao") }
        assertEquals("到期也不自动重发", sent, host.api.calls.size)
        host.tap(host.grantTag("taobao"))
        assertSent(grants = 2, binds = 2, what = "到期后用户再点")
    }

    @Test fun c15_theRateLimitStillHoldsWhenThePageIsOpenedAgain() {
        startTaobaoBinding()
        leaveAndComeBackWhileConfirming()
        host.pop()
        complete(bind(0), AuthManageVisualFixtures.failure("c42901", retryAfterMillis = 60_000L))
        val sent = host.api.calls.size
        host.launch("both_unbound", wait = false)
        assertEquals("说明原因", 1, host.countText(host.text("error.42901")))
        assertEquals("不再显示确认中", 0, host.countText(confirming))
        for (platform in listOf("taobao", "pdd")) assertFalse("$platform 没有这一行", host.has(host.row(platform)))
        host.tap(AuthManageTags.RETRY)
        assertEquals("Retry-After 没到：列表也不查", sent, host.api.calls.size)
    }

    // ---------------------------------------------------------------- 拼多多：回来查询期间

    /** 进页、点拼多多【去授权】、外跳、回到凑狸：查询已发出、还没有结果。返回点击前的旧回调。 */
    private fun comeBackFromPdd(): () -> Boolean {
        host.api.sticky[GRANT] = AuthManageVisualFixtures.grant("pdd_jump")
        host.launch("both_unbound")
        val oldTap = host.clickAction(host.node(host.grantTag("pdd")))
        host.tap(host.grantTag("pdd"))
        assertEquals("前提：外跳一次", 1, host.ports.browser.size)
        host.stop()
        host.api.sticky.remove(LIST)
        host.start()
        assertEquals("前提：回来查询一次", 2, host.api.count(LIST))
        return oldTap
    }

    @Test fun c16_pddConfirmsWhileTheStatusIsBeingQueriedAndCannotStartASecondOne() {
        val oldTap = comeBackFromPdd()
        assertConfirming("pdd", "查询中")
        assertEquals("淘宝不受影响", 0, confirmingIn("taobao"))
        rule.runOnUiThread { oldTap() }
        host.idle()
        assertSent(grants = 1, binds = 0, what = "查询中再点")
        assertEquals("不再外跳", 1, host.ports.browser.size)
        host.complete(LIST, AuthManageVisualFixtures.list("all_active"))
        assertAuthorized("pdd", "查到已授权")
    }

    @Test fun c17_pddStillUnboundGivesTheButtonBack() {
        comeBackFromPdd()
        assertConfirming("pdd", "查询中")
        host.complete(LIST, AuthManageVisualFixtures.list("both_unbound"))
        assertCanAuthorize("pdd", "查到仍未授权")
    }

    @Test fun c18_aFailedPddQueryIsNotAuthorizedAndDoesNotStickForever() {
        comeBackFromPdd()
        assertConfirming("pdd", "查询中")
        host.complete(LIST, AuthManageVisualFixtures.offline())
        assertEquals("查不到：不再显示确认中", 0, host.countText(confirming))
        assertEquals("查不到：不显示「已授权」", 0, host.countText(host.text(AUTHORIZED_KEY)))
        host.pop()
        host.launch("both_unbound")
        assertCanAuthorize("pdd", "再进来")
    }

    @Test fun c19_leavingDuringThePddQueryDoesNotStickForever() {
        comeBackFromPdd()
        assertConfirming("pdd", "查询中")
        val query = host.api.held(LIST)
        host.pop()
        host.launch("both_unbound")
        complete(query, AuthManageVisualFixtures.list("both_unbound"))
        assertCanAuthorize("pdd", "再进来、结果都到了")
        assertNull("没有多余的绑定", host.api.of(BIND).firstOrNull())
    }

    /** 回来查询有了结果：页面在眼前就读一次；查询期间又离开了，回来只看得到结果，不补读。 */
    @Test fun c20_thePddResultIsReadOnceWhenThePageIsInFront() {
        comeBackFromPdd()
        host.spoken.clear()
        host.complete(LIST, AuthManageVisualFixtures.list("all_active"))
        host.advance(ErrorStateFocus.MAX_MILLIS)
        assertAuthorized("pdd", "查到已授权")
        assertEquals("读一次：${host.spoken}", 1, host.spoken.count { it == pddAuthorized })
    }

    @Test fun c21_thePddResultArrivingInTheBackgroundIsNotReadLater() {
        comeBackFromPdd()
        host.stop()
        host.spoken.clear()
        host.complete(LIST, AuthManageVisualFixtures.list("all_active"))
        host.start()
        host.advance(ErrorStateFocus.MAX_MILLIS)
        assertAuthorized("pdd", "回来")
        assertEquals("不补读：${host.spoken}", 0, host.spoken.count { it.contains(pddAuthorized) })
        assertEquals("不再多查一次", 2, host.api.count(LIST))
    }

    private val pddAuthorized get() = ErrorStateFocus.announcement(host.name("pdd"), host.text(AUTHORIZED_KEY))

    // ---------------------------------------------------------------- 不能替用户再拉起授权、暂时不知道是谁

    /** 去过后台再回来才收到 30104：不替用户重新授权，说一次授权已过期，由用户再点。 */
    @Test fun c22_anExpiredCredentialAfterComingBackFromTheBackgroundIsToldOnce() {
        startTaobaoBinding()
        host.stop()
        host.start()
        assertConfirming("taobao", "回来、没有结果")
        assertSaidOnceAfter("授权已过期，请重新发起") { host.complete(BIND, AuthManageVisualFixtures.failure("c30104_once")) }
        assertSent(grants = 1, binds = 1, what = "不自动重新授权")
        assertEquals("不再拉起授权页", 1, host.ports.launches)
        assertCanAuthorize("taobao", "授权已过期")
        host.tap(host.grantTag("taobao"))
        assertSent(grants = 2, binds = 2, what = "用户再点")
    }

    /** 结果到达时读不出会话身份：不说结果，只请用户稍后再试；在那之前仍算在确认，发不出第二次。 */
    @Test fun c23_aResultWhileTheIdentityIsUnknownIsNotShown() {
        host.identity = member(MEMBER_A, 1)
        host.api.sticky[GRANT] = AuthManageVisualFixtures.grant("taobao_web_code")
        host.launch("both_unbound")
        val oldTap = host.clickAction(host.node(host.grantTag("taobao")))
        host.tap(host.grantTag("taobao"))
        host.identity = SessionIdentity.unknown(loginEpoch = 1)
        assertConfirming("taobao", "身份读不出")
        assertSaidOnceAfter(host.text("error.50001")) {
            rule.runOnUiThread { oldTap() }
            host.idle()
            assertSent(grants = 1, binds = 1, what = "确认中再点")
            assertSilent(host.text("error.50001"), "确认中再点")
            host.complete(BIND, AuthManageVisualFixtures.bound())
        }
        assertCanAuthorize("taobao", "不说结果")
        assertSent(grants = 1, binds = 1, what = "结果到了")
    }

    /** 列表到的时候读不出会话身份：不显示任何授权状态，请用户稍后再试；读得出之后【重试】能看到列表。 */
    @Test fun c26_aListWhileTheIdentityIsUnknownShowsARetryInstead() {
        host.identity = member(MEMBER_A, 1)
        host.launch(bindings = null)
        host.identity = SessionIdentity.unknown(loginEpoch = 1)
        host.complete(LIST, AuthManageVisualFixtures.list("both_unbound"))
        assertEquals("请用户稍后再试", 1, host.countText("出了点问题，请稍后再试"))
        for (platform in listOf("taobao", "pdd")) assertFalse("$platform 没有这一行", host.has(host.row(platform)))
        host.identity = member(MEMBER_A, 1)
        host.nextList("both_unbound")
        host.tap(AuthManageTags.RETRY)
        assertCanAuthorize("taobao", "重试之后")
        assertEquals("重试只查一次", 2, host.api.count(LIST))
    }

    /** 回到前台时读不出会话身份：上一个人的「已授权」马上撤下；读得出之后【重试】，只显示这个人的。 */
    @Test fun c27_comingBackWhileTheIdentityIsUnknownHidesTheLastPersonsStatus() {
        host.identity = member(MEMBER_A, 1)
        host.launch("all_active")
        assertAuthorized("taobao", "前提")
        host.stop()
        host.identity = SessionIdentity.unknown(loginEpoch = 2)
        host.start()
        assertEquals("不显示「已授权」", 0, host.countText(host.text(AUTHORIZED_KEY)))
        for (platform in listOf("taobao", "pdd")) assertFalse("$platform 没有这一行", host.has(host.row(platform)))
        assertEquals("请用户稍后再试", 1, host.countText("出了点问题，请稍后再试"))
        assertEquals("不知道是谁：不查", 1, host.api.count(LIST))
        host.identity = member(MEMBER_B, 2)
        host.nextList("both_unbound")
        host.tap(AuthManageTags.RETRY)
        assertCanAuthorize("taobao", "换成另一个人")
        assertEquals("只查一次", 2, host.api.count(LIST))
    }

    /** 绑定还没有结果、回来时读不出身份：撤下列表；读得出之后回来，仍在确认、发不出第二次。 */
    @Test fun c28_theConfirmationSurvivesAnUnknownIdentity() {
        host.identity = member(MEMBER_A, 1)
        startTaobaoBinding()
        host.stop()
        host.identity = SessionIdentity.unknown(loginEpoch = 1)
        host.start()
        assertFalse("不知道是谁：没有淘宝这一行", host.has(host.row("taobao")))
        host.stop()
        host.identity = member(MEMBER_A, 1)
        host.start()
        assertConfirming("taobao", "知道之后")
        assertFalse("拼多多也发不出", enabled("pdd"))
        assertSent(grants = 1, binds = 1, what = "知道之后")
    }

    // ---------------------------------------------------------------- 结果早于回到前台

    /** 授权页盖住凑狸 → 凭证回来、绑定提交 → 有了结果 → 页面才回到前台。 */
    private fun resultBeforeComingBack(result: ApiResult) {
        host.api.sticky[GRANT] = AuthManageVisualFixtures.grant("taobao_web_code")
        val step = CompletableDeferred<AuthStepResult>()
        host.ports.hold = step
        host.launch("both_unbound")
        host.tap(host.grantTag("taobao"))
        host.stop()
        rule.runOnUiThread { step.complete(AuthStepResult.Credential(AuthCredential.WebCode("fixture-code"))) }
        host.idle()
        assertSent(grants = 1, binds = 1, what = "前提：还没回到前台就提交了")
        host.complete(BIND, result)
    }

    @Test fun c29_aFailureThatBeatsTheReturnIsToldOnceWhenTheUserIsBack() {
        resultBeforeComingBack(AuthManageVisualFixtures.failure("c30151"))
        assertSaidOnceAfter(UNBINDABLE) { host.start() }
        assertCanAuthorize("taobao", "回来")
        host.advance(3_000)
        host.spoken.clear()
        host.stop()
        host.start()
        assertSilent(UNBINDABLE, "再离开一次回来")
        assertSent(grants = 1, binds = 1, what = "不自动重新授权")
    }

    @Test fun c30_aSuccessThatBeatsTheReturnIsReadOnceWhenTheUserIsBack() {
        resultBeforeComingBack(AuthManageVisualFixtures.bound())
        host.nextList("all_active")
        host.spoken.clear()
        host.start()
        host.advance(ErrorStateFocus.MAX_MILLIS)
        assertAuthorized("taobao", "回来")
        val result = ErrorStateFocus.announcement(host.name("taobao"), host.text(AUTHORIZED_KEY))
        assertEquals("读一次：${host.spoken}", 1, host.spoken.count { it == result })
        assertEquals("只刷新一次", 2, host.api.count(LIST))
    }

    // ---------------------------------------------------------------- 另一页正在授权、停用

    /** 另一页（盖在下面）拉起了淘宝授权，凭证没回；返回等凭证的那一步。 */
    private fun anotherPageIsAuthorizing(): CompletableDeferred<AuthStepResult> {
        host.api.sticky[LIST] = AuthManageVisualFixtures.list("both_unbound")
        host.api.sticky[GRANT] = AuthManageVisualFixtures.grant("taobao_web_code")
        val step = CompletableDeferred<AuthStepResult>()
        host.ports.hold = step
        rule.runOnUiThread {
            val below = host.trade.authManageController(others)
            below.load()
            below.authorize("taobao")
            below.onBackground()
        }
        assertEquals("前提：拉起一次", 1, host.ports.launches)
        return step
    }

    /** 凭证没回来：不说在确认，【去授权】看得见、点不了；对方取消后恢复。 */
    @Test fun c24_theButtonIsDisabledWhileAnotherPageIsAuthorizing() {
        val step = anotherPageIsAuthorizing()
        host.launch("both_unbound")
        assertEquals("没交凭证：不说在确认", 0, host.countText(confirming))
        for (platform in listOf("taobao", "pdd")) {
            assertTrue("$platform【去授权】看得见", host.has(host.grantTag(platform)))
            assertFalse("$platform【去授权】点不了", enabled(platform))
        }
        host.tap(host.grantTag("taobao"))
        assertSent(grants = 1, binds = 0, what = "另一页在授权")
        rule.runOnUiThread { step.complete(AuthStepResult.Cancelled) }
        host.idle()
        assertCanAuthorize("taobao", "另一页取消之后")
        assertCanAuthorize("pdd", "另一页取消之后")
    }

    @Test fun c25_aBlockedResultStaysWhicheverOfTheTwoAnswersComesFirst() {
        for (listFirst in listOf(false, true)) {
            val what = if (listFirst) "先到列表" else "先到停用"
            host.api.sticky[GRANT] = AuthManageVisualFixtures.grant("taobao_web_code")
            host.launch("both_unbound")
            host.tap(host.grantTag("taobao"))
            host.pop()
            host.api.sticky.remove(LIST)
            host.launch(bindings = null)
            val sent = host.api.calls.size
            val answers =
                listOf(
                    LIST to AuthManageVisualFixtures.list("both_unbound"),
                    BIND to AuthManageVisualFixtures.failure("c30153"),
                )
            (if (listFirst) answers else answers.reversed()).forEach { (op, result) -> host.complete(op, result) }
            assertFalse("$what：没有【去授权】", host.has(host.grantTag("taobao")))
            assertEquals("$what：有停用说明", 1, host.countInRow("taobao", host.text(AuthManageVisualHost.BLOCKED_KEY)))
            assertTrue("$what：有【联系客服】", host.has(AuthManageTags.CONTACT))
            assertEquals("$what：不多发请求", sent, host.api.calls.size)
            host.pop()
        }
    }

    private companion object {
        const val CONFIRMING_KEY = "auth.confirming"
        const val MEMBER_A = "fixture-member-a"
        const val MEMBER_B = "fixture-member-b"

        /** 08 BR-TEXT-14 表 B 30151.auth_manage。 */
        const val UNBINDABLE = "这个淘宝账号暂时无法绑定到当前账号"
    }
}
