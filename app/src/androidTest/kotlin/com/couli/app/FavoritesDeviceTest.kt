package com.couli.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.discovery.DiscoveryActions
import com.couli.app.discovery.DiscoverySession
import com.couli.app.discovery.DiscoverySource
import com.couli.app.discovery.FAVORITES
import com.couli.app.discovery.FavoritesPage
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.couli.core.me.MeLevel
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeEnv
import com.couli.feature.me.MeGates
import com.couli.feature.me.MeIdentity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 真实设备返回键、确认框与异步删除。仅把会话和接口换为设备内的固定数据，不修改应用登录状态或路由表。 */
@RunWith(AndroidJUnit4::class)
class FavoritesDeviceTest {
    @get:Rule val rule = createComposeRule()
    private val api = DeviceFavoritesApi()
    private val env = DeviceFavoritesEnv()
    private var backs = 0

    private fun launch(large: Boolean = false) {
        rule.setContent {
            val scope = rememberCoroutineScope()
            val session =
                remember {
                    val deps = MeDeps(api, env, MeGates(scope), service = scope)
                    DiscoverySession(deps, env.identity(), emptyList(), DiscoverySource.Favorites)
                }
            DisposableEffect(session) { onDispose { session.close() } }
            LaunchedEffect(session.generation) { session.fetch() }
            val actions =
                DiscoveryActions(
                    onBack = { backs++ },
                    onLoad = session::load,
                    onDetail = { error("management opened detail") },
                    purchaseStatus = { "on" },
                    amountHidden = large,
                    manager = session.favorites,
                )
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, if (large) 2f else 1f)) {
                CouliTheme(darkTheme = large) {
                    val width = if (large) Modifier.widthIn(max = 320.dp) else Modifier
                    Box(width.fillMaxSize().background(CouliColors.backgroundCanvas)) {
                        FavoritesPage(session.state, actions)
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun deleteWaitsForConfirmationAndDoesNotLeaveThePageWhileBusy() {
        launch()
        rule.onNodeWithText("有 2 件收藏的商品暂时看不到").assertIsDisplayed()
        rule.onNodeWithText("管理").performClick()
        rule.onNodeWithText("清除").assertDoesNotExist()
        val row = rule.onNodeWithText("蓝牙音箱", substring = true)
        row.performClick()
        row.assertIsOn()
        rule.onNodeWithText("全选").assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Indeterminate))
        rule.onNodeWithText("删除（1）").performClick()
        rule.onNodeWithText("从收藏夹删除选中的 1 件商品？").assertIsDisplayed()
        assertEquals(listOf("listFavorites"), api.calls.map { it.operationId })
        rule.onNode(hasText("删除") and hasAnyAncestor(isDialog())).performClick()
        rule.onNodeWithText("完成").assertIsNotEnabled()
        rule.onNodeWithText("全选").assertIsNotEnabled()
        Espresso.pressBack()
        assertEquals(0, backs)
        api.complete.complete(Unit)
        rule.onNodeWithText("管理").assertIsDisplayed()
        row.assertDoesNotExist()
        rule.onNodeWithText("陶瓷茶杯", substring = true).assertExists()
        assertEquals(listOf("listFavorites", "batchDeleteFavorites"), api.calls.map { it.operationId })
    }

    @Test fun largeTextDarkModeCanCancelAndExitWithoutAnyWrite() {
        launch(large = true)
        rule.onNodeWithText("管理").performClick()
        rule.onNodeWithText("全选").performClick()
        rule.onNodeWithText("删除（2）").assertIsDisplayed().performClick()
        rule.onNodeWithText("从收藏夹删除选中的 2 件商品？").assertIsDisplayed()
        Espresso.pressBack()
        rule.onNodeWithText("全选").assertIsOn()
        Espresso.pressBack()
        rule.onNodeWithText("管理").assertIsDisplayed()
        rule.onNodeWithText("清除").performScrollTo().performClick()
        rule.onNodeWithText("从收藏夹删除选中的 2 件商品？").assertIsDisplayed()
        Espresso.pressBack()
        assertEquals(0, backs)
        assertEquals(listOf("listFavorites"), api.calls.map { it.operationId })
    }
}

private class DeviceFavoritesApi : PageApi {
    val calls = mutableListOf<ApiCall>()
    val complete = CompletableDeferred<Unit>()

