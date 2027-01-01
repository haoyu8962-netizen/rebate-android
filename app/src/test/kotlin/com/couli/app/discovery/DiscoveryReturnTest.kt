package com.couli.app.discovery

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardResultHost
import com.couli.app.me.MeVisualFixtures
import com.couli.app.routing.RouteDestination
import com.couli.app.share.PromotionFixture
import com.couli.app.share.PromotionFixture.Companion.card
import com.couli.app.share.PromotionFixture.Companion.favorite
import com.couli.app.share.PromotionFixture.Companion.favorites
import com.couli.app.share.PromotionFixture.Companion.json
import com.couli.core.clipboard.ManualPasteAction
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.PageApi
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeEnv
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 使用 Navigation Compose 的真实栈项和 LazyGridState，模拟详情盖在原页面上再返回。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h820dp-xhdpi")
class DiscoveryReturnTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PromotionFixture(rule) }
    private lateinit var nav: NavHostController
    private val count = 30

    @After fun dispose() = host.close()

    private fun show(
        name: String,
        api: PageApi? = null,
    ) {
        host.env.routes += setOf(name, "ProductDetail")
        host.start(name)
        val env =
            object : MeEnv by host.env {
                override fun configData() = json("""{"features":{"rank_platforms":["taobao","jd"]}}""")
            }
        val deps = MeDeps(api ?: host.api, env, host.deps.gates, service = host.deps.service)
        host.api.reply = { call ->
            val data =
                if (call.operationId == "listFavorites") {
                    favorites(*Array(count) { favorite("jd:$it", "收藏商品 $it") })
                } else {
                    ranks(call.query.orEmpty())
                }
            MeVisualFixtures.ok(data)
        }
        host.show {
            ClipboardResultHost(host.clipboard.clipboard)
            nav = rememberNavController()
            NavHost(nav, startDestination = RouteDestination(name, "{}", false)) {
                composable<RouteDestination> { entry ->
                    val page = entry.toRoute<RouteDestination>()
                    if (page.name == name) {
                        DiscoveryContent(page, deps, env.identity(), host.clipboard.clipboard, hidden = false) { nav.popBackStack() }
                    }
                }
            }
        }
    }

    private fun ranks(query: String): JsonObject {
        val prefix = if ("category=books" in query) "图书商品" else "全部商品"
        val rows =
            (1..count).joinToString(",") { rank ->
                val product = card("jd:$rank", "$prefix $rank").replace("jd", if ("platform=jd" in query) "jd" else "taobao")
                """{"rank":$rank,"product_card":$product}"""
            }
        return json(
            """{"channel":"sales","notice_key":"rank.notice","next_cursor":null,"items":[$rows],
              "categories":[{"category_id":"books","name":"图书"}]}""",
        )
    }

    private fun openAndReturn(title: String) {
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(16)
        val target = rule.onNodeWithText(title, substring = true)
        target.assertIsDisplayed()
        val before = target.fetchSemanticsNode().boundsInRoot.top
        target.performClick()
        val (page, args) = host.clipboard.navigations.single()
        assertEquals("ProductDetail", page)
        rule.runOnIdle { nav.navigate(RouteDestination(page, args.toString(), false)) }
        target.assertDoesNotExist()
        rule.runOnIdle { nav.popBackStack() }
        target.assertIsDisplayed()
        assertEquals(before, target.fetchSemanticsNode().boundsInRoot.top, 1f)
    }

    @Test fun returningFromDetailKeepsLoadedFavoritesAtTheSameOffset() {
        show(FAVORITES)
        openAndReturn("收藏商品 16")
        assertEquals(1, host.sent("listFavorites").size)
    }

    @Test fun returningFromDetailKeepsTheRankPlatformCategoryAndPosition() {
        show(HOT_RANK)
        rule.onNodeWithText("京东").performClick()
        rule.onNodeWithText("图书").performClick()
        openAndReturn("图书商品 16")
        assertEquals(
            listOf("platform=taobao", "platform=jd", "platform=jd&category=books"),
            host.sent("getHotRank").map { it.query },
        )
    }

    private fun learn(key: String) =
        rule.runOnUiThread {
            host.clipboard.unbuyable.record(if (key.startsWith("jd")) "jd" else "taobao", key, 30141)
        }

    /** 点开 [title] 的详情，在里面知道了 [unbuyable] 买不了，再返回。 */
    private fun visit(
        title: String,
        vararg unbuyable: String,
    ) {
        rule.onNodeWithText(title, substring = true).performClick()
        val (page, args) = host.clipboard.navigations.last()
        rule.runOnIdle { nav.navigate(RouteDestination(page, args.toString(), false)) }
        rule.waitForIdle()
        unbuyable.forEach(::learn)
        rule.runOnIdle { nav.popBackStack() }
        rule.waitForIdle()
    }

    /** 列表停在开头，两位数的商品还没进屏，「商品 2」不会误中「商品 20」。 */
    private fun shows(title: String) = rule.onAllNodesWithText(title, substring = true).fetchSemanticsNodes().isNotEmpty()

    /** 在详情里点购买才知道下架了（BR-PRICE-14）：返回时榜单里它的卡收起，别的商品名次不变，不重读。 */
    @Test fun aRankedProductFoundUnbuyableIsGoneOnReturnAndRanksStay() {
        show(HOT_RANK)
        assertTrue(shows("全部商品 2"))
        rule.onNodeWithContentDescription("第 2 名", substring = true).assertExists()
        visit("全部商品 2", "taobao:2")
        assertFalse(shows("全部商品 2"))
        rule.onNodeWithContentDescription("第 2 名", substring = true).assertDoesNotExist()
        assertTrue(shows("全部商品 3"))
        rule.onNodeWithContentDescription("第 3 名", substring = true).assertExists()
        assertEquals(1, host.sent("getHotRank").size)
    }

    /** 停在本页时识别到一件买不了的商品：关掉半屏，它在本页的那张卡已经收起，不重读。 */
    @Test fun aRankedProductRecognisedAsUnbuyableIsGoneWhenTheSheetCloses() {
        show(HOT_RANK)
        assertTrue(shows("全部商品 2"))
        recogniseAndClose("taobao", "taobao:2")
        assertFalse(shows("全部商品 2"))
        assertTrue(shows("全部商品 3"))
        assertEquals(1, host.sent("getHotRank").size)
    }

    @Test fun aFavoriteRecognisedAsUnbuyableIsGoneWhenTheSheetCloses() {
        show(FAVORITES)
        assertTrue(shows("收藏商品 1"))
        recogniseAndClose("jd", "jd:1")
        assertFalse(shows("收藏商品 1"))
        assertTrue(shows("收藏商品 2"))
        assertEquals(1, host.sent("listFavorites").size)
    }

    private fun recogniseAndClose(
        platform: String,
        key: String,
    ) {
        rule.runOnUiThread {
            val card = """{"platform":"$platform","product_key":"$key","title":"某件","rebate_basis":"no_rebate","availability":"ok"}"""
            host.clipboard.response = ApiResult.Success(json("""{"results":[{"card":$card}]}"""), null, null)
            host.clipboard.clipboard.paste(ManualPasteAction.ENTRY_HOME)
            host.clipboard.settle()
        }
        rule.onNodeWithText("这件商品暂无返利").assertIsDisplayed()
        rule.onNodeWithContentDescription("关闭").performClick()
        rule.onNodeWithText("这件商品暂无返利").assertDoesNotExist()
    }

    /** 收藏夹同样收起，不删收藏，也不说它查不到；一件都不剩时说一声，没有【清除】。 */
    @Test fun aFavoriteFoundUnbuyableIsGoneOnReturnButNotDeleted() {
        show(FAVORITES)
        visit("收藏商品 0", "jd:0")
        assertFalse(shows("收藏商品 0"))
        assertTrue(shows("收藏商品 1"))
        rule.onNodeWithText("暂时看不到", substring = true).assertDoesNotExist()
        visit("收藏商品 1", *Array(count) { "jd:$it" })
        rule.onNodeWithText("有 $count 件收藏的商品暂时看不到").assertExists()
        rule.onNodeWithText("清除").assertDoesNotExist()
        assertEquals(1, host.sent("listFavorites").size)
        assertTrue(host.sent("batchDeleteFavorites").isEmpty())
    }

    /** 平台状态真的变了：收藏页不重读，勾选、删除在途的锁和重试用的键都还在。 */
    @Test fun pausingAPlatformKeepsTheFavoriteDeletionAndItsRetry() {
        val answered = CompletableDeferred<Unit>()
        val slow =
            object : PageApi by host.api {
                override suspend fun send(call: ApiCall): ApiResult =
                    if (call.operationId == "batchDeleteFavorites") {
                        host.api.send(call)
                        answered.await()
                        ApiResult.TransportFailure("timeout", null, call.idempotencyKey, false)
                    } else {
                        host.api.send(call)
                    }
            }
        show(FAVORITES, slow)
        rule.onNodeWithText("管理").performClick()
        rule.onNodeWithText("收藏商品 3", substring = true).performClick()
        delete()
        pauseJd()
        rule.onNodeWithText("完成").assertIsNotEnabled()
        assertEquals("不重读", 1, host.sent("listFavorites").size)
        rule.runOnIdle { answered.complete(Unit) }
        rule.onNodeWithText("收藏商品 3", substring = true).assertIsOn()
        delete()
        rule.waitForIdle()
        val (first, again) = host.sent("batchDeleteFavorites")
        assertEquals("重试用原来的键", first.idempotencyKey, again.idempotencyKey)
        assertEquals(first.body, again.body)
        assertEquals("不重读", 1, host.sent("listFavorites").size)
    }

    private fun delete() {
        rule.onNodeWithText("删除（1）").performClick()
        rule.onNode(hasText("删除") and hasAnyAncestor(isDialog())).performClick()
    }

    private fun pauseJd() =
        rule.runOnIdle {
            host.clipboard.clipboard.purchaseStatus = { if (it == "jd") "maintenance" else "on" }
            host.clipboard.clipboard.onPurchaseStatusChanged()
        }

    /** 平台暂停转链时榜单还在原来的平台和位置，不重读；点卡仍然打开详情。 */
    @Test fun pausingAPlatformKeepsItsRankInPlace() {
        show(HOT_RANK)
        rule.onNodeWithText("京东").performClick()
        pauseJd()
        rule.onAllNodesWithText("京东")[0].assertIsSelected()
        rule.onAllNodesWithText("稍后再试")[0].assertIsNotEnabled()
        assertEquals(listOf("platform=taobao", "platform=jd"), host.sent("getHotRank").map { it.query })
        rule.onNodeWithText("全部商品 1", substring = true).performClick()
        assertEquals(
            "ProductDetail",
            host.clipboard.navigations
                .single()
                .first,
        )
    }

    @Test fun openingDetailRevokesThePageRequestBeforeTheTransitionEnds() =
        runTest {
            host.env.routes += setOf(FAVORITES, "ProductDetail")
            host.start(FAVORITES)
            val route = RouteDestination(FAVORITES, "{}", false)
            val identity = host.env.identity()
            val history = DiscoveryReturn()
            val session = DiscoverySession(host.deps, identity, emptyList(), DiscoverySource.Favorites)
            val first = JsonObject(favorites(favorite()) + ("next_cursor" to JsonPrimitive("more")))
            host.api.reply = { MeVisualFixtures.ok(first) }
            session.fetch()
            val ready = session.state
            session.load(ready)
            host.api.reply = { call ->
                val owner = checkNotNull(call.ownership)
                assertTrue(owner.stillOwned())
                val card = ready.products.single().card
                assertTrue(session.open(card, host.clipboard.clipboard))
                assertFalse(owner.stillOwned())
                assertFalse(session.open(card, host.clipboard.clipboard))
                history.save(route, identity, session.state)
                MeVisualFixtures.failure(50304)
            }
            session.fetch()
            session.fetch()
            assertEquals(2, host.sent("listFavorites").size)
            assertEquals(1, host.clipboard.navigations.size)
            assertEquals(ready, history.take(route, host.deps, identity, emptyList()))
        }

    @Test fun changedFavoritesAreReadAgainButUnchangedMembershipPreservesTheReturnPosition() {
        val route = RouteDestination(FAVORITES, "{}", false)
        val history = DiscoveryReturn()
        val identity = host.env.identity()
        val state = DiscoveryState(DiscoverySource.Favorites, DiscoveryPhase.READY)
        host.env.routes += FAVORITES
        history.save(route, identity, state, revision = 3L)
        assertEquals(state, history.take(route, host.deps, identity, emptyList(), revision = 3L))
        history.save(route, identity, state, revision = 3L)
        assertNull(history.take(route, host.deps, identity, emptyList(), revision = 4L))
        assertNull(history.take(route, host.deps, identity, emptyList(), revision = 3L))
    }

    @Test fun changedIdentityRouteScopeOrPlatformCannotRestoreOldCards() {
        val route = RouteDestination(FAVORITES, "{}", false)
        val history = DiscoveryReturn()
        val identity = host.env.identity()
        val state = DiscoveryState(DiscoverySource.Favorites, DiscoveryPhase.READY)
        host.env.routes += FAVORITES
        history.save(route, identity, state)
        host.env.identityFlow.value = identity.copy(epoch = identity.epoch + 1)
        assertNull(history.take(route, host.deps, host.env.identity(), emptyList()))
        host.env.identityFlow.value = identity
        assertNull(history.take(route, host.deps, identity, emptyList()))
        history.save(route, identity, state)
        host.env.scope = "deletion_only"
        assertNull(history.take(route, host.deps, identity, emptyList()))
        host.env.scope = "full"
        history.save(route, identity, state)
        host.env.routes -= FAVORITES
        assertNull(history.take(route, host.deps, identity, emptyList()))
        val rank = route.copy(name = HOT_RANK)
        host.env.routes += HOT_RANK
        history.save(rank, identity, state.copy(source = DiscoverySource.Hot("jd")))
        assertNull(history.take(rank, host.deps, identity, listOf("taobao")))
    }
}
