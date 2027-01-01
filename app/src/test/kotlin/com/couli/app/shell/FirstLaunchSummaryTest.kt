package com.couli.app.shell

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.home.HomeVisualPrivacyStore
import com.couli.app.privacy.AppPrivacy
import com.couli.app.routing.AppRouting
import com.couli.app.routing.RoutingPrivacyHooks
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.RetryScheduler
import com.couli.core.router.PrivacyState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 首启说明提不提注销（BR-TEXT-14 表 D `privacy.first_launch.summary` / `.summary_beta`，BR-ID-27 细则「内测包不显示注销入口」）：
 * 没有注销入口的安装包不提，有入口的才提；其余要点两种包都在。经真实 AppShell + AppRouting，按路由可用性区分。
 * 正文待法务定稿，这里只核对要点，不固定整段文字。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
class FirstLaunchSummaryTest {
    @get:Rule val rule = createComposeRule()

    private lateinit var privacy: AppPrivacy

    private fun launch(openRoutes: Set<String>) {
        val context: Context = ApplicationProvider.getApplicationContext()
        val gate =
            PrivacyGate(
                HomeVisualPrivacyStore("not_decided").also { it.consentedVersion = null },
                { 1L },
                bundledPolicyVersion = "3",
            ).apply {
                withdrawalCleanup = {}
                retryScheduler = RetryScheduler { _, _ -> }
            }
        privacy = AppPrivacy(gate, environmentSettled = { true }, clock = { 1L }).also { it.coldStart() }
        val environment = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() }
        val routing =
            AppRouting(
                context,
                environment,
                clock = { 1L },
                initialPrivacy = privacy.conclusion,
                privacyHooks = RoutingPrivacyHooks(promptShowing = { privacy.promptShowing }),
            ).also { it.availabilityOverrides = { openRoutes } }
        privacy.onConclusionChanged { routing.privacy.value = it }
        assertEquals("前提：注销入口是否可用", "DeleteAccount" in openRoutes, "DeleteAccount" in routing.availableRoutes())
        rule.setContent { AppShell(routing = routing, privacy = privacy, homeContent = { Box(Modifier) }) }
        rule.waitForIdle()
    }

    /** 弹窗里显示的全部文字（标题、正文、链接、按钮）。 */
    private fun shownTexts(tag: String): List<String> =
        rule
            .onAllNodes(hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
            .map { it.text }

    private fun body(): String = shownTexts(LAUNCH_PRIVACY_TAG).filter { it.length > SHORT_LABEL }.joinToString("\n")

    private fun assertOtherPoints(body: String) {
        listOf("设备信息", "手机号", "《个人信息收集清单》", "第三方 SDK", "只在你同意后才会启动", "《第三方共享清单》", "隐私中心", "撤回同意")
            .forEach { assertTrue("要点「$it」要在：$body", it in body) }
        assertTrue("最后一句完整：$body", body.endsWith("。"))
    }

    @Test
    fun buildWithoutDeletionEntryDoesNotMentionDeletion() {
        launch(emptySet())
        val texts = shownTexts(LAUNCH_PRIVACY_TAG)
        assertTrue("前提：首启说明已显示：$texts", texts.any { "撤回同意" in it })
        assertEquals("没有注销入口就不提注销", emptyList<String>(), texts.filter { "注销" in it })
        assertOtherPoints(body())
    }

    @Test
    fun anotherOpenedRouteDoesNotCountAsADeletionEntry() {
        launch(setOf("InviteBackfill"))
        assertEquals(emptyList<String>(), shownTexts(LAUNCH_PRIVACY_TAG).filter { "注销" in it })
    }

    @Test
    fun buildWithDeletionEntryTellsHowToDeleteTheAccount() {
        launch(setOf("DeleteAccount"))
        val body = body()
        assertTrue("有注销入口的包要写注销：$body", "注销账号" in body)
        assertOtherPoints(body)
    }

    @Test
    fun choicesAreTheSameInABuildWithoutDeletionEntry() {
        launch(emptySet())
        rule.onNodeWithTag(PRIVACY_DISAGREE_TAG).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(SECOND_NOTICE_TAG).assertIsDisplayed()
        assertEquals("二次说明也不提注销", emptyList<String>(), shownTexts(SECOND_NOTICE_TAG).filter { "注销" in it })
        assertEquals("点【不同意】还没有作出决定", PrivacyState.NOT_DECIDED, privacy.conclusion)
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).performClick()
        rule.waitForIdle()
        assertEquals(PrivacyState.CONSENTED, privacy.conclusion)
        rule.onNodeWithTag(LAUNCH_PRIVACY_TAG).assertDoesNotExist()
    }

    private companion object {
        /** 链接、按钮这类短文字不算正文。 */
        const val SHORT_LABEL = 30
    }
}
