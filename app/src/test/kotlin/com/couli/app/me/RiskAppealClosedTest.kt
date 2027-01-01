package com.couli.app.me

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.me.RiskAppealKit.Companion.UNTIL
import com.couli.app.me.RiskAppealKit.Companion.USED_UP
import com.couli.app.me.RiskAppealKit.Companion.USED_UP_TEXT
import com.couli.app.me.RiskAppealKit.Companion.appeal
import com.couli.app.me.RiskAppealKit.Companion.risk
import com.couli.app.me.RiskVisualTestHost.Companion.APPEAL
import com.couli.app.me.RiskVisualTestHost.Companion.RISK_NOTICE
import com.couli.feature.me.MeTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 服务端答复 30418（同一次处罚的申诉次数已用完，BR-ID-36 细则「维持后再申诉」）之后，账号状态页与申诉页都不再给提交入口（BR-TEXT-14 表 A 30418、
 * 表 C 账号状态页）；直到服务端说又能申诉，或已是新的一次处罚。只对这个账号的这次登录有效。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1600dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions")
class RiskAppealClosedTest {
    @get:Rule val rule = createComposeRule()
    private val kit by lazy { RiskAppealKit(rule) }
    private val host get() = kit.host

    @After fun tearDown() = kit.close()

    // ---------------------------------------------------------------- 返回、重进

    @Test fun neitherPageOffersAnAppealAfterGoingBackAndComingIn() {
        kit.server(risk("banned"), UPHELD)
        usedUpFromTheRiskPage()
        host.pop()
        kit.assertRiskOffersNoSubmit("返回账号状态页")
        kit.assertSays("申诉已处理，维持原处理结果。")
        kit.assertNeverSays("提交申诉")
        assertTrue("联系客服、退出登录照常", host.has(MeTags.RISK_CS) && host.has(MeTags.RISK_LOGOUT))

        host.push(APPEAL)
        kit.read()
        kit.assertNoWayToAppeal("再次打开申诉页")
        host.push(RISK_NOTICE)
        kit.read()
        kit.assertRiskOffersNoSubmit("另开的账号状态页")
        assertEquals("只提交过一次", 1, kit.submits())
    }

    @Test fun theBannedPageStopsInvitingAnAppealEvenWithoutAnAppealRecord() {
        kit.server(risk("banned"))
        usedUpFromTheRiskPage()
        host.pop()
        kit.assertRiskOffersNoSubmit("返回账号状态页")
        kit.assertNeverSays("提交申诉")
        host.push(APPEAL)
        kit.read()
        kit.assertNoWayToAppeal("再次打开申诉页")
    }

    @Test fun theFrozenPageStopsInvitingAnAppealAndStillSaysWhenItResumes() {
        kit.server(risk("frozen", until = UNTIL))
        usedUpFromTheRiskPage()
        host.pop()
        kit.assertRiskOffersNoSubmit("返回账号状态页")
        kit.assertSays("到期后会自动恢复，恢复时会发站内信通知你。")
        kit.assertNeverSays("可以提交申诉")
    }

    @Test fun theRiskPageDoesNotOfferAnAppealWhenTheListFailsAfterwards() {
        kit.server(risk("banned"), UPHELD)
        usedUpFromTheRiskPage()
        kit.api.answers[RiskVisualApi.LIST_APPEALS] = RiskVisualFixtures.failure()
        host.pop()
        kit.eventually("申诉分区错误") { host.has(MeTags.RISK_APPEALS_ERROR) }
        kit.assertRiskOffersNoSubmit("申诉记录没读到")
    }

    /** 提交还没有结果就返回，30418 随后才到。 */
    @Test fun theAnswerCountsEvenIfThePageWasLeftBeforeItArrived() {
        kit.server(risk("banned"), UPHELD)
        kit.api.answers[RiskVisualApi.SUBMIT] = RiskVisualFixtures.failure(USED_UP)
        kit.openRisk()
        host.push(APPEAL)
        kit.read()
        kit.fill()
        val answer = host.holdSubmit()
        host.tap(MeTags.APPEAL_SUBMIT)
        host.pop()
        host.release(answer)
        host.resume()
        assertEquals(1, kit.submits())
        kit.assertRiskOffersNoSubmit("30418 已到")
    }

    /** 已经停在账号状态页上，30418 才到：不等下一次重读，入口当场收起。 */
    @Test fun theRiskPageOnScreenFollowsTheAnswerWithoutAnotherRead() {
        kit.server(risk("banned"), UPHELD)
        kit.api.answers[RiskVisualApi.SUBMIT] = RiskVisualFixtures.failure(USED_UP)
        kit.openRisk()
        host.push(APPEAL)
        kit.read()
        kit.fill()
        val answer = host.holdSubmit()
        host.tap(MeTags.APPEAL_SUBMIT)
        host.pop()
        kit.assertRiskOffersSubmit("答复还没到")
        host.release(answer)
        kit.assertRiskOffersNoSubmit("答复已到")
    }

    // ---------------------------------------------------------------- 原页重读

    @Test fun rereadingWithNothingNewKeepsItClosed() {
        kit.server(risk("banned"), UPHELD)
        kit.openAppeal()
        kit.submitUsedUp()
        host.resume()
        kit.assertNoWayToAppeal("服务端没有新的说法")
    }

