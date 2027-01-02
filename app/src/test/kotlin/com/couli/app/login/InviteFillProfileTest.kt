package com.couli.app.login

import android.app.Application
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.login.PostLoginHost.Companion.BOUND
import com.couli.app.login.PostLoginHost.Companion.PAGE
import com.couli.app.login.PostLoginHost.Companion.envelope
import com.couli.app.login.PostLoginHost.Companion.profile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
 * 绑定成功后重新取一次本人资料（契约 bindInviter「fetches GET /v1/me again after success」、app-invite-backfill §4）。「邀请人：已绑定 / 未绑定」只照服务端
 * 说的写（BR-INV-18），每个账号只能绑一次（BR-INV-07）：还没重新取到时，不再写「未绑定」、不再给补填入口，也不替服务端先写「已绑定」。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@Suppress("TooManyFunctions") // 每种结果一条用例
class InviteFillProfileTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PostLoginHost(rule) }

    @After fun close() = host.close()

    private fun reads() = host.requested("GET /v1/me").size

    private fun signIn(account: String = "one") {
        host.loginData = """"is_new_user":false"""
        host.signIn(account = account)
    }

    /** 从「关于」页打开（这一页不取本人资料）。 */
    private fun openFromAbout() {
        host.start()
        host.open(SOURCE)
        signIn()
        host.open(PAGE)
        host.waitUntil { host.top() == PAGE && host.has(SUBMIT) }
        host.quiet()
    }

    /** 从「我的」的补填提示条打开：这时写着「未绑定」。 */
    private fun openFromMe() {
        host.watched += listOf(UNBOUND_LABEL, BOUND_LABEL, ENTRY)
        host.start()
        host.open(ME)
        signIn()
        host.waitUntil { host.has(ENTRY_TAG) }
        assertOpenToFill("绑定之前")
        rule.onNodeWithTag(ENTRY_TAG).performClick()
        host.waitUntil { host.top() == PAGE && host.has(SUBMIT) && !host.has(ENTRY_TAG) }
        host.quiet()
    }

    private fun assertOpenToFill(whenever: String) {
        assertEquals("$whenever：$UNBOUND_LABEL", 1, host.count(UNBOUND_LABEL))
        assertTrue("$whenever：有补填入口", host.has(ENTRY_TAG))
    }

    private fun submit() {
        rule.onNode(hasSetTextAction()).performTextReplacement(CODE)
        host.settle()
        rule.onNodeWithTag(SUBMIT).performClick()
    }

    /** 绑定成功，停在成功轻提示刚出现的那一帧；从这一刻起 GET /v1/me 回 [later]。 */
    private fun bind(later: () -> MockResponse = ::bound) {
        host.bindReply = {
            host.profiles["one"] = later
            envelope("{}")
        }
        submit()
        host.stopWhen { BOUND in host.seen }
        assertTrue("轻提示「$BOUND」", BOUND in host.seen)
    }

    // ---------------------------------------------------------------- 取几次、什么时候取

    /** 来源页自己不取资料：成功后也要取一次，只取一次；之后再进这一页不能再填。 */
    @Test fun theProfileIsReadOnceMoreAfterBinding() {
        openFromAbout()
        val before = reads()
        bind()
        host.afterToasts()
        host.waitUntil { host.top() == SOURCE }
        host.quiet()
        assertEquals("成功后重新取一次", before + 1, reads())
        host.open(PAGE)
        host.quiet()
        assertFalse("再进来不能再填", host.has(SUBMIT))
        assertEquals(1, host.binds().size)
    }

    /** 被拒绝不算绑定成功：「我的」照旧是未绑定，还能再补填。 */
    @Test fun aRefusalLeavesTheProfileAlone() {
        openFromMe()
        host.bindReply = { envelope("null", code = 30401) }
        submit()
        host.waitUntil { host.count("邀请码无效") > 0 }
        host.back()
        host.quiet()
        assertOpenToFill("没绑上")
    }

    // ---------------------------------------------------------------- 成功轻提示还在时

    @Test fun thePageStaysWhileTheToastShows() = staysWhileTheToastShows(::bound)

    @Test fun thePageStaysWhenTheReadFails() = staysWhileTheToastShows(::serverError)

    @Test fun thePageStaysWhenTheReadIsLimited() = staysWhileTheToastShows(::limited)

    /** 重新取到的资料（[later]）不把这一页换成「不能补填」：轻提示的一秒多里，填过的码和提示都在；之后才回来源页。 */
    private fun staysWhileTheToastShows(later: () -> MockResponse) {
        openFromAbout()
        val before = reads()
        bind(later)
        host.play(TOAST_MS) {
            assertEquals("还在这一页", PAGE, host.top())
            assertTrue("轻提示还在", host.has("backfill.bound"))
            assertEquals("填过的码还在", 1, host.count(CODE))
        }
        host.afterToasts()
        host.waitUntil { host.top() == SOURCE }
        host.quiet()
        assertEquals(listOf(SOURCE), host.stack())
        assertTrue("成功后重新取过", reads() > before)
    }

    // ---------------------------------------------------------------- 回到「我的」，还没重新取到

    /** 重新取资料的回包还没到：不写「未绑定」、没有补填入口，也不先写「已绑定」；到了才写「已绑定」。 */
    @Test fun meDoesNotSayUnboundWhileTheProfileIsOnItsWay() {
        openFromMe()
        val late = CountDownLatch(1)
        host.holds["one"] = late
        host.seen.clear()
        bind()
        host.afterToasts()
        host.waitUntil { host.top() == null }
        host.play(TOAST_MS)
        assertNothingIsClaimed("回包还没到")
        host.open(PAGE)
        host.play(TOAST_MS)
        assertFalse("回包还没到，再进来也不能再填", host.has(SUBMIT))
        host.back()
        late.countDown()
        host.quiet()
        assertBound()
        assertFalse("一直没写过「未绑定」", UNBOUND_LABEL in host.seen)
    }

    @Test fun meDoesNotSayUnboundAfterAServerError() = notReadAgain(later = ::serverError)

    @Test fun meDoesNotSayUnboundWithoutANetwork() = notReadAgain { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) }

    @Test fun meDoesNotSayUnboundWhenTheServerLimitsTheRead() = notReadAgain(later = ::limited)

    /** 绑定的那一刻本人资料正被限流，根本发不出去。 */
    @Test fun meDoesNotSayUnboundWhileReadsAreAlreadyLimited() =
        notReadAgain(beforeBinding = { rule.runOnUiThread { host.limitProfileReads() } }, later = ::bound)

    /** 重新取资料没取到（[later]）：不写「未绑定」、没有补填入口，从别处再进这一页也不能填；限流过去、又能取到时照服务端说的写「已绑定」。 */
    private fun notReadAgain(
        beforeBinding: () -> Unit = {},
        later: () -> MockResponse,
    ) {
        openFromMe()
        beforeBinding()
        host.seen.clear()
        bind(later)
        host.afterToasts()
        host.waitUntil { host.top() == null }
        host.quiet()
        assertNothingIsClaimed("没取到")
        host.open(PAGE)
        host.quiet()
        assertFalse("没取到，再进来也不能再填", host.has(SUBMIT))
        host.back()
        host.quiet()
        assertNothingIsClaimed("再回到「我的」")
        host.profiles["one"] = ::bound
        host.pass(LIMIT_OVER_MS)
        host.open(SOURCE)
        host.quiet()
        host.back()
        host.quiet()
        assertBound()
        assertEquals(1, host.binds().size)
    }

    /** 没重新取到时再进这一页：又取一次，还是没取到就说明并给【重试】；离开时还没取到的，离开后照样取完。 */
    @Test fun openingThePageAgainReadsAgain() {
        openFromAbout()
        bind(::serverError)
        host.afterToasts()
        host.waitUntil { host.top() == SOURCE }
        host.quiet()
        val before = reads()
        host.open(PAGE)
        host.quiet()
        assertEquals("再进来又取一次", before + 1, reads())
        assertEquals("说明没取到", 1, host.count(FAILED_TO_LOAD))
        val late = CountDownLatch(1)
        host.holds["one"] = late
        host.profiles["one"] = ::bound
        rule.onNodeWithText("重试").performClick()
        host.play(TOAST_MS)
        assertEquals("取的时候不说失败", 0, host.count(FAILED_TO_LOAD))
        host.back()
        late.countDown()
        host.quiet()
        assertEquals(before + 2, reads())
        host.open(PAGE)
        host.quiet()
        assertEquals("已经取到，不再取", before + 2, reads())
        assertEquals("说明已绑定", 1, host.count(BOUND))
        assertFalse(host.has(SUBMIT))
    }

    private fun assertNothingIsClaimed(whenever: String) {
        assertEquals("$whenever：停在「我的」", emptyList<String>(), host.stack())
        assertFalse("$whenever：不写「$UNBOUND_LABEL」", UNBOUND_LABEL in host.seen)
        assertFalse("$whenever：不给补填入口", ENTRY in host.seen)
        assertFalse("$whenever：服务端还没说，不写「$BOUND_LABEL」", BOUND_LABEL in host.seen)
    }

    private fun assertBound() {
        assertEquals(BOUND_LABEL, 1, host.count(BOUND_LABEL))
        assertEquals(0, host.count(UNBOUND_LABEL))
        assertFalse("没有补填入口", host.has(ENTRY_TAG))
    }

    // ---------------------------------------------------------------- 迟到的成功

    /** 回包到之前界面重建过（还是同一次登录）：资料一样要重新取，重建后的页面不再给填；那次成功不弹成功提示，也不替用户离开。 */
    @Test fun aSuccessThatArrivesAfterRebuildingStillRefreshesTheProfile() {
        openFromAbout()
        val before = reads()
        val late = holdTheReply { host.profiles["one"] = ::bound }
        submit()
        host.waitUntil { host.binds().isNotEmpty() }
        host.rebuild()
        assertEquals(PAGE, host.top())
        late.countDown()
        val staysQuietly = {
            assertFalse("不弹成功提示", host.has("backfill.bound"))
            assertEquals("不自动返回", listOf(SOURCE, PAGE), host.stack())
        }
        host.stopWhen {
            staysQuietly()
            reads() > before
        }
        host.play(LEFT_MS, staysQuietly)
        host.quiet()
        staysQuietly()
        assertEquals("成功后重新取一次", before + 1, reads())
        assertFalse("已经绑定，不再给填", host.has(SUBMIT))
        assertEquals("页面说明已绑定", 1, host.count(BOUND))
    }

    /** 换了人：上一个人的成功不动这个人的资料，也不替他再取一次。 */
    @Test fun aLateSuccessDoesNotTouchTheNextAccount() = lateForTheNextLogin("two")

    /** 同一个账号退出后重新登录，也算另一次登录。 */
    @Test fun aLateSuccessDoesNotTouchTheNextLoginOfTheSameAccount() = lateForTheNextLogin("one")

    private fun lateForTheNextLogin(account: String) {
        openFromMe()
        val late = holdTheReply()
        submit()
        host.waitUntil { host.binds().isNotEmpty() }
        host.signOut()
        host.open(ME)
        signIn(account)
        host.waitUntil { host.has(ENTRY_TAG) }
        assertOpenToFill("新登录")
        val before = reads()
        late.countDown()
        host.quiet()
        assertEquals("不替新登录再取", before, reads())
        assertOpenToFill("迟到的成功之后")
        assertFalse(BOUND in host.seen)
    }

    private fun holdTheReply(onReply: () -> Unit = {}): CountDownLatch {
        val late = CountDownLatch(1).also { host.holds["bind"] = it }
        host.bindReply = {
            late.await(HOLD_S, TimeUnit.SECONDS)
            onReply()
            envelope("{}")
        }
        return late
    }

    private companion object {
        const val SOURCE = "About"
        const val ME = "Me"
        const val CODE = "K7M2QX"
        const val SUBMIT = "backfill.submit"
        const val ENTRY_TAG = "me.backfill"
        const val ENTRY = "有邀请码？可以补填"
        const val UNBOUND_LABEL = "邀请人：未绑定"
        const val BOUND_LABEL = "邀请人：已绑定"
        const val FAILED_TO_LOAD = "获取失败，请稍后重试"
        const val HOLD_S = 9L

        /** 成功轻提示停 1.5 秒，这里看它还在的那一段。 */
        const val TOAST_MS = 1_200L

        /** 成功轻提示、自动返回、退场动画都早该走完了。 */
        const val LEFT_MS = 3_000L

        /** 本人资料的限流（一分钟）过去了。 */
        const val LIMIT_OVER_MS = 61_000L

        fun bound() = envelope(profile("""{"eligible":false,"deadline_at":null}""", inviterBound = true))

        fun serverError(): MockResponse = MockResponse().setResponseCode(500)

        fun limited() = envelope("null", code = 42901)
    }
}
