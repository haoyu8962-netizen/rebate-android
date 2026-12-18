package com.couli.app.me

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.home.HomeVisualApi
import com.couli.core.clientcore.AmountMaskStore
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.couli.core.me.MeDraftTexts
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeGates
import com.couli.feature.me.MeTabScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 「我的」页上的推广、补填和收藏入口（BR-INV-07、BR-INV-18、BR-INV-19）：出不出现只看可用路由和服务端给的资料，
 * 正式包的路由表里这些页面还没开放，所以一个都不出现。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1600dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MePromotionTest {
    @get:Rule val rule = createComposeRule()
    private val service = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val env = MeVisualEnv()
    private val api = HomeVisualApi()

    @After fun close() {
        service.cancel()
    }

    private fun profile(vararg changes: Pair<String, JsonElement>) =
        JsonObject(
            MeVisualFixtures.profile() +
                mapOf(
                    "phone_bound" to JsonPrimitive(true),
                    "inviter_bound" to JsonPrimitive(false),
                    "invite_backfill" to Json.parseToJsonElement("""{"eligible":true,"deadline_at":"2040-01-04T20:00:00+08:00"}"""),
                ) + changes,
        )

    private fun launch(
        data: JsonObject,
        extra: Set<String> = OPEN,
    ) {
        env.routes = MeVisualFixtures.routes() + extra
        env.earnings = true
        api.reply = { MeVisualFixtures.ok(data) }
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<Application>()
        val deps =
            MeDeps(
                api,
                env,
                MeGates(service, clock = { MeVisualFixtures.now }),
                MeDraftTexts,
                null,
                clock = { MeVisualFixtures.now },
                service = service,
            )
        rule.setContent {
            CouliTheme {
                Box(
                    Modifier.fillMaxSize().background(CouliColors.backgroundCanvas),
                ) { MeTabScreen(deps, AmountMaskStore(context)) }
            }
        }
        rule.waitForIdle()
    }

    private fun entry(label: String) = rule.onAllNodes(hasText(label) and hasClickAction())

    /** 没有路由覆盖（正式包）：分享赚、我的收藏、补填邀请码都不出现，哪怕服务端说可以补填。 */
    @Test fun nothingNewShowsWhileTheRoutesAreClosed() {
        launch(profile(), extra = emptySet())
        listOf("分享赚", "我的收藏", "补填邀请码").forEach { entry(it).assertCountEquals(0) }
        rule.onNodeWithTag("me.backfill").assertDoesNotExist()
        rule.onNodeWithTag("me.favorites").assertDoesNotExist()
    }

    /** 路由打开以后：补填提示条和收藏各一行，点开去对应的页。 */
    @Test fun theShortcutsOpenTheirPages() {
        launch(profile())
        rule.onNodeWithTag("me.backfill").performScrollTo().performClick()
        rule.onNodeWithTag("me.favorites").performScrollTo().performClick()
        entry("分享赚").assertCountEquals(1)
        assertEquals(listOf("InviteBackfill", "Favorites"), env.opened.map { it.first })
    }

    /** 能不能补填只听服务端的：已经绑了邀请人，或服务端说不行，提示条就没有。 */
    @Test fun theBackfillRowFollowsTheServer() {
        launch(profile("invite_backfill" to Json.parseToJsonElement("""{"eligible":false,"deadline_at":null}""")))
        rule.onNodeWithTag("me.backfill").assertDoesNotExist()
    }

    /**
     * 未满 18 岁的本人（服务端给 invite_blocked_reason=self_minor）：没有「分享赚」「邀请好友」，不显示本人邀请码（BR-INV-18、BR-INV-19）；
     * 邀请人「已绑定 / 未绑定」照常显示，收益看板跟服务端开关走。
     */
    @Test fun aMinorLosesShareInviteAndTheCodeOnly() {
        val code = checkNotNull((MeVisualFixtures.profile()["invite_code"] as? JsonPrimitive)?.content)
        launch(profile("inviter_bound" to JsonPrimitive(true), "invite_blocked_reason" to JsonPrimitive("self_minor")))
        entry("分享赚").assertCountEquals(0)
        entry("邀请好友").assertCountEquals(0)
        rule.onAllNodes(hasText(code, substring = true)).assertCountEquals(0)
        rule.onAllNodes(hasText("已绑定", substring = true)).assertCountEquals(1)
        entry("收益看板").assertCountEquals(1)
    }

    /** 服务端没给邀请码时同样不显示，也不留一个空的复制按钮。 */
    @Test fun aMissingCodeLeavesNoCopyButton() {
        launch(profile("invite_code" to JsonNull))
        rule.onAllNodes(hasText("复制") and hasClickAction()).assertCountEquals(0)
    }

    private companion object {
        val OPEN = setOf("ShareHub", "ProductShare", "InviteShare", "Earnings", "InviteBackfill", "Favorites")
    }
}
