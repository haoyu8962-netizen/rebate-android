package com.couli.app.home

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.routing.WebTargets
import com.couli.app.search.SearchTopHeader
import com.couli.core.home.HomeLevel
import com.couli.core.router.GuardKind
import com.couli.feature.home.HomeCardUi
import com.couli.feature.home.HomeController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 搜索顶部运营位接在真实首页数据层上：每页只取一次、不影响首页、离开或换身份就作废、基本模式没有。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1800dp-xhdpi")
class SearchTopHeaderTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { HomeVisualTestHost(rule) }

    @After fun close() = host.close()

    private fun open(): Pair<HomeController, SearchTopHeader> {
        val controller = checkNotNull(host.home.searchTopController())
        return controller to SearchTopHeader(host.home, controller)
    }

    private fun onMain(block: () -> Unit) {
        rule.runOnUiThread(block)
        host.idle()
    }

    @Test fun oneSearchPageAsksOnceAndTheHomePageIsUntouched() {
        host.launch()
        val before =
            checkNotNull(host.home.controller.value)
                .state.value
                .cards
                .map { it.id }
        host.port.page = SEARCH_TOP
        val asked = host.port.pageCalls.size
        lateinit var top: HomeController
        onMain {
            top = open().first
            repeat(3) { top.loadSearchTop() }
        }
        assertEquals(asked + 1, host.port.pageCalls.size)
        assertEquals(
            listOf("search_top"),
            top.state.value.cards
                .map { it.id },
        )
        val after = checkNotNull(host.home.controller.value).state.value
        assertEquals(before, after.cards.map { it.id })
    }

    @Test fun aLateReplyAfterLeavingIsDropped() {
        host.launch()
        host.port.page = SEARCH_TOP
        val hold = CompletableDeferred<Unit>()
        host.port.hold = hold
        lateinit var top: HomeController
        onMain {
            val (controller, header) = open()
            top = controller
            controller.loadSearchTop()
            header.close()
        }
        hold.complete(Unit)
        host.idle()
        assertFalse(top.owned())
        assertTrue(
            top.state.value.cards
                .isEmpty(),
        )
    }

    @Test fun aNewIdentityRemovesThePreviousContent() {
        host.launch(level = HomeLevel.GUEST)
        host.port.page = SEARCH_TOP
        lateinit var top: HomeController
        onMain {
            top = open().first
            top.loadSearchTop()
        }
        assertEquals(1, top.state.value.cards.size)
        host.login()
        assertFalse(top.owned())
        assertTrue(
            top.state.value.cards
                .isEmpty(),
        )
    }

    @Test fun basicModeHasNone() {
        host.launch(level = HomeLevel.BASIC)
        onMain { assertNull(host.home.searchTopController()) }
    }

    /** 名单内的站内网页留下并能点开；名单外的去掉，原因记在搜索页名下。名单用的是 Router 那一份。 */
    @Test fun aListedWebPageOpensAndAnUnlistedOneIsReported() {
        host.launch()
        host.routing.webTargets = { WebTargets(bridgeOrigins = listOf("https://h5.example.test")) }
        host.port.page = webPages("https://h5.example.test/topic", "https://other.example.test/topic")
        lateinit var top: HomeController
        onMain {
            top = open().first
            top.loadSearchTop()
        }
        val frame =
            (
                top.state.value.cards
                    .single() as HomeCardUi.Banner
            ).frames.single()
        onMain { top.open(frame.tap) }
        val opened = checkNotNull(host.routing.router.lastOutcome.value)
        assertEquals("WebPage" to GuardKind.OPEN.raw, opened.request.route to opened.decision.kindRaw)
        val error = host.events.single { it.name == "sdui_card_error" }
        assertEquals(
            listOf("Search", "banner", "bad_action"),
            listOf(error.page) + listOf("type", "reason").map { error.fields.getValue(it).content },
        )
    }

    private fun webPages(vararg urls: String): JsonObject {
        val items =
            urls.joinToString(
                ",",
            ) { """{"image":"https://img.example.test/a.jpg","action":{"route":"WebPage","params":{"url":"$it"}}}""" }
        return Json
            .parseToJsonElement(
                """{"page_key":"search","version":52,"ttl_sec":60,"sections":[{"id":"search_top","type":"banner","version":1,
                "props":{"height_ratio":0.4},"data_source":{"kind":"static","items":[$items]}}],"sectionItems":{}}""",
            ).jsonObject
    }

    private companion object {
        val SEARCH_TOP =
            Json
                .parseToJsonElement(
                    """{"page_key":"search","version":51,"ttl_sec":60,"sections":[{"id":"search_top","type":"banner","version":1,
                    "props":{"height_ratio":0.4},"data_source":{"kind":"static","items":[{"image":"https://img.example.test/a.jpg",
                    "action":{"route":"Help"}}]}}],"sectionItems":{}}""",
                ).jsonObject
    }
}
