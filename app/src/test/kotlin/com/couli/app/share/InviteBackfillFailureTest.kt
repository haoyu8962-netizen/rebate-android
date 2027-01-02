package com.couli.app.share

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.me.MeVisualAnnouncementProbe
import com.couli.app.me.MeVisualFixtures
import com.couli.core.designsystem.LocalCouliAnnouncer
import com.couli.core.network.ApiResult
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 输入框下的那行原因：5xxxx 的通用句后面带 trace_id 后 6 位、其他错误码不带（BR-TEXT-14 正文与表 A）；每次出现读屏立即读一遍，同一句再出现也再读
 * （app-invite-backfill §6）。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
class InviteBackfillFailureTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PromotionFixture(rule) }
    private val spoken = MeVisualAnnouncementProbe(rule)

    @After fun close() = host.close()

    private fun launch() {
        host.start(BACKFILL)
        host.show {
            CompositionLocalProvider(LocalCouliAnnouncer provides spoken.announcer) {
                InviteBackfillRoute(host.access, host.clipboard.clipboard::pasteForInvite) {}
            }
        }
    }

    private fun fail(
        code: Int,
        trace: String? = TRACE,
    ) {
        host.api.reply = { (MeVisualFixtures.failure(code) as ApiResult.Failure).copy(traceId = trace) }
    }

    private fun type(text: String) = rule.onNode(hasSetTextAction()).performTextReplacement(text)

    private fun submit() {
        rule.onNodeWithTag("backfill.submit").performClick()
        rule.waitForIdle()
    }

    private fun times(words: String): Int = spoken.messages.count { words in it }

    private fun assertNoTrace() = rule.onAllNodesWithText("（a", substring = true).assertCountEquals(0)

    // ---------------------------------------------------------------- 排查码

    /** 50001、50401，以及字典里没有的其他 5xxxx。 */
    @Test fun aServerErrorEndsWithTheLastSixOfTheTrace() {
        launch()
        listOf(50001, 50401, 59999).forEach { code ->
            fail(code)
            type("K7M2QX")
            submit()
            rule.onNodeWithText("$GENERIC（a1b2c3）").assertExists()
            type("K7M2QY")
            assertNoTrace()
        }
    }

    @Test fun aShortTraceIsShownWhole() {
        launch()
        fail(50001, trace = "abc")
        type("K7M2QX")
        submit()
        rule.onNodeWithText("$GENERIC（abc）").assertExists()
    }

    /** 服务端没给 trace_id：只有那一句，没有空括号。 */
    @Test fun withoutATraceThereAreNoBrackets() {
        launch()
        listOf(null, "").forEach { trace ->
            fail(50001, trace)
            type("K7M2QX")
            submit()
            rule.onNodeWithText(GENERIC).assertExists()
            type("K7M2QY")
        }
    }

    /** 其他错误码不带，也不留上一次的。 */
    @Test fun otherRefusalsCarryNoTrace() {
        launch()
        fail(50001)
        type("K7M2QX")
        submit()
        mapOf(
            30401 to "邀请码无效",
            30402 to "已绑定邀请人，不能重复绑定",
            30403 to "不能绑定该邀请人",
            30404 to "已超过补填邀请码的期限",
            30408 to "邀请活动暂停",
            30409 to "已有订单、找回申请或邀请记录，不能补填或修改邀请人",
            // 字典里没有的其他码
            49999 to null,
            // 限流之后按钮停一会儿，放在最后
            42901 to "操作太频繁，请稍后再试",
        ).entries.forEachIndexed { index, (code, words) ->
            fail(code)
            submit()
            assertEquals("$code 真的提交了", index + 2, host.sent("bindInviter").size)
            if (words != null) rule.onNodeWithText(words).assertExists()
            assertNoTrace()
        }
    }

    /** 服务端出错之后改成认不出的码：本机判的「邀请码无效」不带上一次的排查码。 */
    @Test fun aLocalRefusalCarriesNoTrace() {
        launch()
        fail(50001)
        type("K7M2QX")
        submit()
        type("K7M2QO")
        submit()
        rule.onNodeWithText("邀请码无效").assertExists()
        assertNoTrace()
        assertEquals(1, host.sent("bindInviter").size)
    }

    // ---------------------------------------------------------------- 读屏

    /** 出现时读一遍，停在那里不重复读；改动输入后红字收起，不再读。 */
    @Test fun aRefusalIsReadOutOnce() {
        launch()
        fail(30401)
        type("K7M2QX")
        assertEquals("提交之前", 0, times("邀请码无效"))
        submit()
        assertEquals("出现时读一遍", 1, times("邀请码无效"))
        rule.mainClock.advanceTimeBy(3_000)
        type("K7M2QY")
        rule.waitForIdle()
        assertEquals("不重复读", 1, times("邀请码无效"))
    }

    /** 同一个码再点一次、又是同一句：再读一遍，回包快慢都一样。 */
    @Test fun theSameRefusalIsReadOutAgain() {
        launch()
        fail(30403)
        type("K7M2QX")
        submit()
        assertEquals("第一次", 1, times("不能绑定该邀请人"))
        submit()
        assertEquals("马上又被拒绝", 2, times("不能绑定该邀请人"))
        val reply = CompletableDeferred<Unit>().also { host.hold = it }
        submit()
        assertEquals("等回包时不读", 2, times("不能绑定该邀请人"))
        rule.runOnUiThread { reply.complete(Unit) }
        rule.waitForIdle()
        assertEquals("过一会儿又被拒绝", 3, times("不能绑定该邀请人"))
        assertEquals(3, host.sent("bindInviter").size)
    }

    /** 认不出的码没有发请求，原因一样读，再点再读。 */
    @Test fun aLocalRefusalIsReadOutEachTime() {
        launch()
        type("K7M2QO")
        submit()
        assertEquals(1, times("邀请码无效"))
        submit()
        assertEquals(2, times("邀请码无效"))
        assertTrue(host.sent("bindInviter").isEmpty())
    }

    /** 读的和看到的是同一句，排查码也读。 */
    @Test fun theTraceIsReadOutToo() {
        launch()
        fail(50001)
        type("K7M2QX")
        submit()
        assertEquals(spoken.messages.toString(), 1, times("$GENERIC（a1b2c3）"))
    }

    private companion object {
        const val TRACE = "trace-000-a1b2c3"
        const val GENERIC = "出了点问题，请稍后再试"
    }
}
