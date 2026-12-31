package com.couli.feature.home

import android.app.Application
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.home.HomeCall
import com.couli.core.home.HomeContractPort
import com.couli.core.home.HomeShowing
import com.couli.core.network.ApiResult
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.ReplayMode
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 首页下半部分的数据状态：断网块、刷新失败的提示、运营位起止时间、【更多】能不能去、残缺卡、弹窗读屏名。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
@Suppress("TooManyFunctions")
class HomeDataStatesTest {
    private var now = HomeTestKit.NOON
    private val timers = ManualTimers { now }
    private val signals = FakeSignals()
    private val port = Port()
    private lateinit var controller: HomeController

    private val state: HomeUiState get() = controller.state.value
    private val offline: HomeCardUi.Offline? get() = state.cards.filterIsInstance<HomeCardUi.Offline>().singleOrNull()

    /** 按卡回答；[hold] 时先不回，用来看重试进行中。 */
    private class Port : HomeContractPort {
        var page: ApiResult = OFFLINE
        var items: (String, String?) -> ApiResult = { _, _ -> OFFLINE }
        var hold: CompletableDeferred<Unit>? = null
        val calls = mutableListOf<String>()

        override suspend fun getPage(
            pageKey: String,
            call: HomeCall,
        ): ApiResult {
            calls += "page"
            hold?.await()
            return page
        }

        override suspend fun listSectionItems(
            pageKey: String,
            sectionId: String,
            cursor: String?,
            call: HomeCall,
        ): ApiResult {
            calls += "$sectionId|${cursor.orEmpty()}"
            hold?.await()
            return items(sectionId, cursor)
        }
    }

