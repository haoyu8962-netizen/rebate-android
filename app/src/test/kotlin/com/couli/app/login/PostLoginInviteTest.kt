package com.couli.app.login

import android.app.Application
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.login.PostLoginHost.Companion.BOUND
import com.couli.app.login.PostLoginHost.Companion.FAILED
import com.couli.app.login.PostLoginHost.Companion.PAGE
import com.couli.app.login.PostLoginHost.Companion.envelope
import com.couli.app.login.PostLoginHost.Companion.newAccount
import com.couli.app.login.PostLoginHost.Companion.profile
import com.couli.core.router.RouteNames
import com.couli.core.router.UpdateCheck
import com.couli.feature.login.LoginTags
import com.couli.feature.trade.PurchaseDialog
import com.couli.feature.trade.PurchasePending
import com.couli.feature.trade.PurchasePhase
import java.util.concurrent.CountDownLatch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 新号短信登录成功之后去哪（BR-INV-03 细则「登录成功后的新号步骤」「购买触发的登录」、BR-INV-06 / 07、BR-TEXT-14 表 C；AC-S1-182 ①～⑤、⑦、⑨）：
 * 从「关于」页去登录，登录完看到哪一页、哪句话，离开后回到哪里。全程只有用户点【确认绑定】才发绑定请求。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@Suppress("TooManyFunctions") // 每种登录结果一条用例
class PostLoginInviteTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PostLoginHost(rule) }

    @After fun close() = host.close()

    /** 从 [source] 页去登录。 */
    private fun startFrom(source: String? = SOURCE) {
        host.start()
        source?.let(host::open)
        host.open(RouteNames.LOGIN)
    }

    private fun assertOnThePage(why: String = "新号登录后进「填写邀请码」") {
        // 登录页的退场动画也走完
        host.waitUntil { host.top() == PAGE && host.has("backfill.submit") && !host.has(LoginTags.PHONE) }
        assertEquals(why, PAGE, host.top())
        assertEquals("只有一页", 1, host.stack().count { it == PAGE })
        assertEquals("标题", 1, host.count(TITLE))
    }

    private fun assertStaysOn(
        source: String = SOURCE,
        why: String = "不出「填写邀请码」，回来源页",
    ) {
        host.quiet()
        assertEquals(why, source, host.top())
        assertFalse(PAGE in host.stack())
        assertFalse("不出升级提示页", host.upgradePage())
    }

    /** 退出登录后回到 [source]（退出可能清掉页面栈）。 */
    private fun signOutTo(source: String) {
        host.signOut()
        if (host.top() != source) host.open(source)
        host.seen.clear()
    }

    private fun skip() {
        rule.onNodeWithText("跳过").performClick()
        // 退场动画也走完
        host.waitUntil { host.top() != PAGE && !host.has("backfill.submit") }
    }

    private fun fill(code: String) {
        rule.onNode(hasSetTextAction()).performTextReplacement(code)
        host.settle()
    }

    private fun assertNothingWasBoundForTheUser() = assertEquals("不替用户提交绑定", emptyList<String>(), host.binds())

    // ---------------------------------------------------------------- 没带码

    /** AC-S1-182 ②：出现一次，标明选填、可以跳过；跳过后回来源页，不再自动出现。 */
    @Test fun aNewAccountWithoutACodeGetsTheOptionalPageOnceAndCanSkip() {
        startFrom()
        host.signIn()
        assertOnThePage()
        assertEquals(1, host.count(hint(7)))
        assertEquals(1, host.count("跳过"))
        assertEquals("没带码，没有失败说明", 0, host.count(FAILED))
        rule.onNodeWithTag("backfill.submit").assertIsNotEnabled()

        skip()
        assertEquals(listOf(SOURCE), host.stack())
        assertStaysOn(why = "跳过后不再自动出现")
        assertNothingWasBoundForTheUser()
    }

    /** AC-S1-182 ③：页内填码、点一次【确认绑定】才绑定；成功轻提示后回来源页。 */
    @Test fun bindingInThePageNeedsOneTapAndGoesBackToTheSource() {
        startFrom()
        host.signIn()
        assertOnThePage()
        fill("k7m2qx")
        host.quiet()
        assertNothingWasBoundForTheUser()
        host.seen.clear()
        rule.onNodeWithTag("backfill.submit").performClick()
        host.waitUntil { host.binds().isNotEmpty() && BOUND in host.seen }
        assertEquals(listOf("""{"invite_code":"K7M2QX"}"""), host.binds())
        assertTrue("轻提示「$BOUND」", BOUND in host.seen)
        host.afterToasts()
        host.waitUntil { host.top() == SOURCE }
        assertEquals(listOf(SOURCE), host.stack())
        assertEquals(1, host.binds().size)
    }

    /** 天数取 invite.backfill_hours 除以 24 向下取整。 */
    @Test fun theHintCountsWholeDays() {
        host.invite = """{"backfill_hours":71,"required":false}"""
        startFrom()
        host.signIn()
        assertOnThePage()
        assertEquals(1, host.count(hint(2)))
    }

    @Test fun lessThanADayHidesTheHint() = withoutHint("""{"backfill_hours":23,"required":false}""")

    @Test fun zeroHoursHideTheHint() = withoutHint("""{"backfill_hours":0,"required":false}""")

    @Test fun missingHoursHideTheHint() = withoutHint("""{"required":false}""")

    @Test fun unreadableHoursHideTheHint() = withoutHint("""{"backfill_hours":"一周","required":false}""")

    /** 取不到天数、不足 1 天：说明行整行不显示，页面照出。 */
    private fun withoutHint(invite: String) {
        host.invite = invite
        startFrom()
        host.signIn()
        assertOnThePage()
        assertEquals(0, host.count("首次下单前"))
        assertEquals(0, host.count("backfill_days"))
        assertEquals(1, host.count("跳过"))
    }

    // ---------------------------------------------------------------- 带了码

    /** AC-S1-182 ①：码随登录绑定成功：只轻提示，不出页面，客户端不再另发绑定。 */
    @Test fun aBoundCodeOnlyShowsAToast() {
        startFrom()
        host.loginData = newAccount("bound")
        host.signIn(code = CODE)
        assertStaysOn()
        assertTrue(BOUND in host.seen)
        assertTrue("码随登录请求带上", host.requested("POST /v1/auth/login/sms").single().contains("\"invite_code\":\"$CODE\""))
        assertNothingWasBoundForTheUser()
    }

    /** AC-S1-182 ④：码没生效、还能补填：进页面，顶部一直写着原因，可改填或跳过。 */
    @Test fun anInvalidCodeIsExplainedOnThePage() = explained(30401, "邀请码无效")

    @Test fun aForbiddenInviterIsExplainedOnThePage() = explained(30403, "不能绑定该邀请人")

    @Test fun anInternalBindErrorIsExplainedOnThePage() = explained(50001, "出了点问题，请稍后再试")

    /** 码缺失或不认识：用通用句，不留空原因。 */
    @Test fun aMissingReasonFallsBackToTheGeneralSentence() = explained(null, "出了点问题，请稍后再试")

    @Test fun anUnknownReasonFallsBackToTheGeneralSentence() = explained(39999, "出了点问题，请稍后再试")

    private fun explained(
        code: Int?,
        reason: String,
    ) {
        startFrom()
        host.loginData = newAccount("failed", code)
        host.signIn(code = CODE)
        assertOnThePage("没生效但还能补填：进页面")
        host.afterToasts()
        assertEquals("页面顶部一直写着", 1, host.count("$FAILED：$reason"))
        assertEquals(0, host.count("trace6"))
        assertNothingWasBoundForTheUser()
        fill("P8N3RY")
        rule.onNodeWithTag("backfill.submit").assertIsEnabled()
        skip()
        assertEquals(listOf(SOURCE), host.stack())
        assertNothingWasBoundForTheUser()
    }

    /** 42901：进页面并写原因，【确认绑定】先不能点。 */
    @Test fun aRateLimitedCodeOpensThePageWithTheButtonOff() {
        startFrom()
        host.loginData = newAccount("failed", 42901)
        host.signIn(code = CODE)
        assertOnThePage("限流也还能补填：进页面")
        assertTrue(host.count("$FAILED：操作太频繁，请稍后再试") > 0)
        fill("P8N3RY")
        rule.onNodeWithTag("backfill.submit").assertIsNotEnabled()
        assertEquals("可以跳过", 1, host.count("跳过"))
        assertNothingWasBoundForTheUser()
    }

    /** 42901：等够时间（登录回包没给等多久，按缺省 5 秒）【确认绑定】恢复可点，点一次才绑定。 */
    @Test fun theButtonComesBackWhenTheRateLimitEnds() {
        openRateLimited()
        host.pass(4_900)
        rule.onNodeWithTag("backfill.submit").assertIsNotEnabled()
        host.pass(200)
        rule.onNodeWithTag("backfill.submit").assertIsEnabled()
        assertNothingWasBoundForTheUser()
        rule.onNodeWithTag("backfill.submit").performClick()
        host.waitUntil { host.binds().isNotEmpty() }
        assertEquals(listOf("""{"invite_code":"P8N3RY"}"""), host.binds())
    }

    /** 等待期间页面重建（去别的页再回来）：还是从登录那一刻算，不重新等 5 秒；等完之后再重建也不再停。 */
    @Test fun rebuildingThePageDoesNotRestartTheWait() {
        openRateLimited()
        host.pass(3_000)
        leaveAndComeBack()
        rule.onNodeWithTag("backfill.submit").assertIsNotEnabled()
        host.pass(2_100)
        rule.onNodeWithTag("backfill.submit").assertIsEnabled()
        leaveAndComeBack()
        rule.onNodeWithTag("backfill.submit").assertIsEnabled()
        assertEquals("原因还写在顶部", 1, host.count("$FAILED：操作太频繁，请稍后再试"))
        assertNothingWasBoundForTheUser()
    }

    private fun openRateLimited() {
        startFrom()
        host.loginData = newAccount("failed", 42901)
        host.signIn(code = CODE)
        assertOnThePage("限流也还能补填：进页面")
        fill("P8N3RY")
        rule.onNodeWithTag("backfill.submit").assertIsNotEnabled()
    }

    private fun leaveAndComeBack() {
        host.open(OTHER)
        host.waitUntil { host.top() == OTHER && !host.has("backfill.submit") }
        assertFalse("页面已经收掉", host.has("backfill.submit"))
        host.back()
        assertOnThePage("回到填写邀请码")
        fill("P8N3RY")
    }

    /** AC-S1-182 ⑨：没生效、也不能再补填：只轻提示原因。 */
    @Test fun aFailedCodeThatCannotBeFilledLaterOnlyShowsAToast() {
        host.profiles["one"] = { envelope(profile(CLOSED)) }
        startFrom()
        host.loginData = newAccount("failed", 30408)
        host.signIn(code = CODE)
        host.waitUntil { FAILED in host.seen }
        assertTrue("轻提示「$FAILED：…」", FAILED in host.seen)
        assertStaysOn()
        host.afterToasts()
        assertEquals("轻提示会自己收起", 0, host.count(FAILED))
        assertNothingWasBoundForTheUser()
    }

    /** 没生效，又取不到本人资料（不知道还能不能补填）：不进页面，原因仍要告诉用户。 */
    @Test fun aFailedCodeStillShowsItsReasonWhenTheProfileCannotBeRead() {
        host.profiles["one"] = { MockResponse().setResponseCode(500) }
        startFrom()
        host.loginData = newAccount("failed", 30401)
        host.signIn(code = CODE)
        host.waitUntil { FAILED in host.seen }
        assertTrue(FAILED in host.seen)
        assertStaysOn()
    }

    // ---------------------------------------------------------------- 不出页面的

    /** AC-S1-182 ⑤：老账号不出，随登录带的码被忽略时也不出、不提示。 */
    @Test fun anExistingAccountNeverGetsThePage() {
        startFrom()
        host.loginData = """"is_new_user":false,"invite_bind":{"result":"ignored_existing_user","code":null}"""
        host.signIn(code = CODE)
        assertStaysOn()
        assertEquals(emptySet<String>(), host.seen)
        assertNothingWasBoundForTheUser()
    }

    @Test fun aReplyThatDoesNotSayItIsANewAccountIsNotOne() {
        host.start()
        listOf(""""personalization_off":true""", """"is_new_user":null""", """"is_new_user":"yes"""").forEachIndexed { index, data ->
            signOutTo(SOURCE)
            host.loginData = data
            host.signIn(account = "unclear-$index")
            assertStaysOn(why = data)
        }
    }

    /** 服务端没有明确说还能补填（不能、已有邀请人、没给、不是布尔、取不到资料）：不出页面，也不提示。 */
    @Test fun withoutAClearYesFromTheServerThereIsNoPage() {
        val answers =
            listOf<() -> MockResponse>(
                { envelope(profile(CLOSED)) },
                { envelope(profile(inviterBound = true)) },
                { envelope(profile(null)) },
                { envelope(profile("""{"eligible":"true","deadline_at":null}""")) },
                { envelope(profile("""{"eligible":null,"deadline_at":null}""")) },
                { envelope("[]") },
                { envelope("null", code = 50001) },
            )
        host.start()
        answers.forEachIndexed { index, answer ->
            val account = "closed-$index"
            host.profiles[account] = answer
            signOutTo(SOURCE)
            host.signIn(account = account)
            assertStaysOn(why = account)
            assertEquals(emptySet<String>(), host.seen)
        }
    }

    /** 受限登录（版本过低）不建号、不绑定，不出页面也不提邀请码。 */
    @Test fun aRestrictedLoginNeverGetsThePage() {
        host.update = UpdateCheck.BELOW_MIN
        host.start()
        host.loginData = newAccount("failed", 30401)
        host.signIn(sessionScope = "deletion_only", restricted = true)
        host.quiet()
        assertFalse(PAGE in host.stack())
        assertEquals(emptySet<String>(), host.seen)
    }

    /** 入口没放行（正式包现在的样子）：一律不进这一页，没生效的码只轻提示，也不出升级提示页。 */
    @Test fun whileThePageIsNotReleasedNothingChanges() {
        host.released = false
        host.start()
        listOf(newAccount() to null, newAccount("failed", 30401) to FAILED, newAccount("bound") to BOUND).forEachIndexed {
            index,
            (data, toast),
            ->
            signOutTo(SOURCE)
            host.loginData = data
            host.signIn(account = "gated-$index", code = CODE)
            assertStaysOn(why = data)
            assertEquals(setOfNotNull(toast), host.seen)
            host.afterToasts()
        }
        assertNothingWasBoundForTheUser()
    }

    // ---------------------------------------------------------------- 由购买触发

    /** AC-S1-182 ⑦：存在待恢复的购买时直接接着购买：不出页面，购买待办留给购买页执行，来源页不变。 */
    @Test fun aLoginForAPurchaseGoesStraightOn() {
        startPurchase()
        host.signIn()
        assertStaysOn()
        assertEquals(
            "购买待办还在，交给购买页",
            PURCHASE,
            host.routing.router
                .pendingAction(PurchasePending.ACTION)
                ?.params,
        )
        assertEquals(emptySet<String>(), host.seen)
    }

    /** 登录过程中购买页已经把待办取走接着买了：仍然算由购买触发。 */
    @Test fun aPurchaseThatAlreadyResumedStillCounts() {
        var resumed = 0
        startPurchase()
        host.routing.router.onLoginAction(PurchasePending.ACTION) {
            host.routing.router.clearAction(PurchasePending.ACTION)
            resumed += 1
        }
        host.signIn()
        assertStaysOn()
        assertEquals("购买只接着执行一次", 1, resumed)
    }

    /** 购买触发时带的码：成功、失败都只轻提示，失败了还能补填也不出页面。 */
    @Test fun aLoginForAPurchaseOnlyToastsTheCodeResult() {
        startPurchase()
        host.loginData = newAccount("failed", 30401)
        host.signIn(code = CODE)
        host.waitUntil { FAILED in host.seen }
        assertTrue(FAILED in host.seen)
        assertStaysOn()
        host.afterToasts()
        assertEquals(0, host.count(FAILED))

        signOutTo(SOURCE)
        host.loginData = newAccount("bound")
        rule.runOnUiThread { host.routing.router.registerAction(PurchasePending.ACTION, PURCHASE) }
        host.signIn(account = "two", code = CODE)
        assertStaysOn()
        assertEquals(setOf(BOUND), host.seen)
        assertNothingWasBoundForTheUser()
    }

    // ---------------------------------------------------------------- 取资料期间用户做了别的

    /** 取资料期间去了别的页面：不把这一页盖上去，没生效的原因改用轻提示。 */
    @Test fun goingToAnotherPageWhileTheProfileLoadsKeepsTheUserThere() {
        whileTheProfileLoads { host.open(OTHER) }
        assertOnlyTheReasonIsToasted(OTHER)
        assertEquals(listOf(SOURCE, OTHER), host.stack())
    }

    /** 取资料期间登记了待恢复的购买：不打断它，购买待办原样留着。 */
    @Test fun aPurchaseWaitingToResumeIsNotInterrupted() {
        whileTheProfileLoads {
            rule.runOnUiThread { assertTrue(host.routing.router.registerAction(PurchasePending.ACTION, PURCHASE)) }
        }
        assertOnlyTheReasonIsToasted()
        assertEquals(
            PURCHASE,
            host.routing.router
                .pendingAction(PurchasePending.ACTION)
                ?.params,
        )
    }

    /** 取资料期间点了购买、还在等回包：不盖住；之后弹出改价确认、用户关掉，也不再补出这一页。 */
    @Test fun aPurchaseBeingOpenedIsNotCovered() {
        whileTheProfileLoads { purchase { buy() } }
        assertOnlyTheReasonIsToasted()
        assertEquals(PurchasePhase.LOADING, host.purchase.phase)
        purchase { priceChanged() }
        assertTrue(host.purchase.dialog is PurchaseDialog.ConfirmPrice)
        purchase { dismiss() }
        assertStaysOn(why = "关掉购买弹层后也不补出")
    }

    /** 改价确认开着（没有购买待办）：不盖住。 */
    @Test fun anOpenPriceConfirmationIsNotCovered() {
        whileTheProfileLoads { confirmPrice() }
        assertOnlyTheReasonIsToasted()
        assertTrue(host.purchase.dialog is PurchaseDialog.ConfirmPrice)
    }

    /** 平台授权说明开着：不盖住。 */
    @Test fun anOpenAuthorizationSheetIsNotCovered() {
        whileTheProfileLoads { askForAuthorization() }
        assertOnlyTheReasonIsToasted()
        assertTrue(host.purchase.dialog is PurchaseDialog.AuthSheet)
    }

    /** 关掉授权说明后的二选一开着（购买待办已经删掉）：同样不盖住。 */
    @Test fun theChoiceAfterDecliningAuthorizationIsNotCovered() {
        whileTheProfileLoads {
            askForAuthorization()
            purchase { dismiss() }
            assertTrue(host.purchase.dialog is PurchaseDialog.AuthDeclined)
        }
        assertOnlyTheReasonIsToasted()
        assertTrue(host.purchase.dialog is PurchaseDialog.AuthDeclined)
    }

    /** 价格没变、正在查下单须知，屏上暂时没有弹层：这次购买还在往下走，不盖住；查完须知照常弹出来。 */
    @Test fun aPurchaseBetweenTwoStepsIsNotCovered() {
        whileTheProfileLoads {
            purchase { buy() }
            purchase { unchanged() }
            assertEquals(PurchasePhase.IDLE, host.purchase.phase)
            assertEquals(null, host.purchase.dialog)
        }
        assertOnlyTheReasonIsToasted()
        purchase { tipNotRead() }
        assertTrue("购买接着往下走", host.purchase.dialog is PurchaseDialog.JumpTip)
    }

    /** 「将通过浏览器打开」开着：不盖住。 */
    @Test fun theBrowserNoticeIsNotCovered() {
        whileTheProfileLoads {
            purchase { buy() }
            purchase { unchanged() }
            purchase { tipAlreadyRead() }
            assertTrue(host.purchase.browserNotice)
        }
        assertStaysOn(why = "不出「填写邀请码」，留在原处")
        assertTrue(host.purchase.browserNotice)
        purchase { cancelBrowser() }
        assertOnlyTheReasonIsToasted()
    }

    /** 没带码的新号点了购买：不出页面，也没有任何提示。 */
    @Test fun aPurchaseWithoutACodeIsLeftAloneSilently() {
        whileTheProfileLoads(data = newAccount(), code = null) { confirmPrice() }
        assertStaysOn()
        assertEquals(emptySet<String>(), host.seen)
        assertNothingWasBoundForTheUser()
    }

    /** 看的是打开那一刻：资料回来之前购买弹层已经关掉，照常进页面。 */
    @Test fun aPurchaseClosedBeforeTheProfileArrivesDoesNotBlockThePage() {
        whileTheProfileLoads {
            confirmPrice()
            purchase { dismiss() }
        }
        assertOnThePage()
        host.afterToasts()
        assertEquals(1, host.count("$FAILED：邀请码无效"))
    }

    private fun purchase(act: PostLoginPurchase.() -> Unit) {
        rule.runOnUiThread { host.purchase.act() }
        host.settle()
    }

    private fun confirmPrice() {
        purchase { buy() }
        purchase { priceChanged() }
        assertTrue(host.purchase.dialog is PurchaseDialog.ConfirmPrice)
    }

    private fun askForAuthorization() {
        purchase { buy() }
        purchase { needsAuth() }
        assertTrue(host.purchase.dialog is PurchaseDialog.AuthSheet)
    }

    /** 新号登录成功、本人资料还没回来时做 [act]，然后资料回来。 */
    private fun whileTheProfileLoads(
        data: String = newAccount("failed", 30401),
        code: String? = CODE,
        act: () -> Unit,
    ) {
        val late = CountDownLatch(1)
        host.holds["one"] = late
        startFrom()
        host.loginData = data
        host.signIn(code = code)
        host.waitUntil(seconds = 2) { host.requested("GET /v1/me").isNotEmpty() && host.top() == SOURCE }
        assertEquals("资料没回来之前停在来源页", SOURCE, host.top())
        act()
        assertEquals(emptySet<String>(), host.seen)
        late.countDown()
        host.quiet()
    }

    private fun assertOnlyTheReasonIsToasted(page: String = SOURCE) {
        assertStaysOn(page, why = "不出「填写邀请码」，留在原处")
        assertTrue("轻提示「$FAILED：…」", FAILED in host.seen)
        host.afterToasts()
        assertEquals("轻提示会自己收起", 0, host.count(FAILED))
        assertNothingWasBoundForTheUser()
    }

    private fun startPurchase() {
        host.start()
        host.open(SOURCE)
        rule.runOnUiThread { assertTrue(host.routing.router.registerAction(PurchasePending.ACTION, PURCHASE)) }
        host.open(RouteNames.LOGIN)
    }

    /** 由别的动作触发的登录（游客点了「钱包」）照常出页面；离开后是那个动作要去的页，只打开一次。 */
    @Test fun aLoginForAnotherPageShowsThePageAndThenThatPage() {
        host.start()
        host.open("Wallet")
        assertEquals(RouteNames.LOGIN, host.top())
        host.signIn()
        assertOnThePage()
        skip()
        host.waitUntil { host.top() == "Wallet" }
        assertEquals(listOf("Wallet"), host.stack())
        host.quiet()
        assertEquals(listOf("Wallet"), host.stack())
        assertFalse(host.routing.router.hasPendingAction)
    }

    // ---------------------------------------------------------------- 只出一次、换账号

    /** 同一个账号再登录不再出，哪怕登录回包又说是新号；换一个新号照常出。 */
    @Test fun theSameAccountGetsItOnlyOnce() {
        startFrom()
        host.signIn()
        assertOnThePage()
        skip()
        signOutTo(SOURCE)
        host.loginData = """"is_new_user":false"""
        host.signIn()
        assertStaysOn(why = "再登录")
        signOutTo(SOURCE)
        host.loginData = newAccount()
        host.signIn()
        assertStaysOn(why = "同一个账号不出第二次")
        signOutTo(SOURCE)
        host.signIn(account = "two")
        assertOnThePage("另一个新号")
    }

    /** 页面开着时进程被杀：重开后停在首页，不补出；账号仍可补填也一样。 */
    @Test fun killingTheAppDoesNotBringThePageBack() {
        startFrom()
        host.signIn()
        assertOnThePage()
        host.start()
        host.quiet()
        assertEquals(emptyList<String>(), host.stack())
        host.open(SOURCE)
        assertStaysOn(why = "重开后不再自动出现")
        assertNothingWasBoundForTheUser()
    }

    /** 上一个账号的本人资料晚到：他的页面和失败原因都不给下一个人。 */
    @Test fun aLateProfileOfThePreviousAccountIsNotShownToTheNextOne() {
        val late = CountDownLatch(1)
        host.holds["one"] = late
        startFrom()
        host.loginData = newAccount("failed", 30403)
        host.signIn(code = CODE)
        host.waitUntil(seconds = 2) { host.requested("GET /v1/me").isNotEmpty() }
        signOutTo(SOURCE)
        host.loginData = newAccount()
        host.signIn(account = "two")
        late.countDown()
        host.quiet()
        assertOnThePage("下一个新号自己的页面")
        assertEquals("没有上一个人的失败原因", 0, host.count(FAILED))
        assertFalse(FAILED in host.seen)
        skip()
        assertStaysOn(why = "上一个人的页面没有压在下面或之后再出")
    }

    /** 资料晚到时已经退出登录、或换成老账号：什么都不出。 */
    @Test fun aLateProfileAfterSigningOutShowsNothing() = lateAfter { signOutTo(SOURCE) }

    @Test fun aLateProfileAfterSwitchingToAnExistingAccountShowsNothing() =
        lateAfter {
            signOutTo(SOURCE)
            host.loginData = """"is_new_user":false"""
            host.signIn(account = "old")
        }

    private fun lateAfter(change: () -> Unit) {
        val late = CountDownLatch(1)
        host.holds["one"] = late
        startFrom()
        host.loginData = newAccount("failed", 30401)
        host.signIn(code = CODE)
        host.waitUntil(seconds = 2) { host.requested("GET /v1/me").isNotEmpty() }
        change()
        host.seen.clear()
        host.afterToasts()
        host.seen.clear()
        late.countDown()
        assertStaysOn()
        assertEquals(emptySet<String>(), host.seen)
        assertNothingWasBoundForTheUser()
    }

    /** 页面开着时换了账号：上一个账号的页面不留给下一个人用。 */
    @Test fun anOpenPageIsNotUsableByTheNextAccount() {
        startFrom()
        host.signIn()
        assertOnThePage()
        fill(CODE)
        host.signOut()
        host.quiet()
        assertEquals("上一个人填的码不再显示", 0, host.count(CODE))
        assertNothingWasBoundForTheUser()
    }

    private companion object {
        const val SOURCE = "About"
        const val OTHER = "Settings"
        const val TITLE = "填写邀请码（选填）"
        const val CODE = "K7M2QX"
        const val CLOSED = """{"eligible":false,"deadline_at":null}"""
        val PURCHASE = JsonObject(mapOf("platform" to JsonPrimitive("jd"), "product_key" to JsonPrimitive("jd:7")))

        fun hint(days: Int) = "选填，注册 $days 天内、首次下单前可到「我的」补填"
    }
}