    @Test fun rereadingOpensItAgainOnlyWhenTheServerSaysSo() {
        kit.server(risk("banned"), appeal("upheld", can = true))
        kit.openAppeal()
        kit.submitUsedUp()

        kit.server(risk("banned"), appeal("upheld", can = false))
        host.resume()
        kit.assertNoWayToAppeal("can_resubmit=false")

        kit.server(risk("banned"), appeal("upheld", can = true))
        host.resume()
        assertReopened("can_resubmit=true")
    }

    @Test fun theRiskPageAlsoOpensItAgainWhenTheServerSaysSo() {
        kit.server(risk("banned"), UPHELD)
        usedUpFromTheRiskPage()
        kit.server(risk("banned"), appeal("upheld", can = true))
        host.pop()
        kit.assertRiskOffersSubmit("can_resubmit=true")
        host.push(APPEAL)
        kit.read()
        kit.assertCanAppeal("can_resubmit=true")
    }

    /** 冻结期间升级为封禁算新的一次处罚（BR-ID-36 细则，D10-147）。 */
    @Test fun aFreezeRaisedToABanIsANewPenalty() {
        kit.server(risk("frozen"), UPHELD)
        kit.openAppeal()
        kit.submitUsedUp()
        kit.server(risk("banned"), UPHELD)
        host.resume()
        assertReopened("冻结升级为封禁")
    }

    /** 解除后又被处罚算新的一次（BR-ID-36 细则「维持后再申诉」）。 */
    @Test fun aPenaltyAfterARecoveryIsANewPenalty() {
        kit.server(risk("banned"), UPHELD)
        kit.openAppeal()
        kit.submitUsedUp()
        kit.server(risk("normal"), UPHELD)
        host.resume()
        kit.assertNoWayToAppeal("已恢复正常")
        kit.server(risk("banned"), UPHELD)
        host.resume()
        assertReopened("恢复后又被封禁")
    }

    /** 30418 之前发出的读取，带着旧的 can_resubmit=true 晚到：不算服务端的新说法。 */
    @Test fun anEarlierReadArrivingLateDoesNotOpenItAgain() {
        kit.server(risk("banned"), appeal("upheld", can = true))
        kit.api.answers[RiskVisualApi.SUBMIT] = RiskVisualFixtures.failure(USED_UP)
        kit.openAppeal()
        kit.fill()
        val answer = kit.hold(RiskVisualApi.SUBMIT)
        host.tap(MeTags.APPEAL_SUBMIT)
        val list = kit.holdList()
        host.resume()
        host.release(answer)
        kit.eventually("30418 提示") { kit.says().any { it.contains(USED_UP_TEXT) } }
        assertEquals("只提交过一次", 1, kit.submits())
        host.release(list)
        kit.assertNoWayToAppeal("旧列表晚到")
    }

    // ---------------------------------------------------------------- 换号、重新登录

    @Test fun anotherAccountIsNotAffectedAndSwitchingBackStartsOver() {
        kit.server(risk("banned"), UPHELD)
        usedUpFromTheRiskPage()
        kit.server(risk("frozen"), UPHELD)
        kit.switchTo(RiskVisualEnv.ACCOUNT_B, 2)
        kit.assertCanAppeal("账号 B 的申诉页")
        kit.assertNeverSays(USED_UP_TEXT)
        host.pop()
        kit.assertRiskOffersSubmit("账号 B 的账号状态页")

        kit.server(risk("banned"), UPHELD)
        kit.switchTo(RiskVisualEnv.ACCOUNT, 3)
        kit.assertRiskOffersSubmit("换回来重新判断")
        host.push(APPEAL)
        kit.read()
        kit.assertCanAppeal("换回来重新判断")
    }

    @Test fun loggingOutAndInAgainStartsOver() {
        kit.server(risk("banned"), UPHELD)
        usedUpFromTheRiskPage()
        kit.switchTo(RiskVisualEnv.ACCOUNT, 2)
        kit.assertCanAppeal("同一账号重新登录")
        host.pop()
        kit.assertRiskOffersSubmit("同一账号重新登录")
    }

    @Test fun aLateAnswerForThePreviousAccountDoesNotCloseTheNextOnes() {
        kit.server(risk("banned"), UPHELD)
        kit.api.answers[RiskVisualApi.SUBMIT] = RiskVisualFixtures.failure(USED_UP)
        kit.openAppeal()
        kit.fill()
        val answer = host.holdSubmit()
        host.tap(MeTags.APPEAL_SUBMIT)
        kit.switchTo(RiskVisualEnv.ACCOUNT_B, 2)
        host.release(answer)
        kit.assertCanAppeal("账号 B")
        host.resume()
        kit.assertCanAppeal("账号 B 重读后")
        kit.assertNeverSays(USED_UP_TEXT)
    }

    // ---------------------------------------------------------------- 工具

    private fun usedUpFromTheRiskPage() {
        kit.openRisk()
        kit.assertRiskOffersSubmit("提交之前")
        host.push(APPEAL)
        kit.read()
        kit.submitUsedUp()
    }

    private fun assertReopened(why: String) {
        kit.assertCanAppeal(why)
        kit.assertNeverSays(USED_UP_TEXT)
        if (host.has(MeTags.APPEAL_AGAIN)) host.tap(MeTags.APPEAL_AGAIN)
        assertTrue("$why：表单能打开", host.has(MeTags.APPEAL_INPUT) && host.has(MeTags.APPEAL_SUBMIT))
    }

    private companion object {
        /** 最近一次维持；报文里没有 can_resubmit。 */
        val UPHELD = appeal("upheld", can = null)
    }
}
