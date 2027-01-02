package com.couli.app.login

import android.app.Application
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.login.PostLoginHost.Companion.BOUND
import com.couli.app.login.PostLoginHost.Companion.DELETION
import com.couli.app.login.PostLoginHost.Companion.PAGE
import com.couli.app.login.PostLoginHost.Companion.envelope
import com.couli.app.login.PostLoginHost.Companion.profile
import com.couli.feature.me.MeTags
import java.util.concurrent.CountDownLatch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 绑定成功后重新取的那一次本人资料（app-invite-backfill §4）还没回来时，别的页面也来读：由那一页接替，没取完就一直显示在取，那一页随后离开也照样取完。
 * 取完只更新资料，不替已经离开的页面返回、提示或提交。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
class InviteFillRereadTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PostLoginHost(rule) }

    @After fun close() = host.close()

    private fun reads() = host.requested("GET /v1/me").size

    private fun holdProfiles() = CountDownLatch(1).also { host.holds["one"] = it }

    /** 已有账号登录后停在 [source]。 */
    private fun signInAt(source: String) {
        host.start()
        host.open(source)
        host.loginData = """"is_new_user":false"""
        host.signIn()
    }

    /** 在 [source] 上打开「填写邀请码」绑定成功，轻提示收起后自己回到 [source]；重新取的资料扣着，放行后是已绑定。 */
    private fun bindFrom(source: String): CountDownLatch {
        host.open(PAGE)
        host.waitUntil { host.top() == PAGE && host.has(SUBMIT) }
        host.quiet()
        val before = reads()
        val late = holdProfiles()
        host.bindReply = {
            host.profiles["one"] = ::bound
            envelope("{}")
        }
        rule.onNode(hasSetTextAction()).performTextReplacement("K7M2QX")
        host.settle()
        rule.onNodeWithTag(SUBMIT).performClick()
        host.stopWhen { BOUND in host.seen && reads() > before }
        assertEquals("成功后重新取一次", before + 1, reads())
        host.afterToasts()
        host.waitUntil { host.top() == source.takeIf { it != ME } }
        return late
    }

    /** 再进「填写邀请码」：直接说明已经绑定，不用再取。 */
    private fun assertTheProfileWasKept() {
        val before = reads()
        host.open(PAGE)
        host.quiet()
        assertEquals("资料已经取到，不再取", before, reads())
        assertEquals("说明已绑定", 1, host.count(BOUND))
        assertFalse("不再给填", host.has(SUBMIT))
    }

    // ---------------------------------------------------------------- 「我的」下拉刷新的圈

    /** 用户自己下拉：从发出到取到一直转，取到就收。 */
    @Test fun pullingMeDownSpinsUntilTheProfileArrives() {
        signInAt(ME)
        host.waitUntil { host.has(ENTRY_TAG) }
        host.quiet()
        assertFalse("没有在取", host.spinning())
        val before = reads()
        val late = holdProfiles()
        rule.onNodeWithTag(MeTags.ME_SCROLL).performTouchInput { swipeDown() }
        host.waitUntil { reads() > before }
        assertEquals("下拉取一次", before + 1, reads())
        host.play(SHOWN_MS) { assertTrue("还没取到，一直转", host.spinning()) }
        late.countDown()
        host.quiet()
        assertFalse("取到就收", host.spinning())
    }

    /** 绑定成功后那次还没回来就回到「我的」，由它接替：照样一直转；这时再进「填写邀请码」说正在加载，不说失败，也不另取。 */
    @Test fun meKeepsSpinningWhenItTakesOverTheReread() {
        signInAt(ME)
        host.waitUntil { host.has(ENTRY_TAG) }
        val before = reads()
        val late = bindFrom(ME)
        host.waitUntil { reads() > before + 1 }
        host.play(SHOWN_MS)
        host.play(SHOWN_MS) { assertTrue("还没取到，一直转", host.spinning()) }
        val asked = reads()
        host.open(PAGE)
        host.play(SHOWN_MS) { assertEquals("不说失败", 0, host.count(FAILED_TO_LOAD)) }
        assertEquals("正在加载", 1, host.count(LOADING))
        assertEquals("已经在取，不另取", asked, reads())
        host.back()
        late.countDown()
        host.quiet()
        assertFalse("取到就收", host.spinning())
        assertTheProfileWasKept()
    }

    // ---------------------------------------------------------------- 接替的页面随后离开

    @Test fun settingsLeftDuringTheRereadOnlyUpdatesTheProfile() = leftDuringTheReread("Settings")

    @Test fun theDeletionPageLeftDuringTheRereadOnlyUpdatesTheProfile() {
        host.deletionPage = true
        leftDuringTheReread(DELETION)
    }

    /** [page] 接替后马上离开，资料才到：屏幕上什么都不变、不多退也不打开页面、不提交；资料已经更新。 */
    private fun leftDuringTheReread(page: String) {
        signInAt(SOURCE)
        val late = bindFrom(SOURCE)
        val before = reads()
        host.open(page)
        host.waitUntil { reads() > before }
        assertTrue("$page 也来取", reads() > before)
        assertEquals(listOf(SOURCE, page), host.stack())
        host.back()
        host.play(SHOWN_MS)
        val (shown, sent, asked) = Triple(host.texts(), host.submissions(), reads())
        late.countDown()
        host.play(LONG_ENOUGH_MS) {
            assertEquals("停在来源页", listOf(SOURCE), host.stack())
            assertEquals("屏幕上什么都不变", shown, host.texts())
        }
        host.quiet()
        assertEquals("不提交", sent, host.submissions())
        assertEquals("只绑定过一次", 1, host.binds().size)
        assertEquals("不再取", asked, reads())
        assertTheProfileWasKept()
    }

    private companion object {
        const val SOURCE = "About"
        const val ME = "Me"
        const val SUBMIT = "backfill.submit"
        const val ENTRY_TAG = "me.backfill"
        const val LOADING = "正在加载…"
        const val FAILED_TO_LOAD = "获取失败，请稍后重试"

        /** 转场走完、页面到了前台。 */
        const val SHOWN_MS = 1_000L

        /** 提示、自动返回、退场动画都早该走完了。 */
        const val LONG_ENOUGH_MS = 3_000L

        fun bound() = envelope(profile("""{"eligible":false,"deadline_at":null}""", inviterBound = true))
    }
}