    private fun start(
        page: ApiResult = port.page,
        preview: Boolean = false,
        deps: HomeDeps = testDeps(port = port, signals = signals, clock = { now }, timers = timers),
    ) {
        port.page = page
        controller = HomeController(FakeHost.IDENTITY, deps, preview = preview)
        controller.start()
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun advance(ms: Long) {
        now += ms
        timers.fire(now)
        idle()
    }

    @After
    fun close() = controller.invalidate()

    // ---------------------------------------------------------------- 断网块

    @Test
    fun offlineShelvesShareOneBlockInPlaceOfTheFirstShelf() {
        start(page(ACTS, SCROLL, NOTE, GRID, FEED))
        assertEquals("商品三块只出一块提示，在第一块的位置；别的卡照常", listOf("acts", "scroll", "note"), state.cards.map { it.id })
        assertTrue(offline!!.canRetry)
        assertNull("块里已经说了，不另弹提示", state.toast)
    }

    @Test
    fun retryReloadsEveryShelfAndKeepsTheBlockUntilResultsArrive() {
        start(page(ACTS, SCROLL, GRID))
        port.calls.clear()
        val hold = CompletableDeferred<Unit>()
        port.hold = hold
        controller.retryOffline(offline!!.render)
        controller.retryOffline(offline!!.render)
        idle()
        assertEquals("两块各重取一次，重试中再点不重复发", listOf("scroll|", "grid|"), port.calls)
        assertFalse("重试进行中按钮停用", offline!!.canRetry)
        hold.complete(Unit)
        idle()
        assertTrue("还是没有网络：提示留着，可以再点", offline!!.canRetry)
        port.hold = null
        port.items = { _, _ -> HomeTestKit.items(0, 2, null) }
        controller.retryOffline(offline!!.render)
        idle()
        assertEquals(listOf("acts", "scroll", "grid"), state.cards.map { it.id })
        assertNull("取到后提示收起", offline)
    }

    @Test
    fun oneShelfFailingOrAnotherKindOfFailureStaysHidden() {
        port.items = { section, _ -> if (section == "grid") OFFLINE else HomeTestKit.items(0, 2, null) }
        start(page(ACTS, SCROLL, GRID))
        assertEquals("只有一块没取到：只藏这一块", listOf("acts", "scroll"), state.cards.map { it.id })
        controller.invalidate()

        listOf(TIMEOUT, failure(50001)).forEach { other ->
            port.items = { section, _ -> if (section == "grid") OFFLINE else other }
            start(page(ACTS, SCROLL, GRID))
            assertEquals("不全是断网：不说断网", listOf("acts"), state.cards.map { it.id })
            controller.invalidate()
        }
    }

    @Test
    fun firstLaunchOfflineExplainsBelowTheBundledHomeAndRetryFetchesThePage() {
        start()
        advance(HomeController.COLD_WAIT_MS)
        assertEquals(HomeShowing.DEFAULT, state.showing)
        assertEquals("包内默认的入口照常，最后说明没有网络", listOf("default_icons", "default_activities"), state.cards.dropLast(1).map { it.id })
        assertNotNull(offline)
        controller.retryOffline(offline!!.render)
        idle()
        assertNotNull("仍然断网：提示留着", offline)
        assertTrue(offline!!.canRetry)
        assertNull("块里已经说了，不另弹提示", state.toast)
        port.page = page(ACTS, SCROLL)
        port.items = { _, _ -> HomeTestKit.items(0, 2, null) }
        controller.retryOffline(offline!!.render)
        idle()
        assertEquals(HomeShowing.NETWORK, state.showing)
        assertEquals(listOf("acts", "scroll"), state.cards.map { it.id })
    }

    @Test
    fun firstLaunchServerFailureDoesNotClaimOffline() {
        start(failure(50001))
        advance(HomeController.COLD_WAIT_MS)
        assertEquals(HomeShowing.DEFAULT, state.showing)
        assertNull(offline)
    }

    @Test
    fun loadedProductsStayWhenALaterPageOrARefreshIsOffline() {
        port.items = { _, cursor -> if (cursor == null) HomeTestKit.items(0, 4, "p2") else OFFLINE }
        start(page(FEED))
        controller.loadMore((state.cards.single() as HomeCardUi.Feed).ticket)
        idle()
        val feed = state.cards.single() as HomeCardUi.Feed
        assertEquals(4, feed.items.size)
        assertTrue("翻页失败留着自己的重试行", feed.failed)
    }

    // ---------------------------------------------------------------- 下拉刷新失败

    @Test
    fun refreshFailureOnlySaysTheNetworkIsUnstable() {
        port.items = { _, _ -> HomeTestKit.items(0, 2, null) }
        start(page(ACTS, SCROLL))
        val before = state.cards
        listOf(OFFLINE, TIMEOUT, failure(50001), failure(30701)).forEach { result ->
            port.page = result
            controller.scrollIndex = 3
            controller.refresh(state.render)
            idle()
            assertEquals("网络不稳定，请重试", state.toast?.message)
            controller.consumeToast(state.toast!!.id)
            assertEquals("已显示的内容不动", before, state.cards)
            assertEquals("滚动位置不动", 3, controller.scrollIndex)
            assertFalse(state.refreshing)
        }
        port.page = failure(42901)
        controller.refresh(state.render)
        idle()
        assertEquals("操作太频繁，请稍后再试", state.toast?.message)
    }

    // ---------------------------------------------------------------- 起止时间

    @Test
    fun onlySectionsAndItemsInsideTheirWindowAreShown() {
        start(
            page(
                acts("now", window(-HOUR, HOUR), listOf("进行中" to window(-HOUR, HOUR), "已结束" to window(-HOUR, 0), "没开始" to window(1, HOUR))),
                acts("ended", window(-HOUR, 0), listOf("a" to "")),
                acts("later", window(HOUR, null), listOf("b" to "")),
                acts("broken", ""","end_at":"明天"""", listOf("c" to "")),
                acts("open", "", listOf("不限" to "", "写错" to ""","start_at":null""")),
                acts("empty", "", listOf("全过期" to window(-HOUR, 0))),
            ),
        )
        assertEquals(listOf("now", "open"), state.cards.map { it.id })
        assertEquals(listOf("进行中", "不限"), state.cards.flatMap { titles(it.id) })
    }

    @Test
    fun crossingAnEdgeWhileStayingOnHomeUpdatesTheScreen() {
        port.items = { _, _ -> HomeTestKit.items(0, 2, null) }
        start(
            page(
                acts("acts", "", listOf("甲" to window(null, HOUR), "乙" to "")),
                SCROLL.replace("\"version\"", window(2 * HOUR, 3 * HOUR).drop(1) + ",\"version\""),
            ),
        )
        val second = (state.cards.single() as HomeCardUi.Activity).cells.last().tap
        assertEquals(listOf("甲", "乙"), titles("acts"))
        advance(HOUR - 1)
        assertEquals(listOf("甲", "乙"), titles("acts"))
        advance(1)
        assertEquals("到点立即收起", listOf("乙"), titles("acts"))
        assertEquals("剩下的坑位不变", second, (state.cards.single() as HomeCardUi.Activity).cells.single().tap)
        assertEquals("没开始的商品块不取数", listOf("page"), port.calls)
        advance(HOUR)
        assertEquals("开始时出现并取数", listOf("acts", "scroll"), state.cards.map { it.id })
        advance(HOUR)
        assertEquals(listOf("acts"), state.cards.map { it.id })
    }

    /** 渲染要读好几次时间，结束时刻落在任意两次之间都要收起，不能等下一次刷新。 */
    @Test
    fun anEdgeCrossedInTheMiddleOfRenderingIsNotMissed() {
        val opened = now
        repeat(30) { crossing ->
            now = opened
            var reads = 0
            val clock = {
                if (reads++ == crossing) now = opened + HOUR
                now
            }
            start(
                page(acts("acts", window(null, HOUR), listOf("甲" to ""))),
                deps = testDeps(port = port, signals = signals, clock = clock, timers = timers),
            )
            now = opened + HOUR
            timers.fire(now)
            idle()
            assertTrue("第 $crossing 次读时间之后跨过", state.cards.isEmpty())
        }
    }

    @Test
    fun nothingIsFetchedWhileHomeIsHidden() {
        port.items = { _, _ -> HomeTestKit.items(0, 2, null) }
        start(page(ACTS, SCROLL.replace("\"version\"", window(HOUR, null).drop(1) + ",\"version\"")))
        signals.visibleFlow.value = false
        advance(HOUR)
        assertEquals("看不见首页时不取数", listOf("page"), port.calls)
        signals.visibleFlow.value = true
        idle()
        assertEquals(listOf("page", "scroll|"), port.calls)
    }

    @Test
    fun comingBackToHomeRechecksWindowsEvenIfTheTimerNeverRan() {
        start(page(acts("acts", window(null, HOUR), listOf("甲" to ""))))
        signals.visibleFlow.value = false
        now += 2 * HOUR
        assertEquals(1, state.cards.size)
        signals.visibleFlow.value = true
        idle()
        assertTrue(state.cards.isEmpty())
    }

    @Test
    fun popupFollowsItsWindowAndItsItems() {
        start(page(popup(section = window(null, 0))))
        assertNull("整张过期不出", state.popup)
        controller.invalidate()
        start(page(popup(items = """{"action":{"route":"Help"}${window(null, 0)}}""")))
        assertNull("条目全过期不出", state.popup)
        controller.invalidate()
        start(page(popup(items = "")))
        assertNotNull("没配条目的纯展示弹窗照出", state.popup)
        assertNull(state.popup!!.tap)
        controller.invalidate()

        val first = """{"action":{"route":"Help"}${window(null, HOUR)}}"""
        val second = """{"action":{"route":"Search"}${window(null, 2 * HOUR)}}"""
        start(page(popup(items = "$first,$second")))
        assertEquals(
            "Help",
            state.popup!!
                .tap!!
                .target.route,
        )
        advance(HOUR)
        assertEquals(
            "前一个条目过期后去下一个",
            "Search",
            state.popup!!
                .tap!!
                .target.route,
        )
        advance(HOUR)
        assertNull("显示中到期就关", state.popup)
    }

    @Test
    fun previewShowsDraftsBeforeTheirWindow() {
        controller = HomeController(FakeHost.IDENTITY, testDeps(port = port, clock = { now }, timers = timers), preview = true)
        val raw = (page(acts("acts", window(HOUR, null), listOf("预告" to window(HOUR, null)))) as ApiResult.Success).data
        controller.showDraft(
            com.couli.core.home.HomeJson
                .parse(raw!!.jsonObject, "android", "1.10.0"),
        )
        idle()
        assertEquals(listOf("预告"), titles("acts"))
    }

    // ---------------------------------------------------------------- 【更多】

    @Test
    fun moreIsHiddenWhenItsRouteCannotBeOpened() {
        port.items = { _, _ -> HomeTestKit.items(0, 2, null) }

        fun more(action: String): HomeTap? {
            start(page(SCROLL.replace("\"title\":\"今日精选\"", "\"title\":\"今日精选\",\"more_action\":$action")))
            return (state.cards.single() as HomeCardUi.ProductScroll).more.also { controller.invalidate() }
        }
        assertNull("热销榜在安卓没放行", more("""{"route":"HotRankList"}"""))
        assertNull("没有这个路由", more("""{"route":"NoSuchPage"}"""))
        assertNull("参数不对", more("""{"route":"Search","params":{"nope":1}}"""))
        assertEquals("Search", more("""{"route":"Search","params":{"q":"纸巾"}}""")?.target?.route)
    }

    @Test
    fun entriesToClosedRoutesAreStillShown() {
        val closed =
            """{"id":"acts","type":"activity_entry","version":1,"props":{},"data_source":{"kind":"static","items":[""" +
                """{"title":"热销","action":{"route":"HotRankList"}}]}}"""
        start(page(closed))
        assertEquals("只管【更多】，说明卡照常显示", listOf("热销"), titles("acts"))
    }

    // ---------------------------------------------------------------- 残缺卡

    @Test
    fun incompleteProductsAreFilteredAndSlotsStayContiguous() {
        val good = HomeTestKit.product(0)
        port.items = { _, _ ->
            items(
                good,
                good + ("availability" to JsonPrimitive("price_unavailable")),
                good + ("final_price_fen" to JsonNull),
                good + ("rebate_basis" to JsonPrimitive("amount_unknown")),
                good + ("rebate_basis" to JsonPrimitive("no_rebate")),
                good + ("rebate_max_fen" to JsonNull),
                good + ("title" to JsonPrimitive("")) + ("image" to JsonNull),
                good + ("product_key" to JsonPrimitive("test:no-image")) + ("image" to JsonNull),
                good + ("product_key" to JsonPrimitive("test:login")) + ("rebate_basis" to JsonPrimitive("login_required")),
            )
        }
        start(page(GRID))
        val shown = (state.cards.single() as HomeCardUi.ProductGrid).items
        assertEquals("只缺图的、登录后才看得到返利的照出", listOf("test:p0", "test:no-image", "test:login"), shown.map { it.key })
        assertEquals(listOf(1, 2, 3), shown.map { it.tap!!.slot })
    }

    @Test
    fun platformNotOpenYetIsNotTreatedAsIncomplete() {
        port.items = { _, _ -> items(HomeTestKit.product(0), HomeTestKit.product(1) + ("rebate_basis" to JsonPrimitive("no_rebate"))) }
        val base = testDeps(port = port, clock = { now }, timers = timers)
        val deps =
            HomeDeps(
                host = base.host,
                signals = base.signals,
                port = port,
                api = base.api,
                lkg = null,
                prefs = null,
                gate = base.gate,
                images = null,
                timers = timers,
                clock = { now },
                bundled = base.bundled,
                platform = base.platform,
                appVersion = base.appVersion,
                cardTexts = base.cardTexts,
                purchaseStatus = { "not_launched" },
                io = base.io,
            )
        start(page(GRID), deps = deps)
        assertEquals(listOf("test:p0"), (state.cards.single() as HomeCardUi.ProductGrid).items.map { it.key })
    }

    @Test
    fun aPageWithNothingLeftFetchesTheNextOne() {
        val broken = HomeTestKit.product(9) + ("availability" to JsonPrimitive("price_unavailable"))
        port.items = { _, cursor ->
            when (cursor) {
                null -> items(broken, next = "p2")
                "p2" -> HomeTestKit.items(0, 2, "p3")
                "p3" -> items(broken, next = "p4")
                else -> HomeTestKit.items(2, 2, null)
            }
        }
        start(page(FEED))
        assertEquals("首页全被滤掉：自动取下一页", 2, (state.cards.single() as HomeCardUi.Feed).items.size)
        controller.loadMore((state.cards.single() as HomeCardUi.Feed).ticket)
        idle()
        assertEquals("翻页全被滤掉：也接着取", 4, (state.cards.single() as HomeCardUi.Feed).items.size)
        assertEquals(listOf("page", "feed|", "feed|p2", "feed|p3", "feed|p4"), port.calls)
    }

    // ---------------------------------------------------------------- 弹窗读屏名

    @Test
    fun popupCarriesTheConfiguredName() {
        listOf(""","alt":"双十一会场"""" to "双十一会场", "" to null, ""","alt":""""" to null, ""","alt":5""" to null).forEach { (alt, expected) ->
            start(page(popup(alt = alt)))
            assertNotNull("读屏名写错也不影响弹窗", state.popup)
            assertEquals(expected, state.popup!!.alt)
            controller.invalidate()
        }
    }

    private fun titles(id: String): List<String?> = (state.cards.first { it.id == id } as HomeCardUi.Activity).cells.map { it.title }

    /** 相对 [HomeTestKit.NOON] 的起止时间，写成契约的 +08:00；null 不写那一端。 */
    private fun window(
        fromMs: Long?,
        toMs: Long?,
    ): String {
        fun at(ms: Long): String =
            OffsetDateTime.parse("2026-10-10T12:00:00+08:00").plusNanos(ms * NANOS).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

        return fromMs?.let { ""","start_at":"${at(it)}"""" }.orEmpty() + toMs?.let { ""","end_at":"${at(it)}"""" }.orEmpty()
    }

    private fun acts(
        id: String,
        section: String,
        items: List<Pair<String, String>>,
    ): String =
        """{"id":"$id","type":"activity_entry","version":1,"props":{}$section,"data_source":{"kind":"static","items":[""" +
            items.joinToString(",") { (title, window) -> """{"title":"$title","action":{"route":"Help"}$window}""" } + "]}}"

    private fun popup(
        section: String = "",
        items: String = """{"action":{"route":"Help"}}""",
        alt: String = "",
    ): String =
        """{"id":"popup","type":"popup","version":1$section,"props":{"image":"https://img.example.test/popup.png","daily_max":1,""" +
            """"time_window":["00:00","23:59"]$alt},"data_source":{"kind":"static","items":[$items]}}"""

    private fun items(
        vararg products: Map<String, JsonElement>,
        next: String? = null,
    ): ApiResult =
        HomeTestKit.ok(
            JsonObject(mapOf("items" to JsonArray(products.map(::JsonObject)), "next_cursor" to (next?.let(::JsonPrimitive) ?: JsonNull))),
        )

    companion object {
        private const val HOUR = 3_600_000L
        private const val NANOS = 1_000_000L
        private val OFFLINE: ApiResult = ApiResult.TransportFailure("disconnect", null, null, false)
        private val TIMEOUT: ApiResult = ApiResult.TransportFailure("timeout", null, null, false)

        private fun failure(code: Int): ApiResult =
            ApiResult.Failure(
                code,
                "",
                JsonObject(emptyMap()),
                "trace-test-000009",
                ErrorEffect(code, ErrorEffectKind.TOAST, ReplayMode.NONE, false),
                null,
            )

        private const val ACTS =
            """{"id":"acts","type":"activity_entry","version":1,"props":{},""" +
                """"data_source":{"kind":"static","items":[{"title":"t","action":{"route":"Help"}}]}}"""
        private const val NOTE =
            """{"id":"note","type":"activity_entry","version":1,"props":{},""" +
                """"data_source":{"kind":"static","items":[{"title":"n","action":{"route":"Help"}}]}}"""
        private const val SCROLL =
            """{"id":"scroll","type":"product_scroll","version":1,"props":{"title":"今日精选"},"data_source":{"kind":"product_pool"}}"""
        private const val GRID =
            """{"id":"grid","type":"product_grid","version":1,"props":{"columns":2},"data_source":{"kind":"product_pool"}}"""
        private const val FEED =
            """{"id":"feed","type":"feed_infinite","version":1,"data_source":{"kind":"union_material","platforms":["taobao"]}}"""

        private fun page(vararg sections: String): ApiResult =
            HomeTestKit.ok(Json.parseToJsonElement("""{"page_key":"home","version":31,"sections":[${sections.joinToString(",")}]}"""))
    }
}
