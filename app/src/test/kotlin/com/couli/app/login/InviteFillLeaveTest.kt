package com.couli.app.login

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.login.PostLoginHost.Companion.BOUND
import com.couli.app.login.PostLoginHost.Companion.LOOSE
import com.couli.app.login.PostLoginHost.Companion.PAGE
import com.couli.app.login.PostLoginHost.Companion.envelope
import com.couli.app.login.PostLoginHost.Companion.newAccount
import com.couli.app.login.PostLoginHost.Companion.profile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 离开「填写邀请码」只退这一页、只退一次：成功轻提示后回来源页（BR-INV-03 细则「登录成功后的新号步骤」、app-invite-backfill §1），用户抢先离开、连点、
 * 或上面又打开了别的页，都不多退一页。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
class InviteFillLeaveTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PostLoginHost(rule) }

    @After fun close() = host.close()

    private fun start(login: String) {
        host.start()
        host.open(SOURCE)
        host.loginData = login
        host.signIn()
    }

    /** 新号登录后打开的那一页（有【跳过】），下面是来源页。 */
    private fun openAfterLogin() {
        start(newAccount())
        host.waitUntil { host.top() == PAGE && host.has("backfill.submit") }
        host.play(ENTERED_MS)
        assertEquals(listOf(SOURCE, PAGE), host.stack())
    }

    /** 已有账号自己打开的同一页（左上返回），下面是来源页。 */
    private fun openByUser(ready: String = "backfill.submit") {
        start(EXISTING)
        host.open(PAGE)
        host.waitUntil { host.top() == PAGE && host.has(ready) }
        host.play(ENTERED_MS)
        assertEquals(listOf(SOURCE, PAGE), host.stack())
    }

    /** 点【确认绑定】绑定成功，停在成功轻提示刚出现的那一帧；从这时起服务端说已经绑定。 */
    private fun bind() {
        host.bindReply = {
            host.profiles["one"] = { envelope(profile(CLOSED, inviterBound = true)) }
            envelope("{}")
        }
        rule.onNode(hasSetTextAction()).performTextReplacement("K7M2QX")
        host.settle()
        rule.onNodeWithTag("backfill.submit").performClick()
        host.stopWhen { BOUND in host.seen }
        assertTrue("轻提示「$BOUND」", BOUND in host.seen)
    }

    /** 此刻的点击回调：界面来不及变时用户点到的就是它。 */
    private fun press(button: SemanticsMatcher): () -> Unit {
        val action =
            checkNotNull(
                rule
                    .onNode(button and hasClickAction())
                    .fetchSemanticsNode()
                    .config[SemanticsActions.OnClick]
                    .action,
            )
        return { action() }
    }

    private fun assertBackAtTheSource(why: String) {
        host.play(LONG_ENOUGH_MS)
        assertEquals(why, listOf(SOURCE), host.stack())
    }

    // ---------------------------------------------------------------- 成功轻提示还在时用户自己先离开

    @Test fun skippingJustBeforeTheAutomaticReturnGoesBackOnce() {
        openAfterLogin()
        bind()
        host.play(ALMOST_MS)
        rule.runOnUiThread(press(SKIP))
        assertBackAtTheSource("只退这一页，来源页还在")
    }

    @Test fun theBackButtonJustBeforeTheAutomaticReturnGoesBackOnce() {
        openByUser()
        bind()
        host.play(ALMOST_MS)
        rule.runOnUiThread(press(BACK))
        assertBackAtTheSource("只退这一页，来源页还在")
    }

    @Test fun theSystemBackJustBeforeTheAutomaticReturnGoesBackOnce() {
        openByUser()
        bind()
        host.play(ALMOST_MS)
        host.back()
        assertBackAtTheSource("只退这一页，来源页还在")
    }

    // ---------------------------------------------------------------- 连点

    @Test fun tappingSkipQuicklyGoesBackOnce() {
        openAfterLogin()
        val skip = press(SKIP)
        rule.runOnUiThread { repeat(3) { skip() } }
        assertBackAtTheSource("连点三下【跳过】")
        assertTrue("跳过不绑定", host.binds().isEmpty())
    }

    @Test fun tappingBackQuicklyGoesBackOnce() {
        openByUser()
        val back = press(BACK)
        rule.runOnUiThread { repeat(3) { back() } }
        assertBackAtTheSource("连点三下返回")
    }

    @Test fun aTapAfterTheSystemBackDoesNotCloseTheSource() {
        openAfterLogin()
        host.back(then = press(SKIP))
        assertBackAtTheSource("系统返回之后又点到【跳过】")
    }

    /** 不能补填时的占位页也一样。 */
    @Test fun tappingBackQuicklyOnTheUnavailablePageGoesBackOnce() {
        host.profiles["one"] = { envelope(profile(CLOSED)) }
        start(EXISTING)
        host.open(PAGE)
        host.quiet()
        assertEquals(listOf(SOURCE, PAGE), host.stack())
        assertFalse(host.has("backfill.submit"))
        host.play(ENTERED_MS)
        val back = press(BACK)
        rule.runOnUiThread { repeat(3) { back() } }
        assertBackAtTheSource("占位页上连点三下返回")
    }

    // ---------------------------------------------------------------- 成功轻提示还在时上面打开了别的页

    @Test fun aPageOpenedJustBeforeTheAutomaticReturnStays() {
        openByUser()
        bind()
        host.play(ALMOST_MS)
        host.open(OTHER)
        host.play(LONG_ENOUGH_MS)
        assertEquals("刚打开的那一页不被退掉", OTHER, host.top())
        assertTrue("来源页还在：${host.stack()}", host.stack().first() == SOURCE)
    }

    /** 关掉上面那一页之后回到的是已经绑定成功的这一页：不再给填，自己回来源页，也只退自己。 */
    @Test fun comingBackToTheBoundPageLeavesIt() {
        openByUser()
        bind()
        host.open(SOURCE)
        host.play(LONG_ENOUGH_MS)
        assertEquals("上面那一页还在", listOf(SOURCE, PAGE, SOURCE), host.stack())
        host.back()
        host.play(LONG_ENOUGH_MS)
        assertFalse("不再给填", host.has("backfill.submit"))
        assertEquals("自己回来源页", listOf(SOURCE), host.stack())
        assertEquals(1, host.binds().size)
    }

    // ---------------------------------------------------------------- 先被盖住，后绑定成功

    /** 上面那一页正在盖上来、这一页还没退干净时成功才到：回来后不替用户离开。 */
    @Test fun aSuccessWhileBeingCoveredDoesNotCloseThePageOnReturn() =
        coveredBeforeTheSuccess(
            arrive = ::arriveDuringTheTransition,
            comeBack = {
                host.play(LONG_ENOUGH_MS)
                assertEquals("上面那一页还在", listOf(SOURCE, PAGE, SOURCE), host.stack())
                host.back()
            },
        )

    /** 同上，用户在转场走完之前就回来了。 */
    @Test fun aSuccessWhileBeingCoveredDoesNotCloseThePageOnAQuickReturn() =
        coveredBeforeTheSuccess(arrive = ::arriveDuringTheTransition, comeBack = { host.back() })

    /** 已经完全盖住之后成功才到，也一样。 */
    @Test fun aSuccessAfterBeingCoveredDoesNotCloseThePageOnReturn() =
        coveredBeforeTheSuccess(
            arrive = { late, arrived ->
                host.play(LONG_ENOUGH_MS)
                assertFalse("已经完全盖住", host.has("backfill.submit"))
                late.countDown()
                host.waitUntil(condition = arrived)
            },
            comeBack = { host.back() },
        )

    /** 提交后打开别的页，[arrive] 时成功才到，再 [comeBack]：资料照样重新取一次，不再给填，停在这一页由用户自己返回。 */
    private fun coveredBeforeTheSuccess(
        arrive: (late: CountDownLatch, arrived: () -> Boolean) -> Unit,
        comeBack: () -> Unit,
    ) {
        openByUser()
        val reads = host.requested(PROFILE).size
        val late = CountDownLatch(1).also { host.holds["bind"] = it }
        host.bindReply = {
            late.await(HOLD_S, TimeUnit.SECONDS)
            host.profiles["one"] = { envelope(profile(CLOSED, inviterBound = true)) }
            envelope("{}")
        }
        rule.onNode(hasSetTextAction()).performTextReplacement("K7M2QX")
        host.settle()
        rule.onNodeWithTag("backfill.submit").performClick()
        host.waitUntil { host.binds().isNotEmpty() }
        host.open(SOURCE)
        assertEquals("先被盖住", listOf(SOURCE, PAGE, SOURCE), host.stack())
        arrive(late) { host.requested(PROFILE).size > reads }
        assertEquals("成功到了，重新取资料", reads + 1, host.requested(PROFILE).size)
        comeBack()
        host.play(LONG_ENOUGH_MS)
        assertEquals("不替用户离开", listOf(SOURCE, PAGE), host.stack())
        rule.onAllNodes(hasTestTag("backfill.submit") and isEnabled()).assertCountEquals(0)
        rule.onAllNodes(hasSetTextAction() and isEnabled()).assertCountEquals(0)
        assertEquals("页面说明已绑定", 1, host.count(BOUND))
        assertFalse("成功轻提示不留在屏上", host.has("backfill.bound"))
        assertEquals("只取一次", reads + 1, host.requested(PROFILE).size)
        assertEquals(1, host.binds().size)
        rule.runOnUiThread(press(BACK))
        assertBackAtTheSource("用户自己返回")
    }

    private fun arriveDuringTheTransition(
        late: CountDownLatch,
        arrived: () -> Boolean,
    ) {
        assertTrue("转场还没走完", host.has("backfill.submit"))
        late.countDown()
        host.waitFrozen(condition = arrived)
        assertTrue("成功到的时候还在转场", host.has("backfill.submit"))
    }

    // ---------------------------------------------------------------- 认不出自己是回退栈里的哪一页

    /** 说不准最上面是不是自己，就不退，免得退掉别的页。 */
    @Test fun withoutItsOwnEntryBackClosesNothing() {
        openLoose()
        rule.runOnUiThread(press(BACK and hasAnyAncestor(hasTestTag(LOOSE))))
        assertBackAtTheSource("点返回，来源页还在")
    }

    @Test fun withoutItsOwnEntryASuccessClosesNothing() {
        openLoose()
        bind()
        assertBackAtTheSource("绑定成功之后，来源页还在")
    }

    private fun openLoose() {
        start(EXISTING)
        host.showLoose(PAGE)
        host.waitUntil { host.has("backfill.submit") }
        host.play(ENTERED_MS)
        assertEquals(listOf(SOURCE), host.stack())
    }

    private companion object {
        const val PROFILE = "GET /v1/me"
        const val HOLD_S = 9L
        const val SOURCE = "About"
        const val OTHER = "Settings"
        const val EXISTING = """"is_new_user":false"""
        const val CLOSED = """{"eligible":false,"deadline_at":null}"""
        val SKIP = hasText("跳过")
        val BACK = hasContentDescription("返回")

        /** 进场动画走完。 */
        const val ENTERED_MS = 1_000L

        /** 成功轻提示停 1.5 秒，走到自动返回之前一点点。 */
        const val ALMOST_MS = 1_350L

        /** 自动返回、各页的退场动画都早该走完了。 */
        const val LONG_ENOUGH_MS = 3_000L
    }
}
