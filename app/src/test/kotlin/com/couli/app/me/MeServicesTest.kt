package com.couli.app.me

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.clientcore.AmountMaskStore
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.couli.core.me.MeDraftTexts
import com.couli.core.me.MeLevel
import com.couli.core.me.MeView
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeEnv
import com.couli.feature.me.MeGates
import com.couli.feature.me.MeIdentity
import com.couli.feature.me.MeTabScreen
import com.couli.feature.me.MeTags
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 「我的」页的入口（app-me D-21、BR-TEXT-28～30）：提现记录进宫格、钱包从余额卡进；原有入口一个不少；更多服务只在会员、读取成功时补上。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1600dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MeServicesTest {
    @get:Rule val rule = createComposeRule()
    private val service = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val base = MeVisualEnv()
    private var forced = false
    private val env =
        object : MeEnv by base {
            override fun moreServicesEnabled() = true

            override fun forceUpdateContext() = forced
        }
    private val api = Pages()

    @After fun close() {
        service.cancel()
    }

    private fun launch(
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        base.routes = MeVisualFixtures.routes() + setOf("WithdrawRecords", "Rules")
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
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                CouliTheme(darkTheme = dark) {
                    Box(Modifier.fillMaxSize().background(CouliColors.backgroundCanvas)) { MeTabScreen(deps, AmountMaskStore(context)) }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun pages() = api.calls.count { it.operationId == "getPage" }

    @Test fun recordsAndWalletEachHaveOneEntryAndNothingElseIsLost() {
        launch()
        val wallet = hasText("钱包") and hasClickAction()
        rule.onAllNodes(wallet).assertCountEquals(1)
        rule.onNode(wallet).performClick()
        rule.onNode(hasText("提现记录") and hasClickAction()).performScrollTo().performClick()
        assertEquals(listOf("Wallet", "WithdrawRecords"), base.opened.map { it.first })
        rule.onNode(wallet and hasAnyAncestor(hasTestTag(MeTags.ME_BALANCE))).assertExists()
        val group = hasAnyAncestor(hasTestTag(MeTags.ME_GRID_PREFIX + MeView.GROUP_ORDERS))
        rule.onAllNodes(group and hasClickAction()).assertCountEquals(3)
        listOf("我的订单", "提现记录", "余额流水").forEach { rule.onNode(group and hasText(it) and hasClickAction()).assertExists() }
        rule.onNode(hasText("找回订单")).assertDoesNotExist()
        listOf("我的订单", "余额流水", "邀请好友", "帮助中心", "联系客服", "授权管理").forEach {
            rule.onNode(hasText(it) and hasClickAction()).performScrollTo().assertIsDisplayed()
        }
        rule.onNodeWithTag("me.settings").assertIsDisplayed()
    }

    /** 账户没读出来时不画余额卡、不编一个 0；也不去要更多服务。 */
    @Test fun whenTheAccountFailsToLoadNoBalanceIsMadeUp() {
        api.me = MeVisualFixtures.offline()
        launch()
        rule.onNodeWithTag(MeTags.ME_BALANCE).assertDoesNotExist()
        rule.onNode(hasText("¥0.00")).assertDoesNotExist()
        rule.onNode(hasText("钱包") and hasClickAction()).performScrollTo().assertIsDisplayed()
        assertEquals(0, pages())
    }

    /** 隐藏金额打开时，余额和预估都遮住，读屏也不念数字。 */
    @Test fun hiddenAmountsStayHiddenEverywhere() {
        launch()
        rule.onNodeWithContentDescription("隐藏金额").performClick()
        rule.waitForIdle()
        val money =
            rule
                .onAllNodes(
                    hasText("¥", substring = true) or
                        androidx.compose.ui.test
                            .hasContentDescription("元", substring = true),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
        assertTrue("隐藏后不应再有金额：${money.size}", money.isEmpty())
        rule.onAllNodes(hasText("****", substring = true), useUnmergedTree = true).fetchSemanticsNodes().let { assertTrue(it.size >= 2) }
    }

    /** 只为注销而登录的会话、被强制更新拦住的会话，都不去要更多服务。 */
    @Test fun restrictedSessionsNeverAskForServices() {
        base.scope = "deletion_only"
        api.page = services("买前必读" to "Rules")
        launch()
        assertEquals(0, pages())
        rule.onNodeWithText("买前必读").assertDoesNotExist()
    }

    @Test fun aForcedUpdateNeverAsksForServices() {
        forced = true
        api.page = services("买前必读" to "Rules")
        launch()
        assertEquals(0, pages())
        rule.onNodeWithText("买前必读").assertDoesNotExist()
    }

    @Test fun servicesFromTheServerJoinTheLastGroup() {
        api.page = services("买前必读" to "Rules")
        launch()
        rule.onNode(hasText("买前必读") and hasAnyAncestor(hasTestTag(MeTags.ME_GRID_PREFIX + "more"))).performScrollTo().performClick()
        assertEquals("Rules", base.opened.single().first)
        assertEquals(1, pages())
    }

    @Test fun aFailedReadKeepsTheBuiltInEntries() {
        launch()
        assertEquals(1, pages())
        listOf("帮助中心", "联系客服", "授权管理").forEach { rule.onNodeWithText(it).assertExists() }
        rule.onNode(hasText("加载", substring = true)).assertDoesNotExist()
    }

    @Test fun aServerEntryNeverDuplicatesABuiltInOne() {
        api.page = services("帮助中心" to "Rules", "联系客服" to "Notice")
        launch()
        listOf("帮助中心", "联系客服").forEach { rule.onAllNodesWithText(it).assertCountEquals(1) }
    }

    @Test fun guestsNeverAskForServices() {
        base.identityFlow.value = MeIdentity(MeLevel.GUEST, null, 2, CallEpochs(0, 0))
        launch()
        assertTrue(api.calls.isEmpty())
        rule.onNodeWithText("提现记录").assertDoesNotExist()
        listOf("帮助中心", "设置").forEach { rule.onNodeWithText(it).assertExists() }
    }

    @Test fun servicesLeaveWithTheAccount() {
        api.page = services("买前必读" to "Rules")
        launch()
        rule.onNodeWithText("买前必读").assertExists()
        rule.runOnUiThread { base.identityFlow.value = MeIdentity(MeLevel.GUEST, null, 2, CallEpochs(0, 0)) }
        rule.waitForIdle()
        rule.onNodeWithText("买前必读").assertDoesNotExist()
    }

    @Test fun servicesLight() = capture("MeServices-light")

    @Test fun servicesDark() = capture("MeServices-dark", dark = true)

    @Test
    @Config(qualifiers = "w390dp-h2600dp-xhdpi")
    fun servicesFont200() = capture("MeServices-font200-w390", fontScale = 2f)

    private fun capture(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        api.page = services("买前必读" to "Rules")
        launch(dark, fontScale)
        rule.onRoot().captureRoboImage("src/test/snapshots/me-v/$name.png")
    }

    private fun services(vararg entries: Pair<String, String>): ApiResult {
        val hash = "b".repeat(64)
        val items =
            entries.joinToString(",") { (title, route) ->
                """{"title":"$title","icon":{"url":"https://img.example.test/$hash.svg","sha256":"$hash"},"action":{"route":"$route"}}"""
            }
        val page =
            """{"page_key":"me","version":3,"ttl_sec":600,"sections":[{"id":"more_services","type":"icon_grid","version":1,
            "data_source":{"kind":"static","items":[$items]}}]}"""
        return ApiResult.Success(Json.parseToJsonElement(page).jsonObject, "me-services", null)
    }

    private class Pages : PageApi {
        var me: ApiResult = MeVisualFixtures.ok()
        var page: ApiResult = MeVisualFixtures.failure()
        val calls = mutableListOf<ApiCall>()

        override suspend fun send(call: ApiCall): ApiResult {
            calls += call
            return if (call.operationId == "getPage") page else me
        }

        override fun cancelOwned(owner: CallOwnership) = Unit

        override fun epochs() = CallEpochs(0, 0)
    }
}
