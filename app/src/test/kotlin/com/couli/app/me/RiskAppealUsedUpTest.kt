package com.couli.app.me

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.feature.me.MeTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 从结果页点【再次申诉】后，服务端答复次数已用完（30418；BR-ID-36、BR-TEXT-14 error.30418）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1600dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RiskAppealUsedUpTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { RiskVisualTestHost(rule) }

    @After fun tearDown() = host.close()

    @Test fun goesBackToTheResultWithTheReasonAndNoWayToSubmit() {
        host.api.answers[RiskVisualApi.SUBMIT] = RiskVisualFixtures.failure(USED_UP)
        host.launchAppeal(appeals = "appeals_upheld_banned")
        host.tap(MeTags.APPEAL_AGAIN)
        host.input(RiskVisualFixtures.input)
        val stale = host.clickAction(host.node(MeTags.APPEAL_SUBMIT))
        host.tap(MeTags.APPEAL_SUBMIT)
        host.settle("回到维持结果") { host.has(MeTags.APPEAL_RESULT) }

        assertTrue("说明为什么不能再提交", spoken().any { it.contains(AppMeTexts.text("error.$USED_UP")) })
        assertFalse("不再给【再次申诉】", host.has(MeTags.APPEAL_AGAIN))
        assertEquals("「接下来可以」不提再次提交", 0, host.count(AppMeTexts.text("appeal.next.again")))
        assertTrue("联系客服照常", host.has(MeTags.APPEAL_CS))

        rule.runOnUiThread { stale() }
        host.idle()
        assertEquals("旧按钮回调不再提交", 1, host.api.count(RiskVisualApi.SUBMIT))
    }

    /** 账号已恢复正常、申诉已通过：没有可申诉的处罚，页面不给提交入口（BR-ID-36 ①）。 */
    @Test fun aPassedAppealOnARecoveredAccountOffersNoWayToSubmit() {
        host.launchAppeal(risk = "risk_normal", appeals = "appeals_revoked_banned", entered10006 = false)
        assertTrue("已通过的结果", spoken().any { it.contains("已通过") })
        listOf(MeTags.APPEAL_AGAIN, MeTags.APPEAL_SUBMIT, MeTags.APPEAL_INPUT).forEach { assertFalse(it, host.has(it)) }
        assertEquals("不出现【提交申诉】", 0, host.count("提交申诉"))
    }

    private fun spoken(): List<String> =
        rule
            .onRoot()
            .fetchSemanticsNode()
            .pvFlatten()
            .spokenAll()

    private companion object {
        const val USED_UP = 30418
    }
}
