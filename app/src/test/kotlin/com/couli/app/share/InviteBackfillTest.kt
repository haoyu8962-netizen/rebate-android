package com.couli.app.share

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.me.MeVisualFixtures
import com.couli.core.clipboard.ClipRead
import com.couli.core.me.MeJson
import com.couli.core.me.canBackfill
import com.couli.core.me.promotionEntries
import com.couli.generated.DefaultTexts
import kotlinx.serialization.json.JsonNull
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

/** 填写邀请码页（design/specs/app-invite-backfill.md、BR-INV-02 / 03 / 04 / 07）：写邀请关系，确认前一个请求都不发。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
class InviteBackfillTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PromotionFixture(rule) }
    private var left = 0

    @After fun close() = host.close()

    private fun launch(vararg changes: Pair<String, kotlinx.serialization.json.JsonElement>) {
        host.start(BACKFILL, host.profile(*changes))
        host.show { InviteBackfillRoute(host.access, host.clipboard.clipboard::pasteForInvite) { left++ } }
    }

    /** 服务端错误码对应的那句话；带变量的句子（50001 的排查码）页面上没有值可填，显示的是不带变量的那一句。 */
    private fun words(code: Int): String {
        val text = checkNotNull(DefaultTexts.text("error.$code"))
        return if ("{" in text) checkNotNull(DefaultTexts.fallback("error.$code")) else text
    }

    private fun type(text: String) = rule.onNode(hasSetTextAction()).performTextReplacement(text)

    private fun submit() {
        rule.onNodeWithTag("backfill.submit").performClick()
        rule.onNodeWithText("确认邀请人").assertExists()
        rule.onAllNodesWithText("确认绑定")[1].performClick()
        rule.waitForIdle()
    }

    /** 负责人 2026-10-19：App 内填写邀请码页不显示告知句、截止时间和规则说明。 */
    @Test fun theNoticeAndTheDeadlineAreNotShown() {
        launch()
        type("K7M2QX")
        rule.onNodeWithTag("backfill.submit").performClick()
        listOf("invite.notice_inviter", "invite.before_buy_tip").forEach { key ->
            val words = DefaultTexts.text(key).orEmpty()
            assertTrue(words.isNotBlank())
            rule.onNodeWithText(words, substring = true).assertDoesNotExist()
        }
        listOf("2040", "01-04", "20:00", "通知").forEach { rule.onNodeWithText(it, substring = true).assertDoesNotExist() }
    }

    @Test fun nothingIsSentBeforeTheSecondConfirmation() {
        launch()
        rule.onNodeWithTag("backfill.submit").assertIsNotEnabled()
        type("ｋ７ Ｍ２qＸ")
        rule.onNodeWithTag("backfill.submit").assertIsEnabled().performClick()
        rule.onNodeWithText("K7M2QX", substring = true).assertExists()
        rule.onNodeWithText("返回修改").performClick()
        assertTrue(host.sent("bindInviter").isEmpty())
        submit()
        val call = host.sent("bindInviter").single()
        assertEquals("""{"invite_code":"K7M2QX"}""", call.body)
        assertEquals(
            host.env
                .identity()
                .account,
            call.expectedAccount,
        )
        assertFalse(call.idempotencyKey.isNullOrBlank())
    }

    /** 成功：轻提示后回来源页，不停在结果页；停留期间不能再交一次。 */
    @Test fun successShowsAToastAndGoesBackOnce() {
        rule.mainClock.autoAdvance = true
        launch()
        type("K7M2QX")
        rule.onNodeWithTag("backfill.submit").performClick()
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.onAllNodesWithText("确认绑定")[1].performSemanticsAction(SemanticsActions.OnClick)
        // 时钟停着：先等回包送达，再走几帧把轻提示画出来；1.5 秒后的自动返回要等下面再拨时钟
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithTag("backfill.bound").assertExists()
        rule.onNodeWithTag("backfill.submit").assertIsNotEnabled()
        assertEquals(0, left)
        rule.mainClock.advanceTimeBy(5_000)
        assertEquals(1, left)
        assertEquals(1, host.sent("bindInviter").size)
    }

    /** 每个拒绝原因都写在输入框下面，保留已填的码，改动后红字消失；重填用新的幂等键。 */
    @Test fun everyRefusalExplainsItselfUnderTheField() {
        launch()
        val keys = mutableListOf<String?>()
        listOf(30401, 30402, 30403, 30404, 30408, 30409, 50001).forEach { code ->
            host.api.reply = { MeVisualFixtures.failure(code) }
            type("K7M2QX")
            submit()
            rule.onNodeWithText(words(code), substring = true).assertExists()
            rule.onNodeWithText("K7M2QX").assertExists()
            keys += host.sent("bindInviter").last().idempotencyKey
            type("K7M2QY")
            rule.onNodeWithText(words(code), substring = true).assertDoesNotExist()
        }
        assertEquals(keys.size, keys.toSet().size)
        assertEquals(0, left)
    }

    /** 没收到回包时重试同一个码沿用同一个键，不会绑两次。 */
    @Test fun aLostReplyKeepsTheSameKey() {
        launch()
        host.api.reply = { MeVisualFixtures.offline() }
        type("K7M2QX")
        submit()
        submit()
        val (first, second) = host.sent("bindInviter").map { it.idempotencyKey }
        assertEquals(first, second)
        type("K7M2QY")
        submit()
        assertNotEquals(first, host.sent("bindInviter").last().idempotencyKey)
    }

    @Test fun rateLimitStopsTheButtonAndTheRequest() {
        launch()
        host.api.reply = { MeVisualFixtures.failure(42901) }
        type("K7M2QX")
        submit()
        rule.onNodeWithTag("backfill.submit").assertIsNotEnabled()
        assertTrue(host.deps.gates.invite.active)
        assertEquals(1, host.sent("bindInviter").size)
    }

    /** 只在用户点【粘贴】时读剪贴板；认不出来时提示，不清掉已经填的内容（BR-INV-04）。 */
    @Test fun pasteReadsOnceAndNeverClearsTheField() {
        launch()
        val system = host.clipboard.system
        assertEquals(0, system.reads)
        system.content = ClipRead.Text("来凑狸吧，邀请码：k7m2qx，一起省")
        rule.onNodeWithTag("backfill.paste").performClick()
        assertEquals(1, system.reads)
        rule.onNodeWithText("K7M2QX").assertExists()
        system.content = ClipRead.Text("今天天气不错")
        rule.onNodeWithTag("backfill.paste").performClick()
        rule.onNodeWithText("未识别到邀请码", substring = true).assertExists()
        rule.onNodeWithText("K7M2QX").assertExists()
        assertTrue(host.sent("bindInviter").isEmpty())
        rule.onNodeWithText("今天天气不错", substring = true).assertDoesNotExist()
    }

    @Test fun anUnboundPhoneIsExplainedWithoutARequest() {
        launch("phone_bound" to JsonPrimitive(false))
        type("K7M2QX")
        rule.onNodeWithTag("backfill.submit").performClick()
        rule.onNodeWithText("请先绑定手机号", substring = true).assertExists()
        assertTrue(host.sent("bindInviter").isEmpty())
    }

    /** 过没过期由服务端的时钟说了算（BR-INV-07）：手机时间走到截止时刻之后，照样能提交，服务端回 30404 才提示过期。 */
    @Test fun thePhoneClockNeverDecidesTheDeadline() {
        launch()
        host.now =
            java.time.OffsetDateTime
                .parse("2040-01-05T20:00:00+08:00")
                .toInstant()
                .toEpochMilli()
        val expired = checkNotNull(DefaultTexts.text("error.30404"))
        type("K7M2QX")
        rule.onNodeWithTag("backfill.submit").performClick()
        rule.onNodeWithText(expired, substring = true).assertDoesNotExist()
        rule.onNodeWithText("确认邀请人").assertExists()
        host.api.reply = { MeVisualFixtures.failure(30404) }
        rule.onAllNodesWithText("确认绑定")[1].performClick()
        rule.waitForIdle()
        assertEquals(1, host.sent("bindInviter").size)
        rule.onNodeWithText(expired, substring = true).assertExists()
    }

    /** 绑定成功回到「我的」会重取资料（「我的」每次回到前台都取一次）：重取到已绑定后入口没有了，这一页也进不来。 */
    @Test fun afterTheNextReadTheEntryIsGone() {
        launch()
        type("K7M2QX")
        submit()
        assertEquals(1, host.sent("bindInviter").size)
        val bound =
            host.profile(
                "inviter_bound" to JsonPrimitive(true),
                "invite_backfill" to PromotionFixture.json("""{"eligible":false,"deadline_at":null}"""),
            )
        host.api.reply = { MeVisualFixtures.ok(bound) }
        rule.runOnUiThread {
            host.access.refresh()
            assertFalse(host.access.allows(BACKFILL))
            assertTrue(host.access.entries().none { it.route == BACKFILL })
        }
    }

    @Test fun anotherAccountCannotConfirmTheOldCode() {
        launch()
        type("K7M2QX")
        rule.onNodeWithTag("backfill.submit").performClick()
        rule.runOnUiThread {
            host.env.identityFlow.value =
                host.env
                    .identity()
                    .copy(epoch = 2)
        }
        rule.onAllNodesWithText("确认绑定")[1].performClick()
        assertTrue(host.sent("bindInviter").isEmpty())
    }

    /**
     * 入口：只有服务端说还能补填、且还没绑定时才有（BR-INV-07）。未满 18 岁的本人只少「分享赚」「邀请好友」两个入口（BR-INV-19），
     * 收益看板照旧跟服务端开关走，补填照旧跟服务端给的资格走。
     */
    @Test fun theEntryFollowsTheServer() {
        val routes = setOf(BACKFILL, "InviteShare", HUB, "ProductShare", "Earnings")
        val open = checkNotNull(MeJson.me(host.profile()))
        assertTrue(open.canBackfill())
        assertEquals(listOf(HUB, "InviteShare", "Earnings", BACKFILL), open.promotionEntries(routes, true).map { it.route })
        val bound = checkNotNull(MeJson.me(host.profile("inviter_bound" to JsonPrimitive(true))))
        assertFalse(bound.canBackfill())
        val closed =
            host.profile("invite_backfill" to PromotionFixture.json("""{"eligible":false,"deadline_at":null}"""))
        assertFalse(checkNotNull(MeJson.me(closed)).canBackfill())
        val minor = checkNotNull(MeJson.me(host.profile("invite_code" to JsonNull, "invite_blocked_reason" to JsonPrimitive("self_minor"))))
        assertEquals(listOf("Earnings", BACKFILL), minor.promotionEntries(routes, true).map { it.route })
        assertEquals(listOf(BACKFILL), minor.promotionEntries(routes, false).map { it.route })
        val minorBound =
            host.profile("inviter_bound" to JsonPrimitive(true), "invite_blocked_reason" to JsonPrimitive("self_minor"))
        assertTrue(checkNotNull(MeJson.me(minorBound)).promotionEntries(routes, null).isEmpty())
        assertEquals(listOf("InviteShare"), open.promotionEntries(setOf("InviteShare"), null).map { it.route })
        assertNull(normalizedInvite("K7M2QO"))
        assertEquals("K7M2QX", normalizedInvite("Ｋ７M‍2 Qｘ"))
    }
}
