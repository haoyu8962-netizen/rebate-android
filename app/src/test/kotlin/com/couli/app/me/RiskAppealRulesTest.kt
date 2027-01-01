package com.couli.app.me

import android.app.Application
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.feature.me.AccountTags
import com.couli.feature.me.MeTags
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 账号状态页与申诉页的规则（真实页面 + 真实执行器，只替换传输层），期望值取自契约 RiskInfo、Appeal、Me.union_bindings 与业务规则：
 * - 申诉处理中按 prev_risk_state 认封禁还是冻结（BR-ID-36 细则「申诉中的展示取值」）；
 * - 最近一条账户申诉维持且 can_resubmit=false 时不再给申诉入口（BR-ID-36 细则「维持后再申诉」「能否再次申诉」）；
 * - 不能申诉时说明里不提「提交申诉」（BR-TEXT-14 表 C 账号状态页）；
 * - 解封后只有淘宝绑定是 invalid 才提重新授权（BR-TEXT-14 申诉结果页、BR-TEXT-23 need_reauth、BR-ID-20）。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1600dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions", "LargeClass")
class RiskAppealRulesTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { RiskVisualTestHost(rule) }

    @After fun tearDown() = host.close()

    // ---------------------------------------------------------------- 申诉处理中：原处罚是封禁还是冻结

    @Test fun riskPageAppealingAfterABanUsesTheBannedCopyWithoutHavingSeen10006() {
        appeals(PROCESSING)
        openRisk(risk("appealing", prev = "banned"), entered10006 = false)
        assertBannedPage()
        assertTrue("处理中：给【查看申诉进度】", host.count(VIEW_PROGRESS) == 1)
    }

    @Test fun riskPageAppealingAfterAFreezeUsesTheFrozenCopyEvenAfter10006() {
        appeals(PROCESSING)
        openRisk(risk("appealing", prev = "frozen", until = UNTIL), entered10006 = true)
        assertFrozenPage()
        assertTrue("预计恢复沿用原处罚的值", host.has(MeTags.RISK_UNTIL))
        assertEquals("处理中：给【查看申诉进度】", 1, host.count(VIEW_PROGRESS))
    }

    @Test fun appealPageInProgressAfterABanUsesTheBannedCopyWithoutHavingSeen10006() {
        appeals(PROCESSING)
        openAppeal(risk("appealing", prev = "banned"), entered10006 = false)
        assertSays("我们会尽快处理，结论出来后会在本页和「账号状态」页显示")
        assertSays("处理期间账号限制保持不变")
        assertNeverSays("处理期间提现仍暂停")
        assertNeverSays("站内信通知")
    }

    @Test fun appealPageInProgressAfterAFreezeUsesTheFrozenCopyEvenAfter10006() {
        appeals(PROCESSING)
        openAppeal(risk("appealing", prev = "frozen", until = UNTIL), entered10006 = true)
        assertSays("我们会尽快处理，结果会通过站内信通知你，也会在本页显示")
        assertSays("处理期间提现仍暂停")
        assertNeverSays("处理期间账号限制保持不变")
    }

    /** 账号 A（冻结申诉中）的 getMe 在换到账号 B（封禁、不能再申诉）之后才到：只显示 B 的状态。 */
    @Test fun aLateAnswerForThePreviousAccountDoesNotDecideTheNextAccountsPage() {
        val gate = host.holdSubmit()
        host.api.holdOp = RiskVisualApi.GET_ME
        host.api.once(RiskVisualApi.GET_ME, RiskVisualFixtures.ok(me(risk("appealing", prev = "frozen", until = UNTIL))))
        host.api.answers[RiskVisualApi.GET_ME] = RiskVisualFixtures.ok(me(risk("banned")))
        appeals(FINAL)
        host.launchRisk(entered10006 = false, withdrawals = "withdrawals_none", wait = false)
        rule.runOnIdle { host.env.identityFlow.value = RiskVisualEnv.member(RiskVisualEnv.ACCOUNT_B, 2) }
        host.idle()
        host.release(gate)
        host.settle("账号 B 的页面") { host.has(MeTags.RISK_UPHELD) }
        assertEquals("两个账号各读一次", 2, host.api.count(RiskVisualApi.GET_ME))
        assertBannedPage()
        assertFalse("不沿用上一个账号的主按钮", host.has(MeTags.RISK_PRIMARY))
    }

    // ---------------------------------------------------------------- 账号状态页：还能不能申诉

    @Test fun riskPageBannedAndOutOfAppealsOffersNoSubmitAndKeepsTheExits() {
        appeals(FINAL)
        openRisk(risk("banned"))
        assertBannedPage()
        assertNoSubmitOnRiskPage()
        assertTrue("最近一次申诉照常显示", host.has(MeTags.RISK_UPHELD))
        assertTrue(
            "联系客服、注销账号、退出登录照常",
            listOf(MeTags.RISK_CS, AccountTags.RISK_DELETE, MeTags.RISK_LOGOUT).all(host::has),
        )
        host.tap(MeTags.RISK_CS)
        assertEquals(listOf("RiskNotice"), host.env.cs)
    }

    @Test fun riskPageFrozenAndOutOfAppealsOffersNoSubmitAndStillSaysWhenItResumes() {
        appeals(FINAL)
        openRisk(risk("frozen", until = UNTIL))
        assertFrozenPage()
        assertNoSubmitOnRiskPage()
        assertSays("到期后会自动恢复，恢复时会发站内信通知你。")
    }

    @Test fun riskPageFrozenWithoutAnEndAndOutOfAppealsDoesNotPromiseAnAutomaticResume() {
        appeals(FINAL)
        openRisk(risk("frozen"))
        assertFrozenPage()
        assertNoSubmitOnRiskPage()
        assertSays("恢复时会发站内信通知你。")
        assertNeverSays("到期后会自动恢复")
    }

    @Test fun riskPageUpheldWithAppealsLeftStillOffersSubmit() {
        appeals(appeal("upheld", can = JsonPrimitive(true)))
        openRisk(risk("banned"))
        assertSays("申诉已处理，维持原处理结果。可以再次提交申诉。")
        assertSays(BANNED_DESC)
        assertSubmitOpensAppealOnce()
    }

    @Test fun riskPageUpheldWithoutTheFlagStillOffersSubmit() {
        appeals(appeal("upheld", can = JsonNull))
        openRisk(risk("frozen", until = UNTIL))
        assertSubmitOpensAppealOnce()
    }

    /** 上一次处罚的申诉已撤销，现在是新的处罚：重新计数，照常能申诉。更早的那条维持不算。 */
    @Test fun riskPageLatestRevokedStillOffersSubmitUnderANewPenalty() {
        appeals(appeal("revoked"), FINAL)
        openRisk(risk("banned"))
        assertSubmitOpensAppealOnce()
    }

    @Test fun riskPageIgnoresOrderAppealsWhenDecidingWhetherToOfferSubmit() {
        appeals(appeal("upheld", target = "order"), appeal("upheld", can = JsonPrimitive(true)))
        openRisk(risk("banned"))
        assertSubmitOpensAppealOnce()
    }

    /** 处理中的那条 can_resubmit 也是 false，但入口是【查看申诉进度】，不能跟着收起。 */
    @Test fun riskPageStillOpensTheProgressWhileAnAppealIsBeingHandled() {
        appeals(PROCESSING)
        openRisk(risk("appealing", prev = "banned"), entered10006 = true)
        host.tap(MeTags.RISK_PRIMARY)
        assertEquals(listOf("Appeal"), host.env.opened)
    }

    /** 申诉列表读取失败按能提交处理；重试读到不能再申诉后收回，之前渲染的按钮回调不再打开申诉页。 */
    @Test fun riskPageOffersSubmitWhileTheAppealListIsUnreadableAndWithdrawsItAfterARetry() {
        host.api.once(RiskVisualApi.LIST_APPEALS, RiskVisualFixtures.failure())
        appeals(FINAL)
        openRisk(risk("banned"))
        host.settle("申诉分区错误") { host.has(MeTags.RISK_APPEALS_RETRY) }
        assertEquals("读取失败：照常给【提交申诉】", 1, host.count(SUBMIT))
        assertSays(BANNED_DESC)
        val stale = host.clickAction(host.node(MeTags.RISK_PRIMARY))
        val retry = host.clickAction(host.node(MeTags.RISK_APPEALS_RETRY))
        rule.runOnUiThread {
            retry()
            stale()
        }
        host.settle("申诉摘要已重取") { host.has(MeTags.RISK_UPHELD) }
        assertTrue("旧按钮回调零动作", host.env.opened.isEmpty())
        assertNoSubmitOnRiskPage()
    }

    // ---------------------------------------------------------------- 申诉页：还能不能申诉

    @Test fun appealPageBannedAndOutOfAppealsOffersNoResubmitAndKeepsTheExits() {
        appeals(FINAL)
        openAppeal(risk("banned"))
        assertNoResubmitOnAppealPage()
        assertTrue(
            "联系客服、注销账号、退出登录照常",
            listOf(MeTags.APPEAL_CS, AccountTags.APPEAL_DELETE, MeTags.APPEAL_LOGOUT).all(host::has),
        )
        assertSays("对结论有疑问，可以联系客服。")
    }

    @Test fun appealPageFrozenAndOutOfAppealsOffersNoResubmitAndKeepsContactCs() {
        appeals(FINAL)
        openAppeal(risk("frozen", until = UNTIL))
        assertNoResubmitOnAppealPage()
        host.tap(MeTags.APPEAL_CS)
        assertEquals(listOf("Appeal"), host.env.cs)
    }

    /** 维持之后限制已经到期恢复：账号不再受限，can_resubmit=false，不再给【再次申诉】。 */
    @Test fun appealPageUpheldButNoLongerRestrictedOffersNoResubmit() {
        appeals(FINAL)
        openAppeal(risk("normal"))
        assertNoResubmitOnAppealPage()
    }

    @Test fun appealPageUpheldWithAppealsLeftGoesBackToTheForm() {
        appeals(appeal("upheld", can = JsonPrimitive(true)))
        openAppeal(risk("banned"))
        assertSays("可以再次提交申诉；同一时间只能有一条处理中的申诉。")
        host.tap(MeTags.APPEAL_AGAIN)
        assertTrue(host.has(MeTags.APPEAL_INPUT))
    }

    @Test fun appealPageLetsABannedUserAppealANewPenaltyAfterAnEarlierRevocation() = appealsANewPenalty(risk("banned"))

    @Test fun appealPageLetsAFrozenUserAppealANewPenaltyAfterAnEarlierRevocation() = appealsANewPenalty(risk("frozen", until = UNTIL))

    /** 服务端判次数用完：提示 error.30418 的原句，不自动重发。 */
    @Test fun appealPageShowsTheServersOutOfAppealsMessageOnce() {
        submitRefusedAsUsedUp()
        assertEquals("不自动重发", 1, host.api.count(RiskVisualApi.SUBMIT))
        assertTrue("不离开本页", host.env.opened.isEmpty())
    }

    /** 命名与编码对照 §13.11 的 30418：仅提示，不再显示提交申诉。 */
    @Test fun appealPageStopsOfferingSubmitAfterTheServerSaysOutOfAppeals() {
        submitRefusedAsUsedUp()
        assertFalse("不再给【提交申诉】", host.has(MeTags.APPEAL_SUBMIT))
        assertFalse("也不给【再次申诉】", host.has(MeTags.APPEAL_AGAIN))
    }

    /** 不定期冻结没有到期时间，结果页不能说到期自动恢复（BR-TEXT-14 表 C「接下来可以」.frozen_others）。 */
    @Test fun appealPageUpheldFreezeWithoutAnEndDoesNotPromiseAnAutomaticResume() {
        appeals(appeal("upheld", can = JsonPrimitive(true)))
        openAppeal(risk("frozen"), entered10006 = false)
        assertSays("对结论有疑问，可以联系客服。")
        assertNeverSays("到期后")
    }

    // ---------------------------------------------------------------- 不能申诉时的说明

    @Test fun bannedDescriptionDropsTheAppealWhileOneIsBeingHandled() {
        appeals(PROCESSING)
        openRisk(risk("appealing", prev = "banned"), entered10006 = true)
        assertBannedDescriptionWithoutAppeal(BANNED_DESC_NO_APPEAL)
    }

    @Test fun bannedDescriptionDropsTheAppealWhileOneIsBeingHandledInABuildWithoutDeletion() {
        appeals(PROCESSING)
        openRisk(risk("appealing", prev = "banned"), entered10006 = true, public = false)
        assertBannedDescriptionWithoutAppeal(BANNED_DESC_BETA_NO_APPEAL)
        assertNeverSays("注销")
    }

    @Test fun bannedDescriptionDropsTheAppealWhenOutOfAppeals() {
        appeals(FINAL)
        openRisk(risk("banned"))
        assertBannedDescriptionWithoutAppeal(BANNED_DESC_NO_APPEAL)
    }

    @Test fun bannedDescriptionDropsTheAppealWhenOutOfAppealsInABuildWithoutDeletion() {
        appeals(FINAL)
        openRisk(risk("banned"), public = false)
        assertBannedDescriptionWithoutAppeal(BANNED_DESC_BETA_NO_APPEAL)
        assertNeverSays("注销")
    }

    @Test fun frozenPageDoesNotInviteAnAppealWhileOneIsBeingHandled() {
        appeals(PROCESSING)
        openRisk(risk("appealing", prev = "frozen", until = UNTIL), entered10006 = false)
        assertFrozenPage()
        assertNeverSays("可以提交申诉")
        assertSays("申诉处理中，处理期间提现仍暂停，不能重复提交。")
    }

    // ---------------------------------------------------------------- 解封后的说明

    @Test fun liftedWithAnInvalidTaobaoBindingAsksToReauthorizeTaobaoFirst() {
        openLifted(binding("taobao", "invalid"), binding("pdd", "active"))
        assertSays(LIFTED_HINT)
        assertSays(REAUTH)
        val all = spoken().joinToString("\n")
        assertTrue("重新授权一句在通知一句之前", all.indexOf(REAUTH) < all.indexOf(LIFTED_HINT))
        assertNeverSays("购物前需")
        assertEquals("不新增请求", listOf(RiskVisualApi.GET_ME, RiskVisualApi.LIST_APPEALS), host.api.ops())
    }

    @Test fun liftedWithAnActiveTaobaoBindingOnlyMentionsTheNotices() = noReauth(binding("taobao", "active"))

    @Test fun liftedWithoutATaobaoBindingOnlyMentionsTheNotices() = noReauth(binding("taobao", "unbound"))

    @Test fun liftedWithTaobaoAuthorizationInProgressOnlyMentionsTheNotices() = noReauth(binding("taobao", "pending_auth"))

    @Test fun liftedWithReleasedTaobaoBindingOnlyMentionsTheNotices() = noReauth(binding("taobao", "released"))

    @Test fun liftedWithRebateDisabledOnTaobaoOnlyMentionsTheNotices() = noReauth(binding("taobao", "blocked"))

    @Test fun liftedWithNoBindingsReturnedOnlyMentionsTheNotices() = noReauth()

    @Test fun liftedWithAnUnknownOrMissingTaobaoStatusOnlyMentionsTheNotices() =
        noReauth(binding("taobao", "future_status"), JsonObject(mapOf("platform" to JsonPrimitive("taobao"))), JsonNull)

    @Test fun liftedWithAnotherPlatformInvalidOnlyMentionsTheNotices() = noReauth(binding("pdd", "invalid"), binding("taobao", "active"))

    @Test fun liftedFreezeNeverMentionsReauthorization() {
        // 处理中时服务端给过原处罚是冻结，回前台读到已解除
        appeals(PROCESSING)
        val bindings = listOf(binding("taobao", "invalid"))
        openAppeal(risk("appealing", prev = "frozen", until = UNTIL), bindings = bindings, entered10006 = false)
        appeals(appeal("revoked"))
        host.api.answers[RiskVisualApi.GET_ME] = RiskVisualFixtures.ok(me(risk("normal"), bindings))
        host.resume()
        assertSays("提现已恢复")
        assertSays("结果也已通过站内信通知你。")
        assertNeverSays("授权")
    }

    @Test fun anEarlierRevocationWhileStillBannedNeverMentionsReauthorization() {
        appeals(appeal("revoked"))
        openAppeal(risk("banned"), bindings = listOf(binding("taobao", "invalid")))
        assertNeverSays("授权")
        assertNeverSays("现在可以查看")
    }

    // ---------------------------------------------------------------- 打开页面

    private fun openRisk(
        risk: JsonObject,
        entered10006: Boolean = true,
        public: Boolean = true,
    ) {
        host.api.answers[RiskVisualApi.GET_ME] = RiskVisualFixtures.ok(me(risk))
        host.launchRisk(entered10006 = entered10006, withdrawals = "withdrawals_none", public = public, wait = false)
        host.settle("账号状态已显示") { host.has(MeTags.RISK_TITLE) }
    }

    private fun openAppeal(
        risk: JsonObject,
        bindings: List<JsonElement> = emptyList(),
        entered10006: Boolean = true,
    ) {
        host.api.answers[RiskVisualApi.GET_ME] = RiskVisualFixtures.ok(me(risk, bindings))
        host.launchAppeal(entered10006 = entered10006)
        assertFalse("申诉页读取成功", host.has(MeTags.APPEAL_LOAD_ERROR))
    }

    private fun openLifted(vararg bindings: JsonElement) {
        appeals(appeal("revoked"))
        openAppeal(risk("normal"), bindings.toList())
        assertSays("账号限制已解除")
        assertNoSubmitAfterRecovery()
    }

    private fun appeals(vararg items: JsonObject) {
        val payload = JsonObject(mapOf("items" to JsonArray(items.toList()), "next_cursor" to JsonNull))
        host.api.answers[RiskVisualApi.LIST_APPEALS] = RiskVisualFixtures.ok(payload)
    }

    // ---------------------------------------------------------------- 共用断言

    private fun spoken(): List<String> =
        rule
            .onRoot()
            .fetchSemanticsNode()
            .pvFlatten()
            .spokenAll()

    private fun assertSays(sentence: String) = assertTrue("应出现「$sentence」：${spoken()}", spoken().any { it.contains(sentence) })

    private fun assertNeverSays(phrase: String) {
        val found = spoken().filter { it.contains(phrase) }
        assertEquals("不应出现「$phrase」", emptyList<String>(), found)
    }

    private fun hasBack(): Boolean =
        rule
            .onAllNodes(hasContentDescription(AppMeTexts.text("me.back")), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .isNotEmpty()

    private fun assertBannedPage() {
        assertSays("账号已被限制使用")
        assertNeverSays("提现已暂停")
        assertNeverSays("浏览、购物等其他功能照常使用")
        assertTrue("封禁写限制期限", host.has(MeTags.RISK_LIMIT))
        assertTrue("封禁有退出登录", host.has(MeTags.RISK_LOGOUT))
        assertFalse("封禁没有返回", hasBack())
    }

    private fun assertFrozenPage() {
        assertSays("提现已暂停")
        assertSays("暂停只影响提现，浏览、购物等其他功能照常使用。")
        assertNeverSays("账号已被限制使用")
        assertFalse("冻结不写限制期限", host.has(MeTags.RISK_LIMIT))
        assertTrue("冻结有返回", hasBack())
    }

    private fun assertNoSubmitOnRiskPage() {
        assertEquals("不再给【提交申诉】", 0, host.count(SUBMIT))
        assertFalse("没有主按钮", host.has(MeTags.RISK_PRIMARY))
        assertSays("申诉已处理，维持原处理结果。")
        assertNeverSays("提交申诉")
    }

    private fun assertSubmitOpensAppealOnce() {
        assertEquals("照常给【提交申诉】", 1, host.count(SUBMIT))
        host.tap(MeTags.RISK_PRIMARY)
        assertEquals(listOf("Appeal"), host.env.opened)
    }

    /** 账户申诉只在封禁或冻结时可提交（BR-ID-36 ①）。 */
    private fun assertNoSubmitAfterRecovery() {
        assertFalse("没有表单", host.has(MeTags.APPEAL_INPUT) || host.has(MeTags.APPEAL_SUBMIT))
        assertFalse("没有再次提交的入口", host.has(MeTags.APPEAL_AGAIN))
        assertNeverSays("提交申诉")
        assertNeverSays("再次申诉")
    }

    private fun assertNoResubmitOnAppealPage() {
        assertTrue("仍显示维持结果", host.has(MeTags.APPEAL_RESULT))
        assertSays("维持原处理结果")
        assertFalse("不再给【再次申诉】", host.has(MeTags.APPEAL_AGAIN))
        assertFalse("也不直接给提交表单", host.has(MeTags.APPEAL_INPUT))
        assertNeverSays("可以再次提交申诉")
    }

    private fun assertBannedDescriptionWithoutAppeal(sentence: String) {
        assertEquals("说明句：${spoken()}", 1, host.count(sentence))
        assertNeverSays("提交申诉、")
        assertNeverSays("可以提交申诉")
    }

    private fun submitRefusedAsUsedUp() {
        host.api.answers[RiskVisualApi.SUBMIT] = RiskVisualFixtures.failure(30418)
        appeals()
        openAppeal(risk("banned"))
        host.input(RiskVisualFixtures.input)
        host.tap(MeTags.APPEAL_SUBMIT)
        host.settle("30418 提示") { spoken().any { it.contains("这项申诉的次数已用完，不能再提交申诉") } }
    }

    /** 直接给表单，或先给【再次申诉】再到表单，都算能提交。 */
    private fun appealsANewPenalty(risk: JsonObject) {
        host.api.answers[RiskVisualApi.SUBMIT] = RiskVisualFixtures.ok(RiskVisualFixtures.submitted(RiskVisualFixtures.input))
        appeals(appeal("revoked"))
        openAppeal(risk)
        if (host.has(MeTags.APPEAL_AGAIN)) host.tap(MeTags.APPEAL_AGAIN)
        assertTrue("新的处罚能提交申诉", host.has(MeTags.APPEAL_INPUT))
        host.input(RiskVisualFixtures.input)
        host.tap(MeTags.APPEAL_SUBMIT)
        host.settle("提交后切到进度") { host.has(MeTags.APPEAL_PROGRESS) }
        val sent = host.api.calls.single { it.operationId == RiskVisualApi.SUBMIT }
        assertEquals(
            JsonObject(mapOf("target_type" to JsonPrimitive("account"), "content" to JsonPrimitive(RiskVisualFixtures.input))),
            Json.parseToJsonElement(sent.body!!).jsonObject,
        )
    }

    private fun noReauth(vararg bindings: JsonElement) {
        openLifted(*bindings)
        assertSays(LIFTED_HINT)
        assertNeverSays("授权")
    }

    // ---------------------------------------------------------------- 报文（契约形状）

    private fun me(
        risk: JsonObject,
        bindings: List<JsonElement> = emptyList(),
    ) = JsonObject(RiskVisualFixtures.obj("profile") + mapOf("risk" to risk, "union_bindings" to JsonArray(bindings)))

    private fun risk(
        state: String,
        prev: String? = null,
        until: String? = null,
    ) = JsonObject(
        mapOf(
            "state" to JsonPrimitive(state),
            "reason_category" to if (state == "normal") JsonNull else JsonPrimitive("abnormal_trade"),
            "frozen_until" to JsonPrimitive(until),
            "prev_risk_state" to JsonPrimitive(prev),
        ),
    )

    private fun binding(
        platform: String,
        status: String,
    ) = JsonObject(mapOf("platform" to JsonPrimitive(platform), "status" to JsonPrimitive(status)))

    private companion object {
        const val UNTIL = "2026-11-30T00:00:00+08:00"
        const val SUBMIT = "提交申诉"
        const val VIEW_PROGRESS = "查看申诉进度"
        const val BANNED_DESC = "限制期间只能查看本页、提交申诉、联系客服、注销账号或退出登录。"
        const val BANNED_DESC_NO_APPEAL = "限制期间只能查看本页、联系客服、注销账号或退出登录。"
        const val BANNED_DESC_BETA_NO_APPEAL = "限制期间只能查看本页、联系客服或退出登录。"
        const val LIFTED_HINT = "限制期间的通知已放进消息中心，现在可以查看。"
        const val REAUTH = "想拿淘宝返利，购买前需要重新完成淘宝授权。"

        val PROCESSING = appeal("processing")

        /** 同一次处罚第 3 次被维持。 */
        val FINAL = appeal("upheld", attempt = 3)

        /** 默认 can_resubmit=false：契约里只有「最新一条、已维持、次数未满、仍受限」才为 true。 */
        fun appeal(
            status: String,
            can: JsonElement = JsonPrimitive(false),
            target: String = "account",
            attempt: Int = 1,
        ) = JsonObject(
            mapOf(
                "appeal_id" to JsonPrimitive("appeal-rule-$target-$status-$attempt"),
                "target_type" to JsonPrimitive(target),
                "target_id" to if (target == "order") JsonPrimitive("order-rule-1") else JsonNull,
                "status" to JsonPrimitive(status),
                "content" to JsonPrimitive("测试申诉，请核查。"),
                "created_at" to JsonPrimitive("2026-11-02T15:00:00+08:00"),
                "closed_at" to if (status == "processing") JsonNull else JsonPrimitive("2026-11-04T16:30:00+08:00"),
                "attempt_no" to JsonPrimitive(attempt),
                "can_resubmit" to can,
            ),
        )
    }
}