    override suspend fun send(call: ApiCall): ApiResult {
        calls += call
        val data =
            when (call.operationId) {
                "listFavorites" -> {
                    val rows =
                        listOf(
                            row("jd:1", "便携蓝牙音箱"),
                            row("jd:2", "白瓷陶瓷茶杯"),
                            row("jd:3", "旧款商品", basis = "no_rebate"),
                            """{"platform":"jd","product_key":"jd:4","invalid":true,"product_card":{"title":"失效","image":null}}""",
                        )
                    """{"items":[${rows.joinToString(",")}],"next_cursor":null}"""
                }

                "batchDeleteFavorites" -> {
                    check(!call.idempotencyKey.isNullOrBlank() && call.expectedAccount == "device-favorites")
                    complete.await()
                    "{}"
                }

                else -> {
                    error(call.operationId)
                }
            }
        return ApiResult.Success(Json.parseToJsonElement(data), "device-favorites", call.idempotencyKey)
    }

    private fun row(
        key: String,
        name: String,
        basis: String = "normal",
    ) = """{"platform":"jd","product_key":"$key","invalid":false,
         "product_card":{"platform":"jd","product_key":"$key","title":"$name","availability":"ok",
         "rebate_basis":"$basis","price_fen":8900,"final_price_fen":7900,"coupon_fen":1000,
         "rebate_min_fen":234,"rebate_max_fen":234,"cta":{"text_key":"btn.buy.rebate"}}}"""

    override fun epochs() = CallEpochs(0, 0)

    override fun cancelOwned(owner: CallOwnership) = Unit
}

internal class DeviceFavoritesEnv : MeEnv {
    override val identityFlow = MutableStateFlow(MeIdentity(MeLevel.MEMBER, "device-favorites", 1, CallEpochs(0, 0)))
    override val withdrawing = MutableStateFlow(false)

    override fun identity() = identityFlow.value

    override fun sessionScope() = "full"

    override fun availableRoutes() = setOf(FAVORITES)

    override fun open(
        route: String,
        params: JsonObject,
    ) = error(route)

    override fun configData(): JsonObject? = null

    override fun copy(text: String) = error("copy")

    override fun forceUpdate() = error("forceUpdate")

    override fun earningsFlag() = false

    override fun customerService(fromRoute: String) = error(fromRoute)

    override fun notificationStatus() = error("notificationStatus")

    override fun notificationDeniedAt(): Long? = null

    override fun openNotificationSettings() = error("openNotificationSettings")

    override fun permissionEntries() = emptyList<JsonObject>()

    override fun permissionStatus(type: String) = error(type)

    override fun openAppSettings() = error("openAppSettings")

    override fun requestFullFunction() = error("requestFullFunction")

    override fun forceUpdateContext() = false

    override fun enteredBy10006(identity: MeIdentity) = false

    override fun deviceRegistered() = true

    override fun consentedPrivacyVersion(): Int? = null

    override fun legalPrivacyVersion(): Int? = null

    override fun cacheBytes(): Long? = null

    override fun clearCache() = error("clearCache")

    override fun appVersion() = "1.0.0"

    override fun appBuild() = "1"

    override fun diagnosticsFields() = JsonObject(emptyMap())

    override fun logout(
        identity: MeIdentity,
        stillHere: () -> Boolean,
    ) = error("logout")

    override fun withdrawConsent(identity: MeIdentity) = error("withdrawConsent")

    override fun close(entryId: String?) = error("close")
}
