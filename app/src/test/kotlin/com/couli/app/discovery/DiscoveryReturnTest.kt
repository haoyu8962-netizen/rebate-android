package com.couli.app.discovery

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.me.MeVisualFixtures
import com.couli.app.routing.RouteDestination
import com.couli.app.share.PromotionFixture
import com.couli.app.share.PromotionFixture.Companion.card
import com.couli.app.share.PromotionFixture.Companion.favorite
import com.couli.app.share.PromotionFixture.Companion.favorites
import com.couli.app.share.PromotionFixture.Companion.json
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeEnv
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

    private fun show(name: String) {
        host.env.routes += setOf(name, "ProductDetail")
        host.start(name)
        val env =
            object : MeEnv by host.env {
                override fun configData() = json("""{"features":{"rank_platforms":["taobao","jd"]}}""")
            }
        val deps = MeDeps(host.api, env, host.deps.gates, service = host.deps.service)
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
