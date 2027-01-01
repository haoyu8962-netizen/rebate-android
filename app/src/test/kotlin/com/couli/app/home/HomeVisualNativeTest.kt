package com.couli.app.home

import android.app.Application
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.RebatePage
import com.couli.app.shell.HOME_SEARCH_ENTRY_TAG
import com.couli.app.shell.ShellDraftTexts
import com.couli.app.shell.TAB_SHELL_TAG
import com.couli.core.home.HomeDraftTexts
import com.couli.core.home.HomeLevel
import com.couli.core.router.RouteSource
import com.couli.feature.home.HomeTags
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A2–A5：真实身份、Router 和剪贴板接线；截图以外的可交互约束。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeVisualNativeTest {
    @get:Rule
    val rule = createComposeRule()
    private val host by lazy { HomeVisualTestHost(rule) }

    @After
    fun close() = host.close()

    @Test
    fun guestValueCardDisappearsImmediatelyAfterSessionBecomesMember() {
        host.launch(level = HomeLevel.GUEST)
        rule.onNodeWithTag(HomeVisualFixtures.GUEST_CARD).assertIsDisplayed()
        rule.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag(HomeVisualFixtures.GUEST_CARD))).assertCountEquals(1)
        assertEquals("下单前先在凑狸查返利", HomeDraftTexts.text("home.guest_value.desc"))
        assertEquals("登录领返利", HomeDraftTexts.text("home.guest_value.login"))
        host.port.hold = CompletableDeferred()
        host.login()
        rule.onNodeWithTag(HomeVisualFixtures.GUEST_CARD).assertDoesNotExist()
        rule.onNodeWithTag(HomeVisualFixtures.GUEST_LOGIN).assertDoesNotExist()
    }

    @Test
    fun memberHasNoValueCard() {
        host.launch()
        rule.onNodeWithTag(HomeVisualFixtures.GUEST_CARD).assertDoesNotExist()
    }

    @Test
    fun basicModeShowsGuestValueButAllHomeRequestsStayAnonymous() {
        host.tokens.save("stale-access", "stale-refresh", "full", "stale-user")
        host.launch(level = HomeLevel.BASIC)
        rule.onNodeWithTag(HomeVisualFixtures.GUEST_CARD).assertIsDisplayed()
        assertTrue(host.port.pageCalls.isNotEmpty())
        assertTrue(host.port.itemCalls.isNotEmpty())
        assertTrue(host.port.pageCalls.all { it.anonymous && it.expectedAccount == null })
        assertTrue(host.port.itemCalls.all { it.second.anonymous && it.second.expectedAccount == null })
    }

    @Test
    fun guestLoginUsesRouterWithInAppSource() {
        host.launch(level = HomeLevel.GUEST)
        rule.onNodeWithTag(HomeVisualFixtures.GUEST_LOGIN).performClick()
        host.idle()
        val outcome = checkNotNull(host.routing.router.lastOutcome.value)
        assertEquals("Login", outcome.request.route)
        assertEquals(RouteSource.IN_APP.raw, outcome.request.source)
    }

    @Test
    fun searchEntryUsesTheDraftKeyAndButtonSemantics() {
        host.launch()
        val text = HomeDraftTexts.text("search.placeholder")
        assertEquals("搜商品名，或粘贴商品链接", text)
        rule
            .onNodeWithTag(HOME_SEARCH_ENTRY_TAG)
            .assert(hasText(text))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(!SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText))
    }

    /** AI 入口只在底栏：搜索行右边是查返利和铃铛。 */
    @Test
    fun theSearchRowHasTheBellInsteadOfAnAiEntry() {
        host.launch()
        val row = hasAnyAncestor(hasTestTag(TAB_SHELL_TAG)) and !hasAnyAncestor(hasTestTag(HomeTags.LIST))
        rule.onNodeWithTag(BELL).assert(row and hasClickAction()).assertContentDescriptionEquals("消息中心")
        rule.onAllNodes(hasContentDescription("问 AI") or hasText("问 AI")).assertCountEquals(0)
        rule.onAllNodes(hasText(AI_TAB)).assertCountEquals(1)
    }

    /** 入口关闭时底栏换成「搜索」由 FuNavBarTabShellTest 与 AgentEntryWiringTest 看；这里只看首页自己没有别的 AI 入口。 */
    @Test
    fun closedAiEntryFlagLeavesNoAiEntryOnTheHomePage() {
        host.config = Json.parseToJsonElement("""{"features":{"flags":{"agent.entry.visible":false}}}""").jsonObject
        host.launch()
        rule.onAllNodes(hasContentDescription("问 AI") or hasText("问 AI")).assertCountEquals(0)
        rule.onNodeWithTag(BELL).assertExists()
    }

    @Test
    fun automaticReadOffHasOneLookupCardAndNoPasteButton() {
        host.launch(autoRead = false)
        assertLookupCard()
    }

    @Test
    fun automaticReadOnHasTheSameLookupCardAndNoPasteButton() {
        host.launch(autoRead = true)
        assertLookupCard()
    }

    /** 首页不放粘贴入口（D-29）：查返利卡整张只有一个点击目标，点开去查返利页，不读剪贴板。 */
    private fun assertLookupCard() {
        val inCard = hasAnyAncestor(hasTestTag(LOOKUP_CARD))
        rule.onAllNodesWithTag(LOOKUP_CARD).assertCountEquals(1)
        rule
            .onNodeWithTag(LOOKUP_CARD)
            .assert(hasClickAction() and hasText("这件能返多少？"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        rule.onAllNodes(hasClickAction() and inCard).assertCountEquals(0)
        rule.onAllNodes(hasText("粘贴", substring = true) and hasAnyAncestor(hasTestTag(HomeTags.LIST))).assertCountEquals(0)
        rule.onAllNodes(hasText("支持淘宝、京东、拼多多", substring = true), useUnmergedTree = true).assertCountEquals(0)
        val art = hasTestTag(HomeVisualFixtures.LOOKUP_ART)
        rule
            .onNode(art, useUnmergedTree = true)
            .assertExists()
            .assertHasNoClickAction()
            .assert(!SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
        val reads = host.system.reads
        rule.onNodeWithTag(LOOKUP_CARD).performClick()
        host.idle()
        assertEquals(RebatePage.LOOKUP, host.clipboard.rebateLookup.page)
        assertEquals("打开查返利页不读剪贴板", reads, host.system.reads)
    }

    private companion object {
        const val LOOKUP_CARD = "rebate.card.0"
        const val BELL = "home.messages"
        const val AI_TAB = ShellDraftTexts.TAB_AGENT
    }
}
