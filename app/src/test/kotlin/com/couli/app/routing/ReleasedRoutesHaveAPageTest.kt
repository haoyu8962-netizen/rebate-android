package com.couli.app.routing

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.me.ME_ROUTES
import com.couli.app.privacy.AppPrivacy
import com.couli.app.shell.AppShell
import com.couli.app.shell.ShellTab
import com.couli.app.shell.shellRoutePages
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.designsystem.CouliTheme
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.PrivacyStore
import com.couli.core.privacy.RetryScheduler
import com.couli.core.router.RouteRequest
import com.couli.core.router.RouteSource
import com.couli.core.router.SessionState
import com.couli.core.router.UpdateCheck
import com.couli.generated.Routes
import java.io.File
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 契约里安卓已放行（since.android 有值、不是 debug_only）的每一条路由：要么外壳登记了页面，要么在「本端没有承载页」的不可用名单里、由守卫给升级提示。
 * 漏掉任何一条，正式包里就会打开只有英文路由名的占位页。契约以后新放行一条路由而本端没跟上时，本用例直接指出名字。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class ReleasedRoutesHaveAPageTest {
    @get:Rule
    val rule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val clock = OffsetDateTime.parse("2026-11-04T12:00:00+08:00").toInstant().toEpochMilli()

    private class MemoryStore : PrivacyStore {
        override var decisionRaw: String = "consented"
        override var consentedVersion: String? = "3"
        override var consentedAtMillis: Long? = 0L
        override var basicMode: Boolean = false
        override var withdrawalCleanupPending: Boolean = false
    }

    private val privacy =
        AppPrivacy(
            PrivacyGate(MemoryStore(), clock = { clock }, bundledPolicyVersion = "3").apply { retryScheduler = RetryScheduler { _, _ -> } },
            environmentSettled = { true },
            clock = { clock },
        ).also { it.coldStart() }

    private val routing =
        AppRouting(
            context,
            EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() },
            clock = { clock },
            initialPrivacy = privacy.conclusion,
            privacyHooks = RoutingPrivacyHooks(),
            initialUpdate = UpdateCheck.OK,
        ).also { it.availabilityOverrides = { emptySet() } }

    private val released: Set<String> =
        Routes.all.values
            .filter { it.sinceAndroid != null && !it.debugOnly }
            .map { it.name }
            .toSet()

    /** 推入页面的登记表 + 「我的」类页面（接线后登记）+ 五个 Tab 根（在 Tab 外壳里渲染）。 */
    private fun hosted(): Set<String> = shellRoutePages(routing, privacy, NavHostController(context), {}).keys + ME_ROUTES + ShellTab.routes

    @Test
    fun everyReleasedRouteHasAPageOrIsListedAsUnavailable() {
        assertTrue("路由表确实读到了", released.size > MIN_RELEASED)
        val unhosted = routing.guardState().unhostedRoutes
        val stray = released - hosted() - unhosted - DISPATCHED
        assertEquals("这些路由已放行却没有页面，也不在不可用名单里", emptySet<String>(), stray)
        assertTrue("不可用的路由也不出现在可用路由集合里", routing.availableRoutes().intersect(unhosted + DISPATCHED).isEmpty())
        // 本地发布闸里的两条有页面、只是关着门：打开闸之后名单里只剩没有页面的
        routing.availabilityOverrides = { GATED }
        val both = routing.guardState().unhostedRoutes.intersect(hosted())
        assertEquals("名单里的路由不该又有页面（接上页面时要从名单里去掉）", emptySet<String>(), both)
    }

    @Test
    fun openingARouteWithoutAPageShowsTheUpgradePromptNeverThePlaceholder() {
        rule.runOnUiThread { routing.updateSession(SessionState.PHONE_BOUND, resumePending = false) }
        rule.setContent {
            CouliTheme {
                AppShell(routing = routing, privacy = privacy, homeContent = { Text("home") }, navController = rememberNavController())
            }
        }
        settle()
        PARAMS.forEach { (route, params) ->
            rule.runOnUiThread { routing.router.open(RouteRequest(route, params, RouteSource.IN_APP), routing.guardState()) }
            settle()
            assertTrue("$route：升级提示页", has(UPGRADE_PAGE_TAG))
            assertFalse("$route：不得进占位页", has(ROUTE_PAGE_TAG_PREFIX + route))
        }
    }

    /** 授权说明按路由名打开时进授权管理（登记的是同一页），不显示与更新有关的说明。 */
    @Test
    fun authSheetRouteIsHostedInsteadOfTheUpgradePrompt() {
        assertTrue("AuthSheet 登记了页面", "AuthSheet" in hosted())
        assertFalse("AuthSheet 不在不可用名单里", "AuthSheet" in routing.guardState().unhostedRoutes)
    }

    /** 三处接线只在完整 App 里生效，外壳单测碰不到：按源码核对，拆掉任何一处都会退回「点了没反应」或占位页。 */
    @Test
    fun releaseWiringOfTheFormerDeadEndsStaysInPlace() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }

        fun source(path: String) = File(root, "app/src/main/kotlin/com/couli/app/$path").readText().filterNot(Char::isWhitespace)
        assertTrue(
            "升级提示页接上真实的选店与打开",
            source("shell/AppShell.kt").contains("upgradeStore=remember(update){update?.let{UpgradeStore(it::canGoToStore,it::goToStore)}"),
        )
        assertTrue("桥 cs.open 接上统一客服出口", source("AppModule.kt").contains("customerService={me.get().cs}"))
        assertTrue(
            "AuthSheet 打开的是授权管理页",
            source("shell/ShellRoutePages.kt").contains("AUTH_SHEET_ROUTEto{page->search?.trade?.let{AuthManageRoute(it,search)"),
        )
    }

    private fun settle() {
        repeat(SETTLE_ROUNDS) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
        }
    }

    private fun has(tag: String): Boolean = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private companion object {
        const val SETTLE_ROUNDS = 6
        const val MIN_RELEASED = 20

        /** 不是页面、守卫放行后直接分流的路由（邀请链接，见 InviteLinkRoutingTest）。 */
        val DISPATCHED = setOf("InviteLink")
        val GATED = setOf("DeleteAccount", "InviteBackfill")
        val NONE = JsonObject(emptyMap())
        val TAOBAO = JsonObject(mapOf("platform" to JsonPrimitive("taobao")))
        val PARAMS = mapOf("Launch" to NONE, "BasicMode" to NONE, "JumpTip" to TAOBAO, "AgentConsent" to NONE)
    }
}
