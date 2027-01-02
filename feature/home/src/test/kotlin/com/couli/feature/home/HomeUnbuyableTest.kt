package com.couli.feature.home

import android.app.Application
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.home.HomeJson
import com.couli.core.network.ApiResult
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.ReplayMode
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 在详情页发现买不了的商品，回到首页就不再出现（BR-PRICE-14）：后面的补上来，今日精选停在它后面那一张，整块收完就隐藏。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class HomeUnbuyableTest {
    private val port = HoldPort(page(SCROLL))
    private val signals = FakeSignals()
    private val gone = mutableSetOf<String>()
    private val asked = mutableSetOf<String>()
    private var now = HomeTestKit.NOON
    private lateinit var controller: HomeController

    private val cards get() = controller.state.value.cards
    private val scroll get() = cards.single { it.id == "scroll" } as HomeCardUi.ProductScroll
    private val feedItems get() = cards.filterIsInstance<HomeCardUi.Feed>().flatMap { it.items }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun start(
        vararg sections: String,
        items: (String, String?) -> ApiResult = { _, _ -> HomeTestKit.items(0, 4, null) },
    ) {
        port.page = page(*sections)
        port.items = items
        controller =
            HomeController(
                FakeHost.IDENTITY,
                testDeps(port = port, signals = signals, clock = { now }, unbuyable = { platform, key ->
                    asked += platform
                    key.removePrefix("test:p") in gone
                }),
            )
        controller.start()
        idle()
    }

    /** 打开详情、发现买不了、返回首页。 */
    private fun foundUnbuyable(vararg keys: String) {
        signals.visibleFlow.value = false
        idle()
        gone += keys
        signals.visibleFlow.value = true
        idle()
    }

    private fun keys(items: List<HomeProductUi>) = items.map { it.key.removePrefix("test:p") }

    private fun slots(items: List<HomeProductUi>) = items.map { it.tap!!.slot }

    @After
    fun close() = controller.invalidate()

    @Test
    fun picksStopAtTheOneAfterIt() {
        start(SCROLL)
        controller.saveRowPosition("scroll", scroll.items, index = 1, offset = 30)
        foundUnbuyable("1")
        assertEquals(listOf("0", "2", "3"), keys(scroll.items))
        assertEquals("坑位连着编", listOf(1, 2, 3), slots(scroll.items))
        assertEquals("停在它后面那一张，从头露出", 1 to 0, controller.rowPosition("scroll", scroll.items))
        assertEquals("只收起，不重新请求", listOf("page", "scroll|"), port.calls)
        assertTrue("按平台和商品一起认", asked.isNotEmpty() && "" !in asked)
    }

    @Test
    fun picksKeepTheirPlaceWhenAnEarlierOneGoes() {
        start(SCROLL)
        controller.saveRowPosition("scroll", scroll.items, index = 2, offset = 30)
        foundUnbuyable("0")
        assertEquals("还停在原来那一张", 1 to 30, controller.rowPosition("scroll", scroll.items))
    }

    @Test
    fun whenTheLastPickGoesItStopsAtTheNewLastOne() {
        start(SCROLL)
        controller.saveRowPosition("scroll", scroll.items, index = 3, offset = 0)
        foundUnbuyable("3")
        assertEquals(listOf("0", "1", "2"), keys(scroll.items))
        assertEquals(2 to 0, controller.rowPosition("scroll", scroll.items))
    }

    @Test
    fun theGridClosesUp() {
        start(GRID)
        foundUnbuyable("0")
        val grid = cards.single() as HomeCardUi.ProductGrid
        assertEquals(listOf("1", "2", "3"), keys(grid.items))
        assertEquals(listOf(1, 2, 3), slots(grid.items))
    }

    @Test
    fun theFeedClosesUpAndLaterPagesSkipIt() {
        start(FEED) { _, cursor -> if (cursor == null) HomeTestKit.items(0, 4, "p2") else HomeTestKit.items(4, 4, null) }
        foundUnbuyable("2", "5")
        val feed = { cards.single() as HomeCardUi.Feed }
        assertEquals(listOf("0", "1", "3"), keys(feed().items))
        controller.loadMore(feed().ticket)
        idle()
        assertEquals("后面翻到的也不出现", listOf("0", "1", "3", "4", "6", "7"), keys(feed().items))
        assertEquals((1..6).toList(), slots(feed().items))
    }

    @Test
    fun aFeedWithEverythingGoneLoadsTheNextPage() {
        start(FEED) { _, cursor -> if (cursor == null) HomeTestKit.items(0, 2, "p2") else HomeTestKit.items(4, 2, null) }
        foundUnbuyable("0", "1")
        assertEquals(listOf("4", "5"), keys((cards.single() as HomeCardUi.Feed).items))
        assertEquals(listOf("page", "feed|", "feed|p2"), port.calls)
    }

    /** 翻页还在路上，已有的商品全收起了；这一页又是空的、服务端还有：接着往下取，不让整块就此消失。 */
    @Test
    fun anEmptyPageArrivingAfterEverythingIsGoneLoadsTheNextOne() {
        loseEverythingWhileLoadingMore { cursor ->
            if (cursor == "p2") HomeTestKit.items(0, 0, "p3") else HomeTestKit.items(4, 2, null)
        }
        assertEquals(listOf("4", "5"), keys(feedItems))
        assertEquals("坑位从 1 起", listOf(1, 2), slots(feedItems))
        assertEquals(listOf("page", "feed|", "feed|p2", "feed|p3"), port.calls)
    }

    @Test
    fun aPageArrivingAfterEverythingIsGoneStartsFromTheFirstSlot() {
        loseEverythingWhileLoadingMore { HomeTestKit.items(4, 2, null) }
        assertEquals(listOf("4", "5"), keys(feedItems))
        assertEquals(listOf(1, 2), slots(feedItems))
    }

    /** 同上，后面一直是空页：取到上限为止，来回切首页也不再请求。 */
    @Test
    fun emptyPagesArrivingAfterEverythingIsGoneStopAtTheLimit() {
        var page = 2
        loseEverythingWhileLoadingMore { HomeTestKit.items(0, 0, "p${++page}") }
        assertTrue("整块收起", cards.isEmpty())
        val asked = port.calls.size
        assertEquals("首屏、翻页各一次，接着取到上限", 3 + HomeController.EMPTY_PAGE_REFETCH_MAX, asked)
        repeat(3) { foundUnbuyable() }
        assertEquals(asked, port.calls.size)
    }

    /** 同上，这一页被限流：禁用期过后从同一处接着取。 */
    @Test
    fun aRateLimitedPageArrivingAfterEverythingIsGoneIsAskedAgainLater() {
        var limited = true
        loseEverythingWhileLoadingMore { if (limited) LIMITED else HomeTestKit.items(4, 2, null) }
        assertTrue("没有商品，也不显示成失败", cards.isEmpty())
        limited = false
        now += WAIT_MS
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(WAIT_MS))
        assertEquals(listOf("4", "5"), keys(feedItems))
        assertEquals(listOf("page", "feed|", "feed|p2", "feed|p2"), port.calls)
    }

    /** 信息流只有一件；触底翻页还没回来时它买不了了，回到首页；然后翻页按 [later] 回来。 */
    private fun loseEverythingWhileLoadingMore(later: (String) -> ApiResult) {
        start(FEED) { _, cursor -> if (cursor == null) HomeTestKit.items(0, 1, "p2") else later(cursor) }
        val answer = CompletableDeferred<Unit>()
        port.hold = answer
        controller.loadMore((cards.single() as HomeCardUi.Feed).ticket)
        idle()
        foundUnbuyable("0")
        assertEquals("翻页还在路上，不另发", listOf("page", "feed|", "feed|p2"), port.calls)
        answer.complete(Unit)
        idle()
    }

    @Test
    fun aBlockWithEverythingGoneIsHidden() {
        start(SCROLL, GRID) { section, _ -> if (section == "scroll") HomeTestKit.items(0, 2, null) else HomeTestKit.items(4, 2, null) }
        foundUnbuyable("0", "1")
        assertEquals("精选整块不显示，别的照常", listOf("grid"), cards.map { it.id })
    }

    @Test
    fun theCurrentGroupIsToppedUpFromWhatIsAlreadyLoaded() {
        start(SCROLL) { _, cursor -> if (cursor == null) HomeTestKit.items(0, 4, "p2") else HomeTestKit.items(4, 6, null) }
        controller.swapGroup(scroll.swap!!)
        idle()
        assertEquals(listOf("4", "5", "6", "7"), keys(scroll.items))
        foundUnbuyable("5", "0")
        assertEquals("这一组用已经取到的补足", listOf("4", "6", "7", "8"), keys(scroll.items))
        assertEquals(listOf(1, 2, 3, 4), slots(scroll.items))
        controller.swapGroup(scroll.swap!!)
        idle()
        assertEquals("回到第一组，那件也不在了", listOf("1", "2", "3"), keys(scroll.items))
    }

    @Test
    fun aGroupWithEverythingGoneShowsAnotherGroup() {
        start(SCROLL) { _, cursor -> if (cursor == null) HomeTestKit.items(0, 2, "p2") else HomeTestKit.items(4, 2, null) }
        controller.swapGroup(scroll.swap!!)
        idle()
        foundUnbuyable("4", "5")
        assertEquals(listOf("0", "1"), keys(scroll.items))
        assertNull("只剩一组、也没有更多：不给【换一组】", scroll.swap)
    }

    /** 连着取到上限都是买不了的、服务端还有：记住到这里为止，来回切首页不再一遍遍往下取；下拉刷新后重新来过。 */
    @Test
    fun aFeedThatRunsIntoTheLimitAsksNoMoreUntilRefreshed() {
        var page = 0
        start(FEED) { _, _ -> HomeTestKit.items(0, 2, "p${++page}") }
        foundUnbuyable("0", "1")
        assertTrue("整块收起", cards.isEmpty())
        val first = port.calls.size
        assertEquals("首屏一次，接着取到上限", 2 + HomeController.EMPTY_PAGE_REFETCH_MAX, first)
        repeat(3) { foundUnbuyable() }
        assertEquals("回到首页不再请求", first, port.calls.size)
        gone.clear()
        controller.refresh(controller.state.value.render)
        idle()
        assertEquals("刷新后照常显示", listOf("0", "1"), keys((cards.single() as HomeCardUi.Feed).items))
        foundUnbuyable("0", "1")
        assertEquals("刷新后的新内容也全收起了：同样再接着取", first * 2, port.calls.size)
    }

    /** 第一次打开就一件都没有（空页一直带游标）：同样取到上限为止。 */
    @Test
    fun anEmptyFeedAsksNoMoreWhenComingBack() {
        start(FEED) { _, _ -> HomeTestKit.items(0, 0, "more") }
        val first = port.calls.size
        assertEquals(2 + HomeController.EMPTY_PAGE_REFETCH_MAX, first)
        repeat(3) { foundUnbuyable() }
        assertEquals(first, port.calls.size)
    }

    /** 运营预览看的是草稿原样：买不了的也照样显示。 */
    @Test
    fun previewKeepsEverything() {
        gone += "1"
        port.items = { _, _ -> HomeTestKit.items(0, 4, null) }
        val deps = testDeps(port = port, signals = signals, unbuyable = { _, key -> key.removePrefix("test:p") in gone })
        controller = HomeController(FakeHost.IDENTITY, deps, preview = true)
        val draft = (page(SCROLL, GRID) as ApiResult.Success).data as JsonObject
        controller.showDraft(HomeJson.parse(draft, "android", "1.10.0"))
        idle()
        val all = listOf("0", "1", "2", "3")
        assertEquals(all, keys(scroll.items))
        foundUnbuyable("2")
        assertEquals("中途才知道的也不收", all, keys(scroll.items))
        assertEquals(all, keys((cards.last() as HomeCardUi.ProductGrid).items))
    }

    private companion object {
        const val WAIT_MS = 30_000L
        val LIMITED: ApiResult =
            ApiResult.Failure(
                42901,
                "",
                JsonObject(emptyMap()),
                "trace-test-000009",
                ErrorEffect(42901, ErrorEffectKind.DISABLE_BUTTON, ReplayMode.NONE, false, disableMillis = WAIT_MS),
                null,
            )
        const val SCROLL =
            """{"id":"scroll","type":"product_scroll","version":1,"props":{"title":"今日精选"},"data_source":{"kind":"product_pool"}}"""
        const val GRID =
            """{"id":"grid","type":"product_grid","version":1,"props":{"columns":2},"data_source":{"kind":"product_pool"}}"""
        const val FEED =
            """{"id":"feed","type":"feed_infinite","version":1,"data_source":{"kind":"union_material","platforms":["taobao"]}}"""
    }
}
