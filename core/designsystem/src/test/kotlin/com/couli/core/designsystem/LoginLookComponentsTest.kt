package com.couli.core.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 登录页用到的组件参数：都带默认值，不传时和原来一样。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "w390dp-h844dp-xxhdpi")
class LoginLookComponentsTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun theSystemCheckboxTogglesLikeTheRoundOne() {
        var checked by mutableStateOf(false)
        rule.setContent {
            CouliTheme {
                Column {
                    AgreementCheckRow(checked, { checked = it }, AnnotatedString("方"), Modifier.testTag("square"), systemCheckbox = true)
                    AgreementCheckRow(false, {}, AnnotatedString("圆"), Modifier.testTag("round"))
                }
            }
        }
        rule.onNodeWithTag("square").assertIsOff().performClick()
        rule.onNodeWithTag("square").assertIsOn()
        val glyphs =
            rule
                .onAllNodes(
                    androidx.compose.ui.test
                        .hasTestTag(AGREEMENT_CIRCLE_TAG),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
        val round = with(rule.density) { glyphs[1].size.width.toDp() }
        assertEquals("默认还是 18 的圆", CouliComponentTokens.checkboxSize.value, round.value, 0.5f)
    }

    @Test
    fun thePhoneFieldCanDropThePrefix() {
        var phone by mutableStateOf("")
        rule.setContent {
            CouliTheme {
                Column {
                    PhoneField("", {}, "默认", "清除")
                    PhoneField(
                        phone,
                        { phone = it },
                        "请输入手机号",
                        "清除手机号",
                        prefix = null,
                        accessibilityLabel = "手机号",
                        inputModifier = Modifier.testTag("input"),
                        clearButtonModifier = Modifier.testTag("clear"),
                    )
                }
            }
        }
        rule.onNodeWithText("+86", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("input").assertContentDescriptionEquals("手机号").performTextInput("138")
        rule.onNodeWithTag("input").assertTextEquals("138")
        rule.onNodeWithTag("clear").performClick()
        assertEquals("", phone)
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xxhdpi", fontScale = 2f)
    fun aLongAlertScrollsAndKeepsItsButtons() {
        var confirmed = 0
        var dismissed = 0
        rule.setContent {
            CouliTheme {
                Box(Modifier.height(480.dp).testTag("window")) {
                    CouliAlertDialogContent(
                        title = "操作未通过安全校验",
                        confirmText = "知道了",
                        onConfirm = { confirmed += 1 },
                        message = "很长的一段说明".repeat(40),
                        dismissText = "联系客服",
                        onDismiss = { dismissed += 1 },
                        confirmTag = "ok",
                        dismissTag = "cancel",
                    )
                }
            }
        }
        val window = rule.onNodeWithTag("window").fetchSemanticsNode().boundsInRoot
        listOf("ok", "cancel").forEach { tag ->
            val button =
                rule
                    .onNodeWithTag(tag)
                    .assertIsDisplayed()
                    .fetchSemanticsNode()
                    .boundsInRoot
            assertTrue("$tag 在窗口内", button.bottom <= window.bottom)
            rule.onNodeWithTag(tag).performClick()
        }
        assertEquals(1 to 1, confirmed to dismissed)
    }

    /** 真正开窗（不是直接排内容）：句中带链接的正文也要排得定，链接点得到。 */
    @Test
    fun anAlertWithLinksInItsBodySettlesAndOpensThem() {
        var opened = 0
        val body = buildAnnotatedString { withLink(LinkAnnotation.Clickable("terms") { opened += 1 }) { append("《用户协议》") } }
        rule.setContent {
            CouliTheme { CouliAlertDialog("请阅读", "同意", {}, {}, body = { Text(body) }) }
        }
        rule.onNodeWithText("《用户协议》").performFirstLinkClick()
        assertEquals(1, opened)
    }

    @Test
    fun theNavigationBarCanShowAnotherIconAndNoTitle() {
        var closed = 0
        rule.setContent {
            CouliTheme {
                NavBar("", "关闭", { closed += 1 }, navigationIcon = CouliIcons.close, navigationModifier = Modifier.testTag("close"))
            }
        }
        rule.onNodeWithTag("close").performClick()
        assertEquals(1, closed)
        rule.onNodeWithText("").assertDoesNotExist()
    }
}
