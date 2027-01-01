package com.couli.app.discovery

import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.home.HomeVisualApi
import com.couli.app.me.MeVisualEnv
import com.couli.app.me.MeVisualFixtures
import com.couli.app.routing.RouteDestination
import com.couli.app.share.PromotionFixture.Companion.favorite
import com.couli.app.share.PromotionFixture.Companion.favorites
import com.couli.app.share.PromotionFixture.Companion.json
import com.couli.core.designsystem.CouliTheme
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.PageApi
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeGates
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h956dp-xhdpi")
class FavoriteControlsTest {
    @get:Rule val rule = createComposeRule()
    private val dispatcher = StandardTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val api = HomeVisualApi()
    private val env = MeVisualEnv().apply { routes += FAVORITES }
    private var backs = 0
    private lateinit var systemBack: OnBackPressedDispatcher
    private val version = mutableLongStateOf(0L)

    @After fun close() {
        scope.cancel()
    }

    private fun show(
        deleteReply: CompletableDeferred<Unit>? = null,
        vararg extra: String,
    ) {
        val service =
            object : PageApi by api {
                override suspend fun send(call: ApiCall): ApiResult {
                    val response = api.send(call)
                    if (call.operationId == "batchDeleteFavorites") deleteReply?.await()
                    return response
                }
            }
        val deps = MeDeps(service, env, MeGates(scope), service = scope)
        val items =
            favorites(
                favorite("jd:1", "音箱"),
                favorite("jd:2", "茶杯"),
                favorite("jd:3", "失效商品", invalid = true),
                favorite("jd:4", "无返利商品", basis = "no_rebate"),
                *extra,
            )
        api.reply = { MeVisualFixtures.ok(if (it.operationId == "listFavorites") items else json("{}")) }
        val route = RouteDestination(FAVORITES, "{}", false)
        rule.setContent {
            systemBack = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            val session = rememberDiscoverySession(route, deps, env.identity(), emptyList())
            val actions =
                DiscoveryActions(
                    { backs++ },
                    session::load,
                    { error("管理时不应打开详情") },
                    { "on".also { version.longValue } },
                    amountHidden = true,
                    manager = session.favorites,
                )
            CouliTheme { FavoritesPage(session.state, actions) }
        }
        rule.waitForIdle()
    }

    private fun back() {
        rule.runOnUiThread { systemBack.onBackPressed() }
        rule.waitForIdle()
    }

    private fun dialogButton(label: String) = rule.onNode(hasText(label) and hasAnyAncestor(isDialog()))

