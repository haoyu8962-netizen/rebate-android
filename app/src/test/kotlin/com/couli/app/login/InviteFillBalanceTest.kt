package com.couli.app.login

import android.app.Application
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.login.PostLoginHost.Companion.BOUND
import com.couli.app.login.PostLoginHost.Companion.PAGE
import com.couli.app.login.PostLoginHost.Companion.envelope
import com.couli.app.login.PostLoginHost.Companion.profile
import com.couli.app.login.PostLoginHost.Companion.summary
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
 * 绑定成功后重新取的那一次本人资料（契约 bindInviter「fetches GET /v1/me again after success」）与「我的」余额卡：每读到一次资料，在前台的「我的」取一次
 * 对应的钱包摘要（规格 app-me §3），谁发起的读取都一样；不在前台就不取。用例逐个放行回包，控制谁先到。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
class InviteFillBalanceTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PostLoginHost(rule) }
    private val latches = mutableListOf<CountDownLatch>()

    @After fun close() {
        latches.forEach(CountDownLatch::countDown)
        host.close()
    }

    private fun profiles() = host.requested("GET /v1/me").size

    private fun summaries() = host.requested("GET /v1/wallet/summary").size

    private fun latch() = CountDownLatch(1).also { latches += it }

    private fun CountDownLatch.hold() {
        await(HOLD_S, TimeUnit.SECONDS)
    }

    private fun signIn(account: String = "one") {
        host.loginData = """"is_new_user":false"""
        host.signIn(account = account)
    }

    /** 从「我的」的补填提示条打开，余额卡上是 [OLD]；点了【确认绑定】，回包扣着。放行时服务端已绑定，钱包摘要变成 [NEW]。 */
    private fun submitFromMe(): CountDownLatch {
        host.summaries["one"] = { summary(2_100, 4_700, 3_400) }
        host.start()
        host.open(ME)
        signIn()
        host.waitUntil { host.has(ENTRY_TAG) && host.amounts() == OLD }
        assertEquals("绑定之前", OLD, host.amounts())
        rule.onNodeWithTag(ENTRY_TAG).performClick()
        return submit { !host.has(ENTRY_TAG) }
    }

    private fun submit(entered: () -> Boolean = { true }): CountDownLatch {
        host.waitUntil { host.top() == PAGE && host.has(SUBMIT) && entered() }
        host.quiet()
        val reply = latch()
        host.bindReply = {
            reply.hold()
            host.profiles["one"] = ::bound
            host.summaries["one"] = { summary(3_800, 6_400, 5_100) }
            envelope("{}")
        }
        rule.onNode(hasSetTextAction()).performTextReplacement("K7M2QX")
        host.settle()
        rule.onNodeWithTag(SUBMIT).performClick()
        host.waitUntil { host.binds().isNotEmpty() }
        return reply
    }

    /** 接下来的本人资料请求扣着，放行后回 [reply]；之后改 [PostLoginHost.profiles] 不影响已经扣着的。 */
    private fun holdProfiles(reply: () -> MockResponse): CountDownLatch {
        val late = latch()
        host.profiles["one"] = {
            late.hold()
            reply()
        }
        return late
    }

    private fun assertMe(
        amounts: List<String>,
        why: String,
    ) {
        assertEquals("$why：停在「我的」", emptyList<String>(), host.stack())
        assertEquals(why, amounts, host.amounts())
    }

    // ---------------------------------------------------------------- 「我的」在前台

    /** 成功之前就回到「我的」，它自己那次读取还在路上：那次作废，重新取到之后余额卡照样更新，只多一轮。 */
    @Test fun aSuccessDuringTheReadOfMeStillRefreshesTheBalance() {
        val reply = submitFromMe()
        val (profiles, summaries) = profiles() to summaries()
        val stale = holdProfiles { envelope(profile()) }
        host.back()
        host.waitUntil { profiles() > profiles }
        assertMe(OLD, "「我的」正在读")
        reply.countDown()
        host.waitUntil { profiles() > profiles + 1 }
        stale.countDown()
        host.quiet()
        assertEquals("「我的」一次、成功后一次", profiles + 2, profiles())
        assertEquals("钱包摘要重新取一次", summaries + 1, summaries())
        assertMe(NEW, "成功之后")
        assertEquals(1, host.count(BOUND_LABEL))
    }

    /** 回到「我的」、已经读完之后成功才到。 */
    @Test fun aSuccessAfterTheReadOfMeRefreshesTheBalanceAgain() {
        val reply = submitFromMe()
        val asked = summaries()
        host.back()
        host.waitUntil { summaries() > asked }
        host.play(SHOWN_MS)
        assertMe(OLD, "「我的」读完")
        val (profiles, summaries) = profiles() to summaries()
        assertEquals("绑定的回包还没到", 0, host.count(BOUND_LABEL))
        reply.countDown()
        host.waitUntil { profiles() > profiles }
        host.quiet()
        assertEquals("成功后重新取一次", profiles + 1, profiles())
        assertEquals("钱包摘要重新取一次", summaries + 1, summaries())
        assertMe(NEW, "成功之后")
        assertEquals(1, host.count(BOUND_LABEL))
    }

    /** 成功之后才回到「我的」，重新取的那次还没回来。 */
    @Test fun returningToMeDuringTheRereadAsksForOneSummary() {
        val reply = submitFromMe()
        val summaries = summaries()
        val late = succeedThenReturnToMe(reply)
        assertEquals("资料没到之前不取", summaries, summaries())
        late.countDown()
        host.quiet()
        assertEquals("钱包摘要重新取一次", summaries + 1, summaries())
        assertMe(NEW, "成功之后")
        assertEquals(1, host.count(BOUND_LABEL))
    }

    /** 成功后的资料扣着，成功轻提示收起、自己回到「我的」。 */
    private fun succeedThenReturnToMe(reply: CountDownLatch): CountDownLatch {
        val late = latch().also { host.holds["one"] = it }
        reply.countDown()
        host.stopWhen { BOUND in host.seen }
        host.afterToasts()
        host.waitUntil { host.top() == null }
        host.play(SHOWN_MS)
        assertMe(OLD, "资料还没到")
        return late
    }

    /** 资料在返回「我的」的转场途中就到：「我的」到前台后自己会读，摘要还是只取一次。 */
    @Test fun aRereadLandingOnTheWayBackToMeAsksForOneSummary() {
        val reply = submitFromMe()
        val (profiles, summaries) = profiles() to summaries()
        val late = latch().also { host.holds["one"] = it }
        reply.countDown()
        host.stopWhen { profiles() > profiles && BOUND in host.seen }
        host.back()
        assertTrue("还在转场", host.has(SUBMIT))
        late.countDown()
        host.waitFrozen(seconds = 1) { summaries() > summaries }
        assertTrue("资料到的时候还在转场", host.has(SUBMIT))
        host.play(SHOWN_MS)
        host.quiet()
        assertEquals("钱包摘要重新取一次", summaries + 1, summaries())
        assertMe(NEW, "成功之后")
        assertEquals(1, host.count(BOUND_LABEL))
    }

    /** 重新取资料失败：不取摘要、余额照旧；再回到「我的」时取到，照常更新。 */
    @Test fun aFailedRereadKeepsTheBalanceUntilTheNextRead() {
        val reply = submitFromMe()
        val (profiles, summaries) = profiles() to summaries()
        val stale = holdProfiles { envelope(profile()) }
        host.back()
        host.waitUntil { profiles() > profiles }
        host.watched += UNBOUND_LABEL
        val failing = latch().also { host.holds["one"] = it }
        reply.countDown()
        host.waitUntil { profiles() > profiles + 1 }
        host.profiles["one"] = { MockResponse().setResponseCode(500) }
        host.seen.clear()
        failing.countDown()
        stale.countDown()
        host.quiet()
        assertEquals("没取到资料，不取摘要", summaries, summaries())
        assertMe(OLD, "没取到")
        assertFalse("不写「$UNBOUND_LABEL」", UNBOUND_LABEL in host.seen)
        host.profiles["one"] = ::bound
        host.open(SOURCE)
        host.quiet()
        host.back()
        host.quiet()
        assertEquals("又取到了", summaries + 1, summaries())
        assertMe(NEW, "又取到了")
        assertEquals(1, host.count(BOUND_LABEL))
    }

    // ---------------------------------------------------------------- 「我的」不在前台、中途离开

    /** 「我的」没打开过：只重新取资料，不取钱包摘要。 */
    @Test fun withoutMeNoSummaryIsAsked() {
        host.start()
        host.open(SOURCE)
        signIn()
        host.open(PAGE)
        val reply = submit()
        val profiles = profiles()
        reply.countDown()
        host.stopWhen { BOUND in host.seen }
        host.afterToasts()
        host.waitUntil { host.top() == SOURCE }
        host.quiet()
        assertEquals("成功后重新取一次", profiles + 1, profiles())
        assertEquals("没有「我的」，不取摘要", 0, summaries())
    }

    /** 成功后重新取的路上离开「我的」：资料照样收下，离开了就不取摘要；再回来照常更新。 */
    @Test fun leavingMeDuringTheRereadKeepsTheProfile() {
        val reply = submitFromMe()
        val (profiles, summaries) = profiles() to summaries()
        val stale = holdProfiles { envelope(profile()) }
        host.back()
        host.waitUntil { profiles() > profiles }
        val late = latch().also { host.holds["one"] = it }
        reply.countDown()
        host.waitUntil { profiles() > profiles + 1 }
        leaveMe()
        stale.countDown()
        late.countDown()
        host.quiet()
        assertEquals("「我的」已经离开，不取摘要", summaries, summaries())
        assertTheProfileWasKept()
        host.back()
        host.back()
        host.quiet()
        assertEquals("回来取一次", summaries + 1, summaries())
        assertMe(NEW, "再回到「我的」")
    }

    /** 成功之后回到「我的」、资料没到又离开：重新取的那次同样不丢。 */
    @Test fun passingThroughMeDuringTheRereadKeepsTheProfile() {
        val reply = submitFromMe()
        val summaries = summaries()
        val late = succeedThenReturnToMe(reply)
        leaveMe()
        late.countDown()
        host.quiet()
        assertEquals("「我的」已经离开，不取摘要", summaries, summaries())
        assertTheProfileWasKept()
    }

    private fun leaveMe() {
        host.open(SOURCE)
        host.play(SHOWN_MS)
        assertEquals(listOf(SOURCE), host.stack())
    }

    /** 再进「填写邀请码」：直接说明已经绑定，不用再取。 */
    private fun assertTheProfileWasKept() {
        val before = profiles()
        host.open(PAGE)
        host.quiet()
        assertEquals("资料已经取到，不再取", before, profiles())
        assertEquals("说明已绑定", 1, host.count(BOUND))
        assertFalse("不再给填", host.has(SUBMIT))
    }

    // ---------------------------------------------------------------- 换了账号

    /** 重新取的路上换了账号：迟到的资料不动新账号的余额，也不替它再取。 */
    @Test fun aLateRereadDoesNotTouchTheNextAccount() {
        val reply = submitFromMe()
        val before = profiles()
        val stale = holdProfiles { envelope(profile()) }
        host.back()
        host.waitUntil { profiles() > before }
        val late = latch().also { host.holds["one"] = it }
        reply.countDown()
        host.waitUntil { profiles() > before + 1 }
        host.summaries["two"] = { summary(700, 900, 800) }
        host.signOut()
        host.open(ME)
        signIn("two")
        host.waitUntil { host.amounts() == OTHER }
        assertMe(OTHER, "新账号")
        host.settle()
        val (profiles, summaries) = profiles() to summaries()
        stale.countDown()
        late.countDown()
        host.quiet()
        assertEquals("不替新账号再取资料", profiles, profiles())
        assertEquals("不替新账号再取摘要", summaries, summaries())
        assertMe(OTHER, "迟到的资料之后")
        assertTrue("新账号还能补填", host.has(ENTRY_TAG))
    }

    private companion object {
        const val SOURCE = "About"
        const val ME = "Me"
        const val SUBMIT = "backfill.submit"
        const val ENTRY_TAG = "me.backfill"
        const val BOUND_LABEL = "邀请人：已绑定"
        const val UNBOUND_LABEL = "邀请人：未绑定"
        const val HOLD_S = 9L

        /** 转场走完、页面到了前台。 */
        const val SHOWN_MS = 1_000L

        /** 余额卡上依次是可提现、预估收益、其中已收货。 */
        val OLD = listOf("¥21", "¥47", "¥34")
        val NEW = listOf("¥38", "¥64", "¥51")
        val OTHER = listOf("¥7", "¥9", "¥8")

        fun bound() = envelope(profile("""{"eligible":false,"deadline_at":null}""", inviterBound = true))
    }
}
