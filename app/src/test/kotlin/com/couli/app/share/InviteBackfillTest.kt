package com.couli.app.share

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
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
import com.couli.core.network.ApiResult
import com.couli.generated.DefaultTexts
import kotlinx.coroutines.CompletableDeferred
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

/** 填写邀请码页（design/specs/app-invite-backfill.md、BR-INV-02 / 03 / 04 / 07）：写邀请关系，用户点【确认绑定】之前一个请求都不发，点一次只发一次。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@Suppress("TooManyFunctions") // 每种结果一条用例
class InviteBackfillTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PromotionFixture(rule) }
    private var left = 0

    @After fun close() = host.close()

    private fun launch(vararg changes: Pair<String, kotlinx.serialization.json.JsonElement>) {
        host.start(BACKFILL, host.profile(*changes))
        host.show { InviteBackfillRoute(host.access, host.clipboard.clipboard::pasteForInvite) { left++ } }
    }

    /** 服务端错误码对应的那句话；带变量的句子取不带变量的那一句（50001 后面带的排查码见 InviteBackfillFailureTest）。 */
    private fun words(code: Int): String {
        val text = checkNotNull(DefaultTexts.text("error.$code"))
        return if ("{" in text) checkNotNull(DefaultTexts.fallback("error.$code")) else text
    }

    private fun type(text: String) = rule.onNode(hasSetTextAction()).performTextReplacement(text)

    private fun submit() {
        rule.onNodeWithTag("backfill.submit").performClick()
        rule.waitForIdle()
    }

    /** 此刻的点击回调：界面还没来得及重画时，用户点到的就是它。 */
    private fun tap(): () -> Boolean = click("backfill.submit")

    private fun click(tag: String): () -> Boolean =
        checkNotNull(
            rule
                .onNodeWithTag(tag)
                .fetchSemanticsNode()
                .config[SemanticsActions.OnClick]
                .action,
        )

    /** 点一次，并把时钟停在轻提示刚出现的时候。 */
    private fun submitAndFreeze() {
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("backfill.submit").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(300)
    }

    private fun switchAccount() =
        rule.runOnUiThread {
            val user = host.env.identity()
            host.env.identityFlow.value = user.copy(account = "me-visual-b", epoch = user.epoch + 1)
        }

    /** 退出后同一个账号又登录：账号不变，只是另一次登录。 */
    private fun logInAgain() {
        val before = host.env.identity()
        rule.runOnUiThread { host.env.identityFlow.value = before.copy(epoch = before.epoch + 1) }
        assertEquals("同一个账号", before.account, host.env.identity().account)
    }

    private fun assertNoRedLine() = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error)).assertCountEquals(0)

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

    /** 【确认绑定】点一次就提交：没有再确认一次的弹窗，点之前一个请求都没有（BR-INV-03 细则、app-invite-backfill §1）。 */
    @Test fun oneTapSendsExactlyOnceAndNothingGoesOutBefore() {
        launch()
        rule.onNodeWithTag("backfill.submit").assertIsNotEnabled()
        type("ｋ７ Ｍ２qＸ")
        rule.onNodeWithTag("backfill.submit").assertIsEnabled()
        assertTrue(host.sent("bindInviter").isEmpty())
        submitAndFreeze()
        listOf("确认邀请人", "返回修改", "绑定后不能自行更改").forEach {
            rule.onNodeWithText(it, substring = true).assertDoesNotExist()
        }
        assertEquals("点一次发一次", 1, host.sent("bindInviter").size)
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
        // 时钟停着：先等回包送达，再走几帧把轻提示画出来；之后的自动返回要等下面再拨时钟
        submitAndFreeze()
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
        assertEquals("点一次发一次", 2, host.sent("bindInviter").size)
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

    /** 只在用户点【粘贴】时读剪贴板，点一次读一次；填进去之后再认不出来，只提示、不动已填的内容（BR-INV-04）。 */
    @Test fun pasteReadsOnceAndNeverClearsTheField() {
        launch()
        val system = host.clipboard.system
        assertEquals(0, system.reads)
        system.content = ClipRead.Text("来凑狸吧，邀请码：k7m2qx，一起省")
        // 填了之后按钮换成清除：留着这一下，下面再点的就是用户连点到的那个【粘贴】
        val paste = click("backfill.paste")
        rule.onNodeWithTag("backfill.paste").performClick()
        assertEquals(1, system.reads)
        rule.onNodeWithText("K7M2QX").assertExists()
        system.content = ClipRead.Text("今天天气不错")
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { paste() }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(300)
        assertEquals(2, system.reads)
        assertPasteToast()
        rule.onNodeWithText("K7M2QX").assertExists()
        assertTrue(host.sent("bindInviter").isEmpty())
        rule.onNodeWithText("今天天气不错", substring = true).assertDoesNotExist()
    }

    /** 【粘贴】没识别到邀请码：轻提示，框里照旧、框下没有红字，提示自己收起（BR-TEXT-14 表 C invite.paste_not_found）；再点再提示一次。 */
    @Test fun aPasteWithoutACodeIsAToast() = pasteNotFound(ClipRead.Text("今天天气不错"))

    /** 剪贴板读不到内容也一样。 */
    @Test fun anUnreadableClipboardIsAToastToo() = pasteNotFound(ClipRead.Unavailable)

    private fun pasteNotFound(content: ClipRead) {
        launch()
        host.clipboard.system.content = content
        rule.mainClock.autoAdvance = false
        repeat(2) {
            rule.onNodeWithTag("backfill.paste").performSemanticsAction(SemanticsActions.OnClick)
            rule.waitForIdle()
            rule.mainClock.advanceTimeBy(300)
            assertPasteToast()
            rule.onNodeWithTag("backfill.paste").assertExists()
            rule.onNodeWithTag("backfill.submit").assertIsNotEnabled()
            rule.mainClock.advanceTimeBy(10_000)
            rule.onNodeWithText(PASTE_NOT_FOUND, substring = true).assertDoesNotExist()
            assertNoRedLine()
        }
        assertTrue(host.sent("bindInviter").isEmpty())
        type("K7M2QX")
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithTag("backfill.submit").assertIsEnabled()
    }

    /** 提示还在时换了剪贴板内容再粘贴，识别到了：码填进去，「未识别到」马上收起。 */
    @Test fun aGoodPasteTakesTheToastAway() {
        launch()
        host.clipboard.system.content = ClipRead.Text("今天天气不错")
        rule.mainClock.autoAdvance = false

        fun paste() {
            rule.onNodeWithTag("backfill.paste").performSemanticsAction(SemanticsActions.OnClick)
            rule.waitForIdle()
            rule.mainClock.advanceTimeBy(300)
        }
        paste()
        assertPasteToast()
        host.clipboard.system.content = ClipRead.Text("K7M2QX")
        paste()
        rule.onNodeWithText("K7M2QX").assertExists()
        rule.onNodeWithText(PASTE_NOT_FOUND, substring = true).assertDoesNotExist()
    }

    private fun assertPasteToast() {
        assertNoRedLine()
        rule.onAllNodesWithText(PASTE_NOT_FOUND, substring = true).assertCountEquals(1)
    }

    /** 同一个位置：没填时是【粘贴】，填了换成清除；清除后又是【粘贴】。认不出来时只轻提示，框下没有红字。 */
    @Test fun pasteAndClearTakeTurns() {
        launch()
        rule.onNodeWithContentDescription(CLEAR).assertDoesNotExist()
        host.clipboard.system.content = ClipRead.Text("今天天气不错")
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("backfill.paste").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(300)
        assertPasteToast()
        rule.mainClock.autoAdvance = true
        type("K7M2QX")
        assertNoRedLine()
        rule.onNodeWithTag("backfill.paste").assertDoesNotExist()
        rule.onNodeWithContentDescription(CLEAR).performClick()
        rule.onNodeWithText("K7M2QX").assertDoesNotExist()
        rule.onNodeWithTag("backfill.paste").assertExists()
        rule.onNodeWithTag("backfill.submit").assertIsNotEnabled()
    }

    /** 标题只有一个，读屏也能当标题跳到。 */
    @Test fun thereIsOneTitle() {
        launch()
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertCountEquals(1)
        rule.onNodeWithText("填写邀请码（选填）").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        rule.onNodeWithText("补填", substring = true).assertDoesNotExist()
    }

    /** 收到的不是正常回包（网关错误页）：不是断网，原因写在框下，同一个码再点沿用同一个幂等键。 */
    @Test fun anUnreadableReplyIsExplainedUnderTheField() {
        launch()
        host.api.reply = { ApiResult.TransportFailure("no_envelope", 502, null, pendingKeyUnknown = false) }
        type("K7M2QX")
        submit()
        rule.onNodeWithText(words(50001), substring = true).assertExists()
        rule.onNodeWithText(checkNotNull(DefaultTexts.text("login.network_retry"))).assertDoesNotExist()
        rule.onNodeWithTag("backfill.submit").assertIsEnabled()
        submit()
        assertEquals(
            1,
            host
                .sent("bindInviter")
                .map { it.idempotencyKey }
                .toSet()
                .size,
        )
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
        host.api.reply = { MeVisualFixtures.failure(30404) }
        type("K7M2QX")
        rule.onNodeWithText(expired, substring = true).assertDoesNotExist()
        submit()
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
        val old = tap()
        switchAccount()
        rule.runOnUiThread { old() }
        submit()
        assertTrue(host.sent("bindInviter").isEmpty())
    }

    /** 账号没变、但已是另一次登录：上一次登录时留下的那一下点击不提交。 */
    @Test fun aTapFromThePreviousLoginOfTheSameAccountSendsNothing() {
        launch()
        type("K7M2QX")
        val old = tap()
        logInAgain()
        rule.runOnUiThread { old() }
        rule.waitForIdle()
        assertTrue(host.sent("bindInviter").isEmpty())
    }

    /** 同上，在上一次登录的页面上再点【确认绑定】，点几次都不提交。 */
    @Test fun tappingThePageOfThePreviousLoginAgainSendsNothing() {
        launch()
        type("K7M2QX")
        logInAgain()
        repeat(2) { submit() }
        assertTrue(host.sent("bindInviter").isEmpty())
    }

    /** 连点：界面来不及变灰时多点的、提交中再点的、绑定成功后再点的，都不再发。 */
    @Test fun rapidTapsSendOnce() {
        launch()
        type("K7M2QX")
        val reply = CompletableDeferred<Unit>().also { host.hold = it }
        val fast = tap()
        rule.runOnUiThread { repeat(3) { fast() } }
        assertEquals("连点三下", 1, host.sent("bindInviter").size)
        rule.waitForIdle()
        rule.runOnUiThread { fast() }
        assertEquals("提交中再点", 1, host.sent("bindInviter").size)
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { reply.complete(Unit) }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithTag("backfill.bound").assertExists()
        rule.runOnUiThread { fast() }
        assertEquals("成功后再点", 1, host.sent("bindInviter").size)
    }

    /** 点下去的那一刻再核对一次资格：刚取回的资料说不能补填了，就不发；又能补填时点一次照常发一次。 */
    @Test fun eligibilityIsCheckedAgainWhenTheUserTaps() {
        launch()
        type("K7M2QX")
        val press = tap()
        val closed = host.profile("invite_backfill" to PromotionFixture.json("""{"eligible":false,"deadline_at":null}"""))
        listOf(closed, host.profile("inviter_bound" to JsonPrimitive(true)), host.profile("phone_bound" to JsonPrimitive(false))).forEach {
            host.api.reply = { _ -> MeVisualFixtures.ok(it) }
            rule.runOnUiThread {
                host.access.refresh()
                press()
            }
            assertTrue("$it", host.sent("bindInviter").isEmpty())
        }
        host.api.reply = { MeVisualFixtures.ok(host.profile()) }
        rule.runOnUiThread { host.access.refresh() }
        submit()
        assertEquals(1, host.sent("bindInviter").size)
    }

    /**
     * 断网、超时：轻提示「网络不稳定，请重试」，框下没有红字，已填的码和按钮都还在（BR-TEXT-14 login.network_retry）；同一个码再点沿用同一个幂等键，
     * 换一种写法但规范化后相同的也是同一个码，再失败再提示一次。
     */
    @Test fun aLostReplyIsAToastAndTheSameCodeKeepsItsKey() = lostReply(MeVisualFixtures.offline())

    @Test fun aTimeoutIsAToastAndTheSameCodeKeepsItsKey() =
        lostReply(ApiResult.TransportFailure("timeout", null, null, pendingKeyUnknown = false))

    private fun lostReply(lost: ApiResult) {
        launch()
        val retry = checkNotNull(DefaultTexts.text("login.network_retry"))
        host.api.reply = { lost }
        listOf("K7M2QX", "ｋ７ｍ 2qx").forEach { written ->
            type(written)
            submitAndFreeze()
            rule.onAllNodesWithText(retry, substring = true).assertCountEquals(1)
            assertNoRedLine()
            rule.onNodeWithText("获取失败", substring = true).assertDoesNotExist()
            rule.onNodeWithText(written).assertExists()
            rule.onNodeWithTag("backfill.submit").assertIsEnabled()
            rule.mainClock.advanceTimeBy(10_000)
            rule.onNodeWithText(retry, substring = true).assertDoesNotExist()
            rule.onNodeWithText(written).assertExists()
        }
        val keys = host.sent("bindInviter").map { it.idempotencyKey }
        assertEquals(2, keys.size)
        assertEquals("同一个码沿用同一个键", 1, keys.toSet().size)
        host.api.reply = { MeVisualFixtures.ok() }
        submitAndFreeze()
        assertEquals(keys.first(), host.sent("bindInviter").last().idempotencyKey)
        rule.onNodeWithTag("backfill.bound").assertExists()
        assertNoRedLine()
    }

    @Test fun aLateSuccessIsNotShownToTheNextAccount() = lateReply { MeVisualFixtures.ok() }

    @Test fun aLateRefusalIsNotShownToTheNextAccount() = lateReply { MeVisualFixtures.failure(30403) }

    @Test fun aLateNetworkFailureIsNotShownToTheNextAccount() = lateReply { MeVisualFixtures.offline() }

    @Test fun aLateSuccessIsNotShownToTheNextLoginOfTheSameAccount() = lateReply(::logInAgain) { MeVisualFixtures.ok() }

    @Test fun aLateRefusalIsNotShownToTheNextLoginOfTheSameAccount() = lateReply(::logInAgain) { MeVisualFixtures.failure(30403) }

    private fun lateReply(
        change: () -> Unit = ::switchAccount,
        answer: () -> ApiResult,
    ) {
        launch()
        type("K7M2QX")
        host.api.reply = { answer() }
        val reply = CompletableDeferred<Unit>().also { host.hold = it }
        submitAndFreeze()
        assertEquals("点一次发一次", 1, host.sent("bindInviter").size)
        change()
        rule.runOnUiThread { reply.complete(Unit) }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithTag("backfill.bound").assertDoesNotExist()
        assertNoRedLine()
        listOf("login.network_retry", "invite.bound_toast", "error.30403").forEach {
            rule.onNodeWithText(checkNotNull(DefaultTexts.text(it)), substring = true).assertDoesNotExist()
        }
        rule.mainClock.advanceTimeBy(5_000)
        assertEquals("不替下一个人返回", 0, left)
    }

    /** 从「我的」进来：没有【跳过】，也没有选填说明（BR-INV-03 细则「登录成功后的新号步骤」）。 */
    @Test fun thePageOpenedFromMeHasNoSkipAndNoHint() {
        launch()
        rule.onNodeWithText("跳过").assertDoesNotExist()
        rule.onNodeWithText("选填，注册", substring = true).assertDoesNotExist()
        rule.onNodeWithText("未生效", substring = true).assertDoesNotExist()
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

    private companion object {
        val CLEAR = ShareDraftTexts.text("hub.clear")
        val PASTE_NOT_FOUND = checkNotNull(DefaultTexts.text("invite.paste_not_found"))
    }
}