    @Test fun selectAllExposesMixedStateAndOnlyCountsVisibleRows() {
        show()
        rule.onNodeWithText("管理").performClick()
        val all = rule.onNodeWithText("全选")
        all.assertIsOff()
        rule.onNodeWithText("茶杯", substring = true).performClick()
        all.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Indeterminate))
        all.performClick()
        all.assertIsOn()
        rule.onNodeWithText("删除（2）").assertIsDisplayed()
        all.performClick()
        all.assertIsOff()
        rule.onNodeWithText("删除").assertIsNotEnabled()
        assertEquals(1, api.calls.size)
    }

    /** 管理态只留主价和券标签：没有券前副行、说明按钮和返利（D-10）。 */
    @Test fun aManagedRowKeepsOnlyThePriceAndTheCoupon() {
        show()
        rule.onNodeWithText("管理").performClick()
        rule.onAllNodesWithText("¥10 券", substring = true).assertCountEquals(2)
        rule.onAllNodesWithText("券前", substring = true).assertCountEquals(0)
        rule.onAllNodesWithText("¥89", substring = true).assertCountEquals(0)
        rule.onNodeWithContentDescription("价格与返利说明").assertDoesNotExist()
    }

    /** 预售的标签与说明跟着价格走（BR-PRICE-22），管理态也要有；不是预售的没有。 */
    @Test fun aManagedPresaleRowStillSaysItIsAPresale() {
        show(extra = arrayOf(favorite("jd:5", "预订的灯").replace(""""price_fen":8900""", """"is_presale":true,"price_fen":8900""")))
        rule.onNodeWithText("管理").performClick()
        rule.onNodeWithText("预订的灯", substring = true).assertExists()
        rule.onAllNodesWithText("预售", substring = true).assertCountEquals(1)
        rule.onAllNodesWithText("定金与尾款以下单页为准", substring = true).assertCountEquals(1)
    }

    @Test fun cancelKeepsTheCheckmarksAndBackFirstLeavesManagement() {
        show()
        rule.onNodeWithText("管理").performClick()
        rule.onNodeWithText("删除").assertIsNotEnabled()
        rule.onNodeWithText("清除").assertDoesNotExist()
        rule.onNodeWithText("有 2 件收藏的商品暂时看不到").assertExists()
        rule.onAllNodes(isToggleable()).assertCountEquals(3)
        val product = rule.onNodeWithText("音箱", substring = true)
        product.performClick()
        product.assertIsOn()
        rule.onNodeWithText("茶杯", substring = true).assertIsOff()
        rule.onAllNodesWithText("2.34", substring = true).assertCountEquals(0)
        rule.onNodeWithText("删除（1）").performClick()
        rule.onNodeWithText("从收藏夹删除选中的 1 件商品？").assertIsDisplayed()
        dialogButton(ApplicationProvider.getApplicationContext<Application>().getString(android.R.string.cancel)).performClick()
        product.assertIsOn()
        back()
        rule.onNodeWithText("管理").assertExists()
        assertEquals(0, backs)
        assertEquals(1, api.calls.size)
        back()
        assertEquals(1, backs)
    }

    @Test fun reloadingPlatformStatusKeepsTheInFlightLockAndTheRetryKey() {
        val response = CompletableDeferred<Unit>()
        show(response)
        rule.onNodeWithText("管理").performClick()
        rule.onNodeWithText("茶杯", substring = true).performClick()
        rule.onNodeWithText("删除（1）").performClick()
        dialogButton("删除").performClick()
        rule.runOnIdle { version.longValue++ }
        rule.onNodeWithText("完成").assertIsNotEnabled()
        back()
        assertEquals(0, backs)
        assertEquals(1, api.calls.size)
        api.reply = { ApiResult.TransportFailure("timeout", null, it.idempotencyKey, false) }
        rule.runOnIdle { dispatcher.scheduler.runCurrent() }
        // 请求已发出但还没回包，再刷新一次配置。不能重读列表、解除删除锁或允许退出。
        rule.runOnIdle { version.longValue++ }
        rule.onNodeWithText("完成").assertIsNotEnabled()
        back()
        assertEquals(0, backs)
        assertEquals(listOf("listFavorites", "batchDeleteFavorites"), api.calls.map { it.operationId })
        rule.runOnIdle {
            response.complete(Unit)
            dispatcher.scheduler.runCurrent()
        }
        rule.runOnIdle { version.longValue++ }
        rule.onNodeWithText("茶杯", substring = true).assertIsOn()
        api.reply = { MeVisualFixtures.ok(json("{}")) }
        rule.onNodeWithText("删除（1）").performClick()
        dialogButton("删除").performClick()
        rule.runOnIdle { dispatcher.scheduler.runCurrent() }
        rule.onNodeWithText("茶杯", substring = true).assertDoesNotExist()
        rule.onNodeWithText("音箱", substring = true).assertExists()
        assertEquals(listOf("listFavorites", "batchDeleteFavorites", "batchDeleteFavorites"), api.calls.map { it.operationId })
        assertEquals(api.calls[1].idempotencyKey, api.calls[2].idempotencyKey)
        assertEquals(api.calls[1].body, api.calls[2].body)
    }

    @Test fun confirmDisablesControlsAndBothBackPathsUntilTheRequestCompletes() {
        show()
        rule.onNodeWithText("管理").performClick()
        rule.onNodeWithText("全选").performClick()
        rule.onNodeWithText("删除（2）").performClick()
        dialogButton("删除").performClick()
        rule.onNodeWithText("全选").assertIsNotEnabled()
        rule.onNodeWithText("茶杯", substring = true).assertIsNotEnabled()
        rule.onNodeWithText("完成").assertIsNotEnabled()
        rule.onNodeWithText("删除（2）").assertIsNotEnabled()
        rule.onNodeWithContentDescription("返回").performClick()
        back()
        assertEquals(0, backs)
        rule.runOnIdle { dispatcher.scheduler.runCurrent() }
        rule.onNodeWithText("管理").assertDoesNotExist()
        rule.onNodeWithText("音箱", substring = true).assertDoesNotExist()
        rule.onNodeWithText("已取消收藏").assertExists()
        rule.onNodeWithText("清除").assertExists()
        assertEquals(listOf("listFavorites", "batchDeleteFavorites"), api.calls.map { it.operationId })
    }

    @Test fun clearingTheSummaryDoesNotDeleteVisibleProducts() {
        show()
        rule.onNodeWithText("清除").performClick()
        rule.onNodeWithText("从收藏夹删除选中的 2 件商品？").assertIsDisplayed()
        assertEquals(1, api.calls.size)
        dialogButton("删除").performClick()
        rule.runOnIdle { dispatcher.scheduler.runCurrent() }
        rule.onNodeWithText("清除").assertDoesNotExist()
        rule.onNodeWithText("音箱", substring = true).assertExists()
        rule.onNodeWithText("茶杯", substring = true).assertExists()
        assertEquals(2, api.calls.size)
    }
}
