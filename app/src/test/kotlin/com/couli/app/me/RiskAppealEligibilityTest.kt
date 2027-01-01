package com.couli.app.me

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.me.RiskAppealKit.Companion.appeal
import com.couli.app.me.RiskAppealKit.Companion.appealing
import com.couli.app.me.RiskAppealKit.Companion.risk
import com.couli.feature.me.MeTags
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 账户申诉只有当前是封禁或冻结的人能提交，再看次数（BR-ID-36 ①、细则「能否再次申诉」）；页面每次重读后都按最新状态决定给不给表单。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1600dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RiskAppealEligibilityTest {
    @get:Rule val rule = createComposeRule()
    private val kit by lazy { RiskAppealKit(rule) }
    private val host get() = kit.host

    @After fun tearDown() = kit.close()

    // ---------------------------------------------------------------- 直接打开申诉页

    @Test fun aNormalAccountWithNoAppealsGetsNoForm() {
        kit.server(risk("normal"))
        kit.openAppeal()
        assertFalse("读取成功", host.has(MeTags.APPEAL_LOAD_ERROR))
        kit.assertNoWayToAppeal("正常账号")
        assertEquals("没有【提交申诉】", 0, host.count("提交申诉"))
    }

    @Test fun aNormalAccountWithAnUpheldAppealThatLacksTheFlagCannotAppealAgain() {
        kit.server(risk("normal"), appeal("upheld", can = null))
        kit.openAppeal()
        kit.assertSays("维持原处理结果")
        kit.assertNoWayToAppeal("正常账号")
        kit.assertNeverSays("可以再次提交申诉")
    }

    /** 服务端的账号状态已是处理中，列表还没带上那一条。 */
    @Test fun anAccountAlreadyUnderAppealGetsNoFormWhenTheListIsEmpty() {
        kit.server(appealing("banned"))
        kit.openAppeal()
        kit.assertNoWayToAppeal("已在处理中")
    }

    @Test fun anAccountAlreadyUnderAppealCannotResubmitFromAnOlderResult() {
        kit.server(appealing("frozen"), appeal("upheld", can = null))
        kit.openAppeal()
        kit.assertNoWayToAppeal("已在处理中")
        kit.assertNeverSays("可以再次提交申诉")
    }

    @Test fun aFrozenAccountWithNoAppealsGetsTheForm() {
        kit.server(risk("frozen"))
        kit.openAppeal()
        assertTrue(host.has(MeTags.APPEAL_INPUT) && host.has(MeTags.APPEAL_SUBMIT))
    }

    // ---------------------------------------------------------------- 表单开着时重读

    @Test fun theFormClosesWhenTheAccountHasRecovered() = closes(opened = emptyList(), then = { kit.server(risk("normal")) }, why = "已恢复正常")

    @Test fun theReopenedFormClosesWhenTheAccountHasRecovered() =
        closes(opened = listOf(UPHELD), then = { kit.server(risk("normal"), UPHELD) }, why = "已恢复正常")

    @Test fun theReopenedFormTurnsIntoProgressWhenAnAppealIsAlreadyBeingHandled() {
        closes(
            opened = listOf(UPHELD),
            then = { kit.server(appealing("banned"), appeal("processing"), UPHELD) },
            why = "已在处理中",
        )
        assertTrue("显示申诉进度", host.has(MeTags.APPEAL_PROGRESS))
    }

    @Test fun theReopenedFormClosesWhenNoAppealsAreLeft() {
        closes(
            opened = listOf(UPHELD),
            then = { kit.server(risk("banned"), appeal("upheld", can = false)) },
            why = "不能再申诉",
        )
        kit.assertSays("维持原处理结果")
    }

    @Test fun theReopenedFormStaysWithItsTextWhileTheAccountCanStillAppeal() {
        kit.server(risk("banned"), UPHELD)
        kit.openAppeal()
        kit.fill()
        host.resume()
        val text =
            host
                .editable()
                .fetchSemanticsNode()
                .config[SemanticsProperties.EditableText]
                .text
        assertEquals("已填内容还在", RiskVisualFixtures.input, text)
        api().answers[RiskVisualApi.SUBMIT] = RiskVisualFixtures.ok(RiskVisualFixtures.submitted(RiskVisualFixtures.input))
        host.tap(MeTags.APPEAL_SUBMIT)
        assertEquals(1, kit.submits())
        assertTrue(host.has(MeTags.APPEAL_PROGRESS))
    }

    private fun api() = kit.api

    /** 封禁时打开表单并写好说明，重读到 [then]：表单收起，之前渲染的【提交申诉】不再发请求。 */
    private fun closes(
        opened: List<JsonObject>,
        then: () -> Unit,
        why: String,
    ) {
        kit.server(risk("banned"), *opened.toTypedArray())
        kit.openAppeal()
        kit.fill()
        val submit = host.clickAction(host.node(MeTags.APPEAL_SUBMIT))
        then()
        host.resume()
        val formGone = !host.has(MeTags.APPEAL_INPUT) && !host.has(MeTags.APPEAL_SUBMIT)
        if (formGone) rule.runOnUiThread { submit() } else host.tap(MeTags.APPEAL_SUBMIT)
        host.idle()
        assertEquals("$why：不发提交请求", 0, kit.submits())
        kit.assertNoWayToAppeal(why)
    }

    private companion object {
        /** 最近一次维持；报文里没有 can_resubmit。 */
        val UPHELD = appeal("upheld", can = null)
    }
}
