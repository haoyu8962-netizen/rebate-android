package com.couli.feature.home

import android.app.Application
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.home.HomeCall
import com.couli.core.home.HomeContractPort
import com.couli.core.network.ApiResult
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.ReplayMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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

/** 今日精选【换一组】：只用服务端下发的商品，凑满一组才换；凑不满就说没有更多。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class HomeSwapGroupTest {
    private val port = HoldPort(page(SCROLL))
    private lateinit var controller: HomeController

    private val card: HomeCardUi.ProductScroll
        get() =
            controller.state.value.cards
                .single() as HomeCardUi.ProductScroll
    private val keys: List<String> get() = card.items.map { it.key.removePrefix("test:p") }
    private val toast: String? get() =
        controller.state.value.toast
            ?.message

    private fun start(items: (String?) -> ApiResult) {
        port.items = { _, cursor -> items(cursor) }
        controller = HomeController(FakeHost.IDENTITY, testDeps(port = port))
        controller.start()
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun swap() {
        controller.swapGroup(checkNotNull(card.swap))
        idle()
    }

    @After
    fun close() = controller.invalidate()

    @Test
    fun twoGroupsGoBackAndForthWithoutLoadingAgain() {
        start { cursor -> if (cursor == null) HomeTestKit.items(0, 4, "p2") else HomeTestKit.items(4, 4, null) }
        assertEquals("进首页只取一页", listOf("page", "scroll|"), port.calls)
        swap()
        assertEquals(listOf("4", "5", "6", "7"), keys)
        assertEquals("坑位按这一组里的位置编", listOf(1, 2, 3, 4), card.items.map { it.tap!!.slot })
        swap()
        assertEquals(listOf("0", "1", "2", "3"), keys)
        swap()
        assertEquals(listOf("4", "5", "6", "7"), keys)
        assertEquals("看过的组不再取", listOf("page", "scroll|", "scroll|p2"), port.calls)
        assertNull(toast)
    }

    @Test
    fun withoutMoreFromTheServerThereIsNoButton() {
        start { HomeTestKit.items(0, 4, null) }
        assertNull(card.swap)
    }

    @Test
    fun repeatedProductsAreSkippedAndAnIncompleteGroupIsNotShown() {
        start { cursor ->
            when (cursor) {
                null -> HomeTestKit.items(0, 4, "p2")
                "p2" -> HomeTestKit.items(0, 4, "p3")
                else -> HomeTestKit.items(3, 3, null)
            }
        }
        swap()
        assertEquals("只多出两件，凑不满一组：留在原来这一组", listOf("0", "1", "2", "3"), keys)
        assertEquals("没有更多了", toast)
        assertNull("不再给按钮", card.swap)
    }

    @Test
    fun aGroupMayBeFilledFromSeveralPages() {
        start { cursor ->
            when (cursor) {
                null -> HomeTestKit.items(0, 4, "p2")
                "p2" -> HomeTestKit.items(4, 2, "p3")
                else -> HomeTestKit.items(6, 3, null)
            }
        }
        swap()
        assertEquals(listOf("4", "5", "6", "7"), keys)
        swap()
        assertEquals("剩一件凑不满：回到第一组", listOf("0", "1", "2", "3"), keys)
    }

    @Test
    fun failureKeepsTheGroupAndCanBeTriedAgain() {
        var failing = true
        start { cursor ->
            when {
                cursor == null -> HomeTestKit.items(0, 4, "p2")
                failing -> ApiResult.TransportFailure("timeout", null, null, false)
                else -> HomeTestKit.items(4, 4, null)
            }
        }
        swap()
        assertEquals(listOf("0", "1", "2", "3"), keys)
        assertNotNull("说一声没换成", toast)
        assertTrue(card.swap!!.enabled)
        failing = false
        swap()
        assertEquals(listOf("4", "5", "6", "7"), keys)
    }

    @Test
    fun tappingAgainWhileLoadingSendsOneRequest() {
        start { cursor -> if (cursor == null) HomeTestKit.items(0, 4, "p2") else HomeTestKit.items(4, 4, null) }
        val before = card.swap!!
        val hold = CompletableDeferred<Unit>()
        port.hold = hold
        controller.swapGroup(before)
        controller.swapGroup(before)
        idle()
        assertFalse("正在取：按钮停用，商品不动", card.swap!!.enabled)
        assertEquals(listOf("0", "1", "2", "3"), keys)
        hold.complete(Unit)
        idle()
        controller.swapGroup(before)
        idle()
        assertEquals("换好以后，上一组的按钮点了也没用", listOf("4", "5", "6", "7"), keys)
        assertEquals(listOf("page", "scroll|", "scroll|p2"), port.calls)
    }

    @Test
    fun rateLimitDisablesTheButton() {
        start { cursor -> if (cursor == null) HomeTestKit.items(0, 4, "p2") else LIMITED }
        swap()
        assertEquals("操作太频繁，请稍后再试", toast)
        assertFalse(card.swap!!.enabled)
        assertEquals(listOf("0", "1", "2", "3"), keys)
    }

    @Test
    fun aLateGroupIsDroppedAfterARefresh() {
        start { cursor -> if (cursor == null) HomeTestKit.items(0, 4, "p2") else HomeTestKit.items(4, 4, null) }
        val late = CompletableDeferred<Unit>()
        port.hold = late
        swap()
        port.hold = null
        controller.refresh(controller.state.value.render)
        idle()
        assertEquals(listOf("page", "scroll|", "scroll|p2", "page", "scroll|"), port.calls)
        late.complete(Unit)
        idle()
        assertEquals("刷新前要的那一组不算", listOf("0", "1", "2", "3"), keys)
        assertTrue(card.swap!!.enabled)
    }

    @Test
    fun aLateGroupIsDroppedAfterTheAccountChanges() {
        start { cursor -> if (cursor == null) HomeTestKit.items(0, 4, "p2") else HomeTestKit.items(4, 4, null) }
        val late = CompletableDeferred<Unit>()
        port.hold = late
        swap()
        controller.invalidate()
        val after = controller.state.value
        late.complete(Unit)
        idle()
        assertEquals(after, controller.state.value)
    }

    @Test
    fun aFailedSwapDoesNotEndTheRefresh() {
        start { cursor -> if (cursor == null) HomeTestKit.items(0, 4, "p2") else ApiResult.TransportFailure("timeout", null, null, false) }
        val group = CompletableDeferred<Unit>()
        val refresh = CompletableDeferred<Unit>()
        port.hold = group
        port.pageHold = refresh
        swap()
        controller.refresh(controller.state.value.render)
        idle()
        group.complete(Unit)
        idle()
        assertNotNull("说一声没换成", toast)
        assertTrue("刷新还没回来，动画不停", controller.state.value.refreshing)
        refresh.complete(Unit)
        idle()
        assertFalse(controller.state.value.refreshing)
    }

    @Test
    fun refreshStartsFromTheFirstGroup() {
        start { cursor -> if (cursor == null) HomeTestKit.items(0, 4, "p2") else HomeTestKit.items(4, 4, null) }
        swap()
        assertEquals(listOf("4", "5", "6", "7"), keys)
        controller.refresh(controller.state.value.render)
        idle()
        assertEquals(listOf("0", "1", "2", "3"), keys)
        assertEquals("换页后从第一件开始", 0 to 0, controller.rowPosition("scroll", card.items))
    }

    @Test
    fun theRowReturnsToTheSameProduct() {
        start { cursor -> if (cursor == null) HomeTestKit.items(0, 4, "p2") else HomeTestKit.items(4, 4, null) }
        val items = card.items
        controller.saveRowPosition("scroll", items, 2, 30)
        assertEquals(2 to 30, controller.rowPosition("scroll", items))
        assertEquals("前面少了一件：还停在那件商品", 1 to 30, controller.rowPosition("scroll", items.drop(1)))
        assertEquals("那件没有了：停在它后面那件", 2 to 0, controller.rowPosition("scroll", items.filterIndexed { i, _ -> i != 2 }))
        swap()
        assertEquals("换一组从第一件开始", 0 to 0, controller.rowPosition("scroll", card.items))
    }

    private companion object {
        const val SCROLL =
            """{"id":"scroll","type":"product_scroll","version":1,"props":{"title":"今日精选"},"data_source":{"kind":"product_pool"}}"""
        val LIMITED: ApiResult =
            ApiResult.Failure(
                42901,
                "",
                JsonObject(emptyMap()),
                "trace-test-000009",
                ErrorEffect(42901, ErrorEffectKind.TOAST, ReplayMode.NONE, false),
                null,
            )
    }
}

/** 按卡回答的首页接口；[hold] 时先不回，用来看加载途中的样子。 */
internal class HoldPort(
    var page: ApiResult,
) : HomeContractPort {
    var items: (String, String?) -> ApiResult = { _, _ -> HomeTestKit.items(0, 4, null) }
    var hold: CompletableDeferred<Unit>? = null
    var pageHold: CompletableDeferred<Unit>? = null
    val calls = mutableListOf<String>()

    override suspend fun getPage(
        pageKey: String,
        call: HomeCall,
    ): ApiResult {
        calls += "page"
        pageHold?.await()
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

internal fun page(vararg sections: String): ApiResult =
    HomeTestKit.ok(Json.parseToJsonElement("""{"page_key":"home","version":31,"sections":[${sections.joinToString(",")}]}"""))
