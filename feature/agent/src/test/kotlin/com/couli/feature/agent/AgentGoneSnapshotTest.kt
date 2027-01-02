package com.couli.feature.agent

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.agent.AgentClipItem
import com.couli.core.agent.AgentController
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 点购买时买不了、追加在对话末尾那一条的快照：AI 找的商品（带【换一批】）、用户自己粘贴的商品。数据全是合成样例。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1100dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentGoneSnapshotTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var frame by mutableStateOf<(@Composable () -> Unit)?>(null)
    private var contentSet = false

    private fun capture(
        state: String,
        fill: (AgentUiKit, AgentController) -> Unit,
    ) {
        if (!contentSet) {
            contentSet = true
            composeRule.setContent { frame?.invoke() }
        }
        LOOKS.forEach { (name, look) ->
            val kit = AgentUiKit().apply { filing = "模型名称：演示模型\n登记编号：TEST-0001" }
            val base = kit.ui()
            composeRule.runOnIdle {
                val c = kit.controller()
                val ui = AgentPageUi(mapCard = base.mapCard, memory = base.memory, openOrderHelp = {})
                fill(kit, c)
                frame = { key(c.serial) { Frame(c, ui, look) } }
            }
            repeat(ROUNDS) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.waitForIdle()
            }
            composeRule.onRoot().captureRoboImage("src/test/snapshots/gone-$state-$name.png")
        }
    }

    @Composable
    private fun Frame(
        controller: AgentController,
        ui: AgentPageUi,
        look: Look,
    ) {
        CompositionLocalProvider(
            LocalDensity provides Density(LocalDensity.current.density, look.fontScale),
            LocalProductImageLoader provides AgentUiKit.images,
        ) {
            CouliTheme(darkTheme = look.dark) {
                Box(modifier = Modifier.width(look.widthDp.dp).fillMaxHeight().background(CouliColors.backgroundCanvas)) {
                    AgentScreen(controller, ui)
                }
            }
        }
    }

    /** 一条回复之后，点其中一件购买。 */
    private fun AgentUiKit.refuse(
        c: AgentController,
        code: Int,
    ) {
        play(c, "normal")
        val view =
            c.snapshot.value.turns
                .single()
                .cards
                .first()
                .products
                .first()
        check(c.cannotBuy(checkNotNull(view.buy).ref, view.json, code))
    }

    @Test
    fun recommended() = capture("recommended") { kit, c -> kit.refuse(c, 30141) }

    @Test
    fun pasted() =
        capture("pasted") { _, c ->
            c.showClip(checkNotNull(c.beginClip()), listOf(AgentClipItem(product = CARD, open = {})), count = 1, manual = true)
            val view =
                checkNotNull(
                    c.snapshot.value.clips
                        .single()
                        .items
                        .single()
                        .product,
                )
            check(c.cannotBuy(checkNotNull(view.buy).ref, view.json, 30148))
        }

    private data class Look(
        val dark: Boolean = false,
        val fontScale: Float = 1f,
        val widthDp: Int = 390,
    )

    private companion object {
        const val ROUNDS = 4
        val LOOKS =
            listOf(
                "light" to Look(),
                "dark" to Look(dark = true),
                "font200" to Look(fontScale = 2f),
                "w320-font200" to Look(fontScale = 2f, widthDp = 320),
            )
        val CARD =
            Json.parseToJsonElement(
                """{"product_key":"tb:1","platform":"taobao","title":"儿童保温杯 316 不锈钢带吸管","price_fen":4990,"coupon_fen":2000,""" +
                    """"final_price_fen":2990,"rebate_min_fen":269,"rebate_max_fen":269,"rebate_basis":"normal",""" +
                    """"link_id":"0199a3b4-5c6d-7e8f-9a0b-1c2d3e4f5a70","availability":"ok","cta":{"text_key":"btn.buy.rebate"},""" +
                    """"disclaimer_keys":["price_basis","rebate_estimate"]}""",
            ) as JsonObject
    }
}
