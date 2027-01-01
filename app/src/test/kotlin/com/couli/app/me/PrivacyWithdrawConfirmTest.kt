package com.couli.app.me

import android.app.Application
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.junit4.v2.createComposeRule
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

/**
 * 真实隐私中心页上的三条规则（只看界面上显示的字）：
 * - 撤回确认框按先后用哪一句（BR-TEXT-14 表 D）：从强更页进来 → 没登录 → 已登录有注销入口 → 已登录没有注销入口；两个按钮与撤回动作不变；
 * - 撤回同意卡片的说明不叫人去用注销（2026-12-29 变更）；没登录的人不说会退出登录（AC-S1-77 ④）；
 * - 本端没有要向用户申请的权限时不显示「系统权限」（BR-ID-13 细则、AC-S1-135）。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions")
class PrivacyWithdrawConfirmTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PrivacyVisualTestHost(rule) }

    @After fun tearDown() = host.close()

    // ---------------------------------------------------------------- 确认框用哪一句

    @Test fun guestIsToldOnlyAboutBasicMode() {
        host.launchPrivacy(session = "privacy_guest")
        openDialog()
        assertSentence(GUEST)
        assertFalse("没登录：不说退出登录、不提注销", dialogTexts().any { "退出登录" in it || "注销" in it })
    }

    @Test fun memberWithoutADeletionEntryIsNotSentToDeletion() {
        host.env.routes = WITHOUT_DELETION
        host.launchPrivacy()
        openDialog()
        assertSentence(BETA)
        assertFalse("没有注销入口：不提注销", dialogTexts().any { "注销" in it })
    }

    @Test fun memberWithADeletionEntrySeesTheStandardSentence() {
        host.launchPrivacy()
        openDialog()
        assertSentence(AppMeTexts.text("privacy.withdraw.confirm.body"))
    }

    @Test fun fromForceUpdateTheUpdateSentenceWinsForAMember() {
        host.launchPrivacy(session = "privacy_force_update")
        openDialog()
        assertSentence(UPDATE)
        assertFalse("强更下进不了基本模式：不说基本模式", dialogTexts().any { "基本模式" in it })
    }

    @Test fun fromForceUpdateTheUpdateSentenceWinsWithoutADeletionEntry() {
        host.env.routes = WITHOUT_DELETION
        host.launchPrivacy(session = "privacy_force_update")
        openDialog()
        assertSentence(UPDATE)
    }

    @Test fun fromForceUpdateTheUpdateSentenceWinsForAGuest() {
        host.launchPrivacy(session = "privacy_force_update")
        rule.runOnUiThread { host.env.identityFlow.value = PrivacyVisualEnv.guest() }
        host.settle("游客仍能撤回") { host.has(MeTags.PRIVACY_WITHDRAW) }
        openDialog()
        assertSentence(UPDATE)
    }

    /** 页面开着时退出了登录：再打开确认框，用没登录的那一句。 */
    @Test fun theSentenceFollowsTheIdentityOfTheMoment() {
        host.env.routes = WITHOUT_DELETION
        host.launchPrivacy()
        openDialog()
        assertSentence(BETA)
        host.tap(rule.dialogButton(AppMeTexts.text("privacy.withdraw.confirm.cancel")))
        rule.runOnUiThread { host.env.identityFlow.value = PrivacyVisualEnv.guest() }
        host.settle("换成游客后页面仍在") { host.has(MeTags.PRIVACY_WITHDRAW) }
        openDialog()
        assertSentence(GUEST)
        assertEquals("【取消】不撤回", 0, host.env.withdrawals.size)
    }

    /** 换的只是句子：【取消】【确认撤回】照旧，确认恰好撤回一次。 */
    @Test fun buttonsAndTheWithdrawalStayTheSame() {
        host.launchPrivacy(session = "privacy_guest")
        openDialog()
        assertSentence(GUEST)
        host.dialogText("取消").assertExists()
        host.tap(rule.dialogButton("确认撤回"))
        assertFalse("确认后关闭", host.has(MeTags.WITHDRAW_DIALOG))
        assertEquals("恰好撤回一次", listOf(PrivacyVisualEnv.guest()), host.env.withdrawals.toList())
    }

    // ---------------------------------------------------------------- 卡片说明

    @Test fun memberCardDoesNotPointToDeletion() = assertCard("privacy_member", "注销")

    @Test fun guestCardMentionsNeitherLogoutNorDeletion() = assertCard("privacy_guest", "注销", "退出登录")

    @Test fun forceUpdateCardDoesNotPointToDeletion() = assertCard("privacy_force_update", "注销")

    private fun assertCard(
        session: String,
        vararg banned: String,
    ) {
        host.launchPrivacy(session = session)
        host.node(MeTags.PRIVACY_WITHDRAW).assertExists()
        val shown = pageTexts()
        assertTrue("先正：页面上有「撤回同意」", shown.any { it == AppMeTexts.text("privacy_center.withdraw_title") })
        banned.forEach { word -> assertEquals("页面上不出现「$word」", emptyList<String>(), shown.filter { word in it }) }
    }

    // ---------------------------------------------------------------- 系统权限一节

    @Test fun memberSeesNoPermissionSectionWithoutEntries() = assertSection("privacy_member", entries = false)

    @Test fun guestSeesNoPermissionSectionWithoutEntries() = assertSection("privacy_guest", entries = false)

    @Test fun basicModeSeesNoPermissionSectionWithoutEntries() = assertSection("privacy_basic", entries = false)

    @Test fun guestStillSeesTheSectionWhenThereIsAnEntry() = assertSection("privacy_guest", entries = true)

    @Test fun basicModeStillSeesTheSectionWhenThereIsAnEntry() = assertSection("privacy_basic", entries = true)

    private fun assertSection(
        session: String,
        entries: Boolean,
    ) {
        if (entries) host.env.entries = listOf(PrivacyVisualFixtures.behaviorPermissionEntry())
        host.launchPrivacy(session = session)
        val expected = if (entries) 1 else 0
        assertEquals("「系统权限」一节", entries, host.has(MeTags.PRIVACY_PERMISSIONS))
        assertEquals("标题", expected, host.count(AppMeTexts.text("privacy.system_permissions.title")))
        assertEquals("说明", expected, host.count(AppMeTexts.text("privacy.system_permissions.hint")))
        assertEquals("条目", entries, host.has(MeTags.PRIVACY_PERMISSION_PREFIX + "push"))
    }

    // ---------------------------------------------------------------- 辅助

    private fun openDialog() {
        host.tap(MeTags.PRIVACY_WITHDRAW)
        assertTrue("先正：出确认框", host.has(MeTags.WITHDRAW_DIALOG))
    }

    /** 确认框里除标题与两个按钮外，恰好只有 [sentence] 这一句。 */
    private fun assertSentence(sentence: String) {
        assertTrue("句子不为空", sentence.isNotBlank())
        val frame = listOf("title", "cancel", "ok").map { AppMeTexts.text("privacy.withdraw.confirm.$it") }
        assertEquals(listOf(sentence), dialogTexts().filter { it !in frame })
    }

    private fun dialogTexts(): List<String> = texts(TEXT and hasAnyAncestor(PrivacyVisualTestHost.PANE))

    private fun pageTexts(): List<String> = texts(TEXT and !hasAnyAncestor(PrivacyVisualTestHost.PANE))

    private fun texts(matcher: SemanticsMatcher): List<String> =
        rule
            .onAllNodes(matcher, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .flatMap { it.shown() }

    private fun SemanticsNode.shown(): List<String> = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

    private companion object {
        val TEXT = SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)
        val WITHOUT_DELETION = setOf("Agreement", "Help")
        const val GUEST = "撤回后本机会进入基本模式，只能浏览"
        const val BETA = "撤回后本机会退出登录并进入基本模式，只能浏览。账号和数据不会删除"
        const val UPDATE = "撤回后，更新完要重新同意隐私政策才能使用完整功能。已登录的会退出登录，账号和数据不会删除"
    }
}
