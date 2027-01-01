package com.couli.app.me

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.me.RiskAppealKit.Companion.appeal
import com.couli.app.me.RiskAppealKit.Companion.appealing
import com.couli.app.me.RiskAppealKit.Companion.risk
import com.couli.app.me.RiskAppealKit.Companion.taobao
import com.couli.feature.me.MeTags
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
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
 * 说不出原处罚是封禁还是冻结时，两个页面怎么写。封禁不能用消息中心、只有几个出口（BR-ID-31），冻结只停提现（BR-TEXT-14 表 C），两边的说法互相矛盾，
 * 所以只留两种处罚都成立的内容：申诉进度、联系客服、退出登录；解除后用 BR-TEXT-23 APPEAL_RESULT account_revoked 的通用说法。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1600dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions")
class RiskAppealUnknownPenaltyTest {
    @get:Rule val rule = createComposeRule()
    private val kit by lazy { RiskAppealKit(rule) }
    private val host get() = kit.host

    @After fun tearDown() = kit.close()

    // ---------------------------------------------------------------- 申诉处理中

    @Test fun riskPageWithoutThePreviousStateMakesNoClaimEitherWay() = riskPage(prev = null)

    @Test fun riskPageWithANullPreviousStateMakesNoClaimEitherWay() = riskPage(prev = JsonNull)

    @Test fun riskPageWithAnUnfamiliarPreviousStateMakesNoClaimEitherWay() = riskPage(prev = JsonPrimitive("future_state"))

    @Test fun progressPageWithoutThePreviousStateMakesNoClaimEitherWay() = progressPage(prev = null)

    @Test fun progressPageWithANullPreviousStateMakesNoClaimEitherWay() = progressPage(prev = JsonNull)

    @Test fun progressPageWithAnUnfamiliarPreviousStateMakesNoClaimEitherWay() = progressPage(prev = JsonPrimitive("future_state"))

    /** 本次运行遇到过 10006：只有封禁会返回它（BR-ID-31），照封禁显示。 */
    @Test fun riskPageStillKnowsItIsABanAfter10006() {
        kit.server(risk("appealing", prev = null), appeal("processing"))
        kit.openRisk(entered10006 = true)
        kit.assertSays("账号已被限制使用")
        assertTrue(host.has(MeTags.RISK_LIMIT))
        assertFalse("封禁没有返回", kit.hasBack())
    }

    // ---------------------------------------------------------------- 申诉已通过、账号已恢复

    @Test fun aPassedAppealWithoutKnowingThePenaltyUsesTheGeneralWording() {
        openPassed()
        assertGeneralResult()
        kit.assertNeverSays("授权")
    }

    /** BR-TEXT-23 account_revoked 的 need_reauth：淘宝绑定是 invalid 就提，不看原处罚。 */
    @Test fun aPassedAppealWithoutKnowingThePenaltyStillAsksToReauthorizeTaobao() {
        openPassed("invalid")
        assertGeneralResult()
        kit.assertSays("想拿淘宝返利，购买前需要重新完成淘宝授权。")
    }

    @Test fun aPassedAppealWithAnActiveTaobaoBindingDoesNotMentionAuthorization() {
        openPassed("active")
        assertGeneralResult()
        kit.assertNeverSays("授权")
    }

    /** 处理中时服务端说过原处罚是封禁，回前台读到已解除：按封禁解除写，不用等 10006。 */
    @Test fun aBanSeenWhileTheAppealWasHandledIsReportedAsALiftedBan() {
        passedAfter("banned")
        kit.assertSays("账号限制已解除")
        kit.assertSays("限制期间的通知已放进消息中心，现在可以查看。")
        kit.assertNeverSays("提现已恢复", "去钱包")
    }

    @Test fun aFreezeSeenWhileTheAppealWasHandledIsReportedAsALiftedFreeze() {
        passedAfter("frozen")
        kit.assertSays("提现已恢复")
        kit.assertNeverSays("账号限制已解除", "限制期间")
        host.tap(MeTags.APPEAL_ACTION_PREFIX + "go_wallet")
        assertEquals(listOf("Wallet"), host.env.opened)
    }

    /** 是否已恢复只看本次 getMe 的 risk.state：上一次处罚撤销了，现在冻结（或冻结正在申诉），就不说已恢复，出口是【联系客服】。 */
    @Test fun aPassedAppealOnAnAccountFrozenAgainDoesNotSayItRecovered() {
        kit.server(risk("frozen"), appeal("revoked"))
        kit.openAppeal()
        assertHistoryResult()
        assertTrue("现在的处罚可以申诉", host.has(MeTags.APPEAL_AGAIN))
    }

