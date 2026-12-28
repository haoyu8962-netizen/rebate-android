package com.couli.app.discovery

import com.couli.app.home.HomeVisualApi
import com.couli.app.me.MeVisualEnv
import com.couli.app.me.MeVisualFixtures
import com.couli.app.share.PromotionFixture.Companion.card
import com.couli.app.share.PromotionFixture.Companion.favorite
import com.couli.app.share.PromotionFixture.Companion.favorites
import com.couli.app.share.PromotionFixture.Companion.json
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeGates
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** AC-S1-139/140。通过会话、真实请求参数和页面可见商品核对异常恢复，全程使用本地接口替身。 */
class DiscoveryRecoveryAcceptanceTest {
    private val api = HomeVisualApi()
    private val env = MeVisualEnv().apply { routes += setOf(FAVORITES, HOT_RANK) }
    private val saved = DiscoverySource.Favorites
    private val hot = DiscoverySource.Hot("jd", "books")

    private fun TestScope.session(source: DiscoverySource): DiscoverySession {
        val deps = MeDeps(api, env, MeGates(backgroundScope), service = this)
        return DiscoverySession(deps, env.identity(), listOf("jd", "taobao"), source)
    }

    private fun firstFavorites() =
        JsonObject(
            favorites(
                favorite("jd:1", "现有商品"),
                """{"platform":"jd","product_key":"jd:2","favorited_at":"2026-01-01T00:00:00Z",
                    "invalid":true,"product_card":{"title":"已下架的旧内容","image":null}}""",
            ) + ("next_cursor" to JsonPrimitive("more")),
        )

    @Test fun malformedNextFavoritePageDoesNotChangeTheClearTargetsAndCanRecover() =
        runTest {
            val list = session(saved)
            api.reply = { MeVisualFixtures.ok(firstFavorites()) }
            list.fetch()
            val first = list.state
            assertEquals(listOf("现有商品"), first.products.map { it.card.value("title") })
            assertEquals(setOf(FavoriteKey("jd", "jd:2")), first.unavailable)
            val mismatch = favorite("jd:3").replaceFirst("\"jd\"", "\"taobao\"")
            api.reply = { MeVisualFixtures.ok(favorites(favorite("jd:4", invalid = true), mismatch)) }
            list.load(first)
            list.fetch()
            assertEquals(DiscoveryPhase.ERROR, list.state.phase)
            assertEquals(first.items, list.state.items)
            val manager = checkNotNull(list.favorites)
            manager.ask(clearUnavailable = true)
            val confirmation = checkNotNull(manager.edit.value.confirmation)
            assertEquals(first.unavailable, confirmation.keys)
            manager.dismiss(confirmation)
            api.reply = { MeVisualFixtures.ok(favorites(favorite("jd:3", "恢复的商品"))) }
            list.load(list.state)
            list.fetch()
            assertEquals(DiscoveryPhase.READY, list.state.phase)
            assertEquals(listOf("现有商品", "恢复的商品"), list.state.products.map { it.card.value("title") })
            assertEquals(first.unavailable, list.state.unavailable)
            assertEquals(listOf(null, "cursor=more", "cursor=more"), api.calls.map { it.query })
            assertTrue(api.calls.all { it.operationId == "listFavorites" && it.expectedAccount == env.identity().account })
        }

    @Test fun changingAccountsMidPageDropsBothTheOldCardsAndClearTargets() =
        runTest {
            val oldAccount = env.identity().account
            val list = session(saved)
            api.reply = { MeVisualFixtures.ok(firstFavorites()) }
            list.fetch()
            assertEquals(1, list.state.products.size)
            api.reply = {
                env.identityFlow.value = env.identity().copy(account = "member-b", epoch = 2)
                MeVisualFixtures.ok(favorites(favorite("jd:3", "旧账号晚到的商品")))
            }
            list.load(list.state)
            list.fetch()
            assertTrue(list.state.items.isEmpty())
            val manager = checkNotNull(list.favorites)
            manager.ask(clearUnavailable = true)
            assertNull(manager.edit.value.confirmation)
            val next = session(saved)
            api.reply = { MeVisualFixtures.ok(favorites(favorite("jd:9", "新账号的商品"))) }
            next.fetch()
            assertEquals(listOf("新账号的商品"), next.state.products.map { it.card.value("title") })
            assertTrue(next.state.unavailable.isEmpty())
            assertEquals(listOf(oldAccount, oldAccount, "member-b"), api.calls.map { it.expectedAccount })
            assertEquals(listOf(null, "cursor=more", null), api.calls.map { it.query })
        }

    /** 平台 favorites/rules.ts 将 off_shelf 算作失效。即使 invalid 标志有误也不能展示价格或继续选购。 */
    @Test fun anOffShelfFavoriteCannotSurfaceThroughAContradictoryFlag() {
        val stale = favorite("jd:3", "下架商品").replace("\"ok\"", "\"off_shelf\"")
        val page = DiscoveryMapper.page(DiscoveryState(saved), favorites(stale))
        assertTrue(page.products.isEmpty())
        assertTrue(page.phase == DiscoveryPhase.ERROR || FavoriteKey("jd", "jd:3") in page.unavailable)
    }

    private fun ranks(
        rank: Int,
        product: String,
        cursor: String = "null",
    ) = json(
        """{"channel":"sales","categories":[{"category_id":"books","name":"图书"}],"notice_key":"rank.notice",
            "items":[{"rank":$rank,"sales_text":null,"product_card":$product}],"next_cursor":$cursor}""",
    )

    @Test fun crossPlatformRankCannotLeakIntoThePageAndRetryKeepsTheOriginalFilter() =
        runTest {
            val list = session(hot)
            api.reply = { MeVisualFixtures.ok(ranks(4, card("jd:4"), "\"more\"")) }
            list.fetch()
            val previous = list.state
            val foreign = card("tb:22", "其他平台商品").replace("\"jd\"", "\"taobao\"")
            api.reply = { MeVisualFixtures.ok(ranks(22, foreign)) }
            list.load(previous)
            list.fetch()
            assertEquals(DiscoveryPhase.ERROR, list.state.phase)
            assertEquals(previous.products, list.state.products)
            assertEquals(previous.nextCursor, list.state.nextCursor)
            api.reply = { MeVisualFixtures.ok(ranks(22, card("jd:22"))) }
            list.load(list.state)
            list.fetch()
            assertEquals(DiscoveryPhase.READY, list.state.phase)
            assertEquals(listOf(4, 22), list.state.products.map { it.rank })
            val query = "platform=jd&category=books"
            assertEquals(listOf(query, "$query&cursor=more", "$query&cursor=more"), api.calls.map { it.query })
            assertTrue(api.calls.all { it.operationId == "getHotRank" })
        }

    /** HotRankData.channel 和 HotRankCategory 的 id、name 在锁定接口中均有 minLength=1。 */
    @Test fun emptyChannelOrCategoryFieldsCannotProduceAUsableRank() {
        val valid = ranks(1, card())
        val emptyChannel = JsonObject(valid + ("channel" to JsonPrimitive("")))
        val emptyId = json(valid.toString().replace("\"books\"", "\"\""))
        val emptyName = json(valid.toString().replace("\"图书\"", "\"\""))
        for (bad in listOf(emptyChannel, emptyId, emptyName)) {
            val page = DiscoveryMapper.page(DiscoveryState(hot), bad)
            assertEquals(DiscoveryPhase.ERROR, page.phase)
            assertTrue(page.products.isEmpty())
            assertTrue(page.categories.isEmpty())
        }
    }
}
