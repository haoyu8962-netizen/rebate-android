package com.couli.app.login

import android.app.Application
import androidx.compose.ui.test.assertIsEnabled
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
import com.couli.app.share.ShareDraftTexts
import com.couli.core.router.RouteNames
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 随登录带上的邀请码没生效，用户一定看得到原因（BR-INV-03 细则「登录成功后的新号步骤」、BR-INV-06 细则、BR-TEXT-14 表 C invite.auto_bind_failed）：进了
 * 「填写邀请码」页，原因和【跳过】一直在，与之后取没取到本人资料无关；进不了页面就轻提示。页面重建时不替用户提交，之前那次提交的结果不算到新页面头上。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@Suppress("TooManyFunctions") // 每种结果一条用例
class PostLoginInviteReasonTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PostLoginHost(rule) }

    @After fun close() = host.close()

    /** 从「关于」页去登录（这一页不取本人资料）。 */
    private fun startFromAbout() {
        host.start()
        host.open(SOURCE)
        host.open(RouteNames.LOGIN)
    }

    /** 新号带码登录成功、码没生效（30401），等界面安静下来。 */
    private fun signInRejected() {
        startFromAbout()
        host.loginData = newAccount("failed", 30401)
        host.signIn(code = CODE)
        host.quiet()
        host.afterToasts()
    }

    private fun assertReasonAndSkip(reasons: Int = 1) {
        assertEquals("停在「填写邀请码」", PAGE, host.top())
        assertEquals("顶部写着没生效的原因", reasons, host.count(REASON))
        assertEquals("可以跳过", 1, host.count(SKIP))
    }

    private fun skipToTheSource() {
        rule.onNodeWithText(SKIP).performClick()
        host.waitUntil { host.top() == SOURCE }
        assertEquals(listOf(SOURCE), host.stack())
        assertNothingWasBoundForTheUser()
    }

    private fun assertNothingWasBoundForTheUser() = assertEquals("不替用户提交绑定", emptyList<String>(), host.binds())

    private fun signOutToAbout() {
        host.signOut()
        if (host.top() != SOURCE) host.open(SOURCE)
        host.seen.clear()
    }

    private fun leaveAndComeBack(via: String) {
        host.open(via)
        host.waitUntil { host.top() == via && host.count(TITLE) == 0 }
        host.back()
        host.waitUntil { host.top() == PAGE && host.count(TITLE) > 0 }
    }

    // ---------------------------------------------------------------- 进页面只用登录后取到的那一份资料

    /** 来源页没有取过本人资料：登录到打开页面一共只取一次。 */
    @Test fun openingThePageAfterLoginReadsTheProfileOnce() {
        signInRejected()
        assertEquals("GET /v1/me 次数", 1, host.requested("GET /v1/me").size)
        assertReasonAndSkip()
        rule.onNodeWithTag("backfill.submit").assertExists()
    }

    /** 没带码的新号也一样。 */
    @Test fun openingTheOptionalPageReadsTheProfileOnce() {
        startFromAbout()
        host.loginData = newAccount()
        host.signIn()
        host.quiet()
        assertEquals("GET /v1/me 次数", 1, host.requested("GET /v1/me").size)
        assertReasonAndSkip(reasons = 0)
    }

    @Test fun aServerErrorAfterTheFirstReadKeepsTheReason() = afterTheFirstRead { MockResponse().setResponseCode(500) }

    @Test fun aLostConnectionAfterTheFirstReadKeepsTheReason() =
        afterTheFirstRead { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) }

    @Test fun aRateLimitAfterTheFirstReadKeepsTheReason() = afterTheFirstRead { envelope("null", code = 42901) }

    @Test fun losingEligibilityAfterTheFirstReadKeepsTheReason() = afterTheFirstRead { envelope(profile(CLOSED)) }

    /** 第一次说还能补填，之后再取都是 [later]：页面上原因和【跳过】都在，跳过回来源页。 */
    private fun afterTheFirstRead(later: () -> MockResponse) {
        val reads = AtomicInteger()
        host.profiles["one"] = { if (reads.incrementAndGet() == 1) envelope(profile()) else later() }
        signInRejected()
        assertReasonAndSkip()
        skipToTheSource()
    }

    /** 这份资料只给这一次登录用：换了账号，或同一个账号重新登录，能不能补填都重新问服务端。 */
    @Test fun theProfileIsNotReusedForAnotherLogin() {
        startFromAbout()
        host.loginData = newAccount()
        host.signIn()
        host.quiet()
        listOf("two", "one").forEach { account ->
            host.profiles[account] = { envelope(profile(CLOSED)) }
            signOutToAbout()
            host.loginData = """"is_new_user":false"""
            host.signIn(account = account)
            host.open(PAGE)
            host.quiet()
            assertFalse("$account：服务端说不能补填，不给填", host.has("backfill.submit"))
        }
        assertNothingWasBoundForTheUser()
    }

    // ---------------------------------------------------------------- 之后又重新取资料

    /** 页面开着时资格变了（去设置页会重新取资料）：不能再填，原因和【跳过】还在。 */
    @Test fun losingEligibilityWhileThePageIsOpenKeepsTheReason() {
        signInRejected()
        host.profiles["one"] = { envelope(profile(CLOSED)) }
        leaveAndComeBack(via = "Settings")
        host.quiet()
        assertReasonAndSkip()
        skipToTheSource()
    }

    /** 要重新取资料又没取到：原因和【跳过】还在；点重试再失败也在，取到了就能接着填。 */
    @Test fun retryingTheProfileKeepsTheReason() {
        signInRejected()
        loseTheProfile()
        assertReasonAndSkip()
        retry()
        assertReasonAndSkip()
        host.profiles.remove("one")
        retry()
        assertReasonAndSkip()
        rule.onNode(hasSetTextAction()).performTextReplacement("P8N3RY")
        host.settle()
        rule.onNodeWithTag("backfill.submit").assertIsEnabled()
        skipToTheSource()
    }

    /** 没带码的新号：没有原因可写，【跳过】一样在。 */
    @Test fun withoutACodeTheSkipStaysWhenTheProfileIsLost() {
        startFromAbout()
        host.loginData = newAccount()
        host.signIn()
        host.quiet()
        loseTheProfile()
        assertReasonAndSkip(reasons = 0)
        skipToTheSource()
    }

    /** 从「我的」进来的同一页：取不到资料时没有【跳过】，也没有上次登录的原因。 */
    @Test fun thePageOpenedFromMeHasNoSkipWhenTheProfileIsLost() {
        signInRejected()
        rule.onNodeWithText(SKIP).performClick()
        host.waitUntil { host.top() == SOURCE }
        host.profiles["one"] = { MockResponse().setResponseCode(500) }
        host.forgetProfile()
        host.open(PAGE)
        host.quiet()
        assertEquals(PAGE, host.top())
        assertEquals(0, host.count(SKIP))
        assertEquals(0, host.count(FAILED))
    }

    private fun loseTheProfile() {
        host.profiles["one"] = { MockResponse().setResponseCode(500) }
        host.forgetProfile()
        leaveAndComeBack(via = SOURCE)
        host.quiet()
    }

    private fun retry() {
        rule.onNodeWithText(RETRY).performClick()
        host.quiet()
    }

    /** 页面开着时退出、换人登录：上一个人的失败原因不留给下一个人。 */
    @Test fun theReasonIsNotLeftForTheNextAccount() {
        signInRejected()
        host.signOut()
        host.quiet()
        assertEquals("退出后", 0, host.count(FAILED))
        signOutToAbout()
        host.loginData = newAccount()
        host.signIn(account = "two")
        host.quiet()
        assertReasonAndSkip(reasons = 0)
        assertFalse(FAILED in host.seen)
    }

    /** 进程被系统回收后恢复：这一页要先确认手机号才能开，恢复时不再出现；不会留下一页没有原因的占位。 */
    @Test fun aRecycledProcessDoesNotLeaveAPageWithoutTheReason() {
        signInRejected()
        host.profiles["one"] = { MockResponse().setResponseCode(500) }
        host.rebuild(recycled = true)
        host.quiet()
        assertFalse(PAGE in host.stack())
        assertEquals(0, host.count(TITLE))
        assertNothingWasBoundForTheUser()
    }

    // ---------------------------------------------------------------- 本人资料此刻不能取

    /** 本人资料正被限流，问不到能不能补填：不进页面，原因用轻提示告诉用户，之后自己收起。 */
    @Test fun whileProfileReadsAreLimitedTheReasonIsToasted() {
        startFromAbout()
        host.loginData = newAccount("failed", 30401)
        host.signIn(code = CODE) { host.limitProfileReads() }
        host.quiet()
        assertEquals("限流期间不取", 0, host.requested("GET /v1/me").size)
        assertTrue("轻提示「$REASON」", FAILED in host.seen)
        assertEquals(listOf(SOURCE), host.stack())
        host.afterToasts()
        assertEquals("轻提示会自己收起", 0, host.count(FAILED))
        assertNothingWasBoundForTheUser()
    }

    /** 上一条还没收起的提示不带进新的登录，不管这时能不能取本人资料。 */
    @Test fun anEarlierNoticeIsClearedByTheNewLogin() {
        startFromAbout()
        host.loginData = newAccount()
        host.signIn { host.leaveNotice(REASON) }
        host.quiet()
        assertEquals("能取资料时", emptySet<String>(), host.seen)
        signOutToAbout()
        host.signIn(account = "two") {
            host.limitProfileReads()
            host.leaveNotice(REASON)
        }
        host.quiet()
        assertEquals("资料被限流时", emptySet<String>(), host.seen)
        assertEquals(SOURCE, host.top())
    }

    // ---------------------------------------------------------------- 提交还没有结果时页面重建

    @Test fun aRefusalThatArrivesAfterRebuildingIsNotShownOnTheNewPage() = rebuiltWhileSubmitting(30401) { host.rebuild() }

    @Test fun aSuccessThatArrivesAfterRebuildingIsNotAnErrorOnTheNewPage() = rebuiltWhileSubmitting(0) { host.rebuild() }

    @Test fun aRefusalThatArrivesAfterComingBackIsNotShownOnTheNewPage() = rebuiltWhileSubmitting(30401) { leaveAndComeBack(via = SOURCE) }

    /** 点过【确认绑定】、回包（[code]）还没到时 [rebuild]：新页面不替用户再提交，晚到的结果不在新页面上显示（成功也不提示），也不替用户返回。 */
    private fun rebuiltWhileSubmitting(
        code: Int,
        rebuild: () -> Unit,
    ) {
        startFromAbout()
        host.loginData = newAccount()
        host.signIn()
        host.quiet()
        val late = CountDownLatch(1).also { host.holds["bind"] = it }
        host.bindReply = {
            late.await(HOLD_S, TimeUnit.SECONDS)
            envelope(if (code == 0) "{}" else "null", code)
        }
        rule.onNode(hasSetTextAction()).performTextReplacement(CODE)
        host.settle()
        rule.onNodeWithTag("backfill.submit").performClick()
        host.waitUntil { host.binds().isNotEmpty() }
        rebuild()
        assertEquals("还是这一页", PAGE, host.top())
        assertEquals("重建后不自动提交", 1, host.binds().size)
        assertNoRefusal()
        late.countDown()
        host.quiet()
        assertEquals("结果回来后也不自动提交", 1, host.binds().size)
        assertNoRefusal()
        host.afterToasts()
        host.quiet()
        assertFalse("不显示「$BOUND」", BOUND in host.seen)
        assertEquals("不自动返回", listOf(SOURCE, PAGE), host.stack())
    }

    private fun assertNoRefusal() {
        listOf("邀请码无效", "出了点问题", FAILED).forEach { assertEquals(it, 0, host.count(it)) }
    }

    private companion object {
        const val SOURCE = "About"
        const val TITLE = "填写邀请码（选填）"
        const val SKIP = "跳过"
        const val CODE = "K7M2QX"
        const val REASON = "$FAILED：邀请码无效"
        const val CLOSED = """{"eligible":false,"deadline_at":null}"""
        const val HOLD_S = 9L
        val RETRY = ShareDraftTexts.text("hub.retry")
    }
}
