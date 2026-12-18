package com.couli.app.search

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.search.visual.SearchVisualApi
import com.couli.app.search.visual.SearchVisualFixtures
import com.couli.app.search.visual.SearchVisualHost
import com.couli.feature.search.SearchHistory
import com.couli.feature.search.SearchPageConfig
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 第 4 批搜索单双列的截图：金额按钮（有券、无券、区间沿用原按钮）× 单双列 × 浅深、200% 字号。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h956dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SearchGridSnapshotTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { SearchVisualHost(rule) }
    private var leave: () -> Unit = {}

    @After fun close() = rule.runOnIdle { leave() }

    @Test fun list() = capture("SearchQuote-list-light")

    @Test fun listDark() = capture("SearchQuote-list-dark", dark = true)

    @Test fun listFont200() = capture("SearchQuote-list-font200w390", fontScale = 2f)

    @Test fun grid() = capture("SearchQuote-grid-light", grid = true)

    @Test fun gridDark() = capture("SearchQuote-grid-dark", grid = true, dark = true)

    private fun capture(
        name: String,
        grid: Boolean = false,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        host.api.answer = { SearchVisualApi.success(SearchVisualFixtures.page(CARDS)) }
        host.show(
            SearchPageConfig(
                api = host.api,
                config = host.port,
                texts = SearchDraftTexts,
                history = SearchHistory(),
                query = SearchVisualFixtures.query("normal"),
                platform = "taobao",
                clock = { SearchVisualFixtures.now },
                bindLeave = { leave = it },
            ),
            dark,
            fontScale,
        )
        if (grid) rule.onNodeWithContentDescription("切换到双列").performClick()
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(300)
        captureScreenRoboImage("src/test/snapshots/search-v/$name.png")
    }

    private companion object {
        /** 有券单值、无券单值、区间（沿用原按钮）、有券单值、无券单值：双列时最后一件落单。 */
        val CARDS =
            listOf(
                quote("long_title", 1L, 168L),
                quote("tb_single", 2L, 56L),
                SearchVisualFixtures.card("tb_presale"),
                quote("tb_range", 4L, 269L),
                quote("fallback_rice", 5L, 321L),
            )

        fun quote(
            name: String,
            index: Long,
            fen: Long,
        ): JsonObject =
            JsonObject(
                SearchVisualFixtures.card(name) +
                    mapOf(
                        "product_key" to JsonPrimitive("taobao:quote-$index"),
                        "rebate_min_fen" to JsonPrimitive(fen),
                        "rebate_max_fen" to JsonPrimitive(fen),
                        "rebate_basis" to JsonPrimitive("normal"),
                        "cta" to JsonObject(mapOf("text_key" to JsonPrimitive("btn.buy.rebate"))),
                    ),
            )
    }
}