    @Test fun aPassedAppealWhileTheNewFreezeIsBeingAppealedDoesNotSayItRecovered() {
        kit.server(appealing("frozen"), appeal("revoked"))
        kit.openAppeal()
        assertHistoryResult()
    }

    // ---------------------------------------------------------------- 申诉被维持：【退出登录】只给仍受限的人

    @Test fun anUpheldAppealOnARecoveredAccountDoesNotOfferToLogOut() = upheldAfterRecovery(entered10006 = false)

    @Test fun anUpheldAppealOnAnAccountRecoveredFromABanDoesNotOfferToLogOut() = upheldAfterRecovery(entered10006 = true)

    @Test fun anUpheldAppealStillOffersToLogOutWhileTheAccountIsRestricted() {
        kit.server(risk("appealing", prev = null), appeal("upheld"))
        kit.openAppeal()
        assertTrue("仍受限：有【退出登录】", host.has(MeTags.APPEAL_LOGOUT))
        host.tap(MeTags.APPEAL_LOGOUT)
        assertTrue(host.has(MeTags.APPEAL_LOGOUT_DIALOG))
    }

    // ---------------------------------------------------------------- 工具

    private fun upheldAfterRecovery(entered10006: Boolean) {
        kit.server(risk("normal"), appeal("upheld"))
        kit.openAppeal(entered10006)
        kit.assertSays("维持原处理结果")
        assertFalse("没有【退出登录】", host.has(MeTags.APPEAL_LOGOUT))
        kit.assertNeverSays("退出登录")
        kit.assertSays("对结论有疑问，可以联系客服。")
        host.tap(MeTags.APPEAL_CS)
        assertEquals(listOf("Appeal"), host.env.cs)
    }

    private fun riskPage(prev: JsonElement?) {
        kit.server(risk("appealing", prev), appeal("processing"))
        kit.openRisk()
        assertNoClaim()
        kit.assertSays("处理中")
        assertFalse("不写限制期限", host.has(MeTags.RISK_LIMIT))
        assertFalse("可能是封禁，不给返回", kit.hasBack())
        assertTrue("联系客服", host.has(MeTags.RISK_CS))
        assertTrue("退出登录", host.has(MeTags.RISK_LOGOUT))
        assertEquals("查看申诉进度", 1, host.count("查看申诉进度"))
        host.tap(MeTags.RISK_PRIMARY)
        assertEquals(listOf("Appeal"), host.env.opened)
    }

    private fun progressPage(prev: JsonElement?) {
        kit.server(risk("appealing", prev), appeal("processing"))
        kit.openAppeal()
        assertTrue("申诉进度", host.has(MeTags.APPEAL_PROGRESS))
        kit.assertSays("申诉处理中")
        kit.assertSays("测试申诉，请核查。")
        assertNoClaim()
        kit.assertNoWayToAppeal("处理中")
        host.tap(MeTags.APPEAL_CS)
        assertEquals(listOf("Appeal"), host.env.cs)
    }

    /** 不说能用，也不说不能用，不承诺站内信。 */
    private fun assertNoClaim() = kit.assertNeverSays("浏览", "购物", "提现已暂停", "提现仍暂停", "账号已被限制使用", "账号限制", "限制期间", "不能使用消息中心", "站内信")

    private fun openPassed(taobao: String? = null) {
        kit.server(risk("normal"), appeal("revoked"), bindings = listOfNotNull(taobao?.let(::taobao)))
        kit.openAppeal()
    }

    private fun assertGeneralResult() {
        kit.assertSays("申诉已通过")
        kit.assertSays("你的申诉已通过，相关限制已解除。")
        kit.assertNeverSays("提现已恢复", "账号限制已解除", "限制期间", "去钱包")
        assertFalse("不引导去钱包", host.has(MeTags.APPEAL_ACTION_PREFIX + "go_wallet"))
        kit.assertNoWayToAppeal("已恢复正常")
        kit.assertNeverSays("提交申诉")
    }

    private fun assertHistoryResult() {
        assertTrue(host.has(MeTags.APPEAL_RESULT))
        kit.assertNeverSays("提现已恢复", "账号限制已解除", "相关限制已解除", "站内信", "去钱包")
        assertFalse("不引导去钱包", host.has(MeTags.APPEAL_ACTION_PREFIX + "go_wallet"))
        host.tap(MeTags.APPEAL_ACTION_PREFIX + "contact_cs")
        assertEquals(listOf("Appeal"), host.env.cs)
    }

    private fun passedAfter(prev: String) {
        kit.server(appealing(prev), appeal("processing"))
        kit.openAppeal()
        kit.server(risk("normal"), appeal("revoked"))
        host.resume()
        assertTrue(host.has(MeTags.APPEAL_RESULT))
    }
}
